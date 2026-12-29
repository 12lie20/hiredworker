package com.hiredworker.worker;

import net.minecraft.block.BlockState;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.Heightmap;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.util.*;

/**
 * Tick-budgeted, chunk-safe resource scanner.
 * - Supports up to 96 blocks horizontal radius and down to Y = -64 for mining.
 * - Uses Heightmap for surface wood scanning.
 * - Strictly checks isChunkLoaded before reading any chunk (never force-loads).
 * - Uses ChunkSection.hasAny to skip 16x16x16 sections without matching blocks.
 * - Caches discovered targets so the worker doesn't rescan the world every task.
 */
public class SmartResourceScanner {
    public static final int MAX_HORIZONTAL_RADIUS = 96;
    private static final int CHUNKS_PER_TICK_BUDGET = 4;
    private static final int MAX_CACHE_SIZE = 128;

    private final List<BlockPos> cache = new ArrayList<>();
    private final List<int[]> chunkOffsets = new ArrayList<>();
    private int scanCursor = 0;
    private boolean scanning = false;
    private WorkerTask activeTask = WorkerTask.NONE;
    private BlockPos scanOrigin = BlockPos.ORIGIN;
    private int scanRadius = 0;

    public void reset() {
        cache.clear();
        chunkOffsets.clear();
        scanCursor = 0;
        scanning = false;
        activeTask = WorkerTask.NONE;
    }

    public boolean isScanning() {
        return scanning;
    }

    public int getCachedCount() {
        return cache.size();
    }

    public void invalidate(BlockPos pos) {
        cache.remove(pos);
    }

    public void beginScan(BlockPos origin, WorkerTask task) {
        int radius = Math.min(MAX_HORIZONTAL_RADIUS, task.getSearchRadius());
        if (radius <= 0 || task == WorkerTask.NONE) {
            reset();
            return;
        }
        this.activeTask = task;
        this.scanOrigin = origin.toImmutable();
        this.scanRadius = radius;
        this.cache.clear();
        this.chunkOffsets.clear();
        this.scanCursor = 0;

        int chunkRadius = (radius + 15) >> 4;
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                chunkOffsets.add(new int[]{dx, dz});
            }
        }
        // Scan closest chunks first so nearby resources appear immediately.
        chunkOffsets.sort(Comparator.comparingInt(a -> a[0] * a[0] + a[1] * a[1]));
        this.scanning = true;
    }

    /**
     * Advances the scan by at most CHUNKS_PER_TICK_BUDGET chunks.
     * Safe to call every tick on the Main Thread with negligible TPS impact.
     */
    public void tickScan(ServerWorld world, Map<BlockPos, Integer> blacklist) {
        if (!scanning || activeTask == WorkerTask.NONE) {
            return;
        }
        int originChunkX = scanOrigin.getX() >> 4;
        int originChunkZ = scanOrigin.getZ() >> 4;
        int minWorldY = world.getBottomY(); // -64 in Overworld
        int maxWorldY = world.getTopY() - 1;
        int processed = 0;

        while (processed < CHUNKS_PER_TICK_BUDGET && scanCursor < chunkOffsets.size()) {
            int[] offset = chunkOffsets.get(scanCursor++);
            int cx = originChunkX + offset[0];
            int cz = originChunkZ + offset[1];

            // Strict guard: never force-load unloaded chunks while scanning.
            if (!world.getChunkManager().isChunkLoaded(cx, cz)) {
                continue;
            }
            WorldChunk chunk = world.getChunk(cx, cz);
            processed++;

            if (activeTask.isWood()) {
                scanChunkWood(world, chunk, cx, cz, minWorldY, maxWorldY, blacklist);
            } else if (activeTask.isOre()) {
                scanChunkOres(world, chunk, cx, cz, minWorldY, maxWorldY, blacklist);
            }

            if (cache.size() >= MAX_CACHE_SIZE) {
                scanning = false;
                break;
            }
        }

        if (scanCursor >= chunkOffsets.size()) {
            scanning = false;
        }
    }

    private void scanChunkWood(ServerWorld world, WorldChunk chunk, int cx, int cz,
                               int minWorldY, int maxWorldY, Map<BlockPos, Integer> blacklist) {
        int baseX = cx << 4;
        int baseZ = cz << 4;
        int radiusSq = scanRadius * scanRadius;
        ChunkSection[] sections = chunk.getSectionArray();
        int bottomSectionCoord = world.getBottomSectionCoord();
        BlockPos.Mutable mutable = new BlockPos.Mutable();

        boolean netherLike = world.getDimension().hasCeiling();
        if (!netherLike) {
            // Fast surface pass via Heightmap (scans downward from tree canopy).
            for (int lx = 0; lx < 16; lx++) {
                int wx = baseX + lx;
                int dx = wx - scanOrigin.getX();
                for (int lz = 0; lz < 16; lz++) {
                    int wz = baseZ + lz;
                    int dz = wz - scanOrigin.getZ();
                    if (dx * dx + dz * dz > radiusSq) {
                        continue;
                    }
                    int surfaceY = chunk.sampleHeightmap(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, lx, lz);
                    int startY = Math.max(minWorldY, surfaceY - 1);
                    int endY = Math.min(maxWorldY, surfaceY + 8);
                    for (int y = startY; y <= endY; y++) {
                        int sectionIndex = ChunkSectionPos.getSectionCoord(y) - bottomSectionCoord;
                        if (sectionIndex < 0 || sectionIndex >= sections.length) {
                            continue;
                        }
                        ChunkSection section = sections[sectionIndex];
                        if (section == null || section.isEmpty() || !section.hasAny(activeTask::matches)) {
                            continue;
                        }
                        mutable.set(wx, y, wz);
                        BlockState state = section.getBlockState(lx, y & 15, lz);
                        if (activeTask.matches(state) && !blacklist.containsKey(mutable)
                                && hasExposedFace(world, mutable)) {
                            cache.add(mutable.toImmutable());
                            if (cache.size() >= MAX_CACHE_SIZE) {
                                return;
                            }
                            break; // Lowest surface log in this column is enough.
                        }
                    }
                }
            }
            return;
        }

        // Nether / roofed dimension fallback using ChunkSection.hasAny
        scanChunkSections(world, chunk, cx, cz,
                Math.max(minWorldY, scanOrigin.getY() - 24),
                Math.min(maxWorldY, scanOrigin.getY() + 24),
                blacklist);
    }

    private void scanChunkOres(ServerWorld world, WorldChunk chunk, int cx, int cz,
                               int minWorldY, int maxWorldY, Map<BlockPos, Integer> blacklist) {
        // Mine from Y = -64 (bottomY) up to station + 24
        int upperY = Math.min(maxWorldY, scanOrigin.getY() + 24);
        scanChunkSections(world, chunk, cx, cz, minWorldY, upperY, blacklist);
    }

    private void scanChunkSections(ServerWorld world, WorldChunk chunk, int cx, int cz,
                                   int minY, int maxY, Map<BlockPos, Integer> blacklist) {
        int baseX = cx << 4;
        int baseZ = cz << 4;
        int radiusSq = scanRadius * scanRadius;
        ChunkSection[] sections = chunk.getSectionArray();
        int bottomSectionCoord = world.getBottomSectionCoord();
        int startSection = Math.max(0, ChunkSectionPos.getSectionCoord(minY) - bottomSectionCoord);
        int endSection = Math.min(sections.length - 1, ChunkSectionPos.getSectionCoord(maxY) - bottomSectionCoord);
        BlockPos.Mutable mutable = new BlockPos.Mutable();

        for (int si = startSection; si <= endSection; si++) {
            ChunkSection section = sections[si];
            if (section == null || section.isEmpty()) {
                continue;
            }
            // Fast palette check: skips entire 16x16x16 section if it has no matching tag/block.
            if (!section.hasAny(activeTask::matches)) {
                continue;
            }
            int sectionBaseY = (si + bottomSectionCoord) << 4;
            int lyStart = Math.max(0, minY - sectionBaseY);
            int lyEnd = Math.min(15, maxY - sectionBaseY);
            for (int ly = lyStart; ly <= lyEnd; ly++) {
                int wy = sectionBaseY + ly;
                for (int lx = 0; lx < 16; lx++) {
                    int wx = baseX + lx;
                    int dx = wx - scanOrigin.getX();
                    for (int lz = 0; lz < 16; lz++) {
                        int wz = baseZ + lz;
                        int dz = wz - scanOrigin.getZ();
                        if (dx * dx + dz * dz > radiusSq) {
                            continue;
                        }
                        BlockState state = section.getBlockState(lx, ly, lz);
                        if (!activeTask.matches(state)) {
                            continue;
                        }
                        mutable.set(wx, wy, wz);
                        if (blacklist.containsKey(mutable)) {
                            continue;
                        }
                        if (!hasExposedFace(world, mutable)) {
                            continue;
                        }
                        cache.add(mutable.toImmutable());
                        if (cache.size() >= MAX_CACHE_SIZE) {
                            return;
                        }
                    }
                }
            }
        }
    }

    /**
     * Returns the closest valid cached candidates, pruning stale/mined/blacklisted entries.
     */
    public List<BlockPos> getBestCandidates(ServerWorld world, BlockPos workerPos, WorkerTask task,
                                            Map<BlockPos, Integer> blacklist, int limit) {
        if (task != activeTask) {
            return Collections.emptyList();
        }
        Iterator<BlockPos> it = cache.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if (blacklist.containsKey(pos)) {
                it.remove();
                continue;
            }
            if (!world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                continue;
            }
            if (!task.matches(world.getBlockState(pos))) {
                it.remove();
            }
        }
        if (cache.isEmpty()) {
            return Collections.emptyList();
        }
        cache.sort(Comparator.comparingDouble(pos -> {
            double dSq = pos.getSquaredDistance(workerPos);
            int dy = Math.abs(pos.getY() - workerPos.getY());
            // Strongly prefer targets on the same elevation so the worker doesn't stare up tall cliffs.
            double heightPenalty = task.isWood()
                    ? (dy > 4 ? dy * dy * 12.0 : dy * 12.0)
                    : Math.max(0, dy - 6) * 20.0;
            return dSq + heightPenalty;
        }));
        return new ArrayList<>(cache.subList(0, Math.min(limit, cache.size())));
    }

    public static boolean hasExposedFace(ServerWorld world, BlockPos pos) {
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = pos.offset(direction);
            if (!world.getChunkManager().isChunkLoaded(neighbor.getX() >> 4, neighbor.getZ() >> 4)) {
                continue;
            }
            BlockState neighborState = world.getBlockState(neighbor);
            if (!neighborState.isOpaqueFullCube(world, neighbor)) {
                return true;
            }
        }
        return false;
    }
}
