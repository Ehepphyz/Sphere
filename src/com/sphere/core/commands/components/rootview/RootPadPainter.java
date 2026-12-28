package com.sphere.core.commands.components.rootview;

import com.sphere.core.commands.components.rootview.RootScene.Axis;
import com.sphere.core.commands.components.rootview.RootScene.Entry;
import com.sphere.core.commands.components.rootview.RootScene.Framed;
import com.sphere.core.commands.components.rootview.RootScene.Graph;
import com.sphere.core.commands.components.rootview.RootScene.Graph2D;
import com.sphere.core.commands.components.rootview.RootScene.Group;
import com.sphere.core.commands.components.rootview.RootScene.Hist;
import com.sphere.core.commands.components.rootview.RootScene.Item;
import com.sphere.core.commands.components.rootview.RootScene.Pad;
import com.sphere.core.commands.components.rootview.RootScene.Pave;
import com.sphere.core.commands.components.rootview.RootScene.Segment;
import com.sphere.core.commands.components.rootview.RootScene.Text;
import com.sphere.theme.ThemeManager;
import com.sphere.theme.ThemePalette;
import com.sphere.theme.ThemePaletteDark;
import com.sphere.theme.ThemePaletteLight;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import java.util.function.IntToDoubleFunction;
import java.util.function.ToDoubleFunction;

/**
 * Paints one pad of a ROOT canvas the way ROOT would: the frame and its axes,
 * then each object with the option it was drawn with, then the title, the
 * statistics box, legends and texts. What ROOT draws in three dimensions
 * (LEGO, SURF, a TH3, a TGraph2D) is handed to RootPainter3D.
 *
 * The user's changes to a pad (another option, logarithmic axes, a zoom, the
 * angle of a 3D view) live in its View, which the painter reads and fills with
 * the mapping it used, so the mouse can be turned back into data.
 */
final class RootPadPainter {

    enum Mode { EMPTY, ONE_D, FLAT, THREE_D }

    /** What the user changed in one pad, and how the pad was last drawn. */
    static final class View {
        String option;
        Boolean logx;
        Boolean logy;
        Boolean logz;
        Boolean gridx;
        Boolean gridy;
        boolean statsOff;
        double[] xr;
        double[] yr;
        double[] zr;
        String xTitle;
        String yTitle;
        String zTitle;
        double theta = Double.NaN;
        double phi = Double.NaN;
        double zoom = 1;
        /** TView3D::SetPerspective, and TView3D::ShowAxis turned off. */
        boolean perspective;
        boolean hideAxes3D;

        // How the pad was last painted, for the mouse.
        Mode mode = Mode.EMPTY;
        /** Where each object of the pad was drawn, in painting order: a right click looks from the last. */
        final List<Zone> zones = new ArrayList<>();
        /** A surface or boxes seen in 3D, as painted; null otherwise. */
        RootPainter3D.Relief relief;
        /** The pad, and the frame in it. */
        final Rectangle pad = new Rectangle();
        final Rectangle frame = new Rectangle();
        double x0;
        double x1;
        double y0;
        double y1;
        boolean lx;
        boolean ly;

        void reset() {
            xr = null;
            yr = null;
            zr = null;
            theta = Double.NaN;
            phi = Double.NaN;
            zoom = 1;
        }

        double dataX(int px) {
            final double f = (px - frame.x) / (double) Math.max(1, frame.width);
            return lx ? Math.pow(10, Math.log10(x0) + f * (Math.log10(x1) - Math.log10(x0))) : x0 + f * (x1 - x0);
        }

        double dataY(int py) {
            final double f = (frame.y + frame.height - py) / (double) Math.max(1, frame.height);
            return ly ? Math.pow(10, Math.log10(y0) + f * (Math.log10(y1) - Math.log10(y0))) : y0 + f * (y1 - y0);
        }
    }

    private RootPadPainter() {
    }

    /**
     * Where an object was drawn, and what a click there means: the object,
     * its ROOT class, and for an axis which one ('x', 'y', 'z').
     */
    record Zone(java.awt.Shape area, Object target, String cls, char role) {
    }

    /** An axis of a pad's frame, as the target of TAxis's menu. */
    record AxisRef(Pad pad, Item owner, int axis) {
    }

    /** The statistics box of a histogram, as the target of TPaveStats's menu. */
    record StatsRef(Pad pad, Hist hist) {
    }

    /** The title of a pad, as the target of TPaveText's menu ("title"). */
    record TitleRef(Pad pad, Item owner) {
    }

    /** The palette of a COLZ histogram, as the target of TPaletteAxis's menu. */
    record PaletteRef(Pad pad, Hist hist) {
    }

    private static String classOf(Item i, String fallback) {
        return i.className == null || i.className.isBlank() ? fallback : i.className;
    }

    private static void zone(View view, java.awt.Shape area, Object target, String cls, char role) {
        if (area != null && target != null) view.zones.add(new Zone(area, target, cls, role));
    }

    /** A thin line made wide enough for the mouse. */
    private static java.awt.Shape near(java.awt.Shape line) {
        return new BasicStroke(9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(line);
    }

    /* ------------------------------------------------------------------ */
    /* The colors of the canvas                                           */
    /* ------------------------------------------------------------------ */

    /**
     * The palette the canvas is drawn with, through its canvas keys: the
     * theme's, or the light palette, whose canvas keys are ROOT's own white
     * paper and black ink (a picture to export, or ROOT's paper asked for).
     * RootCanvasView sets it before each paint, on the event thread.
     */
    static ThemePalette palette = ThemeManager.getCurrentPalette();

    static boolean isWhite(Color c) {
        return c != null && (c.getRGB() & 0xFFFFFF) == 0xFFFFFF;
    }

    static boolean isBlack(Color c) {
        return c != null && (c.getRGB() & 0xFFFFFF) == 0;
    }

    /**
     * The ground of the pad being drawn: its own fill when its author gave it
     * one, else the palette's paper. Set by paint, read by the inks below, so
     * that black on a light fill of the author's stays black while black on
     * the theme's dark paper becomes the theme's ink.
     */
    static Color ground = palette.getCanvasPaper();

    /** ROOT's paper (white, or no color) is the palette's; any other fill is the author's. */
    static Color paper(Color c) {
        return c == null || isWhite(c) ? palette.getCanvasPaper() : c;
    }

    /** The ink that reads on the pad being drawn. */
    static Color inkColor() {
        return inkOn(ground);
    }

    /**
     * The ink that reads on a ground: on the palette's own paper and boxes the
     * palette's when it does (a contrast of 3:1); on a fill of the author's,
     * and wherever the palette's does not read, whichever of ROOT's black and
     * the dark theme's ink reads better there: black on a diagram's mid-tone
     * boxes, as ROOT draws it, where the theme's ink barely passed.
     */
    static Color inkOn(Color under) {
        final Color mine = palette.getCanvasInk();
        final double g = luminance(under);
        final boolean theirs = under.getRGB() == palette.getCanvasPaper().getRGB()
            || under.getRGB() == palette.getCanvasBoxFill().getRGB();
        if (theirs && contrast(luminance(mine), g) >= 3) return mine;
        final Color black = ThemePaletteLight.INSTANCE.getCanvasInk();
        final Color light = ThemePaletteDark.INSTANCE.getCanvasInk();
        return contrast(luminance(black), g) >= contrast(luminance(light), g) ? black : light;
    }

    /**
     * ROOT's ink (black, or no color) is the ink of the ground; any other
     * color carries data and is kept, except on the theme's dark paper, where
     * ROOT's dark colors (602, kBlue, kBlack+n) vanish: there it is lightened
     * toward the ink, its hue kept, just enough to read (a contrast of 3:1).
     */
    static Color ink(Color c) {
        if (c == null || isBlack(c)) return inkColor();
        return onDarkPaper() ? readable(c, ground, 3) : c;
    }

    /** Whether the pad being drawn shows the theme's own paper and that paper is dark. */
    static boolean onDarkPaper() {
        final Color paper = palette.getCanvasPaper();
        return ground != null && ground.getRGB() == paper.getRGB() && luminance(paper) < 0.18;
    }

    /** The least mix of a color with the ink of a ground that reads there with the contrast asked. */
    static Color readable(Color c, Color under, double wanted) {
        final double g = luminance(under);
        if (contrast(luminance(c), g) >= wanted) return c;
        final Color toward = inkOn(under);
        double lo = 0;
        double hi = 1;
        for (int k = 0; k < 12; k++) {
            final double t = (lo + hi) / 2;
            if (contrast(luminance(mix(c, toward, t)), g) >= wanted) hi = t;
            else lo = t;
        }
        return mix(c, toward, hi);
    }

    private static Color mix(Color c, Color toward, double t) {
        return new Color((int) Math.round(c.getRed() + (toward.getRed() - c.getRed()) * t),
            (int) Math.round(c.getGreen() + (toward.getGreen() - c.getGreen()) * t),
            (int) Math.round(c.getBlue() + (toward.getBlue() - c.getBlue()) * t), c.getAlpha());
    }

    /** A text's color on the pad being drawn. */
    static Color text(Color c) {
        return text(c, ground);
    }

    /**
     * A text's color on a ground: black is the ink of that ground; another
     * color is the author's, kept unless it would not read there (a contrast
     * under 3:1), then moved toward the ink, its hue kept, until it does.
     */
    static Color text(Color c, Color under) {
        final Color toward = inkOn(under);
        if (c == null || isBlack(c)) return toward;
        final double g = luminance(under);
        Color out = c;
        for (int k = 0; k < 6 && contrast(luminance(out), g) < 3; k++) {
            out = new Color((out.getRed() * 7 + toward.getRed() * 3) / 10, (out.getGreen() * 7 + toward.getGreen() * 3) / 10,
                (out.getBlue() * 7 + toward.getBlue() * 3) / 10, c.getAlpha());
        }
        return out;
    }

    private static double luminance(Color c) {
        return lin(c.getRed()) * 0.2126 + lin(c.getGreen()) * 0.7152 + lin(c.getBlue()) * 0.0722;
    }

    private static double lin(int v) {
        final double x = v / 255.0;
        return x <= 0.03928 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4);
    }

    private static double contrast(double a, double b) {
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    /* ------------------------------------------------------------------ */
    /* What a pad is                                                       */
    /* ------------------------------------------------------------------ */

    /** The option the main object is drawn with: the user's, else ROOT's, else a sensible one. */
    static String option(Pad pad, View view) {
        final Item main = pad.main();
        if (main == null) return "";
        if (view != null && view.option != null) return view.option.toUpperCase(Locale.ROOT);
        final String o = main.opt();
        if (!o.isEmpty()) return o;
        if (main instanceof Hist h) {
            if (h.dim == 2) return h.isFunction() ? "SURF1" : "COLZ";
            if (h.dim == 3) return "BOX";
            return h.isFunction() ? "C" : "";
        }
        if (main instanceof Graph2D g) return g.x.length >= 3 ? "TRI1" : "P0";
        return "";
    }

    static Mode mode(Pad pad, View view) {
        final Item main = pad.main();
        if (main == null) return Mode.EMPTY;
        final String o = option(pad, view);
        if (main instanceof Graph2D) return Mode.THREE_D;
        // each member of the group is in a pad of its own, and this one holds only those
        if (main instanceof Group && o.contains("PADS") && !pad.pads.isEmpty()) return Mode.EMPTY;
        if (main instanceof Hist h) {
            if (h.dim == 3) return Mode.THREE_D;
            if (h.dim == 2) return o.contains("LEGO") || o.contains("SURF") || o.contains("TRI") ? Mode.THREE_D : Mode.FLAT;
        }
        return Mode.ONE_D;
    }

    static boolean log(Boolean user, boolean root) {
        return user != null ? user : root;
    }

    /* ------------------------------------------------------------------ */
    /* The pad                                                             */
    /* ------------------------------------------------------------------ */

    static void paint(Graphics2D g, Rectangle area, Pad pad, View view, RootScene scene) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        ground = paper(pad.fill);
        g.setColor(ground);
        g.fill(area);
        view.mode = mode(pad, view);
        final Rectangle frame = new Rectangle(
            area.x + (int) Math.round(pad.lm * area.width),
            area.y + (int) Math.round(pad.tm * area.height),
            (int) Math.round((1 - pad.lm - pad.rm) * area.width),
            (int) Math.round((1 - pad.tm - pad.bm) * area.height));
        view.pad.setBounds(area);
        view.frame.setBounds(frame);
        view.zones.clear();
        view.relief = null;
        final Item mainItem = pad.main();
        if (mainItem != null && view.mode != Mode.EMPTY) {
            zone(view, frame, mainItem, classOf(mainItem, "TObject"), 'm');
        }
        switch (view.mode) {
            case ONE_D -> paintOneD(g, area, frame, pad, view, scene);
            case FLAT -> paintFlat(g, area, frame, pad, view, scene);
            case THREE_D -> RootPainter3D.paint(g, area, pad, view, scene, option(pad, view));
            default -> {
            }
        }
        if (view.mode != Mode.EMPTY) {
            title(g, area, pad, view, scene);
            stats(g, area, pad, view, scene);
        }
        overlays(g, area, frame, pad, view);
    }

    /* ------------------------------------------------------------------ */
    /* One dimension                                                       */
    /* ------------------------------------------------------------------ */

    private static void paintOneD(Graphics2D g, Rectangle area, Rectangle frame, Pad pad, View view, RootScene scene) {
        final Item main = pad.main();
        final boolean lx = log(view.logx, pad.logx);
        final boolean ly = log(view.logy, pad.logy);
        final String mainOption = option(pad, view);

        final double[] xr = RootFrame.positive(view.xr != null ? view.xr : RootFrame.x(main, lx), lx);
        final double[] yr = RootFrame.positive(view.yr != null ? view.yr : RootFrame.y(pad, mainOption, view.xr, ly), ly);
        view.x0 = xr[0];
        view.x1 = xr[1];
        view.y0 = yr[0];
        view.y1 = yr[1];
        view.lx = lx;
        view.ly = ly;

        final Color padGround = ground;
        ground = frameGround(pad);
        g.setColor(ground);
        g.fill(frame);
        grid(g, frame, view, pad, log(view.gridx, pad.gridx), log(view.gridy, pad.gridy));

        final Shape clip = g.getClip();
        g.clip(frame);
        for (Item item : pad.items) {
            final String o = item == main ? mainOption : item.opt();
            if (item instanceof Hist h && h.dim == 1) {
                hist1(g, h, o, view);
                zone(view, near(curve(h, view)), h, classOf(h, h.isFunction() ? "TF1" : "TH1D"), 'c');
                fits(g, h.fits, view);
            } else if (item instanceof Graph gr) {
                graph(g, gr, o, view);
                zone(view, near(curve(gr, view)), gr, classOf(gr, "TGraph"), 'c');
                fits(g, gr.fits, view);
            } else if (item instanceof Group group) {
                group(g, group, o, view);
            }
        }
        g.setClip(clip);
        ground = padGround;

        frameBox(g, frame);
        axis(g, area, frame, pad, view, true, view.x0, view.x1, lx, titleX(main, view), RootFrame.named(main), main);
        axis(g, area, frame, pad, view, false, view.y0, view.y1, ly, titleY(main, view), null, main);
    }

    /** A histogram's or a function's curve through its bins, for the mouse. */
    private static java.awt.Shape curve(Hist h, View view) {
        return !h.isFunction() ? steps(h, view)
            : through(h.nx(), h.x::center, i -> view.ly && h.at(i, 0) <= 0 ? view.y0 : h.at(i, 0), view);
    }

    private static java.awt.Shape curve(Graph gr, View view) {
        final Path2D path = through(gr.x.length, i -> gr.x[i], i -> gr.y[i], view);
        if (gr.x.length == 1) path.lineTo(px(view, gr.x[0]) + 1, py(view, gr.y[0]));
        return path;
    }

    /**
     * The line through n points, broken where a value is not a number: a function has none everywhere. What a logarithmic axis
     * has no place for, it goes to at the edge of the pad, past the frame (TGraphPainter::ComputeLogs).
     */
    private static Path2D through(int n, IntToDoubleFunction x, IntToDoubleFunction y, View view) {
        final Path2D path = new Path2D.Double();
        boolean broken = true;
        for (int i = 0; i < n; i++) {
            final double u = x.applyAsDouble(i);
            final double v = y.applyAsDouble(i);
            if (!Double.isNaN(v)) {
                final int a = view.lx && u <= 0 ? view.pad.x : px(view, u);
                final int b = view.ly && v <= 0 ? view.pad.y + view.pad.height : py(view, v);
                if (broken) path.moveTo(a, b);
                else path.lineTo(a, b);
            }
            broken = Double.isNaN(v);
        }
        return path;
    }

    /* ---- drawing a histogram ----------------------------------------- */

    static void hist1(Graphics2D g, Hist h, String option, View view) {
        hist1(g, h, RootOption.of(h, option), view, h.barOffset, h.barWidth);
    }

    /**
     * What an option draws of a histogram of one dimension, but for the functions fitted to it.
     *
     * @param from where the bars of a chart begin in their bins
     * @param wide how much of their bins they take
     */
    private static void hist1(Graphics2D g, Hist h, RootOption o, View view, double from, double wide) {
        if (o.axes()) return;
        final Color lineColor = h.line == null ? palette.getCanvasHistLine() : ink(h.line);
        // THistPainter::PaintHist fills only for a fill color other than 0, which arrives as white:
        // filled as paper it put a dark slab under the curve on a colored frame.
        final boolean filled = h.hasFill() && !isWhite(h.fill);
        final int n = h.nx();

        if (o.bars()) {
            g.setPaint(filled ? fillPaint(h) : lineColor);
            final int foot = py(view, Math.max(view.y0, 0));
            for (int i = 0; i < n; i++) {
                final double w = h.x.edge(i + 1) - h.x.edge(i);
                final int a = px(view, h.x.edge(i) + from * w);
                final int b = px(view, h.x.edge(i) + (from + wide) * w);
                final int top = py(view, h.at(i, 0));
                g.fillRect(a, Math.min(foot, top), Math.max(1, b - a), Math.abs(foot - top));
            }
        }
        if (filled && (o.outline() || o.line())) {
            g.setPaint(fillPaint(h));
            g.fill(under(h, view, o.curve()));
        }
        if (o.outline()) {
            stroke(g, h, lineColor);
            g.draw(steps(h, view));
        }
        if (o.errors()) errors(g, h, o, view, lineColor, from + 0.5 * wide);
        if (o.line()) {
            stroke(g, h, h.isFunction() && h.line != null ? h.line : lineColor);
            g.draw(through(n, h.x::center, i -> view.ly && h.at(i, 0) <= 0 ? Double.NaN : h.at(i, 0), view));
        }
        if (o.points() || o.errors() && h.markerStyle > 1 && h.markerSize > 0) {
            final Color mc = ink(h.marker);
            for (int i = 0; i < n; i++) {
                final double v = h.at(i, 0);
                final boolean seen = o.errors() ? shown(h, i, o, view) : v < view.y1 && (o.zeros() ? v >= view.y0 : v > view.y0);
                final double x = h.x.edge(i) + (from + 0.5 * wide) * (h.x.edge(i + 1) - h.x.edge(i));
                if (seen) marker(g, o.stars() ? 3 : h.markerStyle, h.markerSize, mc, px(view, x), py(view, v));
            }
        }
        g.setStroke(new BasicStroke(1f));
    }

    /** A histogram's outline, without the drops to the axis at both ends; on a logarithmic axis an empty bin is on the frame. */
    private static Path2D steps(Hist h, View view) {
        final Path2D path = new Path2D.Double();
        for (int i = 0; i < h.nx(); i++) {
            final int y = py(view, view.ly && h.at(i, 0) <= 0 ? view.y0 : h.at(i, 0));
            if (i == 0) path.moveTo(px(view, h.x.edge(0)), y);
            else path.lineTo(px(view, h.x.edge(i)), y);
            path.lineTo(px(view, h.x.edge(i + 1)), y);
        }
        return path;
    }

    /** What is between a histogram's outline, or the curve through its bins, and the axis, or 0 where the frame goes below it. */
    private static Path2D under(Hist h, View view, boolean curve) {
        final int n = h.nx();
        final Path2D path = !curve ? steps(h, view)
            : through(n, h.x::center, i -> view.ly ? Math.max(h.at(i, 0), view.y0) : h.at(i, 0), view);
        if (n == 0) return path;
        final int foot = py(view, view.ly ? view.y0 : Math.max(view.y0, Math.min(0, view.y1)));
        path.lineTo(px(view, curve ? h.x.center(n - 1) : h.x.edge(n)), foot);
        path.lineTo(px(view, curve ? h.x.center(0) : h.x.edge(0)), foot);
        path.closePath();
        return path;
    }

    /** Whether a bin has its error bar and its marker: not when it is empty, or out of the frame, unless E0 asks for them. */
    private static boolean shown(Hist h, int i, RootOption o, View view) {
        final double v = h.at(i, 0);
        return o.zeros() || (v != 0 || h.error(i) > 0) && v >= view.y0 && v <= view.y1;
    }

    /** Error bars as THistPainter::PaintErrors draws them: boxes for E2, and for E3 to E6 a band from end to end. */
    private static void errors(Graphics2D g, Hist h, RootOption o, View view, Color lineColor, double middle) {
        if (o.errorStyle() < 2) stroke(g, h, lineColor);
        else g.setPaint(h.hasFill() ? fillPaint(h) : translucent(lineColor, 70));
        if (o.errorStyle() > 2) {
            final int[] bins = java.util.stream.IntStream.range(0, h.nx())
                .filter(i -> o.errorStyle() < 5 || h.at(i, 0) != 0).toArray();
            final Path2D band = new Path2D.Double();
            for (int k = 0; k < 2 * bins.length; k++) {
                final boolean up = k < bins.length;
                final int i = bins[up ? k : 2 * bins.length - 1 - k];
                final int y = py(view, h.at(i, 0) + (up ? h.error(i) : -h.error(i)));
                if (k == 0) band.moveTo(px(view, h.x.center(i)), y);
                else band.lineTo(px(view, h.x.center(i)), y);
            }
            g.fill(band);
            return;
        }
        for (int i = 0; i < h.nx(); i++) {
            if (!shown(h, i, o, view)) continue;
            final double w = h.x.edge(i + 1) - h.x.edge(i);
            final double at = h.x.edge(i) + middle * w;
            final int a = px(view, at - 0.5 * w);
            final int b = px(view, at + 0.5 * w);
            final int top = py(view, h.at(i, 0) + h.error(i));
            final int foot = py(view, h.at(i, 0) - h.error(i));
            if (o.errorStyle() == 2) {
                g.fillRect(a, top, Math.max(1, b - a), Math.max(1, foot - top));
                continue;
            }
            final int x = px(view, at);
            final int y = py(view, h.at(i, 0));
            g.draw(new Line2D.Double(x, foot, x, top));
            // The bin's width, as gStyle's ErrorX of 0.5 draws it; an outline drawn too has it already.
            final boolean across = o.across() && !o.outline();
            if (across) g.draw(new Line2D.Double(a, y, b, y));
            if (o.errorStyle() != 1) continue;
            for (int end : new int[]{foot, top}) g.draw(new Line2D.Double(x - 3, end, x + 3, end));
            for (int end : across ? new int[]{a, b} : new int[0]) g.draw(new Line2D.Double(end, y - 3, end, y + 3));
        }
    }

    /** The functions of x fitted to an object, over it. */
    private static void fits(Graphics2D g, List<Hist> fits, View view) {
        for (Hist fit : fits) {
            hist1(g, fit, "C", view);
            zone(view, near(curve(fit, view)), fit, "TF1", 'c');
        }
    }

    /* ---- drawing a graph --------------------------------------------- */

    static void graph(Graphics2D g, Graph gr, String o, View view) {
        final boolean markers = o.contains("P") || o.contains("*");
        final boolean smooth = o.contains("C");
        final boolean line = o.contains("L") || smooth || (!markers && !o.contains("B") && !o.contains("F"));
        final boolean fill = o.contains("F");
        final boolean bars = o.contains("B");
        final Color lc = ink(gr.line);
        final int n = gr.x.length;

        if (bars) {
            g.setColor(gr.hasFill() ? gr.fill : lc);
            final double w = n > 1 ? 0.5 * Math.abs(gr.x[1] - gr.x[0]) : 0.5;
            for (int i = 0; i < n; i++) {
                final int a = px(view, gr.x[i] - w / 2);
                final int b = px(view, gr.x[i] + w / 2);
                final int y0 = py(view, Math.max(view.y0, 0));
                final int y1 = py(view, gr.y[i]);
                g.fillRect(Math.min(a, b), Math.min(y0, y1), Math.max(1, Math.abs(b - a)), Math.abs(y1 - y0));
            }
        }
        if (gr.eyl != null || gr.exl != null) {
            stroke(g, gr, lc);
            for (int i = 0; i < n; i++) {
                final int x = px(view, gr.x[i]);
                final int y = py(view, gr.y[i]);
                if (gr.eyl != null) g.draw(new Line2D.Double(x, py(view, gr.y[i] - gr.eyl[i]), x, py(view, gr.y[i] + gr.eyh[i])));
                if (gr.exl != null) g.draw(new Line2D.Double(px(view, gr.x[i] - gr.exl[i]), y, px(view, gr.x[i] + gr.exh[i]), y));
            }
        }
        if (line || fill) {
            final Path2D path = through(n, i -> gr.x[i], i -> gr.y[i], view);
            if (fill) {
                g.setPaint(gr.hasFill() ? fillPaint(gr) : translucent(lc, 80));
                final Path2D closed = (Path2D) path.clone();
                closed.closePath();
                g.fill(closed);
            }
            if (line) {
                stroke(g, gr, lc);
                g.draw(path);
            }
        }
        if (markers) {
            final Color mc = ink(gr.marker);
            for (int i = 0; i < n; i++) {
                if (view.lx && gr.x[i] <= 0 || view.ly && gr.y[i] <= 0) continue;
                marker(g, o.contains("*") ? 3 : gr.markerStyle, gr.markerSize, mc, px(view, gr.x[i]), py(view, gr.y[i]));
            }
        }
        g.setStroke(new BasicStroke(1f));
    }

    /** The members of a stack or a multigraph, each with the group's option and its own. */
    private static void group(Graphics2D g, Group group, String option, View view) {
        final String shared = RootOption.shared(option);
        if ("mgraph".equals(group.kind)) {
            for (Item i : group.items) {
                if (!(i instanceof Graph gr)) continue;
                String mine = gr.opt().replace("A", "").strip();
                if (mine.isEmpty()) mine = shared.replace("A", "").strip();
                graph(g, gr, mine.isEmpty() ? "L" : mine, view);
                zone(view, near(curve(gr, view)), gr, classOf(gr, "TGraph"), 'c');
                fits(g, gr.fits, view);
            }
            fits(g, group.fits, view);
            return;
        }
        final boolean apart = RootFrame.apart(option);
        final boolean beside = option.contains("NOSTACKB");
        final List<Hist> members = RootFrame.members(group);
        final List<Hist> drawn = apart ? members : RootFrame.sums(group);
        // side by side, the bars leave 3% of their bin at each end
        final double wide = 0.94 / drawn.size();
        for (int k = 0; k < drawn.size(); k++) {
            // the highest sum first, then each over the one before, which what is under its outline hides
            final int at = apart ? k : drawn.size() - 1 - k;
            final Hist h = drawn.get(at);
            final Hist member = members.get(at);
            final RootOption o = RootOption.of(h, shared + " " + member.opt() + (beside ? " B" : ""));
            if (!apart && k > 0 && o.outline() && !option.contains("NOCLEAR")) {
                g.setColor(ground);
                g.fill(under(h, view, false));
            }
            hist1(g, h, o, view, beside ? 0.03 + k * wide : h.barOffset, beside ? wide : h.barWidth);
            zone(view, near(curve(h, view)), member, classOf(member, "TH1D"), 'c');
            if (apart || o.functions()) fits(g, member.fits, view);
        }
    }

    /* ------------------------------------------------------------------ */
    /* Two dimensions, flat                                                */
    /* ------------------------------------------------------------------ */

    private static void paintFlat(Graphics2D g, Rectangle area, Rectangle frame, Pad pad, View view, RootScene scene) {
        final Hist h = (Hist) pad.main();
        final String o = option(pad, view);
        final boolean palette = o.contains("Z");
        if (palette && pad.rm < 0.12) {
            // Room for the palette on the right, as ROOT makes when COLZ asks for it.
            frame.width = (int) Math.round((1 - pad.lm - 0.14) * area.width);
            view.frame.setBounds(frame);
        }
        final boolean lx = log(view.logx, pad.logx);
        final boolean ly = log(view.logy, pad.logy);
        final boolean lz = log(view.logz, pad.logz);
        final double[] xr = view.xr != null ? view.xr.clone() : h.x.shown();
        final double[] yr = view.yr != null ? view.yr.clone() : h.y.shown();
        view.x0 = xr[0];
        view.x1 = xr[1];
        view.y0 = yr[0];
        view.y1 = yr[1];
        view.lx = lx && xr[0] > 0;
        view.ly = ly && yr[0] > 0;
        final double[] zr = view.zr != null ? view.zr.clone() : zRange(h, lz);

        final Color padGround = ground;
        ground = frameGround(pad);
        g.setColor(ground);
        g.fill(frame);
        final Shape clip = g.getClip();
        g.clip(frame);
        final Color[] colors = scene.palette;
        final int nx = h.nx();
        final int ny = h.ny();
        double biggest = 0;
        for (double v : h.v) biggest = Math.max(biggest, Math.abs(v));

        if (o.matches(".*CONT[123].*")) {
            contours(g, h, view, zr, lz, colors, o);
        } else if (o.contains("BOX")) {
            g.setColor(ink(h.line));
            for (int iy = 0; iy < ny; iy++) {
                for (int ix = 0; ix < nx; ix++) {
                    final double v = h.at(ix, iy);
                    if (v <= 0 || biggest <= 0) continue;
                    final double s = Math.sqrt(v / biggest);
                    final double cx = h.x.center(ix);
                    final double cy = h.y.center(iy);
                    final double wx = 0.5 * s * (h.x.edge(ix + 1) - h.x.edge(ix));
                    final double wy = 0.5 * s * (h.y.edge(iy + 1) - h.y.edge(iy));
                    final int a = px(view, cx - wx);
                    final int b = px(view, cx + wx);
                    final int c = py(view, cy + wy);
                    final int d = py(view, cy - wy);
                    if (h.hasFill()) {
                        g.setColor(h.fill);
                        g.fillRect(a, c, Math.max(1, b - a), Math.max(1, d - c));
                        g.setColor(ink(h.line));
                    }
                    g.drawRect(a, c, Math.max(1, b - a), Math.max(1, d - c));
                }
            }
        } else if (o.contains("SCAT")) {
            g.setColor(ink(h.marker));
            final java.util.Random random = new java.util.Random(12345);
            for (int iy = 0; iy < ny; iy++) {
                for (int ix = 0; ix < nx; ix++) {
                    final double v = h.at(ix, iy);
                    if (v <= 0 || biggest <= 0) continue;
                    final int dots = (int) Math.ceil(v / biggest * 50);
                    for (int k = 0; k < dots; k++) {
                        final double x = h.x.edge(ix) + random.nextDouble() * (h.x.edge(ix + 1) - h.x.edge(ix));
                        final double y = h.y.edge(iy) + random.nextDouble() * (h.y.edge(iy + 1) - h.y.edge(iy));
                        g.fillRect(px(view, x), py(view, y), 1, 1);
                    }
                }
            }
        } else {
            // COL, COLZ, and the filled contours (CONT, CONT0, CONT4), drawn as bands of the palette.
            final boolean bands = o.contains("CONT");
            final int levels = 20;
            for (int iy = 0; iy < ny; iy++) {
                for (int ix = 0; ix < nx; ix++) {
                    final double v = h.at(ix, iy);
                    if (v == 0 && !bands && zr[0] >= 0) continue;
                    if (v < zr[0] && !bands) continue;
                    double f = fraction(v, zr, lz);
                    if (bands) f = Math.floor(f * levels) / levels;
                    final int a = px(view, h.x.edge(ix));
                    final int b = px(view, h.x.edge(ix + 1));
                    final int c = py(view, h.y.edge(iy + 1));
                    final int d = py(view, h.y.edge(iy));
                    g.setColor(colors[Math.max(0, Math.min(colors.length - 1, (int) Math.round(f * (colors.length - 1))))]);
                    g.fillRect(Math.min(a, b), Math.min(c, d), Math.max(1, Math.abs(b - a)), Math.max(1, Math.abs(d - c)));
                }
            }
        }
        if (o.contains("TEXT")) {
            g.setColor(inkColor());
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
            final FontMetrics fm = g.getFontMetrics();
            for (int iy = 0; iy < ny; iy++) {
                for (int ix = 0; ix < nx; ix++) {
                    final double v = h.at(ix, iy);
                    if (v == 0) continue;
                    final String s = compact(v);
                    final int x = px(view, h.x.center(ix)) - fm.stringWidth(s) / 2;
                    final int y = py(view, h.y.center(iy)) + fm.getAscent() / 2;
                    g.drawString(s, x, y);
                }
            }
        }
        for (Hist fit : h.fits) {
            if (fit.dim == 2) contours(g, fit, view, zRange(fit, lz), lz, null, "CONT3");
        }
        g.setClip(clip);
        ground = padGround;
        frameBox(g, frame);
        axis(g, area, frame, pad, view, true, view.x0, view.x1, view.lx, titleX(h, view), RootFrame.named(h.x), h);
        axis(g, area, frame, pad, view, false, view.y0, view.y1, view.ly, titleY(h, view), RootFrame.named(h.y), h);
        if (palette) {
            paletteBar(g, area, frame, colors, zr, lz, view.zTitle != null ? view.zTitle : h.zTitle, pad);
            final int x = frame.x + frame.width + Math.max(4, area.width / 100);
            zone(view, new Rectangle(x, frame.y, Math.max(8, area.width / 40) + area.width / 12, frame.height),
                new PaletteRef(pad, h), "TPaletteAxis", 'z');
        }
    }

    static double[] zRange(Hist h, boolean log) {
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        double positive = Double.POSITIVE_INFINITY;
        for (double v : h.v) {
            if (!Double.isFinite(v)) continue;
            lo = Math.min(lo, v);
            hi = Math.max(hi, v);
            if (v > 0) positive = Math.min(positive, v);
        }
        if (!Double.isNaN(h.min)) lo = h.min;
        if (!Double.isNaN(h.max)) hi = h.max;
        if (log) lo = Double.isFinite(positive) ? positive : 1e-3;
        if (!(lo < hi)) hi = lo + 1;
        return new double[]{lo, hi};
    }

    static double fraction(double v, double[] zr, boolean log) {
        if (log) {
            if (v <= 0) return 0;
            return clamp((Math.log10(v) - Math.log10(zr[0])) / (Math.log10(zr[1]) - Math.log10(zr[0])));
        }
        return clamp((v - zr[0]) / (zr[1] - zr[0]));
    }

    private static double clamp(double f) {
        return Double.isFinite(f) ? Math.max(0, Math.min(1, f)) : 0;
    }

    /** Contour lines by marching squares, at 20 levels, in the palette's colors, or all in the line of what is drawn (CONT3). */
    private static void contours(Graphics2D g, Hist h, View view, double[] zr, boolean lz, Color[] colors, String o) {
        final int nx = h.nx();
        final int ny = h.ny();
        final int levels = 20;
        final boolean plain = o.contains("CONT3");
        if (plain) stroke(g, h, ink(h.line));
        else g.setStroke(new BasicStroke(1.2f));
        for (int l = 1; l < levels; l++) {
            final double f = l / (double) levels;
            final double level = lz ? Math.pow(10, Math.log10(zr[0]) + f * (Math.log10(zr[1]) - Math.log10(zr[0])))
                : zr[0] + f * (zr[1] - zr[0]);
            if (!plain) g.setColor(colors[(int) Math.round(f * (colors.length - 1))]);
            for (int iy = 0; iy < ny - 1; iy++) {
                for (int ix = 0; ix < nx - 1; ix++) {
                    final double a = h.at(ix, iy);
                    final double b = h.at(ix + 1, iy);
                    final double c = h.at(ix + 1, iy + 1);
                    final double d = h.at(ix, iy + 1);
                    final double x0 = h.x.center(ix);
                    final double x1 = h.x.center(ix + 1);
                    final double y0 = h.y.center(iy);
                    final double y1 = h.y.center(iy + 1);
                    final List<double[]> cut = new ArrayList<>(4);
                    edge(cut, a, b, level, x0, y0, x1, y0);
                    edge(cut, b, c, level, x1, y0, x1, y1);
                    edge(cut, c, d, level, x1, y1, x0, y1);
                    edge(cut, d, a, level, x0, y1, x0, y0);
                    for (int k = 0; k + 1 < cut.size(); k += 2) {
                        g.draw(new Line2D.Double(px(view, cut.get(k)[0]), py(view, cut.get(k)[1]),
                            px(view, cut.get(k + 1)[0]), py(view, cut.get(k + 1)[1])));
                    }
                }
            }
        }
        g.setStroke(new BasicStroke(1f));
    }

    private static void edge(List<double[]> cut, double va, double vb, double level, double xa, double ya,
                             double xb, double yb) {
        if ((va < level) == (vb < level) || va == vb) return;
        final double t = (level - va) / (vb - va);
        cut.add(new double[]{xa + t * (xb - xa), ya + t * (yb - ya)});
    }

    /* ------------------------------------------------------------------ */
    /* Axes, frame, grid                                                   */
    /* ------------------------------------------------------------------ */

    /** Where a value of x is in the pad: what a logarithmic axis has no place for is where it begins (TPad::XtoPad). */
    static int px(View v, double x) {
        if (v.lx && x <= 0) return v.frame.x;
        final double f = v.lx ? (Math.log10(x) - Math.log10(v.x0)) / (Math.log10(v.x1) - Math.log10(v.x0))
            : (x - v.x0) / (v.x1 - v.x0);
        return (int) Math.round(v.frame.x + f * v.frame.width);
    }

    static int py(View v, double y) {
        if (v.ly && y <= 0) return v.frame.y + v.frame.height;
        final double f = v.ly ? (Math.log10(y) - Math.log10(v.y0)) / (Math.log10(v.y1) - Math.log10(v.y0))
            : (y - v.y0) / (v.y1 - v.y0);
        final double p = v.frame.y + v.frame.height - f * v.frame.height;
        return (int) Math.round(Math.max(-1e5, Math.min(1e5, p)));
    }

    /**
     * The ground inside the frame: the frame's own fill (TFrame::SetFillColor),
     * white or none being the pad's; what is drawn there reads against it.
     */
    private static Color frameGround(Pad pad) {
        return pad.frameFill != null && pad.frameFillStyle != 0 && !isWhite(pad.frameFill) ? pad.frameFill : ground;
    }

    private static void frameBox(Graphics2D g, Rectangle frame) {
        g.setColor(inkColor());
        g.setStroke(new BasicStroke(1f));
        g.drawRect(frame.x, frame.y, frame.width, frame.height);
    }

    private static void grid(Graphics2D g, Rectangle frame, View v, Pad pad, boolean gx, boolean gy) {
        if (!gx && !gy) return;
        g.setColor(palette.getCanvasGrid());
        g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{2f, 2f}, 0f));
        if (gx) {
            for (double t : styledTicks(v.x0, v.x1, v.lx, pad.axes[0])) {
                g.drawLine(px(v, t), frame.y, px(v, t), frame.y + frame.height);
            }
        }
        if (gy) {
            for (double t : styledTicks(v.y0, v.y1, v.ly, pad.axes[1])) {
                g.drawLine(frame.x, py(v, t), frame.x + frame.width, py(v, t));
            }
        }
        g.setStroke(new BasicStroke(1f));
    }

    static Font labelFont(Rectangle frame) {
        final int size = Math.max(9, Math.min(15, (int) Math.round(Math.min(frame.width, frame.height * 1.4) / 42.0)));
        return new Font(Font.SANS_SERIF, Font.PLAIN, size);
    }

    /* ---- axes, as TGaxis paints them from TAttAxis and TAxis ------------ */

    /**
     * The major ticks of an axis: ROOT's optimized round numbers, as many as
     * ndivisions allows at most, or exactly ndivisions parts when the
     * optimization is off (SetNdivisions(n, kFALSE) or a negative n).
     */
    static double[] styledTicks(double lo, double hi, boolean log, RootScene.AxisStyle st) {
        if (!(hi > lo)) return new double[0];
        if (log && lo > 0) return st.moreLogLabels ? RootLogAxis.decades(lo, hi) : ticks(lo, hi, true);
        final int n = st.primary();
        final List<Double> out = new ArrayList<>();
        if (!st.optimize || st.ndivisions < 0) {
            for (int k = 0; k <= n; k++) out.add(lo + (hi - lo) * k / n);
        } else {
            final double step = niceStepUp((hi - lo) / n);
            final double first = Math.ceil(lo / step - 1e-9) * step;
            for (double t = first; t <= hi + step * 1e-9 && out.size() < 200; t += step) {
                out.add(Math.abs(t) < step * 1e-9 ? 0 : t);
            }
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /** The smallest of 1, 2, 5 times a power of ten that is not below raw. */
    static double niceStepUp(double raw) {
        if (!(raw > 0)) return 1;
        final double p = Math.pow(10, Math.floor(Math.log10(raw)));
        final double f = raw / p;
        return (f <= 1.0000001 ? 1 : f <= 2.0000001 ? 2 : f <= 5.0000001 ? 5 : 10) * p;
    }

    /** The secondary ticks: each primary division cut in the second-order number of ndivisions. */
    static double[] styledMinor(double lo, double hi, boolean log, double[] major, RootScene.AxisStyle st) {
        if (log && lo > 0) return RootLogAxis.between(lo, hi, st.primary());
        final int n2 = st.secondary();
        final List<Double> out = new ArrayList<>();
        if (n2 > 1 && major.length >= 2) {
            final double step = (major[1] - major[0]) / n2;
            for (double t = major[0] - n2 * step; t <= hi + step * 1e-9; t += step) {
                if (t > lo && t < hi && Math.abs(Math.IEEEremainder(t - major[0], major[1] - major[0])) > step * 1e-6) {
                    out.add(t);
                }
            }
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /** gStyle's time offset: 1995-01-01 00:00:00 UTC, which "%F" in a time format replaces. */
    static final long TIME_OFFSET = 788918400L;

    /** A time axis's label, strftime's codes as TAxis::SetTimeFormat takes them. */
    static String formatTime(double t, String format) {
        String fmt = format == null || format.isBlank() ? "%H:%M:%S" : format;
        long offset = TIME_OFFSET;
        final int f = fmt.indexOf("%F");
        if (f >= 0) {
            final String spec = fmt.substring(f + 2).strip();
            fmt = fmt.substring(0, f);
            try {
                offset = java.time.LocalDateTime.parse(spec.replace(' ', 'T').replaceAll("T(\\d):", "T0$1:"))
                    .toEpochSecond(java.time.ZoneOffset.UTC);
            } catch (RuntimeException unreadable) {
                // the default offset
            }
        }
        final java.time.ZonedDateTime d = java.time.Instant.ofEpochSecond(offset + (long) Math.floor(t))
            .atZone(java.time.ZoneOffset.UTC);
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < fmt.length(); i++) {
            final char c = fmt.charAt(i);
            if (c != '%' || i + 1 >= fmt.length()) {
                out.append(c);
                continue;
            }
            final char k = fmt.charAt(++i);
            out.append(switch (k) {
                case 'd' -> String.format(Locale.ROOT, "%02d", d.getDayOfMonth());
                case 'm' -> String.format(Locale.ROOT, "%02d", d.getMonthValue());
                case 'y' -> String.format(Locale.ROOT, "%02d", d.getYear() % 100);
                case 'Y' -> Integer.toString(d.getYear());
                case 'H' -> String.format(Locale.ROOT, "%02d", d.getHour());
                case 'I' -> String.format(Locale.ROOT, "%02d", (d.getHour() + 11) % 12 + 1);
                case 'p' -> d.getHour() < 12 ? "AM" : "PM";
                case 'M' -> String.format(Locale.ROOT, "%02d", d.getMinute());
                case 'S' -> String.format(Locale.ROOT, "%02d", d.getSecond());
                case 'j' -> String.format(Locale.ROOT, "%03d", d.getDayOfYear());
                case 'b', 'h' -> d.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH);
                case 'B' -> d.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH);
                case 'a' -> d.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH);
                case 'A' -> d.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH);
                case '%' -> "%";
                default -> "%" + k;
            });
        }
        return out.toString();
    }

    /**
     * The labels of the major ticks, and the power of ten taken out of them:
     * past MaxDigits digits ROOT writes the labels short and puts x10^n at the
     * end of the axis, unless NoExponent is set. Decimals gives every label
     * the same number of decimals; without it trailing zeros are dropped.
     */
    private static String[] styledLabels(double[] t, double lo, double hi, boolean log, RootScene.AxisStyle st, int[] exponent) {
        exponent[0] = 0;
        final String[] out = new String[t.length];
        if (st.timeDisplay) {
            for (int i = 0; i < t.length; i++) out[i] = formatTime(t[i], st.timeFormat);
            return out;
        }
        if (log && lo > 0 && RootLogAxis.areDecades(t)) return RootLogAxis.numbers(t, lo, hi, st.primary(), st.noExponent);
        double big = 0;
        for (double v : t) big = Math.max(big, Math.abs(v));
        final double step = t.length >= 2 ? Math.abs(t[1] - t[0]) : big == 0 ? 1 : big;
        int e = 0;
        if (!st.noExponent && big > 0) {
            final int digits = (int) Math.floor(Math.log10(big)) + 1;
            if (digits > st.maxDigits) e = digits - 1;
            else if (big < 1e-2) e = (int) Math.floor(Math.log10(big));
        }
        final double scale = Math.pow(10, -e);
        final double sstep = step * scale;
        final int decimals = sstep >= 1 ? 0 : Math.min(9, (int) Math.ceil(-Math.log10(sstep) - 1e-9));
        for (int i = 0; i < t.length; i++) {
            String v = String.format(Locale.ROOT, "%." + decimals + "f", t[i] * scale);
            if (!st.decimals && v.contains(".")) v = v.replaceAll("0+$", "").replaceAll("\\.$", "");
            if (v.equals("-0")) v = "0";
            out[i] = v;
        }
        exponent[0] = e;
        return out;
    }

    /** The numbers of an axis of some length by their places, with those between the decades when they are asked for. */
    private static Map<Double, String> numbers(double lo, double hi, boolean log, RootScene.AxisStyle st, int[] exponent,
                                               int length, ToDoubleFunction<String> size) {
        final Map<Double, String> out = new TreeMap<>();
        final double[] major = styledTicks(lo, hi, log, st);
        String[] labels = styledLabels(major, lo, hi, log, st, exponent);
        if (log && lo > 0) {
            final double decade = length / Math.log10(hi / lo);
            labels = RootLogAxis.apart(major, labels, decade, size);
            if (st.moreLogLabels && !st.timeDisplay) {
                final double[] minor = styledMinor(lo, hi, true, major, st);
                final String[] between = RootLogAxis.between(minor, major, labels, st.noExponent, decade, size);
                for (int i = 0; i < minor.length; i++) out.put(minor[i], between[i]);
            }
        }
        for (int i = 0; i < major.length; i++) out.put(major[i], labels[i]);
        out.values().removeIf(String::isEmpty);
        return out;
    }

    /** How high a digit is. */
    private static double digit(FontMetrics fm) {
        return 0.72 * fm.getFont().getSize2D();
    }

    /**
     * An axis of the frame, as TGaxis draws it: the line in the axis color,
     * ticks of TickLength on the side its tick option asks (and on the
     * opposite side when the pad's Tickx/Ticky says so), labels in their
     * font, size, offset and color, the power of ten factored out, and the
     * title at its offset, at the end of the axis or centered, turned over if
     * RotateTitle is set. Bins that have names show them, each at its center.
     */
    private static void axis(Graphics2D g, Rectangle area, Rectangle frame, Pad pad, View view, boolean isX, double lo,
                             double hi, boolean log, String title, Axis named, Item owner) {
        final RootScene.AxisStyle st = pad.axes[isX ? 0 : 1];
        final Color axisInk = st.axisColor == null ? inkColor() : ink(st.axisColor);
        final Color labelInk = st.labelColor == null ? inkColor() : text(st.labelColor);
        final Color titleInk = st.titleColor == null ? inkColor() : text(st.titleColor);
        final Font lf = RootFonts.font(st.labelFont, RootFonts.pixels(st.labelFont, st.labelSize, area.width, area.height));
        final Font tf = RootFonts.font(st.titleFont, RootFonts.pixels(st.titleFont, st.titleSize, area.width, area.height));
        final View m = isX ? mapping(frame, lo, hi, log, 0, 1, false) : mapping(frame, 0, 1, false, lo, hi, log);
        final int tick = Math.max(1, (int) Math.round(st.tickLength * (isX ? area.height : area.width)));
        final boolean in = !st.ticks.equals("-");
        final boolean out = st.ticks.contains("-");
        final int opposite = isX ? pad.tickx : pad.ticky;
        final int bottom = frame.y + frame.height;
        final int right = frame.x + frame.width;
        g.setStroke(new BasicStroke((float) Math.max(1, st.lineWidth)));
        g.setColor(axisInk);
        if (isX) g.drawLine(frame.x, bottom, right, bottom);
        else g.drawLine(frame.x, frame.y, frame.x, bottom);

        final boolean alpha = named != null;
        final double[] major = alpha ? java.util.stream.IntStream.range(1, named.n).mapToDouble(named::edge)
            .filter(e -> e > lo && e < hi).toArray() : styledTicks(lo, hi, log, st);
        final double[] minor = alpha ? new double[0] : styledMinor(lo, hi, log, major, st);
        for (int pass = 0; pass < 2; pass++) {
            final double[] ts = pass == 0 ? minor : major;
            final int len = pass == 0 ? Math.max(1, tick / 2) : tick;
            for (double t : ts) {
                if (isX) {
                    final int x = px(m, t);
                    if (in) g.drawLine(x, bottom, x, bottom - len);
                    if (out) g.drawLine(x, bottom, x, bottom + len);
                    if (opposite > 0) g.drawLine(x, frame.y, x, frame.y + len);
                } else {
                    final int y = py(m, t);
                    if (in) g.drawLine(frame.x, y, frame.x + len, y);
                    if (out) g.drawLine(frame.x, y, frame.x - len, y);
                    if (opposite > 0) g.drawLine(right, y, right - len, y);
                }
            }
        }

        g.setFont(lf);
        final FontMetrics fm = g.getFontMetrics();
        g.setColor(labelInk);
        final int gap = (int) Math.round(st.labelOffset * (isX ? area.height : area.width)) + (out ? tick : 0) + 2;
        int extent = 0;
        final int[] exponent = new int[1];
        if (alpha) {
            final String lo2 = st.labelsOption == null ? "h" : st.labelsOption;
            for (int i = 0; i < Math.min(named.n, named.labels.length); i++) {
                final double c = named.center(i);
                if (c < lo || c > hi || named.labels[i] == null) continue;
                final String s = RootLatex.plain(named.labels[i]);
                if (isX) {
                    final int x = px(m, c);
                    if (lo2.contains("v") || lo2.contains("u") || lo2.contains("d")) {
                        final AffineTransform saved = g.getTransform();
                        final double angle = lo2.contains("v") ? -Math.PI / 2 : lo2.contains("u") ? -Math.PI / 4 : Math.PI / 4;
                        g.rotate(angle, x, bottom + gap);
                        g.drawString(s, x - (lo2.contains("d") ? 0 : fm.stringWidth(s)), bottom + gap + fm.getAscent() / 2);
                        g.setTransform(saved);
                        extent = Math.max(extent, fm.stringWidth(s));
                    } else {
                        g.drawString(s, x - fm.stringWidth(s) / 2, bottom + gap + fm.getAscent());
                        extent = Math.max(extent, fm.getHeight());
                    }
                } else {
                    final int y = py(m, c);
                    g.drawString(s, frame.x - gap - fm.stringWidth(s), y + fm.getAscent() / 2 - 1);
                    extent = Math.max(extent, fm.stringWidth(s));
                }
            }
        } else {
            final Map<Double, String> numbers = numbers(lo, hi, log, st, exponent, isX ? frame.width : frame.height,
                s -> isX ? fm.stringWidth(s) : digit(fm));
            for (double t : numbers.keySet()) {
                final String s = numbers.get(t);
                if (isX) {
                    final int x = px(m, t);
                    g.drawString(s, x - fm.stringWidth(s) / 2, bottom + gap + fm.getAscent());
                    if (opposite > 1) g.drawString(s, x - fm.stringWidth(s) / 2, frame.y - gap);
                    extent = Math.max(extent, fm.getHeight());
                } else {
                    final int y = py(m, t);
                    g.drawString(s, frame.x - gap - fm.stringWidth(s), y + fm.getAscent() / 2 - 1);
                    if (opposite > 1) g.drawString(s, right + gap, y + fm.getAscent() / 2 - 1);
                    extent = Math.max(extent, fm.stringWidth(s));
                }
            }
            if (exponent[0] != 0) {
                final String x10 = "\u00d710" + RootLatex.superscript(Integer.toString(exponent[0]));
                // at the end of the axis, where the title is not
                if (isX) g.drawString(x10, Math.min(right + 2, area.x + area.width - fm.stringWidth(x10)), bottom - 1);
                else g.drawString(x10, frame.x - fm.stringWidth(x10) / 2, frame.y - 4);
            }
        }

        if (title != null && !title.isEmpty()) {
            final String t = RootLatex.plain(title);
            g.setFont(tf);
            g.setColor(titleInk);
            final FontMetrics tm = g.getFontMetrics();
            final AffineTransform saved = g.getTransform();
            // Its middle is 1.6 times its height from the axis, as TGaxis puts it, and beyond the longest label by its height when
            // the offset of a vertical axis is 0, as it is by default: but clear of the labels, and in the pad.
            final double height = st.titleFont % 10 == 3 ? RootFonts.pixels(st.titleFont, st.titleSize, area.width, area.height)
                : st.titleSize * (isX ? area.height : area.width);
            final double half = 0.5 * (tm.getAscent() - tm.getDescent());
            final double away = Math.max(gap + extent + 2 + half, isX || st.titleOffset != 0
                ? 1.6 * height * (st.titleOffset == 0 ? 1 : st.titleOffset) : extent + height);
            if (isX) {
                final int y = (int) Math.round(Math.min(bottom + away + half, area.y + area.height - tm.getDescent()));
                final int x = st.centerTitle ? frame.x + (frame.width - tm.stringWidth(t)) / 2 : right - tm.stringWidth(t);
                if (st.rotateTitle) {
                    g.rotate(Math.PI, x + tm.stringWidth(t) / 2.0, y - half);
                }
                g.drawString(t, x, y);
            } else {
                final int x = (int) Math.round(Math.max(area.x + tm.getAscent(), frame.x - away + half));
                final int along = st.centerTitle ? frame.y + (frame.height + tm.stringWidth(t)) / 2 : frame.y + tm.stringWidth(t);
                if (st.rotateTitle) {
                    final int up = (int) Math.round(x - 2 * half);
                    g.rotate(Math.PI / 2, up, along - tm.stringWidth(t));
                    g.drawString(t, up, along - tm.stringWidth(t));
                } else {
                    g.rotate(-Math.PI / 2, x, along);
                    g.drawString(t, x, along);
                }
            }
            g.setTransform(saved);
        }
        g.setStroke(new BasicStroke(1f));
        final Rectangle band = isX
            ? new Rectangle(frame.x, bottom - tick, frame.width, (int) Math.max(tick + gap + extent + 4, area.height * 0.09))
            : new Rectangle(frame.x - (int) Math.max(gap + extent + 6, area.width * 0.09), frame.y,
                (int) Math.max(gap + extent + 6, area.width * 0.09) + tick, frame.height);
        zone(view, band, new AxisRef(pad, owner, isX ? 0 : 1), "TAxis", isX ? 'x' : 'y');
    }

    private static void paletteBar(Graphics2D g, Rectangle area, Rectangle frame, Color[] colors, double[] zr, boolean lz,
                                   String title, Pad pad) {
        final RootScene.AxisStyle st = pad.axes[2];
        final int x = frame.x + frame.width + Math.max(4, area.width / 100);
        final int w = Math.max(8, area.width / 40);
        for (int i = 0; i < frame.height; i++) {
            final double f = 1 - i / (double) frame.height;
            g.setColor(colors[(int) Math.round(f * (colors.length - 1))]);
            g.fillRect(x, frame.y + i, w, 1);
        }
        g.setColor(st.axisColor == null ? inkColor() : ink(st.axisColor));
        g.drawRect(x, frame.y, w, frame.height);
        g.setFont(RootFonts.font(st.labelFont, RootFonts.pixels(st.labelFont, st.labelSize, area.width, area.height)));
        final FontMetrics fm = g.getFontMetrics();
        final View mapping = mapping(frame, 0, 1, false, zr[0], zr[1], lz);
        final double[] major = styledTicks(zr[0], zr[1], lz, st);
        final int[] exponent = new int[1];
        final int tick = Math.max(2, (int) Math.round(st.tickLength * area.width * 0.4));
        g.setColor(st.axisColor == null ? inkColor() : ink(st.axisColor));
        for (double t : major) g.drawLine(x + w - tick, py(mapping, t), x + w, py(mapping, t));
        if (lz) {
            for (double t : styledMinor(zr[0], zr[1], true, major, st)) g.drawLine(x + w - tick / 2, py(mapping, t), x + w, py(mapping, t));
        }
        g.setColor(st.labelColor == null ? inkColor() : text(st.labelColor));
        // far enough from the ticks, for none to look like the minus sign of a number
        final int at = x + w + Math.max(4, (int) Math.round(0.011 * area.width));
        numbers(zr[0], zr[1], lz, st, exponent, frame.height, s -> digit(fm))
            .forEach((t, s) -> g.drawString(s, at, py(mapping, t) + fm.getAscent() / 2 - 1));
        if (exponent[0] != 0) {
            g.drawString("\u00d710" + RootLatex.superscript(Integer.toString(exponent[0])), x, frame.y - 4);
        }
        if (title != null && !title.isBlank()) {
            g.setFont(RootFonts.font(st.titleFont, RootFonts.pixels(st.titleFont, st.titleSize, area.width, area.height)));
            g.setColor(st.titleColor == null ? inkColor() : text(st.titleColor));
            final AffineTransform saved = g.getTransform();
            final int tx = Math.min(area.x + area.width - 4, at + fm.stringWidth("00000") + g.getFontMetrics().getAscent());
            g.rotate(-Math.PI / 2, tx, frame.y + frame.height / 2.0);
            final String t = RootLatex.plain(title);
            g.drawString(t, tx - g.getFontMetrics().stringWidth(t) / 2, frame.y + frame.height / 2);
            g.setTransform(saved);
        }
    }

    static View mapping(Rectangle frame, double x0, double x1, boolean lx, double y0, double y1, boolean ly) {
        final View v = new View();
        v.frame.setBounds(frame);
        v.x0 = x0;
        v.x1 = x1;
        v.lx = lx;
        v.y0 = y0;
        v.y1 = y1;
        v.ly = ly;
        return v;
    }

    /** Round-numbered ticks between lo and hi: 1, 2 or 5 times a power of ten, or decades on a log axis. */
    static double[] ticks(double lo, double hi, boolean log) {
        if (!(hi > lo)) return new double[0];
        if (log && lo > 0) {
            final double[] decades = RootLogAxis.decades(lo, hi);
            return decades.length < 2 ? ticks(lo, hi, false) : decades;
        }
        final double step = niceStep((hi - lo) / 7);
        final double first = Math.ceil(lo / step - 1e-9) * step;
        final List<Double> out = new ArrayList<>();
        for (double t = first; t <= hi + step * 1e-9 && out.size() < 50; t += step) {
            out.add(Math.abs(t) < step * 1e-9 ? 0 : t);
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    static double niceStep(double raw) {
        if (!(raw > 0)) return 1;
        final double power = Math.pow(10, Math.floor(Math.log10(raw)));
        final double f = raw / power;
        return (f < 1.5 ? 1 : f < 3.5 ? 2 : f < 7.5 ? 5 : 10) * power;
    }

    /** The numbers of an axis without a style of its own. */
    static String[] tickLabels(double[] t, boolean log) {
        if (log && t.length > 0 && RootLogAxis.areDecades(t)) return RootLogAxis.numbers(t, t[0], t[t.length - 1], 10, false);
        return java.util.Arrays.stream(t).mapToObj(v -> tickLabel(v, t)).toArray(String[]::new);
    }

    private static String tickLabel(double t, double[] all) {
        final double step = all.length >= 2 ? Math.abs(all[1] - all[0]) : Math.abs(t);
        final double big = Math.max(Math.abs(all.length > 0 ? all[0] : t), Math.abs(all.length > 0 ? all[all.length - 1] : t));
        if (big >= 1e5 || (big < 1e-3 && big > 0)) return format(".3g", t);
        final int decimals = step >= 1 ? 0 : (int) Math.ceil(-Math.log10(step) - 1e-9);
        return String.format(Locale.ROOT, "%." + Math.max(0, Math.min(8, decimals)) + "f", t);
    }

    static String compact(double v) {
        return v == Math.rint(v) && Math.abs(v) < 1e7 ? Long.toString((long) v) : format(".4g", v);
    }

    private static String titleX(Item main, View view) {
        if (view.xTitle != null) return view.xTitle;
        if (main instanceof Hist h) return h.x.title;
        return main instanceof Framed f ? f.xTitle : "";
    }

    private static String titleY(Item main, View view) {
        if (view.yTitle != null) return view.yTitle;
        if (main instanceof Hist h) return h.dim == 1 ? h.yTitle : h.y.title;
        return main instanceof Framed f ? f.yTitle : "";
    }

    /* ------------------------------------------------------------------ */
    /* Title, statistics, texts, legends                                   */
    /* ------------------------------------------------------------------ */

    private static void title(Graphics2D g, Rectangle area, Pad pad, View view, RootScene scene) {
        if (scene.optTitle == 0) return;
        for (Item i : pad.items) if (i instanceof Pave p && p.isTitle()) return;
        final Item main = pad.main();
        if (main == null || main.title == null || main.title.isEmpty()) return;
        final String t = RootLatex.plain(main.title);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(11, Math.min(20, area.height / 22))));
        g.setColor(inkColor());
        final FontMetrics fm = g.getFontMetrics();
        final int x = area.x + (area.width - fm.stringWidth(t)) / 2;
        final int y = area.y + (int) (pad.tm * area.height * 0.5) + fm.getAscent() / 2;
        g.drawString(t, x, y);
        zone(view, new Rectangle(x - 4, y - fm.getAscent() - 2, fm.stringWidth(t) + 8, fm.getHeight() + 4),
            new TitleRef(pad, main), "TPaveText", 't');
    }

    /**
     * A number in a format of TPaveStats ("6.4g", "5.4g"), as ROOT writes it with Form("%" + format): unlike Java's, the g of C
     * leaves out the zeros a number ends with.
     */
    static String format(String fmt, double v) {
        final String f = fmt == null || fmt.isBlank() ? "6.4g" : fmt.strip();
        try {
            final String s = String.format(Locale.ROOT, "%" + f, v).strip();
            return f.endsWith("g") ? s.replaceAll("(\\.\\d*?)0+(?=e|$)", "$1").replaceAll("\\.(?=e|$)", "") : s;
        } catch (java.util.IllegalFormatException bad) {
            return format(".4g", v);
        }
    }

    /**
     * The statistics box, as THistPainter fills it from gStyle's OptStat
     * (the digits ksiourmen: kurtosis, skewness, integral, overflow,
     * underflow, RMS, mean, entries, name; a 2 adds the error) and OptFit
     * (pcev: probability, chi2/ndf, errors, values), each number in its
     * format, with the shadow on the side of its option.
     */
    private static void stats(Graphics2D g, Rectangle area, Pad pad, View view, RootScene scene) {
        if (scene.optStat == 0 && scene.optFit == 0 || view.statsOff) return;
        if (!(pad.main() instanceof Hist h) || !h.stats || h.isFunction() || h.dim == 3) return;
        final List<String[]> lines = new ArrayList<>();
        final int stat = scene.optStat;
        final String f = scene.statFormat;
        final double[] m = moments(h);
        if (stat % 10 != 0) lines.add(new String[]{h.name, ""});
        if (stat / 10 % 10 != 0) lines.add(new String[]{"Entries", compact(h.entries)});
        final int mean = stat / 100 % 10;
        if (mean != 0) {
            final double neff = Math.max(1, h.entries);
            lines.add(new String[]{h.dim == 2 ? "Mean x" : "Mean", format(f, h.mean)
                + (mean == 2 ? " \u00b1 " + format(f, h.std / Math.sqrt(neff)) : "")});
            if (h.dim == 2) lines.add(new String[]{"Mean y", format(f, h.meanY)
                + (mean == 2 ? " \u00b1 " + format(f, h.stdY / Math.sqrt(neff)) : "")});
        }
        final int rms = stat / 1000 % 10;
        if (rms != 0) {
            final double neff = Math.max(1, h.entries);
            lines.add(new String[]{h.dim == 2 ? "Std Dev x" : "Std Dev", format(f, h.std)
                + (rms == 2 ? " \u00b1 " + format(f, h.std / Math.sqrt(2 * neff)) : "")});
            if (h.dim == 2) lines.add(new String[]{"Std Dev y", format(f, h.stdY)});
        }
        if (stat / 10000 % 10 != 0) lines.add(new String[]{"Underflow", format(f, h.underflow)});
        if (stat / 100000 % 10 != 0) lines.add(new String[]{"Overflow", format(f, h.overflow)});
        if (stat / 1000000 % 10 != 0) lines.add(new String[]{"Integral", format(f, m[0])});
        if (stat / 10000000 % 10 != 0) lines.add(new String[]{"Skewness", format(f, m[1])});
        if (stat / 100000000 % 10 != 0) lines.add(new String[]{"Kurtosis", format(f, m[2])});
        final int fit = scene.optFit;
        if (fit != 0 && !h.fitResults.isEmpty()) {
            final String ff = scene.fitFormat;
            for (String[] r : h.fitResults) {
                final boolean head = r.length > 0 && r[0].startsWith("#");
                if (head) {
                    if (r[0].equals("#chi2") && fit / 10 % 10 != 0) {
                        lines.add(new String[]{"\u03c7\u00b2 / ndf", format(ff, safe(r[1])) + " / " + r[2]});
                    }
                    if (r[0].equals("#prob") && fit / 1000 % 10 != 0) {
                        lines.add(new String[]{"Prob", format(ff, safe(r[1]))});
                    }
                } else if (fit % 10 != 0) {
                    lines.add(new String[]{r[0], format(ff, safe(r[1]))
                        + (fit / 100 % 10 != 0 ? " \u00b1 " + format(ff, safe(r[2])) : "")});
                }
            }
        }
        if (lines.isEmpty()) return;
        final int x2 = area.x + (int) Math.round(0.98 * area.width);
        final int lineH = Math.max(12, Math.min(18, area.height / 26));
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(9, lineH - 5)));
        final FontMetrics fm = g.getFontMetrics();
        int need = 0;
        for (String[] l : lines) need = Math.max(need, fm.stringWidth(l[0]) + fm.stringWidth(l[1]) + 18);
        final int w = Math.max((int) Math.round(0.20 * area.width), need);
        final int y1 = area.y + (int) Math.round(0.065 * area.height);
        final int h2 = lineH * lines.size() + 4;
        final String opt = scene.statOption == null ? "br" : scene.statOption.toLowerCase(Locale.ROOT);
        g.setColor(palette.getCanvasBoxBorder());
        final int sx = opt.contains("l") ? -2 : 2;
        final int sy = opt.contains("t") ? -2 : 2;
        if (!opt.isBlank()) g.fillRect(x2 - w + sx, y1 + sy, w, h2);
        g.setColor(palette.getCanvasBoxFill());
        g.fillRect(x2 - w, y1, w, h2);
        g.setColor(palette.getCanvasBoxBorder());
        g.drawRect(x2 - w, y1, w, h2);
        g.setColor(inkOn(palette.getCanvasBoxFill()));
        for (int k = 0; k < lines.size(); k++) {
            final String[] l = lines.get(k);
            final int y = y1 + 2 + lineH * k + (lineH + fm.getAscent()) / 2 - 2;
            if (l[1].isEmpty()) {
                g.drawString(l[0], x2 - w + (w - fm.stringWidth(l[0])) / 2, y);
                if (lines.size() > 1 && k == 0) g.drawLine(x2 - w, y1 + lineH + 2, x2, y1 + lineH + 2);
            } else {
                g.drawString(l[0], x2 - w + 4, y);
                g.drawString(l[1], x2 - 4 - fm.stringWidth(l[1]), y);
            }
        }
        zone(view, new Rectangle(x2 - w, y1, w, h2), new StatsRef(pad, h), "TPaveStats", 's');
    }

    /** A number of a fit's row, NaN when ROOT sent none. */
    private static double safe(String s) {
        try {
            return Double.parseDouble(s);
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }

    /** Integral, skewness and kurtosis of a histogram's contents over its bins. */
    static double[] moments(Hist h) {
        double s = 0;
        double s1 = 0;
        for (int i = 0; i < h.v.length; i++) {
            final double w = h.v[i];
            s += w;
            if (h.dim == 1) s1 += w * h.x.center(i);
        }
        if (h.dim != 1 || s <= 0) return new double[]{s, 0, 0};
        final double mean = s1 / s;
        double m2 = 0;
        double m3 = 0;
        double m4 = 0;
        for (int i = 0; i < h.v.length; i++) {
            final double d = h.x.center(i) - mean;
            m2 += h.v[i] * d * d;
            m3 += h.v[i] * d * d * d;
            m4 += h.v[i] * d * d * d * d;
        }
        m2 /= s;
        m3 /= s;
        m4 /= s;
        return new double[]{s, m2 > 0 ? m3 / Math.pow(m2, 1.5) : 0, m2 > 0 ? m4 / (m2 * m2) - 3 : 0};
    }

    private static void overlays(Graphics2D g, Rectangle area, Rectangle frame, Pad pad, View view) {
        if (view.mode == Mode.EMPTY && pad.holdsSpace()) {
            space(g, area, pad);
            for (Item item : pad.items) {
                if (item instanceof RootScene.Cloud3D c) zone(view, area, c, classOf(c, c.isLine() ? "TPolyLine3D" : "TPolyMarker3D"), 'o');
                else if (item instanceof RootScene.Geometry geo) zone(view, area, geo, classOf(geo, "TGeoVolume"), 'o');
            }
        }
        // Shapes are clipped to their pad, as gPad clips what it paints.
        final Shape padClip = g.getClip();
        g.clip(area);
        for (Item item : pad.items) {
            if (item instanceof RootScene.Shape s) shape(g, area, pad, view, s);
        }
        g.setClip(padClip);
        for (Item item : pad.items) {
            if (item instanceof Pave p) pave(g, area, view, p);
            else if (item instanceof Text t) text(g, area, pad, view, t);
            else if (item instanceof Segment s) segment(g, area, pad, view, s);
        }
    }

    /** A point of the pad, in pixels: NDC, the frame's axes, or the pad's own range. */
    private static double[] at(Rectangle area, Pad pad, View view, boolean ndc, double x, double y) {
        if (!ndc && (view.mode == Mode.ONE_D || view.mode == Mode.FLAT)) return new double[]{px(view, x), py(view, y)};
        if (!ndc && pad.hasUserRange()) {
            return new double[]{area.x + (x - pad.ux1) / (pad.ux2 - pad.ux1) * area.width,
                area.y + area.height - (y - pad.uy1) / (pad.uy2 - pad.uy1) * area.height};
        }
        return new double[]{area.x + x * area.width, area.y + area.height - y * area.height};
    }

    /** A length along x in pixels, for radii. */
    private static double spanX(Rectangle area, Pad pad, View view, double r) {
        final double[] a = at(area, pad, view, false, 0, 0);
        final double[] b = at(area, pad, view, false, r, 0);
        return Math.abs(b[0] - a[0]);
    }

    private static double spanY(Rectangle area, Pad pad, View view, double r) {
        final double[] a = at(area, pad, view, false, 0, 0);
        final double[] b = at(area, pad, view, false, 0, r);
        return Math.abs(b[1] - a[1]);
    }

    /** TBox, TEllipse, TPolyLine, TMarker, TArrow: what a slide is made of. */
    private static void shape(Graphics2D g, Rectangle area, Pad pad, View view, RootScene.Shape s) {
        final Color fill = s.hasFill() ? paper(s.fill) : null;
        final Color line = ink(s.line);
        java.awt.Shape outline = null;
        switch (s.kind) {
            case "box" -> {
                final double[] a = at(area, pad, view, s.ndc, s.x1, s.y1);
                final double[] b = at(area, pad, view, s.ndc, s.x2, s.y2);
                outline = new java.awt.geom.Rectangle2D.Double(Math.min(a[0], b[0]), Math.min(a[1], b[1]),
                    Math.abs(b[0] - a[0]), Math.abs(b[1] - a[1]));
            }
            case "ellipse" -> {
                final double[] c = at(area, pad, view, false, s.x1, s.y1);
                final double rx = spanX(area, pad, view, s.r1);
                final double ry = spanY(area, pad, view, s.r2 == 0 ? s.r1 : s.r2);
                final double extent = s.phimax - s.phimin;
                final java.awt.Shape e = Math.abs(extent) >= 360
                    ? new java.awt.geom.Ellipse2D.Double(c[0] - rx, c[1] - ry, 2 * rx, 2 * ry)
                    : new java.awt.geom.Arc2D.Double(c[0] - rx, c[1] - ry, 2 * rx, 2 * ry, s.phimin, extent,
                        s.noEdges ? java.awt.geom.Arc2D.OPEN : java.awt.geom.Arc2D.PIE);
                outline = s.theta == 0 ? e
                    : AffineTransform.getRotateInstance(-Math.toRadians(s.theta), c[0], c[1]).createTransformedShape(e);
            }
            case "polyline" -> {
                final java.awt.geom.Path2D.Double path = new java.awt.geom.Path2D.Double();
                for (int i = 0; i < Math.min(s.xs.length, s.ys.length); i++) {
                    final double[] q = at(area, pad, view, s.ndc, s.xs[i], s.ys[i]);
                    if (i == 0) path.moveTo(q[0], q[1]);
                    else path.lineTo(q[0], q[1]);
                }
                if (s.opt().contains("F")) path.closePath();
                outline = path;
            }
            case "pm" -> {
                // TPolyMarker: what ShowPeaks marks.
                final java.awt.geom.Area hit = new java.awt.geom.Area();
                for (int i = 0; i < Math.min(s.xs.length, s.ys.length); i++) {
                    final double[] q = at(area, pad, view, s.ndc, s.xs[i], s.ys[i]);
                    if (view.mode == Mode.ONE_D && s.markerStyle == 23) q[1] -= 9;
                    marker(g, s.markerStyle, s.markerSize, ink(s.marker), q[0], q[1]);
                    hit.add(new java.awt.geom.Area(new java.awt.geom.Ellipse2D.Double(q[0] - 7, q[1] - 7, 14, 14)));
                }
                zone(view, hit, s, classOf(s, "TPolyMarker"), 'o');
                return;
            }
            case "marker" -> {
                final double[] q = at(area, pad, view, s.ndc, s.x1, s.y1);
                marker(g, s.markerStyle, s.markerSize, ink(s.marker), q[0], q[1]);
                zone(view, new java.awt.geom.Ellipse2D.Double(q[0] - 7, q[1] - 7, 14, 14), s, classOf(s, "TMarker"), 'o');
                return;
            }
            case "arrow" -> {
                final double[] a = at(area, pad, view, s.ndc, s.x1, s.y1);
                final double[] b = at(area, pad, view, s.ndc, s.x2, s.y2);
                stroke(g, s, line);
                g.draw(new java.awt.geom.Line2D.Double(a[0], a[1], b[0], b[1]));
                final double size = Math.max(6, s.arrowSize * Math.min(area.width, area.height));
                final String o = s.arrowOption == null ? "|>" : s.arrowOption;
                final double half = Math.toRadians(Math.max(5, Math.min(170, s.arrowAngle)) / 2);
                if (o.contains(">")) arrowHead(g, a, b, size, o.contains("|>"), fill == null ? line : fill, half);
                if (o.contains("<")) arrowHead(g, b, a, size, o.contains("<|"), fill == null ? line : fill, half);
                g.setStroke(new BasicStroke(1f));
                zone(view, near(new java.awt.geom.Line2D.Double(a[0], a[1], b[0], b[1])), s, classOf(s, "TArrow"), 'o');
                return;
            }
            default -> {
                return;
            }
        }
        if (fill != null && !"polyline".equals(s.kind) || fill != null && s.opt().contains("F")) {
            g.setPaint(fillPaint(s, fill));
            g.fill(outline);
        }
        if ("box".equals(s.kind) && s.borderMode != 0 && s.borderSize > 0 && fill != null) {
            // TWbox: the bevel of its border mode, raised (1) or sunken (-1).
            final Rectangle r = outline.getBounds();
            for (int k = 0; k < Math.min(s.borderSize, Math.max(1, Math.min(r.width, r.height) / 4)); k++) {
                g.setColor(s.borderMode > 0 ? fill.brighter() : fill.darker().darker());
                g.drawLine(r.x + k, r.y + k, r.x + r.width - k, r.y + k);
                g.drawLine(r.x + k, r.y + k, r.x + k, r.y + r.height - k);
                g.setColor(s.borderMode > 0 ? fill.darker().darker() : fill.brighter());
                g.drawLine(r.x + k, r.y + r.height - k, r.x + r.width - k, r.y + r.height - k);
                g.drawLine(r.x + r.width - k, r.y + k, r.x + r.width - k, r.y + r.height - k);
            }
        }
        stroke(g, s, line);
        g.draw(outline);
        g.setStroke(new BasicStroke(1f));
        final java.awt.geom.Area hit = new java.awt.geom.Area(near(outline));
        if (fill != null) hit.add(new java.awt.geom.Area(outline));
        zone(view, hit, s, classOf(s, "TObject"), 'o');
    }

    private static void arrowHead(Graphics2D g, double[] from, double[] to, double size, boolean filled, Color color,
                                  double half) {
        final double angle = Math.atan2(to[1] - from[1], to[0] - from[0]);
        final java.awt.geom.Path2D.Double head = new java.awt.geom.Path2D.Double();
        head.moveTo(to[0], to[1]);
        head.lineTo(to[0] - size * Math.cos(angle - half), to[1] - size * Math.sin(angle - half));
        head.lineTo(to[0] - size * Math.cos(angle + half), to[1] - size * Math.sin(angle + half));
        head.closePath();
        g.setColor(color);
        if (filled) g.fill(head);
        else g.draw(head);
    }

    /**
     * A cloud of TPolyMarker3D points, a TPolyLine3D or a geometry, seen from
     * the pad's TView: a still preview of what Sphere's 3D space turns.
     */
    private static void space(Graphics2D g, Rectangle area, Pad pad) {
        final double lat = Math.toRadians(Double.isNaN(pad.viewLat) ? 30 : pad.viewLat);
        final double lon = Math.toRadians(Double.isNaN(pad.viewLon) ? 30 : pad.viewLon);
        double[] lo = pad.viewMin;
        double[] hi = pad.viewMax;
        if (lo == null || hi == null || lo.length < 3 || hi.length < 3) {
            lo = new double[]{Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
            hi = new double[]{-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
            for (Item i : pad.items) {
                final float[][] all = i instanceof RootScene.Cloud3D c ? new float[][]{c.p}
                    : i instanceof RootScene.Geometry geo ? geo.meshes.stream().map(m -> m.p).toArray(float[][]::new)
                    : new float[0][];
                for (float[] p : all) {
                    for (int k = 0; k + 2 < p.length; k += 3) {
                        for (int a = 0; a < 3; a++) {
                            lo[a] = Math.min(lo[a], p[k + a]);
                            hi[a] = Math.max(hi[a], p[k + a]);
                        }
                    }
                }
            }
            if (lo[0] > hi[0]) return;
        }
        final double[] c = {(lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2, (lo[2] + hi[2]) / 2};
        final double r = Math.max(1e-12, Math.sqrt((hi[0] - lo[0]) * (hi[0] - lo[0]) + (hi[1] - lo[1]) * (hi[1] - lo[1]) + (hi[2] - lo[2]) * (hi[2] - lo[2])));
        final double scale = 0.85 * Math.min(area.width, area.height) / r;
        final java.awt.Shape clipWas = g.getClip();
        g.clipRect(area.x, area.y, area.width, area.height);
        final double cl = Math.cos(lon);
        final double sl = Math.sin(lon);
        final double ct = Math.cos(lat);
        final double st = Math.sin(lat);
        for (Item i : pad.items) {
            if (i instanceof RootScene.Cloud3D cloud) {
                final Color color = cloud.isLine() ? ink(cloud.line)
                    : ink(cloud.marker);
                g.setColor(color);
                double px0 = 0;
                double py0 = 0;
                for (int k = 0; k + 2 < cloud.p.length; k += 3) {
                    final double x = cloud.p[k] - c[0];
                    final double y = cloud.p[k + 1] - c[1];
                    final double z = cloud.p[k + 2] - c[2];
                    final double u = -x * sl + y * cl;
                    final double v = -(x * cl + y * sl) * st + z * ct;
                    final double sx = area.getCenterX() + u * scale;
                    final double sy = area.getCenterY() - v * scale;
                    if (cloud.isLine() && k > 0) g.draw(new java.awt.geom.Line2D.Double(px0, py0, sx, sy));
                    else if (!cloud.isLine()) g.fillOval((int) sx - 1, (int) sy - 1, 3, 3);
                    px0 = sx;
                    py0 = sy;
                }
            } else if (i instanceof RootScene.Geometry geo) {
                for (RootScene.GeoMesh m : geo.meshes) {
                    if (!m.visible) continue;
                    g.setColor(translucent(m.color, (int) Math.round(120 * (1 - m.transparency / 100.0))));
                    int k = 0;
                    while (k < m.pol.length) {
                        final int n = m.pol[k];
                        final java.awt.geom.Path2D.Double path = new java.awt.geom.Path2D.Double();
                        for (int j = 0; j < n && k + 1 + j < m.pol.length; j++) {
                            final int v3 = 3 * m.pol[k + 1 + j];
                            if (v3 + 2 >= m.p.length) continue;
                            final double x = m.p[v3] - c[0];
                            final double y = m.p[v3 + 1] - c[1];
                            final double z = m.p[v3 + 2] - c[2];
                            final double u = -x * sl + y * cl;
                            final double v = -(x * cl + y * sl) * st + z * ct;
                            if (j == 0) path.moveTo(area.getCenterX() + u * scale, area.getCenterY() - v * scale);
                            else path.lineTo(area.getCenterX() + u * scale, area.getCenterY() - v * scale);
                        }
                        path.closePath();
                        g.draw(path);
                        k += n + 1;
                    }
                }
            }
        }
        g.setColor(palette.getCanvasSelection());
        g.setFont(new Font(Font.SANS_SERIF, Font.ITALIC, 11));
        g.drawString("3D: open in Sphere's 3D space to turn it", area.x + 6, area.y + area.height - 6);
        g.setClip(clipWas);
    }

    private static int ndcX(Rectangle area, double x) {
        return area.x + (int) Math.round(x * area.width);
    }

    private static int ndcY(Rectangle area, double y) {
        return area.y + area.height - (int) Math.round(y * area.height);
    }

    /**
     * A TPave and what derives from it: its border and the shadow ROOT draws
     * as a thicker border on the bottom right (in its shadow color), round
     * corners when a corner radius is set, the label of a TPaveText on its
     * top edge, and its lines: a legend's in NColumns columns under its
     * header, a pave text's in its font and alignment, inside its margin.
     */
    private static void pave(Graphics2D g, Rectangle area, View view, Pave p) {
        final int x1 = ndcX(area, Math.min(p.x1, p.x2));
        final int x2 = ndcX(area, Math.max(p.x1, p.x2));
        final int y1 = ndcY(area, Math.max(p.y1, p.y2));
        final int y2 = ndcY(area, Math.min(p.y1, p.y2));
        final int w = Math.max(1, x2 - x1);
        final int h = Math.max(1, y2 - y1);
        // TPave::PaintPave rounds the corners only for the option "arc".
        final boolean rounded = p.option != null && p.option.toLowerCase(Locale.ROOT).contains("arc");
        final int arc = rounded ? (int) Math.round(Math.max(0, p.cornerRadius) * h * 2) : 0;
        final java.awt.Shape box = arc > 0 ? new java.awt.geom.RoundRectangle2D.Double(x1, y1, w, h, arc, arc)
            : new Rectangle(x1, y1, w, h);
        final Color ground = p.fill == null ? palette.getCanvasBoxFill() : paper(p.fill);
        if (p.border > 1) {
            g.setColor(p.shadowColor != null ? ink(p.shadowColor) : p.line == null ? palette.getCanvasBoxBorder() : ink(p.line));
            g.fill(AffineTransform.getTranslateInstance(p.border, p.border).createTransformedShape(box));
        }
        if (p.hasFill() || p.fill != null) {
            g.setPaint(fillPaint(p, ground));
            if (p.fillStyle != 0) g.fill(box);
        }
        if (p.border > 0) {
            g.setColor(p.line == null ? palette.getCanvasBoxBorder() : ink(p.line));
            g.draw(box);
        }
        zone(view, box, p, classOf(p, p.isLegend() ? "TLegend" : p.isTitle() ? "TPaveText" : "TPaveText"), 'p');
        if (p.label != null && !p.label.isBlank()) {
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(8, h / 6)));
            final FontMetrics lm = g.getFontMetrics();
            final int lw = lm.stringWidth(p.label) + 8;
            final int lx = x1 + (w - lw) / 2;
            final int ly = y1 - lm.getHeight() / 2;
            g.setColor(ground);
            g.fillRect(lx, ly, lw, lm.getHeight());
            g.setColor(p.line == null ? palette.getCanvasBoxBorder() : ink(p.line));
            g.drawRect(lx, ly, lw, lm.getHeight());
            g.setColor(inkOn(ground));
            g.drawString(p.label, lx + 4, ly + lm.getAscent());
        }
        if (p.isLabel()) {
            paveLabel(g, p, x1, y1, w, h, ground);
            return;
        }
        if (!p.isLegend()) {
            paveText(g, area, p, x1, y1, w, h, ground);
            return;
        }
        final boolean header = p.header != null && !p.header.isBlank();
        final int rows = (int) Math.ceil(p.lines.size() / (double) Math.max(1, p.nColumns)) + (header ? 1 : 0);
        if (rows == 0) return;
        final int lineH = h / rows;
        // A size of the author's is ROOT's, though never taller than the legend itself.
        final int fontSize = p.textSize > 0
            ? Math.max(6, Math.min(Math.max(6, h), Math.round(RootFonts.pixels(p.textFont, p.textSize, area.width, area.height))))
            : Math.max(8, Math.min(16, (int) (lineH * 0.7)));
        g.setFont(RootFonts.font(p.textFont, fontSize));
        final FontMetrics fm = g.getFontMetrics();
        int row = 0;
        if (header) {
            final String s = RootLatex.plain(p.header);
            final int y = y1 + (lineH + fm.getAscent()) / 2 - 2;
            final String ho = p.headerOption == null ? "" : p.headerOption.toUpperCase(Locale.ROOT);
            final int hx = ho.contains("C") ? x1 + (w - fm.stringWidth(s)) / 2
                : ho.contains("R") ? x2 - 4 - fm.stringWidth(s) : x1 + 6;
            g.setColor(inkOn(ground));
            g.drawString(s, hx, y);
            row = 1;
        }
        final int cols = Math.max(1, p.nColumns);
        final int colW = w / cols;
        // The legend's margin is the share of each column given to the symbol, 0.25 by ROOT's default.
        final double share = p.margin > 0 && p.margin < 1 && p.margin != 0.05 ? p.margin : 0.25;
        final int sample = Math.max(12, Math.min((int) Math.round(colW * share), 60));
        for (int k = 0; k < p.lines.size(); k++) {
            final Entry e = p.lines.get(k);
            final int r = row + k / cols;
            final int cx = x1 + (k % cols) * colW;
            final int y = y1 + lineH * r + (lineH + fm.getAscent()) / 2 - 2;
            legendSample(g, e, cx + 6, y - fm.getAscent() / 2, sample - 8, Math.max(6, lineH - 6));
            g.setColor(inkOn(ground));
            g.drawString(RootLatex.plain(e.text), cx + sample + 2, y);
        }
    }

    /**
     * TPaveLabel::Paint: the size is a fraction of the label's own height, not
     * of the pad's; 0 or 0.99 asks for the text that fills that height,
     * narrowed to 99 % of the width. A precision 3 font gives pixels. Read as
     * a fraction of the pad, 0.99 made letters as tall as the whole canvas.
     */
    private static void paveLabel(Graphics2D g, Pave p, int x1, int y1, int w, int h, Color ground) {
        if (p.lines.isEmpty()) return;
        final Entry e = p.lines.get(0);
        final String s = RootLatex.plain(e.text);
        if (s.isBlank()) return;
        float size;
        if (p.textFont % 10 == 3) {
            size = RootFonts.pixels(p.textFont, p.textSize, w, h);
        } else {
            final boolean fit = p.textSize == 0 || Math.abs(p.textSize - 0.99) < 0.001;
            size = (float) ((p.textSize == 0 ? 0.99 : p.textSize) * h);
            if (fit) {
                // ROOT settles on the height the glyphs take at that size, then narrows to the width.
                final double glyphs = extent(g, RootFonts.font(p.textFont, size), s).getHeight();
                if (glyphs > 0) size = (float) glyphs;
                for (int k = 0; k < 4; k++) {
                    final double width = extent(g, RootFonts.font(p.textFont, size), s).getMaxX();
                    if (width <= 0.99 * w) break;
                    size *= (float) (0.99 * w / width);
                }
            }
        }
        g.setFont(RootFonts.font(p.textFont, Math.max(6f, Math.min(size, h))));
        final FontMetrics fm = g.getFontMetrics();
        final int horizontal = p.textAlign / 10;
        final int vertical = p.textAlign % 10;
        final int sw = fm.stringWidth(s);
        final double x = horizontal == 1 ? x1 + 0.02 * w : horizontal == 3 ? x1 + 0.98 * w - sw : x1 + (w - sw) / 2.0;
        final double y = vertical == 1 ? y1 + 0.98 * h - fm.getDescent()
            : vertical == 3 ? y1 + 0.02 * h + fm.getAscent() : y1 + (h + fm.getAscent() - fm.getDescent()) / 2.0;
        g.setColor(text(e.color, ground));
        g.drawString(s, (float) x, (float) y);
    }

    /** What a text's glyphs cover, from its origin: TLatex::GetTextExtent's box, slanted letters included. */
    private static java.awt.geom.Rectangle2D extent(Graphics2D g, Font font, String s) {
        final java.awt.geom.Rectangle2D ink = font.createGlyphVector(g.getFontRenderContext(), s).getVisualBounds();
        final double advance = g.getFontMetrics(font).stringWidth(s);
        return new java.awt.geom.Rectangle2D.Double(0, ink.getY(), Math.max(advance, ink.getMaxX()), ink.getHeight());
    }

    /**
     * TPaveText::PaintPrimitives: every line, separators too, has an equal
     * share of the height; the texts take theirs in turn from the top, and a
     * separator crosses the pave at the height of the text before it. Without
     * a size of its own the text is 0.85 of a share, narrowed until the
     * longest line fits 92 % of the width; a line may carry its own font,
     * size and alignment.
     */
    private static void paveText(Graphics2D g, Rectangle area, Pave p, int x1, int y1, int w, int h, Color ground) {
        final int n = p.lines.size();
        if (n == 0) return;
        final double share = h / (double) n;
        float size;
        if (p.textSize > 0) {
            size = RootFonts.pixels(p.textFont, p.textSize, area.width, area.height);
        } else {
            size = (float) (0.85 * share / area.height * Math.min(area.width, area.height));
            final FontMetrics auto = g.getFontMetrics(RootFonts.font(p.textFont, size));
            double longest = 0;
            for (Entry e : p.lines) {
                if (!e.separator && e.size == 0) longest = Math.max(longest, auto.stringWidth(RootLatex.plain(e.text)));
            }
            if (longest > 0.92 * w) size *= (float) (0.92 * w / longest);
        }
        final int margin = (int) Math.round(Math.max(0, p.margin) * w);
        double center = y1 - share / 2;
        for (Entry e : p.lines) {
            if (e.separator) {
                final int ly = (int) Math.round(Math.max(y1, center));
                g.setColor(text(null, ground));
                g.drawLine(x1, ly, x1 + w, ly);
                continue;
            }
            center += share;
            final int font = e.font > 0 ? e.font : p.textFont;
            final float px = e.size > 0 ? RootFonts.pixels(font, e.size, area.width, area.height) : size;
            g.setFont(RootFonts.font(font, Math.max(6f, Math.min(px, h))));
            final FontMetrics em = g.getFontMetrics();
            final String s = RootLatex.plain(e.text);
            final int align = e.align > 0 ? e.align : p.textAlign;
            final int horizontal = align / 10;
            final int vertical = align % 10;
            final int sw = em.stringWidth(s);
            final int x = horizontal == 1 ? x1 + margin : horizontal == 3 ? x1 + w - margin - sw : x1 + (w - sw) / 2;
            final double y = vertical == 1 ? center : vertical == 3 ? center + em.getAscent()
                : center + (em.getAscent() - em.getDescent()) / 2.0;
            g.setColor(text(e.color, ground));
            g.drawString(s, x, (float) y);
        }
    }

    private static void legendSample(Graphics2D g, Entry e, int x, int yMid, int w, int h) {
        final String o = e.option == null ? "" : e.option.toLowerCase(Locale.ROOT);
        if (o.contains("f") && e.fill != null && e.fillStyle > 0) {
            final Item probe = new RootScene.Other();
            probe.fill = e.fill;
            probe.fillStyle = e.fillStyle;
            g.setPaint(fillPaint(probe, paper(e.fill)));
            g.fillRect(x, yMid - h / 2, w, h);
        }
        if (o.contains("l") || o.contains("e")) {
            g.setColor(ink(e.line));
            g.setStroke(lineStroke(e.lineStyle, Math.max(1.5, e.lineWidth)));
            g.drawLine(x, yMid, x + w, yMid);
            if (o.contains("e")) g.drawLine(x + w / 2, yMid - h / 2, x + w / 2, yMid + h / 2);
            g.setStroke(new BasicStroke(1f));
        }
        if (o.contains("p")) marker(g, e.markerStyle, 1, ink(e.marker), x + w / 2, yMid);
    }

    private static void text(Graphics2D g, Rectangle area, Pad pad, View view, Text t) {
        final int x;
        final int y;
        if (t.ndc || view.mode == Mode.THREE_D || view.mode == Mode.EMPTY && !pad.hasUserRange()) {
            x = ndcX(area, t.x);
            y = ndcY(area, t.y);
        } else {
            final double[] q = at(area, pad, view, false, t.x, t.y);
            x = (int) Math.round(q[0]);
            y = (int) Math.round(q[1]);
        }
        final String s = RootLatex.plain(t.text);
        g.setFont(RootFonts.font(t.font, Math.max(8f,
            RootFonts.pixels(t.font, t.size, area.width, area.height) * (t.font % 10 == 3 ? 1f : 0.8f))));
        g.setColor(text(t.color, groundUnder(area, pad, view, t, x, y)));
        final FontMetrics fm = g.getFontMetrics();
        final int horizontal = t.align / 10;
        final int vertical = t.align % 10;
        final int dx = horizontal == 2 ? -fm.stringWidth(s) / 2 : horizontal == 3 ? -fm.stringWidth(s) : 0;
        final int dy = vertical == 2 ? fm.getAscent() / 2 : vertical == 3 ? fm.getAscent() : 0;
        final AffineTransform saved = g.getTransform();
        if (t.angle != 0) g.rotate(-Math.toRadians(t.angle), x, y);
        g.drawString(s, x + dx, y + dy);
        final java.awt.Shape where = g.getTransform().createTransformedShape(
            new Rectangle(x + dx - 2, y + dy - fm.getAscent() - 2, fm.stringWidth(s) + 4, fm.getHeight() + 4));
        g.setTransform(saved);
        try {
            zone(view, saved.createInverse().createTransformedShape(where), t, classOf(t, "TLatex"), 'o');
        } catch (java.awt.geom.NoninvertibleTransformException e) {
            zone(view, where, t, classOf(t, "TLatex"), 'o');
        }
    }

    /**
     * The ground under a point of the pad: the fill of the last filled pave or
     * box drawn there before the item, else the pad's. A diagram's black text
     * sits on its light boxes, where the theme's light ink would not read.
     */
    private static Color groundUnder(Rectangle area, Pad pad, View view, Item upTo, double x, double y) {
        Color under = ground;
        for (Item i : pad.items) {
            if (i == upTo) break;
            java.awt.geom.Rectangle2D r = null;
            if (i instanceof Pave p && p.fillStyle != 0 && !p.isLegend()) {
                r = new java.awt.geom.Rectangle2D.Double(ndcX(area, Math.min(p.x1, p.x2)), ndcY(area, Math.max(p.y1, p.y2)),
                    Math.abs(ndcX(area, p.x2) - ndcX(area, p.x1)), Math.abs(ndcY(area, p.y2) - ndcY(area, p.y1)));
                if (r.contains(x, y)) under = p.fill == null ? palette.getCanvasBoxFill() : paper(p.fill);
            } else if (i instanceof RootScene.Shape b && "box".equals(b.kind) && b.hasFill()) {
                final double[] a = at(area, pad, view, b.ndc, b.x1, b.y1);
                final double[] c = at(area, pad, view, b.ndc, b.x2, b.y2);
                r = new java.awt.geom.Rectangle2D.Double(Math.min(a[0], c[0]), Math.min(a[1], c[1]),
                    Math.abs(c[0] - a[0]), Math.abs(c[1] - a[1]));
                if (r.contains(x, y)) under = paper(b.fill);
            }
        }
        return under;
    }

    private static void segment(Graphics2D g, Rectangle area, Pad pad, View view, Segment s) {
        stroke(g, s, ink(s.line));
        final java.awt.geom.Line2D line;
        if (!s.ndc && view.mode == Mode.EMPTY && pad.hasUserRange()) {
            final double[] a = at(area, pad, view, false, s.x1, s.y1);
            final double[] b = at(area, pad, view, false, s.x2, s.y2);
            line = new java.awt.geom.Line2D.Double(a[0], a[1], b[0], b[1]);
        } else if (s.ndc || view.mode != Mode.ONE_D && view.mode != Mode.FLAT) {
            line = new java.awt.geom.Line2D.Double(ndcX(area, s.x1), ndcY(area, s.y1), ndcX(area, s.x2), ndcY(area, s.y2));
        } else {
            line = new java.awt.geom.Line2D.Double(px(view, s.x1), py(view, s.y1), px(view, s.x2), py(view, s.y2));
        }
        g.draw(line);
        g.setStroke(new BasicStroke(1f));
        zone(view, near(line), s, classOf(s, "TLine"), 'o');
    }

    /* ------------------------------------------------------------------ */
    /* Strokes, fills, markers                                             */
    /* ------------------------------------------------------------------ */

    /** ROOT's line styles 1 to 10, as gStyle's default line style strings give them, in pixels. */
    static final float[][] LINE_STYLES = {
        null, null, {12, 12}, {3, 12}, {12, 15, 3, 15}, {20, 12, 3, 12, 3, 12}, {20, 12, 3, 12, 3, 12, 3, 12},
        {20, 20}, {20, 12, 3, 12, 3, 12}, {60, 20}, {60, 30, 3, 30}};

    static BasicStroke lineStroke(int style, double width) {
        final float w = (float) Math.max(1, width);
        final float[] dash = style >= 2 && style < LINE_STYLES.length ? LINE_STYLES[style] : null;
        if (dash == null) return new BasicStroke(w, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND);
        final float[] scaled = new float[dash.length];
        for (int i = 0; i < dash.length; i++) scaled[i] = dash[i] * 0.5f * Math.max(1, w * 0.75f);
        return new BasicStroke(w, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f, scaled, 0f);
    }

    static void stroke(Graphics2D g, Item item, Color color) {
        g.setColor(color);
        g.setStroke(lineStroke(item.lineStyle, item.lineWidth));
    }

    /** A fill style of ROOT: 1001 is solid, the 3000s are hatches, shown here as a lighter wash. */
    static Color fillColor(Item item) {
        final Color c = item.fill == null ? palette.getCanvasFillDefault() : paper(item.fill);
        if (item.fillStyle >= 3000 && item.fillStyle < 4000) return translucent(c, 110);
        if (item.fillStyle > 4000 && item.fillStyle < 4100) return translucent(c, (int) (255 * (item.fillStyle - 4000) / 100.0));
        return c;
    }

    /**
     * A fill as ROOT paints it: solid (1001), hollow (0), a hatch of the 3000s,
     * or 4000 to 4100 for a transparency of 0 to 100 percent. The hatches are
     * those of TAttFill: 3001 to 3025 its predefined patterns, 3ijk (3100 and
     * over) lines i half-millimeters apart at the angles j and k.
     */
    static java.awt.Paint fillPaint(Item item, Color base) {
        final Color c = base == null ? fillColor(item) : base;
        final int fs = item.fillStyle;
        if (fs > 4000 && fs <= 4100) return translucent(c, (int) Math.round(255 * (fs - 4000) / 100.0));
        if (fs < 3000 || fs >= 4000) return c;
        return hatch(fs, c);
    }

    static java.awt.Paint fillPaint(Item item) {
        return fillPaint(item, null);
    }

    private static final java.util.Map<String, java.awt.TexturePaint> HATCHES = new java.util.concurrent.ConcurrentHashMap<>();

    private static java.awt.TexturePaint hatch(int style, Color c) {
        return HATCHES.computeIfAbsent(style + "/" + c.getRGB(), k -> {
            final int size = 16;
            final java.awt.image.BufferedImage tile = new java.awt.image.BufferedImage(size, size,
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
            final Graphics2D t = tile.createGraphics();
            t.setColor(c);
            t.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            final int i;
            final int j;
            final int kk;
            if (style >= 3100) {
                i = style / 100 % 10;
                j = style / 10 % 10;
                kk = style % 10;
            } else {
                // The predefined patterns, as near as lines and dots make them.
                final int[][] pre = {{0, 0, 0}, {-1, 0, 0}, {-2, 0, 0}, {-3, 0, 0}, {2, 4, 5}, {2, 5, 4}, {2, 9, 5},
                    {2, 0, 5}, {1, 4, 4}, {-4, 0, 0}, {-5, 0, 0}, {-6, 0, 0}, {-7, 0, 0}, {2, 4, 4}, {-8, 0, 0},
                    {-9, 0, 0}, {3, 4, 4}, {1, 4, 5}, {1, 5, 4}, {-10, 0, 0}, {-11, 0, 0}, {-12, 0, 0}, {-13, 0, 0},
                    {-14, 0, 0}, {-15, 0, 0}, {-16, 0, 0}};
                final int[] q = pre[Math.max(0, Math.min(pre.length - 1, style - 3000))];
                i = q[0];
                j = q[1];
                kk = q[2];
            }
            if (i < 0) {
                // Dots, denser for the low numbers, and the decorative patterns as grids of dots.
                final int step = switch (-i) {
                    case 1 -> 2;
                    case 2 -> 4;
                    case 3 -> 8;
                    default -> 4 + (-i % 4);
                };
                for (int y = 0; y < size; y += step) {
                    for (int x = (y / step % 2) * step / 2; x < size; x += step) t.fillRect(x, y, 1, 1);
                }
            } else {
                final int gap = Math.max(3, i * 2 + 2);
                t.setStroke(new BasicStroke(1f));
                for (int set = 0; set < 2; set++) {
                    final int code = set == 0 ? j : kk;
                    if (code == 5) continue;
                    final double deg = set == 0 ? new double[]{0, 10, 20, 30, 45, 0, 60, 70, 80, 90}[code]
                        : new double[]{180, 170, 160, 150, 135, 0, 120, 110, 100, 90}[code];
                    final double rad = Math.toRadians(deg);
                    final double dx = Math.cos(rad);
                    final double dy = -Math.sin(rad);
                    for (int off = -size * 3; off < size * 3; off += gap) {
                        final double nx = -dy * off;
                        final double ny = dx * off;
                        t.draw(new Line2D.Double(size / 2.0 + nx - dx * size * 2, size / 2.0 + ny - dy * size * 2,
                            size / 2.0 + nx + dx * size * 2, size / 2.0 + ny + dy * size * 2));
                    }
                }
            }
            t.dispose();
            return new java.awt.TexturePaint(tile, new Rectangle(0, 0, size, size));
        });
    }

    static Color translucent(Color c, int alpha) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), Math.max(0, Math.min(255, alpha)));
    }

    /** ROOT's marker styles: 1 a dot, 2 +, 3 *, 4 o, 5 x, 20 to 34 the filled and open shapes. */
    static void marker(Graphics2D g, int style, double size, Color color, double x, double y) {
        g.setColor(color);
        final double s = Math.max(2, 8 * size) / 2;
        final Stroke saved = new Stroke(g);
        g.setStroke(new BasicStroke(1f));
        switch (style) {
            case 1, 6 -> g.fill(new Rectangle2D.Double(x - 0.5, y - 0.5, 1.5, 1.5));
            case 7 -> g.fill(new Rectangle2D.Double(x - 1.5, y - 1.5, 3, 3));
            case 2, 28 -> {
                g.draw(new Line2D.Double(x - s, y, x + s, y));
                g.draw(new Line2D.Double(x, y - s, x, y + s));
            }
            case 3, 31 -> {
                g.draw(new Line2D.Double(x - s, y, x + s, y));
                g.draw(new Line2D.Double(x, y - s, x, y + s));
                g.draw(new Line2D.Double(x - s * 0.7, y - s * 0.7, x + s * 0.7, y + s * 0.7));
                g.draw(new Line2D.Double(x - s * 0.7, y + s * 0.7, x + s * 0.7, y - s * 0.7));
            }
            case 5 -> {
                g.draw(new Line2D.Double(x - s * 0.8, y - s * 0.8, x + s * 0.8, y + s * 0.8));
                g.draw(new Line2D.Double(x - s * 0.8, y + s * 0.8, x + s * 0.8, y - s * 0.8));
            }
            case 4, 24 -> g.draw(new Ellipse2D.Double(x - s, y - s, 2 * s, 2 * s));
            case 8, 20 -> g.fill(new Ellipse2D.Double(x - s, y - s, 2 * s, 2 * s));
            case 21 -> g.fill(new Rectangle2D.Double(x - s, y - s, 2 * s, 2 * s));
            case 25 -> g.draw(new Rectangle2D.Double(x - s, y - s, 2 * s, 2 * s));
            case 22, 26 -> triangle(g, x, y, s, true, style == 22);
            case 23, 32 -> triangle(g, x, y, s, false, style == 23);
            case 27, 33 -> {
                final Path2D d = new Path2D.Double();
                d.moveTo(x, y - s);
                d.lineTo(x + s * 0.7, y);
                d.lineTo(x, y + s);
                d.lineTo(x - s * 0.7, y);
                d.closePath();
                if (style == 33) g.fill(d);
                else g.draw(d);
            }
            case 29, 30 -> {
                final Path2D star = new Path2D.Double();
                for (int k = 0; k < 10; k++) {
                    final double r = k % 2 == 0 ? s : s * 0.45;
                    final double a = -Math.PI / 2 + k * Math.PI / 5;
                    if (k == 0) star.moveTo(x + r * Math.cos(a), y + r * Math.sin(a));
                    else star.lineTo(x + r * Math.cos(a), y + r * Math.sin(a));
                }
                star.closePath();
                if (style == 29) g.fill(star);
                else g.draw(star);
            }
            default -> g.fill(new Ellipse2D.Double(x - s, y - s, 2 * s, 2 * s));
        }
        saved.restore(g);
    }

    private static void triangle(Graphics2D g, double x, double y, double s, boolean up, boolean filled) {
        final Path2D t = new Path2D.Double();
        final double d = up ? -1 : 1;
        t.moveTo(x, y + d * s);
        t.lineTo(x + s, y - d * s);
        t.lineTo(x - s, y - d * s);
        t.closePath();
        if (filled) g.fill(t);
        else g.draw(t);
    }

    /** Keeps a stroke to put back. */
    private static final class Stroke {
        private final java.awt.Stroke stroke;

        Stroke(Graphics2D g) {
            this.stroke = g.getStroke();
        }

        void restore(Graphics2D g) {
            g.setStroke(stroke);
        }
    }
}
