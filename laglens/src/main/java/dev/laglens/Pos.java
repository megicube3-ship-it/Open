package dev.laglens;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/** Posisi, arah, dan status gerakan pemain. Stub otomatis dipakai kalau API berubah. */
final class Pos {
    private Pos() { }

    /** o[0..2]=xyz, o[3]=yaw, o[4]=pitch, o[5]=flags, o[6]=dimension hash. */
    static boolean read(double[] o) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) return false;
        o[0] = p.getX();
        o[1] = p.getY();
        o[2] = p.getZ();
        o[3] = p.getYRot();
        o[4] = p.getXRot();
        int f = 0;
        if (p.isSprinting()) f |= 1;
        if (p.isFallFlying()) f |= 2;
        if (p.isPassenger()) f |= 4;
        if (p.isInWater()) f |= 8;
        o[5] = f;
        o[6] = mc.level.dimension().hashCode();
        return true;
    }

    static String dim() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return "none";
        String s = String.valueOf(mc.level.dimension());
        int i = s.lastIndexOf('/');
        if (i >= 0) s = s.substring(i + 1).replace("]", "").trim();
        return s;
    }
}
