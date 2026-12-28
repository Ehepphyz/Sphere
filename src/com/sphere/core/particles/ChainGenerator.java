package com.sphere.core.particles;

import com.sphere.core.hepmc3.DoubleAttribute;
import com.sphere.core.hepmc3.FourVector;
import com.sphere.core.hepmc3.GenEvent;
import com.sphere.core.hepmc3.GenParticle;
import com.sphere.core.hepmc3.GenRunInfo;
import com.sphere.core.hepmc3.GenVertex;
import com.sphere.core.hepmc3.HepMC3;
import com.sphere.core.hepmc3.IntAttribute;
import com.sphere.core.hepmc3.StringAttribute;
import com.sphere.core.hepmc3.Units;
import com.sphere.core.hepmc3.WriterAscii;
import com.sphere.core.hepmc3.WriterRootTree;
import com.sphere.core.particles.DecayGenerator.Node;
import com.sphere.core.particles.DecayGenerator.Track;
import com.sphere.core.particles.Particle.Mode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Events of any decay or reaction of the catalog, made as an event generator makes them and written as HepMC3.
 *
 * <ul>
 *   <li>What may happen is the reasoner's to say: a process that breaks a conservation law, or lacks the energy, is
 *       refused with the law or the threshold, for a beam on a target at rest as for two beams head on.</li>
 *   <li>Each unstable particle decays by its measured fractions, unless a decay is asked for it by name; the
 *       fraction of the chain asked is followed through, a K⁰S asked where the catalog lists a K⁰ counting half.</li>
 *   <li>Short-lived states are made along their line shapes and every decay shares its momenta by phase space
 *       ({@link DecayGenerator}); a particle travels βγcτ, drawn from the exponential, before it decays, so the
 *       vertices are displaced as they are in a detector.</li>
 *   <li>What lives longer than a cτ of 10 mm (K⁰S, Λ, charged pions and kaons, muons) is left whole for the
 *       detector simulation, as generators leave it to Geant4, unless its decay is asked.</li>
 * </ul>
 *
 * The events are written as HepMC3 text and as HepMC3's ROOT tree, beams with status 4, decayed particles 2, the
 * others 1, in GeV and mm. What the events hold is checked against what was asked as they are made: the shares of
 * each decay, the lifetimes found again from the vertices, the momenta of two-body decays, four-momentum at every
 * vertex.
 */
public final class ChainGenerator {

    /** cτ (mm) above which a particle is left whole by default: Pythia's τ₀ limit. */
    public static final double STABLE_MM = 10;
    /** At most this many events a request. */
    public static final int MAX_EVENTS = 200_000;
    /** At most this many events kept in memory, for :hepmc and the checks; the files hold them all. */
    public static final int KEEP = 10_000;
    /** A species' lifetime is found again from its vertices when its cτ is at least this (mm): a nanometer. */
    static final double SHORTEST_MM = 1e-6;
    /** Samples kept per distribution, for the pictures. */
    static final int SAMPLE = 40_000;

    /** What to generate. */
    public static final class Request {
        /** "B0 -> J/psi K_S0; J/psi -> mu+ mu-", "B_s0", "pi- p -> K0 Lambda", "e+ e- -> Upsilon(4S)". */
        public String process = "";
        public int events = 1000;
        /** MeV/c along z: the decaying particle's, or the beam's on a target at rest. */
        public double momentum = Double.NaN;
        /** MeV: two beams head on along z. */
        public double sqrts = Double.NaN;
        /** cτ (mm) above which a particle is left whole, unless its decay is asked; infinite to decay all. */
        public double stable = STABLE_MM;
        public long seed = 1;
    }

    /** A decay asked by name, wherever its particle appears. */
    static final class Forced {
        final Particle parent;
        final List<Particle> products;
        /** Its fraction when the catalog measures it, else NaN. */
        double fraction = Double.NaN;
        /** How the fraction was found, when not as listed. */
        String note = "";
        /** The catalog's mode it is, or 1000 and up for one the catalog does not list. */
        int mode;
        SelectionRules.Verdict verdict;
        /** Times it was made. */
        long made;

        Forced(Particle parent, List<Particle> products) {
            this.parent = parent;
            this.products = List.copyOf(products);
        }

        String text() {
            return parent.display + " → " + SelectionRules.text(products);
        }
    }

    /** The process as read: what decays or collides, what it makes, the decays asked below it. */
    static final class Process {
        final List<Particle> initial = new ArrayList<>();
        final List<Particle> products = new ArrayList<>();
        final Map<Particle, Forced> forced = new LinkedHashMap<>();
        String text = "";

        boolean decay() {
            return initial.size() == 1;
        }
    }

    // ------------------------------------------------------------------
    // Reading a process
    // ------------------------------------------------------------------

    /**
     * "B0 -> J/psi K_S0; J/psi -> mu+ mu-" or "B0 -> (J/psi -> mu+ mu-) K_S0": the first clause is the process, the
     * others decays asked by name. A lone name is a particle decayed every way it is measured to.
     */
    static Process parse(String text) {
        String s = text == null ? "" : text.strip();
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) {
            s = s.substring(1, s.length() - 1).strip();
        }
        if (s.isEmpty()) {
            throw new IllegalArgumentException("name a decay or a reaction: \"B0 -> J/psi K_S0\", \"pi- p -> K0 Lambda\", "
                + "or a particle: B_s0");
        }
        final List<String> clauses = new ArrayList<>();
        final String main = groups(s, clauses);
        final List<String> all = new ArrayList<>();
        for (String part : main.split(";")) {
            final String[] pieces = part.split(",");
            boolean every = pieces.length > 1;
            for (String piece : pieces) {
                every &= arrow(piece);
            }
            if (every) {
                for (String piece : pieces) {
                    all.add(piece.strip());
                }
            } else if (!part.isBlank()) {
                all.add(part.strip());
            }
        }
        all.addAll(clauses);
        final Process pr = new Process();
        pr.text = String.join("; ", all);
        for (int c = 0; c < all.size(); c++) {
            final String clause = all.get(c);
            final String[] sides = clause.split("->|→");
            if (c == 0 && sides.length == 1) {
                final List<Particle> one = ParticleCatalog.list(sides[0]);
                if (one.size() != 1) {
                    throw new IllegalArgumentException("'" + clause + "': write a decay as \"a -> b c\", a reaction as "
                        + "\"a b -> c d\", or name one particle");
                }
                pr.initial.add(one.get(0));
                continue;
            }
            if (sides.length != 2 || sides[1].isBlank()) {
                throw new IllegalArgumentException("'" + clause + "': write a decay as \"a -> b c\" and a reaction as "
                    + "\"a b -> c d\"");
            }
            final List<Particle> before = ParticleCatalog.list(sides[0]);
            final List<Particle> after = ParticleCatalog.list(sides[1]);
            if (c == 0) {
                if (before.isEmpty() || before.size() > 2) {
                    throw new IllegalArgumentException("'" + clause + "': a decay has one particle before the arrow, a "
                        + "reaction two");
                }
                pr.initial.addAll(before);
                pr.products.addAll(after);
                if (before.size() == 1) {
                    pr.forced.put(before.get(0), new Forced(before.get(0), after));
                }
                continue;
            }
            if (before.size() != 1) {
                throw new IllegalArgumentException("'" + clause + "': after the process come decays, one particle before "
                    + "each arrow");
            }
            if (pr.forced.containsKey(before.get(0))) {
                throw new IllegalArgumentException(before.get(0).display + " is asked to decay two ways: one decay per "
                    + "particle");
            }
            pr.forced.put(before.get(0), new Forced(before.get(0), after));
        }
        return pr;
    }

    private static boolean arrow(String s) {
        return s.contains("->") || s.contains("→");
    }

    /**
     * The process with each "(Y -> a b)" turned into Y, the decay added to the clauses. A group starts a word: the
     * parentheses of a name ("psi(2S)") do not.
     */
    private static String groups(String s, List<String> clauses) {
        final StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            final char ch = s.charAt(i);
            if (ch == '(' && (i == 0 || Character.isWhitespace(s.charAt(i - 1)) || s.charAt(i - 1) == '>'
                || s.charAt(i - 1) == '→' || s.charAt(i - 1) == '(')) {
                int depth = 0;
                int j = i;
                for (; j < s.length(); j++) {
                    if (s.charAt(j) == '(') {
                        depth++;
                    } else if (s.charAt(j) == ')' && --depth == 0) {
                        break;
                    }
                }
                if (j >= s.length()) {
                    throw new IllegalArgumentException("a parenthesis is not closed: " + s);
                }
                final String inner = s.substring(i + 1, j);
                if (arrow(inner)) {
                    final String flat = groups(inner, clauses);
                    clauses.add(flat.strip());
                    out.append(' ').append(flat.split("->|→")[0].strip()).append(' ');
                    i = j + 1;
                    continue;
                }
            }
            out.append(ch);
            i++;
        }
        return out.toString();
    }

    // ------------------------------------------------------------------
    // What was generated, tallied as it is made
    // ------------------------------------------------------------------

    /** One way a species decayed: its products and the share it should have. */
    static final class Way {
        final Particle parent;
        final List<Particle> products;
        final String key;
        long count;
        /** The share among the parent's decays as generated: its fraction renormalized, 1 when asked. */
        double expected = Double.NaN;
        // two-body decays: the momentum in the parent's frame
        double restSum;
        long restCount;
        double restWorst;

        Way(Particle parent, List<Particle> products, String key) {
            this.parent = parent;
            this.products = products;
            this.key = key;
        }

        String text() {
            return parent.display + " → " + SelectionRules.text(products);
        }
    }

    /** Distributions and counts of the events made. */
    static final class Tally {
        long events;
        final Map<Particle, Map<String, Way>> ways = new LinkedHashMap<>();
        /** Per species decayed: decays counted, and of the proper decay lengths cτ (mm) their sum and sum of squares. */
        final Map<Particle, double[]> life = new LinkedHashMap<>();
        final Map<Particle, Sample> lifeSample = new LinkedHashMap<>();
        /** Per species decayed: the lab flight lengths, count and sum (mm), and a sample of them. */
        final Map<Particle, double[]> flight = new LinkedHashMap<>();
        final Map<Particle, Sample> flightSample = new LinkedHashMap<>();
        /** The largest four-momentum imbalance at a vertex, MeV. */
        double imbalance;
        final Map<String, long[]> finals = new LinkedHashMap<>();
        final Map<Particle, long[]> finalCount = new LinkedHashMap<>();
        final Map<Particle, Sample> finalMomentum = new LinkedHashMap<>();
        long particles;
        long charged;
        /** Masses of the wide states made, per species. */
        final Map<Particle, Sample> masses = new LinkedHashMap<>();
        /** Per wide species: per decay it took, the first tree met and the states made that way. */
        final Map<Particle, Map<Integer, Node>> shapeModes = new LinkedHashMap<>();
        final Map<Particle, Map<Integer, long[]>> shapeCounts = new LinkedHashMap<>();
        /** Per wide species: the lightest state made and the tree it was made in. */
        final Map<Particle, Lowest> lowest = new LinkedHashMap<>();
        // the first three-body decay met: its Dalitz plot
        Way dalitz;
        final Sample m12 = new Sample();
        final Sample m13 = new Sample();
        /** Per event, the fraction of decays the chain asked stands for, summed. */
        double visibleSum;
        long visibleUnknown;
        /** The most common tree of the top particle (or of the reaction's products), and its count. */
        final Map<String, long[]> trees = new HashMap<>();
        final Map<String, Node[]> treeNodes = new HashMap<>();
    }

    /** The lightest state of a species made, and its tree. */
    static final class Lowest {
        double mass = Double.POSITIVE_INFINITY;
        Node node;
    }

    /** A growing list of numbers, the first SAMPLE of them kept. */
    static final class Sample {
        double[] v = new double[64];
        int n;
        long seen;

        void add(double x) {
            seen++;
            if (n >= SAMPLE) {
                return;
            }
            if (n == v.length) {
                v = Arrays.copyOf(v, v.length * 2);
            }
            v[n++] = x;
        }

        double[] values() {
            return Arrays.copyOf(v, n);
        }
    }

    /** What a request made. */
    public static final class Result {
        public final Request request;
        final Process process;
        final GenRunInfo run;
        final List<GenEvent> kept = new ArrayList<>();
        final Tally tally = new Tally();
        final List<String> lines = new ArrayList<>();
        /** √s of a reaction, MeV; the mass of a decaying particle. */
        double sqrts;
        double threshold = Double.NaN;
        double thresholdMomentum = Double.NaN;
        String setting = "";
        final List<String> notes = new ArrayList<>();
        final List<Path> files = new ArrayList<>();
        long millis;
        // the line shape drawn: the state, its tree and the shape at masses across its range
        Particle shapeOf;
        Node shapeNode;
        double[] shapeX;
        double[] shapeY;
        /** Per particle decayed by the catalog: the sum of the measured exclusive fractions its decays were drawn from. */
        final Map<Particle, Double> coverage = new LinkedHashMap<>();

        Result(Request request, Process process, GenRunInfo run) {
            this.request = request;
            this.process = process;
            this.run = run;
        }

        /** The report, its lines unwrapped. */
        public List<String> lines() {
            return lines;
        }

        /** The first events, at most KEEP of them. */
        public List<GenEvent> events() {
            return kept;
        }

        public GenRunInfo run() {
            return run;
        }

        public List<Path> files() {
            return files;
        }

        /** The process in symbols: "B⁰ → J/ψ K⁰S". */
        public String title() {
            return processText(process);
        }

        /** A folder name for the process: "B0_Jpsi_K_S0". */
        public String slug() {
            return slugOf(process);
        }

        /** Events generated. */
        public long generated() {
            return tally.events;
        }
    }

    // ------------------------------------------------------------------
    // The generator
    // ------------------------------------------------------------------

    private final Request q;
    private final Process pr;
    private final DecayGenerator gen;
    private final Particle kShort = ParticleCatalog.find("K_S0");
    private final Particle kLong = ParticleCatalog.find("K_L0");
    /** Per particle: the indices of its exclusive modes and their cumulative shares. */
    private final Map<Particle, int[]> modeIndex = new HashMap<>();
    private final Map<Particle, double[]> modeShare = new HashMap<>();
    private final Map<Particle, Double> coverage = new LinkedHashMap<>();
    /** Particles left whole that the catalog says decay: shown with their cτ. */
    private final Map<Particle, long[]> leftWhole = new LinkedHashMap<>();
    // the collision: the total four-momentum, the beams' (MeV), the mass made
    private double[] total;
    private final List<double[]> beams = new ArrayList<>();
    private Result result;

    private ChainGenerator(Request q, Process pr) {
        this.q = q;
        this.pr = pr;
        this.gen = new DecayGenerator(q.seed);
    }

    /** A folder name for a process as typed, "B0_Jpsi_K_S0"; it must parse. */
    public static String slug(String process) {
        return slugOf(parse(process));
    }

    static String slugOf(Process process) {
        final StringBuilder b = new StringBuilder();
        final List<Particle> all = new ArrayList<>(process.initial);
        all.addAll(process.products);
        for (Particle p : all) {
            if (b.length() > 0) {
                b.append('_');
            }
            b.append(p.name.replaceAll("[^A-Za-z0-9+\\-]", ""));
        }
        String s = b.toString().replace("+", "p").replace("-", "m");
        if (s.length() > 48) {
            s = s.substring(0, 48);
        }
        return s.isEmpty() ? "chain" : s;
    }

    /** Generates the events; with a folder, writes them there as events.hepmc3 and events.root. */
    public static Result generate(Request q, Path folder, Consumer<String> progress) throws java.io.IOException {
        if (q.events < 1 || q.events > MAX_EVENTS) {
            throw new IllegalArgumentException("from 1 to " + String.format(Locale.ROOT, "%,d", MAX_EVENTS) + " events");
        }
        if (!Double.isNaN(q.momentum) && !(q.momentum >= 0)) {
            throw new IllegalArgumentException("a momentum is 0 or more");
        }
        if (!Double.isNaN(q.sqrts) && !(q.sqrts > 0)) {
            throw new IllegalArgumentException("√s is more than 0");
        }
        if (!(q.stable >= 0)) {
            throw new IllegalArgumentException("stable=… is a cτ in mm, 0 or more, or none to decay every particle");
        }
        final long t0 = System.nanoTime();
        final ChainGenerator g = new ChainGenerator(q, parse(q.process));
        g.prepare();
        g.run(folder, progress);
        g.result.millis = (System.nanoTime() - t0) / 1_000_000;
        g.lineShapeForPicture();
        g.result.coverage.putAll(g.coverage);
        g.result.lines.addAll(g.report());
        return g.result;
    }

    /** The checks before any event: the reasoner's verdicts, the fractions, the energy. */
    private void prepare() {
        final GenRunInfo run = new GenRunInfo();
        run.tools().add(new GenRunInfo.ToolInfo("Sphere :particle generate", HepMC3.JAVA_PORT_VERSION,
            "decays by measured fractions, line shapes, phase space and flight"));
        run.setWeightNames(List.of("Default"));
        result = new Result(q, pr, run);
        int extra = 0;
        for (Forced f : pr.forced.values()) {
            f.verdict = SelectionRules.judge(List.of(f.parent), f.products);
            if (!f.verdict.possible()) {
                throw new IllegalArgumentException(f.text() + " does not happen: " + reason(f.verdict));
            }
            if (!f.verdict.open()) {
                throw new IllegalArgumentException(f.text() + " lacks the energy: " + reason(f.verdict));
            }
            match(f, extra++);
        }
        if (pr.decay()) {
            final Particle top = pr.initial.get(0);
            if (!Double.isNaN(q.sqrts)) {
                throw new IllegalArgumentException("sqrts=… is the energy of two beams; a decaying particle takes p=…, its "
                    + "momentum along z");
            }
            if (!pr.forced.containsKey(top) && exclusive(top).length == 0 && !DecayGenerator.flavorKaon(top)) {
                throw new IllegalArgumentException(top.display + (top.modes.isEmpty() ? " does not decay"
                    : " has no measured exclusive decay to generate (its decays are listed inclusively)")
                    + ": name its products, \"" + top.name + " -> …\"");
            }
            final double p = Double.isNaN(q.momentum) ? 0 : q.momentum;
            result.sqrts = top.mass;
            result.setting = p == 0 ? top.display + " at rest" : top.display + " of " + gev(p) + "/c along z";
            return;
        }
        final Particle a = pr.initial.get(0);
        final Particle b = pr.initial.get(1);
        final SelectionRules.Verdict v = SelectionRules.judge(pr.initial, pr.products);
        if (!v.possible()) {
            throw new IllegalArgumentException(processText(pr) + " does not happen: " + reason(v));
        }
        double sum = 0;
        for (Particle x : pr.products) {
            sum += x.mass;
        }
        result.threshold = sum;
        final double eTh = Kinematics.thresholdEnergy(a.mass, b.mass, sum);
        result.thresholdMomentum = Math.sqrt(Math.max(0, eTh * eTh - a.mass * a.mass));
        if (!Double.isNaN(q.sqrts) && !Double.isNaN(q.momentum)) {
            throw new IllegalArgumentException("give sqrts=… for two beams head on, or p=… for a beam on a target at rest, "
                + "not both");
        }
        if (!Double.isNaN(q.sqrts)) {
            if (q.sqrts < a.mass + b.mass) {
                throw new IllegalArgumentException("√s = " + gev(q.sqrts) + " is less than the beams' own masses");
            }
            final double ps = Kinematics.pStar(q.sqrts, a.mass, b.mass);
            beams.add(new double[] {0, 0, ps, Math.sqrt(ps * ps + a.mass * a.mass)});
            beams.add(new double[] {0, 0, -ps, Math.sqrt(ps * ps + b.mass * b.mass)});
            result.sqrts = q.sqrts;
            result.setting = a.display + " on " + b.display + " head on, √s = " + gev(q.sqrts);
        } else if (!Double.isNaN(q.momentum)) {
            final double ea = Math.sqrt(q.momentum * q.momentum + a.mass * a.mass);
            beams.add(new double[] {0, 0, q.momentum, ea});
            beams.add(new double[] {0, 0, 0, b.mass});
            result.sqrts = Math.sqrt(Math.max(0, (ea + b.mass) * (ea + b.mass) - q.momentum * q.momentum));
            result.setting = a.display + " of " + gev(q.momentum) + "/c on " + b.display + " at rest, √s = "
                + gev(result.sqrts);
        } else if (pr.products.size() == 1) {
            final double m = pr.products.get(0).mass;
            final double ps = Kinematics.pStar(m, a.mass, b.mass);
            beams.add(new double[] {0, 0, ps, Math.sqrt(ps * ps + a.mass * a.mass)});
            beams.add(new double[] {0, 0, -ps, Math.sqrt(ps * ps + b.mass * b.mass)});
            result.sqrts = m;
            result.setting = a.display + " on " + b.display + " head on at the " + pr.products.get(0).display
                + "'s mass, √s = " + gev(m);
        } else {
            throw new IllegalArgumentException("give the energy: sqrts=… for two beams head on, or p=… for " + a.display
                + " on " + b.display + " at rest. The threshold is √s = " + gev(sum) + ", a beam of "
                + gev(result.thresholdMomentum) + "/c on a target at rest");
        }
        total = new double[4];
        for (double[] x : beams) {
            for (int i = 0; i < 4; i++) {
                total[i] += x[i];
            }
        }
        if (pr.products.size() == 1) {
            final Particle x = pr.products.get(0);
            final double reach = Math.max(15 * x.width, 1e-3 * x.mass);
            if (Math.abs(result.sqrts - x.mass) > reach) {
                throw new IllegalArgumentException(x.display + " is not formed at √s = " + gev(result.sqrts) + ": its mass is "
                    + gev(x.mass) + (x.width > 0 ? ", its width " + SelectionRules.mev(x.width) : "")
                    + " (leave sqrts out to collide at its mass)");
            }
        } else if (result.sqrts < sum) {
            throw new IllegalArgumentException(processText(pr) + " is below its threshold: √s = " + gev(result.sqrts)
                + ", the products weigh " + gev(sum) + "; a beam on a target at rest needs "
                + gev(result.thresholdMomentum) + "/c");
        }
    }

    /** Why a process does not happen: the laws it breaks, else what each interaction found. */
    static String reason(SelectionRules.Verdict v) {
        if (!v.absolute().isEmpty()) {
            return String.join("; ", v.absolute());
        }
        final String m = v.mechanism();
        return m == null || m.isEmpty() ? "every interaction forbids it" : m.replaceFirst("^forbidden: ", "");
    }

    /** The catalog's mode a decay asked by name is, if any: a K⁰S or K⁰L asked where the mode has a K⁰ counts half. */
    private void match(Forced f, int k) {
        f.mode = 1000 + k;
        for (int i = 0; i < f.parent.modes.size(); i++) {
            final Mode m = f.parent.modes.get(i);
            if (m.isInclusive()) {
                continue;
            }
            final List<Particle> listed = ParticleCatalog.products(m);
            if (listed.size() != f.products.size()) {
                continue;
            }
            final boolean[] used = new boolean[listed.size()];
            double factor = 1;
            boolean ok = true;
            for (Particle want : f.products) {
                int at = -1;
                for (int j = 0; j < listed.size() && at < 0; j++) {
                    if (!used[j] && listed.get(j) == want) {
                        at = j;
                    }
                }
                if (at < 0 && (want == kShort || want == kLong)) {
                    for (int j = 0; j < listed.size() && at < 0; j++) {
                        if (!used[j] && DecayGenerator.flavorKaon(listed.get(j))) {
                            at = j;
                            factor *= 0.5;
                        }
                    }
                }
                if (at < 0) {
                    ok = false;
                    break;
                }
                used[at] = true;
            }
            if (ok) {
                f.mode = i;
                f.fraction = m.fraction() * factor;
                if (factor < 1) {
                    f.note = String.format(Locale.ROOT, "%s of the %s listed for %s → %s: a K⁰ is seen as a K⁰S or K⁰L "
                        + "half the time each", factor == 0.5 ? "half" : "a quarter", fraction(m.fraction()),
                        f.parent.display, SelectionRules.text(listed));
                }
                return;
            }
        }
    }

    /** The indices of a particle's exclusive modes. */
    private int[] exclusive(Particle p) {
        return modeIndex.computeIfAbsent(p, x -> {
            final List<Integer> idx = new ArrayList<>();
            final List<Double> cum = new ArrayList<>();
            double s = 0;
            for (int i = 0; i < x.modes.size(); i++) {
                final Mode m = x.modes.get(i);
                if (m.isInclusive() || !(m.fraction() > 0)) {
                    continue;
                }
                try {
                    ParticleCatalog.products(m);
                } catch (IllegalArgumentException e) {
                    continue;
                }
                s += m.fraction();
                idx.add(i);
                cum.add(s);
            }
            final double[] c = new double[cum.size()];
            for (int i = 0; i < c.length; i++) {
                c[i] = cum.get(i) / s;
            }
            modeShare.put(x, c);
            if (!idx.isEmpty()) {
                coverage.put(x, s);
            }
            return idx.stream().mapToInt(Integer::intValue).toArray();
        });
    }

    /** The cτ of a particle, mm: infinite for a stable one. */
    static double cTau(Particle p) {
        final double tau = DecayGenerator.lifetime(p);
        if (tau > 0) {
            return DecayGenerator.C_MM * tau;
        }
        return p.modes.isEmpty() ? Double.POSITIVE_INFINITY : 0;
    }

    /** One way the particle goes, drawn: its decay asked, else its measured fractions, else whole. */
    private Node tree(Particle p, boolean top, int depth) {
        final Forced f = pr.forced.get(p);
        if (f != null && depth < 24) {
            f.made++;
            final Node[] kids = new Node[f.products.size()];
            for (int i = 0; i < kids.length; i++) {
                kids[i] = tree(f.products.get(i), false, depth + 1);
            }
            return new Node(p, f.mode, kids, Double.isNaN(f.fraction) ? 1 : f.fraction);
        }
        if (DecayGenerator.flavorKaon(p) && depth < 24) {
            final Particle k = gen.uniform() < 0.5 ? kShort : kLong;
            // a K⁰ is seen as a K⁰S or a K⁰L: the one it becomes is what was asked
            return new Node(p, DecayGenerator.FLAVOR, new Node[] {tree(k, top, depth + 1)}, 0.5);
        }
        final int[] idx = exclusive(p);
        if (idx.length == 0 || depth >= 24 || !top && cTau(p) > q.stable) {
            if (idx.length > 0) {
                leftWhole.computeIfAbsent(p, x -> new long[1])[0]++;
            }
            return new Node(p, DecayGenerator.TERMINAL, new Node[0], 1);
        }
        final double[] c = modeShare.get(p);
        final double u = gen.uniform();
        int pick = 0;
        while (pick < c.length - 1 && c[pick] < u) {
            pick++;
        }
        final Mode m = p.modes.get(idx[pick]);
        final List<Particle> products = ParticleCatalog.products(m);
        final Node[] kids = new Node[products.size()];
        for (int i = 0; i < kids.length; i++) {
            kids[i] = tree(products.get(i), false, depth + 1);
        }
        return new Node(p, idx[pick], kids, m.fraction());
    }

    private void run(Path folder, Consumer<String> progress) throws java.io.IOException {
        WriterAscii ascii = null;
        WriterRootTree root = null;
        if (folder != null) {
            Files.createDirectories(folder);
            final Path a = folder.resolve("events.hepmc3");
            final Path r = folder.resolve("events.root");
            ascii = new WriterAscii(a, result.run);
            root = new WriterRootTree(r.toString(), result.run);
            result.files.add(a);
            result.files.add(r);
        }
        final GenRunInfo run = result.run;
        run.addAttribute("process", new StringAttribute(pr.text));
        run.addAttribute("sqrts_GeV", new DoubleAttribute(result.sqrts / 1000));
        run.addAttribute("seed", new IntAttribute((int) q.seed));
        final int every = Math.max(1, q.events / 10);
        for (int k = 0; k < q.events; k++) {
            final GenEvent e = event(k);
            if (ascii != null) {
                ascii.writeEvent(e);
                root.writeEvent(e);
            }
            if (result.kept.size() < KEEP) {
                result.kept.add(e);
            }
            if (progress != null && (k + 1) % every == 0 && q.events >= 20_000) {
                progress.accept(String.format(Locale.ROOT, "%,d of %,d events", k + 1, q.events));
            }
        }
        final Tally t = result.tally;
        final double visible = t.visibleUnknown > 0 ? Double.NaN : t.visibleSum / Math.max(1, t.events);
        if (!Double.isNaN(visible)) {
            run.addAttribute("chain_fraction", new DoubleAttribute(visible));
        }
        if (ascii != null) {
            // a writer that failed says so while it is open: closed, the ROOT one reports itself failed
            final boolean failed = ascii.failed() || root.failed();
            ascii.close();
            root.close();
            if (failed) {
                throw new java.io.IOException("the events could not be written to " + folder);
            }
        }
    }

    /** One event: drawn, tallied, recorded. */
    private GenEvent event(int number) {
        final GenEvent evt = new GenEvent(Units.MomentumUnit.GEV, Units.LengthUnit.MM);
        evt.setRunInfo(result.run);
        evt.setEventNumber(number);
        if (evt.weights().isEmpty()) {
            evt.weights().add(1.0);
        }
        final double[] origin = new double[4];
        final List<Track> tops = new ArrayList<>();
        final List<Node> roots = new ArrayList<>();
        if (pr.decay()) {
            final Particle top = pr.initial.get(0);
            final Node n = tree(top, true, 0);
            roots.add(n);
            final double m = gen.topMass(n);
            final double p = Double.isNaN(q.momentum) ? 0 : q.momentum;
            tops.add(gen.decay(n, new double[] {0, 0, p, Math.sqrt(p * p + m * m)}, origin));
        } else {
            final Node[] nodes = new Node[pr.products.size()];
            for (int i = 0; i < nodes.length; i++) {
                nodes[i] = tree(pr.products.get(i), false, 0);
                roots.add(nodes[i]);
            }
            if (nodes.length == 1) {
                tops.add(gen.decay(nodes[0], total.clone(), origin));
            } else {
                final double s = result.sqrts;
                final double[] masses = gen.kidMasses(s, nodes);
                final double[][] rest = gen.phaseSpace(s, masses);
                for (int i = 0; i < nodes.length; i++) {
                    DecayGenerator.boost(rest[i], total, s);
                    tops.add(gen.decay(nodes[i], rest[i], origin));
                }
            }
        }
        tally(roots, tops);
        record(evt, tops);
        return evt;
    }

    /** The event as HepMC3: beams (4) into the first vertex, decayed particles (2) into theirs, the rest (1). */
    private void record(GenEvent evt, List<Track> tops) {
        if (!pr.decay()) {
            final GenVertex v = new GenVertex(new FourVector(0, 0, 0, 0));
            for (int i = 0; i < 2; i++) {
                final GenParticle b = new GenParticle(vector(beams.get(i)), pr.initial.get(i).pdg, 4);
                b.setGeneratedMass(pr.initial.get(i).mass / 1000);
                v.addParticleIn(b);
            }
            final List<GenParticle> made = new ArrayList<>();
            for (Track t : tops) {
                final GenParticle g = particle(t);
                v.addParticleOut(g);
                made.add(g);
            }
            evt.addVertex(v);
            for (int i = 0; i < tops.size(); i++) {
                decays(evt, tops.get(i), made.get(i));
            }
            return;
        }
        final Track top = tops.get(0);
        decays(evt, top, particle(top));
    }

    private static GenParticle particle(Track t) {
        final GenParticle g = new GenParticle(vector(t.p), t.particle.pdg, t.kids.isEmpty() ? 1 : 2);
        g.setGeneratedMass(t.mass / 1000);
        return g;
    }

    private void decays(GenEvent evt, Track t, GenParticle g) {
        if (t.kids.isEmpty()) {
            return;
        }
        final GenVertex v = new GenVertex(new FourVector(t.end[0], t.end[1], t.end[2], t.end[3]));
        v.addParticleIn(g);
        final List<GenParticle> kids = new ArrayList<>();
        for (Track k : t.kids) {
            final GenParticle gk = particle(k);
            v.addParticleOut(gk);
            kids.add(gk);
        }
        evt.addVertex(v);
        for (int i = 0; i < t.kids.size(); i++) {
            decays(evt, t.kids.get(i), kids.get(i));
        }
    }

    private static FourVector vector(double[] p) {
        return new FourVector(p[0] / 1000, p[1] / 1000, p[2] / 1000, p[3] / 1000);
    }

    // ------------------------------------------------------------------
    // Tallies
    // ------------------------------------------------------------------

    private void tally(List<Node> roots, List<Track> tops) {
        final Tally t = result.tally;
        t.events++;
        final StringBuilder key = new StringBuilder();
        for (Node n : roots) {
            key.append(n.key()).append('|');
        }
        final long[] seen = t.trees.computeIfAbsent(key.toString(), k -> new long[1]);
        if (seen[0]++ == 0) {
            t.treeNodes.put(key.toString(), roots.toArray(new Node[0]));
        }
        double visible = 1;
        boolean unknown = false;
        final List<Track> leaves = new ArrayList<>();
        for (Track top : tops) {
            final double[] vu = walk(top, leaves);
            visible *= vu[0];
            unknown |= vu[1] > 0;
        }
        if (unknown) {
            t.visibleUnknown++;
        } else {
            t.visibleSum += visible;
        }
        final List<String> names = new ArrayList<>();
        for (Track l : leaves) {
            t.particles++;
            if (l.particle.charge3() != 0) {
                t.charged++;
            }
            t.finalCount.computeIfAbsent(l.particle, x -> new long[1])[0]++;
            t.finalMomentum.computeIfAbsent(l.particle, x -> new Sample()).add(l.momentum());
            names.add(l.particle.display);
        }
        names.sort(Comparator.naturalOrder());
        t.finals.computeIfAbsent(String.join(" ", names), x -> new long[1])[0]++;
    }

    /** Tallies a track and below; returns the product of the asked decays' fractions met, and whether one is unknown. */
    private double[] walk(Track tr, List<Track> leaves) {
        final Tally t = result.tally;
        if (tr.kids.isEmpty()) {
            leaves.add(tr);
            return new double[] {1, 0};
        }
        double visible = 1;
        double unknown = 0;
        final Node n = tr.node;
        if (n.mode != DecayGenerator.FLAVOR) {
            final Forced f = pr.forced.get(tr.particle);
            if (f != null && n.mode == f.mode) {
                if (Double.isNaN(f.fraction)) {
                    unknown = 1;
                } else {
                    visible *= f.fraction;
                }
            }
            way(tr, f);
            // four-momentum at the vertex
            final double[] s = new double[4];
            for (Track k : tr.kids) {
                for (int i = 0; i < 4; i++) {
                    s[i] += k.p[i];
                }
            }
            for (int i = 0; i < 4; i++) {
                t.imbalance = Math.max(t.imbalance, Math.abs(s[i] - tr.p[i]));
            }
            // proper decay length and lab flight
            final double c = cTau(tr.particle);
            if (c >= SHORTEST_MM && c < Double.POSITIVE_INFINITY) {
                final double proper = (tr.end[3] - tr.start[3]) * tr.mass / tr.p[3];
                final double[] l = t.life.computeIfAbsent(tr.particle, x -> new double[3]);
                l[0]++;
                l[1] += proper;
                l[2] += proper * proper;
                t.lifeSample.computeIfAbsent(tr.particle, x -> new Sample()).add(proper / c);
                final double dx = tr.end[0] - tr.start[0];
                final double dy = tr.end[1] - tr.start[1];
                final double dz = tr.end[2] - tr.start[2];
                final double[] fl = t.flight.computeIfAbsent(tr.particle, x -> new double[2]);
                final double along = Math.sqrt(dx * dx + dy * dy + dz * dz);
                fl[0]++;
                fl[1] += along;
                t.flightSample.computeIfAbsent(tr.particle, x -> new Sample()).add(along);
            }
            if (DecayGenerator.wide(tr.particle) && tr.particle.width > 0.05) {
                t.masses.computeIfAbsent(tr.particle, x -> new Sample()).add(tr.mass);
                t.shapeModes.computeIfAbsent(tr.particle, x -> new LinkedHashMap<>()).putIfAbsent(n.mode, n);
                t.shapeCounts.computeIfAbsent(tr.particle, x -> new LinkedHashMap<>())
                    .computeIfAbsent(n.mode, x -> new long[1])[0]++;
                final Lowest low = t.lowest.computeIfAbsent(tr.particle, x -> new Lowest());
                if (tr.mass < low.mass) {
                    low.mass = tr.mass;
                    low.node = n;
                }
            }
        }
        for (Track k : tr.kids) {
            final double[] vu = walk(k, leaves);
            visible *= vu[0];
            unknown = Math.max(unknown, vu[1]);
        }
        return new double[] {visible, unknown};
    }

    /** Counts the way a track decayed; its momenta in its own frame for a two-body decay; a Dalitz point for three. */
    private void way(Track tr, Forced f) {
        final Tally t = result.tally;
        final List<Particle> prods = new ArrayList<>();
        for (Track k : tr.kids) {
            prods.add(k.particle);
        }
        final String key = tr.particle.name + "#" + tr.node.mode + ":" + names(prods);
        final Way w = t.ways.computeIfAbsent(tr.particle, x -> new LinkedHashMap<>()).computeIfAbsent(key, x -> {
            final Way nw = new Way(tr.particle, prods, key);
            if (f != null && tr.node.mode == f.mode) {
                nw.expected = 1;
            } else if (tr.node.mode >= 0 && tr.node.mode < tr.particle.modes.size()) {
                final double cov = coverage.getOrDefault(tr.particle, Double.NaN);
                nw.expected = tr.particle.modes.get(tr.node.mode).fraction() / cov;
            }
            return nw;
        });
        w.count++;
        if (tr.kids.size() == 2) {
            final double[] a = tr.kids.get(0).p.clone();
            final double[] back = {-tr.p[0], -tr.p[1], -tr.p[2], tr.p[3]};
            DecayGenerator.boost(a, back, tr.mass);
            final double pa = Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);
            w.restSum += pa;
            w.restCount++;
            final double formula = Kinematics.pStar(tr.mass, tr.kids.get(0).mass, tr.kids.get(1).mass);
            w.restWorst = Math.max(w.restWorst, Math.abs(pa - formula));
        } else if (tr.kids.size() == 3 && (t.dalitz == null || t.dalitz == w)) {
            t.dalitz = w;
            final double[] p1 = tr.kids.get(0).p;
            final double[] p2 = tr.kids.get(1).p;
            final double[] p3 = tr.kids.get(2).p;
            t.m12.add(mass2(p1, p2));
            t.m13.add(mass2(p1, p3));
        }
    }

    static double mass2(double[] a, double[] b) {
        final double e = a[3] + b[3];
        final double x = a[0] + b[0];
        final double y = a[1] + b[1];
        final double z = a[2] + b[2];
        return e * e - x * x - y * y - z * z;
    }

    private static String names(List<Particle> ps) {
        final StringBuilder b = new StringBuilder();
        for (Particle p : ps) {
            b.append(p.name).append(' ');
        }
        return b.toString().strip();
    }

    // ------------------------------------------------------------------
    // The report
    // ------------------------------------------------------------------

    private List<String> report() {
        final Tally t = result.tally;
        final List<String> out = new ArrayList<>();
        out.add(String.format(Locale.ROOT, "Chain generator: %s, %,d events, %s.", processText(pr), t.events,
            result.setting));
        // what the reasoner says of each named step
        if (!pr.decay()) {
            final SelectionRules.Verdict v = SelectionRules.judge(pr.initial, pr.products);
            out.add(String.format(Locale.ROOT, "  %s: %s%s; threshold √s = %s (%s/c on a target at rest)",
                processText(pr), v.strength().word(), mechanismTail(v), gev(result.threshold),
                gev(result.thresholdMomentum)));
        }
        for (Forced f : pr.forced.values()) {
            final String share = Double.isNaN(f.fraction) ? "not measured: the reasoner allows it, its fraction unknown"
                : "fraction " + fraction(f.fraction) + (f.note.isEmpty() ? "" : " (" + f.note + ")");
            out.add(String.format(Locale.ROOT, "  %s: %s%s; %s%s", f.text(), f.verdict.strength().word(),
                mechanismTail(f.verdict), share, f.made == 0 ? "; none was made" : ""));
        }
        final double visible = t.visibleUnknown > 0 ? Double.NaN : t.visibleSum / Math.max(1, t.events);
        if (!pr.forced.isEmpty() && t.visibleUnknown == 0 && visible < 1) {
            out.add(String.format(Locale.ROOT, "  The chain asked is %s of what %s does: every event stands for %s "
                + "of them.", fraction(visible), pr.decay() ? "a " + pr.initial.get(0).display
                : "the " + SelectionRules.text(pr.products), count(1 / visible)));
        }
        // decays by measured fractions
        final List<String> partial = new ArrayList<>();
        for (Map.Entry<Particle, Map<String, Way>> e : t.ways.entrySet()) {
            final Particle p = e.getKey();
            final Forced f = pr.forced.get(p);
            final Double cov = coverage.get(p);
            if (f == null && cov != null && cov < 0.985) {
                partial.add(p.display + " " + share(Math.min(1, cov)));
            }
        }
        if (!partial.isEmpty()) {
            out.add("  Decayed by their measured exclusive fractions, renormalized over what the catalog lists: "
                + String.join(", ", partial) + " of their decays.");
        }
        if (!leftWhole.isEmpty()) {
            final List<String> w = new ArrayList<>();
            for (Particle p : leftWhole.keySet()) {
                w.add(p.display + " " + length(cTau(p)));
            }
            out.add(String.format(Locale.ROOT, "  Left whole for the detector simulation, a cτ above %s: %s%s.",
                length(q.stable), String.join(", ", w), q.stable == STABLE_MM ? " (stable=none decays them here)" : ""));
        }
        // the final states
        final List<Map.Entry<String, long[]>> fs = new ArrayList<>(t.finals.entrySet());
        fs.sort((x, y) -> Long.compare(y.getValue()[0], x.getValue()[0]));
        final StringBuilder f = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < fs.size() && shown < 4; i++) {
            if (fs.get(i).getKey().split(" ").length > 8) {
                continue;
            }
            f.append(shown++ > 0 ? ", " : "").append(fs.get(i).getKey());
            if (fs.size() > 1) {
                f.append(String.format(Locale.ROOT, " %.1f %%", 100.0 * fs.get(i).getValue()[0] / t.events));
            }
        }
        out.add(String.format(Locale.ROOT, "  Per event %.2f particles, %.2f charged; %s%s%s.", (double) t.particles
            / t.events, (double) t.charged / t.events, fs.size() == 1 ? "the final state: " : String.format(Locale.ROOT,
            "%,d final states", fs.size()), shown == 0 ? "" : (fs.size() == 1 ? "" : ", the most common of a few "
            + "particles: ") + f, shown > 0 && fs.size() > shown ? ", …" : ""));
        // the shares of each decay against the fractions
        final List<String> shares = new ArrayList<>();
        for (Map.Entry<Particle, Map<String, Way>> e : t.ways.entrySet()) {
            final long n = e.getValue().values().stream().mapToLong(w -> w.count).sum();
            if (e.getValue().size() < 2 || n < 50 || shares.size() >= 4) {
                continue;
            }
            final Way most = e.getValue().values().stream().max(Comparator.comparingLong(w -> w.count)).orElseThrow();
            shares.add(String.format(Locale.ROOT, "%s %.1f %% (%.1f %%)", most.text(), 100.0 * most.count / n,
                100 * most.expected));
        }
        if (!shares.isEmpty()) {
            final double[] fit = chi2(t, null);
            out.add(String.format(Locale.ROOT, "  Shares as generated against the fractions: %s; over every decay, χ² %.1f "
                + "for %d degrees of freedom.", String.join(", ", shares), fit[0], (int) fit[1]));
        }
        // lifetimes from the vertices
        final List<String> lives = new ArrayList<>();
        final List<Map.Entry<Particle, double[]>> byCount = new ArrayList<>(t.life.entrySet());
        byCount.sort((x, y) -> Double.compare(y.getValue()[0], x.getValue()[0]));
        for (Map.Entry<Particle, double[]> e : byCount) {
            final double[] l = e.getValue();
            if (l[0] < 20 || lives.size() >= 6) {
                continue;
            }
            final double mean = l[1] / l[0];
            final double err = mean / Math.sqrt(l[0]);
            final Particle p = e.getKey();
            lives.add(String.format(Locale.ROOT, "%s %s (catalog %s)", p.display, time(mean, err),
                time(cTau(p), Double.NaN)));
        }
        if (!lives.isEmpty()) {
            out.add("  Lifetimes found again from the decay vertices: " + String.join(", ", lives) + ".");
        }
        final List<String> flights = new ArrayList<>();
        for (Map.Entry<Particle, double[]> e : t.flight.entrySet()) {
            final double[] fl = e.getValue();
            if (fl[0] >= 1 && fl[1] > 0 && flights.size() < 6) {
                flights.add(e.getKey().display + " " + length(fl[1] / fl[0]));
            }
        }
        if (!flights.isEmpty()) {
            out.add("  Flight before the decay, on average: " + String.join(", ", flights) + ".");
        }
        // two-body momenta
        final List<String> rest = new ArrayList<>();
        double worst = 0;
        for (Map<String, Way> m : t.ways.values()) {
            for (Way w : m.values()) {
                if (w.restCount == 0) {
                    continue;
                }
                worst = Math.max(worst, w.restWorst);
                if (rest.size() < 3 && !DecayGenerator.wide(w.parent)) {
                    rest.add(String.format(Locale.ROOT, "%s %.1f MeV/c (%.1f)", w.text(), w.restSum / w.restCount,
                        Kinematics.pStar(w.parent.mass, w.products.get(0).mass, w.products.get(1).mass)));
                }
            }
        }
        if (!rest.isEmpty()) {
            out.add("  Momenta in the parent's frame, two-body decays (the formula at the catalog's masses): "
                + String.join(", ", rest) + ".");
        }
        final List<String> shapes = new ArrayList<>();
        for (Map.Entry<Particle, Sample> e : t.masses.entrySet()) {
            final double[] m = e.getValue().values();
            // a width read from fewer masses than this is mostly noise
            final double[] shape = m.length >= 2000 ? shape(m) : null;
            if (shape == null || shapes.size() >= 3) {
                continue;
            }
            final Particle p = e.getKey();
            final Lowest low = t.lowest.get(p);
            final double threshold = immediate(low.node);
            // the threshold is told when the line shape reaches it, where it cuts the shape
            final boolean near = threshold > p.mass - 15 * p.width;
            shapes.add(String.format(Locale.ROOT, "%s peaks at %s, FWHM %s (Γ %s), the lightest made at %s%s", p.display,
                mev(shape[0]), mev(shape[1]), mev(p.width), mev(low.mass), near ? String.format(Locale.ROOT, " as %s "
                + "(threshold %s)", SelectionRules.text(kids(low.node)), mev(threshold)) : ""));
        }
        if (!shapes.isEmpty()) {
            out.add("  Line shapes: " + String.join("; ", shapes) + ".");
        }
        out.add(String.format(Locale.ROOT, "  Four-momentum balanced at every vertex to %.1e MeV; two-body momenta "
            + "equal the formula at the masses made to %.1e MeV/c.", t.imbalance, worst));
        out.add(String.format(Locale.ROOT, "  Generated in %.1f s, seed %d.", result.millis / 1000.0, q.seed));
        return out;
    }

    /**
     * The counts of each decay against the shares they were drawn with, over every species decayed two ways or more (or
     * over one species): χ² and its degrees of freedom, the ways expected fewer than 5 times left out.
     */
    static double[] chi2(Tally t, Particle only) {
        double chi2 = 0;
        int dof = 0;
        for (Map.Entry<Particle, Map<String, Way>> e : t.ways.entrySet()) {
            if (only != null && e.getKey() != only) {
                continue;
            }
            final long n = e.getValue().values().stream().mapToLong(w -> w.count).sum();
            if (e.getValue().size() < 2 || n < 50) {
                continue;
            }
            int used = 0;
            for (Way w : e.getValue().values()) {
                if (Double.isNaN(w.expected) || w.expected <= 0) {
                    continue;
                }
                final double exp = n * w.expected;
                if (exp >= 5) {
                    chi2 += (w.count - exp) * (w.count - exp) / exp;
                    used++;
                }
            }
            dof += Math.max(0, used - 1);
        }
        return new double[] {chi2, dof};
    }

    private static List<Particle> kids(Node n) {
        final List<Particle> out = new ArrayList<>();
        for (Node k : n.kids) {
            out.add(k.particle);
        }
        return out;
    }

    /** The masses of a decay's own products: where its phase space opens. */
    static double immediate(Node n) {
        double s = 0;
        for (Node k : n.kids) {
            s += k.particle.mass;
        }
        return s;
    }

    /** For the picture: the wide state made most often, its masses and the line shape they are drawn from. */
    private void lineShapeForPicture() {
        final Tally t = result.tally;
        Particle best = null;
        for (Map.Entry<Particle, Sample> e : t.masses.entrySet()) {
            if (shape(e.getValue().values()) != null && (best == null || e.getValue().seen > t.masses.get(best).seen)) {
                best = e.getKey();
            }
        }
        if (best == null) {
            return;
        }
        final double[] m = t.masses.get(best).values();
        final double[] sorted = m.clone();
        Arrays.sort(sorted);
        final double lo = sorted[(int) (0.005 * sorted.length)];
        final double hi = sorted[(int) (0.995 * sorted.length) - 1];
        result.shapeOf = best;
        result.shapeNode = t.lowest.get(best).node;
        result.shapeX = new double[240];
        result.shapeY = new double[240];
        // each decay's own shape, its area made one, weighted by the states made that way
        final Map<Integer, Node> modes = t.shapeModes.get(best);
        final Map<Integer, long[]> counts = t.shapeCounts.get(best);
        for (Map.Entry<Integer, Node> e : modes.entrySet()) {
            final Node n = e.getValue();
            final double a = DecayGenerator.bottom(n);
            final double b = DecayGenerator.top(n);
            final int steps = 6000;
            double area = 0;
            double prev = gen.lineShape(n, a);
            for (int i = 1; i <= steps; i++) {
                final double y = gen.lineShape(n, a + (b - a) * i / steps);
                area += 0.5 * (y + prev) * (b - a) / steps;
                prev = y;
            }
            if (!(area > 0)) {
                continue;
            }
            final double w = counts.get(e.getKey())[0] / area;
            for (int i = 0; i < 240; i++) {
                final double x = lo + (hi - lo) * i / 239;
                result.shapeX[i] = x;
                result.shapeY[i] += w * gen.lineShape(n, x);
            }
        }
    }

    private static String mechanismTail(SelectionRules.Verdict v) {
        final String m = v.mechanism();
        if (m == null || m.isEmpty() || m.equals(v.strength().word())) {
            return "";
        }
        return ", " + m;
    }

    // ------------------------------------------------------------------
    // Words and numbers
    // ------------------------------------------------------------------

    static String processText(Process pr) {
        if (pr.products.isEmpty()) {
            return pr.initial.get(0).display + " → its measured decays";
        }
        final StringBuilder b = new StringBuilder(SelectionRules.text(pr.initial)).append(" → ");
        for (int i = 0; i < pr.products.size(); i++) {
            final Particle p = pr.products.get(i);
            final Forced f = pr.forced.get(p);
            b.append(i > 0 ? " " : "").append(p.display);
            if (f != null && !(pr.decay() && p == pr.initial.get(0))) {
                b.append('(').append(SelectionRules.text(f.products)).append(')');
            }
        }
        return b.toString();
    }

    static String gev(double mev) {
        if (mev >= 1e7) {
            return String.format(Locale.ROOT, "%.4g TeV", mev / 1e6);
        }
        return mev >= 1000 ? String.format(Locale.ROOT, "%.4g GeV", mev / 1000) : String.format(Locale.ROOT, "%.4g MeV", mev);
    }

    static String mev(double mev) {
        return Math.abs(mev) >= 100 ? String.format(Locale.ROOT, "%.1f MeV", mev)
            : String.format(Locale.ROOT, "%.3g MeV", mev);
    }

    /** A share in percent, two figures below 10 %. */
    static String share(double f) {
        return f >= 0.1 ? String.format(Locale.ROOT, "%.0f %%", 100 * f) : String.format(Locale.ROOT, "%.2g %%", 100 * f);
    }

    /**
     * A line shape read from the masses made: its peak, its full width at half maximum, its lowest mass; null when the
     * masses do not spread (a state formed at a fixed √s).
     */
    static double[] shape(double[] m) {
        if (m.length < 200) {
            return null;
        }
        final double[] sorted = m.clone();
        Arrays.sort(sorted);
        // the central 90 % set the range: the far tails of a Breit–Wigner would leave the peak a few bins wide
        final double lo = sorted[(int) (0.05 * sorted.length)];
        final double hi = sorted[(int) (0.95 * sorted.length) - 1];
        if (!(hi - lo > 1e-9 * Math.abs(hi))) {
            return null;
        }
        final int bins = 120;
        final double[] h = new double[bins];
        for (double x : m) {
            final int i = (int) Math.floor((x - lo) / (hi - lo) * bins);
            if (i >= 0 && i < bins) {
                h[i]++;
            }
        }
        final double[] sm = new double[bins];
        for (int i = 0; i < bins; i++) {
            double s = 0;
            int c = 0;
            for (int j = Math.max(0, i - 1); j <= Math.min(bins - 1, i + 1); j++) {
                s += h[j];
                c++;
            }
            sm[i] = s / c;
        }
        int peak = 0;
        for (int i = 1; i < bins; i++) {
            if (sm[i] > sm[peak]) {
                peak = i;
            }
        }
        final double half = sm[peak] / 2;
        final double w = (hi - lo) / bins;
        int a = peak;
        while (a > 0 && sm[a] > half) {
            a--;
        }
        int b = peak;
        while (b < bins - 1 && sm[b] > half) {
            b++;
        }
        final double left = lo + w * (a + 0.5 + (sm[a + 1] == sm[a] ? 0 : (half - sm[a]) / (sm[a + 1] - sm[a])));
        final double right = lo + w * (b - 0.5 + (sm[b - 1] == sm[b] ? 0 : (sm[b - 1] - half) / (sm[b - 1] - sm[b])));
        return new double[] {lo + w * (peak + 0.5), right - left, sorted[0]};
    }

    static String fraction(double f) {
        if (!(f > 0)) {
            return "0";
        }
        if (f >= 0.01) {
            return String.format(Locale.ROOT, "%.3g %%", 100 * f);
        }
        if (f >= 1e-3) {
            return String.format(Locale.ROOT, "%.3g", f);
        }
        return scientific(f, 3);
    }

    /** "4.34×10⁻⁴". */
    static String scientific(double v, int figures) {
        final int e = (int) Math.floor(Math.log10(Math.abs(v)));
        double m = v / Math.pow(10, e);
        String ms = String.format(Locale.ROOT, "%." + (figures - 1) + "f", m);
        if (ms.startsWith("10")) {
            return scientific(Math.pow(10, e + 1) * Math.signum(v), figures);
        }
        return ms + "×10" + ChainPictures.superscript(e);
    }

    static String count(double n) {
        if (n < 1e4) {
            return String.format(Locale.ROOT, "%.0f", n);
        }
        return scientific(n, 2);
    }

    /** A length in mm, in the unit it reads best in. */
    static String length(double mm) {
        if (Double.isInfinite(mm)) {
            return "∞";
        }
        if (mm >= 1000) {
            return String.format(Locale.ROOT, "%.3g m", mm / 1000);
        }
        if (mm >= 10) {
            return String.format(Locale.ROOT, "%.3g cm", mm / 10);
        }
        if (mm >= 0.1) {
            return String.format(Locale.ROOT, "%.3g mm", mm);
        }
        if (mm >= 1e-4) {
            return String.format(Locale.ROOT, "%.3g µm", mm * 1000);
        }
        return String.format(Locale.ROOT, "%.3g nm", mm * 1e6);
    }

    /** A proper decay length cτ (mm) as a time, with its error when given. */
    static String time(double ctMm, double errMm) {
        final double s = ctMm / DecayGenerator.C_MM;
        final String[] units = {"s", "ms", "µs", "ns", "ps", "fs", "as"};
        double v = s;
        int u = 0;
        while (u < units.length - 1 && Math.abs(v) < 1) {
            v *= 1000;
            u++;
        }
        final double scale = v / s;
        if (Double.isNaN(errMm)) {
            return String.format(Locale.ROOT, "%.4g %s", v, units[u]);
        }
        final double e = errMm / DecayGenerator.C_MM * scale;
        final int digits = e > 0 ? Math.max(0, Math.min(6, 1 - (int) Math.floor(Math.log10(e)))) : 3;
        return String.format(Locale.ROOT, "%." + digits + "f ± %." + digits + "f %s", v, e, units[u]);
    }
}
