package com.sphere.core.snn.graph;

import java.awt.Shape;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Synapses bundled, and the curves every drawing is made of.
 *
 * <p>Two bundlings. On a ring, hierarchical edge bundling (Holten, 2006): a synapse goes from its neuron to its
 * region's hub, through the center when it leaves the region, to the other region's hub and its neuron, a B-spline
 * pulled straight by 1 - β. Elsewhere, force-directed edge bundling (Holten and van Wijk, 2009): each synapse a chain of
 * points held by springs and drawn toward the matching points of the synapses compatible with it (as parallel, as
 * long, as close and as visible to one another), in cycles that double the points and halve the step.
 */
final class NetBundle {

    private NetBundle() {
    }

    /** How tightly the hierarchy pulls a ring's synapses together (Holten's β). */
    static final double BETA = 0.85;

    // ------------------------------------------------------------------------------------------------------------------
    // Hierarchical
    // ------------------------------------------------------------------------------------------------------------------

    /** Controls pulled toward the straight line between the ends: P'ᵢ = βPᵢ + (1-β)(P₀ + i/(n-1)(Pₙ₋₁ - P₀)). */
    static List<Point2D.Double> straighten(List<Point2D.Double> c, double beta) {
        final int n = c.size();
        final Point2D.Double a = c.get(0);
        final Point2D.Double b = c.get(n - 1);
        final List<Point2D.Double> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            final double t = n == 1 ? 0 : (double) i / (n - 1);
            out.add(new Point2D.Double(beta * c.get(i).x + (1 - beta) * (a.x + t * (b.x - a.x)),
                beta * c.get(i).y + (1 - beta) * (a.y + t * (b.y - a.y))));
        }
        return out;
    }

    /** A uniform cubic B-spline through its controls' hull, its ends clamped on the first and last control. */
    static Path2D bspline(List<Point2D.Double> c) {
        final List<Point2D.Double> d = new ArrayList<>();
        d.add(c.get(0));
        d.add(c.get(0));
        d.addAll(c);
        d.add(c.get(c.size() - 1));
        d.add(c.get(c.size() - 1));
        final Path2D.Double p = new Path2D.Double();
        for (int i = 0; i + 3 < d.size(); i++) {
            final Point2D.Double d0 = d.get(i);
            final Point2D.Double d1 = d.get(i + 1);
            final Point2D.Double d2 = d.get(i + 2);
            final Point2D.Double d3 = d.get(i + 3);
            if (i == 0) {
                p.moveTo((d0.x + 4 * d1.x + d2.x) / 6, (d0.y + 4 * d1.y + d2.y) / 6);
            }
            p.curveTo((2 * d1.x + d2.x) / 3, (2 * d1.y + d2.y) / 3, (d1.x + 2 * d2.x) / 3, (d1.y + 2 * d2.y) / 3,
                (d1.x + 4 * d2.x + d3.x) / 6, (d1.y + 4 * d2.y + d3.y) / 6);
        }
        return p;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Force-directed
    // ------------------------------------------------------------------------------------------------------------------

    private static final double K = 0.1;
    private static final double THRESHOLD = 0.6;
    private static final int CYCLES = 6;

    /**
     * Every synapse {from, to} bundled: its route from end to end. Two compatible synapses that point opposite ways
     * are matched point for point from opposite ends (the published algorithm pulls them across one another).
     */
    static List<List<Point2D.Double>> forceDirected(List<Point2D.Double[]> ends) {
        final int m = ends.size();
        final double[] length = new double[m];
        final List<List<Point2D.Double>> pts = new ArrayList<>(m);
        for (int e = 0; e < m; e++) {
            length[e] = ends.get(e)[0].distance(ends.get(e)[1]);
            final List<Point2D.Double> line = new ArrayList<>();
            line.add(new Point2D.Double(ends.get(e)[0].x, ends.get(e)[0].y));
            line.add(new Point2D.Double(ends.get(e)[1].x, ends.get(e)[1].y));
            pts.add(line);
        }
        final List<List<int[]>> of = new ArrayList<>();         // each synapse's compatible ones: {other, reversed}
        for (int e = 0; e < m; e++) {
            of.add(new ArrayList<>());
        }
        for (int a = 0; a < m; a++) {
            for (int b = a + 1; b < m; b++) {
                if (compatibility(ends.get(a), ends.get(b)) >= THRESHOLD) {
                    final boolean reversed = dot(ends.get(a), ends.get(b)) < 0;
                    of.get(a).add(new int[] {b, reversed ? 1 : 0});
                    of.get(b).add(new int[] {a, reversed ? 1 : 0});
                }
            }
        }
        int points = 1;
        double step = 0.1;
        double iterations = 90;
        for (int e = 0; e < m; e++) {
            pts.set(e, resample(pts.get(e), points));
        }
        for (int cycle = 0; cycle < CYCLES; cycle++) {
            for (int it = 0; it < Math.max(1, Math.round(iterations)); it++) {
                final double[][] force = new double[m][];
                for (int e = 0; e < m; e++) {
                    force[e] = forces(e, pts, of, length[e], points, step);
                }
                for (int e = 0; e < m; e++) {
                    final List<Point2D.Double> line = pts.get(e);
                    for (int i = 1; i <= points; i++) {
                        line.get(i).x += force[e][2 * i];
                        line.get(i).y += force[e][2 * i + 1];
                    }
                }
            }
            if (cycle < CYCLES - 1) {
                step /= 2;
                points *= 2;
                iterations *= 2.0 / 3;
                for (int e = 0; e < m; e++) {
                    pts.set(e, resample(pts.get(e), points));
                }
            }
        }
        return pts;
    }

    private static double[] forces(int e, List<List<Point2D.Double>> pts, List<List<int[]>> of, double length, int points,
                                   double step) {
        final double[] f = new double[2 * (points + 2)];
        if (length < 1e-9) {
            return f;
        }
        final List<Point2D.Double> line = pts.get(e);
        final double kp = K / (length * (points + 1));
        for (int i = 1; i <= points; i++) {
            final Point2D.Double p = line.get(i);
            final Point2D.Double prev = line.get(i - 1);
            final Point2D.Double next = line.get(i + 1);
            final double sx = (prev.x - p.x + next.x - p.x) * kp;
            final double sy = (prev.y - p.y + next.y - p.y) * kp;
            double ex = 0;
            double ey = 0;
            for (int[] o : of.get(e)) {
                final List<Point2D.Double> other = pts.get(o[0]);
                final Point2D.Double q = other.get(o[1] == 1 ? points + 1 - i : i);
                final double dx = q.x - p.x;
                final double dy = q.y - p.y;
                final double d = Math.hypot(dx, dy);
                if (d > 1e-6) {
                    ex += dx / d;
                    ey += dy / d;
                }
            }
            f[2 * i] = step * (sx + ex);
            f[2 * i + 1] = step * (sy + ey);
        }
        return f;
    }

    /** A polyline cut again into {@code points + 1} pieces of one length. */
    static List<Point2D.Double> resample(List<Point2D.Double> line, int points) {
        final double total = length(line);
        final List<Point2D.Double> out = new ArrayList<>(points + 2);
        out.add(new Point2D.Double(line.get(0).x, line.get(0).y));
        for (int k = 1; k <= points; k++) {
            final Point2D.Double p = at(line, total * k / (points + 1));
            out.add(p);
        }
        final Point2D.Double last = line.get(line.size() - 1);
        out.add(new Point2D.Double(last.x, last.y));
        return out;
    }

    private static double dot(Point2D.Double[] p, Point2D.Double[] q) {
        return (p[1].x - p[0].x) * (q[1].x - q[0].x) + (p[1].y - p[0].y) * (q[1].y - q[0].y);
    }

    /** How alike two synapses are: angle × scale × position × visibility, each in [0, 1]. */
    static double compatibility(Point2D.Double[] p, Point2D.Double[] q) {
        final double lp = p[0].distance(p[1]);
        final double lq = q[0].distance(q[1]);
        if (lp < 1e-9 || lq < 1e-9) {
            return 0;
        }
        final double angle = Math.abs(dot(p, q)) / (lp * lq);
        final double avg = (lp + lq) / 2;
        final double scale = 2 / (avg / Math.min(lp, lq) + Math.max(lp, lq) / avg);
        final Point2D.Double mp = mid(p[0], p[1]);
        final Point2D.Double mq = mid(q[0], q[1]);
        final double position = avg / (avg + mp.distance(mq));
        return angle * scale * position * Math.min(visibility(p, q), visibility(q, p));
    }

    private static double visibility(Point2D.Double[] p, Point2D.Double[] q) {
        final Point2D.Double i0 = project(q[0], p[0], p[1]);
        final Point2D.Double i1 = project(q[1], p[0], p[1]);
        final double span = i0.distance(i1);
        if (span < 1e-9) {
            return 0;
        }
        return Math.max(0, 1 - 2 * mid(p[0], p[1]).distance(mid(i0, i1)) / span);
    }

    private static Point2D.Double project(Point2D.Double x, Point2D.Double a, Point2D.Double b) {
        final double dx = b.x - a.x;
        final double dy = b.y - a.y;
        final double t = ((x.x - a.x) * dx + (x.y - a.y) * dy) / (dx * dx + dy * dy);
        return new Point2D.Double(a.x + t * dx, a.y + t * dy);
    }

    private static Point2D.Double mid(Point2D.Double a, Point2D.Double b) {
        return new Point2D.Double((a.x + b.x) / 2, (a.y + b.y) / 2);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Curves
    // ------------------------------------------------------------------------------------------------------------------

    /** A smooth curve through every point (Catmull-Rom as cubic Béziers), closed or open. */
    static Path2D catmullRom(List<Point2D.Double> p, boolean closed) {
        final Path2D.Double path = new Path2D.Double();
        final int n = p.size();
        if (n == 0) {
            return path;
        }
        path.moveTo(p.get(0).x, p.get(0).y);
        if (n < 3) {
            for (int i = 1; i < n; i++) {
                path.lineTo(p.get(i).x, p.get(i).y);
            }
            if (closed) {
                path.closePath();
            }
            return path;
        }
        final int segments = closed ? n : n - 1;
        for (int i = 0; i < segments; i++) {
            final Point2D.Double p0 = p.get(closed ? Math.floorMod(i - 1, n) : Math.max(0, i - 1));
            final Point2D.Double p1 = p.get(i % n);
            final Point2D.Double p2 = p.get((i + 1) % n);
            final Point2D.Double p3 = p.get(closed ? (i + 2) % n : Math.min(n - 1, i + 2));
            path.curveTo(p1.x + (p2.x - p0.x) / 6, p1.y + (p2.y - p0.y) / 6, p2.x - (p3.x - p1.x) / 6, p2.y - (p3.y - p1.y) / 6,
                p2.x, p2.y);
        }
        if (closed) {
            path.closePath();
        }
        return path;
    }

    /** A curve as the points of its flattening. */
    static List<Point2D.Double> flatten(Shape s, double flatness) {
        final List<Point2D.Double> out = new ArrayList<>();
        final double[] c = new double[6];
        for (PathIterator it = s.getPathIterator(null, flatness); !it.isDone(); it.next()) {
            final int type = it.currentSegment(c);
            if (type == PathIterator.SEG_MOVETO || type == PathIterator.SEG_LINETO) {
                final Point2D.Double p = new Point2D.Double(c[0], c[1]);
                if (out.isEmpty() || out.get(out.size() - 1).distance(p) > 1e-9) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    /**
     * A center-to-center line cut where it leaves the neuron it starts from and where it enters the one it ends at,
     * plus a gap; null when nothing of it is outside both (two neurons drawn over one another).
     */
    static List<Point2D.Double> trim(List<Point2D.Double> line, Shape a, Shape b, double gap) {
        final int n = line.size();
        if (n < 2) {
            return null;
        }
        // where it leaves a: on segment (sa, sa + 1); a straight synapse has one segment, inside a at one end, b at the other
        int sa = -1;
        Point2D.Double pa = null;
        if (!a.contains(line.get(0))) {
            sa = 0;
            pa = line.get(0);
        } else {
            for (int i = 0; i + 1 < n && pa == null; i++) {
                if (!a.contains(line.get(i + 1))) {
                    sa = i;
                    pa = edge(line.get(i), line.get(i + 1), a);
                }
            }
        }
        // where it enters b: on segment (sb - 1, sb)
        int sb = -1;
        Point2D.Double pb = null;
        if (!b.contains(line.get(n - 1))) {
            sb = n - 1;
            pb = line.get(n - 1);
        } else {
            for (int i = n - 1; i >= 1 && pb == null; i--) {
                if (!b.contains(line.get(i - 1))) {
                    sb = i;
                    pb = edge(line.get(i), line.get(i - 1), b);
                }
            }
        }
        if (pa == null || pb == null || sa > sb - 1
                || sa == sb - 1 && pa.distance(line.get(sa)) >= pb.distance(line.get(sa))) {
            return null;                                     // it leaves a only inside b: the two overlap
        }
        final List<Point2D.Double> out = new ArrayList<>();
        out.add(pa);
        for (int i = sa + 1; i <= sb - 1; i++) {
            out.add(line.get(i));
        }
        out.add(pb);
        final double total = length(out);
        if (total <= 2 * gap + 1) {
            return total > 1 ? out : null;
        }
        return slice(out, gap, total - gap);
    }

    /** Where the segment from {@code in} (inside the shape) to {@code out} crosses its border (bisection). */
    private static Point2D.Double edge(Point2D.Double in, Point2D.Double out, Shape s) {
        double lo = 0;
        double hi = 1;
        for (int k = 0; k < 24; k++) {
            final double m = (lo + hi) / 2;
            if (s.contains(in.x + m * (out.x - in.x), in.y + m * (out.y - in.y))) {
                lo = m;
            } else {
                hi = m;
            }
        }
        return new Point2D.Double(in.x + hi * (out.x - in.x), in.y + hi * (out.y - in.y));
    }

    static double length(List<Point2D.Double> line) {
        double s = 0;
        for (int i = 1; i < line.size(); i++) {
            s += line.get(i - 1).distance(line.get(i));
        }
        return s;
    }

    /** The point at arc length {@code s} from the start, clamped to the ends. */
    static Point2D.Double at(List<Point2D.Double> line, double s) {
        if (s <= 0) {
            return new Point2D.Double(line.get(0).x, line.get(0).y);
        }
        double run = 0;
        for (int i = 1; i < line.size(); i++) {
            final Point2D.Double a = line.get(i - 1);
            final Point2D.Double b = line.get(i);
            final double d = a.distance(b);
            if (run + d >= s && d > 0) {
                final double t = (s - run) / d;
                return new Point2D.Double(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y));
            }
            run += d;
        }
        final Point2D.Double last = line.get(line.size() - 1);
        return new Point2D.Double(last.x, last.y);
    }

    /** The part of a polyline between two arc lengths. */
    static List<Point2D.Double> slice(List<Point2D.Double> line, double from, double to) {
        final List<Point2D.Double> out = new ArrayList<>();
        out.add(at(line, from));
        double run = 0;
        for (int i = 1; i < line.size(); i++) {
            run += line.get(i - 1).distance(line.get(i));
            if (run > from && run < to) {
                out.add(line.get(i));
            }
        }
        out.add(at(line, to));
        return out;
    }

    static Path2D path(List<Point2D.Double> line) {
        final Path2D.Double p = new Path2D.Double();
        p.moveTo(line.get(0).x, line.get(0).y);
        for (int i = 1; i < line.size(); i++) {
            p.lineTo(line.get(i).x, line.get(i).y);
        }
        return p;
    }
}
