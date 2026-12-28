package com.sphere.utils;

import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/**
 * What a class keeps from one session to the next. Java files it under the name of the class's package, so a
 * package that changes its name starts again from nothing. What was kept under the former name is taken over here,
 * once; the former entries stay where they are.
 */
public final class KeptSettings {
    private static final String FORMER = "/com/sphere/components";
    private static final String NOW = "/com/sphere/core/commands/components";

    /** Set once the former entries have been read: what is cleared afterwards must not come back. */
    private static final String TAKEN = "former.taken";

    private KeptSettings() {
    }

    public static synchronized Preferences of(Class<?> c) {
        final Preferences now = Preferences.userNodeForPackage(c);
        final String path = now.absolutePath();
        if (path.equals(NOW) || path.startsWith(NOW + "/")) {
            takeOver(FORMER + path.substring(NOW.length()), now);
        }
        return now;
    }

    private static void takeOver(String former, Preferences now) {
        try {
            if (now.getBoolean(TAKEN, false) || !Preferences.userRoot().nodeExists(former)) return;
            final Preferences before = Preferences.userRoot().node(former);
            for (String key : before.keys()) {
                if (now.get(key, null) == null) now.put(key, before.get(key, ""));
            }
            now.putBoolean(TAKEN, true);
        } catch (BackingStoreException | IllegalStateException e) {
            AppLogger.warn("The settings kept in " + former + " could not be taken over: " + e.getMessage());
        }
    }
}
