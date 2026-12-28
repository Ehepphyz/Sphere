package com.sphere.core.hepstats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Hepstats: the statistics and the error analyses of high-energy physics, in one place, for every part of Sphere and
 * every program it runs.
 *
 * <p>The same functions, under the same names, are in C++ ({@code #include "sphere_hepstats.hpp"}, namespace
 * {@code sphere::hepstats}), Python ({@code import sphere_hepstats as hs}) and Julia
 * ({@code include(joinpath(ENV["SPHERE_BRIDGE_LIB"], "SphereHepstats.jl"))}, then {@code import .SphereHepstats as hs},
 * where the index of a parameter counts from 1); Java names them in camelCase ({@code poissonInterval} for
 * {@code poisson_interval}). The four are written with the same algorithms in the same order of operations, and
 * ':hepstats check' holds them to one another.
 * The branches: distributions, derivatives and propagation, descriptive statistics, histograms and binning, counting
 * and limits, significance, efficiencies, fits and likelihoods, hypothesis tests, combination and systematics,
 * goodness of fit, resampling, sWeights and PDF uncertainties. ':hepstats' lists them all, and the Hepstats window
 * (':hepstats' alone, or the Hepstats menu of a plot, a canvas, a tree, an SNN arrow or SphereCoder) chooses what the
 * mouse shows.
 */
public final class Hepstats {

    private Hepstats() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /** One standard deviation's coverage: 68.27 %. */
    public static final double ONE_SIGMA = 0.6826894921370859;

    /* ================================================================== */
    /* Results                                                             */
    /* ================================================================== */

    /** A value and its error. */
    public record Value(double value, double error) {
        @Override
        public String toString() {
            return fmt(value) + " ± " + fmt(error);
        }
    }

    /** An interval [lo, hi]. */
    public record Interval(double lo, double hi) {
        @Override
        public String toString() {
            return "[" + fmt(lo) + ", " + fmt(hi) + "]";
        }
    }

    /** A value and the interval around it. */
    public record Estimate(double value, double lo, double hi) {
        @Override
        public String toString() {
            return fmt(value) + " [" + fmt(lo) + ", " + fmt(hi) + "]";
        }
    }

    /** Errors above and below (both positive). */
    public record Asymmetric(double plus, double minus) {
        @Override
        public String toString() {
            return "+" + fmt(plus) + " -" + fmt(minus);
        }
    }

    /** A test statistic, its degrees of freedom (NaN when it has none) and its p-value. */
    public record Test(double statistic, double ndf, double pvalue) {
        @Override
        public String toString() {
            return fmt(statistic) + (Double.isNaN(ndf) ? "" : " / " + fmt(ndf)) + ", p = " + fmt(pvalue);
        }
    }

    /** A significance and its p-value. */
    public record Significance(double z, double pvalue) {
        @Override
        public String toString() {
            return "Z = " + fmt(z) + " (p = " + fmt(pvalue) + ")";
        }
    }

    /** A width and where it lies (FWHM, the smallest interval of a fraction). */
    public record Width(double width, double lo, double hi) {
        @Override
        public String toString() {
            return fmt(width) + " [" + fmt(lo) + ", " + fmt(hi) + "]";
        }
    }

    /** An upper limit, observed, and expected at -2, -1, 0, +1, +2 standard deviations. */
    public record Limit(double observed, double[] expected) {
        @Override
        public String toString() {
            return fmt(observed) + " (expected " + fmt(expected[2]) + " [" + fmt(expected[1]) + ", " + fmt(expected[3]) + "])";
        }
    }

    /** CLs and its two parts, and the expected CLs at -2 .. +2 standard deviations (null when not computed). */
    public record Cls(double cls, double clsb, double clb, double[] expected) {
        @Override
        public String toString() {
            return "CLs = " + fmt(cls) + " (CLs+b " + fmt(clsb) + ", CLb " + fmt(clb) + ")";
        }
    }

    /** A weighted average. */
    public record Average(double mean, double error, double chi2, int ndf, double pvalue, double scale) {
        @Override
        public String toString() {
            return fmt(mean) + " ± " + fmt(error) + "  (chi2/ndf " + fmt(chi2) + "/" + ndf + ", S = " + fmt(scale) + ")";
        }
    }

    /** A combination by the best linear unbiased estimate. */
    public record Blue(double mean, double error, double[] weights, double chi2, int ndf, double pvalue) {
        @Override
        public String toString() {
            return fmt(mean) + " ± " + fmt(error) + "  (chi2/ndf " + fmt(chi2) + "/" + ndf + ")";
        }
    }

    /** A correlation coefficient, its error, its interval and the p-value of no correlation. */
    public record Correlation(double r, double error, double lo, double hi, double pvalue) {
        @Override
        public String toString() {
            return fmt(r) + " ± " + fmt(error) + " [" + fmt(lo) + ", " + fmt(hi) + "], p = " + fmt(pvalue);
        }
    }

    /** A spread of values: mean, standard deviation and the interval of a coverage. */
    public record Spread(double mean, double std, double lo, double hi) {
        @Override
        public String toString() {
            return fmt(mean) + " ± " + fmt(std) + " [" + fmt(lo) + ", " + fmt(hi) + "]";
        }
    }

    /** A bootstrap: the estimate, its error, its percentile interval and its bias. */
    public record Bootstrap(double estimate, double error, double lo, double hi, double bias) {
        @Override
        public String toString() {
            return fmt(estimate) + " ± " + fmt(error) + " [" + fmt(lo) + ", " + fmt(hi) + "], bias " + fmt(bias);
        }
    }

    /** A jackknife: the estimate, its bias and its error. */
    public record Jackknife(double estimate, double bias, double error) {
        @Override
        public String toString() {
            return fmt(estimate) + " ± " + fmt(error) + ", bias " + fmt(bias);
        }
    }

    /** The runs test: the runs, how many were expected, the significance and the p-value of so few. */
    public record Runs(int runs, double expected, double z, double pvalue) {
        @Override
        public String toString() {
            return runs + " runs (" + fmt(expected) + " expected), Z = " + fmt(z) + ", p = " + fmt(pvalue);
        }
    }

    /** Pulls: their mean and spread, each with its error. */
    public record Pulls(double mean, double meanError, double std, double stdError, int n) {
        @Override
        public String toString() {
            return "mean " + fmt(mean) + " ± " + fmt(meanError) + ", width " + fmt(std) + " ± " + fmt(stdError);
        }
    }

    /** sWeights: one row per event, one column per species, and the covariance of the yields. */
    public record SWeights(double[][] weights, double[][] cov) {
        @Override
        public String toString() {
            final StringBuilder sb = new StringBuilder("weights of ").append(weights.length).append(" events, adding up to ");
            for (int k = 0; k < cov.length; k++) {
                double sum = 0;
                for (double[] w : weights) sum += w[k];
                sb.append(k > 0 ? ", " : "").append(new Value(sum, Math.sqrt(cov[k][k])));
            }
            return sb.toString();
        }
    }

    /** A fit of a polynomial: its coefficients (constant first), their covariance, the chi-square. */
    public record PolyFit(double[] params, double[][] cov, double chi2, int ndf, double pvalue) {
        public double[] errors() {
            final double[] e = new double[params.length];
            for (int i = 0; i < e.length; i++) e[i] = Math.sqrt(cov[i][i]);
            return e;
        }

        @Override
        public String toString() {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < params.length; i++) {
                sb.append(i > 0 ? ", " : "").append('p').append(i).append(" = ").append(new Value(params[i], errors()[i]));
            }
            return sb.append("  (chi2/ndf = ").append(fmt(chi2)).append('/').append(ndf).append(", p = ").append(fmt(pvalue))
                .append(')').toString();
        }
    }

    /** A calorimeter's resolution sigma/E = a/sqrt(E) ⊕ b/E ⊕ c, its three terms with their errors. */
    public record Resolution(double a, double aError, double b, double bError, double c, double cError, double chi2, int ndf) {
        @Override
        public String toString() {
            return "a = " + new Value(a, aError) + ", b = " + new Value(b, bError) + ", c = " + new Value(c, cError)
                + "  (chi2/ndf = " + fmt(chi2) + "/" + ndf + ")";
        }
    }

    /** An error ellipse: its half-axes and the angle of the first from the first axis (radians). */
    public record Ellipse(double a, double b, double angle) {
        @Override
        public String toString() {
            return "half-axes " + fmt(a) + " and " + fmt(b) + ", the first at " + fmt(Math.toDegrees(angle)) + "°";
        }
    }

    /** Everything the descriptive statistics say of a sample. */
    public record Description(int n, double sumW, double nEff, Value mean, Value std, double rms, Value skewness,
                              Value kurtosis, double min, double max, Value median, double q16, double q84, double iqr,
                              double mad, Width sigmaEff) {
    }

    /** A number in a few digits, as the results print it: integers whole, others to six significant digits. */
    public static String fmt(double v) {
        if (Double.isNaN(v)) return "NaN";
        if (Double.isInfinite(v)) return v > 0 ? "inf" : "-inf";
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return String.valueOf((long) v);
        final String s = String.format(Locale.ROOT, "%.6g", v);
        if (s.contains("e")) return s.replaceAll("\\.?0+e", "e");
        return s.contains(".") ? s.replaceAll("0+$", "").replaceAll("\\.$", "") : s;
    }

    /* ================================================================== */
    /* Distributions (Special holds the functions)                        */
    /* ================================================================== */

    public static double normPdf(double x) {
        return Special.normPdf(x);
    }

    public static double normCdf(double x) {
        return Special.normCdf(x);
    }

    public static double normSf(double x) {
        return Special.normSf(x);
    }

    public static double normPpf(double p) {
        return Special.normPpf(p);
    }

    public static double normIsf(double q) {
        return Special.normIsf(q);
    }

    public static double chi2Cdf(double x, double k) {
        return Special.chi2Cdf(x, k);
    }

    public static double chi2Sf(double x, double k) {
        return Special.chi2Sf(x, k);
    }

    public static double chi2Ppf(double p, double k) {
        return Special.chi2Ppf(p, k);
    }

    public static double chi2Isf(double q, double k) {
        return Special.chi2Isf(q, k);
    }

    public static double tCdf(double t, double nu) {
        return Special.tCdf(t, nu);
    }

    public static double tPpf(double p, double nu) {
        return Special.tPpf(p, nu);
    }

    public static double poissonPmf(double k, double mu) {
        return Special.poissonPmf(k, mu);
    }

    public static double poissonCdf(double k, double mu) {
        return Special.poissonCdf(k, mu);
    }

    public static double poissonSf(double k, double mu) {
        return Special.poissonSf(k, mu);
    }

    public static double binomPmf(double k, double n, double p) {
        return Special.binomPmf(k, n, p);
    }

    public static double binomCdf(double k, double n, double p) {
        return Special.binomCdf(k, n, p);
    }

    public static double binomSf(double k, double n, double p) {
        return Special.binomSf(k, n, p);
    }

    public static double pToZ(double p) {
        return Special.pToZ(p);
    }

    public static double zToP(double z) {
        return Special.zToP(z);
    }

    public static double pToZTwoSided(double p) {
        return Special.pToZTwoSided(p);
    }

    public static double zToPTwoSided(double z) {
        return Special.zToPTwoSided(z);
    }

    public static double chi2Pdf(double x, double k) {
        return Special.chi2Pdf(x, k);
    }

    public static double poissonPpf(double p, double mu) {
        return Special.poissonPpf(p, mu);
    }

    public static double gammaP(double a, double x) {
        return Special.gammaP(a, x);
    }

    public static double gammaQ(double a, double x) {
        return Special.gammaQ(a, x);
    }

    public static double gammaPInv(double a, double p) {
        return Special.gammaPInv(a, p);
    }

    public static double gammaQInv(double a, double q) {
        return Special.gammaQInv(a, q);
    }

    public static double betaI(double a, double b, double x) {
        return Special.betaI(a, b, x);
    }

    public static double betaIInv(double a, double b, double p) {
        return Special.betaIInv(a, b, p);
    }

    public static double lgamma(double x) {
        return Special.lgamma(x);
    }

    public static double erf(double x) {
        return Special.erf(x);
    }

    public static double erfc(double x) {
        return Special.erfc(x);
    }

    public static double kolmogorovSf(double lambda) {
        return Special.kolmogorovSf(lambda);
    }

    public static double breitWignerPdf(double x, double mean, double gamma) {
        return Special.breitWignerPdf(x, mean, gamma);
    }

    public static double landauPdf(double x, double loc, double scale) {
        return Special.landauPdf(x, loc, scale);
    }

    public static double voigtPdf(double x, double sigma, double gamma) {
        return Special.voigtPdf(x, sigma, gamma);
    }

    public static double crystalballPdf(double x, double mean, double sigma, double alpha, double n) {
        return Special.crystalballPdf(x, mean, sigma, alpha, n);
    }

    /** The z of a two-sided coverage: 1 for 68.27 %, 1.96 for 95 %. */
    static double zOf(double cl) {
        return Special.normIsf(0.5 * (1 - cl));
    }

    /* ================================================================== */
    /* Derivatives and propagation (Derivatives holds the engine)          */
    /* ================================================================== */

    public static Derivatives.Result derivative(Function<double[], double[]> f, double[] x, Derivatives.Options o) {
        return Derivatives.derivative(f, x, o);
    }

    public static double[] derivative(DoubleUnaryOperator f, double x) {
        return Derivatives.derivative(f, x, null);
    }

    /** The second derivative of a function of one number and its error. */
    public static double[] secondDerivative(DoubleUnaryOperator f, double x) {
        return Derivatives.secondDerivative(f, x, null);
    }

    public static Derivatives.Result gradient(ToDoubleFunction<double[]> f, double[] x) {
        return Derivatives.gradient(f, x, null);
    }

    /** The matrix of the second derivatives of a function to one number, with their errors. */
    public static Derivatives.Result hessian(ToDoubleFunction<double[]> f, double[] x) {
        return Derivatives.hessian(f, x, null);
    }

    /** The derivative matrices at each column of xs, an N x K array: the K points of N numbers. */
    public static List<Derivatives.Result> derivativeEach(Function<double[], double[]> f, double[][] xs, Derivatives.Options o) {
        return Derivatives.derivative(f, xs, o);
    }

    /** The gradient at each column of xs, an N x K array: the K points of N numbers. */
    public static List<Derivatives.Result> gradientEach(ToDoubleFunction<double[]> f, double[][] xs, Derivatives.Options o) {
        return Derivatives.gradient(f, xs, o);
    }

    /** The Hessian at each column of xs, an N x K array: the K points of N numbers. */
    public static List<Derivatives.Result> hessianEach(ToDoubleFunction<double[]> f, double[][] xs, Derivatives.Options o) {
        return Derivatives.hessian(f, xs, o);
    }

    /** The second derivative of every f_i along its own x_i, f working element by element, in one sweep. */
    public static Derivatives.Result secondDerivatives(Function<double[], double[]> f, double[] x, Derivatives.Options o) {
        return Derivatives.secondDerivatives(f, x, o);
    }

    public static Derivatives.Propagated propagate(Function<double[], double[]> f, double[] x, double[][] cov) {
        return Derivatives.propagate(f, x, cov, null);
    }

    /** First order at each column of xs, an N x K array, with one covariance for all or one for each. */
    public static List<Derivatives.Propagated> propagateEach(Function<double[], double[]> f, double[][] xs, List<double[][]> covs) {
        return Derivatives.propagateEach(f, xs, covs, null);
    }

    public static Derivatives.Propagated propagateSecondOrder(Function<double[], double[]> f, double[] x, double[][] cov) {
        return Derivatives.propagateSecondOrder(f, x, cov, null);
    }

    public static Derivatives.MonteCarlo propagateMc(Function<double[], double[]> f, double[] x, double[][] cov, int n, long seed) {
        return Derivatives.propagateMonteCarlo(f, x, cov, n, seed);
    }

    /* ================================================================== */
    /* Descriptive statistics                                              */
    /* ================================================================== */

    private static double[] ones(int n) {
        final double[] w = new double[n];
        Arrays.fill(w, 1);
        return w;
    }

    private static void check(double[] x, double[] w) {
        if (x == null || x.length == 0) throw new IllegalArgumentException("no values");
        if (w != null && w.length != x.length) throw new IllegalArgumentException("one weight per value");
    }

    /** The effective number of entries of weights: (Σw)² / Σw². */
    public static double nEff(double[] w) {
        double s = 0;
        double s2 = 0;
        for (double v : w) {
            s += v;
            s2 += v * v;
        }
        return s2 > 0 ? s * s / s2 : 0;
    }

    private static double sum(double[] w) {
        double s = 0;
        for (double v : w) s += v;
        return s;
    }

    private static double weightedMean(double[] x, double[] w) {
        double sw = 0;
        double swx = 0;
        for (int i = 0; i < x.length; i++) {
            sw += w[i];
            swx += w[i] * x[i];
        }
        return swx / sw;
    }

    /** The central moment of order k, Σw (x - m)^k / Σw. */
    private static double moment(double[] x, double[] w, double m, int k) {
        double sw = 0;
        double s = 0;
        for (int i = 0; i < x.length; i++) {
            final double d = x[i] - m;
            double p = 1;
            for (int j = 0; j < k; j++) p *= d;
            sw += w[i];
            s += w[i] * p;
        }
        return s / sw;
    }

    /** The mean and its error (the standard deviation over the root of the effective entries). */
    public static Value mean(double[] x, double[] w) {
        check(x, w);
        final double[] ww = w == null ? ones(x.length) : w;
        final double ne = nEff(ww);
        final double m = weightedMean(x, ww);
        final double var = moment(x, ww, m, 2) * (ne > 1 ? ne / (ne - 1) : Double.NaN);
        return new Value(m, Math.sqrt(var / ne));
    }

    public static Value mean(double[] x) {
        return mean(x, null);
    }

    /** The unbiased variance and its error (from the fourth moment, for any distribution). */
    public static Value variance(double[] x, double[] w) {
        check(x, w);
        final double[] ww = w == null ? ones(x.length) : w;
        final double ne = nEff(ww);
        final double m = weightedMean(x, ww);
        final double m2 = moment(x, ww, m, 2);
        final double m4 = moment(x, ww, m, 4);
        if (!(ne > 1)) return new Value(Double.NaN, Double.NaN);
        final double var = m2 * ne / (ne - 1);
        double v2 = m4 / ne - var * var * (ne - 3) / (ne * (ne - 1));
        if (!(v2 > 0)) v2 = 2 * var * var / (ne - 1);
        return new Value(var, Math.sqrt(v2));
    }

    public static Value variance(double[] x) {
        return variance(x, null);
    }

    /** The standard deviation and its error. */
    public static Value std(double[] x, double[] w) {
        final Value v = variance(x, w);
        final double s = Math.sqrt(v.value);
        return new Value(s, s > 0 ? v.error / (2 * s) : 0);
    }

    public static Value std(double[] x) {
        return std(x, null);
    }

    /** The root mean square, sqrt(Σw x² / Σw), and its error. */
    public static Value rms(double[] x, double[] w) {
        check(x, w);
        final double[] ww = w == null ? ones(x.length) : w;
        final double ne = nEff(ww);
        final double[] x2 = new double[x.length];
        for (int i = 0; i < x.length; i++) x2[i] = x[i] * x[i];
        final double m2 = weightedMean(x2, ww);
        final double r = Math.sqrt(m2);
        final double v = moment(x2, ww, m2, 2) * (ne > 1 ? ne / (ne - 1) : Double.NaN);
        return new Value(r, r > 0 ? Math.sqrt(v / ne) / (2 * r) : 0);
    }

    public static Value rms(double[] x) {
        return rms(x, null);
    }

    /** The skewness, corrected for the sample's size, and its standard error. */
    public static Value skewness(double[] x, double[] w) {
        check(x, w);
        final double[] ww = w == null ? ones(x.length) : w;
        final double n = nEff(ww);
        final double m = weightedMean(x, ww);
        final double m2 = moment(x, ww, m, 2);
        final double m3 = moment(x, ww, m, 3);
        final double g1 = m3 / Math.pow(m2, 1.5);
        final double value = n > 2 ? g1 * Math.sqrt(n * (n - 1)) / (n - 2) : Double.NaN;
        final double se = n > 2 ? Math.sqrt(6 * n * (n - 1) / ((n - 2) * (n + 1) * (n + 3))) : Double.NaN;
        return new Value(value, se);
    }

    public static Value skewness(double[] x) {
        return skewness(x, null);
    }

    /** The excess kurtosis, corrected for the sample's size, and its standard error. */
    public static Value kurtosis(double[] x, double[] w) {
        check(x, w);
        final double[] ww = w == null ? ones(x.length) : w;
        final double n = nEff(ww);
        final double m = weightedMean(x, ww);
        final double m2 = moment(x, ww, m, 2);
        final double m4 = moment(x, ww, m, 4);
        final double g2 = m4 / (m2 * m2) - 3;
        final double value = n > 3 ? ((n + 1) * g2 + 6) * (n - 1) / ((n - 2) * (n - 3)) : Double.NaN;
        final double ses = n > 2 ? Math.sqrt(6 * n * (n - 1) / ((n - 2) * (n + 1) * (n + 3))) : Double.NaN;
        final double se = n > 3 ? 2 * ses * Math.sqrt((n * n - 1) / ((n - 3) * (n + 5))) : Double.NaN;
        return new Value(value, se);
    }

    public static Value kurtosis(double[] x) {
        return kurtosis(x, null);
    }

    /** The q-quantile of sorted values, interpolated between order statistics (h = (n - 1) q). */
    public static double quantileSorted(double[] s, double q) {
        if (s.length == 0) return Double.NaN;
        if (s.length == 1) return s[0];
        final double h = (s.length - 1) * Math.min(1, Math.max(0, q));
        final int lo = (int) Math.floor(h);
        if (lo + 1 >= s.length) return s[s.length - 1];
        return s[lo] + (h - lo) * (s[lo + 1] - s[lo]);
    }

    private static double[] sorted(double[] x) {
        final double[] s = x.clone();
        Arrays.sort(s);
        return s;
    }

    /** The q-quantile; with weights, the weighted distribution interpolated at the middle of each weight. */
    public static double quantile(double[] x, double q, double[] w) {
        check(x, w);
        if (w == null) return quantileSorted(sorted(x), q);
        final Integer[] idx = new Integer[x.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble(i -> x[i]));
        final double total = sum(w);
        double c = 0;
        double prevP = Double.NaN;
        double prevX = Double.NaN;
        for (int k = 0; k < idx.length; k++) {
            final int i = idx[k];
            final double p = (c + 0.5 * w[i]) / total;
            c += w[i];
            if (p >= q) {
                if (Double.isNaN(prevP)) return x[i];
                return prevX + (q - prevP) / (p - prevP) * (x[i] - prevX);
            }
            prevP = p;
            prevX = x[i];
        }
        return prevX;
    }

    public static double quantile(double[] x, double q) {
        return quantile(x, q, null);
    }

    /** The median and its error (sqrt(π/2) σ / sqrt(n), the median's spread for a normal sample). */
    public static Value median(double[] x, double[] w) {
        final double m = quantile(x, 0.5, w);
        final Value s = std(x, w);
        final double ne = w == null ? x.length : nEff(w);
        return new Value(m, 1.2533141373155003 * s.value / Math.sqrt(ne));
    }

    public static Value median(double[] x) {
        return median(x, null);
    }

    /** A distribution-free interval of the q-quantile: two order statistics that hold it with probability cl. */
    public static Interval quantileInterval(double[] x, double q, double cl) {
        final double[] s = sorted(x);
        final int n = s.length;
        final double a = 0.5 * (1 - cl);
        // l: the largest with P(K <= l - 1) <= a; u: the smallest with P(K <= u - 1) >= 1 - a (K ~ Bin(n, q))
        int guess = (int) Math.floor(n * q - Special.normIsf(a) * Math.sqrt(n * q * (1 - q)));
        int l = Math.max(1, Math.min(n, guess));
        while (l > 1 && Special.binomCdf(l - 1, n, q) > a) l--;
        while (l < n && Special.binomCdf(l, n, q) <= a) l++;
        guess = (int) Math.ceil(n * q + Special.normIsf(a) * Math.sqrt(n * q * (1 - q)));
        int u = Math.max(1, Math.min(n, guess));
        while (u < n && Special.binomCdf(u - 1, n, q) < 1 - a) u++;
        while (u > 1 && Special.binomCdf(u - 2, n, q) >= 1 - a) u--;
        final double lo = Special.binomCdf(l - 1, n, q) <= a ? s[l - 1] : Double.NEGATIVE_INFINITY;
        final double hi = Special.binomCdf(u - 1, n, q) >= 1 - a ? s[u - 1] : Double.POSITIVE_INFINITY;
        return new Interval(lo, hi);
    }

    /** The interquartile range. */
    public static double iqr(double[] x) {
        final double[] s = sorted(x);
        return quantileSorted(s, 0.75) - quantileSorted(s, 0.25);
    }

    /** The median absolute deviation, scaled to estimate σ for a normal sample. */
    public static double mad(double[] x) {
        final double[] s = sorted(x);
        final double m = quantileSorted(s, 0.5);
        final double[] d = new double[s.length];
        for (int i = 0; i < s.length; i++) d[i] = Math.abs(s[i] - m);
        Arrays.sort(d);
        return 1.482602218505602 * quantileSorted(d, 0.5);
    }

    /** The mean of the values left once a fraction is cut from each end, with its error (winsorized variance). */
    public static Value trimmedMean(double[] x, double fraction) {
        if (!(fraction >= 0 && fraction < 0.5)) throw new IllegalArgumentException("the fraction cut from each end is in [0, 0.5)");
        final double[] s = sorted(x);
        final int n = s.length;
        final int g = (int) Math.floor(fraction * n);
        double sum = 0;
        for (int i = g; i < n - g; i++) sum += s[i];
        final double m = sum / (n - 2 * g);
        final double[] wz = s.clone();
        for (int i = 0; i < g; i++) {
            wz[i] = s[g];
            wz[n - 1 - i] = s[n - 1 - g];
        }
        double mw = 0;
        for (double v : wz) mw += v;
        mw /= n;
        double ss = 0;
        for (double v : wz) ss += (v - mw) * (v - mw);
        final double sw = Math.sqrt(ss / (n - 1));
        final double gamma = (double) g / n;
        return new Value(m, sw / ((1 - 2 * gamma) * Math.sqrt(n)));
    }

    /** Half the width of the smallest interval holding a fraction of the values (σ for a normal sample at 68.27 %). */
    public static Width sigmaEff(double[] x, double fraction) {
        final double[] s = sorted(x);
        final int n = s.length;
        final int k = Math.max(1, (int) Math.ceil(fraction * n));
        if (k >= n) return new Width(0.5 * (s[n - 1] - s[0]), s[0], s[n - 1]);
        int best = 0;
        double w = Double.POSITIVE_INFINITY;
        for (int i = 0; i + k - 1 < n; i++) {
            final double d = s[i + k - 1] - s[i];
            if (d < w) {
                w = d;
                best = i;
            }
        }
        return new Width(0.5 * w, s[best], s[best + k - 1]);
    }

    /** The standard deviation of the values in the smallest interval holding a fraction of them (an RMS90 at 0.9). */
    public static double rmsCentral(double[] x, double fraction) {
        final Width w = sigmaEff(x, fraction);
        final List<Double> in = new ArrayList<>();
        for (double v : x) if (v >= w.lo && v <= w.hi) in.add(v);
        final double[] a = new double[in.size()];
        for (int i = 0; i < a.length; i++) a[i] = in.get(i);
        if (a.length < 2) return 0;
        final double m = weightedMean(a, ones(a.length));
        return Math.sqrt(moment(a, ones(a.length), m, 2));
    }

    /** The unbiased covariance of two samples. */
    public static double covariance(double[] x, double[] y) {
        if (x.length != y.length || x.length < 2) throw new IllegalArgumentException("two samples of the same size, at least 2");
        final double mx = weightedMean(x, ones(x.length));
        final double my = weightedMean(y, ones(y.length));
        double s = 0;
        for (int i = 0; i < x.length; i++) s += (x[i] - mx) * (y[i] - my);
        return s / (x.length - 1);
    }

    /** Pearson's correlation, its error, its interval at cl (Fisher's z) and the p-value of no correlation. */
    public static Correlation correlation(double[] x, double[] y, double cl) {
        if (x.length != y.length || x.length < 3) throw new IllegalArgumentException("two samples of the same size, at least 3");
        final int n = x.length;
        final double mx = weightedMean(x, ones(n));
        final double my = weightedMean(y, ones(n));
        double sxy = 0;
        double sxx = 0;
        double syy = 0;
        for (int i = 0; i < n; i++) {
            sxy += (x[i] - mx) * (y[i] - my);
            sxx += (x[i] - mx) * (x[i] - mx);
            syy += (y[i] - my) * (y[i] - my);
        }
        final double r = sxx > 0 && syy > 0 ? sxy / Math.sqrt(sxx * syy) : Double.NaN;
        return correlationOf(r, n, cl, 1.0);
    }

    private static Correlation correlationOf(double r, int n, double cl, double seScale) {
        final double err = n > 2 ? Math.sqrt(Math.max(0, 1 - r * r) / (n - 2)) : Double.NaN;
        double lo = Double.NaN;
        double hi = Double.NaN;
        if (n > 3 && Math.abs(r) < 1) {
            final double z = 0.5 * Math.log((1 + r) / (1 - r));
            final double se = seScale / Math.sqrt(n - 3);
            final double k = zOf(cl);
            lo = Math.tanh(z - k * se);
            hi = Math.tanh(z + k * se);
        } else if (Math.abs(r) == 1) {
            lo = r;
            hi = r;
        }
        double p = Double.NaN;
        if (n > 2) {
            if (Math.abs(r) >= 1) {
                p = 0;
            } else {
                final double t = r * Math.sqrt((n - 2) / (1 - r * r));
                p = 2 * Special.tCdf(-Math.abs(t), n - 2);
            }
        }
        return new Correlation(r, err, lo, hi, p);
    }

    /** The ranks of values, ties given their average rank (1-based). */
    static double[] ranks(double[] x) {
        final Integer[] idx = new Integer[x.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble(i -> x[i]));
        final double[] r = new double[x.length];
        int i = 0;
        while (i < idx.length) {
            int j = i;
            while (j + 1 < idx.length && x[idx[j + 1]] == x[idx[i]]) j++;
            final double rank = 0.5 * (i + j) + 1;
            for (int k = i; k <= j; k++) r[idx[k]] = rank;
            i = j + 1;
        }
        return r;
    }

    /** Spearman's rank correlation, its interval and p-value. */
    public static Correlation spearman(double[] x, double[] y, double cl) {
        if (x.length != y.length || x.length < 3) throw new IllegalArgumentException("two samples of the same size, at least 3");
        final Correlation c = correlation(ranks(x), ranks(y), cl);
        return correlationOf(c.r, x.length, cl, 1.0300487);
    }

    /** All the descriptive statistics of a sample at once. */
    public static Description describe(double[] x, double[] w) {
        check(x, w);
        final double[] ww = w == null ? ones(x.length) : w;
        final double[] s = sorted(x);
        final Value mean = mean(x, w);
        final Value std = std(x, w);
        return new Description(x.length, sum(ww), nEff(ww), mean, std, rms(x, w).value, skewness(x, w), kurtosis(x, w),
            s[0], s[s.length - 1], median(x, w), quantile(x, 0.15865525393145707, w), quantile(x, 0.8413447460685429, w),
            iqr(x), mad(x), sigmaEff(x, ONE_SIGMA));
    }

    /* ================================================================== */
    /* Histograms and binning                                              */
    /* ================================================================== */

    private static void checkHist(double[] edges, double[] counts) {
        if (edges.length != counts.length + 1) throw new IllegalArgumentException("n bins need n + 1 edges");
    }

    private static double centre(double[] edges, int i) {
        return 0.5 * (edges[i] + edges[i + 1]);
    }

    private static double histNEff(double[] counts, double[] errors) {
        double s = 0;
        double s2 = 0;
        for (int i = 0; i < counts.length; i++) {
            s += counts[i];
            s2 += errors == null ? Math.abs(counts[i]) : errors[i] * errors[i];
        }
        return s2 > 0 ? s * s / s2 : 0;
    }

    /** A histogram's mean and its error, from the bin centres (as ROOT's TH1::GetMean and GetMeanError). */
    public static Value histMean(double[] edges, double[] counts, double[] errors) {
        checkHist(edges, counts);
        double s = 0;
        double sx = 0;
        for (int i = 0; i < counts.length; i++) {
            s += counts[i];
            sx += counts[i] * centre(edges, i);
        }
        final double m = sx / s;
        double v = 0;
        for (int i = 0; i < counts.length; i++) {
            final double d = centre(edges, i) - m;
            v += counts[i] * d * d;
        }
        v /= s;
        return new Value(m, Math.sqrt(v / histNEff(counts, errors)));
    }

    /** A histogram's standard deviation and its error (as TH1::GetStdDev and GetStdDevError). */
    public static Value histStd(double[] edges, double[] counts, double[] errors) {
        checkHist(edges, counts);
        final Value m = histMean(edges, counts, errors);
        double s = 0;
        double v = 0;
        for (int i = 0; i < counts.length; i++) {
            final double d = centre(edges, i) - m.value;
            s += counts[i];
            v += counts[i] * d * d;
        }
        final double sd = Math.sqrt(v / s);
        return new Value(sd, sd / Math.sqrt(2 * histNEff(counts, errors)));
    }

    /** The sum of the contents and its error (the root of the sum of the squared errors, or of the contents). */
    public static Value histIntegral(double[] counts, double[] errors) {
        double s = 0;
        double e2 = 0;
        for (int i = 0; i < counts.length; i++) {
            s += counts[i];
            e2 += errors == null ? Math.abs(counts[i]) : errors[i] * errors[i];
        }
        return new Value(s, Math.sqrt(e2));
    }

    /** The q-quantile of a histogram, the contents spread evenly in each bin. */
    public static double histQuantile(double[] edges, double[] counts, double q) {
        checkHist(edges, counts);
        double total = 0;
        for (double c : counts) total += Math.max(0, c);
        if (!(total > 0)) return Double.NaN;
        final double target = q * total;
        double cum = 0;
        for (int i = 0; i < counts.length; i++) {
            final double c = Math.max(0, counts[i]);
            if (c > 0 && cum + c >= target) {
                return edges[i] + (edges[i + 1] - edges[i]) * (target - cum) / c;
            }
            cum += c;
        }
        return edges[edges.length - 1];
    }

    public static double histMedian(double[] edges, double[] counts) {
        return histQuantile(edges, counts, 0.5);
    }

    /** The most probable value: the fullest bin's centre, moved by the parabola through it and its neighbours. */
    public static double histMode(double[] edges, double[] counts) {
        checkHist(edges, counts);
        int k = 0;
        for (int i = 1; i < counts.length; i++) if (counts[i] > counts[k]) k = i;
        final double c = centre(edges, k);
        if (k == 0 || k == counts.length - 1) return c;
        final double a = counts[k - 1];
        final double b = counts[k];
        final double d = counts[k + 1];
        final double den = a - 2 * b + d;
        if (!(den < 0)) return c;
        final double shift = 0.5 * (a - d) / den;
        return c + shift * (edges[k + 1] - edges[k]);
    }

    /** The full width at half maximum, the half-maximum crossings found between bin centres. */
    public static Width histFwhm(double[] edges, double[] counts) {
        checkHist(edges, counts);
        int k = 0;
        for (int i = 1; i < counts.length; i++) if (counts[i] > counts[k]) k = i;
        final double half = 0.5 * counts[k];
        double lo = edges[0];
        for (int i = k; i > 0; i--) {
            if (counts[i - 1] < half) {
                final double x0 = centre(edges, i - 1);
                final double x1 = centre(edges, i);
                lo = x0 + (half - counts[i - 1]) / (counts[i] - counts[i - 1]) * (x1 - x0);
                break;
            }
        }
        double hi = edges[edges.length - 1];
        for (int i = k; i < counts.length - 1; i++) {
            if (counts[i + 1] < half) {
                final double x0 = centre(edges, i);
                final double x1 = centre(edges, i + 1);
                hi = x0 + (counts[i] - half) / (counts[i] - counts[i + 1]) * (x1 - x0);
                break;
            }
        }
        return new Width(hi - lo, lo, hi);
    }

    /** Half the width of the smallest interval holding a fraction of a histogram's contents. */
    public static Width histSigmaEff(double[] edges, double[] counts, double fraction) {
        checkHist(edges, counts);
        final int n = counts.length;
        final double[] cdf = new double[n + 1];
        for (int i = 0; i < n; i++) cdf[i + 1] = cdf[i] + Math.max(0, counts[i]);
        final double total = cdf[n];
        if (!(total > 0)) return new Width(Double.NaN, Double.NaN, Double.NaN);
        for (int i = 0; i <= n; i++) cdf[i] /= total;
        final List<Double> starts = new ArrayList<>();
        for (int i = 0; i <= n; i++) {
            if (cdf[i] <= 1 - fraction) starts.add(cdf[i]);
            final double p = cdf[i] - fraction;
            if (p >= 0) starts.add(p);
        }
        double best = Double.POSITIVE_INFINITY;
        double blo = Double.NaN;
        double bhi = Double.NaN;
        for (double p : starts) {
            final double a = inverseCdf(edges, cdf, p);
            final double b = inverseCdf(edges, cdf, Math.min(1, p + fraction));
            if (b - a < best) {
                best = b - a;
                blo = a;
                bhi = b;
            }
        }
        return new Width(0.5 * best, blo, bhi);
    }

    private static double inverseCdf(double[] edges, double[] cdf, double p) {
        final int n = cdf.length - 1;
        for (int i = 0; i < n; i++) {
            if (cdf[i + 1] >= p && cdf[i + 1] > cdf[i]) {
                if (p <= cdf[i]) return edges[i];
                return edges[i] + (edges[i + 1] - edges[i]) * (p - cdf[i]) / (cdf[i + 1] - cdf[i]);
            }
        }
        return edges[n];
    }

    /**
     * The errors of each bin, below and above its content: "sqrt" (√n both ways), "garwood" (the exact central
     * Poisson interval at cl) or "bayes" (the central interval of the posterior with a flat prior).
     */
    public static double[][] binErrors(double[] counts, String method, double cl) {
        final double[][] e = new double[2][counts.length];
        for (int i = 0; i < counts.length; i++) {
            final double n = counts[i];
            if ("sqrt".equals(method)) {
                e[0][i] = Math.sqrt(Math.abs(n));
                e[1][i] = e[0][i];
            } else {
                final Interval iv = poissonInterval(Math.max(0, Math.rint(n)), cl, method);
                e[0][i] = n - iv.lo;
                e[1][i] = iv.hi - n;
            }
        }
        return e;
    }

    /**
     * The width of a bin by a rule: "sturges", "sqrt", "rice", "scott", "fd" (Freedman-Diaconis) or "doane".
     */
    public static double binWidth(double[] x, String rule) {
        final double[] s = sorted(x);
        final int n = s.length;
        final double range = s[n - 1] - s[0];
        switch (rule == null ? "fd" : rule.toLowerCase(Locale.ROOT)) {
            case "sturges":
                return range / (Math.log(n) / Math.log(2) + 1);
            case "sqrt":
                return range / Math.sqrt(n);
            case "rice":
                return range / (2 * Special.cbrt(n));
            case "scott":
                return Special.cbrt(24 * Math.sqrt(Math.PI) / n) * std(x).value;
            case "doane": {
                if (n <= 2) return range;
                final double g1 = Math.abs(skewnessBiased(x));
                final double sg1 = Math.sqrt(6.0 * (n - 2) / ((n + 1.0) * (n + 3)));
                return range / (1 + Math.log(n) / Math.log(2) + Math.log(1 + g1 / sg1) / Math.log(2));
            }
            case "fd":
            case "freedman-diaconis":
            case "freedman_diaconis":
                return 2 * (quantileSorted(s, 0.75) - quantileSorted(s, 0.25)) / Special.cbrt(n);
            default:
                throw new IllegalArgumentException("unknown rule " + rule + " (sturges, sqrt, rice, scott, fd, doane)");
        }
    }

    private static double skewnessBiased(double[] x) {
        final double[] w = ones(x.length);
        final double m = weightedMean(x, w);
        return moment(x, w, m, 3) / Math.pow(moment(x, w, m, 2), 1.5);
    }

    /** How many bins a rule gives the range of the values. */
    public static int binCount(double[] x, String rule) {
        final double w = binWidth(x, rule);
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (double v : x) {
            lo = Math.min(lo, v);
            hi = Math.max(hi, v);
        }
        return w > 0 ? Math.max(1, (int) Math.ceil((hi - lo) / w)) : 1;
    }

    /**
     * Bayesian blocks of events (the edges of the optimal piecewise-constant histogram): t the times or values,
     * weights optional, p0 the false-alarm probability of a change point.
     */
    public static double[] bayesianBlocks(double[] t, double[] weights, double p0) {
        check(t, weights);
        final Integer[] idx = new Integer[t.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble(i -> t[i]));
        // unique values, their weights summed
        final List<Double> xs = new ArrayList<>();
        final List<Double> ws = new ArrayList<>();
        for (int k = 0; k < idx.length; k++) {
            final double v = t[idx[k]];
            final double w = weights == null ? 1 : weights[idx[k]];
            if (!xs.isEmpty() && xs.get(xs.size() - 1) == v) {
                ws.set(ws.size() - 1, ws.get(ws.size() - 1) + w);
            } else {
                xs.add(v);
                ws.add(w);
            }
        }
        final int n = xs.size();
        if (n == 1) return new double[]{xs.get(0), xs.get(0)};
        final double[] edges = new double[n + 1];
        edges[0] = xs.get(0);
        for (int i = 1; i < n; i++) edges[i] = 0.5 * (xs.get(i - 1) + xs.get(i));
        edges[n] = xs.get(n - 1);
        final double[] blockLength = new double[n + 1];
        for (int i = 0; i <= n; i++) blockLength[i] = edges[n] - edges[i];
        final double ncp = 4 - Math.log(73.53 * p0 * Math.pow(n, -0.478));
        final double[] best = new double[n];
        final int[] last = new int[n];
        for (int r = 0; r < n; r++) {
            double count = 0;
            double top = Double.NEGATIVE_INFINITY;
            int arg = 0;
            for (int i = r; i >= 0; i--) {
                count += ws.get(i);
                final double width = blockLength[i] - blockLength[r + 1];
                final double fit = width > 0 && count > 0 ? count * (Math.log(count) - Math.log(width)) : (count > 0 ? Double.POSITIVE_INFINITY : 0);
                final double a = fit - ncp + (i > 0 ? best[i - 1] : 0);
                if (a >= top) {
                    top = a;
                    arg = i;
                }
            }
            best[r] = top;
            last[r] = arg;
        }
        return backtrack(edges, last, n);
    }

    private static double[] backtrack(double[] edges, int[] last, int n) {
        final List<Integer> cps = new ArrayList<>();
        int ind = n;
        while (ind > 0) {
            cps.add(ind);
            ind = last[ind - 1];
        }
        cps.add(0);
        final double[] out = new double[cps.size()];
        for (int k = 0; k < out.length; k++) out[k] = edges[cps.get(cps.size() - 1 - k)];
        return out;
    }

    /** Bayesian blocks of point measurements y(x) ± sigma: the edges in x of the piecewise-constant fit. */
    public static double[] bayesianBlocksMeasures(double[] x, double[] y, double[] sigma) {
        final int n = x.length;
        if (y.length != n || sigma.length != n) throw new IllegalArgumentException("x, y and sigma of the same length");
        final Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble(i -> x[i]));
        final double[] edges = new double[n + 1];
        edges[0] = x[idx[0]];
        for (int i = 1; i < n; i++) edges[i] = 0.5 * (x[idx[i - 1]] + x[idx[i]]);
        edges[n] = x[idx[n - 1]];
        final double ncp = 1.32 + 0.577 * Math.log10(n);
        final double[] best = new double[n];
        final int[] last = new int[n];
        for (int r = 0; r < n; r++) {
            double a = 0;
            double b = 0;
            double top = Double.NEGATIVE_INFINITY;
            int arg = 0;
            for (int i = r; i >= 0; i--) {
                final int k = idx[i];
                final double w = 1 / (sigma[k] * sigma[k]);
                a += 0.5 * w;
                b -= y[k] * w;
                final double v = b * b / (4 * a) - ncp + (i > 0 ? best[i - 1] : 0);
                if (v >= top) {
                    top = v;
                    arg = i;
                }
            }
            best[r] = top;
            last[r] = arg;
        }
        return backtrack(edges, last, n);
    }

    /** A Gaussian kernel's bandwidth: "scott" (1.06 σ n^-1/5) or "silverman" (0.9 min(σ, IQR/1.34) n^-1/5). */
    public static double kdeBandwidth(double[] x, String rule) {
        final double s = std(x).value;
        final double n = x.length;
        if ("silverman".equalsIgnoreCase(rule)) {
            final double spread = Math.min(s, iqr(x) / 1.349);
            return 0.9 * (spread > 0 ? spread : s) * Math.pow(n, -0.2);
        }
        return 1.0592238410488122 * s * Math.pow(n, -0.2);
    }

    /** The Gaussian kernel density estimate of the values at the points. */
    public static double[] kde(double[] x, double[] points, double bandwidth) {
        final double[] out = new double[points.length];
        final double norm = 1 / (x.length * bandwidth * Special.SQRT2PI);
        for (int p = 0; p < points.length; p++) {
            double s = 0;
            for (double v : x) {
                final double u = (points[p] - v) / bandwidth;
                s += Math.exp(-0.5 * u * u);
            }
            out[p] = s * norm;
        }
        return out;
    }

    public static double[] kde(double[] x, double[] points) {
        return kde(x, points, kdeBandwidth(x, "scott"));
    }

    /** a / b with uncorrelated errors. */
    public static Value ratio(double a, double ea, double b, double eb) {
        final double r = a / b;
        final double e = Math.sqrt(ea * ea / (b * b) + a * a * eb * eb / (b * b * b * b));
        return new Value(r, e);
    }

    /** (a - b) / (a + b) with uncorrelated errors. */
    public static Value asymmetry(double a, double ea, double b, double eb) {
        final double s = a + b;
        final double v = (a - b) / s;
        final double e = 2 / (s * s) * Math.sqrt(b * b * ea * ea + a * a * eb * eb);
        return new Value(v, e);
    }

    /** (a - b) / (a + b) of two Poisson counts. */
    public static Value asymmetryCounts(double a, double b) {
        return asymmetry(a, Math.sqrt(a), b, Math.sqrt(b));
    }

    /** The ratio of two Poisson means from their counts n1 / n2, with its exact interval at cl. */
    public static Estimate ratioCounts(double n1, double n2, double cl) {
        final Estimate p = efficiency(n1, n1 + n2, cl, "clopper_pearson");
        final double lo = p.lo / (1 - p.lo);
        final double hi = p.hi >= 1 ? Double.POSITIVE_INFINITY : p.hi / (1 - p.hi);
        return new Estimate(n1 / n2, lo, hi);
    }

    /* ================================================================== */
    /* Counting: intervals and limits                                      */
    /* ================================================================== */

    /**
     * The interval of a Poisson mean from a count n at cl: "garwood" (exact, central; the default), "sqrt" (n ± √n),
     * "score" (n + z²/2 ± z sqrt(n + z²/4)), "bayes" (central, flat prior), "bayes_hpd" (shortest, flat prior) or
     * "feldman_cousins" (no background).
     */
    public static Interval poissonInterval(double n, double cl, String method) {
        if (n < 0) throw new IllegalArgumentException("a count is >= 0");
        final double a = 1 - cl;
        switch (method == null ? "garwood" : method.toLowerCase(Locale.ROOT)) {
            case "garwood":
            case "exact":
            case "neyman":
                return new Interval(n == 0 ? 0 : 0.5 * Special.chi2Ppf(0.5 * a, 2 * n), 0.5 * Special.chi2Isf(0.5 * a, 2 * n + 2));
            case "sqrt":
            case "normal": {
                final double e = zOf(cl) * Math.sqrt(n);
                return new Interval(Math.max(0, n - e), n + e);
            }
            case "score":
            case "pearson": {
                final double z = zOf(cl);
                final double c = n + 0.5 * z * z;
                final double d = z * Math.sqrt(n + 0.25 * z * z);
                return new Interval(Math.max(0, c - d), c + d);
            }
            case "bayes":
                return new Interval(Special.gammaPInv(n + 1, 0.5 * a), Special.gammaQInv(n + 1, 0.5 * a));
            case "bayes_hpd":
            case "hpd":
                if (n == 0) return new Interval(0, -Math.log(a));
                return hpd(v -> Special.gammaP(n + 1, v), p -> Special.gammaPInv(n + 1, p), v -> n * Math.log(v) - v, 0, n, cl);
            case "feldman_cousins":
            case "fc":
                return feldmanCousins(n, 0, cl);
            default:
                throw new IllegalArgumentException("unknown method " + method + " (garwood, sqrt, score, bayes, bayes_hpd, feldman_cousins)");
        }
    }

    public static Interval poissonInterval(double n, double cl) {
        return poissonInterval(n, cl, "garwood");
    }

    /**
     * The shortest interval of a unimodal posterior holding cl: equal density at both ends. cdf and its inverse,
     * the log density up to a constant, the lower end of the support and the mode.
     */
    static Interval hpd(DoubleUnaryOperator cdf, DoubleUnaryOperator icdf, DoubleUnaryOperator logPdf, double lower, double mode, double cl) {
        double lo = lower;
        double hi = icdf.applyAsDouble(1 - cl);
        hi = Math.min(hi, mode);
        // g(l) = log f(u(l)) - log f(l), positive near the lower end, negative near the upper one
        for (int it = 0; it < 200; it++) {
            final double l = 0.5 * (lo + hi);
            final double u = icdf.applyAsDouble(Math.min(1, cdf.applyAsDouble(l) + cl));
            final double g = logPdf.applyAsDouble(u) - logPdf.applyAsDouble(l);
            if (g > 0) lo = l;
            else hi = l;
            if (hi - lo <= 1e-15 * Math.max(1, Math.abs(hi))) break;
        }
        final double l = 0.5 * (lo + hi);
        return new Interval(l, icdf.applyAsDouble(Math.min(1, cdf.applyAsDouble(l) + cl)));
    }

    /** ln of P(n | lam) / P(n | best), best = max(n, b): the Feldman-Cousins ordering of the counts. */
    private static double fcRank(double n, double lam, double b) {
        final double best = Math.max(n, b);
        if (n == 0) return -lam + best;
        if (best == 0) return Double.NEGATIVE_INFINITY;
        return n * Math.log(lam / best) - lam + best;
    }

    /** The counts accepted at mu: an interval grown from the best-ranked count until it holds cl. */
    private static int[] fcAcceptance(double mu, double b, double cl) {
        final double lam = mu + b;
        int peak = (int) Math.floor(Math.max(lam, b));
        // the rank is highest at max(lam, b) and falls on both sides; the first count of the highest rank
        while (peak > 0 && fcRank(peak - 1, lam, b) >= fcRank(peak, lam, b)) peak--;
        while (fcRank(peak + 1, lam, b) > fcRank(peak, lam, b)) peak++;
        int lo = peak;
        int hi = peak;
        double sum = Special.poissonPmf(peak, lam);
        int guard = 0;
        while (sum < cl && guard++ < 10_000_000) {
            final double rl = lo > 0 ? fcRank(lo - 1, lam, b) : Double.NEGATIVE_INFINITY;
            final double rr = fcRank(hi + 1, lam, b);
            if (rl >= rr) {
                lo--;
                sum += Special.poissonPmf(lo, lam);
            } else {
                hi++;
                sum += Special.poissonPmf(hi, lam);
            }
        }
        return new int[]{lo, hi};
    }

    /** The Feldman-Cousins unified interval of a signal mean s >= 0 from a count n over a known background b. */
    public static Interval feldmanCousins(double n, double b, double cl) {
        final double root = Math.sqrt(n + 1);
        final double from = Math.max(0, n - b - 8 * root - 5);
        double to = Math.max(n - b, 0) + 8 * root + 10;
        final java.util.function.DoublePredicate accepted = mu -> {
            final int[] a = fcAcceptance(mu, b, cl);
            return a[0] <= n && n <= a[1];
        };
        return beltInterval(accepted, from, to, 2000, 0, Double.POSITIVE_INFINITY);
    }

    /**
     * The values of a parameter whose acceptance holds the observation, found on a grid and refined at both ends by
     * bisection; the grid is widened where its ends are still accepted.
     */
    private static Interval beltInterval(java.util.function.DoublePredicate accepted, double from, double to, int steps,
                                         double floor, double ceiling) {
        int first = -1;
        int last = -1;
        double step = (to - from) / steps;
        for (int pass = 0; pass < 8; pass++) {
            first = -1;
            last = -1;
            for (int i = 0; i <= steps; i++) {
                final double mu = from + i * step;
                if (accepted.test(mu)) {
                    if (first < 0) first = i;
                    last = i;
                }
            }
            if (first < 0) return new Interval(Double.NaN, Double.NaN);
            boolean again = false;
            if (last == steps && to < ceiling) {
                to = Math.min(ceiling, from + 2 * (to - from));
                again = true;
            }
            if (first == 0 && from > floor) {
                from = Math.max(floor, from - (to - from));
                again = true;
            }
            if (!again) break;
            step = (to - from) / steps;
        }
        double lo;
        if (first == 0) {
            lo = from;
        } else {
            double a = from + (first - 1) * step;
            double c = from + first * step;
            for (int it = 0; it < 60; it++) {
                final double m = 0.5 * (a + c);
                if (accepted.test(m)) c = m;
                else a = m;
            }
            lo = c;
        }
        double hi;
        if (last == steps) {
            hi = from + last * step;
        } else {
            double a = from + last * step;
            double c = from + (last + 1) * step;
            for (int it = 0; it < 60; it++) {
                final double m = 0.5 * (a + c);
                if (accepted.test(m)) a = m;
                else c = m;
            }
            hi = a;
        }
        return new Interval(lo, hi);
    }

    /**
     * The upper limit on a signal mean from a count n over a known background b, at cl: "classical" (Neyman's,
     * which can fall below zero), "bayes" (flat prior on s >= 0), "cls" (the same number for one count) or
     * "feldman_cousins" (the upper end of the unified interval).
     */
    public static double upperLimit(double n, double b, double cl, String method) {
        switch (method == null ? "cls" : method.toLowerCase(Locale.ROOT)) {
            case "classical":
            case "neyman":
                return 0.5 * Special.chi2Isf(1 - cl, 2 * n + 2) - b;
            case "bayes":
            case "cls":
                return Special.gammaQInv(n + 1, (1 - cl) * Special.gammaQ(n + 1, b)) - b;
            case "feldman_cousins":
            case "fc":
                return feldmanCousins(n, b, cl).hi;
            default:
                throw new IllegalArgumentException("unknown method " + method + " (classical, bayes, cls, feldman_cousins)");
        }
    }

    /** CLs of a signal s for a count n over a background b: {CLs, CLs+b, CLb}. */
    public static Cls clsCounting(double n, double s, double b) {
        final double clsb = Special.poissonCdf(n, s + b);
        final double clb = Special.poissonCdf(n, b);
        return new Cls(clsb / clb, clsb, clb, null);
    }

    /** The expected upper limit with a background b alone: the limits of the counts at -2 .. +2 standard deviations. */
    public static Limit expectedUpperLimit(double b, double cl, String method) {
        final double[] e = new double[5];
        for (int k = -2; k <= 2; k++) {
            final double n = Special.poissonPpf(Special.normCdf(k), b);
            e[k + 2] = upperLimit(n, b, cl, method);
        }
        return new Limit(e[2], e);
    }

    /** The signal of a count over a background: n - b, with sqrt(n + σ_b²). */
    public static Value signalYield(double n, double b, double sigmaB) {
        return new Value(n - b, Math.sqrt(n + sigmaB * sigmaB));
    }

    /** n_on - α n_off, the background of the signal region scaled from a sideband. */
    public static Value sidebandSubtraction(double nOn, double nOff, double alpha, double sigmaAlpha) {
        return new Value(nOn - alpha * nOff, Math.sqrt(nOn + alpha * alpha * nOff + nOff * nOff * sigmaAlpha * sigmaAlpha));
    }

    /** The figure of merit of a selection for a search at a sigmas: ε / (a/2 + sqrt(B)). */
    public static double punzi(double efficiency, double b, double a) {
        return efficiency / (0.5 * a + Math.sqrt(b));
    }

    /* ================================================================== */
    /* Significance                                                        */
    /* ================================================================== */

    public static double zSqrtB(double s, double b) {
        return s / Math.sqrt(b);
    }

    public static double zSqrtSb(double s, double b) {
        return s / Math.sqrt(s + b);
    }

    /** The median discovery significance of a signal s over a background b (known, or with uncertainty σ_b). */
    public static double zAsimov(double s, double b, double sigmaB) {
        if (!(b > 0)) return Double.NaN;
        double q;
        if (!(sigmaB > 0)) {
            q = 2 * ((s + b) * Math.log1p(s / b) - s);
        } else {
            final double v = sigmaB * sigmaB;
            q = 2 * ((s + b) * Math.log((s + b) * (b + v) / (b * b + (s + b) * v)) - b * b / v * Math.log1p(v * s / (b * (b + v))));
        }
        return Math.copySign(Math.sqrt(Math.max(0, q)), s);
    }

    public static double zAsimov(double s, double b) {
        return zAsimov(s, b, 0);
    }

    /** The observed significance of n counts over a known background b: P(N >= n | b). */
    public static Significance zPoisson(double n, double b) {
        final double p = n <= 0 ? 1 : Special.gammaP(Math.floor(n), b);
        return new Significance(Special.normIsf(p), p);
    }

    /** The significance of an on/off measurement: n_on counts, n_off in a control region τ times larger. */
    public static Significance zBi(double nOn, double nOff, double tau) {
        final double p = nOn <= 0 ? 1 : Special.betaI(nOn, nOff + 1, 1 / (1 + tau));
        return new Significance(Special.normIsf(p), p);
    }

    /** Z_Bi of n_on counts over a background b known to ± σ_b (τ = b / σ_b², n_off = τ b). */
    public static Significance zBiUncertain(double nOn, double b, double sigmaB) {
        final double tau = b / (sigmaB * sigmaB);
        return zBi(nOn, tau * b, tau);
    }

    /** The on/off significance of n_on and n_off counts, α the ratio of on to off exposures. */
    public static double zLiMa(double nOn, double nOff, double alpha) {
        final double t = nOn + nOff;
        double s = 0;
        if (nOn > 0) s += nOn * Math.log((1 + alpha) / alpha * nOn / t);
        if (nOff > 0) s += nOff * Math.log((1 + alpha) * nOff / t);
        return Math.copySign(Math.sqrt(Math.max(0, 2 * s)), nOn - alpha * nOff);
    }

    /** The significance of a likelihood ratio: Δ(-2 ln L) with dof degrees of freedom (√Δ for one). */
    public static Significance zFromLlr(double delta2nll, double dof) {
        final double p = Special.chi2Sf(delta2nll, dof);
        return new Significance(Special.normIsf(0.5 * p), p);
    }

    /** The global p-value of the smallest local one among n independent trials: "sidak" or "bonferroni". */
    public static double globalPTrials(double p, double trials, String method) {
        if ("bonferroni".equalsIgnoreCase(method)) return Math.min(1, trials * p);
        return -Math.expm1(trials * Math.log1p(-p));
    }

    /**
     * The global significance of a local one in a scan, from the upcrossings counted at a lower level:
     * p_global = p_local + N(z_ref) exp(-(z_local² - z_ref²) / 2).
     */
    public static Significance globalPUpcrossings(double zLocal, double nRef, double zRef) {
        final double p = Math.min(1, Special.normSf(zLocal) + nRef * Math.exp(-0.5 * (zLocal * zLocal - zRef * zRef)));
        return new Significance(Special.normIsf(p), p);
    }

    /** Independent p-values combined by Fisher's method: -2 Σ ln p_i follows a chi-square of 2k degrees. */
    public static Significance combinePFisher(double[] ps) {
        double x = 0;
        for (double p : ps) x += -2 * Math.log(p);
        final double p = Special.chi2Sf(x, 2.0 * ps.length);
        return new Significance(Special.normIsf(p), p);
    }

    /** Independent significances combined by Stouffer's method, weights optional. */
    public static Significance combineZStouffer(double[] zs, double[] w) {
        double s = 0;
        double s2 = 0;
        for (int i = 0; i < zs.length; i++) {
            final double wi = w == null ? 1 : w[i];
            s += wi * zs[i];
            s2 += wi * wi;
        }
        final double z = s / Math.sqrt(s2);
        return new Significance(z, Special.normSf(z));
    }

    /** The signal that gives a median significance z over a background b (± σ_b). */
    public static double signalForSignificance(double b, double z, double sigmaB) {
        double lo = 0;
        double hi = Math.max(1, z * Math.sqrt(b));
        while (zAsimov(hi, b, sigmaB) < z && hi < 1e300) hi *= 2;
        for (int it = 0; it < 200; it++) {
            final double m = 0.5 * (lo + hi);
            if (zAsimov(m, b, sigmaB) < z) lo = m;
            else hi = m;
            if (hi - lo <= 1e-14 * hi) break;
        }
        return 0.5 * (lo + hi);
    }

    /* ================================================================== */
    /* Efficiencies                                                        */
    /* ================================================================== */

    /**
     * An efficiency k / n and its interval at cl: "wald", "wilson", "clopper_pearson" (exact; the default),
     * "agresti_coull", "jeffreys", "bayes" (uniform prior, central), "bayes_hpd" (uniform prior, shortest),
     * "feldman_cousins" or "mid_p".
     */
    public static Estimate efficiency(double k, double n, double cl, String method) {
        if (k < 0 || n < 0 || k > n) throw new IllegalArgumentException("an efficiency needs 0 <= k <= n");
        if (n == 0) return new Estimate(Double.NaN, 0, 1);
        final double p = k / n;
        final double a = 1 - cl;
        final double z = zOf(cl);
        switch (method == null ? "clopper_pearson" : method.toLowerCase(Locale.ROOT)) {
            case "wald":
            case "normal": {
                final double e = z * Math.sqrt(p * (1 - p) / n);
                return new Estimate(p, Math.max(0, p - e), Math.min(1, p + e));
            }
            case "wilson": {
                final double z2 = z * z;
                final double d = 1 + z2 / n;
                final double c = (p + z2 / (2 * n)) / d;
                final double h = z * Math.sqrt(p * (1 - p) / n + z2 / (4 * n * n)) / d;
                return new Estimate(p, Math.max(0, c - h), Math.min(1, c + h));
            }
            case "clopper_pearson":
            case "exact":
                return new Estimate(p, k == 0 ? 0 : Special.betaIInv(k, n - k + 1, 0.5 * a),
                    k == n ? 1 : Special.betaIInv(k + 1, n - k, 1 - 0.5 * a));
            case "agresti_coull": {
                final double nt = n + z * z;
                final double pt = (k + 0.5 * z * z) / nt;
                final double e = z * Math.sqrt(pt * (1 - pt) / nt);
                return new Estimate(p, Math.max(0, pt - e), Math.min(1, pt + e));
            }
            case "jeffreys":
                return new Estimate(p, k == 0 ? 0 : Special.betaIInv(k + 0.5, n - k + 0.5, 0.5 * a),
                    k == n ? 1 : Special.betaIInv(k + 0.5, n - k + 0.5, 1 - 0.5 * a));
            case "bayes":
                return new Estimate(p, Special.betaIInv(k + 1, n - k + 1, 0.5 * a), Special.betaIInv(k + 1, n - k + 1, 1 - 0.5 * a));
            case "bayes_hpd":
            case "hpd": {
                if (k == 0) return new Estimate(p, 0, 1 - Math.pow(a, 1 / (n + 1)));
                if (k == n) return new Estimate(p, Math.pow(a, 1 / (n + 1)), 1);
                final Interval iv = hpd(v -> Special.betaI(k + 1, n - k + 1, v), q -> Special.betaIInv(k + 1, n - k + 1, q),
                    v -> k * Math.log(v) + (n - k) * Math.log1p(-v), 0, p, cl);
                return new Estimate(p, iv.lo, iv.hi);
            }
            case "feldman_cousins":
            case "fc": {
                final Interval iv = feldmanCousinsBinomial(k, n, cl);
                return new Estimate(p, iv.lo, iv.hi);
            }
            case "mid_p": {
                double lo = 0;
                if (k > 0) {
                    double x0 = 0;
                    double x1 = p;
                    for (int it = 0; it < 200; it++) {
                        final double m = 0.5 * (x0 + x1);
                        final double f = Special.binomSf(k, n, m) + 0.5 * Special.binomPmf(k, n, m);
                        if (f < 0.5 * a) x0 = m;
                        else x1 = m;
                    }
                    lo = 0.5 * (x0 + x1);
                }
                double hi = 1;
                if (k < n) {
                    double x0 = p;
                    double x1 = 1;
                    for (int it = 0; it < 200; it++) {
                        final double m = 0.5 * (x0 + x1);
                        final double f = Special.binomCdf(k - 1, n, m) + 0.5 * Special.binomPmf(k, n, m);
                        if (f > 0.5 * a) x0 = m;
                        else x1 = m;
                    }
                    hi = 0.5 * (x0 + x1);
                }
                return new Estimate(p, lo, hi);
            }
            default:
                throw new IllegalArgumentException("unknown method " + method
                    + " (wald, wilson, clopper_pearson, agresti_coull, jeffreys, bayes, bayes_hpd, feldman_cousins, mid_p)");
        }
    }

    public static Estimate efficiency(double k, double n, double cl) {
        return efficiency(k, n, cl, "clopper_pearson");
    }

    private static double binomLogPmf(double k, double n, double p) {
        if (p <= 0) return k == 0 ? 0 : Double.NEGATIVE_INFINITY;
        if (p >= 1) return k == n ? 0 : Double.NEGATIVE_INFINITY;
        return Special.lgamma(n + 1) - Special.lgamma(k + 1) - Special.lgamma(n - k + 1) + k * Math.log(p) + (n - k) * Math.log1p(-p);
    }

    /** The Feldman-Cousins unified interval of an efficiency. */
    public static Interval feldmanCousinsBinomial(double k, double n, double cl) {
        final java.util.function.DoublePredicate accepted = eps -> {
            final int nn = (int) Math.round(n);
            final double[] rank = new double[nn + 1];
            int peak = 0;
            for (int j = 0; j <= nn; j++) {
                rank[j] = binomLogPmf(j, n, eps) - binomLogPmf(j, n, j / n);
                if (rank[j] > rank[peak]) peak = j;
            }
            int lo = peak;
            int hi = peak;
            double sum = Math.exp(binomLogPmf(peak, n, eps));
            while (sum < cl && (lo > 0 || hi < nn)) {
                final double rl = lo > 0 ? rank[lo - 1] : Double.NEGATIVE_INFINITY;
                final double rr = hi < nn ? rank[hi + 1] : Double.NEGATIVE_INFINITY;
                if (rl >= rr) {
                    lo--;
                    sum += Math.exp(binomLogPmf(lo, n, eps));
                } else {
                    hi++;
                    sum += Math.exp(binomLogPmf(hi, n, eps));
                }
            }
            return lo <= k && k <= hi;
        };
        return beltInterval(accepted, 0, 1, 2000, 0, 1);
    }

    /** An efficiency of weighted events: Σw passing / Σw in all, with its normal-approximation error. */
    public static Value efficiencyWeighted(double swPass, double sw2Pass, double swTotal, double sw2Total) {
        final double e = swPass / swTotal;
        final double v = ((1 - 2 * e) * sw2Pass + e * e * sw2Total) / (swTotal * swTotal);
        return new Value(e, Math.sqrt(Math.max(0, v)));
    }

    /* ================================================================== */
    /* Combination and systematics                                         */
    /* ================================================================== */

    /** The weighted average of measurements x ± σ, its χ² and the scale factor S = sqrt(χ²/(N-1)). */
    public static Average weightedAverage(double[] x, double[] sigma) {
        double sw = 0;
        double swx = 0;
        for (int i = 0; i < x.length; i++) {
            final double w = 1 / (sigma[i] * sigma[i]);
            sw += w;
            swx += w * x[i];
        }
        final double m = swx / sw;
        double chi2 = 0;
        for (int i = 0; i < x.length; i++) chi2 += (x[i] - m) * (x[i] - m) / (sigma[i] * sigma[i]);
        final int ndf = x.length - 1;
        final double scale = ndf > 0 ? Math.sqrt(chi2 / ndf) : Double.NaN;
        return new Average(m, 1 / Math.sqrt(sw), chi2, ndf, ndf > 0 ? Special.chi2Sf(chi2, ndf) : Double.NaN, scale);
    }

    /** The weighted average whose error is scaled by S when S > 1. */
    public static Average scaledAverage(double[] x, double[] sigma) {
        final Average a = weightedAverage(x, sigma);
        final double f = a.scale > 1 ? a.scale : 1;
        return new Average(a.mean, a.error * f, a.chi2, a.ndf, a.pvalue, a.scale);
    }

    /** Correlated measurements of one quantity combined by the best linear unbiased estimate. */
    public static Blue blue(double[] x, double[][] cov) {
        final int n = x.length;
        final double[][] inv = Linalg.inverse(cov);
        if (inv == null) throw new IllegalArgumentException("the covariance is singular");
        final double[] u = new double[n];
        double total = 0;
        for (int i = 0; i < n; i++) {
            double s = 0;
            for (int j = 0; j < n; j++) s += inv[i][j];
            u[i] = s;
            total += s;
        }
        final double[] w = new double[n];
        double m = 0;
        for (int i = 0; i < n; i++) {
            w[i] = u[i] / total;
            m += w[i] * x[i];
        }
        final double[] r = new double[n];
        for (int i = 0; i < n; i++) r[i] = x[i] - m;
        final double chi2 = Linalg.quadratic(inv, r);
        final int ndf = n - 1;
        return new Blue(m, Math.sqrt(1 / total), w, chi2, ndf, ndf > 0 ? Special.chi2Sf(chi2, ndf) : Double.NaN);
    }

    /** Uncorrelated errors added in quadrature. */
    public static double quadrature(double... errors) {
        double s = 0;
        for (double e : errors) s += e * e;
        return Math.sqrt(s);
    }

    /** An asymmetric error made symmetric: {the shift of the centre (+σ+ - σ-)/2, the error (σ+ + σ-)/2}. */
    public static Value symmetrize(double plus, double minus) {
        return new Value(0.5 * (plus - minus), 0.5 * (plus + minus));
    }

    /**
     * The total systematic error of up and down variations of a nominal value: each source adds its largest upward
     * and downward shifts in quadrature.
     */
    public static Asymmetric systematicFromVariations(double nominal, double[] ups, double[] downs) {
        double p = 0;
        double m = 0;
        for (int i = 0; i < ups.length; i++) {
            final double d1 = ups[i] - nominal;
            final double d2 = downs[i] - nominal;
            final double plus = Math.max(0, Math.max(d1, d2));
            final double minus = Math.min(0, Math.min(d1, d2));
            p += plus * plus;
            m += minus * minus;
        }
        return new Asymmetric(Math.sqrt(p), Math.sqrt(m));
    }

    /** The envelope of variations around a nominal value. */
    public static Asymmetric envelope(double nominal, double[] variations) {
        double hi = nominal;
        double lo = nominal;
        for (double v : variations) {
            hi = Math.max(hi, v);
            lo = Math.min(lo, v);
        }
        return new Asymmetric(hi - nominal, nominal - lo);
    }

    /** Asymmetric errors of independent sources: the upper ones and the lower ones each added in quadrature. */
    public static Asymmetric combineAsymmetric(double[] plus, double[] minus) {
        return new Asymmetric(quadrature(plus), quadrature(minus));
    }

    /** (x - x0) / σ. */
    public static double pull(double x, double x0, double sigma) {
        return (x - x0) / sigma;
    }

    /** The χ² of data against a prediction with their covariance: (d - p)^T C^-1 (d - p), n degrees. */
    public static Test chi2Cov(double[] data, double[] prediction, double[][] cov) {
        final double[] r = new double[data.length];
        for (int i = 0; i < r.length; i++) r[i] = data[i] - prediction[i];
        final double[][] inv = Linalg.inverse(cov);
        if (inv == null) throw new IllegalArgumentException("the covariance is singular");
        final double chi2 = Linalg.quadratic(inv, r);
        return new Test(chi2, data.length, Special.chi2Sf(chi2, data.length));
    }

    /** A covariance from errors and their correlations (null: a diagonal one). */
    public static double[][] covFromCorr(double[] errors, double[][] corr) {
        final int n = errors.length;
        final double[][] c = new double[n][n];
        if (corr == null) {
            for (int i = 0; i < n; i++) c[i][i] = errors[i] * errors[i];
            return c;
        }
        boolean square = corr.length == n;
        for (int i = 0; square && i < n; i++) square = corr[i].length == n;
        if (!square) throw new IllegalArgumentException("the correlations must be " + n + " x " + n);
        for (int i = 0; i < n; i++) for (int j = 0; j < n; j++) c[i][j] = corr[i][j] * errors[i] * errors[j];
        return c;
    }

    /** The covariance at each of K points from their errors, an N x K array: what propagateEach takes. */
    public static List<double[][]> covFromCorrEach(double[][] errors, double[][] corr) {
        final List<double[][]> out = new ArrayList<>();
        for (double[] e : Derivatives.columns(errors)) out.add(covFromCorr(e, corr));
        return out;
    }

    /** The correlations of a covariance. */
    public static double[][] corrFromCov(double[][] cov) {
        final int n = cov.length;
        final double[][] r = new double[n][n];
        for (int i = 0; i < n; i++) for (int j = 0; j < n; j++) r[i][j] = cov[i][j] / Math.sqrt(cov[i][i] * cov[j][j]);
        return r;
    }

    /* ================================================================== */
    /* Goodness of fit                                                     */
    /* ================================================================== */

    /**
     * The χ² of observed counts against expected ones: "pearson" (the expected counts' variance), "neyman" (the
     * observed ones', empty bins left out), "poisson" (the likelihood ratio 2 Σ(e - o + o ln(o/e))) or "errors" (the
     * errors given). nfit parameters fitted are taken from the degrees of freedom.
     */
    public static Test chi2Test(double[] observed, double[] expected, double[] errors, String method, int nfit) {
        double chi2 = 0;
        int used = 0;
        final String m = method == null ? "pearson" : method.toLowerCase(Locale.ROOT);
        for (int i = 0; i < observed.length; i++) {
            final double o = observed[i];
            final double e = expected[i];
            switch (m) {
                case "pearson" -> {
                    if (e > 0) {
                        chi2 += (o - e) * (o - e) / e;
                        used++;
                    }
                }
                case "neyman" -> {
                    if (o > 0) {
                        chi2 += (o - e) * (o - e) / o;
                        used++;
                    }
                }
                case "poisson", "likelihood" -> {
                    chi2 += 2 * (e - o + (o > 0 ? o * Math.log(o / e) : 0));
                    used++;
                }
                case "errors" -> {
                    if (errors[i] > 0) {
                        chi2 += (o - e) * (o - e) / (errors[i] * errors[i]);
                        used++;
                    }
                }
                default -> throw new IllegalArgumentException("unknown method " + method + " (pearson, neyman, poisson, errors)");
            }
        }
        final int ndf = used - nfit;
        return new Test(chi2, ndf, ndf > 0 ? Special.chi2Sf(chi2, ndf) : Double.NaN);
    }

    /** The χ² of two histograms of counts having the same parent distribution (bins empty in both left out). */
    public static Test chi2TwoHist(double[] h1, double[] h2) {
        double n1 = 0;
        double n2 = 0;
        for (int i = 0; i < h1.length; i++) {
            n1 += h1[i];
            n2 += h2[i];
        }
        double chi2 = 0;
        int used = 0;
        for (int i = 0; i < h1.length; i++) {
            final double s = h1[i] + h2[i];
            if (s <= 0) continue;
            final double d = n2 * h1[i] - n1 * h2[i];
            chi2 += d * d / s;
            used++;
        }
        chi2 /= n1 * n2;
        final int ndf = used - 1;
        return new Test(chi2, ndf, ndf > 0 ? Special.chi2Sf(chi2, ndf) : Double.NaN);
    }

    /** The χ² of two histograms with errors (weighted), compared as shapes (each normalized to one). */
    public static Test chi2TwoHistWeighted(double[] h1, double[] e1, double[] h2, double[] e2) {
        double n1 = 0;
        double n2 = 0;
        for (int i = 0; i < h1.length; i++) {
            n1 += h1[i];
            n2 += h2[i];
        }
        double chi2 = 0;
        int used = 0;
        for (int i = 0; i < h1.length; i++) {
            final double v = e1[i] * e1[i] / (n1 * n1) + e2[i] * e2[i] / (n2 * n2);
            if (!(v > 0)) continue;
            final double d = h1[i] / n1 - h2[i] / n2;
            chi2 += d * d / v;
            used++;
        }
        final int ndf = used - 1;
        return new Test(chi2, ndf, ndf > 0 ? Special.chi2Sf(chi2, ndf) : Double.NaN);
    }

    /** Kolmogorov and Smirnov's test of values against a distribution function. */
    public static Test ksTest(double[] x, DoubleUnaryOperator cdf) {
        final double[] s = sorted(x);
        final int n = s.length;
        double d = 0;
        for (int i = 0; i < n; i++) {
            final double f = cdf.applyAsDouble(s[i]);
            d = Math.max(d, Math.max((i + 1.0) / n - f, f - (double) i / n));
        }
        final double rn = Math.sqrt(n);
        return new Test(d, Double.NaN, Special.kolmogorovSf((rn + 0.12 + 0.11 / rn) * d));
    }

    /** Kolmogorov and Smirnov's test of two samples. */
    public static Test ks2samp(double[] x, double[] y) {
        final double[] a = sorted(x);
        final double[] b = sorted(y);
        int i = 0;
        int j = 0;
        double d = 0;
        while (i < a.length && j < b.length) {
            final double v = Math.min(a[i], b[j]);
            while (i < a.length && a[i] <= v) i++;
            while (j < b.length && b[j] <= v) j++;
            d = Math.max(d, Math.abs((double) i / a.length - (double) j / b.length));
        }
        final double ne = (double) a.length * b.length / (a.length + b.length);
        final double rn = Math.sqrt(ne);
        return new Test(d, Double.NaN, Special.kolmogorovSf((rn + 0.12 + 0.11 / rn) * d));
    }

    /** Anderson and Darling's test of values against a distribution function (asymptotic p-value). */
    public static Test adTest(double[] x, DoubleUnaryOperator cdf) {
        final double[] s = sorted(x);
        final int n = s.length;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            final double f1 = Math.min(1 - 1e-16, Math.max(1e-300, cdf.applyAsDouble(s[i])));
            final double f2 = Math.min(1 - 1e-16, Math.max(1e-300, cdf.applyAsDouble(s[n - 1 - i])));
            sum += (2 * i + 1) * (Math.log(f1) + Math.log1p(-f2));
        }
        final double a2 = -n - sum / n;
        return new Test(a2, Double.NaN, 1 - adInf(a2));
    }

    /** The asymptotic distribution function of the Anderson-Darling statistic. */
    static double adInf(double z) {
        if (z <= 0) return 0;
        if (z < 2) {
            return Math.exp(-1.2337141 / z) / Math.sqrt(z)
                * (2.00012 + (0.247105 - (0.0649821 - (0.0347962 - (0.011672 - 0.00168691 * z) * z) * z) * z) * z);
        }
        return Math.exp(-Math.exp(1.0776 - (2.30695 - (0.43424 - (0.082433 - (0.008056 - 0.0003146 * z) * z) * z) * z) * z));
    }

    /** Wald and Wolfowitz's runs test of the signs of residuals: too few runs say the model misses a trend. */
    public static Runs runsTest(double[] residuals) {
        int plus = 0;
        int minus = 0;
        int runs = 0;
        int last = 0;
        for (double r : residuals) {
            final int s = r > 0 ? 1 : (r < 0 ? -1 : 0);
            if (s == 0) continue;
            if (s > 0) plus++;
            else minus++;
            if (s != last) runs++;
            last = s;
        }
        final double n = plus + minus;
        final double e = 2.0 * plus * minus / n + 1;
        final double v = (e - 1) * (e - 2) / (n - 1);
        final double z = v > 0 ? (runs - e) / Math.sqrt(v) : Double.NaN;
        return new Runs(runs, e, z, Special.normCdf(z));
    }

    /** The pulls (o - e) / σ of data against a model: their mean and width, which are 0 and 1 for a good model. */
    public static Pulls pullSummary(double[] observed, double[] expected, double[] errors) {
        final List<Double> p = new ArrayList<>();
        for (int i = 0; i < observed.length; i++) {
            final double e = errors == null ? Math.sqrt(expected[i]) : errors[i];
            if (e > 0) p.add((observed[i] - expected[i]) / e);
        }
        final double[] a = new double[p.size()];
        for (int i = 0; i < a.length; i++) a[i] = p.get(i);
        final Value m = mean(a);
        final Value s = std(a);
        return new Pulls(m.value, m.error, s.value, s.error, a.length);
    }

    /* ================================================================== */
    /* Resampling                                                          */
    /* ================================================================== */

    /** The bootstrap of a statistic: n resamples with a seed; its error, percentile interval at cl and bias. */
    public static Bootstrap bootstrap(double[] x, ToDoubleFunction<double[]> statistic, int n, long seed, double cl) {
        final double est = statistic.applyAsDouble(x.clone());
        final Rng rng = new Rng(seed);
        final double[] reps = new double[n];
        final double[] sample = new double[x.length];
        for (int r = 0; r < n; r++) {
            for (int i = 0; i < x.length; i++) sample[i] = x[rng.below(x.length)];
            reps[r] = statistic.applyAsDouble(sample.clone());
        }
        final Value m = mean(reps);
        final Value s = std(reps);
        final double[] sr = sorted(reps);
        return new Bootstrap(est, s.value, quantileSorted(sr, 0.5 * (1 - cl)), quantileSorted(sr, 1 - 0.5 * (1 - cl)), m.value - est);
    }

    /** The jackknife of a statistic: its bias and error from the n samples that leave one value out. */
    public static Jackknife jackknife(double[] x, ToDoubleFunction<double[]> statistic) {
        final int n = x.length;
        final double est = statistic.applyAsDouble(x.clone());
        final double[] t = new double[n];
        for (int i = 0; i < n; i++) {
            final double[] s = new double[n - 1];
            for (int j = 0, k = 0; j < n; j++) if (j != i) s[k++] = x[j];
            t[i] = statistic.applyAsDouble(s);
        }
        double mt = 0;
        for (double v : t) mt += v;
        mt /= n;
        double ss = 0;
        for (double v : t) ss += (v - mt) * (v - mt);
        return new Jackknife(est, (n - 1) * (mt - est), Math.sqrt((n - 1.0) / n * ss));
    }

    /* ================================================================== */
    /* PDF uncertainties                                                   */
    /* ================================================================== */

    /** Symmetric Hessian PDF uncertainty: half the root of Σ (X+_i - X-_i)², values as X1+, X1-, X2+, X2-... */
    public static double pdfHessianSymmetric(double[] values) {
        double s = 0;
        for (int i = 0; i + 1 < values.length; i += 2) {
            final double d = values[i] - values[i + 1];
            s += d * d;
        }
        return 0.5 * Math.sqrt(s);
    }

    /** Asymmetric Hessian PDF uncertainty around the central member's value. */
    public static Asymmetric pdfHessianAsymmetric(double central, double[] values) {
        double p = 0;
        double m = 0;
        for (int i = 0; i + 1 < values.length; i += 2) {
            final double a = values[i] - central;
            final double b = values[i + 1] - central;
            final double up = Math.max(0, Math.max(a, b));
            final double dn = Math.max(0, Math.max(-a, -b));
            p += up * up;
            m += dn * dn;
        }
        return new Asymmetric(Math.sqrt(p), Math.sqrt(m));
    }

    /** Monte Carlo replicas: their mean, standard deviation and the central interval holding cl of them. */
    public static Spread pdfReplicas(double[] values, double cl) {
        final double[] s = sorted(values);
        return new Spread(mean(values).value, std(values).value, quantileSorted(s, 0.5 * (1 - cl)), quantileSorted(s, 1 - 0.5 * (1 - cl)));
    }

    /* ================================================================== */
    /* sWeights                                                            */
    /* ================================================================== */

    /**
     * sWeights: pdf[e][k] the normalized density of species k at event e in the discriminating variable, yields[k]
     * the fitted yields. The weights of each species sum to its yield.
     */
    public static SWeights sweights(double[][] pdf, double[] yields) {
        final int ne = pdf.length;
        final int ns = yields.length;
        final double[][] vinv = new double[ns][ns];
        final double[] den = new double[ne];
        for (int e = 0; e < ne; e++) {
            double d = 0;
            for (int k = 0; k < ns; k++) d += yields[k] * pdf[e][k];
            den[e] = d;
            for (int i = 0; i < ns; i++) for (int j = 0; j < ns; j++) vinv[i][j] += pdf[e][i] * pdf[e][j] / (d * d);
        }
        final double[][] v = Linalg.inverse(vinv);
        if (v == null) throw new IllegalArgumentException("the species cannot be told apart: their densities are proportional");
        final double[][] w = new double[ne][ns];
        for (int e = 0; e < ne; e++) {
            for (int i = 0; i < ns; i++) {
                double s = 0;
                for (int j = 0; j < ns; j++) s += v[i][j] * pdf[e][j];
                w[e][i] = s / den[e];
            }
        }
        return new SWeights(w, v);
    }

    /* ================================================================== */
    /* Fits (Fitter holds the minimizer)                                   */
    /* ================================================================== */

    /** The Δχ² of a coverage cl in dof dimensions: 1 for 68.27 % in one, 2.30 in two (ΔlnL is half). */
    public static double deltaChi2(double cl, double dof) {
        return Special.chi2Ppf(cl, dof);
    }

    /** The ellipse of coverage cl of parameters i and j: half-axes and angle (0.3935 gives the one-σ ellipse). */
    public static Ellipse errorEllipse(double[][] cov, int i, int j, double cl) {
        final double k = Math.sqrt(Special.chi2Ppf(cl, 2));
        final double a = cov[i][i];
        final double b = cov[j][j];
        final double c = cov[i][j];
        final double mid = 0.5 * (a + b);
        final double d = Math.sqrt(0.25 * (a - b) * (a - b) + c * c);
        final double l1 = mid + d;
        final double l2 = Math.max(0, mid - d);
        return new Ellipse(k * Math.sqrt(l1), k * Math.sqrt(l2), 0.5 * Math.atan2(2 * c, a - b));
    }

    /**
     * A polynomial of a degree fitted to y(x) ± ey by least squares (ey null: unit weights, the covariance scaled by
     * the residual variance).
     */
    public static PolyFit polyfit(double[] x, double[] y, double[] ey, int degree) {
        final int n = x.length;
        final int p = degree + 1;
        final double[][] ata = new double[p][p];
        final double[] aty = new double[p];
        for (int i = 0; i < n; i++) {
            final double w = ey == null ? 1 : 1 / (ey[i] * ey[i]);
            final double[] row = new double[p];
            double v = 1;
            for (int k = 0; k < p; k++) {
                row[k] = v;
                v *= x[i];
            }
            for (int a = 0; a < p; a++) {
                aty[a] += w * row[a] * y[i];
                for (int b = 0; b < p; b++) ata[a][b] += w * row[a] * row[b];
            }
        }
        final double[][] cov = Linalg.inverse(ata);
        if (cov == null) throw new IllegalArgumentException("the fit is singular (too few distinct x)");
        final double[] params = Linalg.multiply(cov, aty);
        double chi2 = 0;
        for (int i = 0; i < n; i++) {
            double f = 0;
            double v = 1;
            for (int k = 0; k < p; k++) {
                f += params[k] * v;
                v *= x[i];
            }
            final double w = ey == null ? 1 : 1 / (ey[i] * ey[i]);
            chi2 += w * (y[i] - f) * (y[i] - f);
        }
        final int ndf = n - p;
        if (ey == null && ndf > 0) {
            final double s2 = chi2 / ndf;
            for (double[] r : cov) for (int k = 0; k < p; k++) r[k] *= s2;
        }
        return new PolyFit(params, cov, chi2, ndf, ey != null && ndf > 0 ? Special.chi2Sf(chi2, ndf) : Double.NaN);
    }

    /**
     * A calorimeter's resolution from measurements of σ/E at energies E (relative errors given): (σ/E)² = a²/E +
     * b²/E² + c², fitted as a straight problem in a², b² and c².
     */
    public static Resolution calorimeterResolution(double[] energy, double[] relSigma, double[] relSigmaError) {
        final int n = energy.length;
        final double[][] ata = new double[3][3];
        final double[] aty = new double[3];
        for (int i = 0; i < n; i++) {
            final double y = relSigma[i] * relSigma[i];
            final double ey = 2 * relSigma[i] * relSigmaError[i];
            final double w = 1 / (ey * ey);
            final double[] row = {1 / energy[i], 1 / (energy[i] * energy[i]), 1};
            for (int a = 0; a < 3; a++) {
                aty[a] += w * row[a] * y;
                for (int b = 0; b < 3; b++) ata[a][b] += w * row[a] * row[b];
            }
        }
        final double[][] cov = Linalg.inverse(ata);
        if (cov == null) throw new IllegalArgumentException("the resolution fit is singular (three energies at least)");
        final double[] q = Linalg.multiply(cov, aty);
        double chi2 = 0;
        for (int i = 0; i < n; i++) {
            final double y = relSigma[i] * relSigma[i];
            final double ey = 2 * relSigma[i] * relSigmaError[i];
            final double f = q[0] / energy[i] + q[1] / (energy[i] * energy[i]) + q[2];
            chi2 += (y - f) * (y - f) / (ey * ey);
        }
        final double[] t = new double[3];
        final double[] e = new double[3];
        for (int k = 0; k < 3; k++) {
            t[k] = Math.sqrt(Math.max(0, q[k]));
            e[k] = t[k] > 0 ? Math.sqrt(cov[k][k]) / (2 * t[k]) : Math.sqrt(Math.sqrt(cov[k][k]));
        }
        return new Resolution(t[0], e[0], t[1], e[1], t[2], e[2], chi2, n - 3);
    }

    /* ================================================================== */
    /* Hypothesis tests on any likelihood: the asymptotic formulae         */
    /* ================================================================== */

    /** The p-value and significance of a discovery test statistic q0. */
    public static Significance discoveryFromQ0(double q0) {
        final double z = Math.sqrt(Math.max(0, q0));
        return new Significance(z, Special.normSf(z));
    }

    /**
     * CLs from the test statistic q̃_μ of the data and q_μ,A of the background-only Asimov data set: the observed
     * CLs and its parts, and the expected CLs at -2 .. +2 standard deviations.
     */
    public static Cls clsAsymptotic(double qtilde, double qA) {
        final double sq = Math.sqrt(Math.max(0, qtilde));
        final double sa = Math.sqrt(Math.max(0, qA));
        double clsb;
        double clb;
        if (qtilde <= qA) {
            clsb = Special.normSf(sq);
            clb = Special.normCdf(sa - sq);
        } else {
            clsb = Special.normSf((qtilde + qA) / (2 * sa));
            clb = Special.normSf((qtilde - qA) / (2 * sa));
        }
        final double[] e = new double[5];
        for (int k = -2; k <= 2; k++) e[k + 2] = Special.normSf(sa - k) / Special.normCdf(k);
        return new Cls(clsb / clb, clsb, clb, e);
    }

    /* ================================================================== */
    /* Fits (Fitter)                                                       */
    /* ================================================================== */

    /** The minimum of f from x0 and the covariance of its parameters (errordef 1 for a χ², 0.5 for -ln L). */
    public static Fitter.Fit minimize(ToDoubleFunction<double[]> f, double[] x0, double errordef) {
        return Fitter.minimize(f, x0, errordef);
    }

    /** The same, steps the parameters' starting errors (null, or a step <= 0: a tenth of the value). */
    public static Fitter.Fit minimize(ToDoubleFunction<double[]> f, double[] x0, double errordef, double[] steps) {
        return Fitter.minimize(f, x0, steps, errordef);
    }

    /** The covariance at a minimum x: 2 errordef H^-1 (null when H is not positive definite). */
    public static double[][] hesse(ToDoubleFunction<double[]> f, double[] x, double errordef) {
        return Fitter.hesse(f, x, null, errordef);
    }

    /** The same, steps the parameters' scales (null: a tenth of their values). */
    public static double[][] hesse(ToDoubleFunction<double[]> f, double[] x, double errordef, double[] steps) {
        return Fitter.hesse(f, x, steps, errordef);
    }

    /** The asymmetric errors of parameter i of a fit, from the profile of f. */
    public static Asymmetric minos(ToDoubleFunction<double[]> f, Fitter.Fit fit, int i, double errordef) {
        return Fitter.minos(f, fit, i, errordef);
    }

    /** f minimized over the other parameters at each value of parameter i. */
    public static double[] profile(ToDoubleFunction<double[]> f, Fitter.Fit fit, int i, double[] values, double errordef) {
        return Fitter.profile(f, fit, i, values, errordef);
    }

    /** A least-squares fit of model(x, p) to y ± ey. */
    public static Fitter.Fit curveFit(Fitter.Model model, double[] x, double[] y, double[] ey, double[] p0) {
        return Fitter.curveFit(model, x, y, ey, p0);
    }

    /** An unbinned maximum-likelihood fit of a normalized density pdf(x, p). */
    public static Fitter.Fit nllFit(Fitter.Model pdf, double[] data, double[] p0) {
        return Fitter.nllFit(pdf, data, p0);
    }

    /** A binned Poisson likelihood fit of a density model(x, p) to a histogram's counts. */
    public static Fitter.Fit poissonFit(Fitter.Model model, double[] edges, double[] counts, double[] p0) {
        return Fitter.poissonFit(model, edges, counts, p0);
    }

    /** A fitted curve at the points xs and its error band: {y, error}. */
    public static double[][] fitBand(Fitter.Model model, double[] xs, double[] p, double[][] cov) {
        return Fitter.fitBand(model, xs, p, cov);
    }

    /* ================================================================== */
    /* Hypothesis tests of a counting experiment in bins (CountingModel)   */
    /* ================================================================== */

    /** The profile negative log-likelihood at strength mu (n counts, s signal, b background ± sigmaB). */
    public static double profileNll(double mu, double[] n, double[] s, double[] b, double[] sigmaB) {
        return new CountingModel(n, s, b, sigmaB).nll(mu);
    }

    /** The fitted signal strength and half the width of its 68.27 % profile-likelihood interval. */
    public static Value fitMu(double[] n, double[] s, double[] b, double[] sigmaB) {
        final Estimate e = new CountingModel(n, s, b, sigmaB).muInterval(ONE_SIGMA);
        return new Value(e.value, 0.5 * (e.hi - e.lo));
    }

    public static double q0(double[] n, double[] s, double[] b, double[] sigmaB) {
        return new CountingModel(n, s, b, sigmaB).q0();
    }

    public static double qmu(double mu, double[] n, double[] s, double[] b, double[] sigmaB) {
        return new CountingModel(n, s, b, sigmaB).qmu(mu);
    }

    public static double qmuTilde(double mu, double[] n, double[] s, double[] b, double[] sigmaB) {
        return new CountingModel(n, s, b, sigmaB).qmuTilde(mu);
    }

    /** The observed discovery significance, asymptotic. */
    public static Significance discovery(double[] n, double[] s, double[] b, double[] sigmaB) {
        return new CountingModel(n, s, b, sigmaB).discovery();
    }

    /** The median discovery significance expected for the signal s. */
    public static Significance discoveryExpected(double[] s, double[] b, double[] sigmaB) {
        return new CountingModel(b, s, b, sigmaB).discoveryExpected();
    }

    /** CLs at strength mu, asymptotic, with the expected band. */
    public static Cls cls(double mu, double[] n, double[] s, double[] b, double[] sigmaB) {
        return new CountingModel(n, s, b, sigmaB).cls(mu);
    }

    /** The upper limit on the signal strength at cl, asymptotic CLs, observed and expected. */
    public static Limit upperLimitCls(double[] n, double[] s, double[] b, double[] sigmaB, double cl) {
        return new CountingModel(n, s, b, sigmaB).upperLimit(cl);
    }

    /** The profile-likelihood interval of the signal strength at cl. */
    public static Estimate muInterval(double[] n, double[] s, double[] b, double[] sigmaB, double cl) {
        return new CountingModel(n, s, b, sigmaB).muInterval(cl);
    }

    /** CLs at strength mu from pseudo-experiments. */
    public static Cls clsToys(double mu, double[] n, double[] s, double[] b, double[] sigmaB, int ntoys, long seed) {
        return new CountingModel(n, s, b, sigmaB).clsToys(mu, ntoys, seed);
    }

    /** The discovery significance from pseudo-experiments of the background alone. */
    public static Significance discoveryToys(double[] n, double[] s, double[] b, double[] sigmaB, int ntoys, long seed) {
        return new CountingModel(n, s, b, sigmaB).discoveryToys(ntoys, seed);
    }

    /** The upper limit at cl from CLs computed with pseudo-experiments. */
    public static Limit upperLimitToys(double[] n, double[] s, double[] b, double[] sigmaB, double cl, int ntoys, long seed) {
        return new CountingModel(n, s, b, sigmaB).upperLimitToys(cl, ntoys, seed);
    }

    /** The Asimov counts mu s + b. */
    public static double[] asimov(double[] s, double[] b, double mu) {
        final double[] a = new double[s.length];
        for (int i = 0; i < a.length; i++) a[i] = mu * s[i] + b[i];
        return a;
    }
}
