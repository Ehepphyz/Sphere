package com.sphere.core.snn.feynman;

import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Where a diagram's vertices go. Its incoming legs end on the left, its outgoing legs on the right, evenly spaced;
 * every other vertex sits at the barycenter of its neighbors (Tutte's embedding, which draws a tree, or any planar
 * diagram whose free ends are on the outside, without a crossing). The order of the legs on each side is the one,
 * among all, whose drawing crosses least, keeps its vertices apart and its lines short; the vertices are then pushed
 * a little apart where they crowd, and lines joining the same two vertices bow out on both sides.
 */
public final class FeynLayout {

    private FeynLayout() {
    }

    /** Arranges a diagram whose incoming free ends are 'left' and outgoing free ends 'right'. */
    public static void arrange(FeynDiagram d, List<String> left, List<String> right) {
        final List<Vertex> internal = new ArrayList<>();
        for (Vertex v : d.vertices) {
            if (!left.contains(v.id) && !right.contains(v.id)) {
                internal.add(v);
            }
        }
        final Map<String, List<String>> adj = adjacency(d);
        final double width = Math.max(3.2, Math.min(6.5, 1.6 + 0.8 * internal.size()));
        List<String> bestL = left;
        List<String> bestR = right;
        double best = Double.MAX_VALUE;
        Map<String, double[]> bestPos = null;
        final List<List<String>> lp = permutations(left, 24);
        final List<List<String>> rp = permutations(right, 720);
        for (List<String> l : lp) {
            for (List<String> r : rp) {
                final Map<String, double[]> pos = new HashMap<>();
                ends(pos, l, 0);
                ends(pos, r, width);
                tutte(pos, internal, adj, width);
                final double s = score(d, pos);
                if (s < best - 1e-9) {
                    best = s;
                    bestL = l;
                    bestR = r;
                    bestPos = pos;
                }
            }
        }
        if (bestPos == null) {
            return;
        }
        relax(bestPos, internal, adj);
        for (Vertex v : d.vertices) {
            final double[] p = bestPos.get(v.id);
            if (p != null) {
                v.x = round(p[0]);
                v.y = round(p[1]);
            }
        }
        spreadParallel(d);
        d.info.put("layout", "legs " + String.join(" ", bestL) + " | " + String.join(" ", bestR));
    }

    /**
     * Arranges a diagram drawn by hand: its free ends that start a line are incoming (left), those that end one
     * outgoing (right), in the order of their height now.
     */
    public static void arrange(FeynDiagram d) {
        final List<String> left = new ArrayList<>();
        final List<String> right = new ArrayList<>();
        for (Line l : d.lines) {
            if (l.loop()) {
                continue;
            }
            final Vertex a = d.vertex(l.from);
            final Vertex b = d.vertex(l.to);
            if (a != null && d.external(a) && !left.contains(a.id) && !right.contains(a.id)) {
                left.add(a.id);
            } else if (b != null && d.external(b) && !left.contains(b.id) && !right.contains(b.id)) {
                right.add(b.id);
            }
        }
        if (left.isEmpty() && right.size() > 1) {
            left.add(right.remove(0));
        }
        left.sort((p, q) -> Double.compare(d.vertex(q).y, d.vertex(p).y));
        right.sort((p, q) -> Double.compare(d.vertex(q).y, d.vertex(p).y));
        if (left.isEmpty() && right.isEmpty()) {
            spreadParallel(d);       // a vacuum diagram: nothing to pin, its shape kept
            return;
        }
        arrange(d, left, right);
    }

    private static Map<String, List<String>> adjacency(FeynDiagram d) {
        final Map<String, List<String>> adj = new LinkedHashMap<>();
        for (Vertex v : d.vertices) {
            adj.put(v.id, new ArrayList<>());
        }
        for (Line l : d.lines) {
            if (l.loop() || !adj.containsKey(l.from) || !adj.containsKey(l.to)) {
                continue;
            }
            adj.get(l.from).add(l.to);
            adj.get(l.to).add(l.from);
        }
        return adj;
    }

    private static void ends(Map<String, double[]> pos, List<String> ids, double x) {
        final int k = ids.size();
        final double gap = k <= 2 ? 2.0 : Math.max(0.9, 3.2 / (k - 1));
        for (int i = 0; i < k; i++) {
            pos.put(ids.get(i), new double[]{x, (k - 1) / 2.0 * gap - i * gap});
        }
    }

    /** Each free vertex at the barycenter of its neighbors, solved by sweeps (Gauss-Seidel). */
    private static void tutte(Map<String, double[]> pos, List<Vertex> internal, Map<String, List<String>> adj, double width) {
        for (int i = 0; i < internal.size(); i++) {
            // a start spread along the middle, so that vertices with no pinned neighbor yet are apart
            pos.put(internal.get(i).id, new double[]{width * (i + 1) / (internal.size() + 1), 0.13 * ((i % 3) - 1)});
        }
        for (int sweep = 0; sweep < 400; sweep++) {
            double moved = 0;
            for (Vertex v : internal) {
                final List<String> nb = adj.get(v.id);
                if (nb == null || nb.isEmpty()) {
                    continue;
                }
                double sx = 0;
                double sy = 0;
                for (String n : nb) {
                    final double[] p = pos.get(n);
                    sx += p[0];
                    sy += p[1];
                }
                final double[] me = pos.get(v.id);
                final double nx = sx / nb.size();
                final double ny = sy / nb.size();
                moved += Math.abs(nx - me[0]) + Math.abs(ny - me[1]);
                me[0] = nx;
                me[1] = ny;
            }
            if (moved < 1e-7) {
                break;
            }
        }
    }

    /** Lower is better: crossings above all, then vertices crowding each other or a line, then length. */
    private static double score(FeynDiagram d, Map<String, double[]> pos) {
        double s = 0;
        final List<double[]> segs = new ArrayList<>();
        final List<String[]> ends = new ArrayList<>();
        for (Line l : d.lines) {
            if (l.loop()) {
                continue;
            }
            final double[] a = pos.get(l.from);
            final double[] b = pos.get(l.to);
            if (a == null || b == null) {
                continue;
            }
            segs.add(new double[]{a[0], a[1], b[0], b[1]});
            ends.add(new String[]{l.from, l.to});
            s += 0.25 * Math.hypot(a[0] - b[0], a[1] - b[1]);
        }
        for (int i = 0; i < segs.size(); i++) {
            for (int j = i + 1; j < segs.size(); j++) {
                if (shares(ends.get(i), ends.get(j))) {
                    continue;
                }
                if (cross(segs.get(i), segs.get(j))) {
                    s += 100;
                }
            }
        }
        final List<String> ids = new ArrayList<>(pos.keySet());
        for (int i = 0; i < ids.size(); i++) {
            final double[] p = pos.get(ids.get(i));
            for (int j = i + 1; j < ids.size(); j++) {
                final double[] q = pos.get(ids.get(j));
                final double dd = Math.hypot(p[0] - q[0], p[1] - q[1]);
                if (dd < 0.45) {
                    s += 40 * (0.45 - dd) / 0.45 + 10;
                }
            }
            for (int k = 0; k < segs.size(); k++) {
                final String[] e = ends.get(k);
                if (e[0].equals(ids.get(i)) || e[1].equals(ids.get(i))) {
                    continue;
                }
                final double dd = pointSegment(p[0], p[1], segs.get(k));
                if (dd < 0.25) {
                    s += 20;
                }
            }
        }
        return s;
    }

    private static boolean shares(String[] a, String[] b) {
        return a[0].equals(b[0]) || a[0].equals(b[1]) || a[1].equals(b[0]) || a[1].equals(b[1]);
    }

    static boolean cross(double[] p, double[] q) {
        final double d1 = orient(q[0], q[1], q[2], q[3], p[0], p[1]);
        final double d2 = orient(q[0], q[1], q[2], q[3], p[2], p[3]);
        final double d3 = orient(p[0], p[1], p[2], p[3], q[0], q[1]);
        final double d4 = orient(p[0], p[1], p[2], p[3], q[2], q[3]);
        return d1 * d2 < -1e-12 && d3 * d4 < -1e-12;
    }

    private static double orient(double ax, double ay, double bx, double by, double cx, double cy) {
        return (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
    }

    static double pointSegment(double px, double py, double[] s) {
        final double vx = s[2] - s[0];
        final double vy = s[3] - s[1];
        final double len2 = vx * vx + vy * vy;
        double t = len2 < 1e-12 ? 0 : ((px - s[0]) * vx + (py - s[1]) * vy) / len2;
        t = Math.max(0, Math.min(1, t));
        return Math.hypot(px - (s[0] + t * vx), py - (s[1] + t * vy));
    }

    /** The free vertices pushed apart where they crowd, still drawn to their neighbors. */
    private static void relax(Map<String, double[]> pos, List<Vertex> internal, Map<String, List<String>> adj) {
        for (int it = 0; it < 120; it++) {
            for (Vertex v : internal) {
                final double[] me = pos.get(v.id);
                final List<String> nb = adj.get(v.id);
                double tx = me[0];
                double ty = me[1];
                if (nb != null && !nb.isEmpty()) {
                    tx = 0;
                    ty = 0;
                    for (String n : nb) {
                        tx += pos.get(n)[0];
                        ty += pos.get(n)[1];
                    }
                    tx /= nb.size();
                    ty /= nb.size();
                }
                double rx = 0;
                double ry = 0;
                for (Map.Entry<String, double[]> e : pos.entrySet()) {
                    if (e.getKey().equals(v.id)) {
                        continue;
                    }
                    final double dx = me[0] - e.getValue()[0];
                    final double dy = me[1] - e.getValue()[1];
                    final double dd = Math.hypot(dx, dy);
                    if (dd < 0.9) {
                        final double push = (0.9 - dd) * 0.5;
                        rx += dd < 1e-6 ? push : dx / dd * push;
                        ry += dd < 1e-6 ? 0.3 * push : dy / dd * push;
                    }
                }
                me[0] += 0.5 * (tx - me[0]) + rx;
                me[1] += 0.5 * (ty - me[1]) + ry;
            }
        }
    }

    /** Lines joining the same two vertices bow out, one on each side (a self-energy's bubble, a box's sides). */
    public static void spreadParallel(FeynDiagram d) {
        final Map<String, List<Line>> pairs = new LinkedHashMap<>();
        for (Line l : d.lines) {
            if (l.loop()) {
                continue;
            }
            final String k = l.from.compareTo(l.to) < 0 ? l.from + "|" + l.to : l.to + "|" + l.from;
            pairs.computeIfAbsent(k, x -> new ArrayList<>()).add(l);
        }
        for (List<Line> group : pairs.values()) {
            if (group.size() < 2) {
                continue;
            }
            final int n = group.size();
            for (int i = 0; i < n; i++) {
                final Line l = group.get(i);
                if (l.bend != 0) {
                    continue;
                }
                double b = (n % 2 == 1) ? (i - (n - 1) / 2.0) * 0.45 : (i < n / 2 ? -1 : 1) * (0.5 + 0.3 * Math.abs(i - (n - 1) / 2.0) - 0.15);
                // the same sense for lines drawn the other way round
                final String first = group.get(0).from;
                if (!l.from.equals(first)) {
                    b = -b;
                }
                l.bend = round(b);
            }
        }
    }

    static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }

    private static List<List<String>> permutations(List<String> items, int max) {
        final List<List<String>> out = new ArrayList<>();
        permute(new ArrayList<>(items), 0, out, max);
        return out;
    }

    private static void permute(List<String> a, int k, List<List<String>> out, int max) {
        if (out.size() >= max) {
            return;
        }
        if (k >= a.size() - 1) {
            out.add(new ArrayList<>(a));
            return;
        }
        for (int i = k; i < a.size(); i++) {
            java.util.Collections.swap(a, k, i);
            permute(a, k + 1, out, max);
            java.util.Collections.swap(a, k, i);
        }
    }
}
