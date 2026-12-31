package com.gpsnavigation.path;

import com.gpsnavigation.model.DeadZone;
import com.gpsnavigation.model.RoadMarker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A* по снимку дорожной сети. Расчёт идёт в фоновом потоке, поэтому важно, что снимок не зависит
 * от живой сети и что параллельные расчёты на одном снимке не мешают друг другу.
 */
class RoutePlannerTest {

    /** Прямая дорога z=0 и обходная z=40, обе от x=0 до x=100, соединены по концам. */
    private final RoadMarker[] straight = new RoadMarker[11];
    private final RoadMarker[] detour = new RoadMarker[11];
    private final List<RoadMarker> live = new ArrayList<>();
    private RoadMarker otherMap;

    @BeforeEach
    void network() {
        for (int i = 0; i <= 10; i++) {
            straight[i] = new RoadMarker(UUID.randomUUID(), i + 1, "town", "world", i * 10, 64, 0);
            detour[i] = new RoadMarker(UUID.randomUUID(), i + 20, "town", "world", i * 10, 64, 40);
            live.add(straight[i]);
            live.add(detour[i]);
        }
        for (int i = 0; i < 10; i++) {
            link(straight[i], straight[i + 1]);
            link(detour[i], detour[i + 1]);
        }
        link(straight[0], detour[0]);
        link(straight[10], detour[10]);
        otherMap = new RoadMarker(UUID.randomUUID(), 99, "other", "world", 5, 64, 5);
        live.add(otherMap);
    }

    private static void link(RoadMarker a, RoadMarker b) {
        a.neighbors().add(b.uuid());
        b.neighbors().add(a.uuid());
    }

    /** Мёртвая зона поперёк прямой дороги у x≈50. */
    private static DeadZone wall() {
        List<double[]> poly = List.of(new double[]{45, -10}, new double[]{56, -10}, new double[]{56, 10}, new double[]{45, 10});
        return new DeadZone("town", "world", poly, List.of(), 220);
    }

    private static RoutePlanner planner(RoadGraph g, List<DeadZone> zones) {
        return new RoutePlanner(g, zones, "world", 0.5, 64.5, 0.5, 8, 2.0, 64);
    }

    @Test
    void snapshotHoldsOnlyCopiesOfItsMap() {
        RoadGraph g = RoadGraph.of("town", live);
        assertNull(g.get(otherMap.uuid()));
        assertNotSame(straight[0], g.get(straight[0].uuid()));
        assertEquals(22, g.all().size());
    }

    @Test
    void straightRoadWithoutZones() {
        RoadGraph g = RoadGraph.of("town", live);
        RoutePlanner.Result r = planner(g, List.of()).find(g.get(straight[10].uuid()), null);
        assertNotNull(r);
        assertEquals(11, r.markers.size());
        assertTrue(r.offroad.isEmpty());
    }

    @Test
    void deadZoneIsNeverCrossed() {
        RoadGraph g = RoadGraph.of("town", live);
        DeadZone zone = wall();
        RoutePlanner.Result r = planner(g, List.of(zone)).find(g.get(straight[10].uuid()), null);
        assertNotNull(r);
        for (int i = 1; i < r.markers.size(); i++) {
            RoadMarker a = r.markers.get(i - 1), b = r.markers.get(i);
            assertFalse(zone.intersectsSegment(a.cx(), a.cz(), b.cx(), b.cz()), "связь через зону");
        }
        double x = 0.5, z = 0.5;
        for (double[] c : r.offroad) {
            assertFalse(zone.intersectsSegment(x, z, c[0], c[1]), "бездорожье через зону");
            x = c[0];
            z = c[1];
        }
    }

    @Test
    void snapshotIgnoresLaterEdits() {
        RoadGraph g = RoadGraph.of("town", live);
        straight[3].neighbors().clear(); // правка живой сети после снимка
        RoutePlanner.Result r = planner(g, List.of()).find(g.get(straight[10].uuid()), null);
        assertNotNull(r);
        assertEquals(11, r.markers.size());
    }

    @Test
    void impassableTerrainGivesNoRoute() {
        RoadGraph g = RoadGraph.of("town", live);
        RoutePlanner.Result r = planner(g, List.of()).find(g.get(straight[10].uuid()),
                (ax, ay, az, bx, bz) -> Double.NaN);
        assertNull(r, "без проходимого выхода на дорогу A* возвращает null");
    }

    @Test
    void gapsNameTheMissingLinksInOrder() {
        for (int i : new int[]{3, 7}) {
            straight[i].neighbors().remove(straight[i + 1].uuid());
            straight[i + 1].neighbors().remove(straight[i].uuid());
        }
        straight[10].neighbors().remove(detour[10].uuid());
        detour[10].neighbors().remove(straight[10].uuid());
        RoadGraph g = RoadGraph.of("town", live);
        RoutePlanner p = planner(g, List.of());
        assertFalse(p.roads(g.get(straight[10].uuid())).reaches(g.get(straight[0].uuid())));
        List<String> gaps = p.gaps(g.get(straight[10].uuid())).stream()
                .map(x -> x.from().number() + "-" + x.to().number()).toList();
        assertEquals(List.of("4-5", "8-9"), gaps);
    }

    @Test
    void connectedRoadHasNoGaps() {
        RoadGraph g = RoadGraph.of("town", live);
        assertTrue(planner(g, List.of()).gaps(g.get(straight[10].uuid())).isEmpty());
    }

    @Test
    void parallelSearchesOnOneSnapshotAgree() throws Exception {
        RoadGraph g = RoadGraph.of("town", live);
        List<DeadZone> zones = List.of(wall());
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<List<UUID>>> futures = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                futures.add(pool.submit(() -> {
                    RoutePlanner.Result r = planner(g, zones).find(g.get(straight[10].uuid()),
                            (ax, ay, az, bx, bz) -> ay);
                    return r == null ? List.of() : r.markers.stream().map(RoadMarker::uuid).toList();
                }));
            }
            Set<List<UUID>> results = new HashSet<>();
            for (Future<List<UUID>> f : futures) results.add(f.get());
            assertEquals(1, results.size());
            assertFalse(results.iterator().next().isEmpty());
        } finally {
            pool.shutdownNow();
        }
    }
}
