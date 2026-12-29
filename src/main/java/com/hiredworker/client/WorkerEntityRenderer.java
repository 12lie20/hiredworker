package com.hiredworker.client;

import com.hiredworker.entity.WorkerEntity;
import net.minecraft.client.render.entity.BipedEntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.render.entity.model.EntityModelLayers;
import net.minecraft.util.Identifier;

public class WorkerEntityRenderer extends BipedEntityRenderer<WorkerEntity, PlayerEntityModel<WorkerEntity>> {
    private static final Identifier VANILLA_STEVE_TEXTURE =
            Identifier.ofVanilla("textures/entity/player/wide/steve.png");

    public WorkerEntityRenderer(EntityRendererFactory.Context context) {
        super(context, new PlayerEntityModel<>(context.getPart(EntityModelLayers.PLAYER), false), 0.5f);
    }

    @Override
    public Identifier getTexture(WorkerEntity entity) {
        return VANILLA_STEVE_TEXTURE;
    }
}
