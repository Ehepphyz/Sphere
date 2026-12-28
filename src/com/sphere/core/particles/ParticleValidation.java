package com.sphere.core.particles;

import com.sphere.core.particles.DecayOracle.Principle;
import com.sphere.core.particles.DecayOracle.Reading;
import com.sphere.core.particles.InvisibleContent.EventsReport;
import com.sphere.core.particles.InvisibleContent.Hypothesis;
import com.sphere.core.particles.Particle.Mode;
import com.sphere.core.particles.Retrosynthesis.DecayRoute;
import com.sphere.core.particles.Retrosynthesis.Plan;
import com.sphere.core.particles.Retrosynthesis.Route;
import com.sphere.core.particles.SelectionRules.Interaction;
import com.sphere.core.particles.SelectionRules.Judgement;
import com.sphere.core.particles.SelectionRules.Strength;
import com.sphere.core.particles.SelectionRules.Verdict;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The reasoner checked against what is measured: every measured decay must be possible, the interaction it goes by
 * must match the lifetime, the particle's own reading must pick the interaction of its measured decays, the textbook
 * cases must come out as the textbooks have them, the calculations from first principles must land on the measured
 * numbers, and the routes, the unseen particles and the neutrinos of the reference events must be the known ones.
 */
public final class ParticleValidation {

    /** What the validation found. */
    public record Result(List<String> lines, int checks, int failures) {
    }

    /** At most this many failures are listed for each part; the count says how many there were. */
    private static final int LISTED = 12;

    private final List<String> lines = new ArrayList<>();
    private int checks;
    private int failures;

    private ParticleValidation() {
    }

    public static Result run() {
        final ParticleValidation v = new ParticleValidation();
        final long t0 = System.nanoTime();
        v.textbook();
        v.measuredDecays();
        v.lifetimeClasses();
        v.readings();
        v.principles();
        v.routes();
        v.unseen();
        v.events();
        final double s = (System.nanoTime() - t0) / 1e9;
        final List<String> out = new ArrayList<>();
        out.add("Validation of the reasoner");
        out.add(String.format(Locale.ROOT, "  %d checks, %d failed, in %.1f s", v.checks, v.failures, s));
        out.add("");
        out.addAll(v.lines);
        return new Result(out, v.checks, v.failures);
    }

    /* ------------------------------------------------------------------ */
    /* The parts                                                           */
    /* ------------------------------------------------------------------ */

    /** The cases a textbook settles, each with the class it must come out in. */
    static final String[][] TEXTBOOK = {
        {"rho0 -> pi+ pi-", "STRONG"}, {"rho0 -> pi0 pi0", "FORBIDDEN"}, {"omega -> pi+ pi-", "ISOSPIN"},
        {"omega -> pi0 gamma", "ELECTROMAGNETIC"}, {"omega -> pi+ pi- pi0", "STRONG"}, {"phi -> K+ K-", "STRONG"},
        {"phi -> K_L0 K_S0", "STRONG"}, {"phi -> K_S0 K_S0", "FORBIDDEN"}, {"phi -> pi+ pi- pi0", "STRONG_OZI"},
        {"phi -> pi+ pi-", "ISOSPIN"}, {"phi -> eta gamma", "ELECTROMAGNETIC"}, {"J/psi -> e+ e-", "ELECTROMAGNETIC"},
        {"J/psi -> rho0 pi0", "STRONG_OZI"}, {"J/psi -> gamma gamma", "FORBIDDEN"}, {"J/psi -> pi0 pi0", "FORBIDDEN"},
        {"J/psi -> eta_c gamma", "ELECTROMAGNETIC"}, {"J/psi -> pi+ pi-", "ISOSPIN"},
        {"pi0 -> gamma gamma", "ELECTROMAGNETIC"}, {"pi0 -> e+ e- gamma", "ELECTROMAGNETIC"},
        {"pi0 -> e+ e-", "EM_SECOND"}, {"pi0 -> gamma gamma gamma", "SYMMETRY_VIOLATING"},
        {"eta -> pi+ pi- pi0", "ISOSPIN"}, {"eta -> pi0 pi0 pi0", "ISOSPIN"}, {"eta -> pi0 pi0", "SYMMETRY_VIOLATING"},
        {"eta -> pi+ pi-", "SYMMETRY_VIOLATING"}, {"eta -> gamma gamma", "ELECTROMAGNETIC"},
        {"eta -> pi0 gamma", "FORBIDDEN"}, {"eta' -> pi+ pi- eta", "STRONG"},
        {"Sigma0 -> Lambda gamma", "ELECTROMAGNETIC"}, {"Sigma0 -> Lambda pi0", "FORBIDDEN"},
        {"Sigma+ -> p pi0", "WEAK"}, {"Sigma+ -> n e+ nu_e", "WEAK_SECOND"}, {"Sigma- -> n e- nu_ebar", "WEAK"},
        {"Lambda -> p pi-", "WEAK"}, {"Xi- -> Lambda pi-", "WEAK"}, {"Xi- -> n pi-", "WEAK_SECOND"},
        {"Omega- -> Lambda K-", "WEAK"}, {"Omega- -> Xi0 pi-", "WEAK"}, {"Omega- -> Lambda pi-", "WEAK_SECOND"},
        {"K+ -> mu+ nu_mu", "WEAK"}, {"K+ -> pi+ pi0", "WEAK"}, {"K+ -> pi0 e+ nu_e", "WEAK"},
        {"K+ -> pi+ nu_e nu_ebar", "WEAK_FCNC"}, {"K_S0 -> pi+ pi-", "WEAK"}, {"K_L0 -> pi+ pi-", "CP_VIOLATING"},
        {"K_S0 -> pi0 pi0 pi0", "CP_VIOLATING"}, {"K_L0 -> pi0 pi0 pi0", "WEAK"}, {"K_L0 -> mu+ mu-", "WEAK_FCNC"},
        {"pi+ -> mu+ nu_mu", "WEAK"}, {"pi+ -> e+ nu_e", "WEAK"}, {"D0 -> K- pi+", "WEAK"}, {"D0 -> pi+ pi-", "WEAK"},
        {"D0 -> K+ K-", "WEAK"}, {"D0 -> K+ pi-", "WEAK"}, {"D0 -> K- e+ nu_e", "WEAK"}, {"D_s+ -> phi pi+", "WEAK"},
        {"D_s+ -> tau+ nu_tau", "WEAK"}, {"D*+ -> D0 pi+", "STRONG"}, {"D*+ -> D+ gamma", "ELECTROMAGNETIC"},
        {"D*0 -> D+ pi-", "FORBIDDEN"}, {"B+ -> J/psi K+", "WEAK"}, {"B0 -> K+ pi-", "WEAK"},
        {"B0 -> D*- e+ nu_e", "WEAK"}, {"B_s0 -> mu+ mu-", "WEAK_FCNC"}, {"Upsilon(4S) -> B+ B-", "STRONG"},
        {"Upsilon(1S) -> B+ B-", "FORBIDDEN"}, {"Upsilon(2S) -> Upsilon(1S) pi+ pi-", "STRONG"},
        {"psi(2S) -> J/psi pi0", "ISOSPIN"}, {"psi(2S) -> J/psi eta", "STRONG"}, {"psi(3770) -> D0 Dbar0", "STRONG"},
        {"chi_c1 -> J/psi gamma", "ELECTROMAGNETIC"}, {"chi_c0 -> pi+ pi-", "STRONG_OZI"},
        {"chi_c1 -> pi+ pi-", "SYMMETRY_VIOLATING"}, {"h_c -> J/psi pi+ pi-", "STRONG_SPIN"},
        {"psi(2S) -> J/psi pi+ pi-", "STRONG"}, {"eta_c -> gamma gamma", "ELECTROMAGNETIC"},
        {"Delta++ -> p pi+", "STRONG"}, {"Delta+ -> p gamma", "ELECTROMAGNETIC"}, {"Sigma*0 -> Sigma0 pi0", "ISOSPIN"},
        {"Sigma*0 -> Lambda pi0", "STRONG"}, {"Lambda(1520) -> p K-", "STRONG"}, {"Lambda_c+ -> p K- pi+", "WEAK"},
        {"n -> p e- nu_ebar", "WEAK"}, {"p -> e+ pi0", "FORBIDDEN"}, {"mu- -> e- gamma", "FORBIDDEN"},
        {"mu- -> e- nu_ebar nu_mu", "WEAK"}, {"tau- -> pi- nu_tau", "WEAK"}, {"tau- -> mu- gamma", "FORBIDDEN"},
        {"W+ -> e+ nu_e", "WEAK"}, {"Z0 -> e+ e-", "WEAK"}, {"Z0 -> gamma gamma", "FORBIDDEN"},
        {"H -> gamma gamma", "WEAK"}, {"pi- p -> K0 Lambda", "STRONG"}, {"pi- p -> K_S0 Lambda", "STRONG"},
        {"pi- p -> K- Sigma+", "WEAK_SECOND"}, {"K- p -> Omega- K+ K0", "STRONG"}, {"p p -> p p pi0", "STRONG"},
        {"p pbar -> phi pi0", "STRONG_OZI"}, {"e+ e- -> mu+ mu-", "ELECTROMAGNETIC"},
        {"e+ e- -> J/psi", "ELECTROMAGNETIC"}, {"e+ e- -> eta_c", "EM_SECOND"}, {"e+ e- -> Z0", "WEAK"},
        {"p pbar -> J/psi", "STRONG_OZI"}, {"p pbar -> chi_c1", "STRONG_OZI"}, {"nu_mu e- -> mu- nu_e", "WEAK"},
        {"nu_mu n -> mu- p", "WEAK"}, {"nu_ebar p -> e+ n", "WEAK"}, {"nu_e p -> e+ n", "FORBIDDEN"},
        {"nu_mu e- -> nu_mu e-", "WEAK"}, {"gamma p -> pi+ n", "ELECTROMAGNETIC"},
    };

    private void textbook() {
        final List<String> bad = new ArrayList<>();
        for (String[] c : TEXTBOOK) {
            final String[] sides = c[0].split("->");
            final Verdict v = SelectionRules.judge(ParticleCatalog.list(sides[0]), ParticleCatalog.list(sides[1]));
            if (!v.strength().name().equals(c[1])) {
                bad.add(v.text() + ": " + v.strength().word() + ", the textbook says "
                    + Strength.valueOf(c[1]).word());
            }
        }
        part("Textbook cases come out as the textbooks have them", TEXTBOOK.length, bad);
    }

    private void measuredDecays() {
        final List<String> bad = new ArrayList<>();
        int n = 0;
        for (Particle p : ParticleCatalog.all()) {
            for (Mode m : p.modes) {
                if (m.isInclusive()) {
                    continue;
                }
                n++;
                final Verdict v = SelectionRules.judge(List.of(p), ParticleCatalog.products(m));
                if (!v.possible()) {
                    bad.add(v.text() + " (" + Retrosynthesis.percent(m.fraction()) + " measured) is judged forbidden: "
                        + reason(v));
                } else if (!v.open()) {
                    bad.add(v.text() + " (" + Retrosynthesis.percent(m.fraction()) + " measured) lacks "
                        + SelectionRules.mev(v.sumMasses() - p.mass) + " MeV");
                }
            }
        }
        part("Every measured decay, of particles and antiparticles, is possible and open", n, bad);
    }

    /**
     * The class of the main decays of x: within the interaction that carries most of its measured decays, the class
     * that carries most of them (η: isospin-violating, its 3π outweighing its γγ). Null when nothing is measured.
     */
    static Strength mainClass(Particle x) {
        final Interaction by = DecayOracle.measuredBy(x);
        if (by == null) {
            return null;
        }
        Strength best = null;
        double most = 0;
        for (java.util.Map.Entry<Strength, Double> e : DecayOracle.measuredClasses(x).entrySet()) {
            if (DecayOracle.family(e.getKey()) == by && e.getValue() > most) {
                most = e.getValue();
                best = e.getKey();
            }
        }
        return best;
    }

    private void lifetimeClasses() {
        final List<String> bad = new ArrayList<>();
        int n = 0;
        for (Particle p : ParticleCatalog.all()) {
            if (p.stable() || p.narrowUnknown || p.modes.isEmpty()) {
                continue;
            }
            final double width = !Double.isNaN(p.width) && p.width > 0 ? p.width
                : !Double.isNaN(p.lifetime) && p.lifetime > 0 ? Particle.HBAR / p.lifetime : Double.NaN;
            if (Double.isNaN(width)) {
                continue;
            }
            final Strength s = mainClass(p);
            if (s == null) {
                continue;
            }
            n++;
            final double tau = Particle.HBAR / width;
            final String range;
            final boolean ok;
            switch (s) {
                case STRONG -> {
                    ok = width >= 0.01 && width <= 1500;
                    range = "a strong decay: Γ from 10 keV to 1.5 GeV";
                }
                case STRONG_SPIN -> {
                    ok = width >= 1e-3 && width <= 100;
                    range = "a strong decay with a heavy-quark spin flip: Γ from 1 keV to 100 MeV";
                }
                case STRONG_OZI -> {
                    ok = width >= 0.005 && width <= 100;
                    range = "an OZI-suppressed decay: Γ from 5 keV to 100 MeV";
                }
                case ISOSPIN -> {
                    ok = width >= 1e-4 && width <= 1;
                    range = "an isospin-violating decay: Γ from 0.1 keV to 1 MeV";
                }
                case ELECTROMAGNETIC -> {
                    ok = width >= 1e-6 && width <= 1;
                    range = "an electromagnetic decay: Γ from 1 eV to 1 MeV";
                }
                case WEAK -> {
                    final boolean heavy = p.isWeakBoson() || p.kind == Particle.Kind.HIGGS
                        || p.kind == Particle.Kind.QUARK;
                    ok = heavy ? width >= 1 && width <= 5000 : tau >= 1e-13 && tau <= 1e4;
                    range = heavy ? "a weak decay of a heavy boson or quark: Γ from 1 MeV to 5 GeV"
                        : "a weak decay: τ from 10⁻¹³ s to 3 hours";
                }
                default -> {
                    ok = false;
                    range = "a main decay that is not suppressed (" + s.word() + " is)";
                }
            }
            if (!ok) {
                bad.add(p.display + ": its main decay is " + s.word() + ", but Γ = " + DecayOracle.width(width)
                    + " (τ = " + DecayOracle.sci(tau) + " s) is outside " + range);
            }
        }
        part("The interaction of the main decay matches the lifetime", n, bad);
    }

    private void readings() {
        final List<String> bad = new ArrayList<>();
        int n = 0;
        for (Particle p : ParticleCatalog.all()) {
            if (p.anti != null && p.anti != p && p.pdg < 0 || p.kind == Particle.Kind.QUARK || p.flavorOnly()) {
                continue;
            }
            final Reading r;
            try {
                r = DecayOracle.why(p);
            } catch (RuntimeException e) {
                n++;
                bad.add(p.display + ": the reading failed (" + e + ")");
                continue;
            }
            if (p.stable() || p.modes.isEmpty()) {
                if (Double.isNaN(p.lifetime) || p.stable()) {
                    n++;
                    for (DecayOracle.Step s : r.steps()) {
                        if (s.takes()) {
                            bad.add(p.display + " is stable, but the " + s.interaction().word() + " interaction is read "
                                + "as open: " + SelectionRules.text(s.open().get(0).products));
                            break;
                        }
                    }
                }
                continue;
            }
            final Interaction want = DecayOracle.measuredBy(p);
            if (want == null) {
                continue;
            }
            n++;
            if (r.decaysBy() != want) {
                bad.add(p.display + ": read as decaying by the " + (r.decaysBy() == null ? "no" : r.decaysBy().word())
                    + " interaction, its main measured decay goes by the " + want.word() + " one");
            }
        }
        part("Each particle's reading picks the interaction of its measured decays", n, bad);
    }

    static final String[] FIRST_PRINCIPLES = {
        "mu-", "tau-", "pi+", "K+", "pi0", "eta", "n", "W+", "Z0", "t", "D0", "D+", "D_s+", "Lambda_c+", "B+", "B0",
        "B_s0", "Lambda_b0",
    };

    private void principles() {
        final List<String> bad = new ArrayList<>();
        int n = 0;
        for (String name : FIRST_PRINCIPLES) {
            final Particle p = ParticleCatalog.lookup(name);
            if (p == null) {
                continue;
            }
            for (Principle c : DecayOracle.principles(p)) {
                n++;
                if (!c.agrees()) {
                    bad.add(p.display + ": " + c.text() + " (expected within "
                        + (c.tolerance() >= 1 ? "a factor " + (int) (c.tolerance() + 1)
                        : Math.round(c.tolerance() * 100) + " %") + ")");
                }
            }
        }
        part("Calculations from first principles land on the measured numbers", n, bad);
    }

    private void routes() {
        final List<String> bad = new ArrayList<>();
        int n = 0;
        n++;
        Route r = route(Retrosynthesis.make(ParticleCatalog.find("Omega-")), "K- p", "Omega- K+ K0");
        if (r == null || Math.abs(r.beamMomentum() - 3144) > 30) {
            bad.add("Ω⁻: K⁻ p → Ω⁻ K⁺ K⁰ at 3.14 GeV/c " + (r == null ? "not found" : "found at "
                + Retrosynthesis.gev(r.beamMomentum()) + " GeV/c"));
        }
        n++;
        r = route(Retrosynthesis.make(ParticleCatalog.find("pbar")), "p p", "pbar p p p");
        if (r == null || Math.abs(r.beamMomentum() - 6501) > 30) {
            bad.add("p̄: p p → p̄ p p p at 6.50 GeV/c, the Bevatron's reaction, " + (r == null ? "not found" : "found at "
                + Retrosynthesis.gev(r.beamMomentum()) + " GeV/c"));
        }
        n++;
        final Plan psi = Retrosynthesis.make(ParticleCatalog.find("J/psi"));
        if (route(psi, "e+ e-", "J/psi") == null || route(psi, "pbar p", "J/psi") == null) {
            bad.add("J/ψ: formation in e⁺e⁻ and in p̄p not both found");
        }
        n++;
        boolean found = false;
        for (DecayRoute d : Retrosynthesis.make(ParticleCatalog.find("B+")).decays()) {
            found |= d.parent().name.equals("Upsilon(4S)");
        }
        if (!found) {
            bad.add("B⁺: the route through ϒ(4S) → B⁺B⁻ not found");
        }
        n++;
        r = route(Retrosynthesis.make(ParticleCatalog.find("Lambda")), "K- p", "Lambda pi0");
        if (r == null || r.beamMomentum() > 1) {
            bad.add("Λ: K⁻ p → Λ π⁰ at rest " + (r == null ? "not found" : "needs a beam"));
        }
        part("Routes to a particle are the known ones", n, bad);
    }

    /** The route of the plan from those beams to those products, in any order. */
    private static Route route(Plan plan, String beams, String products) {
        final List<Particle> in = ParticleCatalog.list(beams);
        final List<Particle> out = ParticleCatalog.list(products);
        for (Route r : plan.direct()) {
            if (DecayOracle.sameProducts(r.initial(), in) && DecayOracle.sameProducts(r.products(), out)) {
                return r;
            }
        }
        return null;
    }

    static final String[][] UNSEEN = {
        {"K+ -> mu+ ?", "nu_mu"}, {"n -> p e- ?", "nu_ebar"}, {"mu- -> e- ? ?", "nu_ebar nu_mu"},
        {"tau- -> e- ? ?", "nu_ebar nu_tau"}, {"pi- p -> n ?", "pi0"}, {"B0 -> D*- mu+ ?", "nu_mu"},
        {"Omega- -> Lambda ?", "K-"},
    };

    private void unseen() {
        final List<String> bad = new ArrayList<>();
        int n = 0;
        for (String[] c : UNSEEN) {
            n++;
            final List<Hypothesis> h = InvisibleContent.missing(c[0]).hypotheses();
            final List<Particle> want = ParticleCatalog.list(c[1]);
            if (h.isEmpty() || !DecayOracle.sameProducts(h.get(0).unseen(), want)) {
                bad.add(c[0] + ": " + SelectionRules.text(want) + " expected first, "
                    + (h.isEmpty() ? "nothing found" : SelectionRules.text(h.get(0).unseen()) + " found"));
            }
        }
        n++;
        final List<Hypothesis> z = InvisibleContent.missing("Z0 -> ? ?").hypotheses();
        if (z.isEmpty() || !z.get(0).unseen().stream().allMatch(Particle::isNeutrino)) {
            bad.add("Z⁰ → ? ?: a neutrino pair expected first");
        }
        part("The unseen particles of a reaction are the known ones", n, bad);
    }

    static final String[] EVENTS = {
        "inputIO6.hepmc", "inputMass.hepmc", "inputMultipleCopies2.hepmc", "inputSherpa140Crash.hepmc",
    };

    private void events() {
        final List<String> bad = new ArrayList<>();
        int n = 0;
        try {
            if (!com.sphere.core.hepmc3.validation.References.available()) {
                lines.add("  The HepMC reference events are not in this build: their check is left out.");
                lines.add("");
                return;
            }
            final com.sphere.core.hepmc3.validation.References refs =
                com.sphere.core.hepmc3.validation.References.get();
            for (String f : EVENTS) {
                final EventsReport r = InvisibleContent.events(refs.input(f), f, 5000);
                for (InvisibleContent.EventReading e : r.events()) {
                    n++;
                    if (!e.agrees()) {
                        bad.add(f + " event " + e.number() + ": the lepton numbers left over name "
                            + (e.implied().isEmpty() ? "no neutrino" : SelectionRules.text(e.implied()))
                            + ", the record holds " + (e.recorded().isEmpty() ? "none" : SelectionRules.text(e.recorded())));
                    }
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            n++;
            bad.add("the reference events could not be read: " + e.getMessage());
        }
        part("The neutrinos of the HepMC reference events are found again", n, bad);
    }

    /* ------------------------------------------------------------------ */
    /* Words                                                               */
    /* ------------------------------------------------------------------ */

    private void part(String what, int n, List<String> bad) {
        checks += n;
        failures += bad.size();
        lines.add((bad.isEmpty() ? "  ok    " : "  FAIL  ") + what + String.format(Locale.ROOT, ": %d of %d",
            n - bad.size(), n));
        for (int i = 0; i < bad.size() && i < LISTED; i++) {
            lines.add("          " + bad.get(i));
        }
        if (bad.size() > LISTED) {
            lines.add("          ... " + (bad.size() - LISTED) + " more");
        }
    }

    /** The first reason a verdict gives for forbidding a process. */
    static String reason(Verdict v) {
        if (!v.absolute().isEmpty()) {
            return v.absolute().get(0);
        }
        for (Interaction i : Interaction.values()) {
            final Judgement j = v.judgement(i);
            if (j != null && !j.why().isEmpty()) {
                return i.word() + ": " + j.why().get(0);
            }
        }
        return "no reason given";
    }
}
