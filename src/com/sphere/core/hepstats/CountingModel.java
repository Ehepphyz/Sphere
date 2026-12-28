package com.sphere.core.hepstats;

import java.util.Arrays;
import java.util.function.DoubleUnaryOperator;

/**
 * Hypothesis tests of a counting experiment in bins, by the profile likelihood ratio.
 *
 * <p>Bin i counts n_i ~ Poisson(μ s_i + β_i): s_i the signal expected at strength μ = 1, β_i the background. A
 * background known to ± σ_i is constrained by an auxiliary measurement m_i = τ_i b_i ~ Poisson(τ_i β_i), with
 * τ_i = b_i / σ_i²; with σ_i = 0 the background is exactly b_i. The backgrounds are profiled in closed form (the
 * positive root of a quadratic), so that a test statistic costs a one-dimensional minimization in μ.
 *
 * <p>Statistics: q0 (discovery), q_μ and q̃_μ (upper limits; q̃_μ compares to μ = 0 when μ̂ < 0). Their asymptotic
 * distributions give p-values, CLs, upper limits and their expected bands from the Asimov data set of the background
 * alone (the nominal backgrounds); the toys give the same from pseudo-experiments drawn with the backgrounds profiled
 * on the data, the auxiliary measurements drawn with them.
 */
public final class CountingModel {

    private final double[] n;
    private final double[] s;
    private final double[] b;
    private final double[] tau;
    private final double[] m;
    private final boolean[] aux;
    private final double muMin;
    private final double scale;
    private double muHatObs = Double.NaN;
    private double nllHatObs = Double.NaN;

    /** n the counts, s the signal, b the background and sigmaB its uncertainty (null: exact backgrounds). */
    public CountingModel(double[] n, double[] s, double[] b, double[] sigmaB) {
        final int k = s.length;
        if (n.length != k || b.length != k || (sigmaB != null && sigmaB.length != k)) {
            throw new IllegalArgumentException("n, s, b and sigma_b need one entry per bin");
        }
        this.n = n.clone();
        this.s = s.clone();
        this.b = b.clone();
        tau = new double[k];
        m = new double[k];
        aux = new boolean[k];
        double lo = Double.NEGATIVE_INFINITY;
        double sumS = 0;
        double sumN = 0;
        for (int i = 0; i < k; i++) {
            if (n[i] < 0 || s[i] < 0 || b[i] < 0) throw new IllegalArgumentException("counts, signals and backgrounds are >= 0");
            final double sig = sigmaB == null ? 0 : sigmaB[i];
            if (sig > 0 && b[i] > 0) {
                aux[i] = true;
                tau[i] = b[i] / (sig * sig);
                m[i] = tau[i] * b[i];
            } else if (s[i] > 0) {
                lo = Math.max(lo, -b[i] / s[i]);
            }
            sumS += s[i];
            sumN += n[i];
        }
        if (!(sumS > 0)) throw new IllegalArgumentException("the signal is zero in every bin");
        muMin = lo;
        scale = Math.sqrt(sumN + 1) / sumS;
    }

    /** The background of bin i that maximizes the likelihood at μ, for counts nn and auxiliary counts mm. */
    private double betaHat(int i, double mu, double[] nn, double[] mm) {
        if (!aux[i]) return b[i];
        final double t = tau[i];
        final double ms = mu * s[i];
        final double a = nn[i] + mm[i] - (1 + t) * ms;
        final double d = Math.sqrt(Math.max(0, a * a + 4 * (1 + t) * mm[i] * ms));
        // the positive root, without the cancellation of a + d when a < 0
        return a >= 0 ? (a + d) / (2 * (1 + t)) : 2 * mm[i] * ms / (d - a);
    }

    /** λ - k + k ln(k / λ): a Poisson term of -ln L, zero when λ = k. */
    private static double term(double k, double lambda) {
        if (k > 0) return lambda > 0 ? lambda - k + k * Math.log(k / lambda) : Double.POSITIVE_INFINITY;
        return lambda;
    }

    /** -ln L at μ, the backgrounds profiled, up to a constant (zero for a perfect fit). */
    double nll(double mu, double[] nn, double[] mm) {
        double total = 0;
        for (int i = 0; i < s.length; i++) {
            final double beta = betaHat(i, mu, nn, mm);
            total += term(nn[i], mu * s[i] + beta);
            if (aux[i]) total += term(mm[i], tau[i] * beta);
        }
        return total;
    }

    /** The profile negative log-likelihood of the data at μ. */
    public double nll(double mu) {
        return nll(mu, n, m);
    }

    /** μ̂ of counts nn and auxiliary counts mm. */
    double muHat(double[] nn, double[] mm) {
        final DoubleUnaryOperator f = mu -> nll(mu, nn, mm);
        double sumN = 0;
        double sumB = 0;
        double sumS = 0;
        for (int i = 0; i < s.length; i++) {
            sumN += nn[i];
            sumB += b[i];
            sumS += s[i];
        }
        double w = scale;
        double x = (sumN - sumB) / sumS;
        if (x <= muMin) x = muMin + 0.5 * w;
        double fx = f.applyAsDouble(x);
        double left = Math.max(muMin, x - w);
        double right = x + w;
        double fl = f.applyAsDouble(left);
        double fr = f.applyAsDouble(right);
        for (int guard = 0; fl < fx && left > muMin && guard < 200; guard++) {
            right = x;
            x = left;
            fx = fl;
            w *= 2;
            left = Math.max(muMin, x - w);
            fl = f.applyAsDouble(left);
        }
        for (int guard = 0; fr < fx && guard < 200; guard++) {
            left = x;
            x = right;
            fx = fr;
            w *= 2;
            right = x + w;
            fr = f.applyAsDouble(right);
        }
        return Roots.minimum(f, left, right, 1e-10 * scale);
    }

    /** μ̂ of the data. */
    public double muHat() {
        if (Double.isNaN(muHatObs)) {
            muHatObs = muHat(n, m);
            nllHatObs = nll(muHatObs);
        }
        return muHatObs;
    }

    private double q0(double[] nn, double[] mm) {
        final double mh = muHat(nn, mm);
        if (mh <= 0) return 0;
        return Math.max(0, 2 * (nll(0, nn, mm) - nll(mh, nn, mm)));
    }

    private double qmuTilde(double mu, double[] nn, double[] mm) {
        final double mh = muHat(nn, mm);
        if (mh > mu) return 0;
        if (mh < 0) return Math.max(0, 2 * (nll(mu, nn, mm) - nll(0, nn, mm)));
        return Math.max(0, 2 * (nll(mu, nn, mm) - nll(mh, nn, mm)));
    }

    /** The discovery statistic q0 of the data: 2 (-ln L(0) + ln L(μ̂)) when μ̂ > 0, else 0. */
    public double q0() {
        final double mh = muHat();
        if (mh <= 0) return 0;
        return Math.max(0, 2 * (nll(0) - nllHatObs));
    }

    /** The upper-limit statistic q_μ of the data (zero when μ̂ > μ). */
    public double qmu(double mu) {
        final double mh = muHat();
        if (mh > mu) return 0;
        return Math.max(0, 2 * (nll(mu) - nllHatObs));
    }

    /** q̃_μ of the data: q_μ with μ̂ held at zero or above. */
    public double qmuTilde(double mu) {
        final double mh = muHat();
        if (mh > mu) return 0;
        if (mh < 0) return Math.max(0, 2 * (nll(mu) - nll(0)));
        return Math.max(0, 2 * (nll(mu) - nllHatObs));
    }

    /** The counts of the Asimov data set at strength mu with the nominal backgrounds: mu s + b. */
    public double[] asimov(double mu) {
        final double[] a = new double[s.length];
        for (int i = 0; i < a.length; i++) a[i] = mu * s[i] + b[i];
        return a;
    }

    /** q_μ of the Asimov data set of the background alone, whose μ̂ is zero. */
    private double qmuAsimov(double mu) {
        final double[] na = asimov(0);
        return Math.max(0, 2 * (nll(mu, na, m) - nll(0, na, m)));
    }

    /** The observed discovery significance, asymptotic: Z = sqrt(q0). */
    public Hepstats.Significance discovery() {
        return Hepstats.discoveryFromQ0(q0());
    }

    /** The median discovery significance expected for μ = 1: q0 of the Asimov data set s + b. */
    public Hepstats.Significance discoveryExpected() {
        return Hepstats.discoveryFromQ0(q0(asimov(1), m));
    }

    /** CLs at strength μ, asymptotic, with its expected values at -2 .. +2 standard deviations. */
    public Hepstats.Cls cls(double mu) {
        return Hepstats.clsAsymptotic(qmuTilde(mu), qmuAsimov(mu));
    }

    /** The interval of μ where the profile likelihood ratio stays below its quantile cl: {μ̂, lo, hi}. */
    public Hepstats.Estimate muInterval(double cl) {
        final double mh = muHat();
        final double cut = Special.chi2Ppf(cl, 1);
        final DoubleUnaryOperator t = mu -> 2 * (nll(mu) - nllHatObs) - cut;
        double w = scale;
        double hi = mh + w;
        for (int guard = 0; t.applyAsDouble(hi) < 0 && guard < 200; guard++) {
            w *= 2;
            hi = mh + w;
        }
        final double upper = Roots.zero(t, mh, hi, 1e-12 * scale);
        double lower;
        w = scale;
        double lo = Math.max(muMin, mh - w);
        for (int guard = 0; t.applyAsDouble(lo) < 0 && lo > muMin && guard < 200; guard++) {
            w *= 2;
            lo = Math.max(muMin, mh - w);
        }
        lower = t.applyAsDouble(lo) < 0 ? lo : Roots.zero(t, lo, mh, 1e-12 * scale);
        return new Hepstats.Estimate(mh, lower, upper);
    }

    /** The upper limit on μ at cl from asymptotic CLs: observed, and expected at -2 .. +2 standard deviations. */
    public Hepstats.Limit upperLimit(double cl) {
        final double alpha = 1 - cl;
        final double obs = limitOf(mu -> cls(mu).cls() - alpha);
        final double[] exp = new double[5];
        for (int k = -2; k <= 2; k++) {
            final int band = k;
            exp[k + 2] = limitOf(mu -> Special.normSf(Math.sqrt(qmuAsimov(mu)) - band) / Special.normCdf(band) - alpha);
        }
        return new Hepstats.Limit(obs, exp);
    }

    /** The μ > 0 where a decreasing g (positive at zero) crosses zero. */
    private double limitOf(DoubleUnaryOperator g) {
        double lo = 0;
        double hi = Math.max(muHat(), 0) + 2 * scale;
        for (int guard = 0; g.applyAsDouble(hi) > 0 && guard < 300; guard++) {
            lo = hi;
            hi *= 2;
        }
        return Roots.zero(g, lo, hi, 1e-10 * scale);
    }

    /* ------------------------------------------------------------------ */
    /* Toys                                                                */
    /* ------------------------------------------------------------------ */

    /** Pseudo-experiments at strength mu, the backgrounds profiled on the data: {counts, auxiliary counts} each. */
    private double[][][] toys(double mu, int ntoys, Rng rng) {
        final int k = s.length;
        final double[] beta = new double[k];
        for (int i = 0; i < k; i++) beta[i] = betaHat(i, mu, n, m);
        final double[][][] out = new double[ntoys][2][k];
        for (int t = 0; t < ntoys; t++) {
            for (int i = 0; i < k; i++) {
                out[t][0][i] = rng.poisson(mu * s[i] + beta[i]);
                out[t][1][i] = aux[i] ? rng.poisson(tau[i] * beta[i]) : m[i];
            }
        }
        return out;
    }

    private static double fractionAbove(double[] sorted, double q) {
        // the fraction of values >= q (sorted ascending)
        int lo = 0;
        int hi = sorted.length;
        while (lo < hi) {
            final int mid = (lo + hi) >>> 1;
            if (sorted[mid] < q) lo = mid + 1;
            else hi = mid;
        }
        return (double) (sorted.length - lo) / sorted.length;
    }

    /** CLs at strength μ from ntoys pseudo-experiments under μ and as many under the background alone. */
    public Hepstats.Cls clsToys(double mu, int ntoys, long seed) {
        if (ntoys < 1) throw new IllegalArgumentException("at least one toy");
        final Rng rng = new Rng(seed);
        final double[][][] sb = toys(mu, ntoys, rng);
        final double[][][] bo = toys(0, ntoys, rng);
        final double[] qsb = new double[ntoys];
        final double[] qb = new double[ntoys];
        for (int t = 0; t < ntoys; t++) {
            qsb[t] = qmuTilde(mu, sb[t][0], sb[t][1]);
            qb[t] = qmuTilde(mu, bo[t][0], bo[t][1]);
        }
        Arrays.sort(qsb);
        Arrays.sort(qb);
        final double qobs = qmuTilde(mu);
        final double clsb = fractionAbove(qsb, qobs);
        final double clb = fractionAbove(qb, qobs);
        final double[] e = new double[5];
        for (int k = -2; k <= 2; k++) {
            final double q = Hepstats.quantileSorted(qb, Special.normCdf(-k));
            final double pb = fractionAbove(qb, q);
            e[k + 2] = pb > 0 ? fractionAbove(qsb, q) / pb : Double.NaN;
        }
        return new Hepstats.Cls(clb > 0 ? clsb / clb : Double.NaN, clsb, clb, e);
    }

    /** The observed discovery p-value and significance from ntoys pseudo-experiments of the background alone. */
    public Hepstats.Significance discoveryToys(int ntoys, long seed) {
        if (ntoys < 1) throw new IllegalArgumentException("at least one toy");
        final Rng rng = new Rng(seed);
        final double[][][] bo = toys(0, ntoys, rng);
        final double[] q = new double[ntoys];
        for (int t = 0; t < ntoys; t++) q[t] = q0(bo[t][0], bo[t][1]);
        Arrays.sort(q);
        final double p = fractionAbove(q, q0());
        return new Hepstats.Significance(Special.normIsf(p), p);
    }

    /**
     * The upper limit at cl from CLs by toys: CLs computed on 12 strengths from 0.2 to 3 times the asymptotic
     * limit (the same seed at each), the crossing of 1 - cl interpolated in ln CLs; the expected limits likewise.
     */
    public Hepstats.Limit upperLimitToys(double cl, int ntoys, long seed) {
        final double alpha = 1 - cl;
        final Hepstats.Limit asym = upperLimit(cl);
        final double centre = asym.observed() > 0 ? asym.observed() : asym.expected()[2];
        final int points = 12;
        final double[] mus = new double[points];
        final double[][] curves = new double[6][points];
        for (int k = 0; k < points; k++) {
            mus[k] = centre * (0.2 + 2.8 * k / (points - 1.0));
            final Hepstats.Cls c = clsToys(mus[k], ntoys, seed);
            curves[0][k] = c.cls();
            for (int e = 0; e < 5; e++) curves[e + 1][k] = c.expected()[e];
        }
        final double obs = crossing(mus, curves[0], alpha);
        final double[] exp = new double[5];
        for (int e = 0; e < 5; e++) exp[e] = crossing(mus, curves[e + 1], alpha);
        return new Hepstats.Limit(obs, exp);
    }

    /** Where a falling curve crosses alpha, interpolated linearly in its logarithm. */
    private static double crossing(double[] x, double[] y, double alpha) {
        for (int k = 0; k + 1 < x.length; k++) {
            if (y[k] >= alpha && y[k + 1] < alpha) {
                if (!(y[k + 1] > 0)) return x[k] + (x[k + 1] - x[k]) * (y[k] - alpha) / (y[k] - y[k + 1]);
                final double a = Math.log(y[k]);
                final double c = Math.log(y[k + 1]);
                return x[k] + (x[k + 1] - x[k]) * (a - Math.log(alpha)) / (a - c);
            }
        }
        return Double.NaN;
    }
}
