package com.sphere.core.commands.components.rootview;

import com.sphere.core.commands.components.rootview.RootScene.Axis;
import com.sphere.core.commands.components.rootview.RootScene.Framed;
import com.sphere.core.commands.components.rootview.RootScene.Graph;
import com.sphere.core.commands.components.rootview.RootScene.Group;
import com.sphere.core.commands.components.rootview.RootScene.Hist;
import com.sphere.core.commands.components.rootview.RootScene.Item;
import com.sphere.core.commands.components.rootview.RootScene.Pad;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;

/**
 * The range of a pad's frame, found as ROOT finds it. A histogram, a graph, a multigraph and a stack each have their own rule,
 * and another one on a logarithmic axis. A bound that someone set is shown as it is, but by a stack on a logarithmic axis,
 * which moves it.
 *
 * <p>What ROOT tells of a frame does not say which of its bounds were set. The rules do: what they would not give by
 * themselves, someone asked for, and it stays when the axis is made logarithmic, when the object changes and in a macro.
 */
final class RootFrame {
    /** The room left above a histogram (TStyle::SetHistTopMargin), around a graph and around a multigraph. */
    private static final double TOP = 0.05;
    private static final double AROUND_GRAPH = 0.1;
    private static final double AROUND_GRAPHS = 0.05;
    /** The bins of the histogram ROOT frames a graph with, unless it has more points. */
    private static final int BINS = 100;

    private RootFrame() {
    }

    /* ------------------------------------------------------------------ */
    /* Titles                                                              */
    /* ------------------------------------------------------------------ */

    /** The title of an object and those of its axes, written in one as ROOT reads them: ";" parts them, "#;" is that sign. */
    static String titles(String... parts) {
        final StringJoiner written = new StringJoiner(";");
        for (String part : parts) {
            final String p = part == null ? "" : part.replace(";", "#;");
            written.add(p.endsWith("#") ? p + " " : p);
        }
        return written.toString();
    }

    /** The title of an object and those of its axes, read from one text; it has no others than those written. */
    static String[] parts(String written) {
        final String[] parts = written.split("(?<!#);", -1);
        for (int i = 0; i < parts.length; i++) parts[i] = parts[i].replace("#;", ";");
        return parts;
    }

    /* ------------------------------------------------------------------ */
    /* Along x                                                             */
    /* ------------------------------------------------------------------ */

    /** The range an object drawn first gives to the axis in x. */
    static double[] x(Item main, boolean log) {
        final Axis a = main instanceof Hist h ? h.x : main instanceof Framed f ? axis(f, log) : null;
        if (a == null) return new double[]{0, 1};
        final double[] r = main instanceof Framed f && set(f.lo, f.hi) ? new double[]{f.lo, f.hi} : a.shown();
        if (!log || r[0] > 0) return r;
        // the first bin that begins above 0; one that begins at 0 and holds something gives a thousandth of its end
        for (int i = 0; i < a.n; i++) {
            final double from = a.edge(i);
            if (from < r[0] || from >= r[1]) continue;
            if (from > 0) return new double[]{from, r[1]};
            if (from == 0 && main instanceof Hist h && h.at(i, 0) != 0) return new double[]{0.001 * a.edge(i + 1), r[1]};
        }
        return r;
    }

    /** The axis in x of an object drawn first, when its bins have names: a stack has those of its first histogram. */
    static Axis named(Item main) {
        return main instanceof Hist h ? named(h.x) : main instanceof Group g && !graphs(g) ? named(axis(g, false)) : null;
    }

    static Axis named(Axis a) {
        return a != null && a.labels != null && a.labels.length > 0 ? a : null;
    }

    /** Whether a range was given. */
    static boolean set(double lo, double hi) {
        return Double.isFinite(lo) && Double.isFinite(hi) && lo < hi;
    }

    /** The bins of a stack that a range of x goes over, the first and the last, numbered from 1 as ROOT does. */
    static int[] bins(Group stack, double lo, double hi) {
        final Axis a = axis(stack, false);
        if (a == null) return new int[]{0, 0};
        // a range that begins or ends between two bins is not over the next one, whatever its last digits
        final double inside = 1e-6 * (hi - lo);
        final int first = a.bin(lo + inside);
        final int last = a.bin(hi - inside);
        return new int[]{first < 0 ? 1 : first + 1, last < 0 ? a.n : last + 1};
    }

    /** The axis of the histogram ROOT makes to frame an object; null when it holds nothing. */
    private static Axis axis(Framed f, boolean log) {
        final Axis a = new Axis();
        if (f instanceof Group g && !graphs(g)) {
            // the bins of the first histogram, from the lowest limit to the highest
            Axis first = null;
            for (Item i : g.items) {
                if (!(i instanceof Hist h)) continue;
                if (first == null) {
                    first = h.x;
                    a.n = first.n;
                    a.edges = first.edges;
                    a.lo = first.lo;
                    a.hi = first.hi;
                    a.labels = first.labels;
                }
                if (a.edges != null) break;
                a.lo = Math.min(a.lo, h.x.lo);
                a.hi = Math.max(a.hi, h.x.hi);
            }
            return first == null ? null : a;
        }
        a.n = BINS;
        double[] r = null;
        for (Graph g : graphsOf(f)) {
            a.n = Math.max(a.n, g.x.length);
            r = union(r, range(g.x, g.exl, g.exh, log));
        }
        if (set(f.lo, f.hi)) {
            a.lo = f.lo;
            a.hi = f.hi;
            return a;
        }
        if (r == null) return null;
        if (r[0] == r[1]) r[1]++;
        final boolean one = f instanceof Graph;
        final double room = (one ? AROUND_GRAPH : AROUND_GRAPHS) * (r[1] - r[0]);
        a.lo = r[0] - room;
        a.hi = r[1] + room;
        // a graph stops at 0 when its points do, a multigraph does not
        if (a.lo < 0 && r[0] >= 0 && (log || one)) a.lo = log ? 0.9 * r[0] : 0;
        if (a.hi > 0 && r[1] <= 0 && (log || one)) a.hi = log ? 1.1 * r[1] : 0;
        if (log && a.lo <= 0) a.lo = a.hi > 1000 ? 1 : 0.001 * a.hi;
        return a;
    }

    private static boolean graphs(Group g) {
        return "mgraph".equals(g.kind);
    }

    private static List<Graph> graphsOf(Framed f) {
        if (f instanceof Graph g) return g.x.length == 0 ? List.of() : List.of(g);
        final List<Graph> out = new ArrayList<>();
        if (f instanceof Group g) for (Item i : g.items) if (i instanceof Graph m && m.x.length > 0) out.add(m);
        return out;
    }

    /** The values with their error bars. On a logarithmic axis, the least one is the last above 0 met on the way down. */
    private static double[] range(double[] v, double[] below, double[] above, boolean log) {
        double lo = Double.NaN;
        double hi = Double.NaN;
        double positive = 0;
        for (double value : v) {
            if (!Double.isFinite(value)) continue;
            final boolean first = Double.isNaN(lo);
            lo = first ? value : Math.min(lo, value);
            hi = first ? value : Math.max(hi, value);
            if (!first && lo > 0) positive = lo;
        }
        if (Double.isNaN(lo)) return null;
        if (log && positive > 0) lo = positive;
        for (int i = 0; below != null && above != null && i < v.length; i++) {
            if (!Double.isFinite(v[i])) continue;
            final double foot = v[i] - below[i];
            if (foot < lo) lo = !log || foot > 0 ? foot : Math.min(lo, v[i] / 3);
            hi = Math.max(hi, v[i] + above[i]);
        }
        return new double[]{lo, hi};
    }

    private static double[] union(double[] a, double[] b) {
        return a == null ? b : b == null ? a : new double[]{Math.min(a[0], b[0]), Math.max(a[1], b[1])};
    }

    /* ------------------------------------------------------------------ */
    /* Along y                                                             */
    /* ------------------------------------------------------------------ */

    /**
     * The range the object drawn first in a pad gives to the axis in y.
     *
     * @param zoom the range shown in x when it is not the object's own, else null: a histogram and a stack are as high as the
     *     bins seen
     */
    static double[] y(Pad pad, String option, double[] zoom, boolean log) {
        final Item main = pad.main();
        if (main instanceof Hist h) {
            final double[] r = histogram(h, RootOption.of(h, option), zoom, log);
            // an empty frame that begins at 0 or below, where a logarithmic axis cannot: at the half of the least drawn in it
            final double least = log && !(h.min > 0) && empty(h) ? least(pad, zoom != null ? zoom : h.x.shown()) : 0;
            return least > 0 && least < r[1] ? new double[]{0.5 * least, r[1]} : r;
        }
        final double[] r = main instanceof Framed f ? heights(f, option, zoom, log) : null;
        return r == null ? new double[]{log ? 0.1 : 0, 1} : shown(r[0], r[1], log);
    }

    /** Whether a histogram only frames what is drawn over it (TPad::DrawFrame). */
    private static boolean empty(Hist h) {
        for (double v : h.v) if (v != 0) return false;
        return true;
    }

    /** The least value above 0 drawn in a pad between two values of x; 0 when there is none. */
    private static double least(Pad pad, double[] seen) {
        double least = Double.POSITIVE_INFINITY;
        for (Item i : pad.items) {
            for (Graph g : i instanceof Framed f ? graphsOf(f) : List.<Graph>of()) {
                for (int k = 0; k < g.x.length; k++) least = lesser(least, g.x[k], g.y[k], seen);
            }
            final List<Hist> bins = i instanceof Hist h && h.dim == 1 ? List.of(h)
                : !(i instanceof Group g) || graphs(g) ? List.of() : apart(g.option) ? members(g) : sums(g);
            for (Hist h : bins) for (int k = 0; k < h.nx(); k++) least = lesser(least, h.x.center(k), h.at(k, 0), seen);
        }
        return Double.isFinite(least) ? least : 0;
    }

    private static double lesser(double least, double x, double y, double[] seen) {
        return y > 0 && x >= seen[0] && x <= seen[1] ? Math.min(least, y) : least;
    }

    /** Two bounds, made a range that can be shown. */
    private static double[] shown(double lo, double hi, boolean log) {
        if (log) return hi > 0 ? new double[]{lo > 0 && lo < hi ? lo : 0.001 * hi, hi} : new double[]{0.1, 1};
        if (lo < hi) return new double[]{lo, hi};
        return lo > 0 ? new double[]{0, 2 * hi} : lo < 0 ? new double[]{2 * lo, 0} : new double[]{0, 1};
    }

    /** A range told to an axis, or one that it can show when it is logarithmic and the range begins at 0 or below. */
    static double[] positive(double[] r, boolean log) {
        if (!log || r[0] > 0 && r[1] > 0) return r;
        return r[1] > 0 ? new double[]{1e-4 * r[1], r[1]} : new double[]{0.1, 1};
    }

    /** Whether a bin is seen, in the range shown or in the one its own axis was given. */
    private static boolean seen(Axis a, int i, double[] zoom) {
        final double[] r = zoom != null ? zoom : a.shown();
        return a.center(i) >= r[0] && a.center(i) <= r[1];
    }

    /** As THistPainter::PaintInit. */
    private static double[] histogram(Hist h, RootOption o, double[] zoom, boolean log) {
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        double bottom = Double.POSITIVE_INFINITY;
        for (int i = 0; i < h.nx(); i++) {
            final double c = h.at(i, 0);
            if (!Double.isFinite(c) || !seen(h.x, i, zoom)) continue;
            hi = Math.max(hi, c);
            bottom = Math.min(bottom, c);
            if (!log || c > 0) lo = Math.min(lo, c);
            if (o.errors()) {
                final double e = h.error(i);
                hi = Math.max(hi, c + e);
                if (!log || c - e > 0.01 * Math.abs(c)) lo = Math.min(lo, c - e);
            }
            if (!o.functions()) continue;
            for (Hist f : h.fits) {
                final double value = Math.min(value(f, h.x.center(i)), Double.isNaN(f.max) ? Double.POSITIVE_INFINITY : f.max);
                if (Double.isNaN(value)) continue;
                hi = Math.max(hi, value);
                if (log && c > 0 && value > 0.3 * c) lo = Math.min(lo, value);
            }
        }
        if (bottom == Double.POSITIVE_INFINITY) return new double[]{log ? 0.1 : 0, 1};
        double least = log && h.min <= 0 ? Double.NaN : h.min;
        if (h.isFunction() && Double.isNaN(least) && bottom > 0) {
            // a function begins at its least value where a histogram would go down to the half of it
            least = Math.max(0, bottom - TOP * ((Double.isNaN(h.max) ? hi : h.max) - bottom));
            if (log && least == 0) least = bottom;
        }
        final boolean below = !Double.isNaN(least);
        final boolean above = !Double.isNaN(h.max);
        if (above) hi = h.max;
        final double[] r = log && hi == 0 ? new double[]{0.01, 10} : shown(below ? least : lo, hi, log);
        if (log) return new double[]{below ? r[0] : 0.5 * r[0], above ? r[1] : 2 * (0.9 / 0.95) * r[1]};
        if (!below) {
            final double room = TOP * (r[1] - r[0]);
            r[0] = r[0] >= 0 && r[0] - room <= 0 ? 0 : r[0] - room;
        }
        if (!above) r[1] += TOP * (r[1] - r[0]);
        return r;
    }

    /** A function at a point, by the cubic through the four points nearest to it that it is drawn with; NaN out of its range. */
    private static double value(Hist f, double x) {
        if (!f.isFunction() || !(x >= f.x.lo && x <= f.x.hi)) return Double.NaN;
        final int bin = x < f.x.hi ? f.x.bin(x) : f.nx() - 1;
        final int from = Math.max(0, Math.min(f.nx() - 4, x < f.x.center(bin) ? bin - 2 : bin - 1));
        final int to = Math.min(f.nx(), from + 4);
        double sum = 0;
        for (int i = from; i < to; i++) {
            double term = f.at(i, 0);
            for (int k = from; k < to; k++) if (k != i) term *= (x - f.x.center(k)) / (f.x.center(i) - f.x.center(k));
            sum += term;
        }
        return sum;
    }

    /** The bounds of the frame of a graph, a multigraph or a stack, before they are made a range that can be shown. */
    private static double[] heights(Framed f, String option, double[] zoom, boolean log) {
        if (f instanceof Group g && !graphs(g)) {
            return stack(g, option, zoom != null || !set(g.lo, g.hi) ? zoom : new double[]{g.lo, g.hi}, log);
        }
        double[] r = null;
        for (Graph g : graphsOf(f)) r = union(r, range(g.y, g.eyl, g.eyh, log));
        if (r == null) return set(f.min, f.max) ? new double[]{f.min, f.max} : null;
        if (r[0] == r[1]) r[1]++;
        double lo;
        double hi;
        if (f instanceof Group && log) {
            if (r[0] <= 0) r[0] = 0.001 * r[1];
            final double decades = Math.log10(r[1] / r[0]);
            lo = r[0] / (1 + 0.5 * decades);
            hi = r[1] * (1 + 0.2 * decades);
        } else {
            final double room = (f instanceof Graph ? AROUND_GRAPH : AROUND_GRAPHS) * (r[1] - r[0]);
            lo = r[0] - room;
            hi = r[1] + room;
            if (lo < 0 && r[0] >= 0) lo = f instanceof Graph ? 0.9 * r[0] : 0;
            if (hi > 0 && r[1] <= 0 && f instanceof Group) hi = 0;
        }
        if (!Double.isNaN(f.max)) hi = f.max;
        if (!Double.isNaN(f.min)) lo = f.min;
        return new double[]{lo, hi};
    }

    /** As THStack::BuildAndPaint. */
    private static double[] stack(Group s, String option, double[] zoom, boolean log) {
        final boolean apart = apart(option);
        final boolean errors = option.contains("E");
        // the bins seen are those ROOT looks for the highest in; it looks for the least in all of them when it has that already
        final double[] low = apart || !Double.isNaN(s.max) ? null : zoom;
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        double positive = Double.POSITIVE_INFINITY;
        final List<Hist> drawn = apart ? members(s) : sums(s);
        for (Hist h : apart || drawn.isEmpty() ? drawn : drawn.subList(drawn.size() - 1, drawn.size())) {
            for (int i = 0; i < h.nx(); i++) {
                final double c = h.at(i, 0);
                if (!Double.isFinite(c)) continue;
                final double e = errors ? h.error(i) : 0;
                // a histogram that was given bounds of its own counts for them
                final double top = Double.isNaN(h.max) ? c : h.max;
                final double foot = Double.isNaN(h.min) ? c : h.min;
                if (seen(h.x, i, zoom)) hi = Math.max(hi, Math.max(top, c + e));
                if (!seen(h.x, i, low)) continue;
                lo = Math.min(lo, Math.min(foot, c - e));
                if (foot > 0) positive = Math.min(positive, foot);
                if (errors && c - e > 0) positive = Math.min(positive, c - e);
            }
        }
        if (hi == Double.NEGATIVE_INFINITY) return set(s.min, s.max) ? new double[]{s.min, s.max} : null;
        final boolean above = !Double.isNaN(s.max) && !(log && s.max <= 0);
        final boolean below = !Double.isNaN(s.min) && !(log && s.min <= 0);
        final double most = above ? s.max : hi;
        if (!log) return new double[]{below ? s.min : Math.min(0, lo), above ? most : (1 + TOP) * most};
        final double least = below ? s.min : Double.isFinite(positive) ? 0.9 * positive : 0.001 * most;
        final double decades = Math.log10(most / least);
        return new double[]{apart && below ? least : least / (1 + 0.5 * decades),
            apart && above ? most : most * (1 + 0.2 * decades)};
    }

    /** Whether the members of a stack are drawn side by side, not one over the other. */
    static boolean apart(String option) {
        return option != null && option.toUpperCase(Locale.ROOT).contains("NOSTACK");
    }

    /** The histograms of one dimension of a stack. */
    static List<Hist> members(Group s) {
        final List<Hist> out = new ArrayList<>();
        for (Item i : s.items) if (i instanceof Hist h && h.dim == 1) out.add(h);
        return out;
    }

    /** What a stack draws: each histogram added to those before it, with its own looks and the errors of them all. */
    static List<Hist> sums(Group s) {
        final List<Hist> out = new ArrayList<>();
        for (Hist h : members(s)) {
            final Hist under = out.isEmpty() ? null : out.get(out.size() - 1);
            final Hist sum = new Hist();
            sum.kind = h.kind;
            sum.className = h.className;
            sum.name = h.name;
            sum.option = h.option;
            sum.dim = 1;
            sum.x = h.x;
            sum.line = h.line;
            sum.lineWidth = h.lineWidth;
            sum.lineStyle = h.lineStyle;
            sum.fill = h.fill;
            sum.fillStyle = h.fillStyle;
            sum.marker = h.marker;
            sum.markerStyle = h.markerStyle;
            sum.markerSize = h.markerSize;
            sum.sumw2 = h.sumw2 || under != null && under.sumw2;
            sum.v = new double[h.nx()];
            sum.err = new double[h.nx()];
            for (int i = 0; i < sum.v.length; i++) {
                final boolean on = under != null && i < under.nx();
                sum.v[i] = h.at(i, 0) + (on ? under.v[i] : 0);
                sum.err[i] = Math.hypot(h.error(i), on ? under.err[i] : 0);
            }
            out.add(sum);
        }
        return out;
    }

    /* ------------------------------------------------------------------ */
    /* What was asked for                                                  */
    /* ------------------------------------------------------------------ */

    /**
     * Keeps, of the frame ROOT left around the first object of a pad, what its rules would not have given: the bounds that
     * were set, on the axis or with the mouse.
     */
    static void learn(Pad pad) {
        final List<Hist> functions = new ArrayList<>();
        for (Item i : pad.items) RootScene.functions(i, functions);
        for (Hist f : functions) if (f.dim == 1 && !Double.isNaN(f.min) && found(f, pad)) f.min = Double.NaN;
        if (!(pad.main() instanceof Framed f) || f.frame == null) return;
        final double[] left = f.frame;
        f.frame = null;
        if (left.length < 2 || !set(left[0], left[1])) return;
        final Axis a = axis(f, pad.logx);
        if (a != null && (off(left[0], a.lo, left[0], left[1]) || off(left[1], a.hi, left[0], left[1]))) {
            f.lo = left[0];
            f.hi = left[1];
        }
        if (left.length < 4 || !set(left[2], left[3])) return;
        // an axis made logarithmic over a frame that begins at 0 or below: ROOT draws nothing, and its own frame is better
        if (f instanceof Group && pad.logy && left[2] <= 0) return;
        final String option = f.opt();
        final double[] r = heights(f, option, null, pad.logy);
        final boolean low = r == null || off(left[2], r[0], left[2], left[3]);
        final boolean high = r == null || off(left[3], r[1], left[2], left[3]);
        if ((low || high) && moves(f, option, pad.logy)) {
            final double[] told = asked(left[2], left[3]);
            f.min = told[0];
            f.max = told[1];
        } else {
            if (low) f.min = left[2];
            if (high) f.max = left[3];
        }
    }

    /**
     * Whether the least value a function shows is the one ROOT found for it, and keeps as if it had been set (TF1::Paint): a
     * twentieth of the range under its least, or under the foot of the frame it is drawn over, but not below 0; and again a
     * twentieth lower each time it is painted on a logarithmic axis.
     */
    private static boolean found(Hist f, Pad pad) {
        double least = Double.POSITIVE_INFINITY;
        double most = Double.NEGATIVE_INFINITY;
        if (f == pad.main()) {
            for (int i = 0; i < f.nx(); i++) {
                final double c = f.at(i, 0);
                if (!Double.isFinite(c) || !seen(f.x, i, null)) continue;
                least = Math.min(least, c);
                most = Math.max(most, c);
            }
            if (!Double.isNaN(f.max)) most = f.max;
        } else if (pad.hasUserRange()) {
            least = pad.uy1 + pad.bm * (pad.uy2 - pad.uy1);
            most = pad.uy2 - pad.tm * (pad.uy2 - pad.uy1);
        }
        if (!(least > 0 && least < most)) return false;
        final double digits = 1e-8 * (least + most);
        double foot = least - TOP * (most - least);
        if (foot <= 0) return f.min == 0 || Math.abs(f.min - least) <= digits;
        do {
            if (Math.abs(f.min - foot) <= digits) return true;
            foot -= TOP * (most - foot);
        } while (pad.logy && foot > 0);
        return false;
    }

    /** Whether a bound is not the one a rule gives, beyond the digits the numbers are sent with. */
    private static boolean off(double left, double rule, double lo, double hi) {
        return !(Math.abs(left - rule) <= 1e-6 * (hi - lo) + 1e-8 * Math.max(Math.abs(lo), Math.abs(hi)));
    }

    /** Whether an object shows other bounds than those it is told: a stack on a logarithmic axis does. */
    static boolean moves(Item main, String option, boolean log) {
        return log && main instanceof Group g && !graphs(g) && !apart(option);
    }

    /**
     * The bounds to tell a stack on a logarithmic axis, for it to show those wanted. Told d decades, from least to most, it
     * shows from least / (1 + d/2) to most (1 + d/5): d is found by halves, as what is shown grows with it.
     */
    static double[] asked(double lo, double hi) {
        final double wanted = Math.log10(hi / lo);
        double a = 0;
        double b = wanted;
        for (int k = 0; k < 60; k++) {
            final double d = 0.5 * (a + b);
            if (d + Math.log10((1 + 0.5 * d) * (1 + 0.2 * d)) < wanted) a = d;
            else b = d;
        }
        return new double[]{lo * (1 + 0.5 * a), hi / (1 + 0.2 * a)};
    }
}
