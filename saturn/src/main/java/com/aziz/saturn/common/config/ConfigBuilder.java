package com.aziz.saturn.common.config;

import com.aziz.saturn.common.Saturn;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

public class ConfigBuilder {
    private static final Map<String, Boolean> values = new HashMap<>();

    public static void build() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("saturn-optimizations.properties");
        Properties props = new Properties();
        if (Files.exists(file)) {
            try (Reader r = Files.newBufferedReader(file)) {
                props.load(r);
            } catch (IOException e) {
                Saturn.getLogger().warn("Could not read Saturn config, using defaults", e);
            }
        }
        for (Option option : SaturnOptions.getOptions()) {
            String v = props.getProperty(option.name());
            boolean b = v == null ? option.value() : Boolean.parseBoolean(v.trim());
            values.put(option.name(), b);
            props.setProperty(option.name(), Boolean.toString(b));
        }
        try (Writer w = Files.newBufferedWriter(file)) {
            props.store(w, "Saturn optimizations (true/false)");
        } catch (IOException e) {
            Saturn.getLogger().warn("Could not write Saturn config", e);
        }
        Saturn.getLogger().info("Loaded Saturn config file with {} configurable options", SaturnOptions.getOptions().size());
    }

    public static boolean isEnabled(String name) {
        return values.getOrDefault(name, true);
    }
}
