package dev.laglens.mixin;

import dev.laglens.Recorder;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void laglens$frameStart(boolean tick, CallbackInfo ci) {
        try { Recorder.frameStart(); } catch (Throwable ignored) { }
    }

    @Inject(method = "runTick", at = @At("RETURN"))
    private void laglens$frameEnd(boolean tick, CallbackInfo ci) {
        try { Recorder.frameEnd(); } catch (Throwable ignored) { }
    }
}
