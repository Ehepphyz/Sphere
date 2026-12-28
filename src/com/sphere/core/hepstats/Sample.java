package com.sphere.core.hepstats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToDoubleFunction;
import java.util.regex.Pattern;

/**
 * What the statistics of Hepstats are taken of: what the mouse points at in a plot, a canvas, a tree, an SNN arrow or
 * a chart, or an example when a program is written without one.
 *
 * <p>A sample holds up to four views of the same thing, each one optional: values (with their weights), a histogram
 * (edges, counts, errors), points (x, y and their errors) and a function, f(x) or f(x, y). An entry of the catalog reads
 * the view it needs; a plot of a branch carries both the branch's values and the histogram drawn of them. It may also
 * carry a second sample to compare with, where the mouse is, and where the data came from (a file and an object in it)
 * for a program that reads them again.
 */
public final class Sample {

    /** The views an entry of the catalog can read. */
    public enum Kind { VALUES, HISTOGRAM, POINTS, FUNCTION, SURFACE }

    /**
     * A function of x, or of x and y: its text, its variables, how it is evaluated, and the formula a program is written
     * from (null when it calls what Hepstats does not write, or is known by its values only: it is evaluated here only).
     */
    public record Curve(String text, List<String> variables, ToDoubleFunction<double[]> value, Expr formula) {
    }

    /** Where the data came from: a file, an object in it, and a branch when the object is a tree. */
    public record Origin(String file, String object, String branch) {
    }

    public final String name;
    final double[] x;
    final double[] w;
    final double[] edges;
    final double[] counts;
    final double[] errors;
    final double[] px;
    final double[] py;
    final double[] pex;
    final double[] pey;
    final Curve function;
    /** Where the mouse is along x, and along y; NaN when it is not over the data. */
    public final double at;
    public final double atY;
    public final Sample reference;
    public final Origin origin;

    private Sample(String name, double[] x, double[] w, double[] edges, double[] counts, double[] errors, double[] px,
                   double[] py, double[] pex, double[] pey, Curve function, double at, double atY, Sample reference,
                   Origin origin) {
        this.name = name == null || name.isBlank() ? "sample" : name;
        this.x = x;
        this.w = w;
        this.edges = edges;
        this.counts = counts;
        this.errors = errors;
        this.px = px;
        this.py = py;
        this.pex = pex;
        this.pey = pey;
        this.function = function;
        this.at = at;
        this.atY = atY;
        this.reference = reference;
        this.origin = origin;
    }

    /** Nothing to read: the entries then work on their parameters alone. */
    public static Sample none() {
        return new Sample("numbers", null, null, null, null, null, null, null, null, null, null, Double.NaN, Double.NaN, null, null);
    }

    /** Values, with their weights (null: all 1). */
    public static Sample values(String name, double[] x, double[] w) {
        return none().named(name).withValues(x, w);
    }

    /** A histogram: n + 1 edges, n counts, and the counts' errors (null: Poisson). */
    public static Sample histogram(String name, double[] edges, double[] counts, double[] errors) {
        return none().named(name).withHistogram(edges, counts, errors);
    }

    /** Points y(x), with their errors in x and y (null: none). */
    public static Sample points(String name, double[] x, double[] y, double[] ex, double[] ey) {
        return none().named(name).withPoints(x, y, ex, ey);
    }

    /** A function of x, or of x and y, as a formula. */
    public static Sample function(String name, String formula) {
        return none().named(name).withFunction(formula);
    }

    public Sample named(String n) {
        return new Sample(n, x, w, edges, counts, errors, px, py, pex, pey, function, at, atY, reference, origin);
    }

    public Sample withValues(double[] values, double[] weights) {
        if (values == null) {
            return this;
        }
        final double[] ww = weights != null && weights.length == values.length ? weights.clone() : null;
        return new Sample(name, values.clone(), ww, edges, counts, errors, px, py, pex, pey, function, at, atY, reference, origin);
    }

    public Sample withHistogram(double[] e, double[] c, double[] err) {
        if (e == null || c == null || e.length != c.length + 1 || c.length == 0) {
            return this;
        }
        final double[] ee = err != null && err.length == c.length ? err.clone() : null;
        return new Sample(name, x, w, e.clone(), c.clone(), ee, px, py, pex, pey, function, at, atY, reference, origin);
    }

    public Sample withPoints(double[] xs, double[] ys, double[] exs, double[] eys) {
        if (xs == null || ys == null) {
            return this;
        }
        final int n = Math.min(xs.length, ys.length);
        final double[] ex = exs != null && exs.length >= n && nonZero(exs, n) ? Arrays.copyOf(exs, n) : null;
        final double[] ey = eys != null && eys.length >= n && nonZero(eys, n) ? Arrays.copyOf(eys, n) : null;
        return new Sample(name, x, w, edges, counts, errors, Arrays.copyOf(xs, n), Arrays.copyOf(ys, n), ex, ey, function, at,
            atY, reference, origin);
    }

    private static boolean nonZero(double[] a, int n) {
        for (int i = 0; i < n; i++) {
            if (a[i] != 0) {
                return true;
            }
        }
        return false;
    }

    /** A function of x, or of x and y; a formula that cannot be read leaves the sample without one. */
    public Sample withFunction(String formula) {
        Curve f = null;
        if (formula != null && !formula.isBlank()) {
            f = curve(read(formula, List.of("x")));
            f = f != null ? f : curve(read(formula, List.of("x", "y")));
        }
        return withFunction(f);
    }

    /**
     * A function of x (1 variable) or of x and y (2) from its text, which Sphere evaluates and programs are written from;
     * when Hepstats does not read the text, value evaluates it, and no program is.
     */
    public static Curve curve(String text, int variables, ToDoubleFunction<double[]> value) {
        final List<String> vars = variables == 2 ? List.of("x", "y") : List.of("x");
        final Curve written = curve(read(text, vars));
        return written != null ? written : new Curve(text, vars, value, null);
    }

    /** A function known by its values only, under its name. */
    public static Curve curve(String name, Tabulated values) {
        final List<String> vars = values.variables() == 2 ? List.of("x", "y") : List.of("x");
        return new Curve((name == null || name.isBlank() ? "f" : name) + "(" + String.join(", ", vars) + ")", vars, values, null);
    }

    private static Expr read(String formula, List<String> variables) {
        try {
            return Expr.parse(formula, variables, false);
        } catch (IllegalArgumentException unreadable) {
            return null;
        }
    }

    private static Curve curve(Expr e) {
        return e == null ? null : new Curve(e.text(), e.variables(), v -> e.eval(v, null), e);
    }

    /** The same sample with a function read already; null: without one. */
    public Sample withFunction(Curve f) {
        return new Sample(name, x, w, edges, counts, errors, px, py, pex, pey, f, at, atY, reference, origin);
    }

    /** The same sample, the mouse at x. */
    public Sample at(double where) {
        return at(where, Double.NaN);
    }

    /** The same sample, the mouse at x and y. */
    public Sample at(double where, double whereY) {
        return new Sample(name, x, w, edges, counts, errors, px, py, pex, pey, function, where, whereY, reference, origin);
    }

    /** The same sample, compared with another (a second histogram, a second set of values). */
    public Sample against(Sample other) {
        return new Sample(name, x, w, edges, counts, errors, px, py, pex, pey, function, at, atY, other, origin);
    }

    public Sample from(String file, String object, String branch) {
        return new Sample(name, x, w, edges, counts, errors, px, py, pex, pey, function, at, atY, reference,
            file == null ? null : new Origin(file, object, branch));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading it
    // ------------------------------------------------------------------------------------------------------------------

    public boolean has(Kind k) {
        return switch (k) {
            case VALUES -> x != null && x.length > 0;
            case HISTOGRAM -> counts != null;
            case POINTS -> px != null && px.length > 0;
            case FUNCTION -> function != null && function.variables().size() == 1;
            case SURFACE -> function != null && function.variables().size() == 2;
        };
    }

    public boolean isEmpty() {
        return !has(Kind.VALUES) && !has(Kind.HISTOGRAM) && !has(Kind.POINTS) && function == null;
    }

    /** The values the descriptive statistics read: the values, else the points' y. */
    public double[] values() {
        return has(Kind.VALUES) ? x : has(Kind.POINTS) ? py : null;
    }

    /** The weights of the values; null when they have none (or when the points stand for them). */
    public double[] weights() {
        return has(Kind.VALUES) ? w : null;
    }

    public double[] edges() {
        return edges;
    }

    public double[] counts() {
        return counts;
    }

    /** The counts' errors; null when the histogram has none (Poisson). */
    public double[] errors() {
        return errors;
    }

    public double[] pointsX() {
        return px;
    }

    public double[] pointsY() {
        return py;
    }

    public double[] pointsEx() {
        return pex;
    }

    public double[] pointsEy() {
        return pey;
    }

    /** The function drawn, of x or of x and y; null when there is none. */
    public Curve function() {
        return function;
    }

    /** The bin of the histogram under the mouse, from 0; -1 when there is none. */
    public int bin() {
        if (counts == null || Double.isNaN(at)) {
            return -1;
        }
        for (int i = 0; i < counts.length; i++) {
            if (at >= edges[i] && at < edges[i + 1]) {
                return i;
            }
        }
        return -1;
    }

    /** The point nearest the mouse in x; -1 when there are none or the mouse is away. */
    public int point() {
        if (px == null || Double.isNaN(at)) {
            return -1;
        }
        int best = -1;
        double d = Double.POSITIVE_INFINITY;
        for (int i = 0; i < px.length; i++) {
            final double t = Math.abs(px[i] - at);
            if (t < d) {
                d = t;
                best = i;
            }
        }
        return best;
    }

    /** How many numbers it holds, the views together. */
    public int size() {
        int n = 0;
        n += x == null ? 0 : x.length * (w == null ? 1 : 2);
        n += counts == null ? 0 : edges.length + counts.length + (errors == null ? 0 : errors.length);
        n += px == null ? 0 : px.length * (2 + (pex == null ? 0 : 1) + (pey == null ? 0 : 1));
        return n + (reference == null ? 0 : reference.size());
    }

    /** A number of a formula with more digits than one reads, such as a fitted parameter. */
    private static final Pattern LONG = Pattern.compile("\\d+\\.\\d{6,}(?:e-?\\d+)?");

    /** A line saying what it is: "pt: 12345 values · histogram of 100 bins". */
    public String summary() {
        final List<String> parts = new ArrayList<>();
        if (has(Kind.VALUES)) {
            parts.add(x.length + " value" + (x.length == 1 ? "" : "s") + (w == null ? "" : ", weighted"));
        }
        if (has(Kind.HISTOGRAM)) {
            parts.add("histogram of " + counts.length + " bin" + (counts.length == 1 ? "" : "s"));
        }
        if (has(Kind.POINTS)) {
            parts.add(px.length + " point" + (px.length == 1 ? "" : "s") + (pey == null ? "" : " with errors"));
        }
        if (function != null && function.value() instanceof Tabulated known) {
            parts.add(function.text() + " by its values at " + known.points() + " points");
        } else if (function != null) {
            final String f = LONG.matcher(function.text()).replaceAll(m -> Hepstats.fmt(Double.parseDouble(m.group())));
            parts.add("f(" + String.join(", ", function.variables()) + ") = " + (f.length() > 80 ? f.substring(0, 79) + "…" : f));
        }
        if (reference != null && !reference.isEmpty()) {
            parts.add("against " + reference.name);
        }
        if (!Double.isNaN(at)) {
            parts.add("x = " + Hepstats.fmt(at) + (has(Kind.SURFACE) && !Double.isNaN(atY) ? ", y = " + Hepstats.fmt(atY) : ""));
        }
        return name + (parts.isEmpty() ? "" : ": " + String.join(" · ", parts));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The example a program is written with when no data are pointed at
    // ------------------------------------------------------------------------------------------------------------------

    private static Sample example;

    /**
     * An example holding every view, the same each time: 60 values drawn from a Gaussian (mean 10, sigma 2), their
     * histogram over 12 bins, 8 points along a line with errors, a function, and 50 values from a second Gaussian
     * (mean 10.5) with their histogram to compare with.
     */
    public static synchronized Sample example() {
        if (example == null) {
            final double[] a = gaussian(7, 60, 10, 2);
            final double[] b = gaussian(11, 50, 10.5, 2);
            final double[] e = new double[13];
            for (int i = 0; i <= 12; i++) {
                e[i] = 4 + i;
            }
            final double[] px = new double[8];
            final double[] py = new double[8];
            final double[] ey = new double[8];
            final Rng r = new Rng(3);
            for (int i = 0; i < 8; i++) {
                px[i] = i + 1;
                py[i] = Math.round((2 + 0.5 * px[i] + 0.3 * r.normal()) * 1000) / 1000.0;
                ey[i] = 0.3;
            }
            final Sample ref = values("x2", b, null).withHistogram(e, binned(b, e), null);
            example = values("x", a, null).withHistogram(e, binned(a, e), null).withPoints(px, py, null, ey)
                .withFunction("sin(x)*exp(-x/3)").against(ref).named("example");
        }
        return example;
    }

    private static double[] gaussian(long seed, int n, double mean, double sigma) {
        final Rng r = new Rng(seed);
        final double[] v = new double[n];
        for (int i = 0; i < n; i++) {
            v[i] = Math.round((mean + sigma * r.normal()) * 1000) / 1000.0;
        }
        return v;
    }

    /** The counts of values in the bins of the edges given. */
    public static double[] binned(double[] values, double[] e) {
        final double[] c = new double[e.length - 1];
        for (double v : values) {
            for (int i = 0; i < c.length; i++) {
                if (v >= e[i] && (v < e[i + 1] || i == c.length - 1 && v == e[i + 1])) {
                    c[i]++;
                    break;
                }
            }
        }
        return c;
    }
}
