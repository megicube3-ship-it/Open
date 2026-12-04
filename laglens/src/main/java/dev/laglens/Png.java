package dev.laglens;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;

/** Ping ke server. */
final class Png {
    private Png() { }

    static String info() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null) return "";
        PlayerInfo pi = mc.getConnection().getPlayerInfo(mc.player.getUUID());
        return pi == null ? "" : "ping=" + pi.getLatency();
    }
}
