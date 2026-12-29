package com.hiredworker.registry;

import com.hiredworker.HiredWorkerMod;
import com.hiredworker.entity.WorkerEntity;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;

public class ModEntities {
    public static EntityType<WorkerEntity> WORKER;

    public static void register() {
        WORKER = Registry.register(
                Registries.ENTITY_TYPE,
                Identifier.of(HiredWorkerMod.MOD_ID, "worker"),
                EntityType.Builder.<WorkerEntity>create(WorkerEntity::new, SpawnGroup.CREATURE)
                        .dimensions(0.6f, 1.8f)
                        .maxTrackingRange(8)
                        .build()
        );

        FabricDefaultAttributeRegistry.register(WORKER, WorkerEntity.createWorkerAttributes());
    }
}
