package com.hiredworker.block;

import com.hiredworker.entity.WorkerEntity;
import com.hiredworker.registry.ModBlockEntities;
import com.hiredworker.registry.ModEntities;
import com.hiredworker.worker.WorkerTask;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.Inventories;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

public class WorkerStationBlockEntity extends BlockEntity {
    public static final int STORAGE_SIZE = 27;

    private final SimpleInventory storage = new SimpleInventory(STORAGE_SIZE);
    @Nullable
    private UUID activeWorkerUuid;
    @Nullable
    private UUID ownerUuid;
    private String ownerName = "";
    private WorkerTask selectedTask = WorkerTask.NONE;

    public WorkerStationBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.WORKER_STATION_ENTITY, pos, state);
    }

    public SimpleInventory getStorage() {
        return storage;
    }

    public WorkerTask getSelectedTask() {
        return selectedTask;
    }

    public void setSelectedTask(WorkerTask task) {
        this.selectedTask = task;
        markDirty();
    }

    @Nullable
    public UUID getOwnerUuid() {
        return ownerUuid;
    }

    public String getOwnerName() {
        return ownerName;
    }

    @Nullable
    public WorkerEntity getActiveWorker() {
        if (world instanceof ServerWorld serverWorld && activeWorkerUuid != null) {
            Entity entity = serverWorld.getEntity(activeWorkerUuid);
            if (entity instanceof WorkerEntity worker && worker.isAlive()) {
                return worker;
            }
            // Not loaded right now (unloaded chunk / just restarted) is not
            // the same as gone: keep the link so a second worker cannot be
            // hired while the first one still exists.
        }
        return null;
    }

    public boolean isActive() {
        return activeWorkerUuid != null;
    }

    public int getRemainingSeconds() {
        WorkerEntity worker = getActiveWorker();
        if (worker != null) {
            return Math.max(0, worker.getRemainingTicks() / 20);
        }
        return activeWorkerUuid != null ? -1 : 0;
    }

    public void setOwnerIfAbsent(@Nullable UUID uuid) {
        if (ownerUuid == null && uuid != null) {
            ownerUuid = uuid;
            markDirty();
        }
    }

    public int getStoredItemCount() {
        int total = 0;
        for (int i = 0; i < storage.size(); i++) {
            ItemStack stack = storage.getStack(i);
            if (!stack.isEmpty()) {
                total += stack.getCount();
            }
        }
        return total;
    }

    public ItemStack insertIntoStorage(ItemStack stack) {
        if (stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack remainder = storage.addStack(stack.copy());
        markDirty();
        return remainder;
    }

    public boolean hireWorker(ServerPlayerEntity player, int diamonds, WorkerTask task) {
        if (!(world instanceof ServerWorld serverWorld)) {
            return false;
        }
        if (isActive()) {
            player.sendMessage(Text.literal("A worker is already active for this station."), false);
            return false;
        }
        if (diamonds <= 0 || diamonds > 64) {
            player.sendMessage(Text.literal("Select 1-64 diamonds (1 diamond = 1 minute)."), false);
            return false;
        }
        int available = countDiamonds(player);
        if (available < diamonds) {
            player.sendMessage(Text.literal("Not enough diamonds. Need " + diamonds + ", have " + available + "."), false);
            return false;
        }

        WorkerEntity worker = ModEntities.WORKER.create(serverWorld);
        if (worker == null) {
            player.sendMessage(Text.literal("Could not create the worker. No diamonds were taken."), false);
            return false;
        }

        BlockPos spawnPos = findSpawnPos(serverWorld);
        worker.refreshPositionAndAngles(
                spawnPos.getX() + 0.5,
                spawnPos.getY(),
                spawnPos.getZ() + 0.5,
                player.getYaw(),
                0.0f
        );
        worker.configure(player.getUuid(), pos, task, diamonds * 60 * 20);
        if (!serverWorld.spawnEntity(worker)) {
            player.sendMessage(Text.literal("Could not spawn the worker. No diamonds were taken."), false);
            return false;
        }
        consumeDiamonds(player, diamonds);

        this.activeWorkerUuid = worker.getUuid();
        this.ownerUuid = player.getUuid();
        this.ownerName = player.getName().getString();
        this.selectedTask = task;
        markDirty();

        player.sendMessage(Text.literal("وظّفت العامل لمدة " + diamonds + " دقيقة. اكتب له بالشات وش يجمع، مثال: جمع لي 20 خشب بلوط / جمع لي 5 حديد / ارجع"), false);
        return true;
    }

    private BlockPos findSpawnPos(ServerWorld serverWorld) {
        int[][] offsets = {{0, 1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] offset : offsets) {
            BlockPos feet = pos.add(offset[0], offset[1], offset[2]);
            if (isFree(serverWorld, feet) && isFree(serverWorld, feet.up())) {
                return feet;
            }
        }
        return pos.up();
    }

    private boolean isFree(ServerWorld serverWorld, BlockPos checkPos) {
        return serverWorld.getBlockState(checkPos)
                .getCollisionShape(serverWorld, checkPos).isEmpty();
    }

    public void onWorkerFinished(UUID workerUuid) {
        if (activeWorkerUuid != null && activeWorkerUuid.equals(workerUuid)) {
            activeWorkerUuid = null;
            markDirty();
        }
    }

    public void collectAllItems(ServerPlayerEntity player) {
        if (ownerUuid != null && !ownerUuid.equals(player.getUuid())) {
            player.sendMessage(Text.literal("Only the station owner (" + ownerName + ") can collect these items."), false);
            return;
        }
        int moved = 0;
        for (int i = 0; i < storage.size(); i++) {
            ItemStack stack = storage.getStack(i);
            if (!stack.isEmpty()) {
                int originalCount = stack.getCount();
                player.getInventory().insertStack(stack);
                moved += originalCount - stack.getCount();
                // Whatever did not fit stays safely in the station.
                storage.setStack(i, stack.isEmpty() ? ItemStack.EMPTY : stack);
            }
        }
        markDirty();
        int left = getStoredItemCount();
        if (moved > 0 && left > 0) {
            player.sendMessage(Text.literal("Collected " + moved + " items. " + left + " stayed in the station (your inventory is full)."), false);
        } else if (moved > 0) {
            player.sendMessage(Text.literal("Collected " + moved + " items from Worker Station."), false);
        } else if (left > 0) {
            player.sendMessage(Text.literal("Your inventory is full. Items stayed in the station."), false);
        } else {
            player.sendMessage(Text.literal("No items stored yet."), false);
        }
    }

    public static int countDiamonds(PlayerEntity player) {
        int count = 0;
        for (int i = 0; i < player.getInventory().size(); i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (stack.isOf(net.minecraft.item.Items.DIAMOND)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static void consumeDiamonds(PlayerEntity player, int amount) {
        int left = amount;
        for (int i = 0; i < player.getInventory().size() && left > 0; i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (stack.isOf(net.minecraft.item.Items.DIAMOND)) {
                int take = Math.min(left, stack.getCount());
                stack.decrement(take);
                left -= take;
            }
        }
    }

    @Override
    protected void writeNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup registryLookup) {
        super.writeNbt(nbt, registryLookup);
        Inventories.writeNbt(nbt, storage.getHeldStacks(), registryLookup);
        if (activeWorkerUuid != null) {
            nbt.putUuid("ActiveWorker", activeWorkerUuid);
        }
        if (ownerUuid != null) {
            nbt.putUuid("OwnerUuid", ownerUuid);
        }
        nbt.putString("OwnerName", ownerName);
        nbt.putInt("SelectedTask", selectedTask.getId());
    }

    @Override
    protected void readNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup registryLookup) {
        super.readNbt(nbt, registryLookup);
        storage.clear();
        Inventories.readNbt(nbt, storage.getHeldStacks(), registryLookup);
        activeWorkerUuid = nbt.containsUuid("ActiveWorker") ? nbt.getUuid("ActiveWorker") : null;
        ownerUuid = nbt.containsUuid("OwnerUuid") ? nbt.getUuid("OwnerUuid") : null;
        ownerName = nbt.getString("OwnerName");
        selectedTask = WorkerTask.fromId(nbt.getInt("SelectedTask"));
    }
}
