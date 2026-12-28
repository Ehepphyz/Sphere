package com.sphere.core.hepstats;

/**
 * Hepstats' special functions and distributions: the log-gamma function, the regularized incomplete gamma and beta
 * functions and their inverses, the error function, and from them the normal, chi-square, Student, Poisson, binomial
 * and Kolmogorov distributions, and the line shapes of particle physics.
 *
 * <p>The same algorithms, in the same order of operations, are written in sphere_hepstats.hpp, sphere_hepstats.py and
 * SphereHepstats.jl, so that a program gives the same numbers in Java, C++, Python and Julia: ':hepstats check' holds
 * them to one another. Nothing here calls a library function beyond exp, log, log1p, sqrt, sin, cos, atan and pow.
 */
public final class Special {

    private Special() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /** The distance from 1.0 to the next double. */
    public static final double EPS = 2.220446049250313e-16;
    static final double TINY = 1e-300;
    static final double SQRT2 = 1.4142135623730951;
    static final double SQRT2PI = 2.5066282746310002;
    static final double LN_SQRT2PI = 0.9189385332046728;

    private static final double[] LANCZOS = {
        0.99999999999980993, 676.5203681218851, -1259.1392167224028, 771.32342877765313, -176.61502916214059,
        12.507343278686905, -0.13857109526572012, 9.9843695780195716e-6, 1.5056327351493116e-7};

    /** ln|Γ(x)|. */
    public static double lgamma(double x) {
        if (Double.isNaN(x)) return Double.NaN;
        if (Double.isInfinite(x)) return Double.POSITIVE_INFINITY;
        if (x <= 0 && x == Math.rint(x)) return Double.POSITIVE_INFINITY;
        if (x < 0.5) {
            return Math.log(Math.PI / Math.abs(Math.sin(Math.PI * x))) - lgamma(1 - x);
        }
        if (x == 1 || x == 2) return 0;
        final double z = x - 1;
        double a = LANCZOS[0];
        final double t = z + 7.5;
        for (int i = 1; i < 9; i++) {
            a += LANCZOS[i] / (z + i);
        }
        return LN_SQRT2PI + (z + 0.5) * Math.log(t) - t + Math.log(a);
    }

    /** Γ(x). */
    public static double gamma(double x) {
        if (x <= 0 && x == Math.rint(x)) return Double.NaN;
        final double v = Math.exp(lgamma(x));
        if (x > 0) return v;
        // the sign of Γ for negative x alternates between the poles
        final double k = Math.floor(x);
        return ((long) k) % 2 == 0 ? v : -v;
    }

    /** ln B(a, b). */
    public static double lbeta(double a, double b) {
        return lgamma(a) + lgamma(b) - lgamma(a + b);
    }

    private static int maxIterations(double a) {
        return (int) Math.min(10_000_000, 1000 + 50 * Math.sqrt(Math.abs(a)));
    }

    /** The regularized lower incomplete gamma function P(a, x). */
    public static double gammaP(double a, double x) {
        if (Double.isNaN(a) || Double.isNaN(x) || a <= 0 || x < 0) return Double.NaN;
        if (x == 0) return 0;
        if (Double.isInfinite(x)) return 1;
        if (x < a + 1) return gammaSeries(a, x);
        return 1 - gammaFraction(a, x);
    }

    /** The regularized upper incomplete gamma function Q(a, x) = 1 - P(a, x). */
    public static double gammaQ(double a, double x) {
        if (Double.isNaN(a) || Double.isNaN(x) || a <= 0 || x < 0) return Double.NaN;
        if (x == 0) return 1;
        if (Double.isInfinite(x)) return 0;
        if (x < a + 1) return 1 - gammaSeries(a, x);
        return gammaFraction(a, x);
    }

    /** P(a, x) by its series, for x < a + 1. */
    private static double gammaSeries(double a, double x) {
        double ap = a;
        double del = 1 / a;
        double sum = del;
        final int max = maxIterations(a);
        for (int n = 1; n <= max; n++) {
            ap += 1;
            del *= x / ap;
            sum += del;
            if (Math.abs(del) < Math.abs(sum) * EPS) break;
        }
        return sum * Math.exp(-x + a * Math.log(x) - lgamma(a));
    }

    /** Q(a, x) by its continued fraction (modified Lentz), for x >= a + 1. */
    private static double gammaFraction(double a, double x) {
        double b = x + 1 - a;
        double c = 1 / TINY;
        double d = 1 / b;
        double h = d;
        final int max = maxIterations(a);
        for (int i = 1; i <= max; i++) {
            final double an = -i * (i - a);
            b += 2;
            d = an * d + b;
            if (Math.abs(d) < TINY) d = TINY;
            c = b + an / c;
            if (Math.abs(c) < TINY) c = TINY;
            d = 1 / d;
            final double del = d * c;
            h *= del;
            if (Math.abs(del - 1) < EPS) break;
        }
        return Math.exp(-x + a * Math.log(x) - lgamma(a)) * h;
    }

    /** The x with P(a, x) = p. */
    public static double gammaPInv(double a, double p) {
        if (Double.isNaN(a) || Double.isNaN(p) || a <= 0 || p < 0 || p > 1) return Double.NaN;
        if (p == 0) return 0;
        if (p == 1) return Double.POSITIVE_INFINITY;
        return gammaInverse(a, p, 1 - p, p <= 0.5);
    }

    /** The x with Q(a, x) = q. */
    public static double gammaQInv(double a, double q) {
        if (Double.isNaN(a) || Double.isNaN(q) || a <= 0 || q < 0 || q > 1) return Double.NaN;
        if (q == 1) return 0;
        if (q == 0) return Double.POSITIVE_INFINITY;
        return gammaInverse(a, 1 - q, q, q > 0.5);
    }

    /**
     * Solves P(a, x) = p (lower) or Q(a, x) = q (upper), whichever is the smaller tail, by Newton's method kept in a
     * bracket that bisection narrows whenever a step would leave it.
     */
    private static double gammaInverse(double a, double p, double q, boolean lower) {
        // a first guess: Wilson-Hilferty above a = 1, the small-x and large-x forms below
        double x;
        if (a > 1) {
            final double z = lower ? -normIsf(p) : normIsf(q);
            final double t = 1 / (9 * a);
            final double w = 1 - t + z * Math.sqrt(t);
            x = a * w * w * w;
            if (x <= 0) x = Math.exp((Math.log(Math.max(p, TINY)) + lgamma(a + 1)) / a);
        } else {
            final double t = 1 - a * (0.253 + a * 0.12);
            x = p < t ? Math.pow(p / t, 1 / a) : 1 - Math.log1p(-(p - t) / (1 - t));
            if (!(x > 0) || Double.isInfinite(x)) x = lower ? Math.pow(p * Math.exp(lgamma(a + 1)), 1 / a) : 1;
        }
        if (!(x > 0) || Double.isInfinite(x)) x = a;
        double lo = 0;
        double hi = Double.POSITIVE_INFINITY;
        final double lg = lgamma(a);
        for (int it = 0; it < 400; it++) {
            // f(x) = P(a, x) - p, increasing in x; computed on the small tail for precision
            final double f = lower ? gammaP(a, x) - p : q - gammaQ(a, x);
            if (f == 0) return x;
            if (f < 0) lo = x;
            else hi = x;
            final double dens = Math.exp((a - 1) * Math.log(x) - x - lg);
            double next = dens > 0 && Double.isFinite(dens) ? x - f / dens : Double.NaN;
            if (!(next > lo && next < hi) || Double.isNaN(next)) {
                next = Double.isInfinite(hi) ? Math.max(2 * x, x + 1) : (lo > 0 ? Math.sqrt(lo * hi) : 0.5 * hi);
                if (lo > 0 && hi / lo < 4) next = 0.5 * (lo + hi);
            }
            if (Math.abs(next - x) <= 4 * EPS * Math.abs(next)) return next;
            if (Double.isFinite(hi) && hi - lo <= 4 * EPS * hi) return 0.5 * (lo + hi);
            x = next;
        }
        return x;
    }

    /** The regularized incomplete beta function I_x(a, b). */
    public static double betaI(double a, double b, double x) {
        if (Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(x) || a <= 0 || b <= 0) return Double.NaN;
        if (x <= 0) return 0;
        if (x >= 1) return 1;
        if (x < (a + 1) / (a + b + 2)) return betaFront(a, b, x) * betaFraction(a, b, x) / a;
        return 1 - betaFront(b, a, 1 - x) * betaFraction(b, a, 1 - x) / b;
    }

    /** 1 - I_x(a, b) = I_{1-x}(b, a), computed without the subtraction where it is small. */
    public static double betaIc(double a, double b, double x) {
        if (Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(x) || a <= 0 || b <= 0) return Double.NaN;
        if (x <= 0) return 1;
        if (x >= 1) return 0;
        if (x < (a + 1) / (a + b + 2)) return 1 - betaFront(a, b, x) * betaFraction(a, b, x) / a;
        return betaFront(b, a, 1 - x) * betaFraction(b, a, 1 - x) / b;
    }

    private static double betaFront(double a, double b, double x) {
        return Math.exp(a * Math.log(x) + b * Math.log1p(-x) - lbeta(a, b));
    }

    /** The continued fraction of I_x(a, b) (modified Lentz). */
    private static double betaFraction(double a, double b, double x) {
        final double qab = a + b;
        final double qap = a + 1;
        final double qam = a - 1;
        double c = 1;
        double d = 1 - qab * x / qap;
        if (Math.abs(d) < TINY) d = TINY;
        d = 1 / d;
        double h = d;
        final int max = maxIterations(Math.max(a, b));
        for (int m = 1; m <= max; m++) {
            final int m2 = 2 * m;
            double aa = m * (b - m) * x / ((qam + m2) * (a + m2));
            d = 1 + aa * d;
            if (Math.abs(d) < TINY) d = TINY;
            c = 1 + aa / c;
            if (Math.abs(c) < TINY) c = TINY;
            d = 1 / d;
            h *= d * c;
            aa = -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2));
            d = 1 + aa * d;
            if (Math.abs(d) < TINY) d = TINY;
            c = 1 + aa / c;
            if (Math.abs(c) < TINY) c = TINY;
            d = 1 / d;
            final double del = d * c;
            h *= del;
            if (Math.abs(del - 1) < EPS) break;
        }
        return h;
    }

    /** The x with I_x(a, b) = p. */
    public static double betaIInv(double a, double b, double p) {
        if (Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(p) || a <= 0 || b <= 0 || p < 0 || p > 1) return Double.NaN;
        if (p == 0) return 0;
        if (p == 1) return 1;
        if (p > 0.5) return 1 - betaInverseLower(b, a, 1 - p);
        return betaInverseLower(a, b, p);
    }

    /** The x with I_x(a, b) = p, p <= 1/2: Newton in a bracket, bisection when a step would leave it. */
    private static double betaInverseLower(double a, double b, double p) {
        double x;
        if (a >= 1 && b >= 1) {
            final double z = normIsf(p);
            final double r = (z * z - 3) / 6;
            final double s = 1 / (2 * a - 1);
            final double t = 1 / (2 * b - 1);
            final double h = 2 / (s + t);
            final double w = z * Math.sqrt(h + r) / h - (t - s) * (r + 5.0 / 6 - 2 / (3 * h));
            x = a / (a + b * Math.exp(2 * w));
        } else {
            final double lna = Math.log(a / (a + b));
            final double lnb = Math.log(b / (a + b));
            final double t = Math.exp(a * lna) / a;
            final double u = Math.exp(b * lnb) / b;
            final double w = t + u;
            x = p < t / w ? Math.pow(a * w * p, 1 / a) : 1 - Math.pow(b * w * (1 - p), 1 / b);
        }
        if (!(x > 0 && x < 1)) x = 0.5;
        double lo = 0;
        double hi = 1;
        final double lb = lbeta(a, b);
        for (int it = 0; it < 400; it++) {
            final double f = betaI(a, b, x) - p;
            if (f == 0) return x;
            if (f < 0) lo = x;
            else hi = x;
            final double dens = Math.exp((a - 1) * Math.log(x) + (b - 1) * Math.log1p(-x) - lb);
            double next = dens > 0 && Double.isFinite(dens) ? x - f / dens : Double.NaN;
            if (Double.isNaN(next) || !(next > lo && next < hi)) {
                next = lo > 0 && hi / lo > 16 ? Math.sqrt(lo * hi) : 0.5 * (lo + hi);
            }
            if (Math.abs(next - x) <= 4 * EPS * Math.abs(next)) return next;
            if (hi - lo <= 4 * EPS * hi) return 0.5 * (lo + hi);
            x = next;
        }
        return x;
    }

    /** The error function. */
    public static double erf(double x) {
        if (Double.isNaN(x)) return Double.NaN;
        final double xx = x * x;
        if (xx < 1.5) {
            final double v = xx == 0 ? 0 : gammaSeries(0.5, xx);
            return x < 0 ? -v : v;
        }
        final double v = 1 - gammaFraction(0.5, xx);
        return x < 0 ? -v : v;
    }

    /** The complementary error function 1 - erf(x), accurate in its tail. */
    public static double erfc(double x) {
        if (Double.isNaN(x)) return Double.NaN;
        if (x == Double.POSITIVE_INFINITY) return 0;
        if (x == Double.NEGATIVE_INFINITY) return 2;
        final double xx = x * x;
        if (xx < 1.5) {
            final double v = xx == 0 ? 0 : gammaSeries(0.5, xx);
            return x < 0 ? 1 + v : 1 - v;
        }
        if (xx > 1e6) return x > 0 ? 0 : 2;
        final double v = gammaFraction(0.5, xx);
        return x < 0 ? 2 - v : v;
    }

    /* ------------------------------------------------------------------ */
    /* The normal distribution                                             */
    /* ------------------------------------------------------------------ */

    public static double normPdf(double x) {
        return Math.exp(-0.5 * x * x) / SQRT2PI;
    }

    /** Φ(x). */
    public static double normCdf(double x) {
        return 0.5 * erfc(-x / SQRT2);
    }

    /** 1 - Φ(x), accurate far in the upper tail. */
    public static double normSf(double x) {
        return 0.5 * erfc(x / SQRT2);
    }

    private static final double[] QA = {-3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02,
        1.383577518672690e+02, -3.066479806614716e+01, 2.506628277459239e+00};
    private static final double[] QB = {-5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02,
        6.680131188771972e+01, -1.328068155288572e+01};
    private static final double[] QC = {-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00,
        -2.549732539343734e+00, 4.374664141464968e+00, 2.938163982698783e+00};
    private static final double[] QD = {7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00,
        3.754408661907416e+00};

    /** Φ^-1(p) for p <= 1/2: a rational approximation polished by two Halley steps. */
    private static double normLowerQuantile(double p) {
        double x;
        if (p < 0.02425) {
            final double q = Math.sqrt(-2 * Math.log(p));
            x = (((((QC[0] * q + QC[1]) * q + QC[2]) * q + QC[3]) * q + QC[4]) * q + QC[5])
                / ((((QD[0] * q + QD[1]) * q + QD[2]) * q + QD[3]) * q + 1);
        } else {
            final double q = p - 0.5;
            final double r = q * q;
            x = (((((QA[0] * r + QA[1]) * r + QA[2]) * r + QA[3]) * r + QA[4]) * r + QA[5]) * q
                / (((((QB[0] * r + QB[1]) * r + QB[2]) * r + QB[3]) * r + QB[4]) * r + 1);
        }
        for (int k = 0; k < 2; k++) {
            final double e = normCdf(x) - p;
            final double u = e * SQRT2PI * Math.exp(0.5 * x * x);
            final double next = x - u / (1 + 0.5 * x * u);
            if (!Double.isFinite(next)) break;
            x = next;
        }
        return x;
    }

    /** The quantile Φ^-1(p). */
    public static double normPpf(double p) {
        if (Double.isNaN(p) || p < 0 || p > 1) return Double.NaN;
        if (p == 0) return Double.NEGATIVE_INFINITY;
        if (p == 1) return Double.POSITIVE_INFINITY;
        if (p > 0.5) return -normLowerQuantile(1 - p);
        return normLowerQuantile(p);
    }

    /** The x with 1 - Φ(x) = q, accurate for the smallest p-values. */
    public static double normIsf(double q) {
        if (Double.isNaN(q) || q < 0 || q > 1) return Double.NaN;
        if (q == 0) return Double.POSITIVE_INFINITY;
        if (q == 1) return Double.NEGATIVE_INFINITY;
        if (q > 0.5) return normLowerQuantile(1 - q);
        return -normLowerQuantile(q);
    }

    /* ------------------------------------------------------------------ */
    /* Chi-square, Student, Poisson, binomial, Kolmogorov                  */
    /* ------------------------------------------------------------------ */

    public static double chi2Pdf(double x, double k) {
        if (x < 0) return 0;
        if (x == 0) return k == 2 ? 0.5 : (k < 2 ? Double.POSITIVE_INFINITY : 0);
        return Math.exp((0.5 * k - 1) * Math.log(x) - 0.5 * x - 0.5 * k * Math.log(2) - lgamma(0.5 * k));
    }

    public static double chi2Cdf(double x, double k) {
        return x <= 0 ? 0 : gammaP(0.5 * k, 0.5 * x);
    }

    /** The p-value of a chi-square: P(X >= x). */
    public static double chi2Sf(double x, double k) {
        return x <= 0 ? 1 : gammaQ(0.5 * k, 0.5 * x);
    }

    public static double chi2Ppf(double p, double k) {
        return 2 * gammaPInv(0.5 * k, p);
    }

    public static double chi2Isf(double q, double k) {
        return 2 * gammaQInv(0.5 * k, q);
    }

    /** Student's t distribution, nu degrees of freedom. */
    public static double tCdf(double t, double nu) {
        if (Double.isNaN(t) || Double.isNaN(nu) || nu <= 0) return Double.NaN;
        if (Double.isInfinite(t)) return t > 0 ? 1 : 0;
        final double t2 = t * t;
        final double tail; // P(T > |t|)
        if (nu < t2) {
            tail = 0.5 * betaI(0.5 * nu, 0.5, nu / (nu + t2));
        } else {
            tail = 0.5 * betaIc(0.5, 0.5 * nu, t2 / (nu + t2));
        }
        return t > 0 ? 1 - tail : tail;
    }

    public static double tPpf(double p, double nu) {
        if (Double.isNaN(p) || Double.isNaN(nu) || nu <= 0 || p < 0 || p > 1) return Double.NaN;
        if (p == 0) return Double.NEGATIVE_INFINITY;
        if (p == 1) return Double.POSITIVE_INFINITY;
        if (p == 0.5) return 0;
        final double tail = p < 0.5 ? p : 1 - p;     // P(T > |t|)
        final double y = 2 * tail;                    // I_{nu/(nu+t^2)}(nu/2, 1/2)
        final double t2;
        if (y < 0.5) {
            final double x = betaIInv(0.5 * nu, 0.5, y);
            t2 = nu * (1 - x) / x;
        } else {
            final double z = betaIInv(0.5, 0.5 * nu, 1 - y);
            t2 = nu * z / (1 - z);
        }
        final double t = Math.sqrt(t2);
        return p < 0.5 ? -t : t;
    }

    public static double poissonPmf(double k, double mu) {
        if (k < 0 || k != Math.floor(k) || mu < 0) return mu < 0 ? Double.NaN : 0;
        if (mu == 0) return k == 0 ? 1 : 0;
        return Math.exp(k * Math.log(mu) - mu - lgamma(k + 1));
    }

    /** P(N <= k | mu). */
    public static double poissonCdf(double k, double mu) {
        if (Double.isNaN(k) || Double.isNaN(mu) || mu < 0) return Double.NaN;
        if (k < 0) return 0;
        final double kk = Math.floor(k);
        if (mu == 0) return 1;
        return gammaQ(kk + 1, mu);
    }

    /** P(N > k | mu). */
    public static double poissonSf(double k, double mu) {
        if (Double.isNaN(k) || Double.isNaN(mu) || mu < 0) return Double.NaN;
        if (k < 0) return 1;
        final double kk = Math.floor(k);
        if (mu == 0) return 0;
        return gammaP(kk + 1, mu);
    }

    /** The smallest n with P(N <= n | mu) >= p. */
    public static double poissonPpf(double p, double mu) {
        if (Double.isNaN(p) || p < 0 || p > 1 || mu < 0) return Double.NaN;
        if (mu == 0) return 0;
        if (p == 1) return Double.POSITIVE_INFINITY;
        double n = Math.max(0, Math.floor(mu + Math.sqrt(mu) * normPpf(p) - 1));
        while (n > 0 && poissonCdf(n - 1, mu) >= p) n--;
        while (poissonCdf(n, mu) < p) n++;
        return n;
    }

    public static double binomPmf(double k, double n, double p) {
        if (k < 0 || k > n || k != Math.floor(k)) return 0;
        if (p == 0) return k == 0 ? 1 : 0;
        if (p == 1) return k == n ? 1 : 0;
        return Math.exp(lgamma(n + 1) - lgamma(k + 1) - lgamma(n - k + 1) + k * Math.log(p) + (n - k) * Math.log1p(-p));
    }

    /** P(K <= k | n, p). */
    public static double binomCdf(double k, double n, double p) {
        if (k < 0) return 0;
        final double kk = Math.floor(k);
        if (kk >= n) return 1;
        if (p <= 0) return 1;
        if (p >= 1) return 0;
        return betaI(n - kk, kk + 1, 1 - p);
    }

    /** P(K > k | n, p). */
    public static double binomSf(double k, double n, double p) {
        if (k < 0) return 1;
        final double kk = Math.floor(k);
        if (kk >= n) return 0;
        if (p <= 0) return 0;
        if (p >= 1) return 1;
        return betaI(kk + 1, n - kk, p);
    }

    /** The Breit-Wigner density of a mean and a full width at half maximum gamma. */
    public static double breitWignerPdf(double x, double mean, double gamma) {
        final double d = x - mean;
        return 0.5 * gamma / (Math.PI * (d * d + 0.25 * gamma * gamma));
    }

    /**
     * The Landau density, highest at loc - 0.22278 scale. It is the inverse Laplace transform of s^s: summed along a
     * parabola through the saddle point of the integrand, and far above, where that would subtract nearly equal numbers,
     * along the cut. Equal steps converge exponentially on both: a few dozen of them give fourteen digits.
     */
    public static double landauPdf(double x, double loc, double scale) {
        final double v = (x - loc) / scale;
        if (!(scale > 0) || Double.isNaN(v)) return Double.NaN;
        double s;
        if (v < 1) {
            final double m = Math.max(Math.exp(-1 - v), 0.5);
            if (m > 740) return 0;
            final double q = m > 0.5 ? -1 : Math.log(0.5) + v;
            final double h = Math.min(0.14, 0.3 / Math.sqrt(m));
            s = 0.5;
            for (int k = 1; k <= 100; k++) {
                final double t = k * h;
                final double a = Math.atan(t);
                final double l = Math.log1p(t * t);
                final double size = m * ((1 - t * t) * l - q * t * t - 4 * t * a);
                if (size < -38) break;
                final double turn = 2 * m * ((1 - t * t) * a + t * (q + l));
                s += Math.exp(size) * (Math.cos(turn) - t * Math.sin(turn));
            }
            return 2 * m * Math.exp(q * m) * h * s / (Math.PI * scale);
        }
        s = 0;
        for (int k = -30; k <= 38; k++) {
            final double w = 0.1 * k;
            final double e = Math.exp(-w);
            final double t = Math.exp(w - e) / v;
            s += Math.exp(-t * (Math.log(t) + v)) * Math.sin(Math.PI * t) * t * (1 + e);
        }
        return 0.1 * s / (Math.PI * scale);
    }

    /** The step that thirteen nodes of a Gaussian want: the square root of pi/13. */
    private static final double NODES = 0.49159024944872637;

    /**
     * The real part of exp(-z^2) erfc(-iz) at z = a + ib, a and b positive: a Gaussian seen through a Breit-Wigner. The
     * integral by equal steps, whose nodes are taken halfway when they fall too near the pole, plus what the pole adds.
     */
    private static double blurred(double a, double b) {
        final double h = NODES;
        final double f = a / h - Math.floor(a / h);
        final boolean half = b >= a || f < 0.25 || f > 0.75;
        double s = 0;
        for (int k = 0; k <= 12; k++) {
            final double t = (half ? k + 0.5 : k) * h;
            final double d = a * a - b * b - t * t;
            final double term = Math.exp(-t * t) * (a * a + b * b + t * t) / (d * d + 4 * a * a * b * b);
            s += half || k > 0 ? term : 0.5 * term;
        }
        s = 2 * h * b / Math.PI * s;
        if (b < Math.PI / h) {
            final double e = Math.exp(2 * Math.PI * b / h);
            final double g = half ? e : -e;
            final double c = 2 * Math.PI * a / h;
            final double u = 2 * a * b;
            s += 2 * Math.exp(b * b - a * a) * (Math.cos(u) + g * Math.cos(c - u)) / (1 + 2 * g * Math.cos(c) + e * e);
        }
        return s;
    }

    /**
     * The Voigt density at a distance x from its centre: a Breit-Wigner of full width gamma seen with a Gaussian
     * resolution sigma (either may be 0).
     */
    public static double voigtPdf(double x, double sigma, double gamma) {
        if (!(sigma >= 0 && gamma >= 0 && sigma + gamma > 0) || Double.isNaN(x)) return Double.NaN;
        if (sigma == 0) return breitWignerPdf(x, 0, gamma);
        if (Double.isInfinite(x)) return 0;
        return blurred(Math.abs(x) / (sigma * SQRT2), 0.5 * gamma / (sigma * SQRT2)) / (sigma * SQRT2PI);
    }

    /**
     * The Crystal Ball density: a Gaussian whose tail, beyond alpha standard deviations below the mean (above it when
     * alpha is negative), goes down as the power n &gt; 1.
     */
    public static double crystalballPdf(double x, double mean, double sigma, double alpha, double n) {
        if (!(sigma > 0 && n > 1 && alpha != 0)) return Double.NaN;
        final double a = Math.abs(alpha);
        final double t = (alpha < 0 ? mean - x : x - mean) / sigma;
        final double tail = n / a / (n - 1) * Math.exp(-0.5 * a * a);
        final double core = 0.5 * SQRT2PI * (1 + erf(a / SQRT2));
        final double v = t > -a ? Math.exp(-0.5 * t * t) : Math.exp(-0.5 * a * a) * Math.pow(n / a / (n / a - a - t), n);
        return v / (sigma * (tail + core));
    }

    /** The Kolmogorov distribution's survival function: P(K > lambda). */
    public static double kolmogorovSf(double lambda) {
        if (Double.isNaN(lambda)) return Double.NaN;
        if (lambda <= 0) return 1;
        if (lambda < 1.18) {
            final double y = Math.exp(-Math.PI * Math.PI / (8 * lambda * lambda));
            double s = 0;
            double term;
            int j = 1;
            do {
                term = Math.pow(y, (2 * j - 1) * (2 * j - 1));
                s += term;
                j++;
            } while (term > EPS * s && j < 100);
            return 1 - SQRT2PI / lambda * s;
        }
        double s = 0;
        double sign = 1;
        for (int j = 1; j < 100; j++) {
            final double term = Math.exp(-2.0 * j * j * lambda * lambda);
            s += sign * term;
            sign = -sign;
            if (term < EPS * Math.abs(s)) break;
        }
        return Math.max(0, Math.min(1, 2 * s));
    }

    /**
     * The cube root by Newton's method on an argument brought into [1, 8) by exact divisions by 8: only the four
     * operations, so that every language computes the same bits (the library cube roots differ in the last one).
     */
    public static double cbrt(double v) {
        if (Double.isNaN(v) || v == 0 || Double.isInfinite(v)) return v;
        if (v < 0) return -cbrt(-v);
        double scale = 1;
        while (v >= 8) {
            v /= 8;
            scale *= 2;
        }
        while (v < 1) {
            v *= 8;
            scale /= 2;
        }
        double r = 1.5;
        for (int i = 0; i < 8; i++) r = r - (r * r * r - v) / (3 * r * r);
        return r * scale;
    }

    /* ------------------------------------------------------------------ */
    /* p-values and significances                                          */
    /* ------------------------------------------------------------------ */

    /** The one-sided significance of a p-value: Z = Φ^-1(1 - p). */
    public static double pToZ(double p) {
        return normIsf(p);
    }

    /** The one-sided p-value of a significance: p = 1 - Φ(Z). */
    public static double zToP(double z) {
        return normSf(z);
    }

    /** The significance of a two-sided p-value: Z = Φ^-1(1 - p/2). */
    public static double pToZTwoSided(double p) {
        return normIsf(0.5 * p);
    }

    /** The two-sided p-value of a significance: p = 2 (1 - Φ(|Z|)). */
    public static double zToPTwoSided(double z) {
        return 2 * normSf(Math.abs(z));
    }
}
