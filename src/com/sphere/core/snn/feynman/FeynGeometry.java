package com.sphere.core.snn.feynman;

import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Style;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A diagram turned into what is drawn, the same for the screen, the PDF, the SVG and the PNG: polylines (with a
 * width and dashes), filled polygons (the arrows, the dots, the blobs) and labels, in the diagram's units (y upwards),
 * in the order they are painted. A photon's wave and a gluon's curls are computed along the line's path, straight or
 * bowed; its label goes on the side where there is most room, away from the rest of the diagram.
 */
public final class FeynGeometry {

    /** A polyline: x0 y0 x1 y1 ..., its width, its dashes (on, off; null for none), its color, the line it draws. */
    public record Stroke(double[] xy, double width, double[] dash, int rgb, String owner) {
    }

    /** A filled polygon. */
    public record Fill(double[] xy, int rgb, String owner) {
    }

    /**
     * A label: the point (x, y) is where the fraction (ax, ay) of its box lies (0, 0 its bottom left; 0.5, 0.5 its
     * center); plain text is set as it is, markup is read.
     */
    public record Text(double x, double y, String text, double size, double ax, double ay, int rgb, boolean plain, String owner) {
    }

    /** What is painted, in order: strokes, fills and texts. */
    public final List<Object> items = new ArrayList<>();
    /** Each line's path (before its waves or curls), for picking it with the mouse. */
    public final Map<String, double[]> paths = new LinkedHashMap<>();
    /** Where each line's label is (its anchor point). */
    public final Map<String, double[]> labelPoints = new LinkedHashMap<>();
    /** The side each line's label went to: 1 left of from -> to, -1 right (chosen when the line left it free). */
    public final Map<String, Integer> sides = new LinkedHashMap<>();
    private double minX = Double.MAX_VALUE;
    private double minY = Double.MAX_VALUE;
    private double maxX = -Double.MAX_VALUE;
    private double maxY = -Double.MAX_VALUE;

    /** The choices of a drawing. */
    public record Options(boolean labels, boolean momenta, boolean vertexDots, double textScale, String caption) {
        public static final Options DEFAULT = new Options(true, false, false, 1.0, null);

        public Options withCaption(String c) {
            return new Options(labels, momenta, vertexDots, textScale, c);
        }

        public Options withMomenta(boolean m) {
            return new Options(labels, m, vertexDots, textScale, caption);
        }
    }

    public static final double LINE = 0.024;
    static final double AMP = 0.075;
    static final double CURL = 0.07;
    static final double TEXT = 0.30;
    static final int INK = 0x000000;

    private FeynGeometry() {
    }

    public double[] bounds() {
        if (minX > maxX) {
            return new double[]{0, 0, 1, 1};
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    public static FeynGeometry of(FeynDiagram d) {
        return of(d, Options.DEFAULT);
    }

    public static FeynGeometry of(FeynDiagram d, Options o) {
        final FeynGeometry g = new FeynGeometry();
        final Map<String, Path> base = new LinkedHashMap<>();
        for (Line l : d.lines) {
            final Path p = path(d, l);
            if (p != null) {
                base.put(l.id, p);
                g.paths.put(l.id, p.xy());
            }
        }
        double cx = 0;
        double cy = 0;
        for (Vertex v : d.vertices) {
            cx += v.x;
            cy += v.y;
        }
        if (!d.vertices.isEmpty()) {
            cx /= d.vertices.size();
            cy /= d.vertices.size();
        }
        final List<Object> texts = new ArrayList<>();
        // the lines
        for (Line l : d.lines) {
            final Path p = base.get(l.id);
            if (p == null) {
                continue;
            }
            final int rgb = l.color == 0 ? INK : l.color;
            switch (l.style) {
                case PHOTON, BOSON -> g.add(new Stroke(wave(p), LINE, null, rgb, l.id));
                case GLUON -> g.add(new Stroke(curls(p), LINE, null, rgb, l.id));
                case SCALAR, CHARGED_SCALAR -> g.add(new Stroke(p.xy(), LINE, new double[]{0.11, 0.075}, rgb, l.id));
                case GHOST -> g.add(new Stroke(p.xy(), LINE * 1.5, new double[]{0.0001, 0.075}, rgb, l.id));
                case DOUBLE -> {
                    g.add(new Stroke(p.offset(0.032), LINE, null, rgb, l.id));
                    g.add(new Stroke(p.offset(-0.032), LINE, null, rgb, l.id));
                }
                default -> g.add(new Stroke(p.xy(), LINE, null, rgb, l.id));
            }
            if (l.arrow != 0) {
                g.add(new Fill(arrowHead(p, p.length() / 2, l.arrow, 0.18, 0.068), rgb, l.id));
            }
            // its label, and its momentum on the other side
            final int side = l.labelSide != 0 ? l.labelSide : autoSide(d, l, p, base, cx, cy);
            g.sides.put(l.id, side);
            final double off = labelOffset(l.style, side);
            final double s = p.length() / 2;
            final double[] at = p.at(s);
            final double[] n = p.normal(s);
            final double nx = n[0] * side;
            final double ny = n[1] * side;
            final double size = TEXT * o.textScale();
            final double[] lp = {at[0] + nx * off, at[1] + ny * off};
            g.labelPoints.put(l.id, lp);
            if (o.labels() && !FeynMarkup.blank(l.label)) {
                texts.add(new Text(lp[0], lp[1], l.label, size, 0.5 - 0.5 * nx, 0.5 - 0.5 * ny, rgb, false, l.id));
            }
            if (o.momenta() && !FeynMarkup.blank(l.momentum) && !l.loop()) {
                final double moff = labelOffset(l.style, -side) + 0.08;
                final double len = Math.min(0.55, 0.42 * p.length());
                final double[] t = p.tangent(s);
                final double dir = l.momentumDir < 0 ? -1 : 1;
                final double bx = at[0] - nx * moff;
                final double by = at[1] - ny * moff;
                final double x0 = bx - t[0] * dir * len / 2;
                final double y0 = by - t[1] * dir * len / 2;
                final double x1 = bx + t[0] * dir * len / 2;
                final double y1 = by + t[1] * dir * len / 2;
                g.add(new Stroke(new double[]{x0, y0, x1 - t[0] * dir * 0.05, y1 - t[1] * dir * 0.05}, LINE * 0.75, null, rgb, l.id));
                g.add(new Fill(head(x1, y1, t[0] * dir, t[1] * dir, 0.1, 0.04), rgb, l.id));
                final double toff = 0.13;
                texts.add(new Text(bx - nx * toff, by - ny * toff, l.momentum, size * 0.72, 0.5 + 0.5 * nx, 0.5 + 0.5 * ny, rgb, false, l.id));
            }
        }
        // the vertices
        for (Vertex v : d.vertices) {
            String m = v.marker == null ? "none" : v.marker;
            if ("none".equals(m) && o.vertexDots() && d.degree(v.id) >= 3) {
                m = "dot";
            }
            switch (m) {
                case "dot" -> g.add(new Fill(circle(v.x, v.y, 0.055, 24), INK, v.id));
                case "empty" -> {
                    g.add(new Fill(circle(v.x, v.y, 0.075, 28), 0xFFFFFF, v.id));
                    g.add(new Stroke(closed(circle(v.x, v.y, 0.075, 28)), LINE, null, INK, v.id));
                }
                case "square" -> g.add(new Fill(new double[]{v.x - 0.07, v.y - 0.07, v.x + 0.07, v.y - 0.07, v.x + 0.07, v.y + 0.07,
                    v.x - 0.07, v.y + 0.07}, INK, v.id));
                case "cross" -> {
                    final double r = 0.13;
                    g.add(new Fill(circle(v.x, v.y, r, 36), 0xFFFFFF, v.id));
                    g.add(new Stroke(closed(circle(v.x, v.y, r, 36)), LINE, null, INK, v.id));
                    final double k = r / Math.sqrt(2);
                    g.add(new Stroke(new double[]{v.x - k, v.y - k, v.x + k, v.y + k}, LINE, null, INK, v.id));
                    g.add(new Stroke(new double[]{v.x - k, v.y + k, v.x + k, v.y - k}, LINE, null, INK, v.id));
                }
                case "blob" -> {
                    final double r = 0.3;
                    g.add(new Fill(circle(v.x, v.y, r, 64), 0xD9D9D9, v.id));
                    for (double c = -r + 0.06; c < r; c += 0.075) {           // hatching at 45 degrees
                        final double h = Math.sqrt(Math.max(0, r * r - c * c)) * 0.96;
                        final double ux = Math.sqrt(0.5);
                        final double px = v.x + c * ux;
                        final double py = v.y - c * ux;
                        g.add(new Stroke(new double[]{px - h * ux, py - h * ux, px + h * ux, py + h * ux}, LINE * 0.55, null, 0x555555, v.id));
                    }
                    g.add(new Stroke(closed(circle(v.x, v.y, r, 64)), LINE, null, INK, v.id));
                }
                default -> {
                }
            }
            if (o.labels() && !FeynMarkup.blank(v.label)) {
                final double[] dir = away(d, v, base);
                final double r = "blob".equals(m) ? 0.42 : "cross".equals(m) ? 0.26 : 0.2;
                texts.add(new Text(v.x + dir[0] * r, v.y + dir[1] * r, v.label, TEXT * o.textScale(), 0.5 - 0.5 * dir[0],
                    0.5 - 0.5 * dir[1], INK, false, v.id));
            }
        }
        for (Object t : texts) {
            g.add(t);
        }
        if (o.caption() != null && !o.caption().isBlank()) {
            final double[] b = g.bounds();
            g.add(new Text((b[0] + b[2]) / 2, b[1] - 0.18, o.caption(), TEXT * 0.62 * o.textScale(), 0.5, 1, 0x333333, true, null));
        }
        return g;
    }

    private void add(Object item) {
        items.add(item);
        switch (item) {
            case Stroke s -> grow(s.xy(), s.width());
            case Fill f -> grow(f.xy(), 0);
            case Text t -> {
                final FeynMarkup.Layout lay = t.plain() ? FeynMarkup.layoutPlain(t.text(), t.size(), FeynMarkup.TIMES)
                    : FeynMarkup.layout(t.text(), t.size(), FeynMarkup.TIMES);
                final double h = lay.ascent() + lay.descent();
                final double x0 = t.x() - t.ax() * lay.width();
                final double y0 = t.y() - t.ay() * h;
                grow(new double[]{x0, y0, x0 + lay.width(), y0 + h}, 0);
            }
            default -> {
            }
        }
    }

    private void grow(double[] xy, double pad) {
        for (int i = 0; i + 1 < xy.length; i += 2) {
            minX = Math.min(minX, xy[i] - pad);
            maxX = Math.max(maxX, xy[i] + pad);
            minY = Math.min(minY, xy[i + 1] - pad);
            maxY = Math.max(maxY, xy[i + 1] + pad);
        }
    }

    /** Where a text box's baseline starts, for a renderer: {x, y} in the diagram's units. */
    public static double[] baseline(Text t, FeynMarkup.Layout lay) {
        final double h = lay.ascent() + lay.descent();
        return new double[]{t.x() - t.ax() * lay.width(), t.y() - t.ay() * h + lay.descent()};
    }

    public static FeynMarkup.Layout layout(Text t) {
        return t.plain() ? FeynMarkup.layoutPlain(t.text(), t.size(), FeynMarkup.TIMES) : FeynMarkup.layout(t.text(), t.size(), FeynMarkup.TIMES);
    }

    private static double labelOffset(Style s, int side) {
        return switch (s) {
            case PHOTON, BOSON -> 0.2 + AMP;
            case GLUON -> 0.22 + CURL * 1.6;
            case DOUBLE -> 0.24;
            default -> 0.2;
        };
    }

    /** The side of a line with most room for its label: away from the other lines and from the diagram's middle. */
    static int autoSide(FeynDiagram d, Line l, Path p, Map<String, Path> all, double cx, double cy) {
        if (l.loop()) {
            return 1;
        }
        final double s = p.length() / 2;
        final double[] at = p.at(s);
        final double[] n = p.normal(s);
        double best = -Double.MAX_VALUE;
        int bestSide = 1;
        for (int side : new int[]{1, -1}) {
            final double px = at[0] + n[0] * side * 0.38;
            final double py = at[1] + n[1] * side * 0.38;
            double room = 1.0;
            for (Map.Entry<String, Path> e : all.entrySet()) {
                if (e.getKey().equals(l.id)) {
                    continue;
                }
                room = Math.min(room, e.getValue().distance(px, py));
            }
            for (Vertex v : d.vertices) {
                if (!v.id.equals(l.from) && !v.id.equals(l.to)) {
                    room = Math.min(room, Math.hypot(px - v.x, py - v.y) + 0.05);
                }
            }
            double score = 2.0 * room + 0.5 * Math.hypot(px - cx, py - cy);
            // between two equal choices: above, then to the right
            score += 0.02 * (n[1] * side) + 0.01 * (n[0] * side);
            if (score > best) {
                best = score;
                bestSide = side;
            }
        }
        return bestSide;
    }

    /** The direction from a vertex with most room: opposite the lines it holds. */
    private static double[] away(FeynDiagram d, Vertex v, Map<String, Path> base) {
        double sx = 0;
        double sy = 0;
        for (Line l : d.lines) {
            final Path p = base.get(l.id);
            if (p == null) {
                continue;
            }
            double[] t = null;
            if (l.from.equals(v.id)) {
                t = p.tangent(0);
            } else if (l.to.equals(v.id)) {
                final double[] e = p.tangent(p.length());
                t = new double[]{-e[0], -e[1]};
            }
            if (t != null) {
                sx += t[0];
                sy += t[1];
            }
        }
        final double len = Math.hypot(sx, sy);
        return len < 1e-6 ? new double[]{0, 1} : new double[]{-sx / len, -sy / len};
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Paths
    // ------------------------------------------------------------------------------------------------------------------

    /** A polyline measured along its length. */
    public static final class Path {
        final double[] x;
        final double[] y;
        final double[] cum;

        Path(double[] x, double[] y) {
            this.x = x;
            this.y = y;
            cum = new double[x.length];
            for (int i = 1; i < x.length; i++) {
                cum[i] = cum[i - 1] + Math.hypot(x[i] - x[i - 1], y[i] - y[i - 1]);
            }
        }

        public double length() {
            return cum[cum.length - 1];
        }

        public double[] xy() {
            final double[] out = new double[2 * x.length];
            for (int i = 0; i < x.length; i++) {
                out[2 * i] = x[i];
                out[2 * i + 1] = y[i];
            }
            return out;
        }

        private int seg(double s) {
            int lo = 0;
            int hi = cum.length - 1;
            while (hi - lo > 1) {
                final int mid = (lo + hi) >>> 1;
                if (cum[mid] <= s) {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
            return lo;
        }

        public double[] at(double s) {
            if (x.length == 1) {
                return new double[]{x[0], y[0]};
            }
            final double c = Math.max(0, Math.min(length(), s));
            final int i = seg(c);
            final double span = cum[i + 1] - cum[i];
            final double f = span < 1e-12 ? 0 : (c - cum[i]) / span;
            final double[] p = {x[i] + f * (x[i + 1] - x[i]), y[i] + f * (y[i + 1] - y[i])};
            if (s < 0 || s > length()) {              // beyond an end: along the tangent there
                final double[] t = tangent(s);
                final double over = s < 0 ? s : s - length();
                p[0] += t[0] * over;
                p[1] += t[1] * over;
            }
            return p;
        }

        public double[] tangent(double s) {
            if (x.length < 2) {
                return new double[]{1, 0};
            }
            final double c = Math.max(0, Math.min(length() - 1e-9, s));
            int i = seg(c);
            while (i < x.length - 2 && cum[i + 1] - cum[i] < 1e-12) {
                i++;
            }
            final double dx = x[i + 1] - x[i];
            final double dy = y[i + 1] - y[i];
            final double len = Math.hypot(dx, dy);
            return len < 1e-12 ? new double[]{1, 0} : new double[]{dx / len, dy / len};
        }

        /** The unit normal on the left of the path's direction. */
        public double[] normal(double s) {
            final double[] t = tangent(s);
            return new double[]{-t[1], t[0]};
        }

        public double distance(double px, double py) {
            double best = Double.MAX_VALUE;
            for (int i = 0; i + 1 < x.length; i++) {
                best = Math.min(best, FeynLayout.pointSegment(px, py, new double[]{x[i], y[i], x[i + 1], y[i + 1]}));
            }
            return x.length == 1 ? Math.hypot(px - x[0], py - y[0]) : best;
        }

        /** The path moved sideways by d (to the left when positive). */
        double[] offset(double d) {
            final int n = Math.max(2, (int) Math.ceil(length() / 0.03));
            final double[] out = new double[2 * (n + 1)];
            for (int i = 0; i <= n; i++) {
                final double s = length() * i / n;
                final double[] p = at(s);
                final double[] nn = normal(s);
                out[2 * i] = p[0] + nn[0] * d;
                out[2 * i + 1] = p[1] + nn[1] * d;
            }
            return out;
        }
    }

    /** The path a line follows: straight, an arc bowing by its bend, or a circle back to its vertex. */
    public static Path path(FeynDiagram d, Line l) {
        final Vertex a = d.vertex(l.from);
        final Vertex b = d.vertex(l.to);
        if (a == null || b == null) {
            return null;
        }
        if (l.loop()) {
            final double r = l.bend > 0.05 ? l.bend : 0.42;
            final double th = Math.toRadians(l.loopAngle);
            final double cx = a.x + r * Math.cos(th);
            final double cy = a.y + r * Math.sin(th);
            final int n = 120;
            final double[] xs = new double[n + 1];
            final double[] ys = new double[n + 1];
            for (int i = 0; i <= n; i++) {
                final double phi = th + Math.PI + 2 * Math.PI * i / n;
                xs[i] = cx + r * Math.cos(phi);
                ys[i] = cy + r * Math.sin(phi);
            }
            return new Path(xs, ys);
        }
        return arc(a.x, a.y, b.x, b.y, l.bend);
    }

    /** From (ax, ay) to (bx, by), bowing to the left by bend times the chord (straight when bend is 0). */
    public static Path arc(double ax, double ay, double bx, double by, double bend) {
        final double c = Math.hypot(bx - ax, by - ay);
        if (Math.abs(bend) < 1e-6 || c < 1e-9) {
            return new Path(new double[]{ax, bx}, new double[]{ay, by});
        }
        final double[] arc = arcGeometry(ax, ay, bx, by, bend);
        final double ccx = arc[0];
        final double ccy = arc[1];
        final double r = arc[2];
        final double a0 = arc[3];
        final double sweep = arc[4];
        final int n = Math.max(24, (int) Math.ceil(Math.abs(sweep) * r / 0.015));
        final double[] xs = new double[n + 1];
        final double[] ys = new double[n + 1];
        for (int i = 0; i <= n; i++) {
            final double phi = a0 + sweep * i / n;
            xs[i] = ccx + r * Math.cos(phi);
            ys[i] = ccy + r * Math.sin(phi);
        }
        xs[0] = ax;
        ys[0] = ay;
        xs[n] = bx;
        ys[n] = by;
        return new Path(xs, ys);
    }

    /**
     * The circle an arc lies on: {center x, center y, radius, start angle, sweep} (radians, the sweep positive
     * counterclockwise), for a code generator that draws arcs itself (ROOT's TArc, TCurlyArc).
     */
    public static double[] arcGeometry(double ax, double ay, double bx, double by, double bend) {
        final double c = Math.hypot(bx - ax, by - ay);
        final double s = bend * c;
        final double nx = -(by - ay) / c;
        final double ny = (bx - ax) / c;
        final double r = (c * c / 4 + s * s) / (2 * Math.abs(s));
        final double mx = (ax + bx) / 2;
        final double my = (ay + by) / 2;
        final double apx = mx + nx * s;
        final double apy = my + ny * s;
        final double sg = Math.signum(s);
        final double ccx = apx - nx * sg * r;
        final double ccy = apy - ny * sg * r;
        final double a0 = Math.atan2(ay - ccy, ax - ccx);
        final double a1 = Math.atan2(by - ccy, bx - ccx);
        final double am = Math.atan2(apy - ccy, apx - ccx);
        double ccw = norm(a1 - a0);
        final double toApex = norm(am - a0);
        final double sweep = toApex <= ccw ? ccw : ccw - 2 * Math.PI;
        return new double[]{ccx, ccy, r, a0, sweep};
    }

    private static double norm(double a) {
        double v = a % (2 * Math.PI);
        if (v < 0) {
            v += 2 * Math.PI;
        }
        return v;
    }

    /** A photon's or a W's wave: a whole number of half waves, so that it ends on its vertex. */
    static double[] wave(Path p) {
        final double len = p.length();
        final int halves = Math.max(2, (int) Math.round(len / 0.13));
        final int n = halves * 16;
        final double[] out = new double[2 * (n + 1)];
        for (int i = 0; i <= n; i++) {
            final double s = len * i / n;
            final double[] at = p.at(s);
            final double[] nn = p.normal(s);
            final double off = AMP * Math.sin(Math.PI * halves * s / len);
            out[2 * i] = at[0] + nn[0] * off;
            out[2 * i + 1] = at[1] + nn[1] * off;
        }
        return out;
    }

    /**
     * A gluon's curls: a prolate cycloid along the path, its loops centered on the line in the middle and coming
     * down to it at both ends, so that it ends on its vertices.
     */
    static double[] curls(Path p) {
        final double len = p.length();
        final int loops = Math.max(2, (int) Math.round(len / 0.165));
        final double a = len / (2 * Math.PI * loops);
        final double b = CURL;
        final int n = loops * 40;
        final double[] out = new double[2 * (n + 1)];
        final double total = 2 * Math.PI * loops;
        for (int i = 0; i <= n; i++) {
            final double phi = total * i / n;
            final double along = a * phi - b * 0.95 * Math.sin(phi);
            // the loops sit on the line's left, then are lowered onto it, except near the ends
            final double ramp = smooth(Math.min(phi, total - phi) / Math.PI);
            final double off = b * (1 - Math.cos(phi)) - b * ramp;
            final double[] at = p.at(along);
            final double[] nn = p.normal(Math.max(0, Math.min(len, along)));
            out[2 * i] = at[0] + nn[0] * off;
            out[2 * i + 1] = at[1] + nn[1] * off;
        }
        return out;
    }

    private static double smooth(double t) {
        final double c = Math.max(0, Math.min(1, t));
        return c * c * (3 - 2 * c);
    }

    /** An arrowhead centered at s along the path, pointing along it (dir 1) or back (-1). */
    static double[] arrowHead(Path p, double s, int dir, double len, double halfWidth) {
        final double[] at = p.at(s);
        final double[] t = p.tangent(s);
        final double tx = t[0] * dir;
        final double ty = t[1] * dir;
        final double tipX = at[0] + tx * len / 2;
        final double tipY = at[1] + ty * len / 2;
        return head(tipX, tipY, tx, ty, len, halfWidth);
    }

    /** A filled arrowhead with its tip at (x, y), pointing along (tx, ty), slightly hollowed at its back. */
    static double[] head(double x, double y, double tx, double ty, double len, double hw) {
        final double bx = x - tx * len;
        final double by = y - ty * len;
        final double nx = -ty;
        final double ny = tx;
        final double inner = len * 0.22;
        return new double[]{x, y, bx + nx * hw, by + ny * hw, bx + tx * inner, by + ty * inner, bx - nx * hw, by - ny * hw};
    }

    static double[] circle(double cx, double cy, double r, int n) {
        final double[] out = new double[2 * n];
        for (int i = 0; i < n; i++) {
            final double a = 2 * Math.PI * i / n;
            out[2 * i] = cx + r * Math.cos(a);
            out[2 * i + 1] = cy + r * Math.sin(a);
        }
        return out;
    }

    static double[] closed(double[] xy) {
        final double[] out = new double[xy.length + 2];
        System.arraycopy(xy, 0, out, 0, xy.length);
        out[xy.length] = xy[0];
        out[xy.length + 1] = xy[1];
        return out;
    }
}
