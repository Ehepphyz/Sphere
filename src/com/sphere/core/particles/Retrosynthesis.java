package com.sphere.core.particles;

import com.sphere.core.particles.Particle.Mode;
import com.sphere.core.particles.SelectionRules.Strength;
import com.sphere.core.particles.SelectionRules.Verdict;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.Predicate;

/**
 * Particle retrosynthesis: how to make a particle. As a chemist works back from a molecule to the reagents that
 * make it, the reasoner works back from the particle wanted to the collisions that make it at the lowest energy:
 * the lightest co-products that balance every quantum number the interaction keeps, the threshold that follows,
 * the secondary beams (a kaon beam, an antiproton beam) that lower it, and the heavier particles whose decays
 * deliver it.
 *
 * <p>The search is A* over sets of particles, cheapest total mass first. Its heuristic, for each quantum number
 * still unbalanced, multiplies what is missing by the least mass any particle pays per unit of it; it never
 * overestimates, so the sets come out in order of mass, and the first is the true threshold.
 */
public final class Retrosynthesis {

    private Retrosynthesis() {
    }

    /* ------------------------------------------------------------------ */
    /* The search                                                          */
    /* ------------------------------------------------------------------ */

    /** A set of particles the search found: they balance the ledger asked for. */
    public record Found(List<Particle> particles, double mass) {
    }

    /** What to balance, with what, and how far to look. */
    public static final class Search {
        final int[] target;
        final int[] components;
        final List<Particle> pool;
        int minParticles = 1;
        int maxParticles = 4;
        int maxNodes = 300_000;
        double maxMass = Double.POSITIVE_INFINITY;
        char flavor;
        int flavorContent;

        /**
         * @param target     what the particles must add up to, component by component of the ledger
         * @param components the components that must balance (the others are free)
         * @param pool       the particles the sets are made of
         */
        public Search(int[] target, int[] components, List<Particle> pool) {
            this.target = target.clone();
            this.components = components.clone();
            this.pool = new ArrayList<>(pool);
            this.pool.sort(Comparator.comparingDouble(Particle::mass));
        }

        public Search particles(int min, int max) {
            minParticles = min;
            maxParticles = max;
            return this;
        }

        public Search maxMass(double m) {
            maxMass = m;
            return this;
        }

        public Search nodes(int n) {
            maxNodes = n;
            return this;
        }

        /** The sets must hold at least this many quarks of flavor f, open or hidden (2 for a D D̄ pair). */
        public Search content(char f, int units) {
            flavor = f;
            flavorContent = units;
            return this;
        }
    }

    private static final class Node {
        final Node parent;
        final int index;
        final int count;
        final double cost;
        final double f;
        final int[] deficit;
        final int content;
        final long order;

        Node(Node parent, int index, int count, double cost, double f, int[] deficit, int content, long order) {
            this.parent = parent;
            this.index = index;
            this.count = count;
            this.cost = cost;
            this.f = f;
            this.deficit = deficit;
            this.content = content;
            this.order = order;
        }
    }

    /** How many nodes the last search expanded, to tell an exhausted search from a short one. */
    static int lastNodes;

    /**
     * Visits the balanced sets in order of total mass until the visitor returns true, k sets have been visited, or
     * the search runs out of nodes or of mass.
     */
    public static void search(Search s, int k, Predicate<Found> visitor) {
        final List<Particle> pool = s.pool;
        final int n = pool.size();
        final double[] unitPos = new double[Particle.LEDGER];
        final double[] unitNeg = new double[Particle.LEDGER];
        java.util.Arrays.fill(unitPos, Double.POSITIVE_INFINITY);
        java.util.Arrays.fill(unitNeg, Double.POSITIVE_INFINITY);
        double unitContent = Double.POSITIVE_INFINITY;
        final int[] content = new int[n];
        for (int i = 0; i < n; i++) {
            final Particle p = pool.get(i);
            for (int c : s.components) {
                final int l = p.ledger[c];
                if (l > 0) {
                    unitPos[c] = Math.min(unitPos[c], p.mass / l);
                } else if (l < 0) {
                    unitNeg[c] = Math.min(unitNeg[c], p.mass / -l);
                }
            }
            if (s.flavor != 0) {
                content[i] = flavorContent(p, s.flavor);
                if (content[i] > 0) {
                    unitContent = Math.min(unitContent, p.mass / content[i]);
                }
            }
        }
        final PriorityQueue<Node> open = new PriorityQueue<>(
            Comparator.comparingDouble((Node a) -> a.f).thenComparingInt(a -> a.count).thenComparingLong(a -> a.order));
        long order = 0;
        final int[] d0 = s.target.clone();
        final double h0 = heuristic(d0, 0, s, unitPos, unitNeg, unitContent);
        if (Double.isInfinite(h0)) {
            lastNodes = 0;
            return;
        }
        open.add(new Node(null, -1, 0, 0, h0, d0, 0, order++));
        int visited = 0;
        int nodes = 0;
        while (!open.isEmpty() && nodes < s.maxNodes) {
            final Node node = open.poll();
            nodes++;
            if (node.f > s.maxMass) {
                break;
            }
            if (node.count >= s.minParticles && balanced(node.deficit, s.components) && node.content >= s.flavorContent) {
                final List<Particle> set = new ArrayList<>();
                for (Node x = node; x.parent != null; x = x.parent) {
                    set.add(0, pool.get(x.index));
                }
                visited++;
                if (visitor.test(new Found(List.copyOf(set), node.cost)) || visited >= k) {
                    break;
                }
            }
            if (node.count >= s.maxParticles) {
                continue;
            }
            for (int i = Math.max(node.index, 0); i < n; i++) {
                final Particle p = pool.get(i);
                final int[] d = node.deficit.clone();
                for (int c = 0; c < d.length; c++) {
                    d[c] -= p.ledger[c];
                }
                final int ct = node.content + content[i];
                final double h = heuristic(d, ct, s, unitPos, unitNeg, unitContent);
                if (Double.isInfinite(h)) {
                    continue;
                }
                final double cost = node.cost + p.mass;
                final double f = cost + h;
                if (f > s.maxMass) {
                    continue;
                }
                open.add(new Node(node, i, node.count + 1, cost, f, d, ct, order++));
            }
        }
        lastNodes = nodes;
    }

    /** The first k balanced sets, in order of mass. */
    public static List<Found> cheapest(Search s, int k) {
        final List<Found> out = new ArrayList<>();
        search(s, k, f -> {
            out.add(f);
            return false;
        });
        return out;
    }

    private static boolean balanced(int[] d, int[] components) {
        for (int c : components) {
            if (d[c] != 0) {
                return false;
            }
        }
        return true;
    }

    private static double heuristic(int[] d, int content, Search s, double[] unitPos, double[] unitNeg,
                                     double unitContent) {
        double h = 0;
        for (int c : s.components) {
            if (d[c] > 0) {
                h = Math.max(h, d[c] * unitPos[c]);
            } else if (d[c] < 0) {
                h = Math.max(h, -d[c] * unitNeg[c]);
            }
        }
        if (content < s.flavorContent) {
            h = Math.max(h, (s.flavorContent - content) * unitContent);
        }
        return h;
    }

    /** Quarks of flavor f a particle holds, counting a hidden pair (cc̄ in J/ψ) as two. */
    static int flavorContent(Particle p, char f) {
        final int q = Particle.QUARKS.indexOf(f);
        int c = Math.abs(p.net[q]);
        if (p.hidden == f) {
            c += 2;
        }
        return c;
    }

    /* ------------------------------------------------------------------ */
    /* Pools                                                               */
    /* ------------------------------------------------------------------ */

    public static final int[] ALL = {Particle.Q3, Particle.B3, Particle.LE, Particle.LMU, Particle.LTAU,
        Particle.S, Particle.C, Particle.BOT, Particle.TOP};

    /** Hadrons: all, or only those that live long enough to fly (stable against the strong interaction). */
    static List<Particle> hadrons(boolean longLivedOnly, Particle... except) {
        final List<Particle> out = new ArrayList<>();
        for (Particle p : ParticleCatalog.all()) {
            if (!p.isHadron() || p.stands != null || contains(except, p)) {
                continue;
            }
            if (longLivedOnly && !p.longLived() && !p.flavorOnly()) {
                continue;
            }
            out.add(p);
        }
        return out;
    }

    /** Everything that can be a product: hadrons, leptons, neutrinos, the photon, the W, Z and Higgs bosons. */
    static List<Particle> everything(Particle... except) {
        final List<Particle> out = new ArrayList<>();
        for (Particle p : ParticleCatalog.all()) {
            if (p.stands != null || p.kind == Particle.Kind.QUARK || contains(except, p)) {
                continue;
            }
            out.add(p);
        }
        return out;
    }

    static List<Particle> leptons() {
        final List<Particle> out = new ArrayList<>();
        for (Particle p : ParticleCatalog.all()) {
            if (p.isChargedLepton()) {
                out.add(p);
            }
        }
        return out;
    }

    private static boolean contains(Particle[] ps, Particle p) {
        for (Particle q : ps) {
            if (q == p) {
                return true;
            }
        }
        return false;
    }

    static int[] ledgerOf(List<Particle> ps) {
        return SelectionRules.sum(ps);
    }

    /* ------------------------------------------------------------------ */
    /* Making a particle                                                   */
    /* ------------------------------------------------------------------ */

    /** A reaction that makes the particle, with what it costs. */
    public record Route(List<Particle> initial, List<Particle> products, Verdict verdict, double sqrtS,
                        double beamEnergy, double beamMomentum, boolean collider) {
        public String text() {
            return SelectionRules.text(initial) + " → " + SelectionRules.text(products);
        }
    }

    /** Two steps: a primary proton beam makes a secondary beam, the secondary beam makes the particle. */
    public record Chain(Route production, Route use, double primaryEnergy, double primaryMomentum) {
    }

    /** A heavier particle whose decay delivers the one wanted, and how to make that one. */
    public record DecayRoute(Particle parent, Mode mode, Verdict verdict, Route parentRoute) {
    }

    /** All the routes to one particle. */
    public record Plan(Particle wanted, List<Route> direct, List<Chain> chains, List<DecayRoute> decays,
                       List<String> notes) {
    }

    /** The beams and targets tried when none is given: fixed-target beams on protons, and colliders. */
    static final String[][] DEFAULT_BEAMS = {
        {"p", "p"}, {"pi-", "p"}, {"pi+", "p"}, {"K-", "p"}, {"K+", "p"}, {"pbar", "p"}, {"gamma", "p"},
        {"e+", "e-"},
    };

    static final String[] SECONDARIES = {"pi-", "pi+", "K-", "K+", "pbar"};

    /** The routes to particle x from the default beams. */
    public static Plan make(Particle x) {
        return make(x, null);
    }

    /** The routes to particle x; from the beams a and b when they are given. */
    public static Plan make(Particle x, List<Particle> beams) {
        final List<Route> direct = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        if (beams != null) {
            direct.addAll(routes(x, beams.get(0), beams.get(1), 4));
            if (direct.isEmpty()) {
                notes.add("no reaction of " + SelectionRules.text(beams) + " makes " + x.display
                    + " with up to five co-products through the strong or electromagnetic interaction");
            }
            return new Plan(x, direct, List.of(), List.of(), notes);
        }
        for (String[] b : DEFAULT_BEAMS) {
            direct.addAll(routes(x, ParticleCatalog.find(b[0]), ParticleCatalog.find(b[1]), 2));
        }
        direct.sort(Comparator.comparingDouble(Route::sqrtS));
        // Chains through a secondary beam made by a primary proton beam.
        final List<Chain> chains = new ArrayList<>();
        final Particle proton = ParticleCatalog.find("p");
        for (String name : SECONDARIES) {
            final Particle sec = ParticleCatalog.find(name);
            Route use = null;
            for (Route r : direct) {
                if (r.initial().get(0) == sec && !r.collider() && (use == null || r.beamMomentum() < use.beamMomentum())) {
                    use = r;
                }
            }
            if (use == null) {
                continue;
            }
            final List<Route> made = routes(sec, proton, proton, 1);
            if (made.isEmpty()) {
                continue;
            }
            final Route production = made.get(0);
            double recoil = 0;
            for (Particle p : production.products()) {
                if (p != sec) {
                    recoil += p.mass;
                }
            }
            if (production.products().indexOf(sec) < 0) {
                continue;
            }
            final double e1 = Kinematics.beamEnergyFor(proton.mass, proton.mass, sec.mass, recoil, use.beamMomentum());
            chains.add(new Chain(production, use, e1, Kinematics.momentum(e1, proton.mass)));
        }
        chains.sort(Comparator.comparingDouble(Chain::primaryMomentum));
        // Routes through a decay.
        final List<DecayRoute> decays = new ArrayList<>();
        final Map<Particle, Route> parentRoutes = new LinkedHashMap<>();
        for (Particle parent : ParticleCatalog.all()) {
            if (parent == x || parent.stands != null) {
                continue;
            }
            for (Mode m : parent.modes) {
                if (m.isInclusive() || !m.products().contains(x.name)) {
                    continue;
                }
                final List<Particle> products = ParticleCatalog.products(m);
                final Verdict v = SelectionRules.judge(List.of(parent), products);
                final Route pr = parentRoutes.computeIfAbsent(parent, Retrosynthesis::bestRoute);
                decays.add(new DecayRoute(parent, m, v, pr));
            }
        }
        decays.sort(Comparator
            .comparingInt((DecayRoute d) -> d.parentRoute() != null && d.parentRoute().collider()
                && d.parentRoute().products().size() == 1 ? 0 : 1)
            .thenComparing(Comparator.comparingDouble((DecayRoute d) -> d.mode().fraction()).reversed()));
        if (direct.isEmpty()) {
            notes.add("no beam of the list makes it directly: its quantum numbers cannot be balanced with up to five "
                + "co-products");
        }
        return new Plan(x, direct, chains, decays, notes);
    }

    /** The cheapest way to make a parent: formation in e⁺e⁻ when it can be formed there, else its best route. */
    static Route bestRoute(Particle p) {
        final Particle ep = ParticleCatalog.find("e+");
        final Particle em = ParticleCatalog.find("e-");
        final List<Route> ee = routes(p, ep, em, 1);
        if (!ee.isEmpty() && ee.get(0).products().size() == 1) {
            return ee.get(0);
        }
        Route best = ee.isEmpty() ? null : ee.get(0);
        final Particle proton = ParticleCatalog.find("p");
        final List<Route> pp = routes(p, proton, proton, 1);
        if (!pp.isEmpty() && (best == null || pp.get(0).sqrtS() < best.sqrtS())) {
            best = pp.get(0);
        }
        return best;
    }

    /**
     * The k cheapest reactions a + b → x + co-products allowed by the strong interaction (or the electromagnetic
     * one, for a photon or an electron pair).
     */
    public static List<Route> routes(Particle x, Particle a, Particle b, int k) {
        final boolean leptonic = a.isLepton() || b.isLepton();
        final boolean photon = a.isPhoton() || b.isPhoton();
        final int[] target = ledgerOf(List.of(a, b));
        for (int c = 0; c < target.length; c++) {
            target[c] -= x.ledger[c];
        }
        if (x == a || x == b) {
            return List.of();
        }
        final List<Particle> pool = hadrons(true);
        if (leptonic && x.isLepton()) {
            pool.addAll(leptons());
        }
        if (leptonic || photon) {
            pool.add(ParticleCatalog.find("gamma"));
        }
        final Search s = new Search(target, ALL, pool).particles(0, 5).maxMass(x.mass + 25_000).nodes(150_000);
        final boolean collider = leptonic;
        final List<Route> out = new ArrayList<>();
        final java.util.Set<String> accepted = new java.util.HashSet<>();
        search(s, 60, f -> {
            if (f.particles().isEmpty() && x.mass < a.mass + b.mass) {
                // Formation needs √s = M, out of reach when the beam and target alone weigh more.
                return false;
            }
            // A cheaper route with fewer neutral pions or photons already says it.
            final StringBuilder core = new StringBuilder();
            boolean extra = false;
            for (Particle p : f.particles()) {
                if (p.isPhoton() || p.pdg == 111) {
                    extra = true;
                } else {
                    core.append(p.name).append(' ');
                }
            }
            if (extra && accepted.contains(core.toString())) {
                return false;
            }
            final List<Particle> products = new ArrayList<>();
            products.add(x);
            products.addAll(SelectionRules.conventional(f.particles()));
            final Verdict v = SelectionRules.judge(List.of(a, b), products);
            if (!acceptable(v, leptonic || photon)) {
                return false;
            }
            final double sqrtS = Math.max(f.mass() + x.mass, a.mass + b.mass);
            final double beam = collider ? Double.NaN : Kinematics.thresholdEnergy(a.mass, b.mass, sqrtS);
            out.add(new Route(List.of(a, b), List.copyOf(products), v, sqrtS, beam,
                collider ? Double.NaN : Kinematics.momentum(beam, a.mass), collider));
            accepted.add(core.toString());
            return out.size() >= k;
        });
        return out;
    }

    private static boolean acceptable(Verdict v, boolean electromagnetic) {
        final Strength s = v.strength();
        if (electromagnetic) {
            return s == Strength.ELECTROMAGNETIC || s == Strength.STRONG || s == Strength.STRONG_OZI;
        }
        return s == Strength.STRONG || s == Strength.STRONG_OZI;
    }

    /* ------------------------------------------------------------------ */
    /* Words                                                               */
    /* ------------------------------------------------------------------ */

    /** The plan as lines of text, for the console. */
    public static List<String> report(Plan plan) {
        final List<String> out = new ArrayList<>();
        final Particle x = plan.wanted();
        out.add("How to make " + x.display + " (" + x.name + ", " + mev(x.mass) + " MeV)");
        out.add("");
        if (!plan.direct().isEmpty()) {
            out.add("Directly, cheapest first (the co-products balance every quantum number the interaction keeps)");
            int shown = 0;
            for (Route r : plan.direct()) {
                if (shown++ >= 12) {
                    out.add("  ... " + (plan.direct().size() - 12) + " more");
                    break;
                }
                out.add("  " + pad(r.text(), 38) + "  " + threshold(r) + "   " + r.verdict().strength().word());
            }
            out.add("");
        }
        if (!plan.chains().isEmpty()) {
            out.add("Through a secondary beam, made by protons on protons");
            for (Chain c : plan.chains()) {
                final Particle sec = c.use().initial().get(0);
                out.add(String.format(Locale.ROOT, "  %s at %s GeV/c  ←  %s  ←  protons of %s GeV/c",
                    pad(c.use().text(), 30), gev(c.use().beamMomentum()), sec.display + " from " + c.production().text(),
                    gev(c.primaryMomentum())));
            }
            out.add("  (the primary momentum makes the secondary at the momentum it needs, thrown forward)");
            out.add("");
        }
        if (!plan.decays().isEmpty()) {
            out.add("Through a decay");
            int shown = 0;
            for (DecayRoute d : plan.decays()) {
                if (shown++ >= 8) {
                    break;
                }
                final String made = d.parentRoute() == null ? "" : "   " + d.parent().display + " from "
                    + d.parentRoute().text() + (d.parentRoute().collider()
                    ? " at √s = " + gev(d.parentRoute().sqrtS()) + " GeV"
                    : " at " + gev(d.parentRoute().beamMomentum()) + " GeV/c");
                out.add(String.format(Locale.ROOT, "  %s  %s%s", pad(d.parent().display + " → "
                    + SelectionRules.text(ParticleCatalog.products(d.mode())), 26), pad(percent(d.mode().fraction()), 9),
                    made));
            }
            out.add("");
        }
        out.addAll(plan.notes());
        return out;
    }

    static String threshold(Route r) {
        if (r.products().size() == 1) {
            return "√s = " + gev(r.sqrtS()) + " GeV (formation: the energy is tuned to it)"
                + (r.collider() ? "" : ", beam " + gev(r.beamMomentum()) + " GeV/c");
        }
        if (r.collider()) {
            return "√s ≥ " + gev(r.sqrtS()) + " GeV";
        }
        return "√s ≥ " + gev(r.sqrtS()) + " GeV, beam ≥ " + gev(r.beamMomentum()) + " GeV/c";
    }

    static String gev(double mev) {
        if (Double.isNaN(mev)) {
            return "?";
        }
        final double g = mev / 1000;
        return g >= 100 ? String.format(Locale.ROOT, "%.0f", g) : g >= 10 ? String.format(Locale.ROOT, "%.1f", g)
            : String.format(Locale.ROOT, "%.3f", g);
    }

    static String mev(double v) {
        return SelectionRules.mev(v);
    }

    static String percent(double f) {
        if (f >= 0.01) {
            return String.format(Locale.ROOT, "%.3g %%", f * 100);
        }
        return String.format(Locale.ROOT, "%.2g %%", f * 100);
    }

    static String pad(String s, int n) {
        final int len = s.codePointCount(0, s.length()) - combining(s);
        return len >= n ? s : s + " ".repeat(n - len);
    }

    /** Combining marks take no column (the bar of ν̄). */
    static int combining(String s) {
        int c = 0;
        for (int i = 0; i < s.length(); i++) {
            if (Character.getType(s.charAt(i)) == Character.NON_SPACING_MARK) {
                c++;
            }
        }
        return c;
    }
}
