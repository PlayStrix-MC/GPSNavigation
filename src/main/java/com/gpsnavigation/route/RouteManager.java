package com.gpsnavigation.route;

import com.gpsnavigation.GPSNavigation;
import com.gpsnavigation.Settings;
import com.gpsnavigation.core.RoadService;
import com.gpsnavigation.model.DeadZone;
import com.gpsnavigation.model.GpsNpc;
import com.gpsnavigation.model.RoadMarker;
import com.gpsnavigation.model.TerrainMap;
import com.gpsnavigation.path.RoadGraph;
import com.gpsnavigation.path.RoutePlanner;
import com.gpsnavigation.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Управляет активными маршрутами игроков.
 * Указатели стоят каждые pointer-spacing блоков маршрута и не дальше pointer-max-distance впереди игрока;
 * пройденные указатели исчезают, при отклонении от маршрута он пересчитывается.
 */
public final class RouteManager {

    private final GPSNavigation plugin;
    private final Map<UUID, ActiveRoute> routes = new HashMap<>();

    public RouteManager(GPSNavigation plugin) {
        this.plugin = plugin;
    }

    public ActiveRoute get(UUID player) {
        return routes.get(player);
    }

    public boolean isRouteTo(Player player, String npcId) {
        ActiveRoute r = routes.get(player.getUniqueId());
        return r != null && r.npcId.equals(npcId);
    }

    public int activeCount() {
        return routes.size();
    }

    // ---------- Запуск / остановка ----------

    public boolean start(Player player, GpsNpc npc) {
        TerrainMap map = plugin.maps().get(npc.mapId());
        if (map == null) {
            Msg.send(player, "<red>Карта NPC не найдена.");
            return false;
        }
        if (!player.getWorld().getName().equals(npc.world())) {
            Msg.send(player, "<red>Этот NPC находится в другом мире (<white>" + Msg.esc(npc.world()) + "</white>).");
            return false;
        }
        // Регион WorldGuard с gps-signal deny: «нет связи со спутниками» — маршрут не прокладываем вовсе,
        // в том числе до ближайшего маркера. Текущий маршрут (если есть) не трогаем.
        if (!plugin.hasSignal(player)) {
            Msg.send(player, plugin.settings().signalNone);
            return false;
        }
        // Слишком далеко от дорог: путь по бездорожью через полкарты не прокладываем.
        if (tooFarFromRoads(player, npc.mapId(), 0)) {
            Msg.send(player, plugin.settings().signalTooFar);
            return false;
        }
        ActiveRoute previous = routes.remove(player.getUniqueId());
        if (previous != null) clearVisuals(previous);

        ActiveRoute route = new ActiveRoute(player.getUniqueId(), npc.id(), npc.mapId(), npc.world());
        // Сам расчёт идёт в фоне; здесь — только быстрые проверки. Сообщение «построен» придёт по готовности.
        String error = requestCompute(player, route);
        if (error != null) {
            Msg.send(player, "<red>" + error);
            return false;
        }
        routes.put(player.getUniqueId(), route);
        return true;
    }

    public void stop(UUID playerId, boolean notify) {
        ActiveRoute r = routes.remove(playerId);
        if (r == null) return;
        clearVisuals(r);
        if (notify) {
            Player p = Bukkit.getPlayer(playerId);
            if (p != null) Msg.send(p, "<yellow>GPS остановлен.");
        }
    }

    public void stopAll() {
        for (ActiveRoute r : routes.values()) clearVisuals(r);
        routes.clear();
    }

    /** Дорожная сеть или зоны карты изменились — маршруты будут пересчитаны на следующем тике. */
    public void onNetworkChanged(String mapId) {
        for (ActiveRoute r : routes.values()) {
            if (r.mapId.equals(mapId)) r.needsRecalc = true;
        }
    }

    public void onNpcRemoved(GpsNpc npc) {
        for (UUID id : new ArrayList<>(routes.keySet())) {
            ActiveRoute r = routes.get(id);
            if (r.npcId.equals(npc.id())) {
                stop(id, false);
                Player p = Bukkit.getPlayer(id);
                if (p != null) Msg.send(p, "<yellow>Цель маршрута удалена, GPS остановлен.");
            }
        }
    }

    public void onMapRemoved(String mapId) {
        for (UUID id : new ArrayList<>(routes.keySet())) {
            if (routes.get(id).mapId.equals(mapId)) {
                stop(id, false);
                Player p = Bukkit.getPlayer(id);
                if (p != null) Msg.send(p, "<yellow>Карта маршрута удалена, GPS остановлен.");
            }
        }
    }

    // ---------- Расчёт ----------
    //
    // Маршрут считается в фоновом потоке, чтобы A* с проверкой рельефа не нагружал основной поток.
    // В основном потоке остаётся только то, что обязано там быть и стоит дёшево:
    //  1) снимок графа дорог карты (кэшируется по версии сети) и список зон;
    //  2) узлы обхода зон и кандидаты выхода на дорогу;
    //  3) запрос снимков нужных чанков (их снятие растянуто по тикам, см. TerrainCache).
    // Дальше в фоне: поиск прохода к дороге по блокам, путь по дорогам, прорисовка точек по рельефу. Результат применяется в основном потоке,
    // если маршрут к этому времени не остановлен и не запущен новый расчёт.

    /** Максимум чанков рельефа на один расчёт: ближайшие к игроку; дальше рельеф считается проходимым. */
    private static final int MAX_CHUNKS = 1024;
    /** Запас вокруг дорог и зон карты при выборе чанков (обход зон, хвост за спиной игрока). */
    private static final double CHUNK_MARGIN = 24;

    private final ExecutorService pool = Executors.newFixedThreadPool(2, new ThreadFactory() {
        private final AtomicInteger n = new AtomicInteger();
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "GPSNavigation-Route-" + n.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        }
    });
    private final TerrainCache terrain = new TerrainCache(pool);
    private final Map<String, RoadGraph> graphs = new HashMap<>();
    private int graphsVersion = -1;

    public TerrainCache terrainCache() {
        return terrain;
    }

    /** Снимок графа карты; пересобирается, только если сеть изменилась. */
    private RoadGraph graph(String mapId) {
        int v = plugin.network().version();
        if (v != graphsVersion) {
            graphs.clear();
            graphsVersion = v;
        }
        return graphs.computeIfAbsent(mapId, id -> RoadGraph.of(id, plugin.network().ofMap(id)));
    }

    /**
     * Игрок дальше {@code route.maxOffroadDistance} от всех меток карты (вне мёртвых зон) — «нет спутников поблизости».
     * Расстояние считается до центра метки в 3D. Поиск идёт по чанкам снимка графа, так что это дёшево и каждый тик.
     *
     * @param slack насколько ближе границы нужно подойти (гистерезис для уже потерянного сигнала)
     */
    private boolean tooFarFromRoads(Player player, String mapId, double slack) {
        double max = plugin.settings().maxOffroadDistance;
        if (max <= 0) return false;
        double radius = Math.max(1, max - slack);
        Location loc = player.getLocation();
        RoadGraph graph = graph(mapId);
        for (RoadMarker m : graph.nearby(player.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), radius)) {
            if (!plugin.zones().isBlocked(m)) return false;
        }
        return true;
    }

    /**
     * Результат фонового расчёта: маркеры (копии из снимка) и точки маршрута, либо текст ошибки,
     * либо noExit — от игрока ногами не выйти ни к одной дороге.
     */
    record Computed(List<RoadMarker> markers, List<Vector> points, double tail, String error, boolean noExit,
                    List<RoutePlanner.Gap> gaps) {
        static Computed fail(String error) {
            return new Computed(null, null, 0, error, false, List.of());
        }
        static Computed closed() {
            return new Computed(null, null, 0, null, true, List.of());
        }
    }

    /**
     * Запускает расчёт маршрута. Возвращает текст ошибки, если маршрут нельзя построить сразу (NPC не привязан
     * к дорогам и т. п.), иначе null — результат придёт позже в {@link #apply}.
     */
    private String requestCompute(Player player, ActiveRoute route) {
        GpsNpc npc = plugin.npcs().get(route.npcId);
        if (npc == null) return "NPC больше не существует.";
        RoadMarker goal = plugin.network().get(npc.linkedMarker());
        if (goal == null || plugin.zones().isBlocked(goal)) {
            goal = plugin.roads().relinkNpc(npc);
        }
        if (goal == null) return "NPC «<white>" + Msg.name(npc.displayName()) + "</white>» не привязан к дорожной сети — маршрут построить нельзя.";
        RoadGraph graph = graph(route.mapId);
        RoadMarker goalCopy = graph.get(goal.uuid());
        if (goalCopy == null) return "Маршрут не найден: дорога к NPC отсутствует или перекрыта мёртвой зоной.";

        Settings s = plugin.settings();
        Location loc = player.getLocation();
        World world = player.getWorld();
        double startY = startY(new Terrain(world, 64), loc);
        List<DeadZone> zones = plugin.zones().ofMap(route.mapId);
        RoutePlanner planner = new RoutePlanner(graph, zones, route.world,
                loc.getX(), loc.getY() + 0.5, loc.getZ(), s.startSearchRadius, s.offroadPenalty, startY);
        // Дальше maxOffroadDistance GPS всё равно не работает; запас — на обход домов и холмов.
        int radius = (int) Math.min(MAX_WALK_RADIUS,
                Math.max(s.startSearchRadius, s.maxOffroadDistance) + WALK_RADIUS_MARGIN);

        List<Long> chunks = routeChunks(world, graph, zones, loc, npc);
        Vector feet = loc.toVector();
        Vector npcPos = new Vector(npc.x(), npc.y(), npc.z());
        double tailLength = s.pointerSpacing + 1;

        int seq = ++route.calcSeq;
        route.computing = true;
        route.needsRecalc = false;
        route.lastRecalc = System.currentTimeMillis();
        terrain.request(world, chunks)
                .thenApplyAsync(blocks -> calculate(planner, goalCopy, radius, blocks, feet, startY, npcPos, tailLength), pool)
                .whenComplete((res, err) -> runSync(() -> apply(route, seq, res, err)));
        return null;
    }

    /** Чанки, по которым может пройти маршрут: прямоугольник дорог и зон карты, игрока и NPC. */
    private static List<Long> routeChunks(World world, RoadGraph graph, List<DeadZone> zones, Location loc, GpsNpc npc) {
        double minX = Math.min(loc.getX(), npc.x()), maxX = Math.max(loc.getX(), npc.x());
        double minZ = Math.min(loc.getZ(), npc.z()), maxZ = Math.max(loc.getZ(), npc.z());
        double[] b = graph.bounds();
        if (b != null) {
            minX = Math.min(minX, b[0]);
            minZ = Math.min(minZ, b[1]);
            maxX = Math.max(maxX, b[2]);
            maxZ = Math.max(maxZ, b[3]);
        }
        for (DeadZone z : zones) {
            double[] zb = z.bounds();
            minX = Math.min(minX, zb[0]);
            minZ = Math.min(minZ, zb[1]);
            maxX = Math.max(maxX, zb[2]);
            maxZ = Math.max(maxZ, zb[3]);
        }
        return TerrainCache.loadedChunks(world, minX - CHUNK_MARGIN, minZ - CHUNK_MARGIN,
                maxX + CHUNK_MARGIN, maxZ + CHUNK_MARGIN, loc.getX(), loc.getZ(), MAX_CHUNKS);
    }

    /**
     * Фоновая часть: выход от игрока на дорогу, путь по дорогам до NPC и прорисовка маршрута по земле.
     * Мир не трогает — только снимки.
     */
    static Computed calculate(RoutePlanner planner, RoadMarker goal, int radius, Terrain.BlockSource blocks,
                              Vector feet, double startY, Vector npcPos, double tailLength) {
        RoutePlanner.Roads roads = planner.roads(goal);
        List<RoadMarker> exits = new ArrayList<>();
        for (RoadMarker m : planner.entries()) if (roads.reaches(m)) exits.add(m);
        if (exits.isEmpty()) {
            return new Computed(null, null, 0, "Маршрут не найден: дорога к NPC отсутствует или перекрыта мёртвой зоной.",
                    false, planner.gaps(goal));
        }

        // Проход ищется по блокам, как игрок ходит: через двери, по стремянкам и ступеням, но не сквозь стены.
        WalkFinder finder = new WalkFinder(blocks, (x, z) -> planner.offroadForbidden(x + 0.5, z + 0.5),
                radius, MAX_DROP, WALK_CELLS);
        int[] cell = finder.startCell(feet.getX(), feet.getY(), feet.getZ(), startY);
        if (cell != null) finder.search(cell, exits, WALK_SLACK);
        RoadMarker entry = planner.bestEntry(roads, finder.costs());

        Terrain terrain = new Terrain(blocks, POINT_BUDGET);
        List<Vector> pts = new ArrayList<>();
        List<RoadMarker> path;
        if (entry != null) {
            path = roads.from(entry);
            pts.add(new Vector(feet.getX(), cell[1], feet.getZ()));
            for (Vector p : finder.path(entry)) addPoint(pts, p);
        } else {
            // Помещение закрыто: поиск обошёл всё, куда можно дойти, и дороги там нет.
            boolean complete = cell != null && !finder.unloaded() && !finder.limited() && !finder.exhausted();
            if (complete) return Computed.closed();
            // Дальше — незагруженные чанки или край радиуса. Идём прямыми участками, но стены всё равно проверяем:
            // линии сквозь блоки не должно быть никогда.
            RoutePlanner.Result result = planner.find(goal, new Terrain(blocks, WALK_BUDGET)::walk);
            if (result == null || result.markers.isEmpty()) return Computed.closed();
            path = result.markers;
            Vector cur = new Vector(feet.getX(), startY, feet.getZ());
            pts.add(cur);
            for (double[] w : result.offroad) cur = offroadLeg(terrain, pts, cur, w[0], w[1]);
            offroadLeg(terrain, pts, cur, path.get(0).cx(), path.get(0).cz());
        }
        RoadMarker first = path.get(0);
        addPoint(pts, new Vector(first.cx(), first.y(), first.cz()));
        for (int i = 1; i < path.size(); i++) {
            RoadMarker m = path.get(i);
            roadLeg(terrain, pts, new Vector(m.cx(), m.y(), m.cz()));
        }
        roadLeg(terrain, pts, npcPos);
        double tail = prependTail(terrain, pts, tailLength);
        return new Computed(List.copyOf(path), pts, tail, null, false, List.of());
    }

    /** Применяет результат расчёта (основной поток). Устаревшие результаты отбрасываются. */
    private void apply(ActiveRoute route, int seq, Computed res, Throwable err) {
        if (routes.get(route.playerId) != route || seq != route.calcSeq) return;
        route.computing = false;
        Player player = Bukkit.getPlayer(route.playerId);
        if (player == null) return;
        if (err != null || res == null) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Ошибка расчёта маршрута", err);
            res = Computed.fail("Не удалось построить маршрут.");
        }
        if (res.noExit()) {
            if (!route.ready) {
                routes.remove(route.playerId);
                clearVisuals(route);
                Msg.send(player, plugin.settings().signalNoExit);
                return;
            }
            // Активный маршрут не сбрасываем: игрок мог на минуту закрыться в доме или взлететь.
            if (!route.noExit) {
                route.noExit = true;
                clearVisuals(route);
                Msg.send(player, plugin.settings().signalNoExit);
            }
            return;
        }
        if (res.error() != null) {
            routes.remove(route.playerId);
            clearVisuals(route);
            Msg.send(player, "<red>" + res.error() + (route.ready ? " GPS остановлен." : ""));
            if (player.hasPermission("gps.admin.road")) sendGaps(player, res.gaps());
            return;
        }
        if (!player.getWorld().getName().equals(route.world)) {
            // Игрок сменил мир, пока шёл расчёт: маршрут пересчитается, когда он вернётся.
            route.needsRecalc = true;
            return;
        }
        route.noExit = false;
        releasePointers(route);
        route.markers = res.markers();
        route.setPoints(res.points());
        route.startOffset = res.tail();
        route.progress = res.tail();
        route.lastPosition = null;
        if (!route.ready) {
            route.ready = true;
            GpsNpc npc = plugin.npcs().get(route.npcId);
            String name = npc == null ? route.npcId : npc.displayName();
            Msg.send(player, "<green>Маршрут к <white>" + Msg.name(name) + "</white> построен: <yellow>"
                    + Math.round(route.totalLength() - route.startOffset) + " м</yellow>. <gray>Следуйте за указателями.");
        }
        tickRoute(player, route);
    }

    /** Администратору — где именно разорвана дорога: искать пропущенную связь среди сотен меток глазами долго. */
    private void sendGaps(Player player, List<RoutePlanner.Gap> gaps) {
        int shown = 0;
        for (RoutePlanner.Gap g : gaps) {
            RoadMarker a = plugin.network().get(g.from().uuid()), b = plugin.network().get(g.to().uuid());
            if (a == null || b == null) continue;
            if (shown++ == 5) {
                Msg.send(player, "<gray>… и ещё разрывов: " + (gaps.size() - 5));
                return;
            }
            RoadService.LinkCheck auto = plugin.roads().check(a, b);
            String reason = auto == RoadService.LinkCheck.OK ? "связи нет, хотя соединить можно" : auto.text;
            String fix = plugin.roads().check(a, b, true) == RoadService.LinkCheck.OK
                    ? " <click:suggest_command:'/road link " + a.shortId() + " " + b.shortId() + "'><green>[соединить]</green></click>"
                    : "";
            Msg.send(player, "<yellow>Разрыв дороги: <white>" + a.shortId() + "</white> — <white>" + b.shortId()
                    + "</white>, " + Msg.fmt(a.distance(b)) + " м <gray>(" + reason + ")"
                    + " <click:suggest_command:'/tp " + a.x() + " " + a.y() + " " + a.z() + "'><aqua>[" + a.x() + " " + a.y()
                    + " " + a.z() + "]</aqua></click>" + fix);
        }
    }

    /** Возврат в основной поток из фонового; после выключения плагина результат просто отбрасывается. */
    private void runSync(Runnable task) {
        if (!plugin.isEnabled()) return;
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (IllegalStateException ignored) {
            // Плагин выключился между проверкой и постановкой задачи (IllegalPluginAccessException).
        }
    }

    /** Таймер основного потока: снятие снимков чанков в пределах бюджета тика. */
    public void tickTerrain() {
        terrain.tick();
    }

    /** Выключение: фоновые расчёты прерываются, их результаты не применяются. */
    public void shutdown() {
        terrain.clear();
        pool.shutdownNow();
    }

    private static double prependTail(Terrain t, List<Vector> pts, double length) {
        if (pts.size() < 2) return 0;
        Vector start = pts.get(0);
        Vector ahead = null;
        for (Vector p : pts) {
            double dx = p.getX() - start.getX(), dz = p.getZ() - start.getZ();
            if (dx * dx + dz * dz >= 4) {
                ahead = p;
                break;
            }
        }
        if (ahead == null) ahead = pts.get(pts.size() - 1);
        double dx = start.getX() - ahead.getX(), dz = start.getZ() - ahead.getZ();
        double len = Math.hypot(dx, dz);
        if (len < 0.5) return 0;
        dx /= len;
        dz /= len;
        List<Vector> tail = new ArrayList<>();
        double y = start.getY();
        int steps = (int) Math.ceil(length);
        for (int i = 1; i <= steps; i++) {
            double x = start.getX() + dx * i, z = start.getZ() + dz * i;
            // За спиной стена или обрыв — хвост обрывается: указатель сквозь стену только сбивает с толку.
            double ny = t.snap(x, z, y, Terrain.STEP_DOWN, Terrain.STEP_UP);
            if (Double.isNaN(ny)) break;
            y = ny;
            tail.add(new Vector(x, y, z));
        }
        java.util.Collections.reverse(tail);
        List<Vector> all = new ArrayList<>(tail);
        all.addAll(pts);
        pts.clear();
        pts.addAll(all);
        double d = 0;
        for (int i = 1; i <= tail.size(); i++) d += pts.get(i).distance(pts.get(i - 1));
        return d;
    }

    /** Радиус поиска прохода по блокам и запас клеток: ~200 тысяч хватает на квартал с подвалами. */
    private static final int WALK_RADIUS_MARGIN = 32;
    private static final int MAX_WALK_RADIUS = 160;
    private static final int WALK_CELLS = 200_000;
    /** Спрыгнуть с 8 блоков — 2.5 сердца; выбирается, только если другого пути почти нет. */
    private static final int MAX_DROP = 8;
    /** Насколько дальше первого найденного маркера искать: другой выход может быть ближе к цели. */
    private static final double WALK_SLACK = 32;
    /** Как часто проверять, не появился ли выход, если сейчас его нет. */
    private static final long NO_EXIT_RETRY_MS = 3000;

    /** Сколько столбцов блоков можно прочитать при проверке проходимости в A* и при прорисовке точек. */
    private static final int WALK_BUDGET = 60_000;
    private static final int POINT_BUDGET = 20_000;

    /** Высота ног игрока на земле: если он в воздухе или в воде — ближайшая земля под ним. */
    private static double startY(Terrain t, Location loc) {
        double y = t.snap(loc.getX(), loc.getZ(), Math.floor(loc.getY() + 0.01), 16, 1);
        return Double.isNaN(y) ? loc.getY() : y;
    }

    /** Участок по бездорожью: шаги по 1 блоку по земле (подъём до 1, спуск до 3 блоков за шаг). */
    private static Vector offroadLeg(Terrain t, List<Vector> pts, Vector from, double bx, double bz) {
        double len = Math.hypot(bx - from.getX(), bz - from.getZ());
        int steps = (int) Math.ceil(len);
        double y = from.getY();
        Vector p = from;
        for (int i = 1; i <= steps; i++) {
            double k = (double) i / steps;
            double x = from.getX() + (bx - from.getX()) * k;
            double z = from.getZ() + (bz - from.getZ()) * k;
            double ny = t.snap(x, z, y, Terrain.STEP_DOWN, Terrain.STEP_UP);
            if (Double.isNaN(ny)) ny = t.ground(x, z, y);
            if (!Double.isNaN(ny)) y = ny;
            p = new Vector(x, y, z);
            addPoint(pts, p);
        }
        return p;
    }

    /**
     * Участок дороги между маркерами: прямая между ними, но каждая точка ставится на землю ({@link Terrain#ground}):
     * сквозь холм — на его поверхность, над низиной — вниз до 2 блоков; мосты и лестницы остаются на месте.
     */
    private static void roadLeg(Terrain t, List<Vector> pts, Vector to) {
        Vector from = pts.get(pts.size() - 1);
        double len = Math.hypot(to.getX() - from.getX(), to.getZ() - from.getZ());
        int steps = (int) Math.ceil(len);
        for (int i = 1; i < steps; i++) {
            double k = (double) i / steps;
            double x = from.getX() + (to.getX() - from.getX()) * k;
            double z = from.getZ() + (to.getZ() - from.getZ()) * k;
            double guess = from.getY() + (to.getY() - from.getY()) * k;
            double y = t.ground(x, z, guess);
            addPoint(pts, new Vector(x, Double.isNaN(y) ? guess : y, z));
        }
        addPoint(pts, to);
    }

    private static void addPoint(List<Vector> pts, Vector v) {
        if (pts.isEmpty() || pts.get(pts.size() - 1).distanceSquared(v) > 0.0001) pts.add(v);
    }

    /** Пересчёт по ходу движения: запускается в фоне, до готовности указатели показывают прежний маршрут. */
    private boolean recalc(Player player, ActiveRoute route) {
        if (route.computing) return true;
        String error = requestCompute(player, route);
        if (error != null) {
            routes.remove(route.playerId);
            clearVisuals(route);
            Msg.send(player, "<red>" + error + " GPS остановлен.");
            return false;
        }
        return true;
    }

    // ---------- Обновление ----------

    public void tick() {
        if (routes.isEmpty()) return;
        for (ActiveRoute r : new ArrayList<>(routes.values())) {
            Player p = Bukkit.getPlayer(r.playerId);
            if (p == null || !p.isOnline()) {
                stop(r.playerId, false);
                continue;
            }
            tickRoute(p, r);
        }
    }

    private void tickRoute(Player player, ActiveRoute r) {
        Settings s = plugin.settings();
        GpsNpc npc = plugin.npcs().get(r.npcId);
        if (npc == null) {
            stop(r.playerId, false);
            Msg.send(player, "<yellow>Цель маршрута удалена, GPS остановлен.");
            return;
        }
        if (!player.getWorld().getName().equals(r.world)) {
            clearVisuals(r);
            if (!r.warnedWorld) {
                Msg.send(player, "<yellow>Маршрут приостановлен: вернитесь в мир <white>" + Msg.esc(r.world) + "</white>.");
                r.warnedWorld = true;
            }
            return;
        }
        if (r.warnedWorld) {
            r.warnedWorld = false;
            r.needsRecalc = true;
        }
        // Уже потерянный из-за расстояния сигнал возвращается на 4 блока ближе границы — чтобы на самой границе
        // маршрут не мигал «потерян / восстановлен» при каждом шаге.
        if (!plugin.hasSignal(player) || tooFarFromRoads(player, r.mapId, r.signalLost ? 4 : 0)) {
            // Нет связи со спутниками: указатели и подсветка цели убираются, маршрут не пересчитывается.
            // Прибытие к NPC всё равно засчитывается — иначе маршрут к NPC внутри такого региона не закончится.
            if (player.getLocation().toVector().distance(new Vector(npc.x(), npc.y(), npc.z())) <= s.arriveDistance) {
                stop(r.playerId, false);
                Msg.send(player, "<green>Вы прибыли к <white>" + Msg.name(npc.displayName()) + "</white>!");
                return;
            }
            if (!r.signalLost) {
                r.signalLost = true;
                clearVisuals(r);
                Msg.send(player, s.signalLost);
            }
            Msg.actionBar(player, s.signalActionBar);
            return;
        }
        if (r.signalLost) {
            // Сигнал вернулся: маршрут строится заново от того места, где игрок вышел из региона.
            r.signalLost = false;
            r.needsRecalc = true;
            Msg.send(player, s.signalRestored);
        }
        if (r.needsRecalc && !recalc(player, r)) return;

        Vector pos = player.getLocation().toVector();
        Vector npcPos = new Vector(npc.x(), npc.y(), npc.z());
        double toNpc = pos.distance(npcPos);
        if (toNpc <= s.arriveDistance) {
            stop(r.playerId, false);
            DisplayLibVisuals dl = plugin.displayLib();
            if (dl != null && dl.ready()) dl.arrive(player, new Location(player.getWorld(), npc.x(), npc.y() + 1.2, npc.z()));
            Msg.send(player, "<green>Вы прибыли к <white>" + Msg.name(npc.displayName()) + "</white>!");
            return;
        }

        if (r.noExit) {
            // Дверь могли открыть, а игрок — выйти сам: проверяем снова, но не каждый тик.
            if (System.currentTimeMillis() - r.lastRecalc >= NO_EXIT_RETRY_MS && !recalc(player, r)) return;
            Msg.actionBar(player, s.signalNoExitBar);
            return;
        }

        if (!r.ready) {
            // Первый расчёт ещё идёт в фоне — указателей пока нет.
            Msg.actionBar(player, "<green>GPS</green> <gray>→</gray> <white>" + Msg.name(npc.displayName())
                    + "</white> <gray>| прокладываю маршрут…");
            return;
        }

        boolean moved = r.lastPosition == null || r.lastPosition.distanceSquared(pos) > 0.09;
        if (moved) {
            double[] pr = r.project(pos);
            r.progress = pr[0];
            r.lastPosition = pos;
            if (pr[1] > s.recalcDistance && System.currentTimeMillis() - r.lastRecalc >= s.recalcCooldownMs) {
                // Новый маршрут придёт из фона; до тех пор указатели остаются на прежнем.
                if (!recalc(player, r)) return;
            }
        }
        updatePointers(player, r);
        updateNpcHighlight(player, r, npc, toNpc);
        Msg.actionBar(player, "<green>GPS</green> <gray>→</gray> <white>" + Msg.name(npc.displayName())
                + "</white> <gray>|</gray> <yellow>" + Math.round(r.remaining()) + " м</yellow>");
    }

    private void updatePointers(Player player, ActiveRoute r) {
        Settings s = plugin.settings();
        World world = player.getWorld();
        double sp = s.pointerSpacing;
        double total = r.totalLength();
        // Окно указателей: один — за спиной игрока (последний пройденный узел), дальше — вперёд по маршруту.
        // С дальнего конца убран один, чтобы общее число не выросло; у самого NPC указатель не ставится
        // (там своя подсветка цели).
        int kStart = Math.max(0, (int) Math.floor(r.progress / sp));
        int kEnd = Math.min((int) Math.floor((r.progress + s.pointerMaxDistance) / sp) - 1,
                (int) Math.floor(total / sp) - 1);

        Iterator<Map.Entry<Integer, PointerHandle>> it = r.pointers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, PointerHandle> e = it.next();
            int k = e.getKey();
            boolean keep = k >= kStart && k <= kEnd;
            if (!keep || !e.getValue().isValid()) {
                e.getValue().remove();
                r.pointerPos.remove(k);
                it.remove();
            }
        }
        Terrain terrain = new Terrain(world, 4096);
        for (int k = kStart; k <= kEnd; k++) {
            if (r.pointers.containsKey(k)) continue;
            Vector v = r.pointAt(k * sp);
            if (v == null) continue;
            // Указатель — на pointer.height над настоящей поверхностью (полублок, ступенька, ковёр);
            // если точка маршрута внутри блоков — переносится в ближайшее свободное место рядом.
            Vector spot = pointerAt(terrain, v, s.pointerHeight);
            Vector next = r.pointAt(Math.min((k + 1) * sp, total));
            if (next != null) next = pointerAt(terrain, next, s.pointerHeight);
            PointerHandle e = takeSpare(r, spot);
            if (e == null) {
                e = plugin.visuals().spawnPointer(player,
                        new Location(world, spot.getX(), spot.getY(), spot.getZ()), false, next);
            }
            if (e != null) {
                r.pointers.put(k, e);
                r.pointerPos.put(k, spot);
            }
        }
        // Указатели прошлого расчёта, которым не нашлось места в новом маршруте.
        for (ActiveRoute.Spare sp2 : r.spare) sp2.handle().remove();
        r.spare.clear();
    }

    /** Центр указателя для точки маршрута: над поверхностью, вне блоков и не впритык к стенкам. */
    private static Vector pointerAt(Terrain t, Vector routePoint, double height) {
        Vector spot = t.pointerSpot(routePoint.getX(), routePoint.getY(), routePoint.getZ());
        spot.setY(spot.getY() + height);
        return t.awayFromWalls(spot, POINTER_RADIUS);
    }

    /** Примерный радиус указателя (шар Ока Края / снаряд шалкера) — на столько он держится от стенок. */
    private static final double POINTER_RADIUS = 0.35;

    /**
     * Подсветка цели эффектом свечения (контур), а не частицами — видна даже с отключёнными частицами.
     * Свечение сущности NPC отправляется пакетом только этому игроку; остальные его не видят.
     * Сервер может перезаписать флаги сущности, поэтому пакет повторяется при каждом обновлении маршрута.
     * Если сущность NPC не найдена, над точкой NPC висит светящийся указатель.
     */
    private void updateNpcHighlight(Player player, ActiveRoute r, GpsNpc npc, double distance) {
        Settings s = plugin.settings();
        if (!s.npcGlow || distance > s.npcHighlightDistance) {
            stopNpcHighlight(player, r);
            return;
        }
        Entity target = plugin.packets().isAvailable() ? findNpcEntity(npc, r) : null;
        DisplayLibVisuals dl = plugin.displayLib();
        if (dl != null && dl.ready()) {
            // DisplayLib: золотая спираль вокруг NPC всегда + свечение самой сущности, если она найдена.
            if (target != null) plugin.packets().sendFlags(player, target, true);
            if (r.npcMarker == null || !r.npcMarker.isValid()) {
                r.npcMarker = dl.target(player, new Location(player.getWorld(), npc.x(), npc.y() + 0.1, npc.z()));
            }
            return;
        }
        if (target != null) {
            if (r.npcMarker != null) {
                r.npcMarker.remove();
                r.npcMarker = null;
            }
            plugin.packets().sendFlags(player, target, true);
            return;
        }
        if (r.npcMarker == null || !r.npcMarker.isValid()) {
            r.npcMarker = plugin.visuals().spawnPointer(player,
                    new Location(player.getWorld(), npc.x(), npc.y() + 2.3, npc.z()), true);
        }
    }

    private void stopNpcHighlight(Player player, ActiveRoute r) {
        if (r.glowEntity != null) {
            Entity e = Bukkit.getEntity(r.glowEntity);
            if (e != null && player != null) plugin.packets().sendFlags(player, e, false);
            r.glowEntity = null;
        }
        if (r.npcMarker != null) {
            r.npcMarker.remove();
            r.npcMarker = null;
        }
    }

    /**
     * Сущность NPC: привязанная командой /gpsnpc bind, иначе ближайшая живая сущность (или NPC Citizens)
     * в 1.5 блоках от точки NPC. Поиск выполняется не чаще раза в 2 секунды.
     */
    private Entity findNpcEntity(GpsNpc npc, ActiveRoute r) {
        if (npc.entityUuid() != null) {
            Entity bound = Bukkit.getEntity(npc.entityUuid());
            if (bound != null && bound.isValid()) {
                r.glowEntity = bound.getUniqueId();
                return bound;
            }
        }
        World w = Bukkit.getWorld(npc.world());
        if (w == null) return null;
        Location npcLoc = npc.location(w);
        if (r.glowEntity != null) {
            Entity e = Bukkit.getEntity(r.glowEntity);
            if (e != null && e.isValid() && e.getWorld().equals(w) && e.getLocation().distanceSquared(npcLoc) <= 9) return e;
            r.glowEntity = null;
        }
        long now = System.currentTimeMillis();
        if (now - r.lastEntityLookup < 2000) return null;
        r.lastEntityLookup = now;
        if (!w.isChunkLoaded(npcLoc.getBlockX() >> 4, npcLoc.getBlockZ() >> 4)) return null;
        Entity best = null;
        double bestD = Double.MAX_VALUE;
        for (Entity e : w.getNearbyEntities(npcLoc, 1.5, 2.5, 1.5)) {
            if (plugin.visuals().isVisual(e)) continue;
            boolean citizens = e.hasMetadata("NPC");
            if (e instanceof Player && !citizens) continue;
            if (!(e instanceof LivingEntity) && !citizens) continue;
            double d = e.getLocation().distanceSquared(npcLoc);
            if (d < bestD) {
                bestD = d;
                best = e;
            }
        }
        if (best != null) r.glowEntity = best.getUniqueId();
        return best;
    }

    /** Клиент сам удалил все сущности (смерть/возрождение, смена мира) — указатели нужно создать заново. */
    public void resetClient(Player player) {
        ActiveRoute r = routes.get(player.getUniqueId());
        if (r == null) return;
        for (PointerHandle h : r.pointers.values()) h.forget();
        r.pointers.clear();
        r.pointerPos.clear();
        for (ActiveRoute.Spare sp : r.spare) sp.handle().forget();
        r.spare.clear();
        if (r.npcMarker != null) {
            r.npcMarker.forget();
            r.npcMarker = null;
        }
        r.glowEntity = null;
        r.lastEntityLookup = 0;
    }

    /** Перед пересчётом: живые указатели откладываются, чтобы новый маршрут мог забрать совпадающие. */
    private static void releasePointers(ActiveRoute r) {
        for (ActiveRoute.Spare sp : r.spare) sp.handle().remove();
        r.spare.clear();
        for (Map.Entry<Integer, PointerHandle> e : r.pointers.entrySet()) {
            Vector pos = r.pointerPos.get(e.getKey());
            if (pos != null && e.getValue().isValid()) r.spare.add(new ActiveRoute.Spare(pos, e.getValue()));
            else e.getValue().remove();
        }
        r.pointers.clear();
        r.pointerPos.clear();
    }

    /** Отложенный указатель не дальше 0.6 блока от нужного места (или null). */
    private static PointerHandle takeSpare(ActiveRoute r, Vector spot) {
        int best = -1;
        double bestD = 0.36;
        for (int i = 0; i < r.spare.size(); i++) {
            double d = r.spare.get(i).pos().distanceSquared(spot);
            if (d <= bestD) {
                bestD = d;
                best = i;
            }
        }
        if (best < 0) return null;
        PointerHandle h = r.spare.remove(best).handle();
        return h.isValid() ? h : null;
    }

    private void clearVisuals(ActiveRoute r) {
        for (PointerHandle h : r.pointers.values()) h.remove();
        r.pointers.clear();
        r.pointerPos.clear();
        for (ActiveRoute.Spare sp : r.spare) sp.handle().remove();
        r.spare.clear();
        stopNpcHighlight(Bukkit.getPlayer(r.playerId), r);
    }
}
