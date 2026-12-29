package com.hiredworker.registry;

import com.hiredworker.HiredWorkerMod;
import com.hiredworker.block.WorkerStationBlockEntity;
import net.minecraft.block.entity.BlockEntityType;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;

public class ModBlockEntities {
    public static BlockEntityType<WorkerStationBlockEntity> WORKER_STATION_ENTITY;

    public static void register() {
        WORKER_STATION_ENTITY = Registry.register(
                Registries.BLOCK_ENTITY_TYPE,
                Identifier.of(HiredWorkerMod.MOD_ID, "worker_station"),
                BlockEntityType.Builder.create(WorkerStationBlockEntity::new, ModBlocks.WORKER_STATION).build()
        );
    }
}
