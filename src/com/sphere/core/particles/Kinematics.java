package com.sphere.core.particles;

/**
 * The relativistic kinematics the reasoner needs, in MeV: the momentum of a two-body decay, the area of a
 * three-body Dalitz plot, the threshold of a reaction on a target at rest and in a collider, how fast a particle
 * made in a reaction can be at most, and the beam energy that makes it that fast.
 */
public final class Kinematics {

    private Kinematics() {
    }

    /** Källén's function λ(a, b, c) = a² + b² + c² − 2ab − 2bc − 2ca. */
    public static double kallen(double a, double b, double c) {
        return a * a + b * b + c * c - 2 * a * b - 2 * b * c - 2 * c * a;
    }

    /** The momentum of each product of a two-body decay M → m1 m2 in its rest frame; NaN when it is closed. */
    public static double pStar(double m, double m1, double m2) {
        if (m < m1 + m2) {
            return Double.NaN;
        }
        final double l = kallen(m * m, m1 * m1, m2 * m2);
        return Math.sqrt(Math.max(l, 0)) / (2 * m);
    }

    /**
     * The area of the Dalitz plot of M → m1 m2 m3, in MeV⁴: the three-body phase space up to a constant, for a
     * constant matrix element.
     */
    public static double dalitzArea(double m, double m1, double m2, double m3) {
        if (m <= m1 + m2 + m3) {
            return 0;
        }
        final double lo = (m1 + m2) * (m1 + m2);
        final double hi = (m - m3) * (m - m3);
        final int n = 400;
        double sum = 0;
        for (int i = 0; i <= n; i++) {
            final double s12 = lo + (hi - lo) * i / n;
            final double w = (i == 0 || i == n) ? 1 : (i % 2 == 1 ? 4 : 2);
            sum += w * range23(m, m1, m2, m3, s12);
        }
        return sum * (hi - lo) / n / 3;
    }

    private static double range23(double m, double m1, double m2, double m3, double s12) {
        final double m12 = Math.sqrt(s12);
        final double e2 = (s12 - m1 * m1 + m2 * m2) / (2 * m12);
        final double e3 = (m * m - s12 - m3 * m3) / (2 * m12);
        final double p2 = Math.sqrt(Math.max(e2 * e2 - m2 * m2, 0));
        final double p3 = Math.sqrt(Math.max(e3 * e3 - m3 * m3, 0));
        final double max = (e2 + e3) * (e2 + e3) - (p2 - p3) * (p2 - p3);
        final double min = (e2 + e3) * (e2 + e3) - (p2 + p3) * (p2 + p3);
        return Math.max(max - min, 0);
    }

    /**
     * The total energy a beam particle of mass ma needs to make products of total mass sum on a particle of mass
     * mb at rest: (sum² − ma² − mb²) / (2 mb), or ma when the reaction gives energy instead of taking it.
     */
    public static double thresholdEnergy(double ma, double mb, double sum) {
        if (sum <= ma + mb) {
            return ma;
        }
        final double e = (sum * sum - ma * ma - mb * mb) / (2 * mb);
        return Math.max(e, ma);
    }

    public static double momentum(double energy, double mass) {
        return Math.sqrt(Math.max(energy * energy - mass * mass, 0));
    }

    public static double energy(double momentum, double mass) {
        return Math.sqrt(momentum * momentum + mass * mass);
    }

    /**
     * The largest momentum, in the laboratory, that a particle of mass m1 made in a + b → 1 + X can have, when a has
     * total energy ea, b is at rest and X weighs at least mx: particle 1 thrown forward at the end of its range.
     */
    public static double maxLabMomentum(double ma, double mb, double ea, double m1, double mx) {
        final double s = ma * ma + mb * mb + 2 * ea * mb;
        final double rs = Math.sqrt(s);
        if (rs < m1 + mx) {
            return Double.NaN;
        }
        final double pstar = Math.sqrt(Math.max(kallen(s, m1 * m1, mx * mx), 0)) / (2 * rs);
        final double estar = Math.sqrt(pstar * pstar + m1 * m1);
        final double gamma = (ea + mb) / rs;
        final double betaGamma = momentum(ea, ma) / rs;
        return gamma * pstar + betaGamma * estar;
    }

    /**
     * The beam energy (total, MeV) at which a + b → 1 + X first makes particle 1 with the laboratory momentum
     * wanted: the smallest primary energy that can feed a secondary beam of that momentum.
     */
    public static double beamEnergyFor(double ma, double mb, double m1, double mx, double wanted) {
        double lo = thresholdEnergy(ma, mb, m1 + mx);
        double hi = Math.max(lo * 2, 2 * wanted + ma + 10);
        int guard = 0;
        while (!(maxLabMomentum(ma, mb, hi, m1, mx) >= wanted) && guard++ < 200) {
            hi *= 2;
        }
        for (int i = 0; i < 200; i++) {
            final double mid = 0.5 * (lo + hi);
            final double p = maxLabMomentum(ma, mb, mid, m1, mx);
            if (!(p >= wanted)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return hi;
    }

    /** The mean distance, in meters, that a particle of momentum p (MeV) flies before it decays. */
    public static double decayLength(Particle p, double momentum) {
        if (p.stable()) {
            return Double.POSITIVE_INFINITY;
        }
        if (Double.isNaN(p.lifetime()) || p.mass() <= 0) {
            return Double.NaN;
        }
        return momentum / p.mass() * p.cTau();
    }
}
