package com.sphere.core.particles;

import com.sphere.core.particles.Particle.Mode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Predicate;

/**
 * Decays in flight, generated from the catalog.
 *
 * <ul>
 *   <li>Which way each unstable particle decays: its measured modes, as trees down to the particles not decayed
 *       further ({@link Expander}).</li>
 *   <li>At what mass a short-lived state is made: its line shape, a relativistic Breit–Wigner whose width grows with
 *       the decay momentum as q^(2L+1), L the lowest orbital momentum the selection rules allow, with Blatt–Weisskopf
 *       barriers; a state made in a two-body decay also takes the phase space it leaves.</li>
 *   <li>How the momenta share out: n-body phase space by the GENBOD method of CERNLIB, which ROOT's TGenPhaseSpace
 *       also follows, each decay then boosted into the laboratory.</li>
 *   <li>How far a particle flies before it decays: βγcτ, drawn from the exponential.</li>
 * </ul>
 *
 * Shapes are those of phase space: resonant substructure is followed where the catalog lists it (D⁺s → φπ⁺, φ → K⁺K⁻),
 * not otherwise, and form factors and spin correlations are not modeled.
 */
public final class DecayGenerator {

    /** A tree's node that is not decayed further. */
    public static final int TERMINAL = -1;
    /** A K⁰ or K̄⁰ that leaves as a K⁰S or a K⁰L: not a decay, the same momentum under another name. */
    public static final int FLAVOR = -2;

    /** Barrier radius of the Blatt–Weisskopf factors, 3 GeV⁻¹ (0.6 fm), in MeV⁻¹. */
    static final double RADIUS = 3.0e-3;
    /** The speed of light in mm/s, for flight lengths in mm. */
    static final double C_MM = 2.99792458e11;
    /** A state narrower than this fraction of its mass is made at its mass. */
    private static final double NARROW = 1e-6;
    /** Line shapes reach this many widths above the mass, half the mass at most, tapering over their last third. */
    private static final double REACH = 15;
    /** Points of a tabulated line shape. */
    private static final int TABLE = 1600;

    private final SplittableRandom random;
    private final Map<String, double[][]> shapes = new HashMap<>();
    private final Map<String, Integer> orbital = new HashMap<>();

    public DecayGenerator(long seed) {
        random = new SplittableRandom(seed);
    }

    public double uniform() {
        return random.nextDouble();
    }

    /* ---- trees ------------------------------------------------------------------------------------------------ */

    /** One way a particle decays, down to the particles that are not decayed further. */
    public static final class Node {
        public final Particle particle;
        /** An index into the particle's modes; TERMINAL or FLAVOR. */
        public final int mode;
        public final Node[] kids;
        /** The product of the fractions of every decay in the tree. */
        public final double probability;

        Node(Particle particle, int mode, Node[] kids, double probability) {
            this.particle = particle;
            this.mode = mode;
            this.kids = kids;
            this.probability = probability;
        }

        public boolean terminal() {
            return mode == TERMINAL;
        }

        /** The particles at the ends of the tree, left to right. */
        public List<Node> leaves() {
            final List<Node> out = new ArrayList<>();
            collect(this, out);
            return out;
        }

        private static void collect(Node n, List<Node> out) {
            if (n.terminal()) {
                out.add(n);
                return;
            }
            for (Node k : n.kids) {
                collect(k, out);
            }
        }

        /** The tree as text: "B⁺ → J/ψ(μ⁺μ⁻) K⁺". */
        public String text() {
            if (terminal()) {
                return particle.display;
            }
            if (mode == FLAVOR) {
                return kids[0].nested();
            }
            final StringBuilder b = new StringBuilder(particle.display).append(" →");
            for (Node k : kids) {
                b.append(' ').append(k.nested());
            }
            return b.toString();
        }

        /** A daughter in a tree's text: its own decay in parentheses, if it decays. */
        String nested() {
            if (terminal()) {
                return particle.display;
            }
            if (mode == FLAVOR) {
                return kids[0].nested();
            }
            final StringBuilder b = new StringBuilder(particle.display).append('(');
            for (int i = 0; i < kids.length; i++) {
                b.append(i > 0 ? " " : "").append(kids[i].nested());
            }
            return b.append(')').toString();
        }

        /** Names and modes: two trees with the same key decay the same way. */
        public String key() {
            if (terminal()) {
                return particle.name;
            }
            final StringBuilder b = new StringBuilder(particle.name).append('#').append(mode).append('[');
            for (Node k : kids) {
                b.append(k.key()).append(',');
            }
            return b.append(']').toString();
        }

        /** The least mass the tree can be made at: the masses of its ends. */
        public double threshold() {
            if (terminal()) {
                return particle.mass;
            }
            double s = 0;
            for (Node k : kids) {
                s += k.threshold();
            }
            return mode == FLAVOR ? particle.mass : s;
        }
    }

    /** Every way particles decay down to the ones a predicate keeps whole, remembered per particle. */
    public static final class Expander {
        /** Trees less probable than this, against the most probable of the same mode, are dropped. */
        private static final double FLOOR = 1e-4;
        /** At most this many trees per particle. */
        private static final int CAP = 300;

        private final Predicate<Particle> whole;
        private final Map<Particle, List<Node>> memo = new HashMap<>();

        public Expander(Predicate<Particle> whole) {
            this.whole = whole;
        }

        /** The particle kept whole when the predicate says so, else each way it decays, most probable first. */
        public List<Node> of(Particle p) {
            if (whole.test(p)) {
                return List.of(new Node(p, TERMINAL, new Node[0], 1));
            }
            return decays(p);
        }

        /** Each way the particle decays (even one the predicate would keep whole), most probable first. */
        public List<Node> decays(Particle p) {
            final List<Node> known = memo.get(p);
            if (known != null) {
                return known;
            }
            memo.put(p, List.of());
            final List<Node> out = new ArrayList<>();
            if (flavorKaon(p)) {
                for (String n : new String[]{"K_S0", "K_L0"}) {
                    for (Node k : of(ParticleCatalog.find(n))) {
                        out.add(new Node(p, FLAVOR, new Node[]{k}, 0.5 * k.probability));
                    }
                }
            } else {
                for (int i = 0; i < p.modes.size(); i++) {
                    final Mode m = p.modes.get(i);
                    if (m.isInclusive()) {
                        continue;
                    }
                    for (Node[] kids : products(ParticleCatalog.products(m))) {
                        double pr = m.fraction();
                        for (Node k : kids) {
                            pr *= k.probability;
                        }
                        out.add(new Node(p, i, kids, pr));
                    }
                }
            }
            out.sort(Comparator.comparingDouble((Node n) -> -n.probability));
            final List<Node> kept = List.copyOf(out.size() > CAP ? out.subList(0, CAP) : out);
            memo.put(p, kept);
            return kept;
        }

        /** The ways a list of products decays together, the improbable ones dropped. */
        private List<Node[]> products(List<Particle> ps) {
            List<Node[]> combos = new ArrayList<>();
            combos.add(new Node[0]);
            for (Particle q : ps) {
                final List<Node> alts = of(q);
                if (alts.isEmpty()) {
                    return List.of();
                }
                final List<Node[]> next = new ArrayList<>();
                for (Node[] c : combos) {
                    for (Node a : alts) {
                        final Node[] d = Arrays.copyOf(c, c.length + 1);
                        d[c.length] = a;
                        next.add(d);
                    }
                }
                next.sort(Comparator.comparingDouble(DecayGenerator::product).reversed());
                final double best = next.isEmpty() ? 0 : product(next.get(0));
                combos = new ArrayList<>();
                for (Node[] d : next) {
                    if (product(d) >= FLOOR * best && combos.size() < CAP) {
                        combos.add(d);
                    }
                }
            }
            return combos;
        }
    }

    private static double product(Node[] kids) {
        double p = 1;
        for (Node k : kids) {
            p *= k.probability;
        }
        return p;
    }

    /** A K⁰ or K̄⁰: a flavor state, seen as a K⁰S or a K⁰L. */
    static boolean flavorKaon(Particle p) {
        return Math.abs(p.pdg) == 311;
    }

    /* ---- generated particles ------------------------------------------------------------------------------------ */

    /** A particle generated in the laboratory. */
    public static final class Track {
        public final Node node;
        public final Particle particle;
        /** px, py, pz, E in MeV. */
        public final double[] p;
        /** The mass it was made at, MeV. */
        public final double mass;
        /** Where it was made: x, y, z, ct in mm. */
        public final double[] start;
        /** Where it decayed; null for a particle not decayed. */
        public double[] end;
        public final List<Track> kids = new ArrayList<>(3);

        Track(Node node, double[] p, double mass, double[] start) {
            this.node = node;
            this.particle = node.particle;
            this.p = p;
            this.mass = mass;
            this.start = start;
        }

        public double momentum() {
            return Math.sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]);
        }

        /** The tracks at the ends of the tree, in the order of the tree's leaves. */
        public List<Track> leaves() {
            final List<Track> out = new ArrayList<>();
            collect(this, out);
            return out;
        }

        private static void collect(Track t, List<Track> out) {
            if (t.kids.isEmpty()) {
                out.add(t);
                return;
            }
            for (Track k : t.kids) {
                collect(k, out);
            }
        }
    }

    /** The tree decayed once: its top particle with this momentum (MeV/c) along a random direction, made at the origin. */
    public Track decay(Node root, double momentum) {
        final double m = topMass(root);
        final double cz = 2 * uniform() - 1;
        final double sz = Math.sqrt(Math.max(0, 1 - cz * cz));
        final double phi = 2 * Math.PI * uniform();
        final double[] p = {momentum * sz * Math.cos(phi), momentum * sz * Math.sin(phi), momentum * cz,
            Math.sqrt(momentum * momentum + m * m)};
        final Track t = new Track(root, p, m, new double[4]);
        unfold(t);
        return t;
    }

    /** The tree decayed once from a given four-momentum and starting point; the mass is the four-momentum's. */
    public Track decay(Node root, double[] p4, double[] start) {
        final double m = Math.sqrt(Math.max(0, p4[3] * p4[3] - p4[0] * p4[0] - p4[1] * p4[1] - p4[2] * p4[2]));
        final Track t = new Track(root, p4.clone(), m, start.clone());
        unfold(t);
        return t;
    }

    /** The mass a tree's top particle is made at: drawn from its line shape when it has a width. */
    public double topMass(Node root) {
        if (root.terminal() || root.mode == FLAVOR || !wide(root.particle)) {
            return root.particle.mass;
        }
        return draw(root, bottom(root), top(root));
    }

    /** Where a state's line shape ends: 15 widths above its mass (or its threshold), half its mass at most. */
    static double top(Node n) {
        final Particle p = n.particle;
        return Math.max(p.mass, n.threshold()) + Math.min(REACH * p.width, 0.5 * p.mass);
    }

    /**
     * Where a state's line shape starts: 15 widths below its mass, or its threshold when that is nearer. Far from the
     * pole a Breit–Wigner tail stops describing anything (an ηc would otherwise reach down to two photons at rest).
     */
    static double bottom(Node n) {
        return Math.max(n.threshold(), n.particle.mass - REACH * n.particle.width);
    }

    private void unfold(Track t) {
        final Node n = t.node;
        if (n.terminal()) {
            return;
        }
        if (n.mode == FLAVOR) {
            t.end = t.start.clone();
            final Track k = new Track(n.kids[0], t.p.clone(), t.mass, t.start.clone());
            t.kids.add(k);
            unfold(k);
            return;
        }
        t.end = flight(t);
        final double[] masses = kidMasses(t.mass, n.kids);
        final double[][] rest = phaseSpace(t.mass, masses);
        for (int i = 0; i < n.kids.length; i++) {
            boost(rest[i], t.p, t.mass);
            final Track k = new Track(n.kids[i], rest[i], masses[i], t.end.clone());
            t.kids.add(k);
            unfold(k);
        }
    }

    /** Where a particle decays: a flight βγcτ long on average, along its momentum. */
    private double[] flight(Track t) {
        final double tau = lifetime(t.particle);
        final double p = t.momentum();
        final double[] end = t.start.clone();
        if (!(tau > 0) || t.mass <= 0) {
            return end;
        }
        if (p == 0) {
            // at rest it decays where it is, later
            end[3] += C_MM * tau * -Math.log(1 - uniform());
            return end;
        }
        final double length = p / t.mass * C_MM * tau * -Math.log(1 - uniform());
        for (int i = 0; i < 3; i++) {
            end[i] += length * t.p[i] / p;
        }
        end[3] += length * t.p[3] / p;
        return end;
    }

    /** The mean life in seconds, from the width when the catalog gives no lifetime; 0 when neither is known. */
    static double lifetime(Particle p) {
        if (!Double.isNaN(p.lifetime) && !Double.isInfinite(p.lifetime)) {
            return p.lifetime;
        }
        if (p.width > 0) {
            return 6.582119569e-22 / p.width;
        }
        return 0;
    }

    /* ---- masses -------------------------------------------------------------------------------------------------- */

    static boolean wide(Particle p) {
        return p.width > 0 && p.width > NARROW * p.mass;
    }

    /** The daughters' masses for a parent of mass m: drawn from their line shapes, phase space allowing. */
    double[] kidMasses(double m, Node[] kids) {
        final double[] least = new double[kids.length];
        double sum = 0;
        boolean anyWide = false;
        for (int i = 0; i < kids.length; i++) {
            least[i] = kids[i].terminal() || kids[i].mode == FLAVOR ? kids[i].particle.mass : kids[i].threshold();
            sum += least[i];
            anyWide |= !kids[i].terminal() && kids[i].mode != FLAVOR && wide(kids[i].particle);
        }
        final double[] out = new double[kids.length];
        if (!anyWide) {
            for (int i = 0; i < kids.length; i++) {
                out[i] = kids[i].particle.mass;
            }
            return fit(out, m, least);
        }
        for (int attempt = 0; attempt < 400; attempt++) {
            double total = 0;
            for (int i = 0; i < kids.length; i++) {
                final Node k = kids[i];
                if (!k.terminal() && k.mode != FLAVOR && wide(k.particle)) {
                    out[i] = draw(k, least[i], m - (sum - least[i]));
                } else {
                    out[i] = k.particle.mass;
                }
                total += out[i];
            }
            if (total >= m) {
                continue;
            }
            if (kids.length == 2) {
                // The phase space the two-body decay leaves: q at these masses against q at the least ones.
                final double q = Kinematics.pStar(m, out[0], out[1]);
                final double qMax = Kinematics.pStar(m, least[0], least[1]);
                if (qMax > 0 && uniform() * qMax > q) {
                    continue;
                }
            }
            return out;
        }
        return fit(out, m, least);
    }

    /** Masses squeezed below the parent's, when the drawn ones do not fit (a state made at the edge of its phase space). */
    private static double[] fit(double[] masses, double m, double[] least) {
        double total = 0;
        for (double x : masses) {
            total += x;
        }
        if (total < m) {
            return masses;
        }
        double sumLeast = 0;
        for (double x : least) {
            sumLeast += x;
        }
        final double room = Math.max(0, m - sumLeast) * 0.5;
        final double[] out = least.clone();
        double extra = 0;
        for (int i = 0; i < out.length; i++) {
            extra += masses[i] - least[i];
        }
        for (int i = 0; i < out.length; i++) {
            out[i] += extra > 0 ? room * (masses[i] - least[i]) / extra : 0;
        }
        return out;
    }

    /** A mass from the node's line shape, between lo and hi. */
    double draw(Node n, double lo, double hi) {
        final Particle p = n.particle;
        final double top = top(n);
        final double[][] t = shapes.computeIfAbsent(p.name + '#' + n.mode, k -> table(n, bottom(n), top));
        final double a = Math.max(lo, t[0][0]);
        final double b = Math.min(hi, t[0][t[0].length - 1]);
        if (!(b > a)) {
            return Math.max(lo, Math.min(hi, p.mass));
        }
        final double ua = cdfAt(t, a);
        final double ub = cdfAt(t, b);
        if (!(ub > ua)) {
            return a + (b - a) * uniform();
        }
        return inverse(t, ua + (ub - ua) * uniform());
    }

    /** The line shape tabulated: masses and the cumulative distribution. */
    private double[][] table(Node n, double lo, double hi) {
        final double[] x = new double[TABLE];
        final double[] c = new double[TABLE];
        double prev = 0;
        for (int i = 0; i < TABLE; i++) {
            x[i] = lo + (hi - lo) * i / (TABLE - 1);
            final double f = lineShape(n, x[i]);
            if (i > 0) {
                c[i] = c[i - 1] + 0.5 * (prev + f) * (x[i] - x[i - 1]);
            }
            prev = f;
        }
        final double total = c[TABLE - 1];
        for (int i = 0; i < TABLE; i++) {
            c[i] = total > 0 ? c[i] / total : (double) i / (TABLE - 1);
        }
        return new double[][]{x, c};
    }

    private static double cdfAt(double[][] t, double m) {
        final double[] x = t[0];
        int i = Arrays.binarySearch(x, m);
        if (i >= 0) {
            return t[1][i];
        }
        i = -i - 2;
        if (i < 0) {
            return 0;
        }
        if (i >= x.length - 1) {
            return 1;
        }
        final double f = (m - x[i]) / (x[i + 1] - x[i]);
        return t[1][i] + f * (t[1][i + 1] - t[1][i]);
    }

    private static double inverse(double[][] t, double u) {
        final double[] c = t[1];
        int i = Arrays.binarySearch(c, u);
        if (i >= 0) {
            return t[0][i];
        }
        i = Math.max(0, Math.min(c.length - 2, -i - 2));
        final double d = c[i + 1] - c[i];
        final double f = d > 0 ? (u - c[i]) / d : 0.5;
        return t[0][i] + f * (t[0][i + 1] - t[0][i]);
    }

    /**
     * The relativistic Breit–Wigner of a state decaying by the node's mode, at mass m: m·Γ(m) / ((m² − M²)² + M²Γ(m)²),
     * with Γ(m) = Γ (q/q₀)^(2L+1) (M/m) B_L(q)²/B_L(q₀)² for a two-body mode, Γ for the others.
     */
    double lineShape(Node n, double m) {
        final Particle p = n.particle;
        final double big = p.mass;
        final double g = runningWidth(n, m);
        final double d = m * m - big * big;
        // Both ends come down smoothly over their last third: a cut tail would put a step into every spectrum.
        final double end = top(n);
        final double start = end - (end - Math.max(big, n.threshold())) / 3;
        double taper = m <= start ? 1 : m >= end ? 0 : 0.5 * (1 + Math.cos(Math.PI * (m - start) / (end - start)));
        final double floor = bottom(n);
        if (floor > n.threshold()) {
            final double rise = floor + (big - floor) / 3;
            taper *= m >= rise ? 1 : m <= floor ? 0 : 0.5 * (1 - Math.cos(Math.PI * (m - floor) / (rise - floor)));
        }
        return taper * m * g / (d * d + big * big * g * g);
    }

    /** Γ(m): the width at mass m, grown or shrunk with the decay momentum of a two-body mode. */
    double runningWidth(Node n, double m) {
        final Particle p = n.particle;
        if (n.kids.length != 2 || n.mode < 0) {
            return p.width;
        }
        final double m1 = n.kids[0].particle.mass;
        final double m2 = n.kids[1].particle.mass;
        if (m <= m1 + m2) {
            return 0;
        }
        final double q0 = Kinematics.pStar(p.mass, m1, m2);
        if (!(q0 > 0)) {
            return p.width;
        }
        final int l = orbital(n);
        final double q = Kinematics.pStar(m, m1, m2);
        return p.width * Math.pow(q / q0, 2 * l + 1) * (p.mass / m) * barrier(l, q) / barrier(l, q0);
    }

    /** The Blatt–Weisskopf factor B_L(q)², up to a constant. */
    static double barrier(int l, double q) {
        final double z = q * RADIUS * q * RADIUS;
        return switch (l) {
            case 0 -> 1;
            case 1 -> 1 / (1 + z);
            case 2 -> 1 / (z * z + 3 * z + 9);
            default -> 1 / (z * z * z + 6 * z * z + 45 * z + 225);
        };
    }

    /** The lowest orbital momentum the selection rules allow the node's decay, 0 when they find none. */
    int orbital(Node n) {
        return orbital.computeIfAbsent(n.particle.name + '#' + n.mode, k -> {
            final List<Particle> prods = new ArrayList<>();
            for (Node c : n.kids) {
                prods.add(c.particle);
            }
            try {
                return Math.max(0, SelectionRules.judge(List.of(n.particle), prods, true).lMin());
            } catch (RuntimeException e) {
                return 0;
            }
        });
    }

    /* ---- momenta ------------------------------------------------------------------------------------------------- */

    /**
     * n-body phase space in the rest frame of mass M (GENBOD): the intermediate masses drawn uniformly, the event kept
     * with probability Π q_i / Π q_i,max, the momenta built pair by pair, each stage turned at random and boosted.
     */
    double[][] phaseSpace(double big, double[] m) {
        final int n = m.length;
        final double[][] out = new double[n][4];
        double sum = 0;
        for (double x : m) {
            sum += x;
        }
        final double te = big - sum;
        if (!(te > 0)) {
            // At the edge of phase space: every daughter at rest.
            for (int i = 0; i < n; i++) {
                out[i][3] = m[i];
            }
            return out;
        }
        double emmax = te + m[0];
        double emmin = 0;
        double wtmax = 1;
        for (int i = 1; i < n; i++) {
            emmin += m[i - 1];
            emmax += m[i];
            wtmax *= pdk(emmax, emmin, m[i]);
        }
        final double[] rno = new double[n];
        final double[] inv = new double[n];
        final double[] pd = new double[n];
        for (int attempt = 0; attempt < 1_000_000; attempt++) {
            rno[0] = 0;
            for (int i = 1; i < n - 1; i++) {
                rno[i] = uniform();
            }
            Arrays.sort(rno, 1, Math.max(1, n - 1));
            rno[n - 1] = 1;
            double s = 0;
            for (int i = 0; i < n; i++) {
                s += m[i];
                inv[i] = rno[i] * te + s;
            }
            double wt = 1 / wtmax;
            for (int i = 0; i < n - 1; i++) {
                pd[i] = pdk(inv[i + 1], inv[i], m[i + 1]);
                wt *= pd[i];
            }
            if (uniform() > wt) {
                continue;
            }
            set(out[0], 0, pd[0], 0, m[0]);
            set(out[1], 0, -pd[0], 0, m[1]);
            int i = 1;
            while (true) {
                final double cz = 2 * uniform() - 1;
                final double sz = Math.sqrt(Math.max(0, 1 - cz * cz));
                final double ang = 2 * Math.PI * uniform();
                final double cy = Math.cos(ang);
                final double sy = Math.sin(ang);
                for (int j = 0; j <= i; j++) {
                    final double[] v = out[j];
                    double x = v[0];
                    final double y = v[1];
                    v[0] = cz * x - sz * y;
                    v[1] = sz * x + cz * y;
                    x = v[0];
                    final double z = v[2];
                    v[0] = cy * x - sy * z;
                    v[2] = sy * x + cy * z;
                }
                if (i == n - 1) {
                    break;
                }
                final double beta = pd[i] / Math.sqrt(pd[i] * pd[i] + inv[i] * inv[i]);
                for (int j = 0; j <= i; j++) {
                    boostY(out[j], beta);
                }
                i++;
                set(out[i], 0, -pd[i - 1], 0, m[i]);
            }
            return out;
        }
        throw new IllegalStateException("phase space of " + n + " bodies not reached");
    }

    private static void set(double[] v, double x, double y, double z, double m) {
        v[0] = x;
        v[1] = y;
        v[2] = z;
        v[3] = Math.sqrt(x * x + y * y + z * z + m * m);
    }

    /** The two-body momentum, 0 below threshold. */
    static double pdk(double a, double b, double c) {
        final double x = (a - b - c) * (a + b + c) * (a - b + c) * (a + b - c);
        return x > 0 ? Math.sqrt(x) / (2 * a) : 0;
    }

    private static void boostY(double[] v, double beta) {
        final double g = 1 / Math.sqrt(1 - beta * beta);
        final double y = v[1];
        final double e = v[3];
        v[1] = g * (y + beta * e);
        v[3] = g * (e + beta * y);
    }

    /** v, given in the rest frame of a parent of four-momentum p and mass m, taken to the frame p is given in. */
    static void boost(double[] v, double[] p, double m) {
        if (m <= 0) {
            return;
        }
        final double bx = p[0] / p[3];
        final double by = p[1] / p[3];
        final double bz = p[2] / p[3];
        final double b2 = bx * bx + by * by + bz * bz;
        if (b2 <= 0) {
            return;
        }
        final double gamma = p[3] / m;
        final double bp = bx * v[0] + by * v[1] + bz * v[2];
        final double g2 = (gamma - 1) / b2;
        final double e = v[3];
        v[0] += g2 * bp * bx + gamma * bx * e;
        v[1] += g2 * bp * by + gamma * by * e;
        v[2] += g2 * bp * bz + gamma * bz * e;
        v[3] = gamma * (e + bp);
    }

    /** A momentum (MeV/c) from a gamma distribution of shape 2 and this mean: few at rest, a tail to high momenta. */
    public double momentum(double mean) {
        if (!(mean > 0)) {
            return 0;
        }
        return -0.5 * mean * Math.log((1 - uniform()) * (1 - uniform()));
    }

    /** A standard normal deviate. */
    public double gauss() {
        double u;
        double v;
        double s;
        do {
            u = 2 * uniform() - 1;
            v = 2 * uniform() - 1;
            s = u * u + v * v;
        } while (s >= 1 || s == 0);
        return u * Math.sqrt(-2 * Math.log(s) / s);
    }

    /** A Poisson deviate of mean mu: by products of uniforms below 10, above by Hörmann's transformed rejection (PTRS). */
    public long poisson(double mu) {
        if (!(mu > 0)) {
            return 0;
        }
        if (mu < 10) {
            final double l = Math.exp(-mu);
            long k = 0;
            double p = 1;
            do {
                k++;
                p *= uniform();
            } while (p > l);
            return k - 1;
        }
        final double slam = Math.sqrt(mu);
        final double loglam = Math.log(mu);
        final double b = 0.931 + 2.53 * slam;
        final double a = -0.059 + 0.02483 * b;
        final double invalpha = 1.1239 + 1.1328 / (b - 3.4);
        final double vr = 0.9277 - 3.6224 / (b - 2);
        while (true) {
            final double u = uniform() - 0.5;
            final double v = uniform();
            final double us = 0.5 - Math.abs(u);
            final long k = (long) Math.floor((2 * a / us + b) * u + mu + 0.43);
            if (us >= 0.07 && v <= vr) {
                return k;
            }
            if (k < 0 || us < 0.013 && v > us) {
                continue;
            }
            if (Math.log(v) + Math.log(invalpha) - Math.log(a / (us * us) + b)
                <= -mu + k * loglam - com.sphere.core.hepstats.Special.lgamma(k + 1.0)) {
                return k;
            }
        }
    }
}
