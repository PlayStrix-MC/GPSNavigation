package com.gpsnavigation.path;

import com.gpsnavigation.model.RoadMarker;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class RoadGraph {
    private final String mapId;
    private final Map<UUID, RoadMarker> markers;
    private final Map<String, Map<Long, List<RoadMarker>>> grid = new HashMap<>();
    private final double minX;
    private final double minZ;
    private final double maxX;
    private final double maxZ;

    private RoadGraph(String mapId, Map<UUID, RoadMarker> markers) {
        this.mapId = mapId;
        this.markers = markers;
        double a = Double.MAX_VALUE;
        double b = Double.MAX_VALUE;
        double c = -1.7976931348623157E308;
        double d = -1.7976931348623157E308;
        for (RoadMarker m : markers.values()) {
            this.grid.computeIfAbsent(m.world(), w -> new HashMap<>()).computeIfAbsent(RoadGraph.chunkKey(m.x() >> 4, m.z() >> 4), k -> new ArrayList<>()).add(m);
            a = Math.min(a, m.cx());
            b = Math.min(b, m.cz());
            c = Math.max(c, m.cx());
            d = Math.max(d, m.cz());
        }
        this.minX = a;
        this.minZ = b;
        this.maxX = c;
        this.maxZ = d;
    }

    public static RoadGraph of(String mapId, Collection<RoadMarker> live) {
        Map<UUID, RoadMarker> copy = new HashMap<>(live.size() * 2);
        for (RoadMarker m : live) {
            if (!m.mapId().equals(mapId)) continue;
            RoadMarker c = new RoadMarker(m.uuid(), m.number(), m.mapId(), m.world(), m.x(), m.y(), m.z());
            c.neighbors().addAll(m.neighbors());
            copy.put(c.uuid(), c);
        }
        return new RoadGraph(mapId, Collections.unmodifiableMap(copy));
    }

    public static long chunkKey(int cx, int cz) {
        return (long)cx << 32 ^ (long)cz & 0xFFFFFFFFL;
    }

    public String mapId() {
        return this.mapId;
    }

    public RoadMarker get(UUID id) {
        return this.markers.get(id);
    }

    public Collection<RoadMarker> all() {
        return this.markers.values();
    }

    public boolean isEmpty() {
        return this.markers.isEmpty();
    }

    public double[] bounds() {
        return markers.isEmpty() ? null : new double[]{minX, minZ, maxX, maxZ};
    }

    public List<RoadMarker> nearby(String world, double x, double y, double z, double radius) {
        List<RoadMarker> result = new ArrayList<>();
        Map<Long, List<RoadMarker>> w = this.grid.get(world);
        if (w == null) {
            return result;
        }
        double r2 = radius * radius;
        for (int cx = (int)Math.floor(x - radius) >> 4; cx <= (int)Math.floor(x + radius) >> 4; ++cx) {
            for (int cz = (int)Math.floor(z - radius) >> 4; cz <= (int)Math.floor(z + radius) >> 4; ++cz) {
                List<RoadMarker> list = w.get(RoadGraph.chunkKey(cx, cz));
                if (list == null) continue;
                for (RoadMarker m : list) {
                    if (!(m.distanceSq(x, y, z) <= r2)) continue;
                    result.add(m);
                }
            }
        }
        return result;
    }

    public List<RoadMarker> nearbyColumn(String world, double x, double z, double radius) {
        List<RoadMarker> result = new ArrayList<>();
        Map<Long, List<RoadMarker>> w = this.grid.get(world);
        if (w == null) {
            return result;
        }
        double r2 = radius * radius;
        for (int cx = (int)Math.floor(x - radius) >> 4; cx <= (int)Math.floor(x + radius) >> 4; ++cx) {
            for (int cz = (int)Math.floor(z - radius) >> 4; cz <= (int)Math.floor(z + radius) >> 4; ++cz) {
                List<RoadMarker> list = w.get(RoadGraph.chunkKey(cx, cz));
                if (list == null) continue;
                for (RoadMarker m : list) {
                    double dx = m.cx() - x;
                    double dz = m.cz() - z;
                    if (dx * dx + dz * dz <= r2) result.add(m);
                }
            }
        }
        return result;
    }
}
