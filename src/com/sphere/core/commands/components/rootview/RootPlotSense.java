package com.sphere.core.commands.components.rootview;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What a histogram needs for its plot to be read right, worked out from its
 * contents before it is drawn.
 *
 * A plot that draws every histogram the same way shows an empty frame for a
 * histogram nothing filled, hides the one bar of a spike under the statistics
 * box, and says nothing of the ninety per cent of the content that fell
 * outside the axis. Looking at the contents first tells the plot what to say
 * and where to put things: an empty histogram is said to be empty, content
 * outside the axis is counted at the edge it left by, bars with negative
 * weights hang below zero in their own color, a few filled bins get their
 * values (and their particle names on a pdgId axis) written above them, and
 * the statistics box goes to the corner the data leave free.
 */
final class RootPlotSense {

    /** Nothing was filled: no entries and no content, in range or not. */
    final boolean empty;
    /** Entries were counted but their weights add up to nothing anywhere. */
    final boolean weightless;
    /** There is content, but none of it within the axis. */
    final boolean allOutside;
    /** Sums of contents below the axis, on it and above it. */
    final double under;
    final double inside;
    final double over;
    /** Shares of the whole content (counted in absolute value) below and above the axis. */
    final double shareUnder;
    final double shareOver;
    /** Bins on the axis that hold a negative sum of weights, and that sum. */
    final int negativeBins;
    final double negativeSum;
    /** Bins on the axis with any content. */
    final int filledBins;
    /** The bin holding the most, counted from 1, and its share of the axis' content. */
    final int peakBin;
    final double peakShare;
    /** Weights other than one: the sum of weights is not a count. */
    final boolean weighted;
    /** The axis is a list of named categories. */
    final boolean labeled;
    /** The axis counts PDG particle numbers. */
    final boolean codes;
    /**
     * A profile: its bins hold means, and what it counted is in its bin
     * entries. Shares, emptiness and negative weights are read there.
     */
    final boolean profile;
    /** Decades between the smallest and the largest positive bin on the axis. */
    final double decades;

    private RootPlotSense(RootHistogram h) {
        final int n = Math.max(0, h.xAxis.bins);
        profile = h.binEntries != null && h.binEntries.length == h.contents.length;
        // What was counted: the contents, or a profile's entries per bin.
        final double[] counted = profile ? h.binEntries : h.contents;
        under = h.dimensions == 1 && counted.length > 0 ? counted[0] : 0;
        over = h.dimensions == 1 && counted.length > n + 1 ? counted[n + 1] : 0;
        double in = 0;
        double absIn = 0;
        double negative = 0;
        int negatives = 0;
        int filled = 0;
        int peak = 0;
        double peakValue = 0;
        double low = Double.POSITIVE_INFINITY;
        double high = 0;
        if (h.dimensions == 1) {
            for (int bin = 1; bin <= n; bin++) {
                final double v = h.content(bin);
                final double c = profile ? (bin < counted.length ? counted[bin] : 0) : v;
                if (c != 0 && Double.isFinite(c)) {
                    in += c;
                    absIn += Math.abs(c);
                }
                if (v == 0 || !Double.isFinite(v)) {
                    continue;
                }
                filled++;
                if (v < 0) {
                    // A profile's mean may well be negative; only a sum of weights says something by it.
                    if (!profile) {
                        negatives++;
                        negative += v;
                    }
                } else {
                    low = Math.min(low, v);
                    high = Math.max(high, v);
                }
                if (!profile && Math.abs(v) > peakValue) {
                    peakValue = Math.abs(v);
                    peak = bin;
                }
            }
        } else {
            // A map: only whether anything is there matters to the plot.
            for (double v : h.contents) {
                if (v != 0 && Double.isFinite(v)) {
                    absIn += Math.abs(v);
                    filled++;
                }
            }
        }
        inside = in;
        final double outside = Math.abs(under) + Math.abs(over);
        final double total = absIn + outside;
        empty = total == 0 && h.entries == 0;
        weightless = total == 0 && h.entries != 0;
        allOutside = absIn == 0 && outside > 0;
        shareUnder = total > 0 ? Math.abs(under) / total : 0;
        shareOver = total > 0 ? Math.abs(over) / total : 0;
        negativeBins = negatives;
        negativeSum = negative;
        filledBins = filled;
        peakBin = peak;
        peakShare = absIn > 0 ? peakValue / absIn : 0;
        weighted = !profile && h.sumw2.length > 0
            && Math.abs(h.tsumw - h.tsumw2) > 1e-9 * Math.max(1, Math.abs(h.tsumw));
        labeled = h.dimensions == 1 && h.xAxis.hasLabels();
        codes = h.dimensions == 1 && !labeled && RootPdg.isCodeAxis(h);
        decades = high > 0 && low < Double.POSITIVE_INFINITY && high > low ? Math.log10(high / low) : 0;
    }

    static RootPlotSense of(RootHistogram h) {
        return new RootPlotSense(h);
    }

    /** Nothing to draw on the axis: the plot says why instead. */
    boolean nothingOnAxis() {
        return empty || weightless || allOutside;
    }

    /** Few filled bins: each one gets its value written above it, so that none goes unseen. */
    boolean tagsBars() {
        return !nothingOnAxis() && filledBins > 0 && filledBins <= 12;
    }

    /** The sentence the plot shows in place of bars when there are none to draw. */
    String verdict(RootHistogram h) {
        if (empty) {
            return "Empty: nothing was filled";
        }
        if (weightless) {
            return String.format(Locale.ROOT, "%s entries, but their weights add up to zero", count(h.entries));
        }
        return String.format(Locale.ROOT, "All the content is outside the axis: %s below %s, %s above %s",
            percent(shareUnder), number(h.xAxis.min), percent(shareOver), number(h.xAxis.max));
    }

    /** A second line under the verdict: what the histogram was booked for. */
    String verdictDetail(RootHistogram h) {
        return String.format(Locale.ROOT, "%d bins from %s to %s, %s entries", h.xAxis.bins, number(h.xAxis.min),
            number(h.xAxis.max), count(h.entries));
    }

    /**
     * Short remarks for the corner of the plot, the most useful first: what
     * the drawing alone would not tell.
     */
    List<String> hints(boolean logY) {
        final List<String> out = new ArrayList<>();
        if (negativeBins > 0) {
            out.add(String.format(Locale.ROOT, "%d bin%s with negative weights", negativeBins, negativeBins > 1 ? "s" : ""));
        }
        if (!logY && decades >= 3 && filledBins > 1) {
            out.add(String.format(Locale.ROOT, "values span %.0f decades: log y shows the small ones", Math.floor(decades)));
        }
        if (peakShare >= 0.9 && filledBins > 1 && !labeled) {
            out.add(String.format(Locale.ROOT, "%s of the content in one bin", percent(peakShare)));
        }
        return out;
    }

    /** Everything noticed, one sentence each, for the inspector. */
    List<String> notes(RootHistogram h) {
        final List<String> out = new ArrayList<>();
        if (nothingOnAxis()) {
            out.add(verdict(h) + ".");
            if (empty) {
                out.add("The histogram was booked, but no event reached the line that fills it.");
            }
            return out;
        }
        if (shareUnder >= 0.001) {
            out.add(String.format(Locale.ROOT, "%s of the content is below %s (underflow).", percent(shareUnder), number(h.xAxis.min)));
        }
        if (shareOver >= 0.001) {
            out.add(String.format(Locale.ROOT, "%s of the content is above %s (overflow).", percent(shareOver), number(h.xAxis.max)));
        }
        if (negativeBins > 0) {
            out.add(String.format(Locale.ROOT, "%d bin%s hold negative weights, %s in all.", negativeBins,
                negativeBins > 1 ? "s" : "", number(negativeSum)));
        }
        if (weighted) {
            out.add(String.format(Locale.ROOT, "Weighted: the bins sum weights (%s for %s entries), the errors are sqrt(sum of w²).",
                number(inside), count(h.entries)));
        }
        if (peakShare >= 0.9 && filledBins > 1) {
            final String label = h.xAxis.label(peakBin);
            out.add(String.format(Locale.ROOT, "%s of the content is in one bin, %s.", percent(peakShare),
                label != null ? RootLatex.text(label)
                    : number(h.xAxis.edge(peakBin - 1)) + " to " + number(h.xAxis.edge(peakBin))));
        }
        if (decades >= 3 && filledBins > 1) {
            out.add(String.format(Locale.ROOT, "The bins span %.1f decades: a log scale shows the small ones.", decades));
        }
        if (codes) {
            final StringBuilder s = new StringBuilder("Particle codes:");
            int shown = 0;
            for (int bin = 1; bin <= h.xAxis.bins && shown < 8; bin++) {
                if (h.content(bin) == 0) {
                    continue;
                }
                final int code = RootPdg.codeOf(h, bin);
                final String name = RootPdg.plainName(code);
                s.append(shown == 0 ? " " : ", ").append(code).append(name == null ? "" : " " + name);
                shown++;
            }
            out.add(s.append('.').toString());
        }
        if (labeled) {
            int named = 0;
            for (int bin = 1; bin <= h.xAxis.bins; bin++) {
                if (h.xAxis.label(bin) != null) {
                    named++;
                }
            }
            out.add(String.format(Locale.ROOT, "%d of %d bins are named categories.", named, h.xAxis.bins));
        }
        return out;
    }

    static String percent(double share) {
        final double p = share * 100;
        if (p >= 99.95 && share < 1) {
            return ">99.9%";
        }
        if (p > 0 && p < 0.1) {
            return "<0.1%";
        }
        // 99.8% is not all of it, and rounded to 100% it would say so.
        return String.format(Locale.ROOT, p >= 10 && p < 99 ? "%.0f%%" : "%.1f%%", p);
    }

    static String number(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e7) {
            return String.valueOf((long) v);
        }
        final double magnitude = Math.abs(v);
        if (magnitude != 0 && (magnitude < 1e-3 || magnitude >= 1e6)) {
            return String.format(Locale.ROOT, "%.3g", v);
        }
        return String.format(Locale.ROOT, "%.4g", v);
    }

    static String count(double entries) {
        return entries == Math.rint(entries) && Math.abs(entries) < 1e15
            ? String.format(Locale.ROOT, "%,d", (long) entries) : number(entries);
    }
}
