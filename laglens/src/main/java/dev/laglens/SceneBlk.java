package dev.laglens;

import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** Hitung jumlah tiap jenis block di chunk sekitar pemain. */
final class SceneBlk {
    private SceneBlk() { }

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
                for (LevelChunkSection s : c.getSections()) {
                    if (s == null || s.hasOnlyAir()) continue;
                    s.getStates().count((st, n) -> {
                        if (st.isAir()) return;
                        out.merge("blk:" + BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath(), n, Integer::sum);
                    });
                }
            }
        }
    }
}
