package com.sphere.core.hepstats;

import java.util.function.ToDoubleFunction;

/**
 * Hepstats' fits: the minimum of a χ² or of a negative log-likelihood, the covariance of its parameters from the
 * Hessian matrix, their asymmetric errors from the profile of the function, and the usual fits of HEP built on them
 * (least squares of a curve, unbinned and binned Poisson likelihoods, the error band of a fitted curve).
 *
 * <p>errordef is how much the function rises at one standard deviation: 1 for a χ², 0.5 for a negative
 * log-likelihood. The minimizer is a quasi-Newton (BFGS) descent on numerical gradients whose steps follow the
 * parameters' current errors; the Hessian matrix of the covariance is computed at the end with the derivative engine
 * of {@link Derivatives}, in the coordinates of the errors, so that its steps suit every parameter whatever its unit.
 */
public final class Fitter {

    private Fitter() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /** A model y(x; p). */
    @FunctionalInterface
    public interface Model {
        double at(double x, double[] p);
    }

    /**
     * The result of a fit: the parameters, their errors and covariance, the function at the minimum, the estimated
     * distance to the true minimum (in units of the function), the calls made, whether the minimum is valid, and for
     * fits to data the χ², its degrees of freedom and its p-value (NaN otherwise).
     */
    public record Fit(double[] params, double[] errors, double[][] cov, double fval, double edm, int calls,
                      boolean valid, double chi2, int ndf, double pvalue) {

        Fit withChi2(double c, int dof) {
            return new Fit(params, errors, cov, fval, edm, calls, valid, c, dof,
                dof > 0 ? Special.chi2Sf(c, dof) : Double.NaN);
        }

        @Override
        public String toString() {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < params.length; i++) {
                if (i > 0) sb.append(", ");
                sb.append("p").append(i).append(" = ").append(Hepstats.fmt(params[i])).append(" ± ").append(Hepstats.fmt(errors[i]));
            }
            sb.append("  (f = ").append(Hepstats.fmt(fval));
            if (!Double.isNaN(chi2)) sb.append(", chi2/ndf = ").append(Hepstats.fmt(chi2)).append("/").append(ndf);
            sb.append(valid ? ")" : ", NOT VALID)");
            return sb.toString();
        }
    }

    /** The starting error of a parameter that has none: a tenth of its value, or 0.1 at zero. */
    static double defaultStep(double v) {
        return v != 0 ? 0.1 * Math.abs(v) : 0.1;
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    /** The function of the free parameters only, counting its calls. */
    private static final class Free {
        final ToDoubleFunction<double[]> f;
        final double[] base;
        final int[] index;
        int calls;

        Free(ToDoubleFunction<double[]> f, double[] base, int[] index) {
            this.f = f;
            this.base = base;
            this.index = index;
        }

        double at(double[] u) {
            final double[] x = base.clone();
            for (int k = 0; k < index.length; k++) x[index[k]] = u[k];
            calls++;
            return f.applyAsDouble(x);
        }
    }

    /**
     * Central differences. The step of each parameter is its current error times (3 ε (1 + |f| / errordef))^(1/3):
     * the step that balances the rounding of f against the truncation of the difference for a function whose third
     * derivative is of the order of errordef / error³.
     */
    private static double[] gradient(Free g, double[] u, double[] d, double fu, double errordef) {
        final int m = u.length;
        final double[] grad = new double[m];
        final double rel = Special.cbrt(3 * Special.EPS * (1 + Math.abs(fu) / errordef));
        for (int k = 0; k < m; k++) {
            final double h = Math.max(rel * d[k], 1e-13 * Math.max(1, Math.abs(u[k])));
            final double[] p = u.clone();
            final double[] q = u.clone();
            p[k] = u[k] + h;
            q[k] = u[k] - h;
            grad[k] = (g.at(p) - g.at(q)) / (p[k] - q[k]);
        }
        return grad;
    }

    private static double[][] metric(double[] d, double errordef) {
        final double[][] h = new double[d.length][d.length];
        for (int k = 0; k < d.length; k++) h[k][k] = d[k] * d[k] / (2 * errordef);
        return h;
    }

    /** ½ g^T V g: how far above its minimum the function still is, by the quadratic model of metric V. */
    private static double edm(double[] grad, double[][] v) {
        return 0.5 * Linalg.quadratic(v, grad);
    }

    /** The minimum of f from x0; steps are the parameters' starting errors (null: a tenth of their values). */
    public static Fit minimize(ToDoubleFunction<double[]> f, double[] x0, double[] steps, double errordef) {
        return minimize(f, x0, steps, errordef, null, true);
    }

    public static Fit minimize(ToDoubleFunction<double[]> f, double[] x0, double errordef) {
        return minimize(f, x0, null, errordef, null, true);
    }

    /** The minimum with the parameters marked fixed kept at their starting values; hesse: compute the covariance. */
    static Fit minimize(ToDoubleFunction<double[]> f, double[] x0, double[] steps, double errordef, boolean[] fixed, boolean hesse) {
        if (!(errordef > 0)) throw new IllegalArgumentException("errordef must be > 0 (1 for a chi2, 0.5 for a negative log-likelihood)");
        final int n = x0.length;
        int free = 0;
        for (int i = 0; i < n; i++) if (fixed == null || !fixed[i]) free++;
        final int[] index = new int[free];
        for (int i = 0, k = 0; i < n; i++) if (fixed == null || !fixed[i]) index[k++] = i;
        final Free g = new Free(f, x0.clone(), index);
        final int m = free;
        final double[] d = new double[m];
        final double[] u = new double[m];
        for (int k = 0; k < m; k++) {
            final int i = index[k];
            u[k] = x0[i];
            d[k] = steps != null && steps[i] > 0 ? steps[i] : defaultStep(x0[i]);
        }
        double fu = g.at(u);
        if (!finite(fu)) throw new IllegalArgumentException("the function is not finite at the starting point");
        if (m == 0) {
            return new Fit(x0.clone(), new double[n], new double[n][n], fu, 0, g.calls, true, Double.NaN, 0, Double.NaN);
        }
        double[][] hinv = metric(d, errordef);
        double[] grad = gradient(g, u, d, fu, errordef);
        double edm = edm(grad, hinv);
        boolean converged = false;
        int resets = 0;
        int flat = 0;
        final int maxIterations = 200 + 100 * m;
        for (int it = 0; it < maxIterations; it++) {
            if (edm < 1e-14 * errordef) {
                converged = true;
                break;
            }
            double[] p = new double[m];
            for (int a = 0; a < m; a++) {
                double s = 0;
                for (int b = 0; b < m; b++) s -= hinv[a][b] * grad[b];
                p[a] = s;
            }
            double slope = Linalg.dot(grad, p);
            if (!(slope < 0)) {
                hinv = metric(d, errordef);
                for (int a = 0; a < m; a++) p[a] = -hinv[a][a] * grad[a];
                slope = Linalg.dot(grad, p);
                if (!(slope < 0)) break;
            }
            // a backtracking line search, each step from the parabola through f(0), f'(0) and the last try
            double alpha = 1;
            double fnew = Double.NaN;
            double[] unew = u;
            boolean ok = false;
            for (int ls = 0; ls < 60; ls++) {
                unew = new double[m];
                for (int a = 0; a < m; a++) unew[a] = u[a] + alpha * p[a];
                fnew = g.at(unew);
                if (finite(fnew) && fnew <= fu + 1e-4 * alpha * slope) {
                    ok = true;
                    break;
                }
                double next = 0.1 * alpha;
                if (finite(fnew)) {
                    final double den = 2 * (fnew - fu - slope * alpha);
                    if (den > 0) next = -slope * alpha * alpha / den;
                }
                alpha = Math.max(0.1 * alpha, Math.min(0.5 * alpha, next));
            }
            if (!ok) {
                if (resets++ < 2) {
                    hinv = metric(d, errordef);
                    edm = edm(grad, hinv);
                    continue;
                }
                break;
            }
            final double[] gnew = gradient(g, unew, d, fnew, errordef);
            final double[] s = new double[m];
            final double[] y = new double[m];
            for (int a = 0; a < m; a++) {
                s[a] = unew[a] - u[a];
                y[a] = gnew[a] - grad[a];
            }
            final double sy = Linalg.dot(s, y);
            if (sy > 0) {
                // H' = (I - ρ s y^T) H (I - ρ y s^T) + ρ s s^T
                final double rho = 1 / sy;
                final double[] hy = Linalg.multiply(hinv, y);
                final double yhy = Linalg.dot(y, hy);
                final double[][] next = new double[m][m];
                for (int a = 0; a < m; a++) {
                    for (int b = 0; b < m; b++) {
                        next[a][b] = hinv[a][b] - rho * (s[a] * hy[b] + hy[a] * s[b]) + (rho * rho * yhy + rho) * s[a] * s[b];
                    }
                }
                hinv = next;
            }
            final double drop = fu - fnew;
            System.arraycopy(unew, 0, u, 0, m);
            fu = fnew;
            grad = gnew;
            edm = edm(grad, hinv);
            for (int a = 0; a < m; a++) {
                final double e = Math.sqrt(Math.abs(2 * errordef * hinv[a][a]));
                if (e > 0 && finite(e)) d[a] = e;
            }
            flat = drop <= 1e-15 * Math.max(1, Math.abs(fu)) ? flat + 1 : 0;
            if (flat >= 3) {
                converged = edm < 1e-4 * errordef;
                break;
            }
        }
        if (!converged && edm < 1e-4 * errordef) converged = true;
        final double[] params = x0.clone();
        for (int k = 0; k < m; k++) params[index[k]] = u[k];
        final double[][] cov = new double[n][n];
        boolean valid = converged;
        double[][] covFree = null;
        if (hesse) {
            covFree = hesseFree(g, u, d, errordef);
            if (covFree == null) valid = false;
        }
        if (covFree == null) {
            covFree = new double[m][m];
            for (int a = 0; a < m; a++) for (int b = 0; b < m; b++) covFree[a][b] = 2 * errordef * hinv[a][b];
        } else {
            final double[][] h = Linalg.inverse(covFree);
            if (h != null) {
                final double[][] v = new double[m][m];
                for (int a = 0; a < m; a++) for (int b = 0; b < m; b++) v[a][b] = covFree[a][b] / (2 * errordef);
                edm = edm(grad, v);
            }
        }
        for (int a = 0; a < m; a++) for (int b = 0; b < m; b++) cov[index[a]][index[b]] = covFree[a][b];
        final double[] errors = new double[n];
        for (int i = 0; i < n; i++) errors[i] = Math.sqrt(Math.max(0, cov[i][i]));
        return new Fit(params, errors, cov, fu, edm, g.calls, valid, Double.NaN, 0, Double.NaN);
    }

    /** 2 errordef H^-1 of the free parameters, H computed in the coordinates of their errors; null if not positive. */
    private static double[][] hesseFree(Free g, double[] u, double[] d, double errordef) {
        final int m = u.length;
        final Derivatives.Result r = Derivatives.hessian(v -> {
            final double[] w = new double[m];
            for (int a = 0; a < m; a++) w[a] = u[a] + d[a] * v[a];
            return g.at(w);
        }, new double[m], null);
        final double[][] h = new double[m][m];
        for (int a = 0; a < m; a++) for (int b = 0; b < m; b++) h[a][b] = r.value()[a][b] / (d[a] * d[b]);
        if (Linalg.cholesky(h) == null) return null;
        final double[][] inv = Linalg.inverse(h);
        if (inv == null) return null;
        for (double[] row : inv) for (int b = 0; b < m; b++) row[b] *= 2 * errordef;
        return Linalg.symmetrize(inv);
    }

    /** The covariance of the parameters at a minimum x: 2 errordef H^-1 (null if H is not positive definite). */
    public static double[][] hesse(ToDoubleFunction<double[]> f, double[] x, double[] steps, double errordef) {
        final int n = x.length;
        final int[] index = new int[n];
        for (int i = 0; i < n; i++) index[i] = i;
        final double[] d = new double[n];
        for (int i = 0; i < n; i++) d[i] = steps != null && steps[i] > 0 ? steps[i] : defaultStep(x[i]);
        return hesseFree(new Free(f, x.clone(), index), x.clone(), d, errordef);
    }

    /** The minimum of f over the other parameters with parameter i held at v, started from start. */
    private static Fit profileFit(ToDoubleFunction<double[]> f, Fit fit, int i, double v, double[] start, double errordef) {
        final double[] x = start.clone();
        x[i] = v;
        final boolean[] fixed = new boolean[x.length];
        fixed[i] = true;
        return minimize(f, x, fit.errors, errordef, fixed, false);
    }

    /** f minimized over the other parameters at each value of parameter i. */
    public static double[] profile(ToDoubleFunction<double[]> f, Fit fit, int i, double[] values, double errordef) {
        final double[] out = new double[values.length];
        double[] start = fit.params.clone();
        for (int k = 0; k < values.length; k++) {
            final Fit p = profileFit(f, fit, i, values[k], start, errordef);
            out[k] = p.fval;
            start = p.params;
        }
        return out;
    }

    /**
     * The asymmetric errors of parameter i: where f, minimized over the others, rises by errordef above its minimum.
     * The root of sqrt(profile - minimum), nearly linear, is found by the secant through the minimum, then by regula
     * falsi in the bracket.
     */
    public static Hepstats.Asymmetric minos(ToDoubleFunction<double[]> f, Fit fit, int i, double errordef) {
        return new Hepstats.Asymmetric(minosSide(f, fit, i, errordef, 1), minosSide(f, fit, i, errordef, -1));
    }

    private static double minosSide(ToDoubleFunction<double[]> f, Fit fit, int i, double errordef, int dir) {
        final double sigma = fit.errors[i] > 0 ? fit.errors[i] : defaultStep(fit.params[i]);
        final double target = Math.sqrt(errordef);
        double tA = 0;
        double hA = 0;
        double tLo = 0;
        double hLo = 0;
        double tHi = Double.NaN;
        double hHi = Double.NaN;
        double t = sigma;
        double[] start = fit.params.clone();
        for (int it = 0; it < 60; it++) {
            final Fit p = profileFit(f, fit, i, fit.params[i] + dir * t, start, errordef);
            final double rise = p.fval - fit.fval;
            if (!finite(rise)) {
                tHi = t;
                hHi = Double.POSITIVE_INFINITY;
                t = 0.5 * (tLo + t);
                continue;
            }
            start = p.params;
            if (Math.abs(rise - errordef) <= 1e-9 * errordef) return t;
            final double h = Math.sqrt(Math.max(0, rise));
            if (h < target) {
                tLo = t;
                hLo = h;
            } else {
                tHi = t;
                hHi = h;
            }
            // the secant through the last two points, kept inside the bracket once there is one
            double next = h != hA ? t + (target - h) * (t - tA) / (h - hA) : Double.NaN;
            if (Double.isNaN(tHi)) {
                if (!(next > t)) next = 2 * t;
                next = Math.min(next, t + 10 * Math.max(sigma, t));
            } else if (!(next > tLo && next < tHi)) {
                next = Double.isInfinite(hHi) ? Double.NaN : tLo + (target - hLo) * (tHi - tLo) / (hHi - hLo);
                if (!(next > tLo && next < tHi)) next = 0.5 * (tLo + tHi);
            }
            tA = t;
            hA = h;
            if (Math.abs(next - t) <= 1e-10 * Math.max(sigma, t)) return next;
            t = next;
        }
        return t;
    }

    /* ------------------------------------------------------------------ */
    /* Fits to data                                                        */
    /* ------------------------------------------------------------------ */

    /** A least-squares fit of model(x; p) to y ± ey (ey null: unit errors, the covariance scaled by χ²/ndf). */
    public static Fit curveFit(Model model, double[] x, double[] y, double[] ey, double[] p0) {
        final int n = x.length;
        final ToDoubleFunction<double[]> chi2 = p -> {
            double s = 0;
            for (int k = 0; k < n; k++) {
                final double r = y[k] - model.at(x[k], p);
                s += ey == null ? r * r : r * r / (ey[k] * ey[k]);
            }
            return s;
        };
        final Fit fit = minimize(chi2, p0, null, 1.0, null, true);
        final int ndf = n - p0.length;
        if (ey == null && ndf > 0) {
            final double scale = fit.fval / ndf;
            final double[][] cov = Linalg.copy(fit.cov);
            for (double[] row : cov) for (int b = 0; b < row.length; b++) row[b] *= scale;
            final double[] errors = new double[p0.length];
            for (int a = 0; a < errors.length; a++) errors[a] = Math.sqrt(Math.max(0, cov[a][a]));
            return new Fit(fit.params, errors, cov, fit.fval, fit.edm, fit.calls, fit.valid, fit.fval, ndf, Double.NaN);
        }
        return fit.withChi2(fit.fval, ndf);
    }

    /** An unbinned maximum-likelihood fit of a normalized density pdf(x; p) to the values. */
    public static Fit nllFit(Model pdf, double[] data, double[] p0) {
        final ToDoubleFunction<double[]> nll = p -> {
            double s = 0;
            for (double v : data) {
                final double d = pdf.at(v, p);
                if (!(d > 0)) return Double.POSITIVE_INFINITY;
                s -= Math.log(d);
            }
            return s;
        };
        return minimize(nll, p0, null, 0.5, null, true);
    }

    /** The expected count of a bin: the model's density integrated by Simpson's rule. */
    static double binIntegral(Model model, double a, double b, double[] p) {
        return (model.at(a, p) + 4 * model.at(0.5 * (a + b), p) + model.at(b, p)) / 6 * (b - a);
    }

    /**
     * A binned Poisson likelihood fit of a density model(x; p) (events per unit of x) to the counts of a histogram;
     * its χ² is twice the negative log-likelihood ratio to the saturated model.
     */
    public static Fit poissonFit(Model model, double[] edges, double[] counts, double[] p0) {
        if (edges.length != counts.length + 1) throw new IllegalArgumentException("n bins need n + 1 edges");
        final ToDoubleFunction<double[]> nll = p -> {
            double s = 0;
            for (int k = 0; k < counts.length; k++) {
                final double e = binIntegral(model, edges[k], edges[k + 1], p);
                final double c = counts[k];
                if (c > 0) {
                    if (!(e > 0)) return Double.POSITIVE_INFINITY;
                    s += e - c + c * Math.log(c / e);
                } else {
                    s += e;
                }
            }
            return s;
        };
        final Fit fit = minimize(nll, p0, null, 0.5, null, true);
        return fit.withChi2(2 * fit.fval, counts.length - p0.length);
    }

    /** The fitted curve at the points xs and its error band: {y, error}, the covariance carried to each point. */
    public static double[][] fitBand(Model model, double[] xs, double[] p, double[][] cov) {
        final int np = p.length;
        final double[] d = new double[np];
        for (int a = 0; a < np; a++) d[a] = cov[a][a] > 0 ? Math.sqrt(cov[a][a]) : 0;
        final double[][] corr = new double[np][np];
        for (int a = 0; a < np; a++) {
            for (int b = 0; b < np; b++) corr[a][b] = d[a] > 0 && d[b] > 0 ? cov[a][b] / (d[a] * d[b]) : 0;
        }
        final Derivatives.Propagated r = Derivatives.propagate(u -> {
            final double[] q = p.clone();
            for (int a = 0; a < np; a++) q[a] = p[a] + d[a] * u[a];
            final double[] y = new double[xs.length];
            for (int k = 0; k < xs.length; k++) y[k] = model.at(xs[k], q);
            return y;
        }, new double[np], corr, null);
        return new double[][]{r.y(), r.errors()};
    }
}
