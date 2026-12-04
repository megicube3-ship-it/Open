package dev.laglens;

import net.minecraft.client.Minecraft;

/** Jumlah entity dan chunk termuat. */
final class Ent {
    private Ent() { }

    static String info() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return "";
        return "ent=" + mc.level.getEntityCount()
            + " chunks=" + mc.level.getChunkSource().getLoadedChunksCount();
    }
}
