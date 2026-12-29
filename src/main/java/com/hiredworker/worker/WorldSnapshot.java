package com.hiredworker.worker;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LeavesBlock;
import net.minecraft.block.SnowBlock;
import net.minecraft.fluid.FluidState;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;

/**
 * Immutable numeric snapshot of a bounded 3D region of the world.
 * Captured ONLY on the Main Thread so background A* pathfinding never
 * touches World, BlockState, Chunks, or Entities off-thread.
 */
public final class WorldSnapshot {
    public static final byte PASSABLE = 0;
    public static final byte SOLID = 1;
    public static final byte HAZARD = 2;
    public static final byte WATER = 3;
    public static final byte UNLOADED = 4;
    /** Natural tree leaves that the worker can clear to reach a trunk. */
    public static final byte FOLIAGE = 5;

    private final int originX;
    private final int originY;
    private final int originZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final byte[] cells;

    private WorldSnapshot(int originX, int originY, int originZ, int sizeX, int sizeY, int sizeZ, byte[] cells) {
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.cells = cells;
    }

    /**
     * Captures an immutable collision snapshot enclosing start and goal on the Main Thread.
     */
    public static WorldSnapshot capture(ServerWorld world, BlockPos start, BlockPos goal, int padXZ, int padY) {
        int maxSpanXZ = 56;
        int maxSpanY = 40;

        int rawMinX = Math.min(start.getX(), goal.getX()) - padXZ;
        int rawMaxX = Math.max(start.getX(), goal.getX()) + padXZ;
        int rawMinY = Math.max(world.getBottomY(), Math.min(start.getY(), goal.getY()) - padY);
        int rawMaxY = Math.min(world.getTopY() - 1, Math.max(start.getY(), goal.getY()) + padY);
        int rawMinZ = Math.min(start.getZ(), goal.getZ()) - padXZ;
        int rawMaxZ = Math.max(start.getZ(), goal.getZ()) + padXZ;

        // Clamp window centered on start if goal is far away (supports Partial Path Stitching).
        if (rawMaxX - rawMinX + 1 > maxSpanXZ) {
            rawMinX = start.getX() - maxSpanXZ / 2;
            rawMaxX = rawMinX + maxSpanXZ - 1;
        }
        if (rawMaxZ - rawMinZ + 1 > maxSpanXZ) {
            rawMinZ = start.getZ() - maxSpanXZ / 2;
            rawMaxZ = rawMinZ + maxSpanXZ - 1;
        }
        if (rawMaxY - rawMinY + 1 > maxSpanY) {
            rawMinY = Math.max(world.getBottomY(), start.getY() - maxSpanY / 2);
            rawMaxY = Math.min(world.getTopY() - 1, rawMinY + maxSpanY - 1);
        }

        int sizeX = rawMaxX - rawMinX + 1;
        int sizeY = rawMaxY - rawMinY + 1;
        int sizeZ = rawMaxZ - rawMinZ + 1;
        byte[] cells = new byte[sizeX * sizeY * sizeZ];
        BlockPos.Mutable mutable = new BlockPos.Mutable();

        for (int dx = 0; dx < sizeX; dx++) {
            int wx = rawMinX + dx;
            for (int dz = 0; dz < sizeZ; dz++) {
                int wz = rawMinZ + dz;
                boolean loaded = world.getChunkManager().isChunkLoaded(wx >> 4, wz >> 4);
                for (int dy = 0; dy < sizeY; dy++) {
                    int idx = index(dx, dy, dz, sizeY, sizeZ);
                    if (!loaded) {
                        cells[idx] = UNLOADED;
                        continue;
                    }
                    int wy = rawMinY + dy;
                    mutable.set(wx, wy, wz);
                    BlockState state = world.getBlockState(mutable);
                    cells[idx] = classify(world, mutable, state);
                }
            }
        }
        return new WorldSnapshot(rawMinX, rawMinY, rawMinZ, sizeX, sizeY, sizeZ, cells);
    }

    private static byte classify(ServerWorld world, BlockPos pos, BlockState state) {
        FluidState fluid = state.getFluidState();
        if (fluid.isIn(FluidTags.LAVA)) {
            return HAZARD;
        }
        if (state.isOf(Blocks.FIRE) || state.isOf(Blocks.SOUL_FIRE)
                || state.isOf(Blocks.MAGMA_BLOCK) || state.isOf(Blocks.CACTUS)
                || state.isOf(Blocks.SWEET_BERRY_BUSH) || state.isOf(Blocks.WITHER_ROSE)
                || state.isOf(Blocks.CAMPFIRE) || state.isOf(Blocks.SOUL_CAMPFIRE)) {
            return HAZARD;
        }
        // Natural leaves (never player-placed) can be pushed/cleared to reach tree trunks.
        if (isClearableFoliage(state)) {
            return FOLIAGE;
        }
        if (isWalkThrough(world, pos, state)) {
            return fluid.isIn(FluidTags.WATER) ? WATER : PASSABLE;
        }
        return SOLID;
    }

    /** True for natural leaves/nether caps (ignores player-placed persistent leaves). */
    public static boolean isClearableFoliage(BlockState state) {
        if (state.isIn(BlockTags.LEAVES)) {
            return !state.contains(LeavesBlock.PERSISTENT) || !state.get(LeavesBlock.PERSISTENT);
        }
        return state.isOf(Blocks.NETHER_WART_BLOCK) || state.isOf(Blocks.WARPED_WART_BLOCK);
    }

    /** True if the worker can walk through this block (air, thin snow layers, carpets, flowers, etc.). */
    public static boolean isWalkThrough(ServerWorld world, BlockPos pos, BlockState state) {
        if (state.isOf(Blocks.SNOW)) {
            return state.get(SnowBlock.LAYERS) <= 2;
        }
        VoxelShape shape = state.getCollisionShape(world, pos);
        if (shape.isEmpty()) {
            return true;
        }
        // Low shapes (thin snow, carpets, trapdoors, rails, etc.) do not block walking.
        return shape.getMax(Direction.Axis.Y) <= 0.35;
    }

    private static int index(int dx, int dy, int dz, int sizeY, int sizeZ) {
        return (dx * sizeZ + dz) * sizeY + dy;
    }

    public boolean inBounds(int x, int y, int z) {
        int dx = x - originX;
        int dy = y - originY;
        int dz = z - originZ;
        return dx >= 0 && dx < sizeX && dy >= 0 && dy < sizeY && dz >= 0 && dz < sizeZ;
    }

    public byte get(int x, int y, int z) {
        int dx = x - originX;
        int dy = y - originY;
        int dz = z - originZ;
        if (dx < 0 || dx >= sizeX || dy < 0 || dy >= sizeY || dz < 0 || dz >= sizeZ) {
            return UNLOADED;
        }
        return cells[index(dx, dy, dz, sizeY, sizeZ)];
    }

    public boolean isPassableBody(int x, int y, int z) {
        byte c = get(x, y, z);
        return c == PASSABLE || c == WATER || c == FOLIAGE;
    }

    /** True if a 2-block-tall worker can stand at (x, y, z) safely. */
    public boolean canStandAt(int x, int y, int z) {
        if (!isPassableBody(x, y, z)) {
            return false;
        }
        if (!isPassableBody(x, y + 1, z)) {
            return false;
        }
        byte below = get(x, y - 1, z);
        return below == SOLID || (get(x, y, z) == WATER && (below == WATER || below == SOLID));
    }

    public boolean isSafeForStep(int x, int y, int z) {
        return isPassableBody(x, y, z) && isPassableBody(x, y + 1, z);
    }

    public boolean isHazard(int x, int y, int z) {
        return get(x, y, z) == HAZARD;
    }

    public boolean isSolid(int x, int y, int z) {
        return get(x, y, z) == SOLID;
    }
}
