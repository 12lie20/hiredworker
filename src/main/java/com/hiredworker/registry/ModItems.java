package com.hiredworker.registry;

import com.hiredworker.HiredWorkerMod;
import com.hiredworker.item.WhipItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroup;
import net.minecraft.item.ItemGroups;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;

public class ModItems {
    public static final Item WHIP = new WhipItem(new Item.Settings().maxCount(1).maxDamage(128));

    public static void register() {
        Registry.register(Registries.ITEM, Identifier.of(HiredWorkerMod.MOD_ID, "whip"), WHIP);
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(entries ->
                ((ItemGroup.Entries) entries).add(new ItemStack(WHIP)));
    }
}
