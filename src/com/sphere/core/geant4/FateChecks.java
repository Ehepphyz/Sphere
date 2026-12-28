package com.sphere.core.geant4;

import com.sphere.core.particles.DecayKit;
import com.sphere.core.particles.Particle;
import com.sphere.core.particles.ParticleCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;

/**
 * Checks of the fate of particles in matter, each against a value known apart from it: NIST's proton ranges (PSTAR) and
 * photon attenuations (XCOM), the PDG's muon ranges, losses and interaction lengths, measured muon captures, closed
 * formulas where one exists, Sphere's own electromagnetic Monte Carlo, the depth calorimeters are built to; then the
 * energy books and the seeds.
 */
public final class FateChecks {

    private final List<String> lines = new ArrayList<>();
    private int passed, failed;
    private final NistDB nist = NistDB.get();

    private FateChecks() {
    }

    /** Every check, as lines for the console; the last says how many passed. */
    public static List<String> run() {
        final FateChecks c = new FateChecks();
        c.lines.add("Checks of the fate of particles in matter, each against a value known apart from it:");
        c.lines.add("");
        c.tables();
        c.flights();
        c.showers();
        c.books();
        c.lines.add("");
        c.lines.add(String.format(Locale.ROOT, "%d of %d checks passed%s", c.passed, c.passed + c.failed,
            c.failed == 0 ? "." : ": the failures above say what differed."));
        return c.lines;
    }

    private void check(boolean ok, String what, String detail) {
        lines.add((ok ? "  ✓ " : "  ✗ ") + what + ": " + detail);
        if (ok) {
            passed++;
        } else {
            failed++;
        }
    }

    /** The farthest of several values from what each should be, and which one it is. */
    private static final class Farthest {
        private double off;
        private String at = "";

        void add(String what, double got, double want, String unit) {
            final double d = Math.abs(got / want - 1);
            if (at.isEmpty() || d > off) {
                off = d;
                at = String.format(Locale.ROOT, "%s %.4g%s against %.4g", what, got, unit, want);
            }
        }

        String text() {
            return String.format(Locale.ROOT, "within %.1f %% (the farthest, %s)", 100 * off, at);
        }
    }

    private Fate.Matter matter(String name) {
        return new Fate.Matter(nist.material(name));
    }

    private Fate.Layer layer(String name, double mm) {
        return new Fate.Layer(name, nist.material(name), mm);
    }

    private static Fate.Result send(String particle, double momentum, int primaries, Fate.Medium medium, double z) {
        final Fate.Request q = new Fate.Request();
        q.particle = ParticleCatalog.find(particle);
        q.momentum = momentum;
        q.primaries = primaries;
        q.medium = medium;
        q.origin = new Vec3(0, 0, z);
        return Fate.run(q);
    }

    private static Fate.Result send(String particle, double momentum, int primaries, Fate.Layer... layers) {
        return send(particle, momentum, primaries, Fate.stack(List.of(layers), "layers"), 0);
    }

    /** The momentum of a kinetic energy. */
    private static double p(double kinetic, double mass) {
        return Math.sqrt(kinetic * (kinetic + 2 * mass));
    }

    /* ---- what the flights read -------------------------------------------------------------------------------------- */

    private void tables() {
        // CSDA ranges of protons in water, NIST's PSTAR, mm
        final double mp = ParticleCatalog.find("p").mass();
        final Fate.Stopping water = matter("G4_WATER").stopping(mp, 1);
        final Farthest pstar = new Farthest();
        final double[][] ranges = {{50, 22.27}, {70, 40.80}, {100, 77.18}, {150, 157.7}, {200, 259.6}, {250, 379.4}};
        for (double[] v : ranges) {
            pstar.add(String.format(Locale.ROOT, "%.0f MeV", v[0]), water.range(v[0]), v[1], " mm");
        }
        check(pstar.off < 0.01, "ranges of protons in water from 50 to 250 MeV against NIST's", pstar.text());

        // CSDA ranges of muons in standard rock, PDG, in metres of water equivalent; rock is mostly quartz
        final Material quartz = nist.material("G4_SILICON_DIOXIDE");
        final Fate.Stopping rock = new Fate.Matter(quartz).stopping(ParticleCatalog.find("mu-").mass(), 1);
        final Farthest muons = new Farthest();
        for (double[] v : new double[][] {{10, 50}, {100, 410}, {1000, 2450}}) {
            muons.add(String.format(Locale.ROOT, "%.0f GeV", v[0]),
                0.001 * quartz.densityGcm3() * rock.range(1000 * v[0]), v[1], " m w.e.");
        }
        check(muons.off < 0.04, "ranges of muons in rock from 10 GeV to 1 TeV against the PDG's", muons.text());

        // Interaction lengths of mixtures, PDG, cm: the elements' own set the cross sections, these do not
        final Farthest lambda = new Farthest();
        final Object[][] mixed = {{"G4_WATER", 83.33}, {"G4_AIR", 74770.0}, {"G4_POLYSTYRENE", 77.07},
            {"G4_PbWO4", 20.27}, {"G4_CESIUM_IODIDE", 38.04}};
        for (Object[] v : mixed) {
            lambda.add(((String) v[0]).substring(3), matter((String) v[0]).lambda() / 10, (Double) v[1], " cm");
        }
        check(lambda.off < 0.02, "interaction lengths of 5 mixtures against the PDG's", lambda.text());

        final Farthest pions = new Farthest();
        final Object[][] pionic = {{"G4_C", 117.8}, {"G4_Fe", 160.8}, {"G4_Pb", 226.2}};
        for (Object[] v : pionic) {
            final Material m = nist.material((String) v[0]);
            pions.add(((String) v[0]).substring(3), 0.1 * m.densityGcm3() / new Fate.Matter(m).inverse[1],
                (Double) v[1], " g/cm²");
        }
        check(pions.off < 0.05, "interaction lengths of pions in C, Fe and Pb against the PDG's", pions.text());

        // Captured share of stopped μ⁻, from the lifetimes measured by Suzuki, Measday and Roalsvig, in elements whose
        // lifetimes the code does not hold
        final Farthest capture = new Farthest();
        final Object[][] caught = {{"Mg", 12, 24.305, 0.514}, {"Ti", 22, 47.867, 0.852}, {"Ag", 47, 107.87, 0.961}};
        for (Object[] v : caught) {
            capture.add((String) v[0], Fate.muonCapture((Integer) v[1], (Double) v[2]), (Double) v[3], "");
        }
        check(capture.off < 0.03, "share of stopped μ⁻ that Mg, Ti and Ag capture against the measured lifetimes",
            capture.text());
    }

    /* ---- single flights -------------------------------------------------------------------------------------------- */

    private void flights() {
        // A K⁰S in iron: decay and interaction at constant speed have a closed form
        final int n = 60_000;
        final Particle ks = ParticleCatalog.find("K_S0");
        final Fate.Result r = send("K_S0", 5000, n, layer("G4_Fe", 300));
        final double decays = ks.mass() / (DecayKit.cTau(ks) * 5000);
        final double meets = matter("G4_Fe").inverse[2];
        final double ends = 1 - Math.exp(-(decays + meets) * 300);
        final double wantDecay = ends * decays / (decays + meets);
        final double wantMeet = ends * meets / (decays + meets);
        final double gotDecay = r.share(Fate.End.DECAY);
        final double gotMeet = r.share(Fate.End.INTERACT);
        check(near(gotDecay, wantDecay, n) && near(gotMeet, wantMeet, n),
            "K⁰S of 5 GeV/c in 30 cm of iron against the closed formula", String.format(Locale.ROOT,
                "decays in flight %.2f %% (%.2f), interacts %.2f %% (%.2f)", 100 * gotDecay, 100 * wantDecay,
                100 * gotMeet, 100 * wantMeet));

        // A π⁺ slowing down in air ages faster and faster: against its proper time added up millimetre after millimetre
        final Particle pi = ParticleCatalog.find("pi+");
        final Material air = nist.material("G4_AIR");
        final double m = pi.mass();
        double t = 10;
        double clock = 0;
        while (t > 0.02) {
            final double half = t - 0.5 * BeamPhysics.bethe(air, m, 1, p(t, m) / m);
            final double bg = p(half, m) / m;
            t -= BeamPhysics.bethe(air, m, 1, bg);
            clock += 1 / bg;
        }
        final double want = 1 - Math.exp(-clock / DecayKit.cTau(pi));
        final double got = send("pi+", p(10, m), n, layer("G4_AIR", 60_000)).share(Fate.End.DECAY);
        check(Math.abs(got - want) < 0.002 + 3 * Math.sqrt(want * (1 - want) / n),
            "π⁺ of 10 MeV slowing down in air, against millimetre steps",
            String.format(Locale.ROOT, "%.2f %% decay before they stop (%.2f)", 100 * got, 100 * want));

        // The spread of a Bragg peak: σ = 0.012 R^0.935 in water, cm (Bortfeld, Med. Phys. 24 (1997) 2024)
        final double mp = ParticleCatalog.find("p").mass();
        final Farthest peak = new Farthest();
        for (double e : new double[] {100, 200}) {
            final Fate.Tally s = send("p", p(e, mp), 20_000, layer("G4_WATER", 400)).tally;
            final int i = Fate.End.STOP.ordinal();
            final double mean = s.depthSum[i] / s.ends[i];
            final double sigma = Math.sqrt(s.depthSum2[i] / s.ends[i] - mean * mean);
            peak.add(String.format(Locale.ROOT, "%.0f MeV", e), sigma, 0.12 * Math.pow(mean / 10, 0.935), " mm");
        }
        check(peak.off < 0.12, "spread of the depth where protons of 100 and 200 MeV stop in water", peak.text());

        // 1 MeV photons through 20 cm of water without a scatter: XCOM's 0.07072 cm²/g
        final double through = Math.exp(-0.07072 * 20);
        final double g = send("gamma", 1, n, layer("G4_WATER", 200)).share(Fate.End.ESCAPE);
        check(near(g, through, n), "photons of 1 MeV through 20 cm of water against NIST's attenuation",
            String.format(Locale.ROOT, "%.2f %% get through untouched (%.2f)", 100 * g, 100 * through));
    }

    /** Within three standard deviations and three thousandths of itself. */
    private static boolean near(double got, double want, int n) {
        return Math.abs(got - want) < 0.003 * want + 3 * Math.sqrt(want * (1 - want) / n);
    }

    /* ---- showers ---------------------------------------------------------------------------------------------------- */

    private void showers() {
        // Two sampling calorimeters, layer by layer, against the electrons and photons followed one by one
        final Farthest absorbed = new Farthest();
        final Farthest seen = new Farthest();
        final Object[][] stacks = {{"G4_Pb", 5.0, "G4_POLYSTYRENE", 5.0, 45}, {"G4_W", 3.0, "G4_Si", 0.5, 40}};
        for (Object[] v : stacks) {
            final List<Fate.Layer> layers = new ArrayList<>();
            final List<EmCascade.Slab> slabs = new ArrayList<>();
            for (int i = 0; i < (Integer) v[4]; i++) {
                layers.add(layer((String) v[0], (Double) v[1]));
                layers.add(layer((String) v[2], (Double) v[3]));
                slabs.add(new EmCascade.Slab(layers.get(2 * i).material(), (Double) v[1], false));
                slabs.add(new EmCascade.Slab(layers.get(2 * i + 1).material(), (Double) v[3], true));
            }
            final EmCascade.Run mc = new EmCascade(slabs, 0).run(1, 2000, 300, 5);
            double heavy = 0;
            double light = 0;
            for (int i = 0; i < slabs.size(); i++) {
                if (i % 2 == 0) {
                    heavy += mc.profile[i];
                } else {
                    light += mc.profile[i];
                }
            }
            final Map<String, Double> d = send("e-", p(2000, EmPhysics.ME), 4000, Fate.stack(layers, "layers"), 0)
                .deposits();
            absorbed.add(((String) v[0]).substring(3), d.get((String) v[0]), heavy, " MeV");
            seen.add(((String) v[2]).substring(3), d.get((String) v[2]), light, " MeV");
        }
        check(absorbed.off < 0.03 && seen.off < 0.1,
            "electrons of 2 GeV in lead and plastic, in tungsten and silicon, against Sphere's Monte Carlo",
            "the absorbers " + absorbed.text() + ", the active layers " + seen.text());

        // One narrow crystal, walked by the navigator, loses its shower by the sides
        final double half = 25;
        final double length = 230;
        final Material tungstate = nist.material("G4_PbWO4");
        final EmCascade.Run mc = new EmCascade(List.of(new EmCascade.Slab(tungstate, length, true)), half)
            .run(1, 1000, 300, 6);
        final double held = EmCascade.Run.stats(mc.deposited)[0] / 1000;
        double fate = Double.NaN;
        String why = "";
        try {
            fate = send("e-", p(1000, EmPhysics.ME), 6000, Fate.of(crystal("G4_PbWO4", half, length), "a crystal"),
                -length / 2 - 20).deposits().getOrDefault("Crystal", 0.0) / 1000;
        } catch (GeometryException e) {
            why = ": " + e.getMessage();
        }
        check(Math.abs(fate - held) < 0.03, "a 5 × 5 × 23 cm³ crystal of PbWO₄ under electrons of 1 GeV, against the same",
            String.format(Locale.ROOT, "it holds %.1f %% (%.1f)%s", 100 * fate, 100 * held, why));

        // The depth calorimeters are built to: t_max + 2.5 E^0.13 interaction lengths hold 95 %, t_max = 0.2 ln E + 0.7
        final double lambda = matter("G4_Fe").lambda();
        final Farthest depth = new Farthest();
        for (double e : new double[] {50, 100, 200}) {
            final Fate.Result r = send("p", 1000 * e, 4000, layer("G4_Fe", 20 * lambda));
            depth.add(String.format(Locale.ROOT, "%.0f GeV", e), depthHolding(r, 0.95) / lambda,
                0.2 * Math.log(e) + 0.7 + 2.5 * Math.pow(e, 0.13), " λ");
        }
        check(depth.off < 0.1, "depth of iron that holds 95 % of a proton's shower against Fabjan and Ludlam's rule",
            depth.text());
    }

    /** The depth before which a run leaves this share of what it leaves in all, mm. */
    private static double depthHolding(Fate.Result r, double share) {
        final double[] bins = new double[r.edges.length - 1];
        double all = 0;
        for (double[] mechanism : r.tally.profile) {
            for (int i = 0; i < bins.length; i++) {
                bins[i] += mechanism[i];
                all += mechanism[i];
            }
        }
        double before = 0;
        for (int i = 0; i < bins.length; i++) {
            if (before + bins[i] >= share * all) {
                return r.edges[i] + (share * all - before) / bins[i] * (r.edges[i + 1] - r.edges[i]);
            }
            before += bins[i];
        }
        return r.span();
    }

    /** A crystal alone in the middle of a world of air. */
    private static Geometry crystal(String material, double half, double length) throws GeometryException {
        final Geometry g = Geometry.blank();
        final Solid box = Solids.create("box", "Crystal_s");
        box.set("x", Units.num(2 * half) + "*mm");
        box.set("y", Units.num(2 * half) + "*mm");
        box.set("z", Units.num(length) + "*mm");
        g.addSolid(box);
        final LogicalVolume lv = new LogicalVolume("Crystal", box, material);
        g.addVolume(lv);
        g.place(lv, g.world(), "Crystal_p");
        g.rebuild();
        return g;
    }

    /* ---- the books and the seeds ------------------------------------------------------------------------------------ */

    private void books() {
        // Whatever happens to a particle, what it brings must be found again: absorbed, carried out, or freeing nucleons
        final Fate.Layer[] mixed = {layer("G4_Si", 10), layer("G4_AIR", 2000), layer("G4_Pb", 30),
            layer("G4_POLYSTYRENE", 200), layer("G4_Fe", 400)};
        double worst = 0;
        String at = "";
        final Object[][] cases = {{"anti-p", 300.0}, {"anti-n", 200.0}, {"K-", 300.0}, {"K_L0", 2000.0}, {"pi-", 150.0},
            {"mu-", 120.0}, {"Omega-", 5000.0}, {"Sigma-", 500.0}, {"B0", 1e4}, {"tau-", 2e4}, {"e+", 30.0},
            {"gamma", 8.0}, {"n", 400.0}};
        for (Object[] v : cases) {
            final double off = send((String) v[0], (Double) v[1], 1500, mixed).imbalance();
            if (off >= worst) {
                worst = off;
                at = ParticleCatalog.find((String) v[0]).display();
            }
        }
        check(worst < 1e-6, "energy books of every one of 1,500 particles of 13 kinds, from μ⁻ at rest to B⁰",
            String.format(Locale.ROOT, "off by %.0e of what it brings at worst (a %s)", worst, at));

        // The tasks have their own seeds: neither the threads nor their order may change a run
        final List<String> many = words(send("K-", 300, 5000, mixed));
        List<String> one;
        try (ForkJoinPool pool = new ForkJoinPool(1)) {
            one = words(pool.submit(() -> send("K-", 300, 5000, mixed)).join());
        }
        check(many.equals(one), "the same seed on one thread and on all of them",
            many.equals(one) ? "the same report, word for word" : "two different reports");
    }

    /** A report without its first line, which gives the time it took. */
    private static List<String> words(Fate.Result r) {
        final List<String> out = Fate.report(r);
        return out.subList(1, out.size());
    }
}
