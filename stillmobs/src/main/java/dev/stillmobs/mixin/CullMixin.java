package dev.stillmobs.mixin;

import dev.stillmobs.Cfg;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tidak menggambar entity yang melewati jarak maksimum (mob, player, dan lainnya terpisah). */
@Mixin(EntityRenderer.class)
public abstract class CullMixin<T extends Entity, S extends EntityRenderState> {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void stillmobs$cull(T entity, Frustum frustum, double camX, double camY, double camZ, CallbackInfoReturnable<Boolean> cir) {
        try {
            LocalPlayer me = Minecraft.getInstance().player;
            if (me == null || entity == me || me.getVehicle() == entity) return;
            double limit;
            Double byType = Cfg.cullType.get(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath());
            if (byType != null) {
                if (entity.distanceToSqr(me) > byType) cir.setReturnValue(false);
                return;
            }
            if (entity instanceof Player) limit = Cfg.cullPlayersSq;
            else if (entity instanceof LivingEntity) limit = Cfg.cullMobsSq;
            else limit = Cfg.cullOthersSq;
            if (limit > 0 && entity.distanceToSqr(me) > limit) {
                cir.setReturnValue(false);
            }
        } catch (Throwable ignored) {
        }
    }
}
