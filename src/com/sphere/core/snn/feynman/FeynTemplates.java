package com.sphere.core.snn.feynman;

import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Style;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The diagrams every physicist draws, ready to start from: QED's (Møller, Compton, pair annihilation, the electron's
 * self-energy, vacuum polarization, the vertex correction behind g − 2, light-by-light scattering), QCD's (the gluon's
 * self-energy with its quark, gluon and ghost loops, gluon emission), the electroweak ones (β decay, muon decay,
 * π⁺ → μ⁺ ν_μ, Drell–Yan), the Higgs' (gluon fusion through a top loop, H → γγ through a W loop, Higgsstrahlung,
 * vector boson fusion, the top tadpole), flavor (K⁰–K̄⁰ mixing, the b → sγ penguin), and beyond (neutrinoless double
 * β decay, Fermi's contact interaction, the parton model).
 */
public final class FeynTemplates {

    private FeynTemplates() {
    }

    /** A template: its family, its name, a word on it, and how it is made. */
    public record Template(String family, String name, String note, Supplier<FeynDiagram> make) {
        public FeynDiagram diagram() {
            final FeynDiagram d = make.get();
            d.title = name;
            if (d.note.isBlank()) {
                d.note = note;
            }
            return d;
        }
    }

    private static final List<Template> ALL = new ArrayList<>();

    private static void t(String family, String name, String note, Supplier<FeynDiagram> make) {
        ALL.add(new Template(family, name, note, make));
    }

    public static List<Template> all() {
        return List.copyOf(ALL);
    }

    /** The templates by family, in order. */
    public static Map<String, List<Template>> byFamily() {
        final Map<String, List<Template>> m = new LinkedHashMap<>();
        for (Template t : ALL) {
            m.computeIfAbsent(t.family(), k -> new ArrayList<>()).add(t);
        }
        return m;
    }

    public static Template find(String name) {
        for (Template t : ALL) {
            if (t.name().equalsIgnoreCase(name)) {
                return t;
            }
        }
        for (Template t : ALL) {
            if (t.name().toLowerCase().contains(name.toLowerCase())) {
                return t;
            }
        }
        return null;
    }

    // ---- the builder

    private static FeynDiagram d(String process) {
        final FeynDiagram d = new FeynDiagram();
        d.process = process == null ? "" : process;
        return d;
    }

    private static void v(FeynDiagram d, String id, double x, double y) {
        d.addVertex(id, x, y, "none");
    }

    private static void v(FeynDiagram d, String id, double x, double y, String marker) {
        d.addVertex(id, x, y, marker);
    }

    /** A line carrying a particle of the model. */
    private static Line p(FeynDiagram d, String from, String to, String particle) {
        return d.addParticle(from, to, particle);
    }

    private static Line p(FeynDiagram d, String from, String to, String particle, String label) {
        final Line l = d.addParticle(from, to, particle);
        l.label = label;
        return l;
    }

    private static Line s(FeynDiagram d, String from, String to, Style st, String label) {
        return d.addLine(from, to, st, "", label);
    }

    static {
        // ---------------------------------------------------------------------------------------------------- QED
        t("QED", "Møller scattering (t-channel γ)", "e⁻ e⁻ → e⁻ e⁻, one photon exchanged; its u-channel twin swaps the outgoing electrons", () -> {
            final FeynDiagram d = d("e- e- > e- e-");
            v(d, "i1", 0, 1);
            v(d, "i2", 0, -1);
            v(d, "v1", 1.6, 0.6);
            v(d, "v2", 1.6, -0.6);
            v(d, "o1", 3.2, 1);
            v(d, "o2", 3.2, -1);
            p(d, "i1", "v1", "e-");
            p(d, "v1", "o1", "e-");
            p(d, "i2", "v2", "e-");
            p(d, "v2", "o2", "e-");
            p(d, "v1", "v2", "a");
            return d;
        });
        t("QED", "Compton scattering (s-channel)", "e⁻ γ → e⁻ γ: the electron absorbs the photon, then emits one", () -> {
            final FeynDiagram d = d("e- a > e- a");
            v(d, "i1", 0, 1);
            v(d, "i2", 0, -1);
            v(d, "v1", 1.2, 0);
            v(d, "v2", 2.6, 0);
            v(d, "o1", 3.8, 1);
            v(d, "o2", 3.8, -1);
            p(d, "i1", "v1", "e-");
            p(d, "i2", "v1", "a");
            p(d, "v1", "v2", "e-", "e^-");
            p(d, "v2", "o1", "e-");
            p(d, "v2", "o2", "a");
            return d;
        });
        t("QED", "Pair annihilation e⁺e⁻ → γγ", "the electron and the positron annihilate into two photons (t-channel electron)", () -> {
            final FeynDiagram d = d("e+ e- > a a");
            v(d, "i1", 0, 1.1);
            v(d, "i2", 0, -1.1);
            v(d, "v1", 1.7, 0.65);
            v(d, "v2", 1.7, -0.65);
            v(d, "o1", 3.4, 1.1);
            v(d, "o2", 3.4, -1.1);
            p(d, "i1", "v1", "e-");
            p(d, "i2", "v2", "e+");
            p(d, "v1", "v2", "e-", "e");
            p(d, "v1", "o1", "a");
            p(d, "v2", "o2", "a");
            return d;
        });
        t("QED", "Electron self-energy (one loop)", "the electron emits and reabsorbs a virtual photon: mass renormalization", () -> {
            final FeynDiagram d = d("e- > e-");
            v(d, "i", 0, 0);
            v(d, "v1", 1.2, 0);
            v(d, "v2", 2.8, 0);
            v(d, "o", 4, 0);
            p(d, "i", "v1", "e-");
            p(d, "v1", "v2", "e-", "e").labelSide = -1;
            p(d, "v2", "o", "e-");
            final Line g = p(d, "v1", "v2", "a");
            g.bend = 0.5;
            return d;
        });
        t("QED", "Vacuum polarization (one loop)", "the photon's self-energy: an electron–positron pair; the running of α", () -> {
            final FeynDiagram d = d("a > a");
            v(d, "i", 0, 0);
            v(d, "v1", 1.2, 0);
            v(d, "v2", 2.8, 0);
            v(d, "o", 4, 0);
            p(d, "i", "v1", "a");
            final Line up = p(d, "v1", "v2", "e-", "e^-");
            up.bend = 0.5;
            final Line down = p(d, "v2", "v1", "e-", "e^+");
            down.bend = 0.5;
            p(d, "v2", "o", "a");
            return d;
        });
        t("QED", "Vertex correction (g − 2)", "the one-loop correction to the electron–photon vertex: Schwinger's α/2π", () -> {
            final FeynDiagram d = d("e- a > e-");
            v(d, "i1", 0, 1.4);
            v(d, "v1", 1.0, 0.75);
            v(d, "v3", 2, 0);
            v(d, "v2", 3.0, 0.75);
            v(d, "o1", 4, 1.4);
            v(d, "q", 2, -1.3);
            p(d, "i1", "v1", "e-");
            p(d, "v1", "v3", "e-", "e");
            p(d, "v3", "v2", "e-", "e");
            p(d, "v2", "o1", "e-");
            final Line g = p(d, "v1", "v2", "a");
            g.bend = -0.12;
            p(d, "q", "v3", "a");
            return d;
        });
        t("QED", "Light-by-light scattering (box)", "γγ → γγ has no tree-level diagram: a fermion loop with four photons", () -> {
            final FeynDiagram d = d("a a > a a");
            v(d, "i1", 0, 1.5);
            v(d, "i2", 0, -1.5);
            v(d, "v1", 1.2, 0.75);
            v(d, "v2", 2.8, 0.75);
            v(d, "v3", 2.8, -0.75);
            v(d, "v4", 1.2, -0.75);
            v(d, "o1", 4, 1.5);
            v(d, "o2", 4, -1.5);
            p(d, "i1", "v1", "a");
            p(d, "i2", "v4", "a");
            p(d, "v2", "o1", "a");
            p(d, "v3", "o2", "a");
            p(d, "v1", "v2", "e-", "f");
            p(d, "v2", "v3", "e-", "f");
            p(d, "v3", "v4", "e-", "f");
            p(d, "v4", "v1", "e-", "f");
            return d;
        });
        // ---------------------------------------------------------------------------------------------------- QCD
        t("QCD", "Gluon emission q → q g", "a quark radiates a gluon: the seed of a parton shower", () -> {
            final FeynDiagram d = d("u > u g");
            v(d, "i", 0, 0);
            v(d, "v", 1.6, 0);
            v(d, "o1", 3.4, 0.9);
            v(d, "o2", 3.4, -0.9);
            p(d, "i", "v", "u", "q");
            p(d, "v", "o1", "u", "q");
            p(d, "v", "o2", "g");
            return d;
        });
        t("QCD", "Gluon self-energy: quark loop", "a quark–antiquark pair in the gluon propagator (n_f in the β function)", () -> {
            final FeynDiagram d = d("g > g");
            v(d, "i", 0, 0);
            v(d, "v1", 1.2, 0);
            v(d, "v2", 2.8, 0);
            v(d, "o", 4, 0);
            p(d, "i", "v1", "g");
            final Line a = p(d, "v1", "v2", "u", "q");
            a.bend = 0.5;
            final Line b = p(d, "v2", "v1", "u", "\\bar{q}");
            b.bend = 0.5;
            p(d, "v2", "o", "g");
            return d;
        });
        t("QCD", "Gluon self-energy: gluon loop", "the non-abelian loop of two gluons (the 11 C_A/3 of asymptotic freedom)", () -> {
            final FeynDiagram d = d("g > g");
            v(d, "i", 0, 0);
            v(d, "v1", 1.2, 0);
            v(d, "v2", 2.8, 0);
            v(d, "o", 4, 0);
            p(d, "i", "v1", "g");
            final Line a = p(d, "v1", "v2", "g");
            a.bend = 0.5;
            final Line b = p(d, "v2", "v1", "g");
            b.bend = 0.5;
            p(d, "v2", "o", "g");
            return d;
        });
        t("QCD", "Gluon self-energy: ghost loop", "the Faddeev–Popov ghosts cancel the gluon's unphysical polarizations", () -> {
            final FeynDiagram d = d("g > g");
            v(d, "i", 0, 0);
            v(d, "v1", 1.2, 0);
            v(d, "v2", 2.8, 0);
            v(d, "o", 4, 0);
            p(d, "i", "v1", "g");
            final Line a = s(d, "v1", "v2", Style.GHOST, "c");
            a.bend = 0.5;
            final Line b = s(d, "v2", "v1", Style.GHOST, "\\bar{c}");
            b.bend = 0.5;
            p(d, "v2", "o", "g");
            return d;
        });
        t("QCD", "Top pair production g g → t t̄", "the s-channel gluon diagram, through the three-gluon vertex", () -> {
            final FeynDiagram d = d("g g > t t~");
            v(d, "i1", 0, 1);
            v(d, "i2", 0, -1);
            v(d, "v1", 1.1, 0);
            v(d, "v2", 2.7, 0);
            v(d, "o1", 3.8, 1);
            v(d, "o2", 3.8, -1);
            p(d, "i1", "v1", "g");
            p(d, "i2", "v1", "g");
            p(d, "v1", "v2", "g");
            p(d, "v2", "o1", "t");
            p(d, "v2", "o2", "t~");
            return d;
        });
        // ---------------------------------------------------------------------------------------------- electroweak
        t("Electroweak", "β decay d → u e⁻ ν̄ₑ", "the neutron's decay, quark by quark: n (udd) → p (uud) e⁻ ν̄ₑ through a W⁻", () -> {
            final FeynDiagram d = d("d > u e- ve~");
            v(d, "s1", 0, 1.75);
            v(d, "s1o", 4, 1.75);
            v(d, "s2", 0, 1.4);
            v(d, "s2o", 4, 1.4);
            v(d, "i", 0, 1.05);
            v(d, "v1", 1.8, 1.05);
            v(d, "o1", 4, 1.05);
            v(d, "v2", 2.6, -0.1);
            v(d, "o2", 4, 0.45);
            v(d, "o3", 4, -0.75);
            p(d, "s1", "s1o", "u").label = "";
            p(d, "s2", "s2o", "d").label = "";
            p(d, "i", "v1", "d").labelSide = -1;
            p(d, "v1", "o1", "u").labelSide = -1;
            d.vertex("s2").label = "n";
            d.vertex("s2o").label = "p";
            p(d, "v1", "v2", "w-");
            p(d, "v2", "o2", "e-");
            p(d, "v2", "o3", "ve~");
            return d;
        });
        t("Electroweak", "Muon decay μ⁻ → e⁻ ν̄ₑ ν_μ", "through a virtual W⁻: Fermi's constant G_F = √2 g²/(8 m_W²)", () -> {
            final FeynDiagram d = d("mu- > vm e- ve~");
            v(d, "i", 0, 0.3);
            v(d, "v1", 1.5, 0.3);
            v(d, "o1", 3.8, 1.1);
            v(d, "v2", 2.5, -0.45);
            v(d, "o2", 3.8, 0.05);
            v(d, "o3", 3.8, -1.1);
            p(d, "i", "v1", "mu-");
            p(d, "v1", "o1", "vm");
            p(d, "v1", "v2", "w-");
            p(d, "v2", "o2", "e-");
            p(d, "v2", "o3", "ve~");
            return d;
        });
        t("Electroweak", "Pion decay π⁺ → μ⁺ ν_μ", "the u and the d̄ of the π⁺ annihilate into a W⁺ (f_π in the rate, helicity-suppressed to e⁺)", () -> {
            final FeynDiagram d = d("u d~ > mu+ vm");
            v(d, "i1", 0, 0.9);
            v(d, "i2", 0, -0.9);
            v(d, "v1", 1.2, 0);
            v(d, "v2", 2.7, 0);
            v(d, "o1", 4, 0.9);
            v(d, "o2", 4, -0.9);
            p(d, "i1", "v1", "u");
            p(d, "i2", "v1", "d~");
            p(d, "v1", "v2", "w+");
            p(d, "v2", "o1", "mu+");
            p(d, "v2", "o2", "vm");
            return d;
        });
        t("Electroweak", "Drell–Yan q q̄ → γ*/Z → ℓ⁺ℓ⁻", "a quark and an antiquark of the protons annihilate; the lepton pair's mass shows the Z", () -> {
            final FeynDiagram d = d("u u~ > e+ e-");
            v(d, "i1", 0, 1);
            v(d, "i2", 0, -1);
            v(d, "v1", 1.1, 0);
            v(d, "v2", 2.7, 0);
            v(d, "o1", 3.8, 1);
            v(d, "o2", 3.8, -1);
            p(d, "i1", "v1", "u", "q");
            p(d, "i2", "v1", "u~", "\\bar{q}");
            final Line z = p(d, "v1", "v2", "z", "Z/\\gamma^*");
            z.style = Style.PHOTON;
            p(d, "v2", "o1", "e-", "\\ell^-");
            p(d, "v2", "o2", "e+", "\\ell^+");
            return d;
        });
        t("Electroweak", "W pair production e⁺e⁻ → W⁺W⁻ (t-channel ν)", "the neutrino exchange; with the s-channel γ and Z it keeps the cross section unitary", () -> {
            final FeynDiagram d = d("e+ e- > w+ w-");
            v(d, "i1", 0, 1);
            v(d, "i2", 0, -1);
            v(d, "v1", 1.7, 0.6);
            v(d, "v2", 1.7, -0.6);
            v(d, "o1", 3.4, 1);
            v(d, "o2", 3.4, -1);
            p(d, "i1", "v1", "e-");
            p(d, "v1", "o1", "w-");
            p(d, "v1", "v2", "ve");
            p(d, "i2", "v2", "e+");
            p(d, "v2", "o2", "w+");
            return d;
        });
        // ------------------------------------------------------------------------------------------------------ Higgs
        t("Higgs", "Gluon fusion g g → H (top loop)", "the LHC's main Higgs production: a triangle of top quarks", () -> {
            final FeynDiagram d = d("g g > h");
            v(d, "i1", 0, 1.3);
            v(d, "i2", 0, -1.3);
            v(d, "v1", 1.3, 0.8);
            v(d, "v2", 1.3, -0.8);
            v(d, "v3", 2.5, 0);
            v(d, "o", 4, 0);
            p(d, "i1", "v1", "g");
            p(d, "i2", "v2", "g");
            p(d, "v1", "v2", "t");
            p(d, "v2", "v3", "t");
            p(d, "v3", "v1", "t");
            p(d, "v3", "o", "h");
            return d;
        });
        t("Higgs", "H → γγ (W loop)", "the discovery channel: a loop of W bosons (and of top quarks), interfering destructively", () -> {
            final FeynDiagram d = d("h > a a");
            v(d, "i", 0, 0);
            v(d, "v1", 1.4, 0);
            v(d, "v2", 2.6, 0.85);
            v(d, "v3", 2.6, -0.85);
            v(d, "o1", 4, 1.5);
            v(d, "o2", 4, -1.5);
            p(d, "i", "v1", "h");
            p(d, "v1", "v2", "w+");
            p(d, "v2", "v3", "w+");
            p(d, "v3", "v1", "w+");
            p(d, "v2", "o1", "a");
            p(d, "v3", "o2", "a");
            return d;
        });
        t("Higgs", "Higgsstrahlung q q̄ → Z H", "a virtual Z radiates the Higgs (LEP's search, the LHC's H → b b̄ channel)", () -> {
            final FeynDiagram d = d("u u~ > z h");
            v(d, "i1", 0, 1);
            v(d, "i2", 0, -1);
            v(d, "v1", 1.1, 0);
            v(d, "v2", 2.7, 0);
            v(d, "o1", 3.8, 1);
            v(d, "o2", 3.8, -1);
            p(d, "i1", "v1", "u", "q");
            p(d, "i2", "v1", "u~", "\\bar{q}");
            p(d, "v1", "v2", "z", "Z^*");
            p(d, "v2", "o1", "z");
            p(d, "v2", "o2", "h");
            return d;
        });
        t("Higgs", "Vector boson fusion q q → q q H", "two W (or Z) radiated by the quarks fuse into the Higgs; two forward jets", () -> {
            final FeynDiagram d = d("u d > d u h");
            v(d, "i1", 0, 1.4);
            v(d, "v1", 1.5, 1.2);
            v(d, "o1", 4, 1.6);
            v(d, "i2", 0, -1.4);
            v(d, "v2", 1.5, -1.2);
            v(d, "o2", 4, -1.6);
            v(d, "v3", 2.3, 0);
            v(d, "o3", 4, 0);
            p(d, "i1", "v1", "u", "q");
            p(d, "v1", "o1", "d", "q'");
            p(d, "i2", "v2", "d", "q");
            p(d, "v2", "o2", "u", "q'");
            p(d, "v1", "v3", "w+", "W");
            p(d, "v2", "v3", "w-", "W");
            p(d, "v3", "o3", "h");
            return d;
        });
        t("Higgs", "Top tadpole", "a top loop on the Higgs line: the quadratic divergence of the hierarchy problem", () -> {
            final FeynDiagram d = d("");
            v(d, "i", 0, 0);
            v(d, "v", 1.8, 0);
            p(d, "i", "v", "h");
            final Line l = p(d, "v", "v", "t");
            l.bend = 0.6;
            l.loopAngle = 0;
            return d;
        });
        // ---------------------------------------------------------------------------------------------------- flavor
        t("Flavor", "K⁰–K̄⁰ mixing (box)", "two W exchanged between the quark lines, the u, c, t inside: GIM, ε_K, Δm_K", () -> {
            final FeynDiagram d = d("d s~ > s d~");
            v(d, "i1", 0, 1);
            v(d, "v1", 1.2, 1);
            v(d, "v2", 2.8, 1);
            v(d, "o1", 4, 1);
            v(d, "i2", 0, -1);
            v(d, "v4", 1.2, -1);
            v(d, "v3", 2.8, -1);
            v(d, "o2", 4, -1);
            p(d, "i1", "v1", "d");
            p(d, "v1", "v2", "u", "u,c,t");
            p(d, "v2", "o1", "s");
            p(d, "i2", "v4", "s~");
            p(d, "v4", "v3", "u~", "\\bar{u},\\bar{c},\\bar{t}");
            p(d, "v3", "o2", "d~");
            p(d, "v1", "v4", "w-");
            p(d, "v2", "v3", "w+");
            return d;
        });
        t("Flavor", "Penguin b → s γ", "a loop of W and top quarks turns a b into an s, radiating a photon (a flavor-changing neutral current)", () -> {
            final FeynDiagram d = d("b > s a");
            v(d, "i", 0, 0);
            v(d, "v1", 1.0, 0);
            v(d, "v2", 2.0, 0);
            v(d, "v3", 3.0, 0);
            v(d, "o", 4, 0);
            v(d, "q", 2.9, -1.3);
            p(d, "i", "v1", "b");
            p(d, "v1", "v2", "t").labelSide = -1;
            p(d, "v2", "v3", "t").labelSide = -1;
            p(d, "v3", "o", "s");
            final Line w = p(d, "v1", "v3", "w-");
            w.bend = 0.5;
            p(d, "v2", "q", "a");
            return d;
        });
        // ------------------------------------------------------------------------------------------------------ beyond
        t("Beyond", "Neutrinoless double β decay", "two neutrons decay at once and the neutrino is its own antiparticle (Majorana): ΔL = 2", () -> {
            final FeynDiagram d = d("d d > u u e- e-");
            v(d, "i1", 0, 1.6);
            v(d, "v1", 1.3, 1.6);
            v(d, "o1", 4, 1.6);
            v(d, "i2", 0, -1.6);
            v(d, "v2", 1.3, -1.6);
            v(d, "o2", 4, -1.6);
            v(d, "w1", 2.3, 0.75);
            v(d, "w2", 2.3, -0.75);
            v(d, "m", 2.3, 0, "cross");
            v(d, "e1", 4, 0.8);
            v(d, "e2", 4, -0.8);
            p(d, "i1", "v1", "d");
            p(d, "v1", "o1", "u");
            p(d, "i2", "v2", "d");
            p(d, "v2", "o2", "u");
            p(d, "v1", "w1", "w-");
            p(d, "v2", "w2", "w-");
            p(d, "w1", "e1", "e-");
            p(d, "w2", "e2", "e-");
            final Line a = s(d, "w1", "m", Style.MAJORANA, "\\nu_e");
            a.particle = "ve";
            final Line b = s(d, "m", "w2", Style.MAJORANA, "\\nu_e");
            b.particle = "ve";
            return d;
        });
        t("Beyond", "Fermi contact interaction", "the four-fermion vertex of Fermi's theory: the W shrunk to a point (valid far below m_W)", () -> {
            final FeynDiagram d = d("d > u e- ve~");
            v(d, "i", 0, 1);
            v(d, "v", 1.8, 0, "dot");
            v(d, "o1", 3.6, 1);
            v(d, "o2", 3.6, -0.2);
            v(d, "o3", 3.6, -1.2);
            p(d, "i", "v", "d");
            p(d, "v", "o1", "u");
            p(d, "v", "o2", "e-");
            p(d, "v", "o3", "ve~");
            d.vertex("v").label = "G_F";
            return d;
        });
        t("Beyond", "Parton model p p → t t̄", "each proton gives a gluon (its parton distribution); the hard process inside the blob", () -> {
            final FeynDiagram d = d("");
            v(d, "p1", 0, 1.3);
            v(d, "b1", 1.1, 1.3, "blob");
            v(d, "r1", 4.2, 1.9);
            v(d, "p2", 0, -1.3);
            v(d, "b2", 1.1, -1.3, "blob");
            v(d, "r2", 4.2, -1.9);
            v(d, "h", 2.5, 0, "blob");
            v(d, "o1", 4.2, 0.7);
            v(d, "o2", 4.2, -0.7);
            s(d, "p1", "b1", Style.DOUBLE, "p").arrow = 1;
            s(d, "p2", "b2", Style.DOUBLE, "p").arrow = 1;
            s(d, "b1", "r1", Style.PLAIN, "X").bend = -0.08;
            s(d, "b2", "r2", Style.PLAIN, "X").bend = 0.08;
            p(d, "b1", "h", "g");
            p(d, "b2", "h", "g");
            p(d, "h", "o1", "t");
            p(d, "h", "o2", "t~");
            return d;
        });
    }
}
