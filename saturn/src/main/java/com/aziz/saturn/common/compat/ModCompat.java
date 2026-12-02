package com.aziz.saturn.common.compat;

import net.fabricmc.loader.api.FabricLoader;

public class ModCompat {
    public static final String MIXIN_PATH = "com.aziz.saturn.mixin.";

    public static boolean applyModCompatibilities(String mixinClassName) {
        FabricLoader l = FabricLoader.getInstance();
        if (l.isModLoaded("radium") && mixinClassName.startsWith(MIXIN_PATH + "allocations.composter")) {
            return false;
        }
        return true;
    }
}
