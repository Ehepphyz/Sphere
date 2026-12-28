package com.sphere.core.geant4;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Generative design of an electromagnetic calorimeter: from what it must do (the resolution at an energy, the share of
 * the shower it keeps, its depth, its mass, its face), every structure of a large space is weighed — six homogeneous
 * media, five absorbers with three active media in uniform stacks and in graded ones (a finer front where the shower
 * grows, a coarser back where it dies), every thickness, every depth, every face — and the designs no other beats on
 * resolution, depth and mass at once, the Pareto front, are returned and written as G4editor designs.
 *
 * <p>A design is judged first by a fast model:
 * <ul>
 * <li>the sampling term, a = 1.90 x^0.943 (t_s dE/dx_s)^-0.562 f^0.339 Z^-0.458 at 1 GeV, x the absorber in X0, t_s
 *     dE/dx_s what a minimum-ionizing particle leaves in an active layer (MeV), f the sampling fraction for it, Z the
 *     absorber's: fitted to {@link EmCascade} over 90 stacks of five absorbers and three active media, within 3.7 %
 *     (Wigmans' 2.7 % √(d/f) is off by factors 0.35 to 1.9 over the same stacks);</li>
 * <li>the longitudinal leakage and its fluctuation from GFLASH's profiles with their correlated fluctuations of ln T
 *     and ln α (Grindhammer and Peters, hep-ex/0001020), 64 showers of the profile each time;</li>
 * <li>the lateral leakage from the Molière radius, as Physics Live reads it.</li>
 * </ul>
 * Then designs spread along the front are simulated shower by shower with {@link EmCascade}, and what the showers show
 * corrects the model for their materials before the space is weighed again, until the front's designs have all been
 * simulated: the model searches, the simulation judges.
 */
public final class CaloDesigner {
    private CaloDesigner() {
    }

    /** What the calorimeter must do; NaN leaves an ask out. */
    public static final class Request {
        public String particle = "e-";
        /** MeV. */
        public double energy = 50_000;
        /** σ/E at the energy, at most. */
        public double resolution = Double.NaN;
        /** The mean share of the energy kept, at least. */
        public double containment = 0.95;
        /** mm, kg, mm (side of the square face). */
        public double depth = Double.NaN, mass = Double.NaN, face = Double.NaN;
        /** A readout term added to the sampling ones (photostatistics, noise): its stochastic term at 1 GeV. */
        public double readout = 0;
        /** The most readout layers of a sampling stack: each is a plane of channels to pay for. */
        public int layers = 120;
        public boolean simulate = true;
        public int picks = 8, rounds = 4;
        public long seed = 1;
        /** Only these media (NIST names or common names), when not empty; never those. */
        public Set<String> only = new LinkedHashSet<>(), without = new LinkedHashSet<>();

        boolean photon() {
            return particle.equals("gamma");
        }

        /** The resolution asked, or, when none was, 20 %/√E: past it a stack is no longer an EM calorimeter. */
        double resolutionLimit() {
            return Double.isNaN(resolution) ? 0.20 / Math.sqrt(energy / 1000) : resolution;
        }

        int kind() {
            return particle.equals("gamma") ? EmCascade.GAMMA : particle.equals("e+") ? EmCascade.POSITRON
                : EmCascade.ELECTRON;
        }
    }

    // ------------------------------------------------------------------
    // The media
    // ------------------------------------------------------------------

    /** A medium of the catalog and what the model reads of it. */
    static final class Medium {
        final String nist, label, word;
        /** What a person may call it. */
        final Set<String> names = new HashSet<>();
        final Material material;
        final double x0, rho, mip, ec, z, rm;
        /** A homogeneous medium's own stochastic term, as measured, and where. */
        final double own;
        final String source;

        Medium(MaterialTable t, String nist, String label, String word, double own, String source) {
            this.nist = nist;
            this.label = label;
            this.word = word;
            this.own = own;
            this.source = source;
            names.add(nist.toLowerCase(Locale.ROOT));
            names.add(label.toLowerCase(Locale.ROOT));
            names.add(word.toLowerCase(Locale.ROOT));
            material = t.material(nist);
            x0 = material.radiationLength();
            rho = material.densityGcm3();
            mip = BeamPhysics.mipDedx(material);
            ec = material.criticalEnergy();
            z = material.zEffective();
            rm = material.moliereRadius();
        }
    }

    private static final double[][] ACTIVE_T = {{1, 1.5, 2, 3, 4, 5, 6}, {1, 1.5, 2, 2.5, 3, 4, 5}, {0.2, 0.3, 0.5, 0.75}};
    private static final double[] ABSORBER_X0 = {0.15, 0.2, 0.25, 0.3, 0.4, 0.5, 0.6, 0.8, 1.0, 1.25, 1.5};
    private static final double[] FACE_RM = {1.5, 2, 2.5, 3, 4};
    private static final double[] GRADED_MULT = {2, 3};
    private static final double[] GRADED_SPLIT = {5, 8, 11};

    private static Medium named(Medium m, String... more) {
        for (String s : more) {
            m.names.add(s);
        }
        return m;
    }

    static List<Medium> crystals(MaterialTable t) {
        return List.of(
            named(new Medium(t, "G4_PbWO4", "PbWO4", "lead tungstate", 0.028, "CMS ECAL"), "pwo"),
            named(new Medium(t, "G4_BGO", "BGO", "bismuth germanate", 0.016, "L3")),
            named(new Medium(t, "G4_CESIUM_IODIDE", "CsI", "cesium iodide", 0.020, "KTeV"),
                "caesium iodide"),
            named(new Medium(t, "G4_GLASS_LEAD", "lead glass", "lead glass", 0.05, "OPAL"), "leadglass", "glass"),
            named(new Medium(t, "G4_lKr", "LKr", "liquid krypton", 0.032, "NA48"), "krypton"));
    }

    static List<Medium> absorbers(MaterialTable t) {
        return List.of(
            named(new Medium(t, "G4_Pb", "lead", "lead", 0, ""), "pb"),
            named(new Medium(t, "G4_W", "tungsten", "tungsten", 0, ""), "w"),
            named(new Medium(t, "G4_Cu", "copper", "copper", 0, ""), "cu"),
            named(new Medium(t, "G4_Fe", "iron", "iron", 0, ""), "fe", "steel"),
            named(new Medium(t, "G4_U", "uranium", "depleted uranium", 0, ""), "u", "du"));
    }

    static List<Medium> actives(MaterialTable t) {
        return List.of(
            named(new Medium(t, "G4_PLASTIC_SC_VINYLTOLUENE", "scintillator", "plastic scintillator", 0, ""), "scint",
                "plastic"),
            named(new Medium(t, "G4_lAr", "LAr", "liquid argon", 0, ""), "argon", "lar"),
            named(new Medium(t, "G4_Si", "silicon", "silicon", 0, ""), "si"));
    }

    private static boolean wanted(Request q, Medium m) {
        return named(q.only, m);
    }

    private static boolean named(Set<String> words, Medium m) {
        for (String w : words) {
            if (m.names.contains(w.toLowerCase(Locale.ROOT).trim())) {
                return true;
            }
        }
        return false;
    }

    /** Whether a word names a medium of the catalog. */
    public static boolean knows(String word) {
        final MaterialTable t = new MaterialTable();
        for (List<Medium> l : List.of(crystals(t), absorbers(t), actives(t))) {
            for (Medium m : l) {
                if (m.names.contains(word.toLowerCase(Locale.ROOT).trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Every name the catalog knows, for the help. */
    public static List<String> mediaNames() {
        final MaterialTable t = new MaterialTable();
        final List<String> out = new ArrayList<>();
        for (List<Medium> l : List.of(crystals(t), absorbers(t), actives(t))) {
            for (Medium m : l) {
                out.add(m.label);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Structures
    // ------------------------------------------------------------------

    static final int CRYSTAL = 0, UNIFORM = 1, GRADED = 2;

    /** What is fixed before the depth and the face: the media, the thicknesses, the front section of a graded stack. */
    static final class Structure {
        final int kind;
        final Medium absorber, active;
        final double tA, tS, tA2;
        final int front;
        // derived: per period of each section, X0 and mm; the front's effective medium
        final double xp, xp2, period, period2, x0eff, ecEff, rmEff, rmEff2, zEff, aFit, aFit2, fMip, fMip2, tail;
        double[][] flash;
        double flashEnergy = Double.NaN;

        Structure(int kind, Medium absorber, Medium active, double tA, double tS, double tA2, int front) {
            this.kind = kind;
            this.absorber = absorber;
            this.active = active;
            this.tA = tA;
            this.tS = tS;
            this.tA2 = tA2;
            this.front = front;
            if (kind == CRYSTAL) {
                xp = 1;
                xp2 = 1;
                period = absorber.x0;
                period2 = absorber.x0;
                x0eff = absorber.x0;
                ecEff = absorber.ec;
                rmEff = absorber.rm;
                rmEff2 = absorber.rm;
                zEff = absorber.z;
                aFit = 0;
                aFit2 = 0;
                fMip = 1;
                fMip2 = 1;
                tail = tail(this);
                return;
            }
            xp = tA / absorber.x0 + tS / active.x0;
            period = tA + tS;
            xp2 = kind == GRADED ? tA2 / absorber.x0 + tS / active.x0 : xp;
            period2 = kind == GRADED ? tA2 + tS : period;
            x0eff = period / xp;
            ecEff = x0eff * (tA * absorber.ec / absorber.x0 + tS * active.ec / active.x0) / period;
            rmEff = BeamPhysics.ES * x0eff / ecEff;
            final double x0b = period2 / xp2;
            final double ecb = x0b * (tA2() * absorber.ec / absorber.x0 + tS * active.ec / active.x0) / period2;
            rmEff2 = BeamPhysics.ES * x0b / ecb;
            final double ma = absorber.rho * tA, ms = active.rho * tS;
            zEff = (ma * absorber.z + ms * active.z) / (ma + ms);
            fMip = tS * active.mip / (tS * active.mip + tA * absorber.mip);
            fMip2 = tS * active.mip / (tS * active.mip + tA2() * absorber.mip);
            aFit = sampling(tA / absorber.x0, tS * active.mip, fMip, absorber.z);
            aFit2 = sampling(tA2() / absorber.x0, tS * active.mip, fMip2, absorber.z);
            tail = tail(this);
        }

        double tA2() {
            return kind == GRADED ? tA2 : tA;
        }

        String key() {
            return kind == CRYSTAL ? absorber.nist : absorber.nist + "+" + active.nist;
        }

        private String code;

        /** The structure whatever its depth and face. */
        String code() {
            if (code == null) {
                code = key() + "|" + kind + "|" + tA + "|" + tS + "|" + tA2 + "|" + front;
            }
            return code;
        }

        String media() {
            return kind == CRYSTAL ? absorber.label : absorber.label + "/" + active.label;
        }
    }

    /**
     * What a shower leaves in the active layers over what a minimum-ionizing particle would, e/mip: soft photons die
     * in high-Z absorber before they reach the active layer. Fitted to EmCascade over the same 90 stacks, within 4 %.
     */
    static double eOverMip(double z, double f, double x) {
        return Math.exp(0.1733 - 0.1408 * Math.log(z) - 0.0442 * Math.log(f) - 0.0796 * Math.log(x));
    }

    /** The sampling term at 1 GeV of the fit to the Monte Carlo. */
    static double sampling(double x, double mipLayer, double f, double z) {
        return Math.exp(0.6439) * Math.pow(x, 0.9427) * Math.pow(mipLayer, -0.5622) * Math.pow(f, 0.3386)
            * Math.pow(z, -0.4575);
    }

    // ------------------------------------------------------------------
    // GFLASH, with fluctuations
    // ------------------------------------------------------------------

    private static final int K = 64;
    private static final double[] Z1 = new double[K], Z2 = new double[K], U3 = new double[K];

    static {
        // fixed quasi-random draws, the same for every design, so that designs are compared on the same showers
        for (int i = 0; i < K; i++) {
            final double u1 = (i + 0.5) / K, u2 = halton(i + 1, 3), u3 = halton(i + 1, 5);
            final double rr = Math.sqrt(-2 * Math.log(u1));
            Z1[i] = rr * Math.cos(2 * Math.PI * u2);
            Z2[i] = rr * Math.sin(2 * Math.PI * u2);
            U3[i] = u3;
        }
    }

    private static double halton(int i, int b) {
        double f = 1, r = 0;
        while (i > 0) {
            f /= b;
            r += f * (i % b);
            i /= b;
        }
        return r;
    }

    /**
     * Per drawn shower: GFLASH's α, β and the photon's conversion depth, at an energy (MeV). What leaks is the deposited
     * energy, so the profile is GFLASH's for a homogeneous medium of the stack's average properties (its corrections
     * for sampling describe the visible signal instead). Its tail decays no faster than the most penetrating photons
     * the shower carries, those at the minimum of the medium's attenuation (3.7 X0 deep in PbWO4, 4.3 X0 in lead), which
     * also tames GFLASH's draws of α near 1. With both, EmCascade's leakage from 8 to 25 X0 and 1 to 20 GeV, in PbWO4,
     * lead/scintillator and uranium/silicon, is met within 11 % on average and its spread within 18 %.
     */
    static double[][] flash(Structure s, double energy, boolean photon) {
        final double lny = Math.log(Math.max(energy / s.ecEff, 1.0001));
        final double tmax = Math.max(lny - 0.858, 0.3);
        final double alpha = Math.max(0.21 + (0.492 + 2.38 / Math.max(s.zEff, 1)) * lny, 1.05);
        final double sT = 1 / Math.max(0.5, -1.4 + 1.26 * lny);
        final double sA = 1 / Math.max(0.5, -0.58 + 0.86 * lny);
        final double rho = Math.max(-0.95, Math.min(0.95, 0.705 - 0.023 * lny));
        final double mT = Math.log(tmax), mA = Math.log(alpha);
        final double[][] out = new double[3][K];
        for (int i = 0; i < K; i++) {
            final double lt = mT + sT * Z1[i];
            final double la = mA + sA * (rho * Z1[i] + Math.sqrt(1 - rho * rho) * Z2[i]);
            final double a = Math.max(1.05, Math.exp(la)), t = Math.max(0.3, Math.exp(lt));
            out[0][i] = a;
            out[1][i] = Math.max(s.tail, (a - 1) / t);
            out[2][i] = photon ? -9.0 / 7.0 * Math.log(U3[i]) : 0;
        }
        return out;
    }

    /** A medium's total photon attenuation coefficient (1/mm) on EmPhysics's energy grid, once per medium. */
    private static final Map<String, double[]> ATTENUATION = new java.util.concurrent.ConcurrentHashMap<>();

    static double[] attenuation(Medium m) {
        return ATTENUATION.computeIfAbsent(m.nist, n -> {
            final EmPhysics p = new EmPhysics(m.material, 10);
            final double[] mu = new double[EmPhysics.N];
            for (int i = 0; i < mu.length; i++) {
                mu[i] = p.muPe[i] + p.muCompton[i] + p.muPair[i];
            }
            return mu;
        });
    }

    /** The slowest decay of a shower's tail, per X0: the least attenuation the stack offers a photon, times X0. */
    static double tail(Structure s) {
        final double[] a = attenuation(s.absorber), b = s.kind == CRYSTAL ? a : attenuation(s.active);
        double least = Double.MAX_VALUE;
        for (int i = 0; i < a.length; i++) {
            least = Math.min(least, s.kind == CRYSTAL ? a[i] : (s.tA * a[i] + s.tS * b[i]) / (s.tA + s.tS));
        }
        return least * s.x0eff;
    }

    /** The regularized lower incomplete gamma function, tabulated: GFLASH's profile integrated. */
    private static final class Gamma {
        static final double DA = 0.04, DX = 0.1;
        static final int NA = 500, NX = 1200;
        static final float[] T = new float[NA * NX];

        static {
            for (int i = 0; i < NA; i++) {
                final double a = 1 + i * DA;
                for (int j = 0; j < NX; j++) {
                    T[i * NX + j] = (float) BeamPhysics.gammaP(a, j * DX);
                }
            }
        }

        static double p(double a, double x) {
            if (x <= 0) {
                return 0;
            }
            final double fa = (a - 1) / DA, fx = x / DX;
            if (fa >= NA - 1 || fx >= NX - 1) {
                return fx >= NX - 1 && a < 40 ? 1 : BeamPhysics.gammaP(a, x);
            }
            final int i = (int) Math.max(0, fa), j = (int) fx;
            final double u = Math.max(0, fa) - i, v = fx - j;
            final int k = i * NX + j;
            final double p0 = T[k] + v * (T[k + 1] - T[k]);
            final double p1 = T[k + NX] + v * (T[k + NX + 1] - T[k + NX]);
            return p0 + u * (p1 - p0);
        }
    }

    // ------------------------------------------------------------------
    // The model's verdict on one design
    // ------------------------------------------------------------------

    /**
     * Model corrections learnt from the showers: the sampling term and the leakage, per structure simulated, and per
     * medium or pair of media for the structures of theirs not simulated.
     */
    static final class Corrections {
        final Map<String, Double> sampling = new LinkedHashMap<>(), leakage = new LinkedHashMap<>();
        final Map<String, Double> samplingOf = new HashMap<>(), leakageOf = new HashMap<>();
        /** Per structure, its designs simulated: layers, half-width, and their own leakage ratio. */
        final Map<String, List<double[]>> exact = new HashMap<>();

        double s(Structure s) {
            final Double v = samplingOf.get(s.code());
            return v != null ? v : sampling.getOrDefault(s.key(), 1.0);
        }

        /** The leakage ratio: the design's own when it was simulated, else its structure's, else its media's. */
        double l(Structure s, int layers, double half) {
            final List<double[]> mine = exact.get(s.code());
            if (mine != null) {
                for (double[] e : mine) {
                    if (e[0] == layers && e[1] == half) {
                        return e[2];
                    }
                }
            }
            final Double v = leakageOf.get(s.code());
            return v != null ? v : leakage.getOrDefault(s.key(), 1.0);
        }
    }

    /** What the model says of a design at an energy. */
    static final class Score {
        double depth, x0, perArea, mass, longitudinal, spread, lateral, containment, stochastic, leak, resolution,
            frontShare;
        int layers;
    }

    /** The model at an energy, for a structure with n layers (the back's, graded) and a face half-width. */
    static Score score(Structure s, int n, double half, double energy, boolean photon, double readout, Corrections k,
                       double[][] fl) {
        final Score r = new Score();
        shape(r, s, n, fl != null ? fl : flash(s, energy, photon));
        face(r, s, half, energy, readout, k);
        return r;
    }

    /** The part of the model the face leaves alone: the depth, the longitudinal leakage and its spread. */
    static void shape(Score r, Structure s, int n, double[][] g) {
        if (s.kind == CRYSTAL) {
            r.depth = s.tA;
            r.x0 = s.tA / s.absorber.x0;
            r.perArea = s.tA * s.absorber.rho;
            r.layers = 1;
        } else {
            final int nf = s.kind == GRADED ? s.front : 0;
            r.depth = nf * s.period + n * s.period2;
            r.x0 = nf * s.xp + n * s.xp2;
            r.perArea = (nf * s.tA + n * s.tA2()) * s.absorber.rho + (nf + n) * s.tS * s.active.rho;
            r.layers = nf + n;
        }
        double m = 0, m2 = 0, fr = 0;
        final double split = s.kind == GRADED ? s.front * s.xp : 0;
        for (int i = 0; i < K; i++) {
            final double f = Gamma.p(g[0][i], g[1][i] * (r.x0 - g[2][i]));
            m += f;
            m2 += f * f;
            if (split > 0) {
                fr += Gamma.p(g[0][i], g[1][i] * (split - g[2][i]));
            }
        }
        m /= K;
        r.spread = Math.sqrt(Math.max(0, m2 / K - m * m));
        r.frontShare = s.kind == GRADED && m > 0 ? Math.min(1, fr / K / m) : 1;
        r.longitudinal = m;
    }

    /**
     * The part of the model the face sets: the mass, the lateral leakage, and the resolution. The lateral leakage L
     * fluctuates by (0.055 + 0.08 L) √(L/E[GeV]): fitted to EmCascade's showers in PbWO4, lead/scintillator and
     * tungsten/silicon, from 0.1 % to 25 % leaked and 1 to 20 GeV, within 15 %.
     */
    static void face(Score r, Structure s, double half, double energy, double readout, Corrections k) {
        final double m = r.longitudinal, sd = r.spread;
        r.mass = 4 * half * half * r.perArea * 1e-6;
        if (s.kind == CRYSTAL) {
            // the crystals leave their wrapping gaps empty
            final int n = crystalsPerSide(2 * half, s.absorber.rm);
            final double fill = 1 - GAP / (2 * half / n);
            r.mass *= fill * fill;
        }
        final double rm = s.kind == GRADED ? r.frontShare * s.rmEff + (1 - r.frontShare) * s.rmEff2 : s.rmEff;
        r.lateral = BeamPhysics.lateralFraction(half * 2 / Math.sqrt(Math.PI), rm);
        final double kl = k.l(s, r.layers, half);
        r.containment = Math.max(0, 1 - kl * (1 - m * r.lateral));
        final double eg = energy / 1000;
        double a2;
        if (s.kind == CRYSTAL) {
            a2 = s.absorber.own * s.absorber.own;
        } else {
            final double ks = k.s(s);
            a2 = ks * ks * (r.frontShare * s.aFit * s.aFit + (1 - r.frontShare) * s.aFit2 * s.aFit2)
                + readout * readout;
        }
        r.stochastic = Math.sqrt(a2);
        final double leaked = Math.max(0, 1 - r.lateral);
        final double lat = (0.055 + 0.08 * leaked) * Math.sqrt(leaked / eg);
        final double lon = m > 0 ? kl * sd / m : 1;
        r.leak = Math.sqrt(lon * lon + lat * lat);
        r.resolution = Math.sqrt(a2 / eg + r.leak * r.leak);
    }

    // ------------------------------------------------------------------
    // Designs and results
    // ------------------------------------------------------------------

    /** What the showers showed of a design, and how far the model was from them. */
    static final class Showers {
        String key, structure;
        double stochastic = Double.NaN, stochasticError, containment, containmentError, energyB, resolutionB,
            resolutionBError, modelStochastic, modelContainment, millis, visible;
        int countA, countB, layers;
        double half;

        /** The showers' sampling term over the model's, with its relative error; their leakage over the model's. */
        double samplingRatio() {
            return stochastic > 0 && modelStochastic > 0 ? stochastic / modelStochastic : Double.NaN;
        }

        double leakageRatio() {
            final double lm = 1 - modelContainment, ls = 1 - containment;
            return lm > 0.003 && ls > 0.003 ? ls / lm : Double.NaN;
        }
    }

    /** A design: a structure, its layers, its face. */
    public static final class Design {
        final Structure s;
        final int n;
        final double half;
        Score model;
        Showers showers;
        int number;
        String file;

        Design(Structure s, int n, double half) {
            this.s = s;
            this.n = n;
            this.half = half;
        }

        String code() {
            return s.code() + "|" + n + "|" + half;
        }

        /** The structure in a line: "40 × (2.0 mm lead + 4.0 mm scintillator)". */
        String structure() {
            if (s.kind == CRYSTAL) {
                return String.format(Locale.ROOT, "%s, %s long", s.absorber.label, mm(s.tA));
            }
            if (s.kind == UNIFORM) {
                return String.format(Locale.ROOT, "%d × (%s %s + %s %s)", n, mm(s.tA), s.absorber.label, mm(s.tS),
                    s.active.label);
            }
            return String.format(Locale.ROOT, "%d × (%s %s + %s %s), then %d × (%s + %s)", s.front, mm(s.tA),
                s.absorber.label, mm(s.tS), s.active.label, n, mm(s.tA2), mm(s.tS));
        }

        boolean simulated() {
            return showers != null;
        }

        /** The stochastic term: the model's, which matches the showers' once a design has been simulated. */
        double stochastic(Request q) {
            return model.stochastic;
        }

        double resolution(Request q) {
            return model.resolution;
        }

        /** The statistical error of the showers' sampling term, carried to σ/E. */
        double resolutionError(Request q) {
            if (showers == null || !(showers.stochastic > 0)) {
                return Double.NaN;
            }
            final double a = model.stochastic, sampled = Math.sqrt(Math.max(0, a * a - q.readout * q.readout));
            final double eg = q.energy / 1000;
            return sampled * sampled * (showers.stochasticError / showers.stochastic) / eg / model.resolution;
        }

        double containment(Request q) {
            if (showers != null && Math.abs(showers.energyB - q.energy) < 1e-6) {
                return showers.containment;
            }
            return model.containment;
        }
    }

    /** What the search found. */
    public static final class Result {
        public final Request request;
        final List<Design> front = new ArrayList<>(), picks = new ArrayList<>();
        /** Feasible designs drawn for the picture's cloud: depth mm, resolution, mass kg. */
        final List<double[]> cloud = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        Corrections corrections = new Corrections();
        long weighed, feasible;
        int rounds, simulated, structures, setAside;
        double millis, searchMillis;

        Result(Request q) {
            request = q;
        }

        public boolean found() {
            return !picks.isEmpty();
        }

        public List<String> files() {
            final List<String> out = new ArrayList<>();
            for (Design d : picks) {
                if (d.file != null) {
                    out.add(d.file);
                }
            }
            return out;
        }
    }

    // ------------------------------------------------------------------
    // The search
    // ------------------------------------------------------------------

    /** Weighs the design space, simulates along the front, corrects, and weighs again. */
    public static Result design(Request q, Consumer<String> progress) {
        final long t0 = System.nanoTime();
        final Result out = new Result(q);
        if (!(q.particle.equals("e-") || q.particle.equals("e+") || q.particle.equals("gamma"))) {
            throw new IllegalArgumentException("an electromagnetic calorimeter is designed for e-, e+ or gamma, not "
                + q.particle);
        }
        if (!(q.energy >= 100 && q.energy <= 1e6)) {
            throw new IllegalArgumentException("the energy must lie between 100 MeV and 1 TeV");
        }
        final MaterialTable t = new MaterialTable();
        final List<Structure> structs = structures(q, t);
        out.structures = structs.size();
        if (structs.isEmpty()) {
            throw new IllegalArgumentException("no medium of the catalog is left"
                + (q.only.isEmpty() ? "" : " among " + String.join(", ", q.only))
                + (q.without.isEmpty() ? "" : " without " + String.join(", ", q.without)));
        }
        final Map<String, Showers> seen = new HashMap<>();
        Corrections k = new Corrections();
        Sweep sw;
        // the model searches, the showers judge what it picks, and it searches again with what they taught it, until
        // what it picks has all been judged
        for (int round = 1; ; round++) {
            final long s0 = System.nanoTime();
            sw = sweep(q, structs, k);
            out.searchMillis += (System.nanoTime() - s0) / 1e6;
            if (sw.front.isEmpty() || !q.simulate) {
                break;
            }
            final List<Design> picks = pick(sw.front, q.picks);
            final List<Design> fresh = new ArrayList<>();
            for (Design d : picks) {
                if (!seen.containsKey(d.code())) {
                    fresh.add(d);
                }
            }
            if (fresh.isEmpty() || round > Math.max(1, q.rounds)) {
                break;
            }
            out.rounds = round;
            if (progress != null) {
                progress.accept(String.format(Locale.ROOT, "round %d: %,d designs weighed, %,d on the front; simulating "
                    + "%d of them", round, sw.weighed, sw.front.size(), fresh.size()));
            }
            for (Design d : fresh) {
                final Showers sh = simulate(d, q, q.seed + seen.size() * 7919L);
                seen.put(d.code(), sh);
                out.simulated++;
            }
            k = learn(seen);
        }
        out.corrections = k;
        out.weighed = sw.weighed;
        out.feasible = sw.feasible;
        out.cloud.addAll(sw.cloud);
        out.front.addAll(sw.front);
        if (sw.front.isEmpty()) {
            out.notes.addAll(sw.why);
            out.millis = (System.nanoTime() - t0) / 1e6;
            return out;
        }
        final List<Design> picks = pick(sw.front, q.picks);
        if (q.simulate) {
            // what the rounds left unsimulated is simulated now; a design that falls short of the asks once its
            // showers are known is set aside
            final List<Design> fresh = new ArrayList<>();
            for (Design d : picks) {
                if (!seen.containsKey(d.code())) {
                    fresh.add(d);
                }
            }
            if (!fresh.isEmpty()) {
                for (Design d : fresh) {
                    seen.put(d.code(), simulate(d, q, q.seed + seen.size() * 7919L));
                    out.simulated++;
                }
                k = learn(seen);
                out.corrections = k;
                for (Iterator<Design> it = picks.iterator(); it.hasNext(); ) {
                    final Design d = it.next();
                    d.model = score(d.s, d.n, d.half, q.energy, q.photon(), q.readout, k, d.s.flash);
                    if (!meets(d.model, q)) {
                        it.remove();
                        out.setAside++;
                    }
                }
            }
        }
        for (Design d : picks) {
            d.showers = seen.get(d.code());
        }
        picks.sort((a, b) -> Double.compare(a.resolution(q), b.resolution(q)));
        for (int i = 0; i < picks.size(); i++) {
            picks.get(i).number = i + 1;
        }
        out.picks.addAll(picks);
        out.millis = (System.nanoTime() - t0) / 1e6;
        return out;
    }

    /** Every structure of the space the request allows. */
    static List<Structure> structures(Request q, MaterialTable t) {
        final List<Structure> out = new ArrayList<>();
        for (Medium c : crystals(t)) {
            if ((q.only.isEmpty() || wanted(q, c)) && !named(q.without, c)) {
                out.add(new Structure(CRYSTAL, c, c, 0, 0, 0, 0));
            }
        }
        final List<Medium> acts = actives(t);
        final List<Medium> abss = absorbers(t);
        // named absorbers with any active medium, named active media behind any absorber, or both named
        final boolean anyAbs = abss.stream().anyMatch(m -> wanted(q, m));
        final boolean anyAct = acts.stream().anyMatch(m -> wanted(q, m));
        if (!q.only.isEmpty() && !anyAbs && !anyAct) {
            return out;
        }
        for (Medium a : abss) {
            if (anyAbs && !wanted(q, a) || named(q.without, a)) {
                continue;
            }
            for (int ai = 0; ai < acts.size(); ai++) {
                final Medium s = acts.get(ai);
                if (anyAct && !wanted(q, s) || named(q.without, s)) {
                    continue;
                }
                for (double xa : ABSORBER_X0) {
                    final double tA = Math.round(xa * a.x0 * 100) / 100.0;
                    for (double tS : ACTIVE_T[ai]) {
                        out.add(new Structure(UNIFORM, a, s, tA, tS, 0, 0));
                        for (double mult : GRADED_MULT) {
                            final double tA2 = Math.round(mult * tA * 100) / 100.0;
                            if (tA2 / a.x0 > 3) {
                                continue;
                            }
                            for (double split : GRADED_SPLIT) {
                                final double xp = tA / a.x0 + tS / s.x0;
                                final int nf = (int) Math.round(split / xp);
                                if (nf >= 2) {
                                    out.add(new Structure(GRADED, a, s, tA, tS, tA2, nf));
                                }
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    /** The depths tried, in X0. */
    private static final double[] DEPTHS;

    static {
        final List<Double> d = new ArrayList<>();
        for (double x = 6; x <= 30.001; x += 0.5) {
            d.add(x);
        }
        for (double x = 32; x <= 44.001; x += 2) {
            d.add(x);
        }
        DEPTHS = d.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /** One pass over the space: what meets the asks, its Pareto front, and why nothing does when nothing does. */
    private static final class Sweep {
        final List<Design> front = new ArrayList<>();
        final List<double[]> cloud = new ArrayList<>();
        final List<String> why = new ArrayList<>();
        long weighed, feasible, tooMany;
    }

    private static Sweep sweep(Request q, List<Structure> structs, Corrections k) {
        final Sweep sw = new Sweep();
        int cap = 1 << 16, count = 0;
        float[] res = new float[cap], dep = new float[cap], mass = new float[cap];
        int[] st = new int[cap], ns = new int[cap];
        float[] halves = new float[cap];
        final SplittableRandom pickCloud = new SplittableRandom(5);
        // the best each ask can reach among designs that meet the others, for when nothing meets them all
        final double[] best = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -1};
        final Score r = new Score();
        for (int si = 0; si < structs.size(); si++) {
            final Structure s = structs.get(si);
            if (s.flash == null || s.flashEnergy != q.energy) {
                s.flash = flash(s, q.energy, q.photon());
                s.flashEnergy = q.energy;
            }
            final double[] halfs;
            if (!Double.isNaN(q.face)) {
                halfs = new double[] {q.face / 2};
            } else {
                halfs = new double[FACE_RM.length];
                for (int i = 0; i < FACE_RM.length; i++) {
                    halfs[i] = Math.round(FACE_RM[i] * s.rmEff) * 1.0;
                }
            }
            int lastN = -1;
            for (double target : DEPTHS) {
                final int n;
                if (s.kind == CRYSTAL) {
                    n = (int) Math.round(target * 2);
                } else if (s.kind == UNIFORM) {
                    n = (int) Math.round(target / s.xp);
                } else {
                    n = (int) Math.round((target - s.front * s.xp) / s.xp2);
                }
                if (n < (s.kind == CRYSTAL ? 1 : 2) || n == lastN) {
                    continue;
                }
                lastN = n;
                final Structure use = s.kind == CRYSTAL ? crystalOf(s, n / 2.0 * s.absorber.x0) : s;
                shape(r, use, n, s.flash);
                if (r.layers > q.layers) {
                    sw.tooMany += halfs.length;
                    continue;
                }
                for (double half : halfs) {
                    face(r, use, half, q.energy, q.readout, k);
                    sw.weighed++;
                    final boolean okR = r.resolution <= q.resolutionLimit();
                    final boolean okC = r.containment >= q.containment;
                    final boolean okD = Double.isNaN(q.depth) || r.depth <= q.depth;
                    final boolean okM = Double.isNaN(q.mass) || r.mass <= q.mass;
                    if (okC && okD && okM) {
                        best[0] = Math.min(best[0], r.resolution);
                    }
                    if (okR && okD && okM) {
                        best[3] = Math.max(best[3], r.containment);
                    }
                    if (okR && okC && okM) {
                        best[1] = Math.min(best[1], r.depth);
                    }
                    if (okR && okC && okD) {
                        best[2] = Math.min(best[2], r.mass);
                    }
                    if (!(okR && okC && okD && okM)) {
                        continue;
                    }
                    sw.feasible++;
                    if (count == cap) {
                        cap *= 2;
                        res = Arrays.copyOf(res, cap);
                        dep = Arrays.copyOf(dep, cap);
                        mass = Arrays.copyOf(mass, cap);
                        st = Arrays.copyOf(st, cap);
                        ns = Arrays.copyOf(ns, cap);
                        halves = Arrays.copyOf(halves, cap);
                    }
                    res[count] = (float) r.resolution;
                    dep[count] = (float) r.depth;
                    mass[count] = (float) r.mass;
                    st[count] = si;
                    ns[count] = n;
                    halves[count] = (float) half;
                    count++;
                    // a reservoir of 4000 for the picture
                    if (sw.cloud.size() < 4000) {
                        sw.cloud.add(new double[] {r.depth, r.resolution, r.mass});
                    } else {
                        final long j = pickCloud.nextLong(sw.feasible);
                        if (j < 4000) {
                            sw.cloud.set((int) j, new double[] {r.depth, r.resolution, r.mass});
                        }
                    }
                }
            }
        }
        if (count == 0) {
            why(q, best, sw);
            return sw;
        }
        // The front: by resolution, then a staircase of depth against mass
        final Integer[] order = new Integer[count];
        for (int i = 0; i < count; i++) {
            order[i] = i;
        }
        final float[] rr = res, dd = dep, mm = mass;
        Arrays.sort(order, (a, b) -> rr[a] != rr[b] ? Float.compare(rr[a], rr[b])
            : dd[a] != dd[b] ? Float.compare(dd[a], dd[b]) : Float.compare(mm[a], mm[b]));
        // a design is passed over when one at least as good in resolution is within 2 % of it, or 1 mm, in depth and
        // mass: the front keeps the trade-offs worth a look
        final TreeMap<Float, Float> stair = new TreeMap<>();
        for (int i : order) {
            final Map.Entry<Float, Float> below = stair.floorEntry(dd[i] * 1.02f + 1);
            if (below != null && below.getValue() <= mm[i] * 1.02f) {
                continue;
            }
            // not dominated: on the front; it now hides the steps it beats
            final Structure s = structs.get(st[i]);
            final Structure use = s.kind == CRYSTAL ? crystalOf(s, ns[i] / 2.0 * s.absorber.x0) : s;
            final Design d = new Design(use, ns[i], halves[i]);
            d.model = score(use, ns[i], halves[i], q.energy, q.photon(), q.readout, k, s.flash);
            sw.front.add(d);
            Map.Entry<Float, Float> above = stair.ceilingEntry(dd[i]);
            while (above != null && above.getValue() >= mm[i]) {
                stair.remove(above.getKey());
                above = stair.higherEntry(above.getKey());
            }
            stair.put(dd[i], mm[i]);
        }
        return sw;
    }

    /** Whether a design's score meets every ask. */
    static boolean meets(Score r, Request q) {
        return r.resolution <= q.resolutionLimit() && r.containment >= q.containment
            && (Double.isNaN(q.depth) || r.depth <= q.depth) && (Double.isNaN(q.mass) || r.mass <= q.mass)
            && r.layers <= q.layers;
    }

    /** A crystal structure of a given length (mm): the length is its only dimension. */
    private static Structure crystalOf(Structure s, double length) {
        final Structure c = new Structure(CRYSTAL, s.absorber, s.absorber, length, 0, 0, 0);
        c.flash = s.flash;
        c.flashEnergy = s.flashEnergy;
        return c;
    }

    /** Why nothing meets the asks: for each ask, the best the others leave reachable. */
    private static void why(Request q, double[] best, Sweep sw) {
        final List<String> out = sw.why;
        out.add("No design of the space meets every ask at once.");
        final double eg = q.energy / 1000;
        if (best[0] < Double.MAX_VALUE && best[0] > q.resolutionLimit()) {
            out.add(String.format(Locale.ROOT, "The best σ/E at %s within the other asks is %.2f %% (asked %.2f %%).",
                gev(eg), 100 * best[0], 100 * q.resolutionLimit()));
        }
        if (best[3] >= 0 && best[3] < q.containment) {
            out.add(String.format(Locale.ROOT, "The most kept within the other asks is %.1f %% (asked %.1f %%).",
                100 * best[3], 100 * q.containment));
        }
        if (!Double.isNaN(q.depth) && best[1] < Double.MAX_VALUE && best[1] > q.depth) {
            out.add(String.format(Locale.ROOT, "The shortest within the other asks is %s (asked %s).", cm(best[1]),
                cm(q.depth)));
        }
        if (!Double.isNaN(q.mass) && best[2] < Double.MAX_VALUE && best[2] > q.mass) {
            out.add(String.format(Locale.ROOT, "The lightest within the other asks is %s (asked %s).", kg(best[2]),
                kg(q.mass)));
        }
        if (sw.tooMany > 0) {
            out.add(String.format(Locale.ROOT, "%,d designs were set aside for more than %d readout layers "
                + "(layers<N to allow more).", sw.tooMany, q.layers));
        }
        if (out.size() == 1) {
            out.add("Each ask can be met alone, but not together: loosen two of them.");
        }
    }

    /**
     * Designs spread along the front: its three ends (the finest, the shortest, the lightest), its knee (the nearest the
     * ideal of all three), then the best compromise of each family of media the front holds, then of each structure
     * of theirs (uniform or graded), then the farthest from those chosen.
     */
    static List<Design> pick(List<Design> front, int count) {
        final int n = front.size();
        if (n <= count) {
            return new ArrayList<>(front);
        }
        final double[][] p = new double[n][3];
        final double[] lo = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
        final double[] hi = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (int i = 0; i < n; i++) {
            final Score s = front.get(i).model;
            p[i][0] = Math.log(s.resolution);
            p[i][1] = s.depth;
            p[i][2] = Math.log(s.mass);
            for (int j = 0; j < 3; j++) {
                lo[j] = Math.min(lo[j], p[i][j]);
                hi[j] = Math.max(hi[j], p[i][j]);
            }
        }
        for (double[] v : p) {
            for (int j = 0; j < 3; j++) {
                v[j] = hi[j] > lo[j] ? (v[j] - lo[j]) / (hi[j] - lo[j]) : 0;
            }
        }
        final List<Integer> chosen = new ArrayList<>();
        for (int j = 0; j < 3; j++) {
            int arg = 0;
            for (int i = 1; i < n; i++) {
                if (p[i][j] < p[arg][j] || p[i][j] == p[arg][j] && norm(p[i]) < norm(p[arg])) {
                    arg = i;
                }
            }
            if (!chosen.contains(arg)) {
                chosen.add(arg);
            }
        }
        int knee = 0;
        for (int i = 1; i < n; i++) {
            if (norm(p[i]) < norm(p[knee])) {
                knee = i;
            }
        }
        if (!chosen.contains(knee)) {
            chosen.add(knee);
        }
        for (int pass = 0; pass < 2 && chosen.size() < count; pass++) {
            final Map<String, Integer> best = new LinkedHashMap<>();
            final Set<String> have = new HashSet<>();
            for (int c : chosen) {
                have.add(family(front.get(c), pass));
            }
            for (int i = 0; i < n; i++) {
                final String f = family(front.get(i), pass);
                if (!have.contains(f) && (!best.containsKey(f) || norm(p[i]) < norm(p[best.get(f)]))) {
                    best.put(f, i);
                }
            }
            final List<Integer> order = new ArrayList<>(best.values());
            order.sort((a, b) -> Double.compare(norm(p[a]), norm(p[b])));
            for (int i : order) {
                if (chosen.size() < count) {
                    chosen.add(i);
                }
            }
        }
        // the rest by farthest-point sampling, resolution, the trade-off asked about, counting twice
        for (double[] v : p) {
            v[0] *= 2;
        }
        final double[] near = new double[n];
        Arrays.fill(near, Double.MAX_VALUE);
        for (int c : chosen) {
            for (int i = 0; i < n; i++) {
                near[i] = Math.min(near[i], dist(p[i], p[c]));
            }
        }
        while (chosen.size() < count) {
            int far = -1;
            for (int i = 0; i < n; i++) {
                if (!chosen.contains(i) && (far < 0 || near[i] > near[far])) {
                    far = i;
                }
            }
            if (far < 0 || near[far] <= 1e-9) {
                break;
            }
            chosen.add(far);
            for (int i = 0; i < n; i++) {
                near[i] = Math.min(near[i], dist(p[i], p[far]));
            }
        }
        final List<Design> out = new ArrayList<>();
        for (int c : chosen) {
            out.add(front.get(c));
        }
        return out;
    }

    /** A design's family: its media, then its media and structure. */
    private static String family(Design d, int pass) {
        return pass == 0 ? d.s.key() : d.s.key() + "|" + d.s.kind;
    }

    private static double norm(double[] v) {
        return Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
    }

    private static double dist(double[] a, double[] b) {
        final double x = a[0] - b[0], y = a[1] - b[1], z = a[2] - b[2];
        return Math.sqrt(x * x + y * y + z * z);
    }

    // ------------------------------------------------------------------
    // The showers
    // ------------------------------------------------------------------

    /** The slabs of a design, front to back. */
    static List<EmCascade.Slab> slabs(Design d) {
        final Structure s = d.s;
        final List<EmCascade.Slab> out = new ArrayList<>();
        if (s.kind == CRYSTAL) {
            out.add(new EmCascade.Slab(s.absorber.material, s.tA, true));
            return out;
        }
        final int nf = s.kind == GRADED ? s.front : 0;
        for (int i = 0; i < nf; i++) {
            out.add(new EmCascade.Slab(s.absorber.material, s.tA, false));
            out.add(new EmCascade.Slab(s.active.material, s.tS, true));
        }
        // the back of a graded stack calibrated to the front, as electrons would calibrate it: by the ratio of the
        // sections' visible shares of a shower
        final double w = s.kind == GRADED ? s.fMip * eOverMip(s.absorber.z, s.fMip, s.tA / s.absorber.x0)
            / (s.fMip2 * eOverMip(s.absorber.z, s.fMip2, s.tA2 / s.absorber.x0)) : 1;
        for (int i = 0; i < d.n; i++) {
            out.add(new EmCascade.Slab(s.absorber.material, s.tA2(), false));
            out.add(new EmCascade.Slab(s.active.material, s.tS, true, w));
        }
        return out;
    }

    /**
     * Showers through a design: at 1 GeV for its sampling term (300 of them, less the leakage the model gives there),
     * and at the request's energy, up to 20 GeV, for what it keeps.
     */
    static Showers simulate(Design d, Request q, long seed) {
        final long t0 = System.nanoTime();
        final EmCascade c = new EmCascade(slabs(d), d.half);
        final Showers sh = new Showers();
        sh.key = d.s.key();
        sh.structure = d.s.code();
        sh.layers = d.s.kind == CRYSTAL ? 1 : d.n + (d.s.kind == GRADED ? d.s.front : 0);
        sh.half = d.half;
        final Corrections none = new Corrections();
        if (d.s.kind != CRYSTAL) {
            final double eA = Math.min(q.energy, 1000);
            final EmCascade.Run a = c.run(q.kind(), eA, 300, seed);
            final double[] st = a.sampling();
            sh.stochastic = st[0];
            sh.stochasticError = st[1];
            sh.modelStochastic = score(d.s, d.n, d.half, eA, q.photon(), 0, none, null).stochastic;
            sh.countA = a.visible.length;
            sh.visible = EmCascade.Run.stats(a.visible)[0] / eA;
        }
        final double eB = Math.min(q.energy, 20_000);
        final int nB = eB > 5000 ? 16 : 40;
        final EmCascade.Run b = c.run(q.kind(), eB, nB, seed + 1);
        final double[] cb = b.containment();
        sh.energyB = eB;
        sh.containment = cb[0];
        sh.containmentError = cb[1];
        final double[] rb = b.resolution();
        sh.resolutionB = rb[0];
        sh.resolutionBError = rb[1];
        sh.countB = nB;
        sh.modelContainment = score(d.s, d.n, d.half, eB, q.photon(), 0, none, null).containment;
        sh.millis = (System.nanoTime() - t0) / 1e6;
        return sh;
    }

    /**
     * The corrections the showers teach: for a structure simulated, its own ratios; for the others of its media, the
     * geometric means of theirs, the leakage's drawn toward 1 while few showers back it.
     */
    private static Corrections learn(Map<String, Showers> seen) {
        final Corrections k = new Corrections();
        final Map<String, double[]> s = new LinkedHashMap<>(), l = new LinkedHashMap<>();
        final Map<String, double[]> sOf = new HashMap<>(), lOf = new HashMap<>();
        for (Showers sh : seen.values()) {
            final double rs = sh.samplingRatio(), rl = sh.leakageRatio();
            if (!Double.isNaN(rs)) {
                add(s, sh.key, Math.log(rs));
                add(sOf, sh.structure, Math.log(rs));
            }
            if (!Double.isNaN(rl)) {
                final double c = Math.max(0.2, Math.min(5, rl));
                add(l, sh.key, Math.log(c));
                add(lOf, sh.structure, Math.log(c));
                k.exact.computeIfAbsent(sh.structure, x -> new ArrayList<>()).add(new double[] {sh.layers, sh.half, c});
            }
        }
        for (Map.Entry<String, double[]> e : s.entrySet()) {
            k.sampling.put(e.getKey(), Math.exp(e.getValue()[0] / e.getValue()[1]));
        }
        for (Map.Entry<String, double[]> e : sOf.entrySet()) {
            k.samplingOf.put(e.getKey(), Math.exp(e.getValue()[0] / e.getValue()[1]));
        }
        for (Map.Entry<String, double[]> e : lOf.entrySet()) {
            k.leakageOf.put(e.getKey(), Math.exp(e.getValue()[0] / e.getValue()[1]));
        }
        for (Map.Entry<String, double[]> e : l.entrySet()) {
            final double n = e.getValue()[1];
            final double v = Math.exp(e.getValue()[0] / n * n / (n + 1));
            k.leakage.put(e.getKey(), Math.max(0.33, Math.min(3, v)));
        }
        return k;
    }

    private static void add(Map<String, double[]> m, String key, double v) {
        final double[] a = m.computeIfAbsent(key, x -> new double[2]);
        a[0] += v;
        a[1]++;
    }

    // ------------------------------------------------------------------
    // The designs as G4editor documents
    // ------------------------------------------------------------------

    /** The wrapping between two crystals, mm. */
    static final double GAP = 0.2;

    /**
     * Crystals about a Molière radius wide, as CMS's are, an odd number of them a side so that one sits on the beam's
     * axis.
     */
    static int crystalsPerSide(double side, double rm) {
        final int n = Math.max(1, (int) Math.round(side / rm));
        if (n % 2 == 1) {
            return n;
        }
        return Math.abs(side / (n - 1) - rm) <= Math.abs(side / (n + 1) - rm) ? n - 1 : n + 1;
    }

    /** Writes every design of the result as GDML in a folder: design_1.gdml and so on, by resolution. */
    public static List<Path> writeAll(Result r, Path folder) throws IOException, GeometryException {
        final List<Path> out = new ArrayList<>();
        for (Design d : r.picks) {
            out.add(write(d, r.request, folder, "design_" + d.number));
        }
        return out;
    }

    /** A folder for a request's designs that holds none yet: e-_50GeV, then e-_50GeV_2 and so on. */
    public static Path freshFolder(Path parent, Request q) {
        final String base = q.particle + "_" + Units.num(q.energy / 1000).replace('.', 'p') + "GeV";
        Path p = parent.resolve(base);
        for (int i = 2; Files.exists(p); i++) {
            p = parent.resolve(base + "_" + i);
        }
        return p;
    }

    /** Writes a design as GDML, its gun the request's beam, ready for :g4 run. */
    static Path write(Design d, Request q, Path folder, String name) throws IOException, GeometryException {
        final Geometry g = geometry(d, q);
        Files.createDirectories(folder);
        final Path p = folder.resolve(name + ".gdml");
        Gdml.write(g, p);
        d.file = p.toString();
        return p;
    }

    /** The design built in a new document, the way G4editor's templates build theirs. */
    static Geometry geometry(Design d, Request q) throws GeometryException {
        final Geometry g = Geometry.blank();
        final Structure s = d.s;
        final double side = 2 * d.half;
        double length;
        if (s.kind == CRYSTAL) {
            final int n = crystalsPerSide(side, s.absorber.rm);
            final Map<String, String> o = new LinkedHashMap<>();
            o.put("n", Integer.toString(n));
            o.put("size", Units.num(side / n - GAP) + "*mm");
            o.put("gap", Units.num(GAP) + "*mm");
            o.put("length", Units.num(s.tA) + "*mm");
            o.put("material", s.absorber.nist);
            Templates.build(g, "ecal", o, "mm");
            length = s.tA;
        } else {
            final String size = define(g, "calo_size", Units.num(side) + "*mm");
            final String act = define(g, "calo_act", Units.num(s.tS) + "*mm");
            if (s.kind == UNIFORM) {
                final String n = define(g, "calo_nLayers", Integer.toString(d.n));
                final String abs = define(g, "calo_abs", Units.num(s.tA) + "*mm");
                section(g, new String[] {"Calorimeter", "Layer", "Absorber", "Gap"}, n, abs, act, size, s, "0*mm");
                length = d.n * s.period;
            } else {
                final String nf = define(g, "front_nLayers", Integer.toString(s.front));
                final String af = define(g, "front_abs", Units.num(s.tA) + "*mm");
                final String nb = define(g, "back_nLayers", Integer.toString(d.n));
                final String ab = define(g, "back_abs", Units.num(s.tA2) + "*mm");
                section(g, new String[] {"Front", "FrontLayer", "FrontAbsorber", "FrontGap"}, nf, af, act, size, s,
                    "0*mm");
                section(g, new String[] {"Back", "BackLayer", "BackAbsorber", "BackGap"}, nb, ab, act, size, s,
                    nf + "*(" + af + "+" + act + ")");
                length = s.front * s.period + d.n * s.period2;
            }
        }
        // a world of air just larger than the calorimeter, its front face at the centre, the gun firing from the back
        // of the world along z
        final Solid w = g.world().solid();
        final double m = 1.2;
        w.set("x", Units.num(side * m) + "*mm");
        w.set("y", Units.num(side * m) + "*mm");
        w.set("z", Units.num(2 * length * m) + "*mm");
        g.setTitle(String.format(Locale.ROOT, "design %d for %s %s: %s, face %s square", d.number,
            gev(q.energy / 1000), particleName(q.particle), d.structure(), cm(2 * d.half)));
        final Map<String, String> gun = g.settings();
        gun.put("gun.particle", q.particle);
        gun.put("gun.energy", Units.num(q.energy / 1000) + "*GeV");
        gun.remove("gun.position");
        gun.put("gun.direction", "0 0 1");
        g.rebuild();
        return g;
    }

    private static String define(Geometry g, String name, String expr) {
        final String n = g.nameTaken(name) ? g.uniqueName(name) : name;
        g.addDefine(new Define(n, Define.Kind.CONSTANT, expr));
        return n;
    }

    /** A sampling section as example B4 builds it: an envelope, the layer replicated along z, the gap sensitive. */
    private static void section(Geometry g, String[] names, String n, String absT, String actT, String size,
                                Structure s, String zFront) {
        final String layerT = "(" + absT + "+" + actT + ")";
        final LogicalVolume calo = volume(g, names[0], box(size, size, n + "*" + layerT), "G4_Galactic");
        calo.setColor(0x30A0B0C0);
        final LogicalVolume layer = volume(g, names[1], box(size, size, layerT), "G4_Galactic");
        layer.setColor(0x20A0B0C0);
        layer.setVisible(false);
        final LogicalVolume abs = volume(g, names[2], box(size, size, absT), s.absorber.nist);
        final LogicalVolume act = volume(g, names[3], box(size, size, actT), s.active.nist);
        act.setSensitive(names[3] + "SD");
        g.place(abs, layer, g.uniqueName(names[2] + "_p")).setPosition("0*mm", "0*mm", "-" + actT + "/2");
        g.place(act, layer, g.uniqueName(names[3] + "_p")).setPosition("0*mm", "0*mm", absT + "/2");
        final PhysicalVolume rep = g.place(layer, calo, g.uniqueName(names[1] + "_rep"));
        final PhysicalVolume.Replica r = new PhysicalVolume.Replica();
        r.setAxis(PhysicalVolume.Replica.Axis.kZAxis);
        r.setNumber(n);
        r.setWidth(layerT);
        r.setOffset("0*mm");
        rep.setReplica(r);
        g.place(calo, g.world(), g.uniqueName(names[0] + "_p")).setPosition("0*mm", "0*mm",
            zFront + "+" + n + "*" + layerT + "/2");
    }

    private static LogicalVolume volume(Geometry g, String name, Solid s, String material) {
        final String n = g.uniqueName(name);
        s.rename(g.uniqueName(n + "_s"));
        g.addSolid(s);
        final LogicalVolume lv = new LogicalVolume(n, s, material);
        lv.setColor(MaterialColors.colorFor(material));
        g.addVolume(lv);
        return lv;
    }

    private static Solid box(String x, String y, String z) {
        final Solid s = Solids.create("box", "b");
        s.set("x", x);
        s.set("y", y);
        s.set("z", z);
        return s;
    }

    // ------------------------------------------------------------------
    // The report
    // ------------------------------------------------------------------

    static String mm(double v) {
        return v >= 100 ? String.format(Locale.ROOT, "%.0f mm", v) : v >= 10 ? String.format(Locale.ROOT, "%.1f mm", v)
            : Units.num(Math.round(v * 100) / 100.0) + " mm";
    }

    static String cm(double mmValue) {
        return String.format(Locale.ROOT, mmValue >= 1000 ? "%.0f cm" : "%.1f cm", mmValue / 10);
    }

    static String kg(double v) {
        return v >= 1000 ? String.format(Locale.ROOT, "%.2f t", v / 1000) : v >= 10
            ? String.format(Locale.ROOT, "%.0f kg", v) : String.format(Locale.ROOT, "%.1f kg", v);
    }

    static String gev(double eg) {
        return eg >= 1 ? String.format(Locale.ROOT, "%s GeV", Units.num(eg)) : String.format(Locale.ROOT, "%s MeV",
            Units.num(eg * 1000));
    }

    static String particleName(String p) {
        return switch (p) {
            case "e+" -> "positrons";
            case "gamma" -> "photons";
            default -> "electrons";
        };
    }

    /** The report, in lines. */
    public static List<String> report(Result r) {
        final Request q = r.request;
        final List<String> out = new ArrayList<>();
        final double eg = q.energy / 1000;
        out.add(String.format(Locale.ROOT, "Generative design of an electromagnetic calorimeter for %s %s", gev(eg),
            particleName(q.particle)));
        final List<String> asks = new ArrayList<>();
        if (!Double.isNaN(q.resolution)) {
            asks.add(String.format(Locale.ROOT, "σ/E ≤ %.2f %% at %s", 100 * q.resolution, gev(eg)));
        } else {
            asks.add(String.format(Locale.ROOT, "σ/E ≤ %.2f %% at %s (20 %%/√E, as none was asked)",
                100 * q.resolutionLimit(), gev(eg)));
        }
        asks.add(String.format(Locale.ROOT, "%.0f %% of the shower kept", 100 * q.containment));
        if (!Double.isNaN(q.depth)) {
            asks.add("depth ≤ " + cm(q.depth));
        }
        if (!Double.isNaN(q.mass)) {
            asks.add("mass ≤ " + kg(q.mass));
        }
        asks.add(Double.isNaN(q.face) ? "face chosen per design" : "face " + cm(q.face) + " square");
        asks.add("at most " + q.layers + " readout layers");
        if (q.readout > 0) {
            asks.add(String.format(Locale.ROOT, "readout %.1f %%/√E", 100 * q.readout));
        }
        if (!q.only.isEmpty()) {
            asks.add("only " + String.join(", ", q.only));
        }
        if (!q.without.isEmpty()) {
            asks.add("without " + String.join(", ", q.without));
        }
        out.add("Asked: " + String.join(", ", asks) + ".");
        out.add(String.format(Locale.ROOT, "Weighed %,d designs from %,d structures (crystals, uniform and graded "
            + "sampling stacks): %,d meet the asks, %,d of them on the Pareto front of resolution, depth and mass.",
            r.weighed, r.structures, r.feasible, r.front.size()));
        if (!r.found()) {
            out.addAll(r.notes);
            return out;
        }
        if (r.setAside > 0) {
            out.add(String.format(Locale.ROOT, "%d design%s the model picked last fell short of the asks once simulated "
                + "and %s set aside.", r.setAside, r.setAside > 1 ? "s" : "", r.setAside > 1 ? "were" : "was"));
        }
        if (q.simulate) {
            out.add(String.format(Locale.ROOT, "%d designs of the front simulated shower by shower; the model corrected by "
                + "what they showed and the space weighed again, %d round%s.", r.simulated, r.rounds, r.rounds > 1 ? "s"
                : ""));
        }
        out.add("");
        out.add(String.format(Locale.ROOT, "  %-2s %-30s %8s %5s %8s  %-16s %-10s %s", "#", "media", "depth", "X0",
            "mass", "σ/E at " + gev(eg), "stochastic", "kept"));
        for (Design d : r.picks) {
            final double res = d.resolution(q), err = d.resolutionError(q);
            final String rs = !Double.isNaN(err) ? String.format(Locale.ROOT, "%.2f ± %.2f %%", 100 * res, 100 * err)
                : d.simulated() ? String.format(Locale.ROOT, "%.2f %%", 100 * res)
                : String.format(Locale.ROOT, "%.2f %% (model)", 100 * res);
            out.add(String.format(Locale.ROOT, "  %-2d %-30s %8s %5.1f %8s  %-16s %-10s %.1f %%", d.number,
                d.s.media() + (d.s.kind == GRADED ? ", graded" : ""), cm(d.model.depth), d.model.x0, kg(d.model.mass), rs,
                String.format(Locale.ROOT, "%.1f %%", 100 * d.stochastic(q)), 100 * d.containment(q)));
        }
        out.add("");
        for (Design d : r.picks) {
            out.add(String.format(Locale.ROOT, "  %-2d %s, face %s square%s", d.number, d.structure(), cm(2 * d.half),
                d.file != null ? ": " + Path.of(d.file).getFileName() : ""));
        }
        out.add("");
        final List<String> crystals = new ArrayList<>();
        for (Design d : r.picks) {
            if (d.s.kind == CRYSTAL && !crystals.contains(d.s.absorber.label)) {
                crystals.add(d.s.absorber.label);
                out.add(String.format(Locale.ROOT, "%s's stochastic term %.1f %% is the medium's own, as measured by %s; "
                    + "the showers give its leakage.", d.s.absorber.label, 100 * d.s.absorber.own, d.s.absorber.source));
            }
        }
        if (q.simulate && (!r.corrections.sampling.isEmpty() || !r.corrections.leakage.isEmpty())) {
            final List<String> parts = new ArrayList<>();
            if (!r.corrections.sampling.isEmpty()) {
                parts.add("its sampling term " + factors(r.corrections.sampling));
            }
            if (!r.corrections.leakage.isEmpty()) {
                parts.add("its leakage " + factors(r.corrections.leakage));
            }
            out.add("The showers corrected the model, " + String.join("; ", parts) + ".");
        }
        out.add("The sampling term is the stack's alone: readout, noise and calibration add to it (readout=…%"
            + " adds a stochastic term).");
        out.add(q.simulate ? String.format(Locale.ROOT, "Searched in %.1f s, simulated in %.1f s.", r.searchMillis / 1000,
            (r.millis - r.searchMillis) / 1000) : String.format(Locale.ROOT, "Searched in %.1f s.", r.millis / 1000));
        return out;
    }

    private static String factors(Map<String, Double> m) {
        final List<String> c = new ArrayList<>();
        for (Map.Entry<String, Double> e : m.entrySet()) {
            c.add(String.format(Locale.ROOT, "%s ×%.2f", label(e.getKey()), e.getValue()));
        }
        return String.join(", ", c);
    }

    private static String label(String key) {
        final MaterialTable t = new MaterialTable();
        final Map<String, String> names = new HashMap<>();
        for (Medium m : crystals(t)) {
            names.put(m.nist, m.label);
        }
        for (Medium m : absorbers(t)) {
            names.put(m.nist, m.label);
        }
        for (Medium m : actives(t)) {
            names.put(m.nist, m.label);
        }
        final StringBuilder b = new StringBuilder();
        for (String part : key.split("\\+")) {
            b.append(b.length() > 0 ? "/" : "").append(names.getOrDefault(part, part));
        }
        return b.toString();
    }
}
