package com.sphere.core.particles;

import com.sphere.core.particles.DecayOracle.Reading;
import com.sphere.core.particles.InvisibleContent.EventsReport;
import com.sphere.core.particles.InvisibleContent.Missing;
import com.sphere.core.particles.Particle.Mode;
import com.sphere.core.particles.Retrosynthesis.Plan;
import com.sphere.core.particles.SelectionRules.Verdict;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The answers of :particle, ready to show: a title, lines of text for the console, and the picture that goes with
 * them, when there is one, for the Plots tab. Every question names its particles as :particle list shows them; a name
 * that is not known gives an IllegalArgumentException that says which names were meant.
 */
public final class ParticleReports {

    /** One answer. picture and pictureName are null when it has no picture. */
    public record Answer(String title, List<String> lines, BufferedImage picture, String pictureName) {
    }

    private ParticleReports() {
    }

    /** Why a particle lives as long as it does. */
    public static Answer why(String name) {
        final Particle x = ParticleCatalog.find(name);
        final Reading r = DecayOracle.why(x);
        return new Answer("why " + x.display, DecayOracle.report(r), ParticlePictures.ladder(r),
            "particle_why_" + x.name);
    }

    /** How to make a particle: "Omega-", or "Omega- from K- p" for one beam on one target. */
    public static Answer make(String spec) {
        final String[] parts = spec.strip().split("\\s+from\\s+", 2);
        final Particle x = ParticleCatalog.find(parts[0].strip());
        List<Particle> beams = null;
        if (parts.length > 1) {
            beams = ParticleCatalog.list(parts[1]);
            if (beams.size() != 2) {
                throw new IllegalArgumentException("'from' takes a beam and a target: :particle make Omega- from K- p");
            }
        }
        final Plan plan = Retrosynthesis.make(x, beams);
        return new Answer("make " + x.display + (beams == null ? "" : " from " + SelectionRules.text(beams)),
            Retrosynthesis.report(plan), ParticlePictures.routes(plan), "particle_make_" + x.name
                + (beams == null ? "" : "_from_" + beams.get(0).name + "_" + beams.get(1).name));
    }

    /** What a reaction written with question marks did not show. */
    public static Answer missing(String reaction) {
        final Missing m = InvisibleContent.missing(reaction);
        final String q = m.anyNumber() ? "?*" : "? ".repeat(m.unknowns()).strip();
        return new Answer("missing: " + SelectionRules.text(m.initial()) + " → "
            + (m.seen().isEmpty() ? "" : SelectionRules.text(m.seen()) + " ") + q, InvisibleContent.report(m), null, null);
    }

    /** The neutrinos of a HepMC file found again from what the seen particles leave. */
    public static Answer events(Path file, int max) {
        return events(InvisibleContent.events(file, max));
    }

    /** The same for one of the input files of HepMC3's own tests, read from the reference archive. */
    public static Answer reference(String name, int max) throws java.io.IOException {
        final com.sphere.core.hepmc3.validation.References refs = com.sphere.core.hepmc3.validation.References.get();
        final byte[] data = refs.input(name);
        if (data == null) {
            throw new IllegalArgumentException("no reference file " + name + ": " + String.join(", ", refs.inputs()));
        }
        return events(InvisibleContent.events(data, name, max));
    }

    /** Whether name is one of the input files of HepMC3's tests that Sphere carries. */
    public static boolean isReference(String name) {
        try {
            return com.sphere.core.hepmc3.validation.References.available()
                && com.sphere.core.hepmc3.validation.References.get().inputs().contains(name);
        } catch (java.io.IOException | RuntimeException unreadable) {
            return false;
        }
    }

    private static Answer events(EventsReport r) {
        return new Answer("event " + r.source(), InvisibleContent.report(r), ParticlePictures.events(r),
            "particle_event_" + r.source());
    }

    /** The card of a particle and its measured decays. */
    public static Answer show(String name) {
        final Particle x = ParticleCatalog.find(name);
        final List<String> out = new ArrayList<>(DecayOracle.card(x));
        if (x.widthNote != null && !x.widthNote.isEmpty()) {
            out.add("  " + x.widthNote);
        }
        final List<String> names = new ArrayList<>();
        names.add(x.name);
        names.addAll(x.aliases);
        out.add("  names: " + String.join(", ", names) + ", " + x.pdg);
        if (!x.modes.isEmpty()) {
            out.add("");
            out.add("Measured decays");
            for (Mode m : x.modes) {
                final String what = m.isInclusive() ? m.inclusive() : SelectionRules.text(ParticleCatalog.products(m));
                out.add("  " + Retrosynthesis.pad(Retrosynthesis.percent(m.fraction()), 10) + what
                    + (m.note() == null || m.note().isEmpty() ? "" : "   (" + m.note() + ")"));
            }
        }
        return new Answer("show " + x.display, out, null, null);
    }

    /** A decay or a reaction judged: "K+ -> mu+ nu_mu". */
    public static Answer check(String reaction) {
        final String[] sides = reaction.split("->|→");
        if (sides.length != 2) {
            throw new IllegalArgumentException("write the process as \"a -> b c\" or \"a b -> c d\"");
        }
        final List<Particle> initial = ParticleCatalog.list(sides[0]);
        final List<Particle> products = ParticleCatalog.list(sides[1]);
        if (initial.isEmpty() || products.isEmpty() || initial.size() > 2) {
            throw new IllegalArgumentException("a decay has one particle before the arrow, a reaction two, and both "
                + "something after it");
        }
        final Verdict v = SelectionRules.judge(initial, products);
        return new Answer("check " + v.text(), SelectionRules.explain(v), null, null);
    }

    /** The particles known, all of them or those a word picks. */
    public static Answer list(String filter) {
        final String f = filter == null ? "" : filter.strip().toLowerCase(Locale.ROOT);
        final List<Particle> picked = new ArrayList<>();
        for (Particle p : ParticleCatalog.all()) {
            if (picks(p, f)) {
                picked.add(p);
            }
        }
        if (picked.isEmpty()) {
            throw new IllegalArgumentException("no particle for '" + filter + "': try baryons, mesons, leptons, "
                + "bosons, quarks, strange, charm, bottom, or part of a name");
        }
        final List<String> out = new ArrayList<>();
        out.add(picked.size() + (picked.size() == 1 ? " particle" : " particles") + (f.isEmpty() ? ", antiparticles "
            + "included (PDG 2024)" : " for '" + filter.strip() + "'"));
        out.add("  " + Retrosynthesis.pad("name", 15) + Retrosynthesis.pad("symbol", 9)
            + Retrosynthesis.pad("mass (MeV)", 13) + Retrosynthesis.pad("lifetime or width", 22)
            + Retrosynthesis.pad("I^G(J^PC)", 14) + "quarks");
        for (Particle p : picked) {
            out.add("  " + Retrosynthesis.pad(p.name, 15) + Retrosynthesis.pad(p.display, 9)
                + Retrosynthesis.pad(SelectionRules.mev(p.mass), 13) + Retrosynthesis.pad(life(p), 22)
                + Retrosynthesis.pad(p.quantumNumbers(), 14) + (p.quarks == null ? "" : p.quarks));
        }
        return new Answer("list" + (f.isEmpty() ? "" : " " + filter.strip()), out, null, null);
    }

    private static boolean picks(Particle p, String f) {
        return switch (f) {
            case "", "all" -> true;
            case "baryons", "baryon" -> p.kind == Particle.Kind.BARYON;
            case "mesons", "meson" -> p.kind == Particle.Kind.MESON;
            case "hadrons", "hadron" -> p.isHadron();
            case "leptons", "lepton" -> p.kind == Particle.Kind.LEPTON || p.kind == Particle.Kind.NEUTRINO;
            case "neutrinos", "neutrino" -> p.isNeutrino();
            case "bosons", "boson", "gauge" -> p.kind == Particle.Kind.GAUGE || p.kind == Particle.Kind.HIGGS;
            case "quarks", "quark" -> p.kind == Particle.Kind.QUARK;
            case "strange" -> p.isHadron() && (p.ledger[Particle.S] != 0 || p.hidden == 's');
            case "charm", "charmed", "charmonium" -> p.isHadron() && (p.ledger[Particle.C] != 0 || p.hidden == 'c');
            case "bottom", "beauty", "bottomonium" -> p.isHadron() && (p.ledger[Particle.BOT] != 0 || p.hidden == 'b');
            // Those that travel: a track or a displaced vertex, the weak decays (τ ≥ 10⁻¹⁴ s) and the stable.
            case "long", "long-lived" -> p.stable() || !Double.isNaN(p.lifetime) && p.lifetime >= 1e-14;
            default -> p.name.toLowerCase(Locale.ROOT).contains(f) || p.display.toLowerCase(Locale.ROOT).contains(f)
                || p.aliases.stream().anyMatch(a -> a.toLowerCase(Locale.ROOT).contains(f))
                || String.valueOf(p.pdg).equals(f);
        };
    }

    private static String life(Particle p) {
        if (p.stable()) {
            return "stable";
        }
        if (!Double.isNaN(p.lifetime) && p.lifetime >= 1e-20) {
            return "τ = " + DecayOracle.sci(p.lifetime) + " s";
        }
        if (!Double.isNaN(p.width) && p.width > 0) {
            return "Γ = " + DecayOracle.width(p.width);
        }
        return p.narrowUnknown ? "narrow, not measured" : "?";
    }

    /** The reasoner checked against what is measured. */
    public static Answer validate() {
        final ParticleValidation.Result r = ParticleValidation.run();
        return new Answer("validate: " + (r.failures() == 0 ? "all " + r.checks() + " checks pass"
            : r.failures() + " of " + r.checks() + " checks fail"), r.lines(), null, null);
    }

    /** What :particle does. */
    public static Answer help() {
        final List<String> out = new ArrayList<>();
        out.add(":particle, a selection-rule reasoner for the particles of high-energy physics");
        out.add("  It knows " + ParticleCatalog.all().size() + " particles and antiparticles (PDG 2024) and judges any "
            + "decay or reaction under every conservation law and every interaction, with the energy each needs. From "
            + "that it reads why a particle lives as long as it does, how to make it, and what an event did not show.");
        out.add("");
        out.add("Commands");
        row(out, "why <name>", "why it lives as long as it does: each faster interaction, closed (short of how many "
            + "MeV) or forbidden (by which law); the threshold ladder goes to the Plots tab");
        row(out, "make <name> [from <a> <b>]", "how to make it: the cheapest co-products and the threshold of each beam, "
            + "secondary beams, decays of heavier particles; the chart of momenta goes to the Plots tab");
        row(out, "missing \"<reaction with ?>\"", "what the event did not show: one '?' for each particle not seen, '?*' "
            + "for one to three");
        row(out, "event <file> [events]", "the neutrinos of a HepMC file found again from what the seen particles "
            + "leave; a file of HepMC3's tests by its name (inputIO6.hepmc)");
        row(out, "check \"<a b -> c d>\"", "a decay or a reaction judged: what it keeps and changes, each interaction's "
            + "verdict, the energy, the estimate");
        row(out, "show <name>", "the card: mass, width, quantum numbers, quarks, measured decays");
        row(out, "list [filter]", "the particles: all, or baryons, mesons, leptons, bosons, quarks, strange, charm, "
            + "bottom, long-lived (τ ≥ 10⁻¹⁴ s: a track or a displaced vertex), or part of a name");
        row(out, "validate", "the reasoner checked against measured decays, lifetimes, textbook cases and HepMC events");
        row(out, "generate <process> [n= p= sqrts=]", "events of a decay or reaction: decays by measured fractions, line "
            + "shapes, flight to displaced vertices; HepMC3 text and ROOT tree, the picture to the Plots tab, through a "
            + "Geant4 design with into= (:particle generate help)");
        row(out, "generate validate", "the chain generator checked against PDG momenta, lifetimes, fractions, thresholds "
            + "and its files read back");
        row(out, "<name>", "the same as why");
        out.add("");
        out.add("Names");
        out.add("  pi+ K_S0 Omega- J/psi Upsilon(4S) nu_ebar pbar ..., or the PDG code (3334); an antiparticle as anti-X, "
            + "Xbar or X~.");
        out.add("  A wrong name is answered with the names that come close.");
        out.add("");
        out.add("In matter");
        out.add("  :g4 fate water:40cm K- 1GeV/c: what becomes of it in layers, or in a Geant4 design (:g4 fate help).");
        out.add("");
        out.add("Examples");
        out.add("  :particle why Omega-");
        out.add("  :particle make J/psi");
        out.add("  :particle make Omega- from K- p");
        out.add("  :particle missing \"K+ -> mu+ ?\"");
        out.add("  :particle check \"eta -> pi+ pi-\"");
        out.add("  :particle event inputIO6.hepmc");
        out.add("  :particle generate \"B0 -> (J/psi -> mu+ mu-) (K_S0 -> pi+ pi-)\" p=10GeV");
        return new Answer(":particle", out, null, null);
    }

    private static void row(List<String> out, String command, String what) {
        out.add("  " + Retrosynthesis.pad(":particle " + command, 40) + what);
    }
}
