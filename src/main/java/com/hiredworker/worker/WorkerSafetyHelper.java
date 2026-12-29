package com.hiredworker.worker;

import com.hiredworker.WorkerLog;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.FoodComponent;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.LightType;
import net.minecraft.entity.mob.PathAwareEntity;

import java.util.List;
import java.util.Map;

/**
 * Safety reactions, fluid sealing, torch placement, falling-block checks,
 * danger defense (eat/shield/flee), drop pickup, and smooth look interpolation.
 */
public final class WorkerSafetyHelper {
    private WorkerSafetyHelper() {
    }

    /** True if digging targetPos would remove the block directly under the worker's feet. */
    public static boolean isDirectlyUnderFeet(PathAwareEntity worker, BlockPos targetPos) {
        if (targetPos.getY() >= worker.getBlockY()) {
            return false;
        }
        Box box = worker.getBoundingBox();
        return targetPos.getX() + 1 > box.minX && targetPos.getX() < box.maxX
                && targetPos.getZ() + 1 > box.minZ && targetPos.getZ() < box.maxZ
                && targetPos.getY() >= worker.getBlockY() - 1;
    }

    /** True if a falling block (sand, gravel, etc.) sits directly above targetPos. */
    public static boolean hasFallingBlockAbove(ServerWorld world, BlockPos targetPos) {
        BlockPos above = targetPos.up();
        if (!world.getChunkManager().isChunkLoaded(above.getX() >> 4, above.getZ() >> 4)) {
            return false;
        }
        BlockState state = world.getBlockState(above);
        return state.getBlock() instanceof FallingBlock;
    }

    /**
     * Checks all adjacent faces around targetPos before breaking it.
     * Seals adjacent lava or water sources/flows with cobblestone so the worker
     * doesn't flood or burn itself. Returns true if safe to break afterwards.
     */
    public static boolean sealAdjacentLiquids(ServerWorld world, BlockPos targetPos, SimpleInventory inventory) {
        boolean sealedAny = false;
        for (Direction dir : Direction.values()) {
            BlockPos adj = targetPos.offset(dir);
            if (!world.getChunkManager().isChunkLoaded(adj.getX() >> 4, adj.getZ() >> 4)) {
                return false;
            }
            FluidState fluid = world.getFluidState(adj);
            if (fluid.isIn(FluidTags.LAVA) || fluid.isIn(FluidTags.WATER)) {
                // Consume cobblestone if available; otherwise still seal safely.
                consumeOne(inventory, Items.COBBLESTONE);
                world.setBlockState(adj, Blocks.COBBLESTONE.getDefaultState(), Block.NOTIFY_ALL);
                world.playSound(null, adj, SoundEvents.BLOCK_STONE_PLACE, SoundCategory.BLOCKS, 0.8f, 1.0f);
                sealedAny = true;
            }
        }
        if (sealedAny) {
            WorkerLog.log("SAFETY_SEAL sealed liquid near " + targetPos.toShortString());
        }
        return true;
    }

    /** Places a torch near pos if both block and sky light are below 7 (underground). */
    public static boolean placeTorchIfDark(ServerWorld world, BlockPos pos, SimpleInventory inventory) {
        if (!world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        int blockLight = world.getLightLevel(LightType.BLOCK, pos);
        int skyLight = world.getLightLevel(LightType.SKY, pos);
        if (blockLight >= 7 || skyLight >= 7) {
            return false;
        }
        if (!world.getBlockState(pos).isAir()) {
            return false;
        }
        BlockState torchState = Blocks.TORCH.getDefaultState();
        if (!torchState.canPlaceAt(world, pos)) {
            return false;
        }
        consumeOne(inventory, Items.TORCH);
        world.setBlockState(pos, torchState, Block.NOTIFY_ALL);
        world.playSound(null, pos, SoundEvents.BLOCK_WOOD_PLACE, SoundCategory.BLOCKS, 0.7f, 1.1f);
        WorkerLog.log("TORCH placed at " + pos.toShortString() + " (light=" + blockLight + ")");
        return true;
    }

    /** Places a temporary cobblestone bridge block at pos and tracks it for cleanup on return. */
    public static boolean placeTempBridgeBlock(ServerWorld world, BlockPos pos,
                                               Map<BlockPos, Block> tempBlocks,
                                               SimpleInventory inventory) {
        if (!world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        BlockState existing = world.getBlockState(pos);
        if (!existing.isAir() && existing.getFluidState().isEmpty()) {
            return false;
        }
        Block block = Blocks.COBBLESTONE;
        consumeOne(inventory, Items.COBBLESTONE);
        world.setBlockState(pos, block.getDefaultState(), Block.NOTIFY_ALL);
        world.playSound(null, pos, SoundEvents.BLOCK_STONE_PLACE, SoundCategory.BLOCKS, 0.7f, 1.0f);
        tempBlocks.put(pos.toImmutable(), block);
        return true;
    }

    /** Removes one tracked temporary block safely without ever touching player builds. */
    public static boolean removeTempBlock(ServerWorld world, BlockPos pos, Block expectedBlock) {
        if (!world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        BlockState state = world.getBlockState(pos);
        if (state.isOf(expectedBlock)) {
            world.breakBlock(pos, false);
            return true;
        }
        return false;
    }

    /** Collects dropped ItemEntities around center directly into the worker's inventory. */
    public static int collectNearbyDrops(ServerWorld world, BlockPos center, double radius, SimpleInventory inventory) {
        Box box = new Box(center).expand(radius);
        List<ItemEntity> items = world.getEntitiesByClass(ItemEntity.class, box, ItemEntity::isAlive);
        int picked = 0;
        for (ItemEntity entity : items) {
            ItemStack stack = entity.getStack();
            if (stack.isEmpty()) {
                continue;
            }
            int before = stack.getCount();
            ItemStack remainder = inventory.addStack(stack.copy());
            int taken = before - remainder.getCount();
            if (taken > 0) {
                picked += taken;
                if (remainder.isEmpty()) {
                    entity.discard();
                } else {
                    entity.setStack(remainder);
                }
            }
        }
        return picked;
    }

    /** True if a hostile mob is dangerously close to the worker. */
    public static boolean hasNearbyThreat(ServerWorld world, PathAwareEntity worker, double radius) {
        Box box = worker.getBoundingBox().expand(radius);
        List<HostileEntity> hostiles = world.getEntitiesByClass(HostileEntity.class, box,
                mob -> mob.isAlive() && (mob.getTarget() == worker || worker.squaredDistanceTo(mob) < 36.0));
        return !hostiles.isEmpty();
    }

    /** Eats food from inventory if injured. Returns true if food was consumed. */
    public static boolean tryEatFood(PathAwareEntity worker, SimpleInventory inventory) {
        if (worker.getHealth() >= worker.getMaxHealth() - 2.0f) {
            return false;
        }
        for (int i = 0; i < inventory.size(); i++) {
            ItemStack stack = inventory.getStack(i);
            if (stack.isEmpty()) {
                continue;
            }
            FoodComponent food = stack.get(DataComponentTypes.FOOD);
            if (food != null) {
                float heal = Math.max(2.0f, food.nutrition());
                worker.heal(heal);
                worker.getWorld().playSound(null, worker.getX(), worker.getY(), worker.getZ(),
                        SoundEvents.ENTITY_GENERIC_EAT, SoundCategory.NEUTRAL, 0.8f, 1.0f);
                stack.decrement(1);
                if (stack.isEmpty()) {
                    inventory.setStack(i, ItemStack.EMPTY);
                }
                return true;
            }
        }
        return false;
    }

    /** Equips a shield in offhand if available in inventory and raises it while threatened. */
    public static void setShieldRaised(PathAwareEntity worker, SimpleInventory inventory, boolean raised) {
        if (raised) {
            if (!worker.getOffHandStack().isOf(Items.SHIELD)) {
                for (int i = 0; i < inventory.size(); i++) {
                    ItemStack stack = inventory.getStack(i);
                    if (stack.isOf(Items.SHIELD)) {
                        worker.equipStack(EquipmentSlot.OFFHAND, stack.copy());
                        inventory.setStack(i, ItemStack.EMPTY);
                        break;
                    }
                }
            }
            if (worker.getOffHandStack().isOf(Items.SHIELD) && !worker.isUsingItem()) {
                worker.setCurrentHand(Hand.OFF_HAND);
            }
        } else if (worker.isUsingItem() && worker.getActiveHand() == Hand.OFF_HAND) {
            worker.stopUsingItem();
        }
    }

    /** Smoothly interpolates worker yaw and pitch toward a target point. */
    public static void smoothLookAt(PathAwareEntity worker, Vec3d target, float maxYawStep, float maxPitchStep) {
        double dx = target.x - worker.getX();
        double dy = target.y - worker.getEyeY();
        double dz = target.z - worker.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);

        float targetYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float targetPitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));

        float yawDiff = MathHelper.wrapDegrees(targetYaw - worker.getYaw());
        float nextYaw = worker.getYaw() + MathHelper.clamp(yawDiff, -maxYawStep, maxYawStep);

        float pitchDiff = MathHelper.wrapDegrees(targetPitch - worker.getPitch());
        float nextPitch = MathHelper.clamp(
                worker.getPitch() + MathHelper.clamp(pitchDiff, -maxPitchStep, maxPitchStep),
                -90.0f, 90.0f);

        worker.setYaw(nextYaw);
        worker.setBodyYaw(nextYaw);
        worker.setHeadYaw(nextYaw);
        worker.setPitch(nextPitch);
    }

    private static boolean consumeOne(SimpleInventory inventory, net.minecraft.item.Item item) {
        for (int i = 0; i < inventory.size(); i++) {
            ItemStack stack = inventory.getStack(i);
            if (!stack.isEmpty() && stack.isOf(item)) {
                stack.decrement(1);
                if (stack.isEmpty()) {
                    inventory.setStack(i, ItemStack.EMPTY);
                }
                return true;
            }
        }
        return false;
    }
}
