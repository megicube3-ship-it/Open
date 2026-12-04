package dev.stillmobs;

import net.fabricmc.api.ClientModInitializer;

public class StillMobsMod implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        try {
            Cfg.load();
            System.out.println("[StillMobs] aktif: freezeAfter=" + Cfg.freezeAfter + " cullMobs=" + Cfg.cullMobs
                + " cullPlayers=" + Cfg.cullPlayers + " cullOthers=" + Cfg.cullOthers);
        } catch (Throwable t) {
            System.err.println("[StillMobs] config gagal: " + t);
        }
    }
}
