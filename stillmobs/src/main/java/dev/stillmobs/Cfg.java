package dev.stillmobs;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

/** Pengaturan. Jarak dalam block; 0 = fitur untuk jarak itu dimatikan (kecuali freezeAfter: 0 = semua mob). */
public final class Cfg {
    private Cfg() { }

    public static volatile boolean freeze = true;
    public static volatile boolean freezePlayers = false;
    public static volatile double freezeAfterSq = 0;
    public static volatile int freezeAfter = 0;
    public static volatile double cullMobsSq = 24 * 24;
    public static volatile double cullPlayersSq = 64 * 64;
    public static volatile double cullOthersSq = 20 * 20;
    public static volatile int cullMobs = 24;
    public static volatile int cullPlayers = 64;
    public static volatile int cullOthers = 20;

    public static void load() throws IOException {
        Path f = FabricLoader.getInstance().getConfigDir().resolve("stillmobs.properties");
        Properties p = new Properties();
        if (Files.exists(f)) {
            try (Reader r = Files.newBufferedReader(f)) { p.load(r); }
        }
        freeze = Boolean.parseBoolean(p.getProperty("freeze", "true"));
        freezePlayers = Boolean.parseBoolean(p.getProperty("freezePlayers", "false"));
        freezeAfter = Integer.parseInt(p.getProperty("freezeAfter", "0").trim());
        cullMobs = Integer.parseInt(p.getProperty("cullMobs", "24").trim());
        cullPlayers = Integer.parseInt(p.getProperty("cullPlayers", "64").trim());
        cullOthers = Integer.parseInt(p.getProperty("cullOthers", "20").trim());
        freezeAfterSq = (double) freezeAfter * freezeAfter;
        cullMobsSq = (double) cullMobs * cullMobs;
        cullPlayersSq = (double) cullPlayers * cullPlayers;
        cullOthersSq = (double) cullOthers * cullOthers;
        p.setProperty("freeze", Boolean.toString(freeze));
        p.setProperty("freezePlayers", Boolean.toString(freezePlayers));
        p.setProperty("freezeAfter", Integer.toString(freezeAfter));
        p.setProperty("cullMobs", Integer.toString(cullMobs));
        p.setProperty("cullPlayers", Integer.toString(cullPlayers));
        p.setProperty("cullOthers", Integer.toString(cullOthers));
        try (Writer w = Files.newBufferedWriter(f)) {
            p.store(w, "StillMobs: freeze=bekukan animasi mob; freezeAfter=jarak mulai beku (0=semua); cullMobs/cullPlayers/cullOthers=jarak maksimum entity digambar (0=tidak dibatasi)");
        }
    }
}
