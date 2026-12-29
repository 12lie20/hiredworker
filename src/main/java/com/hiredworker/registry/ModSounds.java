package com.hiredworker.registry;

import com.hiredworker.HiredWorkerMod;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;

public class ModSounds {
    public static final SoundEvent WHIP_CRACK = register("whip_crack");

    private static SoundEvent register(String name) {
        Identifier id = Identifier.of(HiredWorkerMod.MOD_ID, name);
        return Registry.register(Registries.SOUND_EVENT, id, SoundEvent.of(id));
    }

    public static void register() {
        // Static initializers do the registration.
    }
}
