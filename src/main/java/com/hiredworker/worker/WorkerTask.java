package com.hiredworker.worker;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.Items;

public enum WorkerTask {
    BIRCH_WOOD(0, "Birch Wood", Items.IRON_AXE),
    OAK_WOOD(1, "Oak Wood", Items.IRON_AXE),
    IRON_ORE(2, "Iron Ore", Items.IRON_PICKAXE),
    NONE(3, "Waiting for orders", Items.AIR),
    SPRUCE_WOOD(4, "Spruce Wood", Items.IRON_AXE),
    DARK_OAK_WOOD(5, "Dark Oak Wood", Items.IRON_AXE);

    private final int id;
    private final String displayName;
    private final Item tool;

    WorkerTask(int id, String displayName, Item tool) {
        this.id = id;
        this.displayName = displayName;
        this.tool = tool;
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

    public boolean matches(BlockState state) {
        Block block = state.getBlock();
        return switch (this) {
            case BIRCH_WOOD -> block == Blocks.BIRCH_LOG || block == Blocks.BIRCH_WOOD;
            case OAK_WOOD -> block == Blocks.OAK_LOG || block == Blocks.OAK_WOOD;
            case IRON_ORE -> block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE;
            case SPRUCE_WOOD -> block == Blocks.SPRUCE_LOG || block == Blocks.SPRUCE_WOOD;
            case DARK_OAK_WOOD -> block == Blocks.DARK_OAK_LOG || block == Blocks.DARK_OAK_WOOD;
            case NONE -> false;
        };
    }

    public int getBreakTicks() {
        return switch (this) {
            case BIRCH_WOOD, OAK_WOOD, SPRUCE_WOOD, DARK_OAK_WOOD -> 12;
            case IRON_ORE -> 18;
            case NONE -> 20;
        };
    }

    public int getSearchRadius() {
        return switch (this) {
            case BIRCH_WOOD, OAK_WOOD, SPRUCE_WOOD, DARK_OAK_WOOD -> 48;
            case IRON_ORE -> 40;
            case NONE -> 0;
        };
    }

    public int getVerticalRange() {
        return switch (this) {
            case BIRCH_WOOD, OAK_WOOD, SPRUCE_WOOD, DARK_OAK_WOOD -> 16;
            case IRON_ORE -> 24;
            case NONE -> 0;
        };
    }

    /** The item the owner counts when they ask for a quantity. */
    public boolean isCountedDrop(net.minecraft.item.ItemStack stack) {
        return switch (this) {
            case BIRCH_WOOD -> stack.isOf(Items.BIRCH_LOG);
            case OAK_WOOD -> stack.isOf(Items.OAK_LOG);
            case IRON_ORE -> stack.isOf(Items.RAW_IRON);
            case SPRUCE_WOOD -> stack.isOf(Items.SPRUCE_LOG);
            case DARK_OAK_WOOD -> stack.isOf(Items.DARK_OAK_LOG);
            case NONE -> false;
        };
    }

    public String getArabicName() {
        return switch (this) {
            case BIRCH_WOOD -> "خشب بتولا";
            case OAK_WOOD -> "خشب بلوط";
            case IRON_ORE -> "حديد";
            case SPRUCE_WOOD -> "خشب تنوب";
            case DARK_OAK_WOOD -> "خشب بلوط داكن";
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
