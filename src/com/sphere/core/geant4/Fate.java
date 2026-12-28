package com.sphere.core.geant4;

import com.sphere.core.particles.DecayKit;
import com.sphere.core.particles.Particle;
import com.sphere.core.particles.ParticleCatalog;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.DoubleUnaryOperator;
import java.util.stream.IntStream;

/**
 * The fate of a particle sent into a design: whether it decays in flight, meets a nucleus or comes to rest, what its
 * daughters do in turn, and what gets out. Thousands of particles take about a second, enough to prepare a Geant4 run
 * and to check what it gives.
 *
 * <p>Each particle goes straight along its own line through the design's volumes, walked by the editor's navigator.
 * Three clocks are drawn when it starts and run down along that line together:
 * <ul>
 * <li>its proper time, an exponential of mean cτ;</li>
 * <li>the interaction lengths it crosses, an exponential of mean 1;</li>
 * <li>its range.</li>
 * </ul>
 * The nearest of the three ends the flight. A charged particle slows down, and a slow particle ages faster per
 * millimetre. Its range and the proper time it takes to stop are therefore tables per material and per mass, from
 * Bethe's stopping power with Sternheimer's density effect, and a muon's radiation, integrated down to rest. The decay
 * point is read from them exactly, wherever the particle is in its slowing down. One draw of Bohr's range straggling
 * stretches the whole range of a track, which gives a Bragg peak its width.
 *
 * <p>Nuclear interactions take the nucleon's inelastic cross sections from the PDG's nuclear interaction lengths. Pions,
 * kaons and antinucleons take theirs from the nucleon's by the ratio the absorption measurements show. Interactions
 * cease below 20 MeV, where a hadron stops before it meets a nucleus and a neutron is only moderated.
 *
 * <p>At rest:
 * <ul>
 * <li>a μ⁻ is caught on an atom in proportion to its charge (Fermi and Teller), then captured by the nucleus or decays,
 * from measured lifetimes, or Primakoff's rate elsewhere;</li>
 * <li>a π⁻ is absorbed by two nucleons, which leave as fast neutrons; in hydrogen it makes π⁰n or γn, by the Panofsky
 * ratio;</li>
 * <li>a K⁻ turns a nucleon into a hyperon and a pion, a Σ⁻ turns one into a Λ, a Ξ⁻ makes two;</li>
 * <li>an antinucleon annihilates into pions, on average three charged and two neutral;</li>
 * <li>anything else that can decay decays.</li>
 * </ul>
 * Decays come from the catalog of :particle, one generation at a time, so each daughter goes its own way through the
 * design.
 *
 * <p>Showers are not followed particle by particle, their energy is laid along a line. An electron ionizes and radiates
 * as Rossi has it, dE/dt = −(E + ε) per radiation length, ε being its ionization there, and what it radiates follows a
 * gamma profile. The profile's shape is one formula, fitted to Sphere's own electromagnetic Monte Carlo (EmCascade) from
 * beryllium to lead and from 10 MeV to 50 GeV. The energy it holds before any depth is within 2 % of the total from 300
 * MeV up, and within 3 % at 100 MeV. Photons are followed from one Compton scatter to the next.
 *
 * <p>A hadronic shower starts on the nucleus the particle meets, along the profiles Bock et al. measured from there
 * (Nucl. Instrum. Meth. 186 (1981) 533). What its π⁰ make, 1 − E^−0.18 of the energy with E in GeV, goes by radiation
 * lengths, and the rest by interaction lengths. In both kinds of shower, layers of several materials share the energy by
 * what a minimum ionizing particle leaves in each, which gives a calorimeter's sampling fraction. In a design each shower
 * is laid at a distance from its axis drawn from the lateral profile, so that on average the neighbours and the sides get
 * their part.
 *
 * <p>There is no magnetic field and no multiple scattering: a particle keeps its direction until it ends. A muon's
 * radiation is continuous, so above a TeV its range is longer than the average one, by 15 % at 10 TeV in rock.
 *
 * <p>Energy is counted as what can be released: a baryon stays a proton and an electron stays an electron. So a 200 MeV
 * proton brings 200 MeV, and an antiproton brings its energy and the mass of the proton it annihilates with. What frees
 * nucleons from their nuclei in a hadronic shower is counted apart, as Geant4 does not count it as deposited either.
 * Every primary's books balance to rounding.
 */
public final class Fate {

    /** Below this kinetic energy a hadron no longer meets nuclei before it stops, and a neutron is only moderated, MeV. */
    static final double SLOW_BELOW = 20;
    /** Places around the primaries' line that their showers are laid along, and the steps their distances go by. */
    private static final int PLACES = 512;
    private static final double STEP = 0.03;
    /** A millibarn in mm². */
    private static final double MB = 1e-25;
    /** The proton's mass, MeV: what a baryon keeps, what an antibaryon annihilates with. */
    static final double PROTON = ParticleCatalog.find("p").mass();
    /** What the nucleus keeps of a captured muon's mass, MeV: its neutrons and photons. The neutrino takes the rest. */
    static final double CAPTURE_HEAT = 15;
    /** The free μ⁻'s mean life, ns. */
    private static final double TAU_MU = 2196.9811;
    /** Even bins of the depth histograms, before the volumes' boundaries are added. */
    static final int BINS = 240;
    /** As good as unbounded, mm: a line along a slab. */
    private static final double FAR = 1e7;
    /** Below this density, g/cm³, a material is crossed as vacuum. */
    private static final double VACUUM = 1e-10;
    /** The pair a photon makes showers above this energy, MeV; below it stays there. */
    private static final double SOFT = 10;
    /** What a nucleus keeps of the pion it absorbs, MeV: the two neutrons it frees take the rest. */
    private static final double STAR_HEAT = 25;
    private static final double ME = EmPhysics.ME;
    /** Rossi's scattering energy over the critical energy times X0 gives the Molière radius, MeV. */
    private static final double ES = 21.2052;
    /** Radiation lengths ahead of an electromagnetic shower that set its medium. */
    private static final double AHEAD = 10;
    /** The muon's mass, MeV, by which its tables are told to add radiation. */
    private static final double MUON = 105.6583755;
    /** Generations of the cascade drawn; the transport goes on below them. */
    static final int DRAWN = 4;
    /** Generations followed at most. */
    private static final int DEEPEST = 40;
    /** Primaries per task: each task has its own seeds, so a run does not depend on the number of threads. */
    private static final int CHUNK = 250;
    /** The separator of the cascade's keys. */
    static final char SEP = '\t';

    /** Where energy is left, by mechanism. */
    public static final int IONIZATION = 0, EM = 1, HADRONIC = 2, LOCAL = 3;
    public static final String[] MECHANISMS = {"ionization by tracks", "electrons and photons", "hadronic showers",
        "at the end of a track"};

    private static final int NUCLEONS = 0, PIONS = 1, KAONS = 2, ANTINUCLEONS = 3;

    /** How a particle's flight ends. */
    public enum End {
        DECAY("decays in flight"), PROMPT("decays at once"), INTERACT("interacts"), STOP("stops"), SHOWER("showers"),
        ABSORBED("is absorbed"), SLOW("is moderated"), SCATTER("scatters out"), ESCAPE("gets out"), FLAVOR("is seen as");

        public final String label;

        End(String label) {
            this.label = label;
        }
    }

    /** What a particle at rest does. */
    public enum Rest {
        DECAY("decays at rest"), CAPTURE("is captured by a nucleus"), ABSORB("is absorbed by a nucleus"),
        ANNIHILATE("annihilates"), STAY("stays");

        public final String label;

        Rest(String label) {
            this.label = label;
        }
    }

    private Fate() {
    }

    /* ---- what the particles cross ------------------------------------------------------------------------------- */

    /** A stretch of a line inside one volume: its name and material (both null outside), from and to in mm along it. */
    public record Piece(String volume, Material material, double from, double to) {
        public double length() {
            return to - from;
        }
    }

    /** What a line meets from a point along a direction, until it leaves the world. */
    public interface Medium {
        List<Piece> ray(Vec3 from, Vec3 direction);

        /** How the report names it. */
        String name();

        /** The world volume's name, whose stretches count apart; null when there is none. */
        String world();

        /** Whether it has sides, which a shower can leave by. */
        default boolean sides() {
            return true;
        }
    }

    /** The volumes of a design, as its navigator walks them. */
    public static Medium of(Geometry g, String name) {
        final double reach = g.world == null || g.world.solid == null ? FAR : g.world.solid.extent().diagonal() * 2;
        final String world = g.world == null ? null : g.world.name;
        return new Medium() {
            @Override
            public List<Piece> ray(Vec3 from, Vec3 direction) {
                final List<Piece> out = new ArrayList<>();
                new Tracer(g).trace(from, direction, reach, s -> out.add(new Piece(s.lv().name,
                    g.materials.material(s.lv().material), s.from(), s.to())));
                return out;
            }

            @Override
            public String name() {
                return name;
            }

            @Override
            public String world() {
                return world;
            }
        };
    }

    /** A slab: a name, a material, a thickness in mm. */
    public record Layer(String name, Material material, double thickness) {
    }

    /** Slabs one after another from z = 0 along +z, unbounded across, in vacuum. */
    public static Medium stack(List<Layer> layers, String name) {
        final double[] z = new double[layers.size() + 1];
        for (int i = 0; i < layers.size(); i++) {
            z[i + 1] = z[i] + layers.get(i).thickness();
        }
        return new Medium() {
            @Override
            public List<Piece> ray(Vec3 from, Vec3 direction) {
                final Vec3 d = direction.unit();
                final List<Piece> out = new ArrayList<>();
                for (int i = 0; i < layers.size(); i++) {
                    double a;
                    double b;
                    if (Math.abs(d.z()) < 1e-12) {
                        if (from.z() < z[i] || from.z() >= z[i + 1]) {
                            continue;
                        }
                        a = 0;
                        b = FAR;
                    } else {
                        a = (z[i] - from.z()) / d.z();
                        b = (z[i + 1] - from.z()) / d.z();
                        if (a > b) {
                            final double c = a;
                            a = b;
                            b = c;
                        }
                    }
                    a = Math.max(a, 0);
                    if (b > a + 1e-12) {
                        out.add(new Piece(layers.get(i).name(), layers.get(i).material(), a, b));
                    }
                }
                out.sort(Comparator.comparingDouble(Piece::from));
                return out;
            }

            @Override
            public String name() {
                return name;
            }

            @Override
            public String world() {
                return null;
            }

            @Override
            public boolean sides() {
                return false;
            }
        };
    }

    /* ---- the request ---------------------------------------------------------------------------------------------- */

    /** What to send, and where. */
    public static final class Request {
        public Particle particle;
        /** MeV/c. */
        public double momentum = 1000;
        public int primaries = 10_000;
        public long seed = 1;
        /** mm. */
        public Vec3 origin = Vec3.ZERO;
        public Vec3 direction = Vec3.Z;
        public Medium medium;
    }

    /* ---- the physics of a material ------------------------------------------------------------------------------- */

    /**
     * The nucleon's inelastic cross section on a nucleus, mb. For the elements detectors are made of, the PDG's, from
     * its nuclear interaction lengths. Elsewhere 40.45 A^0.7035, the power law through carbon and lead, which comes
     * within 3 % of the others.
     */
    static double nucleonSigma(int z, double a) {
        return switch (z) {
            case 1 -> 32.19;
            case 6 -> 232.5;
            case 7 -> 259.3;
            case 8 -> 294.5;
            case 13 -> 418.0;
            case 14 -> 430.2;
            case 18 -> 554.2;
            case 26 -> 702.0;
            case 29 -> 768.5;
            case 74 -> 1590.8;
            case 82 -> 1723.8;
            default -> 40.45 * Math.pow(a, 0.7035);
        };
    }

    /**
     * A hadron's inelastic cross section against the nucleon's on a nucleus of mass number a. The ratio is about two
     * thirds for a pion on hydrogen and 0.88 on lead, as the nucleus turns black; a kaon's is half on hydrogen; an
     * antinucleon's is larger.
     */
    static double ratio(int cls, double a) {
        return switch (cls) {
            case PIONS -> 0.66 * Math.pow(a, 0.054);
            case KAONS -> 0.5 * Math.pow(a, 0.09);
            case ANTINUCLEONS -> 1.3 * Math.pow(a, -0.035);
            default -> 1;
        };
    }

    private static int hadronClass(Particle p) {
        if (p.kind() == Particle.Kind.BARYON) {
            return p.pdg() < 0 ? ANTINUCLEONS : NUCLEONS;
        }
        final int a = Math.abs(p.pdg());
        return a == 211 || a == 111 || a == 221 || a == 113 || a == 213 || a == 223 || a == 331 ? PIONS : KAONS;
    }

    /**
     * The chance that a μ⁻ at rest on a nucleus of charge z and mass number a is captured rather than decays. Measured
     * mean lives in the atom's ground state are used where known (Suzuki, Measday and Roalsvig, Phys. Rev. C 35 (1987)
     * 2212). Elsewhere Primakoff's rate is used, 170 s⁻¹ Z_eff⁴ (1 − 3.125 (A − Z) / 2A), with Z_eff a fit to Ford and
     * Wills's effective charges. The decay in orbit is slowed by binding (Huff's factor, 0.85 in lead).
     */
    static double muonCapture(int z, double a) {
        final double decay = Math.max(0.5, 1 - 2.2e-5 * z * z) / TAU_MU;
        final double measured = switch (z) {
            case 6 -> 2026.3;
            case 8 -> 1795.4;
            case 13 -> 864.0;
            case 14 -> 756.0;
            case 20 -> 332.7;
            case 26 -> 206.0;
            case 29 -> 163.5;
            case 82 -> 75.4;
            default -> 0;
        };
        final double capture;
        if (measured > 0) {
            capture = Math.max(0, 1 / measured - decay);
        } else {
            final double zEff = z * Math.pow(1 + Math.pow(z / 42.0, 1.47), -1 / 1.47);
            capture = 170e-9 * Math.pow(zEff, 4) * Math.max(0, 1 - 3.125 * (a - z) / (2 * a));
        }
        return capture / (capture + decay);
    }

    /**
     * The share of a hadronic shower's non-electromagnetic energy that frees nucleons from nuclei, never seen as
     * deposited: 16 % in iron and 32 % in lead (Wigmans), between and below them a power of the mass number.
     */
    static double binding(int z, double a) {
        return z == 1 ? 0 : 0.32 * Math.pow(a / 207.2, 0.53);
    }

    /**
     * A muon's radiation, the b of dE/dx = a + bE, cm²/g: electron pairs, bremsstrahlung and photonuclear reactions. An
     * element's b is set at its critical energy, where radiation equals ionization, by the PDG's fits of that energy,
     * 5700 GeV / (Z + 1.47)^0.838 in solids and 7980 GeV / (Z + 2.03)^0.879 in gases. How b grows with energy is taken
     * from the PDG's table for standard rock.
     */
    static double radiation(int z, double a, boolean gas, double e) {
        final double critical = 1000 * (gas ? 7980 * Math.pow(z + 2.03, -0.879) : 5700 * Math.pow(z + 1.47, -0.838));
        return 5.28 * z / a / critical * growth(e) / growth(critical);
    }

    /** Σb in standard rock, 10⁻⁶ cm²/g, at 10 GeV, 100 GeV, 1 TeV and 10 TeV (PDG), and between them in log E. */
    private static double growth(double e) {
        final double[] b = {1.90, 3.04, 3.92, 4.35};
        final double q = Math.log10(Math.max(e, 1)) - 4;
        final int i = (int) Math.max(0, Math.min(2, Math.floor(q)));
        return Math.max(0.3, b[i] + Math.min(q - i, 1.5) * (b[i + 1] - b[i]));
    }

    /** What a material does to the particles: its lengths, its muonic atoms, its tables. */
    static final class Matter {
        final Material material;
        final double x0;
        /** What a minimum ionizing particle loses in a radiation length, MeV: about the critical energy. */
        final double ec;
        final double zEff;
        /** What layers of several materials share a shower's energy by: a minimum ionizing particle's loss per depth. */
        final double emWeight;
        final double hadWeight;
        /** The share of hadronic energy that frees nucleons. */
        final double bound;
        /** 1 / the mean free path of a neutron below 20 MeV, mm⁻¹. */
        final double scatter;
        /** Solid or liquid, or as dense: its thickness counts in a shower's width. */
        final boolean dense;
        /** 1/λ for nucleons, pions, kaons, antinucleons, mm⁻¹. */
        final double[] inverse = new double[4];
        final boolean hydrogenOnly;
        /** Where a stopping μ⁻ ends, cumulative over the elements, and its chance of capture on each. */
        final double[] muonWeight;
        final double[] muonCapture;
        private volatile EmPhysics photon;
        private final Map<Long, Stopping> stopping = new ConcurrentHashMap<>();

        Matter(Material m) {
            material = m;
            x0 = m.radiationLength();
            final double mip = BeamPhysics.mipDedx(m);
            ec = Math.max(1e-6, mip * x0);
            zEff = m.zEffective();
            final List<Element> els = m.elements();
            final double[] apv = m.atomsPerVolume();
            boolean heavy = false;
            double freed = 0;
            double slow = 0;
            for (int k = 0; k < els.size(); k++) {
                final Element e = els.get(k);
                heavy |= e.z > 1;
                final double s = nucleonSigma(e.z, e.a) * MB;
                for (int c = 0; c < inverse.length; c++) {
                    inverse[c] += apv[k] * s * ratio(c, e.a);
                }
                freed += apv[k] * s * binding(e.z, e.a);
                // a black nucleus's 2πR², and hydrogen's 2 b at a few MeV
                slow += apv[k] * MB * (e.z == 1 ? 2000 : 20 * Math.PI * Math.pow(1.4 * Math.cbrt(e.a) + 1, 2));
            }
            scatter = Math.max(slow, 1e-300);
            dense = m.densityGcm3() > 0.05;
            bound = freed / Math.max(inverse[NUCLEONS], 1e-300);
            hadWeight = mip / Math.max(inverse[NUCLEONS], 1e-300);
            // a thin layer between heavy ones sees electrons less than muons: e/mip = 1 / (1 + 0.007 ΔZ)
            emWeight = ec * (1 + 0.007 * zEff);
            hydrogenOnly = !heavy && !els.isEmpty();
            muonWeight = new double[els.size()];
            muonCapture = new double[els.size()];
            double run = 0;
            for (int k = 0; k < els.size(); k++) {
                // a muon caught by hydrogen in a compound passes on to a heavier atom
                run += heavy && els.get(k).z == 1 ? 0 : apv[k] * els.get(k).z;
                muonWeight[k] = run;
                muonCapture[k] = muonCapture(els.get(k).z, els.get(k).a);
            }
            for (int k = 0; k < muonWeight.length; k++) {
                muonWeight[k] = run > 0 ? muonWeight[k] / run : 1;
            }
        }

        Stopping stopping(double mass, int charge) {
            final long key = Math.round(mass * 1000) * 16 + Math.min(15, Math.abs(charge));
            return stopping.computeIfAbsent(key, k -> new Stopping(material, mass, Math.abs(charge)));
        }

        /**
         * The photon's attenuation, mm⁻¹, with its parts in out: photoelectric absorption, Compton scattering, pair
         * production.
         */
        double photon(double e, double[] out) {
            EmPhysics em = photon;
            if (em == null) {
                synchronized (this) {
                    em = photon;
                    if (em == null) {
                        em = new EmPhysics(material, 10);
                        photon = em;
                    }
                }
            }
            final double q = EmPhysics.at(e);
            out[0] = EmPhysics.read(em.muPe, q);
            out[1] = EmPhysics.read(em.muCompton, q);
            out[2] = e > 2 * ME ? EmPhysics.read(em.muPair, q) : 0;
            return out[0] + out[1] + out[2];
        }

        /** A material's nuclear interaction length for nucleons, mm. */
        double lambda() {
            return 1 / inverse[NUCLEONS];
        }
    }

    /**
     * The range, the proper time to stop and the range straggling of a charged particle in a material, against its
     * kinetic energy. Bethe's loss (BeamPhysics.bethe, with the density effect), and radiation for a muon, is
     * integrated from βγ = 0.05 up. Below that the range goes as T^1.75 (Bragg and Kleeman), where the last MeV's
     * millimetre fractions hardly matter.
     */
    static final class Stopping {
        private static final double BG0 = 0.05;
        private static final int PER_DECADE = 100;
        private static final int DECADES = 7;
        private static final double KLEEMAN = 1.75;
        final double t0;
        final double r0;
        final double p0;
        final double[] lnT;
        final double[] lnR;
        final double[] lnP;
        final double[] spread;
        final int[] guideT;
        final int[] guideR;
        final int[] guideP;

        Stopping(Material m, double mass, int charge) {
            final int n = PER_DECADE * DECADES + 1;
            final double[] t = new double[n];
            final double[] s = new double[n];
            final double[] bg = new double[n];
            final double me = 0.51099895;
            final double re = Units.CLASSIC_ELECTR_RADIUS;
            // Bohr's variance of the loss per mm, γ²(1 − β²/2) = 1 + (βγ)²/2 aside
            final double bohr = 4 * Math.PI * re * re * me * me * m.electronDensity() * charge * charge;
            final boolean muon = Math.abs(mass - MUON) < 0.01;
            final List<Element> els = m.elements();
            final double[] w = m.massFractions();
            for (int i = 0; i < n; i++) {
                bg[i] = BG0 * Math.pow(10, (double) i / PER_DECADE);
                t[i] = mass * bg[i] * bg[i] / (Math.sqrt(1 + bg[i] * bg[i]) + 1);
                s[i] = Math.max(BeamPhysics.bethe(m, mass, charge, bg[i]), 1e-30);
                if (muon && t[i] > 1000) {
                    double b = 0;
                    for (int k = 0; k < els.size(); k++) {
                        b += w[k] * radiation(els.get(k).z, els.get(k).a, m.state() == Material.State.GAS, t[i]);
                    }
                    s[i] += 0.1 * m.densityGcm3() * b * t[i];
                }
            }
            t0 = t[0];
            r0 = t0 / (KLEEMAN * s[0]);
            // ∫ dR/βγ with βγ ∝ √T below the first point
            p0 = r0 * KLEEMAN / (KLEEMAN - 0.5) / bg[0];
            lnT = new double[n];
            lnR = new double[n];
            lnP = new double[n];
            spread = new double[n];
            double r = r0;
            double p = p0;
            double v = 0;
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    final double dt = t[i] - t[i - 1];
                    r += 0.5 * dt * (1 / s[i - 1] + 1 / s[i]);
                    p += 0.5 * dt * (1 / (s[i - 1] * bg[i - 1]) + 1 / (s[i] * bg[i]));
                    v += 0.5 * dt * bohr * ((1 + 0.5 * bg[i - 1] * bg[i - 1]) / (s[i - 1] * s[i - 1] * s[i - 1])
                        + (1 + 0.5 * bg[i] * bg[i]) / (s[i] * s[i] * s[i]));
                }
                lnT[i] = Math.log(t[i]);
                lnR[i] = Math.log(r);
                lnP[i] = Math.log(p);
                spread[i] = Math.sqrt(v) / r;
            }
            spread[0] = spread[1];
            guideT = guide(lnT);
            guideR = guide(lnR);
            guideP = guide(lnP);
        }

        /** The mean path to rest, mm (the CSDA range). */
        double range(double t) {
            if (t <= t0) {
                return t <= 0 ? 0 : r0 * Math.pow(t / t0, KLEEMAN);
            }
            return Math.exp(interpolate(lnT, guideT, lnR, Math.log(t)));
        }

        /** The proper time to rest, as c times it, mm. */
        double proper(double t) {
            if (t <= t0) {
                return t <= 0 ? 0 : p0 * Math.pow(t / t0, KLEEMAN - 0.5);
            }
            return Math.exp(interpolate(lnT, guideT, lnP, Math.log(t)));
        }

        double energyAtRange(double r) {
            if (r <= r0) {
                return r <= 0 ? 0 : t0 * Math.pow(r / r0, 1 / KLEEMAN);
            }
            return Math.exp(interpolate(lnR, guideR, lnT, Math.log(r)));
        }

        double energyAtProper(double p) {
            if (p <= p0) {
                return p <= 0 ? 0 : t0 * Math.pow(p / p0, 1 / (KLEEMAN - 0.5));
            }
            return Math.exp(interpolate(lnP, guideP, lnT, Math.log(p)));
        }

        /** The range straggling against the range, σ_R / R. */
        double straggling(double t) {
            return t <= t0 ? spread[0] : interpolate(lnT, guideT, spread, Math.log(t));
        }

        /** For even steps along increasing x, the interval each starts in: what is looked for is there or just after. */
        private static int[] guide(double[] x) {
            final int[] out = new int[2 * x.length];
            final double step = (x[x.length - 1] - x[0]) / out.length;
            int k = 0;
            for (int i = 0; i < out.length; i++) {
                while (k < x.length - 2 && x[k + 1] <= x[0] + i * step) {
                    k++;
                }
                out[i] = k;
            }
            return out;
        }

        /** y over increasing x, linear between the nodes, carried on past the ends. */
        private static double interpolate(double[] x, int[] guide, double[] y, double v) {
            final int last = x.length - 1;
            final double at = (v - x[0]) / (x[last] - x[0]) * guide.length;
            int k = guide[at <= 0 ? 0 : at >= guide.length ? guide.length - 1 : (int) at];
            while (k < last - 1 && x[k + 1] <= v) {
                k++;
            }
            return y[k] + (v - x[k]) / (x[k + 1] - x[k]) * (y[k + 1] - y[k]);
        }
    }

    /* ---- what a run counts --------------------------------------------------------------------------------------- */

    /** A node of the cascade: how many particles reached it, the energy they carried, where they ended, how they decayed. */
    static final class Stat {
        long n;
        double energy;
        final Map<String, Long> where = new HashMap<>();
        final Map<String, Long> modes = new HashMap<>();

        void merge(Stat o) {
            n += o.n;
            energy += o.energy;
            o.where.forEach((k, v) -> where.merge(k, v, Long::sum));
            o.modes.forEach((k, v) -> modes.merge(k, v, Long::sum));
        }
    }

    /** What a set of primaries did. */
    static final class Tally {
        long primaries;
        /** The primary's end: how often, where along its line, how deep in mm and in interaction lengths. */
        final long[] ends = new long[End.values().length];
        final double[][] endDepth;
        final double[] depthSum = new double[End.values().length];
        final double[] depthSum2 = new double[End.values().length];
        double lambdaSum;
        final long[] rests = new long[Rest.values().length];
        final Map<String, Stat> tree = new HashMap<>();
        /** Energy left per volume, by mechanism, MeV. */
        final Map<String, double[]> deposit = new HashMap<>();
        /** Energy left along the primary's line, by mechanism, MeV per bin. */
        final double[][] profile;
        /** Particles that leave the world: how many, their kinetic energy, what they could release, how many forwards. */
        final Map<String, double[]> escapes = new HashMap<>();
        double emLeak;
        double hadLeak;
        /** What neutrinos carry, MeV, and how many they are. */
        double neutrinos;
        long neutrinoCount;
        /** Spent freeing nucleons from nuclei. */
        double freed;
        double brought;
        /** The worst imbalance of a primary's books, against what it brought. */
        double worst;

        Tally(int bins) {
            endDepth = new double[End.values().length][bins];
            profile = new double[4][bins];
        }

        Stat node(String key) {
            return tree.computeIfAbsent(key, k -> new Stat());
        }

        void merge(Tally o) {
            primaries += o.primaries;
            for (int i = 0; i < ends.length; i++) {
                ends[i] += o.ends[i];
                depthSum[i] += o.depthSum[i];
                depthSum2[i] += o.depthSum2[i];
                for (int b = 0; b < endDepth[i].length; b++) {
                    endDepth[i][b] += o.endDepth[i][b];
                }
            }
            lambdaSum += o.lambdaSum;
            for (int i = 0; i < rests.length; i++) {
                rests[i] += o.rests[i];
            }
            o.tree.forEach((k, v) -> node(k).merge(v));
            o.deposit.forEach((k, v) -> {
                final double[] d = deposit.computeIfAbsent(k, x -> new double[4]);
                for (int i = 0; i < 4; i++) {
                    d[i] += v[i];
                }
            });
            for (int m = 0; m < 4; m++) {
                for (int b = 0; b < profile[m].length; b++) {
                    profile[m][b] += o.profile[m][b];
                }
            }
            o.escapes.forEach((k, v) -> {
                final double[] d = escapes.computeIfAbsent(k, x -> new double[4]);
                for (int i = 0; i < 4; i++) {
                    d[i] += v[i];
                }
            });
            emLeak += o.emLeak;
            hadLeak += o.hadLeak;
            neutrinos += o.neutrinos;
            neutrinoCount += o.neutrinoCount;
            freed += o.freed;
            brought += o.brought;
            worst = Math.max(worst, o.worst);
        }
    }

    /** What a run found. */
    public static final class Result {
        public final Request request;
        final Tally tally;
        /** The primary's line, merged by volume, and how far along it the design reaches, mm. */
        final List<Piece> path;
        final double span;
        /** The edges of the depth histograms, mm. */
        final double[] edges;
        final String world;
        /** Interaction and radiation lengths along the primary's line, up to the span. */
        final double lambdas;
        final double x0s;
        public final long nanos;

        Result(Engine e, Tally tally, long nanos) {
            request = e.q;
            this.tally = tally;
            path = e.path;
            span = e.span;
            edges = e.edges;
            world = e.q.medium.world();
            lambdas = e.lambdas;
            x0s = e.x0s;
            this.nanos = nanos;
        }

        public long primaries() {
            return tally.primaries;
        }

        /** The share of primaries that ended so. */
        public double share(End e) {
            return tally.primaries == 0 ? 0 : (double) tally.ends[e.ordinal()] / tally.primaries;
        }

        /** The mean energy each primary leaves in each volume, MeV, largest first. */
        public Map<String, Double> deposits() {
            final List<Map.Entry<String, double[]>> list = new ArrayList<>(tally.deposit.entrySet());
            list.sort(Comparator.comparingDouble((Map.Entry<String, double[]> e) -> -total(e.getValue())));
            final Map<String, Double> out = new LinkedHashMap<>();
            for (Map.Entry<String, double[]> e : list) {
                out.put(e.getKey(), total(e.getValue()) / Math.max(1, tally.primaries));
            }
            return out;
        }

        /** What each primary brings, MeV: all it can release (see kept). */
        public double brought() {
            return tally.brought / Math.max(1, tally.primaries);
        }

        /** The worst imbalance of a primary's energy books, against what it brought. */
        public double imbalance() {
            return tally.worst;
        }

        /** How far along the primary's line the design reaches, mm. */
        public double span() {
            return span;
        }

        /** Whether the primary's line crosses any matter at all. */
        public boolean meetsMatter() {
            return x0s > 0;
        }

        /** Where the primary's line first meets the design's matter, mm from the source. */
        double entry() {
            for (Piece p : path) {
                if (p.material() != null && p.volume() != null && !p.volume().equals(world)
                    && p.material().densityGcm3() >= VACUUM) {
                    return p.from();
                }
            }
            return 0;
        }

        public String title() {
            return request.particle.display() + " at " + beam(request) + " into " + request.medium.name();
        }

        private static double total(double[] v) {
            double s = 0;
            for (double x : v) {
                s += x;
            }
            return s;
        }
    }

    /* ---- the run ---------------------------------------------------------------------------------------------- */

    /** Sends the primaries, in tasks of 250 beside each other. */
    public static Result run(Request q) {
        if (q.particle == null || q.medium == null) {
            throw new IllegalArgumentException("A particle and something to send it into.");
        }
        if (!(q.momentum >= 0) || (q.particle.mass() <= 0 && q.momentum <= 0)) {
            throw new IllegalArgumentException("A momentum, MeV/c: " + q.momentum);
        }
        final long t0 = System.nanoTime();
        final Engine e = new Engine(q);
        final int tasks = (q.primaries + CHUNK - 1) / CHUNK;
        final Tally[] parts = new Tally[tasks];
        IntStream.range(0, tasks).parallel().forEach(c -> {
            final Walker w = new Walker(e, c);
            final int n = Math.min(CHUNK, q.primaries - c * CHUNK);
            for (int i = 0; i < n; i++) {
                w.primary();
            }
            parts[c] = w.tally;
        });
        final Tally all = new Tally(e.edges.length - 1);
        for (Tally t : parts) {
            all.merge(t);
        }
        return new Result(e, all, System.nanoTime() - t0);
    }

    /** What a run shares between its tasks: the request, the primary's line, the materials' tables. */
    private static final class Engine {
        final Request q;
        final Vec3 origin;
        final Vec3 axis;
        final List<Piece> primaryPieces;
        final List<Piece> path;
        final double span;
        final double[] edges;
        final double width;
        final double lambdas;
        final double x0s;
        final String rootKey;
        private final Map<Material, Matter> matters = new ConcurrentHashMap<>();
        private final Map<Long, Line> beside = new ConcurrentHashMap<>();

        Engine(Request q) {
            this.q = q;
            origin = q.origin;
            axis = q.direction.length() < 1e-12 ? Vec3.Z : q.direction.unit();
            primaryPieces = lane(q.medium, origin, axis);
            double far = 0;
            double last = 0;
            for (Piece p : primaryPieces) {
                last = Math.max(last, p.to());
                if (p.material() != null && p.volume() != null && !p.volume().equals(q.medium.world())
                    && p.material().densityGcm3() >= VACUUM && p.to() < FAR / 2) {
                    far = Math.max(far, p.to());
                }
            }
            span = far > 0 ? far : Math.max(1, Math.min(last, FAR / 2));
            width = span / BINS;
            path = merged();
            edges = edges(path, span);
            double l = 0;
            double x = 0;
            for (Piece p : primaryPieces) {
                final Matter m = matter(p.material());
                if (m != null && p.from() < span) {
                    final double len = Math.min(p.to(), span) - p.from();
                    l += len * m.inverse[NUCLEONS];
                    x += len / m.x0;
                }
            }
            lambdas = l;
            x0s = x;
            rootKey = q.particle.display();
        }

        Matter matter(Material m) {
            if (m == null || m.densityGcm3() < VACUUM || m.elements().isEmpty()) {
                return null;
            }
            return matters.computeIfAbsent(m, Matter::new);
        }

        /**
         * The line parallel to the primary's that starts at one of the places of a spiral around it, this far away. The
         * showers of ten thousand primaries share a few hundred, and the design is asked for each once.
         */
        Line beside(long key, int place, double away) {
            return beside.computeIfAbsent(key, x -> {
                final Vec3 u = axis.orthogonal();
                final double phi = place * Math.PI * (3 - Math.sqrt(5));
                final Vec3 from = origin.add(u.mul(away * Math.cos(phi))).add(axis.cross(u).mul(away * Math.sin(phi)));
                final List<Piece> pieces = lane(q.medium, from, axis);
                return new Line(from, alike(pieces, primaryPieces) ? primaryPieces : pieces);
            });
        }

        /** Whether two lines cross the same volumes at the same depths, as in a stack of plates. */
        private static boolean alike(List<Piece> a, List<Piece> b) {
            if (a.size() != b.size()) {
                return false;
            }
            for (int i = 0; i < a.size(); i++) {
                final Piece p = a.get(i);
                final Piece o = b.get(i);
                if (!Objects.equals(p.volume(), o.volume()) || p.material() != o.material()
                    || Math.abs(p.from() - o.from()) > 1e-6 || Math.abs(p.to() - o.to()) > 1e-6) {
                    return false;
                }
            }
            return true;
        }

        /** The bin of a depth, or -1 before the source and past the design. */
        int bin(double u) {
            if (!(u >= 0 && u < span)) {
                return -1;
            }
            final int i = Arrays.binarySearch(edges, u);
            return Math.max(0, Math.min(edges.length - 2, i >= 0 ? i : -i - 2));
        }

        /** The primary's line within the span, its stretches in one volume merged. */
        private List<Piece> merged() {
            final List<Piece> out = new ArrayList<>();
            for (Piece p : primaryPieces) {
                if (p.from() >= span) {
                    break;
                }
                final double to = Math.min(p.to(), span);
                final Piece last = out.isEmpty() ? null : out.get(out.size() - 1);
                if (last != null && Objects.equals(last.volume(), p.volume())
                    && last.material() == p.material() && Math.abs(last.to() - p.from()) < 1e-6) {
                    out.set(out.size() - 1, new Piece(last.volume(), last.material(), last.from(), to));
                } else {
                    out.add(new Piece(p.volume(), p.material(), p.from(), to));
                }
            }
            return out;
        }
    }

    /**
     * The edges of the depth histograms: about 240 even bins, cut at every boundary the line crosses so that none
     * straddles two volumes. Layers too thin and too many for that go by whole periods, so that a sampling calorimeter
     * shows its shower and not the beat of its layers against the bins.
     */
    static double[] edges(List<Piece> path, double span) {
        final double fine = span / BINS;
        final List<Double> out = new ArrayList<>();
        out.add(0.0);
        for (int i = 0; i < path.size();) {
            int j = i;
            while (j < path.size() && path.get(j).length() < 4 * fine) {
                j++;
            }
            if (j - i > BINS / 3) {
                final int period = period(path, i, j);
                final int step = period * Math.max(1, (int) Math.ceil((double) (j - i) / period / BINS));
                for (int k = i + step; k < j; k += step) {
                    out.add(path.get(k).from());
                }
                out.add(path.get(j - 1).to());
                i = j;
                continue;
            }
            for (final int end = Math.max(j, i + 1); i < end; i++) {
                final Piece p = path.get(i);
                final int n = (int) Math.max(1, Math.round(p.length() / fine));
                for (int b = 1; b <= n; b++) {
                    out.add(b == n ? p.to() : p.from() + p.length() * b / n);
                }
            }
        }
        out.removeIf(v -> v > span);
        if (out.get(out.size() - 1) < span) {
            out.add(span);
        }
        return out.stream().mapToDouble(Double::doubleValue).distinct().sorted().toArray();
    }

    /** How many layers a run of them repeats by: the least shift that finds the same volumes again. */
    static int period(List<Piece> path, int from, int to) {
        for (int m = 1; m <= 16; m++) {
            int same = 0;
            for (int k = from; k + m < to; k++) {
                same += Objects.equals(path.get(k).volume(), path.get(k + m).volume()) ? 1 : 0;
            }
            if (same >= 0.95 * (to - from - m)) {
                return m;
            }
        }
        return 2;
    }

    /** A line through the design: where it starts and what it crosses. */
    private record Line(Vec3 from, List<Piece> pieces) {
    }

    /** A line's stretches with the gaps between them (outside the world, between slabs) filled as vacuum. */
    static List<Piece> lane(Medium m, Vec3 from, Vec3 dir) {
        final List<Piece> raw = m.ray(from, dir);
        final List<Piece> out = new ArrayList<>(raw.size() + 2);
        double s = 0;
        for (Piece p : raw) {
            double a = p.from();
            if (a > s + 1e-4) {
                out.add(new Piece(null, null, s, a));
            } else {
                // the navigator's push past a boundary belongs to the volume after it
                a = s;
            }
            if (p.to() > a) {
                out.add(a == p.from() ? p : new Piece(p.volume(), p.material(), a, p.to()));
            }
            s = Math.max(s, p.to());
        }
        return out;
    }

    /** A particle on its way. */
    private static final class Track {
        final Particle particle;
        final double mass;
        final int charge;
        final double kinetic;
        final Vec3 pos;
        final Vec3 dir;
        final int generation;
        /** Its node in the cascade; null below the generations drawn. */
        final String key;
        List<Piece> pieces;

        Track(Particle particle, double mass, double momentum, Vec3 pos, Vec3 dir, int generation, String key) {
            this.particle = particle;
            this.mass = mass;
            this.charge = particle.charge3() / 3;
            this.kinetic = momentum * momentum / (Math.sqrt(momentum * momentum + mass * mass) + mass);
            this.pos = pos;
            this.dir = dir;
            this.generation = generation;
            this.key = key;
        }

        double momentum() {
            return Math.sqrt(kinetic * (kinetic + 2 * mass));
        }
    }

    /**
     * The gamma profile of what an electron radiates, per radiation length: its α and β, for the electron's energy over
     * what it ionizes in a radiation length and for the medium's charge. One formula fitted to 64 profiles of EmCascade:
     * Be, plastic, water, Al, Fe, CsI, PbWO₄ and Pb, from 10 MeV to 50 GeV.
     */
    static double[] shape(double y, double z) {
        final double l = Math.log(y);
        final double alpha = Math.max(0.5, 1.6229 * Math.exp(-z / 36.74) + 0.0683
            + 0.5187 * (1 - Math.exp(-z / 2.439)) * l);
        final double mean = Math.max(0.4, 1.3626 + 1.3450 * (1 - Math.exp(-z / 25.68)) + 0.6388 * l + 0.02724 * l * l);
        return new double[] {alpha, alpha / mean};
    }

    /**
     * P(a, x), the share of a gamma distribution before x, tabled once: showers read it by the hundred. Cubic in √x, from
     * its values and slopes, since a profile is this function's slope.
     */
    static final class Gamma {
        private static final double A0 = 0.5;
        private static final double DA = 0.05;
        private static final double DS = 0.06;
        private static final double[][] T = new double[221][170];
        /** The slope per step of √x at each node. */
        private static final double[][] SLOPE = new double[221][170];

        static {
            for (int i = 0; i < T.length; i++) {
                final double a = A0 + i * DA;
                final double c = 2 * DS * Math.exp(-lnGamma(a));
                for (int j = 0; j < T[i].length; j++) {
                    final double r = j * DS;
                    T[i][j] = j == 0 ? 0 : BeamPhysics.gammaP(a, r * r);
                    // dP/d√x = 2 x^(a − 1/2) e^(−x) / Γ(a)
                    SLOPE[i][j] = c * (j == 0 ? (i == 0 ? 1 : 0) : Math.pow(r, 2 * a - 1) * Math.exp(-r * r));
                }
            }
        }

        private Gamma() {
        }

        /** ln Γ by Stirling's series, carried up to where it is good to a part in 10¹². */
        private static double lnGamma(double a) {
            double x = a;
            double shift = 0;
            while (x < 12) {
                shift += Math.log(x++);
            }
            final double q = 1 / (x * x);
            return (x - 0.5) * Math.log(x) - x + 0.5 * Math.log(2 * Math.PI)
                + (1.0 / 12 - q * (1.0 / 360 - q * (1.0 / 1260 - q / 1680))) / x - shift;
        }

        static double p(double a, double x) {
            final double u = Math.max(0, Math.min((a - A0) / DA, T.length - 1.000001));
            final double v = Math.sqrt(Math.max(0, x)) / DS;
            if (v >= T[0].length - 1) {
                return 1;
            }
            final int i = (int) u;
            final int j = (int) v;
            final double f = u - i;
            final double g = v - j;
            final double h = 1 - g;
            // Hermite's cubic
            final double c0 = h * h * (1 + 2 * g);
            final double c1 = h * h * g;
            final double c2 = g * g * (3 - 2 * g);
            final double c3 = -g * g * h;
            return (1 - f) * (c0 * T[i][j] + c1 * SLOPE[i][j] + c2 * T[i][j + 1] + c3 * SLOPE[i][j + 1])
                + f * (c0 * T[i + 1][j] + c1 * SLOPE[i + 1][j] + c2 * T[i + 1][j + 1] + c3 * SLOPE[i + 1][j + 1]);
        }
    }

    /** P(a, rate × depth) for a shower's profile, whatever its a. */
    private static DoubleUnaryOperator gamma(double a, double rate) {
        if (a >= Gamma.A0) {
            return d -> Gamma.p(a, rate * d);
        }
        // P(a, x) = P(a + 1, x) + xᵃ e^(−x) / Γ(a + 1): the table starts where the profile is no longer steep at 0
        final double c = Math.exp(-Gamma.lnGamma(a + 1));
        return d -> d <= 0 ? 0 : Gamma.p(a + 1, rate * d) + c * Math.pow(rate * d, a) * Math.exp(-rate * d);
    }

    /**
     * The mass that stays once a particle has released all it can, MeV: a proton per baryon, and the electrons that
     * balance the charge. Both are conserved, so a decay's products can release what the parent could. It is negative for
     * what annihilates with matter: an antiproton, a positron, a μ⁺.
     */
    static double kept(Particle p) {
        final int baryons = p.kind() != Particle.Kind.BARYON ? 0 : p.pdg() > 0 ? 1 : -1;
        return baryons * PROTON + (baryons - p.charge3() / 3.0) * ME;
    }

    /** What can be released of a particle's total energy. */
    static double available(Particle p, double energy) {
        return energy - kept(p);
    }

    /** What a shower finds ahead: its electrons' ionization per radiation length, a charge, a Molière radius, mm. */
    private record Ahead(double ec, double z, double moliere) {
    }

    /** One task: its seeds, its tally, its particles in turn. */
    private static final class Walker {
        private final Engine e;
        private final SplittableRandom rng;
        private final DecayKit kit;
        final Tally tally;
        private final ArrayDeque<Track> stack = new ArrayDeque<>();
        /** What the current primary's energy has gone into so far. */
        private double ledger;
        private final Particle kShort = ParticleCatalog.find("K_S0");
        private final Particle kLong = ParticleCatalog.find("K_L0");
        private final Particle neutron = ParticleCatalog.find("n");
        private final Particle photon = ParticleCatalog.find("gamma");
        /** A photon's attenuation by process, and a shower's share per stretch, used again and again. */
        private final double[] mus = new double[3];
        private double[] share = new double[64];

        Walker(Engine e, int task) {
            this.e = e;
            tally = new Tally(e.edges.length - 1);
            final long s = e.q.seed * 0x9E3779B97F4A7C15L + task * 0xBF58476D1CE4E5B9L;
            rng = new SplittableRandom(s);
            kit = new DecayKit(s ^ 0x94D049BB133111EBL);
        }

        void primary() {
            final Request q = e.q;
            final Particle p = q.particle;
            final double m = p.mass();
            final double brought = available(p, Math.sqrt(q.momentum * q.momentum + m * m));
            tally.primaries++;
            tally.brought += brought;
            ledger = 0;
            final Track t = new Track(p, m, q.momentum, e.origin, e.axis, 0, e.rootKey);
            t.pieces = e.primaryPieces;
            if (t.key != null) {
                tally.node(t.key).n++;
            }
            stack.push(t);
            while (!stack.isEmpty()) {
                follow(stack.pop());
            }
            if (brought > 0) {
                tally.worst = Math.max(tally.worst, Math.abs(ledger - brought) / brought);
            }
        }

        private double exponential() {
            return -Math.log(1 - rng.nextDouble());
        }

        private void follow(Track t) {
            final Particle p = t.particle;
            if (t.generation > DEEPEST) {
                local(t.pos, null, available(p, t.kinetic + t.mass), LOCAL);
                return;
            }
            if (DecayKit.flavorKaon(p)) {
                // seen as a K⁰S or a K⁰L, half the time each, with its momentum
                final Particle k = rng.nextDouble() < 0.5 ? kShort : kLong;
                final String at = finish(t, End.FLAVOR, 0, null, t.kinetic);
                final Track n = new Track(k, k.mass(), t.momentum(), t.pos, t.dir, t.generation, child(at, k, t));
                n.pieces = t.pieces;
                stack.push(n);
                return;
            }
            if (p.isNeutrino()) {
                neutrino(t.kinetic);
                finish(t, End.ESCAPE, FAR, null, t.kinetic);
                return;
            }
            if (t.pieces == null) {
                t.pieces = lane(e.q.medium, t.pos, t.dir);
            }
            if (p.isPhoton()) {
                photon(t);
            } else if (Math.abs(p.pdg()) == 11) {
                electron(t);
            } else {
                fly(t);
            }
        }

        /* ---- flight ---------------------------------------------------------------------------------------------- */

        private void fly(Track t) {
            final Particle p = t.particle;
            final double ctau = DecayKit.cTau(p);
            double proper = Double.isInfinite(ctau) ? Double.POSITIVE_INFINITY : ctau * exponential();
            final double bg0 = t.mass > 0 ? t.momentum() / t.mass : Double.POSITIVE_INFINITY;
            final List<Piece> pieces = t.pieces;
            if (t.kinetic <= 0 && ctau > 10) {
                still(t);
                return;
            }
            // a resonance or a π⁰ decays at once, what flies ten microns on average decays in flight
            final End decays = ctau * bg0 < 1e-2 ? End.PROMPT : End.DECAY;
            if (ctau == 0 || proper * bg0 < 1e-3) {
                final String in = !pieces.isEmpty() && pieces.get(0).from() <= 0 ? pieces.get(0).volume() : null;
                decay(t, t.pos, t.kinetic, in, decays, proper * bg0);
                return;
            }
            final boolean hadron = p.kind() == Particle.Kind.MESON || p.kind() == Particle.Kind.BARYON;
            final int cls = hadron ? hadronClass(p) : NUCLEONS;
            double lambdas = hadron ? exponential() : Double.POSITIVE_INFINITY;
            double kin = t.kinetic;
            double stretch = 1;
            boolean stretched = t.charge == 0;
            double depthL = 0;
            for (int k = 0; k < pieces.size(); k++) {
                final Piece pc = pieces.get(k);
                final double from = pc.from();
                final double len = pc.length();
                if (len <= 0) {
                    continue;
                }
                final Matter mt = e.matter(pc.material());
                if (mt == null || t.charge == 0) {
                    // straight on at a constant speed: only the clock and the nuclei
                    final double bg = t.mass > 0 ? Math.sqrt(kin * (kin + 2 * t.mass)) / t.mass : Double.POSITIVE_INFINITY;
                    final double dDecay = Double.isFinite(proper) ? proper * bg : Double.POSITIVE_INFINITY;
                    // a slow neutron scatters, a slow antineutron still annihilates
                    final double lam = mt == null || !hadron ? Double.POSITIVE_INFINITY
                        : kin > SLOW_BELOW || p.pdg() == -2112 ? 1 / mt.inverse[cls]
                        : p.pdg() == 2112 ? 1 / mt.scatter : Double.POSITIVE_INFINITY;
                    final double dInt = lambdas * lam;
                    if (dDecay >= len && dInt >= len) {
                        proper -= len / bg;
                        lambdas -= len / lam;
                        depthL += mt == null ? 0 : len * mt.inverse[NUCLEONS];
                        continue;
                    }
                    final Vec3 at = t.pos.add(t.dir.mul(from + Math.min(dDecay, dInt)));
                    if (dDecay < dInt) {
                        decay(t, at, kin, pc.volume(), decays, from + dDecay);
                    } else if (kin > SLOW_BELOW) {
                        interact(t, kin, at, pieces, k, from + dInt, depthL + dInt * mt.inverse[NUCLEONS]);
                    } else if (p.pdg() == -2112) {
                        stop(t, at, mt, pc.volume(), from + dInt, kin);
                    } else {
                        finish(t, End.SLOW, from + dInt, pc.volume(), kin);
                        local(at, pc.volume(), available(p, kin + t.mass), LOCAL);
                    }
                    return;
                }
                // charged in matter: the range, the clock and the nuclei, read from the tables
                final Stopping st = mt.stopping(t.mass, t.charge);
                if (!stretched) {
                    stretch = Math.max(0.7, Math.min(1.3, 1 + st.straggling(kin) * rng.nextGaussian()));
                    stretched = true;
                }
                final double rIn = st.range(kin);
                final double dStop = stretch * rIn;
                double dDecay = Double.POSITIVE_INFINITY;
                final double pIn = Double.isFinite(proper) ? st.proper(kin) : 0;
                if (Double.isFinite(proper) && stretch * pIn > proper) {
                    dDecay = stretch * (rIn - st.range(st.energyAtProper(pIn - proper / stretch)));
                }
                double dInt = Double.POSITIVE_INFINITY;
                double dOn = 0;
                double lam = Double.POSITIVE_INFINITY;
                if (hadron && kin > SLOW_BELOW) {
                    lam = 1 / mt.inverse[cls];
                    dOn = Math.min(len, stretch * (rIn - st.range(SLOW_BELOW)));
                    if (lambdas * lam < dOn) {
                        dInt = lambdas * lam;
                    }
                }
                final double d = Math.min(Math.min(dStop, dDecay), Math.min(dInt, len));
                final double kOut = d >= dStop ? 0 : st.energyAtRange(Math.max(0, rIn - d / stretch));
                ionize(t, pc.volume(), st, rIn, stretch, from, d, kin, kOut);
                if (d >= len && dStop > len && dDecay > len && dInt > len) {
                    if (Double.isFinite(proper)) {
                        proper -= stretch * (pIn - st.proper(kOut));
                    }
                    lambdas -= dOn / lam;
                    depthL += len * mt.inverse[NUCLEONS];
                    kin = kOut;
                    continue;
                }
                final Vec3 at = t.pos.add(t.dir.mul(from + d));
                if (d == dInt) {
                    interact(t, kOut, at, pieces, k, from + d, depthL + d * mt.inverse[NUCLEONS]);
                } else if (d == dDecay && d < dStop) {
                    decay(t, at, kOut, pc.volume(), decays, from + d);
                } else {
                    stop(t, at, mt, pc.volume(), from + d, 0);
                }
                return;
            }
            leave(t, t.dir, kin, End.ESCAPE);
        }

        /** Ionization between two points of a stretch, laid along the primary's line as it falls. */
        private void ionize(Track t, String volume, Stopping st, double rIn, double stretch, double from, double d,
                            double kin, double kOut) {
            final double lost = kin - kOut;
            if (lost <= 0) {
                return;
            }
            deposit(volume, IONIZATION, lost);
            final double u0 = project(t.pos.add(t.dir.mul(from)));
            final double cos = t.dir.dot(e.axis);
            final int n = steps(d * Math.abs(cos));
            double before = kin;
            for (int j = 1; j <= n; j++) {
                final double x = d * j / n;
                final double after = j == n ? kOut : st.energyAtRange(Math.max(0, rIn - x / stretch));
                spread(IONIZATION, u0 + (x - d / n) * cos, u0 + x * cos, before - after);
                before = after;
            }
        }

        /* ---- ends --------------------------------------------------------------------------------------------------- */

        /** A decay where the particle is; how it ended is null for one at rest, whose node is already its key. */
        private void decay(Track t, Vec3 at, double kin, String volume, End how, double s) {
            final boolean rest = how == null;
            final double p = Math.sqrt(kin * (kin + 2 * t.mass));
            final double[] p4 = {p * t.dir.x(), p * t.dir.y(), p * t.dir.z(), kin + t.mass};
            final List<DecayKit.Product> products = kit.decay(t.particle, t.mass, p4);
            final String key = rest ? t.key : finish(t, how, s, volume, kin);
            if (products.isEmpty()) {
                // the catalog knows no exclusive mode: its energy is left where it ends
                local(at, volume, available(t.particle, kin + t.mass), LOCAL);
                return;
            }
            if (key != null) {
                tally.node(key).modes.merge(label(products), 1L, Long::sum);
            }
            daughters(t, at, products, key);
        }

        private void daughters(Track t, Vec3 at, List<DecayKit.Product> products, String key) {
            for (DecayKit.Product d : products) {
                final double[] v = d.p4();
                final double p = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
                final double m = Math.sqrt(Math.max(0, (v[3] - p) * (v[3] + p)));
                final Vec3 dir = p > 1e-9 ? new Vec3(v[0] / p, v[1] / p, v[2] / p) : isotropic();
                final double mass = Math.abs(m - d.particle().mass()) < 1e-6 * Math.max(1, m) ? d.particle().mass() : m;
                stack.push(new Track(d.particle(), mass, p, at, dir, t.generation + 1, child(key, d.particle(), t)));
            }
        }

        private void interact(Track t, double kin, Vec3 at, List<Piece> pieces, int k, double s, double depthL) {
            if (t.generation == 0) {
                tally.lambdaSum += depthL;
            }
            finish(t, End.INTERACT, s, pieces.get(k).volume(), kin);
            hadronShower(t.pos, t.dir, available(t.particle, kin + t.mass), pieces, k, s);
        }

        /** A particle sent at rest: its atoms take it, and in a vacuum its clock alone counts. */
        private void still(Track t) {
            for (Piece pc : t.pieces) {
                if (pc.from() <= 0 && pc.length() > 0) {
                    final Matter mt = e.matter(pc.material());
                    if (mt == null) {
                        break;
                    }
                    if (t.particle.pdg() == 2112) {
                        finish(t, End.SLOW, 0, pc.volume(), 0);
                        local(t.pos, pc.volume(), available(t.particle, t.mass), LOCAL);
                    } else {
                        stop(t, t.pos, mt, pc.volume(), 0, 0);
                    }
                    return;
                }
            }
            final String key = finish(t, End.STOP, 0, null, 0);
            if (Double.isFinite(DecayKit.cTau(t.particle)) && kit.decays(t.particle)) {
                decayAtRest(t, t.pos, key, null);
            } else {
                rest(t, key, Rest.STAY, null);
            }
        }

        /** A particle at rest, or a slow antineutron with the energy it has left. */
        private void stop(Track t, Vec3 at, Matter mt, String volume, double s, double kin) {
            final String key = finish(t, End.STOP, s, volume, kin);
            final Particle p = t.particle;
            final int pdg = p.pdg();
            final double m = t.mass;
            final boolean baryon = p.kind() == Particle.Kind.BARYON;
            if (kin > 0) {
                local(at, volume, kin, LOCAL);
            }
            if (pdg == 13) {
                // a μ⁻ on an atom: captured by its nucleus, or decays in orbit
                final double u = rng.nextDouble();
                int k = 0;
                while (k < mt.muonWeight.length - 1 && u > mt.muonWeight[k]) {
                    k++;
                }
                if (rng.nextDouble() < mt.muonCapture[k]) {
                    rest(t, key, Rest.CAPTURE, volume);
                    local(at, volume, CAPTURE_HEAT, LOCAL);
                    neutrino(available(p, m) - CAPTURE_HEAT);
                    return;
                }
                decayAtRest(t, at, key, volume);
                return;
            }
            if (baryon && pdg < 0) {
                // an antibaryon annihilates with a nucleon into pions
                make(t, at, pions(), available(p, m), rest(t, key, Rest.ANNIHILATE, volume));
                return;
            }
            if (t.charge < 0 && (pdg == -211 || pdg == -321 || baryon)) {
                // a negative hadron caught on an atom reaches its nucleus
                final String r = rest(t, key, Rest.ABSORB, volume);
                if (pdg == -211 && !mt.hydrogenOnly) {
                    local(at, volume, STAR_HEAT, LOCAL);
                    make(t, at, List.of(neutron, neutron), available(p, m) - STAR_HEAT, r);
                    return;
                }
                final List<Particle> made = captured(pdg);
                if (made.isEmpty()) {
                    local(at, volume, available(p, m), LOCAL);
                } else {
                    make(t, at, made, available(p, m), r);
                }
                return;
            }
            if (Double.isFinite(DecayKit.cTau(p)) && kit.decays(p)) {
                decayAtRest(t, at, key, volume);
                return;
            }
            rest(t, key, Rest.STAY, volume);
            local(at, volume, available(p, m), LOCAL);
        }

        /**
         * What a negative hadron at rest makes on a proton. For a π⁻, π⁰n or γn by the Panofsky ratio, 1.546. For a K⁻, the
         * branching ratios at threshold: π⁺Σ⁻ 2.36 times π⁻Σ⁺, both together 66.4 %, and π⁰Λ 18.9 % of the rest. Σ⁻p → Λn
         * and Ξ⁻p → ΛΛ. Nothing for the others, which decay before they stop.
         */
        private List<Particle> captured(int pdg) {
            final double u = rng.nextDouble();
            return switch (pdg) {
                case -211 -> List.of(find(u < 1.546 / 2.546 ? "pi0" : "gamma"), neutron);
                case -321 -> u < 0.466 ? List.of(find("pi+"), find("Sigma-")) : u < 0.664 ? List.of(find("pi-"),
                    find("Sigma+")) : List.of(find("pi0"), find(u < 0.7275 ? "Lambda" : "Sigma0"));
                case 3112 -> List.of(find("Lambda"), neutron);
                case 3312 -> List.of(find("Lambda"), find("Lambda"));
                default -> List.of();
            };
        }

        /** Particles made at rest that can release this energy between them, by phase space. */
        private void make(Track t, Vec3 at, List<Particle> made, double free, String key) {
            double energy = free;
            for (Particle p : made) {
                energy += kept(p);
            }
            daughters(t, at, kit.phaseSpace(made, energy, new double[] {0, 0, 0, energy}), key);
        }

        private void decayAtRest(Track t, Vec3 at, String key, String volume) {
            final String r = rest(t, key, Rest.DECAY, volume);
            final Track still = new Track(t.particle, t.mass, 0, at, isotropic(), t.generation, r);
            decay(still, at, 0, volume, null, 0);
        }

        /** Pions of an annihilation at rest: five on average, three of them charged. */
        private List<Particle> pions() {
            final double u = kit.uniform();
            final int n = u < 0.004 ? 2 : u < 0.084 ? 3 : u < 0.334 ? 4 : u < 0.654 ? 5 : u < 0.874 ? 6 : u < 0.974 ? 7 : 8;
            int charged = 0;
            for (int i = 0; i < n; i++) {
                if (kit.uniform() < 0.6) {
                    charged++;
                }
            }
            if (charged % 2 == 1) {
                charged += charged == n || (charged > 0 && kit.uniform() < 0.5) ? -1 : 1;
            }
            final List<Particle> out = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                out.add(find(i < charged / 2 ? "pi+" : i < charged ? "pi-" : "pi0"));
            }
            return out;
        }

        private static Particle find(String name) {
            return ParticleCatalog.find(name);
        }

        /** A particle leaves the world. */
        private void leave(Track t, Vec3 dir, double kin, End how) {
            carry(t, dir, kin, available(t.particle, kin + t.mass));
            finish(t, how, FAR, null, kin);
        }

        private void neutrino(double energy) {
            tally.neutrinoCount++;
            tally.neutrinos += energy;
            ledger += energy;
        }

        /** Counts what a particle carries out. */
        private void carry(Track t, Vec3 dir, double kin, double free) {
            final double[] v = tally.escapes.computeIfAbsent(t.particle.display(), x -> new double[4]);
            v[0]++;
            v[1] += kin;
            v[2] += free;
            v[3] += dir.dot(e.axis) > 0 ? 1 : 0;
            ledger += free;
        }

        /** Energy left at one point. */
        private void local(Vec3 at, String volume, double energy, int mechanism) {
            deposit(volume, mechanism, energy);
            profile(mechanism, project(at), energy);
        }

        /* ---- photons and electrons ---------------------------------------------------------------------------------- */

        /**
         * A photon, followed scatter after scatter until it is absorbed, makes a pair or gets out. Above 10 MeV its pair
         * showers; below, the pair's energy stays there and its positron annihilates into two photons.
         */
        private void photon(Track t) {
            double en = t.kinetic;
            Vec3 pos = t.pos;
            Vec3 dir = t.dir;
            List<Piece> pieces = t.pieces;
            boolean scattered = false;
            while (true) {
                double b = exponential();
                int k = 0;
                double x = -1;
                for (; k < pieces.size(); k++) {
                    final Piece pc = pieces.get(k);
                    final Matter mt = e.matter(pc.material());
                    if (mt == null) {
                        continue;
                    }
                    final double mu = mt.photon(en, mus);
                    if (b < mu * pc.length()) {
                        x = pc.from() + b / mu;
                        break;
                    }
                    b -= mu * pc.length();
                }
                if (x < 0) {
                    leave(t, dir, en, scattered ? End.SCATTER : End.ESCAPE);
                    return;
                }
                final String volume = pieces.get(k).volume();
                final Vec3 at = pos.add(dir.mul(x));
                final double pick = rng.nextDouble() * (mus[0] + mus[1] + mus[2]);
                if (pick >= mus[0] && pick < mus[0] + mus[1]) {
                    final double cos = compton(en);
                    final double after = en / (1 + en / ME * (1 - cos));
                    final Vec3 on = turned(dir, cos);
                    knocked(at, dir.mul(en).sub(on.mul(after)), volume, en - after);
                    en = after;
                    dir = on;
                    pos = at;
                    scattered = true;
                    if (en > 0.01) {
                        pieces = lane(e.q.medium, pos, dir);
                        continue;
                    }
                }
                final double s = Math.max(0, project(at));
                if (pick >= mus[0] + mus[1] && en >= SOFT) {
                    finish(t, End.SHOWER, s, volume, en);
                    leak(emShower(pos, dir, en, 2, pieces, k, x));
                    return;
                }
                final String key = finish(t, End.ABSORBED, s, volume, 0);
                if (pick < mus[0] + mus[1]) {
                    knocked(at, dir, volume, en);
                } else {
                    local(at, volume, en - 2 * ME, EM);
                    final Vec3 one = isotropic();
                    stack.push(new Track(photon, 0, ME, at, one, t.generation + 1, child(key, photon, t)));
                    stack.push(new Track(photon, 0, ME, at, one.mul(-1), t.generation + 1, child(key, photon, t)));
                }
                return;
            }
        }

        /** An electron a photon knocks out: below 1 MeV it stays where it is. */
        private void knocked(Vec3 at, Vec3 dir, String volume, double energy) {
            if (energy < 1 || dir.length() < 1e-12) {
                local(at, volume, energy, EM);
                return;
            }
            final Vec3 d = dir.unit();
            final List<Piece> pieces = lane(e.q.medium, at, d);
            leak(pieces.isEmpty() ? energy : emShower(at, d, energy, 1, pieces, 0, pieces.get(0).from()));
        }

        /** The cosine a photon of this energy scatters by, from the Klein and Nishina cross section (as EGS draws it). */
        private double compton(double en) {
            final double k = en / ME;
            final double least = 1 / (1 + 2 * k);
            final double a1 = -Math.log(least);
            final double a2 = a1 + 0.5 * (1 - least * least);
            while (true) {
                final double eps = a1 > a2 * rng.nextDouble() ? Math.exp(-a1 * rng.nextDouble())
                    : Math.sqrt(least * least + (1 - least * least) * rng.nextDouble());
                final double t = (1 - eps) / (eps * k);
                if (1 - eps * t * (2 - t) / (1 + eps * eps) >= rng.nextDouble()) {
                    return 1 - t;
                }
            }
        }

        /**
         * An electron or positron. It showers where it first radiates hard, one radiation length in on average, unless it
         * runs out of matter before, or of energy when it starts below ten times its ionization per radiation length. Its
         * energy is laid by the same profile in the three cases, which is an average over them. A positron that stops
         * annihilates into two photons.
         */
        private void electron(Track t) {
            final List<Piece> pieces = t.pieces;
            final double free = available(t.particle, t.kinetic + t.mass);
            int first = 0;
            while (first < pieces.size() && e.matter(pieces.get(first).material()) == null) {
                first++;
            }
            final Ahead ahead = first < pieces.size() ? ahead(pieces, first, pieces.get(first).from()) : null;
            if (ahead == null) {
                leave(t, t.dir, t.kinetic, End.ESCAPE);
                return;
            }
            // how many radiation lengths it goes before its energy or the matter ends
            final double stretch = stretch(t.kinetic, ahead);
            double deep = 0;
            double en = t.kinetic;
            boolean spent = false;
            boolean fast = false;
            for (int k = first; k < pieces.size() && !spent; k++) {
                final Matter mt = e.matter(pieces.get(k).material());
                if (mt == null) {
                    continue;
                }
                final double dt = pieces.get(k).length() / mt.x0;
                final double end = stretch * Math.log1p(en / mt.ec);
                spent = end <= dt;
                fast = t.kinetic > 10 * mt.ec;
                deep += Math.min(dt, end);
                en = spent ? 0 : Math.max(0, (en + mt.ec) * Math.exp(-dt / stretch) - mt.ec);
            }
            double depth = exponential();
            End how = End.SHOWER;
            if (depth >= deep) {
                how = !spent ? End.ESCAPE : fast ? End.SHOWER : End.STOP;
                depth = how == End.SHOWER ? deep * rng.nextDouble() : deep;
            }
            double s = FAR;
            String volume = null;
            for (int k = first; k < pieces.size() && how != End.ESCAPE; k++) {
                final Matter mt = e.matter(pieces.get(k).material());
                if (mt == null) {
                    continue;
                }
                final double dt = pieces.get(k).length() / mt.x0;
                s = pieces.get(k).from() + Math.min(depth, dt) * mt.x0;
                volume = pieces.get(k).volume();
                if (depth <= dt * (1 + 1e-9)) {
                    break;
                }
                depth -= dt;
            }
            final String key = finish(t, how, s, volume, how == End.SHOWER ? t.kinetic : how == End.STOP ? 0 : en);
            // what is not laid as the track's own: the annihilation, unless a shower takes it along
            final double rest = how == End.SHOWER ? 0 : free - t.kinetic;
            double out = emShower(t.pos, t.dir, free - rest, 1, pieces, first, pieces.get(first).from(), ahead, stretch);
            if (how == End.ESCAPE) {
                final double kin = Math.min(out, en);
                carry(t, t.dir, kin, kin + rest);
                out -= kin;
            } else if (how == End.STOP) {
                final boolean positron = t.particle.pdg() < 0;
                final String r = rest(t, key, positron ? Rest.ANNIHILATE : Rest.STAY, volume);
                if (positron) {
                    final Vec3 at = t.pos.add(t.dir.mul(s));
                    final Vec3 one = isotropic();
                    stack.push(new Track(photon, 0, rest / 2, at, one, t.generation + 1, child(r, photon, t)));
                    stack.push(new Track(photon, 0, rest / 2, at, one.mul(-1), t.generation + 1, child(r, photon, t)));
                }
            }
            leak(out);
        }

        private void leak(double energy) {
            tally.emLeak += energy;
            ledger += energy;
        }

        /* ---- showers ----------------------------------------------------------------------------------------------- */

        /** The medium of the ten radiation lengths ahead of a point of a line; null when there is nothing ahead. */
        private Ahead ahead(List<Piece> pieces, int k0, double x0) {
            double depth = 0;
            double ec = 0;
            double z = 0;
            double mm = 0;
            double mmEc = 0;
            for (int k = k0; k < pieces.size() && depth < AHEAD; k++) {
                final Piece pc = pieces.get(k);
                final Matter mt = e.matter(pc.material());
                if (mt == null) {
                    continue;
                }
                final double dt = Math.min((pc.to() - (k == k0 ? x0 : pc.from())) / mt.x0, AHEAD - depth);
                depth += dt;
                ec += dt * mt.ec;
                z += dt * mt.zEff;
                if (mt.dense) {
                    mm += dt * mt.x0;
                    mmEc += dt * mt.ec;
                }
            }
            return depth > 0 ? new Ahead(ec / depth, z / depth, ES * (mm > 0 ? mm / mmEc : depth / ec)) : null;
        }

        /**
         * How much longer or shorter than the mean an electron's track is. One that radiates early stops early, so the end
         * of the tracks spreads, more as they radiate more. The mean is kept, and two sigmas never make an electron ionize
         * more than it has.
         */
        private double stretch(double energy, Ahead a) {
            double z;
            do {
                z = rng.nextGaussian();
            } while (Math.abs(z) > 2);
            final double y = energy / a.ec();
            return y > 0 ? 1 + 0.45 * (1 - Math.log1p(y) / y) * z : 1;
        }

        /** An electromagnetic shower from a point of a line, with its electrons' tracks stretched by chance. */
        private double emShower(Vec3 pos, Vec3 dir, double energy, int electrons, List<Piece> pieces, int k0, double x0) {
            final Ahead a = ahead(pieces, k0, x0);
            return a == null ? energy : emShower(pos, dir, energy, electrons, pieces, k0, x0, a,
                stretch(energy / electrons, a));
        }

        /**
         * An electromagnetic shower from a point of a line, started by one electron or by a converted photon's two. They
         * ionize along the line as a minimum ionizing particle does. What they radiate is laid by the gamma profile fitted
         * to EmCascade. Returns what leaves the design, MeV.
         */
        private double emShower(Vec3 pos, Vec3 dir, double energy, int electrons, List<Piece> pieces, int k0, double x0,
                                Ahead ahead, double stretch) {
            double en = energy / electrons;
            double laid = 0;
            final double cos = dir.dot(e.axis);
            for (int k = k0; k < pieces.size() && en > 0; k++) {
                final Piece pc = pieces.get(k);
                final Matter mt = e.matter(pc.material());
                if (mt == null) {
                    continue;
                }
                final double a = k == k0 ? x0 : pc.from();
                final double dt = (pc.to() - a) / mt.x0;
                final double end = stretch * Math.log1p(en / mt.ec);
                final double len = Math.min(dt, end) * mt.x0;
                // drawn for all that lies ahead, the stretch must not make a light layer take more than there is
                final double lost = Math.min(energy - laid, electrons * mt.ec * Math.min(dt, end));
                deposit(pc.volume(), EM, lost);
                final double u0 = project(pos.add(dir.mul(a)));
                spread(EM, u0, u0 + len * cos, lost);
                laid += lost;
                en = dt >= end || laid >= energy ? 0 : (en + mt.ec) * Math.exp(-dt / stretch) - mt.ec;
            }
            final double left = energy - laid;
            final double beyond = en > 0
                ? Math.min(left, electrons * ahead.ec() * stretch * Math.log1p(en / ahead.ec())) : 0;
            final double radiated = left - beyond;
            final double[] shape = shape(energy / electrons / ahead.ec(), ahead.z());
            final DoubleUnaryOperator before = d -> Gamma.p(shape[0], shape[1] * d);
            final double held;
            if (e.q.medium.sides()) {
                // 90 % within a Molière radius, 95 % within two (PDG)
                final Start s = beside(pos, dir, pieces, x0, ahead.moliere(), 0,
                    u -> u < 0.9 ? Math.sqrt(0.04 * u / (0.936 - u)) : -1.0857 * Math.log((1 - u) / 0.2512));
                held = lay(s.line().from(), dir, radiated, s.line().pieces(), s.k(), s.x(), true, EM, before);
            } else {
                held = lay(pos, dir, radiated, pieces, k0, x0, true, EM, before);
            }
            return Math.max(0, energy - laid - radiated * held);
        }

        /**
         * A hadronic shower from the nucleus it starts on, in two parts: what its π⁰ make by radiation lengths, the rest by
         * interaction lengths, which frees nucleons as it goes. Half of it stays within a core, half spreads so that 95 %
         * is within an interaction length of the axis.
         */
        private void hadronShower(Vec3 pos, Vec3 dir, double energy, List<Piece> pieces, int k0, double x0) {
            final double l = Math.log(Math.max(energy / 1000, 1e-3));
            final double em = Math.max(0, 1 - Math.exp(-0.18 * l));
            // Bock's fit starts at a few GeV: below 400 MeV its first exponent would go to zero
            final double a = Math.max(0.3, 0.6165 + 0.3193 * l);
            final DoubleUnaryOperator photons = gamma(a, 0.2198);
            final DoubleUnaryOperator hadrons = gamma(a, 0.9099 - 0.0237 * l);
            Start s = new Start(new Line(pos, pieces), k0, x0);
            if (e.q.medium.sides()) {
                double mm = 0;
                double depth = 0;
                for (int k = k0; k < pieces.size() && depth < 2; k++) {
                    final Piece pc = pieces.get(k);
                    final Matter mt = e.matter(pc.material());
                    if (mt != null && (mt.dense || depth == 0)) {
                        final double len = Math.min(pc.to() - (k == k0 ? x0 : pc.from()), 2 / mt.inverse[NUCLEONS]);
                        mm += len;
                        depth += len * mt.inverse[NUCLEONS];
                    }
                }
                final double wide = depth > 0 ? mm / depth : 0;
                final boolean core = rng.nextBoolean();
                s = beside(pos, dir, pieces, x0, wide * (core ? 0.04 : 0.434), 1, u -> -Math.log(1 - u));
            }
            final Vec3 from = s.line().from();
            final List<Piece> along = s.line().pieces();
            final double electric = energy * em;
            final double strong = energy - electric;
            double out = strong * (1 - lay(from, dir, strong, along, s.k(), s.x(), false, HADRONIC, hadrons));
            if (electric > 0) {
                out += electric * (1 - lay(from, dir, electric, along, s.k(), s.x(), true, HADRONIC, photons));
            }
            tally.hadLeak += out;
            ledger += out;
        }

        /** Where a shower is laid from: a line, the stretch of it and the depth along it. */
        private record Start(Line line, int k, double x) {
        }

        /**
         * A line parallel to a shower's own, all of whose energy is laid along it: at a distance drawn by its quantiles,
         * in units of a length, any way round. A primary's shower takes one of PLACES drawn once for all, evenly over the
         * circle, its unit kept to STEP.
         */
        private Start beside(Vec3 pos, Vec3 dir, List<Piece> pieces, double x0, double unit, int profile,
                             DoubleUnaryOperator quantile) {
            if (pieces != e.primaryPieces) {
                final Vec3 from = pos.add(dir.mul(x0)).add(aside(dir, quantile.applyAsDouble(rng.nextDouble()) * unit));
                return new Start(new Line(from, lane(e.q.medium, from, dir)), 0, 0);
            }
            final int place = rng.nextInt(PLACES);
            final long size = Math.round(Math.log(Math.max(unit, 1e-6)) / STEP);
            final Line line = e.beside(2 * (size * PLACES + place) + profile, place,
                quantile.applyAsDouble((place + 0.5) / PLACES) * Math.exp(size * STEP));
            final List<Piece> along = line.pieces();
            int k = 0;
            for (int hi = along.size(); k < hi; ) {
                final int mid = (k + hi) >>> 1;
                if (along.get(mid).to() <= x0) {
                    k = mid + 1;
                } else {
                    hi = mid;
                }
            }
            return k < along.size() ? new Start(line, k, x0) : new Start(new Line(line.from(), List.of()), 0, 0);
        }

        /**
         * Lays a shower's energy along a line from a point, by the share it has left before each depth: in radiation
         * lengths, or in interaction lengths, where some of it frees nucleons. The materials share what is held by a
         * minimum ionizing particle's loss in each. Returns the share held.
         */
        private double lay(Vec3 pos, Vec3 dir, double energy, List<Piece> pieces, int k0, double x0, boolean em,
                           int mechanism, DoubleUnaryOperator cdf) {
            final int n = pieces.size();
            if (share.length < n) {
                share = new double[n + 64];
            }
            double depth = 0;
            double before = 0;
            double weighted = 0;
            int end = n;
            for (int k = k0; k < n; k++) {
                share[k] = 0;
                final Piece pc = pieces.get(k);
                final Matter mt = e.matter(pc.material());
                if (mt == null) {
                    continue;
                }
                depth += (pc.to() - (k == k0 ? x0 : pc.from())) * (em ? 1 / mt.x0 : mt.inverse[NUCLEONS]);
                final double now = whole(cdf.applyAsDouble(depth));
                share[k] = now - before;
                weighted += share[k] * (em ? mt.emWeight : mt.hadWeight);
                before = now;
                if (now >= 1) {
                    end = k + 1;
                    break;
                }
            }
            if (!(weighted > 0) || !(energy > 0)) {
                return 0;
            }
            final double scale = energy * before / weighted;
            final double cos = dir.dot(e.axis);
            double at = 0;
            double done = 0;
            for (int k = k0; k < end; k++) {
                final Piece pc = pieces.get(k);
                final Matter mt = e.matter(pc.material());
                if (mt == null) {
                    continue;
                }
                final double a = k == k0 ? x0 : pc.from();
                final double len = pc.to() - a;
                final double rate = em ? 1 / mt.x0 : mt.inverse[NUCLEONS];
                final double w = scale * (em ? mt.emWeight : mt.hadWeight);
                final double freed = em ? 0 : mt.bound;
                if (share[k] > 0) {
                    final double u0 = project(pos.add(dir.mul(a)));
                    final int m = steps(len * Math.abs(cos));
                    final double all = done + share[k];
                    double last = done;
                    for (int j = 1; j <= m && last < all; j++) {
                        final double x = len * j / m;
                        final double now = j == m ? all : Math.min(all, whole(cdf.applyAsDouble(at + x * rate)));
                        spread(mechanism, u0 + (x - len / m) * cos, u0 + x * cos, (now - last) * w * (1 - freed));
                        last = now;
                    }
                    deposit(pc.volume(), mechanism, share[k] * w * (1 - freed));
                    tally.freed += share[k] * w * freed;
                    ledger += share[k] * w * freed;
                    done = all;
                }
                at += len * rate;
            }
            return before;
        }

        /** A shower's share, its last millionth put in where it is reached. */
        private static double whole(double share) {
            return share > 1 - 1e-6 ? 1 : share;
        }

        /** A vector this long across a direction, any way round. */
        private Vec3 aside(Vec3 dir, double r) {
            final Vec3 u = dir.orthogonal();
            final double phi = 2 * Math.PI * rng.nextDouble();
            return u.mul(r * Math.cos(phi)).add(dir.cross(u).mul(r * Math.sin(phi)));
        }

        /** A direction turned by an angle of this cosine, any way round. */
        private Vec3 turned(Vec3 dir, double cos) {
            return dir.mul(cos).add(aside(dir, Math.sqrt(Math.max(0, 1 - cos * cos)))).unit();
        }

        /* ---- counting ---------------------------------------------------------------------------------------------- */

        private void deposit(String volume, int mechanism, double energy) {
            tally.deposit.computeIfAbsent(volume == null ? "outside" : volume, k -> new double[4])[mechanism] += energy;
            ledger += energy;
        }

        private void profile(int mechanism, double u, double energy) {
            final int b = e.bin(u);
            if (b >= 0) {
                tally.profile[mechanism][b] += energy;
            }
        }

        /** Energy laid evenly between two depths, each bin getting what lies in it. */
        private void spread(int mechanism, double u0, double u1, double energy) {
            final double a = Math.min(u0, u1);
            final double b = Math.max(u0, u1);
            if (b - a < 1e-9) {
                profile(mechanism, a, energy);
                return;
            }
            final double to = Math.min(b, e.span);
            double from = Math.max(a, 0);
            if (from >= to) {
                return;
            }
            final double[] bins = tally.profile[mechanism];
            for (int k = e.bin(from); from < to; k++) {
                final double next = Math.min(to, e.edges[k + 1]);
                bins[k] += energy * (next - from) / (b - a);
                from = next;
            }
        }

        private double project(Vec3 p) {
            return p.sub(e.origin).dot(e.axis);
        }

        /** Steps enough to resolve a stretch this long along the primary's line. */
        private int steps(double along) {
            return (int) Math.max(1, Math.min(600, Math.ceil(along / e.width)));
        }

        /** Records how a particle ended; returns the end's node in the cascade, or null below the generations drawn. */
        private String finish(Track t, End end, double s, String volume, double energy) {
            if (t.generation == 0 && end != End.FLAVOR) {
                final int i = end.ordinal();
                tally.ends[i]++;
                final int b = e.bin(s);
                if (b >= 0) {
                    tally.endDepth[i][b]++;
                }
                tally.depthSum[i] += s >= FAR ? 0 : s;
                tally.depthSum2[i] += s >= FAR ? 0 : s * s;
            }
            if (t.key == null) {
                return null;
            }
            final String key = t.key + SEP + end.label;
            final Stat st = tally.node(key);
            st.n++;
            st.energy += energy;
            if (volume != null) {
                st.where.merge(volume, 1L, Long::sum);
            }
            return key;
        }

        private String rest(Track t, String stopKey, Rest r, String volume) {
            if (t.generation == 0) {
                tally.rests[r.ordinal()]++;
            }
            if (stopKey == null) {
                return null;
            }
            final String key = stopKey + SEP + r.label;
            final Stat st = tally.node(key);
            st.n++;
            if (volume != null) {
                st.where.merge(volume, 1L, Long::sum);
            }
            return key;
        }

        private String child(String endKey, Particle p, Track parent) {
            if (endKey == null || parent.generation + 1 > DRAWN) {
                return null;
            }
            final String key = endKey + SEP + p.display();
            tally.node(key).n++;
            return key;
        }

        private Vec3 isotropic() {
            final double cz = 2 * rng.nextDouble() - 1;
            final double sz = Math.sqrt(Math.max(0, 1 - cz * cz));
            final double phi = 2 * Math.PI * rng.nextDouble();
            return new Vec3(sz * Math.cos(phi), sz * Math.sin(phi), cz);
        }
    }

    /** A decay's products as text: "μ⁺ ν_μ". */
    static String label(List<DecayKit.Product> products) {
        final StringBuilder b = new StringBuilder();
        for (DecayKit.Product d : products) {
            b.append(b.length() > 0 ? " " : "").append(d.particle().display());
        }
        return b.toString();
    }

    /* ---- the report --------------------------------------------------------------------------------------------- */

    /** The run in words, a line per subject. */
    public static List<String> report(Result r) {
        final List<String> out = new ArrayList<>();
        final Request q = r.request;
        final Tally t = r.tally;
        final double n = Math.max(1, t.primaries);
        final Particle p = q.particle;
        final double kinetic = q.momentum * q.momentum / (Math.sqrt(q.momentum * q.momentum + p.mass() * p.mass())
            + p.mass());
        out.add(String.format(Locale.ROOT, "Fate of %s at %s%s into %s from %s along %s: %,d particles in %.2f s, a "
            + "share known to %s at worst.", p.display(), beam(q), p.mass() > 0 && kinetic > 0 ? " (T " + energy(kinetic)
            + ")" : "", q.medium.name(), point(q.origin), direction(q.direction), t.primaries, r.nanos / 1e9,
            n > 250_000 ? percent(0.5 / Math.sqrt(n)) : String.format(Locale.ROOT, "%.1f %%", 50 / Math.sqrt(n))));
        out.add("  On its line: " + (r.meetsMatter() ? path(r) + String.format(Locale.ROOT, "; %.2f interaction lengths "
            + "and %.1f radiation lengths in all.", r.lambdas, r.x0s) : "no matter."));
        out.add("  It " + ends(r) + ".");
        final String rests = rests(r);
        if (!rests.isEmpty()) {
            out.add("  At rest it " + rests + ".");
        }
        final String modes = modes(r);
        if (!modes.isEmpty()) {
            out.add("  Its decays: " + modes + ".");
        }
        final String kids = daughters(r);
        if (!kids.isEmpty()) {
            out.add("  Its daughters, per particle sent: " + kids + ".");
        }
        out.add("  Where the energy goes: " + budget(r) + ".");
        final String through = through(r);
        out.add("  What gets out, per particle sent and with its mean kinetic energy: " + (through.isEmpty() ? "nothing"
            : through) + ".");
        final String range = range(r);
        if (!range.isEmpty()) {
            out.add("  " + range);
        }
        if (r.imbalance() > 1e-6) {
            out.add(String.format(Locale.ROOT, "  The energy books are off by %.1e at worst.", r.imbalance()));
        }
        return out;
    }

    /** The volumes along the primary's line, the longest in interaction lengths first when there are many. */
    private static String path(Result r) {
        final List<String> parts = new ArrayList<>();
        final Map<String, double[]> by = new LinkedHashMap<>();
        final Map<String, String> material = new HashMap<>();
        for (Piece pc : r.path) {
            if (pc.volume() == null && pc.length() < 0.01 * r.span) {
                continue;
            }
            final String v = pc.volume() == null ? "vacuum" : pc.volume();
            by.computeIfAbsent(v, k -> new double[2])[0] += pc.length();
            if (pc.material() != null) {
                material.put(v, pc.material().name());
                by.get(v)[1] += pc.length() / Math.max(1e-30, pc.material().nuclearInteractionLength());
            }
        }
        // a face the line only touches
        by.values().removeIf(v -> v[0] < 1e-6);
        final List<String> names = new ArrayList<>(by.keySet());
        if (names.size() > 6) {
            names.sort(Comparator.comparingDouble((String v) -> -by.get(v)[1]));
        }
        for (String v : names.subList(0, Math.min(6, names.size()))) {
            parts.add(v + (material.containsKey(v) && !material.get(v).equals(v) ? " (" + material.get(v) + ")" : "")
                + " " + length(by.get(v)[0]));
        }
        return String.join(", ", parts) + (names.size() > 6 ? " and " + (names.size() - 6) + " more" : "");
    }

    /** How the primaries ended, the commonest first, with where and how deep. */
    private static String ends(Result r) {
        final Tally t = r.tally;
        final Stat root = t.tree.get(r.request.particle.display());
        final List<End> order = new ArrayList<>(List.of(End.values()));
        order.sort(Comparator.comparingLong((End e) -> -t.ends[e.ordinal()]));
        final List<String> parts = new ArrayList<>();
        for (End e : order) {
            final long c = t.ends[e.ordinal()];
            if (c == 0 || e == End.FLAVOR) {
                continue;
            }
            final StringBuilder b = new StringBuilder(e == End.ESCAPE ? "gets through" : e.label).append(' ').append(
                percent((double) c / t.primaries));
            final Stat st = root == null ? null : t.tree.get(r.request.particle.display() + SEP + e.label);
            final List<String> notes = new ArrayList<>();
            if (st != null && !st.where.isEmpty()) {
                notes.add(where(st, c));
            }
            final double mean = t.depthSum[e.ordinal()] / c;
            switch (e) {
                case INTERACT -> notes.add("after " + count(t.lambdaSum / c) + " λ on average");
                case DECAY, STOP, SHOWER, SLOW -> {
                    if (mean > 0) {
                        notes.add("at " + length(mean) + (r.entry() > 0.01 * r.span ? " from the source" : "")
                            + " on average");
                    }
                }
                case ESCAPE, SCATTER -> {
                    if (st != null && st.energy > 0) {
                        notes.add("with " + energy(st.energy / c) + " on average");
                    }
                }
                default -> {
                }
            }
            if (!notes.isEmpty()) {
                b.append(" (").append(String.join("; ", notes)).append(')');
            }
            parts.add(b.toString());
        }
        final boolean flavor = t.tree.containsKey(r.request.particle.display() + SEP + End.FLAVOR.label);
        return (flavor ? "is seen as a K⁰S or a K⁰L, half the time each, and so " : "") + String.join(", ", parts);
    }

    /** The volumes a node's particles ended in, the commonest two. */
    private static String where(Stat st, long of) {
        final List<Map.Entry<String, Long>> w = new ArrayList<>(st.where.entrySet());
        w.sort(Map.Entry.<String, Long>comparingByValue().reversed());
        final List<String> parts = new ArrayList<>();
        for (int i = 0; i < Math.min(2, w.size()); i++) {
            parts.add(w.size() == 1 ? "in " + w.get(i).getKey() : w.get(i).getKey() + " " + percent((double) w.get(i)
                .getValue() / of));
        }
        return String.join(", ", parts);
    }

    private static String rests(Result r) {
        final Tally t = r.tally;
        final long stops = t.ends[End.STOP.ordinal()];
        if (stops == 0 || t.rests[Rest.STAY.ordinal()] == stops) {
            return "";
        }
        final List<String> parts = new ArrayList<>();
        for (Rest x : Rest.values()) {
            final long c = t.rests[x.ordinal()];
            if (c > 0) {
                parts.add(x.label.replace(" at rest", "") + " " + percent((double) c / stops));
            }
        }
        return String.join(", ", parts);
    }

    private static String modes(Result r) {
        final Tally t = r.tally;
        final String root = r.request.particle.display();
        final Map<String, Long> all = new HashMap<>();
        for (String k : new String[] {root + SEP + End.DECAY.label, root + SEP + End.PROMPT.label, root + SEP
            + End.STOP.label + SEP + Rest.DECAY.label}) {
            final Stat st = t.tree.get(k);
            if (st != null) {
                st.modes.forEach((m, c) -> all.merge(m, c, Long::sum));
            }
        }
        final long sum = all.values().stream().mapToLong(Long::longValue).sum();
        final List<Map.Entry<String, Long>> list = new ArrayList<>(all.entrySet());
        list.sort(Map.Entry.<String, Long>comparingByValue().reversed());
        final List<String> parts = new ArrayList<>();
        for (int i = 0; i < Math.min(5, list.size()); i++) {
            parts.add(list.get(i).getKey() + " " + percent((double) list.get(i).getValue() / sum));
        }
        final double covered = new DecayKit(0).coverage(r.request.particle);
        if (!parts.isEmpty() && covered < 0.985) {
            parts.add(String.format(Locale.ROOT, "drawn among the catalog's exclusive modes, %s of its decays, as if "
                + "they were all", percent(covered)));
        }
        return String.join(", ", parts);
    }

    /** The first generation's particles and how they end, the commonest species first. */
    private static String daughters(Result r) {
        final String root = r.request.particle.display();
        final Tally t = r.tally;
        final Map<String, long[]> kinds = new LinkedHashMap<>();
        final Map<String, Map<String, Long>> endsOf = new HashMap<>();
        for (Map.Entry<String, Stat> en : t.tree.entrySet()) {
            final String[] parts = en.getKey().split(String.valueOf(SEP));
            if (!parts[0].equals(root)) {
                continue;
            }
            // root, end, [rest], species: a daughter; one more part: its end
            final int species = parts.length >= 3 && isEnd(parts[1]) ? (isRest(parts[2]) ? 3 : 2) : -1;
            if (species < 0 || parts.length <= species || parts[1].equals(End.FLAVOR.label)) {
                continue;
            }
            if (parts.length == species + 1) {
                kinds.computeIfAbsent(parts[species], k -> new long[1])[0] += en.getValue().n;
            } else if (parts.length == species + 2) {
                endsOf.computeIfAbsent(parts[species], k -> new HashMap<>()).merge(parts[species + 1], en.getValue().n,
                    Long::sum);
            }
        }
        final List<String> names = new ArrayList<>(kinds.keySet());
        names.sort(Comparator.comparingLong((String k) -> -kinds.get(k)[0]));
        final List<String> out = new ArrayList<>();
        for (String k : names.subList(0, Math.min(5, names.size()))) {
            final long c = kinds.get(k)[0];
            final List<Map.Entry<String, Long>> ends = new ArrayList<>(endsOf.getOrDefault(k, Map.of()).entrySet());
            ends.sort(Map.Entry.<String, Long>comparingByValue().reversed());
            final List<String> how = new ArrayList<>();
            for (int i = 0; i < Math.min(3, ends.size()); i++) {
                if (i > 0 && ends.get(i).getValue() < 0.001 * c) {
                    break;
                }
                how.add(ends.get(i).getKey() + " " + percent((double) ends.get(i).getValue() / c));
            }
            out.add(count(c / (double) t.primaries) + " " + k + (how.isEmpty() ? "" : " (" + String.join(", ", how)
                + ")"));
        }
        return String.join("; ", out);
    }

    private static boolean isEnd(String s) {
        for (End e : End.values()) {
            if (e.label.equals(s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRest(String s) {
        for (Rest e : Rest.values()) {
            if (e.label.equals(s)) {
                return true;
            }
        }
        return false;
    }

    /** Where the energy each primary brings goes: absorbed per volume, carried out, into neutrinos. */
    private static String budget(Result r) {
        final Tally t = r.tally;
        final double all = Math.max(1e-300, t.brought);
        double absorbed = 0;
        for (double[] v : t.deposit.values()) {
            absorbed += Result.total(v);
        }
        final List<String> where = new ArrayList<>();
        int shown = 0;
        for (Map.Entry<String, Double> en : r.deposits().entrySet()) {
            if (shown++ >= 3 || en.getValue() * t.primaries / all < 0.001) {
                break;
            }
            where.add(en.getKey() + " " + percent(en.getValue() * t.primaries / all));
        }
        double carried = t.emLeak + t.hadLeak;
        for (double[] v : t.escapes.values()) {
            carried += v[2];
        }
        final List<String> out = new ArrayList<>();
        final List<Map.Entry<String, Double>> leaves = leaves(r);
        final List<String> how = new ArrayList<>();
        for (int i = 0; i < Math.min(3, leaves.size()); i++) {
            if (leaves.get(i).getValue() / all >= 0.0005) {
                how.add(leaves.get(i).getKey() + " " + percent(leaves.get(i).getValue() / all));
            }
        }
        out.add(percent(absorbed / all) + " absorbed" + (where.isEmpty() ? "" : " (" + String.join(", ", where) + ")"));
        out.add(percent(carried / all) + " carried out" + (how.isEmpty() ? "" : " (" + String.join(", ", how) + ")"));
        if (t.neutrinos / all >= 0.0005 || r.request.particle.isNeutrino()) {
            out.add(percent(t.neutrinos / all) + " in neutrinos");
        }
        if (t.freed / all >= 0.0005) {
            out.add(percent(t.freed / all) + " spent freeing nucleons");
        }
        final Particle p = r.request.particle;
        final double over = p.mass() - kept(p);
        final boolean baryon = p.kind() == Particle.Kind.BARYON;
        final String what = baryon && p.pdg() < 0
            ? " (its kinetic energy, its mass and that of the nucleon it annihilates with)"
            : p.mass() > 0 && over < 0.01 ? " (its kinetic energy)"
            : baryon ? " (its kinetic energy and the " + energy(over) + " it weighs above a proton)"
            : p.mass() > 0 ? " (its kinetic energy and its mass)" : "";
        return "of the " + energy(r.brought()) + " each brings" + what + ", " + String.join(", ", out);
    }

    /** What carries energy out of the design, MeV over the run, the most first: particles, and showers' leakage. */
    static List<Map.Entry<String, Double>> leaves(Result r) {
        final Map<String, Double> m = new HashMap<>();
        r.tally.escapes.forEach((k, v) -> m.merge(k, v[2], Double::sum));
        if (r.tally.hadLeak > 0) {
            m.put("hadronic showers", r.tally.hadLeak);
        }
        if (r.tally.emLeak > 0) {
            m.put("EM showers", r.tally.emLeak);
        }
        final List<Map.Entry<String, Double>> list = new ArrayList<>(m.entrySet());
        list.sort(Map.Entry.<String, Double>comparingByValue().reversed());
        return list;
    }

    private static String through(Result r) {
        final Tally t = r.tally;
        final List<Map.Entry<String, double[]>> list = new ArrayList<>(t.escapes.entrySet());
        list.sort(Comparator.comparingDouble((Map.Entry<String, double[]> e) -> -e.getValue()[0]));
        final List<String> parts = new ArrayList<>();
        for (int i = 0; i < Math.min(6, list.size()); i++) {
            final double[] v = list.get(i).getValue();
            final double back = 1 - v[3] / v[0];
            parts.add(count(v[0] / t.primaries) + " " + list.get(i).getKey() + " (" + energy(v[1] / v[0])
                + (back >= 0.05 ? ", " + percent(back) + " backwards" : "") + ")");
        }
        if (t.neutrinoCount > 0) {
            parts.add(count((double) t.neutrinoCount / t.primaries) + (t.neutrinoCount == t.primaries ? " neutrino ("
                : " neutrinos (") + energy(t.neutrinos / t.neutrinoCount) + ")");
        }
        return String.join(", ", parts);
    }

    /** For a charged primary that stops: how far in, and how spread. */
    private static String range(Result r) {
        final Tally t = r.tally;
        final int i = End.STOP.ordinal();
        final long c = t.ends[i];
        if (r.request.particle.charge3() == 0 || c < 20 || (double) c / t.primaries < 0.05) {
            return "";
        }
        final double mean = t.depthSum[i] / c;
        final double sigma = Math.sqrt(Math.max(0, t.depthSum2[i] / c - mean * mean));
        if (sigma <= 1e-4 * mean) {
            return "";
        }
        return String.format(Locale.ROOT, "Where it stops: %s from the source on average, spread σ %s (%.2f %%).",
            length(mean), length(sigma), 100 * sigma / mean);
    }

    /* ---- words -------------------------------------------------------------------------------------------------- */

    static String percent(double f) {
        final double v = 100 * f;
        if (v == 0) {
            return "0 %";
        }
        if (v >= 99.95) {
            return v < 99.995 ? String.format(Locale.ROOT, "%.2f %%", v) : "100 %";
        }
        return v >= 10 ? String.format(Locale.ROOT, "%.1f %%", v) : v >= 1 ? String.format(Locale.ROOT, "%.2f %%", v)
            : v >= 0.01 ? String.format(Locale.ROOT, "%.3f %%", v) : v >= 1e-4 ? String.format(Locale.ROOT, "%.4f %%", v)
            : String.format(Locale.ROOT, "%.1e %%", v);
    }

    static String count(double v) {
        return v >= 10 ? String.format(Locale.ROOT, "%.1f", v) : v >= 0.1 ? String.format(Locale.ROOT, "%.2f", v)
            : v >= 0.001 ? String.format(Locale.ROOT, "%.4f", v) : String.format(Locale.ROOT, "%.1e", v);
    }

    /** A length in mm with three figures in its best unit. */
    public static String length(double mm) {
        final double a = Math.abs(mm);
        if (a >= 999.5) {
            return figures(mm / 1000) + " m";
        }
        if (a >= 9.995) {
            return figures(mm / 10) + " cm";
        }
        if (a >= 0.9995 || a == 0) {
            return figures(mm) + " mm";
        }
        return figures(mm * 1000) + " µm";
    }

    /** An energy in MeV with three figures in its best unit. */
    public static String energy(double mev) {
        final double a = Math.abs(mev);
        if (a >= 999_500) {
            return figures(mev / 1e6) + " TeV";
        }
        if (a >= 999.5) {
            return figures(mev / 1000) + " GeV";
        }
        if (a >= 0.9995 || a == 0) {
            return figures(mev) + " MeV";
        }
        return figures(mev * 1000) + " keV";
    }

    /** A request's beam in words: a momentum, a photon's energy, or rest. */
    static String beam(Request q) {
        return q.momentum <= 0 ? "rest" : energy(q.momentum) + (q.particle.mass() > 0 ? "/c" : "");
    }

    private static String figures(double v) {
        final double a = Math.abs(v);
        return a >= 99.95 ? String.format(Locale.ROOT, "%.0f", v) : a >= 9.995 ? String.format(Locale.ROOT, "%.1f", v)
            : String.format(Locale.ROOT, "%.2f", v);
    }

    static String point(Vec3 p) {
        return String.format(Locale.ROOT, "(%s, %s, %s) mm", Units.num(Math.rint(p.x() * 10) / 10),
            Units.num(Math.rint(p.y() * 10) / 10), Units.num(Math.rint(p.z() * 10) / 10));
    }

    static String direction(Vec3 d) {
        final Vec3 u = d.unit();
        for (int k = 0; k < 3; k++) {
            if (Math.abs(Math.abs(u.get(k)) - 1) < 1e-9) {
                return (u.get(k) > 0 ? "+" : "-") + "xyz".charAt(k);
            }
        }
        return String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", u.x(), u.y(), u.z());
    }
}
