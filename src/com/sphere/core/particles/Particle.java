package com.sphere.core.particles;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A particle as the selection-rule reasoner knows it: its mass and width (or lifetime), its additive quantum
 * numbers (the ledger every interaction balances, or does not), the quantum numbers that only some interactions
 * keep (isospin, parity, C, G), its quark content (net, for flavor; hidden, for the OZI rule) and its measured
 * decay modes, against which the reasoner's own conclusions are held.
 *
 * <p>Masses and widths are in MeV, lifetimes in seconds, values of the Particle Data Group (2024 edition, central
 * values). Half-integer quantum numbers are kept doubled (twoJ, twoI) and the charge and baryon number in thirds,
 * so that a top quark is as exact as a proton.
 */
public final class Particle {

    /** What a particle is, for the rules: the strong interaction acts on hadrons and quarks only. */
    public enum Kind {
        LEPTON, NEUTRINO, GAUGE, HIGGS, QUARK, MESON, BARYON;

        public boolean hadronic() {
            return this == MESON || this == BARYON || this == QUARK;
        }
    }

    /* The ledger: the additive quantum numbers, in this order. */
    public static final int Q3 = 0;
    public static final int B3 = 1;
    public static final int LE = 2;
    public static final int LMU = 3;
    public static final int LTAU = 4;
    public static final int S = 5;
    public static final int C = 6;
    public static final int BOT = 7;
    public static final int TOP = 8;
    public static final int LEDGER = 9;

    /** Every interaction of the Standard Model keeps these (perturbatively): charge, baryon and lepton numbers. */
    public static final int[] ABSOLUTE = {Q3, B3, LE, LMU, LTAU};
    /** The strong and electromagnetic interactions keep these, the weak one changes them by one at a time. */
    public static final int[] FLAVOR = {S, C, BOT, TOP};

    /* Net quark numbers (quarks minus antiquarks), in this order. */
    public static final int QD = 0;
    public static final int QU = 1;
    public static final int QS = 2;
    public static final int QC = 3;
    public static final int QB = 4;
    public static final int QT = 5;
    public static final String QUARKS = "duscbt";

    /** ħ in MeV·s. */
    public static final double HBAR = 6.582119569e-22;
    /** c in m/s. */
    public static final double C_LIGHT = 299792458.0;

    /** A measured decay mode: its branching fraction and its products (by name), or an inclusive text. */
    public record Mode(double fraction, List<String> products, String inclusive, String note) {
        public boolean isInclusive() {
            return inclusive != null;
        }
    }

    final String name;
    final String display;
    final int pdg;
    final Kind kind;
    final double mass;
    final double width;
    final double lifetime;
    final String widthNote;
    final int[] ledger;
    final int[] net;
    final int twoI;
    final int twoJ;
    final int parity;
    final int cParity;
    final int gParity;
    final int cp;
    final String quarks;
    final char hidden;
    final char partialHidden;
    final boolean narrowUnknown;
    final List<String> aliases;
    List<Mode> modes = List.of();
    Particle anti;
    /** For the mass eigenstates K⁰S and K⁰L: the flavor states they stand for, K⁰ and K̄⁰. */
    Particle[] stands = null;

    Particle(String name, String display, int pdg, Kind kind, double mass, double width, double lifetime,
             String widthNote, int[] ledger, int[] net, int twoI, int twoJ, int parity, int cParity, int gParity,
             int cp, String quarks, char hidden, char partialHidden, boolean narrowUnknown, List<String> aliases) {
        this.name = name;
        this.display = display;
        this.pdg = pdg;
        this.kind = kind;
        this.mass = mass;
        this.width = width;
        this.lifetime = lifetime;
        this.widthNote = widthNote;
        this.ledger = ledger;
        this.net = net;
        this.twoI = twoI;
        this.twoJ = twoJ;
        this.parity = parity;
        this.cParity = cParity;
        this.gParity = gParity;
        this.cp = cp;
        this.quarks = quarks;
        this.hidden = hidden;
        this.partialHidden = partialHidden;
        this.narrowUnknown = narrowUnknown;
        this.aliases = Collections.unmodifiableList(new ArrayList<>(aliases));
    }

    public String name() {
        return name;
    }

    /** The name as physics writes it (Ω⁻, Σ̄⁺, K̄⁰), or the ASCII name where the console cannot show it. */
    public String display() {
        return display;
    }

    public int pdg() {
        return pdg;
    }

    public Kind kind() {
        return kind;
    }

    public double mass() {
        return mass;
    }

    /** The total width in MeV, NaN when it is not measured; 0 for a stable particle. */
    public double width() {
        return width;
    }

    /** The mean lifetime in seconds, NaN when not measured, infinite for a stable particle. */
    public double lifetime() {
        return lifetime;
    }

    public String widthNote() {
        return widthNote;
    }

    public boolean stable() {
        return Double.isInfinite(lifetime);
    }

    public int ledger(int index) {
        return ledger[index];
    }

    public int[] ledger() {
        return ledger.clone();
    }

    public int net(int quark) {
        return net[quark];
    }

    public int charge3() {
        return ledger[Q3];
    }

    public int twoI() {
        return twoI;
    }

    /** Twice the third component of isospin, from the net u and d content: (N_u - N_d) / 2. */
    public int twoI3() {
        return kind.hadronic() ? net[QU] - net[QD] : 0;
    }

    public boolean hasIsospin() {
        return twoI >= 0;
    }

    public int twoJ() {
        return twoJ;
    }

    public int parity() {
        return parity;
    }

    public int cParity() {
        return cParity;
    }

    public int gParity() {
        return gParity;
    }

    /** CP of a neutral kaon mass eigenstate (+1 for K⁰S, -1 for K⁰L), 0 elsewhere. */
    public int cp() {
        return cp;
    }

    public String quarks() {
        return quarks;
    }

    /** The flavor of the quark-antiquark pair a meson is made of, when it carries no net flavor (s for φ, c for J/ψ). */
    public char hidden() {
        return hidden;
    }

    public List<String> aliases() {
        return aliases;
    }

    public List<Mode> modes() {
        return modes;
    }

    public Particle anti() {
        return anti;
    }

    public boolean selfConjugate() {
        return anti == this;
    }

    public boolean isPhoton() {
        return pdg == 22;
    }

    public boolean isLepton() {
        return kind == Kind.LEPTON || kind == Kind.NEUTRINO;
    }

    public boolean isChargedLepton() {
        return kind == Kind.LEPTON;
    }

    public boolean isNeutrino() {
        return kind == Kind.NEUTRINO;
    }

    public boolean isHadron() {
        return kind == Kind.MESON || kind == Kind.BARYON;
    }

    public boolean isWeakBoson() {
        return Math.abs(pdg) == 24 || pdg == 23;
    }

    public boolean isFermion() {
        return (twoJ & 1) == 1;
    }

    /** Whether it lives long enough to be seen as itself (not a resonance): stable against the strong interaction. */
    public boolean longLived() {
        if (stable()) {
            return true;
        }
        if (!Double.isNaN(lifetime)) {
            return lifetime >= 1e-21;
        }
        // Width not measured: the narrow states below every open strong threshold (D*0, Ds*, B*, chi_b).
        return narrowUnknown;
    }

    /** Whether the measured width or lifetime is known (a limit or nothing otherwise). */
    public boolean measured() {
        return !Double.isNaN(lifetime);
    }

    /** A flavor state that lives only as mixtures (K⁰, K̄⁰): its lifetime is that of K⁰S and K⁰L. */
    public boolean flavorOnly() {
        return pdg == 311 || pdg == -311;
    }

    /** cτ in meters, infinite when stable, NaN when unknown. */
    public double cTau() {
        return lifetime * C_LIGHT;
    }

    /** The particle a mass eigenstate stands for, or itself. */
    Particle[] flavorStates() {
        return stands != null ? stands : new Particle[]{this};
    }

    public String spinParity() {
        final String j = (twoJ % 2 == 0) ? String.valueOf(twoJ / 2) : twoJ + "/2";
        final String p = parity > 0 ? "+" : parity < 0 ? "−" : "";
        final String c = cParity > 0 ? "+" : cParity < 0 ? "−" : "";
        return j + p + c;
    }

    public String isospinText() {
        if (twoI < 0) {
            return "—";
        }
        return twoI % 2 == 0 ? String.valueOf(twoI / 2) : twoI + "/2";
    }

    /** I^G(J^PC) as the Particle Data Group writes it, for hadrons. */
    public String quantumNumbers() {
        if (!isHadron()) {
            return "J = " + ((twoJ % 2 == 0) ? String.valueOf(twoJ / 2) : twoJ + "/2");
        }
        final String g = gParity > 0 ? "⁺" : gParity < 0 ? "⁻" : "";
        return isospinText() + g + "(" + spinParity() + ")";
    }

    @Override
    public String toString() {
        return name;
    }

    /** The charge as text: +1, −1, 0, +2/3 ... */
    public String chargeText() {
        return thirds(ledger[Q3]);
    }

    static String thirds(int v3) {
        if (v3 % 3 == 0) {
            final int v = v3 / 3;
            return v > 0 ? "+" + v : v < 0 ? "−" + (-v) : "0";
        }
        return (v3 > 0 ? "+" : "−") + Math.abs(v3) + "/3";
    }

    static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
