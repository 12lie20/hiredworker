package com.hiredworker.client;

import com.hiredworker.network.OpenStationScreenPayload;
import com.hiredworker.registry.ModEntities;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;

public class HiredWorkerClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(ModEntities.WORKER, WorkerEntityRenderer::new);

        ClientPlayNetworking.registerGlobalReceiver(OpenStationScreenPayload.ID, (payload, context) ->
                context.client().execute(() ->
                        context.client().setScreen(new WorkerStationScreen(payload))
                )
        );
    }
}
