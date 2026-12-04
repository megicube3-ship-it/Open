package dev.laglens;

import net.minecraft.client.Minecraft;

/** Jumlah partikel. */
final class Prt {
    private Prt() { }

    static String info() {
        Minecraft mc = Minecraft.getInstance();
        return "particles=" + mc.particleEngine.countParticles();
    }
}
