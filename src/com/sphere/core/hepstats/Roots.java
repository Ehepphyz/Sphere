package com.sphere.core.hepstats;

import java.util.function.DoubleUnaryOperator;

/**
 * One-dimensional roots and minima: inverse quadratic interpolation and the secant kept in a bracket that bisection
 * narrows (for a root), parabolas through three points and golden sections (for a minimum). Written out step by step
 * so that the four languages of Hepstats take the same path.
 */
public final class Roots {

    private Roots() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    private static final double GOLD = 0.3819660112501051;

    /** A root of f in [a, b], where f changes sign, to within tol; NaN when it does not change sign. */
    public static double zero(DoubleUnaryOperator f, double a, double b, double tol) {
        double fa = f.applyAsDouble(a);
        double fb = f.applyAsDouble(b);
        if (fa == 0) return a;
        if (fb == 0) return b;
        if (Double.isNaN(fa) || Double.isNaN(fb) || (fa > 0) == (fb > 0)) return Double.NaN;
        double c = b;
        double fc = fb;
        double d = b - a;
        double e = d;
        for (int it = 0; it < 300; it++) {
            if ((fb > 0 && fc > 0) || (fb < 0 && fc < 0)) {
                c = a;
                fc = fa;
                d = b - a;
                e = d;
            }
            if (Math.abs(fc) < Math.abs(fb)) {
                a = b;
                b = c;
                c = a;
                fa = fb;
                fb = fc;
                fc = fa;
            }
            final double tol1 = 2 * Special.EPS * Math.abs(b) + 0.5 * tol;
            final double xm = 0.5 * (c - b);
            if (Math.abs(xm) <= tol1 || fb == 0) return b;
            if (Math.abs(e) >= tol1 && Math.abs(fa) > Math.abs(fb)) {
                final double s = fb / fa;
                double p;
                double q;
                if (a == c) {
                    p = 2 * xm * s;
                    q = 1 - s;
                } else {
                    final double qq = fa / fc;
                    final double r = fb / fc;
                    p = s * (2 * xm * qq * (qq - r) - (b - a) * (r - 1));
                    q = (qq - 1) * (r - 1) * (s - 1);
                }
                if (p > 0) q = -q;
                p = Math.abs(p);
                final double min1 = 3 * xm * q - Math.abs(tol1 * q);
                final double min2 = Math.abs(e * q);
                if (2 * p < Math.min(min1, min2)) {
                    e = d;
                    d = p / q;
                } else {
                    d = xm;
                    e = d;
                }
            } else {
                d = xm;
                e = d;
            }
            a = b;
            fa = fb;
            b += Math.abs(d) > tol1 ? d : (xm >= 0 ? tol1 : -tol1);
            fb = f.applyAsDouble(b);
            if (Double.isNaN(fb)) return Double.NaN;
        }
        return b;
    }

    /** The minimum of f in [a, b], which holds a single one, to within tol. */
    public static double minimum(DoubleUnaryOperator f, double a, double b, double tol) {
        final double sqrtEps = 1.4901161193847656e-8;
        double x = a + GOLD * (b - a);
        double w = x;
        double v = x;
        double fx = f.applyAsDouble(x);
        double fw = fx;
        double fv = fx;
        double d = 0;
        double e = 0;
        for (int it = 0; it < 500; it++) {
            final double xm = 0.5 * (a + b);
            final double tol1 = sqrtEps * Math.abs(x) + tol / 3;
            final double tol2 = 2 * tol1;
            if (Math.abs(x - xm) <= tol2 - 0.5 * (b - a)) break;
            boolean golden = true;
            if (Math.abs(e) > tol1) {
                double r = (x - w) * (fx - fv);
                double q = (x - v) * (fx - fw);
                double p = (x - v) * q - (x - w) * r;
                q = 2 * (q - r);
                if (q > 0) p = -p;
                else q = -q;
                final double etemp = e;
                e = d;
                if (Math.abs(p) < Math.abs(0.5 * q * etemp) && p > q * (a - x) && p < q * (b - x)) {
                    d = p / q;
                    final double u = x + d;
                    if (u - a < tol2 || b - u < tol2) d = xm >= x ? tol1 : -tol1;
                    golden = false;
                }
            }
            if (golden) {
                e = x >= xm ? a - x : b - x;
                d = GOLD * e;
            }
            final double u = Math.abs(d) >= tol1 ? x + d : x + (d >= 0 ? tol1 : -tol1);
            final double fu = f.applyAsDouble(u);
            if (fu <= fx) {
                if (u >= x) a = x;
                else b = x;
                v = w;
                fv = fw;
                w = x;
                fw = fx;
                x = u;
                fx = fu;
            } else {
                if (u < x) a = u;
                else b = u;
                if (fu <= fw || w == x) {
                    v = w;
                    fv = fw;
                    w = u;
                    fw = fu;
                } else if (fu <= fv || v == x || v == w) {
                    v = u;
                    fv = fu;
                }
            }
        }
        return x;
    }
}
