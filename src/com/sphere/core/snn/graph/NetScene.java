package com.sphere.core.snn.graph;

import com.sphere.core.snn.Snn;
import com.sphere.core.snn.SnnBrain;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.CubicCurve2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.awt.geom.QuadCurve2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * A drawing of the network as a list of shapes and words, in the order they are painted: the window paints the list,
 * a file is the list written as SVG or painted on an image. Every color and size is decided here, once.
 *
 * <p>Colors that measure (PageRank, betweenness, k-core) run along viridis, a scale the eye reads in order and that
 * survives color blindness and grayscale; health runs from red through amber to green, a Beta posterior's mean; the
 * text on a filled neuron takes whichever ink contrasts most with its fill (WCAG luminance). A disc's area, not its
 * radius, grows with what it measures, the way the eye reads size.
 */
final class NetScene {

    private NetScene() {
    }

    static final int START = 0;
    static final int MIDDLE = 1;
    static final int END = 2;

    /** A shape filled and stroked, or a word; with the neuron or synapse it belongs to (an SVG group, a tooltip). */
    static final class Item {
        Shape shape;
        Color fill;
        Color stroke;
        float width = 1;
        float[] dash;
        boolean butt;
        /** A stroke whose color runs from one end to the other. */
        Point2D.Double g1;
        Point2D.Double g2;
        Color c1;
        Color c2;
        String text;
        Font font;
        /** A word's anchor, on its baseline, and its turn about that point (radians). */
        double x;
        double y;
        double angle;
        /** How far the baseline sits from the anchor, across the word (a word along a ray, centered on it). */
        double shift;
        int anchor;
        Color ink;
        String node;
        String edge;

        static Item fill(Shape s, Color c) {
            final Item i = new Item();
            i.shape = s;
            i.fill = c;
            return i;
        }

        static Item line(Shape s, Color c, float width) {
            final Item i = new Item();
            i.shape = s;
            i.stroke = c;
            i.width = width;
            return i;
        }

        static Item word(String text, Font f, double x, double y, int anchor, Color ink) {
            final Item i = new Item();
            i.text = text;
            i.font = f;
            i.x = x;
            i.y = y;
            i.anchor = anchor;
            i.ink = ink;
            return i;
        }

        Item of(String neuron) {
            node = neuron;
            return this;
        }

        Item along(String synapse) {
            edge = synapse;
            return this;
        }
    }

    /** What changes from one frame to the next: the mouse, what is lit, the spikes, the flow's clock. */
    static final class State {
        String hover;
        String selected;
        Set<String> litNodes = Set.of();
        Set<String> litArcs = Set.of();
        Set<String> meeting = Set.of();
        Map<String, Float> glow = Map.of();
        /** Seconds since the flow started; negative: no flow drawn. */
        double phase = -1;

        State quiet() {
            final State s = new State();
            s.selected = selected;
            s.litNodes = litNodes;
            s.litArcs = litArcs;
            s.meeting = meeting;
            s.glow = glow;
            return s;
        }
    }

    /** The list, where each neuron and synapse is (to hit them), what each says, and the extent of it all. */
    static final class Scene {
        final List<Item> items = new ArrayList<>();
        /** The legend, in its own coordinates from its top left corner; drawn over the top right of the view. */
        final List<Item> overlay = new ArrayList<>();
        double overlayW;
        double overlayH;
        final Map<String, Shape> nodes = new LinkedHashMap<>();
        final Map<String, String> nodeTips = new HashMap<>();
        final Map<String, Shape> edges = new LinkedHashMap<>();
        final Map<String, String> edgeTips = new HashMap<>();
        Rectangle2D bounds = new Rectangle2D.Double();
        Color background;
    }

    /** The colors of a theme (the brain window's, after Creo's). */
    record Palette(boolean dark, Color panel, Color text, Color dim, Color line, Color chip, Color accent, Color selected,
                   Color preselected, Color error, Color amber, Color both, Color glow) {

        static Palette of(boolean dark) {
            return dark
                ? new Palette(true, new Color(0x2E3136), new Color(0xE4E7EB), new Color(0x9AA3AD), new Color(0x464B52),
                    new Color(30, 32, 36, 238), new Color(0x4C9BEA), new Color(0x2ECC40), new Color(0x22A9E6), new Color(0xFF5A5A),
                    new Color(0xF5B700), new Color(0xA58BEA), new Color(0xFFB300))
                : new Palette(false, new Color(0xFFFFFF), new Color(0x1E2329), new Color(0x66707C), new Color(0xC8CED6),
                    new Color(255, 255, 255, 240), new Color(0x2C7BD6), new Color(0x18B418), new Color(0x22A9E6), new Color(0xD93636),
                    new Color(0xE0A100), new Color(0x8E6FD6), new Color(0xFFB300));
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Colors
    // ------------------------------------------------------------------------------------------------------------------

    private static final int[] REGION_LIGHT = {0xCFE2F3, 0xD9EAD3, 0xFFF2CC, 0xF4CCCC, 0xD9D2E9, 0xFCE5CD, 0xD0E0E3, 0xEAD1DC, 0xE6E6E6, 0xC9DAF8};
    private static final int[] REGION_DARK = {0x2F4A66, 0x35553A, 0x5E5330, 0x5E3434, 0x463E5E, 0x5E4632, 0x2F5157, 0x553A48, 0x45484D, 0x34466A};
    private static final int[] REGION_STRONG = {0x3D85C6, 0x6AA84F, 0xD4A20F, 0xCC4125, 0x8E7CC3, 0xE69138, 0x45818E, 0xA64D79, 0x8C8C8C, 0x6D9EEB};
    /** viridis at 0, 1/8 ... 1 (matplotlib's), read between by straight lines. */
    private static final int[] VIRIDIS = {0x440154, 0x472C7A, 0x3B518B, 0x2C718E, 0x21908D, 0x27AD81, 0x5CC863, 0xAADC32, 0xFDE725};

    /** A region's tint (the boxes' fill, the bubbles'). */
    static Color region(int k, boolean dark) {
        return new Color((dark ? REGION_DARK : REGION_LIGHT)[Math.floorMod(k, REGION_LIGHT.length)]);
    }

    /** A region's own color, strong enough for a dot, an arc, a bundle. */
    static Color regionStrong(int k) {
        return new Color(REGION_STRONG[Math.floorMod(k, REGION_STRONG.length)]);
    }

    static Color domain(String d) {
        return switch (d) {
            case "generator" -> new Color(0xE0533D);
            case "pdf" -> new Color(0xE8973E);
            case "event" -> new Color(0xD4B43C);
            case "simulation" -> new Color(0x8D6E63);
            case "jets" -> new Color(0x2C7BD6);
            case "io" -> new Color(0x2E9E44);
            case "analysis" -> new Color(0x26A6A6);
            case "ml" -> new Color(0x9B59B6);
            case "statistics" -> new Color(0xD6457A);
            case "loops" -> new Color(0x7F8C8D);
            case "sphere" -> new Color(0x5D6D7E);
            default -> new Color(0x95A5A6);
        };
    }

    static Color viridis(double t) {
        final double x = Math.max(0, Math.min(1, t)) * (VIRIDIS.length - 1);
        final int i = Math.min(VIRIDIS.length - 2, (int) Math.floor(x));
        return mix(new Color(VIRIDIS[i]), new Color(VIRIDIS[i + 1]), x - i);
    }

    /** Failing (red) through uncertain (amber) to healthy (green). */
    static Color health(double p) {
        final double t = Math.max(0, Math.min(1, p));
        return t < 0.5 ? mix(new Color(0xD93636), new Color(0xE8A33E), t / 0.5) : mix(new Color(0xE8A33E), new Color(0x2E9E44), (t - 0.5) / 0.5);
    }

    static Color mix(Color a, Color b, double t) {
        final double u = Math.max(0, Math.min(1, t));
        return new Color((int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * u),
            (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * u),
            (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * u),
            (int) Math.round(a.getAlpha() + (b.getAlpha() - a.getAlpha()) * u));
    }

    static Color alpha(Color c, double a) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) Math.round(Math.max(0, Math.min(1, a)) * c.getAlpha()));
    }

    /** WCAG relative luminance. */
    static double luminance(Color c) {
        final double[] v = {c.getRed() / 255.0, c.getGreen() / 255.0, c.getBlue() / 255.0};
        for (int i = 0; i < 3; i++) {
            v[i] = v[i] <= 0.03928 ? v[i] / 12.92 : Math.pow((v[i] + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2];
    }

    static double contrast(Color a, Color b) {
        final double la = luminance(a) + 0.05;
        final double lb = luminance(b) + 0.05;
        return Math.max(la, lb) / Math.min(la, lb);
    }

    private static final Color INK_DARK = new Color(0x1E2329);
    private static final Color INK_LIGHT = new Color(0xF4F6F8);

    /** The ink that reads best on a fill. */
    static Color inkOn(Color fill) {
        return contrast(fill, INK_DARK) >= contrast(fill, INK_LIGHT) ? INK_DARK : INK_LIGHT;
    }

    private static final Color PLATFORM_WINDOWS = new Color(0x2C7BD6);
    private static final Color PLATFORM_LINUX = new Color(0xE8973E);
    private static final Color PLATFORM_MAC = new Color(0x8E6FD6);
    private static final Color PLATFORM_SEVERAL = new Color(0x2E9E44);
    private static final Color PLATFORM_SPHERE = new Color(0x5D6D7E);
    private static final Color UNKNOWN = new Color(0x95A5A6);

    private static String platformOf(SnnBrain.Net net, String v) {
        final Set<String> p = new java.util.TreeSet<>();
        for (String side : net.sides(v)) {
            p.add(Snn.platform(side));
        }
        if (p.size() > 1) {
            return "several platforms";
        }
        if (p.isEmpty()) {
            return net.held(v) ? "Sphere's own" : "none";
        }
        return p.iterator().next();
    }

    private static Color platformColor(String kind) {
        return switch (kind) {
            case "Windows" -> PLATFORM_WINDOWS;
            case "Linux" -> PLATFORM_LINUX;
            case "MacOS" -> PLATFORM_MAC;
            case "several platforms" -> PLATFORM_SEVERAL;
            case "Sphere's own" -> PLATFORM_SPHERE;
            default -> UNKNOWN;
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Measuring words
    // ------------------------------------------------------------------------------------------------------------------

    private static final FontRenderContext FRC = new FontRenderContext(null, true, true);

    static double width(Font f, String s) {
        return f.getStringBounds(s, FRC).getWidth();
    }

    static double ascent(Font f) {
        return f.getLineMetrics("Hg", FRC).getAscent();
    }

    static double descent(Font f) {
        return f.getLineMetrics("Hg", FRC).getDescent();
    }

    private static Font font(double size, boolean bold) {
        return CreoLook.ui((float) size, bold);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What each neuron looks like
    // ------------------------------------------------------------------------------------------------------------------

    /** Each neuron's color and size as the options ask, and what the legend has to say about them. */
    private static final class Look {
        final NetDraw.Options options;
        final Palette palette;
        final Map<String, Color> color = new HashMap<>();
        final Map<String, Double> size = new HashMap<>();
        final Map<String, Integer> community;
        /** A legend in categories {color, name}, or a scale from low to high. */
        final List<Object[]> categories = new ArrayList<>();
        boolean scale;
        boolean healthScale;
        String low = "";
        String high = "";
        boolean unknown;

        Look(SnnBrain.Net net, SnnBrain.Anatomy an, NetDraw.Options o, NetLayout.Geometry g, Palette p) {
            options = o;
            palette = p;
            community = g.community;
            final List<String> drawn = g.at.keySet().stream().filter(v -> !g.docked.contains(v)).toList();
            final Map<String, Double> sv = new HashMap<>();
            for (String v : drawn) {
                sv.put(v, switch (o.size) {
                    case PAGERANK -> an.pagerank().getOrDefault(v, 0.0);
                    case BETWEENNESS -> an.betweenness().getOrDefault(v, 0.0);
                    case DEGREE -> (double) net.neighbors(v).size();
                    case UNIFORM -> 1.0;
                });
            }
            final double top = sv.values().stream().mapToDouble(Double::doubleValue).max().orElse(0);
            sv.forEach((v, x) -> size.put(v, o.size == NetDraw.SizeBy.UNIFORM || top <= 0 ? 0.5 : x / top));
            switch (o.color) {
                case REGION -> {
                    final Set<Integer> seen = new java.util.TreeSet<>();
                    for (String v : drawn) {
                        final Integer c = community.get(v);
                        color.put(v, c == null ? UNKNOWN : regionStrong(c));
                        if (c != null) {
                            seen.add(c);
                        }
                    }
                    for (int c : seen) {
                        categories.add(new Object[] {g.style == NetLayout.Style.BOX ? region(c, p.dark()) : regionStrong(c),
                            an.name(an.communities().get(c)) + " region"});
                    }
                }
                case DOMAIN -> {
                    final Set<String> seen = new HashSet<>();
                    for (String v : drawn) {
                        final String d = NetLayout.domainOf(v);
                        color.put(v, domain(d));
                        seen.add(d);
                    }
                    for (String d : NetLayout.CHAIN) {
                        if (seen.contains(d)) {
                            categories.add(new Object[] {domain(d), d});
                        }
                    }
                }
                case PAGERANK, BETWEENNESS -> {
                    final Map<String, Double> m = o.color == NetDraw.ColorBy.PAGERANK ? an.pagerank() : an.betweenness();
                    final double hi = drawn.stream().mapToDouble(v -> m.getOrDefault(v, 0.0)).max().orElse(0);
                    for (String v : drawn) {
                        color.put(v, ramp(hi <= 0 ? 0 : m.getOrDefault(v, 0.0) / hi));
                    }
                    scale = true;
                    low = "0";
                    high = String.format(Locale.ROOT, "%.3f", hi);
                }
                case CORE -> {
                    final int hi = drawn.stream().mapToInt(v -> an.core().getOrDefault(v, 0)).max().orElse(0);
                    final int lo = drawn.stream().mapToInt(v -> an.core().getOrDefault(v, 0)).min().orElse(0);
                    for (String v : drawn) {
                        color.put(v, ramp(hi <= 0 ? 0 : (double) an.core().getOrDefault(v, 0) / hi));
                    }
                    scale = true;
                    low = "k = " + lo;
                    high = "k = " + hi;
                }
                case PLATFORM -> {
                    final Set<String> seen = new HashSet<>();
                    for (String v : drawn) {
                        final String k = platformOf(net, v);
                        color.put(v, platformColor(k));
                        seen.add(k);
                    }
                    for (String k : List.of("Windows", "Linux", "MacOS", "several platforms", "Sphere's own", "none")) {
                        if (seen.contains(k)) {
                            categories.add(new Object[] {platformColor(k), k});
                        }
                    }
                }
                case HEALTH -> {
                    for (String v : drawn) {
                        int ok = 0;
                        int failed = 0;
                        for (SnnBrain.Arc a : net.out(v)) {
                            ok += net.checked(a.synapse().id())[0];
                            failed += net.checked(a.synapse().id())[1];
                        }
                        for (SnnBrain.Arc a : net.in(v)) {
                            if (!a.synapse().both()) {
                                ok += net.checked(a.synapse().id())[0];
                                failed += net.checked(a.synapse().id())[1];
                            }
                        }
                        ok += net.fired(v)[0];
                        failed += net.fired(v)[1];
                        if (ok + failed == 0) {
                            color.put(v, UNKNOWN);
                            unknown = true;
                        } else {
                            color.put(v, health((ok + 1.0) / (ok + failed + 2.0)));       // Beta(1, 1) posterior's mean
                        }
                    }
                    scale = true;
                    healthScale = true;
                    low = "failing";
                    high = "healthy";
                }
                default -> throw new IllegalStateException();
            }
        }

        private Color ramp(double t) {
            return viridis(palette.dark() ? 0.16 + 0.84 * t : t);
        }

        /** The color of a neuron's dot, disc, arc or bundle. */
        Color strong(String v) {
            return color.getOrDefault(v, UNKNOWN);
        }

        /** A neuron's fill: a box of regions takes its region's tint, a box of categories a lighter color. */
        Color fill(String v, NetLayout.Style style) {
            final Color c = strong(v);
            if (style != NetLayout.Style.BOX) {
                return c;
            }
            return switch (options.color) {
                case REGION -> community.get(v) == null ? palette.panel() : region(community.get(v), palette.dark());
                case DOMAIN, PLATFORM -> mix(c, palette.panel(), palette.dark() ? 0.35 : 0.55);
                default -> c;
            };
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The scene
    // ------------------------------------------------------------------------------------------------------------------

    static Scene build(SnnBrain.Net net, SnnBrain.Anatomy an, NetDraw.Options o, NetLayout.Geometry g, State st, boolean dark) {
        final Palette p = Palette.of(dark);
        final Scene sc = new Scene();
        sc.background = p.panel();
        final Look look = new Look(net, an, o, g, p);
        if (g.style == NetLayout.Style.MATRIX) {
            matrix(sc, net, an, g, st, p, look);
        } else {
            nodeLink(sc, net, an, o, g, st, p, look);
        }
        if (o.legend) {
            legend(sc, net, an, o, g, p, look);
        }
        sc.bounds = boundsOf(sc.items);
        return sc;
    }

    private static boolean important(String v, NetLayout.Geometry g, State st) {
        return v.equals(st.hover) || v.equals(st.selected) || st.litNodes.contains(v) || st.meeting.contains(v)
            || g.layout == NetDraw.Layout.RADIAL && v.equals(g.focus);
    }

    private static void nodeLink(Scene sc, SnnBrain.Net net, SnnBrain.Anatomy an, NetDraw.Options o, NetLayout.Geometry g,
                                 State st, Palette p, Look look) {
        final boolean focus = !st.litNodes.isEmpty() || st.hover != null;
        final Set<String> bridges = new HashSet<>();
        if (o.critical) {
            an.bridges().forEach(b -> bridges.add(b.id()));
        }
        final Set<String> articulation = o.critical ? an.articulation() : Set.of();
        for (Map.Entry<String, Point2D.Double> e : g.at.entrySet()) {
            final String v = e.getKey();
            sc.nodes.put(v, shape(v, e.getValue(), g, look));
            sc.nodeTips.put(v, tip(net, an, v));
        }
        // a ring's names are measured first: the regions' arcs go round them
        double ringWords = 0;
        if (g.style == NetLayout.Style.DOT) {
            for (String v : g.angle.keySet()) {
                if (o.labels || important(v, g, st)) {
                    ringWords = Math.max(ringWords, width(font(11 * g.magnify.getOrDefault(v, 1.0), important(v, g, st)), v));
                }
            }
        }
        if (!g.moving) {
            decorations(sc, an, g, p, ringWords);
            if (o.hulls && (g.style == NetLayout.Style.BOX || g.style == NetLayout.Style.CIRCLE)) {
                hulls(sc, an, g, p);
            }
        }
        if (!g.docked.isEmpty()) {
            Rectangle2D u = null;
            for (String v : g.docked) {
                final Rectangle2D r = sc.nodes.get(v).getBounds2D();
                u = u == null ? r : u.createUnion(r);
            }
            sc.items.add(Item.word(g.docked.size() + " not wired yet", font(11, true), u.getMinX(), u.getMinY() - 10, START, p.dim()));
        }
        for (SnnBrain.Synapse s : net.synapses) {
            edge(sc, net, o, g, st, p, look, s, focus, bridges);
        }
        for (String v : g.at.keySet()) {
            node(sc, net, g, st, p, look, v, focus, articulation);
        }
        labels(sc, net, o, g, st, p, look, focus);
    }

    /** A neuron's outline: a box as wide as its name, a disc or a dot as large (in area) as what it measures. */
    private static Shape shape(String v, Point2D.Double c, NetLayout.Geometry g, Look look) {
        final double m = g.magnify.getOrDefault(v, 1.0);
        if (g.docked.contains(v)) {
            final double w = Math.max(104, width(font(11, false), v) + 16) * m;
            final double h = 26 * m;
            return new RoundRectangle2D.Double(c.x - w / 2, c.y - h / 2, w, h, 14 * m, 14 * m);
        }
        final double s = look.size.getOrDefault(v, 0.5);
        return switch (g.style) {
            case BOX -> {
                final double w = Math.max(104 + 46 * s, width(font(12.5, true), v) + 20) * m;
                final double h = 32 * m;
                yield new RoundRectangle2D.Double(c.x - w / 2, c.y - h / 2, w, h, 14 * m, 14 * m);
            }
            case CIRCLE -> {
                final double r = (9 + 17 * Math.sqrt(s)) * m;
                yield new Ellipse2D.Double(c.x - r, c.y - r, 2 * r, 2 * r);
            }
            default -> {
                final double r = (4.5 + 6.5 * Math.sqrt(s)) * m;
                yield new Ellipse2D.Double(c.x - r, c.y - r, 2 * r, 2 * r);
            }
        };
    }

    private static Shape grow(Shape s, double d) {
        if (s instanceof RoundRectangle2D r) {
            return new RoundRectangle2D.Double(r.getX() - d, r.getY() - d, r.getWidth() + 2 * d, r.getHeight() + 2 * d,
                Math.max(2, r.getArcWidth() + d), Math.max(2, r.getArcHeight() + d));
        }
        final Rectangle2D r = s.getBounds2D();
        return new Ellipse2D.Double(r.getX() - d, r.getY() - d, r.getWidth() + 2 * d, r.getHeight() + 2 * d);
    }

    // ---- under everything ----------------------------------------------------------------------------------------

    private static void decorations(Scene sc, SnnBrain.Anatomy an, NetLayout.Geometry g, Palette p, double ringWords) {
        for (NetLayout.Lane lane : g.lanes) {
            final Rectangle2D.Double a = lane.area();
            final Color c = domain(lane.domain());
            sc.items.add(Item.fill(new RoundRectangle2D.Double(a.x, a.y, a.width, a.height, 18, 18), alpha(c, p.dark() ? 0.14 : 0.07)));
            sc.items.add(Item.fill(new RoundRectangle2D.Double(a.x, a.y, a.width, 6, 6, 6), alpha(c, 0.85)));
            final String title = lane.domain().substring(0, 1).toUpperCase(Locale.ROOT) + lane.domain().substring(1);
            sc.items.add(Item.word(title, font(13, true), a.getCenterX(), a.y + 26, MIDDLE, p.dark() ? c.brighter() : mix(c, Color.BLACK, 0.25)));
        }
        if (!g.rings.isEmpty()) {
            for (double[] ring : g.rings) {
                final double r = ring[0];
                final Item circle = Item.line(new Ellipse2D.Double(-r, -r, 2 * r, 2 * r), alpha(p.line(), 0.95), 1f);
                circle.dash = new float[] {5, 6};
                sc.items.add(circle);
                final int k = (int) ring[1];
                final String says = k == 1 ? "1 synapse away" : k > 1 ? k + " synapses away" : "no path from " + g.focus;
                sc.items.add(Item.word(says, font(10.5, false), 0, -r - 6, MIDDLE, p.dim()));
            }
        }
        if (g.style == NetLayout.Style.DOT && g.radius > 0) {
            final double r = g.radius;
            sc.items.add(Item.line(new Ellipse2D.Double(-r, -r, 2 * r, 2 * r), alpha(p.line(), 0.6), 1f));
            final Map<Integer, double[]> span = new TreeMap<>();     // region -> {first angle, last angle}
            for (Map.Entry<String, Double> e : g.angle.entrySet()) {
                final Integer c = g.community.get(e.getKey());
                if (c != null) {
                    span.merge(c, new double[] {e.getValue(), e.getValue()}, (x, y) -> new double[] {Math.min(x[0], y[0]), Math.max(x[1], y[1])});
                }
            }
            final double slot = Math.PI / Math.max(8, g.angle.size() + span.size());
            final double arc = r + 18 + ringWords + 16;
            for (Map.Entry<Integer, double[]> e : span.entrySet()) {
                final double a0 = e.getValue()[0] - slot * 0.8;
                final double a1 = e.getValue()[1] + slot * 0.8;
                final Path2D.Double path = new Path2D.Double();
                final int steps = Math.max(4, (int) Math.ceil((a1 - a0) / 0.04));
                for (int k = 0; k <= steps; k++) {
                    final double a = a0 + (a1 - a0) * k / steps;
                    if (k == 0) {
                        path.moveTo(arc * Math.cos(a), arc * Math.sin(a));
                    } else {
                        path.lineTo(arc * Math.cos(a), arc * Math.sin(a));
                    }
                }
                final Item band = Item.line(path, alpha(regionStrong(e.getKey()), 0.9), 7f);
                band.butt = true;
                sc.items.add(band);
                final double m = (a0 + a1) / 2;
                final double cx = (arc + 14) * Math.cos(m);
                final double cy = (arc + 14) * Math.sin(m);
                final Font f = font(12, true);
                final int anchor = Math.cos(m) > 0.25 ? START : Math.cos(m) < -0.25 ? END : MIDDLE;
                final double base = Math.sin(m) > 0.25 ? cy + ascent(f) : Math.sin(m) < -0.25 ? cy - descent(f) : cy + (ascent(f) - descent(f)) / 2;
                sc.items.add(Item.word(an.name(an.communities().get(e.getKey())), f, cx, base, anchor,
                    p.dark() ? regionStrong(e.getKey()).brighter() : mix(regionStrong(e.getKey()), Color.BLACK, 0.2)));
            }
        }
    }

    /** Each region a bubble: the convex hull of its neurons, padded and rounded (a closed Catmull-Rom), named above. */
    private static void hulls(Scene sc, SnnBrain.Anatomy an, NetLayout.Geometry g, Palette p) {
        final Map<Integer, List<String>> members = new TreeMap<>();
        for (String v : g.at.keySet()) {
            final Integer c = g.community.get(v);
            if (c != null && !g.docked.contains(v)) {
                members.computeIfAbsent(c, k -> new ArrayList<>()).add(v);
            }
        }
        for (Map.Entry<Integer, List<String>> e : members.entrySet()) {
            final List<Point2D.Double> pts = new ArrayList<>();
            for (String v : e.getValue()) {
                final Rectangle2D r = sc.nodes.get(v).getBounds2D();
                final double pad = 16;
                if (g.style == NetLayout.Style.BOX) {
                    for (double fx : new double[] {0, 0.5, 1}) {
                        for (double fy : new double[] {0, 1}) {
                            pts.add(new Point2D.Double(r.getX() - pad + fx * (r.getWidth() + 2 * pad), r.getY() - pad + fy * (r.getHeight() + 2 * pad)));
                        }
                    }
                } else {
                    final double rad = r.getWidth() / 2 + pad;
                    for (int k = 0; k < 12; k++) {
                        final double a = 2 * Math.PI * k / 12;
                        pts.add(new Point2D.Double(r.getCenterX() + rad * Math.cos(a), r.getCenterY() + rad * Math.sin(a)));
                    }
                }
            }
            final Path2D path = NetBundle.catmullRom(convexHull(pts), true);
            final int c = e.getKey();
            sc.items.add(Item.fill(path, alpha(region(c, p.dark()), p.dark() ? 0.5 : 0.62)));
            sc.items.add(Item.line(path, alpha(regionStrong(c), 0.6), 1.3f));
            final Rectangle2D b = path.getBounds2D();
            sc.items.add(Item.word(an.name(an.communities().get(c)) + " region", font(11.5, true), b.getCenterX(), b.getMinY() - 6,
                MIDDLE, p.dark() ? regionStrong(c).brighter() : mix(regionStrong(c), Color.BLACK, 0.25)));
        }
    }

    /** Andrew's monotone chain, counterclockwise. */
    static List<Point2D.Double> convexHull(List<Point2D.Double> pts) {
        final List<Point2D.Double> s = new ArrayList<>(pts);
        s.sort(Comparator.comparingDouble((Point2D.Double q) -> q.x).thenComparingDouble(q -> q.y));
        if (s.size() < 3) {
            return s;
        }
        final List<Point2D.Double> h = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            final int start = h.size();
            for (Point2D.Double q : s) {
                while (h.size() >= start + 2 && cross(h.get(h.size() - 2), h.get(h.size() - 1), q) <= 0) {
                    h.remove(h.size() - 1);
                }
                h.add(q);
            }
            h.remove(h.size() - 1);
            java.util.Collections.reverse(s);
        }
        return h;
    }

    private static double cross(Point2D.Double o, Point2D.Double a, Point2D.Double b) {
        return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
    }

    // ---- synapses -------------------------------------------------------------------------------------------------

    private static void edge(Scene sc, SnnBrain.Net net, NetDraw.Options o, NetLayout.Geometry g, State st, Palette p, Look look,
                             SnnBrain.Synapse s, boolean focus, Set<String> bridges) {
        final String from = s.from();
        final String to = s.to();
        final Shape a = sc.nodes.get(from);
        final Shape b = sc.nodes.get(to);
        if (a == null || b == null || g.docked.contains(from) || g.docked.contains(to)) {
            return;
        }
        final List<Point2D.Double> line = route(g, o, s, a, b, g.at.get(from), g.at.get(to));
        if (line == null || line.size() < 2) {
            return;
        }
        final Path2D path = NetBundle.path(line);
        sc.edges.put(s.id(), path);
        sc.edgeTips.put(s.id(), edgeTip(net, s));
        final boolean lit = st.litArcs.contains(from + ">" + to) || s.both() && st.litArcs.contains(to + ">" + from);
        final boolean near = from.equals(st.hover) || to.equals(st.hover);
        final int[] k = net.checked(s.id());
        final boolean failed = k[1] > 0 && k[0] == 0;
        final double hebb = net.hebb(from, to);
        final boolean faded = focus && !lit && !near;
        final boolean bundled = !g.moving && g.routes.containsKey(s.id());
        Color c = failed ? p.error() : s.both() ? p.both() : p.dim();
        if (lit) {
            c = p.accent();
        }
        final double opacity = faded ? 0.2 : bundled ? 0.8 : 0.9;
        final float w = (float) ((1.2 + 4 * hebb + (lit ? 2.5 : 0) + (near ? 1 : 0)) * (g.style == NetLayout.Style.DOT ? 0.9 : 1));
        if (bridges.contains(s.id()) && !faded) {
            sc.items.add(Item.line(path, alpha(p.amber(), 0.42), w + 5).along(s.id()));
        }
        final Item e = Item.line(path, alpha(c, opacity), w).along(s.id());
        if (failed) {
            e.dash = new float[] {6, 5};
        }
        Color head = alpha(c, opacity);
        Color tail = head;
        if (g.style == NetLayout.Style.DOT && !lit && !failed) {
            // a bundle runs from the color of the region it leaves to that of the region it reaches
            e.g1 = line.get(0);
            e.g2 = line.get(line.size() - 1);
            e.c1 = alpha(look.strong(from), opacity);
            e.c2 = alpha(look.strong(to), opacity);
            tail = e.c1;
            head = e.c2;
        }
        sc.items.add(e);
        final double length = NetBundle.length(line);
        final double hl = Math.min((g.style == NetLayout.Style.DOT ? 7 : 9) + w, length / 2.5);
        sc.items.add(Item.fill(arrow(line.get(line.size() - 1), NetBundle.at(line, length - hl), hl), head).along(s.id()));
        if (s.both()) {
            sc.items.add(Item.fill(arrow(line.get(0), NetBundle.at(line, hl), hl), tail).along(s.id()));
        }
        if (st.phase >= 0 && !faded && !g.moving && length > 4 * hl) {
            // data flowing: dots along the synapse, faster where the network learned it is used (both ways, alternately)
            final double speed = 46 + 120 * Math.min(1, hebb) + (lit ? 50 : 0);
            final double spacing = 54;
            final double offset = (st.phase * speed) % spacing;
            final Color dot = alpha(failed ? p.error() : s.both() ? p.both() : p.accent(), 0.9);
            final double r = 1.9 + 0.3 * w;
            int n = 0;
            for (double at = offset + hl; at < length - hl; at += spacing, n++) {
                final Point2D.Double q = NetBundle.at(line, s.both() && n % 2 == 1 ? length - at : at);
                sc.items.add(Item.fill(new Ellipse2D.Double(q.x - r, q.y - r, 2 * r, 2 * r), dot).along(s.id()));
            }
        }
    }

    /** A synapse's line, from the border of one neuron to the border of the other. */
    private static List<Point2D.Double> route(NetLayout.Geometry g, NetDraw.Options o, SnnBrain.Synapse s, Shape a, Shape b,
                                              Point2D.Double ca, Point2D.Double cb) {
        final double gap = 1.5;
        final List<Point2D.Double> bundled = g.moving ? null : g.routes.get(s.id());
        if (bundled != null && bundled.size() >= 2) {
            final List<Point2D.Double> full = new ArrayList<>(bundled);
            full.set(0, ca);                                 // the route's ends follow the neurons (a lens moves them)
            full.set(full.size() - 1, cb);
            final Shape curve = g.splineRoutes ? NetBundle.bspline(full) : NetBundle.catmullRom(full, false);
            return NetBundle.trim(NetBundle.flatten(curve, 0.4), a, b, gap);
        }
        final boolean straight = o.edges == NetDraw.Edges.STRAIGHT;
        if (g.style == NetLayout.Style.BOX && Math.abs(ca.x - cb.x) < 1) {
            // two of one column: an arc out of the right side and back into it; a line would run through the boxes
            // between them, as if they were joined too
            final Rectangle2D ra = a.getBounds2D();
            final Rectangle2D rb = b.getBounds2D();
            final double reach = 34 + 0.2 * Math.abs(rb.getCenterY() - ra.getCenterY());
            return NetBundle.flatten(new CubicCurve2D.Double(ra.getMaxX(), ra.getCenterY(), ra.getMaxX() + reach, ra.getCenterY(),
                rb.getMaxX() + reach, rb.getCenterY(), rb.getMaxX(), rb.getCenterY()), 0.4);
        }
        if (straight) {
            return NetBundle.trim(List.of(ca, cb), a, b, gap);
        }
        switch (g.style) {
            case BOX -> {
                // the window's first curve: out of the right side, into the left one; over the top when it goes back
                final Rectangle2D ra = a.getBounds2D();
                final Rectangle2D rb = b.getBounds2D();
                final double x0 = ra.getMaxX();
                final double y0 = ra.getCenterY();
                final double x1 = rb.getMinX();
                final double y1 = rb.getCenterY();
                final double bend = Math.max(40, Math.abs(x1 - x0) / 2);
                final CubicCurve2D c = x1 > x0 ? new CubicCurve2D.Double(x0, y0, x0 + bend, y0, x1 - bend, y1, x1, y1)
                    : new CubicCurve2D.Double(x0, y0, x0 + 80, y0 - 90, x1 - 80, y1 - 90, x1, y1);
                return NetBundle.flatten(c, 0.4);
            }
            case CIRCLE -> {
                final double dx = cb.x - ca.x;
                final double dy = cb.y - ca.y;
                final double len = Math.hypot(dx, dy);
                if (len < 1e-9) {
                    return null;
                }
                final double bend = (s.both() ? 0.05 : 0.13) * len;
                final QuadCurve2D q = new QuadCurve2D.Double(ca.x, ca.y, (ca.x + cb.x) / 2 - dy / len * bend,
                    (ca.y + cb.y) / 2 + dx / len * bend, cb.x, cb.y);
                return NetBundle.trim(NetBundle.flatten(q, 0.4), a, b, gap);
            }
            default -> {
                // a ring's chord, bent toward the center
                final QuadCurve2D q = new QuadCurve2D.Double(ca.x, ca.y, (ca.x + cb.x) * 0.2, (ca.y + cb.y) * 0.2, cb.x, cb.y);
                return NetBundle.trim(NetBundle.flatten(q, 0.4), a, b, gap);
            }
        }
    }

    private static Shape arrow(Point2D.Double tip, Point2D.Double from, double len) {
        final double ang = Math.atan2(tip.y - from.y, tip.x - from.x);
        final Path2D.Double p = new Path2D.Double();
        p.moveTo(tip.x, tip.y);
        p.lineTo(tip.x - len * Math.cos(ang - 0.4), tip.y - len * Math.sin(ang - 0.4));
        p.lineTo(tip.x - len * Math.cos(ang + 0.4), tip.y - len * Math.sin(ang + 0.4));
        p.closePath();
        return p;
    }

    // ---- neurons --------------------------------------------------------------------------------------------------

    private static void node(Scene sc, SnnBrain.Net net, NetLayout.Geometry g, State st, Palette p, Look look, String v,
                             boolean focus, Set<String> articulation) {
        final Shape shape = sc.nodes.get(v);
        final boolean docked = g.docked.contains(v);
        final boolean lit = st.litNodes.contains(v);
        final float shine = st.glow.getOrDefault(v, 0f);
        final boolean special = important(v, g, st);
        final boolean dim = focus && !lit && !v.equals(st.hover) && shine == 0 && !net.neighbors(v).contains(st.hover == null ? "" : st.hover);
        if (shine > 0) {                                       // a spike: a halo as bright as it is recent
            for (int k = 3; k >= 1; k--) {
                sc.items.add(Item.fill(grow(shape, 6.0 * (4 - k) * shine), alpha(p.glow(), 0.18 * shine * k)).of(v));
            }
        }
        final Color fill = docked ? p.panel() : look.fill(v, g.style);
        sc.items.add(Item.fill(shape, dim ? alpha(fill, 0.35) : fill).of(v));
        final boolean boxy = docked || g.style == NetLayout.Style.BOX;
        Color border = v.equals(st.selected) ? p.selected() : v.equals(st.hover) ? p.preselected()
            : st.meeting.contains(v) ? p.glow() : lit ? p.accent() : boxy ? p.line() : alpha(p.text(), 0.55);
        if (g.layout == NetDraw.Layout.RADIAL && v.equals(g.focus) && border.equals(p.line())) {
            border = p.accent();
        }
        final boolean critical = !docked && articulation.contains(v);
        final float bw = special ? 2.6f : critical ? 2.0f : boxy ? 1.1f : 0.9f;
        final Item outline = Item.line(shape, dim ? alpha(border, 0.4) : border, bw).of(v);
        if (!net.held(v)) {
            outline.dash = new float[] {4, 3};
        }
        sc.items.add(outline);
        if (critical) {                                        // the network cannot lose it: a second outline, amber
            sc.items.add(Item.line(boxy ? grow(shape, -3) : grow(shape, 3.2), alpha(p.amber(), dim ? 0.35 : 0.95), 1.4f).of(v));
        }
        if (boxy && !docked) {                                 // where it is installed: a dot a platform
            final Rectangle2D r = shape.getBounds2D();
            int k = 0;
            for (String side : net.sides(v)) {
                final String pl = Snn.platform(side);
                final Color c = pl.equals("Windows") ? PLATFORM_WINDOWS : pl.equals("Linux") ? PLATFORM_LINUX : UNKNOWN;
                sc.items.add(Item.fill(new Ellipse2D.Double(r.getMaxX() - 10 - 7 * k++, r.getY() + 4, 5, 5), dim ? alpha(c, 0.4) : c).of(v));
            }
        }
    }

    // ---- names ----------------------------------------------------------------------------------------------------

    private static void labels(Scene sc, SnnBrain.Net net, NetDraw.Options o, NetLayout.Geometry g, State st, Palette p, Look look,
                               boolean focus) {
        final List<Rectangle2D> taken = new ArrayList<>();
        final List<String> circles = new ArrayList<>();
        for (String v : g.at.keySet()) {
            final boolean dim = focus && !st.litNodes.contains(v) && !v.equals(st.hover) && st.glow.getOrDefault(v, 0f) == 0
                && !net.neighbors(v).contains(st.hover == null ? "" : st.hover);
            final double m = g.magnify.getOrDefault(v, 1.0);
            final Shape shape = sc.nodes.get(v);
            final Rectangle2D r = shape.getBounds2D();
            final boolean docked = g.docked.contains(v);
            if (docked || g.style == NetLayout.Style.BOX) {            // inside
                final Font f = font((docked ? 11 : 12.5) * m, st.litNodes.contains(v) || v.equals(st.selected));
                Color ink = docked ? (net.held(v) ? p.text() : p.dim()) : net.held(v) ? inkOn(look.fill(v, g.style)) : p.dim();
                if (dim) {
                    ink = alpha(ink, 0.45);
                }
                sc.items.add(Item.word(v, f, r.getCenterX(), r.getCenterY() + (ascent(f) - descent(f)) / 2, MIDDLE, ink).of(v));
            } else if (g.style == NetLayout.Style.DOT) {               // along the ray
                if (!o.labels && !important(v, g, st)) {
                    continue;
                }
                final double th = g.angle.getOrDefault(v, 0.0);
                final Font f = font(11 * m, important(v, g, st));
                final double out = r.getWidth() / 2 + 6;
                final Item w = Item.word(v, f, r.getCenterX() + out * Math.cos(th), r.getCenterY() + out * Math.sin(th),
                    Math.cos(th) >= 0 ? START : END, dim ? alpha(p.text(), 0.45) : p.text()).of(v);
                w.angle = Math.cos(th) >= 0 ? th : th + Math.PI;
                w.shift = (ascent(f) - descent(f)) / 2;
                sc.items.add(w);
            } else {
                circles.add(v);
            }
        }
        if (circles.isEmpty()) {
            return;
        }
        // discs: each name where it fits, the most important first; a name that fits nowhere waits for the mouse
        final Map<String, Rectangle2D> discs = new HashMap<>();
        circles.forEach(v -> discs.put(v, sc.nodes.get(v).getBounds2D()));
        circles.sort(Comparator.comparing((String v) -> !important(v, g, st))
            .thenComparingDouble(v -> -look.size.getOrDefault(v, 0.0)).thenComparing(v -> v));
        for (String v : circles) {
            final boolean must = important(v, g, st);
            if (!o.labels && !must) {
                continue;
            }
            final boolean dim = focus && !st.litNodes.contains(v) && !v.equals(st.hover) && st.glow.getOrDefault(v, 0f) == 0
                && !net.neighbors(v).contains(st.hover == null ? "" : st.hover);
            final Rectangle2D d = discs.get(v);
            final double rad = d.getWidth() / 2;
            final double cx = d.getCenterX();
            final double cy = d.getCenterY();
            final Font f = font(11.5 * g.magnify.getOrDefault(v, 1.0), must);
            final double w = width(f, v);
            final double asc = ascent(f);
            final double desc = descent(f);
            final double mid = (asc - desc) / 2;
            final double k = rad * 0.72;
            final double[][] spots = {                    // {x, baseline, anchor}: east, west, south, north, the diagonals
                {cx + rad + 5, cy + mid, START}, {cx - rad - 5, cy + mid, END}, {cx, cy + rad + 4 + asc, MIDDLE},
                {cx, cy - rad - 4 - desc, MIDDLE}, {cx + k + 4, cy - k - 2, START}, {cx - k - 4, cy - k - 2, END},
                {cx + k + 4, cy + k + asc, START}, {cx - k - 4, cy + k + asc, END}};
            Rectangle2D chosen = null;
            double[] at = null;
            for (double[] s : spots) {
                final double x0 = s[0] - (s[2] == MIDDLE ? w / 2 : s[2] == END ? w : 0);
                final Rectangle2D box = new Rectangle2D.Double(x0 - 2, s[1] - asc - 1, w + 4, asc + desc + 2);
                boolean free = taken.stream().noneMatch(box::intersects);
                if (free) {
                    for (Map.Entry<String, Rectangle2D> e : discs.entrySet()) {
                        if (!e.getKey().equals(v) && box.intersects(e.getValue())) {
                            free = false;
                            break;
                        }
                    }
                }
                if (free) {
                    chosen = box;
                    at = s;
                    break;
                }
            }
            if (chosen == null && must) {
                at = spots[0];
                chosen = new Rectangle2D.Double(at[0] - 2, at[1] - asc - 1, w + 4, asc + desc + 2);
            }
            if (chosen == null) {
                continue;
            }
            taken.add(chosen);
            sc.items.add(Item.fill(new RoundRectangle2D.Double(chosen.getX(), chosen.getY(), chosen.getWidth(), chosen.getHeight(), 6, 6),
                alpha(p.panel(), dim ? 0.4 : 0.72)).of(v));
            sc.items.add(Item.word(v, f, at[0], at[1], (int) at[2], dim ? alpha(p.text(), 0.45) : p.text()).of(v));
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The matrix
    // ------------------------------------------------------------------------------------------------------------------

    private static void matrix(Scene sc, SnnBrain.Net net, SnnBrain.Anatomy an, NetLayout.Geometry g, State st, Palette p, Look look) {
        final List<String> order = g.order;
        final int n = order.size();
        final double c = g.cell;
        final double size = n * c;
        final Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < n; i++) {
            index.put(order.get(i), i);
        }
        final boolean focus = !st.litNodes.isEmpty() || st.hover != null;
        sc.items.add(Item.fill(new Rectangle2D.Double(0, 0, size, size), alpha(p.line(), p.dark() ? 0.18 : 0.14)));
        final Path2D.Double grid = new Path2D.Double();
        for (int k = 0; k <= n; k++) {
            grid.moveTo(k * c, 0);
            grid.lineTo(k * c, size);
            grid.moveTo(0, k * c);
            grid.lineTo(size, k * c);
        }
        sc.items.add(Item.line(grid, alpha(p.line(), 0.55), 0.6f));
        for (int[] b : g.blocks) {
            final Rectangle2D.Double r = new Rectangle2D.Double(b[0] * c, b[0] * c, (b[1] - b[0] + 1) * c, (b[1] - b[0] + 1) * c);
            sc.items.add(Item.fill(r, alpha(region(b[2], p.dark()), 0.85)));
            sc.items.add(Item.line(r, alpha(regionStrong(b[2]), 0.9), 1.4f));
        }
        for (int i = 0; i < n; i++) {
            sc.items.add(Item.fill(new Rectangle2D.Double(i * c + 6, i * c + 6, c - 12, c - 12), alpha(p.dim(), 0.35)));
        }
        final List<String> crossed = new ArrayList<>(st.litNodes);
        if (st.hover != null) {
            crossed.add(st.hover);
        }
        for (String v : crossed) {
            final Integer i = index.get(v);
            if (i != null) {
                final Color band = alpha(v.equals(st.hover) ? p.preselected() : p.accent(), 0.15);
                sc.items.add(Item.fill(new Rectangle2D.Double(0, i * c, size, c), band));
                sc.items.add(Item.fill(new Rectangle2D.Double(i * c, 0, c, size), band));
            }
        }
        for (SnnBrain.Synapse s : net.synapses) {
            final Integer i = index.get(s.from());
            final Integer j = index.get(s.to());
            if (i == null || j == null) {
                continue;
            }
            final boolean lit = st.litArcs.contains(s.from() + ">" + s.to()) || s.both() && st.litArcs.contains(s.to() + ">" + s.from());
            final boolean near = s.from().equals(st.hover) || s.to().equals(st.hover);
            final int[] k = net.checked(s.id());
            final boolean failed = k[1] > 0 && k[0] == 0;
            final Color col = failed ? p.error() : lit ? p.accent() : s.both() ? p.both() : mix(p.text(), p.panel(), 0.22);
            final double a = focus && !lit && !near ? 0.25 : 0.82 + 0.18 * Math.min(1, net.hebb(s.from(), s.to()));
            final Shape cell = new RoundRectangle2D.Double(j * c + 2.5, i * c + 2.5, c - 5, c - 5, 4, 4);
            sc.items.add(Item.fill(cell, alpha(col, a)).along(s.id()));
            final Area hit = new Area(cell);
            if (s.both()) {
                final Shape back = new RoundRectangle2D.Double(i * c + 2.5, j * c + 2.5, c - 5, c - 5, 4, 4);
                sc.items.add(Item.fill(back, alpha(col, a)).along(s.id()));
                hit.add(new Area(back));
            }
            sc.edges.put(s.id(), hit);
            sc.edgeTips.put(s.id(), edgeTip(net, s));
        }
        for (int i = 0; i < n; i++) {
            final String v = order.get(i);
            final boolean must = important(v, g, st);
            final Font f = font(11.5, must);
            final double w = width(f, v);
            final double asc = ascent(f);
            final double mid = (asc - descent(f)) / 2;
            final Color ink = must ? p.accent() : net.held(v) ? p.text() : p.dim();
            final Color swatch = look.strong(v);
            final double y = i * c + c / 2;
            sc.items.add(Item.fill(new RoundRectangle2D.Double(-13, y - 4, 8, 8, 3, 3), swatch).of(v));
            sc.items.add(Item.word(v, f, -18, y + mid, END, ink).of(v));
            sc.items.add(Item.fill(new RoundRectangle2D.Double(y - 4, -13, 8, 8, 3, 3), swatch).of(v));
            final Item col = Item.word(v, f, y, -18, START, ink).of(v);
            col.angle = -Math.PI / 2;
            col.shift = mid;
            sc.items.add(col);
            final Area hit = new Area(new Rectangle2D.Double(-22 - w, y - c / 2, w + 22, c));
            hit.add(new Area(new Rectangle2D.Double(y - c / 2, -22 - w, c, w + 22)));
            sc.nodes.put(v, hit);
            sc.nodeTips.put(v, tip(net, an, v));
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The legend
    // ------------------------------------------------------------------------------------------------------------------

    private static void legend(Scene sc, SnnBrain.Net net, SnnBrain.Anatomy an, NetDraw.Options o, NetLayout.Geometry g, Palette p,
                               Look look) {
        final List<Item> out = new ArrayList<>();
        final Font title = font(12, true);
        final Font word = font(11, false);
        final Font small = font(10.5, false);
        final double x = 12;
        final double lead = 17;
        double y = 20;
        double w = 0;
        final boolean discs = g.style == NetLayout.Style.CIRCLE || g.style == NetLayout.Style.DOT || g.style == NetLayout.Style.MATRIX;
        out.add(Item.word(o.color.title, title, x, y, START, p.text()));
        w = Math.max(w, width(title, o.color.title));
        y += lead;
        if (look.scale) {
            final int steps = 32;
            final double bw = 150;
            for (int k = 0; k < steps; k++) {
                final double t = (k + 0.5) / steps;
                final Color c = look.healthScale ? health(t) : viridis(p.dark() ? 0.16 + 0.84 * t : t);
                out.add(Item.fill(new Rectangle2D.Double(x + bw * k / steps, y - 9, bw / steps + 0.6, 10), c));
            }
            y += lead - 2;
            out.add(Item.word(look.low, small, x, y, START, p.dim()));
            out.add(Item.word(look.high, small, x + bw, y, END, p.dim()));
            w = Math.max(w, bw);
            y += lead - 2;
            if (look.unknown) {
                out.add(Item.fill(swatch(x, y, discs), UNKNOWN));
                out.add(Item.word("never checked nor run", word, x + 16, y, START, p.text()));
                w = Math.max(w, 16 + width(word, "never checked nor run"));
                y += lead;
            }
        } else {
            int shown = 0;
            for (Object[] e : look.categories) {
                if (shown++ == 12) {
                    out.add(Item.word("and " + (look.categories.size() - 12) + " more", small, x + 16, y, START, p.dim()));
                    y += lead;
                    break;
                }
                out.add(Item.fill(swatch(x, y, discs), (Color) e[0]));
                out.add(Item.word((String) e[1], word, x + 16, y, START, p.text()));
                w = Math.max(w, 16 + width(word, (String) e[1]));
                y += lead;
            }
        }
        if (g.style != NetLayout.Style.MATRIX && o.size != NetDraw.SizeBy.UNIFORM) {
            final String s = (g.style == NetLayout.Style.BOX ? "Width: " : "Area: ") + switch (o.size) {
                case PAGERANK -> "PageRank (where data ends up)";
                case BETWEENNESS -> "betweenness (the crossroads)";
                default -> "synapses (degree)";
            };
            out.add(Item.word(s, word, x, y, START, p.dim()));
            w = Math.max(w, width(word, s));
            y += lead;
        }
        y += 4;
        boolean anyFailed = false;
        boolean anyHebb = false;
        boolean anyBoth = false;
        for (SnnBrain.Synapse s : net.synapses) {
            final int[] k = net.checked(s.id());
            anyFailed |= k[1] > 0 && k[0] == 0;
            anyHebb |= net.hebb(s.from(), s.to()) > 0.01;
            anyBoth |= s.both();
        }
        final List<Object[]> lines = new ArrayList<>();        // {color, dashed, words}
        lines.add(new Object[] {p.dim(), false, g.style == NetLayout.Style.MATRIX ? "a cell: data from its row to its column" : "a synapse: data goes the arrow's way"});
        if (anyBoth) {
            lines.add(new Object[] {p.both(), false, "both ways"});
        }
        if (anyFailed) {
            lines.add(new Object[] {p.error(), true, "failed at the last check"});
        }
        if (o.critical && g.style != NetLayout.Style.MATRIX && (!an.bridges().isEmpty() || !an.articulation().isEmpty())) {
            lines.add(new Object[] {p.amber(), false, "amber: the network cannot lose it"});
        }
        if (anyHebb) {
            lines.add(new Object[] {p.dim(), false, "thicker: used together more often"});
        }
        for (Object[] l : lines) {
            final Color c = (Color) l[0];
            if (g.style == NetLayout.Style.MATRIX) {
                out.add(Item.fill(new RoundRectangle2D.Double(x, y - 9, 10, 10, 3, 3), c));
            } else {
                final Item seg = Item.line(new java.awt.geom.Line2D.Double(x, y - 4, x + 18, y - 4), c, c.equals(p.amber()) ? 5f : 1.8f);
                if ((Boolean) l[1]) {
                    seg.dash = new float[] {4, 3};
                }
                out.add(seg);
            }
            out.add(Item.word((String) l[2], word, x + 24, y, START, p.text()));
            w = Math.max(w, 24 + width(word, (String) l[2]));
            y += lead;
        }
        final long docked = g.style == NetLayout.Style.MATRIX ? net.nodes.size() - g.order.size() : 0;
        if (docked > 0) {
            final String s = docked + " neurons with no synapse are not drawn";
            out.add(Item.word(s, small, x, y, START, p.dim()));
            w = Math.max(w, width(small, s));
            y += lead;
        }
        if (g.quality != null) {
            final NetDraw.Quality q = g.quality;
            final String s = String.format(Locale.ROOT, "%s%s: %d crossings, stress %.2f, %.0f%% left to right", g.layout.id,
                g.candidates.isEmpty() ? "" : " (auto)", q.crossings(), q.stress(), 100 * q.flow());
            out.add(Item.word(s, small, x, y + 2, START, p.dim()));
            w = Math.max(w, width(small, s));
            y += lead;
        }
        sc.overlayW = w + 2 * x;
        sc.overlayH = y - 4;
        final Item chip = Item.fill(new RoundRectangle2D.Double(0, 0, sc.overlayW, sc.overlayH, 12, 12), p.chip());
        chip.stroke = p.line();
        sc.overlay.add(chip);
        sc.overlay.addAll(out);
    }

    private static Shape swatch(double x, double y, boolean disc) {
        return disc ? new Ellipse2D.Double(x, y - 9.5, 10, 10) : new RoundRectangle2D.Double(x, y - 9.5, 11, 10, 4, 4);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What a neuron and a synapse say when pointed at
    // ------------------------------------------------------------------------------------------------------------------

    static String tip(SnnBrain.Net net, SnnBrain.Anatomy an, String v) {
        final List<String> s = new ArrayList<>();
        s.add(v);
        Integer region = null;
        for (int c = 0; c < an.communities().size(); c++) {
            if (an.communities().get(c).contains(v)) {
                region = c;
            }
        }
        s.add(NetLayout.domainOf(v) + (region == null ? " · not wired yet" : " · " + an.name(an.communities().get(region)) + " region"));
        net.versions(v).forEach((pl, ver) -> s.add(pl + " " + ver));
        if (!net.languages(v).isEmpty()) {
            s.add("reached from " + String.join(", ", net.languages(v)));
        }
        if (region != null) {
            s.add(String.format(Locale.ROOT, "PageRank %.3f · betweenness %.3f · k-core %d", an.pagerank().getOrDefault(v, 0.0),
                an.betweenness().getOrDefault(v, 0.0), an.core().getOrDefault(v, 0)));
        }
        if (an.articulation().contains(v)) {
            s.add("the network cannot lose it");
        }
        return String.join("\n", s);
    }

    static String edgeTip(SnnBrain.Net net, SnnBrain.Synapse s) {
        final List<String> out = new ArrayList<>();
        out.add(s.from() + (s.both() ? " <-> " : " -> ") + s.to());
        if (!s.what().isBlank()) {
            out.add(s.what());
        }
        if (!s.languages().isEmpty()) {
            out.add("in " + String.join(", ", s.languages()));
        }
        final int[] k = net.checked(s.id());
        if (k[0] + k[1] > 0) {
            out.add(k[0] + " checks held, " + k[1] + " failed");
        }
        final double h = net.hebb(s.from(), s.to());
        if (h > 0.01) {
            out.add(String.format(Locale.ROOT, "used together: weight %.2f", h));
        }
        return String.join("\n", out);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Painted
    // ------------------------------------------------------------------------------------------------------------------

    static void paint(Graphics2D g, List<Item> items) {
        for (Item it : items) {
            if (it.text != null) {
                g.setFont(it.font);
                g.setColor(it.ink);
                final double w = CreoLook.width(g, it.text);
                final double x0 = it.x - (it.anchor == MIDDLE ? w / 2 : it.anchor == END ? w : 0);
                final AffineTransform keep = g.getTransform();
                if (it.angle != 0) {
                    g.rotate(it.angle, it.x, it.y);
                }
                CreoLook.drawString(g, it.text, (float) x0, (float) (it.y + it.shift));
                g.setTransform(keep);
                continue;
            }
            if (it.fill != null) {
                g.setColor(it.fill);
                g.fill(it.shape);
            }
            if (it.stroke != null || it.c1 != null) {
                g.setStroke(it.dash != null ? new BasicStroke(it.width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10, it.dash, 0)
                    : new BasicStroke(it.width, it.butt ? BasicStroke.CAP_BUTT : BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                if (it.c1 != null) {
                    g.setPaint(new GradientPaint(it.g1, it.c1, it.g2, it.c2));
                } else {
                    g.setColor(it.stroke);
                }
                g.draw(it.shape);
            }
        }
    }

    /** The extent of what a list draws (strokes and words included). */
    static Rectangle2D boundsOf(List<Item> items) {
        Rectangle2D u = null;
        for (Item it : items) {
            Rectangle2D r;
            if (it.text != null) {
                final double w = width(it.font, it.text);
                final double x0 = it.x - (it.anchor == MIDDLE ? w / 2 : it.anchor == END ? w : 0);
                r = new Rectangle2D.Double(x0, it.y + it.shift - ascent(it.font), w, ascent(it.font) + descent(it.font));
                if (it.angle != 0) {
                    r = AffineTransform.getRotateInstance(it.angle, it.x, it.y).createTransformedShape(r).getBounds2D();
                }
            } else {
                r = it.shape.getBounds2D();
                final double half = it.stroke != null || it.c1 != null ? it.width / 2 : 0;
                r = new Rectangle2D.Double(r.getX() - half, r.getY() - half, r.getWidth() + 2 * half, r.getHeight() + 2 * half);
            }
            u = u == null ? r : u.createUnion(r);
        }
        return u == null ? new Rectangle2D.Double() : u;
    }

    private static final double MARGIN = 24;

    /** The legend beside the drawing in a file (in the window it floats over the top right). */
    private static double[] page(Scene s) {
        final Rectangle2D b = s.bounds;
        final double legend = s.overlay.isEmpty() ? 0 : s.overlayW + MARGIN;
        return new double[] {b.getWidth() + 2 * MARGIN + legend, Math.max(b.getHeight(), s.overlay.isEmpty() ? 0 : s.overlayH) + 2 * MARGIN};
    }

    static BufferedImage png(Scene s, double scale) {
        final double[] page = page(s);
        final double k = Math.max(0.1, Math.min(scale, 12000 / Math.max(page[0], page[1])));
        final BufferedImage img = new BufferedImage((int) Math.ceil(page[0] * k), (int) Math.ceil(page[1] * k), BufferedImage.TYPE_INT_ARGB);
        final Graphics2D g = img.createGraphics();
        CreoLook.smooth(g);
        g.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.scale(k, k);
        g.setColor(s.background);
        g.fill(new Rectangle2D.Double(0, 0, page[0], page[1]));
        final AffineTransform base = g.getTransform();
        g.translate(MARGIN - s.bounds.getX(), MARGIN - s.bounds.getY());
        paint(g, s.items);
        g.setTransform(base);
        if (!s.overlay.isEmpty()) {
            g.translate(s.bounds.getWidth() + 2 * MARGIN, MARGIN);
            paint(g, s.overlay);
        }
        g.dispose();
        return img;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Written as SVG
    // ------------------------------------------------------------------------------------------------------------------

    /** The list as SVG: each neuron and synapse a group whose title is its tooltip, so the file answers the mouse too. */
    static String svg(Scene s, String command) {
        final double[] page = page(s);
        final StringBuilder x = new StringBuilder(64 * 1024);
        x.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        x.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(num(page[0])).append("\" height=\"").append(num(page[1]))
            .append("\" viewBox=\"0 0 ").append(num(page[0])).append(' ').append(num(page[1]))
            .append("\" font-family=\"Segoe UI, Inter, Helvetica Neue, Arial, sans-serif\">\n");
        x.append("<title>Sphere Neural Network</title>\n<desc>").append(esc(command)).append("</desc>\n");
        x.append("<style>.neuron:hover{filter:brightness(1.08)} .synapse:hover path{stroke-width:4}</style>\n");
        final Map<Item, String> gradients = new IdentityHashMap<>();
        final StringBuilder defs = new StringBuilder();
        for (Item it : s.items) {
            if (it.c1 != null) {
                final String id = "g" + gradients.size();
                gradients.put(it, id);
                defs.append("<linearGradient id=\"").append(id).append("\" gradientUnits=\"userSpaceOnUse\" x1=\"").append(num(it.g1.x))
                    .append("\" y1=\"").append(num(it.g1.y)).append("\" x2=\"").append(num(it.g2.x)).append("\" y2=\"").append(num(it.g2.y))
                    .append("\"><stop offset=\"0\" stop-color=\"").append(hex(it.c1)).append("\" stop-opacity=\"").append(num(it.c1.getAlpha() / 255.0))
                    .append("\"/><stop offset=\"1\" stop-color=\"").append(hex(it.c2)).append("\" stop-opacity=\"").append(num(it.c2.getAlpha() / 255.0))
                    .append("\"/></linearGradient>\n");
            }
        }
        if (!defs.isEmpty()) {
            x.append("<defs>\n").append(defs).append("</defs>\n");
        }
        x.append("<rect width=\"100%\" height=\"100%\" fill=\"").append(hex(s.background)).append("\"/>\n");
        x.append("<g transform=\"translate(").append(num(MARGIN - s.bounds.getX())).append(',').append(num(MARGIN - s.bounds.getY())).append(")\">\n");
        String open = null;
        final Set<String> grouped = new HashSet<>();
        for (Item it : s.items) {
            final String key = it.node != null ? "n" + it.node : it.edge != null ? "e" + it.edge : null;
            if (!Objects.equals(key, open)) {
                if (open != null) {
                    x.append("</g>\n");
                }
                open = key;
                if (key != null) {
                    final boolean neuron = it.node != null;
                    final String id = neuron ? it.node : it.edge;
                    final String cls = neuron ? (grouped.add(key) ? "neuron" : "neuron-label") : "synapse";
                    final String tip = neuron ? s.nodeTips.getOrDefault(id, id) : s.edgeTips.getOrDefault(id, id);
                    x.append("<g class=\"").append(cls).append("\" data-id=\"").append(esc(id)).append("\"><title>").append(esc(tip))
                        .append("</title>\n");
                }
            }
            item(x, it, gradients);
        }
        if (open != null) {
            x.append("</g>\n");
        }
        x.append("</g>\n");
        if (!s.overlay.isEmpty()) {
            x.append("<g class=\"legend\" transform=\"translate(").append(num(s.bounds.getWidth() + 2 * MARGIN)).append(',').append(num(MARGIN))
                .append(")\">\n");
            for (Item it : s.overlay) {
                item(x, it, gradients);
            }
            x.append("</g>\n");
        }
        return x.append("</svg>\n").toString();
    }

    private static void item(StringBuilder x, Item it, Map<Item, String> gradients) {
        if (it.text != null) {
            x.append("<text x=\"").append(num(it.x)).append("\" y=\"").append(num(it.y + it.shift)).append("\" font-size=\"")
                .append(num(it.font.getSize2D())).append('"');
            if (it.font.isBold()) {
                x.append(" font-weight=\"bold\"");
            }
            x.append(" fill=\"").append(hex(it.ink)).append('"');
            if (it.ink.getAlpha() < 255) {
                x.append(" fill-opacity=\"").append(num(it.ink.getAlpha() / 255.0)).append('"');
            }
            if (it.anchor != START) {
                x.append(" text-anchor=\"").append(it.anchor == MIDDLE ? "middle" : "end").append('"');
            }
            if (it.angle != 0) {
                x.append(" transform=\"rotate(").append(num(Math.toDegrees(it.angle))).append(' ').append(num(it.x)).append(' ')
                    .append(num(it.y)).append(")\"");
            }
            x.append('>').append(esc(it.text)).append("</text>\n");
            return;
        }
        x.append("<path d=\"").append(pathData(it.shape)).append('"');
        if (it.fill != null) {
            x.append(" fill=\"").append(hex(it.fill)).append('"');
            if (it.fill.getAlpha() < 255) {
                x.append(" fill-opacity=\"").append(num(it.fill.getAlpha() / 255.0)).append('"');
            }
        } else {
            x.append(" fill=\"none\"");
        }
        if (it.c1 != null) {
            x.append(" stroke=\"url(#").append(gradients.get(it)).append(")\"");
        } else if (it.stroke != null) {
            x.append(" stroke=\"").append(hex(it.stroke)).append('"');
            if (it.stroke.getAlpha() < 255) {
                x.append(" stroke-opacity=\"").append(num(it.stroke.getAlpha() / 255.0)).append('"');
            }
        }
        if (it.c1 != null || it.stroke != null) {
            x.append(" stroke-width=\"").append(num(it.width)).append("\" stroke-linejoin=\"round\" stroke-linecap=\"")
                .append(it.dash != null || it.butt ? "butt" : "round").append('"');
            if (it.dash != null) {
                x.append(" stroke-dasharray=\"");
                for (int k = 0; k < it.dash.length; k++) {
                    x.append(k > 0 ? "," : "").append(num(it.dash[k]));
                }
                x.append('"');
            }
        }
        x.append("/>\n");
    }

    private static String pathData(Shape s) {
        final StringBuilder d = new StringBuilder();
        final double[] c = new double[6];
        for (PathIterator it = s.getPathIterator(null); !it.isDone(); it.next()) {
            switch (it.currentSegment(c)) {
                case PathIterator.SEG_MOVETO -> d.append('M').append(num(c[0])).append(' ').append(num(c[1]));
                case PathIterator.SEG_LINETO -> d.append('L').append(num(c[0])).append(' ').append(num(c[1]));
                case PathIterator.SEG_QUADTO -> d.append('Q').append(num(c[0])).append(' ').append(num(c[1])).append(' ').append(num(c[2]))
                    .append(' ').append(num(c[3]));
                case PathIterator.SEG_CUBICTO -> d.append('C').append(num(c[0])).append(' ').append(num(c[1])).append(' ').append(num(c[2]))
                    .append(' ').append(num(c[3])).append(' ').append(num(c[4])).append(' ').append(num(c[5]));
                default -> d.append('Z');
            }
        }
        return d.toString();
    }

    /** A number as short as it can be written: 12, 12.5, 12.25 (never "NaN": such a point is a bug to see). */
    static String num(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.005) {
            final long r = Math.round(v);
            return Long.toString(r == 0 ? 0 : r);
        }
        String s = String.format(Locale.ROOT, "%.2f", v);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    private static String hex(Color c) {
        return String.format(Locale.ROOT, "#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
    }

    static String esc(String s) {
        final StringBuilder b = new StringBuilder(s.length());
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> {
                    if (ch < 0x20 && ch != '\n' && ch != '\t') {
                        b.append(' ');
                    } else {
                        b.append(ch);
                    }
                }
            }
        }
        return b.toString();
    }
}
