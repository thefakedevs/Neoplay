package com.miofeather.neoplay.mixin.compat.tacz;

import com.miofeather.neoplay.compat.tacz.TaczAudioRecorder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.tacz.guns.sound.SoundManager", remap = false)
public class SoundManagerMixin {
    @Inject(method = "sendSoundToNearby", at = @At("HEAD"))
    private static void neoplay$captureSound(
            LivingEntity sourceEntity,
            int distance,
            ResourceLocation gunId,
            ResourceLocation gunDisplayId,
            String soundName,
            float volume,
            float pitch,
            CallbackInfo ci) {
        TaczAudioRecorder.record(sourceEntity, distance, gunId, gunDisplayId, soundName, volume, pitch);
    }
}
