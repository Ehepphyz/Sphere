package com.sphere.core.particles;

import java.util.ArrayList;
import java.util.List;

/**
 * The weak interaction seen from the quarks: which emissions or absorptions of a W boson turn the quarks of the
 * hadrons before into those after. Each W vertex turns one up-type quark (u, c, t) into one down-type quark
 * (d, s, b) or back, with the strength |V_ij|² of the Cabibbo–Kobayashi–Maskawa matrix; a decay at first order has
 * two vertices, one where the W is emitted and one where it ends (in a lepton pair, or in a quark pair).
 *
 * <p>Only net quark numbers are used (quarks minus antiquarks), so a quark-antiquark pair made and carried off in
 * the same meson is invisible here, as it is to the conservation laws.
 */
public final class QuarkFlow {

    private QuarkFlow() {
    }

    static final int[] UP = {Particle.QU, Particle.QC, Particle.QT};
    static final int[] DOWN = {Particle.QD, Particle.QS, Particle.QB};

    /** |V_ij|, rows u c t, columns d s b: the Particle Data Group's 2024 averages. */
    static final double[][] V = {
        {0.97367, 0.22431, 0.00382},
        {0.221, 0.975, 0.0411},
        {0.0086, 0.0415, 1.010},
    };

    /** The Wolfenstein parameter λ = |V_us|, the unit in which a suppression is counted. */
    public static final double LAMBDA = 0.22431;

    /** Quark masses (MeV, MS-bar at 2 GeV for u d s, pole-like for the heavy ones): which way a transition goes. */
    static final double[] MASS = {4.7, 2.16, 93.5, 1273, 4183, 172570};

    static final String NAMES = "duscbt";

    /**
     * One W vertex. sign +1: the hadrons gain an up-type quark and lose a down-type one (d_j → u_i, a W⁻ emitted, or
     * ū_i → d̄_j); sign -1: they lose an up-type quark and gain a down-type one (u_i → d_j, a W⁺ emitted, or d̄_j → ū_i).
     */
    public record Vertex(int up, int down, int sign) {
        double ckm2() {
            final double v = V[index(UP, up)][index(DOWN, down)];
            return v * v;
        }

        /** The W charge leaving the hadrons at this vertex: −1 for sign +1, +1 for sign -1. */
        int wCharge() {
            return -sign;
        }
    }

    /**
     * A way of joining the flavors before and after: its vertices, the product of their |V|², the weight it was chosen
     * by (|V|² times the cost of a loop) and the quark that runs in the loop (-1 for a tree diagram).
     */
    public record Match(List<Vertex> vertices, double ckm2, double weight, int loop) {
        Match(List<Vertex> vertices, double ckm2) {
            this(vertices, ckm2, ckm2, -1);
        }

        public boolean penguin() {
            return loop >= 0;
        }

        /** n in |V|² ≈ λⁿ: 0 for Cabibbo-favored, 2 for once suppressed, 4 for twice. */
        public int lambdaPower() {
            if (ckm2 <= 0) {
                return 99;
            }
            return (int) Math.round(Math.log(ckm2) / Math.log(LAMBDA));
        }
    }

    private static int index(int[] set, int q) {
        for (int i = 0; i < set.length; i++) {
            if (set[i] == q) {
                return i;
            }
        }
        throw new IllegalArgumentException("quark " + q);
    }

    static boolean zero(int[] dn) {
        for (int v : dn) {
            if (v != 0) {
                return false;
            }
        }
        return true;
    }

    /** The single vertex that makes this change of net quark numbers, or null. */
    public static Match one(int[] dn) {
        for (int u : UP) {
            for (int d : DOWN) {
                for (int s = -1; s <= 1; s += 2) {
                    if (equals(dn, vector(u, d, s))) {
                        final Vertex v = new Vertex(u, d, s);
                        return new Match(List.of(v), v.ckm2());
                    }
                }
            }
        }
        return null;
    }

    /** What a loop (a penguin, a box) costs against a tree diagram, in rate: about α_s/(4π) times logarithms. */
    static final double LOOP = 0.03;

    /**
     * The strongest pair of vertices of opposite W charge that make this change, or null. When both vertices share
     * a quark that no product carries, that quark cannot be a real line of the decay: it runs in a loop (a penguin)
     * and the pair costs a loop factor more.
     */
    public static Match two(int[] dn, java.util.function.IntPredicate available) {
        Match best = null;
        for (int u1 : UP) {
            for (int d1 : DOWN) {
                for (int u2 : UP) {
                    for (int d2 : DOWN) {
                        final int[] v = vector(u1, d1, 1);
                        final int[] w = vector(u2, d2, -1);
                        final int[] sum = new int[6];
                        for (int i = 0; i < 6; i++) {
                            sum[i] = v[i] + w[i];
                        }
                        if (!equals(sum, dn)) {
                            continue;
                        }
                        final Vertex a = new Vertex(u1, d1, 1);
                        final Vertex b = new Vertex(u2, d2, -1);
                        final double c = a.ckm2() * b.ckm2();
                        int loop = -1;
                        if (u1 == u2 && !available.test(u1)) {
                            loop = u1;
                        } else if (d1 == d2 && !available.test(d1)) {
                            loop = d1;
                        }
                        final double weight = loop >= 0 ? c * LOOP : c;
                        if (best == null || weight > best.weight) {
                            best = new Match(List.of(a, b), c, weight, loop);
                        }
                    }
                }
            }
        }
        return best;
    }

    private static int[] vector(int up, int down, int sign) {
        final int[] v = new int[6];
        v[up] += sign;
        v[down] -= sign;
        return v;
    }

    private static boolean equals(int[] a, int[] b) {
        for (int i = 0; i < 6; i++) {
            if (a[i] != b[i]) {
                return false;
            }
        }
        return true;
    }

    /* ------------------------------------------------------------------ */
    /* Words                                                               */
    /* ------------------------------------------------------------------ */

    static String quark(int q, boolean bar) {
        return NAMES.charAt(q) + (bar ? "\u0304" : "");
    }

    /**
     * The vertices in words, the decaying quark first: "c → s W⁺, W⁺ → u d̄". initialNet is the net quark content
     * of what decays (or meets), to tell a quark that turns into another from a pair that a W makes.
     */
    public static String describe(Match m, int[] initialNet) {
        if (m == null) {
            return "";
        }
        if (m.penguin()) {
            return penguin(m, initialNet);
        }
        final List<Vertex> vs = new ArrayList<>(m.vertices());
        // The primary vertex: the one whose decaying quark (or antiquark) is in the initial state and the heaviest.
        int primary = -1;
        double heaviest = -1;
        for (int i = 0; i < vs.size(); i++) {
            final double f = decayingMass(vs.get(i), initialNet);
            if (f > heaviest) {
                heaviest = f;
                primary = i;
            }
        }
        final List<String> parts = new ArrayList<>();
        if (primary >= 0) {
            parts.add(transition(vs.get(primary), initialNet));
        }
        for (int i = 0; i < vs.size(); i++) {
            if (i != primary) {
                parts.add(pair(vs.get(i)));
            }
        }
        return String.join(", ", parts);
    }

    /** The mass of the quark that decays at this vertex, if it is in the initial state, else -1. */
    private static double decayingMass(Vertex v, int[] net) {
        double best = -1;
        if (v.sign > 0) {
            // d_j → u_i (quark d_j present) or ū_i → d̄_j (antiquark ū_i present)
            if (net[v.down] > 0 && MASS[v.down] > MASS[v.up]) {
                best = Math.max(best, MASS[v.down]);
            }
            if (net[v.up] < 0 && MASS[v.up] > MASS[v.down]) {
                best = Math.max(best, MASS[v.up]);
            }
        } else {
            // u_i → d_j (quark u_i present) or d̄_j → ū_i (antiquark d̄_j present)
            if (net[v.up] > 0 && MASS[v.up] > MASS[v.down]) {
                best = Math.max(best, MASS[v.up]);
            }
            if (net[v.down] < 0 && MASS[v.down] > MASS[v.up]) {
                best = Math.max(best, MASS[v.down]);
            }
        }
        return best;
    }

    private static String transition(Vertex v, int[] net) {
        final String w = v.wCharge() > 0 ? "W⁺" : "W⁻";
        if (v.sign > 0) {
            if (net[v.down] > 0 && MASS[v.down] > MASS[v.up]) {
                return quark(v.down, false) + " → " + quark(v.up, false) + " " + w;
            }
            return quark(v.up, true) + " → " + quark(v.down, true) + " " + w;
        }
        if (net[v.up] > 0 && MASS[v.up] > MASS[v.down]) {
            return quark(v.up, false) + " → " + quark(v.down, false) + " " + w;
        }
        return quark(v.down, true) + " → " + quark(v.up, true) + " " + w;
    }

    /**
     * The vertices of a reaction in words, each a quark of the initial state turned into another ("d → u"), without
     * the direction of the W, which is exchanged rather than emitted.
     */
    public static String describeExchange(Match m, int[] initialNet) {
        if (m == null) {
            return "";
        }
        if (m.penguin()) {
            return penguin(m, initialNet);
        }
        final List<String> parts = new ArrayList<>();
        for (Vertex v : m.vertices()) {
            if (v.sign > 0) {
                // The hadrons gain up-type v.up and lose down-type v.down.
                if (initialNet[v.down] > 0) {
                    parts.add(quark(v.down, false) + " → " + quark(v.up, false));
                } else if (initialNet[v.up] < 0) {
                    parts.add(quark(v.up, true) + " → " + quark(v.down, true));
                } else {
                    parts.add(quark(v.up, false) + " " + quark(v.down, true) + " made");
                }
            } else {
                if (initialNet[v.up] > 0) {
                    parts.add(quark(v.up, false) + " → " + quark(v.down, false));
                } else if (initialNet[v.down] < 0) {
                    parts.add(quark(v.down, true) + " → " + quark(v.up, true));
                } else {
                    parts.add(quark(v.down, false) + " " + quark(v.up, true) + " made");
                }
            }
        }
        return String.join(", ", parts);
    }

    /** A penguin in words: "b̄ → s̄ through a loop of t quarks and a W (penguin)". */
    private static String penguin(Match m, int[] net) {
        final Vertex a = m.vertices().get(0);
        final Vertex b = m.vertices().get(1);
        final String loopName = String.valueOf(NAMES.charAt(m.loop()));
        final int lose;
        final int gain;
        if (a.up == b.up) {
            // The down-type quarks are the external ones: a loses a.down, b gains b.down.
            lose = a.down;
            gain = b.down;
        } else {
            // The up-type quarks are the external ones: a gains a.up, b loses b.up.
            lose = b.up;
            gain = a.up;
        }
        final String t = net[lose] > 0 ? quark(lose, false) + " → " + quark(gain, false)
            : net[gain] < 0 ? quark(gain, true) + " → " + quark(lose, true)
            : quark(lose, false) + " → " + quark(gain, false);
        return t + " through a loop of " + loopName + " quarks and a W (penguin)";
    }

    /** A vertex where a W turns into a quark pair (or one is absorbed): "W⁺ → u d̄". */
    private static String pair(Vertex v) {
        // sign +1: the hadrons gain u_i and lose d_j: a W⁺ absorbed... seen as W⁺ → u_i d̄_j.
        if (v.sign > 0) {
            return "W⁺ → " + quark(v.up, false) + " " + quark(v.down, true);
        }
        return "W⁻ → " + quark(v.down, false) + " " + quark(v.up, true);
    }
}
