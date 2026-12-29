package com.hiredworker.client;

import com.hiredworker.AutoUpdater;
import com.hiredworker.network.OpenStationScreenPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.text.Text;
import com.hiredworker.registry.ModEntities;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;

public class HiredWorkerClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(ModEntities.WORKER, WorkerEntityRenderer::new);

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
                AutoUpdater.downloadedVersion().ifPresent(version -> {
                    if (client.player != null) {
                        client.player.sendMessage(Text.literal(
                                "[Hired Worker] نزل تحديث " + version + "، أعد تشغيل اللعبة عشان يشتغل."), false);
                    }
                }));

        ClientPlayNetworking.registerGlobalReceiver(OpenStationScreenPayload.ID, (payload, context) ->
                context.client().execute(() ->
                        context.client().setScreen(new WorkerStationScreen(payload))
                )
        );
    }
}
