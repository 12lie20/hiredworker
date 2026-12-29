package com.hiredworker.item;

import com.hiredworker.registry.ModSounds;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.Hand;
import net.minecraft.util.TypedActionResult;
import net.minecraft.world.World;

/** The whip: right-click cracks it; hitting your worker with it speeds him up. */
public class WhipItem extends Item {
    public WhipItem(Settings settings) {
        super(settings);
    }

    @Override
    public TypedActionResult<ItemStack> use(World world, PlayerEntity user, Hand hand) {
        ItemStack stack = user.getStackInHand(hand);
        if (!world.isClient) {
            world.playSound(null, user.getX(), user.getY(), user.getZ(),
                    ModSounds.WHIP_CRACK, SoundCategory.PLAYERS, 0.9f,
                    0.98f + world.getRandom().nextFloat() * 0.06f);
            user.getItemCooldownManager().set(this, 10);
        }
        user.swingHand(hand);
        return TypedActionResult.success(stack, world.isClient);
    }
}
