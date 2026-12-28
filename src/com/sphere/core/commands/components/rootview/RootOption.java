package com.sphere.core.commands.components.rootview;

import com.sphere.core.commands.components.rootview.RootScene.Hist;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What ROOT draws of a histogram of one dimension for an option, read as ROOT reads it: the words first, then the letters that
 * are left. "HIST E" is the outline and the error bars, "HIST P" the points alone, and no option at all the error bars of a
 * histogram that keeps its own. The frame holds what is drawn, so its range follows from the same answer.
 *
 * @param axes whether only the axes are drawn, again and over the rest
 * @param errorStyle the digit after E: 1 ends the bars with a line, 2 makes them boxes, 3 and more a band
 * @param across whether the error bars show the width of the bins, which X0 takes away
 * @param zeros whether what is empty, or on the edge of the frame, is drawn like the rest (E0, P0)
 * @param stars whether the points are stars, whatever their own marker is
 * @param curve whether the line is the smooth one of "C": what it is filled with is then under it, not under the bins
 * @param functions whether the functions fitted to the histogram are drawn with it
 */
record RootOption(boolean axes, boolean outline, boolean errors, int errorStyle, boolean across, boolean zeros, boolean points,
                  boolean stars, boolean line, boolean curve, boolean bars, boolean functions) {

    /** What is for a group or for its pad: how the members share it, and colors, which they have by now. */
    private static final Pattern SHARED = Pattern.compile("SAME[S0]?|NOSTACKB?|NOCLEAR|PADS\\d*|PFC|PLC|PMC");
    /** What says nothing of how to draw one dimension: the outline is drawn. */
    private static final Pattern OTHER = Pattern.compile("X\\+|Y\\+|CONT\\d?|ARR|BOX\\d?|COLZ?|LEGO\\d?|SURF\\d?|PIE|SCAT");
    private static final Pattern WORDS = Pattern.compile("H?BAR\\d?|FUNC|HIST|AXI[SG]|MIN0|TEXT\\d*");

    /** The letters of an option that a member of a group is drawn with too. */
    static String shared(String option) {
        return SHARED.matcher(option.toUpperCase(Locale.ROOT)).replaceAll(" ").strip();
    }

    static RootOption of(Hist h, String option) {
        String o = shared(option);
        // the outline: -1 when something else takes its place, 1 when only error bars do, 2 when nothing does
        int outline = o.isEmpty() || OTHER.matcher(o).find() ? 1 : 0;
        o = OTHER.matcher(o).replaceAll(" ");
        final boolean axes = o.contains("AXI"), alone = o.contains("FUNC"), histogram = o.contains("HIST");
        final boolean chart = o.contains("BAR");
        if (histogram) outline = 2;
        o = WORDS.matcher(o).replaceAll(" ");
        final boolean curve = o.contains("C"), line = curve || o.contains("L");
        final boolean stars = o.contains("*"), points = stars || o.contains("P");
        if (curve) outline = -1;
        if (o.contains("][")) outline = 1;
        if (o.contains("L") || o.contains("P")) outline = -1;
        if (o.contains("H")) outline = 2;
        if (o.contains("B")) outline = -1;
        final boolean zeros = o.contains("E0") || o.contains("P0");
        if (h.isFunction()) {
            return new RootOption(axes, outline == 2, false, 0, false, zeros, points, stars, true, true, chart || o.contains("B"),
                false);
        }

        boolean errors = o.contains("E") || h.sumw2 && !histogram;
        int style = 0;
        for (int k = 1; k <= 6; k++) if (o.contains("E" + k)) style = k;
        if (errors && !anyError(h)) {
            errors = false;
            if (!line && !points) outline = 2;
        }
        // error bars are drawn in place of all else, but for an outline asked for with them
        final boolean rest = !errors || outline == 2;
        final boolean bars = chart || rest && o.contains("B");
        final boolean nothing = !errors && !points && !line && !bars && outline <= 0 && !alone;
        return new RootOption(axes, nothing || rest && outline > 0, errors, style, !o.contains("X0"), zeros, points, stars,
            rest && line, curve, bars, !histogram);
    }

    private static boolean anyError(Hist h) {
        for (int i = 0; i < h.nx(); i++) if (h.error(i) > 0) return true;
        return false;
    }
}
