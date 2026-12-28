package com.sphere.core.commands.components.rootview;

import java.util.HashMap;
import java.util.Map;

/**
 * Particle names for the Monte Carlo numbering scheme of the Particle Data
 * Group, the way a physicist reads a pdgId axis: 13 is μ⁻, -13 μ⁺, 23 Z⁰. A
 * histogram of particle codes is a list of particles, and the plot says which.
 * The names are written as TLatex writes them (#mu^{-}), so that they are set
 * with real scripts where a plot draws them and read as plain text elsewhere.
 */
final class RootPdg {

    private static final Map<Integer, String> NAMES = new HashMap<>();

    private static void both(int code, String particle, String antiparticle) {
        NAMES.put(code, particle);
        NAMES.put(-code, antiparticle);
    }

    private static void self(int code, String particle) {
        NAMES.put(code, particle);
    }

    static {
        // Quarks.
        both(1, "d", "#bar{d}");
        both(2, "u", "#bar{u}");
        both(3, "s", "#bar{s}");
        both(4, "c", "#bar{c}");
        both(5, "b", "#bar{b}");
        both(6, "t", "#bar{t}");
        // Leptons.
        both(11, "e^{-}", "e^{+}");
        both(12, "#nu_{e}", "#bar{#nu}_{e}");
        both(13, "#mu^{-}", "#mu^{+}");
        both(14, "#nu_{#mu}", "#bar{#nu}_{#mu}");
        both(15, "#tau^{-}", "#tau^{+}");
        both(16, "#nu_{#tau}", "#bar{#nu}_{#tau}");
        // Bosons.
        self(21, "g");
        self(22, "#gamma");
        self(23, "Z^{0}");
        both(24, "W^{+}", "W^{-}");
        self(25, "H");
        self(32, "Z'");
        both(34, "W'^{+}", "W'^{-}");
        self(35, "H^{0}_{2}");
        self(36, "A^{0}");
        both(37, "H^{+}", "H^{-}");
        // Light mesons.
        self(111, "#pi^{0}");
        both(211, "#pi^{+}", "#pi^{-}");
        self(113, "#rho^{0}");
        both(213, "#rho^{+}", "#rho^{-}");
        self(221, "#eta");
        self(331, "#eta'");
        self(223, "#omega");
        self(333, "#phi");
        self(130, "K^{0}_{L}");
        self(310, "K^{0}_{S}");
        both(311, "K^{0}", "#bar{K}^{0}");
        both(321, "K^{+}", "K^{-}");
        // Heavy mesons.
        both(411, "D^{+}", "D^{-}");
        both(421, "D^{0}", "#bar{D}^{0}");
        both(431, "D_{s}^{+}", "D_{s}^{-}");
        self(443, "J/#psi");
        both(511, "B^{0}", "#bar{B}^{0}");
        both(521, "B^{+}", "B^{-}");
        both(531, "B_{s}^{0}", "#bar{B}_{s}^{0}");
        self(553, "#Upsilon");
        // Baryons.
        both(2212, "p", "#bar{p}");
        both(2112, "n", "#bar{n}");
        both(3122, "#Lambda", "#bar{#Lambda}");
        both(3222, "#Sigma^{+}", "#bar{#Sigma}^{-}");
        both(3112, "#Sigma^{-}", "#bar{#Sigma}^{+}");
        both(3312, "#Xi^{-}", "#bar{#Xi}^{+}");
        both(3334, "#Omega^{-}", "#bar{#Omega}^{+}");
        // Heavy neutral leptons, as MadGraph's SM_HeavyN model numbers them.
        both(9900012, "N_{1}", "N_{1}");
        both(9900014, "N_{2}", "N_{2}");
        both(9900016, "N_{3}", "N_{3}");
    }

    private RootPdg() {
    }

    /** The particle a PDG number stands for, in TLatex; null for a number this table does not know. */
    static String name(int code) {
        return NAMES.get(code);
    }

    /** The same as plain text: μ⁻, ν̅_μ. */
    static String plainName(int code) {
        final String name = NAMES.get(code);
        return name == null ? null : RootLatex.plain(name);
    }

    /**
     * True when an axis counts particle codes: its name or title says pdgId and
     * its bins are one unit wide, one code per bin.
     */
    static boolean isCodeAxis(RootHistogram h) {
        final String words = (h.name + " " + h.title + " " + h.xAxis.title).toLowerCase(java.util.Locale.ROOT);
        if (!words.contains("pdgid") && !words.contains("pdg id") && !words.contains("pdg_id")) {
            return false;
        }
        if (h.xAxis.bins <= 0 || h.xAxis.isVariable()) {
            return false;
        }
        final double width = (h.xAxis.max - h.xAxis.min) / h.xAxis.bins;
        return Math.abs(width - 1) < 1e-9 && Math.abs(h.xAxis.min - Math.rint(h.xAxis.min)) < 1e-9;
    }

    /** The code a bin of such an axis holds (bins counted from 1). */
    static int codeOf(RootHistogram h, int bin) {
        return (int) Math.rint(h.xAxis.edge(bin - 1));
    }
}
