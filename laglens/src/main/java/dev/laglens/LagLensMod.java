package dev.laglens;

import net.fabricmc.api.ClientModInitializer;

public class LagLensMod implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        try {
            Recorder.init();
        } catch (Throwable t) {
            System.err.println("[LagLens] init failed: " + t);
        }
    }
}
