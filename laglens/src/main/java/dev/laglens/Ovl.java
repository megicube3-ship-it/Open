package dev.laglens;

import net.minecraft.client.Minecraft;

/** True saat layar loading / resource reload aktif (dikeluarkan dari statistik gameplay). */
final class Ovl {
    private Ovl() { }

    static boolean active() {
        return Minecraft.getInstance().getOverlay() != null;
    }
}
