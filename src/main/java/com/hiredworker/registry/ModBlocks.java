package com.hiredworker.registry;

import com.hiredworker.HiredWorkerMod;
import com.hiredworker.block.WorkerStationBlock;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.block.AbstractBlock;
import net.minecraft.block.Block;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroup;
import net.minecraft.item.ItemGroups;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.sound.BlockSoundGroup;
import net.minecraft.util.Identifier;

public class ModBlocks {
    public static final Block WORKER_STATION = new WorkerStationBlock(
            AbstractBlock.Settings.create()
                    .strength(2.5f)
                    .sounds(BlockSoundGroup.WOOD)
    );

    public static void register() {
        Identifier id = Identifier.of(HiredWorkerMod.MOD_ID, "worker_station");
        Registry.register(Registries.BLOCK, id, WORKER_STATION);
        Registry.register(Registries.ITEM, id, new BlockItem(WORKER_STATION, new Item.Settings()));

        ItemGroupEvents.modifyEntriesEvent(ItemGroups.FUNCTIONAL).register(entries ->
                // Cast to the vanilla interface: the add() default method
                // lives there, and calling it through the Fabric class
                // breaks after remapping (NoSuchMethodError in creative).
                ((ItemGroup.Entries) entries).add(new ItemStack(WORKER_STATION))
        );
    }
}
