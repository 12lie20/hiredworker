package com.hiredworker.worker;

import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.util.Identifier;

/**
 * Centralized Minecraft and Common (c:) tags so the worker automatically
 * supports all vanilla and modded woods and ores.
 */
public final class WorkerTags {
    private WorkerTags() {
    }

    // Minecraft block tags
    public static final TagKey<Block> LOGS = BlockTags.LOGS;
    public static final TagKey<Block> LEAVES = BlockTags.LEAVES;
    public static final TagKey<Block> SAPLINGS = BlockTags.SAPLINGS;
    public static final TagKey<Block> DIRT = BlockTags.DIRT;
    public static final TagKey<Block> MINECRAFT_ORES = blockTag("minecraft", "ores");

    // Common block tags (Fabric / NeoForge / Forge convention)
    public static final TagKey<Block> COMMON_ORES = blockTag("c", "ores");
    public static final TagKey<Block> COMMON_IRON_ORES = blockTag("c", "ores/iron");
    public static final TagKey<Block> COMMON_COAL_ORES = blockTag("c", "ores/coal");
    public static final TagKey<Block> COMMON_COPPER_ORES = blockTag("c", "ores/copper");
    public static final TagKey<Block> COMMON_GOLD_ORES = blockTag("c", "ores/gold");
    public static final TagKey<Block> COMMON_DIAMOND_ORES = blockTag("c", "ores/diamond");
    public static final TagKey<Block> COMMON_EMERALD_ORES = blockTag("c", "ores/emerald");
    public static final TagKey<Block> COMMON_REDSTONE_ORES = blockTag("c", "ores/redstone");
    public static final TagKey<Block> COMMON_LAPIS_ORES = blockTag("c", "ores/lapis");

    // Minecraft & Common item tags for counting drops
    public static final TagKey<Item> LOG_ITEMS = ItemTags.LOGS;
    public static final TagKey<Item> COMMON_RAW_MATERIALS = itemTag("c", "raw_materials");
    public static final TagKey<Item> COMMON_RAW_IRON = itemTag("c", "raw_materials/iron");
    public static final TagKey<Item> COMMON_RAW_COPPER = itemTag("c", "raw_materials/copper");
    public static final TagKey<Item> COMMON_RAW_GOLD = itemTag("c", "raw_materials/gold");
    public static final TagKey<Item> COMMON_GEMS = itemTag("c", "gems");
    public static final TagKey<Item> COMMON_DIAMONDS = itemTag("c", "gems/diamond");
    public static final TagKey<Item> COMMON_EMERALDS = itemTag("c", "gems/emerald");
    public static final TagKey<Item> COMMON_LAPIS = itemTag("c", "gems/lapis");
    public static final TagKey<Item> COMMON_REDSTONE = itemTag("c", "dusts/redstone");
    public static final TagKey<Item> COMMON_COAL = itemTag("c", "coal");
    public static final TagKey<Item> COMMON_ORES_ITEMS = itemTag("c", "ores");

    private static TagKey<Block> blockTag(String namespace, String path) {
        return TagKey.of(RegistryKeys.BLOCK, Identifier.of(namespace, path));
    }

    private static TagKey<Item> itemTag(String namespace, String path) {
        return TagKey.of(RegistryKeys.ITEM, Identifier.of(namespace, path));
    }
}
