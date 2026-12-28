package com.sphere.core.particles;

import com.sphere.core.particles.DecayGenerator.Node;
import com.sphere.core.particles.DecayGenerator.Track;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The atlas of an invariant-mass spectrum: what the mass spectrum of a final state will show, read from the catalog
 * before any data are taken.
 *
 * <ul>
 *   <li>Peaks: each particle, or chain of decays, that ends in exactly the final state.</li>
 *   <li>Reflections: decays into other particles, one or two of them taken for another kind (K↔π↔p, π→μ, e→π) and so
 *       given the wrong mass.</li>
 *   <li>Partly reconstructed decays: the final state and more, the rest missed (a π⁰, a photon, a neutrino, a track),
 *       spread below an edge at the parent's mass less the missed particles'.</li>
 * </ul>
 *
 * Each shape comes from decays generated in flight ({@link DecayGenerator}) with the momenta measured to δp/p, so one
 * number, the momentum resolution, sets every width at once. The components of one decaying particle (a family) share
 * one yield; their ratios are the catalog's fractions times the misidentification rates. A family's yield counts the
 * decays of the particle, whatever made it: a J/ψ from a B and a J/ψ made directly are one family.
 */
public final class SpectrumAtlas {

    /** What a component of the spectrum is. */
    public enum Kind {
        PEAK("peak"),
        REFLECTION("reflection"),
        PARTIAL("partial"),
        PARTIAL_MISID("partial, misID");

        private final String word;

        Kind(String word) {
            this.word = word;
        }

        public String word() {
            return word;
        }

        public boolean misidentified() {
            return this == REFLECTION || this == PARTIAL_MISID;
        }
    }

    /** What the atlas assumes of the detector and of the particles' momenta. */
    public static final class Options {
        /** The window, MeV; NaN for one the atlas chooses. */
        public double lo = Double.NaN;
        public double hi = Double.NaN;
        /** Bins of the window; 0 for the atlas's own number. */
        public int bins = 0;
        /** δp/p of a charged track. */
        public double resolution = 0.005;
        /** The mean momentum of the decaying particles, MeV/c; 0 for decays at rest. */
        public double momentum = 20000;
        /** How often a kaon is taken for a pion and a pion for a kaon; the other confusions follow from it. */
        public double misid = 0.03;
        /** Whether the charge conjugate final state is in the spectrum too. */
        public boolean conjugate = true;
        /** Seed of the generated decays: the same seed, the same atlas. */
        public long seed = 20261220L;
        /** A factor on the number of decays generated per component. */
        public double statistics = 1;
        /**
         * The largest distance of closest approach, mm, of any two tracks of a candidate (a long-lived particle the
         * final state names counts as a track). 0 combines anything.
         */
        public double doca = 0.5;
        /** The smallest momentum of a charged track, MeV/c; 0 for none. */
        public double pmin = 0;

        public Options copy() {
            final Options o = new Options();
            o.lo = lo;
            o.hi = hi;
            o.bins = bins;
            o.resolution = resolution;
            o.momentum = momentum;
            o.misid = misid;
            o.conjugate = conjugate;
            o.seed = seed;
            o.statistics = statistics;
            o.doca = doca;
            o.pmin = pmin;
            return o;
        }
    }

    /** A decaying particle, with its antiparticle when the charge conjugate is taken too: one yield. */
    public static final class Family {
        public final Particle particle;
        public final String label;
        public final List<Component> parts = new ArrayList<>();
        /** The largest share of its decays one component puts in the window. */
        double reach;

        Family(Particle particle, boolean both) {
            this.particle = particle;
            this.label = both && particle.anti != null && particle.anti != particle
                ? particle.display + " + " + particle.anti.display : particle.display;
        }

        /** A name C++ and RooFit accept: "Dzero", "Jpsi", "psi2S". */
        public String identifier() {
            return SpectrumAtlas.identifier(particle.name);
        }
    }

    /** One structure of the spectrum: one way the family's particle ends up in the final state. */
    public static final class Component {
        public final Family family;
        public final Kind kind;
        public final Node tree;
        public final String label;
        /** The decays of the family's particle that end up here: fractions × identification × combinations. */
        double weight;
        public final int misids;
        final int[] picks;
        final Particle[] assigned;
        /** The pilot's share of decays inside the window, before the shape is generated in full. */
        double pilot;
        /** What was missed ("π⁰"), what was mistaken ("K⁺ as π⁺"); empty when nothing was. */
        public String missed = "";
        public String mistaken = "";
        /** How many of the tree's ends were not picked. */
        int missedLeaves;

        /* The shape: cells of reconstructed mass, grouped by resolution. */
        double[][] cellMass;
        double[][] cellWeight;
        double[] groupScale;
        /** Generated decays. */
        int generated;
        /** Per resolution group, the step of the lattice its shape is smeared on: a third of its assumed resolution. */
        double[] lattice;
        /** The share of its decays that make a candidate at all: the momentum floor and the vertex rule passed. */
        double efficiency = 1;
        /** Where it lies, MeV: the 5 % and 95 % points, the most probable mass, the upper edge (unsmeared). */
        public double low;
        public double high;
        public double mode;
        public double edge;
        /** Its resolution at δp/p = 1 (the peak's σ is δp/p times this), MeV. */
        public double scale;

        Component(Family family, Kind kind, Node tree, String label, double weight, int misids, int[] picks,
                  Particle[] assigned) {
            this.family = family;
            this.kind = kind;
            this.tree = tree;
            this.label = label;
            this.weight = weight;
            this.misids = misids;
            this.picks = picks;
            this.assigned = assigned;
        }

        public double weight() {
            return weight;
        }

        /** Where to name it: the peak's mass, else the most probable reconstructed mass. */
        public double position() {
            return kind == Kind.PEAK ? family.particle.mass : mode;
        }
    }

    /** A particle that could peak in the window: allowed, but none of the catalog's modes says how often. */
    public record Possible(Particle particle, String decay, String strength) {
    }

    private final List<Particle> finalState;
    private final List<Particle> conjugateState;
    private final boolean selfConjugate;
    private final Options options;
    private final List<Family> families = new ArrayList<>();
    private final List<Component> components = new ArrayList<>();
    private final List<Possible> possible = new ArrayList<>();
    private double lo;
    private double hi;
    private double[] edges;
    private boolean logarithmic;
    private final double threshold;
    private int candidates;

    private SpectrumAtlas(List<Particle> finalState, Options options) {
        this.finalState = List.copyOf(finalState);
        final List<Particle> c = new ArrayList<>();
        for (Particle p : finalState) {
            c.add(p.anti);
        }
        this.conjugateState = List.copyOf(c);
        this.selfConjugate = sameMultiset(finalState, c);
        this.options = options;
        double t = 0;
        for (Particle p : finalState) {
            t += p.mass;
        }
        this.threshold = t;
    }

    /* ---- the atlas ------------------------------------------------------------------------------------------------- */

    /** The atlas of a final state ("K- pi+", "mu+ mu-", "K+ K- pi+"). */
    public static SpectrumAtlas predict(String finalState, Options o) {
        final List<Particle> fs = parse(finalState);
        final SpectrumAtlas a = new SpectrumAtlas(fs, o);
        a.build();
        return a;
    }

    /** The particles of a final state, two to four, each a particle of the catalog. */
    public static List<Particle> parse(String text) {
        final String t = text == null ? "" : text.replace(',', ' ').strip();
        if (t.isEmpty()) {
            throw new IllegalArgumentException("Name the final state: \"K- pi+\", \"mu+ mu-\", \"K+ K- pi+\".");
        }
        final List<Particle> out = new ArrayList<>();
        for (String w : t.split("\\s+")) {
            out.add(ParticleCatalog.find(w));
        }
        if (out.size() < 2 || out.size() > 4) {
            throw new IllegalArgumentException("A final state has two to four particles; \"" + t + "\" has "
                + out.size() + ".");
        }
        return out;
    }

    private void build() {
        final Set<Particle> whole = new HashSet<>(finalState);
        if (options.conjugate) {
            whole.addAll(conjugateState);
        }
        final DecayGenerator.Expander expander = new DecayGenerator.Expander(p -> whole.contains(p) || seenWhole(p));
        final List<Component> found = new ArrayList<>();
        for (Particle x : ParticleCatalog.all()) {
            if (!root(x, whole)) {
                continue;
            }
            final Family f = new Family(x, options.conjugate);
            final Map<String, Component> parts = new LinkedHashMap<>();
            for (Node tree : expander.decays(x)) {
                match(f, tree, finalState, parts);
                if (options.conjugate && !selfConjugate) {
                    match(f, tree, conjugateState, parts);
                }
            }
            candidates += parts.size();
            found.addAll(sift(new ArrayList<>(parts.values())));
        }
        window(found);
        // A pilot run: how much of each component falls in the window; the negligible ones go.
        int index = 0;
        final Map<Family, Double> best = new LinkedHashMap<>();
        for (Component c : found) {
            if (!reachable(c)) {
                continue;
            }
            final DecayGenerator g = new DecayGenerator(options.seed + 7919L * index++);
            c.pilot = pilot(c, g, 500);
            final double eff = c.weight * c.pilot;
            if (eff > 0) {
                best.merge(c.family, eff, Math::max);
            }
        }
        // A family stays when it peaks in the window, or when a thousandth of its decays land there as structure.
        final Map<Family, Double> total = new LinkedHashMap<>();
        final Set<Family> peaking = new HashSet<>();
        for (Component c : found) {
            total.merge(c.family, c.weight * c.pilot, Double::sum);
            if (c.kind == Kind.PEAK && c.pilot > 0) {
                peaking.add(c.family);
            }
        }
        final Map<Family, Integer> perFamily = new LinkedHashMap<>();
        final Map<Family, Integer> mixed = new LinkedHashMap<>();
        final List<Component> kept = new ArrayList<>();
        found.sort(Comparator.comparingDouble((Component c) -> -c.weight * c.pilot));
        for (Component c : found) {
            final Double b = best.get(c.family);
            if (b == null || c.pilot <= 0 || !peaking.contains(c.family) && total.get(c.family) < 1e-3) {
                continue;
            }
            if (c.kind == Kind.PARTIAL_MISID && mixed.merge(c.family, 1, Integer::sum) > 2) {
                continue;
            }
            if (c.kind == Kind.PEAK || c.weight * c.pilot >= 2e-4 * b && perFamily.merge(c.family, 1, Integer::sum) <= 8) {
                kept.add(c);
            }
        }
        // Peaks first, then the rest by their share of their family.
        kept.sort(Comparator.comparingInt((Component c) -> c.kind == Kind.PEAK ? 0 : 1)
            .thenComparingDouble(c -> -c.weight * c.pilot / best.get(c.family)));
        final List<Component> chosen = kept.size() > 48 ? kept.subList(0, 48) : kept;
        index = 0;
        for (Component c : chosen) {
            generate(c, new DecayGenerator(options.seed + 104729L * (index++ + 1)));
            c.family.parts.add(c);
            if (!families.contains(c.family)) {
                families.add(c.family);
            }
            c.family.reach = Math.max(c.family.reach, c.weight * c.pilot);
        }
        families.sort(Comparator.comparingDouble((Family f) -> f.particle.mass));
        for (Family f : families) {
            f.parts.sort(Comparator.comparingDouble((Component c) -> -c.weight * c.pilot));
            components.addAll(f.parts);
        }
        components.sort(Comparator.comparingDouble(Component::position));
        possible();
    }

    /**
     * A family's ways into the final state, the ones worth generating: not a thousandth of the family's largest, not
     * more missed than twice what is kept (that is combinatorial background), at most one particle mistaken when one is
     * also missed, and those only beside a structure the family makes without mistake or by a reflection. A family that
     * enters the spectrum only mistaken and partly missed is a smooth part of the background: left out.
     */
    private static List<Component> sift(List<Component> parts) {
        double top = 0;
        for (Component c : parts) {
            top = Math.max(top, c.weight);
        }
        final List<Component> out = new ArrayList<>();
        double clean = 0;
        for (Component c : parts) {
            if (c.weight < 2e-4 * top || c.missedLeaves > c.picks.length + 1
                || c.kind == Kind.PARTIAL_MISID && c.misids > 1) {
                continue;
            }
            out.add(c);
            if (c.kind != Kind.PARTIAL_MISID) {
                clean = Math.max(clean, c.weight);
            }
        }
        if (clean == 0) {
            return List.of();
        }
        final double floor = 0.2 * clean;
        out.removeIf(c -> c.kind == Kind.PARTIAL_MISID && c.weight < floor);
        return out;
    }

    /** A particle a family can be made of: it decays (by measured modes) before reaching a detector. */
    private boolean root(Particle x, Set<Particle> whole) {
        if (whole.contains(x) || seenWhole(x) || DecayGenerator.flavorKaon(x)) {
            return false;
        }
        if (options.conjugate && x.anti != null && x.anti != x && x.pdg < 0) {
            return false;
        }
        boolean exclusive = false;
        for (Particle.Mode m : x.modes) {
            exclusive |= !m.isInclusive();
        }
        return exclusive && x.mass + Math.min(15 * Math.max(0, x.width), 0.5 * x.mass) > 0.6 * threshold;
    }

    /**
     * A particle the detector sees whole, rather than its decay products: stable, or living long enough (10⁻⁹ s,
     * meters of flight) to cross the tracker: e, μ, π±, K±, p, n, γ, ν, K⁰L.
     */
    static boolean seenWhole(Particle p) {
        return p.stable() || !Double.isNaN(p.lifetime) && p.lifetime >= 1e-9;
    }

    /* ---- matching a decay tree to the final state ------------------------------------------------------------------ */

    /** Each way the final state is picked out of a tree's ends, with up to two particles taken for another kind. */
    private void match(Family f, Node tree, List<Particle> fs, Map<String, Component> into) {
        final List<Node> leaves = tree.leaves();
        final int[] branch = new int[leaves.size()];
        int at = 0;
        for (int b = 0; b < tree.kids.length; b++) {
            final int n = tree.kids[b].leaves().size();
            for (int i = 0; i < n; i++) {
                branch[at++] = b;
            }
        }
        final List<Particle> slots = new ArrayList<>(fs);
        slots.sort(Comparator.comparing((Particle p) -> p.name));
        final int k = slots.size();
        final int[] picks = new int[k];
        final boolean[] used = new boolean[leaves.size()];
        pick(f, tree, leaves, branch, slots, 0, picks, used, 0, tree.probability, into);
    }

    private void pick(Family f, Node tree, List<Node> leaves, int[] branch, List<Particle> slots, int s, int[] picks,
                      boolean[] used, int mis, double weight, Map<String, Component> into) {
        if (s == slots.size()) {
            final Set<Integer> branches = new HashSet<>();
            for (int p : picks) {
                branches.add(branch[p]);
            }
            if (branches.size() < 2) {
                // All inside one daughter's decay: that daughter's family, not this one.
                return;
            }
            record(f, tree, leaves, slots, picks.clone(), mis, weight, into);
            return;
        }
        final Particle want = slots.get(s);
        for (int i = 0; i < leaves.size(); i++) {
            if (used[i]) {
                continue;
            }
            if (s > 0 && slots.get(s - 1) == want && i < picks[s - 1]) {
                continue;
            }
            final Particle have = leaves.get(i).particle;
            final double r = have == want ? 1 : rate(have, want);
            if (r <= 0) {
                continue;
            }
            final int m = mis + (have == want ? 0 : 1);
            if (m > 2) {
                continue;
            }
            used[i] = true;
            picks[s] = i;
            pick(f, tree, leaves, branch, slots, s + 1, picks, used, m, weight * r, into);
            used[i] = false;
        }
    }

    private void record(Family f, Node tree, List<Node> leaves, List<Particle> slots, int[] picks, int mis,
                        double weight, Map<String, Component> into) {
        // Two ways that are each other's charge conjugates have one shape: with the conjugate in the spectrum, one key.
        String key = key(tree, leaves, slots, picks, false);
        if (options.conjugate) {
            final String cc = key(tree, leaves, slots, picks, true);
            key = cc.compareTo(key) < 0 ? cc : key;
        }
        final Component known = into.get(key);
        if (known != null) {
            known.weight += weight;
            return;
        }
        final Set<Node> picked = new HashSet<>();
        for (int p : picks) {
            picked.add(leaves.get(p));
        }
        final boolean missing = picked.size() < leaves.size();
        final Kind kind = missing ? (mis > 0 ? Kind.PARTIAL_MISID : Kind.PARTIAL) : (mis > 0 ? Kind.REFLECTION : Kind.PEAK);
        final StringBuilder label = new StringBuilder(tree.text());
        final List<String> missed = new ArrayList<>();
        if (missing) {
            missed(tree, picked, missed);
            label.append(", ").append(String.join(" ", missed)).append(" missed");
        }
        final List<String> mistaken = new ArrayList<>();
        for (int s = 0; s < picks.length; s++) {
            final Node leaf = leaves.get(picks[s]);
            final Particle have = leaf.particle;
            if (have != slots.get(s)) {
                // Which one, when the tree ends in more than one of its kind.
                int same = 0;
                for (Node l : leaves) {
                    same += l.particle == have ? 1 : 0;
                }
                final Node parent = same > 1 ? parent(tree, leaf) : null;
                final String who = have.display + (parent != null ? " of the " + parent.particle.display : "");
                label.append(", ").append(who).append(" taken for ").append(slots.get(s).display);
                mistaken.add(who + " as " + slots.get(s).display);
            }
        }
        final Component c = new Component(f, kind, tree, label.toString(), weight, mis, picks,
            slots.toArray(new Particle[0]));
        c.missed = String.join(" ", missed);
        c.mistaken = String.join(", ", mistaken);
        c.missedLeaves = leaves.size() - picked.size();
        into.put(key, c);
    }

    /** The node a leaf hangs from, null when it is the tree itself. */
    private static Node parent(Node n, Node leaf) {
        for (Node k : n.kids) {
            if (k == leaf) {
                return n;
            }
            if (!k.terminal()) {
                final Node p = parent(k, leaf);
                if (p != null) {
                    return p;
                }
            }
        }
        return null;
    }

    /**
     * What tells two ways apart: the tree with each decay's products in order of name, and for each picked particle
     * its path down the tree and the kind it is taken for; with cc, all of it charge conjugated.
     */
    private static String key(Node tree, List<Node> leaves, List<Particle> slots, int[] picks, boolean cc) {
        final List<String> parts = new ArrayList<>();
        for (int s = 0; s < picks.length; s++) {
            final List<String> path = new ArrayList<>();
            trail(tree, leaves.get(picks[s]), path, cc, true);
            final Particle want = cc ? slots.get(s).anti : slots.get(s);
            parts.add(String.join(">", path) + "=" + want.name);
        }
        parts.sort(null);
        final Set<Node> picked = new HashSet<>();
        for (int p : picks) {
            picked.add(leaves.get(p));
        }
        return canon(tree, cc, picked, true) + "|" + String.join(",", parts);
    }

    /**
     * The tree in a canonical text, a piece of it none of whose ends was picked written as its particle alone. The top
     * particle is never conjugated: its flavor does not change how its products move, so D⁰ → K⁺K⁻ seen as K⁻π⁺ and
     * as K⁺π⁻ is one shape.
     */
    private static String canon(Node n, boolean cc, Set<Node> picked, boolean top) {
        final Particle p = cc && !top ? n.particle.anti : n.particle;
        if (n.terminal()) {
            return p.name;
        }
        boolean any = false;
        for (Node l : n.leaves()) {
            any |= picked.contains(l);
        }
        if (!any) {
            return p.name;
        }
        final List<String> kids = new ArrayList<>();
        for (Node k : n.kids) {
            kids.add(canon(k, cc, picked, false));
        }
        kids.sort(null);
        return p.name + "[" + String.join(",", kids) + "]";
    }

    private static boolean trail(Node n, Node leaf, List<String> path, boolean cc, boolean top) {
        path.add((cc && !top ? n.particle.anti : n.particle).name);
        if (n == leaf) {
            return true;
        }
        for (Node k : n.kids) {
            if (trail(k, leaf, path, cc, false)) {
                return true;
            }
        }
        path.remove(path.size() - 1);
        return false;
    }

    /** The largest pieces of the tree none of whose ends was picked: "π⁰", "ν", "π⁺ γ". */
    private static void missed(Node n, Set<Node> picked, List<String> out) {
        for (Node k : n.kids) {
            boolean any = false;
            for (Node l : k.leaves()) {
                any |= picked.contains(l);
            }
            if (!any) {
                out.add(k.mode == DecayGenerator.FLAVOR ? k.kids[0].particle.display : k.particle.display);
            } else if (!k.terminal()) {
                missed(k, picked, out);
            }
        }
    }

    /** Relative rates of mistaking one kind for another, against the kaon-for-pion rate: e, μ, π, K, p. */
    private static final double[][] CONFUSION = {
        {0, 0, 1 / 15.0, 0, 0},
        {0, 0, 1 / 6.0, 0, 0},
        {1 / 15.0, 1 / 6.0, 0, 1, 1 / 3.0},
        {0, 1 / 6.0, 1, 0, 2 / 3.0},
        {0, 0, 1 / 3.0, 2 / 3.0, 0}};

    /** How often a particle of one kind is taken for another of the same charge. */
    double rate(Particle have, Particle want) {
        final int a = species(have);
        final int b = species(want);
        if (a < 0 || b < 0 || have.charge3() != want.charge3()) {
            return 0;
        }
        return options.misid * CONFUSION[a][b];
    }

    /** The confusion table's row: e, μ, π, K, p; -1 for the others. */
    static int species(Particle p) {
        return switch (Math.abs(p.pdg)) {
            case 11 -> 0;
            case 13 -> 1;
            case 211 -> 2;
            case 321 -> 3;
            case 2212 -> 4;
            default -> -1;
        };
    }

    /* ---- the window ---------------------------------------------------------------------------------------------- */

    private void window(List<Component> found) {
        double top = 0;
        for (Component c : found) {
            if (c.kind == Kind.PEAK) {
                final Particle x = c.family.particle;
                top = Math.max(top, x.mass + 5 * Math.max(0, x.width));
            }
        }
        if (top == 0) {
            for (Component c : found) {
                top = Math.max(top, c.family.particle.mass);
            }
        }
        lo = Double.isNaN(options.lo) ? threshold : options.lo;
        hi = Double.isNaN(options.hi) ? Math.max(1.5 * threshold, Math.min(200000, top * 1.05)) : options.hi;
        if (!(hi > lo)) {
            throw new IllegalArgumentException(String.format(Locale.ROOT,
                "The window is empty: %.1f to %.1f MeV.", lo, hi));
        }
        // A window over more than a decade is drawn in the logarithm of the mass; one that starts at zero (two
        // photons) starts at 1 MeV instead, unless the range was asked for, which stays as it is, evenly binned.
        logarithmic = hi / Math.max(lo, 1) > 12 && (lo > 0 || Double.isNaN(options.lo));
        if (logarithmic && lo < 1) {
            lo = 1;
        }
        final int n = options.bins > 0 ? options.bins : 300;
        edges = edges(lo, hi, n, logarithmic);
    }

    /** Bin edges, evenly spaced or evenly spaced in the logarithm. */
    public static double[] edges(double lo, double hi, int n, boolean log) {
        final double[] e = new double[n + 1];
        final boolean ln = log && lo > 0;
        for (int i = 0; i <= n; i++) {
            e[i] = ln ? lo * Math.pow(hi / lo, (double) i / n) : lo + (hi - lo) * i / n;
        }
        return e;
    }

    /** Whether a component could reach the window at all: no generated decay is needed to rule most out. */
    private boolean reachable(Component c) {
        double least = 0;
        for (Particle p : c.assigned) {
            least += p.mass;
        }
        final double most = DecayGenerator.top(c.tree) * (c.misids > 0 ? 1.6 : 1.0) + 1;
        return least < hi && most > lo;
    }

    /* ---- generated shapes ------------------------------------------------------------------------------------------ */

    /** The share of a few generated decays inside the window. */
    private double pilot(Component c, DecayGenerator g, int n) {
        if (c.kind == Kind.PEAK) {
            return peakShare(c, g);
        }
        int in = 0;
        final double a = lo * 0.98;
        final double b = hi * 1.02;
        for (int i = 0; i < n; i++) {
            final double m = measure(c, g.decay(c.tree, g.momentum(options.momentum)))[0];
            if (m >= a && m <= b) {
                in++;
            }
        }
        return (double) in / n;
    }

    /** The share of a peak's line shape inside the window. */
    private double peakShare(Component c, DecayGenerator g) {
        final Particle x = c.family.particle;
        if (!DecayGenerator.wide(x)) {
            return x.mass >= lo * 0.98 && x.mass <= hi * 1.02 ? 1 : 0;
        }
        int in = 0;
        for (int i = 0; i < 4000; i++) {
            final double m = g.topMass(c.tree);
            if (m >= lo * 0.98 && m <= hi * 1.02) {
                in++;
            }
        }
        return in / 4000.0;
    }

    /** Groups of resolution: the decays split by how well their mass is measured. */
    private static final int GROUPS = 4;
    /** Cells of mass per group. */
    private static final int CELLS = 3000;

    /** Masses and resolutions of generated decays. */
    private static final class Sample {
        double[] mass = new double[1024];
        double[] scale = new double[1024];
        int n;

        void add(double m, double s) {
            if (n == mass.length) {
                mass = Arrays.copyOf(mass, 2 * n);
                scale = Arrays.copyOf(scale, 2 * n);
            }
            mass[n] = m;
            scale[n++] = s;
        }
    }

    /**
     * A component's shape. A first batch of decays gives its features (where it lies, its edge, its most probable
     * mass) and its resolution; a peak then takes the line shape itself, the rest more decays until enough of them
     * land in the window, so a structure the window only grazes is as smooth there as one it holds whole.
     */
    private void generate(Component c, DecayGenerator g) {
        final boolean peak = c.kind == Kind.PEAK;
        final int batch = (int) Math.max(500, Math.round(options.statistics * (peak ? 4000 : 30000)));
        final Sample all = new Sample();
        for (int i = 0; i < batch; i++) {
            final double[] r = measure(c, g.decay(c.tree, g.momentum(options.momentum)));
            if (r[0] == r[0]) {
                all.add(r[0], r[1]);
            }
        }
        c.groupScale = new double[GROUPS];
        c.cellMass = new double[GROUPS][];
        c.cellWeight = new double[GROUPS][];
        c.generated = batch;
        c.efficiency = (double) all.n / batch;
        if (all.n == 0) {
            for (int k = 0; k < GROUPS; k++) {
                c.cellMass[k] = new double[0];
                c.cellWeight[k] = new double[0];
            }
            c.low = c.high = c.mode = c.edge = Double.NaN;
            return;
        }
        features(c, all);
        if (peak) {
            // The line shape itself, not the generated masses: smooth, and exact where the catalog's width is; scaled
            // by the share of decays the momentum floor lets through.
            final double eff = (double) all.n / batch;
            final double[][] shape = peakCells(c, g);
            final double[] sc = Arrays.copyOf(all.scale, all.n);
            Arrays.sort(sc);
            for (int k = 0; k < GROUPS; k++) {
                final int a = k * all.n / GROUPS;
                final int b = (k + 1) * all.n / GROUPS;
                double s = 0;
                for (int i = a; i < b; i++) {
                    s += sc[i];
                }
                c.groupScale[k] = s / Math.max(1, b - a);
                c.cellMass[k] = shape[0];
                c.cellWeight[k] = new double[shape[1].length];
                for (int j = 0; j < shape[1].length; j++) {
                    c.cellWeight[k][j] = eff * shape[1][j] / GROUPS;
                }
            }
            final Particle x = c.family.particle;
            c.low = x.mass - x.width;
            c.high = x.mass + x.width;
            c.mode = x.mass;
            c.edge = x.mass;
            lattice(c);
            return;
        }
        // The window, widened by what the resolution could carry into it.
        final double[] sc = Arrays.copyOf(all.scale, all.n);
        Arrays.sort(sc);
        final double margin = Math.max(0.01 * hi, 18 * options.resolution * sc[(int) (0.95 * (all.n - 1))]);
        final double wlo = lo - margin;
        final double whi = hi + margin;
        final Sample in = new Sample();
        for (int i = 0; i < all.n; i++) {
            if (all.mass[i] >= wlo && all.mass[i] <= whi) {
                in.add(all.mass[i], all.scale[i]);
            }
        }
        final int target = (int) Math.round(options.statistics * 12000);
        final long cap = 20L * batch;
        long total = batch;
        while (in.n < target && total < cap) {
            for (int i = 0; i < batch; i++) {
                final double[] r = measure(c, g.decay(c.tree, g.momentum(options.momentum)));
                if (r[0] >= wlo && r[0] <= whi) {
                    in.add(r[0], r[1]);
                }
            }
            total += batch;
        }
        c.generated = (int) Math.min(Integer.MAX_VALUE, total);
        if (in.n == 0) {
            for (int k = 0; k < GROUPS; k++) {
                c.cellMass[k] = new double[0];
                c.cellWeight[k] = new double[0];
            }
            return;
        }
        // Resolution groups by quantile of the per-decay resolution.
        final int n = in.n;
        final double[] mass = Arrays.copyOf(in.mass, n);
        final double[] scale = Arrays.copyOf(in.scale, n);
        final Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingDouble(i -> scale[i]));
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (double m : mass) {
            min = Math.min(min, m);
            max = Math.max(max, m);
        }
        final double width = Math.max(max - min, 1e-9);
        final double[] smooth = bandwidths(mass, scale, options.resolution, width);
        final double cellWidth = width / CELLS;
        for (int k = 0; k < GROUPS; k++) {
            final int a = k * n / GROUPS;
            final int b = (k + 1) * n / GROUPS;
            final double[] cells = new double[CELLS];
            double s = 0;
            for (int i = a; i < b; i++) {
                final int idx = order[i];
                s += scale[idx];
                deposit(cells, (mass[idx] - min) / cellWidth, smooth[idx] / cellWidth, 1.0 / total);
            }
            c.groupScale[k] = s / Math.max(1, b - a);
            int used = 0;
            for (double v : cells) {
                used += v > 0 ? 1 : 0;
            }
            c.cellMass[k] = new double[used];
            c.cellWeight[k] = new double[used];
            int j = 0;
            for (int i = 0; i < CELLS; i++) {
                if (cells[i] > 0) {
                    c.cellMass[k][j] = min + (i + 0.5) * cellWidth;
                    c.cellWeight[k][j++] = cells[i];
                }
            }
        }
        lattice(c);
    }

    /** The lattice steps of a component's resolution groups: a third of each group's assumed resolution. */
    private void lattice(Component c) {
        c.lattice = new double[GROUPS];
        for (int k = 0; k < GROUPS; k++) {
            c.lattice[k] = Math.max(1e-6, options.resolution * c.groupScale[k] / 3);
        }
    }

    /** Where a component lies, its edge, its most probable mass and its typical resolution, from all its decays. */
    private static void features(Component c, Sample all) {
        final int n = all.n;
        final double[] sorted = Arrays.copyOf(all.mass, n);
        Arrays.sort(sorted);
        c.low = sorted[(int) (0.05 * (n - 1))];
        c.high = sorted[(int) (0.95 * (n - 1))];
        c.edge = sorted[n - 1];
        final double[] sc = Arrays.copyOf(all.scale, n);
        Arrays.sort(sc);
        c.scale = sc[n / 2];
        // The most probable mass, from a histogram of 120 bins between the 1 % point and the edge.
        final double hl = sorted[(int) (0.01 * (n - 1))];
        final double hh = c.edge;
        final int[] h = new int[120];
        for (double m : sorted) {
            if (m >= hl && m <= hh && hh > hl) {
                h[Math.min(119, (int) ((m - hl) / (hh - hl) * 120))]++;
            }
        }
        int arg = 0;
        for (int i = 1; i < h.length; i++) {
            if (h[i] > h[arg]) {
                arg = i;
            }
        }
        c.mode = hh > hl ? hl + (arg + 0.5) * (hh - hl) / 120 : hl;
    }

    /**
     * Each generated decay's smoothing width: a balloon kernel 0.6 times the span of its 40 nearest neighbors in mass,
     * at most 3 % of the range and half the decay's own resolution. Where decays crowd (a sharp edge) it is far below
     * the resolution and changes nothing; in a sparse tail it spreads a few decays over the mass they stand for,
     * instead of leaving noise; nowhere does it widen a shape by more than a ninth of what the resolution does.
     */
    private static double[] bandwidths(double[] mass, double[] scale, double eps, double range) {
        final int n = mass.length;
        final Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingDouble(i -> mass[i]));
        final int k = 20;
        final double[] h = new double[n];
        for (int r = 0; r < n; r++) {
            final int lo = Math.max(0, r - k);
            final int hi = Math.min(n - 1, r + k);
            h[order[r]] = Math.min(Math.min(0.03 * range, 0.5 * eps * scale[order[r]]),
                0.6 * (mass[order[hi]] - mass[order[lo]]));
        }
        return h;
    }

    /** A weight put into cells: at a cell, or spread by a Gaussian `h` cells wide, kept whole inside the cells. */
    private static void deposit(double[] cells, double x, double h, double w) {
        final int n = cells.length;
        if (h < 0.5) {
            cells[Math.max(0, Math.min(n - 1, (int) x))] += w;
            return;
        }
        final int a = Math.max(0, (int) Math.floor(x - 3 * h));
        final int b = Math.min(n - 1, (int) Math.ceil(x + 3 * h));
        double total = 0;
        for (int i = a; i <= b; i++) {
            final double d = (i + 0.5 - x) / h;
            total += Math.exp(-0.5 * d * d);
        }
        if (!(total > 0)) {
            cells[Math.max(0, Math.min(n - 1, (int) x))] += w;
            return;
        }
        for (int i = a; i <= b; i++) {
            final double d = (i + 0.5 - x) / h;
            cells[i] += w * Math.exp(-0.5 * d * d) / total;
        }
    }

    /** A peak's line shape as cells of mass: one cell for a narrow state, the tabulated Breit–Wigner for a wide one. */
    private static double[][] peakCells(Component c, DecayGenerator g) {
        final Particle x = c.family.particle;
        if (!DecayGenerator.wide(x)) {
            return new double[][]{{x.mass}, {1}};
        }
        final double lo = DecayGenerator.bottom(c.tree);
        final double hi = DecayGenerator.top(c.tree);
        final int n = 2400;
        final double[] m = new double[n];
        final double[] w = new double[n];
        double total = 0;
        for (int i = 0; i < n; i++) {
            m[i] = lo + (hi - lo) * (i + 0.5) / n;
            w[i] = g.lineShape(c.tree, m[i]);
            total += w[i];
        }
        for (int i = 0; i < n; i++) {
            w[i] = total > 0 ? w[i] / total : 0;
        }
        return new double[][]{m, w};
    }

    /**
     * The mass of the picked particles, each taken as the kind assigned to it, and its resolution per unit δp/p: the
     * spread of m from each track's δp (tracks, and states made of tracks) or δE (photons, π⁰ and η: 2 %/√E ⊕ 1 % at the
     * nominal δp/p, scaled with it).
     */
    double[] measure(Component c, Track top) {
        final List<Track> leaves = top.leaves();
        if (!combined(c, top, leaves)) {
            return new double[]{Double.NaN, 0};
        }
        double e = 0;
        double px = 0;
        double py = 0;
        double pz = 0;
        final double[] energy = new double[c.picks.length];
        for (int s = 0; s < c.picks.length; s++) {
            final Track t = leaves.get(c.picks[s]);
            final double m = c.assigned[s].mass;
            final double p2 = t.p[0] * t.p[0] + t.p[1] * t.p[1] + t.p[2] * t.p[2];
            energy[s] = Math.sqrt(p2 + m * m);
            e += energy[s];
            px += t.p[0];
            py += t.p[1];
            pz += t.p[2];
        }
        final double m2 = e * e - px * px - py * py - pz * pz;
        final double m = Math.sqrt(Math.max(0, m2));
        double var = 0;
        for (int s = 0; s < c.picks.length; s++) {
            final Track t = leaves.get(c.picks[s]);
            final double p2 = t.p[0] * t.p[0] + t.p[1] * t.p[1] + t.p[2] * t.p[2];
            final double rel = calorimetric(c.assigned[s])
                ? Math.sqrt(0.0004 / Math.max(1e-3, energy[s] / 1000) + 0.0001) / options.resolution : 1;
            final double d = 2 * (e * p2 / energy[s] - (px * t.p[0] + py * t.p[1] + pz * t.p[2])) * rel;
            var += d * d;
        }
        final double scale = m > 0 ? Math.sqrt(var) / (2 * m) : 0;
        return new double[]{m, scale};
    }

    /**
     * Whether the picked particles make one candidate: each charged track above the momentum floor, and every two of
     * them passing within the largest distance of closest approach, as a vertex fit of them all would ask. A pion
     * from a K⁰S that flew a meter is not paired with a kaon from the D vertex; the two pions of that K⁰S are. A
     * long-lived particle the final state names (K⁰S, Λ) is one of its ends, and its line counts as a track's.
     */
    private boolean combined(Component c, Track top, List<Track> leaves) {
        final Set<Track> picked = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int s = 0; s < c.picks.length; s++) {
            final Track t = leaves.get(c.picks[s]);
            picked.add(t);
            if (options.pmin > 0 && t.particle.charge3() != 0 && t.momentum() < options.pmin) {
                return false;
            }
        }
        if (!(options.doca > 0)) {
            return true;
        }
        final List<Track> pieces = new ArrayList<>();
        for (Track t : picked) {
            // A charged track, or a neutral one the final state names and its products' vertex shows (K⁰S, Λ, D⁰):
            // not a photon, a π⁰, a neutron or a K⁰L, which leave no line.
            if (t.particle.charge3() != 0 || !calorimetric(t.particle) && t.particle.mass > 0
                && DecayGenerator.lifetime(t.particle) < 1e-8) {
                pieces.add(t);
            }
        }
        for (int i = 0; i < pieces.size(); i++) {
            for (int j = i + 1; j < pieces.size(); j++) {
                if (doca(pieces.get(i), pieces.get(j)) > options.doca) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The distance of closest approach of two straight lines, each through where its particle was made. */
    static double doca(Track a, Track b) {
        final double[] d1 = {a.p[0], a.p[1], a.p[2]};
        final double[] d2 = {b.p[0], b.p[1], b.p[2]};
        final double[] w = {b.start[0] - a.start[0], b.start[1] - a.start[1], b.start[2] - a.start[2]};
        final double nx = d1[1] * d2[2] - d1[2] * d2[1];
        final double ny = d1[2] * d2[0] - d1[0] * d2[2];
        final double nz = d1[0] * d2[1] - d1[1] * d2[0];
        final double nn = Math.sqrt(nx * nx + ny * ny + nz * nz);
        final double l1 = Math.sqrt(d1[0] * d1[0] + d1[1] * d1[1] + d1[2] * d1[2]);
        final double l2 = Math.sqrt(d2[0] * d2[0] + d2[1] * d2[1] + d2[2] * d2[2]);
        if (nn <= 1e-9 * l1 * l2) {
            // Parallel: the distance of one start from the other line.
            final double cx = w[1] * d1[2] - w[2] * d1[1];
            final double cy = w[2] * d1[0] - w[0] * d1[2];
            final double cz = w[0] * d1[1] - w[1] * d1[0];
            return l1 > 0 ? Math.sqrt(cx * cx + cy * cy + cz * cz) / l1 : 0;
        }
        return Math.abs(w[0] * nx + w[1] * ny + w[2] * nz) / nn;
    }

    /** Measured by its energy in a calorimeter rather than by its curvature: γ, π⁰, η. */
    private static boolean calorimetric(Particle p) {
        final int a = Math.abs(p.pdg);
        return a == 22 || a == 111 || a == 221;
    }

    /* ---- templates ------------------------------------------------------------------------------------------------- */

    /**
     * The share of the component's decays in each bin [e_i, e_i+1), at momentum resolution eps (δp/p) and mass scale
     * 1 + alpha: each cell of mass spread by a Gaussian of its group's resolution.
     */
    public static double[] template(Component c, double[] e, double eps, double alpha) {
        final int nb = e.length - 1;
        final double[] out = new double[nb];
        final double s = 1 + alpha;
        double narrowest = Double.MAX_VALUE;
        for (int i = 0; i < nb; i++) {
            narrowest = Math.min(narrowest, e[i + 1] - e[i]);
        }
        final double[] edges = new double[e.length];
        for (int i = 0; i < e.length; i++) {
            edges[i] = e[i] / s;
        }
        for (int g = 0; g < c.groupScale.length; g++) {
            if (c.cellMass[g].length > 0) {
                final double step = Math.max(c.lattice != null ? c.lattice[g] : eps * c.groupScale[g] / 3, narrowest / 8);
                smear(out, edges, c.cellMass[g], c.cellWeight[g], eps * c.groupScale[g], step);
            }
        }
        return out;
    }

    /**
     * Cells of mass smeared by a Gaussian of width sigma and integrated over the bins: the cells laid on a fixed
     * lattice of the given step (a third of the assumed resolution, an eighth of the narrowest bin at least), the
     * lattice convolved with the sampled Gaussian, and the bins read off its running sum. Some fifty times faster than
     * integrating each cell's Gaussian over the bins; the lattice does not move with sigma or the mass scale, so the
     * likelihood stays smooth in both for Minuit's derivatives.
     */
    private static void smear(double[] out, double[] e, double[] cm, double[] cw, double sigma, double step) {
        final int nb = out.length;
        final double reach = 7 * Math.max(sigma, 0);
        double a = Double.MAX_VALUE;
        double b = -Double.MAX_VALUE;
        for (double m : cm) {
            a = Math.min(a, m);
            b = Math.max(b, m);
        }
        a = Math.max(a, e[0] - reach);
        b = Math.min(b, e[nb] + reach);
        if (a > b) {
            return;
        }
        double h = step;
        final double ga0 = a - reach;
        final double gb0 = b + reach;
        if ((gb0 - ga0) / h > 400_000) {
            h = (gb0 - ga0) / 400_000;
        }
        final double ga = h * (Math.floor(ga0 / h) - 1);
        final int n = (int) Math.ceil((gb0 + h - ga) / h) + 1;
        final double[] grid = new double[n];
        for (int j = 0; j < cm.length; j++) {
            final double m = cm[j];
            if (m < a || m > b) {
                continue;
            }
            final double u = (m - ga) / h - 0.5;
            final int i0 = (int) Math.floor(u);
            final double f = u - i0;
            if (i0 >= 0 && i0 < n) {
                grid[i0] += cw[j] * (1 - f);
            }
            if (i0 + 1 >= 0 && i0 + 1 < n) {
                grid[i0 + 1] += cw[j] * f;
            }
        }
        double[] dens = grid;
        if (sigma > 0) {
            final int k = (int) Math.ceil(reach / h);
            final double[] kern = new double[2 * k + 1];
            double norm = 0;
            for (int j = -k; j <= k; j++) {
                final double z = j * h / sigma;
                kern[j + k] = Math.exp(-0.5 * z * z);
                norm += kern[j + k];
            }
            dens = new double[n];
            for (int i = 0; i < n; i++) {
                final double v = grid[i];
                if (v == 0) {
                    continue;
                }
                final int lo = Math.max(0, i - k);
                final int hi = Math.min(n - 1, i + k);
                for (int t = lo; t <= hi; t++) {
                    dens[t] += v * kern[t - i + k] / norm;
                }
            }
        }
        // Running sum at the grid's cell boundaries: cum[i] is the mass below ga + i·h; its slope there, the mean of
        // the two cells' densities, limited (Fritsch and Carlson) so the cubic between stays monotone.
        final double[] cum = new double[n + 1];
        final double[] slope = new double[n + 1];
        for (int i = 0; i < n; i++) {
            cum[i + 1] = cum[i] + dens[i];
        }
        for (int i = 0; i <= n; i++) {
            slope[i] = 0.5 * ((i > 0 ? dens[i - 1] : 0) + (i < n ? dens[i] : 0));
        }
        for (int i = 0; i < n; i++) {
            final double sec = dens[i];
            if (!(sec > 0)) {
                slope[i] = 0;
                slope[i + 1] = 0;
                continue;
            }
            final double x = slope[i] / sec;
            final double y = slope[i + 1] / sec;
            final double r = x * x + y * y;
            if (r > 9) {
                final double t = 3 / Math.sqrt(r);
                slope[i] = t * x * sec;
                slope[i + 1] = t * y * sec;
            }
        }
        double prev = below(cum, slope, ga, h, e[0]);
        for (int i = 0; i < nb; i++) {
            final double next = below(cum, slope, ga, h, e[i + 1]);
            out[i] += Math.max(0, next - prev);
            prev = next;
        }
    }

    /**
     * The mass below x on the grid: its running sum read by cubic Hermite interpolation between cell boundaries,
     * smooth in x, so bins whose edges the mass scale moves change smoothly too.
     */
    private static double below(double[] cum, double[] slope, double ga, double h, double x) {
        final double u = (x - ga) / h;
        if (u <= 0) {
            return 0;
        }
        final int n = cum.length - 1;
        if (u >= n) {
            return cum[n];
        }
        final int i = (int) u;
        final double t = u - i;
        final double t2 = t * t;
        final double t3 = t2 * t;
        return (2 * t3 - 3 * t2 + 1) * cum[i] + (t3 - 2 * t2 + t) * slope[i]
            + (-2 * t3 + 3 * t2) * cum[i + 1] + (t3 - t2) * slope[i + 1];
    }

    /** A Gaussian of weight w, mean mu and width sigma, integrated over each bin. */
    static void spread(double[] out, double[] e, double mu, double sigma, double w) {
        final int nb = out.length;
        if (!(sigma > 1e-6 * (e[nb] - e[0]) / nb)) {
            final int k = bin(e, mu);
            if (k >= 0) {
                out[k] += w;
            }
            return;
        }
        final double a = mu - 7 * sigma;
        final double b = mu + 7 * sigma;
        if (b <= e[0] || a >= e[nb]) {
            return;
        }
        int k0 = Math.max(0, bin(e, Math.max(a, e[0])));
        int k1 = bin(e, Math.min(b, Math.nextDown(e[nb])));
        if (k1 < 0) {
            k1 = nb - 1;
        }
        double prev = phi((e[k0] - mu) / sigma);
        for (int k = k0; k <= k1; k++) {
            final double next = phi((e[k + 1] - mu) / sigma);
            out[k] += w * (next - prev);
            prev = next;
        }
    }

    /** The bin holding x, -1 outside. */
    static int bin(double[] e, double x) {
        if (x < e[0] || x >= e[e.length - 1]) {
            return -1;
        }
        int i = Arrays.binarySearch(e, x);
        if (i >= 0) {
            return Math.min(i, e.length - 2);
        }
        return -i - 2;
    }

    /** The standard normal distribution function (Abramowitz and Stegun 7.1.26, to 1.5·10⁻⁷). */
    static double phi(double x) {
        if (x < -8) {
            return 0;
        }
        if (x > 8) {
            return 1;
        }
        final double z = Math.abs(x) / Math.sqrt(2);
        final double t = 1 / (1 + 0.3275911 * z);
        final double y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t
            + 0.254829592) * t * Math.exp(-z * z);
        return x >= 0 ? 0.5 * (1 + y) : 0.5 * (1 - y);
    }

    /** The components of a family together, each weighted, misidentified ones scaled by kappa per mistaken particle. */
    public static double[] family(Family f, double[] e, double eps, double alpha, double kappa) {
        final double[] out = new double[e.length - 1];
        for (Component c : f.parts) {
            final double[] t = template(c, e, eps, alpha);
            final double w = c.weight * Math.pow(kappa, c.misids);
            for (int i = 0; i < out.length; i++) {
                out[i] += w * t[i];
            }
        }
        return out;
    }

    /* ---- what else could peak -------------------------------------------------------------------------------------- */

    /** Particles in the window with no measured mode into the final state that the selection rules nonetheless allow. */
    private void possible() {
        final Set<Particle> peaked = new HashSet<>();
        for (Component c : components) {
            if (c.kind == Kind.PEAK) {
                peaked.add(c.family.particle);
                peaked.add(c.family.particle.anti);
            }
        }
        final List<Possible> out = new ArrayList<>();
        for (Particle x : ParticleCatalog.all()) {
            if (peaked.contains(x) || seenWhole(x) || x.kind == Particle.Kind.QUARK || DecayGenerator.flavorKaon(x)
                || x.mass < lo || x.mass > hi || x.mass <= threshold) {
                continue;
            }
            if (options.conjugate && x.anti != null && x.anti != x && x.pdg < 0) {
                continue;
            }
            for (List<Particle> fs : options.conjugate && !selfConjugate
                ? List.of(finalState, conjugateState) : List.of(finalState)) {
                try {
                    final SelectionRules.Verdict v = SelectionRules.judge(List.of(x), fs);
                    if (v.possible() && v.open() && competes(x, v.strength())) {
                        final StringBuilder d = new StringBuilder(x.display).append(" →");
                        for (Particle p : fs) {
                            d.append(' ').append(p.display);
                        }
                        out.add(new Possible(x, d.toString(), v.strength().word()));
                        break;
                    }
                } catch (RuntimeException e) {
                    // A process the reasoner cannot judge is not offered.
                }
            }
        }
        out.sort(Comparator.comparingInt((Possible p) -> strengthRank(p.strength())).thenComparingDouble(p -> p.particle().mass));
        possible.addAll(out.size() > 8 ? out.subList(0, 8) : out);
    }

    /**
     * Whether a decay of that strength could show beside the particle's own: a strongly decaying state's weak modes
     * are some 10⁻¹³ of its decays, an electromagnetic one's weak modes 10⁻⁷; a weakly decaying particle's are all
     * in reach.
     */
    static boolean competes(Particle x, SelectionRules.Strength s) {
        double tau = DecayGenerator.lifetime(x);
        if (!(tau > 0)) {
            // No width measured (D*⁰, B*⁰): the class of its own first measured decay.
            for (Particle.Mode m : x.modes) {
                if (!m.isInclusive()) {
                    final SelectionRules.Strength own = SelectionRules.judge(List.of(x), ParticleCatalog.products(m)).strength();
                    tau = own.strongFamily() ? 1e-23 : own.emFamily() ? 1e-18 : 1e-12;
                    break;
                }
            }
        }
        if (tau > 0 && tau < 1e-15) {
            return s.strongFamily() || s.emFamily();
        }
        return true;
    }

    private static int strengthRank(String word) {
        final SelectionRules.Strength[] all = SelectionRules.Strength.values();
        for (int i = 0; i < all.length; i++) {
            if (all[i].word().equals(word)) {
                return i;
            }
        }
        return all.length;
    }

    /* ---- the report ---------------------------------------------------------------------------------------------- */

    /** The atlas as lines for the console. */
    public List<String> report() {
        final List<String> out = new ArrayList<>();
        out.add("Atlas of the " + stateText() + " mass spectrum" + (options.conjugate && !selfConjugate
            ? ", with its charge conjugate " + text(conjugateState) : "") + ": " + mass(lo) + " to " + mass(hi));
        out.add(String.format(Locale.ROOT, "Tracks measured to δp/p = %.2f %%; decaying particles near %s/c; "
                + "K↔π mistaken %.1f %% of the time (p↔K %.1f %%, p↔π %.1f %%, π→μ %.2f %%).",
            100 * options.resolution, momentumText(options.momentum), 100 * options.misid,
            100 * options.misid * 2 / 3, 100 * options.misid / 3, 100 * options.misid / 6));
        out.add((options.doca > 0 ? String.format(Locale.ROOT, "Tracks made one candidate when every two pass within "
                + "%s mm, as one vertex", fmt(options.doca)) : "Any tracks combined, wherever they were made")
            + (options.pmin > 0 ? "; tracks above " + momentumText(options.pmin) + "/c." : "."));
        out.add("");
        if (components.isEmpty()) {
            out.add("Nothing in the catalog ends in " + stateText() + " inside this window: the spectrum is "
                + "combinatorial background only.");
            return out;
        }
        out.add(String.format(Locale.ROOT, "  %-24s %-46s %-14s %s", "where (MeV)", "what", "kind", "per decay"));
        for (Component c : components) {
            out.add(String.format(Locale.ROOT, "  %-24s %-46s %-14s %s", where(c), c.label, c.kind.word(),
                sci(c.weight * c.efficiency)));
        }
        out.add("");
        final List<String> names = new ArrayList<>();
        for (Family f : families) {
            names.add(f.label);
        }
        out.add(families.size() + (families.size() == 1 ? " family, one yield: " : " families, one yield each: ")
            + String.join(", ", names) + ". Within a family the catalog's fractions and the misidentification rates "
            + "fix the ratios; the yields are the decays of each particle, however it was made.");
        if (!possible.isEmpty()) {
            final List<String> p = new ArrayList<>();
            for (Possible x : possible) {
                p.add(x.decay() + " (" + x.strength() + ")");
            }
            out.add("Could peak here too, allowed by the selection rules though the catalog lists no such mode: "
                + String.join(", ", p) + ".");
        }
        out.add("Shapes are phase space through the resonances the catalog lists; form factors and spin "
            + "correlations are not modeled. " + candidates + " ways into " + stateText() + " found, "
            + components.size() + " reach the window.");
        return out;
    }

    private String where(Component c) {
        return switch (c.kind) {
            case PEAK -> DecayGenerator.wide(c.family.particle)
                ? massText(c.family.particle.mass) + ", Γ " + widthText(c.family.particle.width) + ", σ "
                    + widthText(options.resolution * c.scale)
                : massText(c.family.particle.mass) + ", σ " + widthText(options.resolution * c.scale);
            // Where most of it is, and its span: the rows are in the order of the first number.
            case PARTIAL, PARTIAL_MISID -> String.format(Locale.ROOT, "%s (%s to %s)", round(c.mode),
                round(Math.min(c.low, c.mode)), round(Math.max(c.edge, c.mode)));
            case REFLECTION -> String.format(Locale.ROOT, "%s (%s to %s)", round(c.mode),
                round(Math.min(c.low, c.mode)), round(Math.max(c.high, c.mode)));
        };
    }

    private static String massText(double m) {
        return String.format(Locale.ROOT, m >= 10000 ? "%.0f" : "%.1f", m);
    }

    private static String widthText(double w) {
        return String.format(Locale.ROOT, w >= 100 ? "%.0f" : w >= 1 ? "%.3g" : "%.2g", w);
    }

    static String round(double m) {
        return String.format(Locale.ROOT, "%.0f", m);
    }

    static String sci(double v) {
        if (v == 0) {
            return "0";
        }
        if (v >= 1e-3) {
            return String.format(Locale.ROOT, "%.3g", v);
        }
        final int e = (int) Math.floor(Math.log10(v));
        return String.format(Locale.ROOT, "%.2f×10%s", v / Math.pow(10, e), superscript(e));
    }

    static String superscript(int e) {
        final String digits = "⁰¹²³⁴⁵⁶⁷⁸⁹";
        final StringBuilder b = new StringBuilder(e < 0 ? "⁻" : "");
        for (char ch : String.valueOf(Math.abs(e)).toCharArray()) {
            b.append(digits.charAt(ch - '0'));
        }
        return b.toString();
    }

    /** A mass in MeV or GeV, as reads best. */
    public static String mass(double m) {
        return m >= 1000 ? String.format(Locale.ROOT, "%.3g GeV", m / 1000).replace(".0 GeV", " GeV")
            : String.format(Locale.ROOT, "%.0f MeV", m);
    }

    /** A short number: up to three significant digits, no trailing zeros. */
    static String fmt(double v) {
        final String t = String.format(Locale.ROOT, "%.3g", v);
        return t.contains("e") || !t.contains(".") ? t : t.replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private static String momentumText(double p) {
        return p <= 0 ? "rest" : p >= 1000 ? String.format(Locale.ROOT, "%.3g GeV", p / 1000)
            : String.format(Locale.ROOT, "%.0f MeV", p);
    }

    /** The final state as text: "K⁻π⁺". */
    public String stateText() {
        return text(finalState);
    }

    static String text(List<Particle> ps) {
        final StringBuilder b = new StringBuilder();
        for (Particle p : ps) {
            b.append(p.display);
        }
        return b.toString();
    }

    /** A C++ identifier from a particle or a final state's names: "K*bar0" → "Kstarbar0", "J/psi" → "Jpsi". */
    public static String identifier(String s) {
        final String t = s.replace("*", "star").replace("+", "p").replace("-", "m").replace("'", "prime")
            .replaceAll("[^A-Za-z0-9_]", "");
        return t.isEmpty() || Character.isDigit(t.charAt(0)) ? "x" + t : t;
    }

    /** A file name for the final state: "Km_pip". */
    public String fileName() {
        final List<String> parts = new ArrayList<>();
        for (Particle p : finalState) {
            parts.add(identifier(p.name));
        }
        return String.join("_", parts);
    }

    private static boolean sameMultiset(List<Particle> a, List<Particle> b) {
        final List<String> x = new ArrayList<>();
        final List<String> y = new ArrayList<>();
        for (Particle p : a) {
            x.add(p.name);
        }
        for (Particle p : b) {
            y.add(p.name);
        }
        x.sort(null);
        y.sort(null);
        return x.equals(y);
    }

    /* ---- accessors ------------------------------------------------------------------------------------------------- */

    public List<Particle> finalState() {
        return finalState;
    }

    public List<Family> families() {
        return families;
    }

    public List<Component> components() {
        return components;
    }

    public List<Possible> possibleOthers() {
        return possible;
    }

    public Options options() {
        return options;
    }

    public double lo() {
        return lo;
    }

    public double hi() {
        return hi;
    }

    public double threshold() {
        return threshold;
    }

    public double[] edges() {
        return edges;
    }

    public boolean logarithmic() {
        return logarithmic;
    }

    public boolean conjugateIncluded() {
        return options.conjugate && !selfConjugate;
    }
}
