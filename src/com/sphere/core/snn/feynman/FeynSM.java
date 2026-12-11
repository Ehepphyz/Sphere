package com.sphere.core.snn.feynman;

import com.sphere.core.snn.feynman.FeynDiagram.Style;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Standard Model as the Feynman studio knows it: its particles (named as MadGraph names them: e-, mu+, ve~, u~, g,
 * a, z, w+, h), their quantum numbers, masses and the style their lines are drawn in; its multiparticles (p, j, l+,
 * l-, vl, vl~, q); and its vertices with their couplings and coupling orders (QED, QCD, and HIG for the effective
 * g g H vertex of the heavy-top limit). A vertex is written with all its particles incoming.
 */
public final class FeynSM {

    private FeynSM() {
    }

    /**
     * A particle: its name and its antiparticle's, its label, its charge in thirds of e, the style of its line, its
     * color representation (1, 3, -3, 8), twice its spin, its lepton numbers (e, mu, tau), its baryon number in thirds,
     * its mass in GeV, its PDG code and its kind (lepton, neutrino, quark, gauge, higgs).
     */
    public record Particle(String name, String anti, String tex, int charge3, Style style, int color, int spin2,
                           int le, int lm, int lt, int baryon3, double mass, int pdg, String kind, String title) {
        public boolean isAnti() {
            return pdg < 0;
        }

        public boolean selfConjugate() {
            return name.equals(anti);
        }

        public boolean fermion() {
            return spin2 % 2 == 1;
        }

        public String chargeText() {
            return switch (charge3) {
                case 0 -> "0";
                case 3 -> "+1";
                case -3 -> "−1";
                case 2 -> "+2/3";
                case -2 -> "−2/3";
                case 1 -> "+1/3";
                case -1 -> "−1/3";
                default -> (charge3 > 0 ? "+" : "−") + Math.abs(charge3) + "/3";
            };
        }
    }

    /** A vertex of the model, its particles all incoming. */
    public record Rule(List<String> legs, int qcd, int qed, int hig, String kind, String coupling) {
        public String key() {
            return FeynSM.key(legs);
        }

        public String text() {
            final StringBuilder b = new StringBuilder();
            for (String l : legs) {
                if (!b.isEmpty()) {
                    b.append(' ');
                }
                b.append(particle(l) == null ? l : FeynMarkup.toPlain(particle(l).tex()));
            }
            return b.toString();
        }
    }

    /** A leg that completes a vertex: the particle that must come in, and the vertex. */
    public record Completion(String leg, Rule rule) {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The particles
    // ------------------------------------------------------------------------------------------------------------------

    private static final Map<String, Particle> PARTICLES = new LinkedHashMap<>();
    private static final Map<String, String> ALIASES = new LinkedHashMap<>();
    private static final Map<String, List<String>> MULTI = new LinkedHashMap<>();

    private static void fermion(String name, String anti, String tex, String texAnti, int q3, int color, int le, int lm, int lt,
                                int b3, double mass, int pdg, String kind, String title) {
        PARTICLES.put(name, new Particle(name, anti, tex, q3, Style.FERMION, color, 1, le, lm, lt, b3, mass, pdg, kind, title));
        PARTICLES.put(anti, new Particle(anti, name, texAnti, -q3, Style.FERMION, -color, 1, -le, -lm, -lt, -b3, mass, -pdg, kind,
            "anti" + title));
    }

    private static void boson(String name, String anti, String tex, String texAnti, int q3, Style style, int color, int spin2,
                              double mass, int pdg, String kind, String title) {
        PARTICLES.put(name, new Particle(name, anti, tex, q3, style, color, spin2, 0, 0, 0, 0, mass, pdg, kind, title));
        if (!anti.equals(name)) {
            PARTICLES.put(anti, new Particle(anti, name, texAnti, -q3, style, color, spin2, 0, 0, 0, 0, mass, -pdg, kind, title));
        }
    }

    static {
        fermion("e-", "e+", "e^-", "e^+", -3, 1, 1, 0, 0, 0, 0.000511, 11, "lepton", "electron");
        fermion("mu-", "mu+", "\\mu^-", "\\mu^+", -3, 1, 0, 1, 0, 0, 0.10566, 13, "lepton", "muon");
        fermion("ta-", "ta+", "\\tau^-", "\\tau^+", -3, 1, 0, 0, 1, 0, 1.77686, 15, "lepton", "tau");
        fermion("ve", "ve~", "\\nu_e", "\\bar{\\nu}_e", 0, 1, 1, 0, 0, 0, 0, 12, "neutrino", "electron neutrino");
        fermion("vm", "vm~", "\\nu_\\mu", "\\bar{\\nu}_\\mu", 0, 1, 0, 1, 0, 0, 0, 14, "neutrino", "muon neutrino");
        fermion("vt", "vt~", "\\nu_\\tau", "\\bar{\\nu}_\\tau", 0, 1, 0, 0, 1, 0, 0, 16, "neutrino", "tau neutrino");
        fermion("u", "u~", "u", "\\bar{u}", 2, 3, 0, 0, 0, 1, 0.00216, 2, "quark", "up quark");
        fermion("c", "c~", "c", "\\bar{c}", 2, 3, 0, 0, 0, 1, 1.27, 4, "quark", "charm quark");
        fermion("t", "t~", "t", "\\bar{t}", 2, 3, 0, 0, 0, 1, 172.5, 6, "quark", "top quark");
        fermion("d", "d~", "d", "\\bar{d}", -1, 3, 0, 0, 0, 1, 0.00467, 1, "quark", "down quark");
        fermion("s", "s~", "s", "\\bar{s}", -1, 3, 0, 0, 0, 1, 0.093, 3, "quark", "strange quark");
        fermion("b", "b~", "b", "\\bar{b}", -1, 3, 0, 0, 0, 1, 4.18, 5, "quark", "bottom quark");
        boson("g", "g", "g", "g", 0, Style.GLUON, 8, 2, 0, 21, "gauge", "gluon");
        boson("a", "a", "\\gamma", "\\gamma", 0, Style.PHOTON, 1, 2, 0, 22, "gauge", "photon");
        boson("z", "z", "Z", "Z", 0, Style.BOSON, 1, 2, 91.1876, 23, "gauge", "Z boson");
        boson("w+", "w-", "W^+", "W^-", 3, Style.BOSON, 1, 2, 80.379, 24, "gauge", "W boson");
        boson("h", "h", "H", "H", 0, Style.SCALAR, 1, 0, 125.25, 25, "higgs", "Higgs boson");

        final String[][] aliases = {
            {"e", "e-"}, {"electron", "e-"}, {"e^-", "e-"}, {"positron", "e+"}, {"e^+", "e+"},
            {"mu", "mu-"}, {"muon", "mu-"}, {"μ-", "mu-"}, {"μ+", "mu+"}, {"μ", "mu-"},
            {"tau", "ta-"}, {"ta", "ta-"}, {"tau-", "ta-"}, {"tau+", "ta+"}, {"τ-", "ta-"}, {"τ+", "ta+"}, {"τ", "ta-"},
            {"nue", "ve"}, {"nu_e", "ve"}, {"νe", "ve"}, {"nuebar", "ve~"}, {"nu_e~", "ve~"},
            {"numu", "vm"}, {"nu_mu", "vm"}, {"νμ", "vm"}, {"numubar", "vm~"}, {"nu_mu~", "vm~"},
            {"nutau", "vt"}, {"nu_tau", "vt"}, {"ντ", "vt"}, {"nutaubar", "vt~"}, {"nu_tau~", "vt~"},
            {"gamma", "a"}, {"photon", "a"}, {"γ", "a"}, {"y", "a"},
            {"gluon", "g"}, {"z0", "z"}, {"zboson", "z"}, {"w", "w+"}, {"higgs", "h"}, {"h0", "h"}, {"h1", "h"},
            {"top", "t"}, {"antitop", "t~"}, {"bottom", "b"}, {"charm", "c"}, {"strange", "s"}, {"up", "u"}, {"down", "d"}};
        for (String[] a : aliases) {
            ALIASES.put(a[0], a[1]);
        }
        MULTI.put("p", List.of("g", "u", "c", "d", "s", "u~", "c~", "d~", "s~"));
        MULTI.put("j", List.of("g", "u", "c", "d", "s", "u~", "c~", "d~", "s~"));
        MULTI.put("q", List.of("u", "c", "d", "s"));
        MULTI.put("q~", List.of("u~", "c~", "d~", "s~"));
        MULTI.put("l+", List.of("e+", "mu+"));
        MULTI.put("l-", List.of("e-", "mu-"));
        MULTI.put("vl", List.of("ve", "vm", "vt"));
        MULTI.put("vl~", List.of("ve~", "vm~", "vt~"));
    }

    /** Every particle, antiparticles after their particle. */
    public static List<Particle> particles() {
        return List.copyOf(PARTICLES.values());
    }

    /** The particles named in the order MadGraph lists them, one of each pair (for the studio's menus). */
    public static List<String> names() {
        return List.copyOf(PARTICLES.keySet());
    }

    public static Map<String, List<String>> multiparticles() {
        return Collections.unmodifiableMap(MULTI);
    }

    /** The name of a particle as the table has it (e-, u~, a...), from any of its spellings; null when none. */
    public static String normalize(String token) {
        if (token == null) {
            return null;
        }
        String t = token.trim();
        if (t.isEmpty()) {
            return null;
        }
        if (PARTICLES.containsKey(t)) {
            return t;
        }
        final String low = t.toLowerCase(Locale.ROOT);
        if (PARTICLES.containsKey(low)) {
            return low;
        }
        if (ALIASES.containsKey(t)) {
            return ALIASES.get(t);
        }
        if (ALIASES.containsKey(low)) {
            return ALIASES.get(low);
        }
        // "ubar", "u_bar", "anti-u", "tbar": the antiparticle
        for (String suffix : new String[]{"bar", "_bar", "-bar"}) {
            if (low.endsWith(suffix) && low.length() > suffix.length()) {
                final String base = normalize(low.substring(0, low.length() - suffix.length()));
                if (base != null) {
                    return PARTICLES.get(base).anti();
                }
            }
        }
        if (low.startsWith("anti") && low.length() > 4) {
            final String base = normalize(low.substring(low.startsWith("anti-") ? 5 : 4));
            if (base != null) {
                return PARTICLES.get(base).anti();
            }
        }
        return null;
    }

    public static Particle particle(String name) {
        final String n = normalize(name);
        return n == null ? null : PARTICLES.get(n);
    }

    /** The particle of a PDG code (11 is e-, -11 e+, 21 g, 22 a, 9 a gluon too); null when the model has none. */
    public static Particle byPdg(int pdg) {
        if (pdg == 9) {
            return PARTICLES.get("g");
        }
        for (Particle p : PARTICLES.values()) {
            if (p.pdg() == pdg) {
                return p;
            }
        }
        // a self-conjugate particle has one entry, written with its positive code
        if (pdg < 0) {
            final Particle p = byPdg(-pdg);
            return p != null && p.selfConjugate() ? p : null;
        }
        return null;
    }

    public static String anti(String name) {
        final Particle p = particle(name);
        return p == null ? name : p.anti();
    }

    /** What a word of a process stands for: the particles of a multiparticle, a particle alone, or nothing. */
    public static List<String> expand(String token) {
        final String t = token.trim();
        if (MULTI.containsKey(t)) {
            return MULTI.get(t);
        }
        if (MULTI.containsKey(t.toLowerCase(Locale.ROOT))) {
            return MULTI.get(t.toLowerCase(Locale.ROOT));
        }
        final String n = normalize(t);
        return n == null ? List.of() : List.of(n);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The vertices
    // ------------------------------------------------------------------------------------------------------------------

    /** The model's choices: the CKM matrix in full, Yukawa couplings of the light fermions, the effective g g H vertex. */
    public record Options(boolean ckm, boolean lightYukawa, boolean heft) {
        public static final Options DEFAULT = new Options(false, false, false);
    }

    /** The vertices of the model as the options give them. */
    public static final class Model {
        public final Options options;
        public final List<Rule> rules = new ArrayList<>();
        private final Map<String, Rule> exact = new LinkedHashMap<>();
        private final Map<String, List<Completion>> pairs = new LinkedHashMap<>();
        private final Map<String, List<Completion>> triples = new LinkedHashMap<>();

        Model(Options o) {
            this.options = o;
            final String[] charged = {"e-", "mu-", "ta-", "u", "c", "t", "d", "s", "b"};
            final String[] quarks = {"u", "c", "t", "d", "s", "b"};
            final String[] fermions = {"e-", "mu-", "ta-", "ve", "vm", "vt", "u", "c", "t", "d", "s", "b"};
            for (String f : charged) {
                add(List.of(f, anti(f), "a"), 0, 1, 0, "QED", "−i e Q_f γ^μ");
            }
            for (String q : quarks) {
                add(List.of(q, anti(q), "g"), 1, 0, 0, "QCD", "−i g_s T^a γ^μ");
            }
            for (String f : fermions) {
                add(List.of(f, anti(f), "z"), 0, 1, 0, "Weak neutral current", "−i g/(2 cos θ_W) γ^μ (g_V − g_A γ⁵)");
            }
            final String[] ups = {"u", "c", "t"};
            final String[] downs = {"d", "s", "b"};
            for (int i = 0; i < 3; i++) {
                for (int j = 0; j < 3; j++) {
                    if (i == j || o.ckm()) {
                        final String v = "V_" + "uct".charAt(i) + "dsb".charAt(j);
                        add(List.of(ups[i], anti(downs[j]), "w-"), 0, 1, 0, "Weak charged current", "−i g/(2√2) γ^μ (1 − γ⁵) " + v);
                        add(List.of(anti(ups[i]), downs[j], "w+"), 0, 1, 0, "Weak charged current", "−i g/(2√2) γ^μ (1 − γ⁵) " + v + "*");
                    }
                }
            }
            final String[][] leptons = {{"ve", "e-"}, {"vm", "mu-"}, {"vt", "ta-"}};
            for (String[] l : leptons) {
                add(List.of(l[0], anti(l[1]), "w-"), 0, 1, 0, "Weak charged current", "−i g/(2√2) γ^μ (1 − γ⁵)");
                add(List.of(anti(l[0]), l[1], "w+"), 0, 1, 0, "Weak charged current", "−i g/(2√2) γ^μ (1 − γ⁵)");
            }
            final List<String> yukawa = new ArrayList<>(List.of("t", "b", "ta-"));
            if (o.lightYukawa()) {
                yukawa.addAll(List.of("c", "s", "u", "d", "mu-", "e-"));
            }
            for (String f : yukawa) {
                add(List.of(f, anti(f), "h"), 0, 1, 0, "Yukawa", "−i m_f / v");
            }
            add(List.of("g", "g", "g"), 1, 0, 0, "QCD gauge self-coupling", "g_s f^{abc} [g^{μν}(k−p)^ρ + g^{νρ}(p−q)^μ + g^{ρμ}(q−k)^ν]");
            add(List.of("g", "g", "g", "g"), 2, 0, 0, "QCD gauge self-coupling", "−i g_s² [f^{abe}f^{cde}(g^{μρ}g^{νσ} − g^{μσ}g^{νρ}) + …]");
            add(List.of("w+", "w-", "a"), 0, 1, 0, "Electroweak gauge self-coupling", "i e [g^{μν}(k₊ − k₋)^ρ + cyclic]");
            add(List.of("w+", "w-", "z"), 0, 1, 0, "Electroweak gauge self-coupling", "i g cos θ_W [g^{μν}(k₊ − k₋)^ρ + cyclic]");
            add(List.of("w+", "w-", "a", "a"), 0, 2, 0, "Electroweak quartic coupling", "−i e² (2g^{μν}g^{ρσ} − g^{μρ}g^{νσ} − g^{μσ}g^{νρ})");
            add(List.of("w+", "w-", "a", "z"), 0, 2, 0, "Electroweak quartic coupling", "−i e g cos θ_W (2g^{μν}g^{ρσ} − …)");
            add(List.of("w+", "w-", "z", "z"), 0, 2, 0, "Electroweak quartic coupling", "−i g² cos²θ_W (2g^{μν}g^{ρσ} − …)");
            add(List.of("w+", "w-", "w+", "w-"), 0, 2, 0, "Electroweak quartic coupling", "i g² (2g^{μρ}g^{νσ} − g^{μν}g^{ρσ} − g^{μσ}g^{νρ})");
            add(List.of("h", "w+", "w-"), 0, 1, 0, "Higgs–gauge coupling", "i g m_W g^{μν}");
            add(List.of("h", "z", "z"), 0, 1, 0, "Higgs–gauge coupling", "i g m_Z / cos θ_W g^{μν}");
            add(List.of("h", "h", "w+", "w-"), 0, 2, 0, "Higgs–gauge coupling", "i g²/2 g^{μν}");
            add(List.of("h", "h", "z", "z"), 0, 2, 0, "Higgs–gauge coupling", "i g²/(2 cos²θ_W) g^{μν}");
            add(List.of("h", "h", "h"), 0, 1, 0, "Higgs self-coupling", "−3i m_H² / v");
            add(List.of("h", "h", "h", "h"), 0, 2, 0, "Higgs self-coupling", "−3i m_H² / v²");
            if (o.heft()) {
                add(List.of("g", "g", "h"), 2, 0, 1, "Effective g g H (heavy-top limit)", "i α_s/(3π v) δ^{ab} (k₁·k₂ g^{μν} − k₁^ν k₂^μ)");
                add(List.of("g", "g", "g", "h"), 3, 0, 1, "Effective g g g H (heavy-top limit)", "α_s g_s/(3π v) f^{abc} [...]");
            }
        }

        private void add(List<String> legs, int qcd, int qed, int hig, String kind, String coupling) {
            final Rule r = new Rule(List.copyOf(legs), qcd, qed, hig, kind, coupling);
            if (exact.containsKey(r.key())) {
                return;
            }
            rules.add(r);
            exact.put(r.key(), r);
            final int n = legs.size();
            if (n == 3) {
                for (int i = 0; i < 3; i++) {
                    final List<String> rest = new ArrayList<>(legs);
                    final String leg = rest.remove(i);
                    final String k = key(rest);
                    final List<Completion> list = pairs.computeIfAbsent(k, x -> new ArrayList<>());
                    if (list.stream().noneMatch(c -> c.leg().equals(leg) && c.rule() == r)) {
                        list.add(new Completion(leg, r));
                    }
                }
            } else if (n == 4) {
                for (int i = 0; i < 4; i++) {
                    final List<String> rest = new ArrayList<>(legs);
                    final String leg = rest.remove(i);
                    final String k = key(rest);
                    final List<Completion> list = triples.computeIfAbsent(k, x -> new ArrayList<>());
                    if (list.stream().noneMatch(c -> c.leg().equals(leg) && c.rule() == r)) {
                        list.add(new Completion(leg, r));
                    }
                }
            }
        }

        /** The vertex whose incoming particles these are, or null when the model has none. */
        public Rule vertex(List<String> incoming) {
            final List<String> n = new ArrayList<>();
            for (String s : incoming) {
                final String x = normalize(s);
                if (x == null) {
                    return null;
                }
                n.add(x);
            }
            return exact.get(key(n));
        }

        /** The particles that, coming in with a and b, make a vertex of three. */
        public List<Completion> third(String a, String b) {
            return pairs.getOrDefault(key(List.of(a, b)), List.of());
        }

        /** The particles that, coming in with a, b and c, make a vertex of four. */
        public List<Completion> fourth(String a, String b, String c) {
            return triples.getOrDefault(key(List.of(a, b, c)), List.of());
        }
    }

    private static final Map<Options, Model> MODELS = new ConcurrentHashMap<>();

    public static Model model(Options o) {
        return MODELS.computeIfAbsent(o == null ? Options.DEFAULT : o, Model::new);
    }

    public static Model model() {
        return model(Options.DEFAULT);
    }

    static String key(List<String> legs) {
        final String[] a = legs.toArray(new String[0]);
        Arrays.sort(a);
        return String.join(" ", a);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What a process keeps, and what it needs
    // ------------------------------------------------------------------------------------------------------------------

    /** A finding on a process or a vertex: an error breaks a conservation law, a note says something worth knowing. */
    public record Finding(boolean error, String text) {
    }

    /**
     * The conservation laws a process (its initial and final particles) keeps or breaks: electric charge, baryon
     * number, the three lepton numbers, color (a singlet must be possible), angular momentum (an even number of
     * fermions); and what its kinematics asks (a decay below threshold, the energy a production needs).
     */
    public static List<Finding> check(List<String> initial, List<String> fin) {
        final List<Finding> out = new ArrayList<>();
        final List<Particle> in = new ArrayList<>();
        for (String s : initial) {
            final Particle p = particle(s);
            if (p == null) {
                out.add(new Finding(true, "'" + s + "' is no particle of the Standard Model"));
                return out;
            }
            in.add(p);
        }
        final List<Particle> outP = new ArrayList<>();
        for (String s : fin) {
            final Particle p = particle(s);
            if (p == null) {
                out.add(new Finding(true, "'" + s + "' is no particle of the Standard Model"));
                return out;
            }
            outP.add(p);
        }
        final int[] a = totals(in);
        final int[] b = totals(outP);
        final String[] names = {"electric charge", "baryon number", "electron number L_e", "muon number L_μ", "tau number L_τ"};
        for (int k = 0; k < 5; k++) {
            if (a[k] != b[k]) {
                final String fa = k == 0 || k == 1 ? thirds(a[k]) : Integer.toString(a[k]);
                final String fb = k == 0 || k == 1 ? thirds(b[k]) : Integer.toString(b[k]);
                out.add(new Finding(true, names[k] + " is not conserved (" + fa + " before, " + fb + " after)"));
            }
        }
        int fermions = 0;
        int n3 = 0;
        int n8 = 0;
        final List<Particle> all = new ArrayList<>(in);
        for (Particle p : outP) {
            all.add(particle(p.anti()));          // outgoing = its antiparticle incoming
        }
        for (Particle p : all) {
            if (p.fermion()) {
                fermions++;
            }
            if (p.color() == 3) {
                n3++;
            } else if (p.color() == -3) {
                n3--;
            } else if (p.color() == 8) {
                n8++;
            }
        }
        if (fermions % 2 != 0) {
            out.add(new Finding(true, "an odd number of fermions: angular momentum cannot be conserved"));
        }
        final boolean colored = all.stream().anyMatch(p -> p.color() != 1);
        final long triplets = all.stream().filter(p -> Math.abs(p.color()) == 3).count();
        if (Math.floorMod(n3, 3) != 0 || colored && triplets == 0 && n8 == 1) {
            out.add(new Finding(true, "no color singlet can be made: color is not conserved"));
        }
        if (out.isEmpty()) {
            double mi = 0;
            double mf = 0;
            for (Particle p : in) {
                mi += p.mass();
            }
            for (Particle p : outP) {
                mf += p.mass();
            }
            if (in.size() == 1 && mf > mi + 1e-9) {
                out.add(new Finding(true, String.format(Locale.ROOT, "kinematically forbidden on shell: %s weighs %s, its products %s",
                    in.get(0).title(), gev(mi), gev(mf))));
            } else if (in.size() == 1) {
                out.add(new Finding(false, String.format(Locale.ROOT, "decay: %s available, %s released", gev(mi), gev(mi - mf))));
            } else if (outP.size() == 1) {
                out.add(new Finding(false, String.format(Locale.ROOT, "resonant production: √ŝ = %s exactly", gev(mf))));
            } else if (mf > 0) {
                out.add(new Finding(false, String.format(Locale.ROOT, "threshold: √ŝ ≥ %s", gev(mf))));
            }
        }
        return out;
    }

    private static int[] totals(List<Particle> ps) {
        final int[] t = new int[5];
        for (Particle p : ps) {
            t[0] += p.charge3();
            t[1] += p.baryon3();
            t[2] += p.le();
            t[3] += p.lm();
            t[4] += p.lt();
        }
        return t;
    }

    private static String thirds(int v) {
        if (v % 3 == 0) {
            return Integer.toString(v / 3);
        }
        return v + "/3";
    }

    static String gev(double m) {
        if (m == 0) {
            return "0 GeV";
        }
        if (m < 0.01) {
            return String.format(Locale.ROOT, "%.3g MeV", m * 1000);
        }
        return String.format(Locale.ROOT, m < 10 ? "%.3g GeV" : "%.1f GeV", m);
    }
}
