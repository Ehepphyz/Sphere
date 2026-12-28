package com.sphere.core.hepstats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Numerical derivatives with their errors, and the propagation of uncertainties through any function.
 *
 * <p>One engine computes derivatives, gradients, Hessians and tables of K points. A derivative is the limit of a quotient
 * at a zero step: the quotients at steps that shrink geometrically are extrapolated (a Richardson table whose orders are
 * those of the quotient's error), every entry with an error estimate. What the table cannot know, it checks:
 * <ul>
 * <li>every number is held to a witness, the function at a step the extrapolation never used: it ends the search as soon
 *     as the error is down to round-off, and refutes a number found with steps larger than the function's own scale, as a
 *     first step of a quarter of x is for a mass peak: those are forgotten and smaller ones tried;</li>
 * <li>a number limited by round-off (x close to 0, a step far smaller than the function's scale) climbs to larger steps;</li>
 * <li>differences are central where the function is defined on both sides of x, at a smaller step if need be, and
 *     one-sided where it is not;</li>
 * <li>inputs that act on different outputs are found by the first steps and then moved together; those that do not
 *     interact get no mixed second derivative, found by testing halves of them against halves;</li>
 * <li>the points all the derivatives need next are evaluated once, together, in one call when the function takes a table
 *     of points.</li>
 * </ul>
 *
 * <p>The errors are meant to be right, not only small: an infinite one says that no step agreed with its witness.
 */
public final class Derivatives {

    private Derivatives() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    public static final int AUTO = 2;
    public static final int CENTRAL = 0;
    public static final int FORWARD = 1;
    public static final int BACKWARD = -1;

    private static final double EPS = Special.EPS;
    /** The witness stands at this fraction of a step: on no grid of steps. */
    private static final double PHI = 0.6180339887498949;
    /** The smallest step, relative to x (64 of its last digits), and how many times the first step a step may be. */
    private static final double SMALLEST = 1.4210854715202004e-14;
    private static final double LARGEST = 1e36;
    /** How many times its estimate an error may be before it is disbelieved. */
    private static final double TRUST = 4;
    /** The points of a table worked on at once. */
    private static final int CHUNK = 1024;

    /** r^n by multiplications: the same bits in every language. */
    private static double ipow(double r, int n) {
        if (n < 0) return 1.0 / ipow(r, -n);
        double y = 1;
        for (int i = 0; i < n; i++) y *= r;
        return y;
    }

    /** How a derivative is computed. Every field has a default that suits most functions. */
    public static final class Options {
        /** AUTO (central where the function is defined around x, else one-sided), CENTRAL, FORWARD or BACKWARD. */
        public int method = AUTO;
        /** The relative precision wanted; 0 asks for the best the function allows. */
        public double rtol = 0;
        /** The most steps of an extrapolation; 0: as many as it takes. */
        public int maxiter = 0;
        /** The highest order of the extrapolation. */
        public int maxorder = 3;
        /** The first step, relative to |x_j| (absolute where x_j = 0). */
        public double step = 0.25;
        /** The factor the step shrinks by at each iteration. */
        public double factor = 0.5;
        /** Each output depends on its own input only (f_i on x_i): the diagonal is computed in one sweep. */
        public boolean diagonal;
        /** The inputs to differentiate along (null: all); the others get 0. */
        public boolean[] mask;
        /** Whether to look for inputs that act on different outputs (moved together) or do not interact (a zero). */
        public boolean explore = true;
        /** How many times the first step may shrink, and grow. */
        int deepest;
        int highest;

        public Options method(int m) {
            method = m;
            return this;
        }

        public Options rtol(double r) {
            rtol = r;
            return this;
        }

        public Options maxiter(int m) {
            maxiter = m;
            return this;
        }

        public Options maxorder(int m) {
            maxorder = m;
            return this;
        }

        public Options step(double s, double f) {
            step = s;
            factor = f;
            return this;
        }

        public Options diagonal(boolean d) {
            diagonal = d;
            return this;
        }

        public Options mask(boolean[] m) {
            mask = m;
            return this;
        }

        public Options explore(boolean e) {
            explore = e;
            return this;
        }

        void check() {
            if (maxiter < 0) throw new IllegalArgumentException("maxiter must be >= 0");
            if (maxorder < 0) throw new IllegalArgumentException("maxorder must be >= 0");
            if (!(step > 0 && step < 0.5)) throw new IllegalArgumentException("the first step must be between 0 and 0.5");
            if (!(factor > 0 && factor < 1)) throw new IllegalArgumentException("the step factor must be between 0 and 1");
            if (method != AUTO && method != CENTRAL && method != FORWARD && method != BACKWARD) {
                throw new IllegalArgumentException("method must be AUTO, CENTRAL, FORWARD or BACKWARD");
            }
            deepest = 0;
            highest = 0;
            for (double s = step * factor; s >= SMALLEST; s *= factor) deepest++;
            for (double s = 1 / factor; s <= LARGEST; s /= factor) highest++;
        }

        /** The step of a level, in units of the first step; that of its witness. */
        double grid(int level, boolean witness) {
            final double u = ipow(factor, level);
            return witness ? PHI * u : u;
        }
    }

    /**
     * value[i][j] = ∂f_i/∂x_j and its error (a diagonal result has one column: value[i][0] = ∂f_i/∂x_i); calls is how
     * many times the function was evaluated for it. An infinite error says that no step agreed with the check made of
     * every result: a kink, an infinite slope.
     */
    public record Result(double[][] value, double[][] error, int calls) {

        /** The derivative of a function of one number to one number. */
        public double scalar() {
            return value[0][0];
        }

        public double scalarError() {
            return error[0][0];
        }

        /** Each derivative with its error: one, a row of them, or a matrix by rows. */
        @Override
        public String toString() {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < value.length && i < 6; i++) {
                final int n = value[i].length;
                sb.append(i > 0 ? ", " : "").append(n > 1 ? "[" : "");
                for (int j = 0; j < n && j < 8; j++) sb.append(j > 0 ? ", " : "").append(said(value[i][j], error[i][j]));
                sb.append(n > 8 ? ", …" : "").append(n > 1 ? "]" : "");
            }
            if (value.length > 6) sb.append(", … (").append(value.length).append(')');
            return value.length > 1 ? "[" + sb + "]" : sb.toString();
        }
    }

    /** "1.234 ± 0.005", or that there is no derivative when the error is infinite. */
    public static String said(double value, double error) {
        return Double.isInfinite(error) ? "none (a kink, or an infinite slope)" : new Hepstats.Value(value, error).toString();
    }

    /** y = f(x) and its covariance. */
    public record Propagated(double[] y, double[][] cov) {

        public double[] errors() {
            final double[] e = new double[y.length];
            for (int i = 0; i < e.length; i++) e[i] = Math.sqrt(cov[i][i]);
            return e;
        }

        @Override
        public String toString() {
            final StringBuilder sb = new StringBuilder();
            final double[] e = errors();
            for (int i = 0; i < e.length; i++) sb.append(i > 0 ? ", " : "").append(new Hepstats.Value(y[i], e[i]));
            return e.length > 1 ? "[" + sb + "]" : sb.toString();
        }
    }

    /** What a Monte Carlo propagation found: the mean and covariance of f, and its 15.87 %, 50 % and 84.13 % quantiles. */
    public record MonteCarlo(double[] mean, double[][] cov, double[][] quantiles, int samples) {
        @Override
        public String toString() {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < mean.length; i++) {
                sb.append(i > 0 ? "; " : "").append(new Hepstats.Value(mean[i], Math.sqrt(cov[i][i]))).append(", 68% of draws in ")
                    .append(new Hepstats.Interval(quantiles[i][0], quantiles[i][2]));
            }
            return sb.toString();
        }
    }

    /* ------------------------------------------------------------------ */
    /* One number, extrapolated and held to a witness                      */
    /* ------------------------------------------------------------------ */

    /** A row of the table: its number, truncation and round-off, and the levels a..b it rests on. */
    private record Row(double value, double trunc, double round, int a, int b) {
    }

    /** A quotient at a level: its round-off, its grain, its size if nothing cancelled, and the even part beside it. */
    private record Quotient(double q, double noise, double grain, double vary, double even) {
    }

    /**
     * One number: the limit at t = 0 of a quotient q(t) whose error is a series in t^power, from q at the steps r^level.
     *
     * <p>It says in ask what it needs, LEVEL (q at level) or WITNESS (q at the witness of level a, against the polynomial
     * through the levels a..b), and is told; DONE when it has value, error, and top, the level of the largest step it
     * rests on. The table extrapolates; the witness, a step no level uses, measures what the table cannot see: it stops it
     * as soon as the error is down to round-off, and refutes a number found with steps larger than the function's own
     * scale (a narrow peak stepped over), which are then forgotten. A number limited by round-off climbs to larger steps.
     * q comes with its round-off, as the function's size says, its grain, what the rounding of x does through the
     * function's slope, and vary, the size q would have if the function's changes did not cancel.
     */
    private static final class Seq {
        static final int DONE = 0;
        static final int LEVEL = 1;
        static final int WITNESS = 2;

        final int power;
        final int order;
        final int units;
        final Options opt;
        final int maxorder;
        final double[] coef;
        final double[] amp;
        final Map<Integer, Quotient> at = new HashMap<>();
        final int origin;
        final double natural;
        double value = Double.NaN;
        double error = Double.POSITIVE_INFINITY;
        boolean sure;
        int top;
        boolean limited;
        double part = Double.POSITIVE_INFINITY;
        boolean climbing;
        boolean anchored;
        double anchorValue;
        double anchorError;
        int good;
        int bad;
        int refuted;
        double missed;
        double spareValue = Double.NaN;
        double spareError = Double.POSITIVE_INFINITY;
        double sparePart = Double.POSITIVE_INFINITY;
        int ask = LEVEL;
        int level;
        int a;
        int b;
        // the table being filled
        int s;
        int k;
        double[] row;
        int stall;
        double scatter;
        double last;
        double slack;
        double guess;
        boolean ended;
        boolean measured;
        boolean doubted;
        int doubt;
        double proof;
        int patience;
        Row best;
        Row claim;

        Seq(int power, int order, Options opt, double natural, int first) {
            this.power = power;
            this.order = order;
            this.opt = opt;
            this.units = power + order;
            this.maxorder = power == 2 ? opt.maxorder : 2 * opt.maxorder;
            this.coef = new double[maxorder + 1];
            this.amp = new double[maxorder + 1];
            amp[0] = 1;
            for (int l = 1; l <= maxorder; l++) {
                final double rp = 1.0 / ipow(opt.factor, power * l);
                coef[l] = 1 / (rp - 1);
                amp[l] = amp[l - 1] * (rp + 1) / (rp - 1);
            }
            this.origin = first;
            this.natural = natural;
            this.top = first;
            this.good = first;
            this.bad = -opt.highest - 1;
            start(first);
            this.level = first;
            this.a = first;
            this.b = first;
        }

        /** A table from level s on. */
        void start(int from) {
            s = from;
            k = from;
            row = null;
            stall = 0;
            scatter = 0;
            last = Double.POSITIVE_INFINITY;
            slack = 0;
            guess = Double.POSITIVE_INFINITY;
            ended = false;
            measured = false;
            doubted = false;
            proof = 0.02;
            patience = 2;
            best = new Row(Double.NaN, Double.POSITIVE_INFINITY, 0, from, from);
            claim = best;
        }

        /** The table from a level on, as far as the levels known go. */
        void run(int from) {
            int j = from;
            while (true) {
                if (j > opt.deepest) {
                    giveUp();
                    return;
                }
                final Quotient q = at.get(j);
                if (q == null) {
                    ask = LEVEL;
                    level = j;
                    return;
                }
                if (!Double.isFinite(q.q)) start(j + 1);
                else if (add(j, q)) return;
                j++;
            }
        }

        /** The row of a level; true when the run is over, with something to ask or nothing more to do. */
        private boolean add(int j, Quotient at0) {
            int n = j - s;
            k = j;
            if (n == 0) {
                row = new double[]{at0.q};
                if (!sure) value = row[0];
                if (opt.maxiter == 1) {
                    ask = DONE;
                    return true;
                }
                return false;
            }
            double rb = Double.NaN;
            double re = Double.POSITIVE_INFINITY;
            double rt = Double.POSITIVE_INFINITY;
            double rn = 0;
            int rl = 0;
            final int most = Math.min(n, maxorder);
            final double[] now = new double[most + 1];
            now[0] = at0.q;
            for (int l = 1; l <= most; l++) {
                now[l] = now[l - 1] + (now[l - 1] - row[l - 1]) * coef[l];
                final double trunc = Math.max(Math.abs(now[l] - now[l - 1]), Math.abs(now[l] - row[l - 1]));
                final double noise = amp[l] * at0.noise;
                if (trunc + noise < re) {
                    rb = now[l];
                    re = trunc + noise;
                    rt = trunc;
                    rn = noise;
                    rl = l;
                }
            }
            if (maxorder == 0) {
                // nothing to extrapolate with
                rb = now[0];
                rt = Math.abs(now[0] - row[0]);
                rn = at0.noise;
                re = rt + rn;
            }
            row = now;
            final Row here = new Row(rb, rt, rn, j - rl, j);
            doubted = false;
            if (re < best.trunc + best.round) {
                best = here;
                stall = 0;
                scatter = 0;
            } else {
                stall++;
                scatter = Math.max(scatter, rt * ipow(opt.factor, order * stall));
                final double gap = Math.abs(best.value - rb);
                if (gap > TRUST * (best.trunc + best.round) && gap > 100 * at0.noise) {
                    // smaller steps see something else: a structure the best number missed, or the function's own noise;
                    // a structure closes in on its number, or leaps, and noise does neither: a few more steps tell
                    if (rt < 0.5 * last && 0.5 * last < 0.25 * slack) {
                        doubted = true;
                        doubt = Math.max(j - rl, s + 1);
                        proof = 1e-4;
                    } else if (leaps(j)) {
                        doubted = true;
                        doubt = j + 2 * refuted;
                        proof = 0.02;
                    } else {
                        patience = 6;
                    }
                }
            }
            final double pace = n >= 2 && last > 0 ? Math.min(1.0, rt / last) : 1;
            slack = last < Double.POSITIVE_INFINITY ? last : 0;
            last = rt;
            ended = 0 < opt.maxiter && opt.maxiter <= n + 1 || n > maxorder && stall >= patience;
            // what is really left of the truncation, the rows closing in at this pace
            guess = rt * pace;
            final double left = TRUST * guess;
            if (doubted && opt.maxiter == 0) {
                claim = best;
                measured = false;
            } else if (rt <= rn || n >= 2 && left <= rn || opt.rtol > 0 && left + rn <= opt.rtol * Math.abs(rb)) {
                claim = here;
                measured = true;
                doubted = false;
            } else if (ended) {
                if (opt.maxiter == 0 && best.trunc > 100 * best.round && best.trunc > 1e-3 * at.get(best.b).vary) {
                    // it still changes by more than round-off could
                    doubted = true;
                    doubt = j + 2 * refuted;
                    proof = 0.02;
                }
                claim = best;
                measured = false;
            } else {
                return false;
            }
            ask = WITNESS;
            a = claim.a;
            b = claim.b;
            return true;
        }

        /** True when q has been growing as 1/t^order: the function leaps between x and the smallest step. */
        private boolean leaps(int j) {
            final Quotient q2 = at.get(j - 2);
            if (q2 == null) return false;
            final double d1 = at.get(j).q - at.get(j - 1).q;
            final double d0 = at.get(j - 1).q - q2.q;
            final double full = d0 / ipow(opt.factor, order);
            return Math.abs(d1) > 100 * at.get(j).noise && Math.abs(d1 - full) <= 0.25 * Math.abs(full);
        }

        void tellLevel(Quotient q) {
            at.put(level, q);
            if (climbing) climbed(level);
            else run(level);
        }

        /** The polynomial through q (or the even parts) at the levels a..b at the witness, in (t / t_a)^power. */
        double interpolate(boolean even) {
            final double v = ipow(PHI, power);
            final int m = b - a + 1;
            final double[] node = new double[m];
            final double[] p = new double[m];
            for (int j = 0; j < m; j++) {
                node[j] = ipow(opt.factor, power * j);
                final Quotient q = at.get(a + j);
                p[j] = even ? q.even : q.q;
            }
            for (int w = 1; w < m; w++) {
                for (int i = 0; i < m - w; i++) {
                    p[i] = ((v - node[i + w]) * p[i] + (node[i] - v) * p[i + 1]) / (node[i] - node[i + w]);
                }
            }
            return p[0];
        }

        /** How far the function is, at the witness, from what the table says it is there. */
        void tellWitness(double off, double noise) {
            final Row c0 = claim;
            final double miss = Double.isFinite(off) ? Math.abs(off) : Double.POSITIVE_INFINITY;
            final Quotient qb = at.get(c0.b);
            final double v = ipow(PHI, power);
            double c = 1;                       // what a miss there says of the miss at zero
            for (int j = c0.a; j <= c0.b; j++) {
                final double z = ipow(opt.factor, power * (j - c0.a));
                c *= z / Math.abs(v - z);
            }
            final double w = c * Math.max(0.0, miss - noise - 3 * qb.noise);
            // the truncation of a last row may be small by chance: that of the row before counts too
            if (w > TRUST * ((measured ? Math.max(c0.trunc, slack) : c0.trunc) + c0.round)
                || doubted && !(Math.max(miss, c0.trunc) <= proof * Math.max(Math.abs(c0.value), 0.1 * qb.vary))) {
                missed = w;
                if (sure) {
                    settle();
                    return;
                }
                final double e = c0.trunc + c0.round + TRUST * w;
                final double share = proportion(c0.value, e, qb);
                if (share < sparePart) {
                    spareValue = c0.value;
                    spareError = e;
                    sparePart = share;
                }
                refute();
                return;
            }
            // the round-off the function's size says, that of x when the witness does not rule it out, what is left of the
            // truncation, and a miss neither explains: the function's own noise
            double e = c0.round + c * miss + TRUST * w + Math.min(amp[c0.b - c0.a] * qb.grain, 3 * miss);
            if (miss > noise + 3 * qb.noise + TRUST * guess / c) e += 2 * miss;
            if (!measured) e = Math.max(e, Math.max(c0.trunc, scatter) + c0.round);
            if ((!sure || e < error) && (!anchored || Math.abs(c0.value - anchorValue) <= TRUST * (e + anchorError))) {
                value = c0.value;
                error = e;
                top = c0.a;
                limited = c0.trunc <= TRUST * c0.round;
                part = proportion(c0.value, e, qb);
            }
            sure = true;
            if (ended || doubted || c0.trunc <= c0.round || TRUST * w <= c0.round
                || opt.rtol > 0 && error <= opt.rtol * Math.abs(value)) {
                settle();
            } else {
                run(k + 1);
            }
        }

        private static double proportion(double v, double e, Quotient q) {
            final double size = Math.max(Math.abs(v), 0.1 * q.vary);
            return size > 0 ? e / size : e > 0 ? Double.POSITIVE_INFINITY : 0;
        }

        /** A number refuted at a large step, yet better than what smaller ones give: the function is noisy. */
        private boolean fallBack() {
            if (sparePart < 0.5 && sparePart < part) {
                value = spareValue;
                error = spareError;
                return true;
            }
            return false;
        }

        /** Steps this large say nothing of the function at x: they are forgotten, and smaller ones tried. */
        private void refute() {
            final int next = doubted ? doubt : k + 2 * refuted;
            refuted++;
            bad = Math.max(bad, best.a);
            if (next > opt.deepest) {
                giveUp();
                return;
            }
            start(next);
            run(next);
        }

        /** No step agrees with its witness: the last number if it settled all the same, else no error holds. */
        private void giveUp() {
            ask = DONE;
            if (fallBack() || sure) return;
            value = best.value;
            error = TRUST * Math.max(best.trunc + best.round, missed);
            final Quotient q = at.get(origin);
            if (!(error <= 1e-3 * (q == null ? 0.0 : q.vary))) error = Double.POSITIVE_INFINITY;
        }

        /** Done, unless larger steps could bring the round-off down. */
        private void settle() {
            ask = DONE;
            if (fallBack()) return;
            if (anchored || opt.rtol > 0 || top > s + 1 || !limited) return;
            if (error > 64 * EPS * Math.max(natural, Math.abs(value))) {
                anchored = true;
                anchorValue = value;
                anchorError = error;
                climbing = true;
                good = s;
                climb(0.0, at.get(s).noise);
            }
        }

        /** The larger step to try next: where the truncation should be a thousandth of the function. */
        private void climb(double dev, double noise) {
            if (noise <= 16 * EPS * Math.max(natural, Math.abs(anchorValue))) {
                resettle(good);
                return;
            }
            final double size = noise / (2 * EPS);
            double seen = size > 0 ? Math.max(dev, noise) / size : 1;
            final double grow = 1.0 / ipow(opt.factor, units);
            int up = 0;
            while (seen * grow <= 1e-3 && up < 24) {
                seen *= grow;
                up++;
            }
            int j = good - up;
            if (j <= bad) j = good - (good - bad) / 2;
            if (j >= good || j < -opt.highest) {
                resettle(good);
            } else if (at.containsKey(j)) {
                climbed(j);
            } else {
                ask = LEVEL;
                level = j;
            }
        }

        private void climbed(int j) {
            final Quotient q = at.get(j);
            final double size = q.noise / (2 * EPS);
            final double dev = Math.abs(q.q - anchorValue);
            if (!Double.isFinite(q.q) || !(dev <= 0.1 * size + TRUST * (anchorError + q.noise))) {
                bad = j;
                climb(0.0, at.get(good).noise);
            } else if (!(q.noise < 0.5 * at.get(good).noise)) {
                resettle(good);                 // larger steps bring nothing more
            } else {
                good = j;
                if (dev > 1e-3 * size) resettle(j);
                else climb(Math.max(0.0, dev - TRUST * (anchorError + q.noise)), q.noise);
            }
        }

        private void resettle(int from) {
            climbing = false;
            ask = DONE;
            if (from < s) {
                start(from);
                run(from);
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* The points asked for                                                */
    /* ------------------------------------------------------------------ */

    /** Some coordinates of a point and where they are moved to; none for the point itself. */
    private static final class Moves {
        static final Moves NONE = new Moves(new int[0], new double[0]);
        final int[] j;
        final double[] to;
        private final int hash;

        Moves(int[] j, double[] to) {
            this.j = j;
            this.to = to;
            this.hash = 31 * Arrays.hashCode(j) + Arrays.hashCode(to);
        }

        static Moves of(int j, double to) {
            return new Moves(new int[]{j}, new double[]{to});
        }

        Moves and(Moves o) {
            final int[] jj = Arrays.copyOf(j, j.length + o.j.length);
            final double[] tt = Arrays.copyOf(to, to.length + o.to.length);
            System.arraycopy(o.j, 0, jj, j.length, o.j.length);
            System.arraycopy(o.to, 0, tt, to.length, o.to.length);
            return new Moves(jj, tt);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Moves m && Arrays.equals(j, m.j) && Arrays.equals(to, m.to);
        }
    }

    /** The user's function behind one face: a batch of points to the outputs of each. */
    private abstract static class Asker {
        /** The outputs at each point, null where the function is not defined (the reason then in failed). */
        abstract double[][] many(double[][] batch, RuntimeException[] failed);

        /** True when the whole batch is one call. */
        boolean whole() {
            return false;
        }
    }

    /** A function of one point, asked point by point. */
    private static final class OneByOne extends Asker {
        private final Function<double[], double[]> f;

        OneByOne(Function<double[], double[]> f) {
            this.f = f;
        }

        @Override
        double[][] many(double[][] batch, RuntimeException[] failed) {
            final double[][] out = new double[batch.length][];
            for (int p = 0; p < batch.length; p++) {
                try {
                    out[p] = f.apply(batch[p]);
                    if (out[p] == null) throw new IllegalArgumentException("the function returned nothing");
                } catch (ArithmeticException | IllegalArgumentException e) {
                    failed[p] = e;
                }
            }
            return out;
        }
    }

    /** A function of a table of points, N x P to M x P, asked for a whole batch at once. */
    private static final class Whole extends Asker {
        private final Function<double[][], double[][]> f;

        Whole(Function<double[][], double[][]> f) {
            this.f = f;
        }

        @Override
        boolean whole() {
            return true;
        }

        @Override
        double[][] many(double[][] batch, RuntimeException[] failed) {
            final int count = batch.length;
            final int n = batch[0].length;
            final double[][] table = new double[n][count];
            for (int p = 0; p < count; p++) for (int j = 0; j < n; j++) table[j][p] = batch[p][j];
            final double[][] y = f.apply(table);
            final double[][] out = new double[count][y.length];
            for (int i = 0; i < y.length; i++) {
                if (y[i].length != count) {
                    throw new IllegalArgumentException("a function of a table of " + count + " points must return that many columns");
                }
                for (int p = 0; p < count; p++) out[p][i] = y[i][p];
            }
            return out;
        }
    }

    /**
     * The points the derivatives ask for, each evaluated once, all those of a round together. A point is one of the K
     * points of the table with some coordinates moved. Coordinates found to act on different outputs (or all of them, when
     * each output depends on its own input alone) are moved together: they share evaluations.
     */
    private static final class Points {
        final Asker ask;
        final double[][] points;
        final boolean diagonal;
        final List<Map<Moves, double[]>> known = new ArrayList<>();
        final List<Set<Moves>> asked = new ArrayList<>();
        final int[][] together;
        final int[] spent;

        Points(Asker ask, double[][] points, boolean diagonal) {
            this.ask = ask;
            this.points = points;
            this.diagonal = diagonal;
            for (int c = 0; c < points.length; c++) {
                known.add(new HashMap<>());
                asked.add(new LinkedHashSet<>());
            }
            together = new int[points.length][];
            spent = new int[points.length];
        }

        void want(int c, Moves moves) {
            if (!known.get(c).containsKey(moves)) asked.get(c).add(moves);
        }

        void run() {
            final List<double[]> batch = new ArrayList<>();
            final List<Integer> column = new ArrayList<>();
            final List<List<Moves>> names = new ArrayList<>();
            for (int c = 0; c < points.length; c++) {
                final Set<Moves> wanted = asked.get(c);
                if (wanted.isEmpty()) continue;
                final int[] group = together[c];
                final List<List<Moves>> merged = new ArrayList<>();
                if (group == null) {
                    for (Moves m : wanted) merged.add(List.of(m));
                } else {
                    final Map<Long, List<Moves>> slots = new HashMap<>();
                    final Map<Integer, Integer> used = new HashMap<>();
                    for (Moves m : wanted) {
                        if (m.j.length != 1) {
                            merged.add(List.of(m));
                            continue;
                        }
                        final int turn = used.merge(m.j[0], 1, Integer::sum) - 1;
                        final long key = ((long) group[m.j[0]] << 32) | turn;
                        List<Moves> slot = slots.get(key);
                        if (slot == null) {
                            slot = new ArrayList<>();
                            slots.put(key, slot);
                            merged.add(slot);
                        }
                        slot.add(m);
                    }
                }
                for (List<Moves> slot : merged) {
                    final double[] p = points[c].clone();
                    for (Moves m : slot) for (int i = 0; i < m.j.length; i++) p[m.j[i]] = m.to[i];
                    batch.add(p);
                    column.add(c);
                    names.add(slot);
                }
                spent[c] += merged.size();
                wanted.clear();
            }
            if (batch.isEmpty()) return;
            final RuntimeException[] failed = new RuntimeException[batch.size()];
            final double[][] ys = ask.many(batch.toArray(new double[0][]), failed);
            for (int p = 0; p < ys.length; p++) {
                final int c = column.get(p);
                double[] y = ys[p];
                if (failed[p] != null) {        // not defined there (it must be at the point itself)
                    if (names.get(p).get(0).j.length == 0) throw failed[p];
                    y = new double[known.get(c).get(Moves.NONE).length];
                    Arrays.fill(y, Double.NaN);
                }
                for (Moves m : names.get(p)) known.get(c).put(m, y);
            }
        }
    }

    private static boolean finite(double[] v) {
        for (double d : v) if (!Double.isFinite(d)) return false;
        return true;
    }

    /* ------------------------------------------------------------------ */
    /* One input, one point                                                */
    /* ------------------------------------------------------------------ */

    /** Something that asks for points and is done when its numbers are. */
    private interface Task {
        void request();

        /** Uses all that is known; true when done. */
        boolean advance();
    }

    /** The outputs' derivatives of an order (1 or 2) along one input j at one point c. */
    private static final class Line implements Task {
        final Points points;
        final int c;
        final int j;
        final Options opt;
        final int order;
        final Map<Moves, double[]> known;
        final double x;
        final double h;
        int method;
        int side;
        int probing;
        int[] outputs = new int[0];
        Seq[] seqs = new Seq[0];
        double[] steep = new double[0];

        Line(Points points, int c, int j, Options opt, int order) {
            this.points = points;
            this.c = c;
            this.j = j;
            this.opt = opt;
            this.order = order;
            this.known = points.known.get(c);
            this.x = points.points[c][j];
            final double first = opt.step * Math.abs(x);
            this.h = first == 0 ? opt.step : first;
            this.method = opt.method;
        }

        Moves place(int way, int level, boolean witness) {
            return Moves.of(j, x + way * h * opt.grid(level, witness));
        }

        /** The outputs at a point. */
        double[] out(Moves m) {
            final double[] y = known.get(m);
            return points.diagonal ? new double[]{y[j]} : y;
        }

        /** The side it moves to when moved with others. */
        int way() {
            return method == CENTRAL ? 1 : method;
        }

        void requestSides() {
            points.want(c, Moves.NONE);
            if (method != BACKWARD) points.want(c, place(1, probing, false));
            if (method != FORWARD) points.want(c, place(-1, probing, false));
        }

        /** Central where the function is defined on both sides, at a smaller step if need be, else the side it has. */
        boolean decide() {
            if (opt.method != AUTO) return true;
            if (!finite(out(Moves.NONE))) {
                method = CENTRAL;
                return true;
            }
            final boolean p = finite(out(place(1, probing, false)));
            final boolean m = finite(out(place(-1, probing, false)));
            if (p && m) {
                method = CENTRAL;
                return true;
            }
            if (side == 0) side = p ? FORWARD : m ? BACKWARD : 0;
            if (probing < 3 || side == 0 && probing < 20) {
                probing++;
                return false;
            }
            method = side != 0 ? side : CENTRAL;
            if (side != 0) probing = 0;
            return true;
        }

        void begin(int[] on) {
            outputs = on;
            final double[] f0 = out(Moves.NONE);
            final double scale = ipow(Math.max(Math.abs(x), 1.0), order);
            seqs = new Seq[on.length];
            steep = new double[on.length];
            for (int n = 0; n < on.length; n++) {
                seqs[n] = new Seq(method == CENTRAL ? 2 : 1, order, opt, Math.abs(f0[on[n]]) / scale, probing);
                if (!Double.isFinite(f0[on[n]])) seqs[n].ask = Seq.DONE;
            }
        }

        private Moves[] needs(int level, boolean witness) {
            if (method == CENTRAL) {
                if (witness && order == 1) return new Moves[]{place(1, level, true)};
                return new Moves[]{place(1, level, witness), place(-1, level, witness)};
            }
            if (order == 1) return new Moves[]{place(method, level, witness)};
            return new Moves[]{place(method, level, witness), place(method, level - 1, witness)};
        }

        @Override
        public void request() {
            for (Seq s : seqs) {
                if (s.ask == Seq.DONE) continue;
                final boolean witness = s.ask == Seq.WITNESS;
                for (Moves m : needs(witness ? s.a : s.level, witness)) points.want(c, m);
            }
        }

        @Override
        public boolean advance() {
            boolean done = true;
            for (int n = 0; n < seqs.length; n++) {
                final Seq s = seqs[n];
                while (s.ask != Seq.DONE) {
                    final boolean witness = s.ask == Seq.WITNESS;
                    final int level = witness ? s.a : s.level;
                    boolean missing = false;
                    for (Moves m : needs(level, witness)) missing |= !known.containsKey(m);
                    if (missing) {
                        done = false;
                        break;
                    }
                    if (!witness) {
                        s.tellLevel(quotient(level, false, n));
                    } else if (order == 1 && method == CENTRAL) {
                        // one point is enough: the odd and the even part of the table are both held to it
                        final Moves m = place(1, level, true);
                        final double f0 = out(Moves.NONE)[outputs[n]];
                        final double ft = out(m)[outputs[n]];
                        final double t = m.to[0] - x;
                        s.tellWitness((ft - f0) / t - s.interpolate(false) - 0.5 * t * s.interpolate(true),
                            2 * EPS * (Math.abs(ft) + Math.abs(f0)) / t);
                    } else {
                        final Quotient q = quotient(level, true, n);
                        s.tellWitness(q.q - s.interpolate(false), q.noise);
                    }
                }
            }
            return done;
        }

        private Quotient quotient(int level, boolean witness, int n) {
            final int i = outputs[n];
            final double f0 = out(Moves.NONE)[i];
            if (method == CENTRAL) {
                final Moves up = place(1, level, witness);
                final Moves down = place(-1, level, witness);
                final double hp = up.to[0] - x;
                final double hm = x - down.to[0];
                final double fp = out(up)[i];
                final double fm = out(down)[i];
                final double second = 2 * ((fp - f0) / hp - (f0 - fm) / hm) / (hp + hm);
                final double slope = 0.5 * (Math.abs(fp - f0) / hp + Math.abs(f0 - fm) / hm);
                if (slope > steep[n]) steep[n] = slope;
                final double grain = 2 * EPS * Math.abs(x) * steep[n];
                if (order == 1) {
                    final double span = hp + hm;
                    return new Quotient((fp - fm) / span, 2 * EPS * (Math.abs(fp) + Math.abs(fm)) / span, grain / span, slope,
                        second);
                }
                return new Quotient(second,
                    4 * EPS * (Math.abs(fp) / hp + Math.abs(f0) * (1 / hp + 1 / hm) + Math.abs(fm) / hm) / (hp + hm),
                    2 * grain / (hp * hm), 4 * slope / (hp + hm), 0);
            }
            final Moves near = place(method, level, witness);
            final double h1 = near.to[0] - x;
            final double f1 = out(near)[i];
            final double g1 = (f1 - f0) / h1;
            final double n1 = 2 * EPS * (Math.abs(f1) + Math.abs(f0)) / Math.abs(h1);
            final double s1 = 2 * EPS * Math.abs(x) * Math.abs(g1) / Math.abs(h1);
            if (order == 1) return new Quotient(g1, n1, s1, Math.abs(g1), 0);
            final Moves far = place(method, level - 1, witness);
            final double h2 = far.to[0] - x;
            final double f2 = out(far)[i];
            final double g2 = (f2 - f0) / h2;
            final double n2 = 2 * EPS * (Math.abs(f2) + Math.abs(f0)) / Math.abs(h2);
            return new Quotient(2 * (g2 - g1) / (h2 - h1), 2 * (n1 + n2) / Math.abs(h2 - h1), 4 * s1 / Math.abs(h2 - h1),
                2 * (Math.abs(g1) + Math.abs(g2)) / Math.abs(h2 - h1), 0);
        }
    }

    /** Asks for the sides of the lines still open; those decided leave. */
    private static void decide(List<Line> open) {
        open.removeIf(Line::decide);
    }

    private static int[] inputs(int n, boolean[] mask) {
        int count = 0;
        for (int j = 0; j < n; j++) if (mask == null || mask[j]) count++;
        final int[] out = new int[count];
        int k = 0;
        for (int j = 0; j < n; j++) if (mask == null || mask[j]) out[k++] = j;
        return out;
    }

    /** What is found at one point: a value and an error for each output and input, or pair of inputs. */
    private interface Solved extends Task {
        double[][][] result();
    }

    /* ------------------------------------------------------------------ */
    /* First derivatives                                                   */
    /* ------------------------------------------------------------------ */

    /**
     * The derivatives of every output along every input at one point (or, when each output depends on its own input alone,
     * the diagonal of an order). The first steps tell which outputs each input acts on; inputs that share none are moved
     * together from then on, and the result is held to the function along a direction that moves them all.
     */
    private static final class Slopes implements Solved {
        private static final int SIDES = 0;
        private static final int STEPS = 1;
        private static final int AUDIT = 2;
        private final Points points;
        private final int c;
        private final Options opt;
        private final int order;
        private final int n;
        private final int[] inputs;
        private boolean explore;
        private List<Line> lines;
        private List<Line> open;
        private int phase;
        private boolean packed;
        private Moves up;
        private Moves down;

        Slopes(Points points, int c, Options opt, int order) {
            this.points = points;
            this.c = c;
            this.opt = opt;
            this.order = order;
            this.n = points.points[c].length;
            this.inputs = inputs(n, opt.mask);
            this.explore = opt.explore && order == 1 && !points.diagonal && inputs.length > 2;
            begin();
        }

        private void begin() {
            lines = new ArrayList<>();
            for (int j : inputs) lines.add(new Line(points, c, j, opt, order));
            phase = SIDES;
            open = new ArrayList<>(lines);
            packed = false;
            if (points.diagonal) points.together[c] = new int[n];
        }

        @Override
        public void request() {
            points.want(c, Moves.NONE);
            if (phase == SIDES) {
                for (Line l : open) l.requestSides();
            } else if (phase == STEPS) {
                for (Line l : open) l.request();
            } else {
                points.want(c, up);
                points.want(c, down);
            }
        }

        @Override
        public boolean advance() {
            final double[] f0 = points.known.get(c).get(Moves.NONE);
            if (phase == SIDES) {
                decide(open);
                if (!open.isEmpty()) return false;
                final int[][] on = new int[lines.size()][];
                for (int a = 0; a < on.length; a++) on[a] = points.diagonal ? new int[1] : all(f0.length);
                if (explore && f0.length > 1 && !points.ask.whole()) pack(f0, on);
                for (int a = 0; a < on.length; a++) lines.get(a).begin(on[a]);
                phase = STEPS;
                open = new ArrayList<>(lines);
            }
            if (phase == STEPS) {
                open.removeIf(Line::advance);
                if (!open.isEmpty()) return false;
                if (!packed) return true;
                // a small move of every input at once, and the opposite one
                phase = AUDIT;
                final double[] p = new double[lines.size()];
                final double[] m = new double[lines.size()];
                for (int a = 0; a < p.length; a++) {
                    final Line l = lines.get(a);
                    p[a] = l.x + l.h * opt.grid(l.seqs.length > 0 ? l.seqs[0].top : 0, false) / 1024;
                    m[a] = l.x - (p[a] - l.x);
                }
                up = new Moves(inputs, p);
                down = new Moves(inputs, m);
                return false;
            }
            if (agrees(f0)) return true;
            // the inputs are not as independent as their first steps said: again, each on its own
            points.together[c] = null;
            points.known.get(c).clear();
            points.known.get(c).put(Moves.NONE, f0);
            explore = false;
            begin();
            return false;
        }

        private static int[] all(int m) {
            final int[] out = new int[m];
            for (int i = 0; i < m; i++) out[i] = i;
            return out;
        }

        /** Inputs acting on no common output put in one group, the first that takes them; on: the outputs each gives. */
        private void pack(double[] f0, int[][] on) {
            final Map<Moves, double[]> known = points.known.get(c);
            final int[][] acts = new int[on.length][];
            final List<boolean[]> groups = new ArrayList<>();
            final int[] group = new int[n];
            for (int a = 0; a < on.length; a++) {
                final Line l = lines.get(a);
                final double[] yp = known.get(l.place(1, 0, false));
                final double[] ym = known.get(l.place(-1, 0, false));
                final int[] some = new int[f0.length];
                int count = 0;
                for (int i = 0; i < f0.length; i++) {
                    if (yp != null && yp[i] != f0[i] || ym != null && ym[i] != f0[i]) some[count++] = i;
                }
                acts[a] = Arrays.copyOf(some, count);
                int g = 0;
                while (g < groups.size() && shares(groups.get(g), acts[a])) g++;
                if (g == groups.size()) groups.add(new boolean[f0.length]);
                for (int i : acts[a]) groups.get(g)[i] = true;
                group[l.j] = g;
            }
            if (groups.size() == lines.size()) return;
            packed = true;
            points.together[c] = group;
            System.arraycopy(acts, 0, on, 0, on.length);
        }

        private static boolean shares(boolean[] taken, int[] some) {
            for (int i : some) if (taken[i]) return true;
            return false;
        }

        private boolean agrees(double[] f0) {
            final double[] yp = points.known.get(c).get(up);
            final double[] ym = points.known.get(c).get(down);
            final double[] seen = new double[f0.length];
            final double[] size = new double[f0.length];
            for (int a = 0; a < lines.size(); a++) {
                final Line l = lines.get(a);
                for (int s = 0; s < l.seqs.length; s++) {
                    final double move = l.seqs[s].value * 2 * (up.to[a] - l.x);
                    seen[l.outputs[s]] += move;
                    size[l.outputs[s]] += Math.abs(move);
                }
            }
            for (int i = 0; i < f0.length; i++) {
                if (Double.isFinite(yp[i]) && Double.isFinite(ym[i]) && Double.isFinite(seen[i])
                    && Math.abs(yp[i] - ym[i] - seen[i]) > 1e-4 * size[i] + 64 * EPS * (Math.abs(yp[i]) + Math.abs(ym[i]))) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public double[][][] result() {
            final double[] f0 = points.known.get(c).get(Moves.NONE);
            final int width = points.diagonal ? 1 : n;
            final double[][] value = new double[f0.length][width];
            final double[][] error = new double[f0.length][width];
            for (Line l : lines) {
                if (points.diagonal) {
                    value[l.j][0] = l.seqs[0].value;
                    error[l.j][0] = l.seqs[0].error;
                    continue;
                }
                // an output no step moved: zero, to its round-off
                if (packed) for (int i = 0; i < f0.length; i++) error[i][l.j] = 2 * EPS * Math.abs(f0[i]) / l.h;
                for (int s = 0; s < l.seqs.length; s++) {
                    value[l.outputs[s]][l.j] = l.seqs[s].value;
                    error[l.outputs[s]][l.j] = l.seqs[s].error;
                }
            }
            return new double[][][]{value, error};
        }
    }

    /* ------------------------------------------------------------------ */
    /* Second derivatives                                                  */
    /* ------------------------------------------------------------------ */

    /** A mixed second derivative, from the points where two inputs move together and those where each moves alone. */
    private static final class Pair implements Task {
        private final Points points;
        private final int c;
        private final Line one;
        private final Line two;
        private final Map<Moves, double[]> known;
        private final double f0;
        private final boolean central;
        final Seq seq;

        Pair(Points points, int c, Line one, Line two, Options opt) {
            this.points = points;
            this.c = c;
            this.one = one;
            this.two = two;
            this.known = points.known.get(c);
            this.f0 = known.get(Moves.NONE)[0];
            this.central = one.method == CENTRAL && two.method == CENTRAL;
            final double natural = Math.abs(f0) / (Math.max(Math.abs(one.x), 1.0) * Math.max(Math.abs(two.x), 1.0));
            this.seq = new Seq(central ? 2 : 1, 2, opt, natural, 0);
        }

        /** What is asked: both moved, the one alone, the other alone, on each side. */
        private Moves[][] needs() {
            final boolean witness = seq.ask == Seq.WITNESS;
            final int level = witness ? seq.a : seq.level;
            final Moves[][] out = new Moves[central ? 2 : 1][];
            for (int s = 0; s < out.length; s++) {
                final Moves mi = one.place(central ? 1 - 2 * s : one.way(), one.seqs[0].top + level, witness);
                final Moves mj = two.place(central ? 1 - 2 * s : two.way(), two.seqs[0].top + level, witness);
                out[s] = new Moves[]{mi.and(mj), mi, mj};
            }
            return out;
        }

        @Override
        public void request() {
            for (Moves[] triple : needs()) for (Moves m : triple) points.want(c, m);
        }

        @Override
        public boolean advance() {
            while (seq.ask != Seq.DONE) {
                final Moves[][] triples = needs();
                for (Moves[] triple : triples) for (Moves m : triple) if (!known.containsKey(m)) return false;
                double q = 0;
                double noise = 0;
                double grain = 0;
                double vary = 0;
                for (Moves[] t : triples) {
                    final double hh = (t[1].to[0] - one.x) * (t[2].to[0] - two.x);
                    final double fb = known.get(t[0])[0];
                    final double fi = known.get(t[1])[0];
                    final double fj = known.get(t[2])[0];
                    final double part = (fb - fi - fj + f0) / hh;
                    q += part;
                    vary += Math.abs(part);
                    noise += 2 * EPS * (Math.abs(fb) + Math.abs(fi) + Math.abs(fj) + Math.abs(f0)) / Math.abs(hh);
                    grain += 4 * EPS * (Math.abs(one.x) * one.steep[0] + Math.abs(two.x) * two.steep[0]) / Math.abs(hh);
                }
                final int m = triples.length;
                if (seq.ask == Seq.WITNESS) seq.tellWitness(q / m - seq.interpolate(false), noise / m);
                else seq.tellLevel(new Quotient(q / m, noise / m, grain / m, vary / m, 0));
            }
            return true;
        }
    }

    /**
     * The second derivatives of a function to one number at one point. Each input first, on its own, which gives its
     * scale; then which inputs interact at all: f(A and B moved) - f(A moved) - f(B moved) + f is zero when no input of A
     * interacts with one of B, so halves are tested against halves and only those that do interact are split further.
     * Pairs that interact get their own extrapolation; the others are zero, which one more point, all inputs moved,
     * confirms.
     */
    private static final class Curves implements Solved {
        private static final int SIDES = 0;
        private static final int STEPS = 1;
        private static final int TESTS = 2;
        private static final int AUDIT = 3;
        private static final int PAIRS = 4;
        private final Points points;
        private final int c;
        private final Options opt;
        private final Map<Moves, double[]> known;
        private final int n;
        private final List<Line> lines = new ArrayList<>();
        private List<Line> open;
        private int phase = SIDES;
        private List<int[][]> tests = new ArrayList<>();
        private final List<int[]> coupled = new ArrayList<>();
        private List<int[]> pairs = new ArrayList<>();
        private final List<Pair> found = new ArrayList<>();
        private List<Pair> left = new ArrayList<>();
        private final List<int[]> audit = new ArrayList<>();

        Curves(Points points, int c, Options opt) {
            this.points = points;
            this.c = c;
            this.opt = opt;
            this.known = points.known.get(c);
            this.n = points.points[c].length;
            for (int j : inputs(n, opt.mask)) lines.add(new Line(points, c, j, opt, 2));
            open = new ArrayList<>(lines);
        }

        /** Some of the inputs moved together, each by its own scale. */
        private Moves moved(int[] some, boolean witness) {
            final int[] j = new int[some.length];
            final double[] to = new double[some.length];
            final int[] sorted = some.clone();
            Arrays.sort(sorted);
            for (int i = 0; i < j.length; i++) {
                final Line l = lines.get(sorted[i]);
                j[i] = l.j;
                to[i] = l.place(l.way(), l.seqs[0].top, witness).to[0];
            }
            return new Moves(j, to);
        }

        private static int[] join(int[] one, int[] two) {
            final int[] out = Arrays.copyOf(one, one.length + two.length);
            System.arraycopy(two, 0, out, one.length, two.length);
            return out;
        }

        @Override
        public void request() {
            points.want(c, Moves.NONE);
            if (phase == SIDES) {
                for (Line l : open) l.requestSides();
            } else if (phase == STEPS) {
                for (Line l : open) l.request();
            } else if (phase == TESTS) {
                for (int[][] t : tests) {
                    points.want(c, moved(join(t[0], t[1]), false));
                    points.want(c, moved(t[0], false));
                    points.want(c, moved(t[1], false));
                }
            } else if (phase == AUDIT) {
                for (int[] some : audit) points.want(c, moved(some, true));
            } else {
                for (Pair p : left) p.request();
            }
        }

        /** True when f moved by all the parts at once is the sum of what each does, to round-off. */
        private boolean apart(double total, double[] parts) {
            final double f0 = known.get(Moves.NONE)[0];
            double rest = total - f0;
            double size = Math.abs(total) + Math.abs(f0);
            for (double p : parts) {
                rest -= p - f0;
                size += Math.abs(p) + Math.abs(f0);
            }
            return Math.abs(rest) <= 16 * EPS * size;
        }

        private void halves(int[] some) {
            if (some.length > 1) {
                final int h = some.length / 2;
                final int[] one = Arrays.copyOfRange(some, 0, h);
                final int[] two = Arrays.copyOfRange(some, h, some.length);
                tests.add(new int[][]{one, two});
                halves(one);
                halves(two);
            }
        }

        @Override
        public boolean advance() {
            if (phase == SIDES) {
                decide(open);
                if (!open.isEmpty()) return false;
                if (known.get(Moves.NONE).length != 1) throw new IllegalArgumentException("a Hessian needs a function to one number");
                for (Line l : lines) l.begin(new int[1]);
                phase = STEPS;
                open = new ArrayList<>(lines);
            }
            if (phase == STEPS) {
                open.removeIf(Line::advance);
                if (!open.isEmpty()) return false;
                if (opt.explore) {
                    halves(Slopes.all(lines.size()));
                    phase = TESTS;
                } else {
                    couple(every());
                }
            }
            if (phase == TESTS && !explored()) return false;
            if (phase == AUDIT) {
                final double[] parts = new double[audit.size() - 1];
                double total = 0;
                for (int i = 0; i < audit.size(); i++) {
                    final double[] y = known.get(moved(audit.get(i), true));
                    if (y == null) return false;
                    if (i == 0) total = y[0];
                    else parts[i - 1] = y[0];
                }
                couple(apart(total, parts) ? coupled : every());
            }
            left.removeIf(Pair::advance);
            return left.isEmpty();
        }

        private List<int[]> every() {
            final List<int[]> out = new ArrayList<>();
            for (int a = 0; a < lines.size(); a++) for (int b = a + 1; b < lines.size(); b++) out.add(new int[]{a, b});
            return out;
        }

        /** The tests whose points are known, the halves that interact split; true when none is left. */
        private boolean explored() {
            while (true) {
                final List<int[][]> later = new ArrayList<>();
                final List<int[][]> now = new ArrayList<>();
                for (int[][] t : tests) {
                    final double[] both = known.get(moved(join(t[0], t[1]), false));
                    final double[] f1 = known.get(moved(t[0], false));
                    final double[] f2 = known.get(moved(t[1], false));
                    if (both == null || f1 == null || f2 == null) {
                        later.add(t);
                    } else if (!apart(both[0], new double[]{f1[0], f2[0]})) {
                        if (t[0].length == 1 && t[1].length == 1) {
                            coupled.add(new int[]{t[0][0], t[1][0]});
                        } else if (t[0].length >= t[1].length) {
                            final int h = t[0].length / 2;
                            now.add(new int[][]{Arrays.copyOfRange(t[0], 0, h), t[1]});
                            now.add(new int[][]{Arrays.copyOfRange(t[0], h, t[0].length), t[1]});
                        } else {
                            final int h = t[1].length / 2;
                            now.add(new int[][]{t[0], Arrays.copyOfRange(t[1], 0, h)});
                            now.add(new int[][]{t[0], Arrays.copyOfRange(t[1], h, t[1].length)});
                        }
                    }
                }
                tests = later;
                tests.addAll(now);
                if (now.isEmpty()) break;
            }
            if (!tests.isEmpty()) return false;
            // inputs that interact, directly or through others, go together
            coupled.sort((p, q) -> p[0] != q[0] ? Integer.compare(p[0], q[0]) : Integer.compare(p[1], q[1]));
            final int[] family = Slopes.all(lines.size());
            for (int[] p : coupled) {
                final int low = Math.min(family[p[0]], family[p[1]]);
                final int high = Math.max(family[p[0]], family[p[1]]);
                for (int a = 0; a < family.length; a++) if (family[a] == high) family[a] = low;
            }
            final List<int[]> families = new ArrayList<>();
            for (int f = 0; f < family.length; f++) {
                final int[] some = new int[family.length];
                int count = 0;
                for (int a = 0; a < family.length; a++) if (family[a] == f) some[count++] = a;
                if (count > 0) families.add(Arrays.copyOf(some, count));
            }
            if (families.size() > 1) {
                audit.add(Slopes.all(family.length));
                audit.addAll(families);
                phase = AUDIT;
            } else {
                couple(coupled);
            }
            return true;
        }

        private void couple(List<int[]> some) {
            pairs = some;
            for (int[] p : some) found.add(new Pair(points, c, lines.get(p[0]), lines.get(p[1]), opt));
            left = new ArrayList<>(found);
            phase = PAIRS;
        }

        @Override
        public double[][][] result() {
            final double[][] value = new double[n][n];
            final double[][] error = new double[n][n];
            final double f0 = Math.abs(known.get(Moves.NONE)[0]);
            for (int a = 0; a < lines.size(); a++) {
                final Line one = lines.get(a);
                final Seq s = one.seqs[0];
                value[one.j][one.j] = s.value;
                error[one.j][one.j] = s.error;
                for (int b = a + 1; b < lines.size(); b++) {
                    final Line two = lines.get(b);
                    final double hh = one.h * opt.grid(s.top, false) * two.h * opt.grid(two.seqs[0].top, false);
                    final double e = 64 * EPS * f0 / hh;
                    error[one.j][two.j] = e;
                    error[two.j][one.j] = e;
                }
            }
            for (int p = 0; p < found.size(); p++) {
                final int i = lines.get(pairs.get(p)[0]).j;
                final int j = lines.get(pairs.get(p)[1]).j;
                final Seq s = found.get(p).seq;
                value[i][j] = s.value;
                value[j][i] = s.value;
                error[i][j] = s.error;
                error[j][i] = s.error;
            }
            return new double[][][]{value, error};
        }
    }

    /* ------------------------------------------------------------------ */
    /* Every point of a table                                              */
    /* ------------------------------------------------------------------ */

    /** What was found at a point: the derivatives, and the function there. */
    private record At(Result found, double[] y) {
    }

    private static List<At> solve(Asker ask, double[][] points, Options o, int order) {
        final Options opt = o == null ? new Options() : o;
        opt.check();
        for (double[] p : points) {
            if (opt.mask != null && opt.mask.length != p.length) throw new IllegalArgumentException("the mask must have one entry per input");
        }
        final List<At> out = new ArrayList<>();
        for (int first = 0; first < points.length; first += CHUNK) {
            final Points pool = new Points(ask, Arrays.copyOfRange(points, first, Math.min(points.length, first + CHUNK)), opt.diagonal);
            final List<Solved> tasks = new ArrayList<>();
            for (int c = 0; c < pool.points.length; c++) {
                tasks.add(order == 2 && !opt.diagonal ? new Curves(pool, c, opt) : new Slopes(pool, c, opt, order));
            }
            List<Solved> active = new ArrayList<>(tasks);
            while (!active.isEmpty()) {
                for (Solved t : active) t.request();
                pool.run();
                if (opt.diagonal) {
                    for (int c = 0; c < pool.points.length; c++) {
                        if (pool.known.get(c).get(Moves.NONE).length != pool.points[c].length) {
                            throw new IllegalArgumentException("a diagonal derivative needs as many outputs as inputs");
                        }
                    }
                }
                active.removeIf(Task::advance);
            }
            for (int c = 0; c < tasks.size(); c++) {
                final double[][][] r = tasks.get(c).result();
                out.add(new At(new Result(r[0], r[1], pool.spent[c]), pool.known.get(c).get(Moves.NONE)));
            }
        }
        return out;
    }

    /** The K points of an N x K table, each a vector of N numbers. */
    static double[][] columns(double[][] xs) {
        final int n = xs.length;
        final int k = n == 0 ? 0 : xs[0].length;
        for (double[] row : xs) {
            if (row.length != k) throw new IllegalArgumentException("the rows of a table must have the same length: N rows of K numbers");
        }
        final double[][] out = new double[k][n];
        for (int c = 0; c < k; c++) for (int r = 0; r < n; r++) out[c][r] = xs[r][c];
        return out;
    }

    private static List<Result> results(List<At> found) {
        final List<Result> out = new ArrayList<>(found.size());
        for (At a : found) out.add(a.found);
        return out;
    }

    private static Asker scalar(ToDoubleFunction<double[]> f) {
        return new OneByOne(v -> new double[]{f.applyAsDouble(v)});
    }

    private static Asker scalarTable(Function<double[][], double[]> f) {
        return new Whole(t -> new double[][]{f.apply(t)});
    }

    /** ∂f_i/∂x_j of a mapping R^n → R^m, with errors. */
    public static Result derivative(Function<double[], double[]> f, double[] x, Options o) {
        return solve(new OneByOne(f), new double[][]{x.clone()}, o, 1).get(0).found;
    }

    /** The derivative matrix at each of the K points of xs, an N x K table. */
    public static List<Result> derivative(Function<double[], double[]> f, double[][] xs, Options o) {
        return results(solve(new OneByOne(f), columns(xs), o, 1));
    }

    /**
     * The derivative matrix at each of the K points of xs, an N x K table, of a function that takes tables: f receives N x
     * P numbers, P points at once, and returns M x P. It is called a few times, whatever K.
     */
    public static List<Result> derivativeTable(Function<double[][], double[][]> f, double[][] xs, Options o) {
        return results(solve(new Whole(f), columns(xs), o, 1));
    }

    /** The derivative of a function of one number: {f'(x), its error}. */
    public static double[] derivative(DoubleUnaryOperator f, double x, Options o) {
        final Result r = derivative(v -> new double[]{f.applyAsDouble(v[0])}, new double[]{x}, o);
        return new double[]{r.value[0][0], r.error[0][0]};
    }

    /** The gradient of a function to one number: value[0][j] = ∂f/∂x_j. */
    public static Result gradient(ToDoubleFunction<double[]> f, double[] x, Options o) {
        return solve(scalar(f), new double[][]{x.clone()}, o, 1).get(0).found;
    }

    /** The gradient at each of the K points of xs, an N x K table. */
    public static List<Result> gradient(ToDoubleFunction<double[]> f, double[][] xs, Options o) {
        return results(solve(scalar(f), columns(xs), o, 1));
    }

    /** The gradient at each point of a table, of a function that takes tables: N x P numbers to P numbers. */
    public static List<Result> gradientTable(Function<double[][], double[]> f, double[][] xs, Options o) {
        return results(solve(scalarTable(f), columns(xs), o, 1));
    }

    /** The derivative matrices at each column of xs, an N x K array: the K points of N numbers. */
    public static List<Result> derivativeEach(Function<double[], double[]> f, double[][] xs, Options o) {
        return derivative(f, xs, o);
    }

    /**
     * The Hessian matrix H[i][j] = ∂²f/∂x_i∂x_j of a function to one number, with errors. It is found as first derivatives
     * are: at the function's own scale, checked, central or one-sided. Which inputs interact is found first, with few
     * evaluations: only those get a mixed derivative.
     */
    public static Result hessian(ToDoubleFunction<double[]> f, double[] x, Options o) {
        return solve(scalar(f), new double[][]{x.clone()}, whole(o), 2).get(0).found;
    }

    /** The Hessian at each of the K points of xs, an N x K table. */
    public static List<Result> hessian(ToDoubleFunction<double[]> f, double[][] xs, Options o) {
        return results(solve(scalar(f), columns(xs), whole(o), 2));
    }

    /** The Hessian at each point of a table, of a function that takes tables: N x P numbers to P numbers. */
    public static List<Result> hessianTable(Function<double[][], double[]> f, double[][] xs, Options o) {
        return results(solve(scalarTable(f), columns(xs), whole(o), 2));
    }

    /** The second derivative of a function of one number: {f''(x), its error}. */
    public static double[] secondDerivative(DoubleUnaryOperator f, double x, Options o) {
        final Result r = hessian(v -> f.applyAsDouble(v[0]), new double[]{x}, o);
        return new double[]{r.value[0][0], r.error[0][0]};
    }

    /** The second derivative of every f_i along its own x_i, f working element by element: value[i][0], in one sweep. */
    public static Result secondDerivatives(Function<double[], double[]> f, double[] x, Options o) {
        return solve(new OneByOne(f), new double[][]{x.clone()}, copy(o).diagonal(true), 2).get(0).found;
    }

    private static Options copy(Options o) {
        final Options c = new Options();
        if (o != null) {
            c.method(o.method).rtol(o.rtol).maxiter(o.maxiter).maxorder(o.maxorder).step(o.step, o.factor).diagonal(o.diagonal)
                .mask(o.mask).explore(o.explore);
        }
        return c;
    }

    /** The options of a Hessian, whose function gives one number: never a diagonal. */
    private static Options whole(Options o) {
        return o == null || !o.diagonal ? o : copy(o).diagonal(false);
    }

    /* ------------------------------------------------------------------ */
    /* The propagation of uncertainties                                    */
    /* ------------------------------------------------------------------ */

    /** J C J^T where a zero of C keeps a NaN of J out (an input without uncertainty may have no derivative). */
    static double[][] carry(double[][] j, double[][] c) {
        final int m = j.length;
        final int n = c.length;
        final double[][] out = new double[m][m];
        for (int a = 0; a < m; a++) {
            for (int b = a; b < m; b++) {
                double s = 0;
                for (int p = 0; p < n; p++) {
                    for (int q = 0; q < n; q++) {
                        if (c[p][q] == 0) continue;
                        s += j[a][p] * c[p][q] * j[b][q];
                    }
                }
                out[a][b] = s;
                out[b][a] = s;
            }
        }
        return out;
    }

    /** The derivative matrix as a full m x n matrix (a diagonal result spread on the diagonal). */
    static double[][] full(Result r, int n, boolean diagonal) {
        if (!diagonal) return r.value;
        final double[][] j = new double[r.value.length][n];
        for (int i = 0; i < r.value.length; i++) j[i][i] = r.value[i][0];
        return j;
    }

    /** First order: y = f(x), cov(y) = J cov(x) J^T with J computed numerically. */
    public static Propagated propagate(Function<double[], double[]> f, double[] x, double[][] cov, Options o) {
        final Options opt = o == null ? new Options() : o;
        if (cov.length != x.length) throw new IllegalArgumentException("the covariance must be " + x.length + " x " + x.length);
        final At a = solve(new OneByOne(f), new double[][]{x.clone()}, opt, 1).get(0);
        return new Propagated(a.y, carry(full(a.found, x.length, opt.diagonal), cov));
    }

    /** First order at each of the K points of xs, an N x K table, with one covariance for all or one for each. */
    public static List<Propagated> propagateEach(Function<double[], double[]> f, double[][] xs, List<double[][]> covs, Options o) {
        final Options opt = o == null ? new Options() : o;
        final double[][] points = columns(xs);
        if (covs.size() != 1 && covs.size() != points.length) {
            throw new IllegalArgumentException(covs.size() + " covariances for " + points.length + " points");
        }
        for (double[][] c : covs) {
            if (c.length != xs.length) throw new IllegalArgumentException("the covariance must be " + xs.length + " x " + xs.length);
        }
        final List<Propagated> out = new ArrayList<>();
        final List<At> found = solve(new OneByOne(f), points, opt, 1);
        for (int k = 0; k < found.size(); k++) {
            final At a = found.get(k);
            out.add(new Propagated(a.y, carry(full(a.found, xs.length, opt.diagonal), covs.get(covs.size() == 1 ? 0 : k))));
        }
        return out;
    }

    /** First order with uncorrelated inputs: their variances. */
    public static Propagated propagate(Function<double[], double[]> f, double[] x, double[] variances, Options o) {
        return propagate(f, x, Linalg.diagonal(variances), o);
    }

    /** Several independent inputs, each with its covariance: f takes them one after the other, concatenated. */
    public static Propagated propagate(Function<double[], double[]> f, List<double[]> xs, List<double[][]> covs, Options o) {
        int n = 0;
        for (double[] x : xs) n += x.length;
        final double[] all = new double[n];
        final double[][] cov = new double[n][n];
        int at = 0;
        for (int k = 0; k < xs.size(); k++) {
            final double[] x = xs.get(k);
            final double[][] c = covs.get(k);
            System.arraycopy(x, 0, all, at, x.length);
            for (int i = 0; i < x.length; i++) for (int j = 0; j < x.length; j++) cov[at + i][at + j] = c[i][j];
            at += x.length;
        }
        return propagate(f, all, cov, o);
    }

    /**
     * Second order, for Gaussian inputs: the mean of f moves by tr(H_a C)/2, and the covariance gains
     * tr(H_a C H_b C)/2, with H_a the Hessian of output a.
     */
    public static Propagated propagateSecondOrder(Function<double[], double[]> f, double[] x, double[][] cov, Options o) {
        final Options opt = o == null ? new Options() : o;
        final Propagated first = propagate(f, x, cov, opt);
        final int m = first.y.length;
        final int n = x.length;
        final double[][][] hc = new double[m][][];
        final double[] y = first.y.clone();
        for (int a = 0; a < m; a++) {
            final int out = a;
            final double[][] h = hessian(v -> f.apply(v)[out], x, opt).value;
            hc[a] = Linalg.multiply(h, cov);
            double tr = 0;
            for (int i = 0; i < n; i++) tr += hc[a][i][i];
            y[a] += 0.5 * tr;
        }
        final double[][] c = Linalg.copy(first.cov);
        for (int a = 0; a < m; a++) {
            for (int b = a; b < m; b++) {
                double tr = 0;
                for (int i = 0; i < n; i++) for (int k = 0; k < n; k++) tr += hc[a][i][k] * hc[b][k][i];
                c[a][b] += 0.5 * tr;
                c[b][a] = c[a][b];
            }
        }
        return new Propagated(y, c);
    }

    /** The lower triangle of C = L L^T, C nudged on its diagonal until it is positive definite. */
    static double[][] factor(double[][] cov) {
        double[][] l = Linalg.cholesky(cov);
        if (l != null) return l;
        double top = 0;
        for (int i = 0; i < cov.length; i++) top = Math.max(top, Math.abs(cov[i][i]));
        double jitter = top > 0 ? top * 1e-14 : 1e-300;
        for (int t = 0; t < 20 && l == null; t++, jitter *= 10) {
            final double[][] c = Linalg.copy(cov);
            for (int i = 0; i < c.length; i++) c[i][i] += jitter;
            l = Linalg.cholesky(c);
        }
        if (l == null) throw new IllegalArgumentException("the covariance is not positive semi-definite");
        return l;
    }

    /** By sampling: x drawn from the normal distribution of mean x and covariance cov, n times, seeded. */
    public static MonteCarlo propagateMonteCarlo(Function<double[], double[]> f, double[] x, double[][] cov, int n, long seed) {
        if (n < 2) throw new IllegalArgumentException("at least 2 samples");
        final double[][] l = factor(cov);
        final Rng rng = new Rng(seed);
        final int d = x.length;
        double[][] ys = null;
        for (int s = 0; s < n; s++) {
            final double[] z = new double[d];
            for (int i = 0; i < d; i++) z[i] = rng.normal();
            final double[] xs = x.clone();
            for (int i = 0; i < d; i++) {
                double v = 0;
                for (int k = 0; k <= i; k++) v += l[i][k] * z[k];
                xs[i] += v;
            }
            final double[] y = f.apply(xs);
            if (ys == null) ys = new double[y.length][n];
            for (int a = 0; a < y.length; a++) ys[a][s] = y[a];
        }
        final int m = ys.length;
        final double[] mean = new double[m];
        for (int a = 0; a < m; a++) {
            double s = 0;
            for (int k = 0; k < n; k++) s += ys[a][k];
            mean[a] = s / n;
        }
        final double[][] c = new double[m][m];
        for (int a = 0; a < m; a++) {
            for (int b = a; b < m; b++) {
                double s = 0;
                for (int k = 0; k < n; k++) s += (ys[a][k] - mean[a]) * (ys[b][k] - mean[b]);
                c[a][b] = s / (n - 1);
                c[b][a] = c[a][b];
            }
        }
        final double[][] q = new double[m][3];
        for (int a = 0; a < m; a++) {
            final double[] sorted = ys[a].clone();
            Arrays.sort(sorted);
            q[a][0] = Hepstats.quantileSorted(sorted, 0.15865525393145707);
            q[a][1] = Hepstats.quantileSorted(sorted, 0.5);
            q[a][2] = Hepstats.quantileSorted(sorted, 0.8413447460685429);
        }
        return new MonteCarlo(mean, c, q, n);
    }
}
