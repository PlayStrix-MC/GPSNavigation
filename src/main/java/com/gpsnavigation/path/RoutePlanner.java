package com.gpsnavigation.path;

import com.gpsnavigation.model.DeadZone;
import com.gpsnavigation.model.RoadMarker;
import java.util.Set;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;

public final class RoutePlanner {
    private static final double OFFSET = 1.5;
    private static final int MAX_CONTOUR_NODES = 800;
    private static final int FAR_CANDIDATES = 24;
    private final RoadGraph graph;
    private final String world;
    private final List<DeadZone> allZones;
    private final List<DeadZone> zones;
    private final double sx;
    private final double sy;
    private final double sz;
    private final double penalty;
    private final double startY;
    private final List<double[]> contour = new ArrayList<>();
    private final List<RoadMarker> entries = new ArrayList<>();

    public RoutePlanner(RoadGraph graph, List<DeadZone> mapZones, String world, double sx, double sy, double sz, double startRadius, double offroadPenalty, double startY) {
        this.graph = graph;
        this.world = world;
        this.allZones = List.copyOf(mapZones);
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
        this.penalty = offroadPenalty;
        this.startY = startY;
        boolean inside = false;
        for (DeadZone z : this.allZones) {
            if (!z.contains(sx, sz)) continue;
            inside = true;
        }
        this.zones = inside ? List.of() : this.allZones;
        for (DeadZone z : this.zones) {
            this.addContour(z);
        }
        if (this.contour.size() > 800) {
            this.contour.subList(800, this.contour.size()).clear();
        }
        this.collectEntries(startRadius);
    }

    public List<RoadMarker> entries() {
        return Collections.unmodifiableList(this.entries);
    }

    public List<double[]> contour() {
        return Collections.unmodifiableList(this.contour);
    }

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

    private void collectEntries(double startRadius) {
        Set<RoadMarker> set = new LinkedHashSet<>();
        for (RoadMarker m2 : this.graph.nearby(this.world, this.sx, this.sy, this.sz, startRadius)) {
            if (this.blocked(m2)) continue;
            set.add(m2);
        }
        for (double[] c : this.contour) {
            for (RoadMarker m3 : this.graph.nearbyColumn(this.world, c[0], c[1], startRadius)) {
                if (this.blocked(m3)) continue;
                set.add(m3);
            }
        }
        List<RoadMarker> far = new ArrayList<>();
        for (RoadMarker m4 : this.graph.all()) {
            if (!m4.world().equals(this.world) || this.blocked(m4)) continue;
            far.add(m4);
        }
        far.sort(Comparator.comparingDouble(m -> m.distanceSq(this.sx, this.sy, this.sz)));
        set.addAll(far.subList(0, Math.min(24, far.size())));
        this.entries.addAll(set);
    }

    public boolean blocked(RoadMarker m) {
        for (DeadZone z : this.allZones) {
            if (!z.contains(m.cx(), m.cz())) continue;
            return true;
        }
        return false;
    }

    private boolean segmentBlocked(RoadMarker a, RoadMarker b) {
        for (DeadZone z : this.allZones) {
            if (!z.intersectsSegment(a.cx(), a.cz(), b.cx(), b.cz())) continue;
            return true;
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

    public boolean offroadForbidden(double x, double z) {
        return this.insideAny(x, z);
    }

    public Roads roads(RoadMarker goal) {
        Roads r = new Roads();
        if (goal == null || !goal.mapId().equals(this.graph.mapId()) || this.blocked(goal)) {
            return r;
        }
        record Item(RoadMarker marker, double cost) {
        }
        PriorityQueue<Item> open = new PriorityQueue<>((a, b) -> Double.compare(a.cost, b.cost));
        r.distance.put(goal, 0.0);
        open.add(new Item(goal, 0.0));
        while (!open.isEmpty()) {
            Item it = open.poll();
            if (it.cost > r.distance.get(it.marker)) continue;
            for (UUID id : it.marker.neighbors()) {
                double c;
                RoadMarker m = this.graph.get(id);
                if (m == null || (c = it.cost + it.marker.distance(m)) >= r.distance.getOrDefault(m, Double.POSITIVE_INFINITY) || this.blocked(m) || this.segmentBlocked(it.marker, m)) continue;
                r.distance.put(m, c);
                r.next.put(m, it.marker);
                open.add(new Item(m, c));
            }
        }
        return r;
    }

    public List<Gap> gaps(RoadMarker goal) {
        int i;
        List<RoadMarker> all = new ArrayList<>();
        for (RoadMarker m : this.graph.all()) {
            if (!m.world().equals(this.world) || this.blocked(m)) continue;
            all.add(m);
        }
        int n = all.size();
        int at = all.indexOf(goal);
        if (at < 0) {
            return List.of();
        }
        double[] cost = new double[n];
        int[] next = new int[n];
        boolean[] done = new boolean[n];
        Arrays.fill(cost, Double.POSITIVE_INFINITY);
        Arrays.fill(next, -1);
        cost[at] = 0.0;
        for (int step = 0; step < n; ++step) {
            int cur = -1;
            for (int i2 = 0; i2 < n; ++i2) {
                if (done[i2] || cur >= 0 && !(cost[i2] < cost[cur])) continue;
                cur = i2;
            }
            done[cur] = true;
            RoadMarker c = (RoadMarker)all.get(cur);
            for (i = 0; i < n; ++i) {
                if (done[i]) continue;
                double d = c.distance((RoadMarker)all.get(i));
                double total = cost[cur] + (this.linked(c, (RoadMarker)all.get(i)) ? d * 0.001 : d * d);
                if (!(total < cost[i])) continue;
                cost[i] = total;
                next[i] = cur;
            }
        }
        int best = -1;
        double bestCost = Double.POSITIVE_INFINITY;
        for (i = 0; i < n; ++i) {
            double c = cost[i] + ((RoadMarker)all.get(i)).distanceSq(this.sx, this.sy, this.sz);
            if (!(c < bestCost)) continue;
            bestCost = c;
            best = i;
        }
        List<Gap> out = new ArrayList<>();
        int i3 = best;
        while (next[i3] >= 0) {
            RoadMarker b;
            RoadMarker a = (RoadMarker)all.get(i3);
            if (!this.linked(a, b = (RoadMarker)all.get(next[i3]))) {
                out.add(new Gap(a, b));
            }
            i3 = next[i3];
        }
        return out;
    }

    private boolean linked(RoadMarker a, RoadMarker b) {
        return a.neighbors().contains(b.uuid()) && !this.segmentBlocked(a, b);
    }

    public RoadMarker bestEntry(Roads roads, Map<RoadMarker, Double> walkCosts) {
        RoadMarker best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        for (Map.Entry<RoadMarker, Double> e : walkCosts.entrySet()) {
            double c;
            Double road = roads.distance.get(e.getKey());
            if (road == null || !((c = e.getValue() * this.penalty + road) < bestCost)) continue;
            bestCost = c;
            best = e.getKey();
        }
        return best;
    }

    public Result find(RoadMarker goal, Walker walker) {
        if (goal == null || !goal.mapId().equals(this.graph.mapId())) {
            return null;
        }
        if (this.blocked(goal)) {
            return null;
        }
        Map<String, Double> g = new HashMap<>();
        Map<String, String> parent = new HashMap<>();
        Map<String, Double> nodeY = new HashMap<>();
        Set<String> closed = new HashSet<>();
        PriorityQueue<Node> open = new PriorityQueue<>();
        g.put("S", 0.0);
        open.add(new Node("S", RoutePlanner.h(this.sx, this.sy, this.sz, goal)));
        while (!open.isEmpty()) {
            Node node = (Node)open.poll();
            if (!closed.add(node.key)) continue;
            double base = (Double)g.get(node.key);
            if (node.key.equals("S") || node.key.charAt(0) == 'C') {
                boolean isStart = node.key.equals("S");
                double[] from = isStart ? new double[]{sx, sz} : contour.get(Integer.parseInt(node.key.substring(1)));
                double fromY = isStart ? this.startY : nodeY.getOrDefault(node.key, this.startY);
                for (int i = 0; i < this.contour.size(); ++i) {
                    double[] c;
                    double d;
                    double ng;
                    String k = "C" + i;
                    if (closed.contains(k) || (ng = base + (d = Math.hypot((c = this.contour.get(i))[0] - from[0], c[1] - from[1])) * this.penalty) >= g.getOrDefault(k, Double.POSITIVE_INFINITY) || !this.clear(from[0], from[1], c[0], c[1])) continue;
                    double ey = fromY;
                    if (walker != null && Double.isNaN(ey = walker.walk(from[0], fromY, from[1], c[0], c[1]))) continue;
                    nodeY.put(k, ey);
                    g.put(k, ng);
                    parent.put(k, node.key);
                    open.add(new Node(k, ng + RoutePlanner.h(c[0], ey, c[1], goal)));
                }
                for (RoadMarker m : this.entries) {
                    double ey;
                    String k = m.uuid().toString();
                    if (closed.contains(k)) continue;
                    double dx = m.cx() - from[0];
                    double dz = m.cz() - from[1];
                    double dy = (double)m.y() - fromY;
                    double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    double ng = base + d * this.penalty;
                    if (ng >= g.getOrDefault(k, Double.POSITIVE_INFINITY) || !this.clear(from[0], from[1], m.cx(), m.cz()) || walker != null && (Double.isNaN(ey = walker.walk(from[0], fromY, from[1], m.cx(), m.cz())) || Math.abs(ey - (double)m.y()) > 1.5)) continue;
                    g.put(k, ng);
                    parent.put(k, node.key);
                    open.add(new Node(k, ng + m.distance(goal)));
                }
                continue;
            }
            RoadMarker current = this.graph.get(UUID.fromString(node.key));
            if (current == null) continue;
            if (current == goal) {
                return this.build(node.key, parent);
            }
            for (UUID nid : current.neighbors()) {
                double ng;
                RoadMarker next;
                String k = nid.toString();
                if (closed.contains(k) || (next = this.graph.get(nid)) == null || this.blocked(next) || this.segmentBlocked(current, next) || !((ng = base + current.distance(next)) < g.getOrDefault(k, Double.POSITIVE_INFINITY))) continue;
                g.put(k, ng);
                parent.put(k, node.key);
                open.add(new Node(k, ng + next.distance(goal)));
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
        String k = last;
        while (k != null) {
            keys.add(k);
            k = parent.get(k);
        }
        Collections.reverse(keys);
        List<double[]> offroad = new ArrayList<>();
        List<RoadMarker> markers = new ArrayList<>();
        for (String k2 : keys) {
            if (k2.equals("S")) continue;
            if (k2.charAt(0) == 'C') {
                offroad.add(this.contour.get(Integer.parseInt(k2.substring(1))));
                continue;
            }
            markers.add(this.graph.get(UUID.fromString(k2)));
        }
        return new Result(offroad, markers);
    }

    public static final class Roads {
        private final Map<RoadMarker, Double> distance = new HashMap<>();
        private final Map<RoadMarker, RoadMarker> next = new HashMap<>();

        public boolean reaches(RoadMarker m) {
            return this.distance.containsKey(m);
        }

        public List<RoadMarker> from(RoadMarker m) {
            List<RoadMarker> out = new ArrayList<>();
            RoadMarker c = m;
            while (c != null) {
                out.add(c);
                c = this.next.get(c);
            }
            return out;
        }
    }

    public record Gap(RoadMarker from, RoadMarker to) {
    }

    private static final class Node
    implements Comparable<Node> {
        final String key;
        final double f;

        Node(String key, double f) {
            this.key = key;
            this.f = f;
        }

        @Override
        public int compareTo(Node o) {
            return Double.compare(this.f, o.f);
        }
    }

    public static interface Walker {
        public double walk(double ax, double ay, double az, double bx, double bz);
    }

    public static final class Result {
        public final List<double[]> offroad;
        public final List<RoadMarker> markers;

        Result(List<double[]> offroad, List<RoadMarker> markers) {
            this.offroad = offroad;
            this.markers = markers;
        }
    }
}
