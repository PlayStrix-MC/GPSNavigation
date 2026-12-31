package com.gpsnavigation.route;

import com.gpsnavigation.model.DeadZone;
import com.gpsnavigation.model.RoadMarker;
import com.gpsnavigation.path.RoadGraph;
import com.gpsnavigation.path.RoutePlanner;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Маршрут из помещения: линия не должна проходить сквозь блоки. Плоский мир (трава на y=63, ноги на y=64),
 * дорога вдоль x на z=20, дом 7×7 вокруг точки (0, 0) с полом на floor и крышей.
 */
class RoomExitTest {

    private static final class Blocks implements Terrain.BlockSource {
        final Map<List<Integer>, Integer> set = new HashMap<>();
        int unloadedFromX = Integer.MAX_VALUE;

        void put(int x, int y, int z, int kind) { set.put(List.of(x, y, z), kind); }
        void fill(int x0, int y0, int z0, int x1, int y1, int z1, int kind) {
            for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) put(x, y, z, kind);
        }
        @Override public boolean loaded(int x, int z) { return x < unloadedFromX; }
        @Override public int kind(int x, int y, int z) {
            if (!loaded(x, z)) return BlockKind.UNKNOWN;
            return set.getOrDefault(List.of(x, y, z), y <= 63 ? BlockKind.FULL : BlockKind.AIR);
        }
        @Override public int minHeight() { return 0; }
        @Override public int maxHeight() { return 256; }
    }

    private final Blocks world = new Blocks();
    private final List<RoadMarker> live = new ArrayList<>();
    private RoadMarker goal;

    @BeforeEach
    void road() {
        RoadMarker prev = null;
        for (int x = -10; x <= 40; x += 5) {
            RoadMarker m = new RoadMarker(UUID.randomUUID(), live.size() + 1, "town", "world", x, 64, 20);
            if (prev != null) {
                m.neighbors().add(prev.uuid());
                prev.neighbors().add(m.uuid());
            }
            live.add(m);
            prev = m;
        }
        goal = prev;
    }

    /** Коробка: стены, пол и крыша из целых блоков, внутри 5×5×3. floor — уровень ног. */
    private void house(int floor) {
        world.fill(-3, floor - 1, -3, 3, floor + 3, 3, BlockKind.FULL);
        world.fill(-2, floor, -2, 2, floor + 2, 2, BlockKind.AIR);
    }

    private RouteManager.Computed route(double x, double y, double z, List<DeadZone> zones) {
        RoadGraph g = RoadGraph.of("town", live);
        RoutePlanner planner = new RoutePlanner(g, zones, "world", x, y + 0.5, z, 48, 3.0, y);
        return RouteManager.calculate(planner, g.get(goal.uuid()), 96, world,
                new Vector(x, y, z), y, new Vector(42.5, 64, 20.5), 4);
    }

    private RouteManager.Computed route(double x, double y, double z) {
        return route(x, y, z, List.of());
    }

    /** Линия нигде не заходит в блоки: проверяется каждые 5 см, а не только в точках. */
    private void assertInAir(RouteManager.Computed r) {
        assertNull(r.error());
        assertFalse(r.noExit());
        for (int i = 1; i < r.points().size(); i++) {
            Vector a = r.points().get(i - 1), b = r.points().get(i);
            int n = (int) Math.ceil(a.distance(b) / 0.05);
            for (int k = 0; k <= n; k++) {
                // Чуть выше шага: на подъёме прямая между точками срезает угол ступеньки.
                Vector p = a.clone().add(b.clone().subtract(a).multiply(n == 0 ? 0 : (double) k / n));
                if (Math.abs(a.getY() - b.getY()) > 0.01 && (a.getX() != b.getX() || a.getZ() != b.getZ())) continue;
                assertFalse(world.solid(p.getBlockX(), (int) Math.floor(p.getY() + 0.01), p.getBlockZ()), "в блоке: " + p);
            }
        }
    }

    private boolean passes(RouteManager.Computed r, int x, int y, int z) {
        return r.points().stream().anyMatch(p -> p.getBlockX() == x && p.getBlockY() == y && p.getBlockZ() == z);
    }

    @Test
    void closedRoomHasNoRoute() {
        house(64);
        RouteManager.Computed r = route(0.5, 64, 0.5);
        assertTrue(r.noExit());
        assertNull(r.points());
    }

    @Test
    void closedRoomNearUnloadedChunksHasNoRoute() {
        house(64);
        world.unloadedFromX = 10;
        assertTrue(route(0.5, 64, 0.5).noExit());
    }

    @Test
    void undergroundRoomHasNoRoute() {
        house(40);
        assertTrue(route(0.5, 40, 0.5).noExit());
    }

    @Test
    void doorOnFarSideIsUsed() {
        house(64);
        world.fill(0, 64, -3, 0, 65, -3, BlockKind.OPEN); // дверь с противоположной от дороги стороны
        RouteManager.Computed r = route(0.5, 64, 0.5);
        assertInAir(r);
        assertTrue(passes(r, 0, 64, -3), "через дверь");
    }

    @Test
    void ladderDownIsUsed() {
        house(74); // комната на 10 блоков выше земли
        world.fill(2, 64, 2, 2, 73, 2, BlockKind.CLIMB); // стремянка через дыру в полу до земли
        RouteManager.Computed r = route(0.5, 74, 0.5);
        assertInAir(r);
        assertTrue(passes(r, 2, 70, 2), "по стремянке");
    }

    @Test
    void ladderUpFromBasementThroughHatch() {
        house(50);
        world.fill(2, 50, 0, 2, 62, 0, BlockKind.CLIMB);
        world.put(2, 63, 0, BlockKind.HATCH);
        RouteManager.Computed r = route(0.5, 50, 0.5);
        assertNull(r.error());
        assertFalse(r.noExit());
        assertTrue(passes(r, 2, 58, 0), "по стремянке");
    }

    @Test
    void fenceIsNotJumpedOver() {
        world.fill(-3, 64, -3, 3, 64, 3, BlockKind.TALL);
        world.fill(-2, 64, -2, 2, 64, 2, BlockKind.AIR);
        assertTrue(route(0.5, 64, 0.5).noExit());
        world.put(-3, 64, 0, BlockKind.OPEN); // калитка
        RouteManager.Computed r = route(0.5, 64, 0.5);
        assertInAir(r);
        assertTrue(passes(r, -3, 64, 0));
    }

    @Test
    void openFieldGoesStraight() {
        RouteManager.Computed r = route(0.5, 64, 0.5);
        assertInAir(r);
        double len = 0;
        for (int i = 1; i < r.points().size(); i++) len += r.points().get(i).distance(r.points().get(i - 1));
        assertTrue(len - r.tail() < 70, "без лишних петель: " + (len - r.tail()));
    }

    @Test
    void tailDoesNotGoThroughWall() {
        house(64);
        world.fill(0, 64, 3, 0, 65, 3, BlockKind.OPEN);
        RouteManager.Computed r = route(0.5, 64, -1.5);
        assertInAir(r);
        assertTrue(r.points().stream().allMatch(p -> p.getZ() > -2.0), "за спиной стена");
    }

    @Test
    void playerOnBlockEdgeStillFindsWay() {
        world.fill(0, 64, 0, 0, 66, 0, BlockKind.FULL); // столбик, игрок стоит на самом краю
        RouteManager.Computed r = route(1.2, 67, 0.5);
        assertFalse(r.noExit());
    }

    @Test
    void deadZoneIsWalkedAround() {
        List<double[]> poly = List.of(new double[]{-8, 8}, new double[]{30, 8}, new double[]{30, 14}, new double[]{-8, 14});
        DeadZone zone = new DeadZone("town", "world", poly, List.of(), 200);
        RouteManager.Computed r = route(0.5, 64, 0.5, List.of(zone));
        assertInAir(r);
        for (Vector p : r.points()) assertFalse(zone.contains(p.getX(), p.getZ()), "в зоне: " + p);
    }

    @Test
    void unloadedRoadIsStillReachedAcrossOpenGround() {
        world.unloadedFromX = 5;
        live.removeIf(m -> m.x() < 10);
        assertFalse(route(0.5, 64, 0.5).noExit());
    }

    @Test
    void materialNames() {
        assertEquals(BlockKind.CLIMB, BlockKind.of("LADDER", false));
        assertEquals(BlockKind.HATCH, BlockKind.of("OAK_TRAPDOOR", true));
        assertEquals(BlockKind.OPEN, BlockKind.of("OAK_WALL_SIGN", true));
        assertEquals(BlockKind.TALL, BlockKind.of("COBBLESTONE_WALL", true));
        assertEquals(BlockKind.LOW, BlockKind.of("STONE_SLAB", true));
        assertEquals(BlockKind.FULL, BlockKind.of("STONE", true));
        assertEquals(BlockKind.AIR, BlockKind.of("SHORT_GRASS", false));
    }
}
