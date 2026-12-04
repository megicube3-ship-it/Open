package dev.laglens;

import java.util.Map;
import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

/** Hitung block entity (chest, sign, spawner, banner, dll) di chunk sekitar pemain. */
final class SceneBe {
    private SceneBe() { }

    static void count(Map<String, Integer> out) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel lv = mc.level;
        if (lv == null || mc.player == null) return;
        int pcx = (int) Math.floor(mc.player.getX()) >> 4;
        int pcz = (int) Math.floor(mc.player.getZ()) >> 4;
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                LevelChunk c = lv.getChunkSource().getChunkNow(pcx + dx, pcz + dz);
                if (c == null) continue;
                for (BlockEntity be : new ArrayList<>(c.getBlockEntities().values())) {
                    out.merge("be:" + BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType()).getPath(), 1, Integer::sum);
                }
            }
        }
    }
}
