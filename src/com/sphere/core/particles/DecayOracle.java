package com.sphere.core.particles;

import com.sphere.core.particles.Particle.Mode;
import com.sphere.core.particles.SelectionRules.Interaction;
import com.sphere.core.particles.SelectionRules.Strength;
import com.sphere.core.particles.SelectionRules.Verdict;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Why a particle lives as long as it does. Each interaction is asked in turn, fastest first, for the lightest
 * channel it could take: the strong interaction (with the hadrons that keep every flavor), the electromagnetic one
 * (the same, with a photon), the weak one (anything that keeps charge, baryon and lepton numbers). A channel can
 * be closed (the products weigh more than the particle) or forbidden (it breaks a rule of that interaction); the
 * first interaction that has an open channel sets the lifetime, and the rules that closed the faster ones are the
 * reason it is that long.
 */
public final class DecayOracle {

    private DecayOracle() {
    }

    /** What one interaction offers: its lightest channel, the cheaper ones it may not take, the open ones. */
    public record Step(Interaction interaction, Verdict channel, List<Verdict> cheaper, List<Verdict> open,
                       boolean searched) {
        /** Whether this interaction has an open channel it may take (perhaps suppressed). */
        public boolean takes() {
            return !open.isEmpty();
        }
    }

    /** Everything the oracle concluded. */
    public record Reading(Particle particle, List<Step> steps, Interaction decaysBy, List<Verdict> measured,
                          List<String> conclusion, List<String> firstPrinciples) {
    }

    /* ------------------------------------------------------------------ */
    /* The reading                                                         */
    /* ------------------------------------------------------------------ */

    public static Reading why(Particle x) {
        final List<Verdict> measured = new ArrayList<>();
        for (Mode m : x.modes) {
            if (!m.isInclusive()) {
                measured.add(SelectionRules.judge(List.of(x), ParticleCatalog.products(m)));
            }
        }
        final List<Step> steps = new ArrayList<>();
        if (x.kind.hadronic() && x.kind != Particle.Kind.QUARK) {
            steps.add(withMeasured(strong(x), measured));
        }
        if (x.kind != Particle.Kind.QUARK && !x.isNeutrino() && !x.isWeakBoson() && x.kind != Particle.Kind.HIGGS) {
            steps.add(withMeasured(electromagnetic(x), measured));
        }
        if (x.kind != Particle.Kind.QUARK) {
            steps.add(withMeasured(weak(x), measured));
        }
        Interaction by = null;
        for (Step s : steps) {
            if (s.takes()) {
                by = s.interaction();
                break;
            }
        }
        final Step strong = find(steps, Interaction.STRONG);
        final Step em = find(steps, Interaction.ELECTROMAGNETIC);
        if (by == Interaction.STRONG && em != null && em.takes() && !pure(strong)) {
            // Strong decays that are only suppressed ones (OZI, isospin) against electromagnetic ones: the rules do
            // not say which is faster. The measured decays do; without them, the estimates of the fastest channels.
            final Interaction measuredBy = measuredBy(x);
            if (measuredBy == Interaction.ELECTROMAGNETIC) {
                by = Interaction.ELECTROMAGNETIC;
            } else if (measuredBy == null) {
                final Verdict s = fastest(strong.open());
                final Verdict e = fastest(em.open());
                if (s != null && e != null && !Double.isNaN(s.log10Width()) && !Double.isNaN(e.log10Width())
                    && e.log10Width() > s.log10Width()) {
                    by = Interaction.ELECTROMAGNETIC;
                }
            }
        }
        final List<String> conclusion = conclusion(x, steps, by);
        return new Reading(x, steps, by, measured, conclusion, firstPrinciples(x));
    }

    /** Whether some open strong channel is OZI-suppressed. */
    private static boolean anyOzi(Step strong) {
        for (Verdict v : strong.open()) {
            if (v.strength() == Strength.STRONG_OZI) {
                return true;
            }
        }
        return false;
    }

    /** Whether the strong interaction has an open channel that no rule suppresses. */
    private static boolean pure(Step strong) {
        for (Verdict v : strong.open()) {
            if (v.strength() == Strength.STRONG) {
                return true;
            }
        }
        return false;
    }

    /**
     * The measured decays of x summed by class. An inclusive decay counts as what it stands for: the hadrons of a
     * quarkonium are OZI-suppressed strong decays, the decays of the W, Z, Higgs and top quark weak ones.
     */
    public static java.util.EnumMap<Strength, Double> measuredClasses(Particle x) {
        final java.util.EnumMap<Strength, Double> out = new java.util.EnumMap<>(Strength.class);
        for (Mode m : x.modes) {
            final Strength s;
            if (m.isInclusive()) {
                if (x.isWeakBoson() || x.kind == Particle.Kind.HIGGS || x.kind == Particle.Kind.QUARK) {
                    s = Strength.WEAK;
                } else if (x.hidden != 0) {
                    s = Strength.STRONG_OZI;
                } else {
                    continue;
                }
            } else {
                s = SelectionRules.judge(List.of(x), ParticleCatalog.products(m)).strength();
                if (s == Strength.FORBIDDEN) {
                    continue;
                }
            }
            out.merge(s, m.fraction(), Double::sum);
        }
        return out;
    }

    /** The interaction a class of process belongs to. */
    public static Interaction family(Strength s) {
        if (s.strongFamily()) {
            return Interaction.STRONG;
        }
        if (s.emFamily()) {
            return Interaction.ELECTROMAGNETIC;
        }
        return Interaction.WEAK;
    }

    /** The share of the measured decays of x that goes by interaction i. */
    public static double measuredShare(Particle x, Interaction i) {
        double sum = 0;
        for (java.util.Map.Entry<Strength, Double> e : measuredClasses(x).entrySet()) {
            if (family(e.getKey()) == i) {
                sum += e.getValue();
            }
        }
        return sum;
    }

    /** The interaction that carries the largest share of the measured decays of x; null without measured decays. */
    public static Interaction measuredBy(Particle x) {
        Interaction best = null;
        double most = 0;
        for (Interaction i : Interaction.values()) {
            final double s = measuredShare(x, i);
            if (s > most) {
                most = s;
                best = i;
            }
        }
        return best;
    }

    /** ": 60 % of its measured decays", or nothing when none is measured. */
    private static String share(Particle x, Interaction i) {
        final double s = measuredShare(x, i);
        return s > 0 ? ": " + Retrosynthesis.percent(Math.min(s, 1)) + " of its measured decays" : "";
    }

    /** The step with the measured modes of its interaction added to its open channels, fastest first. */
    private static Step withMeasured(Step s, List<Verdict> measured) {
        final List<Verdict> open = new ArrayList<>(s.open());
        for (Verdict m : measured) {
            if (!belongs(m.strength(), s.interaction())) {
                continue;
            }
            boolean seen = false;
            for (Verdict o : open) {
                seen |= sameProducts(o.products, m.products);
            }
            if (!seen) {
                open.add(m);
            }
        }
        open.sort(java.util.Comparator.comparingInt((Verdict v) -> v.strength().ordinal())
            .thenComparing(java.util.Comparator.comparingDouble((Verdict v) ->
                Double.isNaN(v.log10Width()) ? -999 : v.log10Width()).reversed()));
        return new Step(s.interaction(), s.channel(), s.cheaper(), open, s.searched());
    }

    static boolean sameProducts(List<Particle> a, List<Particle> b) {
        if (a.size() != b.size()) {
            return false;
        }
        final List<Particle> rest = new ArrayList<>(b);
        for (Particle p : a) {
            if (!rest.remove(p)) {
                return false;
            }
        }
        return true;
    }

    private static Step strong(Particle x) {
        final List<Particle> pool = Retrosynthesis.hadrons(false, x);
        // Four bodies: the η would decay strongly into four pions, were they not 1.2 MeV too heavy.
        final Retrosynthesis.Search s = new Retrosynthesis.Search(x.ledger, Retrosynthesis.ALL, pool)
            .particles(2, 4).maxMass(x.mass + Math.max(1500, x.mass)).nodes(120_000);
        final List<Verdict> found = new ArrayList<>();
        Retrosynthesis.search(s, 30, f -> {
            final Verdict v = SelectionRules.judge(List.of(x), SelectionRules.conventional(f.particles()), true);
            found.add(v);
            return v.strength() == Strength.STRONG;
        });
        if (x.hidden != 0 && (found.isEmpty() || found.get(found.size() - 1).strength() != Strength.STRONG)) {
            // The channel that carries the hidden quarks on, which the OZI rule does not suppress.
            final Retrosynthesis.Search t = new Retrosynthesis.Search(x.ledger, Retrosynthesis.ALL, pool)
                .particles(2, 3).content(x.hidden, 2).maxMass(x.mass + 4000).nodes(120_000);
            Retrosynthesis.search(t, 20, f -> {
                final Verdict v = SelectionRules.judge(List.of(x), SelectionRules.conventional(f.particles()), true);
                if (v.strength() == Strength.STRONG) {
                    found.add(v);
                    return true;
                }
                // Open but suppressed (a heavy-quark spin flip, isospin): it competes, so it is kept.
                boolean seen = false;
                for (Verdict o : found) {
                    seen |= sameProducts(o.products, v.products);
                }
                if (v.possible() && v.open() && !seen) {
                    found.add(v);
                }
                return false;
            });
        }
        return step(Interaction.STRONG, found, Strength.STRONG);
    }

    private static Step electromagnetic(Particle x) {
        final List<Particle> pool = Retrosynthesis.hadrons(false, x);
        pool.add(ParticleCatalog.find("gamma"));
        for (Particle l : Retrosynthesis.leptons()) {
            if (l != x) {
                pool.add(l);
            }
        }
        final Retrosynthesis.Search s = new Retrosynthesis.Search(x.ledger, Retrosynthesis.ALL, pool)
            .particles(2, 3).maxMass(x.mass + Math.max(1500, x.mass)).nodes(120_000);
        final List<Verdict> found = new ArrayList<>();
        Retrosynthesis.search(s, 30, f -> {
            final List<Particle> ps = SelectionRules.conventional(f.particles());
            if (SelectionRules.count(ps, Particle::isPhoton) == 0 && SelectionRules.chargedLeptonPairs(ps) == 0) {
                return false;
            }
            final Verdict v = SelectionRules.judge(List.of(x), ps, true);
            found.add(v);
            return v.strength() == Strength.ELECTROMAGNETIC;
        });
        return step(Interaction.ELECTROMAGNETIC, found, Strength.ELECTROMAGNETIC);
    }

    private static Step weak(Particle x) {
        final List<Particle> pool = Retrosynthesis.everything(x);
        final int[] absolute = Particle.ABSOLUTE;
        final Retrosynthesis.Search s = new Retrosynthesis.Search(x.ledger, absolute, pool)
            .particles(2, 3).maxMass(x.mass + Math.max(1500, x.mass)).nodes(150_000);
        final List<Verdict> found = new ArrayList<>();
        Retrosynthesis.search(s, 40, f -> {
            final Verdict v = SelectionRules.judge(List.of(x), SelectionRules.conventional(f.particles()), true);
            found.add(v);
            return v.strength() == Strength.WEAK && v.open();
        });
        return step(Interaction.WEAK, found, Strength.WEAK);
    }

    /** Sorts what a search found into the lightest channel of the interaction, the cheaper ones, the open ones. */
    private static Step step(Interaction i, List<Verdict> found, Strength pure) {
        Verdict channel = null;
        final List<Verdict> cheaper = new ArrayList<>();
        final List<Verdict> open = new ArrayList<>();
        for (Verdict v : found) {
            if (channel == null && v.strength() == pure) {
                channel = v;
            } else if (channel == null) {
                cheaper.add(v);
            }
            if (v.open() && belongs(v.strength(), i)) {
                open.add(v);
            }
        }
        return new Step(i, channel, cheaper, open, true);
    }

    static boolean belongs(Strength s, Interaction i) {
        return switch (i) {
            case STRONG -> s.strongFamily();
            case ELECTROMAGNETIC -> s.emFamily();
            case WEAK -> s == Strength.WEAK || s == Strength.WEAK_FCNC || s == Strength.WEAK_SECOND
                || s == Strength.CP_VIOLATING;
        };
    }

    /* ------------------------------------------------------------------ */
    /* The conclusion                                                      */
    /* ------------------------------------------------------------------ */

    private static List<String> conclusion(Particle x, List<Step> steps, Interaction by) {
        final List<String> out = new ArrayList<>();
        if (x.kind == Particle.Kind.QUARK) {
            out.add("The top quark decays (t → W⁺ b, |V_tb| ≈ 1) in about 5×10⁻²⁵ s, before the strong interaction can "
                + "bind it into a hadron (about 3×10⁻²⁴ s): the only quark seen bare.");
            return out;
        }
        if (by == null) {
            if (x.mass == 0) {
                out.add("Massless: it has no rest frame in which to decay. It is stable.");
            } else {
                out.add("No interaction has an open channel: nothing lighter carries " + carried(x, true)
                    + ". It is stable" + (x.isHadron() && x.ledger[Particle.B3] != 0
                    ? ", as long as baryon number holds (τ_p > 10³⁴ years)." : "."));
            }
            return out;
        }
        final Step strong = find(steps, Interaction.STRONG);
        final Step em = find(steps, Interaction.ELECTROMAGNETIC);
        switch (by) {
            case STRONG -> {
                final Verdict best = fastest(strong.open());
                if (best.strength() == Strength.STRONG) {
                    out.add("It decays strongly (" + best.text() + ", " + best.mechanism() + "): a strong decay takes about "
                        + "10⁻²³ s, a width of tens to hundreds of MeV.");
                    if (best.products.size() == 2 && best.pStar() < 120) {
                        out.add(String.format(Locale.ROOT, "Its phase space is small (p* = %s MeV), which narrows it.",
                            SelectionRules.mev(best.pStar())));
                    }
                } else if (best.strength() == Strength.STRONG_SPIN) {
                    out.add("Its open strong channels are suppressed: those that keep the " + x.hidden + x.hidden
                        + "\u0304 pair must flip its spin (" + best.text() + "), by (Λ_QCD/m_" + x.hidden + ")² in heavy-quark "
                        + "spin symmetry" + (anyOzi(strong) ? ", and the others are OZI-suppressed, the pair annihilating "
                        + "into gluons." : "."));
                } else if (best.strength() == Strength.STRONG_OZI) {
                    out.add("Its open strong channels are OZI-suppressed: the " + x.hidden + x.hidden + "\u0304 pair must "
                        + "annihilate into gluons, because the lightest channel that carries the " + x.hidden
                        + " quarks on" + closedText(strong.channel(), x) + ".");
                    out.add("So it lives some 10⁻²⁰ s instead of 10⁻²³ s.");
                } else {
                    out.add("Its open strong channels break isospin (or G-parity): they go only through the small "
                        + "difference of the u and d quark masses, or a virtual photon. So it lives far longer than "
                        + "an ordinary strong resonance.");
                }
                if (em != null && em.takes() && best.strength() != Strength.STRONG) {
                    out.add("Electromagnetic decays (" + fastest(em.open()).text() + ") compete with them"
                        + share(x, Interaction.ELECTROMAGNETIC) + ".");
                }
            }
            case ELECTROMAGNETIC -> {
                final Verdict e = fastest(em.open());
                if (strong != null && strong.takes()) {
                    final Verdict s = fastest(strong.open());
                    out.add("Its strong decays are suppressed: " + switch (s.strength()) {
                        case STRONG_OZI -> "the open ones are OZI-suppressed, the " + x.hidden + x.hidden + "\u0304 pair "
                            + "annihilating into gluons";
                        case STRONG_SPIN -> "those that keep the " + x.hidden + x.hidden + "\u0304 pair must flip its spin ("
                            + s.text() + "), which heavy-quark spin symmetry suppresses"
                            + (anyOzi(strong) ? ", and the others are OZI-suppressed" : "");
                        default -> "the open ones break isospin (" + s.text() + ")";
                    } + ".");
                    out.add("So electromagnetic transitions (" + e.text() + ", " + e.mechanism() + ") compete with "
                        + "them, and win" + share(x, Interaction.ELECTROMAGNETIC) + ".");
                } else {
                    out.add("The strong interaction cannot take it: " + reason(strong, x) + ".");
                    out.add("So it decays electromagnetically, in 10⁻²⁰ to 10⁻¹⁶ s (" + e.text() + ", " + e.mechanism()
                        + ").");
                }
            }
            case WEAK -> {
                if (x.isWeakBoson() || x.kind == Particle.Kind.HIGGS) {
                    out.add(x.kind == Particle.Kind.HIGGS
                        ? "It decays through its couplings to mass: the heaviest pairs it can reach win (b b̄, then W W*), "
                        + "and photons and gluons come through loops of W bosons and top quarks."
                        : "It decays through its own couplings to every lighter fermion pair: weak couplings, but its large "
                        + "mass makes the width large (Γ grows as G_F M³), so it lives only 10⁻²⁵ s.");
                } else {
                    if (strong != null) {
                        out.add("The strong interaction cannot take it: " + reason(strong, x) + ".");
                    }
                    if (em != null) {
                        out.add((strong != null ? "Nor can the electromagnetic one: " : "The electromagnetic interaction "
                            + "cannot take it: ") + reason(em, x) + ".");
                    }
                    out.add("So it waits for the weak interaction, which changes flavor and lepton number one step at a "
                        + "time: 10⁻¹³ s to minutes, longer the less energy is released (Sargent's rule: Γ grows as Q⁵).");
                }
            }
            default -> {
            }
        }
        final Step decaying = find(steps, by);
        final Verdict fast = fastest(decaying.open());
        if (fast != null && !Double.isNaN(fast.log10Width())) {
            final double g = Math.pow(10, fast.log10Width());
            out.add("Rough estimate from its fastest open channel: Γ ~ " + sci(g) + " MeV, τ ~ "
                + sci(Particle.HBAR / g) + " s" + measuredText(x) + ".");
        } else if (!Double.isNaN(x.lifetime)) {
            out.add("Measured: " + lifetimeText(x) + ".");
        }
        return out;
    }

    private static String measuredText(Particle x) {
        if (Double.isNaN(x.lifetime) || x.stable()) {
            return "";
        }
        return x.lifetime < 1e-20 ? "; measured Γ = " + width(x.width) : "; measured τ = " + sci(x.lifetime) + " s";
    }

    /** Why a step has no open channel: its lightest channel is closed, or the open ones break its rules. */
    static String reason(Step s, Particle x) {
        if (s == null) {
            return "it does not act here";
        }
        if (s.channel() != null && !s.channel().open()) {
            final List<Verdict> forbiddenOpen = new ArrayList<>();
            for (Verdict v : s.cheaper()) {
                if (v.open()) {
                    forbiddenOpen.add(v);
                }
            }
            String r = "its lightest channel, " + SelectionRules.text(s.channel().products) + String.format(Locale.ROOT,
                " (%s MeV), needs %s MeV more", SelectionRules.mev(s.channel().sumMasses()),
                SelectionRules.mev(s.channel().sumMasses() - x.mass));
            if (!forbiddenOpen.isEmpty()) {
                final Verdict f = forbiddenOpen.get(0);
                r += "; " + SelectionRules.text(f.products) + " is open but " + firstWhy(f, s.interaction());
            }
            return r;
        }
        if (s.channel() == null && s.cheaper().isEmpty()) {
            return "nothing lighter carries " + carried(x, s.interaction() != Interaction.WEAK);
        }
        final List<Verdict> open = new ArrayList<>();
        for (Verdict v : s.cheaper()) {
            if (v.open()) {
                open.add(v);
            }
        }
        if (!open.isEmpty()) {
            final Verdict f = open.get(0);
            return SelectionRules.text(f.products) + " is open but " + firstWhy(f, s.interaction());
        }
        return "nothing lighter carries " + carried(x, s.interaction() != Interaction.WEAK);
    }

    /** The first rule an interaction finds broken, in words. */
    static String firstWhy(Verdict v, Interaction i) {
        if (!v.absolute().isEmpty()) {
            return "forbidden (" + v.absolute().get(0) + ")";
        }
        final SelectionRules.Judgement j = v.judgement(i);
        if (j != null && !j.why().isEmpty()) {
            String pick = j.why().get(0);
            for (String w : j.why()) {
                if (!w.startsWith("isospin") && !w.startsWith("G-parity")) {
                    pick = w;
                    break;
                }
            }
            return "forbidden (" + pick + ")";
        }
        if (j != null && !j.notes().isEmpty()) {
            return v.strength().word() + " (" + j.notes().get(0) + ")";
        }
        return v.strength().word();
    }

    private static String closedText(Verdict channel, Particle x) {
        if (channel == null) {
            return " is out of reach";
        }
        if (channel.open()) {
            return ", " + SelectionRules.text(channel.products) + ", is open";
        }
        return String.format(Locale.ROOT, ", %s, needs %s MeV more", SelectionRules.text(channel.products),
            SelectionRules.mev(channel.sumMasses() - x.mass));
    }

    /** The quantum numbers a particle carries, in words: "B = 1, S = −3, Q = −1". */
    static String carried(Particle x, boolean flavor) {
        final List<String> out = new ArrayList<>();
        final int[] ks = flavor ? new int[]{Particle.B3, Particle.S, Particle.C, Particle.BOT, Particle.TOP, Particle.Q3,
            Particle.LE, Particle.LMU, Particle.LTAU}
            : new int[]{Particle.B3, Particle.Q3, Particle.LE, Particle.LMU, Particle.LTAU};
        for (int k : ks) {
            if (x.ledger[k] != 0) {
                out.add(SelectionRules.ledgerSymbol(k) + " = " + SelectionRules.ledgerValue(k, x.ledger[k]));
            }
        }
        return out.isEmpty() ? "its quantum numbers" : String.join(", ", out);
    }

    static Step find(List<Step> steps, Interaction i) {
        for (Step s : steps) {
            if (s.interaction() == i) {
                return s;
            }
        }
        return null;
    }

    static Verdict fastest(List<Verdict> vs) {
        Verdict best = null;
        for (Verdict v : vs) {
            if (best == null || v.strength().ordinal() < best.strength().ordinal()
                || (v.strength() == best.strength() && v.log10Width() > best.log10Width())) {
                best = v;
            }
        }
        return best;
    }

    /* ------------------------------------------------------------------ */
    /* From first principles                                               */
    /* ------------------------------------------------------------------ */

    static final double GF = 1.1663788e-11;
    static final double ALPHA = 1 / 137.035999;
    static final double ME = 0.51099895;
    static final double MMU = 105.6583755;
    static final double TAU_MU = 2.1969811e-6;

    // The lifetimes and widths the Standard Model gives from a few constants, set against the measured ones.

    /** One calculation from first principles: what it says, its number, the measured one, the agreement expected. */
    public record Principle(String text, double computed, double measured, double tolerance) {
        /** Whether the two agree within the tolerance: a fraction (0.03), or a factor less one (4 for a factor 5). */
        public boolean agrees() {
            final double r = computed / measured;
            return r > 0 && Math.max(r, 1 / r) - 1 <= tolerance;
        }
    }

    static List<String> firstPrinciples(Particle x) {
        final List<String> out = new ArrayList<>();
        for (Principle p : principles(x)) {
            out.add(p.text());
        }
        return out;
    }

    /** What the oracle computes for x from first principles, with the measured values beside. */
    public static List<Principle> principles(Particle x) {
        final List<Principle> out = new ArrayList<>();
        final double h = Particle.HBAR;
        switch (Math.abs(x.pdg)) {
            case 13 -> {
                final double m = x.mass;
                final double xe = ME * ME / (m * m);
                final double f = 1 - 8 * xe + 8 * xe * xe * xe - xe * xe * xe * xe - 12 * xe * xe * Math.log(xe);
                final double rad = 1 + ALPHA / (2 * Math.PI) * (25.0 / 4 - Math.PI * Math.PI);
                final double g = GF * GF * Math.pow(m, 5) / (192 * Math.pow(Math.PI, 3)) * f * rad;
                out.add(new Principle("τ_μ = 192π³ ħ / (G_F² m_μ⁵) × phase space × (1 + α/2π (25/4 − π²)) = " + sci(h / g)
                    + " s; measured " + sci(x.lifetime) + " s (G_F itself is taken from it)", h / g, x.lifetime, 0.01));
            }
            case 15 -> {
                final double t = TAU_MU * Math.pow(MMU / x.mass, 5) * 0.1782;
                out.add(new Principle("τ_τ = τ_μ (m_μ/m_τ)⁵ B(τ → e ν ν̄) = " + sci(t) + " s; measured "
                    + sci(x.lifetime) + " s (lepton universality)", t, x.lifetime, 0.03));
            }
            case 211 -> {
                final double vud = QuarkFlow.V[0][0];
                final double f = 130.2;
                final double r = MMU * MMU / (x.mass * x.mass);
                final double g = GF * GF * vud * vud * f * f * x.mass * MMU * MMU * (1 - r) * (1 - r) / (8 * Math.PI);
                out.add(new Principle("Γ(π → μν) = G_F² |V_ud|² f_π² m_π m_μ² (1 − m_μ²/m_π²)² / 8π, f_π = 130.2 "
                    + "MeV: τ = " + sci(h / g) + " s; measured " + sci(x.lifetime) + " s", h / g, x.lifetime, 0.03));
                final double re = ME * ME / (x.mass * x.mass);
                final double ratio = (re * (1 - re) * (1 - re)) / (r * (1 - r) * (1 - r));
                final double corrected = ratio * (1 - 0.03929);
                out.add(new Principle("Γ(eν)/Γ(μν) = (m_e/m_μ)² ((m_π² − m_e²)/(m_π² − m_μ²))² = "
                    + String.format(Locale.ROOT, "%.3e", ratio) + ", " + String.format(Locale.ROOT, "%.4e", corrected)
                    + " with the radiative correction (−3.93 %); measured 1.2327e-04 (V−A helicity, one of its first "
                    + "proofs)", corrected, 1.2327e-4, 0.01));
            }
            case 321 -> {
                final double vus = QuarkFlow.V[0][1];
                final double f = 155.7;
                final double r = MMU * MMU / (x.mass * x.mass);
                final double g = GF * GF * vus * vus * f * f * x.mass * MMU * MMU * (1 - r) * (1 - r) / (8 * Math.PI);
                out.add(new Principle("Γ(K → μν) = G_F² |V_us|² f_K² m_K m_μ² (1 − m_μ²/m_K²)² / 8π, f_K = 155.7 MeV: "
                    + sci(g) + " MeV; measured " + sci(x.width * 0.6356) + " MeV", g, x.width * 0.6356, 0.05));
            }
            case 111, 221 -> {
                final double f = 92.07;
                final double g = ALPHA * ALPHA * Math.pow(x.mass, 3) / (64 * Math.pow(Math.PI, 3) * f * f);
                final double measured = x.width * (x.pdg == 111 ? 0.98823 : 0.3936);
                out.add(new Principle("Γ(" + x.display + " → γγ) = α² m³ / (64π³ f²), the triangle anomaly with f = "
                    + "92.07 MeV: " + sciEv(g) + "; measured " + sciEv(measured)
                    + (x.pdg == 221 ? " (η–η′ mixing set aside)" : ""), g, measured, x.pdg == 221 ? 0.2 : 0.05));
            }
            case 2112 -> {
                final double vud = QuarkFlow.V[0][0];
                final double ga = 1.2754;
                final double t = 4908.6 / (vud * vud * (1 + 3 * ga * ga));
                out.add(new Principle("τ_n = 4908.6 s / (|V_ud|² (1 + 3 g_A²)), g_A = 1.2754: "
                    + String.format(Locale.ROOT, "%.1f", t) + " s; measured " + String.format(Locale.ROOT, "%.1f",
                    x.lifetime) + " s", t, x.lifetime, 0.01));
            }
            case 24 -> {
                final double one = GF * Math.pow(x.mass, 3) / (6 * Math.sqrt(2) * Math.PI);
                final double as = 0.120;
                final double g = one * (3 + 6 * (1 + as / Math.PI));
                out.add(new Principle("Γ_W = G_F m_W³ / (6√2π) × (3 lepton pairs + 2 quark pairs × 3 colors × (1 + "
                    + "α_s/π)) = " + String.format(Locale.ROOT, "%.3f", g / 1000) + " GeV; measured "
                    + String.format(Locale.ROOT, "%.3f", x.width / 1000) + " GeV", g, x.width, 0.03));
            }
            case 23 -> {
                final double nu = GF * Math.pow(x.mass, 3) / (12 * Math.sqrt(2) * Math.PI);
                final double invisible = x.width * 0.2;
                out.add(new Principle("Γ(Z → ν ν̄) = G_F m_Z³ / (12√2π) = " + String.format(Locale.ROOT, "%.1f", nu)
                    + " MeV per neutrino; the invisible width, " + String.format(Locale.ROOT, "%.1f", invisible)
                    + " MeV, makes N_ν = " + String.format(Locale.ROOT, "%.2f", invisible / nu)
                    + ": three light neutrinos", invisible / nu, 3, 0.05));
            }
            case 6 -> {
                final double mw = 80369.2;
                final double r = mw * mw / (x.mass * x.mass);
                final double g = GF * Math.pow(x.mass, 3) / (8 * Math.PI * Math.sqrt(2)) * (1 - r) * (1 - r) * (1 + 2 * r);
                out.add(new Principle("Γ_t = G_F m_t³ / (8π√2) |V_tb|² (1 − m_W²/m_t²)² (1 + 2 m_W²/m_t²) = "
                    + String.format(Locale.ROOT, "%.2f", g / 1000) + " GeV at lowest order, "
                    + String.format(Locale.ROOT, "%.2f", g * 0.91 / 1000) + " GeV with QCD; measured "
                    + String.format(Locale.ROOT, "%.2f", x.width / 1000) + " GeV", g * 0.91, x.width, 0.10));
            }
            default -> {
            }
        }
        if (x.isHadron() && x.stands == null && !x.flavorOnly() && longLivedWeak(x)) {
            final boolean bottom = x.ledger[Particle.BOT] != 0;
            final boolean charm = x.ledger[Particle.C] != 0 && !bottom;
            if (bottom || charm) {
                out.add(new Principle(spectator(bottom) + "; measured " + sci(x.lifetime) + " s",
                    spectatorLifetime(bottom), x.lifetime, 4));
            }
        }
        return out;
    }

    private static boolean longLivedWeak(Particle x) {
        return !Double.isNaN(x.lifetime) && x.lifetime > 1e-14 && x.lifetime < 1e-11;
    }

    /** The lifetime the spectator model gives every b hadron (bottom) or every c hadron. */
    static double spectatorLifetime(boolean bottom) {
        if (bottom) {
            final double mb = 4780;
            final double rho = Math.pow(1500 / mb, 2);
            final double f = 1 - 8 * rho + 8 * rho * rho * rho - rho * rho * rho * rho - 12 * rho * rho * Math.log(rho);
            final double vcb = QuarkFlow.V[1][2];
            return TAU_MU * Math.pow(MMU / mb, 5) / (vcb * vcb * 6.75 * f);
        }
        final double mc = 1500;
        final double vcs = QuarkFlow.V[1][1];
        return TAU_MU * Math.pow(MMU / mc, 5) / (vcs * vcs * 5);
    }

    /** The spectator model: the heavy quark decays as a free muon would, the light quarks watching. */
    static String spectator(boolean bottom) {
        final double t = spectatorLifetime(bottom);
        if (bottom) {
            return "spectator model: the b quark decays as a heavy muon, τ ≈ τ_μ (m_μ/m_b)⁵ / (|V_cb|² × 6.75 channels "
                + "× phase space) = " + sci(t) + " s for every b hadron";
        }
        return "spectator model: the c quark decays as a heavy muon, τ ≈ τ_μ (m_μ/m_c)⁵ / (|V_cs|² × 5 channels) = "
            + sci(t) + " s for every c hadron (the light quarks make the differences)";
    }

    /* ------------------------------------------------------------------ */
    /* Words                                                               */
    /* ------------------------------------------------------------------ */

    /** The reading as lines of text, for the console. */
    public static List<String> report(Reading r) {
        final Particle x = r.particle();
        final List<String> out = new ArrayList<>(card(x));
        out.add("");
        out.add("Why it lives " + (x.stable() ? "for ever" : Double.isNaN(x.lifetime) ? "as long as it does"
            : sci(x.lifetime) + " s"));
        for (Step s : r.steps()) {
            out.addAll(stepLines(s, x));
        }
        out.add("");
        for (String c : r.conclusion()) {
            out.add("→ " + c);
        }
        if (!r.firstPrinciples().isEmpty()) {
            out.add("");
            out.add("From first principles");
            for (String l : r.firstPrinciples()) {
                out.add("  " + l);
            }
        }
        if (!r.measured().isEmpty()) {
            out.add("");
            out.add("Measured decays, as the reasoner reads them");
            int i = 0;
            for (Mode m : x.modes) {
                if (m.isInclusive()) {
                    out.add("  " + Retrosynthesis.pad(Retrosynthesis.percent(m.fraction()), 10) + m.inclusive());
                    continue;
                }
                final Verdict v = r.measured().get(i++);
                out.add("  " + Retrosynthesis.pad(Retrosynthesis.percent(m.fraction()), 10)
                    + Retrosynthesis.pad(SelectionRules.text(v.products), 18) + Retrosynthesis.pad(v.strength().word(), 24)
                    + v.mechanism());
            }
        }
        final List<String> suppressed = new ArrayList<>();
        for (Step s : r.steps()) {
            for (Verdict v : s.cheaper()) {
                if (v.open() && !belongs(v.strength(), s.interaction()) && suppressed.size() < 6) {
                    final String t = "  " + Retrosynthesis.pad(SelectionRules.text(v.products), 18)
                        + firstWhy(v, s.interaction());
                    if (!suppressed.contains(t)) {
                        suppressed.add(t);
                    }
                }
            }
        }
        if (!suppressed.isEmpty()) {
            out.add("");
            out.add("Open, but not by the interaction that would be fastest");
            out.addAll(suppressed);
        }
        return out;
    }

    private static List<String> stepLines(Step s, Particle x) {
        final List<String> out = new ArrayList<>();
        final String name = Retrosynthesis.pad(s.interaction().word(), 16);
        if (s.takes()) {
            final List<String> shown = new ArrayList<>();
            for (Verdict v : s.open()) {
                if (shown.size() >= 3) {
                    break;
                }
                shown.add(SelectionRules.text(v.products) + (v.strength() == Strength.STRONG
                    || v.strength() == Strength.ELECTROMAGNETIC || v.strength() == Strength.WEAK ? ""
                    : " (" + v.strength().word() + ")"));
            }
            out.add("  " + name + "open     " + String.join(", ", shown));
            if (s.channel() != null && !s.channel().open()) {
                out.add("  " + " ".repeat(16) + "         unsuppressed: " + SelectionRules.text(s.channel().products)
                    + String.format(Locale.ROOT, " needs %s MeV more", SelectionRules.mev(s.channel().sumMasses() - x.mass)));
            }
        } else if (s.channel() != null) {
            out.add("  " + name + String.format(Locale.ROOT, "closed   lightest channel %s (%s MeV) needs %s MeV more",
                SelectionRules.text(s.channel().products), SelectionRules.mev(s.channel().sumMasses()),
                SelectionRules.mev(s.channel().sumMasses() - x.mass)));
        } else {
            out.add("  " + name + "closed   " + reason(s, x));
        }
        return out;
    }

    /** The identity card: name, mass, quantum numbers, quarks, lifetime. */
    public static List<String> card(Particle x) {
        final List<String> out = new ArrayList<>();
        out.add(x.display + "   " + x.name + "   PDG " + x.pdg);
        final StringBuilder b = new StringBuilder("  mass " + SelectionRules.mev(x.mass) + " MeV   charge " + x.chargeText());
        b.append("   ").append(x.isHadron() ? "I^G(J^PC) = " : "").append(x.quantumNumbers());
        if (x.quarks != null) {
            b.append("   quarks ").append(x.quarks);
        }
        out.add(b.toString());
        out.add("  " + lifetimeText(x));
        final List<String> ln = new ArrayList<>();
        for (int k = 0; k < Particle.LEDGER; k++) {
            if (x.ledger[k] != 0) {
                ln.add(SelectionRules.ledgerSymbol(k) + " = " + SelectionRules.ledgerValue(k, x.ledger[k]));
            }
        }
        out.add("  " + (ln.isEmpty() ? "no additive quantum number" : String.join("   ", ln))
            + (x.isHadron() && x.twoI >= 0 ? "   I₃ = " + SelectionRules.half(x.twoI3()) : ""));
        if (x.anti != null && x.anti != x) {
            out.add("  antiparticle " + x.anti.display + " (" + x.anti.name + ")");
        } else if (x.anti == x) {
            out.add("  its own antiparticle");
        }
        return out;
    }

    static String lifetimeText(Particle x) {
        if (x.stable()) {
            return x.widthNote != null ? x.widthNote : "stable";
        }
        if (Double.isNaN(x.lifetime)) {
            return "width " + (x.widthNote != null ? x.widthNote : "not measured");
        }
        if (x.lifetime < 1e-20) {
            return "Γ = " + width(x.width) + "   τ = " + sci(x.lifetime) + " s";
        }
        final double ct = x.cTau();
        return "τ = " + sci(x.lifetime) + " s   cτ = " + length(ct) + "   Γ = " + width(x.width);
    }

    static String width(double mev) {
        if (mev >= 1000) {
            return String.format(Locale.ROOT, "%.3f GeV", mev / 1000);
        }
        if (mev >= 1) {
            return String.format(Locale.ROOT, "%.4g MeV", mev);
        }
        if (mev >= 1e-3) {
            return String.format(Locale.ROOT, "%.4g keV", mev * 1e3);
        }
        return sciEv(mev);
    }

    static String length(double m) {
        if (m >= 1e7) {
            return sci(m / 1000) + " km";
        }
        if (m >= 1000) {
            return String.format(Locale.ROOT, "%.4g km", m / 1000);
        }
        if (m >= 1) {
            return String.format(Locale.ROOT, "%.4g m", m);
        }
        if (m >= 1e-2) {
            return String.format(Locale.ROOT, "%.4g cm", m * 100);
        }
        if (m >= 1e-6) {
            return String.format(Locale.ROOT, "%.4g μm", m * 1e6);
        }
        return String.format(Locale.ROOT, "%.3g nm", m * 1e9);
    }

    /** A number as physics writes it: 8.21×10⁻¹¹. */
    public static String sci(double v) {
        if (Double.isNaN(v)) {
            return "?";
        }
        if (Double.isInfinite(v)) {
            return "∞";
        }
        if (v == 0) {
            return "0";
        }
        final int e = (int) Math.floor(Math.log10(Math.abs(v)));
        if (e >= -2 && e <= 3) {
            return String.format(Locale.ROOT, "%.3g", v);
        }
        final double m = v / Math.pow(10, e);
        return String.format(Locale.ROOT, "%.2f", m) + "×10" + SelectionRules.superscript(e);
    }

    static String sciEv(double mev) {
        final double ev = mev * 1e6;
        if (ev >= 1e3) {
            return String.format(Locale.ROOT, "%.3g keV", ev / 1e3);
        }
        if (ev >= 1) {
            return String.format(Locale.ROOT, "%.3g eV", ev);
        }
        return sci(ev) + " eV";
    }
}
