package com.sphere.core.snn.graph;

import com.sphere.core.snn.Snn;
import com.sphere.core.snn.graph.GraphCatalog.Kind;
import com.sphere.core.snn.graph.GraphCatalog.PortInfo;
import com.sphere.core.snn.graph.GraphModel.Cell;
import com.sphere.core.snn.graph.GraphModel.Wire;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The network's intuition for a graph: what most likely comes next. A cell selected, it proposes the cells to put
 * after it (and, for an input nothing feeds, the arrow from a cell of the graph that fits, or the cell to put before),
 * each with how likely it is and why. Every proposal must be possible -- the types of the ports fit, the module is
 * reached in the language of the program -- and is ranked by what is known:
 *
 * <ul>
 *   <li>what usually follows: the arrows of every graph the network has seen (the graphs folder, its examples, the
 *       graph being drawn) and of the graphs its planner builds from the physics recipes it knows, counted by kind
 *       and port;</li>
 *   <li>what the network ran together: the Hebbian strength of the synapse between the two modules (memory.json, every
 *       platform's, faded with time);</li>
 *   <li>what the graph still lacks: a result when it has none, an output nothing reads yet; what it already has is
 *       not proposed twice;</li>
 *   <li>how the language reaches the module: native first, through Cling or the gateway after.</li>
 * </ul>
 *
 * Nothing here changes the graph: the canvas draws the proposals as ghosts, the user takes one (Tab, or a click).
 */
final class GraphSense {

    private GraphSense() {
    }

    /**
     * A proposal. {@code kind} is the cell to add (null when the proposal is an arrow from {@code existing}, a cell of
     * the graph). {@code after}: the new cell takes {@code anchorPort} of the anchor at its {@code port}; else it (or
     * the existing cell) gives {@code port} to the anchor's input {@code anchorPort}.
     */
    record Ghost(String kind, Cell existing, Cell anchor, String anchorPort, boolean after, String port, String function,
                 double score, double p, List<String> why) {
    }

    /** The physics the planner knows, said in words: each is built into a graph the network learns from. */
    static volatile List<String> recipes = List.of();

    // ==================================================================================================================
    // What the network has seen
    // ==================================================================================================================

    private static final class Seen {
        final Map<String, Map<String, Double>> outTo = new HashMap<>();    // "kindA|port" -> kindB -> times
        final Map<String, Map<String, Double>> inFrom = new HashMap<>();   // "kindB|port" -> kindA -> times
        final Map<String, Map<String, Double>> pairs = new HashMap<>();    // kindA -> kindB -> times
        final Map<String, Double> roots = new HashMap<>();                 // kinds that start a graph
        int graphs;

        void learn(GraphModel g, double weight) {
            if (g == null || g.cells.isEmpty()) {
                return;
            }
            graphs++;
            final Set<String> fed = new HashSet<>();
            for (Wire w : g.wires) {
                final Cell a = g.cell(w.fromCell());
                final Cell b = g.cell(w.toCell());
                if (a == null || b == null) {
                    continue;
                }
                if (w.isData()) {
                    add(outTo, a.kind + "|" + w.fromPort(), b.kind, weight);
                    add(inFrom, b.kind + "|" + w.toPort(), a.kind, weight);
                    add(pairs, a.kind, b.kind, weight);
                    fed.add(b.id);
                } else {
                    add(pairs, a.kind, b.kind, weight * 0.5);
                }
            }
            for (Cell c : g.cells) {
                if (!fed.contains(c.id)) {
                    roots.merge(c.kind, weight, Double::sum);
                }
            }
        }

        private static void add(Map<String, Map<String, Double>> m, String a, String b, double w) {
            m.computeIfAbsent(a, k -> new HashMap<>()).merge(b, w, Double::sum);
        }

        static double get(Map<String, Map<String, Double>> m, String a, String b) {
            final Map<String, Double> row = m.get(a);
            return row == null ? 0 : row.getOrDefault(b, 0.0);
        }

        static double total(Map<String, Map<String, Double>> m, String a) {
            final Map<String, Double> row = m.get(a);
            return row == null ? 0 : row.values().stream().mapToDouble(Double::doubleValue).sum();
        }
    }

    private static volatile Seen seen;
    private static volatile GraphCatalog seenFor;
    private static long seenStamp = -1;
    private static volatile long seenChecked;
    private static final java.util.concurrent.atomic.AtomicBoolean LEARNING = new java.util.concurrent.atomic.AtomicBoolean();

    /** Told, on Swing's thread, when what the network has seen was learned again: the proposals are made again. */
    static volatile Runnable learned;

    /**
     * What the network has seen. Swing's thread never waits for it: it is given what was learned last (nothing, the
     * very first time) while it is learned again in the background, and {@link #learned} is told when that is done.
     */
    private static Seen seen(GraphCatalog catalog) {
        final Seen s = seen;
        if (s != null && seenFor == catalog && System.currentTimeMillis() - seenChecked < 5000) {
            return s;
        }
        if (javax.swing.SwingUtilities.isEventDispatchThread()) {
            learnLater(catalog);
            return s != null ? s : new Seen();
        }
        return learn(catalog);
    }

    /** Learned now, on this thread (a worker's): what the window calls before it shows a new catalog. */
    static void warm(GraphCatalog catalog) {
        learn(catalog);
    }

    private static void learnLater(GraphCatalog catalog) {
        if (!LEARNING.compareAndSet(false, true)) {
            return;
        }
        final Thread t = new Thread(() -> {
            try {
                final Seen before = seen;
                if (learn(catalog) != before) {
                    final Runnable r = learned;
                    if (r != null) {
                        javax.swing.SwingUtilities.invokeLater(r);
                    }
                }
            } catch (RuntimeException e) {
                // nothing learned: the proposals go on with what was
            } finally {
                LEARNING.set(false);
            }
        }, "sphere-snn-sense");
        t.setDaemon(true);
        t.start();
    }

    /** Learned again when the catalog or the graphs on disk changed (their dates looked at every 5 s at most). */
    private static synchronized Seen learn(GraphCatalog catalog) {
        final long now = System.currentTimeMillis();
        if (seen != null && seenFor == catalog && now - seenChecked < 5000) {
            return seen;
        }
        seenChecked = now;
        final List<Path> files = graphFiles();
        long stamp = files.size();
        for (Path p : files) {
            try {
                stamp = 31 * stamp + Files.getLastModifiedTime(p).toMillis();
            } catch (IOException e) {
                // gone since
            }
        }
        if (seen != null && seenFor == catalog && stamp == seenStamp) {
            return seen;
        }
        final Seen s = new Seen();
        for (Path p : files) {
            try {
                s.learn(GraphModel.read(p), 1.0);
            } catch (IOException | RuntimeException e) {
                // a graph that cannot be read teaches nothing
            }
        }
        final GraphPlanner planner = new GraphPlanner(catalog);
        for (String r : recipes) {            // the physics the planner knows counts a little less than what was drawn
            try {
                s.learn(planner.describe(r).graph(), 0.6);
            } catch (RuntimeException e) {
                // a recipe the catalog cannot build
            }
        }
        seen = s;
        seenFor = catalog;
        seenStamp = stamp;
        return s;
    }

    /** The graphs on disk: the graphs folder and its examples, at most 400, none larger than 2 MB. */
    private static List<Path> graphFiles() {
        final List<Path> out = new ArrayList<>();
        final Path root = Snn.folder().resolve("graphs");
        if (!Files.isDirectory(root)) {
            return out;
        }
        try (Stream<Path> s = Files.walk(root, 3)) {
            s.filter(p -> p.getFileName().toString().endsWith(".snng")).filter(p -> {
                try {
                    return Files.size(p) < 2_000_000;
                } catch (IOException e) {
                    return false;
                }
            }).limit(400).forEach(out::add);
        } catch (IOException | RuntimeException e) {
            // nothing readable
        }
        return out;
    }

    // ==================================================================================================================
    // What the network ran together (Hebb)
    // ==================================================================================================================

    private static Map<String, Double> synapses = Map.of();
    private static long synapsesStamp = -1;
    private static long synapsesChecked;

    /** The faded strength of the synapse between two modules, the strongest any platform remembers (0 to 1). */
    static synchronized double hebb(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty() || a.equals(b)) {
            return 0;
        }
        final long now = System.currentTimeMillis();
        if (now - synapsesChecked > 10_000) {
            synapsesChecked = now;
            long stamp = 0;
            final List<Path> files = new ArrayList<>();
            for (String side : Snn.sides()) {
                final Path m = Snn.sideFolder(side).resolve("memory.json");
                if (Files.isRegularFile(m)) {
                    files.add(m);
                    try {
                        stamp = 31 * stamp + Files.getLastModifiedTime(m).toMillis();
                    } catch (IOException e) {
                        // gone since
                    }
                }
            }
            if (stamp != synapsesStamp) {
                synapsesStamp = stamp;
                final Map<String, Double> all = new HashMap<>();
                final double nowS = now / 1000.0;
                for (Path f : files) {
                    try {
                        final Object root = com.sphere.components.rootview.Json.parse(Files.readString(f, StandardCharsets.UTF_8));
                        if (root instanceof Map<?, ?> m && m.get("synapses") instanceof Map<?, ?> syn) {
                            for (Map.Entry<?, ?> e : syn.entrySet()) {
                                if (e.getValue() instanceof Map<?, ?> v && v.get("w") instanceof Number w) {
                                    final double t = v.get("t") instanceof Number tn ? tn.doubleValue() : nowS;
                                    final double faded = w.doubleValue() * Math.pow(0.5, Math.max(0, nowS - t) / (30 * 86400.0));
                                    all.merge(String.valueOf(e.getKey()), faded, Math::max);
                                }
                            }
                        }
                    } catch (IOException | RuntimeException e) {
                        // a memory that cannot be read remembers nothing
                    }
                }
                synapses = all;
            }
        }
        final String x = Snn.neuronId(a);
        final String y = Snn.neuronId(b);
        return synapses.getOrDefault(x.compareTo(y) < 0 ? x + "|" + y : y + "|" + x, 0.0);
    }

    // ==================================================================================================================
    // Proposals
    // ==================================================================================================================

    private static final Set<String> ENDS = Set.of("result", "output", "store");

    /** What comes next for the cell selected: the arrows its inputs lack first, then the cells after it, then before. */
    static List<Ghost> suggest(GraphModel g, GraphCatalog catalog, Cell sel, String language, int max) {
        final GraphPlanner planner = new GraphPlanner(catalog);
        final Seen s = seen(catalog);
        final Seen live = new Seen();
        live.learn(g, 1.0);               // what the user does in this graph counts at once
        final List<Ghost> all = new ArrayList<>();
        all.addAll(arrowsInto(g, catalog, planner, sel));
        all.addAll(after(g, catalog, planner, s, live, sel, language));
        all.addAll(before(g, catalog, planner, s, live, sel, language));
        return best(all, max);
    }

    /** For an empty graph: the cells that start one. */
    static List<Ghost> starters(GraphModel g, GraphCatalog catalog, String language, int max) {
        final Seen s = seen(catalog);
        final List<Ghost> all = new ArrayList<>();
        for (Kind k : catalog.kinds.values()) {
            if (k.custom() || k.inputs().stream().anyMatch(p -> !p.optional())) {
                continue;
            }
            final String reach = k.reach(language);
            if (reach.isEmpty() || !List.of("source", "prepare").contains(k.role())) {
                continue;
            }
            final double root = s.roots.getOrDefault(k.kind(), 0.0);
            final List<String> why = new ArrayList<>();
            if (root > 0) {
                why.add("starts " + times(root) + " of the graphs the network knows");
            }
            why.add(reachWords(reach, language));
            final double score = 1.2 * Math.log1p(root) + reachScore(reach) + ("source".equals(k.role()) ? 0.5 : 0)
                + ("sphere".equals(k.module()) ? 0 : 0.15);
            all.add(new Ghost(k.kind(), null, null, null, true, null, "data", score, 0, why));
        }
        return best(all, max);
    }

    /** An input nothing feeds, and an output of the graph that fits it: the arrow to draw, nearest and best typed first. */
    private static List<Ghost> arrowsInto(GraphModel g, GraphCatalog catalog, GraphPlanner planner, Cell sel) {
        final List<Ghost> out = new ArrayList<>();
        final Set<String> below = downstream(g, sel);
        for (PortInfo in : planner.inputs(sel)) {
            if (GraphPlanner.fed(g, sel, in.name()) || in.optional() && !"pdf".equals(in.type())) {
                continue;
            }
            Ghost best = null;
            for (Cell o : g.cells) {
                if (o == sel || below.contains(o.id)) {      // an arrow from what depends on it would close a loop
                    continue;
                }
                for (PortInfo op : planner.outputs(o)) {
                    final String how = planner.how(in.type(), op.type());
                    if (how == null) {
                        continue;
                    }
                    final double fit = in.type().equals(op.type()) ? 1 : "data".equals(how) ? 0.75 : 0.5;
                    final double near = 1 / (1 + Math.hypot(o.x - sel.x, o.y - sel.y) / 400);
                    final double score = (in.optional() ? 0.9 : 2.2) + fit + 0.6 * near;
                    if (best == null || score > best.score()) {
                        final List<String> why = new ArrayList<>();
                        why.add(in.optional() ? "an optional input nothing feeds yet" : "an input nothing feeds: the program cannot be written without it");
                        why.add(o.title + " · " + op.name() + " (" + op.type() + ") fits " + in.name() + " (" + in.type() + ")"
                            + ("foreach".equals(how) ? ", for each element" : ""));
                        best = new Ghost(null, o, sel, in.name(), false, op.name(), how, score, 0, why);
                    }
                }
            }
            if (best != null) {
                out.add(best);
            }
        }
        return out;
    }

    /** The cells to put after the one selected, one for each kind that fits, scored. */
    private static List<Ghost> after(GraphModel g, GraphCatalog catalog, GraphPlanner planner, Seen s, Seen live, Cell sel,
                                     String language) {
        final List<Ghost> out = new ArrayList<>();
        final Kind ak = catalog.kind(sel.kind);
        final boolean hasEnd = g.cells.stream().anyMatch(c -> {
            final Kind k = catalog.kind(c.kind);
            return k != null && ENDS.contains(k.role());
        });
        for (PortInfo o : planner.outputs(sel)) {
            final boolean consumed = g.wires.stream().anyMatch(w -> w.isData() && sel.id.equals(w.fromCell()) && o.name().equals(w.fromPort()));
            final Set<String> alreadyHere = new HashSet<>();
            final Set<String> alreadyAny = new HashSet<>();
            for (Wire w : g.wires) {
                if (sel.id.equals(w.fromCell()) && g.cell(w.toCell()) != null) {
                    (o.name().equals(w.fromPort()) ? alreadyHere : alreadyAny).add(g.cell(w.toCell()).kind);
                }
            }
            for (Kind k : catalog.kinds.values()) {
                if (k.custom() || k.inputs().isEmpty()) {
                    continue;
                }
                final String reach = k.reach(language);
                if (reach.isEmpty()) {
                    continue;          // not reached in this language: it could not run
                }
                PortInfo into = null;
                String fn = null;
                double fit = 0;
                for (PortInfo in : k.inputs()) {
                    final String how = planner.how(in.type(), o.type());
                    if (how == null) {
                        continue;
                    }
                    final double f = (in.type().equals(o.type()) ? 1 : "data".equals(how) ? 0.7 : 0.45) + (in.optional() ? 0 : 0.6);
                    if (f > fit) {
                        fit = f;
                        into = in;
                        fn = how;
                    }
                }
                if (into == null) {
                    continue;
                }
                final String key = sel.kind + "|" + o.name();
                final double seenHere = Seen.get(s.outTo, key, k.kind()) + 2 * Seen.get(live.outTo, key, k.kind());
                final double seenPair = Seen.get(s.pairs, sel.kind, k.kind()) + 2 * Seen.get(live.pairs, sel.kind, k.kind());
                final double base = Seen.total(s.outTo, key) + 0.5 * Seen.total(s.pairs, sel.kind) + 2;
                final double hist = (seenHere + 0.5 * seenPair) / base;
                final double hebb = ak == null ? 0 : hebb(ak.module(), k.module());
                final boolean end = ENDS.contains(k.role());
                double score = 2.4 * hist + 1.1 * hebb + 0.45 * fit + (consumed ? 0 : 0.3) + reachScore(reach)
                    + (!hasEnd && end ? 0.45 : 0) - (alreadyHere.contains(k.kind()) ? 0.9 : 0) - (alreadyAny.contains(k.kind()) ? 0.1 : 0)
                    - ("module".equals(k.role()) && hist < 0.15 ? 0.35 : 0) - ("decision".equals(k.role()) && hist < 0.1 ? 0.2 : 0);
                if (k.kind().equals(sel.kind) && !"particles".equals(o.type())) {
                    score -= 0.6;        // the same cell again, after itself: seldom meant
                }
                final List<String> why = new ArrayList<>();
                if (seenHere + seenPair > 0) {
                    why.add("follows " + title(catalog, sel.kind) + " " + times(seenHere + seenPair) + " in the graphs the network knows");
                }
                if (hebb > 0.01) {
                    why.add(String.format(Locale.ROOT, "the network ran %s with %s (synapse %.2f)", ak.module(), k.module(), hebb));
                }
                why.add(o.name() + " (" + o.type() + ") → " + into.name() + " (" + into.type() + ")" + ("foreach".equals(fn) ? ", for each element" : ""));
                if (!hasEnd && end) {
                    why.add("the graph has no result yet");
                }
                if (!consumed) {
                    why.add(o.name() + " goes nowhere yet");
                }
                why.add(reachWords(reach, language));
                out.add(new Ghost(k.kind(), null, sel, o.name(), true, into.name(), fn, score, 0, why));
            }
        }
        return out;
    }

    /** The cell to put before an input nothing feeds, when no cell of the graph can feed it. */
    private static List<Ghost> before(GraphModel g, GraphCatalog catalog, GraphPlanner planner, Seen s, Seen live, Cell sel,
                                      String language) {
        final List<Ghost> out = new ArrayList<>();
        final Kind sk = catalog.kind(sel.kind);
        for (PortInfo in : planner.inputs(sel)) {
            if (in.optional() || GraphPlanner.fed(g, sel, in.name())) {
                continue;
            }
            for (Kind k : catalog.kinds.values()) {
                if (k.custom()) {
                    continue;
                }
                final String reach = k.reach(language);
                if (reach.isEmpty()) {
                    continue;
                }
                PortInfo from = null;
                String fn = null;
                double fit = 0;
                for (PortInfo op : k.outputs()) {
                    final String how = planner.how(in.type(), op.type());
                    if (how == null) {
                        continue;
                    }
                    final double f = in.type().equals(op.type()) ? 1 : "data".equals(how) ? 0.7 : 0.45;
                    if (f > fit) {
                        fit = f;
                        from = op;
                        fn = how;
                    }
                }
                if (from == null) {
                    continue;
                }
                final String key = sel.kind + "|" + in.name();
                final double seenHere = Seen.get(s.inFrom, key, k.kind()) + 2 * Seen.get(live.inFrom, key, k.kind());
                final double hist = seenHere / (Seen.total(s.inFrom, key) + 2);
                final double hebb = sk == null ? 0 : hebb(k.module(), sk.module());
                final double score = 1.2 + 2.0 * hist + 1.0 * hebb + 0.4 * fit + reachScore(reach)
                    + (k.inputs().stream().noneMatch(p -> !p.optional()) ? 0.25 : 0);     // a cell that needs nothing itself
                final List<String> why = new ArrayList<>();
                why.add(in.name() + " (" + in.type() + ") is fed by nothing, and no cell of the graph gives it");
                if (seenHere > 0) {
                    why.add("feeds " + title(catalog, sel.kind) + " " + times(seenHere) + " in the graphs the network knows");
                }
                if (hebb > 0.01) {
                    why.add(String.format(Locale.ROOT, "the network ran %s with %s (synapse %.2f)", k.module(), sk.module(), hebb));
                }
                why.add(reachWords(reach, language));
                out.add(new Ghost(k.kind(), null, sel, in.name(), false, from.name(), fn, score, 0, why));
            }
        }
        return out;
    }

    /** One proposal a kind (and one arrow an input), the best first, each given its probability among all of them. */
    private static List<Ghost> best(List<Ghost> all, int max) {
        final Map<String, Ghost> one = new LinkedHashMap<>();
        for (Ghost x : all) {
            final String key = x.existing() != null ? "arrow:" + x.anchorPort() : (x.after() ? "after:" : "before:") + x.kind();
            final Ghost was = one.get(key);
            if (was == null || x.score() > was.score()) {
                one.put(key, x);
            }
        }
        final List<Ghost> ranked = new ArrayList<>(one.values());
        ranked.sort(Comparator.comparingDouble(Ghost::score).reversed());
        // the probabilities: a softmax over every proposal, sharp enough that a clear favorite says so
        double z = 0;
        final double top = ranked.isEmpty() ? 0 : ranked.get(0).score();
        for (Ghost x : ranked) {
            z += Math.exp((x.score() - top) / 0.45);
        }
        final List<Ghost> out = new ArrayList<>();
        final Set<String> before = new HashSet<>();
        for (Ghost x : ranked) {
            if (out.size() >= max) {
                break;
            }
            if (!x.after() && x.existing() == null && !before.add(x.anchorPort())) {
                continue;          // one cell before an input is enough to show
            }
            out.add(new Ghost(x.kind(), x.existing(), x.anchor(), x.anchorPort(), x.after(), x.port(), x.function(), x.score(),
                Math.exp((x.score() - top) / 0.45) / z, x.why()));
        }
        return out;
    }

    private static Set<String> downstream(GraphModel g, Cell start) {
        final Set<String> seenIds = new HashSet<>();
        final ArrayDeque<String> todo = new ArrayDeque<>(List.of(start.id));
        while (!todo.isEmpty()) {
            final String id = todo.pop();
            for (Wire w : g.wires) {
                if (id.equals(w.fromCell()) && seenIds.add(w.toCell())) {
                    todo.push(w.toCell());
                }
            }
        }
        return seenIds;
    }

    private static double reachScore(String reach) {
        return "native".equals(reach) ? 0.35 : reach.contains("gateway") || reach.contains("library") ? 0.05 : 0.15;
    }

    private static String reachWords(String reach, String language) {
        final String l = switch (language) {
            case "cpp" -> "C++";
            case "python" -> "Python";
            default -> "Julia";
        };
        return "native".equals(reach) ? "native in " + l : "in " + l + " through " + reach;
    }

    private static String title(GraphCatalog catalog, String kind) {
        final Kind k = catalog.kind(kind);
        return k == null ? kind : k.title();
    }

    private static String times(double n) {
        final long r = Math.round(n);
        return r <= 1 ? "once" : r + " times";
    }
}
