package dev.laglens;

import net.minecraft.client.Minecraft;

/** Info setelan game dan server, ditulis sekali di header laporan. */
final class Cfg {
    private Cfg() { }

    static String info() {
        Minecraft mc = Minecraft.getInstance();
        StringBuilder sb = new StringBuilder();
        sb.append("renderDistance=").append(mc.options.renderDistance().get());
        sb.append(" simulationDistance=").append(mc.options.simulationDistance().get());
        sb.append(" maxFps=").append(mc.options.framerateLimit().get());
        sb.append(" singleplayer=").append(mc.hasSingleplayerServer());
        if (mc.getCurrentServer() != null) sb.append(" server=").append(mc.getCurrentServer().ip);
        return sb.toString();
    }
}
