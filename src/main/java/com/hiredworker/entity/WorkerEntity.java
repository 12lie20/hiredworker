package com.hiredworker.entity;

import com.hiredworker.WorkerLog;
import com.hiredworker.block.WorkerStationBlockEntity;
import com.hiredworker.network.ModNetworking;
import com.hiredworker.registry.ModItems;
import com.hiredworker.registry.ModSounds;
import com.hiredworker.worker.SafeAStarPathfinder;
import com.hiredworker.worker.SmartResourceScanner;
import com.hiredworker.worker.WorkerSafetyHelper;
import com.hiredworker.worker.WorkerTags;
import com.hiredworker.worker.WorkerTask;
import com.hiredworker.worker.WorldSnapshot;
import java.util.concurrent.CompletableFuture;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LeavesBlock;
import net.minecraft.block.SnowBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.mob.HostileEntity;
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
    private final SmartResourceScanner scanner = new SmartResourceScanner();
    private final Map<BlockPos, Block> tempPlacedBlocks = new LinkedHashMap<>();

    @Nullable
    private CompletableFuture<SafeAStarPathfinder.PathResult> pendingPath = null;
    private List<BlockPos> currentPath = Collections.emptyList();
    private int pathIndex = 0;
    private boolean pathIsPartial = false;
    private int pathCooldownTicks = 0;
    private int consecutivePathFails = 0;
    private double bestPartialDistSq = Double.MAX_VALUE;
    private int partialStallCount = 0;
    private Vec3d stuckAnchorPos = Vec3d.ZERO;
    private int stuckAnchorTicks = 0;
    private int leafClearCooldownTicks = 0;
    @Nullable
    private BlockPos pathGoal = null;

    private boolean fleeingDanger = false;
    private boolean dangerNotified = false;
    private int torchCooldownTicks = 0;
    private int sneakCooldownTicks = 0;
    private int dangerCooldownTicks = 0;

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
        this.fleeingDanger = false;
        this.dangerNotified = false;
        this.currentTarget = null;
        this.targetCount = 0;
        this.collectedCount = 0;
        this.orderComplete = false;
        this.scanner.reset();
        resetPathState();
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
        resetPathState();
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
        this.scanner.reset();
        resetPathState();
        this.fleeingDanger = false;
        this.dangerNotified = false;
        this.equipStack(EquipmentSlot.MAINHAND, new ItemStack(newTask.getTool()));
        updateNameTag();
    }

    private void resetPathState() {
        if (pendingPath != null) {
            pendingPath.cancel(false);
            pendingPath = null;
        }
        currentPath = Collections.emptyList();
        pathIndex = 0;
        pathIsPartial = false;
        pathGoal = null;
        pathCooldownTicks = 0;
        consecutivePathFails = 0;
        bestPartialDistSq = Double.MAX_VALUE;
        partialStallCount = 0;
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
            return false;
        }
        // Hostile mobs can trigger danger reactions, but clamp health so paid gear/items aren't lost unfairly.
        if (!getWorld().isClient && source.getAttacker() instanceof HostileEntity && getWorld() instanceof ServerWorld) {
            float effective = amount;
            if (this.getOffHandStack().isOf(net.minecraft.item.Items.SHIELD) && this.isUsingItem()) {
                effective *= 0.25f;
            }
            float newHealth = Math.max(4.0f, this.getHealth() - effective);
            this.setHealth(newHealth);
            WorkerSafetyHelper.tryEatFood(this, inventory);
            if (newHealth <= this.getMaxHealth() * 0.55f) {
                fleeingDanger = true;
                returningHome = true;
                currentTarget = null;
                clearBreaking((ServerWorld) getWorld());
                resetPathState();
            }
            return true;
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
        if (pathCooldownTicks > 0) {
            pathCooldownTicks--;
        }
        if (torchCooldownTicks > 0) {
            torchCooldownTicks--;
        }
        if (sneakCooldownTicks > 0) {
            sneakCooldownTicks--;
        } else if (this.isSneaking()) {
            this.setSneaking(false);
        }
        if (dangerCooldownTicks > 0) {
            dangerCooldownTicks--;
        }
        if (leafClearCooldownTicks > 0) {
            leafClearCooldownTicks--;
        }

        // Danger check: raise shield, eat if hurt, and flee back to station when threatened.
        if (this.age % 10 == 0) {
            boolean threat = WorkerSafetyHelper.hasNearbyThreat(serverWorld, this, 9.0);
            if (threat) {
                WorkerSafetyHelper.setShieldRaised(this, inventory, true);
                WorkerSafetyHelper.tryEatFood(this, inventory);
                if (this.getHealth() < this.getMaxHealth() * 0.65f || !returningHome) {
                    if (!fleeingDanger && this.getBlockPos().getSquaredDistance(homePos) > 16.0) {
                        fleeingDanger = true;
                        dangerCooldownTicks = 120;
                        returningHome = true;
                        currentTarget = null;
                        clearBreaking(serverWorld);
                        resetPathState();
                        if (!dangerNotified) {
                            dangerNotified = true;
                            notifyOwner(serverWorld, "[العامل] في خطر قريب، برفع الدرع وأرجع للمحطة.");
                        }
                    }
                }
            } else {
                WorkerSafetyHelper.setShieldRaised(this, inventory, false);
                if (this.getHealth() < this.getMaxHealth() - 2.0f) {
                    WorkerSafetyHelper.tryEatFood(this, inventory);
                }
                if (fleeingDanger && dangerCooldownTicks <= 0) {
                    fleeingDanger = false;
                    dangerNotified = false;
                }
            }
        }

        // Pick up any dropped items right around the worker.
        if (this.age % 20 == 0 && !isInventoryFull()) {
            WorkerSafetyHelper.collectNearbyDrops(serverWorld, this.getBlockPos(), 3.5, inventory);
        }

        // Place torches underground when dark.
        if (torchCooldownTicks <= 0 && task.isOre() && !returningHome) {
            if (WorkerSafetyHelper.placeTorchIfDark(serverWorld, this.getBlockPos(), inventory)) {
                torchCooldownTicks = 100;
            } else {
                torchCooldownTicks = 30;
            }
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
            if (this.getBlockPos().getSquaredDistance(homePos) > 9.0) {
                followSafePath(world, homePos.up(), 2.5);
            } else {
                resetPathState();
            }
            return;
        }
        if (isInventoryFull()) {
            returningHome = true;
            currentTarget = null;
            resetPathState();
            return;
        }

        // Advance tick-budgeted chunk scan every tick (never force-loads chunks).
        scanner.tickScan(world, blacklistedTargets);

        if (currentTarget == null || blacklistedTargets.containsKey(currentTarget)
                || !task.matches(world.getBlockState(currentTarget))
                || WorkerSafetyHelper.isDirectlyUnderFeet(this, currentTarget)) {
            currentTarget = null;
            breakProgressTicks = 0;
            if (searchCooldownTicks > 0) {
                searchCooldownTicks--;
                return;
            }
            currentTarget = findNearestTarget(world);
            searchCooldownTicks = currentTarget != null ? 10 : (scanner.isScanning() ? 10 : 50);
            if (currentTarget != null) {
                noTargetNotified = false;
                resetPathState();
                WorkerLog.log("TARGET " + currentTarget.toShortString() + " task=" + task
                        + " cached=" + scanner.getCachedCount()
                        + " dist=" + String.format("%.1f", Math.sqrt(this.squaredDistanceTo(Vec3d.ofCenter(currentTarget)))));
            } else if (!scanner.isScanning()) {
                WorkerLog.log("NO_TARGET task=" + task + " radius=" + task.getSearchRadius()
                        + " home=" + homePos.toShortString());
                if (!noTargetNotified) {
                    noTargetNotified = true;
                    notifyOwner(world, "[العامل] دورت حول المحطة وما لقيت " + task.getArabicName()
                            + ". قرّب المحطة منه أو غيّر الأمر.");
                }
            }
            stuckTicks = 0;
            stuckAnchorTicks = 0;
            stuckAnchorPos = this.getPos();
            lastCheckPos = this.getPos();
            if (currentTarget == null) {
                if (this.getBlockPos().getSquaredDistance(homePos) > 16.0) {
                    followSafePath(world, homePos.up(), 3.0);
                }
                return;
            }
        }

        Vec3d targetCenter = Vec3d.ofCenter(currentTarget);
        double distSq = this.squaredDistanceTo(targetCenter);
        boolean canSee = hasLineOfSight(world, currentTarget);

        // If close to a wood target and natural leaves block our view, clear them right away.
        if (task.isWood() && !canSee && distSq <= 20.25 && leafClearCooldownTicks <= 0) {
            if (clearObstructingFoliage(world, currentTarget)) {
                leafClearCooldownTicks = 4;
                canSee = hasLineOfSight(world, currentTarget);
            }
        }

        // Stand within 3.5-4.0 blocks reach with clear Raycast line of sight.
        if (distSq <= 16.0 && canSee) {
            this.getNavigation().stop();
            resetPathState();
            WorkerSafetyHelper.smoothLookAt(this, targetCenter, 18.0f, 12.0f);
            breakProgressTicks += boostTicks > 0 ? 2 : 1;
            stuckTicks = 0;
            stuckAnchorTicks = 0;
            stuckAnchorPos = this.getPos();

            if (breakProgressTicks % 6 == 1) {
                this.swingHand(Hand.MAIN_HAND, true);
            }
            breakingPos = currentTarget;
            int stage = Math.min(9, breakProgressTicks * 10 / Math.max(1, task.getBreakTicks()));
            world.setBlockBreakingInfo(this.getId(), currentTarget, stage);

            if (breakProgressTicks >= task.getBreakTicks()) {
                boolean harvested = harvestBlock(world, currentTarget);
                clearBreaking(world);
                scanner.invalidate(currentTarget);
                currentTarget = null;
                breakProgressTicks = 0;
                stuckTicks = 0;
                if (!harvested) {
                    returningHome = true;
                } else if (targetCount > 0 && collectedCount >= targetCount) {
                    orderComplete = true;
                    returningHome = true;
                    notifyOwner(world, "خلصت، جمعت " + collectedCount + " " + task.getArabicName()
                            + " وراجع للمحطة أفرّغها.");
                }
            }
        } else {
            // If already close but sight is blocked, tighten acceptRadius so A* moves around the obstacle.
            double acceptRadius = (distSq <= 16.0 && !canSee) ? 1.6 : 3.6;
            followSafePath(world, currentTarget, acceptRadius);
            checkStuck();
        }
    }

    /**
     * Thread-isolated A* navigation with Partial Path Stitching and
     * Main-Thread block re-verification before executing each step.
     */
    private void followSafePath(ServerWorld world, BlockPos goal, double acceptRadius) {
        // Consume finished background A* computation on the Main Thread.
        if (pendingPath != null && pendingPath.isDone()) {
            try {
                SafeAStarPathfinder.PathResult result = pendingPath.getNow(SafeAStarPathfinder.PathResult.EMPTY);
                if (!result.isEmpty()) {
                    BlockPos endNode = result.nodes().get(result.nodes().size() - 1);
                    double endDistSq = endNode.getSquaredDistance(goal);
                    if (result.partial()) {
                        if (endDistSq < bestPartialDistSq - 4.0) {
                            bestPartialDistSq = endDistSq;
                            partialStallCount = 0;
                        } else {
                            partialStallCount++;
                        }
                    } else {
                        bestPartialDistSq = Double.MAX_VALUE;
                        partialStallCount = 0;
                    }

                    if (result.partial() && partialStallCount >= 2 && !returningHome && currentTarget != null) {
                        blacklistUnreachableTarget(currentTarget, "partial path stalled");
                        pendingPath = null;
                        return;
                    }

                    currentPath = result.nodes();
                    pathIndex = 0;
                    pathIsPartial = result.partial();
                    pathGoal = goal.toImmutable();
                    consecutivePathFails = 0;
                } else {
                    currentPath = Collections.emptyList();
                    pathIsPartial = false;
                    consecutivePathFails++;
                    pathCooldownTicks = 15;
                    this.getNavigation().stop();
                    if (!returningHome && currentTarget != null && consecutivePathFails >= 2) {
                        blacklistUnreachableTarget(currentTarget, "A* returned no path");
                        pendingPath = null;
                        return;
                    }
                }
            } catch (Exception e) {
                currentPath = Collections.emptyList();
                consecutivePathFails++;
                pathCooldownTicks = 20;
            }
            pendingPath = null;
        }

        // Launch a new async A* request using an immutable Main-Thread snapshot.
        boolean needPath = currentPath.isEmpty() || pathIndex >= currentPath.size()
                || pathGoal == null || !pathGoal.equals(goal);
        if (needPath && pendingPath == null && pathCooldownTicks <= 0) {
            BlockPos startPos = this.getBlockPos();
            // If captured mid-jump, snap start down to the ground block beneath feet.
            if (!this.isOnGround() && WorldSnapshot.isWalkThrough(world, startPos.down(), world.getBlockState(startPos.down()))
                    && !WorldSnapshot.isWalkThrough(world, startPos.down(2), world.getBlockState(startPos.down(2)))) {
                startPos = startPos.down();
            }
            WorldSnapshot snapshot = WorldSnapshot.capture(world, startPos, goal, 20, 18);
            pendingPath = SafeAStarPathfinder.findPathAsync(snapshot, startPos, goal, acceptRadius);
            pathCooldownTicks = 10;
        }

        if (!currentPath.isEmpty() && pathIndex < currentPath.size()) {
            BlockPos step = currentPath.get(pathIndex);
            // Re-verify actual world collision state on the Main Thread before stepping!
            if (!world.getChunkManager().isChunkLoaded(step.getX() >> 4, step.getZ() >> 4)) {
                resetPathState();
                return;
            }
            BlockState feetState = world.getBlockState(step);
            BlockState headState = world.getBlockState(step.up());

            // Automatically clear natural leaves blocking our path into spruce/dense trees.
            if (WorldSnapshot.isClearableFoliage(feetState)) {
                clearFoliageBlock(world, step, feetState);
                feetState = world.getBlockState(step);
            }
            if (WorldSnapshot.isClearableFoliage(headState)) {
                clearFoliageBlock(world, step.up(), headState);
                headState = world.getBlockState(step.up());
            }

            boolean feetBlocked = !WorldSnapshot.isWalkThrough(world, step, feetState);
            boolean headBlocked = !WorldSnapshot.isWalkThrough(world, step.up(), headState);
            if (feetBlocked || headBlocked) {
                this.getNavigation().stop();
                currentPath = Collections.emptyList();
                pathIndex = 0;
                pathCooldownTicks = 6;
                return;
            }

            // If floor disappeared below step, sneak and place a tracked temporary bridge block.
            BlockPos belowStep = step.down();
            BlockState belowState = world.getBlockState(belowStep);
            if (WorldSnapshot.isWalkThrough(world, belowStep, belowState)
                    && feetState.getFluidState().isEmpty()
                    && belowState.getFluidState().isEmpty()) {
                this.setSneaking(true);
                sneakCooldownTicks = 20;
                WorkerSafetyHelper.placeTempBridgeBlock(world, belowStep, tempPlacedBlocks, inventory);
            }

            Vec3d stepCenter = new Vec3d(step.getX() + 0.5, step.getY(), step.getZ() + 0.5);
            WorkerSafetyHelper.smoothLookAt(this, new Vec3d(stepCenter.x, this.getEyeY(), stepCenter.z), 16.0f, 10.0f);
            this.getMoveControl().moveTo(stepCenter.x, stepCenter.y, stepCenter.z, currentSpeed());

            // Jump ONLY when the verified A* step actually goes up 1 block.
            if (step.getY() > this.getBlockY() && this.isOnGround()
                    && this.squaredDistanceTo(stepCenter.x, this.getY(), stepCenter.z) < 2.25) {
                this.getJumpControl().setActive();
            }

            double hdx = stepCenter.x - this.getX();
            double hdz = stepCenter.z - this.getZ();
            double hdy = Math.abs(stepCenter.y - this.getY());
            if (hdx * hdx + hdz * hdz <= 0.72 && hdy <= 1.2) {
                pathIndex++;
                if (pathIndex >= currentPath.size() && pathIsPartial) {
                    // Partial Path Stitching: immediately compute next segment from here.
                    currentPath = Collections.emptyList();
                    pathIsPartial = false;
                    pathCooldownTicks = 0;
                }
            }
            return;
        }

        // Only allow gentle vanilla fallback when returning home (never ram walls chasing unreachable trees).
        if (returningHome && (this.age % 20 == 0 || this.getNavigation().isIdle())) {
            this.getNavigation().startMovingTo(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5, currentSpeed());
        } else {
            this.getNavigation().stop();
        }
    }

    private void blacklistUnreachableTarget(BlockPos target, String reason) {
        WorkerLog.log("UNREACHABLE target=" + target.toShortString() + " (" + reason + ")");
        blacklistedTargets.put(target.toImmutable(), 1200);
        scanner.invalidate(target);
        currentTarget = null;
        breakProgressTicks = 0;
        stuckTicks = 0;
        stuckAnchorTicks = 0;
        stuckAnchorPos = this.getPos();
        resetPathState();
    }

    private void checkStuck() {
        if (this.age % 20 == 0) {
            // Anchor-based horizontal progress check catches BOTH standing still AND spinning in tight circles.
            double adx = this.getX() - stuckAnchorPos.x;
            double adz = this.getZ() - stuckAnchorPos.z;
            double anchorDistSq = adx * adx + adz * adz;
            if (anchorDistSq >= 1.44) {
                stuckAnchorPos = this.getPos();
                stuckAnchorTicks = 0;
                stuckTicks = 0;
            } else {
                stuckAnchorTicks += 20;
                stuckTicks += 20;
                if (stuckAnchorTicks == 60) {
                    this.getNavigation().stop();
                    currentPath = Collections.emptyList();
                    pathIndex = 0;
                    pathCooldownTicks = 0;
                }
                if (stuckAnchorTicks >= 100 && currentTarget != null) {
                    blacklistUnreachableTarget(currentTarget, "no horizontal progress pos=" + getBlockPos().toShortString());
                }
            }
            lastCheckPos = this.getPos();
        }
    }

    private boolean clearObstructingFoliage(ServerWorld world, BlockPos targetPos) {
        Vec3d eye = this.getEyePos();
        Vec3d center = Vec3d.ofCenter(targetPos);
        boolean clearedAny = false;
        for (int i = 0; i < 3; i++) {
            BlockHitResult hit = world.raycast(new RaycastContext(
                    eye, center, RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE, this));
            if (hit.getType() != HitResult.Type.BLOCK || hit.getBlockPos().equals(targetPos)) {
                break;
            }
            BlockPos hitPos = hit.getBlockPos();
            BlockState hitState = world.getBlockState(hitPos);
            boolean thinSnow = hitState.isOf(Blocks.SNOW) && hitState.get(SnowBlock.LAYERS) <= 2;
            if (WorldSnapshot.isClearableFoliage(hitState)) {
                clearFoliageBlock(world, hitPos, hitState);
                clearedAny = true;
            } else if (thinSnow && world.getChunkManager().isChunkLoaded(hitPos.getX() >> 4, hitPos.getZ() >> 4)) {
                world.breakBlock(hitPos, false, this);
                clearedAny = true;
            } else {
                break;
            }
        }
        return clearedAny;
    }

    private void clearFoliageBlock(ServerWorld world, BlockPos pos, BlockState state) {
        if (!world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
            return;
        }
        if (!WorldSnapshot.isClearableFoliage(state)) {
            return;
        }
        this.swingHand(Hand.MAIN_HAND, true);
        world.playSound(null, pos, state.getSoundGroup().getBreakSound(), SoundCategory.BLOCKS, 0.7f, 1.0f);
        world.breakBlock(pos, false, this);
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
        // Safety rule 1: never dig directly under the worker's own feet.
        if (WorkerSafetyHelper.isDirectlyUnderFeet(this, pos)) {
            WorkerLog.log("SAFETY_SKIP under feet " + pos.toShortString());
            blacklistedTargets.put(pos.toImmutable(), 400);
            return true;
        }
        // Safety rule 2: avoid dropping gravel/sand onto the worker.
        if (task.isOre() && WorkerSafetyHelper.hasFallingBlockAbove(world, pos)) {
            WorkerLog.log("SAFETY_SKIP falling block above " + pos.toShortString());
            blacklistedTargets.put(pos.toImmutable(), 600);
            return true;
        }
        // Safety rule 3: seal adjacent lava/water with cobblestone before breaking.
        if (!WorkerSafetyHelper.sealAdjacentLiquids(world, pos, inventory)) {
            return true;
        }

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
        // Sweep up any loose dropped items around the break location.
        WorkerSafetyHelper.collectNearbyDrops(world, pos, 5.0, inventory);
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
            BlockState spotState = world.getBlockState(spot);
            if (!spotState.isAir() && !spotState.isOf(Blocks.SNOW)) {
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
        // Gradually clean up temporary scaffold/bridge blocks placed by the worker.
        if (!tempPlacedBlocks.isEmpty() && this.age % 10 == 0) {
            cleanupTempBlocks(world, 3);
        }
        double distSq = this.squaredDistanceTo(homePos.getX() + 0.5, homePos.getY() + 0.5, homePos.getZ() + 0.5);
        if (distSq <= 9.0 || stuckTicks >= 200) {
            cleanupTempBlocks(world, tempPlacedBlocks.size());
            if (distSq > 9.0) {
                this.refreshPositionAndAngles(homePos.getX() + 0.5, homePos.getY() + 1.0, homePos.getZ() + 0.5, this.getYaw(), 0.0f);
            }
            resetPathState();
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
            } else if (fleeingDanger) {
                // Stay safely at the station until the threat passes.
                this.getNavigation().stop();
                updateNameTag();
            } else {
                returningHome = false;
                stuckTicks = 0;
                updateNameTag();
            }
            return;
        }

        followSafePath(world, homePos.up(), 2.5);
        if (this.age % 20 == 0) {
            if (this.getPos().squaredDistanceTo(lastCheckPos) < 0.25) {
                stuckTicks += 20;
            } else {
                stuckTicks = 0;
            }
            lastCheckPos = this.getPos();
        }
    }

    private void cleanupTempBlocks(ServerWorld world, int maxRemove) {
        if (tempPlacedBlocks.isEmpty() || maxRemove <= 0) {
            return;
        }
        int removed = 0;
        Iterator<Map.Entry<BlockPos, Block>> it = tempPlacedBlocks.entrySet().iterator();
        while (it.hasNext() && removed < maxRemove) {
            Map.Entry<BlockPos, Block> entry = it.next();
            if (WorkerSafetyHelper.removeTempBlock(world, entry.getKey(), entry.getValue())) {
                removed++;
            }
            it.remove();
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
        List<BlockPos> candidates = scanner.getBestCandidates(world, this.getBlockPos(), task, blacklistedTargets, 24);
        if (candidates.isEmpty()) {
            if (!scanner.isScanning()) {
                scanner.beginScan(homePos, task);
                // Advance first slice immediately so nearby targets are found on the same tick.
                scanner.tickScan(world, blacklistedTargets);
                candidates = scanner.getBestCandidates(world, this.getBlockPos(), task, blacklistedTargets, 24);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        BlockPos fallback = null;
        for (BlockPos candidate : candidates) {
            if (WorkerSafetyHelper.isDirectlyUnderFeet(this, candidate)) {
                continue;
            }
            if (task.isOre() && WorkerSafetyHelper.hasFallingBlockAbove(world, candidate)) {
                blacklistedTargets.put(candidate, 600);
                scanner.invalidate(candidate);
                continue;
            }
            if (task.isWood() && !isNaturalTree(world, candidate)) {
                blacklistedTargets.put(candidate, 1200);
                scanner.invalidate(candidate);
                continue;
            }
            if (fallback == null) {
                fallback = candidate;
            }
            double dSq = this.squaredDistanceTo(Vec3d.ofCenter(candidate));
            if (dSq <= 16.0 && hasLineOfSight(world, candidate)) {
                return candidate;
            }
            // Prefer closer candidates right away; full safe A* handles pathing.
            if (dSq <= 1024.0) {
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
