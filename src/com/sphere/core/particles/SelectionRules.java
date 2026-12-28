package com.sphere.core.particles;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The selection-rule reasoner: whether a decay or a reaction can happen, through which interaction, and why not
 * through the faster ones.
 *
 * <p>Every interaction keeps energy, charge, baryon number and the three lepton numbers. The strong interaction
 * also keeps the quark flavors, isospin, G-parity, C and parity, and acts on hadrons only; the electromagnetic one
 * keeps the flavors, C and parity, changes isospin by at most one and needs a photon (real or turned into a lepton
 * pair); the weak one changes one quark at a time through a W boson, with the strength of the CKM matrix. For two
 * products the orbital momentum is found that keeps angular momentum, parity, C and the symmetry of identical
 * particles; a photon brings its own rules (the multipoles, Landau–Yang's theorem). Then come the suppressions that
 * slow an allowed process down: the OZI rule, the breaking of isospin, the helicity of V−A, the CKM matrix, the
 * neutral currents that change flavor, CP.
 */
public final class SelectionRules {

    private SelectionRules() {
    }

    public enum Interaction {
        STRONG("strong"), ELECTROMAGNETIC("electromagnetic"), WEAK("weak");

        private final String word;

        Interaction(String word) {
            this.word = word;
        }

        public String word() {
            return word;
        }
    }

    /** How a process goes, the fastest first. */
    public enum Strength {
        STRONG("strong"),
        STRONG_SPIN("strong, heavy-quark spin flip"),
        STRONG_OZI("strong, OZI-suppressed"),
        ISOSPIN("isospin-violating"),
        ELECTROMAGNETIC("electromagnetic"),
        EM_SECOND("electromagnetic, second order"),
        WEAK("weak"),
        WEAK_FCNC("weak, flavor-changing neutral current"),
        WEAK_SECOND("weak, second order"),
        CP_VIOLATING("weak, CP-violating"),
        SYMMETRY_VIOLATING("C-, P- or CP-violating without change of flavor"),
        FORBIDDEN("forbidden");

        private final String word;

        Strength(String word) {
            this.word = word;
        }

        public String word() {
            return word;
        }

        public boolean strongFamily() {
            return this == STRONG || this == STRONG_SPIN || this == STRONG_OZI || this == ISOSPIN;
        }

        public boolean emFamily() {
            return this == ELECTROMAGNETIC || this == EM_SECOND;
        }

        public boolean weakFamily() {
            return this == WEAK || this == WEAK_FCNC || this == WEAK_SECOND || this == CP_VIOLATING
                || this == SYMMETRY_VIOLATING;
        }
    }

    /** What kind of rule a process breaks, to tell a strong decay forbidden by isospin alone from one that is not. */
    enum Tag { NON_HADRON, FLAVOR, ISOSPIN, G_PARITY, C_PARITY, PARITY, BOSE, NO_PHOTON, NEUTRINO, BOSON }

    /** The verdict of one interaction: allowed or not, the rules it breaks, what slows it down. */
    public static final class Judgement {
        final Interaction interaction;
        boolean allowed = true;
        final List<String> why = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        final Set<Tag> tags = EnumSet.noneOf(Tag.class);

        Judgement(Interaction interaction) {
            this.interaction = interaction;
        }

        void fail(Tag tag, String reason) {
            allowed = false;
            tags.add(tag);
            if (!why.contains(reason)) {
                why.add(reason);
            }
        }

        public Interaction interaction() {
            return interaction;
        }

        public boolean allowed() {
            return allowed;
        }

        public List<String> why() {
            return why;
        }

        public List<String> notes() {
            return notes;
        }
    }

    /** All the reasoner concluded about one process. */
    public static final class Verdict {
        public final List<Particle> initial;
        public final List<Particle> products;
        public final boolean decay;
        List<Particle> init;
        List<Particle> fin;
        int[] before;
        int[] after;
        final List<String> absolute = new ArrayList<>();
        final Map<Interaction, Judgement> by = new EnumMap<>(Interaction.class);
        Strength strength = Strength.FORBIDDEN;
        String mechanism = "";
        double sumMasses;
        double q = Double.NaN;
        double pStar = Double.NaN;
        int lMin = -1;
        int twoS = -1;
        String multipole;
        double cg2 = Double.NaN;
        boolean ozi;
        char oziFlavor;
        boolean emSecond;
        boolean formation;
        boolean semileptonic;
        boolean flavorChange;
        double weight = 1;
        boolean ignoreEnergy;
        boolean closed;
        boolean fcnc;
        boolean weakSecond;
        boolean cpViolating;
        String weakKind;
        QuarkFlow.Match flow;
        String flowText;
        String leptonText;
        double ckm2 = 1;
        double helicity = Double.NaN;
        double log10Width = Double.NaN;

        Verdict(List<Particle> initial, List<Particle> products) {
            this.initial = List.copyOf(initial);
            this.products = List.copyOf(products);
            this.decay = initial.size() == 1;
        }

        public Strength strength() {
            return strength;
        }

        public boolean possible() {
            return strength != Strength.FORBIDDEN;
        }

        /** Whether a decay has the energy it needs (always true for a reaction, whose beam can bring it). */
        public boolean open() {
            return !closed;
        }

        public List<String> absolute() {
            return absolute;
        }

        public Judgement judgement(Interaction i) {
            return by.get(i);
        }

        public String mechanism() {
            return mechanism;
        }

        public double sumMasses() {
            return sumMasses;
        }

        /** Energy released by a decay (M − Σm), MeV. */
        public double q() {
            return q;
        }

        public double pStar() {
            return pStar;
        }

        public int lMin() {
            return lMin;
        }

        public String multipole() {
            return multipole;
        }

        public double cg2() {
            return cg2;
        }

        public boolean ozi() {
            return ozi;
        }

        public String weakKind() {
            return weakKind;
        }

        public String flowText() {
            return flowText;
        }

        public int lambdaPower() {
            return flow == null ? -1 : flow.lambdaPower();
        }

        public double ckm2() {
            return ckm2;
        }

        public double helicity() {
            return helicity;
        }

        /** An order-of-magnitude estimate of the partial width (log10 of MeV), to rank the channels of a decay. */
        public double log10Width() {
            return log10Width;
        }

        public int[] before() {
            return before.clone();
        }

        public int[] after() {
            return after.clone();
        }

        public String text() {
            return SelectionRules.text(initial) + " → " + SelectionRules.text(products);
        }
    }

    /* ------------------------------------------------------------------ */
    /* The reasoner                                                        */
    /* ------------------------------------------------------------------ */

    public static Verdict judge(List<Particle> initial, List<Particle> products) {
        return judge(initial, products, false);
    }

    /**
     * The verdict; with ignoreEnergy, a decay that lacks the energy is judged as if it had it (marked closed), to
     * tell which interaction would carry it if the parent were heavier.
     */
    public static Verdict judge(List<Particle> initial, List<Particle> products, boolean ignoreEnergy) {
        final Verdict v = new Verdict(initial, products);
        v.ignoreEnergy = ignoreEnergy;
        final List<List<List<Particle>>> assigns = assignments(initial, products);
        int bestScore = Integer.MAX_VALUE;
        for (List<List<Particle>> a : assigns) {
            final int[] b = sum(a.get(0));
            final int[] f = sum(a.get(1));
            int score = 0;
            for (int k : Particle.FLAVOR) {
                score += Math.abs(b[k] - f[k]);
            }
            if (score < bestScore) {
                bestScore = score;
                v.init = a.get(0);
                v.fin = a.get(1);
            }
        }
        v.before = sum(v.init);
        v.after = sum(v.fin);
        absolute(v);
        for (Interaction i : Interaction.values()) {
            v.by.put(i, new Judgement(i));
        }
        if (!v.absolute.isEmpty()) {
            for (Judgement j : v.by.values()) {
                j.allowed = false;
                j.why.add("breaks a law every interaction keeps");
            }
            v.strength = Strength.FORBIDDEN;
            v.mechanism = "forbidden: " + v.absolute.get(0);
            return v;
        }
        v.oziFlavor = oziFlavor(v.init, v.fin);
        v.ozi = v.oziFlavor != 0;
        strong(v, v.by.get(Interaction.STRONG));
        electromagnetic(v, v.by.get(Interaction.ELECTROMAGNETIC));
        weak(v, v.by.get(Interaction.WEAK), assigns);
        if (!v.decay && v.initial.size() == 2 && v.products.size() == 1) {
            formation(v);
        }
        classify(v);
        if (v.decay && !v.closed) {
            estimate(v);
        }
        return v;
    }

    /** Every way of reading the mass eigenstates K⁰S, K⁰L as the flavor states K⁰, K̄⁰ they are made of. */
    private static List<List<List<Particle>>> assignments(List<Particle> initial, List<Particle> products) {
        final List<List<List<Particle>>> out = new ArrayList<>();
        final List<Particle> all = new ArrayList<>(initial);
        all.addAll(products);
        final List<Integer> mixed = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).stands != null) {
                mixed.add(i);
            }
        }
        final int n = Math.min(mixed.size(), 6);
        for (int mask = 0; mask < (1 << n); mask++) {
            final List<Particle> resolved = new ArrayList<>(all);
            for (int k = 0; k < n; k++) {
                final int i = mixed.get(k);
                resolved.set(i, all.get(i).stands[(mask >> k) & 1]);
            }
            out.add(List.of(List.copyOf(resolved.subList(0, initial.size())),
                List.copyOf(resolved.subList(initial.size(), resolved.size()))));
        }
        return out;
    }

    static int[] sum(List<Particle> ps) {
        final int[] s = new int[Particle.LEDGER];
        for (Particle p : ps) {
            for (int k = 0; k < s.length; k++) {
                s[k] += p.ledger[k];
            }
        }
        return s;
    }

    /* ---- the laws every interaction keeps */

    private static void absolute(Verdict v) {
        for (int k : Particle.ABSOLUTE) {
            if (v.before[k] != v.after[k]) {
                v.absolute.add(ledgerWord(k) + ": " + ledgerValue(k, v.before[k]) + " → " + ledgerValue(k, v.after[k]));
            }
        }
        double sum = 0;
        for (Particle p : v.products) {
            sum += p.mass;
        }
        v.sumMasses = sum;
        if (v.decay) {
            final Particle a = v.initial.get(0);
            v.q = a.mass - sum;
            if (v.products.size() < 2) {
                v.absolute.add("a particle cannot decay into one particle: energy and momentum cannot both be kept");
            } else if (v.q <= 0 && v.ignoreEnergy) {
                v.closed = true;
            } else if (v.q <= 0) {
                v.absolute.add(String.format(Locale.ROOT, "energy: the products weigh %s MeV, %s MeV more than the %s (%s MeV)",
                    mev(sum), mev(-v.q), a.display, mev(a.mass)));
            } else if (v.products.size() == 2) {
                v.pStar = Kinematics.pStar(a.mass, v.products.get(0).mass, v.products.get(1).mass);
            }
        }
        if (v.absolute.isEmpty()) {
            int fi = 0;
            int ff = 0;
            for (Particle p : v.initial) {
                fi += p.isFermion() ? 1 : 0;
            }
            for (Particle p : v.products) {
                ff += p.isFermion() ? 1 : 0;
            }
            if ((fi - ff) % 2 != 0) {
                v.absolute.add("angular momentum: " + fi + " fermion" + (fi == 1 ? "" : "s") + " cannot become " + ff
                    + " (a half-integer spin cannot become an integer one)");
            }
        }
        if (v.absolute.isEmpty() && v.decay && v.products.size() == 2) {
            final Particle a = v.initial.get(0);
            final Particle b = v.products.get(0);
            final Particle c = v.products.get(1);
            if (b.isPhoton() && c.isPhoton()) {
                if (a.twoJ == 2) {
                    v.absolute.add("Landau–Yang theorem: a particle of spin 1 cannot decay into two photons");
                }
            } else if (b == c && lowestLS(a, b, c, false, true, null) == null) {
                v.absolute.add("symmetry of identical particles: two " + b.display + " must be in a state of even L + S, "
                    + "and none has J = " + half(a.twoJ));
            } else if (b.isPhoton() || c.isPhoton()) {
                final Particle other = b.isPhoton() ? c : b;
                if (!photonHelicityFits(a.twoJ, other.twoJ)) {
                    v.absolute.add("angular momentum: a real photon carries spin ±1 along its flight, so J = "
                        + half(a.twoJ) + " cannot go to " + other.display + " (J = " + half(other.twoJ) + ") and one photon");
                }
            }
        }
    }

    /** A real photon's helicity is ±1: J_a must reach |λγ − λ_b| for some helicity λ_b of the other product. */
    private static boolean photonHelicityFits(int twoJa, int twoJb) {
        for (int lb = -twoJb; lb <= twoJb; lb += 2) {
            for (int lg = -2; lg <= 2; lg += 4) {
                if (Math.abs(lg - lb) <= twoJa) {
                    return true;
                }
            }
        }
        return false;
    }

    /* ---- the strong interaction */

    private static void strong(Verdict v, Judgement j) {
        final Set<String> others = new LinkedHashSet<>();
        for (Particle p : concat(v.init, v.fin)) {
            if (!p.kind.hadronic()) {
                others.add(p.display);
            }
        }
        if (!others.isEmpty()) {
            j.fail(Tag.NON_HADRON, "the strong interaction does not act on " + String.join(", ", others));
        }
        for (int k : Particle.FLAVOR) {
            if (v.before[k] != v.after[k]) {
                j.fail(Tag.FLAVOR, ledgerWord(k) + ": " + ledgerValue(k, v.before[k]) + " → " + ledgerValue(k, v.after[k]));
            }
        }
        if (!others.isEmpty()) {
            return;
        }
        isospin(v, j);
        final Integer gi = gParity(v.init);
        final Integer gf = gParity(v.fin);
        if (gi != null && gf != null && !gi.equals(gf)) {
            j.fail(Tag.G_PARITY, "G-parity: " + sign(gi) + " → " + sign(gf) + " (G of n pions is (−1)ⁿ)");
        }
        if (v.decay) {
            hadronicParityAndC(v, j);
        }
        if (j.allowed && v.ozi) {
            j.notes.add("OZI rule: the " + v.oziFlavor + v.oziFlavor + "\u0304 pair is not connected by quark lines "
                + "to the other side (it is made or annihilated through gluons alone): suppressed");
        }
        if (j.allowed && v.decay && !v.closed) {
            if (v.products.size() == 2 && v.pStar < 100) {
                j.notes.add(String.format(Locale.ROOT, "little phase space: p* = %s MeV", mev(v.pStar)));
            } else if (v.products.size() >= 3 && v.q < 60) {
                j.notes.add(String.format(Locale.ROOT, "little phase space: Q = %s MeV", mev(v.q)));
            }
        }
    }

    private static void isospin(Verdict v, Judgement j) {
        final BitSet si = isospinSet(v.init);
        final BitSet sf = isospinSet(v.fin);
        int t3 = 0;
        for (Particle p : v.init) {
            t3 += p.twoI3();
        }
        boolean ok = false;
        for (int t = si.nextSetBit(0); t >= 0; t = si.nextSetBit(t + 1)) {
            if (sf.get(t) && t >= Math.abs(t3)) {
                ok = true;
            }
        }
        if (!ok) {
            j.fail(Tag.ISOSPIN, "isospin: I = " + isoText(si) + " cannot become I = " + isoText(sf));
            return;
        }
        if (v.decay && v.fin.size() == 2) {
            final Particle a = v.init.get(0);
            final Particle b = v.fin.get(0);
            final Particle c = v.fin.get(1);
            final double cg = clebsch(b.twoI, b.twoI3(), c.twoI, c.twoI3(), a.twoI, a.twoI3());
            if (Math.abs(cg) < 1e-12) {
                j.fail(Tag.ISOSPIN, "isospin: the Clebsch–Gordan coefficient ⟨" + half(b.twoI) + " " + half(b.twoI3()) + "; "
                    + half(c.twoI) + " " + half(c.twoI3()) + " | " + half(a.twoI) + " " + half(a.twoI3()) + "⟩ is zero");
            } else {
                v.cg2 = cg * cg;
            }
        } else if (!v.decay && v.init.size() == 2 && v.fin.size() == 2) {
            final Particle a = v.init.get(0);
            final Particle b = v.init.get(1);
            final Particle c = v.fin.get(0);
            final Particle d = v.fin.get(1);
            final int m = a.twoI3() + b.twoI3();
            boolean any = false;
            for (int t = Math.abs(m); t <= a.twoI + b.twoI; t += 2) {
                if (Math.abs(clebsch(a.twoI, a.twoI3(), b.twoI, b.twoI3(), t, m)) > 1e-12
                    && Math.abs(clebsch(c.twoI, c.twoI3(), d.twoI, d.twoI3(), t, m)) > 1e-12) {
                    any = true;
                }
            }
            if (!any) {
                j.fail(Tag.ISOSPIN, "isospin: no total isospin couples both sides (every Clebsch–Gordan product is zero)");
            }
        }
    }

    /** Parity, C, the symmetry of identical products and angular momentum, for a hadronic decay. */
    private static void hadronicParityAndC(Verdict v, Judgement j) {
        final Particle a = v.init.get(0);
        if (v.fin.size() == 2) {
            twoBody(v, j, a, v.fin.get(0), v.fin.get(1), v.products.get(0) == v.products.get(1));
            return;
        }
        if (a.cParity != 0) {
            final Integer c = cParity(v.products);
            if (c != null && c != a.cParity) {
                j.fail(Tag.C_PARITY, "C-parity: " + sign(a.cParity) + " → " + sign(c));
            }
        }
        // A spinless parent into spinless products: their orbital momenta must add up to zero.
        boolean spinless = a.twoJ == 0 && a.parity != 0;
        int intrinsic = 1;
        for (Particle p : v.fin) {
            spinless &= p.twoJ == 0 && p.parity != 0;
            intrinsic *= p.parity;
        }
        if (spinless && intrinsic != a.parity) {
            if (v.fin.size() == 3) {
                j.fail(Tag.PARITY, "parity: with J = 0 the two orbital momenta of three spinless products are equal and "
                    + "add no sign, so the parity is theirs (" + sign(intrinsic) + "), not the " + a.display + "'s ("
                    + sign(a.parity) + ")");
            } else if (v.closed || v.q < 100) {
                j.fail(Tag.PARITY, "parity: an odd orbital momentum is needed, three P-waves at least, with "
                    + (v.closed ? "no energy" : "only Q = " + mev(v.q) + " MeV") + " to share: negligible");
            } else {
                j.notes.add("parity: an odd orbital momentum is needed (three P-waves at least): suppressed");
            }
        }
    }

    /**
     * Two products b, c of a: the lowest orbital momentum L (with total spin S) that keeps J, parity, C for a
     * particle-antiparticle pair, and the symmetry of two identical particles (L + S even).
     */
    private static void twoBody(Verdict v, Judgement j, Particle a, Particle b, Particle c, boolean identical) {
        final boolean checkP = a.parity != 0 && b.parity != 0 && c.parity != 0;
        Integer cTarget = null;
        if (a.cParity != 0) {
            if (b.anti == c && b != c) {
                cTarget = a.cParity;
            } else if (b.cParity != 0 && c.cParity != 0 && b.cParity * c.cParity != a.cParity) {
                j.fail(Tag.C_PARITY, "C-parity: " + sign(a.cParity) + " → " + sign(b.cParity) + "·" + sign(c.cParity)
                    + " = " + sign(b.cParity * c.cParity));
            }
        }
        final int[] ls = lowestLS(a, b, c, checkP, identical, cTarget);
        if (ls != null) {
            v.lMin = ls[0];
            v.twoS = ls[1];
            return;
        }
        if (lowestLS(a, b, c, checkP, false, cTarget) != null) {
            j.fail(Tag.BOSE, "Bose symmetry: two identical " + b.display + " need L + S even, which J = " + half(a.twoJ)
                + " does not allow");
        } else if (cTarget != null && lowestLS(a, b, c, checkP, identical, null) != null) {
            j.fail(Tag.C_PARITY, "C-parity: a " + b.display + " " + c.display + " pair has C = (−1)^(L+S), never "
                + sign(cTarget) + " here");
        } else if (checkP) {
            j.fail(Tag.PARITY, "parity: J^P = " + a.spinParity() + " → " + b.spinParity() + " " + c.spinParity()
                + ": no orbital momentum L keeps both J and P = P_b P_c (−1)^L");
        } else {
            j.fail(Tag.PARITY, "angular momentum: no orbital momentum fits");
        }
    }

    /** {L, 2S} of the lowest wave that keeps everything asked for, or null. */
    static int[] lowestLS(Particle a, Particle b, Particle c, boolean checkP, boolean identical, Integer cTarget) {
        for (int l = 0; l <= 8; l++) {
            for (int s2 = Math.abs(b.twoJ - c.twoJ); s2 <= b.twoJ + c.twoJ; s2 += 2) {
                if (a.twoJ < Math.abs(2 * l - s2) || a.twoJ > 2 * l + s2) {
                    continue;
                }
                if (checkP && a.parity != b.parity * c.parity * ((l % 2 == 0) ? 1 : -1)) {
                    continue;
                }
                if (identical && ((l + s2 / 2) % 2 != 0)) {
                    continue;
                }
                if (cTarget != null && cTarget != (((l + s2 / 2) % 2 == 0) ? 1 : -1)) {
                    continue;
                }
                return new int[]{l, s2};
            }
        }
        return null;
    }

    /* ---- the electromagnetic interaction */

    private static void electromagnetic(Verdict v, Judgement j) {
        final Set<String> nus = new LinkedHashSet<>();
        final Set<String> bosons = new LinkedHashSet<>();
        for (Particle p : concat(v.init, v.fin)) {
            if (p.isNeutrino()) {
                nus.add(p.display);
            } else if (p.isWeakBoson() || p.kind == Particle.Kind.HIGGS || p.kind == Particle.Kind.QUARK) {
                bosons.add(p.display);
            }
        }
        if (!nus.isEmpty()) {
            j.fail(Tag.NEUTRINO, "neutrinos (" + String.join(", ", nus) + ") feel only the weak interaction");
        }
        if (!bosons.isEmpty()) {
            j.fail(Tag.BOSON, String.join(", ", bosons) + ": the W, Z, H and the top quark decay through the weak "
                + "and Higgs couplings");
        }
        for (int k : Particle.FLAVOR) {
            if (v.before[k] != v.after[k]) {
                j.fail(Tag.FLAVOR, ledgerWord(k) + ": " + ledgerValue(k, v.before[k]) + " → " + ledgerValue(k, v.after[k]));
            }
        }
        if (!j.allowed) {
            return;
        }
        final int photons = count(v.fin, Particle::isPhoton);
        final int pairs = chargedLeptonPairs(v.fin);
        final boolean leptonsIn = count(v.init, Particle::isLepton) + count(v.init, Particle::isPhoton) > 0;
        if (v.decay && photons == 0 && pairs == 0) {
            j.fail(Tag.NO_PHOTON, "no photon is emitted and no lepton pair made");
            return;
        }
        if (!leptonsIn || v.decay) {
            final BitSet si = isospinSet(hadrons(v.init));
            final BitSet sf = isospinSet(hadrons(v.fin));
            boolean ok = false;
            for (int a = si.nextSetBit(0); a >= 0 && !ok; a = si.nextSetBit(a + 1)) {
                for (int b = sf.nextSetBit(0); b >= 0; b = sf.nextSetBit(b + 1)) {
                    if (Math.abs(a - b) <= 2) {
                        ok = true;
                        break;
                    }
                }
            }
            if (!ok) {
                j.fail(Tag.ISOSPIN, "isospin: a photon changes I by 0 or 1, not from " + isoText(si) + " to " + isoText(sf));
            }
        }
        if (!v.decay) {
            // A lepton pair annihilating through one photon makes C = −1 (photons in the final state may come from
            // the leptons themselves, so they are left out of this).
            if (v.initial.size() == 2 && v.initial.get(0).isChargedLepton() && v.initial.get(1) == v.initial.get(0).anti
                && v.products.size() >= 2 && !oneVirtualPhoton(v.products)) {
                v.emSecond = true;
                j.notes.add("one virtual photon has J^PC = 1⁻⁻ and C = −1, and " + text(v.products) + " cannot come from "
                    + "it, even with photons radiated by the leptons: second order in α");
            }
            return;
        }
        final Particle a = v.init.get(0);
        if (v.fin.size() == 2) {
            final Particle b = v.fin.get(0);
            final Particle c = v.fin.get(1);
            if (photons == 1) {
                final Particle other = b.isPhoton() ? c : b;
                if (a.cParity != 0 && other.cParity != 0 && a.cParity != -other.cParity) {
                    j.fail(Tag.C_PARITY, "C-parity: " + sign(a.cParity) + " → " + sign(other.cParity) + "·(−) = "
                        + sign(-other.cParity) + " (a photon has C = −1)");
                }
                v.multipole = multipole(a, other);
                if (v.multipole == null) {
                    j.fail(Tag.PARITY, "angular momentum: no multipole fits");
                }
            } else if (photons == 2) {
                if (a.cParity != 0 && a.cParity != 1) {
                    j.fail(Tag.C_PARITY, "C-parity: two photons have C = +1, the " + a.display + " has C = −1");
                }
            } else if (pairs == 1) {
                final Integer cTarget = a.cParity != 0 ? a.cParity : null;
                final boolean checkP = a.parity != 0;
                final int[] ls = lowestLS(a, b, c, checkP, false, cTarget);
                if (ls == null) {
                    j.fail(Tag.PARITY, "parity and C: J^PC = " + a.spinParity() + " cannot make a lepton pair");
                } else {
                    v.lMin = ls[0];
                    v.twoS = ls[1];
                    if (!(a.twoJ == 2 && a.parity == -1 && (a.cParity == -1 || a.cParity == 0))) {
                        v.emSecond = true;
                        j.notes.add("no single virtual photon (it needs J^PC = 1⁻⁻): two photons, second order in α");
                    }
                }
            }
        } else if (a.cParity != 0) {
            final Integer c = cParityWithVirtualPhotons(v.products);
            if (c != null && c != a.cParity) {
                j.fail(Tag.C_PARITY, "C-parity: " + sign(a.cParity) + " → " + sign(c) + " (each photon, real or virtual, "
                    + "has C = −1)");
            }
        }
    }

    /**
     * Whether one virtual photon (C = −1) can make these products: directly, or with the photons radiated by the
     * incoming leptons and the rest made by the virtual photon.
     */
    static boolean oneVirtualPhoton(List<Particle> products) {
        final Integer all = cParity(products);
        if (all == null || all == -1) {
            return true;
        }
        final List<Particle> rest = new ArrayList<>();
        for (Particle p : products) {
            if (!p.isPhoton()) {
                rest.add(p);
            }
        }
        if (rest.size() == products.size() || rest.isEmpty()) {
            return false;
        }
        if (rest.size() == 1) {
            final Particle x = rest.get(0);
            return x.twoJ == 2 && x.parity == -1 && x.cParity == -1;
        }
        final Integer c = cParity(rest);
        return c == null || c == -1;
    }

    /** The lowest multipole of a one-photon transition a → b γ: E1, M1, E2 ... or null. */
    static String multipole(Particle a, Particle b) {
        for (int l = 1; l <= 6; l++) {
            if (2 * l < Math.abs(a.twoJ - b.twoJ) || 2 * l > a.twoJ + b.twoJ) {
                continue;
            }
            if (a.parity == 0 || b.parity == 0) {
                return "L = " + l;
            }
            final int change = a.parity * b.parity;
            return (change == ((l % 2 == 0) ? 1 : -1) ? "E" : "M") + l;
        }
        return null;
    }

    /* ---- the weak interaction */

    private static void weak(Verdict v, Judgement j, List<List<List<Particle>>> assigns) {
        for (int k : Particle.FLAVOR) {
            final int d = v.after[k] - v.before[k];
            if (Math.abs(d) > 1) {
                v.weakSecond = true;
                j.notes.add(ledgerWord(k) + " changes by " + Math.abs(d) + ": a W changes one quark at a time, so "
                    + "two are needed (second order)");
            }
        }
        // The leptons: the charged-current vertices, one per unit of charged-lepton number that changes.
        int lv = 0;
        final List<String> leptonWords = new ArrayList<>();
        for (int f = 0; f < 3; f++) {
            final int lnum = Particle.LE + f;
            int dl = 0;
            boolean initialCharged = false;
            boolean initialNeutrino = false;
            for (Particle p : v.initial) {
                if (p.ledger[lnum] != 0 && p.isChargedLepton()) {
                    dl -= p.ledger[lnum];
                    initialCharged = true;
                } else if (p.ledger[lnum] != 0 && p.isNeutrino()) {
                    initialNeutrino = true;
                }
            }
            for (Particle p : v.products) {
                if (p.ledger[lnum] != 0 && p.isChargedLepton()) {
                    dl += p.ledger[lnum];
                }
            }
            lv += Math.abs(dl);
            if (dl != 0) {
                final String w = v.decay ? leptonVertex(f, dl, initialCharged, initialNeutrino)
                    : leptonExchange(f, dl, initialCharged, initialNeutrino);
                if (initialCharged || initialNeutrino) {
                    leptonWords.add(0, w);
                } else {
                    leptonWords.add(w);
                }
            }
        }
        final int chargedPairs = chargedLeptonPairs(v.products);
        final boolean nuPair = neutrinoPairs(v.products) > 0;
        int nw = 0;
        boolean z = false;
        boolean higgs = false;
        for (Particle p : concat(v.initial, v.products)) {
            if (Math.abs(p.pdg) == 24) {
                nw++;
            }
            if (p.pdg == 23) {
                z = true;
            }
            if (p.pdg == 25) {
                higgs = true;
            }
        }
        // The quarks: the fewest W vertices that turn the hadrons before into those after.
        int h = 3;
        int[] bestDn = new int[6];
        int[] bestInitNet = new int[6];
        QuarkFlow.Match best = null;
        for (List<List<Particle>> a : assigns) {
            final int[] ni = netQuarks(a.get(0));
            final int[] nf = netQuarks(a.get(1));
            final List<Particle> after = a.get(1);
            final int[] dn = new int[6];
            for (int i = 0; i < 6; i++) {
                dn[i] = nf[i] - ni[i];
            }
            int hh;
            QuarkFlow.Match m = null;
            if (QuarkFlow.zero(dn)) {
                hh = 0;
            } else if ((m = QuarkFlow.one(dn)) != null) {
                hh = 1;
            } else if ((m = QuarkFlow.two(dn, q -> available(after, q))) != null) {
                hh = 2;
            } else {
                hh = 3;
            }
            if (hh < h || (hh == h && m != null && (best == null || m.weight() > best.weight()))) {
                h = hh;
                best = m;
                bestDn = dn;
                bestInitNet = ni;
            }
        }
        v.flow = best;
        v.ckm2 = best == null ? 1 : best.ckm2();
        v.weight = best == null ? 1 : best.weight();
        final int hadronsAfter = count(v.products, Particle::isHadron);
        final int hadronsBefore = count(v.initial, Particle::isHadron);
        final boolean flavorChange = h > 0;
        v.flavorChange = flavorChange;
        if (z && flavorChange) {
            v.fcnc = true;
            v.weakKind = "flavor-changing neutral current";
            v.flowText = fcncWords(bestDn, bestInitNet) + " through loops (penguins, boxes)";
            j.notes.add("flavor-changing neutral current: the Z does not change flavor at tree level; only loops do it");
            v.ckm2 = topLoop(bestDn);
            v.weight = v.ckm2 * 1e-4;
        } else if (z) {
            v.weakKind = "neutral current (Z)";
        } else if (higgs) {
            v.weakKind = count(v.products, Particle::isPhoton) > 0
                ? "Higgs couplings, through a loop of W bosons and top quarks" : "Higgs couplings";
        } else if (lv == 0 && nw == 0 && flavorChange && hadronsAfter <= 1) {
            v.fcnc = true;
            v.weakKind = "flavor-changing neutral current";
            v.flowText = fcncWords(bestDn, bestInitNet) + " through loops (penguins, boxes)";
            if (best != null && hadronsAfter == 0 && h == 2) {
                // Both quarks of the meson are used up: the loop ends in its annihilation.
                v.flowText += ", the meson annihilating";
            }
            j.notes.add("flavor-changing neutral current: no single W changes a quark into another of the same charge; "
                + "only loops do it, and the GIM mechanism cancels most of them");
            v.ckm2 = topLoop(bestDn);
            v.weight = v.ckm2 * 1e-4;
        } else if (h >= 3 || h + lv + nw > 2) {
            v.weakSecond = true;
            if (lv == 1 && h >= 2) {
                v.weakKind = "semileptonic";
                j.notes.add("ΔQ = ΔS rule: the hadrons' change of flavor and of charge is not one quark turning into "
                    + "another, so one W cannot make it together with the lepton pair: second order");
            } else {
                v.weakKind = "two W exchanges";
                j.notes.add("more W vertices are needed than one W exchange gives: second order");
            }
        } else if (h + lv + nw == 2) {
            v.weakKind = lv == 2 ? "leptonic" : lv == 1 ? (hadronsAfter > 0 ? "semileptonic" : "leptonic") : "non-leptonic";
            v.semileptonic = lv == 1 && hadronsAfter > 0 && hadronsBefore == 1;
            if (nuPair) {
                v.weakSecond = true;
                j.notes.add("a neutrino pair on top of a W exchange needs a Z as well: second order");
            } else if (chargedPairs > 0 && lv == 0) {
                j.notes.add("with a virtual photon turned into a lepton pair");
            }
        } else if (!flavorChange && lv == 0 && nw == 0) {
            v.weakKind = hadronsBefore > 0 && chargedPairs == 0 && !nuPair ? "flavor-conserving weak (Z exchange)"
                : "neutral current (Z)";
        } else {
            v.weakKind = "charged current";
        }
        if (best != null && !v.fcnc) {
            if (!v.decay) {
                v.flowText = QuarkFlow.describeExchange(best, bestInitNet);
            } else if (hadronsAfter == 0 && h == 1) {
                v.flowText = annihilation(best.vertices().get(0));
            } else {
                v.flowText = QuarkFlow.describe(best, bestInitNet);
            }
        }
        if (!leptonWords.isEmpty()) {
            v.leptonText = String.join(", ", leptonWords);
        }
        if (!v.decay) {
            return;
        }
        final Particle a = v.initial.get(0);
        // CP of a spinless initial state that is a CP eigenstate.
        final int cpi = a.cp != 0 ? a.cp : (a.cParity != 0 && a.parity != 0 ? a.cParity * a.parity : 0);
        if (cpi != 0 && a.twoJ == 0) {
            final Integer cpf = cpOfSpinless(v.products);
            if (cpf != null && cpf != cpi) {
                v.cpViolating = true;
                j.notes.add("CP: " + sign(cpi) + " → " + sign(cpf) + (flavorChange
                    ? ": CP-violating (|ε| ≈ 2.2×10⁻³ for the neutral kaons)"
                    : ": CP-violating without change of flavor, beyond the reach of the CKM phase"));
            }
        }
        // Helicity: V−A makes a spinless meson's decay into a lepton pair proportional to the lepton mass squared.
        if (a.isHadron() && a.twoJ == 0 && v.products.size() == 2) {
            final Particle p0 = v.products.get(0);
            final Particle p1 = v.products.get(1);
            final Particle l = p0.isChargedLepton() ? p0 : p1;
            final Particle o = l == p0 ? p1 : p0;
            if (l.isChargedLepton() && (o.isNeutrino() || o == l.anti)) {
                final double r = l.mass / a.mass;
                v.helicity = o.isNeutrino() ? r * r * Math.pow(1 - r * r, 2) : r * r * Math.sqrt(Math.max(1 - 4 * r * r, 0));
                j.notes.add(String.format(Locale.ROOT, "helicity-suppressed: V−A makes the rate grow as m_ℓ², here "
                    + "(m_ℓ/m)²·(phase space) = %.3g", v.helicity));
            }
        }
        // The ΔI = 1/2 rule: a kaon into two pions (L = 0, so their isospin is even).
        if ("non-leptonic".equals(v.weakKind) && a.twoJ == 0 && a.twoI == 1 && Math.abs(a.ledger[Particle.S]) <= 1
            && v.products.size() == 2 && count(v.products, p -> Math.abs(p.pdg) == 211 || p.pdg == 111) == 2) {
            int i3 = 0;
            for (Particle p : v.products) {
                i3 += p.twoI3();
            }
            int lowest = Integer.MAX_VALUE;
            for (int t = 0; t <= 4; t += 4) {
                if (t >= Math.abs(i3)) {
                    lowest = Math.min(lowest, Math.abs(t - a.twoI));
                }
            }
            if (lowest >= 3) {
                j.notes.add("ΔI = 1/2 rule: these two pions can only be in I = 2, which only the ΔI = 3/2 part of the "
                    + "weak interaction reaches; it is about 20 times weaker in amplitude, so this decay is some 500 "
                    + "times slower than K⁰S → ππ");
            }
        }
    }

    /** Whether a product can carry quark q as a real line: some hadron holds it, open or hidden. */
    static boolean available(List<Particle> products, int q) {
        final char f = Particle.QUARKS.charAt(q);
        for (Particle p : products) {
            if (!p.kind.hadronic()) {
                continue;
            }
            if (p.net[q] != 0 || p.hidden == f || p.partialHidden == f) {
                return true;
            }
            if ((q == Particle.QU || q == Particle.QD) && p.kind == Particle.Kind.MESON && p.hidden == 0) {
                boolean neutral = true;
                for (int n : p.net) {
                    neutral &= n == 0;
                }
                if (neutral) {
                    // π⁰, η, η′, ρ⁰, ω: made of u ū and d d̄.
                    return true;
                }
            }
        }
        return false;
    }

    /** |V_t,from · V_t,to|²: the top-quark loop that dominates a flavor-changing neutral current of down quarks. */
    private static double topLoop(int[] dn) {
        int from = -1;
        int to = -1;
        for (int i : QuarkFlow.DOWN) {
            if (dn[i] < 0) {
                from = i;
            } else if (dn[i] > 0) {
                to = i;
            }
        }
        if (from < 0 || to < 0) {
            return 1e-4;
        }
        final double a = QuarkFlow.V[2][index(QuarkFlow.DOWN, from)];
        final double b = QuarkFlow.V[2][index(QuarkFlow.DOWN, to)];
        return a * a * b * b;
    }

    private static int index(int[] set, int q) {
        for (int i = 0; i < set.length; i++) {
            if (set[i] == q) {
                return i;
            }
        }
        return 0;
    }

    private static String leptonVertex(int family, int dl, boolean initialCharged, boolean initialNeutrino) {
        final String[] l = {"e", "μ", "τ"};
        final String[] nu = {"νₑ", "ν_μ", "ν_τ"};
        final String[] nubar = {"ν̄ₑ", "ν̄_μ", "ν̄_τ"};
        if (initialCharged) {
            // A charged lepton turned into its neutrino: dl < 0 for ℓ⁻ → ν.
            return dl < 0 ? l[family] + "⁻ → " + nu[family] + " W⁻" : l[family] + "⁺ → " + nubar[family] + " W⁺";
        }
        if (initialNeutrino) {
            // A neutrino turned into its charged lepton: ν → ℓ⁻ W⁺, ν̄ → ℓ⁺ W⁻.
            return dl > 0 ? nu[family] + " → " + l[family] + "⁻ W⁺" : nubar[family] + " → " + l[family] + "⁺ W⁻";
        }
        return dl > 0 ? "W⁻ → " + l[family] + "⁻ " + nubar[family] : "W⁺ → " + l[family] + "⁺ " + nu[family];
    }

    /** A lepton turned into another by an exchanged W: "ν_μ → μ⁻", "e⁻ → νₑ". */
    private static String leptonExchange(int family, int dl, boolean initialCharged, boolean initialNeutrino) {
        final String[] l = {"e", "μ", "τ"};
        final String[] nu = {"νₑ", "ν_μ", "ν_τ"};
        final String[] nubar = {"ν̄ₑ", "ν̄_μ", "ν̄_τ"};
        if (initialCharged) {
            return dl < 0 ? l[family] + "⁻ → " + nu[family] : l[family] + "⁺ → " + nubar[family];
        }
        if (initialNeutrino) {
            return dl > 0 ? nu[family] + " → " + l[family] + "⁻" : nubar[family] + " → " + l[family] + "⁺";
        }
        return dl > 0 ? l[family] + "⁻ " + nubar[family] + " made" : l[family] + "⁺ " + nu[family] + " made";
    }

    private static String annihilation(QuarkFlow.Vertex v) {
        // sign -1: the hadrons lose u_i and gain d_j: u_i d̄_j annihilate into a W⁺; sign +1: d_j ū_i into a W⁻.
        if (v.sign() < 0) {
            return QuarkFlow.quark(v.up(), false) + " " + QuarkFlow.quark(v.down(), true) + " → W⁺ (annihilation)";
        }
        return QuarkFlow.quark(v.down(), false) + " " + QuarkFlow.quark(v.up(), true) + " → W⁻ (annihilation)";
    }

    /** The quark transition of a flavor-changing neutral current: "s̄ → d̄", "b → s". */
    private static String fcncWords(int[] dn, int[] initialNet) {
        int lose = -1;
        int gain = -1;
        for (int i = 0; i < 6; i++) {
            if (dn[i] < 0) {
                lose = i;
            } else if (dn[i] > 0) {
                gain = i;
            }
        }
        if (lose < 0 || gain < 0) {
            return "a quark into another of the same charge";
        }
        // A net loss of 'lose' and gain of 'gain': lose → gain for quarks, or gain-bar → lose-bar for antiquarks.
        if (initialNet[gain] < 0) {
            return QuarkFlow.quark(gain, true) + " → " + QuarkFlow.quark(lose, true);
        }
        return QuarkFlow.quark(lose, false) + " → " + QuarkFlow.quark(gain, false);
    }

    /**
     * Two particles meeting to make one (e⁺e⁻ → J/ψ, p p̄ → η_c): a fermion and its antifermion reach only the J^PC
     * that P = (−1)^(L+1) and C = (−1)^(L+S) allow, and an electron pair through one photon only 1⁻⁻.
     */
    private static void formation(Verdict v) {
        v.formation = true;
        final Particle a = v.initial.get(0);
        final Particle b = v.initial.get(1);
        final Particle x = v.products.get(0);
        if (a.anti == b && a != b && a.isFermion() && x.parity != 0 && x.cParity != 0 && !fermionPairReaches(x)) {
            final String reason = "a fermion and its antifermion have P = (−1)^(L+1) and C = (−1)^(L+S): J^PC = "
                + x.spinParity() + " is out of their reach (an exotic combination)";
            v.by.get(Interaction.STRONG).fail(Tag.PARITY, reason);
            v.by.get(Interaction.ELECTROMAGNETIC).fail(Tag.PARITY, reason);
        }
        if (a.isChargedLepton() && b == a.anti && v.by.get(Interaction.ELECTROMAGNETIC).allowed
            && !(x.twoJ == 2 && x.parity == -1 && x.cParity == -1)) {
            v.emSecond = true;
            v.by.get(Interaction.ELECTROMAGNETIC).notes.add("one virtual photon makes only J^PC = 1⁻⁻; "
                + x.display + " (" + x.spinParity() + ") needs two: second order in α");
        }
    }

    private static boolean fermionPairReaches(Particle x) {
        for (int l = 0; l <= 8; l++) {
            for (int s = 0; s <= 1; s++) {
                if (x.twoJ < 2 * Math.abs(l - s) || x.twoJ > 2 * (l + s)) {
                    continue;
                }
                final int p = ((l + 1) % 2 == 0) ? 1 : -1;
                final int c = ((l + s) % 2 == 0) ? 1 : -1;
                if (p == x.parity && c == x.cParity) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The hidden flavor (s, c, b) whose quark pair no quark line joins to the other side, or 0: the OZI rule. */
    static char oziFlavor(List<Particle> before, List<Particle> after) {
        for (Particle p : before) {
            if (p.hidden != 0 && !carries(after, p.hidden)) {
                return p.hidden;
            }
        }
        for (Particle p : after) {
            if (p.hidden != 0 && !carries(before, p.hidden)) {
                return p.hidden;
            }
        }
        return 0;
    }

    /**
     * The spin of the heavy pair of a quarkonium, read from its J^PC: P = (−1)^(L+1) and C = (−1)^(L+S), so the pair
     * has spin 1 when C·P = +1 (J/ψ, χcJ) and spin 0 when C·P = −1 (ηc, hc).
     */
    static int heavySpin(Particle p) {
        return p.cParity * p.parity > 0 ? 1 : 0;
    }

    /**
     * For a decay of a quarkonium into another one and light hadrons: the quarkonium that receives the heavy pair when
     * the pair must change its spin on the way, which heavy-quark spin symmetry suppresses; null otherwise.
     */
    private static Particle heavySpinFlip(Verdict v) {
        if (!v.decay) {
            return null;
        }
        final Particle a = v.init.get(0);
        if (a.hidden != 'c' && a.hidden != 'b' || a.cParity == 0 || a.parity == 0) {
            return null;
        }
        for (Particle p : v.fin) {
            if (p.hidden == a.hidden && p.cParity != 0 && p.parity != 0) {
                return heavySpin(p) != heavySpin(a) ? p : null;
            }
        }
        return null;
    }

    /* ---- the verdict */

    private static void classify(Verdict v) {
        final Judgement st = v.by.get(Interaction.STRONG);
        final Judgement em = v.by.get(Interaction.ELECTROMAGNETIC);
        final Judgement wk = v.by.get(Interaction.WEAK);
        if (st.allowed) {
            final Particle flip = v.ozi ? null : heavySpinFlip(v);
            v.strength = v.ozi ? Strength.STRONG_OZI : flip != null ? Strength.STRONG_SPIN : Strength.STRONG;
            v.mechanism = v.formation ? "strong formation" : v.lMin >= 0 && v.fin.size() == 2 ? wave(v.lMin) : "strong";
            if (v.ozi) {
                v.mechanism += ", OZI-suppressed";
            }
            if (flip != null) {
                final Particle a = v.init.get(0);
                v.mechanism += ", heavy-quark spin flip";
                st.notes.add("the " + a.hidden + a.hidden + "\u0304 pair goes from spin " + heavySpin(a) + " in "
                    + a.display + " to spin " + heavySpin(flip) + " in " + flip.display + ": the strong interaction "
                    + "flips the spin of a heavy quark only at order (Λ_QCD/m_" + a.hidden + ")²");
            }
            return;
        }
        final Set<Tag> isospinTags = EnumSet.of(Tag.ISOSPIN, Tag.G_PARITY);
        if (!st.tags.isEmpty() && isospinTags.containsAll(st.tags)) {
            v.strength = Strength.ISOSPIN;
            v.mechanism = v.ozi ? "through a virtual photon (or isospin breaking), OZI-suppressed"
                : "isospin breaking (m_u ≠ m_d, or a virtual photon)";
            return;
        }
        if (em.allowed) {
            v.strength = v.emSecond ? Strength.EM_SECOND : Strength.ELECTROMAGNETIC;
            final int photons = count(v.products, Particle::isPhoton);
            if (v.formation) {
                v.mechanism = v.emSecond ? "two virtual photons" : "one virtual photon";
            } else if (v.multipole != null) {
                v.mechanism = v.multipole + " radiative transition";
            } else if (photons >= 2 && photons == v.products.size()) {
                v.mechanism = photons + " photons";
            } else if (photons > 0) {
                v.mechanism = "radiative (photon emission)";
            } else if (chargedLeptonPairs(v.products) > 0) {
                v.mechanism = v.emSecond ? "lepton pair through two photons" : "lepton pair through a virtual photon";
            } else {
                v.mechanism = "electromagnetic";
            }
            return;
        }
        if (!wk.allowed) {
            v.strength = Strength.FORBIDDEN;
            v.mechanism = "forbidden";
            return;
        }
        final boolean flavorConservingWeak = "flavor-conserving weak (Z exchange)".equals(v.weakKind);
        if ((v.cpViolating && !v.flavorChange) || flavorConservingWeak) {
            v.strength = Strength.SYMMETRY_VIOLATING;
            final Set<String> broken = new LinkedHashSet<>();
            for (Judgement j : List.of(st, em)) {
                if (j.tags.contains(Tag.C_PARITY)) {
                    broken.add("C");
                }
                if (j.tags.contains(Tag.PARITY)) {
                    broken.add("P");
                }
            }
            if (v.cpViolating) {
                broken.add("CP");
            }
            v.mechanism = "breaks " + (broken.isEmpty() ? "a symmetry of the strong and electromagnetic interactions"
                : String.join(" and ", broken)) + ": only a weak amplitude that changes no flavor could, far below "
                + "every measured limit";
            return;
        }
        // Second order before the neutral currents: Ω⁻ → Σ⁻ γ changes S by 2, which no single loop does.
        if (v.cpViolating) {
            v.strength = Strength.CP_VIOLATING;
        } else if (v.weakSecond) {
            v.strength = Strength.WEAK_SECOND;
        } else if (v.fcnc) {
            v.strength = Strength.WEAK_FCNC;
        } else {
            v.strength = Strength.WEAK;
        }
        final List<String> parts = new ArrayList<>();
        final boolean leptonFirst = v.decay && v.initial.get(0).isLepton();
        if (leptonFirst && v.leptonText != null) {
            parts.add(v.leptonText);
        }
        if (v.flowText != null && !v.flowText.isEmpty()) {
            parts.add(v.flowText);
        }
        if (!leptonFirst && v.leptonText != null) {
            parts.add(v.leptonText);
        }
        final StringBuilder b = new StringBuilder(v.weakKind == null ? "weak" : v.weakKind);
        if (!parts.isEmpty()) {
            b.append(": ").append(String.join(", ", parts));
        }
        if (!v.decay && !v.weakSecond && v.weakKind != null && !v.weakKind.startsWith("neutral")
            && !v.weakKind.startsWith("Higgs") && (v.flow != null || v.leptonText != null)) {
            b.append(", one W exchanged");
        }
        if (v.flow != null && !v.fcnc) {
            b.append(" (").append(ckmWords(v)).append(")");
        } else if (v.fcnc && v.flow != null) {
            b.append(String.format(Locale.ROOT, " (|V_t V_t|² = %.2g)", v.ckm2));
        }
        v.mechanism = b.toString();
    }

    /** The CKM factor in words: Cabibbo-favored, singly or doubly suppressed for charm, λⁿ elsewhere. */
    static String ckmWords(Verdict v) {
        final int n = v.flow.lambdaPower();
        boolean charm = false;
        for (Particle p : v.initial) {
            charm |= p.ledger[Particle.C] != 0 && p.ledger[Particle.BOT] == 0;
        }
        final String loop = v.flow.penguin() ? ", times a loop" : "";
        if (charm && !v.flow.penguin()) {
            if (n == 0) {
                return "Cabibbo-favored";
            }
            if (n == 2) {
                return "singly Cabibbo-suppressed";
            }
            if (n == 4) {
                return "doubly Cabibbo-suppressed";
            }
        }
        return (n == 0 ? "|V|² ≈ 1" : String.format(Locale.ROOT, "|V|² = %.2g ≈ λ%s", v.ckm2, superscript(n))) + loop;
    }

    static String wave(int l) {
        final String letters = "SPDFGHI";
        return (l < letters.length() ? letters.charAt(l) + "-wave" : "L = " + l) + " (L = " + l + ")";
    }

    /* ---- order-of-magnitude widths, to rank the channels of a decay */

    static final double ALPHA = 1 / 137.035999;
    static final double GF = 1.1663788e-11;
    static final double M_MU = 105.6583755;
    static final double GAMMA_MU = Particle.HBAR / 2.1969811e-6;
    static final double G_A = 1.2754;

    private static void estimate(Verdict v) {
        final Particle a = v.initial.get(0);
        final double m = a.mass;
        final int n = v.products.size();
        double w;
        switch (v.strength) {
            case STRONG, STRONG_SPIN, STRONG_OZI, ISOSPIN -> {
                if (n == 2) {
                    final int l = Math.max(v.lMin, 0);
                    double cg = Double.isNaN(v.cg2) ? 1 : v.cg2;
                    if (sameMultiplet(v.fin.get(0), v.fin.get(1))) {
                        // π⁺π⁻ is both |π⁺⟩|π⁻⟩ and |π⁻⟩|π⁺⟩ in isospin space.
                        cg *= 2;
                    }
                    w = 0.35 * v.pStar * barrier(l, v.pStar) * Math.min(cg, 1);
                } else if (n == 3) {
                    w = 0.044 * v.q * v.q / m;
                } else {
                    w = 0.005 * v.q * v.q * v.q / (m * m);
                }
                if (v.ozi) {
                    w *= v.oziFlavor == 's' ? 0.04 : v.oziFlavor == 'c' ? 1e-5 : 1e-6;
                } else if (a.hidden == 'c' || a.hidden == 'b') {
                    // Between quarkonia: the light hadrons come from soft gluons the small heavy pair radiates.
                    w *= 0.1;
                }
                if (v.strength == Strength.ISOSPIN) {
                    w *= 1e-3;
                }
                if (v.strength == Strength.STRONG_SPIN) {
                    // (Λ_QCD/m_Q)², Λ_QCD = 0.3 GeV.
                    w *= a.hidden == 'c' ? 0.04 : 0.004;
                }
            }
            case ELECTROMAGNETIC, EM_SECOND -> {
                final int photons = count(v.products, Particle::isPhoton);
                final int pairs = chargedLeptonPairs(v.products);
                if (n == 2 && photons == 1 && v.multipole != null) {
                    final char last = v.multipole.charAt(v.multipole.length() - 1);
                    final int l = Character.isDigit(last) ? last - '0' : 1;
                    w = ALPHA * Math.pow(v.pStar, 2 * l + 1) / Math.pow(m, 2 * l);
                } else if (n == 2 && photons == 2) {
                    final double f = 92.07;
                    w = ALPHA * ALPHA * m * m * m / (64 * Math.PI * Math.PI * Math.PI * f * f);
                } else if (n == 2 && pairs == 1) {
                    w = ALPHA * ALPHA * m * 0.1;
                } else if (photons == n) {
                    w = Math.pow(ALPHA, n) * m * 1e-3;
                } else {
                    w = ALPHA * 0.044 * v.q * v.q / m;
                    if (pairs > 0) {
                        w *= ALPHA / Math.PI;
                    }
                }
                if (v.strength == Strength.EM_SECOND) {
                    w *= ALPHA;
                }
            }
            case WEAK, WEAK_FCNC, WEAK_SECOND, CP_VIOLATING -> {
                final boolean leptonNeutrino = n == 2 && !Double.isNaN(v.helicity)
                    && (v.products.get(0).isNeutrino() || v.products.get(1).isNeutrino());
                if (Math.abs(a.pdg) == 24) {
                    w = GF * m * m * m / (6 * Math.sqrt(2) * Math.PI);
                } else if (a.pdg == 23 && n == 2) {
                    // Z → f f̄: (g_V² + g_A²) G_F m³ / (6√2π), with g_A = T₃ and g_V = T₃ − 2Q sin²θ_W.
                    final Particle f = v.products.get(0);
                    final double t3 = f.isNeutrino() ? 0.5 : -0.5;
                    final double q = f.isNeutrino() ? 0 : -1;
                    final double gv = t3 - 2 * q * 0.23122;
                    w = (gv * gv + t3 * t3) * GF * m * m * m / (6 * Math.sqrt(2) * Math.PI);
                } else if (a.pdg == 25 && n == 2 && v.products.get(0).isChargedLepton()) {
                    // H → ℓ⁺ℓ⁻: G_F m_ℓ² m_H β³ / (4√2π).
                    final double ml = v.products.get(0).mass;
                    final double beta = Math.sqrt(Math.max(1 - 4 * ml * ml / (m * m), 0));
                    w = GF * ml * ml * m * beta * beta * beta / (4 * Math.sqrt(2) * Math.PI);
                } else if (a.pdg == 25 || a.pdg == 23) {
                    w = Double.NaN;
                } else if (leptonNeutrino) {
                    final Particle l = v.products.get(0).isChargedLepton() ? v.products.get(0) : v.products.get(1);
                    final double f = decayConstant(a);
                    w = GF * GF * v.ckm2 * f * f * m * l.mass * l.mass * Math.pow(1 - (l.mass * l.mass) / (m * m), 2)
                        / (8 * Math.PI);
                } else if (v.semileptonic) {
                    // Sargent's rule: the energy left to the leptons, to the fifth power.
                    double hadrons = 0;
                    for (Particle p : v.products) {
                        if (p.isHadron()) {
                            hadrons += p.mass;
                        }
                    }
                    final double delta = m - hadrons;
                    w = GAMMA_MU * Math.pow(delta / M_MU, 5) * v.weight;
                    if (a.isFermion() && isospinPartner(a, v.products) != null) {
                        w *= 1 + 3 * G_A * G_A;
                    }
                } else {
                    w = GAMMA_MU * Math.pow(m / M_MU, 5) * v.weight;
                    if (n >= 3 && !a.isLepton()) {
                        w *= Math.pow(Math.max(v.q, 1e-6) / m, 2);
                    }
                    if (!Double.isNaN(v.helicity)) {
                        w *= v.helicity;
                    }
                }
                if (v.strength == Strength.WEAK_SECOND) {
                    w *= 1e-7;
                } else if (v.strength == Strength.CP_VIOLATING) {
                    w *= 5e-6;
                }
            }
            default -> w = Double.NaN;
        }
        v.log10Width = w > 0 ? Math.log10(w) : Double.NaN;
    }

    /** The Blatt–Weisskopf centrifugal barrier of a wave L at momentum p, for a hadron of radius 1 fm. */
    static double barrier(int l, double p) {
        final double z = (p / 197.327) * (p / 197.327);
        return switch (l) {
            case 0 -> 1;
            case 1 -> z / (1 + z);
            case 2 -> z * z / (9 + 3 * z + z * z);
            case 3 -> z * z * z / (225 + 45 * z + 6 * z * z + z * z * z);
            default -> Math.pow(z / (1 + z), l) * 1e-2;
        };
    }

    /** Two members of one isospin multiplet (π⁺ and π⁻, p and n). */
    static boolean sameMultiplet(Particle b, Particle c) {
        if (b == c || b.twoI <= 0 || b.twoI != c.twoI || b.twoJ != c.twoJ || b.kind != c.kind
            || Math.abs(b.mass - c.mass) > 20) {
            return false;
        }
        for (int k : new int[]{Particle.B3, Particle.S, Particle.C, Particle.BOT, Particle.TOP}) {
            if (b.ledger[k] != c.ledger[k]) {
                return false;
            }
        }
        return true;
    }

    /** The decay constant f of a pseudoscalar meson (MeV), as lattice QCD and the leptonic widths give it. */
    static double decayConstant(Particle a) {
        return switch (Math.abs(a.pdg)) {
            case 211 -> 130.2;
            case 321 -> 155.7;
            case 411 -> 212.0;
            case 431 -> 249.9;
            case 511, 521 -> 190.0;
            case 531 -> 230.3;
            case 541 -> 434.0;
            default -> 200.0;
        };
    }

    /** A product of the same multiplet as a (same baryon number, flavors and isospin): a beta decay, as n → p e ν̄. */
    private static Particle isospinPartner(Particle a, List<Particle> products) {
        if (!a.isHadron()) {
            return null;
        }
        for (Particle p : products) {
            if (p.isHadron() && p.twoI == a.twoI && p.ledger[Particle.B3] == a.ledger[Particle.B3]
                && p.ledger[Particle.S] == a.ledger[Particle.S] && p.ledger[Particle.C] == a.ledger[Particle.C]
                && p.ledger[Particle.BOT] == a.ledger[Particle.BOT] && Math.abs(a.mass - p.mass) < 20) {
                return p;
            }
        }
        return null;
    }

    /* ------------------------------------------------------------------ */
    /* Quantum numbers of states                                           */
    /* ------------------------------------------------------------------ */

    static BitSet isospinSet(List<Particle> ps) {
        BitSet s = new BitSet();
        s.set(0);
        for (Particle p : ps) {
            if (p.twoI < 0) {
                continue;
            }
            final BitSet n = new BitSet();
            for (int a = s.nextSetBit(0); a >= 0; a = s.nextSetBit(a + 1)) {
                for (int t = Math.abs(a - p.twoI); t <= a + p.twoI; t += 2) {
                    n.set(t);
                }
            }
            s = n;
        }
        return s;
    }

    static String isoText(BitSet s) {
        final List<String> out = new ArrayList<>();
        for (int t = s.nextSetBit(0); t >= 0; t = s.nextSetBit(t + 1)) {
            out.add(half(t));
        }
        return out.size() == 1 ? out.get(0) : "{" + String.join(", ", out) + "}";
    }

    /** G-parity of a state when every member has one, else null. */
    static Integer gParity(List<Particle> ps) {
        int g = 1;
        for (Particle p : ps) {
            if (p.gParity == 0) {
                return null;
            }
            g *= p.gParity;
        }
        return g;
    }

    /** C of a state of self-conjugate particles (photons included), else null. */
    static Integer cParity(List<Particle> ps) {
        int c = 1;
        for (Particle p : ps) {
            if (!p.selfConjugate() || p.cParity == 0) {
                return null;
            }
            c *= p.cParity;
        }
        return c;
    }

    /** C of a state where each same-flavor charged lepton pair stands for a virtual photon (C = −1). */
    static Integer cParityWithVirtualPhotons(List<Particle> ps) {
        final List<Particle> rest = new ArrayList<>(ps);
        int c = 1;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < rest.size() && !changed; i++) {
                final Particle l = rest.get(i);
                if (!l.isChargedLepton()) {
                    continue;
                }
                for (int k = i + 1; k < rest.size(); k++) {
                    if (rest.get(k) == l.anti) {
                        rest.remove(k);
                        rest.remove(i);
                        c = -c;
                        changed = true;
                        break;
                    }
                }
            }
        }
        final Integer r = cParity(rest);
        return r == null ? null : r * c;
    }

    /** CP of a spinless final state of a spinless particle, when it can be told without orbital momenta. */
    static Integer cpOfSpinless(List<Particle> ps) {
        for (Particle p : ps) {
            if (p.twoJ != 0) {
                return null;
            }
        }
        if (ps.size() == 2 && ps.get(0).anti == ps.get(1) && ps.get(0) != ps.get(1)) {
            return 1;
        }
        int cp = 1;
        for (Particle p : ps) {
            if (p.cp != 0) {
                cp *= p.cp;
            } else if (p.selfConjugate() && p.cParity != 0 && p.parity != 0) {
                cp *= p.cParity * p.parity;
            } else {
                return null;
            }
        }
        return cp;
    }

    /** Whether one of the particles carries flavor f (s, c, b), open or hidden. */
    static boolean carries(List<Particle> ps, char f) {
        final int q = Particle.QUARKS.indexOf(f);
        for (Particle p : ps) {
            if (p.net[q] != 0 || p.hidden == f || p.partialHidden == f) {
                return true;
            }
        }
        return false;
    }

    static int[] netQuarks(List<Particle> ps) {
        final int[] n = new int[6];
        for (Particle p : ps) {
            if (p.kind.hadronic()) {
                for (int i = 0; i < 6; i++) {
                    n[i] += p.net[i];
                }
            }
        }
        return n;
    }

    static int chargedLeptonPairs(List<Particle> ps) {
        int n = 0;
        for (int f = 0; f < 3; f++) {
            int minus = 0;
            int plus = 0;
            for (Particle p : ps) {
                if (p.isChargedLepton() && p.ledger[Particle.LE + f] != 0) {
                    if (p.ledger[Particle.LE + f] > 0) {
                        minus++;
                    } else {
                        plus++;
                    }
                }
            }
            n += Math.min(minus, plus);
        }
        return n;
    }

    static int neutrinoPairs(List<Particle> ps) {
        int n = 0;
        for (int f = 0; f < 3; f++) {
            int nu = 0;
            int bar = 0;
            for (Particle p : ps) {
                if (p.isNeutrino() && p.ledger[Particle.LE + f] != 0) {
                    if (p.ledger[Particle.LE + f] > 0) {
                        nu++;
                    } else {
                        bar++;
                    }
                }
            }
            n += Math.min(nu, bar);
        }
        return n;
    }

    static List<Particle> hadrons(List<Particle> ps) {
        final List<Particle> out = new ArrayList<>();
        for (Particle p : ps) {
            if (p.isHadron()) {
                out.add(p);
            }
        }
        return out;
    }

    static int count(List<Particle> ps, java.util.function.Predicate<Particle> f) {
        int n = 0;
        for (Particle p : ps) {
            if (f.test(p)) {
                n++;
            }
        }
        return n;
    }

    static List<Particle> concat(List<Particle> a, List<Particle> b) {
        final List<Particle> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    /**
     * ⟨j1 m1; j2 m2 | j m⟩, every argument doubled (so that half-integers are integers), by Racah's formula.
     */
    public static double clebsch(int j1, int m1, int j2, int m2, int j, int m) {
        if (m1 + m2 != m || j < Math.abs(j1 - j2) || j > j1 + j2 || Math.abs(m1) > j1 || Math.abs(m2) > j2
            || Math.abs(m) > j || ((j1 + m1) & 1) != 0 || ((j2 + m2) & 1) != 0 || ((j + m) & 1) != 0
            || ((j1 + j2 + j) & 1) != 0) {
            return 0;
        }
        final int a = (j1 + j2 - j) / 2;
        final int b = (j1 - j2 + j) / 2;
        final int c = (-j1 + j2 + j) / 2;
        final int d = (j1 + j2 + j) / 2 + 1;
        double pre = Math.sqrt((j + 1) * fact(a) * fact(b) * fact(c) / fact(d));
        pre *= Math.sqrt(fact((j + m) / 2) * fact((j - m) / 2) * fact((j1 - m1) / 2) * fact((j1 + m1) / 2)
            * fact((j2 - m2) / 2) * fact((j2 + m2) / 2));
        double sum = 0;
        for (int k = 0; k <= 100; k++) {
            final int e1 = a - k;
            final int e2 = (j1 - m1) / 2 - k;
            final int e3 = (j2 + m2) / 2 - k;
            final int e4 = (j - j2 + m1) / 2 + k;
            final int e5 = (j - j1 - m2) / 2 + k;
            if (e1 < 0 || e2 < 0 || e3 < 0) {
                break;
            }
            if (e4 < 0 || e5 < 0) {
                continue;
            }
            sum += ((k & 1) == 0 ? 1 : -1) / (fact(k) * fact(e1) * fact(e2) * fact(e3) * fact(e4) * fact(e5));
        }
        return pre * sum;
    }

    private static double fact(int n) {
        double f = 1;
        for (int i = 2; i <= n; i++) {
            f *= i;
        }
        return f;
    }

    /* ------------------------------------------------------------------ */
    /* Words                                                               */
    /* ------------------------------------------------------------------ */

    static String ledgerWord(int k) {
        return switch (k) {
            case Particle.Q3 -> "charge";
            case Particle.B3 -> "baryon number";
            case Particle.LE -> "electron number";
            case Particle.LMU -> "muon number";
            case Particle.LTAU -> "tau number";
            case Particle.S -> "strangeness";
            case Particle.C -> "charm";
            case Particle.BOT -> "bottomness";
            case Particle.TOP -> "topness";
            default -> "?";
        };
    }

    static String ledgerSymbol(int k) {
        return switch (k) {
            case Particle.Q3 -> "Q";
            case Particle.B3 -> "B";
            case Particle.LE -> "Lₑ";
            case Particle.LMU -> "L_μ";
            case Particle.LTAU -> "L_τ";
            case Particle.S -> "S";
            case Particle.C -> "C";
            case Particle.BOT -> "B′";
            case Particle.TOP -> "T";
            default -> "?";
        };
    }

    static String ledgerValue(int k, int v) {
        if (k == Particle.Q3 || k == Particle.B3) {
            return Particle.thirds(v);
        }
        return v > 0 ? "+" + v : v < 0 ? "−" + (-v) : "0";
    }

    static String half(int twice) {
        if (twice % 2 == 0) {
            return String.valueOf(twice / 2).replace('-', '−');
        }
        return (twice < 0 ? "−" : "") + Math.abs(twice) + "/2";
    }

    static String sign(int s) {
        return s > 0 ? "+" : "−";
    }

    static String superscript(int n) {
        final String digits = "⁰¹²³⁴⁵⁶⁷⁸⁹";
        final StringBuilder b = new StringBuilder();
        for (char c : String.valueOf(Math.abs(n)).toCharArray()) {
            b.append(digits.charAt(c - '0'));
        }
        return (n < 0 ? "⁻" : "") + b;
    }

    static String mev(double v) {
        if (Double.isNaN(v)) {
            return "?";
        }
        final double a = Math.abs(v);
        if (a >= 100) {
            return String.format(Locale.ROOT, "%.1f", v);
        }
        if (a >= 1) {
            return String.format(Locale.ROOT, "%.2f", v);
        }
        return String.format(Locale.ROOT, "%.3g", v);
    }

    /**
     * The verdict in words: the interaction that takes the process and how, the energy it has, what it keeps and what
     * it changes, what each interaction says of it, and for a decay the estimate of its rate beside the measured one.
     */
    public static List<String> explain(Verdict v) {
        final List<String> out = new ArrayList<>();
        out.add(v.text());
        out.add(row("verdict", verdictWords(v)));
        if (v.decay) {
            final Particle a = v.initial.get(0);
            if (v.closed) {
                out.add(row("energy", "closed: the products weigh " + mev(v.sumMasses) + " MeV, "
                    + mev(v.sumMasses - a.mass) + " MeV more than " + a.display));
            } else if (!Double.isNaN(v.q)) {
                String e = "Q = " + mev(v.q) + " MeV released";
                if (!Double.isNaN(v.pStar)) {
                    e += ", p* = " + mev(v.pStar) + " MeV";
                }
                if (v.lMin >= 0) {
                    e += ", " + wave(v.lMin);
                }
                out.add(row("energy", e));
            }
        } else if (v.initial.size() == 2) {
            final Particle a = v.initial.get(0);
            final Particle b = v.initial.get(1);
            if (v.sumMasses <= a.mass + b.mass) {
                out.add(row("energy", "the products weigh less than " + text(v.initial) + " (" + mev(v.sumMasses)
                    + " MeV): it goes at rest"));
            } else {
                final double e = Kinematics.thresholdEnergy(a.mass, b.mass, v.sumMasses);
                out.add(row("energy", "threshold √s = " + Retrosynthesis.gev(v.sumMasses) + " GeV; " + a.display
                    + " on " + b.display + " at rest needs a beam of " + Retrosynthesis.gev(Kinematics.momentum(e, a.mass))
                    + " GeV/c"));
            }
        }
        if (v.before != null && v.after != null) {
            final List<String> kept = new ArrayList<>();
            final List<String> changed = new ArrayList<>();
            for (int k = 0; k < Particle.LEDGER; k++) {
                final int d = v.after[k] - v.before[k];
                if (d != 0) {
                    changed.add(ledgerSymbol(k) + " by " + ledgerValue(k, d));
                } else if (v.before[k] != 0 || k <= Particle.LTAU) {
                    kept.add(ledgerSymbol(k));
                }
            }
            out.add(row("kept", String.join(", ", kept)));
            if (!changed.isEmpty()) {
                out.add(row("changed", String.join(", ", changed)));
            }
        }
        for (String a : v.absolute) {
            out.add(row("broken", a));
        }
        for (Interaction i : Interaction.values()) {
            final Judgement j = v.by.get(i);
            if (j == null) {
                continue;
            }
            if (j.allowed) {
                out.add(row(i.word(), "allowed"));
            } else {
                out.add(row(i.word(), "forbidden: " + j.why.get(0)));
                for (int k = 1; k < j.why.size(); k++) {
                    out.add(row("", "and " + j.why.get(k)));
                }
            }
            for (String n : j.notes) {
                out.add(row("", n));
            }
        }
        if (v.decay && v.possible() && !Double.isNaN(v.log10Width)) {
            final Particle a = v.initial.get(0);
            final double g = Math.pow(10, v.log10Width);
            String e = "Γ ~ " + DecayOracle.sci(g) + " MeV for this channel alone";
            for (Particle.Mode m : a.modes) {
                if (!m.isInclusive() && DecayOracle.sameProducts(ParticleCatalog.products(m), v.products)
                    && a.width > 0 && !Double.isNaN(a.width)) {
                    e += "; measured " + DecayOracle.sci(a.width * m.fraction()) + " MeV (Γ × B, B = "
                        + (m.fraction() >= 1e-3 ? Retrosynthesis.percent(m.fraction()) : DecayOracle.sci(m.fraction()))
                        + ")";
                }
            }
            out.add(row("estimate", e));
        }
        return out;
    }

    /** The class and the mechanism, without saying a word twice: "weak: flavor-changing neutral current: …". */
    private static String verdictWords(Verdict v) {
        final String word = v.strength.word();
        final String how = v.mechanism == null ? "" : v.mechanism;
        if (how.isEmpty() || how.equals(word)) {
            return word;
        }
        if (how.startsWith(word)) {
            return how;
        }
        final int comma = word.indexOf(", ");
        if (comma > 0 && how.startsWith(word.substring(comma + 2))) {
            return word.substring(0, comma) + ": " + how;
        }
        return word + ": " + how;
    }

    private static String row(String label, String value) {
        return "  " + Retrosynthesis.pad(label, 17) + value;
    }

    /**
     * Particles in the order physics writes them: baryons, then mesons (heavier first), the W, Z and Higgs bosons,
     * charged leptons, neutrinos, photons; charged before neutral.
     */
    public static List<Particle> conventional(List<Particle> ps) {
        final List<Particle> out = new ArrayList<>(ps);
        out.sort(java.util.Comparator.comparingInt(SelectionRules::rank)
            .thenComparing(java.util.Comparator.comparingDouble((Particle p) -> p.mass).reversed())
            .thenComparing(java.util.Comparator.comparingInt((Particle p) -> Math.abs(p.ledger[Particle.Q3])).reversed())
            .thenComparing(java.util.Comparator.comparingInt((Particle p) -> p.ledger[Particle.Q3]).reversed())
            .thenComparing(java.util.Comparator.comparingInt((Particle p) -> p.pdg).reversed()));
        // Within an isospin multiplet the charged come first, the positive before the negative: π⁺ π⁻ π⁰, K⁺ K⁰.
        for (boolean moved = true; moved; ) {
            moved = false;
            for (int i = 0; i + 1 < out.size(); i++) {
                final Particle a = out.get(i);
                final Particle b = out.get(i + 1);
                if (sameMultiplet(a, b) && chargeOrder(a) > chargeOrder(b)) {
                    out.set(i, b);
                    out.set(i + 1, a);
                    moved = true;
                }
            }
        }
        return out;
    }

    private static int chargeOrder(Particle p) {
        final int q = p.ledger[Particle.Q3];
        return q > 0 ? 0 : q < 0 ? 1 : 2;
    }

    private static int rank(Particle p) {
        return switch (p.kind) {
            case BARYON -> 0;
            case MESON -> 1;
            case QUARK -> 2;
            case GAUGE -> p.isPhoton() ? 6 : 3;
            case HIGGS -> 3;
            case LEPTON -> 4;
            case NEUTRINO -> 5;
        };
    }

    /** Particles in physics' writing, separated by spaces: "K⁻ p". */
    public static String text(List<Particle> ps) {
        final List<String> out = new ArrayList<>();
        for (Particle p : ps) {
            out.add(p.display);
        }
        return String.join(" ", out);
    }
}
