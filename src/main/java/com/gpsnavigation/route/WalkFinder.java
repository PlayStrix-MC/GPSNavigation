package com.gpsnavigation.route;

import com.gpsnavigation.model.RoadMarker;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import org.bukkit.util.Vector;

public final class WalkFinder {
    private static final int NONE = Integer.MIN_VALUE;
    private static final int[][] SIDES = new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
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

    public boolean unloaded() {
        return this.unloaded;
    }

    public boolean limited() {
        return this.limited;
    }

    public boolean exhausted() {
        return this.exhausted;
    }

    public Map<RoadMarker, Double> costs() {
        Map<RoadMarker, Double> out = new LinkedHashMap<>();
        this.reached.forEach((m, k) -> out.put((RoadMarker)m, this.cost.get(k)));
        return out;
    }

    private static long key(int x, int y, int z) {
        return (long)(x & 0x3FFFFFF) << 38 | (long)(z & 0x3FFFFFF) << 12 | (long)(y + 2048 & 0xFFF);
    }

    private static int kx(long k) {
        return (int)(k >> 38);
    }

    private static int kz(long k) {
        return (int)(k << 26 >> 38);
    }

    private static int ky(long k) {
        return (int)(k & 0xFFFL) - 2048;
    }

    private int kind(int x, int y, int z) {
        int k = this.blocks.kind(x, y, z);
        if (k == 9) {
            this.unloaded = true;
        }
        return k;
    }

    private static boolean passes(int kind) {
        return kind == 0 || kind == 1 || kind == 2 || kind == 6 || kind == 7;
    }

    private boolean body(int x, int y, int z) {
        return y > this.blocks.minHeight() && WalkFinder.passes(this.kind(x, y, z)) && WalkFinder.passes(this.kind(x, y + 1, z));
    }

    private boolean support(int x, int y, int z) {
        int k = this.kind(x, y, z);
        if (k == 1 || k == 2 || k == 7) {
            return true;
        }
        int below = this.kind(x, y - 1, z);
        return below == 8 || below == 4 || below == 5 || below == 7 || below == 1;
    }

    private boolean stand(int x, int y, int z) {
        return this.body(x, y, z) && this.support(x, y, z);
    }

    private boolean allowed(int x, int z) {
        return this.forbiddenCache.computeIfAbsent(WalkFinder.key(x, 0, z), k -> this.forbidden.test(x, z)) == false;
    }

    private int fall(int x, int y, int z, int drop) {
        for (int d = 1; d <= drop; ++d) {
            if (y - d <= this.blocks.minHeight() || !WalkFinder.passes(this.kind(x, y - d, z))) {
                return Integer.MIN_VALUE;
            }
            if (!this.support(x, y - d, z)) continue;
            return y - d;
        }
        return Integer.MIN_VALUE;
    }

    private int side(int x, int y, int z, int nx, int nz, int drop) {
        if (!this.allowed(nx, nz)) {
            return Integer.MIN_VALUE;
        }
        if (this.body(nx, y, nz)) {
            return this.support(nx, y, nz) ? y : this.fall(nx, y, nz, drop);
        }
        int step = this.kind(nx, y, nz);
        if (step != 8 && step != 5) {
            return Integer.MIN_VALUE;
        }
        if (!this.body(nx, y + 1, nz)) {
            return Integer.MIN_VALUE;
        }
        return step == 5 || WalkFinder.passes(this.kind(x, y + 2, z)) ? y + 1 : Integer.MIN_VALUE;
    }

    private boolean diagonal(int x, int y, int z, int dx, int dz) {
        return this.allowed(x + dx, z + dz) && this.allowed(x + dx, z) && this.allowed(x, z + dz) && this.stand(x + dx, y, z + dz) && this.body(x + dx, y, z) && this.body(x, y, z + dz);
    }

    public int[] startCell(double x, double y, double z, double groundY) {
        int fy = (int)Math.floor(y + 0.01);
        for (double[] o : new double[][]{{0.0, 0.0}, {0.3, 0.0}, {-0.3, 0.0}, {0.0, 0.3}, {0.0, -0.3}, {0.3, 0.3}, {0.3, -0.3}, {-0.3, 0.3}, {-0.3, -0.3}}) {
            int bx = (int)Math.floor(x + o[0]);
            int bz = (int)Math.floor(z + o[1]);
            for (int up = 0; up <= 1; ++up) {
                if (!this.stand(bx, fy + up, bz)) continue;
                return new int[]{bx, fy + up, bz};
            }
        }
        int bx = (int)Math.floor(x);
        int bz = (int)Math.floor(z);
        int gy = (int)Math.floor(groundY + 0.01);
        return stand(bx, gy, bz) ? new int[]{bx, gy, bz} : null;
    }

    public void search(int[] start, Collection<RoadMarker> markers, double slack) {
        this.originX = start[0];
        this.originZ = start[2];
        Map<Long, List<RoadMarker>> goals = new HashMap<>();
        boolean before = this.unloaded;
        int left = 0;
        for (RoadMarker m : markers) {
            if (!this.addGoal(goals, m)) continue;
            ++left;
        }
        this.unloaded = before;
        record Item(long key, double cost) {
        }
        PriorityQueue<Item> open = new PriorityQueue<>((a, b) -> Double.compare(a.cost, b.cost));
        long s = WalkFinder.key(start[0], start[1], start[2]);
        this.cost.put(s, 0.0);
        open.add(new Item(s, 0.0));
        double stop = Double.POSITIVE_INFINITY;
        int visited = 0;
        while (!open.isEmpty()) {
            double total;
            long k;
            int down;
            long k2;
            Item it = open.poll();
            if (it.cost > this.cost.get(it.key)) continue;
            if (it.cost > stop) {
                return;
            }
            if (++visited > this.budget) {
                this.exhausted = true;
                return;
            }
            List<RoadMarker> here = goals.get(it.key);
            if (here != null) {
                for (RoadMarker m : here) {
                    if (this.reached.putIfAbsent(m, it.key) != null) continue;
                    --left;
                }
                if (stop == Double.POSITIVE_INFINITY) {
                    stop = it.cost + slack;
                }
                if (left == 0) {
                    return;
                }
            }
            int x = WalkFinder.kx(it.key);
            int y = WalkFinder.ky(it.key);
            int z = WalkFinder.kz(it.key);
            for (int[] d : SIDES) {
                int ny;
                int nx = x + d[0];
                int nz = z + d[1];
                if (this.outside(nx, nz) || (ny = this.side(x, y, z, nx, nz, this.maxDrop)) == Integer.MIN_VALUE) continue;
                double c = 1.0 + (ny > y ? 0.5 : WalkFinder.fallCost(y - ny));
                if (this.blocks.kind(nx, ny, nz) == 2) {
                    c += 1.0;
                }
                double total2 = it.cost + c;
                long k3 = WalkFinder.key(nx, ny, nz);
                if (!this.relax(it.key, k3, total2)) continue;
                open.add(new Item(k3, total2));
            }
            for (int dx = -1; dx <= 1; dx += 2) {
                for (int dz = -1; dz <= 1; dz += 2) {
                    long k4;
                    if (this.outside(x + dx, z + dz) || !this.diagonal(x, y, z, dx, dz)) continue;
                    double total3 = it.cost + 1.4143;
                    if (this.blocks.kind(x + dx, y, z + dz) == 2) {
                        total3 += 1.0;
                    }
                    if (!this.relax(it.key, k4 = WalkFinder.key(x + dx, y, z + dz), total3)) continue;
                    open.add(new Item(k4, total3));
                }
            }
            int own = this.kind(x, y, z);
            if ((own == 1 || own == 2 || own == 7) && this.stand(x, y + 1, z) && this.relax(it.key, k2 = WalkFinder.key(x, y + 1, z), it.cost + 1.2)) {
                open.add(new Item(k2, it.cost + 1.2));
            }
            if ((down = this.fall(x, y, z, this.maxDrop)) == Integer.MIN_VALUE || !this.relax(it.key, k = WalkFinder.key(x, down, z), total = it.cost + 1.0 + WalkFinder.fallCost(y - down))) continue;
            open.add(new Item(k, total));
        }
    }

    private boolean outside(int x, int z) {
        if (Math.abs(x - this.originX) <= this.radius && Math.abs(z - this.originZ) <= this.radius) {
            return false;
        }
        this.limited = true;
        return true;
    }

    private static double fallCost(int h) {
        return h <= 3 ? (double)h * 0.2 : (double)h * 10.0;
    }

    private boolean relax(long from, long to, double c) {
        Double old = this.cost.get(to);
        if (old != null && old <= c) {
            return false;
        }
        this.cost.put(to, c);
        this.parent.put(to, from);
        return true;
    }

    private boolean addGoal(Map<Long, List<RoadMarker>> goals, RoadMarker m) {
        if (this.addColumn(goals, m, m.x(), m.z())) {
            return true;
        }
        boolean any = false;
        for (int[] d : SIDES) {
            any |= this.addColumn(goals, m, m.x() + d[0], m.z() + d[1]);
        }
        return any;
    }

    private boolean addColumn(Map<Long, List<RoadMarker>> goals, RoadMarker m, int x, int z) {
        boolean any = false;
        int my = (int)Math.floor(m.y());
        for (int y = my - 1; y <= my + 1; ++y) {
            if (!this.stand(x, y, z)) continue;
            goals.computeIfAbsent(WalkFinder.key(x, y, z), k -> new ArrayList<>()).add(m);
            any = true;
        }
        return any;
    }

    public List<Vector> path(RoadMarker marker) {
        Long end = this.reached.get(marker);
        if (end == null) {
            return List.of();
        }
        List<Long> cells = new ArrayList<>();
        Long k = end;
        while (k != null) {
            cells.add(k);
            k = this.parent.get(k);
        }
        Collections.reverse(cells);
        List<Vector> out = new ArrayList<>();
        int i = 0;
        while (i < cells.size() - 1) {
            List<Vector> best = null;
            int next = i + 1;
            for (int j = Math.min(i + 32, cells.size() - 1); j > i; --j) {
                best = this.line((Long)cells.get(i), (Long)cells.get(j));
                if (best == null) continue;
                next = j;
                break;
            }
            if (best == null) {
                long a = (Long)cells.get(i);
                long b = (Long)cells.get(next);
                if (WalkFinder.ky(a) - WalkFinder.ky(b) > 1) {
                    out.add(new Vector((double)WalkFinder.kx(b) + 0.5, (double)WalkFinder.ky(a), (double)WalkFinder.kz(b) + 0.5));
                }
                best = Arrays.asList(new Vector((double)WalkFinder.kx(b) + 0.5, (double)WalkFinder.ky(b), (double)WalkFinder.kz(b) + 0.5));
            }
            out.addAll(best);
            i = next;
        }
        return out;
    }

    private List<Vector> line(long a, long b) {
        int x = WalkFinder.kx(a);
        int y = WalkFinder.ky(a);
        int z = WalkFinder.kz(a);
        int bx = WalkFinder.kx(b);
        int bz = WalkFinder.kz(b);
        if (x == bx && z == bz) {
            return null;
        }
        double ax = (double)x + 0.5;
        double az = (double)z + 0.5;
        double dx = bx - x;
        double dz = bz - z;
        int sx = (int)Math.signum(dx);
        int sz = (int)Math.signum(dz);
        double stepX = sx == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(dx);
        double stepZ = sz == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(dz);
        double tx = stepX / 2.0;
        double tz = stepZ / 2.0;
        List<Vector> out = new ArrayList<>();
        while (x != bx || z != bz) {
            double enter = Math.min(tx, tz);
            if (Math.abs(tx - tz) < 1.0E-9) {
                if (!this.diagonal(x, y, z, sx, sz)) {
                    return null;
                }
                x += sx;
                z += sz;
                tx += stepX;
                tz += stepZ;
            } else {
                int nz;
                int nx = tx < tz ? x + sx : x;
                int ny = this.side(x, y, z, nx, nz = tx < tz ? z : z + sz, 1);
                if (ny == Integer.MIN_VALUE) {
                    return null;
                }
                if (tx < tz) {
                    tx += stepX;
                } else {
                    tz += stepZ;
                }
                x = nx;
                y = ny;
                z = nz;
            }
            double mid = x == bx && z == bz ? 1.0 : (enter + Math.min(tx, tz)) / 2.0;
            out.add(new Vector(ax + dx * mid, (double)y, az + dz * mid));
        }
        return y == WalkFinder.ky(b) ? out : null;
    }

    public static interface Forbidden {
        public boolean test(int x, int z);
    }
}
