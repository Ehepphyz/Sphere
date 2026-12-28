package com.sphere.core.geant4;

import com.sphere.core.geant4.Fate.End;
import com.sphere.core.geant4.Fate.Piece;
import com.sphere.core.geant4.Fate.Rest;
import com.sphere.core.geant4.Fate.Result;
import com.sphere.core.geant4.Fate.Stat;
import com.sphere.core.geant4.Fate.Tally;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * The fate of a beam drawn in four panels: where along its line a particle ends, and how; the energy left along that
 * line, by mechanism; the cascade that follows, or the energy held before each depth when nothing much follows; where
 * all the energy goes. A strip over the first two shows the volumes the line crosses, darker as they are denser.
 */
public final class FatePictures {

    private static final int SCALE = 2;
    /** One color per way to end, kept through the panels; the energy a shower or a stop leaves wears its color. */
    static final Color DECAYS = new Color(0x25, 0x7d, 0xe0);
    static final Color COLLISIONS = new Color(0xf4, 0x72, 0x30);
    static final Color STOPS = new Color(0x00, 0xb8, 0x94);
    static final Color SHOWERS = new Color(0xf2, 0xa6, 0x00);
    static final Color TRACKS = new Color(0x6a, 0x4c, 0xe2);
    static final Color SLATE = new Color(0x5f, 0x6d, 0x7c);
    static final Color MIST = new Color(0xb4, 0xbe, 0xc9);
    static final Color INK = new Color(0x19, 0x19, 0x19);
    static final Color SOFT = new Color(0x66, 0x66, 0x66);
    static final Color FAINT = new Color(0x9a, 0x9a, 0x9a);
    static final Color GRID = new Color(0xe8, 0xe8, 0xe8);
    static final Color EDGE = new Color(0xc8, 0xc8, 0xc8);
    /** Rows of the cascade drawn at most. */
    private static final int ROWS = 16;
    /** The share of those sent, %, below which a band is too thin to be named inside. */
    private static final double THIN = 6.5;

    private FatePictures() {
    }

    /** An axis mapped onto [p0, p0 + len], upward when flipped. */
    private record Axis(double lo, double hi, double p0, double len, boolean flip) {
        double at(double v) {
            final double u = (v - lo) / (hi - lo);
            return flip ? p0 + len - len * u : p0 + len * u;
        }

        List<Double> ticks() {
            final double raw = (hi - lo) / 5;
            final double mag = Math.pow(10, Math.floor(Math.log10(raw)));
            final double step = raw / mag < 1.5 ? mag : raw / mag < 3.5 ? 2 * mag : raw / mag < 7.5 ? 5 * mag : 10 * mag;
            final List<Double> out = new ArrayList<>();
            for (double v = Math.ceil(lo / step - 1e-9) * step; v <= hi + 1e-9 * (hi - lo); v += step) {
                out.add(Math.abs(v) < step * 1e-9 ? 0 : v);
            }
            return out;
        }
    }

    /**
     * The stretch of the line drawn, mm from the source, at the abscissa x over a width w: in a unit, counted from a zero,
     * the source or the design's face.
     */
    private record View(double lo, double hi, double zero, double unit, String name, double x, double w) {
        double at(double mm) {
            return x + (mm - lo) / (hi - lo) * w;
        }

        Axis axis() {
            return new Axis((lo - zero) / unit, (hi - zero) / unit, x, w, false);
        }

        String label(Result r) {
            return (zero > 0 || r.entry() < 0.01 * r.span ? "depth (" : "distance from the source (") + name + ")";
        }

        View from(double left) {
            return new View(lo, hi, zero, unit, name, left, w);
        }
    }

    /** The picture of a run. */
    public static BufferedImage picture(Result r) {
        final int w = 1180;
        final int top = 84;
        final int ph = 300;
        final int h = top + 2 * (ph + 92) + 8;
        final BufferedImage img = new BufferedImage(w * SCALE, h * SCALE, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = paper(img);
        final String title = "Fate of " + r.title();
        float size = 17;
        do {
            g.setFont(font(Font.BOLD, size));
            size -= 0.5f;
        } while (size > 9 && width(g, title) > w - 110);
        g.setColor(INK);
        text(g, title, 70, 30);
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(SOFT);
        text(g, String.format(Locale.ROOT, "%,d particles from %s along %s: energy loss, decays and nuclear collisions "
            + "drawn one by one, showers by their mean profile; no field, no multiple scattering", r.primaries(),
            Fate.point(r.request.origin), Fate.direction(r.request.direction)), 70, 50);
        final double pw = (w - 70 - 90 - 40) / 2.0;
        final double right = 70 + pw + 90;
        final double low = top + ph + 92 + 22;
        final View v = view(r, 70, pw);
        ends(g, r, v, top + 22, ph);
        energy(g, r, v.from(right), top + 22, ph);
        final Branch root = cascade(r);
        if (root.count(0.0005 * r.primaries()) >= 5) {
            tree(g, r, root, 70, low, pw, ph);
        } else {
            held(g, r, v, low, ph);
        }
        budget(g, r, right, low, pw, ph);
        g.dispose();
        return img;
    }

    /** From the source, or from just before the design when nothing to speak of ends on the way to it. */
    private static View view(Result r, double x, double w) {
        final double entry = r.entry();
        double before = 0;
        for (double[] e : r.tally.endDepth) {
            for (int b = 0; b < e.length && r.edges[b + 1] <= entry * (1 + 1e-9); b++) {
                before += e[b];
            }
        }
        final boolean face = before < 0.005 * r.primaries() && entry > 0.02 * r.span;
        final double lo = face ? Math.max(0, entry - 0.04 * (r.span - entry)) : 0;
        final double reach = r.span - lo;
        final double unit = reach < 1 ? 1e-3 : reach < 30 ? 1 : reach < 3000 ? 10 : 1000;
        return new View(lo, r.span, face ? entry : 0, unit, unit < 1 ? "µm" : unit < 10 ? "mm" : unit < 1000 ? "cm" : "m",
            x, w);
    }

    // ------------------------------------------------------------------
    // Along the line
    // ------------------------------------------------------------------

    /** A way to end: its color, its name with its share, its share so far at each edge over what lies under it. */
    private record Band(Color color, String name, double[] under, double[] over) {
    }

    private static void ends(Graphics2D g, Result r, View v, double y, double h) {
        final double[] edges = r.edges;
        final double x = v.x();
        final double w = v.w();
        caption(g, x, y, "Where the " + r.request.particle.display() + " ends, as a share of those sent");
        final double py = y + 34;
        final double ph = h - 62;
        strip(g, r, v, y + 11, 17);
        final Axis ay = new Axis(0, 100, py, ph, true);
        // the frame first, so that the fills cover its grid
        frame(g, v.axis(), ay, v.label(r), "ended so far (%)");
        final List<Band> bands = bands(r);
        for (Band b : bands) {
            final Path2D fill = curve(edges, b.over(), v, ay);
            for (int i = edges.length - 1; i >= 0 && edges[i] >= v.lo(); i--) {
                fill.lineTo(v.at(edges[i]), ay.at(b.under()[i]));
            }
            fill.closePath();
            g.setColor(b.color());
            g.fill(fill);
        }
        // a white line between the fills
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(1.4f));
        for (Band b : bands) {
            g.draw(curve(edges, b.over(), v, ay));
        }
        g.setStroke(new BasicStroke(1f));

        // names inside the bands when all of them have room for one, else a legend
        g.setFont(font(Font.PLAIN, 11));
        boolean inside = true;
        final double[] middle = new double[bands.size()];
        for (int k = 0; k < bands.size(); k++) {
            final Band b = bands.get(k);
            final double from = v.lo() + (1 - (width(g, b.name()) + 10) / w) * (v.hi() - v.lo());
            final double under = Math.max(value(edges, b.under(), from), b.under()[edges.length - 1]);
            final double over = Math.min(value(edges, b.over(), from), b.over()[edges.length - 1]);
            middle[k] = (under + over) / 2;
            inside &= over - under >= THIN;
        }
        if (inside) {
            for (int k = 0; k < bands.size(); k++) {
                final String s = bands.get(k).name();
                g.setColor(INK);
                text(g, s, x + w - 6 - width(g, s), ay.at(middle[k]) + 4);
            }
        }
        final double left = 100 - (bands.isEmpty() ? 0 : bands.get(bands.size() - 1).over()[edges.length - 1]);
        if (left >= 0.05) {
            final double through = 100 * r.share(End.ESCAPE);
            final double scattered = 100 * r.share(End.SCATTER);
            final String s = Math.abs(left - through - scattered) > 0.1 ? "goes beyond " + Fate.percent(left / 100)
                : scattered > 0 ? "gets through " + Fate.percent(through / 100) + ", scatters out "
                + Fate.percent(scattered / 100) : "gets through " + Fate.percent(left / 100);
            final double q = Math.max(py + 14, ay.at(100 - left / 2) + 4);
            g.setColor(Color.WHITE);
            g.fill(new Rectangle2D.Double(x + w - 9 - width(g, s), q - 10, width(g, s) + 6, 13));
            g.setColor(SOFT);
            text(g, s, x + w - 6 - width(g, s), q);
        }
        if (!inside) {
            final List<Color> colors = new ArrayList<>();
            final List<String> names = new ArrayList<>();
            for (Band b : bands) {
                colors.add(b.color());
                names.add(b.name());
            }
            legend(g, x + 12, py + 16, colors, names);
        }
    }

    /** The ways the primary ends inside the design, one over the other: decays, collisions, stops, showers. */
    private static List<Band> bands(Result r) {
        final Tally t = r.tally;
        final double n = Math.max(1, t.primaries);
        final End[][] groups = {{End.DECAY, End.PROMPT}, {End.INTERACT}, {End.STOP, End.SLOW, End.ABSORBED}, {End.SHOWER}};
        final Color[] colors = {DECAYS, COLLISIONS, STOPS, SHOWERS};
        final List<Band> out = new ArrayList<>();
        double[] under = new double[r.edges.length];
        for (int k = 0; k < groups.length; k++) {
            End main = groups[k][0];
            long all = 0;
            for (End e : groups[k]) {
                main = t.ends[e.ordinal()] > t.ends[main.ordinal()] ? e : main;
                all += t.ends[e.ordinal()];
            }
            final double[] over = under.clone();
            double run = 0;
            for (int b = 0; b + 1 < over.length; b++) {
                for (End e : groups[k]) {
                    run += t.endDepth[e.ordinal()][b];
                }
                over[b + 1] = Math.min(100, under[b + 1] + 100 * run / n);
            }
            if (run / n < 0.0005) {
                continue;
            }
            // the few that end past the last volume count with the others
            out.add(new Band(colors[k], main.label + " " + Fate.percent(all / n), under, over));
            under = over;
        }
        return out;
    }

    private static Path2D curve(double[] edges, double[] values, View v, Axis ay) {
        final Path2D p = new Path2D.Double();
        p.moveTo(v.x(), ay.at(value(edges, values, v.lo())));
        for (int i = 0; i < edges.length; i++) {
            if (edges[i] > v.lo()) {
                p.lineTo(v.at(edges[i]), ay.at(values[i]));
            }
        }
        return p;
    }

    /** A curve known at the edges, read between them. */
    private static double value(double[] edges, double[] values, double at) {
        final int i = Arrays.binarySearch(edges, at);
        if (i >= 0) {
            return values[i];
        }
        final int hi = Math.max(1, Math.min(edges.length - 1, -i - 1));
        final double f = Math.max(0, Math.min(1, (at - edges[hi - 1]) / (edges[hi] - edges[hi - 1])));
        return values[hi - 1] + f * (values[hi] - values[hi - 1]);
    }

    /** A column of the energy panel: MeV per mechanism between two depths, and the volume it is in. */
    private static final class Column {
        final double[] mev = new double[4];
        double from;
        double to;
        String volume;

        double density() {
            return (mev[0] + mev[1] + mev[2] + mev[3]) / (to - from);
        }
    }

    private static void energy(Graphics2D g, Result r, View v, double y, double h) {
        final double x = v.x();
        final double w = v.w();
        final int[] order = {Fate.IONIZATION, Fate.HADRONIC, Fate.LOCAL, Fate.EM};
        final Color[] colors = {TRACKS, COLLISIONS, STOPS, SHOWERS};
        final double py = y + 34;
        final double ph = h - 62;
        strip(g, r, v, y + 11, 17);
        final List<Column> columns = columns(r, v);
        final double[] sum = new double[4];
        double all = 0;
        double most = 0;
        for (Column c : columns) {
            for (int m = 0; m < 4; m++) {
                sum[m] += c.mev[m];
                all += c.mev[m];
            }
            most = Math.max(most, c.density() * v.unit());
        }
        if (!(most > 0)) {
            caption(g, x, y, "Energy left along the line, per particle sent");
            frame(g, v.axis(), new Axis(0, 1, py, ph, true), v.label(r), "");
            g.setColor(FAINT);
            text(g, "nothing is left along the line", x + w / 2 - 70, py + ph / 2);
            return;
        }
        final List<Integer> shown = new ArrayList<>();
        final List<Color> legendColors = new ArrayList<>();
        final List<String> legendTexts = new ArrayList<>();
        for (int k = 0; k < 4; k++) {
            if (sum[order[k]] >= 0.001 * all) {
                shown.add(k);
                legendColors.add(colors[k]);
                legendTexts.add(Fate.MECHANISMS[order[k]] + " " + Fate.energy(sum[order[k]]));
            }
        }
        final boolean single = shown.size() == 1;
        caption(g, x, y, single ? "Energy left along the line, per particle sent: " + legendTexts.get(0)
            : "Energy left along the line, per particle sent");
        final double unit = most >= 2000 ? 1000 : most < 0.5 ? 1e-3 : 1;
        final Axis ay = new Axis(0, most / unit * headroom(single ? 0 : shown.size(), ph), py, ph, true);
        frame(g, v.axis(), ay, v.label(r), (unit > 1 ? "GeV" : unit < 1 ? "keV" : "MeV") + " per " + v.name());
        // columns wide enough to see are drawn as steps, narrow ones as a curve through their middles
        final boolean steps = w / columns.size() >= 4;
        final double[] base = new double[columns.size()];
        for (int k : shown) {
            final Path2D fill = new Path2D.Double();
            fill.moveTo(v.at(columns.get(0).from), ay.at(base[0] + part(columns.get(0), order[k], v, unit)));
            for (int i = 0; i < columns.size(); i++) {
                final Column c = columns.get(i);
                final double q = ay.at(base[i] + part(c, order[k], v, unit));
                if (steps) {
                    fill.lineTo(v.at(c.from), q);
                    fill.lineTo(v.at(c.to), q);
                } else {
                    fill.lineTo(v.at((c.from + c.to) / 2), q);
                }
            }
            final Column last = columns.get(columns.size() - 1);
            fill.lineTo(v.at(last.to), ay.at(base[columns.size() - 1] + part(last, order[k], v, unit)));
            fill.lineTo(v.at(last.to), ay.at(base[columns.size() - 1]));
            for (int i = columns.size() - 1; i >= 0; i--) {
                final Column c = columns.get(i);
                if (steps) {
                    fill.lineTo(v.at(c.to), ay.at(base[i]));
                    fill.lineTo(v.at(c.from), ay.at(base[i]));
                } else {
                    fill.lineTo(v.at((c.from + c.to) / 2), ay.at(base[i]));
                }
            }
            fill.lineTo(v.at(columns.get(0).from), ay.at(base[0]));
            fill.closePath();
            for (int i = 0; i < base.length; i++) {
                base[i] += part(columns.get(i), order[k], v, unit);
            }
            g.setColor(colors[k]);
            g.fill(fill);
        }
        if (single) {
            return;
        }
        double leftMost = 0;
        double rightMost = 0;
        for (int i = 0; i < base.length; i++) {
            final double at = ((columns.get(i).from + columns.get(i).to) / 2 - v.lo()) / (v.hi() - v.lo());
            leftMost = at < 0.42 ? Math.max(leftMost, base[i]) : leftMost;
            rightMost = at > 0.58 ? Math.max(rightMost, base[i]) : rightMost;
        }
        legend(g, leftMost <= rightMost ? x + 12 : x + w - 12 - legendWidth(g, legendTexts), py + 16, legendColors,
            legendTexts);
    }

    private static double part(Column c, int mechanism, View v, double unit) {
        return c.mev[mechanism] / (c.to - c.from) * v.unit() / unit;
    }

    /**
     * The profile's bins as columns: those thinner than a pixel and a half together, then neighbours in the same volume
     * in pairs for as long as chance moves them by more than 4 %.
     */
    private static List<Column> columns(Result r, View v) {
        final double n = Math.max(1, r.primaries());
        final double least = 1.5 / v.w() * (v.hi() - v.lo());
        List<Column> out = new ArrayList<>();
        Column c = null;
        for (int b = 0; b + 1 < r.edges.length; b++) {
            if (r.edges[b + 1] <= v.lo()) {
                continue;
            }
            if (c == null) {
                c = new Column();
                c.from = Math.max(v.lo(), r.edges[b]);
            }
            for (int m = 0; m < 4; m++) {
                c.mev[m] += r.tally.profile[m][b] / n;
            }
            c.to = r.edges[b + 1];
            if (c.to - c.from >= least || b + 2 == r.edges.length) {
                c.volume = volume(r, c);
                out.add(c);
                c = null;
            }
        }
        while (out.size() > 40 && noise(out) > 0.04) {
            final List<Column> pairs = new ArrayList<>();
            for (int i = 0; i < out.size(); i++) {
                final Column a = out.get(i);
                if (i + 1 < out.size() && Objects.equals(a.volume, out.get(i + 1).volume)) {
                    final Column b = out.get(++i);
                    for (int m = 0; m < 4; m++) {
                        a.mev[m] += b.mev[m];
                    }
                    a.to = b.to;
                }
                pairs.add(a);
            }
            if (pairs.size() == out.size()) {
                break;
            }
            out = pairs;
        }
        return out;
    }

    /** The volume a column lies in; one name for all those that span several. */
    private static String volume(Result r, Column c) {
        for (Piece p : r.path) {
            if (c.from >= p.from() - 1e-9 && c.to <= p.to() + 1e-9) {
                return p.volume() == null ? "" : p.volume();
            }
        }
        return "several";
    }

    /**
     * How much chance moves a column, as a share of it: the median of second differences within a volume, among the
     * columns that hold more than a twentieth of the highest.
     */
    private static double noise(List<Column> columns) {
        double most = 0;
        for (Column c : columns) {
            most = Math.max(most, c.density());
        }
        final List<Double> d = new ArrayList<>();
        for (int i = 1; i + 1 < columns.size(); i++) {
            final Column a = columns.get(i - 1);
            final Column b = columns.get(i);
            final Column c = columns.get(i + 1);
            final double mean = (a.density() + b.density() + c.density()) / 3;
            if (mean > 0.05 * most && Objects.equals(a.volume, b.volume) && Objects.equals(b.volume, c.volume)) {
                d.add(Math.abs(a.density() - 2 * b.density() + c.density()) / mean);
            }
        }
        if (d.size() < 10) {
            return 0;
        }
        d.sort(null);
        // the median of |a − 2b + c| is 1.65 σ for independent columns
        return d.get(d.size() / 2) / 1.65;
    }

    /** The energy held before each depth, with the depths that hold half, 90 % and 99 % of it. */
    private static void held(Graphics2D g, Result r, View v, double y, double h) {
        final double all = Math.max(1e-300, r.tally.brought);
        final double[] edges = r.edges;
        final double[] sum = new double[edges.length];
        for (int b = 0; b + 1 < edges.length; b++) {
            sum[b + 1] = sum[b];
            for (int m = 0; m < 4; m++) {
                sum[b + 1] += 100 * r.tally.profile[m][b] / all;
            }
        }
        caption(g, v.x(), y, "Energy held before each depth: " + Fate.percent(sum[sum.length - 1] / 100) + " in all");
        final double py = y + 14;
        final double ph = h - 42;
        final Axis ay = new Axis(0, 110, py, ph, true);
        frame(g, v.axis(), ay, v.label(r), "of what each brings (%)");
        final Path2D fill = curve(edges, sum, v, ay);
        fill.lineTo(v.x() + v.w(), ay.at(0));
        fill.lineTo(v.x(), ay.at(0));
        fill.closePath();
        g.setColor(new Color(0xe9, 0xed, 0xf1));
        g.fill(fill);
        g.setColor(SLATE);
        g.setStroke(new BasicStroke(2f));
        g.draw(curve(edges, sum, v, ay));
        g.setStroke(new BasicStroke(1f));
        g.setFont(font(Font.PLAIN, 11));
        for (double level : new double[] {50, 90, 99}) {
            int b = 0;
            while (b < sum.length && sum[b] < level) {
                b++;
            }
            if (b == 0 || b == sum.length) {
                continue;
            }
            final double mm = edges[b - 1] + (level - sum[b - 1]) / (sum[b] - sum[b - 1]) * (edges[b] - edges[b - 1]);
            final double px = v.at(mm);
            final double q = ay.at(level);
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(px - 6, q - 6, 12, 12));
            g.setColor(SLATE);
            g.fill(new Ellipse2D.Double(px - 4, q - 4, 8, 8));
            final String s = String.format(Locale.ROOT, "%.0f %% within %s", level, Fate.length(mm - v.zero()));
            g.setColor(INK);
            // under the curve on its right, over it on its left
            final boolean right = px + 12 + width(g, s) < v.x() + v.w();
            text(g, s, right ? px + 10 : px - 10 - width(g, s), right ? q + 15 : q - 5);
        }
    }

    /** The volumes the line crosses, darker as they are denser; named where there is room, a run of layers as one. */
    private static void strip(Graphics2D g, Result r, View v, double y, double h) {
        g.setFont(font(Font.PLAIN, 10));
        final List<double[]> spans = new ArrayList<>();
        for (Piece p : r.path) {
            final double x0 = v.at(Math.max(p.from(), v.lo()));
            final double x1 = v.at(Math.min(p.to(), v.hi()));
            spans.add(new double[] {x0, x1});
            if (x1 > x0) {
                g.setColor(shade(p));
                g.fill(new Rectangle2D.Double(x0, y, x1 - x0, h));
            }
        }
        g.setColor(Color.WHITE);
        for (int i = 0; i + 1 < spans.size(); i++) {
            if (spans.get(i)[1] - spans.get(i)[0] > 5 && spans.get(i + 1)[1] - spans.get(i + 1)[0] > 5) {
                g.fill(new Rectangle2D.Double(spans.get(i)[1] - 0.7, y, 1.4, h));
            }
        }
        for (int i = 0; i < r.path.size();) {
            int j = i;
            while (j < r.path.size() && spans.get(j)[1] - spans.get(j)[0] < 14) {
                j++;
            }
            if (j - i >= 6) {
                final int m = Fate.period(r.path, i, j);
                final Set<String> names = new LinkedHashSet<>();
                for (Piece p : r.path.subList(i, Math.min(j, i + m))) {
                    names.add(named(p));
                }
                final int times = Math.round((j - i) / (float) m);
                final String s = times > 1 ? times + " × (" + String.join(" + ", names) + ")" : String.join(" + ", names);
                final double mid = (spans.get(i)[0] + spans.get(j - 1)[1]) / 2;
                final double wide = width(g, s);
                if (wide + 12 < spans.get(j - 1)[1] - spans.get(i)[0]) {
                    g.setColor(new Color(255, 255, 255, 225));
                    g.fill(new Rectangle2D.Double(mid - wide / 2 - 5, y + 1.5, wide + 10, h - 3));
                    g.setColor(INK);
                    text(g, s, mid - wide / 2, y + h / 2 + 3.5);
                }
                i = j;
                continue;
            }
            for (final int end = Math.max(j, i + 1); i < end; i++) {
                final double room = spans.get(i)[1] - spans.get(i)[0] - 6;
                final String full = named(r.path.get(i));
                final String s = width(g, full) <= room ? full : full.replaceFirst("^G4_", "");
                if (width(g, s) <= room) {
                    g.setColor(INK);
                    text(g, s, (spans.get(i)[0] + spans.get(i)[1] - width(g, s)) / 2, y + h / 2 + 3.5);
                }
            }
        }
        g.setColor(EDGE);
        g.draw(new Rectangle2D.Double(v.x(), y, v.w(), h));
    }

    private static String named(Piece p) {
        return p.volume() == null ? "vacuum" : p.volume();
    }

    /** A gray by density: white for vacuum, pale for gases, to a mid gray for lead and denser. */
    private static Color shade(Piece p) {
        final double d = p.material() == null ? 0 : p.material().densityGcm3();
        if (d < 1e-10) {
            return Color.WHITE;
        }
        final double u = Math.max(0, Math.min(1, (Math.log10(d) + 1) / 2.3));
        final int k = (int) Math.round(d < 0.05 ? 0xf4 : 0xea - u * (0xea - 0xa2));
        return new Color(k, k, k);
    }

    // ------------------------------------------------------------------
    // The cascade
    // ------------------------------------------------------------------

    /** A particle of the cascade, or a way one ended: how many over the run, and what follows. */
    private static final class Branch {
        final String text;
        final double n;
        /** The color of an end; null for a particle. */
        final Color color;
        final List<Branch> kids = new ArrayList<>();
        boolean shown;
        int depth;

        Branch(String text, double n, Color color) {
            this.text = text;
            this.n = n;
            this.color = color;
        }

        /** How many branches carry at least so many particles. */
        int count(double least) {
            int c = 0;
            for (Branch b : kids) {
                c += b.n >= least ? 1 + b.count(least) : 0;
            }
            return c;
        }
    }

    private static Branch cascade(Result r) {
        final Map<String, List<String>> kids = new HashMap<>();
        for (String k : r.tally.tree.keySet()) {
            final int i = k.lastIndexOf(Fate.SEP);
            if (i > 0) {
                kids.computeIfAbsent(k.substring(0, i), x -> new ArrayList<>()).add(k);
            }
        }
        return particle(r, kids, r.request.particle.display(), true);
    }

    private static Branch particle(Result r, Map<String, List<String>> kids, String key, boolean primary) {
        final String name = key.substring(key.lastIndexOf(Fate.SEP) + 1);
        final Branch b = new Branch(name, r.tally.tree.get(key).n, null);
        if (name.startsWith("ν")) {
            // it gets out, always
            return b;
        }
        for (String end : kids.getOrDefault(key, List.of())) {
            final String label = end.substring(end.lastIndexOf(Fate.SEP) + 1);
            if (label.equals(End.STOP.label) && kids.containsKey(end)) {
                for (String rest : kids.get(end)) {
                    final String how = rest.substring(rest.lastIndexOf(Fate.SEP) + 1);
                    b.kids.add(end(r, kids, rest, how.equals(Rest.STAY.label) ? label : label + " and " + how, STOPS));
                }
            } else {
                b.kids.add(end(r, kids, end, primary && label.equals(End.ESCAPE.label) ? "gets through" : label,
                    color(label)));
            }
        }
        b.kids.sort(Comparator.comparingDouble((Branch k) -> -k.n));
        return b;
    }

    private static Branch end(Result r, Map<String, List<String>> kids, String key, String text, Color color) {
        final Stat s = r.tally.tree.get(key);
        final Branch b = new Branch(text, s.n, color);
        for (String k : kids.getOrDefault(key, List.of())) {
            b.kids.add(particle(r, kids, k, false));
        }
        b.kids.sort(Comparator.comparingDouble((Branch k) -> -k.n));
        return b;
    }

    private static Color color(String label) {
        for (End e : End.values()) {
            if (e.label.equals(label)) {
                return switch (e) {
                    case DECAY, PROMPT -> DECAYS;
                    case INTERACT -> COLLISIONS;
                    case STOP, SLOW, ABSORBED -> STOPS;
                    case SHOWER -> SHOWERS;
                    default -> MIST;
                };
            }
        }
        return MIST;
    }

    /** The largest branches as an outline, each end with a bar as long as it is frequent. */
    private static void tree(Graphics2D g, Result r, Branch root, double x, double y, double w, double h) {
        caption(g, x, y, "The cascade: its largest branches, per 100 particles sent");
        final PriorityQueue<Branch> next = new PriorityQueue<>(Comparator.comparingDouble((Branch b) -> -b.n));
        next.add(root);
        final double n = Math.max(1, r.primaries());
        int shown = 0;
        double most = 0;
        while (!next.isEmpty() && shown < ROWS) {
            final Branch b = next.poll();
            if (b.n < 0.0005 * n) {
                break;
            }
            b.shown = true;
            shown++;
            most = b.color == null ? most : Math.max(most, b.n);
            for (Branch k : b.kids) {
                k.depth = b.depth + 1;
                next.add(k);
            }
        }
        final List<Branch> rows = new ArrayList<>();
        final List<Integer> parents = new ArrayList<>();
        flatten(root, -1, rows, parents);
        final double rowH = Math.min(20, (h - 6) / rows.size());
        final double numbers = x + 0.70 * w;
        final double bars = numbers + 10;
        final double[] ys = new double[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            final Branch b = rows.get(i);
            ys[i] = y + 22 + i * rowH;
            final double tx = x + 4 + 14 * b.depth;
            if (parents.get(i) >= 0) {
                g.setColor(new Color(0xcf, 0xcf, 0xcf));
                final double lx = tx - 9;
                g.draw(new Line2D.Double(lx, ys[parents.get(i)] + 5, lx, ys[i] - 4));
                g.draw(new Line2D.Double(lx, ys[i] - 4, tx - 3, ys[i] - 4));
            }
            g.setFont(font(b.color == null ? Font.BOLD : Font.PLAIN, 11.5f));
            g.setColor(INK);
            text(g, b.text, tx, ys[i]);
            g.setFont(font(Font.PLAIN, 11));
            final String s = number(100 * b.n / n);
            g.setColor(SOFT);
            text(g, s, numbers - width(g, s), ys[i]);
            if (b.color != null) {
                g.setColor(b.color);
                g.fill(new Rectangle2D.Double(bars, ys[i] - 9, Math.max(1.5, (x + w - bars) * b.n / most), 9));
            }
        }
    }

    private static void flatten(Branch b, int parent, List<Branch> rows, List<Integer> parents) {
        rows.add(b);
        parents.add(parent);
        final int me = rows.size() - 1;
        for (Branch k : b.kids) {
            if (k.shown) {
                flatten(k, me, rows, parents);
            }
        }
    }

    // ------------------------------------------------------------------
    // The books
    // ------------------------------------------------------------------

    private record Row(String name, double share, boolean group) {
    }

    private static void budget(Graphics2D g, Result r, double x, double y, double w, double h) {
        final Tally t = r.tally;
        final double all = Math.max(1e-300, t.brought);
        caption(g, x, y, "Where the energy goes: " + Fate.energy(r.brought()) + " brought by each");
        final List<Row> rows = new ArrayList<>();
        final List<Map.Entry<String, Double>> kept = new ArrayList<>();
        r.deposits().forEach((k, e) -> kept.add(Map.entry(k, e * t.primaries / all)));
        group(rows, "absorbed", "in", kept);
        final List<Map.Entry<String, Double>> out = new ArrayList<>();
        for (Map.Entry<String, Double> e : Fate.leaves(r)) {
            out.add(Map.entry(e.getKey(), e.getValue() / all));
        }
        group(rows, "carried out", "by", out);
        if (t.neutrinos / all >= 0.0005) {
            rows.add(new Row("carried by neutrinos", t.neutrinos / all, true));
        }
        if (t.freed / all >= 0.0005) {
            rows.add(new Row("spent freeing nucleons", t.freed / all, true));
        }
        double most = 1e-9;
        for (Row q : rows) {
            most = Math.max(most, q.share());
        }
        final double rowH = Math.min(25, (h - 6) / Math.max(1, rows.size()));
        final double x0 = x + 0.43 * w;
        final double longest = x + w - 54 - x0;
        for (int i = 0; i < rows.size(); i++) {
            final Row q = rows.get(i);
            final double at = y + 24 + i * rowH;
            g.setFont(font(q.group() ? Font.BOLD : Font.PLAIN, 11.5f));
            g.setColor(INK);
            text(g, fitted(g, q.name(), x0 - x - (q.group() ? 8 : 20)), x + (q.group() ? 0 : 12), at);
            g.setColor(q.group() ? SLATE : MIST);
            final double bar = Math.max(1.5, longest * q.share() / most);
            final double thick = q.group() ? 11 : 8;
            g.fill(new Rectangle2D.Double(x0, at - 4 - thick / 2, bar, thick));
            g.setFont(font(Font.PLAIN, 11));
            g.setColor(q.group() ? INK : SOFT);
            text(g, Fate.percent(q.share()), x0 + bar + 6, at);
        }
        g.setColor(EDGE);
        g.draw(new Line2D.Double(x0, y + 12, x0, y + 24 + (rows.size() - 1) * rowH + 6));
    }

    /** A group's total and its four largest parts, or one row when a single part is all there is to see. */
    private static void group(List<Row> rows, String name, String join, List<Map.Entry<String, Double>> parts) {
        double sum = 0;
        int large = 0;
        for (Map.Entry<String, Double> e : parts) {
            sum += e.getValue();
            large += e.getValue() >= 0.0005 ? 1 : 0;
        }
        if (sum < 0.0005) {
            return;
        }
        if (large <= 1) {
            rows.add(new Row(name + " " + join + " " + parts.get(0).getKey(), sum, true));
            return;
        }
        rows.add(new Row(name, sum, true));
        double shown = 0;
        int k = 0;
        for (; k < large && k < 4; k++) {
            rows.add(new Row(parts.get(k).getKey(), parts.get(k).getValue(), false));
            shown += parts.get(k).getValue();
        }
        if (sum - shown >= 0.0005) {
            rows.add(new Row(parts.size() - k + " more", sum - shown, false));
        }
    }

    // ------------------------------------------------------------------
    // Frames, legends, text
    // ------------------------------------------------------------------

    /** How far above the highest bin an axis reaches so that a legend of so many rows sits above the data. */
    private static double headroom(int rows, double ph) {
        return 1 / Math.max(0.5, 1 - (18.0 * rows + 10) / ph);
    }

    private static void caption(Graphics2D g, double x, double y, String text) {
        g.setFont(font(Font.BOLD, 13));
        g.setColor(INK);
        text(g, text, x, y);
    }

    private static void frame(Graphics2D g, Axis ax, Axis ay, String xLabel, String yLabel) {
        final double x0 = ax.p0();
        final double y0 = ay.p0();
        g.setFont(font(Font.PLAIN, 11));
        final List<Double> xt = ax.ticks();
        for (double v : xt) {
            final double px = ax.at(v);
            g.setColor(GRID);
            g.draw(new Line2D.Double(px, y0, px, y0 + ay.len()));
            g.setColor(SOFT);
            final String s = tick(v, xt);
            text(g, s, px - width(g, s) / 2, y0 + ay.len() + 15);
        }
        final List<Double> yt = ay.ticks();
        for (double v : yt) {
            final double py = ay.at(v);
            g.setColor(GRID);
            g.draw(new Line2D.Double(x0, py, x0 + ax.len(), py));
            if (!yLabel.isEmpty()) {
                g.setColor(SOFT);
                final String s = tick(v, yt);
                text(g, s, x0 - 6 - width(g, s), py + 4);
            }
        }
        g.setColor(EDGE);
        g.draw(new Rectangle2D.Double(x0, y0, ax.len(), ay.len()));
        g.setColor(SOFT);
        text(g, xLabel, x0 + ax.len() / 2 - width(g, xLabel) / 2, y0 + ay.len() + 31);
        final Graphics2D r = (Graphics2D) g.create();
        r.translate(x0 - 44, y0 + ay.len() / 2 + width(g, yLabel) / 2);
        r.rotate(-Math.PI / 2);
        text(r, yLabel, 0, 0);
        r.dispose();
    }

    private static double legendWidth(Graphics2D g, List<String> texts) {
        g.setFont(font(Font.PLAIN, 11));
        double wide = 0;
        for (String s : texts) {
            wide = Math.max(wide, width(g, s));
        }
        return wide + 22;
    }

    private static void legend(Graphics2D g, double x, double y, List<Color> colors, List<String> texts) {
        final double wide = legendWidth(g, texts);
        g.setColor(new Color(255, 255, 255, 220));
        g.fill(new Rectangle2D.Double(x - 4, y - 13, wide + 8, 18 * texts.size() + 1));
        for (int i = 0; i < texts.size(); i++) {
            g.setColor(colors.get(i));
            g.fill(new Rectangle2D.Double(x, y + 18 * i - 8, 14, 8));
            g.setColor(INK);
            text(g, texts.get(i), x + 20, y + 18 * i);
        }
    }

    /** A tick's label, with as many decimals as the step needs. */
    private static String tick(double v, List<Double> ticks) {
        if (v == 0) {
            return "0";
        }
        final double step = ticks.size() > 1 ? Math.abs(ticks.get(1) - ticks.get(0)) : Math.abs(v);
        int decimals = Math.max(0, (int) Math.ceil(-Math.log10(step) - 1e-9));
        if (Math.abs(step * Math.pow(10, decimals) - Math.rint(step * Math.pow(10, decimals))) > 1e-6) {
            decimals++;
        }
        return String.format(Locale.ROOT, "%." + Math.min(decimals, 6) + "f", v);
    }

    private static String number(double v) {
        return v >= 100 ? String.format(Locale.ROOT, "%.0f", v) : v >= 10 ? String.format(Locale.ROOT, "%.1f", v)
            : v >= 0.1 ? String.format(Locale.ROOT, "%.2f", v) : String.format(Locale.ROOT, "%.3f", v);
    }

    /** A name cut to a width: without its G4_, then with an ellipsis. */
    private static String fitted(Graphics2D g, String s, double room) {
        if (width(g, s) <= room) {
            return s;
        }
        String t = s.replace("G4_", "");
        if (width(g, t) <= room) {
            return t;
        }
        while (t.length() > 1 && width(g, t + "…") > room) {
            t = t.substring(0, t.length() - 1);
        }
        return t + "…";
    }

    /** Draws a text, the μ and τ of ν_μ and ν_τ below the line; returns where it ends. */
    private static double text(Graphics2D g, String s, double x, double y) {
        double at = x;
        int from = 0;
        for (int i = 0; i + 1 < s.length(); i++) {
            if (s.charAt(i) == '_' && (s.charAt(i + 1) == 'μ' || s.charAt(i + 1) == 'τ')) {
                g.drawString(s.substring(from, i), (float) at, (float) y);
                at += g.getFontMetrics().stringWidth(s.substring(from, i));
                final Font whole = g.getFont();
                g.setFont(whole.deriveFont(0.72f * whole.getSize2D()));
                final String low = s.substring(i + 1, i + 2);
                g.drawString(low, (float) at, (float) (y + 0.2 * whole.getSize2D()));
                at += g.getFontMetrics().stringWidth(low);
                g.setFont(whole);
                from = i + 2;
            }
        }
        g.drawString(s.substring(from), (float) at, (float) y);
        return at + g.getFontMetrics().stringWidth(s.substring(from));
    }

    private static double width(Graphics2D g, String s) {
        double w = 0;
        int from = 0;
        final FontMetrics fm = g.getFontMetrics();
        for (int i = 0; i + 1 < s.length(); i++) {
            if (s.charAt(i) == '_' && (s.charAt(i + 1) == 'μ' || s.charAt(i + 1) == 'τ')) {
                w += fm.stringWidth(s.substring(from, i)) + 0.72 * fm.stringWidth(s.substring(i + 1, i + 2));
                from = i + 2;
            }
        }
        return w + fm.stringWidth(s.substring(from));
    }

    private static Graphics2D paper(BufferedImage img) {
        final Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.scale(SCALE, SCALE);
        return g;
    }

    /** The platform's sans serif: it finds a face for every sign (τ, ⁰, ν̄) where a single font file may not. */
    private static Font font(int style, float size) {
        return new Font(Font.SANS_SERIF, style, 12).deriveFont(style, size);
    }
}
