package com.gpsnavigation.route;

import com.gpsnavigation.path.RoadGraph;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * Рельеф для расчёта маршрутов вне основного потока.
 * <p>
 * Блоки мира можно читать только в основном потоке, а A* с проверкой проходимости читает их десятки тысяч раз.
 * Поэтому в основном потоке снимается лишь {@link ChunkSnapshot} (быстрое копирование палитр), а в фоне он
 * сжимается до видов блоков ({@link BlockKind}, полбайта на блок, пустые секции не хранятся) — обычно 15–30 КБ
 * на чанк вместо ~150 КБ снимка — и кладётся в общий кэш.
 * Снимки делаются с бюджетом времени на тик, так что даже первый маршрут на большой карте не даёт просадки TPS.
 * <p>
 * Кэш общий для всех игроков. Чанк считается свежим {@link #TTL_MS}; ломание/установка блоков и взрывы сбрасывают
 * его сразу, выгрузка чанка — удаляет. Незагруженные чанки в снимок не попадают и, как и раньше, считаются проходимыми.
 */
public final class TerrainCache implements Listener {

    /** Сколько живёт снимок чанка без событий изменения (вода, поршни, WorldEdit событий не дают). */
    private static final long TTL_MS = 30_000;
    /** Неиспользуемые снимки удаляются через столько. */
    private static final long IDLE_MS = 120_000;
    /** Бюджет основного потока на снятие снимков за тик. */
    private static final long TICK_BUDGET_NS = 2_000_000;

    private final Executor executor;
    /** Мир → ключ чанка → готовый (или готовящийся) снимок. */
    private final Map<String, Map<Long, CompletableFuture<KindChunk>>> worlds = new ConcurrentHashMap<>();
    /** Очередь снимков для основного потока. */
    private final ArrayDeque<Job> queue = new ArrayDeque<>();

    private record Job(World world, long key, CompletableFuture<KindChunk> future) {}

    public TerrainCache(Executor executor) {
        this.executor = executor;
    }

    // ---------- Запрос чанков (основной поток) ----------

    /**
     * Чанки, которые нужны для маршрута: загруженные в прямоугольнике [minX..maxX]×[minZ..maxZ] (в блоках),
     * ближайшие к (px, pz) — не больше max штук. Остальные будут считаться незагруженными (проходимыми).
     */
    public static List<Long> loadedChunks(World world, double minX, double minZ, double maxX, double maxZ,
                                          double px, double pz, int max) {
        int cx0 = (int) Math.floor(minX) >> 4, cx1 = (int) Math.floor(maxX) >> 4;
        int cz0 = (int) Math.floor(minZ) >> 4, cz1 = (int) Math.floor(maxZ) >> 4;
        List<long[]> found = new ArrayList<>(); // {key, cx, cz}
        long area = (long) (cx1 - cx0 + 1) * (cz1 - cz0 + 1);
        if (area <= 4096) {
            for (int cx = cx0; cx <= cx1; cx++) {
                for (int cz = cz0; cz <= cz1; cz++) {
                    if (world.isChunkLoaded(cx, cz)) found.add(new long[]{RoadGraph.chunkKey(cx, cz), cx, cz});
                }
            }
        } else {
            // Огромная карта: дешевле пройти по загруженным чанкам мира, чем по всем клеткам прямоугольника.
            for (Chunk c : world.getLoadedChunks()) {
                int cx = c.getX(), cz = c.getZ();
                if (cx >= cx0 && cx <= cx1 && cz >= cz0 && cz <= cz1) found.add(new long[]{RoadGraph.chunkKey(cx, cz), cx, cz});
            }
        }
        double pcx = px / 16.0, pcz = pz / 16.0;
        found.sort(java.util.Comparator.comparingDouble(a -> {
            double dx = a[1] + 0.5 - pcx, dz = a[2] + 0.5 - pcz;
            return dx * dx + dz * dz;
        }));
        List<Long> keys = new ArrayList<>(Math.min(max, found.size()));
        for (int i = 0; i < found.size() && i < max; i++) keys.add(found.get(i)[0]);
        return keys;
    }

    /**
     * Готовит снимки чанков. Будущее завершается (в фоновом потоке), когда все снимки готовы,
     * и отдаёт источник блоков для {@link Terrain}. Вызывать в основном потоке.
     */
    public CompletableFuture<Terrain.BlockSource> request(World world, Collection<Long> keys) {
        Map<Long, CompletableFuture<KindChunk>> map = worlds.computeIfAbsent(world.getName(), w -> new ConcurrentHashMap<>());
        long now = System.currentTimeMillis();
        Map<Long, CompletableFuture<KindChunk>> parts = new HashMap<>(keys.size() * 2);
        for (long key : keys) {
            CompletableFuture<KindChunk> f = map.get(key);
            boolean stale = f != null && f.isDone() && (f.isCompletedExceptionally()
                    || f.join() == null || now - f.join().takenAt > TTL_MS);
            if (f == null || stale) {
                f = new CompletableFuture<>();
                map.put(key, f);
                queue.add(new Job(world, key, f));
            }
            parts.put(key, f);
        }
        int minY = world.getMinHeight(), maxY = world.getMaxHeight();
        return CompletableFuture.allOf(parts.values().toArray(new CompletableFuture[0])).handle((v, err) -> {
            Map<Long, KindChunk> ready = new HashMap<>(parts.size() * 2);
            long used = System.currentTimeMillis();
            for (Map.Entry<Long, CompletableFuture<KindChunk>> e : parts.entrySet()) {
                KindChunk c = e.getValue().getNow(null);
                if (c != null) {
                    c.lastUsed = used;
                    ready.put(e.getKey(), c);
                }
            }
            return new Snapshot(ready, minY, maxY);
        });
    }

    /** Снимает очередные чанки в пределах бюджета тика. Вызывается таймером в основном потоке. */
    public void tick() {
        if (queue.isEmpty()) return;
        long deadline = System.nanoTime() + TICK_BUDGET_NS;
        do {
            Job job = queue.poll();
            if (job.future.isDone()) continue;
            int cx = (int) (job.key >> 32), cz = (int) job.key;
            if (!job.world.isChunkLoaded(cx, cz)) {
                // Чанк выгрузился, пока ждал очереди: для маршрута он «незагружен».
                forget(job.world.getName(), job.key, job.future);
                job.future.complete(null);
                continue;
            }
            ChunkSnapshot snap = job.world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false);
            int minY = job.world.getMinHeight(), maxY = job.world.getMaxHeight();
            long taken = System.currentTimeMillis();
            CompletableFuture<KindChunk> target = job.future;
            executor.execute(() -> {
                try {
                    target.complete(compress(snap, minY, maxY, taken));
                } catch (Throwable t) {
                    target.completeExceptionally(t);
                }
            });
        } while (!queue.isEmpty() && System.nanoTime() < deadline);
    }

    /** Удаляет давно не использованные снимки (раз в несколько секунд). */
    public void sweep() {
        long now = System.currentTimeMillis();
        for (Map<Long, CompletableFuture<KindChunk>> map : worlds.values()) {
            map.values().removeIf(f -> {
                if (!f.isDone()) return false;
                KindChunk c = f.getNow(null);
                return c == null || now - c.lastUsed > IDLE_MS;
            });
        }
    }

    /** Выключение плагина: ожидающие маршруты получат пустой рельеф и будут отброшены. */
    public void clear() {
        for (Job job : queue) job.future.complete(null);
        queue.clear();
        worlds.clear();
    }

    private static KindChunk compress(ChunkSnapshot snap, int minY, int maxY, long taken) {
        byte[][] sections = new byte[(maxY - minY + 15) >> 4][];
        for (int s = 0; s < sections.length; s++) {
            if (snap.isSectionEmpty(s)) continue;
            byte[] data = new byte[2048];
            boolean any = false;
            int y0 = minY + (s << 4), y1 = Math.min(y0 + 16, maxY);
            for (int y = y0; y < y1; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int kind = BlockKind.of(snap.getBlockType(x, y, z));
                        if (kind == BlockKind.AIR) continue;
                        int i = ((y - y0) << 8) | (z << 4) | x;
                        data[i >> 1] |= (byte) (kind << ((i & 1) << 2));
                        any = true;
                    }
                }
            }
            if (any) sections[s] = data;
        }
        return new KindChunk(sections, minY, maxY, taken);
    }

    // ---------- Сброс по изменениям мира ----------

    private void invalidate(Block b) {
        Map<Long, CompletableFuture<KindChunk>> map = worlds.get(b.getWorld().getName());
        if (map == null) return;
        CompletableFuture<KindChunk> f = map.get(RoadGraph.chunkKey(b.getX() >> 4, b.getZ() >> 4));
        // Готовящийся снимок не трогаем: он моложе события только на долю тика, а запросы уже ждут его.
        if (f != null && f.isDone()) map.remove(RoadGraph.chunkKey(b.getX() >> 4, b.getZ() >> 4), f);
    }

    private void forget(String world, long key, CompletableFuture<KindChunk> f) {
        Map<Long, CompletableFuture<KindChunk>> map = worlds.get(world);
        if (map != null) map.remove(key, f);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { invalidate(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) { invalidate(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) { for (Block b : e.blockList()) invalidate(b); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) { for (Block b : e.blockList()) invalidate(b); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent e) {
        Map<Long, CompletableFuture<KindChunk>> map = worlds.get(e.getWorld().getName());
        if (map == null) return;
        long key = RoadGraph.chunkKey(e.getChunk().getX(), e.getChunk().getZ());
        CompletableFuture<KindChunk> f = map.get(key);
        if (f != null && f.isDone()) map.remove(key, f);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent e) {
        worlds.remove(e.getWorld().getName());
    }

    // ---------- Данные ----------

    /** Виды блоков чанка по секциям 16×16×16, по полбайта; null — секция из одного воздуха. */
    private static final class KindChunk {
        final byte[][] sections;
        final int minY;
        final int maxY;
        final long takenAt;
        volatile long lastUsed;

        KindChunk(byte[][] sections, int minY, int maxY, long takenAt) {
            this.sections = sections;
            this.minY = minY;
            this.maxY = maxY;
            this.takenAt = takenAt;
            this.lastUsed = takenAt;
        }

        int kind(int x, int y, int z) {
            if (y < minY || y >= maxY) return BlockKind.AIR;
            byte[] data = sections[(y - minY) >> 4];
            if (data == null) return BlockKind.AIR;
            int i = (((y - minY) & 15) << 8) | ((z & 15) << 4) | (x & 15);
            return (data[i >> 1] >> ((i & 1) << 2)) & 15;
        }
    }

    /** Неизменяемый набор чанков для одного расчёта маршрута. */
    private record Snapshot(Map<Long, KindChunk> chunks, int minY, int maxY) implements Terrain.BlockSource {
        @Override
        public boolean loaded(int bx, int bz) {
            return chunks.containsKey(RoadGraph.chunkKey(bx >> 4, bz >> 4));
        }

        @Override
        public int kind(int x, int y, int z) {
            KindChunk c = chunks.get(RoadGraph.chunkKey(x >> 4, z >> 4));
            return c == null ? BlockKind.UNKNOWN : c.kind(x, y, z);
        }

        @Override
        public int minHeight() { return minY; }

        @Override
        public int maxHeight() { return maxY; }
    }

    /** Для отладки и /gps status: сколько чанков в кэше. */
    public int size() {
        int n = 0;
        for (Map<Long, CompletableFuture<KindChunk>> m : worlds.values()) n += m.size();
        return n;
    }
}
