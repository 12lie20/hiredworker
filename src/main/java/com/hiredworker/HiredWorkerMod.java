package com.hiredworker;

import com.hiredworker.network.ModNetworking;
import com.hiredworker.registry.ModBlockEntities;
import com.hiredworker.registry.ModBlocks;
import com.hiredworker.registry.ModEntities;
import com.hiredworker.registry.ModItems;
import com.hiredworker.registry.ModSounds;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class HiredWorkerMod implements ModInitializer {
    public static final String MOD_ID = "hiredworker";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        ModBlocks.register();
        ModBlockEntities.register();
        ModEntities.register();
        ModSounds.register();
        ModItems.register();
        ModNetworking.registerCommon();
        AutoUpdater.checkInBackground();
        LOGGER.info("Hired Worker mod initialized.");
    }
}
