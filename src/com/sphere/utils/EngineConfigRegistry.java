package com.sphere.utils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Global Configuration Hub for Sphere: the environment Sphere was started in, then the variables settings.conf sets,
 * as bash leaves them once it has read the file. SettingsManager does the reading, so Sphere reads settings.conf one
 * way only.
 */
public final class EngineConfigRegistry {

    private static final Map<String, String> RESOLVED_CACHE = new HashMap<>();
    private static final Map<String, String> KEY_TO_CATEGORY_MAP = new HashMap<>();

    // Tracks keys that are marked for export into external runtime processes
    private static final Set<String> EXPORTED_KEYS = new HashSet<>();

    // Categories strictly restricted from being exported into child sandboxes
    private static final Set<String> EXPORT_BLACKLIST = Set.of("SYSTEM_PATH", "TERMINAL_CONFIG");

    private EngineConfigRegistry() {}

    /**
     * The registry made again: the environment first, then settings.conf's variables on top of it, each as the last
     * line setting it leaves it (PATH=$HOME/bin:$PATH has put $HOME/bin in front of the environment's PATH).
     */
    public static synchronized void synchronize(SettingsManager settingsManager) {
        if (settingsManager == null) return;

        RESOLVED_CACHE.clear();
        KEY_TO_CATEGORY_MAP.clear();
        EXPORTED_KEYS.clear();

        System.getenv().forEach((envKey, envValue) -> {
            // Windows keeps hidden variables whose names start with '=' (the current folder of each drive)
            if (!envKey.startsWith("=")) {
                String key = envKey.toUpperCase().trim();
                RESOLVED_CACHE.put(key, envValue);
                KEY_TO_CATEGORY_MAP.put(key, "HOST_SYSTEM_ENVIRONMENT");
                EXPORTED_KEYS.add(key);
            }
        });

        settingsManager.variables().forEach((key, value) -> {
            String category = settingsManager.sectionOf(key);
            RESOLVED_CACHE.put(key, value);
            KEY_TO_CATEGORY_MAP.put(key, category);
            if (!EXPORT_BLACKLIST.contains(category)) {
                EXPORTED_KEYS.add(key);
            }
        });
    }

    /**
     * Universal access method to read properties safely anywhere inside Sphere.
     * Fires a descriptive warning if an operational module queries a nonexistent lookup identity.
     */
    public static synchronized String get(String key) {
        if (key == null) return "";
        String lookupKey = key.toUpperCase().trim();

        if (!RESOLVED_CACHE.containsKey(lookupKey)) {
            AppLogger.warn("Engine execution layer requested a missing configuration key identifier: \"" + key + "\"");
            return "";
        }

        return RESOLVED_CACHE.get(lookupKey);
    }

    /**
     * Helper accessor returning properties with a default fallback option.
     */
    public static synchronized String getOrDefault(String key, String defaultValue) {
        String val = get(key);
        return val.isEmpty() ? defaultValue : val;
    }

    /**
     * Compiles and outputs a filtered environment map containing exclusively authorized export variables.
     * Designed to safely initialize ProcessBuilder environments for sandboxed compilation scripts and runtimes.
     */
    public static synchronized Map<String, String> getExportEnvironment() {
        Map<String, String> exportMap = new HashMap<>();
        for (String key : EXPORTED_KEYS) {
            exportMap.put(key, RESOLVED_CACHE.getOrDefault(key, ""));
        }
        return exportMap;
    }
}
