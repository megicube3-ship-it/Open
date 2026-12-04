package dev.stillmobs.mixin;

import dev.stillmobs.Cfg;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Membekukan animasi jalan dan animasi idle (ageInTicks) untuk mob. */
@Mixin(LivingEntityRenderer.class)
public abstract class FreezeMixin<T extends LivingEntity, S extends LivingEntityRenderState, M extends EntityModel<? super S>> {
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void stillmobs$freeze(T entity, S state, float partialTick, CallbackInfo ci) {
        try {
            if (!Cfg.freeze) return;
            LocalPlayer me = Minecraft.getInstance().player;
            if (me == null || entity == me) return;
            if (entity instanceof Player && !Cfg.freezePlayers) return;
            if (Cfg.freezeAfterSq > 0 && entity.distanceToSqr(me) < Cfg.freezeAfterSq) return;
            state.walkAnimationPos = 0.0F;
            state.walkAnimationSpeed = 0.0F;
            state.ageInTicks = 0.0F;
        } catch (Throwable ignored) {
        }
    }
}
