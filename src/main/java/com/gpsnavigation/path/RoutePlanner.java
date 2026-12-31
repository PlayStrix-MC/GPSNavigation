package com.gpsnavigation.path;

import com.gpsnavigation.model.DeadZone;
import com.gpsnavigation.model.RoadMarker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;

/**
 * Единый A* от игрока до NPC.
 * <p>
 * Вершины графа:
 * <ul>
 *   <li>старт — позиция игрока;</li>
 *   <li>узлы обхода — вершины контуров мёртвых зон, отодвинутые наружу на 1.5 блока;</li>
 *   <li>маркеры дорог.</li>
 * </ul>
 * Рёбра:
 * <ul>
 *   <li>по бездорожью (только от старта и между узлами обхода, к маркеру или узлу обхода) — прямая,
 *       не пересекающая ни одну мёртвую зону; стоимость = длина × штраф бездорожья;</li>
 *   <li>по дороге (маркер → соседний маркер) — связь, не проходящая через мёртвую зону; стоимость = длина.</li>
 * </ul>
 * Если задан {@link Walker}, участок по бездорожью допускается, только если по нему можно пройти ногами
 * (без стен и обрывов), а выход на маркер — если дошли до его высоты.
 * Сойти с дороги обратно на бездорожье нельзя. Так A* одним поиском выбирает сторону обхода зоны,
 * точку входа на дорогу и путь по дороге — с наименьшей общей стоимостью.
 * <p>
 * Работает только со снимками ({@link RoadGraph}, неизменяемые {@link DeadZone}), поэтому {@link #find}
 * можно вызывать вне основного потока. Конструктор дешёвый и вызывается в основном потоке: после него
 * известны {@link #entries()} — маркеры, на которые можно выйти.
 * <p>
 * Основной способ — {@link #roads} + поиск прохода по блокам ({@code WalkFinder}); {@link #find} с прямыми участками
 * нужен, когда рядом незагруженные чанки или дорога дальше радиуса поиска по блокам.
 */
public final class RoutePlanner {

    private static final double OFFSET = 1.5;
    private static final int MAX_CONTOUR_NODES = 800;
    private static final int FAR_CANDIDATES = 24;

    /** Проход по прямой по рельефу: высота в конце пути или NaN, если пройти нельзя. */
    public interface Walker {
        double walk(double ax, double ay, double az, double bx, double bz);
    }

    /** Результат: точки бездорожья (без старта) и маркеры дороги по порядку. */
    public static final class Result {
        public final List<double[]> offroad;
        public final List<RoadMarker> markers;

        Result(List<double[]> offroad, List<RoadMarker> markers) {
            this.offroad = offroad;
            this.markers = markers;
        }
    }

    private final RoadGraph graph;
    private final String world;
    /** Все зоны карты: маркеры и связи внутри них запрещены всегда. */
    private final List<DeadZone> allZones;
    /** Зоны для обхода по бездорожью (пусто, если игрок уже внутри зоны). */
    private final List<DeadZone> zones;
    private final double sx;
    private final double sy;
    private final double sz;
    private final double penalty;
    private final double startY;
    private final List<double[]> contour = new ArrayList<>();
    private final List<RoadMarker> entries = new ArrayList<>();

    public RoutePlanner(RoadGraph graph, List<DeadZone> mapZones, String world,
                        double sx, double sy, double sz, double startRadius, double offroadPenalty, double startY) {
        this.graph = graph;
        this.world = world;
        this.allZones = List.copyOf(mapZones);
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
        this.penalty = offroadPenalty;
        this.startY = startY;
        boolean inside = false;
        for (DeadZone z : allZones) {
            if (z.contains(sx, sz)) inside = true;
        }
        // Игрок уже внутри зоны — обход не строим, просто выводим к ближайшей дороге.
        this.zones = inside ? List.of() : allZones;
        for (DeadZone z : this.zones) addContour(z);
        if (contour.size() > MAX_CONTOUR_NODES) contour.subList(MAX_CONTOUR_NODES, contour.size()).clear();
        collectEntries(startRadius);
    }

    /** Маркеры, на которые можно выйти с бездорожья (в том числе прямо от игрока). */
    public List<RoadMarker> entries() {
        return Collections.unmodifiableList(entries);
    }

    /** Узлы обхода мёртвых зон: {x, z}. */
    public List<double[]> contour() {
        return Collections.unmodifiableList(contour);
    }

    // ---------- Подготовка ----------

    private void addContour(DeadZone z) {
        List<double[]> poly = z.polygon();
        int n = poly.size();
        if (n < 3) return;
        for (int i = 0; i < n; i++) {
            double[] v = poly.get(i);
            double[] p = poly.get((i - 1 + n) % n);
            double[] q = poly.get((i + 1) % n);
            double ax = v[0] - p[0], az = v[1] - p[1];
            double bx = v[0] - q[0], bz = v[1] - q[1];
            double la = Math.hypot(ax, az), lb = Math.hypot(bx, bz);
            if (la < 1e-6 || lb < 1e-6) continue;
            double dx = ax / la + bx / lb;
            double dz = az / la + bz / lb;
            double l = Math.hypot(dx, dz);
            if (l < 1e-6) {
                dx = -(q[1] - p[1]);
                dz = q[0] - p[0];
                l = Math.hypot(dx, dz);
                if (l < 1e-6) continue;
            }
            dx /= l;
            dz /= l;
            double[] out = {v[0] + dx * OFFSET, v[1] + dz * OFFSET};
            if (insideAny(out[0], out[1])) out = new double[]{v[0] - dx * OFFSET, v[1] - dz * OFFSET};
            if (!insideAny(out[0], out[1])) contour.add(out);
        }
    }

    /** Маркеры, на которые можно выйти с бездорожья: рядом с игроком, рядом с узлами обхода и ближайшие на карте. */
    private void collectEntries(double startRadius) {
        Set<RoadMarker> set = new LinkedHashSet<>();
        for (RoadMarker m : graph.nearby(world, sx, sy, sz, startRadius)) {
            if (!blocked(m)) set.add(m);
        }
        for (double[] c : contour) {
            for (RoadMarker m : graph.nearbyColumn(world, c[0], c[1], startRadius)) {
                if (!blocked(m)) set.add(m);
            }
        }
        List<RoadMarker> far = new ArrayList<>();
        for (RoadMarker m : graph.all()) {
            if (m.world().equals(world) && !blocked(m)) far.add(m);
        }
        far.sort(java.util.Comparator.comparingDouble(m -> m.distanceSq(sx, sy, sz)));
        set.addAll(far.subList(0, Math.min(FAR_CANDIDATES, far.size())));
        entries.addAll(set);
    }

    /** Маркер внутри мёртвой зоны карты. */
    public boolean blocked(RoadMarker m) {
        for (DeadZone z : allZones) {
            if (z.contains(m.cx(), m.cz())) return true;
        }
        return false;
    }

    private boolean segmentBlocked(RoadMarker a, RoadMarker b) {
        for (DeadZone z : allZones) {
            if (z.intersectsSegment(a.cx(), a.cz(), b.cx(), b.cz())) return true;
        }
        return false;
    }

    private boolean insideAny(double x, double z) {
        for (DeadZone dz : zones) {
            if (dz.contains(x, z)) return true;
        }
        return false;
    }

    private boolean clear(double ax, double az, double bx, double bz) {
        for (DeadZone dz : zones) {
            if (dz.intersectsSegment(ax, az, bx, bz)) return false;
        }
        return true;
    }

    /** Нельзя ходить по бездорожью: точка в мёртвой зоне (если игрок сам не стоит внутри зоны). */
    public boolean offroadForbidden(double x, double z) {
        return insideAny(x, z);
    }

    // ---------- Дороги до цели ----------

    /** Кратчайшие пути по дорогам до цели сразу от всех маркеров, связанных с ней. */
    public static final class Roads {
        private final Map<RoadMarker, Double> distance = new HashMap<>();
        private final Map<RoadMarker, RoadMarker> next = new HashMap<>();

        public boolean reaches(RoadMarker m) {
            return distance.containsKey(m);
        }

        /** Маркеры от m до цели включительно. */
        public List<RoadMarker> from(RoadMarker m) {
            List<RoadMarker> out = new ArrayList<>();
            for (RoadMarker c = m; c != null; c = next.get(c)) out.add(c);
            return out;
        }
    }

    /** Связи двусторонние, поэтому поиск идёт от цели: одного прохода хватает на все возможные выходы на дорогу. */
    public Roads roads(RoadMarker goal) {
        Roads r = new Roads();
        if (goal == null || !goal.mapId().equals(graph.mapId()) || blocked(goal)) return r;
        record Item(RoadMarker marker, double cost) {}
        PriorityQueue<Item> open = new PriorityQueue<>((a, b) -> Double.compare(a.cost, b.cost));
        r.distance.put(goal, 0.0);
        open.add(new Item(goal, 0));
        while (!open.isEmpty()) {
            Item it = open.poll();
            if (it.cost > r.distance.get(it.marker)) continue;
            for (UUID id : it.marker.neighbors()) {
                RoadMarker m = graph.get(id);
                if (m == null) continue;
                double c = it.cost + it.marker.distance(m);
                if (c >= r.distance.getOrDefault(m, Double.POSITIVE_INFINITY)) continue;
                if (blocked(m) || segmentBlocked(it.marker, m)) continue;
                r.distance.put(m, c);
                r.next.put(m, it.marker);
                open.add(new Item(m, c));
            }
        }
        return r;
    }

    /** Разрыв дороги: две метки, между которыми не хватает связи (from — со стороны игрока). */
    public record Gap(RoadMarker from, RoadMarker to) {}

    /**
     * Где разорвана дорога от игрока до цели — по порядку от игрока. Ищется путь, которому не хватает самых коротких
     * связей: езда по дороге почти бесплатна, прыжок между метками стоит квадрат расстояния.
     * Перебирает все пары меток, поэтому вызывается только когда маршрута нет, и вне основного потока.
     */
    public List<Gap> gaps(RoadMarker goal) {
        List<RoadMarker> all = new ArrayList<>();
        for (RoadMarker m : graph.all()) if (m.world().equals(world) && !blocked(m)) all.add(m);
        int n = all.size(), at = all.indexOf(goal);
        if (at < 0) return List.of();
        double[] cost = new double[n];
        int[] next = new int[n];
        boolean[] done = new boolean[n];
        java.util.Arrays.fill(cost, Double.POSITIVE_INFINITY);
        java.util.Arrays.fill(next, -1);
        cost[at] = 0;
        for (int step = 0; step < n; step++) {
            int cur = -1;
            for (int i = 0; i < n; i++) if (!done[i] && (cur < 0 || cost[i] < cost[cur])) cur = i;
            done[cur] = true;
            RoadMarker c = all.get(cur);
            for (int i = 0; i < n; i++) {
                if (done[i]) continue;
                double d = c.distance(all.get(i));
                double total = cost[cur] + (linked(c, all.get(i)) ? d * 0.001 : d * d);
                if (total < cost[i]) {
                    cost[i] = total;
                    next[i] = cur;
                }
            }
        }
        int best = -1;
        double bestCost = Double.POSITIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            double c = cost[i] + all.get(i).distanceSq(sx, sy, sz);
            if (c < bestCost) {
                bestCost = c;
                best = i;
            }
        }
        List<Gap> out = new ArrayList<>();
        for (int i = best; next[i] >= 0; i = next[i]) {
            RoadMarker a = all.get(i), b = all.get(next[i]);
            if (!linked(a, b)) out.add(new Gap(a, b));
        }
        return out;
    }

    private boolean linked(RoadMarker a, RoadMarker b) {
        return a.neighbors().contains(b.uuid()) && !segmentBlocked(a, b);
    }

    /** Лучший выход на дорогу: путь пешком (со штрафом бездорожья) плюс дорога до цели; null — выходов нет. */
    public RoadMarker bestEntry(Roads roads, Map<RoadMarker, Double> walkCosts) {
        RoadMarker best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        for (Map.Entry<RoadMarker, Double> e : walkCosts.entrySet()) {
            Double road = roads.distance.get(e.getKey());
            if (road == null) continue;
            double c = e.getValue() * penalty + road;
            if (c < bestCost) {
                bestCost = c;
                best = e.getKey();
            }
        }
        return best;
    }

    // ---------- A* ----------

    /*
     * Ключи вершин: "S" — старт, "C<i>" — узел обхода, UUID маркера — маркер.
     */
    private static final class Node implements Comparable<Node> {
        final String key;
        final double f;

        Node(String key, double f) {
            this.key = key;
            this.f = f;
        }

        @Override
        public int compareTo(Node o) {
            return Double.compare(f, o.f);
        }
    }

    /**
     * @param goal        маркер цели из этого же снимка ({@link RoadGraph#get})
     * @param walker      проверка проходимости по рельефу или null — без проверки
     */
    public Result find(RoadMarker goal, Walker walker) {
        if (goal == null || !goal.mapId().equals(graph.mapId())) return null;
        if (blocked(goal)) return null;

        Map<String, Double> g = new HashMap<>();
        Map<String, String> parent = new HashMap<>();
        Map<String, Double> nodeY = new HashMap<>();
        Set<String> closed = new HashSet<>();
        PriorityQueue<Node> open = new PriorityQueue<>();
        g.put("S", 0.0);
        open.add(new Node("S", h(sx, sy, sz, goal)));

        while (!open.isEmpty()) {
            Node node = open.poll();
            if (!closed.add(node.key)) continue;
            double base = g.get(node.key);

            if (node.key.equals("S") || node.key.charAt(0) == 'C') {
                double[] from = node.key.equals("S") ? new double[]{sx, sz} : contour.get(Integer.parseInt(node.key.substring(1)));
                boolean isStart = node.key.equals("S");
                double fromY = isStart ? startY : nodeY.getOrDefault(node.key, startY);
                // Бездорожье → узлы обхода
                for (int i = 0; i < contour.size(); i++) {
                    String k = "C" + i;
                    if (closed.contains(k)) continue;
                    double[] c = contour.get(i);
                    double d = Math.hypot(c[0] - from[0], c[1] - from[1]);
                    double ng = base + d * penalty;
                    if (ng >= g.getOrDefault(k, Double.POSITIVE_INFINITY)) continue;
                    if (!clear(from[0], from[1], c[0], c[1])) continue;
                    double ey = fromY;
                    if (walker != null) {
                        ey = walker.walk(from[0], fromY, from[1], c[0], c[1]);
                        if (Double.isNaN(ey)) continue;
                    }
                    nodeY.put(k, ey);
                    g.put(k, ng);
                    parent.put(k, node.key);
                    open.add(new Node(k, ng + h(c[0], ey, c[1], goal)));
                }
                // Бездорожье → выход на дорогу
                for (RoadMarker m : entries) {
                    String k = m.uuid().toString();
                    if (closed.contains(k)) continue;
                    double dx = m.cx() - from[0], dz = m.cz() - from[1], dy = m.y() - fromY;
                    double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    double ng = base + d * penalty;
                    if (ng >= g.getOrDefault(k, Double.POSITIVE_INFINITY)) continue;
                    if (!clear(from[0], from[1], m.cx(), m.cz())) continue;
                    if (walker != null) {
                        double ey = walker.walk(from[0], fromY, from[1], m.cx(), m.cz());
                        if (Double.isNaN(ey) || Math.abs(ey - m.y()) > 1.5) continue;
                    }
                    g.put(k, ng);
                    parent.put(k, node.key);
                    open.add(new Node(k, ng + m.distance(goal)));
                }
                continue;
            }

            RoadMarker current = graph.get(UUID.fromString(node.key));
            if (current == null) continue;
            if (current == goal) return build(node.key, parent);
            for (UUID nid : current.neighbors()) {
                String k = nid.toString();
                if (closed.contains(k)) continue;
                RoadMarker next = graph.get(nid);
                if (next == null) continue; // маркер другой карты или удалён
                if (blocked(next) || segmentBlocked(current, next)) continue;
                double ng = base + current.distance(next);
                if (ng < g.getOrDefault(k, Double.POSITIVE_INFINITY)) {
                    g.put(k, ng);
                    parent.put(k, node.key);
                    open.add(new Node(k, ng + next.distance(goal)));
                }
            }
        }
        return null;
    }

    private static double h(double x, double y, double z, RoadMarker goal) {
        double dx = goal.cx() - x, dy = goal.cy() - y, dz = goal.cz() - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private Result build(String last, Map<String, String> parent) {
        List<String> keys = new ArrayList<>();
        for (String k = last; k != null; k = parent.get(k)) keys.add(k);
        Collections.reverse(keys);
        List<double[]> offroad = new ArrayList<>();
        List<RoadMarker> markers = new ArrayList<>();
        for (String k : keys) {
            if (k.equals("S")) continue;
            if (k.charAt(0) == 'C') offroad.add(contour.get(Integer.parseInt(k.substring(1))));
            else markers.add(graph.get(UUID.fromString(k)));
        }
        return new Result(offroad, markers);
    }
}
