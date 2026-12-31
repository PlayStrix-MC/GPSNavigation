package com.gpsnavigation.route;

import com.gpsnavigation.model.RoadMarker;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Поиск прохода от игрока к дороге по блокам — как игрок идёт на самом деле: через двери, по стремянкам и ступеням,
 * вплавь, со спуском не выше заданного. Сквозь стены не ходит, поэтому из закрытого помещения не находит ничего.
 * <p>
 * Алгоритм Дейкстры от игрока: за один проход известны расстояния сразу до всех маркеров рядом, а какой из них
 * выгоднее с учётом дороги, решает {@link com.gpsnavigation.path.RoutePlanner}. Работает только со снимками.
 */
public final class WalkFinder {

    /** Запрещённые столбцы (мёртвые зоны). */
    public interface Forbidden {
        boolean test(int x, int z);
    }

    private static final int NONE = Integer.MIN_VALUE;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** На сколько клеток вперёд путь пробуют спрямить. */
    private static final int LOOK_AHEAD = 32;

    private final Terrain.BlockSource blocks;
    private final Forbidden forbidden;
    private final int radius;
    private final int maxDrop;
    private final int budget;
    private final Map<Long, Boolean> forbiddenCache = new HashMap<>();

    private int originX;
    private int originZ;
    private boolean unloaded;
    private boolean limited;
    private boolean exhausted;

    private final Map<Long, Double> cost = new HashMap<>();
    private final Map<Long, Long> parent = new HashMap<>();
    private final Map<RoadMarker, Long> reached = new LinkedHashMap<>();

    public WalkFinder(Terrain.BlockSource blocks, Forbidden forbidden, int radius, int maxDrop, int budget) {
        this.blocks = blocks;
        this.forbidden = forbidden;
        this.radius = radius;
        this.maxDrop = maxDrop;
        this.budget = budget;
    }

    /** Поиск упёрся в незагруженные чанки: есть ли проход дальше, неизвестно. */
    public boolean unloaded() { return unloaded; }
    /** Поиск дошёл до границы радиуса. */
    public boolean limited() { return limited; }
    /** Кончился запас клеток. */
    public boolean exhausted() { return exhausted; }

    /** Маркеры, до которых можно дойти, и стоимость пути до них. */
    public Map<RoadMarker, Double> costs() {
        Map<RoadMarker, Double> out = new LinkedHashMap<>();
        reached.forEach((m, k) -> out.put(m, cost.get(k)));
        return out;
    }

    // ---------- Блоки ----------

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y + 2048 & 0xFFF);
    }

    private static int kx(long k) { return (int) (k >> 38); }
    private static int kz(long k) { return (int) (k << 26 >> 38); }
    private static int ky(long k) { return (int) (k & 0xFFF) - 2048; }

    private int kind(int x, int y, int z) {
        int k = blocks.kind(x, y, z);
        if (k == BlockKind.UNKNOWN) unloaded = true;
        return k;
    }

    private static boolean passes(int kind) {
        return kind == BlockKind.AIR || kind == BlockKind.CLIMB || kind == BlockKind.WATER
                || kind == BlockKind.OPEN || kind == BlockKind.HATCH;
    }

    /** Ноги и голова помещаются. */
    private boolean body(int x, int y, int z) {
        return y > blocks.minHeight() && passes(kind(x, y, z)) && passes(kind(x, y + 1, z));
    }

    /** Игрок здесь не падает: стоит на блоке, держится за стремянку или плывёт. */
    private boolean support(int x, int y, int z) {
        int k = kind(x, y, z);
        if (k == BlockKind.CLIMB || k == BlockKind.WATER || k == BlockKind.HATCH) return true;
        int below = kind(x, y - 1, z);
        return below == BlockKind.FULL || below == BlockKind.TALL || below == BlockKind.LOW
                || below == BlockKind.HATCH || below == BlockKind.CLIMB;
    }

    private boolean stand(int x, int y, int z) {
        return body(x, y, z) && support(x, y, z);
    }

    private boolean allowed(int x, int z) {
        return !forbiddenCache.computeIfAbsent(key(x, 0, z), k -> forbidden.test(x, z));
    }

    /** Где игрок окажется, если упадёт из клетки y вниз (не дальше drop), или NONE. */
    private int fall(int x, int y, int z, int drop) {
        for (int d = 1; d <= drop; d++) {
            if (y - d <= blocks.minHeight() || !passes(kind(x, y - d, z))) return NONE;
            if (support(x, y - d, z)) return y - d;
        }
        return NONE;
    }

    /** Шаг в соседний столбец: прямо, на блок вверх или вниз не больше drop. Возвращает новую высоту или NONE. */
    private int side(int x, int y, int z, int nx, int nz, int drop) {
        if (!allowed(nx, nz)) return NONE;
        if (body(nx, y, nz)) return support(nx, y, nz) ? y : fall(nx, y, nz, drop);
        int step = kind(nx, y, nz);
        if (step != BlockKind.FULL && step != BlockKind.LOW) return NONE;
        if (!body(nx, y + 1, nz)) return NONE;
        // Для прыжка на целый блок нужно место над головой, по ступеням игрок поднимается без прыжка.
        return step == BlockKind.LOW || passes(kind(x, y + 2, z)) ? y + 1 : NONE;
    }

    /** Наискосок — только по ровному и если оба соседа свободны: между двумя углами стен не протиснуться. */
    private boolean diagonal(int x, int y, int z, int dx, int dz) {
        return allowed(x + dx, z + dz) && allowed(x + dx, z) && allowed(x, z + dz)
                && stand(x + dx, y, z + dz) && body(x + dx, y, z) && body(x, y, z + dz);
    }

    // ---------- Поиск ----------

    /**
     * Клетка, в которой стоит игрок, или null. Игрок может стоять на краю блока (центр уже над пустотой) или на
     * полублоке (ноги внутри клетки блока), поэтому проверяются и соседние клетки под его ногами.
     */
    public int[] startCell(double x, double y, double z, double groundY) {
        int fy = (int) Math.floor(y + 0.01);
        for (double[] o : new double[][]{{0, 0}, {0.3, 0}, {-0.3, 0}, {0, 0.3}, {0, -0.3},
                {0.3, 0.3}, {0.3, -0.3}, {-0.3, 0.3}, {-0.3, -0.3}}) {
            int bx = (int) Math.floor(x + o[0]), bz = (int) Math.floor(z + o[1]);
            for (int up = 0; up <= 1; up++) {
                if (stand(bx, fy + up, bz)) return new int[]{bx, fy + up, bz};
            }
        }
        // В прыжке или в полёте — земля под игроком.
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z), gy = (int) Math.floor(groundY + 0.01);
        return stand(bx, gy, bz) ? new int[]{bx, gy, bz} : null;
    }

    /**
     * @param slack после первого найденного маркера искать ещё на столько же дальше: ближайший маркер не всегда лучший
     */
    public void search(int[] start, Collection<RoadMarker> markers, double slack) {
        originX = start[0];
        originZ = start[2];
        Map<Long, List<RoadMarker>> goals = new HashMap<>();
        boolean before = unloaded;
        int left = 0;
        for (RoadMarker m : markers) if (addGoal(goals, m)) left++;
        unloaded = before; // далёкий незагруженный маркер ещё не значит, что поиск до него дошёл

        record Item(long key, double cost) {}
        PriorityQueue<Item> open = new PriorityQueue<>((a, b) -> Double.compare(a.cost, b.cost));
        long s = key(start[0], start[1], start[2]);
        cost.put(s, 0.0);
        open.add(new Item(s, 0));
        double stop = Double.POSITIVE_INFINITY;
        int visited = 0;
        while (!open.isEmpty()) {
            Item it = open.poll();
            if (it.cost > cost.get(it.key)) continue;
            if (it.cost > stop) return;
            if (++visited > budget) {
                exhausted = true;
                return;
            }
            List<RoadMarker> here = goals.get(it.key);
            if (here != null) {
                for (RoadMarker m : here) if (reached.putIfAbsent(m, it.key) == null) left--;
                if (stop == Double.POSITIVE_INFINITY) stop = it.cost + slack;
                if (left == 0) return;
            }
            int x = kx(it.key), y = ky(it.key), z = kz(it.key);
            for (int[] d : SIDES) {
                int nx = x + d[0], nz = z + d[1];
                if (outside(nx, nz)) continue;
                int ny = side(x, y, z, nx, nz, maxDrop);
                if (ny == NONE) continue;
                double c = 1 + (ny > y ? 0.5 : fallCost(y - ny));
                if (blocks.kind(nx, ny, nz) == BlockKind.WATER) c += 1;
                double total = it.cost + c;
                long k = key(nx, ny, nz);
                if (relax(it.key, k, total)) open.add(new Item(k, total));
            }
            for (int dx = -1; dx <= 1; dx += 2) {
                for (int dz = -1; dz <= 1; dz += 2) {
                    if (outside(x + dx, z + dz) || !diagonal(x, y, z, dx, dz)) continue;
                    double total = it.cost + 1.4143;
                    if (blocks.kind(x + dx, y, z + dz) == BlockKind.WATER) total += 1;
                    long k = key(x + dx, y, z + dz);
                    if (relax(it.key, k, total)) open.add(new Item(k, total));
                }
            }
            int own = kind(x, y, z);
            if ((own == BlockKind.CLIMB || own == BlockKind.WATER || own == BlockKind.HATCH) && stand(x, y + 1, z)) {
                long k = key(x, y + 1, z);
                if (relax(it.key, k, it.cost + 1.2)) open.add(new Item(k, it.cost + 1.2));
            }
            int down = fall(x, y, z, maxDrop);
            if (down != NONE) {
                long k = key(x, down, z);
                double total = it.cost + 1 + fallCost(y - down);
                if (relax(it.key, k, total)) open.add(new Item(k, total));
            }
        }
    }

    private boolean outside(int x, int z) {
        if (Math.abs(x - originX) <= radius && Math.abs(z - originZ) <= radius) return false;
        limited = true;
        return true;
    }

    /** Прыжок с уроном выбирается, только если другого пути почти нет. */
    private static double fallCost(int h) {
        return h <= Terrain.STEP_DOWN ? h * 0.2 : h * 10.0;
    }

    private boolean relax(long from, long to, double c) {
        Double old = cost.get(to);
        if (old != null && old <= c) return false;
        cost.put(to, c);
        parent.put(to, from);
        return true;
    }

    /** Клетки, из которых маркер считается достигнутым: его столбец, а если там не встать — соседние. */
    private boolean addGoal(Map<Long, List<RoadMarker>> goals, RoadMarker m) {
        if (addColumn(goals, m, m.x(), m.z())) return true;
        boolean any = false;
        for (int[] d : SIDES) any |= addColumn(goals, m, m.x() + d[0], m.z() + d[1]);
        return any;
    }

    private boolean addColumn(Map<Long, List<RoadMarker>> goals, RoadMarker m, int x, int z) {
        boolean any = false;
        int my = (int) Math.floor(m.y());
        for (int y = my - 1; y <= my + 1; y++) {
            if (!stand(x, y, z)) continue;
            goals.computeIfAbsent(key(x, y, z), k -> new ArrayList<>()).add(m);
            any = true;
        }
        return any;
    }

    // ---------- Путь ----------

    /** Точки пути до маркера (без точки старта), спрямлённые там, где по прямой действительно можно пройти. */
    public List<Vector> path(RoadMarker marker) {
        Long end = reached.get(marker);
        if (end == null) return List.of();
        List<Long> cells = new ArrayList<>();
        for (Long k = end; k != null; k = parent.get(k)) cells.add(k);
        Collections.reverse(cells);
        List<Vector> out = new ArrayList<>();
        int i = 0;
        while (i < cells.size() - 1) {
            List<Vector> best = null;
            int next = i + 1;
            for (int j = Math.min(i + LOOK_AHEAD, cells.size() - 1); j > i; j--) {
                best = line(cells.get(i), cells.get(j));
                if (best != null) {
                    next = j;
                    break;
                }
            }
            if (best == null) {
                // Стремянка или спуск: сначала над краем, потом вниз — чтобы линия не резала угол блока.
                long a = cells.get(i), b = cells.get(next);
                if (ky(a) - ky(b) > 1) out.add(new Vector(kx(b) + 0.5, ky(a), kz(b) + 0.5));
                best = Arrays.asList(new Vector(kx(b) + 0.5, ky(b), kz(b) + 0.5));
            }
            out.addAll(best);
            i = next;
        }
        return out;
    }

    /** Проход по прямой между центрами клеток с проверкой каждой задетой клетки; null — пройти нельзя. */
    private List<Vector> line(long a, long b) {
        int x = kx(a), y = ky(a), z = kz(a);
        int bx = kx(b), bz = kz(b);
        if (x == bx && z == bz) return null;
        double ax = x + 0.5, az = z + 0.5, dx = bx - x, dz = bz - z;
        int sx = (int) Math.signum(dx), sz = (int) Math.signum(dz);
        double stepX = sx == 0 ? Double.POSITIVE_INFINITY : 1 / Math.abs(dx);
        double stepZ = sz == 0 ? Double.POSITIVE_INFINITY : 1 / Math.abs(dz);
        double tx = stepX / 2, tz = stepZ / 2;
        List<Vector> out = new ArrayList<>();
        while (x != bx || z != bz) {
            double enter = Math.min(tx, tz);
            if (Math.abs(tx - tz) < 1e-9) {
                if (!diagonal(x, y, z, sx, sz)) return null;
                x += sx;
                z += sz;
                tx += stepX;
                tz += stepZ;
            } else {
                int nx = tx < tz ? x + sx : x, nz = tx < tz ? z : z + sz;
                int ny = side(x, y, z, nx, nz, 1);
                if (ny == NONE) return null;
                if (tx < tz) tx += stepX;
                else tz += stepZ;
                x = nx;
                y = ny;
                z = nz;
            }
            double mid = x == bx && z == bz ? 1 : (enter + Math.min(tx, tz)) / 2;
            out.add(new Vector(ax + dx * mid, y, az + dz * mid));
        }
        return y == ky(b) ? out : null;
    }
}
