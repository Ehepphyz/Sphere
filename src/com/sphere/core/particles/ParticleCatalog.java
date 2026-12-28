package com.sphere.core.particles;

import com.sphere.core.particles.Particle.Kind;
import com.sphere.core.particles.Particle.Mode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The particles the reasoner knows: the leptons, the gauge bosons, the Higgs boson and the top quark, and the
 * hadrons whose decays a physicist studies (the light mesons and baryons, the strange, charmed and bottom hadrons,
 * charmonium and bottomonium, the resonances that decay strongly). Each antiparticle is made from its particle.
 *
 * <p>Values are the Particle Data Group's (2024 edition, central values): masses and widths in MeV, lifetimes in
 * seconds, and the leading decay modes with their branching fractions. For a hadron the additive quantum numbers
 * (charge, baryon number, strangeness, charm, bottomness, topness) and the third component of isospin are not
 * typed in: they follow from its net quark content, so that they cannot disagree with it.
 *
 * <p>Names are read as Pythia and MadGraph write them (pi+, K_S0, Lambda_c+, Sigmabar-, nu_ebar, p~), as physics
 * writes them (π⁺, Λ, Ω⁻), by their PDG code (3334), and in a few usual spellings (proton, J/psi, psi(2S)).
 */
public final class ParticleCatalog {

    private ParticleCatalog() {
    }

    private static final List<Particle> ALL = new ArrayList<>();
    private static final Map<String, Particle> EXACT = new HashMap<>();
    private static final Map<String, Set<Particle>> FOLDED = new HashMap<>();
    private static final Map<Integer, Particle> BY_PDG = new HashMap<>();
    private static final List<Spec> SPECS = new ArrayList<>();

    /* ------------------------------------------------------------------ */
    /* Lookups                                                             */
    /* ------------------------------------------------------------------ */

    /** Every particle and antiparticle, particles first in the order of the table. */
    public static List<Particle> all() {
        return Collections.unmodifiableList(ALL);
    }

    /** The particle of that PDG code, or null. */
    public static Particle byPdg(int pdg) {
        return BY_PDG.get(pdg);
    }

    /** The particle of that name, or null. */
    public static Particle lookup(String name) {
        if (name == null) {
            return null;
        }
        final String s = name.strip();
        if (s.isEmpty()) {
            return null;
        }
        final Particle exact = EXACT.get(s);
        if (exact != null) {
            return exact;
        }
        if (s.matches("[+-]?\\d+")) {
            try {
                return BY_PDG.get(Integer.parseInt(s));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        final Set<Particle> folded = FOLDED.get(fold(s));
        return folded != null && folded.size() == 1 ? folded.iterator().next() : null;
    }

    /** The particle of that name; an IllegalArgumentException that says what was meant otherwise. */
    public static Particle find(String name) {
        final Particle p = lookup(name);
        if (p != null) {
            return p;
        }
        final String f = fold(name == null ? "" : name);
        final Set<Particle> folded = FOLDED.get(f);
        final Set<String> close = new LinkedHashSet<>();
        if (folded != null) {
            for (Particle q : folded) {
                close.add(q.name);
            }
        }
        if (!f.isEmpty()) {
            for (Particle q : ALL) {
                if (close.size() >= 8) {
                    break;
                }
                if (fold(q.name).startsWith(f)) {
                    close.add(q.name);
                }
            }
        }
        throw new IllegalArgumentException("no particle '" + name + "'"
            + (close.isEmpty() ? " (':particle list' shows the names)" : ": " + String.join(", ", close) + "?"));
    }

    /** Particles from a list of names separated by spaces or commas. */
    public static List<Particle> list(String names) {
        final List<Particle> out = new ArrayList<>();
        for (String t : names.strip().split("[\\s,]+")) {
            if (!t.isEmpty()) {
                out.add(find(t));
            }
        }
        return out;
    }

    /** The products of a measured mode, as particles (empty for an inclusive mode). */
    public static List<Particle> products(Mode m) {
        final List<Particle> out = new ArrayList<>();
        for (String n : m.products()) {
            out.add(find(n));
        }
        return out;
    }

    static String fold(String s) {
        final StringBuilder b = new StringBuilder();
        for (char c : s.strip().toLowerCase(Locale.ROOT).toCharArray()) {
            if (c != '_' && c != ' ' && c != '(' && c != ')' && c != '\'' && c != '′') {
                b.append(c);
            }
        }
        return b.toString();
    }

    /* ------------------------------------------------------------------ */
    /* The table                                                           */
    /* ------------------------------------------------------------------ */

    static {
        // ---- Leptons
        add(spec("e-", "e⁻", 11, Kind.LEPTON).m(0.51099895000).stable("no lighter charged particle").charge3(-3)
            .leptons(1, 0, 0).jp(1, 1).anti("e+", "e⁺").alias("electron", "e").antiAlias("positron"));
        add(spec("mu-", "μ⁻", 13, Kind.LEPTON).m(105.6583755).tau(2.1969811e-6).charge3(-3).leptons(0, 1, 0).jp(1, 1)
            .anti("mu+", "μ⁺").alias("muon", "mu").antiAlias("antimuon")
            .mode(1.0, "e- nu_ebar nu_mu"));
        add(spec("tau-", "τ⁻", 15, Kind.LEPTON).m(1776.93).tau(2.903e-13).charge3(-3).leptons(0, 0, 1).jp(1, 1)
            .anti("tau+", "τ⁺").alias("tau")
            .mode(0.1782, "e- nu_ebar nu_tau").mode(0.1739, "mu- nu_mubar nu_tau").mode(0.1082, "pi- nu_tau")
            .mode(0.2549, "pi- pi0 nu_tau").mode(0.0926, "pi- pi0 pi0 nu_tau").mode(0.0899, "pi- pi+ pi- nu_tau")
            .mode(0.00696, "K- nu_tau"));
        add(spec("nu_e", "νₑ", 12, Kind.NEUTRINO).m(0).stable("no lighter fermion").leptons(1, 0, 0).jp(1, 1)
            .anti("nu_ebar", "ν̄ₑ").alias("nue", "ve").antiAlias("ve~", "nu_e~", "anti-nu_e"));
        add(spec("nu_mu", "ν_μ", 14, Kind.NEUTRINO).m(0).stable("no lighter fermion").leptons(0, 1, 0).jp(1, 1)
            .anti("nu_mubar", "ν̄_μ").alias("numu", "vm").antiAlias("vm~", "nu_mu~", "anti-nu_mu"));
        add(spec("nu_tau", "ν_τ", 16, Kind.NEUTRINO).m(0).stable("no lighter fermion").leptons(0, 0, 1).jp(1, 1)
            .anti("nu_taubar", "ν̄_τ").alias("nutau", "vt").antiAlias("vt~", "nu_tau~", "anti-nu_tau"));

        // ---- Gauge bosons, the Higgs boson, the top quark
        add(spec("gamma", "γ", 22, Kind.GAUGE).m(0).stable("massless").jpc(2, -1, -1).self().alias("photon", "a"));
        add(spec("W+", "W⁺", 24, Kind.GAUGE).m(80369.2).w(2085).charge3(3).jpc(2, 0, 0).anti("W-", "W⁻")
            .mode(0.1071, "e+ nu_e").mode(0.1063, "mu+ nu_mu").mode(0.1138, "tau+ nu_tau")
            .incl(0.6741, "hadrons (u d̄, c s̄)"));
        add(spec("Z0", "Z⁰", 23, Kind.GAUGE).m(91187.6).w(2495.5).jpc(2, 0, 0).self().alias("Z", "z")
            .mode(0.033632, "e+ e-").mode(0.033662, "mu+ mu-").mode(0.033696, "tau+ tau-")
            .incl(0.20000, "invisible (ν ν̄)").incl(0.69911, "hadrons (q q̄)"));
        add(spec("H", "H", 25, Kind.HIGGS).m(125200).w(3.7).jpc(0, 1, 1).self().alias("h", "H0", "higgs")
            .incl(0.582, "b b̄").incl(0.214, "W W*").incl(0.082, "g g").incl(0.0627, "τ⁺ τ⁻").incl(0.0289, "c c̄")
            .incl(0.0262, "Z Z*").incl(0.00227, "γ γ").incl(0.00153, "Z γ").incl(2.18e-4, "μ⁺ μ⁻"));
        add(spec("t", "t", 6, Kind.QUARK).m(172570).w(1420).q("t", "t").iso(0).jp(1, 1).alias("top")
            .antiAlias("t~", "antitop").incl(0.998, "W⁺ b"));

        // ---- Light mesons
        add(meson("pi+", "π⁺", 211).m(139.57039).tau(2.6033e-8).q("ud~", null).iso(2).jpc(0, -1, 0).g(-1)
            .anti("pi-", "π⁻").alias("pion+").mode(0.9998770, "mu+ nu_mu").mode(1.230e-4, "e+ nu_e"));
        add(meson("pi0", "π⁰", 111).m(134.9768).tau(8.43e-17).mixed("(uū − dd̄)/√2").iso(2).jpc(0, -1, 1).g(-1).self()
            .alias("pion0").mode(0.98823, "gamma gamma").mode(0.01174, "e+ e- gamma"));
        add(meson("eta", "η", 221).m(547.862).w(1.31e-3).mixed("(uū + dd̄ − 2ss̄)/√6, mostly").partial('s').iso(0)
            .jpc(0, -1, 1).g(1).self().mode(0.3936, "gamma gamma").mode(0.3257, "pi0 pi0 pi0")
            .mode(0.2292, "pi+ pi- pi0").mode(0.0422, "pi+ pi- gamma"));
        add(meson("eta'", "η′", 331).m(957.78).w(0.188).mixed("(uū + dd̄ + ss̄)/√3, mostly").partial('s').iso(0)
            .jpc(0, -1, 1).g(1).self().alias("etaprime", "eta_prime", "eta(958)", "etap")
            .mode(0.425, "pi+ pi- eta").mode(0.295, "rho0 gamma").mode(0.224, "pi0 pi0 eta")
            .mode(0.0252, "omega gamma").mode(0.02307, "gamma gamma"));
        add(meson("rho+", "ρ⁺", 213).m(775.26).w(149.1).q("ud~", null).iso(2).jpc(2, -1, 0).g(1).anti("rho-", "ρ⁻")
            .alias("rho(770)+").mode(1.0, "pi+ pi0"));
        add(meson("rho0", "ρ⁰", 113).m(775.26).w(149.1).mixed("(uū − dd̄)/√2").iso(2).jpc(2, -1, -1).g(1).self()
            .alias("rho(770)0").mode(1.0, "pi+ pi-"));
        add(meson("omega", "ω", 223).m(782.66).w(8.68).mixed("(uū + dd̄)/√2").iso(0).jpc(2, -1, -1).g(-1).self()
            .alias("omega(782)").mode(0.892, "pi+ pi- pi0").mode(0.0835, "pi0 gamma").mode(0.0153, "pi+ pi-"));
        add(meson("phi", "φ", 333).m(1019.461).w(4.249).mixed("ss̄").hidden('s').iso(0).jpc(2, -1, -1).g(-1).self()
            .alias("phi(1020)").mode(0.491, "K+ K-").mode(0.339, "K_L0 K_S0").mode(0.154, "pi+ pi- pi0")
            .mode(0.01303, "eta gamma"));
        add(meson("K+", "K⁺", 321).m(493.677).tau(1.2380e-8).q("us~", null).iso(1).jpc(0, -1, 0).anti("K-", "K⁻")
            .alias("kaon+").mode(0.6356, "mu+ nu_mu").mode(0.2067, "pi+ pi0").mode(0.05583, "pi+ pi+ pi-")
            .mode(0.0507, "pi0 e+ nu_e").mode(0.03352, "pi0 mu+ nu_mu").mode(0.01760, "pi+ pi0 pi0"));
        add(meson("K0", "K⁰", 311).m(497.611).unknown("a flavor state: it lives and decays as K⁰S and K⁰L", true)
            .q("ds~", null).iso(1).jpc(0, -1, 0).anti("Kbar0", "K̄⁰").antiAlias("K0bar", "K~0", "anti-K0"));
        add(meson("K_S0", "K⁰S", 310).m(497.611).tau(8.954e-11).mixed("(ds̄ − sd̄)/√2").iso(1).jpc(0, -1, 0).cp(1)
            .self().alias("KS", "K0S", "K_S", "KS0", "K0_S", "Kshort").mode(0.6920, "pi+ pi-").mode(0.3069, "pi0 pi0"));
        add(meson("K_L0", "K⁰L", 130).m(497.611).tau(5.116e-8).mixed("(ds̄ + sd̄)/√2").iso(1).jpc(0, -1, 0).cp(-1)
            .self().alias("KL", "K0L", "K_L", "KL0", "K0_L", "Klong")
            .mode(0.20275, "pi- e+ nu_e").mode(0.20275, "pi+ e- nu_ebar").mode(0.1352, "pi- mu+ nu_mu")
            .mode(0.1352, "pi+ mu- nu_mubar").mode(0.1952, "pi0 pi0 pi0").mode(0.1254, "pi+ pi- pi0"));
        add(meson("K*+", "K*⁺", 323).m(891.67).w(51.4).q("us~", null).iso(1).jpc(2, -1, 0).anti("K*-", "K*⁻")
            .alias("K*(892)+").mode(0.6667, "K0 pi+").mode(0.3333, "K+ pi0"));
        add(meson("K*0", "K*⁰", 313).m(895.55).w(47.3).q("ds~", null).iso(1).jpc(2, -1, 0).anti("K*bar0", "K̄*⁰")
            .alias("K*(892)0").antiAlias("K*0bar").mode(0.6667, "K+ pi-").mode(0.3333, "K0 pi0"));

        // ---- Charmed mesons
        add(meson("D+", "D⁺", 411).m(1869.66).tau(1.033e-12).q("cd~", null).iso(1).jpc(0, -1, 0).anti("D-", "D⁻")
            .mode(0.0938, "K- pi+ pi+").mode(0.0312, "Kbar0 pi+").mode(0.0872, "Kbar0 e+ nu_e")
            .mode(0.001247, "pi+ pi0"));
        add(meson("D0", "D⁰", 421).m(1864.84).tau(4.103e-13).q("cu~", null).iso(1).jpc(0, -1, 0).anti("Dbar0", "D̄⁰")
            .antiAlias("D0bar", "D~0", "anti-D0").mode(0.03947, "K- pi+").mode(0.144, "K- pi+ pi0")
            .mode(0.03549, "K- e+ nu_e").mode(0.001454, "pi+ pi-").mode(0.00408, "K+ K-").mode(1.364e-4, "K+ pi-"));
        add(meson("D_s+", "Ds⁺", 431).m(1968.35).tau(5.04e-13).q("cs~", null).iso(0).jpc(0, -1, 0).anti("D_s-", "Ds⁻")
            .alias("Ds+").antiAlias("Ds-").mode(0.0536, "tau+ nu_tau").mode(0.00543, "mu+ nu_mu")
            .mode(0.045, "phi pi+").mode(0.0292, "K+ Kbar0").mode(0.0168, "eta pi+"));
        add(meson("D*+", "D*⁺", 413).m(2010.26).w(0.0834).q("cd~", null).iso(1).jpc(2, -1, 0).anti("D*-", "D*⁻")
            .alias("D*(2010)+").mode(0.677, "D0 pi+").mode(0.307, "D+ pi0").mode(0.016, "D+ gamma"));
        add(meson("D*0", "D*⁰", 423).m(2006.85).unknown("< 2.1 MeV", true).q("cu~", null).iso(1).jpc(2, -1, 0)
            .anti("D*bar0", "D̄*⁰").alias("D*(2007)0").mode(0.647, "D0 pi0").mode(0.353, "D0 gamma"));
        add(meson("D_s*+", "Ds*⁺", 433).m(2112.2).unknown("< 1.9 MeV", true).q("cs~", null).iso(0).jpc(2, -1, 0)
            .anti("D_s*-", "Ds*⁻").alias("Ds*+").antiAlias("Ds*-").mode(0.935, "D_s+ gamma").mode(0.058, "D_s+ pi0"));

        // ---- Charmonium
        add(meson("eta_c", "ηc", 441).m(2984.1).w(30.5).mixed("cc̄").hidden('c').iso(0).jpc(0, -1, 1).g(1).self()
            .alias("etac", "eta_c(1S)").incl(0.9998, "hadrons, through two gluons").mode(1.68e-4, "gamma gamma"));
        add(meson("J/psi", "J/ψ", 443).m(3096.900).w(0.0926).mixed("cc̄").hidden('c').iso(0).jpc(2, -1, -1).g(-1)
            .self().alias("Jpsi", "J/psi(1S)", "psi(1S)").incl(0.877, "hadrons, through three gluons")
            .mode(0.05971, "e+ e-").mode(0.05961, "mu+ mu-").mode(0.0056, "rho0 pi0").mode(0.0056, "rho+ pi-")
            .mode(0.0056, "rho- pi+").mode(0.0141, "eta_c gamma"));
        add(meson("chi_c0", "χc0", 10441).m(3414.71).w(10.7).mixed("cc̄").hidden('c').iso(0).jpc(0, 1, 1).g(1).self()
            .alias("chi_c0(1P)").incl(0.979, "hadrons, through two gluons").mode(0.0141, "J/psi gamma")
            .mode(0.00567, "pi+ pi-"));
        add(meson("chi_c1", "χc1", 20443).m(3510.67).w(0.84).mixed("cc̄").hidden('c').iso(0).jpc(2, 1, 1).g(1).self()
            .alias("chi_c1(1P)").incl(0.657, "hadrons, through gluons").mode(0.343, "J/psi gamma"));
        add(meson("h_c", "hc", 10443).m(3525.37).w(0.78).mixed("cc̄").hidden('c').iso(0).jpc(2, 1, -1).g(-1).self()
            .alias("h_c(1P)").incl(0.40, "hadrons, through gluons").mode(0.60, "eta_c gamma"));
        add(meson("chi_c2", "χc2", 445).m(3556.17).w(1.97).mixed("cc̄").hidden('c').iso(0).jpc(4, 1, 1).g(1).self()
            .alias("chi_c2(1P)").incl(0.81, "hadrons, through gluons").mode(0.190, "J/psi gamma"));
        add(meson("psi(2S)", "ψ(2S)", 100443).m(3686.097).w(0.293).mixed("cc̄").hidden('c').iso(0).jpc(2, -1, -1)
            .g(-1).self().alias("psi'", "psiprime", "psi(3686)").mode(0.3468, "J/psi pi+ pi-")
            .mode(0.1824, "J/psi pi0 pi0").mode(0.0977, "chi_c0 gamma").mode(0.0975, "chi_c1 gamma")
            .mode(0.0936, "chi_c2 gamma").mode(0.0337, "J/psi eta").mode(0.00793, "e+ e-").mode(1.268e-3, "J/psi pi0"));
        add(meson("psi(3770)", "ψ(3770)", 30443).m(3773.7).w(27.2).mixed("cc̄").hidden('c').iso(0).jpc(2, -1, -1)
            .g(-1).self().mode(0.52, "D0 Dbar0").mode(0.41, "D+ D-"));

        // ---- Bottom mesons
        add(meson("B+", "B⁺", 521).m(5279.41).tau(1.638e-12).q("ub~", null).iso(1).jpc(0, -1, 0).anti("B-", "B⁻")
            .mode(0.0558, "D*bar0 e+ nu_e").mode(0.0230, "Dbar0 e+ nu_e").mode(0.00461, "Dbar0 pi+")
            .mode(1.020e-3, "J/psi K+"));
        add(meson("B0", "B⁰", 511).m(5279.72).tau(1.517e-12).q("db~", null).iso(1).jpc(0, -1, 0).anti("Bbar0", "B̄⁰")
            .antiAlias("B0bar", "B~0", "anti-B0").mode(0.0497, "D*- e+ nu_e").mode(0.00251, "D- pi+")
            .mode(8.68e-4, "J/psi K0").mode(1.96e-5, "K+ pi-"));
        add(meson("B_s0", "Bs⁰", 531).m(5366.93).tau(1.520e-12).q("sb~", null).iso(0).jpc(0, -1, 0)
            .anti("B_sbar0", "B̄s⁰").alias("Bs0", "Bs").antiAlias("Bsbar0", "Bs0bar", "anti-Bs0")
            .mode(0.00298, "D_s- pi+").mode(1.04e-3, "J/psi phi").mode(3.01e-9, "mu+ mu-"));
        add(meson("B_c+", "Bc⁺", 541).m(6274.47).tau(5.10e-13).q("cb~", null).iso(0).jpc(0, -1, 0).anti("B_c-", "Bc⁻")
            .alias("Bc+").antiAlias("Bc-"));
        add(meson("B*+", "B*⁺", 523).m(5324.75).unknown("not measured: only B γ is open", true).q("ub~", null).iso(1)
            .jpc(2, -1, 0).anti("B*-", "B*⁻").mode(1.0, "B+ gamma"));
        add(meson("B*0", "B*⁰", 513).m(5324.75).unknown("not measured: only B γ is open", true).q("db~", null).iso(1)
            .jpc(2, -1, 0).anti("B*bar0", "B̄*⁰").mode(1.0, "B0 gamma"));

        // ---- Bottomonium
        add(meson("eta_b", "ηb", 551).m(9398.7).w(10).mixed("bb̄").hidden('b').iso(0).jpc(0, -1, 1).g(1).self()
            .alias("etab", "eta_b(1S)").incl(1.0, "hadrons, through two gluons"));
        add(meson("Upsilon(1S)", "Υ(1S)", 553).m(9460.40).w(0.05402).mixed("bb̄").hidden('b').iso(0).jpc(2, -1, -1)
            .g(-1).self().alias("Upsilon", "Y(1S)", "Υ").incl(0.817, "hadrons, through three gluons")
            .mode(0.0248, "mu+ mu-").mode(0.0238, "e+ e-").mode(0.0260, "tau+ tau-"));
        add(meson("chi_b0(1P)", "χb0(1P)", 10551).m(9859.44).unknown("not measured", true).mixed("bb̄").hidden('b')
            .iso(0).jpc(0, 1, 1).g(1).self().alias("chi_b0").incl(0.98, "hadrons, through gluons")
            .mode(0.0194, "Upsilon(1S) gamma"));
        add(meson("chi_b1(1P)", "χb1(1P)", 20553).m(9892.78).unknown("not measured", true).mixed("bb̄").hidden('b')
            .iso(0).jpc(2, 1, 1).g(1).self().alias("chi_b1").incl(0.648, "hadrons, through gluons")
            .mode(0.352, "Upsilon(1S) gamma"));
        add(meson("chi_b2(1P)", "χb2(1P)", 555).m(9912.21).unknown("not measured", true).mixed("bb̄").hidden('b')
            .iso(0).jpc(4, 1, 1).g(1).self().alias("chi_b2").incl(0.82, "hadrons, through gluons")
            .mode(0.180, "Upsilon(1S) gamma"));
        add(meson("Upsilon(2S)", "Υ(2S)", 100553).m(10023.4).w(0.03198).mixed("bb̄").hidden('b').iso(0)
            .jpc(2, -1, -1).g(-1).self().alias("Y(2S)").mode(0.1785, "Upsilon(1S) pi+ pi-")
            .mode(0.086, "Upsilon(1S) pi0 pi0").mode(0.0193, "mu+ mu-"));
        add(meson("Upsilon(3S)", "Υ(3S)", 200553).m(10355.1).w(0.02032).mixed("bb̄").hidden('b').iso(0)
            .jpc(2, -1, -1).g(-1).self().alias("Y(3S)").mode(0.0437, "Upsilon(1S) pi+ pi-").mode(0.0218, "mu+ mu-"));
        add(meson("Upsilon(4S)", "Υ(4S)", 300553).m(10579.4).w(20.5).mixed("bb̄").hidden('b').iso(0)
            .jpc(2, -1, -1).g(-1).self().alias("Y(4S)").mode(0.514, "B+ B-").mode(0.486, "B0 Bbar0"));

        // ---- Baryons: the octet, the decuplet, two Λ resonances
        add(baryon("p", "p", 2212).m(938.27208816).stable("the lightest baryon: τ > 10³⁴ years").q("uud", null).iso(1)
            .jp(1, 1).alias("proton", "p+").antiAlias("antiproton", "p~", "pbar-"));
        add(baryon("n", "n", 2112).m(939.56542052).tau(878.4).q("udd", null).iso(1).jp(1, 1).alias("neutron", "n0")
            .antiAlias("antineutron", "n~", "nbar0").mode(1.0, "p e- nu_ebar"));
        add(baryon("Lambda", "Λ", 3122).m(1115.683).tau(2.617e-10).q("uds", null).iso(0).jp(1, 1).alias("Lambda0")
            .antiAlias("Lambdabar0").mode(0.641, "p pi-").mode(0.359, "n pi0"));
        add(baryon("Sigma+", "Σ⁺", 3222).m(1189.37).tau(8.018e-11).q("uus", null).iso(2).jp(1, 1)
            .mode(0.5157, "p pi0").mode(0.4831, "n pi+"));
        add(baryon("Sigma0", "Σ⁰", 3212).m(1192.642).tau(7.4e-20).q("uds", null).iso(2).jp(1, 1)
            .mode(1.0, "Lambda gamma"));
        add(baryon("Sigma-", "Σ⁻", 3112).m(1197.449).tau(1.479e-10).q("dds", null).iso(2).jp(1, 1)
            .mode(0.99848, "n pi-"));
        add(baryon("Xi0", "Ξ⁰", 3322).m(1314.86).tau(2.90e-10).q("uss", null).iso(1).jp(1, 1)
            .mode(0.99524, "Lambda pi0"));
        add(baryon("Xi-", "Ξ⁻", 3312).m(1321.71).tau(1.639e-10).q("dss", null).iso(1).jp(1, 1)
            .mode(0.99887, "Lambda pi-"));
        add(baryon("Omega-", "Ω⁻", 3334).m(1672.45).tau(8.21e-11).q("sss", null).iso(0).jp(3, 1).alias("Omega")
            .mode(0.678, "Lambda K-").mode(0.236, "Xi0 pi-").mode(0.086, "Xi- pi0"));
        add(baryon("Delta++", "Δ⁺⁺", 2224).m(1232).w(117).q("uuu", null).iso(3).jp(3, 1).mode(0.994, "p pi+"));
        add(baryon("Delta+", "Δ⁺", 2214).m(1232).w(117).q("uud", null).iso(3).jp(3, 1)
            .mode(0.6627, "p pi0").mode(0.3313, "n pi+").mode(0.0060, "p gamma"));
        add(baryon("Delta0", "Δ⁰", 2114).m(1232).w(117).q("udd", null).iso(3).jp(3, 1)
            .mode(0.6627, "n pi0").mode(0.3313, "p pi-").mode(0.0060, "n gamma"));
        add(baryon("Delta-", "Δ⁻", 1114).m(1232).w(117).q("ddd", null).iso(3).jp(3, 1).mode(0.994, "n pi-"));
        add(baryon("Sigma*+", "Σ*⁺", 3224).m(1382.83).w(36.2).q("uus", null).iso(2).jp(3, 1).alias("Sigma(1385)+")
            .mode(0.870, "Lambda pi+").mode(0.0585, "Sigma+ pi0").mode(0.0585, "Sigma0 pi+"));
        add(baryon("Sigma*0", "Σ*⁰", 3214).m(1383.7).w(36).q("uds", null).iso(2).jp(3, 1).alias("Sigma(1385)0")
            .mode(0.870, "Lambda pi0").mode(0.0585, "Sigma+ pi-").mode(0.0585, "Sigma- pi+"));
        add(baryon("Sigma*-", "Σ*⁻", 3114).m(1387.2).w(39.4).q("dds", null).iso(2).jp(3, 1).alias("Sigma(1385)-")
            .mode(0.870, "Lambda pi-").mode(0.0585, "Sigma0 pi-").mode(0.0585, "Sigma- pi0"));
        add(baryon("Xi*0", "Ξ*⁰", 3324).m(1531.80).w(9.1).q("uss", null).iso(1).jp(3, 1).alias("Xi(1530)0")
            .mode(0.6667, "Xi- pi+").mode(0.3333, "Xi0 pi0"));
        add(baryon("Xi*-", "Ξ*⁻", 3314).m(1535.0).w(9.9).q("dss", null).iso(1).jp(3, 1).alias("Xi(1530)-")
            .mode(0.6667, "Xi0 pi-").mode(0.3333, "Xi- pi0"));
        add(baryon("Lambda(1405)", "Λ(1405)", 13122).m(1405.1).w(50.5).q("uds", null).iso(0).jp(1, -1)
            .mode(0.3333, "Sigma+ pi-").mode(0.3333, "Sigma0 pi0").mode(0.3333, "Sigma- pi+"));
        add(baryon("Lambda(1520)", "Λ(1520)", 3124).m(1519.0).w(15.7).q("uds", null).iso(0).jp(3, -1)
            .mode(0.225, "p K-").mode(0.225, "n Kbar0").mode(0.14, "Sigma+ pi-").mode(0.14, "Sigma0 pi0")
            .mode(0.14, "Sigma- pi+").mode(0.067, "Lambda pi+ pi-").mode(0.033, "Lambda pi0 pi0"));

        // ---- Charmed baryons
        add(baryon("Lambda_c+", "Λc⁺", 4122).m(2286.46).tau(2.026e-13).q("udc", null).iso(0).jp(1, 1)
            .alias("Lambdac+", "Lc+").mode(0.0626, "p K- pi+").mode(0.0318, "p Kbar0").mode(0.0129, "Lambda pi+")
            .mode(0.0356, "Lambda e+ nu_e"));
        add(baryon("Sigma_c++", "Σc⁺⁺", 4222).m(2453.97).w(1.89).q("uuc", null).iso(2).jp(1, 1)
            .mode(1.0, "Lambda_c+ pi+"));
        add(baryon("Sigma_c+", "Σc⁺", 4212).m(2452.65).unknown("< 4.6 MeV", false).q("udc", null).iso(2).jp(1, 1)
            .mode(1.0, "Lambda_c+ pi0"));
        add(baryon("Sigma_c0", "Σc⁰", 4112).m(2453.75).w(1.83).q("ddc", null).iso(2).jp(1, 1)
            .mode(1.0, "Lambda_c+ pi-"));
        add(baryon("Xi_c+", "Ξc⁺", 4232).m(2467.71).tau(4.53e-13).q("usc", null).iso(1).jp(1, 1));
        add(baryon("Xi_c0", "Ξc⁰", 4132).m(2470.44).tau(1.505e-13).q("dsc", null).iso(1).jp(1, 1));
        add(baryon("Omega_c0", "Ωc⁰", 4332).m(2695.2).tau(2.73e-13).q("ssc", null).iso(0).jp(1, 1));
        add(baryon("Xi_cc++", "Ξcc⁺⁺", 4422).m(3621.6).tau(2.56e-13).q("ucc", null).iso(1).jp(1, 1));

        // ---- Bottom baryons
        add(baryon("Lambda_b0", "Λb⁰", 5122).m(5619.60).tau(1.471e-12).q("udb", null).iso(0).jp(1, 1)
            .alias("Lambda_b", "Lambdab0").mode(0.0049, "Lambda_c+ pi-"));
        add(baryon("Xi_b0", "Ξb⁰", 5232).m(5791.9).tau(1.480e-12).q("usb", null).iso(1).jp(1, 1));
        add(baryon("Xi_b-", "Ξb⁻", 5132).m(5797.0).tau(1.572e-12).q("dsb", null).iso(1).jp(1, 1));
        add(baryon("Omega_b-", "Ωb⁻", 5332).m(6045.2).tau(1.64e-12).q("ssb", null).iso(0).jp(1, 1));

        build();
    }

    /* ------------------------------------------------------------------ */
    /* Building                                                            */
    /* ------------------------------------------------------------------ */

    private static void add(Spec s) {
        SPECS.add(s);
    }

    private static Spec spec(String name, String display, int pdg, Kind kind) {
        final Spec s = new Spec();
        s.name = name;
        s.display = display;
        s.pdg = pdg;
        s.kind = kind;
        return s;
    }

    private static Spec meson(String name, String display, int pdg) {
        return spec(name, display, pdg, Kind.MESON);
    }

    private static Spec baryon(String name, String display, int pdg) {
        return spec(name, display, pdg, Kind.BARYON);
    }

    /** What a line of the table says, before the particle and its antiparticle are made from it. */
    private static final class Spec {
        String name;
        String display;
        int pdg;
        Kind kind;
        double mass;
        double width = Double.NaN;
        double lifetime = Double.NaN;
        String widthNote;
        boolean narrow;
        final int[] net = new int[6];
        String quarkText;
        int charge3;
        int le;
        int lmu;
        int ltau;
        int twoI = -1;
        int twoJ;
        int parity;
        int cParity;
        int gParity;
        int cp;
        char hidden;
        char partial;
        boolean self;
        String antiName;
        String antiDisplay;
        final List<String> aliases = new ArrayList<>();
        final List<String> antiAliases = new ArrayList<>();
        final List<Mode> modes = new ArrayList<>();

        Spec m(double mev) {
            mass = mev;
            return this;
        }

        Spec w(double mev) {
            width = mev;
            lifetime = Particle.HBAR / mev;
            return this;
        }

        Spec tau(double seconds) {
            lifetime = seconds;
            width = Particle.HBAR / seconds;
            return this;
        }

        Spec stable(String note) {
            lifetime = Double.POSITIVE_INFINITY;
            width = 0;
            widthNote = "stable: " + note;
            return this;
        }

        Spec unknown(String note, boolean narrowState) {
            widthNote = note;
            narrow = narrowState;
            return this;
        }

        /** Net quark content: letters d u s c b t, a quark followed by ~ is an antiquark ("ud~" is π⁺). */
        Spec q(String content, String text) {
            final StringBuilder shown = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                final char c = content.charAt(i);
                if (c == ' ') {
                    continue;
                }
                final int k = Particle.QUARKS.indexOf(c);
                if (k < 0) {
                    throw new IllegalStateException("quark content of " + name + ": '" + c + "'");
                }
                final boolean bar = i + 1 < content.length() && content.charAt(i + 1) == '~';
                net[k] += bar ? -1 : 1;
                shown.append(c);
                if (bar) {
                    shown.append('\u0304');
                    i++;
                }
            }
            quarkText = text != null ? text : shown.toString();
            return this;
        }

        Spec mixed(String text) {
            quarkText = text;
            return this;
        }

        Spec charge3(int v) {
            charge3 = v;
            return this;
        }

        Spec leptons(int e, int mu, int tau) {
            le = e;
            lmu = mu;
            ltau = tau;
            return this;
        }

        Spec iso(int twoIsospin) {
            twoI = twoIsospin;
            return this;
        }

        Spec jp(int twoSpin, int p) {
            twoJ = twoSpin;
            parity = p;
            return this;
        }

        Spec jpc(int twoSpin, int p, int c) {
            twoJ = twoSpin;
            parity = p;
            cParity = c;
            return this;
        }

        Spec g(int v) {
            gParity = v;
            return this;
        }

        Spec cp(int v) {
            cp = v;
            return this;
        }

        Spec hidden(char flavor) {
            hidden = flavor;
            return this;
        }

        Spec partial(char flavor) {
            partial = flavor;
            return this;
        }

        Spec self() {
            self = true;
            return this;
        }

        Spec anti(String n, String d) {
            antiName = n;
            antiDisplay = d;
            return this;
        }

        Spec alias(String... a) {
            aliases.addAll(Arrays.asList(a));
            return this;
        }

        Spec antiAlias(String... a) {
            antiAliases.addAll(Arrays.asList(a));
            return this;
        }

        Spec mode(double fraction, String products) {
            modes.add(new Mode(fraction, List.of(products.strip().split("\\s+")), null, null));
            return this;
        }

        Spec incl(double fraction, String text) {
            modes.add(new Mode(fraction, List.of(), text, null));
            return this;
        }

        int[] ledger() {
            final int[] l = new int[Particle.LEDGER];
            if (kind.hadronic()) {
                l[Particle.Q3] = 2 * (net[Particle.QU] + net[Particle.QC] + net[Particle.QT])
                    - (net[Particle.QD] + net[Particle.QS] + net[Particle.QB]);
                int b = 0;
                for (int v : net) {
                    b += v;
                }
                l[Particle.B3] = b;
                l[Particle.S] = -net[Particle.QS];
                l[Particle.C] = net[Particle.QC];
                l[Particle.BOT] = -net[Particle.QB];
                l[Particle.TOP] = net[Particle.QT];
            } else {
                l[Particle.Q3] = charge3;
                l[Particle.LE] = le;
                l[Particle.LMU] = lmu;
                l[Particle.LTAU] = ltau;
            }
            return l;
        }
    }

    private static void build() {
        final List<Particle> antis = new ArrayList<>();
        final Map<Particle, Spec> specOf = new LinkedHashMap<>();
        for (Spec s : SPECS) {
            final List<String> names = new ArrayList<>(s.aliases);
            final Particle p = new Particle(s.name, s.display, s.pdg, s.kind, s.mass, s.width, s.lifetime, s.widthNote,
                s.ledger(), s.net.clone(), s.twoI, s.twoJ, s.parity, s.self ? s.cParity : 0, s.gParity, s.cp,
                s.quarkText, s.hidden, s.partial, s.narrow, names);
            p.modes = List.copyOf(s.modes);
            ALL.add(p);
            specOf.put(p, s);
            if (s.self) {
                p.anti = p;
                continue;
            }
            final String an = s.antiName != null ? s.antiName : antiName(s.name);
            final boolean barred = s.antiName == null || s.kind == Kind.NEUTRINO || s.kind == Kind.BARYON
                || s.kind == Kind.QUARK || s.ledger()[Particle.Q3] == 0;
            final String ad = s.antiDisplay != null ? s.antiDisplay : barred ? bar(s.display) : flip(s.display);
            final List<String> anames = new ArrayList<>(s.antiAliases);
            anames.add("anti-" + s.name);
            anames.add("anti" + s.name);
            anames.add(s.name + "bar");
            anames.add(tilde(s.name));
            final int[] al = s.ledger();
            for (int i = 0; i < al.length; i++) {
                al[i] = -al[i];
            }
            final int[] an6 = s.net.clone();
            for (int i = 0; i < an6.length; i++) {
                an6[i] = -an6[i];
            }
            final int ap = (s.twoJ % 2 == 1) ? -s.parity : s.parity;
            final Particle a = new Particle(an, ad, -s.pdg, s.kind, s.mass, s.width, s.lifetime, s.widthNote, al, an6,
                s.twoI, s.twoJ, ap, 0, s.gParity, 0, conjugateQuarks(s.quarkText), s.hidden, s.partial, s.narrow, anames);
            p.anti = a;
            a.anti = p;
            antis.add(a);
        }
        ALL.addAll(antis);
        for (Particle p : ALL) {
            register(p.name, p);
            register(p.display, p);
            for (String a : p.aliases) {
                register(a, p);
            }
            BY_PDG.putIfAbsent(p.pdg, p);
        }
        // The antiparticles' modes: each product conjugated.
        for (Particle a : antis) {
            final List<Mode> ms = new ArrayList<>();
            for (Mode m : a.anti.modes) {
                if (m.isInclusive()) {
                    ms.add(m);
                    continue;
                }
                final List<String> c = new ArrayList<>();
                for (String n : m.products()) {
                    c.add(find(n).anti.name);
                }
                ms.add(new Mode(m.fraction(), List.copyOf(c), null, m.note()));
            }
            a.modes = List.copyOf(ms);
        }
        final Particle k0 = find("K0");
        final Particle k0bar = find("Kbar0");
        find("K_S0").stands = new Particle[]{k0, k0bar};
        find("K_L0").stands = new Particle[]{k0, k0bar};
        // Every product of every mode must be a particle of the table.
        for (Particle p : ALL) {
            for (Mode m : p.modes) {
                for (String n : m.products()) {
                    find(n);
                }
            }
        }
        SPECS.clear();
    }

    private static void register(String key, Particle p) {
        if (key == null || key.isEmpty()) {
            return;
        }
        EXACT.putIfAbsent(key, p);
        FOLDED.computeIfAbsent(fold(key), k -> new LinkedHashSet<>()).add(p);
    }

    /** The antiparticle's name: the charge suffix flipped after "bar" (Sigma+ → Sigmabar-, K0 → Kbar0, p → pbar). */
    static String antiName(String name) {
        final String[] parts = splitCharge(name);
        return parts[0] + "bar" + flipAscii(parts[1]);
    }

    private static String tilde(String name) {
        final String[] parts = splitCharge(name);
        return parts[0] + "~" + flipAscii(parts[1]);
    }

    private static String[] splitCharge(String name) {
        int end = name.length();
        while (end > 0 && "+-0".indexOf(name.charAt(end - 1)) >= 0) {
            end--;
        }
        if (end == 0 || end == name.length()) {
            return new String[]{name, ""};
        }
        // A trailing 0 that belongs to the name (none in the table) would need a parenthesis; "(1S)" ends in ')'.
        return new String[]{name.substring(0, end), name.substring(end)};
    }

    private static String flipAscii(String s) {
        final StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            b.append(c == '+' ? '-' : c == '-' ? '+' : c);
        }
        return b.toString();
    }

    /** The display of the antiparticle: a bar over the first letter, the charge flipped (Σ⁺ → Σ̄⁻). */
    static String bar(String display) {
        final int cp0 = display.codePointAt(0);
        final int n = Character.charCount(cp0);
        return new String(Character.toChars(cp0)) + '\u0304' + flip(display.substring(n));
    }

    static String flip(String display) {
        final StringBuilder b = new StringBuilder();
        for (char c : display.toCharArray()) {
            b.append(c == '⁺' ? '⁻' : c == '⁻' ? '⁺' : c);
        }
        return b.toString();
    }

    private static String conjugateQuarks(String text) {
        if (text == null) {
            return null;
        }
        // Plain contents ("uud", "cs̄"): every quark barred and every bar removed.
        if (!text.matches("[duscbt\u0304]+")) {
            return text;
        }
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c == '\u0304') {
                continue;
            }
            final boolean barred = i + 1 < text.length() && text.charAt(i + 1) == '\u0304';
            b.append(c);
            if (!barred) {
                b.append('\u0304');
            }
        }
        return b.toString();
    }
}
