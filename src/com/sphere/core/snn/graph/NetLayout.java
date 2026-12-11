package com.sphere.core.snn.graph;

import com.sphere.core.snn.SnnBrain;
import com.sphere.core.snn.SnnMind;

import java.awt.geom.Line2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Where each neuron goes, for each layout, and how readable the result is.
 *
 * <p>Every layout is deterministic: the same network is always drawn the same way, as the network always answers the
 * same (no random start, no seed to keep). The measures that make "auto" choose are computed on straight synapses, so
 * that layouts are compared on what they place, not on how their synapses are routed.
 */
final class NetLayout {

    private NetLayout() {
    }

    /** How a neuron is drawn: a box with its name inside, a disc named beside, a dot on a ring, a row of a matrix. */
    enum Style { BOX, CIRCLE, DOT, MATRIX }

    /** A physics domain's lane. */
    record Lane(String domain, Rectangle2D.Double area) {
    }

    /** Where everything goes; the scene reads it. */
    static final class Geometry {
        NetDraw.Layout layout;
        Style style = Style.BOX;
        /** The neurons' centers, in the drawing's units. */
        final Map<String, Point2D.Double> at = new LinkedHashMap<>();
        /** The neurons no synapse reaches, set aside in a dock. */
        final Set<String> docked = new LinkedHashSet<>();
        /** Each wired neuron's region (the anatomy's index). */
        final Map<String, Integer> community = new HashMap<>();
        /** ring: each neuron's angle, the ring's radius, each region's hub (the bundles go through it). */
        final Map<String, Double> angle = new HashMap<>();
        double radius;
        final Map<Integer, Point2D.Double> hubs = new HashMap<>();
        /** radial: the neuron at the center, and the rings {radius, synapses away} (-1: those no path reaches). */
        String focus;
        final List<double[]> rings = new ArrayList<>();
        /** lanes: one a physics domain. */
        final List<Lane> lanes = new ArrayList<>();
        /** matrix: the rows (and columns) in order, the regions' blocks {first, last, region}, a cell's side. */
        final List<String> order = new ArrayList<>();
        final List<int[]> blocks = new ArrayList<>();
        double cell = 18;
        /** Bundled synapses: their route from center to center (B-spline controls on a ring, a polyline otherwise). */
        final Map<String, List<Point2D.Double>> routes = new HashMap<>();
        boolean splineRoutes;
        /** fisheye: how much larger each neuron is drawn. */
        final Map<String, Double> magnify = new HashMap<>();
        /** A frame of a transition: neither decorations nor bundles, which belong to where the neurons arrive. */
        boolean moving;
        NetDraw.Quality quality;
        /** auto: every layout measured, clearest first. */
        final List<NetDraw.Quality> candidates = new ArrayList<>();

        Geometry copy(boolean routesToo) {
            final Geometry c = new Geometry();
            c.layout = layout;
            c.style = style;
            at.forEach((k, v) -> c.at.put(k, new Point2D.Double(v.x, v.y)));
            c.docked.addAll(docked);
            c.community.putAll(community);
            c.angle.putAll(angle);
            c.radius = radius;
            c.hubs.putAll(hubs);
            c.focus = focus;
            c.rings.addAll(rings);
            c.lanes.addAll(lanes);
            c.order.addAll(order);
            c.blocks.addAll(blocks);
            c.cell = cell;
            if (routesToo) {
                routes.forEach((k, v) -> {
                    final List<Point2D.Double> r = new ArrayList<>(v.size());
                    v.forEach(p -> r.add(new Point2D.Double(p.x, p.y)));
                    c.routes.put(k, r);
                });
            }
            c.splineRoutes = splineRoutes;
            c.magnify.putAll(magnify);
            c.moving = moving;
            c.quality = quality;
            c.candidates.addAll(candidates);
            return c;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The network as the layouts read it
    // ------------------------------------------------------------------------------------------------------------------

    /** The wired neurons, indexed, with their regions; the synapses between them counted in hops (once, when asked). */
    static final class Topology {
        final SnnBrain.Net net;
        final SnnBrain.Anatomy anatomy;
        final List<String> wired;
        final Map<String, Integer> index = new HashMap<>();
        final Map<String, Integer> community = new HashMap<>();
        private int[][] hops;

        Topology(SnnBrain.Net net, SnnBrain.Anatomy anatomy) {
            this.net = net;
            this.anatomy = anatomy;
            this.wired = net.wired();
            for (int i = 0; i < wired.size(); i++) {
                index.put(wired.get(i), i);
            }
            for (int c = 0; c < anatomy.communities().size(); c++) {
                for (String m : anatomy.communities().get(c)) {
                    community.put(m, c);
                }
            }
        }

        double pagerank(String v) {
            return anatomy.pagerank().getOrDefault(v, 0.0);
        }

        /** The synapses between every two wired neurons, either way (-1: no path). */
        int[][] hops() {
            if (hops == null) {
                final int n = wired.size();
                hops = new int[n][n];
                for (int s = 0; s < n; s++) {
                    java.util.Arrays.fill(hops[s], -1);
                    hops[s][s] = 0;
                    final Deque<Integer> q = new ArrayDeque<>(List.of(s));
                    while (!q.isEmpty()) {
                        final int v = q.poll();
                        for (String u : net.neighbors(wired.get(v))) {
                            final Integer w = index.get(u);
                            if (w != null && hops[s][w] < 0) {
                                hops[s][w] = hops[s][v] + 1;
                                q.add(w);
                            }
                        }
                    }
                }
            }
            return hops;
        }

        /** Where most data ends up: the center a radial drawing starts from. */
        String central() {
            return wired.stream().max(Comparator.comparingDouble(this::pagerank).thenComparing(Comparator.reverseOrder())).orElse(null);
        }

        /** The wired neurons in pieces no synapse joins, the largest first. */
        List<List<String>> components() {
            final Set<String> seen = new java.util.HashSet<>();
            final List<List<String>> out = new ArrayList<>();
            for (String v : wired) {
                if (!seen.add(v)) {
                    continue;
                }
                final List<String> piece = new ArrayList<>(List.of(v));
                final Deque<String> q = new ArrayDeque<>(List.of(v));
                while (!q.isEmpty()) {
                    for (String u : net.neighbors(q.poll())) {
                        if (index.containsKey(u) && seen.add(u)) {
                            piece.add(u);
                            q.add(u);
                        }
                    }
                }
                out.add(piece);
            }
            out.sort(Comparator.comparingInt((List<String> p) -> -p.size()).thenComparing(p -> p.get(0)));
            return out;
        }

        /**
         * The regions, each by PageRank, in an order where the regions most joined by synapses sit side by side (from
         * the largest, the next always the one most joined to the last): around a ring their bundles stay short, along
         * a matrix's diagonal their blocks meet.
         */
        List<List<String>> blocks() {
            final List<List<String>> regions = new ArrayList<>();
            for (List<String> c : anatomy.communities()) {
                final List<String> m = new ArrayList<>(c.stream().filter(index::containsKey).toList());
                m.sort(Comparator.comparingDouble((String v) -> -pagerank(v)).thenComparing(v -> v));
                if (!m.isEmpty()) {
                    regions.add(m);
                }
            }
            if (regions.size() <= 2) {
                return regions;
            }
            final int k = regions.size();
            final Map<String, Integer> of = new HashMap<>();
            for (int r = 0; r < k; r++) {
                for (String v : regions.get(r)) {
                    of.put(v, r);
                }
            }
            final double[][] w = new double[k][k];
            for (SnnBrain.Synapse s : net.synapses) {
                final Integer a = of.get(s.from());
                final Integer b = of.get(s.to());
                if (a != null && b != null && !a.equals(b)) {
                    w[a][b]++;
                    w[b][a]++;
                }
            }
            final List<List<String>> chain = new ArrayList<>(List.of(regions.get(0)));
            final boolean[] used = new boolean[k];
            used[0] = true;
            int last = 0;
            for (int step = 1; step < k; step++) {
                int best = -1;
                for (int j = 0; j < k; j++) {
                    if (!used[j] && (best < 0 || w[last][j] > w[last][best]
                            || w[last][j] == w[last][best] && regions.get(j).size() > regions.get(best).size())) {
                        best = j;
                    }
                }
                used[best] = true;
                chain.add(regions.get(best));
                last = best;
            }
            return chain;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Layouts
    // ------------------------------------------------------------------------------------------------------------------

    /** The layouts "auto" weighs. The matrix is not one of them: it has no crossings to count, only another way to read. */
    static final List<NetDraw.Layout> MEASURED = List.of(NetDraw.Layout.LAYERS, NetDraw.Layout.ORGANIC, NetDraw.Layout.LANES,
        NetDraw.Layout.RADIAL, NetDraw.Layout.RING);

    static Geometry of(SnnBrain.Net net, SnnBrain.Anatomy anatomy, NetDraw.Options o) {
        final Topology t = new Topology(net, anatomy);
        if (o.layout == NetDraw.Layout.AUTO) {
            final List<Geometry> tried = new ArrayList<>();
            for (NetDraw.Layout l : MEASURED) {
                final Geometry g = build(t, o, l);
                g.quality = measure(t, g);
                tried.add(g);
            }
            tried.sort(Comparator.comparingDouble((Geometry g) -> g.quality.score()).thenComparing(g -> g.layout.ordinal()));
            final Geometry best = tried.get(0);
            tried.forEach(g -> best.candidates.add(g.quality));
            finish(t, o, best);
            return best;
        }
        final Geometry g = build(t, o, o.layout);
        if (g.style != Style.MATRIX) {
            g.quality = measure(t, g);
        }
        finish(t, o, g);
        return g;
    }

    private static void finish(Topology t, NetDraw.Options o, Geometry g) {
        if (o.edges == NetDraw.Edges.BUNDLED && g.style != Style.MATRIX) {
            bundle(t, g);
        }
        if (o.unwired && g.style != Style.MATRIX) {
            dock(t, g);
        }
    }

    private static Geometry build(Topology t, NetDraw.Options o, NetDraw.Layout l) {
        final Geometry g = new Geometry();
        g.layout = l;
        g.community.putAll(t.community);
        switch (l) {
            case LAYERS -> layers(t, g);
            case ORGANIC -> organic(t, g);
            case RADIAL -> radial(t, g, o.focus);
            case RING -> ring(t, g);
            case LANES -> lanes(t, g);
            case MATRIX -> matrix(t, g);
            default -> throw new IllegalStateException("no layout " + l);
        }
        return g;
    }

    /** Columns by how far each neuron is from where data enters (SnnBrain.layers): the window's first picture. */
    private static void layers(Topology t, Geometry g) {
        g.style = Style.BOX;
        int x = 0;
        for (List<String> layer : SnnBrain.layers(t.net)) {
            for (int r = 0; r < layer.size(); r++) {
                g.at.put(layer.get(r), new Point2D.Double(x * 190.0, r * 64.0 - (layer.size() - 1) * 32.0));
            }
            x++;
        }
    }

    /** A synapse's length in an organic drawing. */
    static final double HOP = 130;

    /**
     * Stress majorization (Gansner, Koren and North, 2004): every two neurons as far apart as the synapses between
     * them, the error weighed by 1/d² so that neighbors count most. Started from classical MDS, so the same network
     * always lands the same; neurons of a region asked a little closer, of two regions a little further; then turned so
     * that data flows to the right, and pushed apart where two would touch.
     */
    private static void organic(Topology t, Geometry g) {
        g.style = Style.CIRCLE;
        final List<Map<String, Point2D.Double>> pieces = new ArrayList<>();
        for (List<String> piece : t.components()) {
            pieces.add(stress(t, piece));
        }
        pack(g, pieces);
    }

    /**
     * One piece of the network by stress majorization. Each piece is drawn on its own: two pieces no synapse joins
     * have no distance to keep, and drawn together the small one was thrown to the far side of the page.
     */
    private static Map<String, Point2D.Double> stress(Topology t, List<String> piece) {
        final int n = piece.size();
        final int[][] h = t.hops();
        final double[][] D = new double[n][n];
        final double[][] W = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                final int k = Math.max(1, h[t.index.get(piece.get(i))][t.index.get(piece.get(j))]);
                double d = HOP * k;
                if (k >= 2) {
                    final boolean same = java.util.Objects.equals(t.community.get(piece.get(i)), t.community.get(piece.get(j)));
                    d *= same ? 0.88 : 1.06;
                }
                D[i][j] = D[j][i] = d;
                W[i][j] = W[j][i] = 1 / (d * d);
            }
        }
        final double[][] X = classicalMds(D);
        smacof(X, D, W, 800);
        final Map<String, Integer> local = new HashMap<>();
        for (int i = 0; i < n; i++) {
            local.put(piece.get(i), i);
        }
        orient(t.net, local, X);
        separate(X, 58);
        final Map<String, Point2D.Double> out = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            out.put(piece.get(i), new Point2D.Double(X[i][0], X[i][1]));
        }
        return out;
    }

    /** The first piece where it is, the others in a row under it, largest first (Graphviz's pack, simply). */
    private static void pack(Geometry g, List<Map<String, Point2D.Double>> pieces) {
        if (pieces.isEmpty()) {
            return;
        }
        g.at.putAll(pieces.get(0));
        if (pieces.size() == 1) {
            return;
        }
        final double gap = 120;
        final Rectangle2D main = extent(pieces.get(0).values());
        double x = main.getMinX();
        final double y = main.getMaxY() + gap;
        for (int k = 1; k < pieces.size(); k++) {
            final Rectangle2D b = extent(pieces.get(k).values());
            final double dx = x - b.getMinX();
            final double dy = y - b.getMinY();
            pieces.get(k).forEach((v, p) -> g.at.put(v, new Point2D.Double(p.x + dx, p.y + dy)));
            x += b.getWidth() + gap;
        }
    }

    private static Rectangle2D extent(java.util.Collection<Point2D.Double> pts) {
        double x0 = Double.MAX_VALUE;
        double y0 = Double.MAX_VALUE;
        double x1 = -Double.MAX_VALUE;
        double y1 = -Double.MAX_VALUE;
        for (Point2D.Double p : pts) {
            x0 = Math.min(x0, p.x);
            y0 = Math.min(y0, p.y);
            x1 = Math.max(x1, p.x);
            y1 = Math.max(y1, p.y);
        }
        return pts.isEmpty() ? new Rectangle2D.Double() : new Rectangle2D.Double(x0, y0, x1 - x0, y1 - y0);
    }

    /** Classical MDS: the two main axes of the doubly centered squared distances (power iteration, shifted to be safe). */
    static double[][] classicalMds(double[][] D) {
        final int n = D.length;
        final double[][] X = new double[n][2];
        if (n <= 1) {
            return X;
        }
        if (n == 2) {
            X[0][0] = -D[0][1] / 2;
            X[1][0] = D[0][1] / 2;
            return X;
        }
        final double[] row = new double[n];
        double all = 0;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                final double s = D[i][j] * D[i][j];
                row[i] += s;
                all += s;
            }
        }
        for (int i = 0; i < n; i++) {
            row[i] /= n;
        }
        all /= (double) n * n;
        final double[][] B = new double[n][n];
        double shift = 0;
        for (int i = 0; i < n; i++) {
            double s = 0;
            for (int j = 0; j < n; j++) {
                B[i][j] = -0.5 * (D[i][j] * D[i][j] - row[i] - row[j] + all);
                s += Math.abs(B[i][j]);
            }
            shift = Math.max(shift, s);
        }
        final double[] v1 = eigenvector(B, shift, null);
        final double[] v2 = eigenvector(B, shift, v1);
        final double l1 = rayleigh(B, v1);
        final double l2 = rayleigh(B, v2);
        if (!(l1 > 1e-9)) {                                 // nothing to read: a circle to start from
            for (int i = 0; i < n; i++) {
                X[i][0] = n * 20 * Math.cos(2 * Math.PI * i / n);
                X[i][1] = n * 20 * Math.sin(2 * Math.PI * i / n);
            }
            return X;
        }
        final double s1 = Math.sqrt(l1);
        final double s2 = Math.sqrt(Math.max(l2, 0));
        for (int i = 0; i < n; i++) {
            X[i][0] = s1 * v1[i];
            X[i][1] = s2 > 1e-6 ? s2 * v2[i] : ((i * 37) % 11 - 5);    // a path: off the line, so that it can bend
        }
        return X;
    }

    private static double[] eigenvector(double[][] B, double shift, double[] against) {
        final int n = B.length;
        double[] v = new double[n];
        for (int i = 0; i < n; i++) {
            v[i] = 1 + ((i * 7919) % 13) / 13.0;
        }
        orthogonal(v, against);
        normalize(v);
        for (int it = 0; it < 4000; it++) {
            final double[] w = new double[n];
            for (int i = 0; i < n; i++) {
                double s = shift * v[i];
                for (int j = 0; j < n; j++) {
                    s += B[i][j] * v[j];
                }
                w[i] = s;
            }
            orthogonal(w, against);
            if (normalize(w) == 0) {
                return v;
            }
            double moved = 0;
            for (int i = 0; i < n; i++) {
                moved = Math.max(moved, Math.abs(w[i] - v[i]));
            }
            v = w;
            if (moved < 1e-12) {
                break;
            }
        }
        return v;
    }

    private static void orthogonal(double[] v, double[] against) {
        if (against == null) {
            return;
        }
        double d = 0;
        for (int i = 0; i < v.length; i++) {
            d += v[i] * against[i];
        }
        for (int i = 0; i < v.length; i++) {
            v[i] -= d * against[i];
        }
    }

    private static double normalize(double[] v) {
        double s = 0;
        for (double x : v) {
            s += x * x;
        }
        s = Math.sqrt(s);
        if (s == 0) {
            return 0;
        }
        for (int i = 0; i < v.length; i++) {
            v[i] /= s;
        }
        return s;
    }

    private static double rayleigh(double[][] B, double[] v) {
        double s = 0;
        for (int i = 0; i < v.length; i++) {
            for (int j = 0; j < v.length; j++) {
                s += v[i] * B[i][j] * v[j];
            }
        }
        return s;
    }

    /** SMACOF's localized update, neuron after neuron, until no neuron moves more than a hundredth of a unit. */
    static void smacof(double[][] X, double[][] D, double[][] W, int iterations) {
        final int n = X.length;
        for (int it = 0; it < iterations; it++) {
            double moved = 0;
            for (int i = 0; i < n; i++) {
                double sx = 0;
                double sy = 0;
                double sw = 0;
                for (int j = 0; j < n; j++) {
                    if (j == i) {
                        continue;
                    }
                    double dx = X[i][0] - X[j][0];
                    double dy = X[i][1] - X[j][1];
                    double dist = Math.hypot(dx, dy);
                    if (dist < 1e-6) {                      // two on one point: apart, the same way every time
                        dx = i < j ? 1e-3 : -1e-3;
                        dy = 1e-3 * ((i + j) % 3 - 1);
                        dist = Math.hypot(dx, dy);
                    }
                    final double w = W[i][j];
                    sx += w * (X[j][0] + D[i][j] * dx / dist);
                    sy += w * (X[j][1] + D[i][j] * dy / dist);
                    sw += w;
                }
                if (sw == 0) {
                    continue;
                }
                final double nx = sx / sw;
                final double ny = sy / sw;
                moved = Math.max(moved, Math.hypot(nx - X[i][0], ny - X[i][1]));
                X[i][0] = nx;
                X[i][1] = ny;
            }
            if (moved < 0.01) {
                break;
            }
        }
    }

    /** Turned so that data flows to the right as in every other drawing; with no direction, wider than tall. */
    private static void orient(SnnBrain.Net net, Map<String, Integer> index, double[][] X) {
        double fx = 0;
        double fy = 0;
        int count = 0;
        for (SnnBrain.Synapse s : net.synapses) {
            final Integer a = index.get(s.from());
            final Integer b = index.get(s.to());
            if (s.both() || a == null || b == null) {
                continue;
            }
            final double dx = X[b][0] - X[a][0];
            final double dy = X[b][1] - X[a][1];
            final double d = Math.hypot(dx, dy);
            if (d > 1e-9) {
                fx += dx / d;
                fy += dy / d;
                count++;
            }
        }
        double mx = 0;
        double my = 0;
        for (double[] p : X) {
            mx += p[0] / X.length;
            my += p[1] / X.length;
        }
        final double angle;
        if (count > 0 && Math.hypot(fx, fy) > 0.25 * count) {
            angle = Math.atan2(fy, fx);
        } else {
            double sxx = 0;
            double syy = 0;
            double sxy = 0;
            for (double[] p : X) {
                sxx += (p[0] - mx) * (p[0] - mx);
                syy += (p[1] - my) * (p[1] - my);
                sxy += (p[0] - mx) * (p[1] - my);
            }
            angle = 0.5 * Math.atan2(2 * sxy, sxx - syy);
        }
        final double c = Math.cos(-angle);
        final double s = Math.sin(-angle);
        for (double[] p : X) {
            final double x = p[0] - mx;
            final double y = p[1] - my;
            p[0] = c * x - s * y;
            p[1] = s * x + c * y;
        }
    }

    /** Neurons closer than {@code min} pushed apart, half each, a few rounds. */
    private static void separate(double[][] X, double min) {
        for (int it = 0; it < 120; it++) {
            boolean any = false;
            for (int i = 0; i < X.length; i++) {
                for (int j = i + 1; j < X.length; j++) {
                    double dx = X[j][0] - X[i][0];
                    double dy = X[j][1] - X[i][1];
                    double d = Math.hypot(dx, dy);
                    if (d >= min) {
                        continue;
                    }
                    if (d < 1e-6) {
                        dx = 1;
                        dy = (i + j) % 2 == 0 ? 0.5 : -0.5;
                        d = Math.hypot(dx, dy);
                    }
                    final double push = (min - d) / 2;
                    X[i][0] -= push * dx / d;
                    X[i][1] -= push * dy / d;
                    X[j][0] += push * dx / d;
                    X[j][1] += push * dy / d;
                    any = true;
                }
            }
            if (!any) {
                return;
            }
        }
    }

    /** The radius of a radial drawing's first ring. */
    static final double RING_STEP = 170;

    /**
     * One neuron at the center, the others on rings by how many synapses away (the breadth-first tree), each subtree
     * given a wedge as wide as the leaves it holds (Eades), its branches ordered by region so that a region stays
     * together; a ring is made larger when it holds too many to sit apart.
     */
    private static void radial(Topology t, Geometry g, String wanted) {
        g.style = Style.CIRCLE;
        if (t.wired.isEmpty()) {
            return;
        }
        final String f = wanted != null && t.index.containsKey(wanted) ? wanted : t.central();
        g.focus = f;
        final Map<String, Integer> depth = new HashMap<>();
        final Map<String, List<String>> kids = new HashMap<>();
        final Deque<String> q = new ArrayDeque<>(List.of(f));
        depth.put(f, 0);
        while (!q.isEmpty()) {
            final String v = q.poll();
            for (String u : t.net.neighbors(v)) {
                if (t.index.containsKey(u) && !depth.containsKey(u)) {
                    depth.put(u, depth.get(v) + 1);
                    kids.computeIfAbsent(v, k -> new ArrayList<>()).add(u);
                    q.add(u);
                }
            }
        }
        kids.values().forEach(c -> c.sort(Comparator.comparingInt((String v) -> t.community.getOrDefault(v, 99)).thenComparing(v -> v)));
        final Map<String, Integer> leaves = new HashMap<>();
        countLeaves(f, kids, leaves);
        final Map<String, Double> theta = new HashMap<>();
        wedge(f, -Math.PI / 2, 1.5 * Math.PI, kids, leaves, theta);
        int deepest = 0;
        for (int d : depth.values()) {
            deepest = Math.max(deepest, d);
        }
        final int[] count = new int[deepest + 1];
        depth.values().forEach(d -> count[d]++);
        final double[] r = new double[deepest + 2];
        for (int k = 1; k <= deepest; k++) {
            r[k] = Math.max(Math.max(k * RING_STEP, count[k] * 54 / (2 * Math.PI)), r[k - 1] + 0.75 * RING_STEP);
            g.rings.add(new double[] {r[k], k});
        }
        for (Map.Entry<String, Integer> e : depth.entrySet()) {
            final double a = theta.getOrDefault(e.getKey(), 0.0);
            final double rad = r[e.getValue()];
            g.at.put(e.getKey(), new Point2D.Double(rad * Math.cos(a), rad * Math.sin(a)));
        }
        // what no path reaches from the center: its pieces drawn on their own, under the rings (a ring of its own
        // drew their synapses across the whole drawing)
        final List<Map<String, Point2D.Double>> pieces = new ArrayList<>();
        pieces.add(new LinkedHashMap<>(g.at));
        for (List<String> piece : t.components()) {
            if (!depth.containsKey(piece.get(0))) {
                pieces.add(stress(t, piece));
            }
        }
        g.at.clear();
        pack(g, pieces);
        // the order the map was filled in is the order the scene draws: the center last, on top
        final Point2D.Double center = g.at.remove(f);
        g.at.put(f, center);
    }

    private static int countLeaves(String v, Map<String, List<String>> kids, Map<String, Integer> leaves) {
        final List<String> c = kids.get(v);
        int n = 0;
        if (c == null) {
            n = 1;
        } else {
            for (String k : c) {
                n += countLeaves(k, kids, leaves);
            }
        }
        leaves.put(v, n);
        return n;
    }

    private static void wedge(String v, double a0, double a1, Map<String, List<String>> kids, Map<String, Integer> leaves,
                              Map<String, Double> theta) {
        theta.put(v, (a0 + a1) / 2);
        final List<String> c = kids.get(v);
        if (c == null) {
            return;
        }
        double a = a0;
        final double total = leaves.get(v);
        for (String k : c) {
            final double span = (a1 - a0) * leaves.get(k) / total;
            wedge(k, a, a + span, kids, leaves, theta);
            a += span;
        }
    }

    /**
     * The regions around a circle, a gap between two; inside a region, each neuron turned toward the neurons it joins
     * elsewhere (circular barycenters, a few sweeps), which uncrosses the bundles. Each region's hub sits inside the
     * ring, where its bundles gather.
     */
    private static void ring(Topology t, Geometry g) {
        g.style = Style.DOT;
        final List<List<String>> blocks = new ArrayList<>();
        t.blocks().forEach(b -> blocks.add(new ArrayList<>(b)));
        if (blocks.isEmpty()) {
            return;
        }
        final Map<String, Integer> blockOf = new HashMap<>();
        int n = 0;
        for (int b = 0; b < blocks.size(); b++) {
            for (String v : blocks.get(b)) {
                blockOf.put(v, b);
            }
            n += blocks.get(b).size();
        }
        final int total = n + (blocks.size() > 1 ? blocks.size() : 0);
        Map<String, Double> angle = ringAngles(blocks, total);
        for (int sweep = 0; sweep < 6; sweep++) {
            for (int b = 0; b < blocks.size(); b++) {
                final List<String> block = blocks.get(b);
                double cx = 0;
                double cy = 0;
                for (String v : block) {
                    cx += Math.cos(angle.get(v));
                    cy += Math.sin(angle.get(v));
                }
                final double middle = Math.atan2(cy, cx);
                final Map<String, Double> key = new HashMap<>();
                for (String v : block) {
                    double sx = 0;
                    double sy = 0;
                    for (String u : t.net.neighbors(v)) {
                        final Integer ub = blockOf.get(u);
                        if (ub != null && ub != b) {
                            sx += Math.cos(angle.get(u));
                            sy += Math.sin(angle.get(u));
                        }
                    }
                    final double toward = Math.abs(sx) + Math.abs(sy) < 1e-9 ? angle.get(v) : Math.atan2(sy, sx);
                    key.put(v, wrap(toward - middle));
                }
                block.sort(Comparator.comparingDouble((String v) -> key.get(v)).thenComparing(v -> v));
            }
            angle = ringAngles(blocks, total);
        }
        g.radius = Math.max(240, total * 30 / (2 * Math.PI));
        for (List<String> block : blocks) {
            double cx = 0;
            double cy = 0;
            for (String v : block) {
                final double a = angle.get(v);
                g.angle.put(v, a);
                g.at.put(v, new Point2D.Double(g.radius * Math.cos(a), g.radius * Math.sin(a)));
                cx += Math.cos(a);
                cy += Math.sin(a);
            }
            final double m = Math.atan2(cy, cx);
            g.hubs.put(t.community.getOrDefault(block.get(0), 0), new Point2D.Double(0.42 * g.radius * Math.cos(m), 0.42 * g.radius * Math.sin(m)));
        }
    }

    private static Map<String, Double> ringAngles(List<List<String>> blocks, int total) {
        final Map<String, Double> a = new HashMap<>();
        int slot = 0;
        for (List<String> block : blocks) {
            for (String v : block) {
                a.put(v, -Math.PI / 2 + 2 * Math.PI * slot++ / total);
            }
            if (blocks.size() > 1) {
                slot++;
            }
        }
        return a;
    }

    static double wrap(double a) {
        while (a <= -Math.PI) {
            a += 2 * Math.PI;
        }
        while (a > Math.PI) {
            a -= 2 * Math.PI;
        }
        return a;
    }

    /** The physics domains, in the order of the chain they make when the network does not say. */
    static final List<String> CHAIN = List.of("pdf", "generator", "event", "simulation", "jets", "io", "analysis", "ml",
        "statistics", "loops", "sphere", "other");

    static String domainOf(String v) {
        final String d = SnnMind.domain(v);
        return d.isEmpty() ? "other" : d;
    }

    /**
     * One lane per physics domain, in the order data goes through them, read from the network: the lanes sorted by
     * how deep their neurons sit in the flow (SnnBrain.layers), so that a pipeline from generation to statistics reads
     * left to right. Inside a lane, each neuron at the height of the neurons it joins (barycenters, a few sweeps).
     */
    private static void lanes(Topology t, Geometry g) {
        g.style = Style.BOX;
        final Map<String, Integer> layer = new HashMap<>();
        int d = 0;
        for (List<String> l : SnnBrain.layers(t.net)) {
            for (String v : l) {
                layer.put(v, d);
            }
            d++;
        }
        final Map<String, List<String>> byDomain = new LinkedHashMap<>();
        for (String v : t.wired) {
            byDomain.computeIfAbsent(domainOf(v), k -> new ArrayList<>()).add(v);
        }
        final List<String> canonical = new ArrayList<>(byDomain.keySet());
        canonical.sort(Comparator.comparingInt(CHAIN::indexOf));
        final List<String> lanes = laneOrder(t, canonical);
        for (List<String> m : byDomain.values()) {
            m.sort(Comparator.comparingInt((String v) -> layer.getOrDefault(v, 0)).thenComparing(v -> v));
        }
        final Map<String, Double> y = new HashMap<>();
        for (String dom : lanes) {
            stack(byDomain.get(dom), y);
        }
        for (int sweep = 0; sweep < 8; sweep++) {
            for (String dom : lanes) {
                final List<String> m = byDomain.get(dom);
                final Map<String, Double> bary = new HashMap<>();
                for (String v : m) {
                    double s = 0;
                    int c = 0;
                    for (String u : t.net.neighbors(v)) {
                        if (y.containsKey(u) && !domainOf(u).equals(dom)) {
                            s += y.get(u);
                            c++;
                        }
                    }
                    bary.put(v, c == 0 ? y.get(v) : s / c);
                }
                m.sort(Comparator.comparingDouble((String v) -> bary.get(v)).thenComparing(v -> v));
                stack(m, y);
            }
        }
        double top = Double.MAX_VALUE;
        double bottom = -Double.MAX_VALUE;
        for (int k = 0; k < lanes.size(); k++) {
            for (String v : byDomain.get(lanes.get(k))) {
                g.at.put(v, new Point2D.Double(k * 210.0, y.get(v)));
                top = Math.min(top, y.get(v));
                bottom = Math.max(bottom, y.get(v));
            }
        }
        if (lanes.isEmpty()) {
            return;
        }
        for (int k = 0; k < lanes.size(); k++) {
            g.lanes.add(new Lane(lanes.get(k), new Rectangle2D.Double(k * 210.0 - 96, top - 62, 192, bottom - top + 100)));
        }
    }

    /**
     * The order of the lanes that sends the fewest one-way synapses back to the left: the linear ordering problem,
     * solved exactly by dynamic programming over the sets of lanes already placed (a dozen domains: a few thousand
     * sets). Among orders as good, the one nearest the physics chain (pdf, generator, event, simulation...).
     */
    static List<String> laneOrder(Topology t, List<String> lanes) {
        final int n = lanes.size();
        if (n <= 1 || n > 18) {
            return lanes;
        }
        final Map<String, Integer> laneOf = new HashMap<>();
        for (String v : t.wired) {
            laneOf.put(v, lanes.indexOf(domainOf(v)));
        }
        final double[][] w = new double[n][n];                  // one-way synapses from lane i to lane j
        for (SnnBrain.Synapse s : t.net.synapses) {
            final Integer a = laneOf.get(s.from());
            final Integer b = laneOf.get(s.to());
            if (!s.both() && a != null && b != null && a >= 0 && b >= 0 && !a.equals(b)) {
                w[a][b]++;
            }
        }
        final int full = (1 << n) - 1;
        final double[] best = new double[full + 1];
        final int[] last = new int[full + 1];
        java.util.Arrays.fill(best, Double.POSITIVE_INFINITY);
        best[0] = 0;
        for (int mask = 0; mask < full; mask++) {
            if (best[mask] == Double.POSITIVE_INFINITY) {
                continue;
            }
            final int position = Integer.bitCount(mask);
            for (int j = 0; j < n; j++) {
                if ((mask >> j & 1) != 0) {
                    continue;
                }
                double c = best[mask] + 1e-3 * Math.abs(position - j);       // j's place in the chain: the tie-breaker
                for (int i = 0; i < n; i++) {
                    if ((mask >> i & 1) != 0) {
                        c += w[j][i];                                       // j's data going back to lanes on its left
                    }
                }
                final int next = mask | 1 << j;
                if (c < best[next] - 1e-12) {
                    best[next] = c;
                    last[next] = j;
                }
            }
        }
        final int[] seq = new int[n];
        int mask = full;
        for (int k = n - 1; k >= 0; k--) {
            seq[k] = last[mask];
            mask &= ~(1 << seq[k]);
        }
        final List<String> out = new ArrayList<>(n);
        for (int k : seq) {
            out.add(lanes.get(k));
        }
        return out;
    }

    private static void stack(List<String> m, Map<String, Double> y) {
        for (int r = 0; r < m.size(); r++) {
            y.put(m.get(r), r * 64.0 - (m.size() - 1) * 32.0);
        }
    }

    /** Rows and columns by region (the blocks of the ring), each region's neurons by how many synapses they have. */
    private static void matrix(Topology t, Geometry g) {
        g.style = Style.MATRIX;
        int first = 0;
        for (List<String> b : t.blocks()) {
            final List<String> m = new ArrayList<>(b);
            m.sort(Comparator.comparingInt((String v) -> -t.net.neighbors(v).size()).thenComparing(v -> v));
            g.order.addAll(m);
            g.blocks.add(new int[] {first, first + m.size() - 1, t.community.getOrDefault(m.get(0), 0)});
            first += m.size();
        }
        for (int i = 0; i < g.order.size(); i++) {
            g.at.put(g.order.get(i), new Point2D.Double(0, (i + 0.5) * g.cell));
        }
    }

    /** The neurons no synapse reaches, in three columns beside the drawing, where they say "not wired yet". */
    private static void dock(Topology t, Geometry g) {
        final List<String> rest = t.net.nodes.stream().filter(v -> !t.index.containsKey(v)).toList();
        if (rest.isEmpty()) {
            return;
        }
        double maxX = 0;
        double minY = 0;
        double maxY = 0;
        boolean first = true;
        for (Point2D.Double p : g.at.values()) {
            maxX = first ? p.x : Math.max(maxX, p.x);
            minY = first ? p.y : Math.min(minY, p.y);
            maxY = first ? p.y : Math.max(maxY, p.y);
            first = false;
        }
        for (double[] ring : g.rings) {
            maxX = Math.max(maxX, ring[0]);                  // a radial drawing's rings reach further than its neurons
        }
        final int cols = 3;
        final double cw = 128;
        final double rh = 38;
        final double x0 = maxX + (g.style == Style.BOX ? 175 : g.style == Style.DOT ? 260 : 150);
        final int rows = (rest.size() + cols - 1) / cols;
        final double y0 = (minY + maxY) / 2 - (rows - 1) * rh / 2;
        for (int k = 0; k < rest.size(); k++) {
            g.at.put(rest.get(k), new Point2D.Double(x0 + (k % cols) * cw, y0 + (double) (k / cols) * rh));
            g.docked.add(rest.get(k));
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Bundles
    // ------------------------------------------------------------------------------------------------------------------

    /** The synapses bundled: through the regions' hierarchy on a ring (Holten), by forces elsewhere (Holten and van Wijk). */
    private static void bundle(Topology t, Geometry g) {
        if (g.style == Style.DOT) {
            final Point2D.Double root = new Point2D.Double(0, 0);
            for (SnnBrain.Synapse s : t.net.synapses) {
                final Point2D.Double a = g.at.get(s.from());
                final Point2D.Double b = g.at.get(s.to());
                final Integer ca = g.community.get(s.from());
                final Integer cb = g.community.get(s.to());
                if (a == null || b == null || ca == null || cb == null) {
                    continue;
                }
                final Point2D.Double ha = g.hubs.get(ca);
                final Point2D.Double hb = g.hubs.get(cb);
                final List<Point2D.Double> ctrl = ca.equals(cb) ? List.of(a, ha, b) : List.of(a, ha, root, hb, b);
                g.routes.put(s.id(), NetBundle.straighten(ctrl, NetBundle.BETA));
            }
            g.splineRoutes = true;
            return;
        }
        final List<SnnBrain.Synapse> drawn = new ArrayList<>();
        final List<Point2D.Double[]> ends = new ArrayList<>();
        for (SnnBrain.Synapse s : t.net.synapses) {
            final Point2D.Double a = g.at.get(s.from());
            final Point2D.Double b = g.at.get(s.to());
            if (a != null && b != null && a.distance(b) > 1e-6) {
                drawn.add(s);
                ends.add(new Point2D.Double[] {a, b});
            }
        }
        final List<List<Point2D.Double>> routes = NetBundle.forceDirected(ends);
        for (int k = 0; k < drawn.size(); k++) {
            g.routes.put(drawn.get(k).id(), routes.get(k));
        }
        g.splineRoutes = false;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Measured
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * How readable a drawing is, on straight synapses: pairs that cross (not counting two that share a neuron), the
     * normalized stress at its best scale, the share of one-way synapses read left to right, neurons on one another.
     * The score weighs the stress by the number of synapses and a wrong-way synapse half a crossing.
     */
    static NetDraw.Quality measure(Topology t, Geometry g) {
        final List<String[]> seg = new ArrayList<>();
        for (SnnBrain.Synapse s : t.net.synapses) {
            if (g.at.containsKey(s.from()) && g.at.containsKey(s.to()) && !g.docked.contains(s.from()) && !g.docked.contains(s.to())) {
                seg.add(new String[] {s.from(), s.to()});
            }
        }
        int crossings = 0;
        for (int i = 0; i < seg.size(); i++) {
            for (int j = i + 1; j < seg.size(); j++) {
                final String[] a = seg.get(i);
                final String[] b = seg.get(j);
                if (a[0].equals(b[0]) || a[0].equals(b[1]) || a[1].equals(b[0]) || a[1].equals(b[1])) {
                    continue;
                }
                final Point2D.Double p1 = g.at.get(a[0]);
                final Point2D.Double p2 = g.at.get(a[1]);
                final Point2D.Double q1 = g.at.get(b[0]);
                final Point2D.Double q2 = g.at.get(b[1]);
                if (Line2D.linesIntersect(p1.x, p1.y, p2.x, p2.y, q1.x, q1.y, q2.x, q2.y)) {
                    crossings++;
                }
            }
        }
        // stress at the scale that suits the drawing best: s = Σ w d D / Σ w D², error Σ w (d - s D)² over Σ w (s D)²
        final int[][] h = t.hops();
        final List<double[]> pairs = new ArrayList<>();          // {drawn distance, synapses between}
        for (int i = 0; i < t.wired.size(); i++) {
            for (int j = i + 1; j < t.wired.size(); j++) {
                final Point2D.Double a = g.at.get(t.wired.get(i));
                final Point2D.Double b = g.at.get(t.wired.get(j));
                if (a != null && b != null && h[i][j] > 0) {
                    pairs.add(new double[] {a.distance(b), h[i][j]});
                }
            }
        }
        double num = 0;
        double den = 0;
        for (double[] p : pairs) {
            num += p[0] / p[1];                                  // w d D with w = 1/D²
            den += 1;                                            // w D²
        }
        double stress = 0;
        if (den > 0 && num > 0) {
            final double scale = num / den;
            double err = 0;
            double norm = 0;
            for (double[] p : pairs) {
                final double w = 1 / (p[1] * p[1]);
                final double ideal = scale * p[1];
                err += w * (p[0] - ideal) * (p[0] - ideal);
                norm += w * ideal * ideal;
            }
            stress = norm == 0 ? 0 : err / norm;
        }
        int directed = 0;
        int right = 0;
        for (SnnBrain.Synapse s : t.net.synapses) {
            final Point2D.Double a = g.at.get(s.from());
            final Point2D.Double b = g.at.get(s.to());
            if (s.both() || a == null || b == null) {
                continue;
            }
            directed++;
            if (b.x > a.x + 1) {
                right++;
            }
        }
        final double flow = directed == 0 ? 1 : (double) right / directed;
        int overlaps = 0;
        final List<String> placed = t.wired.stream().filter(g.at::containsKey).toList();
        for (int i = 0; i < placed.size(); i++) {
            for (int j = i + 1; j < placed.size(); j++) {
                final Point2D.Double a = g.at.get(placed.get(i));
                final Point2D.Double b = g.at.get(placed.get(j));
                final boolean touch = switch (g.style) {
                    case BOX -> Math.abs(a.x - b.x) < 128 && Math.abs(a.y - b.y) < 34;
                    case CIRCLE -> a.distance(b) < 44;
                    default -> a.distance(b) < 14;
                };
                if (touch) {
                    overlaps++;
                }
            }
        }
        final double score = crossings + 5.0 * overlaps + Math.max(10, seg.size()) * stress + 0.5 * directed * (1 - flow);
        return new NetDraw.Quality(g.layout, crossings, stress, flow, overlaps, score);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Moving and magnifying
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * A frame of the move from one drawing to another, eased in and out. From one radial drawing to another the
     * neurons turn about the center instead of crossing it (polar interpolation, after Yee et al.): a click on a
     * neuron brings it to the center along its ray while the rest of the network revolves around it.
     */
    static Geometry between(Geometry a, Geometry b, double t) {
        final double s = t <= 0 ? 0 : t >= 1 ? 1 : t * t * (3 - 2 * t);
        final Geometry g = b.copy(false);
        g.moving = true;
        final boolean polar = a.layout == NetDraw.Layout.RADIAL && b.layout == NetDraw.Layout.RADIAL;
        for (Map.Entry<String, Point2D.Double> e : b.at.entrySet()) {
            final Point2D.Double q = e.getValue();
            final Point2D.Double p = a.at.getOrDefault(e.getKey(), q);
            if (polar) {
                final double ra = Math.hypot(p.x, p.y);
                final double rb = Math.hypot(q.x, q.y);
                double ta = Math.atan2(p.y, p.x);
                double tb = Math.atan2(q.y, q.x);
                if (ra < 1e-6) {
                    ta = tb;
                }
                if (rb < 1e-6) {
                    tb = ta;
                }
                final double r = ra + (rb - ra) * s;
                final double th = ta + wrap(tb - ta) * s;
                g.at.put(e.getKey(), new Point2D.Double(r * Math.cos(th), r * Math.sin(th)));
            } else {
                g.at.put(e.getKey(), new Point2D.Double(p.x + (q.x - p.x) * s, p.y + (q.y - p.y) * s));
            }
        }
        return g;
    }

    /**
     * The drawing under a graphical fisheye lens (Sarkar and Brown): within {@code radius} of the focus, a point at
     * distance d moves to R·G(d/R), G(x) = (D+1)x/(Dx+1), so what is near the mouse spreads out while the rest keeps its
     * place; the neurons there are drawn larger by the lens' local magnification. Routes bend with it.
     */
    static Geometry fisheye(Geometry g, Point2D focus, double radius, double distortion) {
        final Geometry out = g.copy(true);
        for (Map.Entry<String, Point2D.Double> e : out.at.entrySet()) {
            final Point2D.Double p = e.getValue();
            final double d = p.distance(focus);
            final Point2D.Double q = lens(p, focus, radius, distortion);
            e.setValue(q);
            if (d < radius) {
                final double x = d / radius;
                final double slope = (distortion + 1) / Math.pow(distortion * x + 1, 2);
                out.magnify.put(e.getKey(), Math.max(0.85, Math.min(2.0, Math.sqrt(slope))));
            }
        }
        out.routes.replaceAll((k, v) -> {
            final List<Point2D.Double> r = new ArrayList<>(v.size());
            v.forEach(p -> r.add(lens(p, focus, radius, distortion)));
            return r;
        });
        out.hubs.replaceAll((k, v) -> lens(v, focus, radius, distortion));
        return out;
    }

    static Point2D.Double lens(Point2D.Double p, Point2D focus, double radius, double distortion) {
        final double dx = p.x - focus.getX();
        final double dy = p.y - focus.getY();
        final double d = Math.hypot(dx, dy);
        if (d >= radius || d < 1e-9) {
            return new Point2D.Double(p.x, p.y);
        }
        final double x = d / radius;
        final double nd = radius * (distortion + 1) * x / (distortion * x + 1);
        return new Point2D.Double(focus.getX() + dx * nd / d, focus.getY() + dy * nd / d);
    }
}
