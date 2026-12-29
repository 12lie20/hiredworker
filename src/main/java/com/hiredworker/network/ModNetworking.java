package com.hiredworker.network;

import com.hiredworker.block.WorkerStationBlockEntity;
import com.hiredworker.entity.WorkerEntity;
import com.hiredworker.worker.WorkerTask;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

public class ModNetworking {
    public static void registerCommon() {
        PayloadTypeRegistry.playS2C().register(OpenStationScreenPayload.ID, OpenStationScreenPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(StationActionPayload.ID, StationActionPayload.CODEC);

        ChatOrders.register();

        ServerPlayNetworking.registerGlobalReceiver(StationActionPayload.ID, (payload, context) -> {
            ServerPlayerEntity player = context.player();
            context.server().execute(() -> handleAction(player, payload));
        });
    }

    public static void sendOpenScreen(ServerPlayerEntity player, WorkerStationBlockEntity station) {
        WorkerEntity active = station.getActiveWorker();
        int taskId = active != null ? active.getTask().getId() : station.getSelectedTask().getId();
        OpenStationScreenPayload payload = new OpenStationScreenPayload(
                station.getPos(),
                station.isActive(),
                station.getRemainingSeconds(),
                taskId,
                station.getOwnerName(),
                station.getStoredItemCount(),
                WorkerStationBlockEntity.countDiamonds(player)
        );
        ServerPlayNetworking.send(player, payload);
    }

    private static void handleAction(ServerPlayerEntity player, StationActionPayload payload) {
        BlockEntity be = player.getWorld().getBlockEntity(payload.pos());
        if (!(be instanceof WorkerStationBlockEntity station)) {
            return;
        }
        boolean nearStation = player.squaredDistanceTo(
                payload.pos().getX() + 0.5, payload.pos().getY() + 0.5, payload.pos().getZ() + 0.5) <= 64.0;
        WorkerEntity activeWorker = station.getActiveWorker();
        boolean nearWorker = activeWorker != null && player.squaredDistanceTo(activeWorker) <= 64.0;
        // Hiring and collecting happen at the station itself. Changing the
        // task or recalling also works standing next to the worker, which
        // is how the menu was opened in that case.
        boolean stationOnly = payload.actionId() == StationActionPayload.ACTION_HIRE
                || payload.actionId() == StationActionPayload.ACTION_COLLECT;
        if (stationOnly ? !nearStation : !(nearStation || nearWorker)) {
            player.sendMessage(Text.literal(stationOnly
                    ? "You need to be next to the Worker Station for that."
                    : "You need to be next to the station or the worker for that."), false);
            return;
        }

        WorkerTask task = WorkerTask.fromId(payload.taskId());

        switch (payload.actionId()) {
            case StationActionPayload.ACTION_HIRE -> {
                station.hireWorker(player, payload.diamondAmount(), WorkerTask.NONE);
            }
            case StationActionPayload.ACTION_SET_TASK -> {
                WorkerEntity worker = station.getActiveWorker();
                if (worker != null) {
                    if (player.getUuid().equals(worker.getOwnerUuid())) {
                        worker.setTask(task);
                        station.setSelectedTask(task);
                        player.sendMessage(Text.literal("Worker task changed to " + task.getDisplayName() + "."), false);
                    } else {
                        player.sendMessage(Text.literal("Only the owner can change this worker's task."), false);
                    }
                } else if (station.isActive()) {
                    player.sendMessage(Text.literal("The worker is away right now. Try again when it is loaded."), false);
                } else {
                    station.setSelectedTask(task);
                }
            }
            case StationActionPayload.ACTION_RECALL -> {
                WorkerEntity worker = station.getActiveWorker();
                if (worker != null) {
                    if (player.getUuid().equals(worker.getOwnerUuid())) {
                        worker.requestRecall();
                        player.sendMessage(Text.literal("Recalling worker to the station."), false);
                    } else {
                        player.sendMessage(Text.literal("Only the owner can recall this worker."), false);
                    }
                } else if (station.isActive()) {
                    player.sendMessage(Text.literal("The worker is away right now. Try again when it is loaded."), false);
                }
            }
            case StationActionPayload.ACTION_COLLECT -> {
                station.collectAllItems(player);
            }
            default -> {}
        }

        sendOpenScreen(player, station);
    }
}
