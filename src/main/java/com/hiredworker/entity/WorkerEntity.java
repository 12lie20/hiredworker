package com.hiredworker.entity;

import com.hiredworker.WorkerLog;
import com.hiredworker.block.WorkerStationBlockEntity;
import com.hiredworker.network.ModNetworking;
import com.hiredworker.registry.ModItems;
import com.hiredworker.registry.ModSounds;
import com.hiredworker.worker.WorkerTags;
import com.hiredworker.worker.WorkerTask;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LeavesBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.ai.goal.SwimGoal;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.Inventories;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Direction;
import net.minecraft.world.RaycastContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.jetbrains.annotations.Nullable;

import java.util.*;

public class WorkerEntity extends PathAwareEntity {
    private static final int INVENTORY_SIZE = 18;
    private static final double WORK_SPEED = 1.30;
    private static final int MAX_TREE_LOGS = 96;
    private static final int MAX_ORE_VEIN = 64;
    private static final int[][] NEIGHBORS_26 = buildNeighbors26();

    private static int[][] buildNeighbors26() {
        List<int[]> offsets = new ArrayList<>(26);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx != 0 || dy != 0 || dz != 0) {
                        offsets.add(new int[]{dx, dy, dz});
                    }
                }
            }
        }
        return offsets.toArray(new int[0][]);
    }
    /** Owner -> their active worker, so chat orders reach only their own. */
    private static final Map<UUID, WorkerEntity> BY_OWNER = new java.util.concurrent.ConcurrentHashMap<>();

    public static WorkerEntity forOwner(UUID ownerUuid) {
        WorkerEntity worker = BY_OWNER.get(ownerUuid);
        return worker != null && worker.isAlive() && !worker.isRemoved() ? worker : null;
    }

    private final SimpleInventory inventory = new SimpleInventory(INVENTORY_SIZE);
    private final Map<BlockPos, Integer> blacklistedTargets = new HashMap<>();

    @Nullable
    private UUID ownerUuid;
    private BlockPos homePos = BlockPos.ORIGIN;
    private WorkerTask task = WorkerTask.NONE;
    private int targetCount = 0;
    private int collectedCount = 0;
    private boolean orderComplete = false;
    private int boostTicks = 0;
    private boolean noTargetNotified = false;
    private int remainingTicks = 0;
    private boolean returningHome = false;
    private boolean recallRequested = false;

    @Nullable
    private BlockPos currentTarget = null;
    private int breakProgressTicks = 0;
    private int searchCooldownTicks = 0;
    private int stuckTicks = 0;
    private Vec3d lastCheckPos = Vec3d.ZERO;
    private boolean waitingToDeposit = false;
    private boolean stationFullNotified = false;
    @Nullable
    private BlockPos breakingPos = null;

    public WorkerEntity(EntityType<? extends PathAwareEntity> entityType, World world) {
        super(entityType, world);
        this.setPersistent();
        this.setCustomNameVisible(true);
    }

    @Override
    protected void initGoals() {
        this.goalSelector.add(0, new SwimGoal(this));
    }

    public static DefaultAttributeContainer.Builder createWorkerAttributes() {
        return PathAwareEntity.createMobAttributes()
                .add(EntityAttributes.GENERIC_MAX_HEALTH, 40.0)
                .add(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.34)
                .add(EntityAttributes.GENERIC_FOLLOW_RANGE, 64.0);
    }

    public void configure(UUID ownerUuid, BlockPos homePos, WorkerTask task, int durationTicks) {
        this.ownerUuid = ownerUuid;
        this.homePos = homePos.toImmutable();
        this.task = task;
        this.remainingTicks = durationTicks;
        this.returningHome = false;
        this.recallRequested = false;
        this.currentTarget = null;
        this.targetCount = 0;
        this.collectedCount = 0;
        this.orderComplete = false;
        this.equipStack(EquipmentSlot.MAINHAND, new ItemStack(task.getTool()));
        BY_OWNER.put(ownerUuid, this);
        WorkerLog.log("HIRE owner=" + ownerUuid + " home=" + homePos.toShortString()
                + " minutes=" + (durationTicks / 1200) + " pos=" + getBlockPos().toShortString());
        updateNameTag();
    }

    /** A chat order from the owner: gather this task, optionally a quantity. */
    public void applyOrder(WorkerTask newTask, int quantity) {
        setTask(newTask);
        this.targetCount = Math.max(0, quantity);
        this.collectedCount = 0;
        this.orderComplete = false;
        this.recallRequested = false;
        this.noTargetNotified = false;
        WorkerLog.log("ORDER task=" + newTask + " quantity=" + this.targetCount
                + " pos=" + getBlockPos().toShortString());
        updateNameTag();
    }

    public int getTargetCount() {
        return targetCount;
    }

    public int getCollectedCount() {
        return collectedCount;
    }

    @Override
    public void remove(RemovalReason reason) {
        if (ownerUuid != null) {
            BY_OWNER.remove(ownerUuid, this);
        }
        super.remove(reason);
    }

    private double currentSpeed() {
        return boostTicks > 0 ? WORK_SPEED * 1.6 : WORK_SPEED;
    }

    public int getRemainingTicks() {
        return remainingTicks;
    }

    public boolean isTimerPaused() {
        return task == WorkerTask.NONE
                && !returningHome
                && !recallRequested
                && !waitingToDeposit
                && this.getBlockPos().getSquaredDistance(homePos) <= 16.0;
    }

    public WorkerTask getTask() {
        return task;
    }

    @Nullable
    public UUID getOwnerUuid() {
        return ownerUuid;
    }

    public BlockPos getHomePos() {
        return homePos;
    }

    public void setTask(WorkerTask newTask) {
        this.task = newTask;
        this.currentTarget = null;
        this.breakProgressTicks = 0;
        this.returningHome = false;
        this.waitingToDeposit = false;
        this.stuckTicks = 0;
        this.blacklistedTargets.clear();
        this.equipStack(EquipmentSlot.MAINHAND, new ItemStack(newTask.getTool()));
        updateNameTag();
    }

    public void requestRecall() {
        WorkerLog.log("RECALL pos=" + getBlockPos().toShortString()
                + " collected=" + collectedCount + "/" + targetCount);
        this.recallRequested = true;
        this.returningHome = true;
        this.currentTarget = null;
        this.breakProgressTicks = 0;
        this.stuckTicks = 0;
        this.lastCheckPos = this.getPos();
        updateNameTag();
    }

    @Override
    public boolean canImmediatelyDespawn(double distanceSquared) {
        return false;
    }

    @Override
    public boolean damage(DamageSource source, float amount) {
        // A whip hit does no damage: it cracks and speeds the worker up.
        if (!getWorld().isClient && source.getAttacker() instanceof ServerPlayerEntity player
                && player.getMainHandStack().isOf(ModItems.WHIP)) {
            boostTicks = 30 * 20;
            getWorld().playSound(null, getX(), getY(), getZ(), ModSounds.WHIP_CRACK,
                    SoundCategory.PLAYERS, 0.9f, 0.98f + getWorld().getRandom().nextFloat() * 0.06f);
            WorkerLog.log("WHIP boost by " + player.getName().getString()
                    + " pos=" + getBlockPos().toShortString());
            if (player.getUuid().equals(ownerUuid)) {
                player.sendMessage(Text.literal("[العامل] حاضر! بشتغل أسرع 30 ثانية."), false);
            }
            updateNameTag();
        }
        return false;
    }

    @Override
    protected ActionResult interactMob(PlayerEntity player, Hand hand) {
        if (!getWorld().isClient && player instanceof ServerPlayerEntity serverPlayer) {
            BlockEntity be = getWorld().getBlockEntity(homePos);
            if (be instanceof WorkerStationBlockEntity station) {
                ModNetworking.sendOpenScreen(serverPlayer, station);
            }
        }
        return ActionResult.SUCCESS;
    }

    @Override
    public void tick() {
        super.tick();
        if (getWorld().isClient || !(getWorld() instanceof ServerWorld serverWorld)) {
            return;
        }

        if (ownerUuid != null && BY_OWNER.get(ownerUuid) != this) {
            BY_OWNER.put(ownerUuid, this);
        }
        boolean paused = isTimerPaused();
        if (remainingTicks > 0 && !paused) {
            remainingTicks--;
        }
        if (boostTicks > 0) {
            boostTicks--;
        }

        if (remainingTicks <= 0 || recallRequested) {
            returningHome = true;
        }

        if (this.age % 20 == 0) {
            updateNameTag();
            blacklistedTargets.entrySet().removeIf(entry -> {
                entry.setValue(entry.getValue() - 20);
                return entry.getValue() <= 0;
            });
        }

        try {
            if (returningHome) {
                tickReturnHome(serverWorld);
            } else {
                tickGather(serverWorld);
            }
        } catch (Exception e) {
            WorkerLog.error("ERROR in worker tick pos=" + getBlockPos().toShortString()
                    + " task=" + task + " target=" + currentTarget, e);
            currentTarget = null;
            breakProgressTicks = 0;
        }
        if (this.age % 100 == 0) {
            WorkerLog.log("STATE pos=" + getBlockPos().toShortString()
                    + " task=" + task + " target=" + (currentTarget == null ? "none" : currentTarget.toShortString())
                    + " returning=" + returningHome + " collected=" + collectedCount + "/" + targetCount
                    + " secondsLeft=" + (remainingTicks / 20)
                    + " navIdle=" + this.getNavigation().isIdle());
        }
    }

    private void tickGather(ServerWorld world) {
        if (task == WorkerTask.NONE) {
            // Hired but no chat order yet: wait by the station.
            if (this.getBlockPos().getSquaredDistance(homePos) > 9.0
                    && (this.age % 20 == 0 || this.getNavigation().isIdle())) {
                this.getNavigation().startMovingTo(homePos.getX() + 0.5, homePos.getY() + 1.0, homePos.getZ() + 0.5, currentSpeed());
            }
            return;
        }
        if (isInventoryFull()) {
            returningHome = true;
            currentTarget = null;
            return;
        }

        if (currentTarget == null || !task.matches(world.getBlockState(currentTarget))) {
            currentTarget = null;
            breakProgressTicks = 0;
            if (searchCooldownTicks > 0) {
                searchCooldownTicks--;
                return;
            }
            currentTarget = findNearestTarget(world);
            searchCooldownTicks = currentTarget != null ? 10 : 60;
            if (currentTarget != null) {
                noTargetNotified = false;
                WorkerLog.log("TARGET " + currentTarget.toShortString() + " task=" + task
                        + " dist=" + String.format("%.1f", Math.sqrt(this.squaredDistanceTo(Vec3d.ofCenter(currentTarget)))));
            } else {
                WorkerLog.log("NO_TARGET task=" + task + " radius=" + task.getSearchRadius()
                        + " home=" + homePos.toShortString());
                if (!noTargetNotified) {
                    noTargetNotified = true;
                    notifyOwner(world, "[العامل] دورت حول المحطة وما لقيت " + task.getArabicName()
                            + ". قرّب المحطة منه أو غيّر الأمر، مثال: جمع لي 20 خشب تنوب");
                }
            }
            stuckTicks = 0;
            lastCheckPos = this.getPos();
            if (currentTarget == null) {
                // Idle near station if nothing found
                if (this.getBlockPos().getSquaredDistance(homePos) > 16.0) {
                    this.getNavigation().startMovingTo(homePos.getX() + 0.5, homePos.getY() + 1.0, homePos.getZ() + 0.5, currentSpeed());
                }
                return;
            }
        }

        Vec3d targetCenter = Vec3d.ofCenter(currentTarget);
        double distSq = this.squaredDistanceTo(targetCenter);

        if (distSq <= 16.0 && hasLineOfSight(world, currentTarget)) {
            this.getNavigation().stop();
            this.getLookControl().lookAt(targetCenter.x, targetCenter.y, targetCenter.z);
            double dx = targetCenter.x - this.getX();
            double dz = targetCenter.z - this.getZ();
            float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            this.setYaw(yaw);
            this.setBodyYaw(yaw);
            this.setHeadYaw(yaw);
            breakProgressTicks += boostTicks > 0 ? 2 : 1;
            stuckTicks = 0;

            if (breakProgressTicks % 6 == 1) {
                this.swingHand(Hand.MAIN_HAND, true);
            }
            breakingPos = currentTarget;
            int stage = Math.min(9, breakProgressTicks * 10 / Math.max(1, task.getBreakTicks()));
            world.setBlockBreakingInfo(this.getId(), currentTarget, stage);

            if (breakProgressTicks >= task.getBreakTicks()) {
                boolean harvested = harvestBlock(world, currentTarget);
                clearBreaking(world);
                currentTarget = null;
                breakProgressTicks = 0;
                stuckTicks = 0;
                if (!harvested) {
                    // No room for the drops: head back and deposit first
                    // instead of breaking the block and dropping loot.
                    returningHome = true;
                } else if (targetCount > 0 && collectedCount >= targetCount) {
                    orderComplete = true;
                    returningHome = true;
                    notifyOwner(world, "خلصت يا محمد، جمعت " + collectedCount + " " + task.getArabicName()
                            + " وراجع للمحطة أفرّغها.");
                }
            }
        } else {
            if (this.age % 20 == 0 || this.getNavigation().isIdle()) {
                net.minecraft.entity.ai.pathing.Path path = this.getNavigation().findPathTo(currentTarget, 2);
                if (path != null) {
                    this.getNavigation().startMovingAlong(path, currentSpeed());
                } else {
                    this.getNavigation().startMovingTo(targetCenter.x, targetCenter.y, targetCenter.z, currentSpeed());
                }
            }
            if (this.horizontalCollision && this.isOnGround()) {
                this.getJumpControl().setActive();
            }
            checkStuck();
        }
    }

    private void checkStuck() {
        if (this.age % 20 == 0) {
            if (this.getPos().squaredDistanceTo(lastCheckPos) < 0.09) {
                stuckTicks += 20;
                if (stuckTicks == 60) {
                    // One recovery attempt: jump and repath before giving up.
                    if (this.isOnGround()) {
                        this.getJumpControl().setActive();
                    }
                    this.getNavigation().stop();
                }
                if (stuckTicks >= 140 && currentTarget != null) {
                    WorkerLog.log("STUCK giving up target=" + currentTarget.toShortString()
                            + " pos=" + getBlockPos().toShortString());
                    blacklistedTargets.put(currentTarget, 600);
                    currentTarget = null;
                    breakProgressTicks = 0;
                    stuckTicks = 0;
                }
            } else {
                stuckTicks = 0;
            }
            lastCheckPos = this.getPos();
        }
    }

    private boolean harvestBlock(ServerWorld world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        if (!task.matches(state)) {
            return true;
        }
        if (task.isWood()) {
            return harvestTree(world, pos);
        }
        if (task.isOre()) {
            return harvestOreVein(world, pos);
        }
        return breakAndCollect(world, pos, state);
    }

    private boolean breakAndCollect(ServerWorld world, BlockPos pos, BlockState state) {
        ItemStack tool = new ItemStack(task.getTool());
        List<ItemStack> drops = Block.getDroppedStacks(state, world, pos, world.getBlockEntity(pos), this, tool);
        if (!canFitAll(drops)) {
            return false;
        }
        for (ItemStack drop : drops) {
            if (task.isCountedDrop(drop)) {
                collectedCount += drop.getCount();
            }
            inventory.addStack(drop);
        }
        WorkerLog.log("HARVEST " + pos.toShortString() + " drops=" + drops
                + " collected=" + collectedCount + "/" + targetCount);
        world.playSound(null, pos, state.getSoundGroup().getBreakSound(), SoundCategory.BLOCKS, 1.0f, 1.0f);
        world.breakBlock(pos, false, this);
        return true;
    }

    /**
     * Verifies a log is part of a natural tree by BFSing through connected
     * logs and requiring at least one non-persistent leaf (or nether cap) block.
     */
    private boolean isNaturalTree(ServerWorld world, BlockPos startPos) {
        BlockState startState = world.getBlockState(startPos);
        if (!task.matches(startState)) {
            return false;
        }
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> visited = new HashSet<>();
        queue.add(startPos.toImmutable());
        visited.add(startPos.toImmutable());

        while (!queue.isEmpty() && visited.size() <= MAX_TREE_LOGS) {
            BlockPos current = queue.poll();
            for (int[] off : NEIGHBORS_26) {
                BlockPos next = current.add(off[0], off[1], off[2]);
                if (visited.contains(next)) {
                    continue;
                }
                if (!world.isChunkLoaded(next.getX() >> 4, next.getZ() >> 4)) {
                    continue;
                }
                BlockState nextState = world.getBlockState(next);
                if (isNaturalLeaf(nextState)) {
                    return true;
                }
                if (visited.size() < MAX_TREE_LOGS && task.matches(nextState)) {
                    visited.add(next);
                    queue.add(next);
                }
            }
        }
        return false;
    }

    private boolean isNaturalLeaf(BlockState state) {
        if (state.isIn(WorkerTags.LEAVES)) {
            return !state.contains(LeavesBlock.PERSISTENT) || !state.get(LeavesBlock.PERSISTENT);
        }
        return state.isOf(Blocks.NETHER_WART_BLOCK)
                || state.isOf(Blocks.WARPED_WART_BLOCK)
                || state.isOf(Blocks.SHROOMLIGHT);
    }

    /**
     * Fells an entire natural tree and automatically replants saplings
     * at the trunk base positions resting on valid soil.
     */
    private boolean harvestTree(ServerWorld world, BlockPos startPos) {
        if (!isNaturalTree(world, startPos)) {
            WorkerLog.log("SKIP_STRUCTURE_LOG " + startPos.toShortString() + " (no natural leaves attached)");
            blacklistedTargets.put(startPos.toImmutable(), 1200);
            return true;
        }

        List<BlockPos> logs = collectConnected(world, startPos, MAX_TREE_LOGS,
                (pos, state) -> task.matches(state));
        if (logs.isEmpty()) {
            return true;
        }

        // Record trunk base positions sitting on plantable soil before breaking.
        Map<BlockPos, Block> replantSpots = new LinkedHashMap<>();
        for (BlockPos logPos : logs) {
            BlockPos below = logPos.down();
            BlockState belowState = world.getBlockState(below);
            if (isPlantableGround(belowState)) {
                Block sapling = WorkerTask.getSaplingForLog(world.getBlockState(logPos));
                if (sapling != null) {
                    replantSpots.put(logPos, sapling);
                }
            }
        }

        // Break bottom-to-top so trunks come down cleanly.
        logs.sort(Comparator.comparingInt(BlockPos::getY));
        boolean allFit = true;
        int broken = 0;
        for (BlockPos logPos : logs) {
            BlockState logState = world.getBlockState(logPos);
            if (!task.matches(logState)) {
                continue;
            }
            if (!breakAndCollect(world, logPos, logState)) {
                allFit = false;
                break;
            }
            broken++;
        }

        if (broken > 0 && !replantSpots.isEmpty()) {
            replantSaplings(world, replantSpots);
        }
        WorkerLog.log("TREE_FELL start=" + startPos.toShortString() + " logs=" + broken + "/" + logs.size()
                + " replants=" + replantSpots.size());
        return allFit;
    }

    private boolean isPlantableGround(BlockState state) {
        return state.isIn(WorkerTags.DIRT)
                || state.isOf(Blocks.MUD)
                || state.isOf(Blocks.MOSS_BLOCK)
                || state.isOf(Blocks.CRIMSON_NYLIUM)
                || state.isOf(Blocks.WARPED_NYLIUM);
    }

    private void replantSaplings(ServerWorld world, Map<BlockPos, Block> replantSpots) {
        for (Map.Entry<BlockPos, Block> entry : replantSpots.entrySet()) {
            BlockPos spot = entry.getKey();
            Block sapling = entry.getValue();
            if (!world.getBlockState(spot).isAir()) {
                continue;
            }
            BlockState saplingState = sapling.getDefaultState();
            if (!saplingState.canPlaceAt(world, spot)) {
                continue;
            }
            // Prefer consuming a matching sapling from the worker's inventory.
            consumeItem(sapling.asItem());
            world.setBlockState(spot, saplingState, Block.NOTIFY_ALL);
            world.playSound(null, spot, saplingState.getSoundGroup().getPlaceSound(), SoundCategory.BLOCKS, 0.8f, 1.0f);
            WorkerLog.log("REPLANT " + spot.toShortString() + " sapling=" + Registries.BLOCK.getId(sapling));
        }
    }

    private boolean consumeItem(Item item) {
        if (item == null) {
            return false;
        }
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

    /**
     * Vein-mines an entire connected ore cluster matching the current task.
     */
    private boolean harvestOreVein(ServerWorld world, BlockPos startPos) {
        BlockState startState = world.getBlockState(startPos);
        String startFamily = oreFamilyKey(startState.getBlock());
        List<BlockPos> vein = collectConnected(world, startPos, MAX_ORE_VEIN, (pos, state) -> {
            if (!task.matches(state)) {
                return false;
            }
            if (task == WorkerTask.ANY_ORE) {
                return oreFamilyKey(state.getBlock()).equals(startFamily);
            }
            return true;
        });

        boolean allFit = true;
        int broken = 0;
        for (BlockPos orePos : vein) {
            BlockState oreState = world.getBlockState(orePos);
            if (!task.matches(oreState)) {
                continue;
            }
            if (!breakAndCollect(world, orePos, oreState)) {
                allFit = false;
                break;
            }
            broken++;
        }
        WorkerLog.log("ORE_VEIN start=" + startPos.toShortString() + " blocks=" + broken + "/" + vein.size());
        return allFit;
    }

    private static String oreFamilyKey(Block block) {
        String id = Registries.BLOCK.getId(block).toString();
        return id.replace("deepslate_", "");
    }

    private List<BlockPos> collectConnected(ServerWorld world, BlockPos startPos, int limit,
                                            java.util.function.BiPredicate<BlockPos, BlockState> predicate) {
        List<BlockPos> result = new ArrayList<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> visited = new HashSet<>();
        BlockPos start = startPos.toImmutable();
        queue.add(start);
        visited.add(start);

        while (!queue.isEmpty() && result.size() < limit) {
            BlockPos current = queue.poll();
            if (!world.isChunkLoaded(current.getX() >> 4, current.getZ() >> 4)) {
                continue;
            }
            BlockState state = world.getBlockState(current);
            if (!predicate.test(current, state)) {
                continue;
            }
            result.add(current);
            for (int[] off : NEIGHBORS_26) {
                BlockPos next = current.add(off[0], off[1], off[2]);
                if (visited.size() < limit * 2 && visited.add(next)) {
                    queue.add(next);
                }
            }
        }
        return result;
    }

    private boolean canFitAll(List<ItemStack> drops) {
        List<ItemStack> simulated = new ArrayList<>();
        for (int i = 0; i < inventory.size(); i++) {
            simulated.add(inventory.getStack(i).copy());
        }
        for (ItemStack drop : drops) {
            int left = drop.getCount();
            for (ItemStack slot : simulated) {
                if (left <= 0) break;
                if (!slot.isEmpty() && ItemStack.areItemsAndComponentsEqual(slot, drop)) {
                    int add = Math.min(left, slot.getMaxCount() - slot.getCount());
                    if (add > 0) {
                        slot.increment(add);
                        left -= add;
                    }
                }
            }
            for (int i = 0; i < simulated.size() && left > 0; i++) {
                if (simulated.get(i).isEmpty()) {
                    int add = Math.min(left, drop.getMaxCount());
                    ItemStack placed = drop.copy();
                    placed.setCount(add);
                    simulated.set(i, placed);
                    left -= add;
                }
            }
            if (left > 0) {
                return false;
            }
        }
        return true;
    }

    private boolean hasLineOfSight(ServerWorld world, BlockPos pos) {
        Vec3d eye = this.getEyePos();
        Vec3d center = Vec3d.ofCenter(pos);
        BlockHitResult hit = world.raycast(new RaycastContext(
                eye, center, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE, this));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(pos);
    }

    private void clearBreaking(ServerWorld world) {
        if (breakingPos != null) {
            world.setBlockBreakingInfo(this.getId(), breakingPos, -1);
            breakingPos = null;
        }
    }

    private void tickReturnHome(ServerWorld world) {
        double distSq = this.squaredDistanceTo(homePos.getX() + 0.5, homePos.getY() + 0.5, homePos.getZ() + 0.5);
        if (distSq <= 9.0 || stuckTicks >= 200) {
            if (distSq > 9.0) {
                this.refreshPositionAndAngles(homePos.getX() + 0.5, homePos.getY() + 1.0, homePos.getZ() + 0.5, this.getYaw(), 0.0f);
            }
            if (!depositIntoStation(world)) {
                // Station full or missing: keep the items in the worker's
                // inventory and wait here instead of dropping them.
                waitingToDeposit = true;
                this.getNavigation().stop();
                if (!stationFullNotified) {
                    stationFullNotified = true;
                    notifyOwner(world, "Your worker is back but the Worker Station is full. "
                            + "Collect items to make room; the worker is waiting with the rest.");
                }
                updateNameTag();
                return;
            }
            waitingToDeposit = false;
            stationFullNotified = false;
            if (remainingTicks <= 0 || recallRequested) {
                finishAndLeave(world);
            } else if (orderComplete) {
                orderComplete = false;
                targetCount = 0;
                collectedCount = 0;
                setTask(WorkerTask.NONE);
                returningHome = false;
                stuckTicks = 0;
                BlockEntity stationBe = world.getBlockEntity(homePos);
                if (stationBe instanceof WorkerStationBlockEntity stationEntity) {
                    stationEntity.setSelectedTask(WorkerTask.NONE);
                }
                notifyOwner(world, "فرّغت الأغراض بالمحطة ووقفت العداد مؤقتاً. اكتب لي بالشات وش أجمع لك بعدها، مثال: جمع لي 20 خشب أو 10 حديد");
                updateNameTag();
            } else {
                returningHome = false;
                stuckTicks = 0;
                updateNameTag();
            }
            return;
        }

        if (this.age % 10 == 0 || this.getNavigation().isIdle()) {
            this.getNavigation().startMovingTo(homePos.getX() + 0.5, homePos.getY() + 1.0, homePos.getZ() + 0.5, currentSpeed());
        }
        if (this.age % 20 == 0) {
            if (this.getPos().squaredDistanceTo(lastCheckPos) < 0.25) {
                stuckTicks += 20;
            } else {
                stuckTicks = 0;
            }
            lastCheckPos = this.getPos();
        }
    }

    /** Returns true when everything was deposited. */
    private boolean depositIntoStation(ServerWorld world) {
        BlockEntity be = world.getBlockEntity(homePos);
        if (!(be instanceof WorkerStationBlockEntity station)) {
            return inventory.isEmpty();
        }
        station.setOwnerIfAbsent(ownerUuid);
        WorkerLog.log("DEPOSIT home=" + homePos.toShortString()
                + " storedBefore=" + station.getStoredItemCount());
        for (int i = 0; i < inventory.size(); i++) {
            ItemStack stack = inventory.getStack(i);
            if (!stack.isEmpty()) {
                ItemStack remainder = station.insertIntoStorage(stack);
                inventory.setStack(i, remainder);
            }
        }
        return inventory.isEmpty();
    }

    private void notifyOwner(ServerWorld world, String message) {
        if (ownerUuid != null) {
            ServerPlayerEntity owner = world.getServer().getPlayerManager().getPlayer(ownerUuid);
            if (owner != null) {
                owner.sendMessage(Text.literal(message), false);
            }
        }
    }

    private void finishAndLeave(ServerWorld world) {
        BlockEntity be = world.getBlockEntity(homePos);
        if (be instanceof WorkerStationBlockEntity station) {
            station.onWorkerFinished(this.getUuid());
        }
        WorkerLog.log("FINISH collected=" + collectedCount + "/" + targetCount);
        notifyOwner(world, "Your worker returned to the station and dropped off all items.");
        this.discard();
    }

    @Nullable
    private BlockPos findNearestTarget(ServerWorld world) {
        int radius = task.getSearchRadius();
        int vRange = task.getVerticalRange();
        BlockPos origin = homePos;
        BlockPos.Mutable mutable = new BlockPos.Mutable();
        // Score = distance, with a penalty for targets high above the
        // station so the worker takes the low trunk first, not the canopy.
        List<Map.Entry<BlockPos, Double>> candidates = new ArrayList<>();

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (!world.isChunkLoaded((origin.getX() + dx) >> 4, (origin.getZ() + dz) >> 4)) {
                    continue;
                }
                for (int dy = -vRange; dy <= vRange; dy++) {
                    mutable.set(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
                    if (blacklistedTargets.containsKey(mutable)) {
                        continue;
                    }
                    if (!task.matches(world.getBlockState(mutable))) {
                        continue;
                    }
                    if (!hasExposedFace(world, mutable)) {
                        continue;
                    }
                    double dSq = this.squaredDistanceTo(mutable.getX() + 0.5, mutable.getY() + 0.5, mutable.getZ() + 0.5);
                    double heightPenalty = Math.max(0, mutable.getY() - origin.getY() - 2) * 36.0;
                    candidates.add(Map.entry(mutable.toImmutable(), dSq + heightPenalty));
                }
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        candidates.sort(Map.Entry.comparingByValue());
        // Prefer the best candidate that is a natural tree (for wood) and reachable.
        BlockPos fallback = null;
        int checks = Math.min(24, candidates.size());
        for (int i = 0; i < checks; i++) {
            BlockPos candidate = candidates.get(i).getKey();
            if (task.isWood() && !isNaturalTree(world, candidate)) {
                blacklistedTargets.put(candidate, 1200);
                continue;
            }
            if (fallback == null) {
                fallback = candidate;
            }
            double dSq = this.squaredDistanceTo(Vec3d.ofCenter(candidate));
            if (dSq <= 16.0 && hasLineOfSight(world, candidate)) {
                return candidate;
            }
            if (this.getNavigation().findPathTo(candidate, 2) != null) {
                return candidate;
            }
        }
        return fallback;
    }

    /** A target buried inside solid blocks is not reachable without
     *  digging through them, so it is not a valid target. */
    private boolean hasExposedFace(ServerWorld world, BlockPos pos) {
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = pos.offset(direction);
            BlockState neighborState = world.getBlockState(neighbor);
            if (!neighborState.isOpaqueFullCube(world, neighbor)) {
                return true;
            }
        }
        return false;
    }

    private boolean isInventoryFull() {
        for (int i = 0; i < inventory.size(); i++) {
            if (inventory.getStack(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private void updateNameTag() {
        int totalSec = Math.max(0, remainingTicks / 20);
        int min = totalSec / 60;
        int sec = totalSec % 60;
        boolean paused = isTimerPaused();
        String stateLabel = waitingToDeposit ? "Station Full" : returningHome ? "Returning" : task.getDisplayName();
        String progress = targetCount > 0 && task != WorkerTask.NONE
                ? " " + collectedCount + "/" + targetCount : "";
        if (boostTicks > 0) {
            progress += " FAST";
        }
        String pausedSuffix = paused ? " PAUSED" : "";
        String label = String.format("Worker [%s%s] %02d:%02d%s", stateLabel, progress, min, sec, pausedSuffix);
        this.setCustomName(Text.literal(label));
    }

    @Override
    public void writeCustomDataToNbt(NbtCompound nbt) {
        super.writeCustomDataToNbt(nbt);
        if (ownerUuid != null) {
            nbt.putUuid("OwnerUuid", ownerUuid);
        }
        nbt.putLong("HomePos", homePos.asLong());
        nbt.putInt("TaskId", task.getId());
        nbt.putInt("RemainingTicks", remainingTicks);
        nbt.putBoolean("ReturningHome", returningHome);
        nbt.putBoolean("RecallRequested", recallRequested);
        nbt.putInt("TargetCount", targetCount);
        nbt.putInt("CollectedCount", collectedCount);
        nbt.putBoolean("OrderComplete", orderComplete);
        Inventories.writeNbt(nbt, inventory.getHeldStacks(), getWorld().getRegistryManager());
    }

    @Override
    public void readCustomDataFromNbt(NbtCompound nbt) {
        super.readCustomDataFromNbt(nbt);
        ownerUuid = nbt.containsUuid("OwnerUuid") ? nbt.getUuid("OwnerUuid") : null;
        homePos = BlockPos.fromLong(nbt.getLong("HomePos"));
        task = WorkerTask.fromId(nbt.getInt("TaskId"));
        remainingTicks = nbt.getInt("RemainingTicks");
        returningHome = nbt.getBoolean("ReturningHome");
        recallRequested = nbt.getBoolean("RecallRequested");
        targetCount = nbt.getInt("TargetCount");
        collectedCount = nbt.getInt("CollectedCount");
        orderComplete = nbt.getBoolean("OrderComplete");
        inventory.clear();
        Inventories.readNbt(nbt, inventory.getHeldStacks(), getWorld().getRegistryManager());
        this.equipStack(EquipmentSlot.MAINHAND, new ItemStack(task.getTool()));
        updateNameTag();
    }
}
