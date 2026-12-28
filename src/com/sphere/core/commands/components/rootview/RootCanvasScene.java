package com.sphere.core.commands.components.rootview;

import com.sphere.core.commands.components.rootview.RootScene.Axis;
import com.sphere.core.commands.components.rootview.RootScene.Entry;
import com.sphere.core.commands.components.rootview.RootScene.Graph;
import com.sphere.core.commands.components.rootview.RootScene.Graph2D;
import com.sphere.core.commands.components.rootview.RootScene.Hist;
import com.sphere.core.commands.components.rootview.RootScene.Item;
import com.sphere.core.commands.components.rootview.RootScene.Pad;
import com.sphere.core.commands.components.rootview.RootScene.Pave;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntFunction;

/**
 * A saved canvas as Sphere shows it: rebuilt from what RootCanvasContents read
 * out of it, and made readable rather than copied.
 *
 * <ul>
 * <li>Every curve is inside the frame. A canvas keeps the range of the first
 *     object drawn, and what is drawn over it with SAME is cut where it goes
 *     past; here the frame is fitted to all of them, unless the author fixed it
 *     (SetMaximum, SetMinimum), which is kept.</li>
 * <li>The legend never hides a curve. The author's legend is read from the
 *     file and its box kept, and the frame gets just the headroom that keeps
 *     every curve under it; a canvas saved without one gets a legend of its
 *     curves, in the place and number of columns that need the least headroom.
 *     A saved box that would squash the curves is moved to that place instead.</li>
 * <li>Colors made at run time are resolved from any canvas of the file.</li>
 * <li>Curves drawn together are compared: their statistics side by side and a
 *     Kolmogorov-Smirnov test of each pair of shapes.</li>
 * </ul>
 *
 * Never throws. When nothing can be rebuilt the result has no scene, and the
 * caller shows the canvas the way it did before.
 */
public final class RootCanvasScene {

    private static final double GAP = 0.02;          // between the legend and the highest curve under it, frame fraction
    private static final double SQUASH = 2.2;        // a legend may not take more headroom than this many frames

    private RootCanvasScene() {
    }

    /** How the canvas is to be framed. */
    public static final class Options {
        public boolean logX;
        public boolean logY;
        public boolean grid;
    }

    /** The rebuilt canvas and what was done to it. */
    public static final class Rebuilt {
        /** Null when nothing could be rebuilt. */
        public RootScene scene;
        /** What was done to make it readable, one short sentence each. */
        public final List<String> notes = new ArrayList<>();
        /** The curves compared, for the inspector. */
        public String report = "";
        /** The curves of the first pad as columns, when they share their bins; "" otherwise. */
        public String csv = "";
        /** The first object drawn, and the frame given to it: for a macro that shows the same in ROOT. */
        public String firstName = "";
        public String firstClass = "";
        public double frameMin = Double.NaN;
        public double frameMax = Double.NaN;
        /** The curves of the first pad in order: name, class, label, color as #rrggbb. */
        public final List<String[]> curves = new ArrayList<>();
    }

    /**
     * Colors resolved as reading the canvas does -- those saved with it first,
     * then ROOT's own -- and, for one made at run time that this canvas does not
     * carry, from the canvas of the file that does.
     */
    public static final class Colors implements IntFunction<Color> {
        private final RootFile file;
        private final Map<Integer, Color> own;
        private Map<Integer, Color> others;
        /** Indices found only in another canvas of the file. */
        public final Set<Integer> borrowed = new TreeSet<>();
        /** Indices found nowhere. */
        public final Set<Integer> missing = new TreeSet<>();

        public Colors(RootFile file, RootCanvasContents.Contents contents) {
            this.file = file;
            this.own = contents == null ? Map.of() : contents.colors;
        }

        @Override
        public Color apply(int index) {
            if (index < 0) return null;
            final Color saved = own.get(index);
            if (saved != null) return saved;
            if (RootColors.defined(index)) return RootColors.color(index);
            if (others == null) others = file == null ? Map.of() : RootCanvasContents.fileColors(file);
            final Color found = others.get(index);
            if (found != null) borrowed.add(index);
            else missing.add(index);
            return found;
        }
    }

    /** One object of the canvas, decoded, as an item and as numbers. */
    private static final class Curve {
        RootCanvasContents.Primitive primitive;
        Item item;
        RootHistogram histogram;
        boolean styled;
        String label;
    }

    // ---- building -------------------------------------------------------------

    public static Rebuilt build(String name, String title, RootCanvasContents.Contents contents,
                                IntFunction<Color> colors, Options options) {
        final Rebuilt out = new Rebuilt();
        if (contents == null || contents.primitives.isEmpty()) return out;
        try {
            final Options o = options == null ? new Options() : options;
            final IntFunction<Color> resolve = colors == null ? i -> RootColors.defined(i) ? RootColors.color(i) : null : colors;
            final TreeMap<Integer, List<Curve>> byPad = new TreeMap<>();
            for (RootCanvasContents.Primitive p : contents.primitives) {
                final Curve c = curve(p, resolve);
                if (c != null) byPad.computeIfAbsent(p.pad, k -> new ArrayList<>()).add(c);
            }
            if (byPad.isEmpty()) return out;

            final String canvasTitle = title == null || title.isBlank() ? name : title;
            final List<Pad> pads = new ArrayList<>();
            final StringBuilder report = new StringBuilder();
            boolean first = true;
            for (Map.Entry<Integer, List<Curve>> e : byPad.entrySet()) {
                final List<Curve> curves = e.getValue();
                final RootCanvasContents.Legend saved = legendOf(contents, e.getKey());
                final List<String> notes = new ArrayList<>();
                final Pad pad = pad(name, canvasTitle, byPad.size() == 1, curves, saved, resolve, o, notes, out, first);
                pads.add(pad);
                if (byPad.size() > 1) {
                    for (String n : notes) out.notes.add("pad " + e.getKey() + ": " + n);
                } else {
                    out.notes.addAll(notes);
                }
                compare(report, byPad.size() > 1 ? "pad " + e.getKey() : null, curves);
                if (first) {
                    out.csv = csv(curves);
                    for (Curve c : curves) {
                        out.curves.add(new String[] {c.primitive.name, c.primitive.className, c.label, hex(c.item.line)});
                    }
                }
                first = false;
            }
            if (resolve instanceof Colors k) {
                if (!k.borrowed.isEmpty()) {
                    out.notes.add("colors " + list(k.borrowed) + " taken from another canvas of the file, which carries them");
                }
                if (!k.missing.isEmpty()) {
                    out.notes.add("colors " + list(k.missing) + " are defined nowhere in the file: distinct ones used");
                }
            }

            final RootScene s = new RootScene();
            s.name = name;
            s.title = canvasTitle;
            if (pads.size() == 1) {
                s.width = 800;
                s.height = 560;
                s.pad = pads.get(0);
            } else {
                s.width = 900;
                s.height = 680;
                final Pad canvas = new Pad();
                canvas.name = name;
                canvas.title = canvasTitle;
                final int n = pads.size();
                final int cols = (int) Math.ceil(Math.sqrt(n));
                final int rows = (int) Math.ceil(n / (double) cols);
                for (int k = 0; k < n; k++) {
                    final Pad p = pads.get(k);
                    p.pw = 1.0 / cols;
                    p.ph = 1.0 / rows;
                    p.px = (k % cols) * p.pw;
                    p.py = 1 - (k / cols + 1) * p.ph;
                    canvas.pads.add(p);
                }
                s.pad = canvas;
            }
            out.scene = s;
            out.report = header(name, contents, byPad) + report + notesText(out.notes);
        } catch (RuntimeException | StackOverflowError unexpected) {
            out.scene = null;                // the caller shows the canvas as before
        }
        return out;
    }

    /** One pad: its curves over one another, its legend, a frame that shows them all. */
    private static Pad pad(String name, String canvasTitle, boolean only, List<Curve> curves,
                           RootCanvasContents.Legend saved, IntFunction<Color> colors, Options o,
                           List<String> notes, Rebuilt out, boolean firstPad) {
        overlay(curves);
        if (o.logY) {
            // The frame's floor follows its first curve: the one reaching lowest goes first.
            Curve lowest = null;
            double least = Double.POSITIVE_INFINITY;
            for (Curve c : curves) {
                final double m = smallestPositive(c.item);
                if (m < least) {
                    least = m;
                    lowest = c;
                }
            }
            if (lowest != null && lowest != curves.get(0)) {
                curves.remove(lowest);
                curves.add(0, lowest);
            }
        }
        final Item main = curves.get(0).item;
        final Pad pad = new Pad();
        pad.name = name;
        pad.title = canvasTitle;
        pad.lm = 0.12;
        pad.rm = main instanceof Hist h && h.dim == 2 ? 0.14 : 0.05;
        pad.logx = o.logX;
        pad.logy = o.logY;
        pad.gridx = o.grid;
        pad.gridy = o.grid;
        if (only && (main.title == null || main.title.isBlank())) {
            main.title = canvasTitle;        // a canvas whose objects have no title shows its own
        }
        for (Curve c : curves) pad.items.add(c.item);

        final Pave legend = legend(curves, saved, colors);
        if (legend != null) {
            notes.add(saved != null && !saved.lines.isEmpty()
                ? "legend from the file (" + legend.lines.size() + (legend.lines.size() == 1 ? " entry)" : " entries)")
                : "legend made from the curves (none was saved)");
        }
        final boolean oneDimension = main instanceof Graph || main instanceof Hist h1 && h1.dim == 1;
        if (oneDimension) {
            frame(pad, curves, legend, saved != null && saved.hasBox(), o, notes, out, firstPad);
        } else if (legend != null && !(saved != null && saved.hasBox())) {
            legend.x1 = 0.62;
            legend.x2 = 0.84;
            legend.y2 = 0.88;
            legend.y1 = 0.88 - Math.min(0.5, 0.055 * legend.lines.size() + 0.02);
        }
        if (legend != null) pad.items.add(legend);
        return pad;
    }

    private static RootCanvasContents.Legend legendOf(RootCanvasContents.Contents contents, int pad) {
        for (RootCanvasContents.Legend l : contents.legends) {
            if (l.pad == pad && !l.lines.isEmpty()) return l;
        }
        return null;
    }

    // ---- one object -----------------------------------------------------------

    private static Curve curve(RootCanvasContents.Primitive p, IntFunction<Color> colors) {
        try {
            final RootNode probe = new RootNode("", "", p.className, null);
            final Curve c = new Curve();
            c.primitive = p;
            RootAttributes a = null;
            if (probe.isHistogram()) {
                final RootHistogram r = RootHistogram.decode(p.bytes, p.className);
                if (!r.consistent) return null;
                c.histogram = r;
                c.item = hist(r);
                a = r.attributes;
            } else if (probe.isGraph2D()) {
                final RootGraph2D r = RootGraph2D.decode(p.bytes, p.className);
                if (!r.consistent || r.size() == 0) return null;
                c.item = graph2d(r);
                a = r.attributes;
            } else if (probe.isGraph()) {
                final RootGraph r = RootGraph.decode(p.bytes, p.className);
                if (!r.consistent || r.size() == 0) return null;
                c.item = graph(r);
                a = r.attributes;
            }
            if (c.item == null) return null;
            c.styled = saved(c.item, a, p.option, colors);
            c.label = p.title != null && !p.title.isBlank() ? p.title : p.name;
            return c;
        } catch (RuntimeException unreadable) {
            return null;                     // dropped: the rest of the canvas is still drawn
        }
    }

    /**
     * The colors and styles the object was saved with: a color that cannot be
     * resolved leaves the painter's own, and fill color 0 arrives as white,
     * which the painter does not fill with. True when the line color resolved.
     */
    private static boolean saved(Item item, RootAttributes a, String option, IntFunction<Color> colors) {
        if (option != null && !option.isBlank()) item.option = option;
        // no option shows the errors of a histogram that keeps its own
        else if (item instanceof Hist h && h.sumw2) item.option = "";
        if (a == null) return false;
        boolean resolved = false;
        final Color line = a.hasLine() ? colors.apply(a.lineColor) : null;
        if (line != null) {
            item.line = line;
            if (a.lineWidth >= 0) item.lineWidth = a.lineWidth;
            if (a.lineStyle > 0) item.lineStyle = a.lineStyle;
            resolved = true;
        }
        if (a.hasFill()) {
            item.fill = colors.apply(a.fillColor);
            item.fillStyle = a.fillStyle;
        }
        final Color marker = a.hasMarker() ? colors.apply(a.markerColor) : null;
        if (marker != null) {
            item.marker = marker;
            if (a.markerStyle > 0) item.markerStyle = a.markerStyle;
            if (Double.isFinite(a.markerSize) && a.markerSize > 0) item.markerSize = a.markerSize;
        }
        return resolved;
    }

    /** ROOT's own colors in the order curves are usually told apart: kBlue, kRed, kGreen+2, kMagenta, kOrange+7, kCyan+2, kBlack. */
    private static final int[] DISTINCT = {600, 632, 418, 616, 807, 434, 1};

    /**
     * Several curves in one pad: a statistics box would speak for one of them
     * only, so none is drawn, and curves whose colors could not be resolved
     * get distinct ones, unfilled, rather than all the same.
     */
    private static void overlay(List<Curve> curves) {
        if (curves.size() < 2) return;
        int k = 0;
        for (Curve c : curves) {
            if (c.item instanceof Hist h) h.stats = false;
            if (!c.styled) {
                final Color color = RootColors.color(DISTINCT[k++ % DISTINCT.length]);
                c.item.line = color;
                c.item.marker = color;
                c.item.fill = null;
            }
        }
    }

    // ---- the legend -------------------------------------------------------------

    /** The author's legend when there is one; one of the curves when several share the pad; null otherwise. */
    private static Pave legend(List<Curve> curves, RootCanvasContents.Legend saved, IntFunction<Color> colors) {
        final Pave p = new Pave();
        p.kind = "legend";
        p.className = "TLegend";
        p.name = "TPave";
        p.border = 1;
        p.fill = Color.WHITE;
        p.fillStyle = 1001;
        if (saved != null && !saved.lines.isEmpty()) {
            p.nColumns = saved.columns;
            p.textSize = saved.textSize;
            for (RootCanvasContents.LegendLine line : saved.lines) {
                if (line.option.toLowerCase(Locale.ROOT).contains("h")) {
                    p.header = line.label;           // TLegend::SetHeader
                    continue;
                }
                final Curve target = byRef(curves, line.ref);
                final Entry e = target != null ? entry(target.item, line.option) : entry(line.look, line.option, colors);
                e.text = line.label.isBlank() && target != null ? target.label : line.label;
                if (target != null && !line.label.isBlank()) target.label = line.label;
                p.lines.add(e);
            }
            if (saved.hasBox()) {
                p.x1 = saved.x1;
                p.y1 = saved.y1;
                p.x2 = saved.x2;
                p.y2 = saved.y2;
            }
            return p.lines.isEmpty() && p.header == null ? null : p;
        }
        if (curves.size() < 2) return null;
        for (Curve c : curves) {
            final Entry e = entry(c.item, c.item instanceof Graph ? "lp" : c.item.hasFill() && !isWhite(c.item.fill) ? "f" : "l");
            e.text = c.label;
            p.lines.add(e);
        }
        return p;
    }

    private static Curve byRef(List<Curve> curves, int ref) {
        if (ref == 0) return null;
        for (Curve c : curves) if (c.primitive.ref == ref) return c;
        return null;
    }

    private static Entry entry(Item item, String option) {
        final Entry e = new Entry();
        e.option = option == null ? "" : option;
        e.line = item.line;
        e.lineWidth = item.lineWidth;
        e.lineStyle = item.lineStyle;
        e.fill = item.fill;
        e.fillStyle = item.fillStyle;
        e.marker = item.marker;
        e.markerStyle = item.markerStyle;
        return e;
    }

    private static Entry entry(RootAttributes look, String option, IntFunction<Color> colors) {
        final Entry e = new Entry();
        e.option = option == null ? "" : option;
        if (look != null) {
            e.line = look.hasLine() ? colors.apply(look.lineColor) : null;
            e.lineWidth = Math.max(1, look.lineWidth);
            e.lineStyle = Math.max(1, look.lineStyle);
            e.fill = look.hasFill() ? colors.apply(look.fillColor) : null;
            e.fillStyle = Math.max(0, look.fillStyle);
            e.marker = look.hasMarker() ? colors.apply(look.markerColor) : null;
            e.markerStyle = look.markerStyle > 0 ? look.markerStyle : 1;
        }
        return e;
    }

    private static boolean isWhite(Color c) {
        return c != null && c.getRed() > 250 && c.getGreen() > 250 && c.getBlue() > 250;
    }

    /** A legend's width and height in the pad, from its longest label and its rows. */
    private static double[] legendSize(Pave legend, int columns) {
        int longest = 4;
        for (Entry e : legend.lines) longest = Math.max(longest, visibleLength(e.text));
        if (legend.header != null) longest = Math.max(longest, visibleLength(legend.header) / columns);
        final int rows = (legend.lines.size() + columns - 1) / columns + (legend.header == null ? 0 : 1);
        // A character takes about 0.011 of the pad's width, and a column gives its text 3/4 of
        // its width (the rest is the symbol's, TLegend's margin of 0.25).
        final double w = Math.min(0.8, Math.max(0.16, columns * (0.011 * longest / 0.75 + 0.02)));
        final double h = Math.min(0.6, Math.max(0.06, 0.055 * rows + 0.02));
        return new double[] {w, h};
    }

    /** The characters of a label as drawn: #alpha is one, braces and ^ _ are none. */
    private static int visibleLength(String text) {
        if (text == null) return 0;
        return text.replaceAll("#[A-Za-z]+", "x").replaceAll("[{}^_]", "").length();
    }

    // ---- the frame ----------------------------------------------------------------

    /** What a frame needs: the data under each stretch of the axis, and where it may go. */
    private static final class Span {
        double xl;
        double xr;
        double low;
        double high;
    }

    /**
     * Fits the frame to every curve and makes room for the legend: the frame
     * top is the lowest that keeps every curve under the legend's box, the box
     * being the author's (moved only if it would squash the curves) or the one
     * of the places tried that needs the least.
     */
    private static void frame(Pad pad, List<Curve> curves, Pave legend, boolean authorBox, Options o,
                              List<String> notes, Rebuilt out, boolean firstPad) {
        final Item main = curves.get(0).item;
        final double[] xr = RootFrame.x(main, o.logX);
        if (o.logX && xr[0] <= 0) xr[0] = Math.max(1e-9, xr[1] * 1e-4);
        final List<Span> spans = new ArrayList<>();
        double top = Double.NEGATIVE_INFINITY;
        double bottom = Double.POSITIVE_INFINITY;
        double positive = Double.POSITIVE_INFINITY;
        double mainTop = Double.NEGATIVE_INFINITY;
        for (Curve c : curves) {
            for (Span s : spans(c.item)) {
                if (s.xr < xr[0] || s.xl > xr[1] || !Double.isFinite(s.high) || !Double.isFinite(s.low)) continue;
                spans.add(s);
                top = Math.max(top, s.high);
                bottom = Math.min(bottom, s.low);
                if (s.low > 0) positive = Math.min(positive, s.low);
                else if (s.high > 0) positive = Math.min(positive, s.high);
                if (c.item == main) mainTop = Math.max(mainTop, s.high);
            }
        }
        if (spans.isEmpty() || !(top > bottom || top > 0)) return;
        final boolean histogram = main instanceof Hist;
        final double fixedMax = main instanceof Hist h ? h.max : Double.NaN;
        final double fixedMin = main instanceof Hist h ? h.min : Double.NaN;
        final boolean log = o.logY;
        if (log && !(positive < Double.POSITIVE_INFINITY)) return;

        // The floor, and the top that shows every curve with ROOT's 5 % (10 % for graphs) to spare.
        final double lo;
        double hi0;
        if (log) {
            lo = !Double.isNaN(fixedMin) && fixedMin > 0 ? fixedMin : positive * 0.5;
            hi0 = !Double.isNaN(fixedMax) ? fixedMax : top * 2;
        } else if (histogram) {
            lo = !Double.isNaN(fixedMin) ? fixedMin : bottom >= 0 ? 0 : bottom - 0.05 * (top - bottom);
            hi0 = !Double.isNaN(fixedMax) ? fixedMax : top + 0.05 * (top - lo);
        } else {
            final double d = 0.1 * Math.max(top - bottom, Math.abs(top) * 1e-3 + 1e-12);
            lo = bottom - d;
            hi0 = top + d;
        }
        if (!(hi0 > lo)) return;
        final boolean fixed = !Double.isNaN(fixedMax);

        // Where the legend goes, and the top it needs there.
        double hi = hi0;
        if (legend != null) {
            final Placement best = place(pad, legend, authorBox, spans, xr, lo, hi0, o);
            if (best != null) {
                legend.x1 = best.x1;
                legend.y1 = best.y1;
                legend.x2 = best.x2;
                legend.y2 = best.y2;
                legend.nColumns = best.columns;
                if (best.moved) notes.add("the saved legend sat on the curves: moved to where they leave room");
                else if (best.widened) notes.add("legend widened to fit its labels");
                // Never more headroom than SQUASH frames: past that the curves would be too flat to read,
                // and the legend may then touch their highest part.
                final double cap = log ? lo * Math.pow(hi0 / lo, SQUASH) : lo + SQUASH * (hi0 - lo);
                final double wanted = Double.isFinite(best.top) ? Math.min(best.top, cap) : cap;
                if (!fixed && wanted > hi0 * (1 + 1e-9)) {
                    hi = wanted;
                    notes.add(wanted < best.top ? "room made above the curves for the legend, as much as they can spare"
                        : "room made above the curves for the legend");
                }
            }
        }

        if (!fixed) {
            if (main instanceof Hist h) {
                h.max = hi;
                if (!log && lo < 0 && Double.isNaN(fixedMin)) h.min = lo;
            } else if (main instanceof Graph g) {
                g.max = hi;
                g.min = lo;
            }
            if (mainTop > Double.NEGATIVE_INFINITY && top > mainTop * 1.02 + 1e-300) {
                notes.add(String.format(Locale.ROOT, "frame fitted to all %d curves: the first drawn reaches %s, the others %s",
                    curves.size(), num(mainTop), num(top)));
            }
        } else {
            notes.add("frame kept as its author fixed it (SetMaximum)");
        }
        if (firstPad) {
            out.firstName = curves.get(0).primitive.name;
            out.firstClass = curves.get(0).primitive.className;
            out.frameMax = fixed ? fixedMax : hi;           // the top as ROOT's SetMaximum takes it
            out.frameMin = log ? Double.NaN : lo;
        }
    }

    /** The stretches of the x axis a curve covers, with how low and how high it goes there. */
    private static List<Span> spans(Item item) {
        final List<Span> out = new ArrayList<>();
        if (item instanceof Hist h && h.dim == 1) {
            final boolean errors = RootOption.of(h, h.opt()).errors();
            for (int i = 0; i < h.nx(); i++) {
                final double v = h.at(i, 0);
                final double e = errors && h.err != null && i < h.err.length ? h.error(i) : 0;
                final Span s = new Span();
                s.xl = h.x.edge(i);
                s.xr = h.x.edge(i + 1);
                s.low = v - e;
                s.high = v + e;
                out.add(s);
            }
        } else if (item instanceof Graph g) {
            for (int k = 0; k < g.x.length && k < g.y.length; k++) {
                final double exl = g.exl == null || k >= g.exl.length ? 0 : g.exl[k];
                final double exh = g.exh == null || k >= g.exh.length ? 0 : g.exh[k];
                final double eyl = g.eyl == null || k >= g.eyl.length ? 0 : g.eyl[k];
                final double eyh = g.eyh == null || k >= g.eyh.length ? 0 : g.eyh[k];
                final Span s = new Span();
                s.xl = g.x[k] - exl;
                s.xr = g.x[k] + exh;
                s.low = g.y[k] - eyl;
                s.high = g.y[k] + eyh;
                out.add(s);
            }
        }
        return out;
    }

    private static double smallestPositive(Item item) {
        double least = Double.POSITIVE_INFINITY;
        for (Span s : spans(item)) {
            if (s.low > 0) least = Math.min(least, s.low);
            else if (s.high > 0) least = Math.min(least, s.high);
        }
        return least;
    }

    private static final class Placement {
        double x1;
        double y1;
        double x2;
        double y2;
        int columns = 1;
        double top;
        double cost;
        boolean moved;
        boolean widened;
    }

    /**
     * The legend's box: the author's when it leaves the curves readable,
     * otherwise the place, among those along the top of the frame and with 1
     * to 3 columns, that needs the least headroom; ties go to the right.
     */
    private static Placement place(Pad pad, Pave legend, boolean authorBox, List<Span> spans, double[] xr,
                                   double lo, double hi0, Options o) {
        boolean widened = false;
        final double fw = 1 - pad.lm - pad.rm;
        final double fh = 1 - pad.bm - pad.tm;
        if (fw <= 0 || fh <= 0) return null;
        if (authorBox) {
            // A box too narrow for its labels is widened, from the side its author anchored it to.
            final double need = legendSize(legend, Math.max(1, legend.nColumns))[0];
            if (legend.x2 - legend.x1 < need) {
                if (0.5 * (legend.x1 + legend.x2) >= 0.5) {
                    legend.x1 = Math.max(pad.lm + 0.01, legend.x2 - need);
                } else {
                    legend.x2 = Math.min(1 - pad.rm - 0.01, legend.x1 + need);
                }
                widened = true;
            }
            final Placement p = new Placement();
            p.x1 = legend.x1;
            p.y1 = legend.y1;
            p.x2 = legend.x2;
            p.y2 = legend.y2;
            p.columns = Math.max(1, legend.nColumns);
            p.widened = widened;
            p.top = needed(spans, xr, (p.x1 - pad.lm) / fw, (p.x2 - pad.lm) / fw, (p.y1 - pad.bm) / fh, lo, hi0, o);
            p.cost = headroom(p.top, lo, hi0, o.logY);
            if (p.cost <= SQUASH) return p;
        }
        Placement best = null;
        final int maxColumns = legend.lines.size() >= 7 ? 3 : legend.lines.size() >= 4 ? 2 : 1;
        for (int columns = 1; columns <= maxColumns; columns++) {
            final double[] size = authorBox && columns == Math.max(1, legend.nColumns)
                ? new double[] {legend.x2 - legend.x1, legend.y2 - legend.y1} : legendSize(legend, columns);
            final double wf = Math.min(0.94, size[0] / fw);
            final double hf = Math.min(0.8, size[1] / fh);
            final double y2f = 0.97;
            final double y1f = y2f - hf;
            for (int step = 0; step <= 12; step++) {
                final double x1f = 0.03 + (0.94 - wf) * step / 12.0;
                final double x2f = x1f + wf;
                final Placement p = new Placement();
                p.columns = columns;
                p.x1 = pad.lm + x1f * fw;
                p.x2 = pad.lm + x2f * fw;
                p.y1 = pad.bm + y1f * fh;
                p.y2 = pad.bm + y2f * fh;
                p.top = needed(spans, xr, x1f, x2f, y1f, lo, hi0, o);
                // Least headroom first; then fewer columns; then the right, where legends are looked for.
                p.cost = headroom(p.top, lo, hi0, o.logY) + 0.03 * (columns - 1) + 0.004 * (12 - step);
                p.moved = authorBox;
                if (best == null || p.cost < best.cost) best = p;
            }
        }
        return best;
    }

    /** The frame top that keeps every curve under a box spanning [x1f, x2f] whose bottom is at y1f (frame fractions). */
    private static double needed(List<Span> spans, double[] xr, double x1f, double x2f, double y1f,
                                 double lo, double hi0, Options o) {
        if (y1f >= 1) return hi0;                         // the box is above the frame
        final double room = y1f - GAP;
        if (room <= 0.12) return Double.POSITIVE_INFINITY;
        final double xa = toData(xr, x1f, o.logX);
        final double xb = toData(xr, x2f, o.logX);
        double under = Double.NEGATIVE_INFINITY;
        for (Span s : spans) {
            if (s.xr <= xa || s.xl >= xb) continue;
            under = Math.max(under, s.high);
        }
        if (!(under > lo)) return hi0;
        final double top;
        if (o.logY) {
            if (!(under > 0) || !(lo > 0)) return hi0;
            top = Math.pow(10, Math.log10(lo) + (Math.log10(under) - Math.log10(lo)) / room);
        } else {
            top = lo + (under - lo) / room;
        }
        return Math.max(hi0, top);
    }

    private static double toData(double[] xr, double f, boolean log) {
        final double g = Math.max(0, Math.min(1, f));
        if (log && xr[0] > 0 && xr[1] > xr[0]) {
            return Math.pow(10, Math.log10(xr[0]) + g * (Math.log10(xr[1]) - Math.log10(xr[0])));
        }
        return xr[0] + g * (xr[1] - xr[0]);
    }

    /** How many frames' worth of height a top takes, the plain fit being 1. */
    private static double headroom(double top, double lo, double hi0, boolean log) {
        if (!Double.isFinite(top)) return Double.POSITIVE_INFINITY;
        if (log) {
            final double plain = Math.log10(hi0 / lo);
            return plain > 0 ? Math.log10(top / lo) / plain : 1;
        }
        return (top - lo) / (hi0 - lo);
    }

    // ---- comparing the curves ------------------------------------------------------

    private static String header(String name, RootCanvasContents.Contents contents, Map<Integer, List<Curve>> byPad) {
        int count = 0;
        for (List<Curve> c : byPad.values()) count += c.size();
        return name + "   --   " + count + (count == 1 ? " object" : " objects") + " drawn"
            + (byPad.size() > 1 ? " in " + byPad.size() + " pads" : count > 1 ? " together" : "") + "\n";
    }

    /** The statistics of the histograms of a pad side by side, and a Kolmogorov-Smirnov test of each pair. */
    private static void compare(StringBuilder b, String pad, List<Curve> curves) {
        final List<Curve> hists = new ArrayList<>();
        for (Curve c : curves) if (c.histogram != null && c.histogram.dimensions == 1) hists.add(c);
        if (hists.isEmpty()) return;
        b.append('\n');
        if (pad != null) b.append(pad).append('\n');
        b.append(String.format(Locale.ROOT, "  %-26s %9s %10s %10s %10s %10s%n",
            "curve", "entries", "integral", "mean", "std dev", "peak at"));
        boolean negative = false;
        for (Curve c : hists) {
            final RootHistogram h = c.histogram;
            int peak = 1;
            for (int i = 1; i <= h.xAxis.bins && i < h.contents.length; i++) {
                if (h.contents[i] > h.contents[peak]) peak = i;
                if (h.contents[i] < 0) negative = true;
            }
            b.append(String.format(Locale.ROOT, "  %-26s %9.0f %10s %10s %10s %10s%n",
                clip(RootLatex.plain(c.label), 26), h.entries, num(h.integral()), num(h.mean()),
                num(h.stdDev()), num(center(h, peak))));
        }
        if (hists.size() < 2) return;
        b.append("\n  shapes compared (Kolmogorov-Smirnov, effective entries)\n");
        for (int i = 0; i < hists.size(); i++) {
            for (int j = i + 1; j < hists.size(); j++) {
                final double[] t = ks(hists.get(i).histogram, hists.get(j).histogram);
                final String pair = clip(RootLatex.plain(hists.get(i).label), 18) + "  vs  "
                    + clip(RootLatex.plain(hists.get(j).label), 18);
                if (t == null) {
                    b.append("  ").append(pair).append("   binned differently: not compared\n");
                } else {
                    b.append(String.format(Locale.ROOT, "  %-44s D = %.3f   p = %s   %s%n", pair, t[0],
                        t[1] < 1e-4 ? String.format(Locale.ROOT, "%.1e", t[1]) : String.format(Locale.ROOT, "%.3f", t[1]),
                        t[1] < 0.05 ? "shapes differ" : "compatible"));
                }
            }
        }
        if (negative) b.append("  (bins of negative weight: the test is only indicative)\n");
    }

    private static double center(RootHistogram h, int bin) {
        final RootAxis a = h.xAxis;
        if (a.isVariable() && bin < a.edges.length) return 0.5 * (a.edges[bin - 1] + a.edges[bin]);
        return a.min + (bin - 0.5) * (a.max - a.min) / Math.max(1, a.bins);
    }

    /** {D, p}: the largest distance between the two cumulative shapes and its probability; null for different bins. */
    static double[] ks(RootHistogram a, RootHistogram b) {
        if (!sameBins(a, b)) return null;
        final int n = a.xAxis.bins;
        double sa = 0;
        double sb = 0;
        for (int i = 1; i <= n; i++) {
            sa += a.contents[i];
            sb += b.contents[i];
        }
        if (!(sa > 0) || !(sb > 0)) return null;
        double ca = 0;
        double cb = 0;
        double d = 0;
        for (int i = 1; i <= n; i++) {
            ca += a.contents[i] / sa;
            cb += b.contents[i] / sb;
            d = Math.max(d, Math.abs(ca - cb));
        }
        final double na = effective(a, n, sa);
        final double nb = effective(b, n, sb);
        if (!(na > 0) || !(nb > 0)) return null;
        final double ne = Math.sqrt(na * nb / (na + nb));
        return new double[] {d, kolmogorov((ne + 0.12 + 0.11 / ne) * d)};
    }

    /** The same bins: as many, over the same range, with their contents there. */
    private static boolean sameBins(RootHistogram a, RootHistogram b) {
        final int n = a.xAxis.bins;
        if (n <= 0 || n != b.xAxis.bins || a.contents.length < n + 1 || b.contents.length < n + 1) return false;
        final double tol = 1e-9 * Math.max(1, Math.abs(a.xAxis.max - a.xAxis.min));
        return Math.abs(a.xAxis.min - b.xAxis.min) <= tol && Math.abs(a.xAxis.max - b.xAxis.max) <= tol;
    }

    /** (sum of weights)^2 / (sum of squared weights): what a weighted histogram counts for. */
    private static double effective(RootHistogram h, int n, double sumw) {
        if (h.sumw2.length >= n + 1) {
            double sumw2 = 0;
            for (int i = 1; i <= n; i++) sumw2 += h.sumw2[i];
            if (sumw2 > 0) return sumw * sumw / sumw2;
        }
        return h.entries;
    }

    /** Q_KS(lambda) = 2 sum (-1)^(j-1) exp(-2 j^2 lambda^2). */
    private static double kolmogorov(double lambda) {
        if (lambda < 0.2) return 1;
        double sum = 0;
        for (int j = 1; j <= 100; j++) {
            final double term = 2 * ((j & 1) == 1 ? 1 : -1) * Math.exp(-2.0 * j * j * lambda * lambda);
            sum += term;
            if (Math.abs(term) < 1e-12) break;
        }
        return Math.max(0, Math.min(1, sum));
    }

    /** The histograms of the first pad as columns, when they share their bins. */
    private static String csv(List<Curve> curves) {
        final List<RootHistogram> hs = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        for (Curve c : curves) {
            if (c.histogram == null || c.histogram.dimensions != 1) continue;
            if (!hs.isEmpty() && !sameBins(hs.get(0), c.histogram)) return "";
            hs.add(c.histogram);
            labels.add(RootLatex.plain(c.label).replace(',', ' '));
        }
        if (hs.isEmpty()) return "";
        final RootHistogram first = hs.get(0);
        final StringBuilder b = new StringBuilder("x_low,x_high");
        for (String l : labels) b.append(',').append(l);
        b.append('\n');
        final RootAxis a = first.xAxis;
        for (int i = 1; i <= a.bins; i++) {
            final double lo = a.isVariable() && i < a.edges.length ? a.edges[i - 1] : a.min + (i - 1) * (a.max - a.min) / a.bins;
            final double hi = a.isVariable() && i < a.edges.length ? a.edges[i] : a.min + i * (a.max - a.min) / a.bins;
            b.append(num(lo)).append(',').append(num(hi));
            for (RootHistogram h : hs) b.append(',').append(i < h.contents.length ? num(h.contents[i]) : "");
            b.append('\n');
        }
        return b.toString();
    }

    private static String notesText(List<String> notes) {
        if (notes.isEmpty()) return "";
        final StringBuilder b = new StringBuilder("\n");
        for (String n : notes) b.append("  * ").append(n).append('\n');
        return b.toString();
    }

    private static String clip(String s, int width) {
        if (s == null) return "";
        return s.length() <= width ? s : s.substring(0, width - 1) + "~";
    }

    private static String num(double v) {
        if (!Double.isFinite(v)) return String.valueOf(v);
        final String s = String.format(Locale.ROOT, "%.4g", v);
        return s.contains("e") ? s : s.replaceAll("(\\.\\d*?)0+$", "$1").replaceAll("\\.$", "");
    }

    private static String hex(Color c) {
        return c == null ? "" : String.format(Locale.ROOT, "#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
    }

    private static String list(Set<Integer> indices) {
        final StringBuilder b = new StringBuilder();
        for (int i : indices) {
            if (b.length() > 0) b.append(", ");
            b.append(i);
        }
        return b.toString();
    }

    // ---- objects as scene items (shared with the browser's own scenes) -----------------

    public static Hist hist(RootHistogram r) {
        final Hist h = new Hist();
        h.dim = Math.max(1, Math.min(3, r.dimensions));
        h.kind = "h" + h.dim;
        h.className = r.className;
        h.name = r.name;
        h.title = r.title;
        h.x = axis(r.xAxis);
        h.y = h.dim > 1 ? axis(r.yAxis) : null;
        h.z = h.dim > 2 ? axis(r.zAxis) : null;
        final int nx = h.nx();
        final int ny = h.dim > 1 ? h.y.n : 1;
        final int nz = h.dim > 2 ? h.z.n : 1;
        h.v = new double[nx * ny * nz];
        final boolean weights = r.sumw2.length == r.contents.length && r.sumw2.length > 0;
        if (h.dim == 1) h.err = new double[nx];
        for (int k = 0; k < nz; k++) {
            for (int j = 0; j < ny; j++) {
                for (int i = 0; i < nx; i++) {
                    final int bin = h.dim == 1 ? i + 1
                        : h.dim == 2 ? (i + 1) + (nx + 2) * (j + 1)
                        : (i + 1) + (nx + 2) * ((j + 1) + (ny + 2) * (k + 1));
                    final double v = bin < r.contents.length ? r.contents[bin] : 0;
                    h.v[(k * ny + j) * nx + i] = v;
                    if (h.dim == 1) {
                        h.err[i] = weights ? Math.sqrt(Math.max(0, r.sumw2[bin])) : Math.sqrt(Math.abs(v));
                    }
                }
            }
        }
        h.entries = r.entries;
        h.stats = true;
        if (h.dim == 1) {
            h.sumw2 = weights;
            h.barOffset = r.barOffset;
            h.barWidth = r.barWidth;
            h.mean = r.mean();
            h.std = r.stdDev();
            h.option = "HIST";
            h.line = new Color(0x2050A0);
            h.fill = new Color(0x9CC0EC);
            h.fillStyle = 1001;
        } else {
            h.option = h.dim == 2 ? "COLZ" : "BOX";
        }
        if (Double.isFinite(r.maximum) && r.maximum != -1111) h.max = r.maximum;
        if (Double.isFinite(r.minimum) && r.minimum != -1111) h.min = r.minimum;
        return h;
    }

    private static Axis axis(RootAxis a) {
        final Axis x = new Axis();
        x.n = a.bins;
        x.lo = a.min;
        x.hi = a.max;
        x.title = a.title == null ? "" : a.title;
        if (a.isVariable()) x.edges = a.edges.clone();
        return x;
    }

    public static Graph graph(RootGraph r) {
        final Graph g = new Graph();
        g.kind = "g";
        g.className = r.className;
        g.name = r.name;
        g.title = r.title;
        g.x = r.x.clone();
        g.y = r.y.clone();
        if (r.hasErrors()) {
            g.exl = r.exLow.length == r.x.length ? r.exLow.clone() : null;
            g.exh = r.exHigh.length == r.x.length ? r.exHigh.clone() : g.exl;
            g.eyl = r.eyLow.length == r.x.length ? r.eyLow.clone() : null;
            g.eyh = r.eyHigh.length == r.x.length ? r.eyHigh.clone() : g.eyl;
        }
        g.option = "ALP";
        g.marker = new Color(0x2050A0);
        g.markerStyle = 20;
        g.line = new Color(0x2050A0);
        return g;
    }

    public static Graph2D graph2d(RootGraph2D r) {
        final Graph2D g = new Graph2D();
        g.kind = "g2";
        g.className = r.className;
        g.name = r.name;
        g.title = r.title;
        g.x = r.x.clone();
        g.y = r.y.clone();
        g.z = r.z.clone();
        g.option = "TRI1";
        return g;
    }
}
