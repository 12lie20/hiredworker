package com.hiredworker.worker;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;

public enum WorkerTask {
    // IDs 0-5 preserved for backward compatibility with existing worlds/NBT.
    BIRCH_WOOD(0, "Birch Wood", Items.IRON_AXE, Category.WOOD),
    OAK_WOOD(1, "Oak Wood", Items.IRON_AXE, Category.WOOD),
    IRON_ORE(2, "Iron Ore", Items.IRON_PICKAXE, Category.ORE),
    NONE(3, "Waiting for orders", Items.AIR, Category.NONE),
    SPRUCE_WOOD(4, "Spruce Wood", Items.IRON_AXE, Category.WOOD),
    DARK_OAK_WOOD(5, "Dark Oak Wood", Items.IRON_AXE, Category.WOOD),

    // Tag-based wood tasks
    ANY_WOOD(6, "Wood", Items.IRON_AXE, Category.WOOD),
    JUNGLE_WOOD(7, "Jungle Wood", Items.IRON_AXE, Category.WOOD),
    ACACIA_WOOD(8, "Acacia Wood", Items.IRON_AXE, Category.WOOD),
    CHERRY_WOOD(9, "Cherry Wood", Items.IRON_AXE, Category.WOOD),
    MANGROVE_WOOD(10, "Mangrove Wood", Items.IRON_AXE, Category.WOOD),
    CRIMSON_WOOD(11, "Crimson Stem", Items.IRON_AXE, Category.WOOD),
    WARPED_WOOD(12, "Warped Stem", Items.IRON_AXE, Category.WOOD),

    // Tag-based ore tasks
    ANY_ORE(13, "Ores", Items.IRON_PICKAXE, Category.ORE),
    COAL_ORE(14, "Coal Ore", Items.IRON_PICKAXE, Category.ORE),
    COPPER_ORE(15, "Copper Ore", Items.IRON_PICKAXE, Category.ORE),
    GOLD_ORE(16, "Gold Ore", Items.IRON_PICKAXE, Category.ORE),
    DIAMOND_ORE(17, "Diamond Ore", Items.IRON_PICKAXE, Category.ORE),
    EMERALD_ORE(18, "Emerald Ore", Items.IRON_PICKAXE, Category.ORE),
    REDSTONE_ORE(19, "Redstone Ore", Items.IRON_PICKAXE, Category.ORE),
    LAPIS_ORE(20, "Lapis Ore", Items.IRON_PICKAXE, Category.ORE);

    public enum Category {
        NONE,
        WOOD,
        ORE
    }

    private final int id;
    private final String displayName;
    private final Item tool;
    private final Category category;

    WorkerTask(int id, String displayName, Item tool, Category category) {
        this.id = id;
        this.displayName = displayName;
        this.tool = tool;
        this.category = category;
    }

    public int getId() {
        return id;
    }

    public String getDisplayName() {
        return displayName;
    }

    public Item getTool() {
        return tool;
    }

    public boolean isWood() {
        return category == Category.WOOD;
    }

    public boolean isOre() {
        return category == Category.ORE;
    }

    public boolean matches(BlockState state) {
        return switch (this) {
            case ANY_WOOD -> state.isIn(WorkerTags.LOGS);
            case BIRCH_WOOD -> state.isIn(BlockTags.BIRCH_LOGS);
            case OAK_WOOD -> state.isIn(BlockTags.OAK_LOGS);
            case SPRUCE_WOOD -> state.isIn(BlockTags.SPRUCE_LOGS);
            case DARK_OAK_WOOD -> state.isIn(BlockTags.DARK_OAK_LOGS);
            case JUNGLE_WOOD -> state.isIn(BlockTags.JUNGLE_LOGS);
            case ACACIA_WOOD -> state.isIn(BlockTags.ACACIA_LOGS);
            case CHERRY_WOOD -> state.isIn(BlockTags.CHERRY_LOGS);
            case MANGROVE_WOOD -> state.isIn(BlockTags.MANGROVE_LOGS);
            case CRIMSON_WOOD -> state.isIn(BlockTags.CRIMSON_STEMS);
            case WARPED_WOOD -> state.isIn(BlockTags.WARPED_STEMS);

            case ANY_ORE -> state.isIn(WorkerTags.MINECRAFT_ORES) || state.isIn(WorkerTags.COMMON_ORES);
            case IRON_ORE -> state.isIn(BlockTags.IRON_ORES) || state.isIn(WorkerTags.COMMON_IRON_ORES);
            case COAL_ORE -> state.isIn(BlockTags.COAL_ORES) || state.isIn(WorkerTags.COMMON_COAL_ORES);
            case COPPER_ORE -> state.isIn(BlockTags.COPPER_ORES) || state.isIn(WorkerTags.COMMON_COPPER_ORES);
            case GOLD_ORE -> state.isIn(BlockTags.GOLD_ORES) || state.isIn(WorkerTags.COMMON_GOLD_ORES);
            case DIAMOND_ORE -> state.isIn(BlockTags.DIAMOND_ORES) || state.isIn(WorkerTags.COMMON_DIAMOND_ORES);
            case EMERALD_ORE -> state.isIn(BlockTags.EMERALD_ORES) || state.isIn(WorkerTags.COMMON_EMERALD_ORES);
            case REDSTONE_ORE -> state.isIn(BlockTags.REDSTONE_ORES) || state.isIn(WorkerTags.COMMON_REDSTONE_ORES);
            case LAPIS_ORE -> state.isIn(BlockTags.LAPIS_ORES) || state.isIn(WorkerTags.COMMON_LAPIS_ORES);

            case NONE -> false;
        };
    }

    /** Returns the sapling/propagule/fungus block that corresponds to a felled log. */
    public static Block getSaplingForLog(BlockState logState) {
        if (logState.isIn(BlockTags.OAK_LOGS)) return Blocks.OAK_SAPLING;
        if (logState.isIn(BlockTags.BIRCH_LOGS)) return Blocks.BIRCH_SAPLING;
        if (logState.isIn(BlockTags.SPRUCE_LOGS)) return Blocks.SPRUCE_SAPLING;
        if (logState.isIn(BlockTags.DARK_OAK_LOGS)) return Blocks.DARK_OAK_SAPLING;
        if (logState.isIn(BlockTags.JUNGLE_LOGS)) return Blocks.JUNGLE_SAPLING;
        if (logState.isIn(BlockTags.ACACIA_LOGS)) return Blocks.ACACIA_SAPLING;
        if (logState.isIn(BlockTags.CHERRY_LOGS)) return Blocks.CHERRY_SAPLING;
        if (logState.isIn(BlockTags.MANGROVE_LOGS)) return Blocks.MANGROVE_PROPAGULE;
        if (logState.isIn(BlockTags.CRIMSON_STEMS)) return Blocks.CRIMSON_FUNGUS;
        if (logState.isIn(BlockTags.WARPED_STEMS)) return Blocks.WARPED_FUNGUS;
        return null;
    }

    public int getBreakTicks() {
        return switch (category) {
            case WOOD -> 12;
            case ORE -> 18;
            case NONE -> 20;
        };
    }

    public int getSearchRadius() {
        return switch (category) {
            case WOOD -> 96;
            case ORE -> 96;
            case NONE -> 0;
        };
    }

    public int getVerticalRange() {
        return switch (category) {
            case WOOD -> 24;
            case ORE -> 64;
            case NONE -> 0;
        };
    }

    /** The item the owner counts when they ask for a quantity. */
    public boolean isCountedDrop(ItemStack stack) {
        return switch (this) {
            case ANY_WOOD -> stack.isIn(WorkerTags.LOG_ITEMS);
            case BIRCH_WOOD -> stack.isIn(ItemTags.BIRCH_LOGS);
            case OAK_WOOD -> stack.isIn(ItemTags.OAK_LOGS);
            case SPRUCE_WOOD -> stack.isIn(ItemTags.SPRUCE_LOGS);
            case DARK_OAK_WOOD -> stack.isIn(ItemTags.DARK_OAK_LOGS);
            case JUNGLE_WOOD -> stack.isIn(ItemTags.JUNGLE_LOGS);
            case ACACIA_WOOD -> stack.isIn(ItemTags.ACACIA_LOGS);
            case CHERRY_WOOD -> stack.isIn(ItemTags.CHERRY_LOGS);
            case MANGROVE_WOOD -> stack.isIn(ItemTags.MANGROVE_LOGS);
            case CRIMSON_WOOD -> stack.isIn(ItemTags.CRIMSON_STEMS);
            case WARPED_WOOD -> stack.isIn(ItemTags.WARPED_STEMS);

            case ANY_ORE -> stack.isIn(WorkerTags.COMMON_RAW_MATERIALS)
                    || stack.isIn(WorkerTags.COMMON_GEMS)
                    || stack.isIn(WorkerTags.COMMON_COAL)
                    || stack.isIn(WorkerTags.COMMON_REDSTONE)
                    || stack.isIn(WorkerTags.COMMON_ORES_ITEMS)
                    || stack.isOf(Items.COAL)
                    || stack.isOf(Items.REDSTONE)
                    || stack.isOf(Items.LAPIS_LAZULI)
                    || stack.isOf(Items.QUARTZ)
                    || stack.isOf(Items.ANCIENT_DEBRIS);
            case IRON_ORE -> stack.isOf(Items.RAW_IRON) || stack.isIn(WorkerTags.COMMON_RAW_IRON);
            case COAL_ORE -> stack.isOf(Items.COAL) || stack.isIn(WorkerTags.COMMON_COAL);
            case COPPER_ORE -> stack.isOf(Items.RAW_COPPER) || stack.isIn(WorkerTags.COMMON_RAW_COPPER);
            case GOLD_ORE -> stack.isOf(Items.RAW_GOLD) || stack.isIn(WorkerTags.COMMON_RAW_GOLD);
            case DIAMOND_ORE -> stack.isOf(Items.DIAMOND) || stack.isIn(WorkerTags.COMMON_DIAMONDS);
            case EMERALD_ORE -> stack.isOf(Items.EMERALD) || stack.isIn(WorkerTags.COMMON_EMERALDS);
            case REDSTONE_ORE -> stack.isOf(Items.REDSTONE) || stack.isIn(WorkerTags.COMMON_REDSTONE);
            case LAPIS_ORE -> stack.isOf(Items.LAPIS_LAZULI) || stack.isIn(WorkerTags.COMMON_LAPIS);

            case NONE -> false;
        };
    }

    public String getArabicName() {
        return switch (this) {
            case ANY_WOOD -> "خشب";
            case BIRCH_WOOD -> "خشب بتولا";
            case OAK_WOOD -> "خشب بلوط";
            case SPRUCE_WOOD -> "خشب تنوب";
            case DARK_OAK_WOOD -> "خشب بلوط داكن";
            case JUNGLE_WOOD -> "خشب أدغال";
            case ACACIA_WOOD -> "خشب أكاسيا";
            case CHERRY_WOOD -> "خشب كرز";
            case MANGROVE_WOOD -> "خشب مانغروف";
            case CRIMSON_WOOD -> "خشب قرمزي";
            case WARPED_WOOD -> "خشب مشوّه";
            case ANY_ORE -> "معادن";
            case IRON_ORE -> "حديد";
            case COAL_ORE -> "فحم";
            case COPPER_ORE -> "نحاس";
            case GOLD_ORE -> "ذهب";
            case DIAMOND_ORE -> "ألماس";
            case EMERALD_ORE -> "زمرد";
            case REDSTONE_ORE -> "ريدستون";
            case LAPIS_ORE -> "لازورد";
            case NONE -> "بدون مهمة";
        };
    }

    public static WorkerTask fromId(int id) {
        for (WorkerTask task : values()) {
            if (task.id == id) {
                return task;
            }
        }
        return NONE;
    }
}
