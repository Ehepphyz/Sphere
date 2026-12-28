package com.sphere.core.hepstats;

/**
 * What the mouse last pointed at in Sphere (a plot, a branch, an SNN arrow, a chart): ':hepstats run ... --here' and
 * ':scode hepstats ... --here' take their data from it.
 */
public final class Pointed {

    private Pointed() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    private static volatile Sample sample;
    private static volatile HepstatsSettings.Context context;
    private static volatile String where;

    /** Remembers what the mouse points at, where. */
    public static void set(Sample s, HepstatsSettings.Context c, String place) {
        if (s == null || s.isEmpty()) {
            return;
        }
        sample = s;
        context = c;
        where = place;
    }

    /** The data last pointed at; null when nothing was. */
    public static Sample sample() {
        return sample;
    }

    public static HepstatsSettings.Context context() {
        return context;
    }

    /** Where it was pointed at, in words ("the Plots tab", "an SNN arrow"). */
    public static String where() {
        return where;
    }
}
