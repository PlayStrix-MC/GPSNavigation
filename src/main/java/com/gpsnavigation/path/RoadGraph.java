package com.gpsnavigation.path;

import com.gpsnavigation.model.RoadMarker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Неизменяемый снимок дорожной сети одной карты для расчёта маршрута в отдельном потоке.
 * <p>
 * Живые маркеры {@link com.gpsnavigation.data.RoadNetwork} меняются в основном потоке (жезл, команды),
 * а A* идёт параллельно — поэтому он читает копии: свои объекты маркеров с замороженным списком соседей.
 * Снимок строится в основном потоке и кэшируется по версии сети, так что пересчёты маршрутов его не повторяют.
 * Маркеры в результате маршрута — копии; к живым они сопоставляются по UUID.
 */
public final class RoadGraph {

    private final String mapId;
    private final Map<UUID, RoadMarker> markers;
    /** Маркеры по чанкам: мир → ключ чанка → маркеры. */
    private final Map<String, Map<Long, List<RoadMarker>>> grid = new HashMap<>();
    private final double minX;
    private final double minZ;
    private final double maxX;
    private final double maxZ;

    private RoadGraph(String mapId, Map<UUID, RoadMarker> markers) {
        this.mapId = mapId;
        this.markers = markers;
        double a = Double.MAX_VALUE, b = Double.MAX_VALUE, c = -Double.MAX_VALUE, d = -Double.MAX_VALUE;
        for (RoadMarker m : markers.values()) {
            grid.computeIfAbsent(m.world(), w -> new HashMap<>())
                    .computeIfAbsent(chunkKey(m.x() >> 4, m.z() >> 4), k -> new ArrayList<>()).add(m);
            a = Math.min(a, m.cx());
            b = Math.min(b, m.cz());
            c = Math.max(c, m.cx());
            d = Math.max(d, m.cz());
        }
        minX = a;
        minZ = b;
        maxX = c;
        maxZ = d;
    }

    /** Копирует маркеры карты. Вызывать в основном потоке. */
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
        return ((long) cx << 32) ^ (cz & 0xffffffffL);
    }

    public String mapId() { return mapId; }

    public RoadMarker get(UUID id) {
        return markers.get(id);
    }

    public Collection<RoadMarker> all() {
        return markers.values();
    }

    public boolean isEmpty() {
        return markers.isEmpty();
    }

    /** Границы карты по маркерам: {minX, minZ, maxX, maxZ}; для пустой сети — null. */
    public double[] bounds() {
        return markers.isEmpty() ? null : new double[]{minX, minZ, maxX, maxZ};
    }

    public List<RoadMarker> nearby(String world, double x, double y, double z, double radius) {
        List<RoadMarker> result = new ArrayList<>();
        Map<Long, List<RoadMarker>> w = grid.get(world);
        if (w == null) return result;
        double r2 = radius * radius;
        for (int cx = (int) Math.floor(x - radius) >> 4; cx <= (int) Math.floor(x + radius) >> 4; cx++) {
            for (int cz = (int) Math.floor(z - radius) >> 4; cz <= (int) Math.floor(z + radius) >> 4; cz++) {
                List<RoadMarker> list = w.get(chunkKey(cx, cz));
                if (list == null) continue;
                for (RoadMarker m : list) {
                    if (m.distanceSq(x, y, z) <= r2) result.add(m);
                }
            }
        }
        return result;
    }

    /** Маркеры в радиусе по горизонтали (на любой высоте). */
    public List<RoadMarker> nearbyColumn(String world, double x, double z, double radius) {
        List<RoadMarker> result = new ArrayList<>();
        Map<Long, List<RoadMarker>> w = grid.get(world);
        if (w == null) return result;
        double r2 = radius * radius;
        for (int cx = (int) Math.floor(x - radius) >> 4; cx <= (int) Math.floor(x + radius) >> 4; cx++) {
            for (int cz = (int) Math.floor(z - radius) >> 4; cz <= (int) Math.floor(z + radius) >> 4; cz++) {
                List<RoadMarker> list = w.get(chunkKey(cx, cz));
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
