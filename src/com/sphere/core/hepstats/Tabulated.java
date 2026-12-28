package com.sphere.core.hepstats;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToDoubleFunction;

/**
 * A function of which only values are known, at points along x or on the lines of a grid in x and y: one that ROOT holds
 * as C++ code, or a curve of which only the drawing is left. It gives its value, its slopes and its curvatures anywhere
 * between its points, and the error of each.
 *
 * <p>Around the place asked a polynomial grows, one point at a time, on the nearer side, or on the other when the
 * function bends far less there: a kink is not stepped over. At each size, what a number would move by without any one of
 * the points says how far the polynomial is from the function, be it because of its shape, of a kink or of a scatter of
 * the values; what the digits and the scatter of the values do to it is added. The size that gives the smallest error is
 * kept, for each number apart. On a grid this is done along x on the lines nearest to the place, then across them.
 *
 * <p>A value that is not a number says that the function has none there: nothing is told across such a place.
 */
public final class Tabulated implements ToDoubleFunction<double[]> {

    /** The points of a polynomial: the most it takes, and the fewest that say something of its error. */
    private static final int MOST = 20;
    private static final int LEAST = 4;
    /** Over how many sizes in a row the error is averaged: one alone may be small by chance, or by a symmetry. */
    private static final int ROW = 3;
    /** How many gaps on each side tell the scatter of the values. */
    private static final int AROUND = 6;
    /** How many times the scatter of the values is allowed for. */
    private static final double SURE = 2;
    /** The median of the size of a normal variable of sigma 1. */
    private static final double MEDIAN = 0.6744897501960817;
    /** What is this far below the largest value is not told from 0. */
    private static final double NOTHING = 1e-26;
    /** How many columns of a grid are remembered. */
    private static final int COLUMNS = 1000;

    private final double[] x;
    /** The lines of a grid; null for a function of x. */
    private final double[] y;
    /** The values, v[j][i] at x[i] and y[j]; a function of x has one line. */
    private final double[][] v;
    /** How far each value may be from the function, along x; null when that is not known: the values themselves say it. */
    private final double[] scatter;
    /** The digits the values have, when their scatter is not known: below these nothing is told. */
    private final Digits digits;
    private final double top;
    /** The scatter read from the values around a gap, by line and gap: the same for every place in it. */
    private final Map<Integer, Double> shown = new ConcurrentHashMap<>();
    /** The values on the lines of the grid, at an x asked before: not a number where not asked yet, infinite where none. */
    private final Map<Double, double[]> columns = new ConcurrentHashMap<>();
    private volatile Place last;

    /** A place asked, and what was found there. */
    private record Place(double x, double y, Jet[] jets) {
    }

    /** With how many digits values were written: a drawing keeps nine of them, or those of a float. */
    private enum Digits {
        ALL, NINE, FLOAT;

        static Digits of(double[][] v) {
            boolean nine = true;
            boolean single = true;
            for (double[] line : v) {
                for (double value : line) {
                    if (value != 0 && Double.isFinite(value)) {
                        final double unit = ninth(value);
                        nine &= Math.abs(value / unit - Math.rint(value / unit)) < 1e-5;
                        single &= Math.abs(value - (float) value) < 0.6 * unit;
                    }
                }
            }
            return single ? FLOAT : nine ? NINE : ALL;
        }

        /** The standard deviation of what a value lost when it was written. */
        double lost(double value) {
            return value == 0 || this == ALL ? 0 : (this == NINE ? ninth(value) : Math.ulp((float) value)) / Math.sqrt(12);
        }

        /** One unit of the ninth digit of a value. */
        private static double ninth(double value) {
            return Math.pow(10, Math.floor(Math.log10(Math.abs(value))) - 8);
        }
    }

    private Tabulated(double[] x, double[] y, double[][] v, double[] scatter) {
        this.x = x;
        this.y = y;
        this.v = v;
        this.scatter = scatter;
        this.digits = scatter == null ? Digits.of(v) : Digits.ALL;
        double most = 0;
        for (double[] line : v) {
            for (double value : line) {
                most = Double.isFinite(value) ? Math.max(most, Math.abs(value)) : most;
            }
        }
        this.top = most;
    }

    /**
     * A function of x, from its values at ascending points; null when too few of them have one.
     *
     * @param scatter how far each value may be from a smooth function, beyond its own digits; null when that is not known:
     *                it is then read from the values themselves
     */
    public static Tabulated of(double[] x, double[] values, double[] scatter) {
        final double[] at = new double[x.length];
        final double[] v = new double[x.length];
        final double[] e = scatter == null || scatter.length < x.length ? null : new double[x.length];
        int n = 0;
        int whole = 0;
        for (int i = 0; i < x.length && i < values.length; i++) {
            if (Double.isFinite(x[i]) && (n == 0 || x[i] > at[n - 1])) {
                at[n] = x[i];
                if (e != null) {
                    e[n] = scatter[i];
                }
                v[n++] = values[i];
                whole += Double.isFinite(values[i]) ? 1 : 0;
            }
        }
        return whole < LEAST ? null : new Tabulated(Arrays.copyOf(at, n), null, new double[][]{Arrays.copyOf(v, n)},
            e == null ? null : Arrays.copyOf(e, n));
    }

    /**
     * A function of x and y, from its values on the lines of a grid, x the fastest; null when the grid is too small.
     *
     * @param exact whether the values are the function's to their digits; they say themselves how far they are when not
     */
    public static Tabulated of(double[] x, double[] y, double[] values, boolean exact) {
        if (x.length < LEAST || y.length < LEAST || values.length < x.length * y.length || !ascend(x) || !ascend(y)) {
            return null;
        }
        final double[][] v = new double[y.length][];
        for (int j = 0; j < y.length; j++) {
            v[j] = Arrays.copyOfRange(values, j * x.length, (j + 1) * x.length);
        }
        return new Tabulated(x.clone(), y.clone(), v, exact ? new double[x.length] : null);
    }

    private static boolean ascend(double[] a) {
        for (int i = 1; i < a.length; i++) {
            if (!(a[i] > a[i - 1])) {
                return false;
            }
        }
        return true;
    }

    /** How many values are known. */
    public int points() {
        return (int) Arrays.stream(v).flatMapToDouble(Arrays::stream).filter(Double::isFinite).count();
    }

    /** How many variables it has. */
    public int variables() {
        return y == null ? 1 : 2;
    }

    /** The function at x, or at x and y; not a number away from its points, or where it has no value. */
    @Override
    public double applyAsDouble(double[] at) {
        if (!reaches(at)) {
            return Double.NaN;
        }
        if (y == null) {
            return value(x, v[0], at[0]);
        }
        // a drawing asks for thousands of places, most of them at an x asked before
        if (columns.size() > COLUMNS) {
            columns.clear();
        }
        final double[] column = columns.computeIfAbsent(at[0], k -> filled(y.length, Double.NaN));
        final int gap = gap(y, at[1]);
        synchronized (column) {
            for (int j = Math.max(0, gap + 1 - MOST); j < Math.min(y.length, gap + 1 + MOST); j++) {
                if (Double.isNaN(column[j])) {
                    final double value = value(x, v[j], at[0]);
                    column[j] = Double.isNaN(value) ? Double.POSITIVE_INFINITY : value;
                }
            }
            return value(y, column, at[1]);
        }
    }

    /** The slope along each variable, with its error. */
    public Derivatives.Result gradient(double[] at) {
        check(at);
        final Jet[] f = jets(at);
        if (y == null) {
            return new Derivatives.Result(new double[][]{{f[0].value[1]}}, new double[][]{{f[0].error[1]}}, 0);
        }
        return new Derivatives.Result(new double[][]{{f[1].value[0], f[0].value[1]}},
            new double[][]{{f[1].error[0], f[0].error[1]}}, 0);
    }

    /** The matrix of second derivatives, with their errors. */
    public Derivatives.Result hessian(double[] at) {
        check(at);
        final Jet[] f = jets(at);
        if (y == null) {
            return new Derivatives.Result(new double[][]{{f[0].value[2]}}, new double[][]{{f[0].error[2]}}, 0);
        }
        return new Derivatives.Result(new double[][]{{f[2].value[0], f[1].value[1]}, {f[1].value[1], f[0].value[2]}},
            new double[][]{{f[2].error[0], f[1].error[1]}, {f[1].error[1], f[0].error[2]}}, 0);
    }

    /** Whether a place is among the points, or no farther from them than they are from each other. */
    public boolean reaches(double[] at) {
        return within(x, at[0]) && (y == null || at.length > 1 && within(y, at[1]));
    }

    /** Whether the function can be told at a place: reached by its points, and where it has a value. */
    public boolean covers(double[] at) {
        return reaches(at) && (y == null ? run(x, v[0], at[0]) != null : !Double.isNaN(applyAsDouble(at)));
    }

    private void check(double[] at) {
        if (!reaches(at)) {
            throw new IllegalArgumentException("known only from " + Hepstats.fmt(x[0]) + " to " + Hepstats.fmt(x[x.length - 1])
                + (y == null ? "" : " in x, and from " + Hepstats.fmt(y[0]) + " to " + Hepstats.fmt(y[y.length - 1]) + " in y"));
        }
        if (!covers(at)) {
            throw new IllegalArgumentException("no value of the function is known there");
        }
    }

    private static boolean within(double[] p, double t) {
        final int n = p.length;
        return t >= p[0] - (p[1] - p[0]) && t <= p[n - 1] + (p[n - 1] - p[n - 2]);
    }

    /* ------------------------------------------------------------------ */
    /* Along a line, and across lines                                      */
    /* ------------------------------------------------------------------ */

    /** The value, the slope and the curvature at a place, with the error of each. */
    private record Jet(double[] value, double[] error) {

        static Jet none() {
            return new Jet(filled(3, Double.NaN), filled(3, Double.POSITIVE_INFINITY));
        }
    }

    /** The function at a place, then, on a grid, its slope and its curvature in x: each with how it goes along the other way. */
    private Jet[] jets(double[] at) {
        final double other = y == null ? 0 : at[1];
        final Place before = last;
        if (before != null && before.x == at[0] && before.y == other) {
            return before.jets;
        }
        final Jet[] found = y == null ? new Jet[]{along(0, at[0])} : across(at);
        last = new Place(at[0], other, found);
        return found;
    }

    /**
     * The points around a place that have a value, with none without in between, as {first, end}; null when too few, and
     * next to a point that has none: where between the two the function ends is not known.
     */
    private static int[] run(double[] p, double[] v, double t) {
        int gap = gap(p, t);
        if (gap > 0 && t == p[gap] && !Double.isFinite(v[gap + 1])) {
            gap--;
        }
        int first = gap + 1;
        int end = gap + 1;
        while (first > 0 && gap - first < MOST && Double.isFinite(v[first - 1])) {
            first--;
        }
        while (end < p.length && end - gap < MOST + 2 && Double.isFinite(v[end])) {
            end++;
        }
        return end - first < LEAST || first > gap || end < gap + 2 ? null : new int[]{first, end};
    }

    /** Along x, on a line of the grid; null where the function has no value. */
    private Jet along(int line, double at) {
        final int[] run = run(x, v[line], at);
        if (run == null) {
            return null;
        }
        final double[] p = Arrays.copyOfRange(x, run[0], run[1]);
        final double[] value = Arrays.copyOfRange(v[line], run[0], run[1]);
        final int gap = gap(p, at);
        final double around = scatter != null ? 0
            : shown.computeIfAbsent(line * x.length + run[0] + gap, k -> scatter(p, value, gap));
        // the digits of the values, and those of x where the function is steep
        final double steep = Math.abs((value[gap + 1] - value[gap]) / (p[gap + 1] - p[gap]) * at);
        final double[] own = new double[p.length];
        for (int i = 0; i < p.length; i++) {
            own[i] = SURE * (Special.EPS * (Math.abs(value[i]) + steep) + NOTHING * top
                + (scatter == null ? Math.max(around, digits.lost(value[i])) : scatter[run[0] + i]));
        }
        return jet(p, value, own, at, gap);
    }

    /** Along x on the lines nearest to the place, then across them: the function, its slope and its curvature in x. */
    private Jet[] across(double[] at) {
        final int gap = gap(y, at[1]);
        final int first = Math.max(0, gap + 1 - MOST);
        final int end = Math.min(y.length, gap + 1 + MOST);
        final double[] p = Arrays.copyOfRange(y, first, end);
        final double[][] value = new double[3][p.length];
        final double[][] error = new double[3][p.length];
        for (int j = 0; j < p.length; j++) {
            final Jet f = along(first + j, at[0]);
            for (int d = 0; d < 3; d++) {
                value[d][j] = f == null ? Double.NaN : f.value[d];
                error[d][j] = f == null ? 0 : f.error[d];
            }
        }
        final Jet[] out = new Jet[3];
        for (int d = 0; d < 3; d++) {
            final int[] run = run(p, value[d], at[1]);
            if (run == null) {
                out[d] = Jet.none();
                continue;
            }
            final double[] lines = Arrays.copyOfRange(p, run[0], run[1]);
            out[d] = jet(lines, Arrays.copyOfRange(value[d], run[0], run[1]), Arrays.copyOfRange(error[d], run[0], run[1]), at[1],
                gap(lines, at[1]));
        }
        return out;
    }

    private static double[] filled(int length, double with) {
        final double[] out = new double[length];
        Arrays.fill(out, with);
        return out;
    }

    /** The gap that holds a place, or the nearest one. */
    private static int gap(double[] p, double t) {
        final int i = Arrays.binarySearch(p, t);
        return Math.max(0, Math.min(p.length - 2, i >= 0 ? i : -i - 2));
    }

    /* ------------------------------------------------------------------ */
    /* The polynomial                                                      */
    /* ------------------------------------------------------------------ */

    /**
     * Points taken one at a time around a place, with the divided differences of their values: from the gap that holds it,
     * on the nearer side, or on the other when the next difference is far smaller there. Distances are measured from the
     * place, in widths of that gap.
     */
    private static final class Stencil {
        private final double[] p;
        private final double[] v;
        private final double t;
        final double width;
        private int l;
        private int r;
        int n = 2;
        /** The points in the order they were taken: how far from the place, which, the difference that ends with each. */
        final double[] far = new double[MOST];
        final int[] which = new int[MOST];
        final double[] difference = new double[MOST];
        /** Of each point, the product of its distances to the others. */
        final double[] apart = new double[MOST];
        /** The differences that start at the first point, and those that end at the last. */
        private double[] left = new double[MOST + 1];
        private double[] right = new double[MOST + 1];
        private double[] low = new double[MOST + 1];
        private double[] high = new double[MOST + 1];

        Stencil(double[] p, double[] v, double t, int gap) {
            this.p = p;
            this.v = v;
            this.t = t;
            this.width = p[gap + 1] - p[gap];
            this.l = gap;
            this.r = gap + 1;
            final boolean first = t - p[l] <= p[r] - t;
            which[0] = first ? l : r;
            which[1] = first ? r : l;
            far[0] = from(which[0]);
            far[1] = from(which[1]);
            left[0] = v[l];
            right[0] = v[r];
            left[1] = v[r] - v[l];
            right[1] = left[1];
            difference[0] = v[which[0]];
            difference[1] = left[1];
            apart[0] = far[0] - far[1];
            apart[1] = -apart[0];
        }

        private double from(int i) {
            return (p[i] - t) / width;
        }

        /** Takes one more point; false when there is none left to take. */
        boolean grow() {
            if (n == MOST || l == 0 && r == p.length - 1) {
                return false;
            }
            if (l > 0) {
                low[0] = v[l - 1];
                for (int j = 0; j < n; j++) {
                    low[j + 1] = (left[j] - low[j]) * width / (p[l + j] - p[l - 1]);
                }
            }
            if (r < p.length - 1) {
                high[0] = v[r + 1];
                for (int j = 0; j < n; j++) {
                    high[j + 1] = (high[j] - right[j]) * width / (p[r + 1] - p[r - j]);
                }
            }
            boolean down = l > 0;
            if (l > 0 && r < p.length - 1) {
                down = t - p[l - 1] <= p[r + 1] - t;
                final double near = Math.abs(down ? low[n] : high[n]);
                final double other = Math.abs(down ? high[n] : low[n]);
                if (other < 0.25 * near) {
                    down = !down;
                }
            }
            if (down) {
                l--;
                right[n] = low[n];
                final double[] was = left;
                left = low;
                low = was;
            } else {
                r++;
                left[n] = high[n];
                final double[] was = right;
                right = high;
                high = was;
            }
            which[n] = down ? l : r;
            far[n] = from(which[n]);
            difference[n] = down ? left[n] : right[n];
            apart[n] = 1;
            for (int j = 0; j < n; j++) {
                apart[j] *= far[j] - far[n];
                apart[n] *= far[n] - far[j];
            }
            n++;
            return true;
        }

        /** The scatter of the values that would alone make the last difference what it is. */
        double scatter() {
            double squares = 0;
            for (int j = 0; j < n; j++) {
                squares += 1 / (apart[j] * apart[j]);
            }
            return Math.abs(difference[n - 1]) / Math.sqrt(squares);
        }
    }

    /**
     * How much the values scatter around a gap. The divided differences, each held to what a scatter of 1 makes of it,
     * fall with the order as long as the function is smooth at their scale, and stop at the scatter: the median over the
     * places around, from the order where it stops falling.
     */
    private static double scatter(double[] p, double[] v, int gap) {
        final int from = Math.max(0, gap - AROUND);
        final int to = Math.min(p.length - 2, gap + AROUND);
        final double[][] shown = new double[MOST][to - from + 1];
        final int[] places = new int[MOST];
        for (int g = from; g <= to; g++) {
            final Stencil s = new Stencil(p, v, 0.5 * (p[g] + p[g + 1]), g);
            while (s.grow()) {
                shown[s.n - 1][places[s.n - 1]++] = s.scatter();
            }
        }
        final double[] median = new double[MOST];
        int n = 0;
        int least = 0;
        for (int k = LEAST - 1; k < MOST && places[k] >= 5; k++) {
            Arrays.sort(shown[k], 0, places[k]);
            median[n] = shown[k][places[k] / 2] / MEDIAN;
            least = median[n] < median[least] ? n : least;
            n++;
        }
        double sum = 0;
        for (int k = least; k < n; k++) {
            sum += median[k];
        }
        return n == 0 ? 0 : sum / (n - least);
    }

    /** The function alone at a place, not a number where it has no value: the terms of the polynomial say where to stop. */
    private static double value(double[] p, double[] v, double t) {
        final int[] run = run(p, v, t);
        if (run == null) {
            return Double.NaN;
        }
        final double[] points = Arrays.copyOfRange(p, run[0], run[1]);
        final double[] values = Arrays.copyOfRange(v, run[0], run[1]);
        final int gap = gap(points, t);
        final Stencil s = new Stencil(points, values, t, gap);
        final double digits = Special.EPS * (Math.abs(values[gap]) + Math.abs(values[gap + 1]));
        final double[] terms = new double[ROW];
        double product = 1;
        double now = 0;
        double best = Double.NaN;
        double least = Double.POSITIVE_INFINITY;
        for (int k = 0; k < MOST && least > digits && (k < 2 || s.grow()); k++) {
            terms[k % ROW] = s.difference[k] * product;
            now += terms[k % ROW];
            product *= -s.far[k];
            double off = 0;
            for (double term : terms) {
                off += Math.abs(term);
            }
            if (k + 1 >= LEAST && off < least) {
                least = off;
                best = now;
            }
        }
        return best;
    }

    /** The function, its slope and its curvature at a place, from values known each to an error of its own. */
    private static Jet jet(double[] p, double[] v, double[] own, double t, int gap) {
        final Stencil s = new Stencil(p, v, t, gap);
        final double[] value = filled(3, Double.NaN);
        final double[] error = filled(3, Double.POSITIVE_INFINITY);
        final double[] now = new double[3];
        // the product of the distances to the points taken before each, and its derivatives
        final double[][] before = new double[MOST + 1][3];
        final double[][] lost = new double[MOST][3];
        before[0][0] = 1;
        for (int k = 0; k < MOST && (k < 2 || s.grow()); k++) {
            final double[] b = before[k];
            final double far = -s.far[k];
            for (int d = 0; d < 3; d++) {
                now[d] += s.difference[k] * b[d];
            }
            before[k + 1][0] = far * b[0];
            before[k + 1][1] = b[0] + far * b[1];
            before[k + 1][2] = 2 * b[1] + far * b[2];
            if (k == 0) {
                continue;
            }
            // each point left out in turn: what the numbers lose, and what its own error does to them
            final double[] noise = new double[3];
            double s0 = 1;
            double s1 = 0;
            double s2 = 0;
            for (int j = k; j >= 0; j--) {
                final double[] a = before[j];
                final double[] w = {a[0] * s0, a[1] * s0 + a[0] * s1, a[2] * s0 + 2 * a[1] * s1 + a[0] * s2};
                final double e = own[s.which[j]] / s.apart[j];
                for (int d = 0; d < 3; d++) {
                    lost[k][d] += s.difference[k] * w[d] * (s.difference[k] * w[d]);
                    noise[d] += w[d] * e * (w[d] * e);
                }
                s2 = 2 * s1 - s.far[j] * s2;
                s1 = s0 - s.far[j] * s1;
                s0 = -s.far[j] * s0;
            }
            for (int d = 0; d < 3 && k + 1 >= LEAST; d++) {
                double squares = 0;
                final int from = Math.max(d, k - ROW + 1);
                for (int i = from; i <= k; i++) {
                    squares += lost[i][d];
                }
                final double off = Math.sqrt(squares / (k - from + 1) + noise[d]);
                if (off < error[d]) {
                    error[d] = off;
                    value[d] = now[d];
                }
            }
        }
        double scale = 1;
        for (int d = 1; d < 3; d++) {
            scale /= s.width;
            value[d] *= scale;
            error[d] *= scale;
        }
        return new Jet(value, error);
    }
}
