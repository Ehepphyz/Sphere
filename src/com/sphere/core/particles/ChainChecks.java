package com.sphere.core.particles;

import com.sphere.core.clhep.genfun.CumulativeChiSquare;
import com.sphere.core.hepmc3.FourVector;
import com.sphere.core.hepmc3.GenEvent;
import com.sphere.core.hepmc3.GenParticle;
import com.sphere.core.hepmc3.ReaderAscii;
import com.sphere.core.hepmc3.ReaderRootTree;
import com.sphere.core.particles.ChainGenerator.Request;
import com.sphere.core.particles.ChainGenerator.Result;
import com.sphere.core.particles.ChainGenerator.Way;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Checks of the chain generator, each against a value known apart from it: the momenta, lifetimes and fractions the
 * PDG lists, the thresholds of classic reactions, the laws the reasoner applies, the φ's line shape, three-body phase
 * space; then the files Geant4 and ROOT will read, read back.
 */
public final class ChainChecks {

    /** Proton and charged kaon masses, MeV: the PDG's. */
    private static final double PROTON = 938.27209;
    private static final double KAON = 493.677;

    private final List<String> lines = new ArrayList<>();
    private int passed, failed;

    private ChainChecks() {
    }

    /** Every check, as lines for the console; the last says how many passed. */
    public static List<String> run() {
        final ChainChecks c = new ChainChecks();
        c.lines.add("Checks of the chain generator, each against a value known apart from it:");
        c.lines.add("");
        c.decays();
        c.reactions();
        c.shapes();
        c.files();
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

    private static Result make(String process, int events, double momentum, double sqrts, double stable, long seed,
                               Path folder) throws IOException {
        final Request q = new Request();
        q.process = process;
        q.events = events;
        q.momentum = momentum;
        q.sqrts = sqrts;
        q.stable = stable;
        q.seed = seed;
        return ChainGenerator.generate(q, folder, null);
    }

    private static Result make(String process, int events, double momentum) throws IOException {
        return make(process, events, momentum, Double.NaN, ChainGenerator.STABLE_MM, 1, null);
    }

    /* ---- decays ---------------------------------------------------------------------------------------------------- */

    private void decays() {
        // the PDG's p (MeV/c) of each two-body decay, and the parent's mean life (ps) when it has one to measure
        final Object[][] pdg = {
            {"K_S0 -> pi+ pi-", 206.0, 89.54}, {"Lambda -> p pi-", 101.0, 261.7}, {"Sigma+ -> p pi0", 189.0, 80.18},
            {"Xi- -> Lambda pi-", 140.0, 163.9}, {"Omega- -> Lambda K-", 211.0, 82.1},
            {"J/psi -> mu+ mu-", 1545.0, Double.NaN}, {"D0 -> K- pi+", 861.0, 0.4103},
            {"D*(2010)+ -> D0 pi+", 39.0, Double.NaN}, {"B0 -> J/psi K0", 1683.0, 1.517},
            {"B+ -> J/psi K+", 1684.0, 1.638}, {"pi+ -> mu+ nu_mu", 30.0, 26033.0}, {"K+ -> mu+ nu_mu", 236.0, 12380.0},
            {"tau- -> pi- nu_tau", 883.0, 0.2903}};
        double worstP = 0;
        String atP = "";
        double worstPull = 0;
        String atPull = "";
        int lives = 0;
        String error = null;
        for (Object[] x : pdg) {
            try {
                // in flight: the momenta are read back in each parent's own frame, the lifetimes from Δt·m/E
                final Result r = make((String) x[0], 10_000, 5000);
                final Particle top = r.process.initial.get(0);
                final Way w = r.tally.ways.get(top).values().iterator().next();
                final double p = w.restSum / w.restCount;
                final double d = Math.abs(p - (Double) x[1]);
                if (d >= worstP) {
                    worstP = d;
                    atP = String.format(Locale.ROOT, "%s %.2f against %.0f", w.text(), p, (Double) x[1]);
                }
                final double tau = (Double) x[2];
                final double[] l = r.tally.life.get(top);
                if (!Double.isNaN(tau) && l != null) {
                    lives++;
                    final double ct = tau * 1e-12 * DecayGenerator.C_MM;
                    final double mean = l[1] / l[0];
                    final double pull = (mean - ct) / (ct / Math.sqrt(l[0]));
                    if (Math.abs(pull) >= Math.abs(worstPull)) {
                        worstPull = pull;
                        atPull = String.format(Locale.ROOT, "%s %s against %s", top.display, ChainGenerator.time(mean,
                            mean / Math.sqrt(l[0])), ChainGenerator.time(ct, Double.NaN));
                    }
                }
            } catch (IOException | RuntimeException e) {
                error = x[0] + ": " + e.getMessage();
                break;
            }
        }
        if (error != null) {
            check(false, "two-body decays generated", error);
            return;
        }
        check(worstP <= 0.6, "momenta of " + pdg.length + " two-body decays against the PDG's, which gives whole MeV/c",
            String.format(Locale.ROOT, "within %.2f MeV/c (the farthest, %s)", worstP, atP));
        check(Math.abs(worstPull) < 4, "mean lives of " + lives + " particles found again from their decay vertices, "
            + "10,000 each at 5 GeV/c", String.format(Locale.ROOT, "the largest pull %+.2f σ, %s", worstPull, atPull));

        // the measured fractions drawn as they are listed
        try {
            final StringBuilder b = new StringBuilder();
            double least = 1;
            for (String name : new String[] {"D0", "tau-"}) {
                final Result r = make(name, 40_000, Double.NaN);
                final Particle top = r.process.initial.get(0);
                final double[] fit = ChainGenerator.chi2(r.tally, top);
                final double prob = 1 - new CumulativeChiSquare((int) fit[1]).call(fit[0]);
                least = Math.min(least, prob);
                b.append(b.length() > 0 ? "; " : "").append(String.format(Locale.ROOT, "%s χ² %.1f for %d degrees of "
                    + "freedom (p = %.2f)", top.display, fit[0], (int) fit[1], prob));
            }
            check(least > 1e-3, "every decay of D⁰ and τ⁻ drawn by its measured fraction, 40,000 each", b.toString());
        } catch (IOException | RuntimeException e) {
            check(false, "fractions drawn", e.getMessage());
        }

        // a chain stands for the product of its fractions
        try {
            final Result r = make("B0 -> (J/psi -> mu+ mu-) (K_S0 -> pi+ pi-)", 1000, 10_000);
            final double visible = r.tally.visibleSum / r.tally.events;
            // half of B⁰ → J/ψ K⁰ is K⁰S, then J/ψ → μ⁺μ⁻ and K⁰S → π⁺π⁻
            final double pdgValue = 0.5 * 8.68e-4 * 0.05961 * 0.6920;
            check(Math.abs(visible / pdgValue - 1) < 0.01, "what B⁰ → J/ψ(μ⁺μ⁻) K⁰S(π⁺π⁻) stands for, against "
                + "½ · 8.68×10⁻⁴ · 5.961 % · 69.20 % from the PDG", String.format(Locale.ROOT, "%.4g against %.4g",
                visible, pdgValue));
        } catch (IOException | RuntimeException e) {
            check(false, "a chain's fraction", e.getMessage());
        }

        // flight: βγcτ
        try {
            final Result r = make("K_S0 -> pi+ pi-", 20_000, 2000);
            final Particle k = r.process.initial.get(0);
            final double[] fl = r.tally.flight.get(k);
            final double mean = fl[1] / fl[0];
            // the PDG's cτ, 2.6844 cm, and mass, 497.611 MeV
            final double expected = 2000 / 497.611 * 26.844;
            final double pull = (mean - expected) / (expected / Math.sqrt(fl[0]));
            check(Math.abs(pull) < 4, "mean flight of K⁰S of 2 GeV/c against βγcτ from the PDG's cτ, 2.6844 cm",
                String.format(Locale.ROOT, "%.2f mm against %.2f mm, pull %+.2f σ", mean, expected, pull));
        } catch (IOException | RuntimeException e) {
            check(false, "flight", e.getMessage());
        }
    }

    /* ---- reactions -------------------------------------------------------------------------------------------------- */

    private void reactions() {
        // classic thresholds: a beam's momentum on a target at rest (MeV/c), a kinetic energy (MeV), or √s (MeV)
        final Object[][] th = {
            {"pi- p -> K0 Lambda", "p", 896.6, "π⁻p → K⁰Λ, 0.897 GeV/c"},
            {"anti-p p -> anti-Lambda Lambda", "p", 1435.0, "p̄p → Λ̄Λ, 1.435 GeV/c (PS185 at LEAR)"},
            {"p p -> p p p anti-p", "T", 6 * PROTON, "pp → ppp p̄, 6 m_p = 5.63 GeV (the Bevatron's antiproton)"},
            {"e+ e- -> B0 anti-B0", "sqrts", 10559.3, "e⁺e⁻ → B⁰B̄⁰, 10.559 GeV"}};
        double worst = 0;
        final List<String> seen = new ArrayList<>();
        String bad = null;
        for (Object[] x : th) {
            final String how = (String) x[1];
            final double value = (Double) x[2];
            try {
                final double above;
                final double below;
                if (how.equals("sqrts")) {
                    above = value * 1.002;
                    below = value * 0.98;
                } else if (how.equals("T")) {
                    final double p = Math.sqrt(value * value + 2 * value * PROTON);
                    above = p * 1.03;
                    below = p * 0.98;
                } else {
                    above = value * 1.03;
                    below = value * 0.98;
                }
                final boolean collider = how.equals("sqrts");
                final Result r = collider ? make((String) x[0], 200, Double.NaN, above, ChainGenerator.STABLE_MM, 1, null)
                    : make((String) x[0], 200, above);
                final double found = collider ? r.threshold : how.equals("T")
                    ? Math.sqrt(r.thresholdMomentum * r.thresholdMomentum + PROTON * PROTON) - PROTON : r.thresholdMomentum;
                worst = Math.max(worst, Math.abs(found / value - 1));
                seen.add(String.format(Locale.ROOT, "%s %s", ((String) x[3]).split(",")[0], collider || how.equals("T")
                    ? ChainGenerator.gev(found) : ChainGenerator.gev(found) + "/c"));
                boolean refused = false;
                try {
                    if (collider) {
                        make((String) x[0], 10, Double.NaN, below, ChainGenerator.STABLE_MM, 1, null);
                    } else {
                        make((String) x[0], 10, below);
                    }
                } catch (IllegalArgumentException e) {
                    refused = e.getMessage().contains("below its threshold");
                }
                if (!refused) {
                    bad = x[3] + " generated 2 % below its threshold";
                }
            } catch (IOException | RuntimeException e) {
                bad = x[0] + ": " + e.getMessage();
            }
        }
        check(bad == null && worst < 5e-4, "thresholds of 4 classic reactions, each refused 2 % below",
            bad != null ? bad : String.format(Locale.ROOT, "within %.3f %%: %s", 100 * worst, String.join("; ", seen)));

        // what the laws forbid is refused, with the law it breaks
        final String[][] forbidden = {{"p -> e+ pi0", "baryon number"}, {"n -> p e-", "electron number"},
            {"K+ -> pi+ pi+", "charge"}, {"e+ e- -> mu+ e-", "muon number"}};
        final List<String> said = new ArrayList<>();
        boolean all = true;
        for (String[] f : forbidden) {
            String message = null;
            try {
                make(f[0], 10, Double.NaN);
            } catch (IllegalArgumentException | IOException e) {
                message = e.getMessage();
            }
            final boolean ok = message != null && message.contains(f[1]);
            all &= ok;
            said.add(ChainGenerator.processText(ChainGenerator.parse(f[0])).replace(" → its measured decays", "") + " ("
                + (ok ? f[1] : message == null ? "generated" : message) + ")");
        }
        check(all, "processes the conservation laws forbid, refused with the law they break", String.join(", ", said));

        // formation at a resonance's mass, and nowhere else
        try {
            final Result r = make("e+ e- -> phi", 100, Double.NaN, Double.NaN, ChainGenerator.STABLE_MM, 1, null);
            boolean refused = false;
            try {
                make("e+ e- -> phi", 10, Double.NaN, 1100, ChainGenerator.STABLE_MM, 1, null);
            } catch (IllegalArgumentException e) {
                refused = e.getMessage().contains("not formed");
            }
            check(Math.abs(r.sqrts - 1019.461) < 0.01 && refused, "e⁺e⁻ → φ formed at the φ's mass, 1019.461 MeV, and "
                + "refused at 1.1 GeV", String.format(Locale.ROOT, "√s = %.3f MeV%s", r.sqrts, refused ? ", refused at "
                + "1.1 GeV" : ", yet generated at 1.1 GeV"));
        } catch (IOException | RuntimeException e) {
            check(false, "formation", e.getMessage());
        }

        // K⁰ is half K⁰S, half K⁰L
        try {
            final Result r = make("pi- p -> K0 Lambda", 20_000, 5000);
            final long s = count(r, "K_S0");
            final long l = count(r, "K_L0");
            final double share = (double) s / (s + l);
            final double pull = (share - 0.5) / Math.sqrt(0.25 / (s + l));
            check(Math.abs(pull) < 4, "the K⁰ of π⁻p → K⁰Λ seen as K⁰S or K⁰L, half each", String.format(Locale.ROOT,
                "K⁰S %.2f %% of %,d, pull %+.2f σ", 100 * share, s + l, pull));
        } catch (IOException | RuntimeException e) {
            check(false, "K⁰ as K⁰S and K⁰L", e.getMessage());
        }

        // four-momentum at every vertex of a deep chain
        try {
            final Result r = make("e+ e- -> Upsilon(4S)", 2000, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY, 1, null);
            check(r.tally.imbalance < 1e-6, "four-momentum conserved at every vertex of e⁺e⁻ → Υ(4S), every particle "
                + "decayed", String.format(Locale.ROOT, "to %.1e MeV over %,d events, %.1f particles each",
                r.tally.imbalance, r.tally.events, (double) r.tally.particles / r.tally.events));
        } catch (IOException | RuntimeException e) {
            check(false, "four-momentum", e.getMessage());
        }
    }

    private static long count(Result r, String name) {
        final Particle p = ParticleCatalog.find(name);
        final long[] c = r.tally.finalCount.get(p);
        return c == null ? 0 : c[0];
    }

    /* ---- line shapes and phase space -------------------------------------------------------------------------------- */

    private void shapes() {
        // the φ: the PDG's mass 1019.461 MeV, width 4.249 MeV, and nothing below K⁺K⁻
        try {
            final Result r = make("phi -> K+ K-", 40_000, Double.NaN);
            final Particle phi = r.process.initial.get(0);
            final double[] s = ChainGenerator.shape(r.tally.masses.get(phi).values());
            final double low = r.tally.lowest.get(phi).mass;
            final boolean ok = s != null && Math.abs(s[0] - 1019.461) < 0.15 * 4.249 && Math.abs(s[1] / 4.249 - 1) < 0.1
                && low >= 2 * KAON;
            check(ok, "the φ's line shape against the PDG's mass and width, above the K⁺K⁻ threshold", s == null
                ? "no spread" : String.format(Locale.ROOT, "peak %.2f MeV (1019.46), full width at half maximum %.2f MeV "
                + "(4.25), the lightest %.2f MeV (threshold %.2f)", s[0], s[1], low, 2 * KAON));
        } catch (IOException | RuntimeException e) {
            check(false, "the φ's line shape", e.getMessage());
        }

        // three-body phase space: an even Dalitz plot, its projection against the analytic one
        try {
            final Result r = make("D+ -> K- pi+ pi+", 40_000, Double.NaN);
            final Way d = r.tally.dalitz;
            final double big = d.parent.mass;
            final double m1 = d.products.get(0).mass;
            final double m2 = d.products.get(1).mass;
            final double m3 = d.products.get(2).mass;
            final double[] a = r.tally.m12.values();
            final double[] b = r.tally.m13.values();
            final double lo = (m1 + m2) * (m1 + m2);
            final double hi = (big - m3) * (big - m3);
            final int bins = 20;
            final double[] seen = new double[bins];
            int outside = 0;
            for (int i = 0; i < a.length; i++) {
                final int k = (int) Math.floor((a[i] - lo) / (hi - lo) * bins);
                if (k >= 0 && k < bins) {
                    seen[k]++;
                }
                final double[] edge = edges(a[i], big, m1, m2, m3);
                if (b[i] < edge[0] - 1e-6 * big * big || b[i] > edge[1] + 1e-6 * big * big) {
                    outside++;
                }
            }
            // phase space is even in (m12², m13²): the projection follows the height of the region, 4 p1* p3*
            final double[] shape = new double[bins];
            double total = 0;
            for (int k = 0; k < bins; k++) {
                for (int j = 0; j < 200; j++) {
                    final double s12 = lo + (hi - lo) * (k + (j + 0.5) / 200) / bins;
                    final double[] edge = edges(s12, big, m1, m2, m3);
                    shape[k] += edge[1] - edge[0];
                }
                total += shape[k];
            }
            double chi2 = 0;
            for (int k = 0; k < bins; k++) {
                final double expected = a.length * shape[k] / total;
                chi2 += (seen[k] - expected) * (seen[k] - expected) / expected;
            }
            final double prob = 1 - new CumulativeChiSquare(bins - 1).call(chi2);
            check(prob > 1e-3 && outside == 0, "the Dalitz plot of D⁺ → K⁻π⁺π⁺ against three-body phase space",
                String.format(Locale.ROOT, "m²(K⁻π⁺) projection χ² %.1f for %d degrees of freedom (p = %.2f); %d of "
                + "%,d points outside the kinematic edge", chi2, bins - 1, prob, outside, a.length));
        } catch (IOException | RuntimeException e) {
            check(false, "the Dalitz plot", e.getMessage());
        }
    }

    /** The m13² range at an m12², MeV². */
    private static double[] edges(double s12, double big, double m1, double m2, double m3) {
        final double m12 = Math.sqrt(s12);
        final double e1 = (s12 - m2 * m2 + m1 * m1) / (2 * m12);
        final double e3 = (big * big - s12 - m3 * m3) / (2 * m12);
        final double p1 = Math.sqrt(Math.max(0, e1 * e1 - m1 * m1));
        final double p3 = Math.sqrt(Math.max(0, e3 * e3 - m3 * m3));
        return new double[] {(e1 + e3) * (e1 + e3) - (p1 + p3) * (p1 + p3), (e1 + e3) * (e1 + e3) - (p1 - p3) * (p1 - p3)};
    }

    /* ---- files ------------------------------------------------------------------------------------------------------ */

    private void files() {
        Path folder = null;
        try {
            folder = Files.createTempDirectory("sphere-chain-check");
            final Result r = make("B0 -> (J/psi -> mu+ mu-) (K_S0 -> pi+ pi-)", 300, 10_000, Double.NaN,
                ChainGenerator.STABLE_MM, 1, folder);
            final List<GenEvent> text = new ArrayList<>();
            final ReaderAscii ascii = new ReaderAscii(folder.resolve("events.hepmc3"));
            while (true) {
                final GenEvent e = new GenEvent();
                if (!ascii.readEvent(e) || ascii.failed()) {
                    break;
                }
                text.add(e);
            }
            ascii.close();
            final double dt = differ(r.events(), text);
            check(dt >= 0 && dt < 1e-6, "HepMC3 text read back", dt < 0 ? String.format(Locale.ROOT, "%d events read, "
                + "%d written, or a particle differs", text.size(), r.events().size()) : String.format(Locale.ROOT,
                "%,d events, every particle and vertex the same, momenta and positions to %.1e", text.size(), dt));
            final List<GenEvent> tree = new ArrayList<>();
            final ReaderRootTree root = new ReaderRootTree(folder.resolve("events.root").toString());
            while (true) {
                final GenEvent e = new GenEvent();
                if (!root.readEvent(e) || root.failed()) {
                    break;
                }
                tree.add(e);
            }
            root.close();
            final double dr = differ(r.events(), tree);
            check(dr >= 0 && dr < 1e-12, "HepMC3 ROOT tree read back", dr < 0 ? String.format(Locale.ROOT, "%d events "
                + "read, %d written, or a particle differs", tree.size(), r.events().size()) : String.format(Locale.ROOT,
                "%,d events, every particle and vertex the same, to %.1e", tree.size(), dr));
        } catch (IOException | RuntimeException e) {
            check(false, "HepMC3 files read back", e.getMessage());
        } finally {
            delete(folder);
        }

        // the same seed, the same events; another seed, others
        try {
            final Result a = make("D0", 50, 2000, Double.NaN, ChainGenerator.STABLE_MM, 7, null);
            final Result b = make("D0", 50, 2000, Double.NaN, ChainGenerator.STABLE_MM, 7, null);
            final Result c = make("D0", 50, 2000, Double.NaN, ChainGenerator.STABLE_MM, 8, null);
            final double same = differ(a.events(), b.events());
            final double other = differ(a.events(), c.events());
            check(same == 0 && other != 0, "determinism: a seed makes the same events, another seed others",
                same == 0 ? (other != 0 ? "50 events alike to the last bit; seed 8 differs" : "seed 8 made the same events")
                : "the same seed made other events");
        } catch (IOException | RuntimeException e) {
            check(false, "determinism", e.getMessage());
        }
    }

    /** The largest difference between two lists of events, relative to each four-vector; -1 when they differ in shape. */
    private static double differ(List<GenEvent> a, List<GenEvent> b) {
        if (a.size() != b.size()) {
            return -1;
        }
        double worst = 0;
        for (int i = 0; i < a.size(); i++) {
            final GenEvent x = a.get(i);
            final GenEvent y = b.get(i);
            if (x.particles().size() != y.particles().size() || x.vertices().size() != y.vertices().size()) {
                return -1;
            }
            for (int j = 0; j < x.particles().size(); j++) {
                final GenParticle p = x.particles().get(j);
                final GenParticle q = y.particles().get(j);
                if (p.pid() != q.pid() || p.status() != q.status()) {
                    return -1;
                }
                worst = Math.max(worst, relative(p.momentum(), q.momentum()));
            }
            for (int j = 0; j < x.vertices().size(); j++) {
                worst = Math.max(worst, relative(x.vertices().get(j).position(), y.vertices().get(j).position()));
            }
        }
        return worst;
    }

    private static double relative(FourVector u, FourVector v) {
        final double[] a = {u.x(), u.y(), u.z(), u.t()};
        final double[] b = {v.x(), v.y(), v.z(), v.t()};
        double scale = 0;
        double d = 0;
        for (int i = 0; i < 4; i++) {
            scale = Math.max(scale, Math.abs(a[i]));
            d = Math.max(d, Math.abs(a[i] - b[i]));
        }
        return d / Math.max(scale, 1e-12);
    }

    private static void delete(Path folder) {
        if (folder == null) {
            return;
        }
        try (Stream<Path> s = Files.walk(folder)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // a file left in the temporary folder
                }
            });
        } catch (IOException ignored) {
            // nothing to clean
        }
    }
}
