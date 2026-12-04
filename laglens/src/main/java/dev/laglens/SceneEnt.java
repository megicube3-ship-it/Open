package dev.laglens;

import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;

/** Hitung entity/mob per jenis yang sedang dirender. */
final class SceneEnt {
    private SceneEnt() { }

    static void count(Map<String, Integer> out) {
        ClientLevel lv = Minecraft.getInstance().level;
        if (lv == null) return;
        for (Entity e : lv.entitiesForRendering()) {
            out.merge("mob:" + BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath(), 1, Integer::sum);
        }
    }
}
