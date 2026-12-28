package com.sphere.core.particles;

import com.sphere.core.particles.DecayGenerator.Expander;
import com.sphere.core.particles.DecayGenerator.Node;
import com.sphere.core.particles.DecayGenerator.Track;
import com.sphere.core.particles.SpectrumAtlas.Component;
import com.sphere.core.particles.SpectrumAtlas.Family;
import com.sphere.core.particles.SpectrumAtlas.Kind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The atlas checked against what can be worked out by hand: kinematic edges, a reflection at rest, four-momentum
 * conservation, flight lengths, phase space, line shapes, the vertex rule, the selection rules' candidates, the RooFit
 * macro, and the fit's pulls on toys it did not make. Each check says what it expected, what it found, and passes or
 * fails.
 */
public final class SpectrumChecks {

    private final List<String> lines = new ArrayList<>();
    private int passed;
    private int failed;

    private SpectrumChecks() {
    }

    /** Every check, as lines for the console; the last says how many passed. */
    public static List<String> run() {
        final SpectrumChecks s = new SpectrumChecks();
        s.lines.add("Checks of the spectrum atlas, each against a value worked out apart from it:");
        s.lines.add("");
        s.generator();
        s.atlas();
        s.fit();
        s.lines.add("");
        s.lines.add(String.format(Locale.ROOT, "%d of %d checks passed%s", s.passed, s.passed + s.failed,
            s.failed == 0 ? "." : ": the failures above say what differed."));
        return s.lines;
    }

    private void check(boolean ok, String what, String detail) {
        lines.add((ok ? "  ✓ " : "  ✗ ") + what + ": " + detail);
        if (ok) {
            passed++;
        } else {
            failed++;
        }
    }

    /* ---- the generator ------------------------------------------------------------------------------------------- */

    private void generator() {
        final DecayGenerator g = new DecayGenerator(7);
        final Expander ex = new Expander(p -> p.stable() || DecayGenerator.lifetime(p) >= 1e-9
            || Math.abs(p.pdg) == 111);

        // Four-momentum: the ends of a decayed tree carry what its top particle had.
        double worst = 0;
        int trees = 0;
        for (String name : new String[]{"B+", "D*+", "Lambda_c+", "psi(2S)", "D_s+"}) {
            final Particle x = ParticleCatalog.find(name);
            if (x == null) {
                continue;
            }
            for (Node n : ex.decays(x)) {
                for (int i = 0; i < 40; i++) {
                    final Track t = g.decay(n, g.momentum(20000));
                    final double[] sum = new double[4];
                    for (Track l : t.leaves()) {
                        for (int k = 0; k < 4; k++) {
                            sum[k] += l.p[k];
                        }
                    }
                    for (int k = 0; k < 4; k++) {
                        worst = Math.max(worst, Math.abs(sum[k] - t.p[k]) / t.p[3]);
                    }
                }
                trees++;
            }
        }
        check(worst < 1e-9, "four-momentum conserved down every tree",
            String.format(Locale.ROOT, "%d trees of B⁺, D*⁺, Λc⁺, ψ(2S), Ds⁺, worst relative mismatch %.1e", trees,
                worst));

        // Flight: a K⁰S of 10 GeV/c flies βγcτ on average.
        final Particle ks = ParticleCatalog.find("K_S0");
        final Node ksTree = firstWith(ex.decays(ks), "pi+", "pi-");
        if (ksTree != null) {
            double sum = 0;
            final int n = 40000;
            for (int i = 0; i < n; i++) {
                final Track t = g.decay(ksTree, 10000);
                double d2 = 0;
                for (int k = 0; k < 3; k++) {
                    d2 += (t.end[k] - t.start[k]) * (t.end[k] - t.start[k]);
                }
                sum += Math.sqrt(d2);
            }
            final double expected = 10000 / ks.mass * DecayGenerator.lifetime(ks) * DecayGenerator.C_MM;
            final double found = sum / n;
            check(Math.abs(found / expected - 1) < 0.02, "K⁰S flight at 10 GeV/c",
                String.format(Locale.ROOT, "βγcτ = %.1f mm, mean of %,d decays %.1f mm", expected, n, found));
        }

        // Phase space: the mean of m²(K⁻π⁺) in D⁺ → K⁻π⁺π⁺ at rest, against the Dalitz plot integrated by hand.
        final Particle dp = ParticleCatalog.find("D+");
        final Node dTree = firstWith(ex.decays(dp), "K-", "pi+", "pi+");
        if (dTree != null) {
            final double big = dp.mass;
            final double m1 = ParticleCatalog.find("K-").mass;
            final double m2 = ParticleCatalog.find("pi+").mass;
            final double m3 = m2;
            final double expected = dalitzMean(big, m1, m2, m3);
            double sum = 0;
            final int n = 60000;
            for (int i = 0; i < n; i++) {
                final Track t = g.decay(dTree, 0);
                final List<Track> l = t.leaves();
                final double[] a = l.get(0).p;
                final double[] b = l.get(1).p;
                final double e = a[3] + b[3];
                final double px = a[0] + b[0];
                final double py = a[1] + b[1];
                final double pz = a[2] + b[2];
                sum += e * e - px * px - py * py - pz * pz;
            }
            final double found = sum / n;
            check(Math.abs(found / expected - 1) < 0.004, "phase space of D⁺ → K⁻π⁺π⁺",
                String.format(Locale.ROOT, "mean m²(K⁻π⁺) over the Dalitz plot %.4f GeV², of %,d decays %.4f GeV²",
                    expected / 1e6, n, found / 1e6));
        }

        // Line shape: K*⁰ masses drawn from the running-width Breit–Wigner, against that shape integrated apart by
        // Simpson's rule (Kolmogorov distance). Its median sits above the mass: the P wave's q³ and the threshold
        // push it there.
        final Particle kst = ParticleCatalog.find("K*0");
        final Node kTree = firstWith(ex.decays(kst), "K+", "pi-");
        if (kTree != null) {
            final int n = 40000;
            final double[] m = new double[n];
            for (int i = 0; i < n; i++) {
                m[i] = g.topMass(kTree);
            }
            Arrays.sort(m);
            final double lo = DecayGenerator.bottom(kTree);
            final double hi = DecayGenerator.top(kTree);
            final int steps = 20000;
            final double h = (hi - lo) / steps;
            final double[] cdf = new double[steps + 1];
            for (int i = 0; i < steps; i++) {
                final double x = lo + i * h;
                cdf[i + 1] = cdf[i] + h / 6 * (g.lineShape(kTree, x) + 4 * g.lineShape(kTree, x + h / 2)
                    + g.lineShape(kTree, x + h));
            }
            double distance = 0;
            for (int i = 0; i < n; i++) {
                final double u = (m[i] - lo) / h;
                final int k = Math.max(0, Math.min(steps - 1, (int) u));
                final double f = (cdf[k] + (u - k) * (cdf[k + 1] - cdf[k])) / cdf[steps];
                distance = Math.max(distance, Math.max(Math.abs(f - (double) i / n), Math.abs(f - (i + 1.0) / n)));
            }
            final double limit = 1.63 / Math.sqrt(n);
            check(distance < limit, "K*⁰ line shape",
                String.format(Locale.ROOT, "Kolmogorov distance of %,d drawn masses from the shape integrated "
                    + "apart %.4f (1 %% level %.4f); median %.1f MeV for a mass of %.1f MeV", n, distance, limit,
                    m[n / 2], kst.mass));
        }
    }

    /** A tree of a particle's whose top decay makes exactly these products, in any order. */
    private static Node firstWith(List<Node> trees, String... names) {
        final String[] want = names.clone();
        Arrays.sort(want);
        for (Node n : trees) {
            if (n.kids.length != want.length) {
                continue;
            }
            final String[] have = new String[n.kids.length];
            boolean terminal = true;
            for (int i = 0; i < have.length; i++) {
                have[i] = n.kids[i].particle.name;
                terminal &= n.kids[i].terminal();
            }
            Arrays.sort(have);
            if (terminal && Arrays.equals(have, want)) {
                return n;
            }
        }
        return null;
    }

    /** The mean of m₁₂² over the Dalitz plot of M → 1 2 3, uniform in (m₁₂², m₂₃²), by quadrature. */
    static double dalitzMean(double big, double m1, double m2, double m3) {
        final double lo = (m1 + m2) * (m1 + m2);
        final double hi = (big - m3) * (big - m3);
        final int n = 20000;
        double num = 0;
        double den = 0;
        for (int i = 0; i < n; i++) {
            final double s12 = lo + (hi - lo) * (i + 0.5) / n;
            final double m12 = Math.sqrt(s12);
            final double e2 = (s12 - m1 * m1 + m2 * m2) / (2 * m12);
            final double e3 = (big * big - s12 - m3 * m3) / (2 * m12);
            final double p2 = Math.sqrt(Math.max(0, e2 * e2 - m2 * m2));
            final double p3 = Math.sqrt(Math.max(0, e3 * e3 - m3 * m3));
            final double span = 4 * p2 * p3;
            num += s12 * span;
            den += span;
        }
        return num / den;
    }

    /* ---- the atlas ----------------------------------------------------------------------------------------------- */

    private void atlas() {
        final SpectrumAtlas a = SpectrumAtlas.predict("K- pi+", new SpectrumAtlas.Options());
        final double mD0 = ParticleCatalog.find("D0").mass;
        final double mPi0 = ParticleCatalog.find("pi0").mass;
        final double mK = ParticleCatalog.find("K+").mass;
        final double mPi = ParticleCatalog.find("pi+").mass;

        // The D⁰ → K⁻π⁺π⁰ satellite ends at m(D⁰) − m(π⁰).
        final Component sat = find(a, "D0", Kind.PARTIAL, "π⁰ missed");
        final double edge = mD0 - mPi0;
        check(sat != null && sat.edge <= edge + 0.01 && sat.edge > edge - 3, "edge of D⁰ → K⁻π⁺π⁰ with π⁰ missed",
            String.format(Locale.ROOT, "m(D⁰) − m(π⁰) = %.2f MeV, highest generated %s", edge,
                sat == null ? "(component not found)" : String.format(Locale.ROOT, "%.2f MeV", sat.edge)));

        // A D⁰ at rest whose K⁺ is taken for a π⁺: back to back, so the mass is the two energies' sum.
        final SpectrumAtlas.Options rest = new SpectrumAtlas.Options();
        rest.momentum = 0;
        rest.lo = 1650;
        rest.hi = 1850;
        final SpectrumAtlas r = SpectrumAtlas.predict("K- pi+", rest);
        final Component kk = find(r, "D0", Kind.REFLECTION, "K⁺ taken for π⁺");
        final double p = DecayGenerator.pdk(mD0, mK, mK);
        final double reflected = Math.sqrt(p * p + mK * mK) + Math.sqrt(p * p + mPi * mPi);
        check(kk != null && Math.abs(kk.low - reflected) < 0.05 && Math.abs(kk.high - reflected) < 0.05,
            "D⁰ → K⁺K⁻ at rest, K⁺ taken for π⁺",
            String.format(Locale.ROOT, "E(K) + E(π) at p* = %.1f MeV/c: %.2f MeV; atlas %s", p, reflected,
                kk == null ? "(component not found)"
                    : String.format(Locale.ROOT, "%.2f to %.2f MeV", kk.low, kk.high)));

        // The vertex rule: a π⁻ from a K⁰S that flew is not paired with the K⁺ of the Ds⁺ vertex; the soft π⁺ of a
        // D*⁺ and the K⁻ of its D⁰, a millimeter apart but on lines that nearly cross, are.
        final Component far = find(a, "D_s+", Kind.PARTIAL, "K⁰S");
        final Component near = find(a, "D*+", Kind.PARTIAL, "D⁰(K⁻ π⁺) π⁺");
        final double effFar = far == null ? Double.NaN : efficiency(a, far);
        final double effNear = near == null ? Double.NaN : efficiency(a, near);
        check(effFar < 0.25 && effNear > 0.6, "tracks of a candidate within 0.5 mm of one another",
            String.format(Locale.ROOT, "Ds⁺ → K⁺K⁰S(π⁺π⁻) with π⁺ missed kept %s; D*⁺ → D⁰(K⁻π⁺)π⁺ with π⁺ "
                + "missed kept %s", percent(effFar), percent(effNear)));

        // The selection rules' other candidates: a weak decay of the Bs⁰ could show; a strong or electromagnetic
        // decay changing strangeness could not.
        boolean bs = false;
        boolean wrong = false;
        final List<String> named = new ArrayList<>();
        for (SpectrumAtlas.Possible x : a.possibleOthers()) {
            named.add(x.particle().display);
            bs |= x.particle().name.equals("B_s0");
            wrong |= DecayGenerator.lifetime(x.particle()) > 0 && DecayGenerator.lifetime(x.particle()) < 1e-15
                && x.strength().startsWith("weak");
        }
        check(bs && !wrong, "peaks the catalog lacks but the rules allow",
            "found " + (named.isEmpty() ? "none" : String.join(", ", named))
                + "; expected Bs⁰, and no weak decay of a strongly or electromagnetically decaying state");

        // The macro: one yield per family, balanced braces.
        final String macro = RooFitWriter.macro(a, null);
        int depth = 0;
        int lowest = 0;
        for (int i = 0; i < macro.length(); i++) {
            final char c = macro.charAt(i);
            depth += c == '{' ? 1 : c == '}' ? -1 : 0;
            lowest = Math.min(lowest, depth);
        }
        int yields = 0;
        for (Family f : a.families()) {
            yields += macro.contains("RooRealVar N_" + f.identifier() + "(") ? 1 : 0;
        }
        check(depth == 0 && lowest == 0 && macro.contains("RooAddPdf model(") && yields == a.families().size(),
            "RooFit macro", String.format(Locale.ROOT, "%,d characters, %d of %d family yields, braces %s",
                macro.length(), yields, a.families().size(), depth == 0 && lowest == 0 ? "balanced" : "unbalanced"));
    }

    private static Component find(SpectrumAtlas a, String family, Kind kind, String text) {
        for (Component c : a.components()) {
            if (c.family.particle.name.equals(family) && c.kind == kind && c.label.contains(text)) {
                return c;
            }
        }
        return null;
    }

    /** The share of a component's decays that make a candidate at all. */
    private static double efficiency(SpectrumAtlas a, Component c) {
        final DecayGenerator g = new DecayGenerator(11);
        int ok = 0;
        final int n = 4000;
        for (int i = 0; i < n; i++) {
            final double m = a.measure(c, g.decay(c.tree, g.momentum(a.options().momentum)))[0];
            ok += m == m ? 1 : 0;
        }
        return (double) ok / n;
    }

    private static String percent(double v) {
        return Double.isNaN(v) ? "(component not found)" : String.format(Locale.ROOT, "%.0f %%", 100 * v);
    }

    /* ---- the fit ------------------------------------------------------------------------------------------------- */

    /** Toys from one atlas fitted with another, its own seed and statistics: the pulls should be standard normal. */
    private void fit() {
        final SpectrumAtlas.Options o = new SpectrumAtlas.Options();
        o.lo = 1700;
        o.hi = 2050;
        final SpectrumAtlas.Options m = o.copy();
        m.seed = 4242;
        m.statistics = 2;
        final SpectrumAtlas fitter = SpectrumAtlas.predict("K- pi+", o);
        final SpectrumAtlas maker = SpectrumAtlas.predict("K- pi+", m);
        final double[] e = fitter.edges();
        final SpectrumFit.Truth t = SpectrumFit.truth(maker, e, 20000, 50000);
        // The ρ⁰ reflection is the background's shape here: the fit counts it in the background, so it stays out.
        t.yields.keySet().removeIf(k -> !k.equals("D0") && !k.equals("D+"));
        final int toys = 12;
        final double[] yieldPull = new double[toys];
        final double[] epsPull = new double[toys];
        int valid = 0;
        for (int k = 0; k < toys; k++) {
            final SpectrumFit.Result r = SpectrumFit.fit(fitter, SpectrumFit.toy(maker, e, t, 900 + k), false);
            valid += r.valid ? 1 : 0;
            double y = Double.NaN;
            double s = Double.NaN;
            for (int g = 0; g < r.groups.size(); g++) {
                if (!r.groups.get(g).isEmpty() && r.groups.get(g).get(0).family.particle.name.equals("D0")) {
                    y = r.yield[g];
                    s = r.yieldError[g];
                }
            }
            yieldPull[k] = (y - t.yields.get("D0")) / s;
            epsPull[k] = (r.eps - t.eps) / r.epsError;
        }
        final double[] py = meanWidth(yieldPull);
        final double[] pe = meanWidth(epsPull);
        check(valid == toys, "fits converge", String.format(Locale.ROOT, "%d of %d toys", valid, toys));
        check(Math.abs(py[0]) < 0.75 && py[1] > 0.55 && py[1] < 1.6, "pull of the D⁰ yield",
            String.format(Locale.ROOT, "mean %+.2f, width %.2f over %d toys (0 and 1 expected)", py[0], py[1], toys));
        check(Math.abs(pe[0]) < 0.75 && pe[1] > 0.55 && pe[1] < 1.6, "pull of the momentum resolution",
            String.format(Locale.ROOT, "mean %+.2f, width %.2f over %d toys", pe[0], pe[1], toys));
    }

    private static double[] meanWidth(double[] v) {
        double m = 0;
        int n = 0;
        for (double x : v) {
            if (Double.isFinite(x)) {
                m += x;
                n++;
            }
        }
        m /= Math.max(1, n);
        double s = 0;
        for (double x : v) {
            if (Double.isFinite(x)) {
                s += (x - m) * (x - m);
            }
        }
        return new double[]{m, Math.sqrt(s / Math.max(1, n - 1))};
    }
}
