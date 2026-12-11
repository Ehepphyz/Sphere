package com.sphere.core.snn.graph;

import com.sphere.core.snn.SnnBrain;

import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Sphere Neural Network drawn every way it can be read, the same in the brain's window and in a file (':snn draw').
 *
 * <p>A drawing is made in three steps, each its own class: {@link NetLayout} places the neurons (six layouts, and
 * "auto", which measures them and keeps the clearest) and routes the synapses ({@link NetBundle} bundles them);
 * {@link NetScene} turns that geometry into a list of shapes and words, colored and sized by what the options ask; the
 * list is then painted on the screen or written as SVG or PNG. Nothing is drawn that the list does not hold, so the
 * window and the file cannot differ.
 *
 * <ul>
 *   <li><b>layers</b> -- data flowing left to right, each neuron one column after what feeds it;</li>
 *   <li><b>organic</b> -- stress majorization: neurons as far apart as the synapses between them, turned so that data
 *       still flows to the right;</li>
 *   <li><b>radial</b> -- one neuron at the center, the others on rings by how many synapses away;</li>
 *   <li><b>ring</b> -- the regions around a circle, the synapses bundled through the hierarchy of regions;</li>
 *   <li><b>lanes</b> -- one lane per physics domain, in the order data goes through them (read from the network);</li>
 *   <li><b>matrix</b> -- who feeds whom, a cell per synapse, regions as blocks;</li>
 *   <li><b>auto</b> -- every node-link layout measured (crossings, stress, flow, overlaps), the clearest kept.</li>
 * </ul>
 */
public final class NetDraw {

    private NetDraw() {
    }

    /** How the neurons are placed. */
    public enum Layout {
        LAYERS("layers", "Layers: data flow"),
        ORGANIC("organic", "Organic: stress"),
        RADIAL("radial", "Radial: focus"),
        RING("ring", "Ring: bundled regions"),
        LANES("lanes", "Physics lanes"),
        MATRIX("matrix", "Matrix"),
        AUTO("auto", "Auto: clearest measured");

        public final String id;
        public final String title;

        Layout(String id, String title) {
            this.id = id;
            this.title = title;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    /** What a neuron's color says. */
    public enum ColorBy {
        REGION("region", "Color: regions"),
        DOMAIN("domain", "Color: physics domains"),
        PAGERANK("pagerank", "Color: PageRank"),
        BETWEENNESS("betweenness", "Color: betweenness"),
        CORE("core", "Color: k-core"),
        PLATFORM("platform", "Color: platforms"),
        HEALTH("health", "Color: health");

        public final String id;
        public final String title;

        ColorBy(String id, String title) {
            this.id = id;
            this.title = title;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    /** What a neuron's size says (its area, not its radius: the eye reads areas). */
    public enum SizeBy {
        PAGERANK("pagerank", "Size: PageRank"),
        BETWEENNESS("betweenness", "Size: betweenness"),
        DEGREE("degree", "Size: degree"),
        UNIFORM("uniform", "Size: uniform");

        public final String id;
        public final String title;

        SizeBy(String id, String title) {
            this.id = id;
            this.title = title;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    /** How a synapse goes from one neuron to the other. */
    public enum Edges {
        CURVED("curved", "Synapses: curved"),
        STRAIGHT("straight", "Synapses: straight"),
        BUNDLED("bundled", "Synapses: bundled");

        public final String id;
        public final String title;

        Edges(String id, String title) {
            this.id = id;
            this.title = title;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    /** The value of an option by its word (or its constant's name), or why it is none. */
    static <E extends Enum<E>> E named(Class<E> type, String option, String word) {
        final List<String> known = new ArrayList<>();
        for (E e : type.getEnumConstants()) {
            final String id = idOf(e);
            if (id.equalsIgnoreCase(word.trim()) || e.name().equalsIgnoreCase(word.trim())) {
                return e;
            }
            known.add(id);
        }
        throw new IllegalArgumentException("--" + option + " is one of " + String.join(", ", known) + " (not '" + word + "')");
    }

    private static String idOf(Enum<?> e) {
        if (e instanceof Layout l) {
            return l.id;
        }
        if (e instanceof ColorBy c) {
            return c.id;
        }
        if (e instanceof SizeBy s) {
            return s.id;
        }
        return ((Edges) e).id;
    }

    /** What a drawing shows. The defaults are the window's first picture: layers, regions, sized by PageRank. */
    public static final class Options {
        public Layout layout = Layout.LAYERS;
        public ColorBy color = ColorBy.REGION;
        public SizeBy size = SizeBy.PAGERANK;
        public Edges edges = Edges.CURVED;
        /** The regions drawn as bubbles around their neurons. */
        public boolean hulls;
        public boolean labels = true;
        /** The neurons no synapse reaches yet, set aside. */
        public boolean unwired = true;
        /** What the network cannot lose: articulation points outlined twice, bridges underlaid in amber. */
        public boolean critical = true;
        public boolean legend = true;
        /** The window's own: data flowing along the synapses. */
        public boolean flow;
        /** The window's own: a lens that magnifies what the mouse is on. */
        public boolean fisheye;
        /** Files only (the window follows its theme). */
        public boolean dark;
        /** radial: the neuron at the center (null: the window's selection, else the one where most data ends up). */
        public String focus;

        public Options copy() {
            final Options o = new Options();
            o.layout = layout;
            o.color = color;
            o.size = size;
            o.edges = edges;
            o.hulls = hulls;
            o.labels = labels;
            o.unwired = unwired;
            o.critical = critical;
            o.legend = legend;
            o.flow = flow;
            o.fisheye = fisheye;
            o.dark = dark;
            o.focus = focus;
            return o;
        }

        /** The same drawing as a command: only what differs from the defaults (the window's flow and lens have no file). */
        public String command() {
            final Options d = new Options();
            final StringBuilder s = new StringBuilder(":snn draw");
            if (layout != d.layout) {
                s.append(" --layout ").append(layout.id);
            }
            if (color != d.color) {
                s.append(" --color ").append(color.id);
            }
            if (size != d.size) {
                s.append(" --size ").append(size.id);
            }
            if (edges != d.edges) {
                s.append(" --edges ").append(edges.id);
            }
            if (focus != null && !focus.isBlank() && layout == Layout.RADIAL) {
                s.append(" --focus ").append(focus);
            }
            if (hulls) {
                s.append(" --hulls");
            }
            if (!labels) {
                s.append(" --no-labels");
            }
            if (!unwired) {
                s.append(" --no-unwired");
            }
            if (!critical) {
                s.append(" --no-critical");
            }
            if (!legend) {
                s.append(" --no-legend");
            }
            if (dark) {
                s.append(" --dark");
            }
            return s.toString();
        }

        /** The options a command line gives; an unknown value is refused with the ones there are. */
        public static Options of(Map<String, String> flags) {
            final Options o = new Options();
            if (flags.containsKey("layout")) {
                o.layout = named(Layout.class, "layout", flags.get("layout"));
            }
            if (flags.containsKey("color")) {
                o.color = named(ColorBy.class, "color", flags.get("color"));
            }
            if (flags.containsKey("size")) {
                o.size = named(SizeBy.class, "size", flags.get("size"));
            }
            if (flags.containsKey("edges")) {
                o.edges = named(Edges.class, "edges", flags.get("edges"));
            }
            final String focus = flags.get("focus");
            o.focus = focus == null || focus.isBlank() ? null : focus.trim();
            if (o.focus != null && !flags.containsKey("layout")) {
                o.layout = Layout.RADIAL;                // a focus means a center
            }
            o.hulls = flags.containsKey("hulls");
            o.labels = !flags.containsKey("no-labels");
            o.unwired = !flags.containsKey("no-unwired");
            o.critical = !flags.containsKey("no-critical");
            o.legend = !flags.containsKey("no-legend");
            o.dark = flags.containsKey("dark");
            return o;
        }
    }

    /**
     * How readable a layout is, measured on straight synapses: the pairs of synapses that cross, the stress (how far
     * the drawn distances are from the synapses between neurons, 0 at best), the share of one-way synapses read left
     * to right, the neurons drawn over one another; and the score these make (lower is clearer).
     */
    public record Quality(Layout layout, int crossings, double stress, double flow, int overlaps, double score) {
        public String line() {
            return String.format(Locale.ROOT, "%-8s %4d crossings · stress %.2f · %3.0f%% left to right · %d overlaps · score %.1f",
                layout.id, crossings, stress, 100 * flow, overlaps, score);
        }
    }

    /** A drawing made: what it measured, and the same picture as SVG or PNG. */
    public static final class Drawing {
        final NetLayout.Geometry geometry;
        final NetScene.Scene scene;
        private final Options options;

        Drawing(NetLayout.Geometry geometry, NetScene.Scene scene, Options options) {
            this.geometry = geometry;
            this.scene = scene;
            this.options = options;
        }

        /** The layout drawn (the one auto chose). */
        public Layout layout() {
            return geometry.layout;
        }

        public Quality quality() {
            return geometry.quality;
        }

        /** auto: every layout measured, clearest first; otherwise the one drawn. */
        public List<Quality> measured() {
            return geometry.candidates.isEmpty() && geometry.quality != null ? List.of(geometry.quality) : geometry.candidates;
        }

        /** The neurons drawn. */
        public int neurons() {
            return scene.nodes.size();
        }

        public Rectangle2D bounds() {
            return scene.bounds;
        }

        public String svg() {
            return NetScene.svg(scene, options.command());
        }

        public BufferedImage png(double scale) {
            return NetScene.png(scene, scale);
        }
    }

    /** The network drawn as the options ask, outside any window. */
    public static Drawing draw(SnnBrain.Net net, SnnBrain.Anatomy anatomy, Options options) {
        final Options o = options.copy();
        if (o.focus != null) {
            final String id = net.resolve(o.focus);
            o.focus = id;
        }
        final NetLayout.Geometry g = NetLayout.of(net, anatomy, o);
        final NetScene.Scene s = NetScene.build(net, anatomy, o, g, new NetScene.State(), o.dark);
        return new Drawing(g, s, o);
    }
}
