package com.sphere.core.geant4;

import java.util.List;

/**
 * The electromagnetic physics of one material, tabulated for {@link EmCascade} on a grid of energies from 1 keV to
 * 1 TeV: what Geant4's standard electromagnetic physics computes for electrons, positrons and photons, from the same
 * formulas, without its data files.
 *
 * <ul>
 * <li>Pair production and bremsstrahlung: the Bethe–Heitler cross sections with the screening functions of Butcher and
 *     Messel and the Coulomb correction of Davies, Bethe and Maximon above 50 MeV (G4BetheHeitlerModel,
 *     G4eBremsstrahlungModel of Geant4 9; EGS4). Photons above the production cut are made one by one, those below are
 *     a continuous loss.</li>
 * <li>Compton scattering: Klein–Nishina, free electrons.</li>
 * <li>Photoelectric absorption: σ = 1800 b (Z/82)⁴ (E/100 keV)^-2.5 above the K edge, steeper below 100 keV, divided by
 *     the K jump below it; within 10 % of NIST's XCOM for lead, tungsten, copper and silicon from 50 keV to 1 MeV.</li>
 * <li>Ionization: the restricted stopping powers of Berger and Seltzer for electrons (Møller) and positrons (Bhabha)
 *     with Sternheimer's density effect (G4MollerBhabhaModel), and the δ-rays above the cut one by one.</li>
 * </ul>
 *
 * <p>The cuts follow Geant4's range cut: δ-rays are made when they would travel further than the range cut, and an
 * electron is stopped where it would not leave a tenth of its layer.
 */
final class EmPhysics {
    static final double ME = 0.51099895;
    /** Classical electron radius, mm. */
    static final double RE = 2.8179403262e-12;
    static final double ALPHA = 7.2973525693e-3;
    static final double TWOPI_MC2_RE2 = 2 * Math.PI * ME * RE * RE;
    /** A barn in mm². */
    static final double BARN = 1e-22;

    static final double EMIN = 1e-3;
    static final int PER_DECADE = 32;
    static final int N = 9 * PER_DECADE + 1;
    static final double LN_EMIN = Math.log(EMIN);
    static final double STEP = Math.log(10) / PER_DECADE;

    final Material material;
    final String name;
    /** mm, MeV/mm for a minimum-ionizing particle, g/cm³. */
    final double x0, mip, density;
    /** Electrons per mm³. */
    final double ne;
    /** The kinetic energy above which δ-rays are made, the one below which an electron stops, MeV. */
    final double tCut, tTrack;
    /** Bremsstrahlung photons are made above kCut; photons below gCut are absorbed where they are. */
    final double kCut = 0.1, gCut = 0.02;

    final double[] muPe = new double[N], muCompton = new double[N], muPair = new double[N];
    final double[] lossE = new double[N], lossP = new double[N];
    final double[] rangeE = new double[N], rangeP = new double[N];
    final double[] muBrem = new double[N], muMoller = new double[N], muBhabha = new double[N];
    /** Bohr's variance of the restricted loss per mm, MeV²/mm. */
    final double[] bohr = new double[N];
    /** An upper bound of the material's pair-production density over ε at each energy, for sampling. */
    final double[] pairTop = new double[N];

    // the elements
    final int[] z;
    final double[] atoms, cbrt, fc, xi, weight;
    private final double iMeV;

    /**
     * The tables of a material in a layer of the given thickness, mm: δ-rays are made above the energy whose range is
     * min(0.7 mm, thickness / 3), and an electron stops below the one whose range is min(0.1 mm, thickness / 10).
     */
    EmPhysics(Material m, double thickness) {
        material = m;
        name = m.name();
        x0 = m.radiationLength();
        density = m.densityGcm3();
        ne = m.electronDensity();
        mip = BeamPhysics.mipDedx(m);
        iMeV = BeamPhysics.meanExcitation(m);
        final List<Element> els = m.elements();
        final double[] apv = m.atomsPerVolume();
        z = new int[els.size()];
        atoms = new double[els.size()];
        cbrt = new double[els.size()];
        fc = new double[els.size()];
        xi = new double[els.size()];
        weight = new double[els.size()];
        double wsum = 0;
        for (int i = 0; i < z.length; i++) {
            z[i] = els.get(i).z;
            atoms[i] = apv[i];
            cbrt[i] = Math.cbrt(z[i]);
            fc[i] = coulomb(z[i]);
            xi[i] = Math.log(1440 / (cbrt[i] * cbrt[i])) / (Math.log(183 / cbrt[i]) - fc[i]);
            weight[i] = atoms[i] * z[i] * (z[i] + xi[i]) * (Math.log(183 / cbrt[i]) - fc[i]);
            wsum += weight[i];
        }
        for (int i = 0; i < z.length; i++) {
            weight[i] /= wsum;
        }
        // The cuts need the range, the range needs the cut: the range is taken first with a high cut, where the
        // restricted and the full losses agree for the low energies the cuts are at.
        fillLosses(10);
        final double cutRange = Math.min(0.7, thickness / 3);
        final double stopRange = Math.min(0.1, thickness / 10);
        tCut = Math.max(0.01, energyAtRange(cutRange, false));
        final double stop = Math.max(0.01, energyAtRange(stopRange, false));
        fillLosses(tCut);
        tTrack = Math.min(stop, tCut);
        for (int i = 0; i < N; i++) {
            final double e = energy(i);
            double pe = 0, pair = 0, brem = 0, top = 0;
            for (int k = 0; k < z.length; k++) {
                pe += atoms[k] * photoelectric(z[k], e) * BARN;
                pair += atoms[k] * pairPerAtom(k, e);
                brem += atoms[k] * bremPerAtom(k, e, kCut);
                top += atoms[k] * pairDensityTop(k, e);
            }
            muPe[i] = pe;
            muCompton[i] = ne * kleinNishina(e);
            muPair[i] = pair;
            muBrem[i] = brem;
            pairTop[i] = top;
            muMoller[i] = ne * moller(e, tCut);
            muBhabha[i] = ne * bhabha(e, tCut);
        }
    }

    /** The losses and ranges with δ-rays above cut made one by one. */
    private void fillLosses(double cut) {
        for (int i = 0; i < N; i++) {
            final double t = energy(i);
            double soft = 0;
            for (int k = 0; k < z.length; k++) {
                soft += atoms[k] * softRadiation(k, t, kCut);
            }
            lossE[i] = collision(t, cut, true) + soft;
            lossP[i] = collision(t, cut, false) + soft;
            final double tau = t / ME, gamma = tau + 1, beta2 = tau * (tau + 2) / (gamma * gamma);
            bohr[i] = TWOPI_MC2_RE2 * ne * Math.min(cut, t) * (1 - beta2 / 2) / beta2;
        }
        range(lossE, rangeE);
        range(lossP, rangeP);
    }

    private static void range(double[] loss, double[] out) {
        out[0] = EMIN / Math.max(loss[0], 1e-12) / 2;
        for (int i = 1; i < N; i++) {
            final double a = energy(i - 1), b = energy(i);
            // the integral of dT / L(T), trapezoids in T
            out[i] = out[i - 1] + 0.5 * (b - a) * (1 / Math.max(loss[i - 1], 1e-12) + 1 / Math.max(loss[i], 1e-12));
        }
    }

    /** The grid's energies, MeV. */
    static final double[] GRID = new double[N];

    static {
        for (int i = 0; i < N; i++) {
            GRID[i] = Math.exp(LN_EMIN + i * STEP);
        }
    }

    static double energy(int i) {
        return GRID[i];
    }

    // ------------------------------------------------------------------
    // Lookups: the table position of an energy, then a linear reading
    // ------------------------------------------------------------------

    /** The fractional grid position of an energy. */
    static double at(double e) {
        final double p = (Math.log(e) - LN_EMIN) / STEP;
        return p < 0 ? 0 : Math.min(p, N - 1.000001);
    }

    static double read(double[] t, double p) {
        final int i = (int) p;
        final double f = p - i;
        return t[i] + f * (t[i + 1] - t[i]);
    }

    /** The kinetic energy with this range left, searched down from the grid point near: the step's start. */
    double energyAtRange(double r, boolean positron, int near) {
        final double[] t = positron ? rangeP : rangeE;
        int i = Math.min(near, N - 2);
        while (i > 0 && t[i] > r) {
            i--;
        }
        if (t[i] > r) {
            return EMIN * r / t[0];
        }
        while (i < N - 2 && t[i + 1] <= r) {
            i++;
        }
        final double f = Math.max(0, Math.min(1, (r - t[i]) / (t[i + 1] - t[i])));
        return GRID[i] + f * (GRID[i + 1] - GRID[i]);
    }

    /** The kinetic energy at which an electron (or positron) has this range left. */
    double energyAtRange(double r, boolean positron) {
        final double[] t = positron ? rangeP : rangeE;
        if (r <= t[0]) {
            return EMIN * r / t[0];
        }
        int lo = 0, hi = N - 1;
        if (r >= t[hi]) {
            return energy(hi);
        }
        while (hi - lo > 1) {
            final int mid = (lo + hi) >>> 1;
            if (t[mid] <= r) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        final double f = (r - t[lo]) / (t[hi] - t[lo]);
        return energy(lo) + f * (energy(hi) - energy(lo));
    }

    // ------------------------------------------------------------------
    // Photons
    // ------------------------------------------------------------------

    /** Klein–Nishina's total cross section per electron, mm². */
    static double kleinNishina(double e) {
        final double k = e / ME;
        if (k < 1e-4) {
            return 8 * Math.PI / 3 * RE * RE * (1 - 2 * k);
        }
        final double l = Math.log(1 + 2 * k);
        return 2 * Math.PI * RE * RE * ((1 + k) / (k * k) * (2 * (1 + k) / (1 + 2 * k) - l / k) + l / (2 * k)
            - (1 + 3 * k) / ((1 + 2 * k) * (1 + 2 * k)));
    }

    /** The photoelectric cross section per atom, barn. */
    static double photoelectric(int z, double e) {
        final double edge = 13.6e-6 * (z - 1) * (z - 1);
        double s = 1800 * Math.pow(z / 82.0, 4) * (e >= 0.1 ? Math.pow(e / 0.1, -2.5) : Math.pow(e / 0.1, -2.8));
        if (e < edge) {
            s /= 4.7;
        }
        return s;
    }

    /** Davies, Bethe and Maximon's Coulomb correction. */
    static double coulomb(int z) {
        final double a2 = ALPHA * z * ALPHA * z;
        return a2 * (1 / (1 + a2) + 0.20206 - 0.0369 * a2 + 0.0083 * a2 * a2 - 0.002 * a2 * a2 * a2);
    }

    /** Butcher and Messel's screening functions. */
    static double phi1(double d) {
        return d <= 1 ? 20.867 - 3.242 * d + 0.625 * d * d : 21.12 - 4.184 * Math.log(d + 0.952);
    }

    static double phi2(double d) {
        return d <= 1 ? 20.209 - 1.930 * d - 0.086 * d * d : 21.12 - 4.184 * Math.log(d + 0.952);
    }

    /** F(Z)/2 of the Bethe–Heitler formulas: the screening's ln Z, and the Coulomb correction blended in near 50 MeV. */
    private double half(int k, double e) {
        final double w = Math.max(0, Math.min(1, (e - 20) / 60));
        return 4.0 / 3 * Math.log(z[k]) + 4 * fc[k] * w;
    }

    /** dσ/dε of pair production on element k by a photon of energy e, per atom, mm². */
    double pairDensity(int k, double e, double eps) {
        final double d = 136 * ME / (cbrt[k] * e * eps * (1 - eps));
        final double f = half(k, e);
        final double v = (eps * eps + (1 - eps) * (1 - eps)) * (phi1(d) - f) + 2.0 / 3 * eps * (1 - eps) * (phi2(d) - f);
        return Math.max(0, ALPHA * RE * RE * z[k] * (z[k] + xi[k]) * v);
    }

    private double pairDensityTop(int k, double e) {
        if (e <= 2 * ME * 1.0001) {
            return 0;
        }
        final double lo = ME / e;
        double top = 0;
        for (int i = 0; i <= 40; i++) {
            top = Math.max(top, pairDensity(k, e, lo + (0.5 - lo) * i / 40));
        }
        return top;
    }

    /** The pair-production cross section per atom, mm². */
    double pairPerAtom(int k, double e) {
        if (e <= 2 * ME * 1.0001) {
            return 0;
        }
        final double lo = ME / e;
        return 2 * gauss(x -> pairDensity(k, e, x), lo, 0.5);
    }

    // ------------------------------------------------------------------
    // Electrons and positrons
    // ------------------------------------------------------------------

    /** k dσ/dk of bremsstrahlung on element k, per atom, mm²: an electron of total energy e, a photon of y = k / e. */
    double bremShape(int k, double e, double y) {
        if (y >= 1) {
            return 0;
        }
        final double d = 136 * ME / (cbrt[k] * e) * y / (1 - y);
        final double f = half(k, e);
        final double v = (1 + (1 - y) * (1 - y)) * (phi1(d) - f) - 2.0 / 3 * (1 - y) * (phi2(d) - f);
        return Math.max(0, ALPHA * RE * RE * z[k] * (z[k] + xi[k]) * v);
    }

    /** The cross section per atom for a photon above cut from an electron of kinetic energy t, mm². */
    double bremPerAtom(int k, double t, double cut) {
        if (t <= cut) {
            return 0;
        }
        final double e = t + ME;
        // in ln k, where k dσ/dk is smooth
        return gauss(u -> bremShape(k, e, Math.exp(u) / e), Math.log(cut), Math.log(t));
    }

    /** The energy radiated below the cut per mm per atom, MeV mm². */
    double softRadiation(int k, double t, double cut) {
        final double top = Math.min(t, cut);
        if (top <= 0) {
            return 0;
        }
        final double e = t + ME;
        return gauss(x -> bremShape(k, e, x / e), 0, top);
    }

    /** The restricted collision stopping power, MeV/mm: Berger and Seltzer, as G4MollerBhabhaModel computes it. */
    double collision(double t, double cut, boolean electron) {
        final double tau = t / ME, gamma = tau + 1, gamma2 = gamma * gamma, bg2 = tau * (tau + 2), beta2 = bg2 / gamma2;
        final double eexc = iMeV / ME, eexc2 = eexc * eexc;
        final double d = Math.min(cut, electron ? 0.5 * t : t) / ME;
        double dedx;
        if (electron) {
            dedx = Math.log(2.0 * (tau + 2.0) / eexc2) - 1.0 - beta2 + Math.log((tau - d) * d) + tau / (tau - d)
                + (0.5 * d * d + (2.0 * tau + 1.) * Math.log(1. - d / tau)) / gamma2;
        } else {
            final double d2 = d * d * 0.5, d3 = d2 * d / 1.5, d4 = d3 * d * 0.75, y = 1.0 / (1.0 + gamma);
            dedx = Math.log(2.0 * (tau + 2.0) / eexc2) + Math.log(tau * d)
                - beta2 * (tau + 2.0 * d - y * (3.0 * d2 + y * (d - d3 + y * (d2 - tau * d3 + d4)))) / tau;
        }
        dedx -= BeamPhysics.densityEffect(material, iMeV, Math.log10(Math.sqrt(bg2)));
        dedx *= TWOPI_MC2_RE2 * ne / beta2;
        return Math.max(dedx, 1e-9);
    }

    /** Møller's cross section per electron for a δ-ray above cut, mm². */
    static double moller(double t, double cut) {
        final double tmax = 0.5 * t;
        if (cut >= tmax) {
            return 0;
        }
        final double xmin = cut / t, xmax = tmax / t, tau = t / ME, gam = tau + 1, gamma2 = gam * gam;
        final double beta2 = tau * (tau + 2) / gamma2, gg = (2.0 * gam - 1.0) / gamma2;
        final double cross = ((xmax - xmin) * (1.0 - gg + 1.0 / (xmin * xmax) + 1.0 / ((1.0 - xmin) * (1.0 - xmax)))
            - gg * Math.log(xmax * (1.0 - xmin) / (xmin * (1.0 - xmax)))) / beta2;
        return Math.max(0, cross * TWOPI_MC2_RE2 / t);
    }

    /** Bhabha's cross section per electron for a δ-ray above cut, mm². */
    static double bhabha(double t, double cut) {
        if (cut >= t) {
            return 0;
        }
        final double xmin = cut / t, xmax = 1, tau = t / ME, gam = tau + 1, gamma2 = gam * gam;
        final double beta2 = tau * (tau + 2) / gamma2;
        final double y = 1.0 / (1.0 + gam), y2 = y * y, y12 = 1.0 - 2.0 * y, b1 = 2.0 - y2, b2 = y12 * (3.0 + y2);
        final double y122 = y12 * y12, b4 = y122 * y12, b3 = b4 + y122;
        final double cross = (xmax - xmin) * (1.0 / (beta2 * xmin * xmax) + b2 - 0.5 * b3 * (xmin + xmax)
            + b4 * (xmin * xmin + xmin * xmax + xmax * xmax) / 3.0) - b1 * Math.log(xmax / xmin);
        return Math.max(0, cross * TWOPI_MC2_RE2 / t);
    }

    /** The full collision stopping power, MeV/mm, for the critical energy. */
    double collisionFull(double t) {
        return collision(t, t, true);
    }

    /** The full radiative stopping power, MeV/mm. */
    double radiativeFull(double t) {
        double s = 0;
        for (int k = 0; k < z.length; k++) {
            s += atoms[k] * softRadiation(k, t, t);
        }
        return s;
    }

    // ------------------------------------------------------------------
    // Quadrature
    // ------------------------------------------------------------------

    private static final double[] GX, GW;

    static {
        // 24-point Gauss–Legendre nodes, computed once by Newton's method on the Legendre polynomial
        final int n = 24;
        GX = new double[n];
        GW = new double[n];
        for (int i = 0; i < n; i++) {
            double x = Math.cos(Math.PI * (i + 0.75) / (n + 0.5));
            for (int it = 0; it < 100; it++) {
                double p0 = 1, p1 = x;
                for (int k = 2; k <= n; k++) {
                    final double p2 = ((2 * k - 1) * x * p1 - (k - 1) * p0) / k;
                    p0 = p1;
                    p1 = p2;
                }
                final double dp = n * (x * p1 - p0) / (x * x - 1);
                final double dx = p1 / dp;
                x -= dx;
                if (Math.abs(dx) < 1e-15) {
                    double q0 = 1, q1 = x;
                    for (int k = 2; k <= n; k++) {
                        final double q2 = ((2 * k - 1) * x * q1 - (k - 1) * q0) / k;
                        q0 = q1;
                        q1 = q2;
                    }
                    final double d = n * (x * q1 - q0) / (x * x - 1);
                    GX[i] = x;
                    GW[i] = 2 / ((1 - x * x) * d * d);
                    break;
                }
            }
        }
    }

    /** ∫ f from a to b, in four Gauss–Legendre panels. */
    static double gauss(java.util.function.DoubleUnaryOperator f, double a, double b) {
        final int panels = 4;
        final double h = (b - a) / (2 * panels);
        double s = 0;
        for (int p = 0; p < panels; p++) {
            final double m = a + (b - a) * (p + 0.5) / panels;
            for (int i = 0; i < GX.length; i++) {
                s += GW[i] * f.applyAsDouble(m + h * GX[i]);
            }
        }
        return s * h;
    }

    /** The critical energy, MeV: where the collision loss per radiation length equals the energy (Rossi). */
    double criticalEnergy() {
        double lo = 1, hi = 400;
        for (int it = 0; it < 60; it++) {
            final double mid = Math.sqrt(lo * hi);
            if (collisionFull(mid) * x0 > mid) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return Math.sqrt(lo * hi);
    }
}
