package com.gpsnavigation.route;

import com.gpsnavigation.path.RoadGraph;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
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

public final class TerrainCache implements Listener {
    private static final long TTL_MS = 30000L;
    private static final long IDLE_MS = 120000L;
    private static final long TICK_BUDGET_NS = 2000000L;
    private final Executor executor;
    private final Map<String, Map<Long, CompletableFuture<KindChunk>>> worlds = new ConcurrentHashMap<>();
    private final ArrayDeque<Job> queue = new ArrayDeque<>();

    public TerrainCache(Executor executor) {
        this.executor = executor;
    }

    public static List<Long> loadedChunks(World world, double minX, double minZ, double maxX, double maxZ, double px, double pz, int max) {
        int cx0 = (int)Math.floor(minX) >> 4;
        int cx1 = (int)Math.floor(maxX) >> 4;
        int cz0 = (int)Math.floor(minZ) >> 4;
        int cz1 = (int)Math.floor(maxZ) >> 4;
        List<long[]> found = new ArrayList<>();
        long area = (long)(cx1 - cx0 + 1) * (long)(cz1 - cz0 + 1);
        if (area <= 4096L) {
            for (int cx = cx0; cx <= cx1; ++cx) {
                for (int cz = cz0; cz <= cz1; ++cz) {
                    if (!world.isChunkLoaded(cx, cz)) continue;
                    found.add(new long[]{RoadGraph.chunkKey(cx, cz), cx, cz});
                }
            }
        } else {
            for (Chunk c : world.getLoadedChunks()) {
                int cx = c.getX();
                int cz = c.getZ();
                if (cx < cx0 || cx > cx1 || cz < cz0 || cz > cz1) continue;
                found.add(new long[]{RoadGraph.chunkKey(cx, cz), cx, cz});
            }
        }
        double pcx = px / 16.0;
        double pcz = pz / 16.0;
        found.sort(Comparator.comparingDouble(a -> {
            double dx = (double)a[1] + 0.5 - pcx;
            double dz = (double)a[2] + 0.5 - pcz;
            return dx * dx + dz * dz;
        }));
        List<Long> keys = new ArrayList<>(Math.min(max, found.size()));
        for (int i = 0; i < found.size() && i < max; ++i) {
            keys.add(((long[])found.get(i))[0]);
        }
        return keys;
    }

    public CompletableFuture<Terrain.BlockSource> request(World world, Collection<Long> keys) {
        Map<Long, CompletableFuture<KindChunk>> map = this.worlds.computeIfAbsent(world.getName(), w -> new ConcurrentHashMap<>());
        long now = System.currentTimeMillis();
        Map<Long, CompletableFuture<KindChunk>> parts = new HashMap<>(keys.size() * 2);
        for (long key : keys) {
            CompletableFuture<KindChunk> f = map.get(key);
            boolean stale = f != null && f.isDone() && (f.isCompletedExceptionally() || f.join() == null || now - f.join().takenAt > 30000L);
            if (f == null || stale) {
                f = new CompletableFuture<>();
                map.put(key, f);
                this.queue.add(new Job(world, key, f));
            }
            parts.put(key, f);
        }
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight();
        return CompletableFuture.allOf(parts.values().toArray(new CompletableFuture[0])).handle((v, err) -> {
            Map<Long, KindChunk> ready = new HashMap<>(parts.size() * 2);
            long used = System.currentTimeMillis();
            for (Map.Entry<Long, CompletableFuture<KindChunk>> e : parts.entrySet()) {
                KindChunk c = e.getValue().getNow(null);
                if (c == null) continue;
                c.lastUsed = used;
                ready.put((Long)e.getKey(), c);
            }
            return new Snapshot(ready, minY, maxY);
        });
    }

    public void tick() {
        if (this.queue.isEmpty()) {
            return;
        }
        long deadline = System.nanoTime() + 2000000L;
        do {
            Job job = this.queue.poll();
            if (job.future.isDone()) continue;
            int cx = (int)(job.key >> 32);
            int cz = (int)job.key;
            if (!job.world.isChunkLoaded(cx, cz)) {
                this.forget(job.world.getName(), job.key, job.future);
                job.future.complete(null);
                continue;
            }
            ChunkSnapshot snap = job.world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false);
            int minY = job.world.getMinHeight();
            int maxY = job.world.getMaxHeight();
            long taken = System.currentTimeMillis();
            CompletableFuture<KindChunk> target = job.future;
            this.executor.execute(() -> {
                try {
                    target.complete(TerrainCache.compress(snap, minY, maxY, taken));
                }
                catch (Throwable t) {
                    target.completeExceptionally(t);
                }
            });
        } while (!this.queue.isEmpty() && System.nanoTime() < deadline);
    }

    public void sweep() {
        long now = System.currentTimeMillis();
        for (Map<Long, CompletableFuture<KindChunk>> map : this.worlds.values()) {
            map.values().removeIf(f -> {
                if (!f.isDone()) {
                    return false;
                }
                KindChunk c = f.getNow(null);
                return c == null || now - c.lastUsed > 120000L;
            });
        }
    }

    public void clear() {
        for (Job job : this.queue) {
            job.future.complete(null);
        }
        this.queue.clear();
        this.worlds.clear();
    }

    private static KindChunk compress(ChunkSnapshot snap, int minY, int maxY, long taken) {
        byte[][] sections = new byte[maxY - minY + 15 >> 4][];
        for (int s = 0; s < sections.length; ++s) {
            if (snap.isSectionEmpty(s)) continue;
            byte[] data = new byte[2048];
            boolean any = false;
            int y0 = minY + (s << 4);
            int y1 = Math.min(y0 + 16, maxY);
            for (int y = y0; y < y1; ++y) {
                for (int z = 0; z < 16; ++z) {
                    for (int x = 0; x < 16; ++x) {
                        int kind = BlockKind.of(snap.getBlockType(x, y, z));
                        if (kind == 0) continue;
                        int i = y - y0 << 8 | z << 4 | x;
                        int n = i >> 1;
                        data[n] = (byte)(data[n] | (byte)(kind << ((i & 1) << 2)));
                        any = true;
                    }
                }
            }
            if (!any) continue;
            sections[s] = data;
        }
        return new KindChunk(sections, minY, maxY, taken);
    }

    private void invalidate(Block b) {
        Map<Long, CompletableFuture<KindChunk>> map = this.worlds.get(b.getWorld().getName());
        if (map == null) {
            return;
        }
        CompletableFuture<KindChunk> f = map.get(RoadGraph.chunkKey(b.getX() >> 4, b.getZ() >> 4));
        if (f != null && f.isDone()) {
            map.remove(RoadGraph.chunkKey(b.getX() >> 4, b.getZ() >> 4), f);
        }
    }

    private void forget(String world, long key, CompletableFuture<KindChunk> f) {
        Map<Long, CompletableFuture<KindChunk>> map = this.worlds.get(world);
        if (map != null) {
            map.remove(key, f);
        }
    }

    @EventHandler(priority=EventPriority.MONITOR, ignoreCancelled=true)
    public void onBreak(BlockBreakEvent e) {
        this.invalidate(e.getBlock());
    }

    @EventHandler(priority=EventPriority.MONITOR, ignoreCancelled=true)
    public void onPlace(BlockPlaceEvent e) {
        this.invalidate(e.getBlock());
    }

    @EventHandler(priority=EventPriority.MONITOR, ignoreCancelled=true)
    public void onExplode(EntityExplodeEvent e) {
        for (Block b : e.blockList()) {
            this.invalidate(b);
        }
    }

    @EventHandler(priority=EventPriority.MONITOR, ignoreCancelled=true)
    public void onBlockExplode(BlockExplodeEvent e) {
        for (Block b : e.blockList()) {
            this.invalidate(b);
        }
    }

    @EventHandler(priority=EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent e) {
        Map<Long, CompletableFuture<KindChunk>> map = this.worlds.get(e.getWorld().getName());
        if (map == null) {
            return;
        }
        long key = RoadGraph.chunkKey(e.getChunk().getX(), e.getChunk().getZ());
        CompletableFuture<KindChunk> f = map.get(key);
        if (f != null && f.isDone()) {
            map.remove(key, f);
        }
    }

    @EventHandler(priority=EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent e) {
        this.worlds.remove(e.getWorld().getName());
    }

    public int size() {
        int n = 0;
        for (Map<Long, CompletableFuture<KindChunk>> m : this.worlds.values()) {
            n += m.size();
        }
        return n;
    }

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
            if (y < this.minY || y >= this.maxY) {
                return 0;
            }
            byte[] data = this.sections[y - this.minY >> 4];
            if (data == null) {
                return 0;
            }
            int i = (y - this.minY & 0xF) << 8 | (z & 0xF) << 4 | x & 0xF;
            return data[i >> 1] >> ((i & 1) << 2) & 0xF;
        }
    }

    private record Job(World world, long key, CompletableFuture<KindChunk> future) {
    }

    private record Snapshot(Map<Long, KindChunk> chunks, int minY, int maxY) implements Terrain.BlockSource
    {
        @Override
        public boolean loaded(int bx, int bz) {
            return this.chunks.containsKey(RoadGraph.chunkKey(bx >> 4, bz >> 4));
        }

        @Override
        public int kind(int x, int y, int z) {
            KindChunk c = this.chunks.get(RoadGraph.chunkKey(x >> 4, z >> 4));
            return c == null ? 9 : c.kind(x, y, z);
        }

        @Override
        public int minHeight() {
            return this.minY;
        }

        @Override
        public int maxHeight() {
            return this.maxY;
        }
    }
}
