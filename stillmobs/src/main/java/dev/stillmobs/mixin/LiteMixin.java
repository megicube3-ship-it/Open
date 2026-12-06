package dev.stillmobs.mixin;

import dev.stillmobs.Cfg;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Mematikan bayangan entity dan menyembunyikan nametag yang jauh (mengurangi beban GPU). */
@Mixin(EntityRenderer.class)
public abstract class LiteMixin<T extends Entity, S extends EntityRenderState> {
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void stillmobs$lite(T entity, S state, float partialTick, CallbackInfo ci) {
        try {
            LocalPlayer me = Minecraft.getInstance().player;
            if (me == null || entity == me) return;
            if (Cfg.noShadows) state.shadowRadius = 0.0F;
            if (Cfg.nameTagMaxSq > 0 && entity.distanceToSqr(me) > Cfg.nameTagMaxSq) state.nameTag = null;
        } catch (Throwable ignored) {
        }
    }
}
