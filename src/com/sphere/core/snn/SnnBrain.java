package com.sphere.core.snn;

import com.sphere.core.commands.components.rootview.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The network's brain: the neurons and synapses every platform wrote, read as one weighted graph, and what can be
 * reasoned from it in Java alone, without starting a cortex.
 *
 * <ul>
 *   <li>{@link #pipelines} -- the K best pipelines from one module to another (Yen's algorithm over Dijkstra) on a cost
 *       that says why: the language each synapse has to run in, the platforms holding both ends, what the network
 *       learned from the programs it ran (Hebb), what the last check found. Each pipeline comes with how likely it is
 *       to work: every synapse a Beta posterior (a prior from what the network declares, the checks and runs as
 *       evidence), the pipeline's product sampled with a fixed seed, so the same network always says the same.</li>
 *   <li>{@link #steiner} -- the cheapest way to wire several modules together (a Steiner tree, after Kou, Markowsky and
 *       Berman): the modules a program uses, and those it needs between them without naming them.</li>
 *   <li>{@link #anatomy} -- PageRank (where data ends up), betweenness (Brandes: the crossroads), articulation points
 *       and bridges (Tarjan: what the network cannot lose), k-cores and communities (Louvain: its regions).</li>
 *   <li>{@link #impact} -- the blast radius of a module: what it feeds, what feeds it, what is cut off without it,
 *       how many pipelines need it, what can stand in for it.</li>
 *   <li>{@link #grow} -- the synapses the network lacks (link prediction: Adamic-Adar, modules fired together,
 *       couplings the HEP ecosystem is known for).</li>
 *   <li>{@link #twins} -- modules that do the same thing in another language or form.</li>
 *   <li>{@link #layers}, {@link #dot}, {@link #mermaid} -- the network drawn: in the console, for Graphviz, for
 *       Markdown.</li>
 * </ul>
 */
public final class SnnBrain {

    private SnnBrain() {
    }

    /** What the network learned fades by half in a month, as the cortex's memory does (sphere_snn.py HALF_LIFE). */
    private static final double HALF_LIFE = 30 * 86400.0;

    /** The languages a program can be written in that the gateway serves Python's neurons to. */
    private static final Set<String> GATEWAY = Set.of("cpp", "julia", "java", "fortran");

    /** ROOT's parts: neurons of their own, one installation with ROOT. */
    static final Set<String> ROOT_PARTS = Set.of("rdataframe", "rntuple", "roofit", "tmva", "tgeo", "genvector",
        "minuit2", "mathmore");

    /** What the network is made of before any platform was read (the cortex's catalog of synapses). */
    private static final String DEFAULT_SYNAPSES = """
        hepmc3 > fastjet\thepmc3\tfastjet\tan event's final-state visible particles as PseudoJets\tcling,cpp,python
        fastjet > fjcontrib\tfastjet\tfjcontrib\tjets groomed and measured on the same libfastjet\tcpp,python
        fastjet > root\tfastjet\troot\tjets as a TTree: pt, eta, phi, m, nconst and columns of the program's\tcpp,python
        root <> uproot\troot\tuproot\tthe same files, written by one and read by the other\tpython
        uproot > awkward\tuproot\tawkward\ttrees as jagged arrays\tpython
        awkward > fastjet\tawkward\tfastjet\tjagged events clustered at once\tpython
        root > torch\troot\ttorch\ttree branches as one tensor\tcpp,python
        root > tensorflow\troot\ttensorflow\ttree branches as one tensor\tcpp,python
        root > jax\troot\tjax\ttree branches as one array\tpython
        root > pyhf\troot\tpyhf\thistograms as a pyhf model: CLs and upper limits\tcpp,julia,python
        torch <> tensorflow\ttorch\ttensorflow\ttensors shared without a copy (DLPack)\tpython
        torch <> jax\ttorch\tjax\ttensors shared without a copy (DLPack)\tpython
        tensorflow <> jax\ttensorflow\tjax\ttensors shared without a copy (DLPack)\tpython
        fastjet > torch\tfastjet\ttorch\tparticles and jets as a tensor (px, py, pz, E)\tcpp,python
        vector <> genvector\tvector\tgenvector\tthe same four-vector algebra\tpython
        iminuit <> minuit2\timinuit\tminuit2\tthe same minimizer, from Python and from ROOT\tpython
        geant4 > tgeo\tgeant4\ttgeo\ta Geant4 geometry as ROOT's, through GDML\tcpp,python
        hepmc3 > geant4\thepmc3\tgeant4\tan event's particles as Geant4's primaries\tcpp
        pythia8 > hepmc3\tpythia8\thepmc3\ta generated event as HepMC3\tcpp
        lhapdf > pythia8\tlhapdf\tpythia8\ta PDF set inside Pythia\tcpp
        hepmc3 > rivet\thepmc3\trivet\tevents through Rivet's analyses\tcpp,tool
        rivet > yoda\trivet\tyoda\tan analysis's histograms\tcpp
        yoda > root\tyoda\troot\tYODA's histograms as ROOT's\ttool
        hepmc3 > delphes\thepmc3\tdelphes\tevents through a detector's simulation\ttool
        delphes > root\tdelphes\troot\treconstructed objects as a tree\ttool
        madgraph > pythia8\tmadgraph\tpythia8\thard events showered and hadronized\ttool
        herwig > hepmc3\therwig\thepmc3\tHerwig's events as HepMC3\ttool
        clhep <> hepmc3\tclhep\thepmc3\tfour-vectors\tcpp
        clhep <> fastjet\tclhep\tfastjet\tfour-vectors\tcpp
        clhep > geant4\tclhep\tgeant4\tGeant4's units and vectors\tcpp
        jetreconstruction <> fastjet\tjetreconstruction\tfastjet\tJulia's jets held to FastJet's\tjulia
        sphere-nn <> torch\tsphere-nn\ttorch\tPyTorch and Keras models as portable graphs, run in C++ and Java\tcpp,python
        sphere-nn <> tensorflow\tsphere-nn\ttensorflow\tTensorFlow models as portable graphs, run in C++ and Java\tcpp,python
        sphere-nn <> java\tsphere-nn\tjava\tthe same graphs run by Java's NeuralGraph\tjava
        pyg4ometry > geant4\tpyg4ometry\tgeant4\tgeometries written as GDML for Geant4\tpython
        sphere-java > fastjet\tsphere-java\tfastjet\tSphere's Java FastJet held to the C++\tjava
        sphere-java > hepmc3\tsphere-java\thepmc3\tSphere's Java HepMC3 held to the C++\tjava
        sphere-java > minuit2\tsphere-java\tminuit2\tSphere's Java Minuit2 held to the C++\tjava
        sphere-java > clhep\tsphere-java\tclhep\tSphere's Java CLHEP held to the C++\tjava
        sphere-java > golem95\tsphere-java\tgolem95\tSphere's Java Golem95 held to the Fortran, each answer with its correct digits\tfortran,java
        mlink > root\tmlink\troot\tevery language, either side of WSL, reaches the neurons of a Python\tcpp,fortran,java,julia,python
        """;

    // ------------------------------------------------------------------
    // The connectome
    // ------------------------------------------------------------------

    /** A synapse: data going from one neuron to another (both ways for '<>'), what it carries, the languages it runs in. */
    public record Synapse(String id, String from, String to, boolean both, String what, Set<String> languages) {
        public boolean touches(String n) {
            return from.equals(n) || to.equals(n);
        }

        public String other(String n) {
            return from.equals(n) ? to : from;
        }

        /** Two modules doing the same thing in another language or form ("the same files", "held to the C++"). */
        public boolean twin() {
            final String w = what.toLowerCase(Locale.ROOT);
            return !from.equals("java") && !to.equals("java") && (both && w.startsWith("the same") || w.contains("held to"));
        }

        public String arrow() {
            return both ? " <> " : " > ";
        }
    }

    /** One way along a synapse. */
    public record Arc(Synapse synapse, String from, String to) {
        String key() {
            return synapse.id() + (from.equals(synapse.from()) ? "|+" : "|-");
        }
    }

    /** The connectome as read now, with what every platform learned and checked. */
    public static final class Net {
        public final TreeSet<String> nodes = new TreeSet<>();
        public final List<Synapse> synapses = new ArrayList<>();
        private final Map<String, List<Arc>> out = new HashMap<>();
        private final Map<String, List<Arc>> in = new HashMap<>();
        private final Map<String, TreeSet<String>> next = new HashMap<>();
        private final Map<String, TreeSet<String>> sides = new HashMap<>();
        private final Map<String, TreeSet<String>> languages = new HashMap<>();
        private final Map<String, TreeMap<String, String>> versions = new HashMap<>();
        private final Map<String, String> family = new HashMap<>();
        private final Map<String, Double> hebb = new HashMap<>();
        private final Map<String, int[]> checks = new HashMap<>();
        private final Map<String, int[]> fired = new HashMap<>();
        private final Map<String, int[]> together = new HashMap<>();
        private int runs;
        private boolean declaredOnly;

        void add(Synapse s) {
            synapses.add(s);
            nodes.add(s.from());
            nodes.add(s.to());
            arc(new Arc(s, s.from(), s.to()));
            if (s.both()) {
                arc(new Arc(s, s.to(), s.from()));
            }
            next.computeIfAbsent(s.from(), k -> new TreeSet<>()).add(s.to());
            next.computeIfAbsent(s.to(), k -> new TreeSet<>()).add(s.from());
        }

        private void arc(Arc a) {
            out.computeIfAbsent(a.from(), k -> new ArrayList<>()).add(a);
            in.computeIfAbsent(a.to(), k -> new ArrayList<>()).add(a);
        }

        public List<Arc> out(String n) {
            return out.getOrDefault(n, List.of());
        }

        public List<Arc> in(String n) {
            return in.getOrDefault(n, List.of());
        }

        public Set<String> neighbors(String n) {
            return next.getOrDefault(n, new TreeSet<>());
        }

        /** Installed on some platform (Sphere's own neurons count as held: they come with Sphere). */
        public boolean held(String n) {
            return sides.containsKey(n) || n.startsWith("sphere") || n.equals("mlink");
        }

        public Set<String> sides(String n) {
            return sides.getOrDefault(n, new TreeSet<>());
        }

        public Set<String> languages(String n) {
            return languages.getOrDefault(n, new TreeSet<>());
        }

        /** platform -> version. */
        public Map<String, String> versions(String n) {
            return versions.getOrDefault(n, new TreeMap<>());
        }

        public String family(String n) {
            return family.getOrDefault(n, "");
        }

        public double hebb(String a, String b) {
            return hebb.getOrDefault(pair(a, b), 0.0);
        }

        /** {ok, failed} at the checks of every platform. */
        public int[] checked(String id) {
            return checks.getOrDefault(id, new int[2]);
        }

        public int[] checked(String id, String lang) {
            return checks.getOrDefault(id + "|" + lang, new int[2]);
        }

        /** {programs that worked, programs that failed} among those the network ran holding this neuron. */
        public int[] fired(String n) {
            return fired.getOrDefault(n, new int[2]);
        }

        public int[] together(String a, String b) {
            return together.getOrDefault(pair(a, b), new int[2]);
        }

        public int runs() {
            return runs;
        }

        /** Whether some platform's check left results to learn from. */
        public boolean checkedAny() {
            return !checks.isEmpty();
        }

        /** True when no platform was read yet: the synapses are the cortex's catalog, nothing is known held. */
        public boolean declaredOnly() {
            return declaredOnly;
        }

        public boolean shareSide(String a, String b) {
            if (a.startsWith("sphere") || b.startsWith("sphere") || a.equals("mlink") || b.equals("mlink")) {
                return true;
            }
            for (String s : sides(a)) {
                if (sides(b).contains(s)) {
                    return true;
                }
            }
            return false;
        }

        public Synapse between(String a, String b) {
            for (Arc x : out(a)) {
                if (x.to().equals(b)) {
                    return x.synapse();
                }
            }
            for (Arc x : in(a)) {
                if (x.from().equals(b)) {
                    return x.synapse();
                }
            }
            return null;
        }

        /** The neurons some synapse reaches. */
        public List<String> wired() {
            return nodes.stream().filter(n -> !neighbors(n).isEmpty()).toList();
        }

        /** A module's name as typed (alias, case), as the network names it; null when it is no neuron. */
        public String resolve(String name) {
            final String id = Snn.neuronId(name);
            if (nodes.contains(id)) {
                return id;
            }
            final String loose = id.replace("_", "-");
            if (nodes.contains(loose)) {
                return loose;
            }
            final List<String> all = new ArrayList<>(nodes);
            final String meant = SnnInsight.closest(id, all);
            return meant;
        }
    }

    static String pair(String a, String b) {
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }

    /** The connectome of every platform read, with the network's memory and its last checks. */
    public static Net load() {
        final Net net = new Net();
        final Map<String, Synapse> byId = new LinkedHashMap<>();
        for (String side : Snn.sides()) {
            try {
                readSynapses(Files.readAllLines(Snn.sideFolder(side).resolve("synapses.tsv"), StandardCharsets.UTF_8), byId);
            } catch (IOException e) {
                // this platform has no synapses written yet
            }
        }
        if (byId.isEmpty()) {
            readSynapses(DEFAULT_SYNAPSES.lines().toList(), byId);
            net.declaredOnly = true;
        }
        byId.values().forEach(net::add);
        for (Snn.Neuron n : Snn.everyNeuron()) {
            net.nodes.add(n.id());
            net.sides.computeIfAbsent(n.id(), k -> new TreeSet<>()).add(n.side());
            for (String l : n.languages().split(",")) {
                if (!l.isBlank()) {
                    net.languages.computeIfAbsent(n.id(), k -> new TreeSet<>()).add(l.trim());
                }
            }
            net.versions.computeIfAbsent(n.id(), k -> new TreeMap<>()).merge(Snn.platform(n.side()), n.version(),
                (a, b) -> a.equals(b) ? a : a + " / " + b);
            net.family.putIfAbsent(n.id(), n.family());
        }
        final double now = System.currentTimeMillis() / 1000.0;
        for (String side : Snn.sides()) {
            readMemory(Snn.sideFolder(side).resolve("memory.json"), net, now);
            readMatrix(Snn.sideFolder(side).resolve("matrix.json"), net);
        }
        return net;
    }

    /**
     * The network as the cortex declares it before any platform is read: the same on every machine, so what is
     * computed from it (a drawing held by ':selftest', an example) does not depend on what this machine holds.
     */
    public static Net declared() {
        final Net net = new Net();
        final Map<String, Synapse> byId = new LinkedHashMap<>();
        readSynapses(DEFAULT_SYNAPSES.lines().toList(), byId);
        byId.values().forEach(net::add);
        net.declaredOnly = true;
        return net;
    }

    private static void readSynapses(List<String> lines, Map<String, Synapse> into) {
        for (String line : lines) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            final String[] f = Arrays.copyOf(line.split("\t", -1), 5);
            if (f[1] == null || f[2] == null || f[1].isBlank() || f[2].isBlank()) {
                continue;
            }
            final Set<String> langs = new TreeSet<>();
            for (String l : (f[4] == null ? "" : f[4]).split(",")) {
                if (!l.isBlank()) {
                    langs.add(l.trim());
                }
            }
            into.putIfAbsent(f[0].trim(), new Synapse(f[0].trim(), f[1].trim(), f[2].trim(), f[0].contains("<>"),
                f[3] == null ? "" : f[3].trim(), langs));
        }
    }

    static Object parseFile(Path p) {
        try {
            if (!Files.isRegularFile(p) || Files.size(p) > 64L << 20) {
                return null;
            }
            return Json.parse(Files.readString(p, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static double num(Object o, String key, double fallback) {
        final Object v = Json.get(o, key);
        return v instanceof Number n ? n.doubleValue() : fallback;
    }

    private static void readMemory(Path p, Net net, double now) {
        final Object m = parseFile(p);
        if (m == null) {
            return;
        }
        if (Json.get(m, "synapses") instanceof Map<?, ?> syn) {
            for (Map.Entry<?, ?> e : syn.entrySet()) {
                final String[] ab = String.valueOf(e.getKey()).split("\\|");
                if (ab.length != 2) {
                    continue;
                }
                final double t = num(e.getValue(), "t", now);
                final double w = num(e.getValue(), "w", 0) * Math.pow(0.5, Math.max(0, now - t) / HALF_LIFE);
                net.hebb.merge(pair(ab[0], ab[1]), w, Math::max);
            }
        }
        for (Object r : Json.list(m, "runs")) {
            final boolean ok = Boolean.TRUE.equals(Json.get(r, "ok"));
            final List<String> ns = new ArrayList<>(new TreeSet<>(Json.list(r, "neurons").stream().map(String::valueOf).toList()));
            net.runs++;
            for (int i = 0; i < ns.size(); i++) {
                net.fired.computeIfAbsent(ns.get(i), k -> new int[2])[ok ? 0 : 1]++;
                for (int j = i + 1; j < ns.size(); j++) {
                    net.together.computeIfAbsent(pair(ns.get(i), ns.get(j)), k -> new int[2])[ok ? 0 : 1]++;
                }
            }
        }
    }

    private static void readMatrix(Path p, Net net) {
        final Object m = parseFile(p);
        if (m == null) {
            return;
        }
        for (Object r : Json.list(m, "results")) {
            if (!(Json.get(r, "ok") instanceof Boolean ok)) {
                continue;                       // not run there: says nothing of the synapse
            }
            final String id = Json.text(r, "id", "");
            final String lang = Json.text(r, "lang", "");
            net.checks.computeIfAbsent(id, k -> new int[2])[ok ? 0 : 1]++;
            net.checks.computeIfAbsent(id + "|" + lang, k -> new int[2])[ok ? 0 : 1]++;
        }
    }

    // ------------------------------------------------------------------
    // What a synapse costs, and how likely it is to work
    // ------------------------------------------------------------------

    /** One step of a pipeline: the synapse taken, what it costs and why, its Beta posterior (alpha, beta). */
    public record Step(Arc arc, double cost, List<String> why, double alpha, double beta) {
        public double p() {
            return alpha / (alpha + beta);
        }
    }

    /** A pipeline: the modules in order, the steps between them, its cost, and how likely it is to work (mean, 90%). */
    public record Pipeline(List<String> nodes, List<Step> steps, double cost, double p, double low, double high) {
        public String chain() {
            final StringBuilder s = new StringBuilder(nodes.isEmpty() ? "" : nodes.get(0));
            for (Step st : steps) {
                s.append(st.arc().synapse().both() ? " ⇄ " : " → ").append(st.arc().to());
            }
            return s.toString();
        }
    }

    /**
     * What one way along a synapse costs a program in this language (null: any), and why. A synapse the network
     * declares, both ends held, run in the language, costs 1 and works four times in five before any evidence; the
     * checks and the programs run move it from there.
     */
    static Step judge(Net net, Arc a, String lang) {
        final Synapse s = a.synapse();
        final List<String> why = new ArrayList<>();
        double c = 1.0;
        double alpha = 4;
        double beta = 1;
        if (lang != null) {
            final Set<String> ls = s.languages();
            if (ls.contains(lang)) {
                why.add("in " + SnnInsight.languageTitle(lang) + " itself");
            } else if ("cpp".equals(lang) && ls.contains("cling")) {
                c += 0.3;
                why.add("in Cling rather than compiled C++");
            } else if ("python".equals(lang) && (ls.contains("cling") || ls.contains("cpp"))) {
                c += 0.8;
                alpha = 3.5;
                why.add("C++ reached from Python through Cling");
            } else if (ls.contains("tool")) {
                c += 1.5;
                alpha = 3;
                beta = 1.5;
                why.add("through the modules' own programs, files between them");
            } else if (ls.contains("python") && GATEWAY.contains(lang)) {
                c += 2.0;
                alpha = 3;
                beta = 1.5;
                why.add("through the gateway: a Python serves it to " + SnnInsight.languageTitle(lang));
            } else {
                c += 4.0;
                alpha = 1;
                beta = 3;
                why.add("not reached in " + SnnInsight.languageTitle(lang) + " (" + String.join(", ", ls) + " only)");
            }
        }
        if (!net.declaredOnly()) {
            for (String end : new LinkedHashSet<>(List.of(a.from(), a.to()))) {
                if (!net.held(end)) {
                    c += 5.0;
                    alpha = 1;
                    beta = Math.max(beta, 4);
                    why.add(end + " is installed on no platform");
                }
            }
            if (net.held(a.from()) && net.held(a.to()) && !net.shareSide(a.from(), a.to())) {
                c += 1.2;
                beta += 0.5;
                why.add("no platform holds both " + a.from() + " and " + a.to() + ": files cross between them");
            }
        }
        final double w = net.hebb(a.from(), a.to());
        if (w > 0.01) {
            c -= 0.8 * w;
            why.add(String.format(Locale.ROOT, "ran together before (Hebbian weight %.2f)", w));
        }
        int[] k = lang == null ? net.checked(s.id()) : net.checked(s.id(), lang);
        if (lang != null && k[0] + k[1] == 0) {
            k = net.checked(s.id());
        }
        if (k[1] > 0 && k[0] == 0) {
            c += 3.0;
            why.add("failed at the last check");
        } else if (k[0] > 0 && k[1] == 0) {
            c -= 0.25;
            why.add("held at the last check");
        } else if (k[0] > 0) {
            why.add("held " + k[0] + " times, failed " + k[1] + " at the checks");
        }
        final int[] t = net.together(a.from(), a.to());
        alpha += k[0] + t[0];
        beta += k[1] + 0.5 * t[1];      // a program that failed did not always fail at this synapse
        return new Step(a, Math.max(0.05, c), List.copyOf(why), alpha, beta);
    }

    /** The probability a chain of steps works: its mean, and a 90% interval sampled from the steps' Beta posteriors. */
    static double[] reliability(List<Step> steps, long seed) {
        double mean = 1;
        for (Step s : steps) {
            mean *= s.p();
        }
        if (steps.isEmpty()) {
            return new double[] {1, 1, 1};
        }
        final Random r = new Random(seed);
        final int n = 4000;
        final double[] x = new double[n];
        for (int i = 0; i < n; i++) {
            double p = 1;
            for (Step s : steps) {
                p *= betaSample(r, s.alpha(), s.beta());
            }
            x[i] = p;
        }
        Arrays.sort(x);
        return new double[] {mean, x[(int) (0.05 * n)], x[(int) (0.95 * n) - 1]};
    }

    /** Marsaglia and Tsang's gamma sampler (shape below 1 boosted). */
    static double gammaSample(Random r, double shape) {
        if (shape < 1) {
            return gammaSample(r, shape + 1) * Math.pow(r.nextDouble(), 1.0 / shape);
        }
        final double d = shape - 1.0 / 3;
        final double c = 1 / Math.sqrt(9 * d);
        while (true) {
            double x;
            double v;
            do {
                x = r.nextGaussian();
                v = 1 + c * x;
            } while (v <= 0);
            v = v * v * v;
            final double u = r.nextDouble();
            if (u < 1 - 0.0331 * x * x * x * x || Math.log(u) < 0.5 * x * x + d * (1 - v + Math.log(v))) {
                return d * v;
            }
        }
    }

    static double betaSample(Random r, double a, double b) {
        final double x = gammaSample(r, a);
        final double y = gammaSample(r, b);
        return x / (x + y);
    }

    // ------------------------------------------------------------------
    // Pipelines: Dijkstra, Yen
    // ------------------------------------------------------------------

    private record Route(List<Arc> arcs, double cost) {
    }

    private record Item(String node, double d) {
    }

    private static Route shortest(Net net, String from, String to, String lang, Set<String> bannedNodes,
                                  Set<String> bannedArcs, Map<String, Step> judged) {
        if (from.equals(to)) {
            return new Route(List.of(), 0);
        }
        final Map<String, Double> dist = new HashMap<>();
        final Map<String, Arc> via = new HashMap<>();
        final PriorityQueue<Item> q = new PriorityQueue<>(Comparator.comparingDouble(Item::d).thenComparing(Item::node));
        dist.put(from, 0.0);
        q.add(new Item(from, 0));
        while (!q.isEmpty()) {
            final Item top = q.poll();
            if (top.d() > dist.getOrDefault(top.node(), Double.POSITIVE_INFINITY)) {
                continue;
            }
            if (top.node().equals(to)) {
                break;
            }
            for (Arc a : net.out(top.node())) {
                if (bannedNodes.contains(a.to()) || bannedArcs.contains(a.key())) {
                    continue;
                }
                final double nd = top.d() + judged.computeIfAbsent(a.key(), k -> judge(net, a, lang)).cost();
                if (nd < dist.getOrDefault(a.to(), Double.POSITIVE_INFINITY) - 1e-12) {
                    dist.put(a.to(), nd);
                    via.put(a.to(), a);
                    q.add(new Item(a.to(), nd));
                }
            }
        }
        if (!dist.containsKey(to)) {
            return null;
        }
        final Deque<Arc> arcs = new ArrayDeque<>();
        String at = to;
        while (!at.equals(from)) {
            final Arc a = via.get(at);
            arcs.addFirst(a);
            at = a.from();
        }
        return new Route(new ArrayList<>(arcs), dist.get(to));
    }

    private static String signature(Route r) {
        final StringBuilder s = new StringBuilder();
        for (Arc a : r.arcs()) {
            s.append(a.key()).append(';');
        }
        return s.toString();
    }

    private static List<String> nodesOf(Route r, String from) {
        final List<String> out = new ArrayList<>(List.of(from));
        for (Arc a : r.arcs()) {
            out.add(a.to());
        }
        return out;
    }

    /** Yen's K shortest loopless paths. */
    private static List<Route> yen(Net net, String from, String to, String lang, int k, Set<String> avoid,
                                   Map<String, Step> judged) {
        final List<Route> found = new ArrayList<>();
        final Route first = shortest(net, from, to, lang, avoid, Set.of(), judged);
        if (first == null) {
            return found;
        }
        found.add(first);
        final List<Route> candidates = new ArrayList<>();
        final Set<String> seen = new HashSet<>(List.of(signature(first)));
        while (found.size() < k) {
            final Route prev = found.get(found.size() - 1);
            final List<String> prevNodes = nodesOf(prev, from);
            for (int i = 0; i < prevNodes.size() - 1; i++) {
                final String spur = prevNodes.get(i);
                final List<Arc> rootArcs = prev.arcs().subList(0, i);
                final Set<String> bannedArcs = new HashSet<>();
                for (Route r : found) {
                    if (r.arcs().size() > i && r.arcs().subList(0, i).equals(rootArcs)) {
                        bannedArcs.add(r.arcs().get(i).key());
                    }
                }
                final Set<String> bannedNodes = new HashSet<>(avoid);
                bannedNodes.addAll(prevNodes.subList(0, i));
                final Route spurRoute = shortest(net, spur, to, lang, bannedNodes, bannedArcs, judged);
                if (spurRoute == null) {
                    continue;
                }
                final List<Arc> total = new ArrayList<>(rootArcs);
                total.addAll(spurRoute.arcs());
                double cost = 0;
                for (Arc x : total) {
                    cost += judged.computeIfAbsent(x.key(), key -> judge(net, x, lang)).cost();
                }
                final Route r = new Route(total, cost);
                if (seen.add(signature(r))) {
                    candidates.add(r);
                }
            }
            if (candidates.isEmpty()) {
                break;
            }
            candidates.sort(Comparator.comparingDouble(Route::cost).thenComparing(SnnBrain::signature));
            found.add(candidates.remove(0));
        }
        return found;
    }

    private static Pipeline pipeline(Net net, String from, Route r, String lang, Map<String, Step> judged) {
        final List<Step> steps = new ArrayList<>();
        for (Arc a : r.arcs()) {
            steps.add(judged.computeIfAbsent(a.key(), k -> judge(net, a, lang)));
        }
        final double[] rel = reliability(steps, signature(r).hashCode() * 31L + (lang == null ? 0 : lang.hashCode()));
        return new Pipeline(nodesOf(r, from), steps, r.cost(), rel[0], rel[1], rel[2]);
    }

    /**
     * The K best pipelines from one module to another for a program in this language (null: any), avoiding some
     * modules and going through others, in order. Through modules asked: the K best that pass there, else the best of
     * each leg joined.
     */
    public static List<Pipeline> pipelines(Net net, String from, String to, String lang, int k, Collection<String> avoid,
                                           List<String> via) {
        final Map<String, Step> judged = new HashMap<>();
        final Set<String> banned = new HashSet<>(avoid);
        banned.remove(from);
        banned.remove(to);
        final List<Pipeline> out = new ArrayList<>();
        if (via.isEmpty()) {
            for (Route r : yen(net, from, to, lang, Math.max(1, k), banned, judged)) {
                out.add(pipeline(net, from, r, lang, judged));
            }
            return out;
        }
        for (Route r : yen(net, from, to, lang, Math.max(30, 8 * k), banned, judged)) {
            final List<String> ns = nodesOf(r, from);
            int at = 0;
            for (String v : via) {
                final int found = ns.subList(at, ns.size()).indexOf(v);
                if (found < 0) {
                    at = -1;
                    break;
                }
                at += found;
            }
            if (at >= 0) {
                out.add(pipeline(net, from, r, lang, judged));
                if (out.size() >= k) {
                    return out;
                }
            }
        }
        if (out.isEmpty()) {            // the legs joined: may come back through a module already passed
            final List<String> stops = new ArrayList<>(List.of(from));
            stops.addAll(via);
            stops.add(to);
            final List<Arc> arcs = new ArrayList<>();
            double cost = 0;
            for (int i = 0; i + 1 < stops.size(); i++) {
                final Route leg = shortest(net, stops.get(i), stops.get(i + 1), lang, banned, Set.of(), judged);
                if (leg == null) {
                    return out;
                }
                arcs.addAll(leg.arcs());
                cost += leg.cost();
            }
            out.add(pipeline(net, from, new Route(arcs, cost), lang, judged));
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Several modules wired together: a Steiner tree
    // ------------------------------------------------------------------

    /** The cheapest wiring of modules: the steps, its cost, the modules it needs that were not asked, those it cannot reach. */
    public record Tree(List<String> terminals, List<Step> steps, double cost, Set<String> implied, List<String> unreached,
                       double p) {
    }

    /**
     * Kou, Markowsky and Berman's 2-approximation: the shortest routes between every two modules asked (data going
     * either way), the minimum spanning tree over them (Prim), each of its edges laid out as its route, every synapse
     * once. What no route reaches is said, not guessed.
     */
    public static Tree steiner(Net net, Collection<String> modules, String lang) {
        final List<String> terms = new ArrayList<>(new LinkedHashSet<>(modules));
        final List<String> unreached = new ArrayList<>();
        terms.removeIf(t -> {
            final boolean no = !net.nodes.contains(t) || net.neighbors(t).isEmpty();
            if (no) {
                unreached.add(t);
            }
            return no;
        });
        final Map<String, Step> judged = new HashMap<>();
        final int n = terms.size();
        final Route[][] best = new Route[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                final Route ij = shortest(net, terms.get(i), terms.get(j), lang, Set.of(), Set.of(), judged);
                final Route ji = shortest(net, terms.get(j), terms.get(i), lang, Set.of(), Set.of(), judged);
                final Route r = ij == null ? ji : ji == null ? ij : ij.cost() <= ji.cost() ? ij : ji;
                best[i][j] = r;
                best[j][i] = r;
            }
        }
        final Map<String, Step> steps = new LinkedHashMap<>();
        final boolean[] inTree = new boolean[n];
        final Set<String> joined = new LinkedHashSet<>();
        for (int start = 0; start < n; start++) {
            if (inTree[start]) {
                continue;
            }
            inTree[start] = true;
            if (start > 0) {
                unreached.add(terms.get(start) + " (joined to none of the others)");
            }
            while (true) {
                int bi = -1;
                int bj = -1;
                double bc = Double.POSITIVE_INFINITY;
                for (int i = 0; i < n; i++) {
                    if (!inTree[i]) {
                        continue;
                    }
                    for (int j = 0; j < n; j++) {
                        if (!inTree[j] && best[i][j] != null && best[i][j].cost() < bc) {
                            bc = best[i][j].cost();
                            bi = i;
                            bj = j;
                        }
                    }
                }
                if (bj < 0) {
                    break;
                }
                inTree[bj] = true;
                joined.add(terms.get(bi));
                joined.add(terms.get(bj));
                for (Arc a : best[bi][bj].arcs()) {
                    steps.putIfAbsent(a.synapse().id(), judged.computeIfAbsent(a.key(), k -> judge(net, a, lang)));
                }
            }
        }
        final Set<String> implied = new TreeSet<>();
        double cost = 0;
        for (Step s : steps.values()) {
            cost += s.cost();
            for (String e : List.of(s.arc().from(), s.arc().to())) {
                if (!terms.contains(e)) {
                    implied.add(e);
                }
            }
        }
        final List<Step> list = new ArrayList<>(steps.values());
        final double p = reliability(list, list.hashCode())[0];
        return new Tree(terms, list, cost, implied, unreached, p);
    }

    // ------------------------------------------------------------------
    // Anatomy
    // ------------------------------------------------------------------

    /** What the network is made of, structurally. */
    public record Anatomy(Map<String, Double> pagerank, Map<String, Double> betweenness, Map<String, Integer> core,
                          Set<String> articulation, List<Synapse> bridges, List<List<String>> communities,
                          double modularity, List<String> unwired) {
        /** A community named after its most central member. */
        public String name(List<String> community) {
            return community.stream().max(Comparator.comparingDouble((String m) -> pagerank.getOrDefault(m, 0.0))
                .thenComparing(Comparator.reverseOrder())).orElse("?");
        }
    }

    public static Anatomy anatomy(Net net) {
        final List<String> nodes = net.wired();
        final List<String> unwired = net.nodes.stream().filter(n -> net.neighbors(n).isEmpty()).toList();
        final Map<String, Double> pr = pagerank(net, nodes);
        final Map<String, Double> bc = betweenness(net, nodes);
        final Map<String, Integer> core = cores(net, nodes);
        final Set<String> art = new TreeSet<>();
        final List<Synapse> bridges = new ArrayList<>();
        tarjan(net, nodes, art, bridges);
        final double[] q = new double[1];
        final List<List<String>> comm = louvain(net, nodes, q);
        return new Anatomy(pr, bc, core, art, bridges, comm, q[0], unwired);
    }

    /** PageRank on the arcs, an arc weighing more the more its ends ran together (where data ends up). */
    static Map<String, Double> pagerank(Net net, List<String> nodes) {
        final int n = nodes.size();
        final Map<String, Double> out = new LinkedHashMap<>();
        if (n == 0) {
            return out;
        }
        final Map<String, Integer> at = new HashMap<>();
        for (int i = 0; i < n; i++) {
            at.put(nodes.get(i), i);
        }
        final double d = 0.85;
        double[] p = new double[n];
        Arrays.fill(p, 1.0 / n);
        final double[] outW = new double[n];
        for (int i = 0; i < n; i++) {
            for (Arc a : net.out(nodes.get(i))) {
                outW[i] += 1 + 2 * net.hebb(a.from(), a.to());
            }
        }
        for (int iter = 0; iter < 200; iter++) {
            final double[] q = new double[n];
            double dangling = 0;
            for (int i = 0; i < n; i++) {
                if (outW[i] == 0) {
                    dangling += p[i];
                }
            }
            Arrays.fill(q, (1 - d) / n + d * dangling / n);
            for (int i = 0; i < n; i++) {
                if (outW[i] == 0) {
                    continue;
                }
                for (Arc a : net.out(nodes.get(i))) {
                    final Integer j = at.get(a.to());
                    if (j != null) {
                        q[j] += d * p[i] * (1 + 2 * net.hebb(a.from(), a.to())) / outW[i];
                    }
                }
            }
            double delta = 0;
            for (int i = 0; i < n; i++) {
                delta += Math.abs(q[i] - p[i]);
            }
            p = q;
            if (delta < 1e-12) {
                break;
            }
        }
        for (int i = 0; i < n; i++) {
            out.put(nodes.get(i), p[i]);
        }
        return out;
    }

    /** Brandes' betweenness on the undirected network, normalized: the share of shortest routes through a module. */
    static Map<String, Double> betweenness(Net net, List<String> nodes) {
        final Map<String, Double> cb = new LinkedHashMap<>();
        nodes.forEach(v -> cb.put(v, 0.0));
        for (String s : nodes) {
            final Deque<String> stack = new ArrayDeque<>();
            final Map<String, List<String>> pred = new HashMap<>();
            final Map<String, Double> sigma = new HashMap<>();
            final Map<String, Integer> dist = new HashMap<>();
            sigma.put(s, 1.0);
            dist.put(s, 0);
            final Deque<String> q = new ArrayDeque<>(List.of(s));
            while (!q.isEmpty()) {
                final String v = q.poll();
                stack.push(v);
                for (String w : net.neighbors(v)) {
                    if (!dist.containsKey(w)) {
                        dist.put(w, dist.get(v) + 1);
                        q.add(w);
                    }
                    if (dist.get(w) == dist.get(v) + 1) {
                        sigma.merge(w, sigma.get(v), Double::sum);
                        pred.computeIfAbsent(w, k -> new ArrayList<>()).add(v);
                    }
                }
            }
            final Map<String, Double> delta = new HashMap<>();
            while (!stack.isEmpty()) {
                final String w = stack.pop();
                for (String v : pred.getOrDefault(w, List.of())) {
                    delta.merge(v, sigma.get(v) / sigma.get(w) * (1 + delta.getOrDefault(w, 0.0)), Double::sum);
                }
                if (!w.equals(s)) {
                    cb.merge(w, delta.getOrDefault(w, 0.0), Double::sum);
                }
            }
        }
        final int n = nodes.size();
        final double norm = n > 2 ? (n - 1) * (n - 2) : 1;     // undirected: each route counted from both ends
        cb.replaceAll((k, v) -> v / norm);
        return cb;
    }

    /** k-cores: the largest k for which a module stays in the network once every module with fewer than k links is peeled. */
    static Map<String, Integer> cores(Net net, List<String> nodes) {
        final Map<String, Integer> deg = new HashMap<>();
        for (String v : nodes) {
            deg.put(v, net.neighbors(v).size());
        }
        final Map<String, Integer> core = new TreeMap<>();
        final Set<String> left = new TreeSet<>(nodes);
        int k = 0;
        while (!left.isEmpty()) {
            final String v = left.stream().min(Comparator.comparingInt((String x) -> deg.get(x)).thenComparing(x -> x)).get();
            k = Math.max(k, deg.get(v));
            core.put(v, k);
            left.remove(v);
            for (String w : net.neighbors(v)) {
                if (left.contains(w)) {
                    deg.merge(w, -1, Integer::sum);
                }
            }
        }
        return core;
    }

    /** Tarjan: the modules whose loss splits the network, the synapses whose loss does. */
    static void tarjan(Net net, List<String> nodes, Set<String> articulation, List<Synapse> bridges) {
        final Map<String, Integer> disc = new HashMap<>();
        final Map<String, Integer> low = new HashMap<>();
        final int[] time = {0};
        for (String root : nodes) {
            if (!disc.containsKey(root)) {
                dfs(net, root, null, disc, low, time, articulation, bridges);
            }
        }
        bridges.sort(Comparator.comparing(Synapse::id));
    }

    private static void dfs(Net net, String u, String parent, Map<String, Integer> disc, Map<String, Integer> low, int[] time,
                            Set<String> articulation, List<Synapse> bridges) {
        disc.put(u, time[0]);
        low.put(u, time[0]);
        time[0]++;
        int children = 0;
        for (String v : net.neighbors(u)) {
            if (!disc.containsKey(v)) {
                children++;
                dfs(net, v, u, disc, low, time, articulation, bridges);
                low.put(u, Math.min(low.get(u), low.get(v)));
                if (parent != null && low.get(v) >= disc.get(u)) {
                    articulation.add(u);
                }
                if (low.get(v) > disc.get(u)) {
                    final Synapse s = net.between(u, v);
                    if (s != null) {
                        bridges.add(s);
                    }
                }
            } else if (!v.equals(parent)) {
                low.put(u, Math.min(low.get(u), disc.get(v)));
            }
        }
        if (parent == null && children > 1) {
            articulation.add(u);
        }
    }

    /**
     * Louvain's communities: modules moved to the neighboring community that raises the modularity most, the
     * communities then folded into single nodes, again until nothing moves. Links weigh 1, more when their ends ran
     * together. Deterministic: modules taken in their order.
     */
    static List<List<String>> louvain(Net net, List<String> names, double[] modularity) {
        final int n = names.size();
        if (n == 0) {
            return List.of();
        }
        final Map<String, Integer> at = new HashMap<>();
        for (int i = 0; i < n; i++) {
            at.put(names.get(i), i);
        }
        final double[][] w = new double[n][n];
        for (Synapse s : net.synapses) {
            final Integer i = at.get(s.from());
            final Integer j = at.get(s.to());
            if (i != null && j != null && !i.equals(j)) {
                final double x = 1 + 2 * net.hebb(s.from(), s.to());
                w[i][j] += x;
                w[j][i] += x;
            }
        }
        final int[] member = new int[n];
        for (int i = 0; i < n; i++) {
            member[i] = i;
        }
        double[][] g = w;
        int size = n;
        while (true) {
            final int[] comm = new int[size];
            final double[] k = new double[size];
            double m2 = 0;
            for (int i = 0; i < size; i++) {
                comm[i] = i;
                for (int j = 0; j < size; j++) {
                    k[i] += g[i][j];
                }
                m2 += k[i];
            }
            if (m2 == 0) {
                break;
            }
            final double[] tot = k.clone();
            boolean any = false;
            boolean moved = true;
            for (int guard = 0; moved && guard < 100; guard++) {
                moved = false;
                for (int i = 0; i < size; i++) {
                    final int ci = comm[i];
                    final TreeMap<Integer, Double> toC = new TreeMap<>();
                    for (int j = 0; j < size; j++) {
                        if (j != i && g[i][j] > 0) {
                            toC.merge(comm[j], g[i][j], Double::sum);
                        }
                    }
                    tot[ci] -= k[i];
                    int bestC = ci;
                    double best = toC.getOrDefault(ci, 0.0) - tot[ci] * k[i] / m2;
                    for (Map.Entry<Integer, Double> e : toC.entrySet()) {
                        final double gain = e.getValue() - tot[e.getKey()] * k[i] / m2;
                        if (gain > best + 1e-12) {
                            best = gain;
                            bestC = e.getKey();
                        }
                    }
                    tot[bestC] += k[i];
                    if (bestC != ci) {
                        comm[i] = bestC;
                        moved = true;
                        any = true;
                    }
                }
            }
            if (!any) {
                break;
            }
            final Map<Integer, Integer> renum = new TreeMap<>();
            for (int i = 0; i < size; i++) {
                renum.putIfAbsent(comm[i], renum.size());
            }
            final int ns = renum.size();
            final double[][] h = new double[ns][ns];
            for (int i = 0; i < size; i++) {
                for (int j = 0; j < size; j++) {
                    h[renum.get(comm[i])][renum.get(comm[j])] += g[i][j];
                }
            }
            for (int o = 0; o < n; o++) {
                member[o] = renum.get(comm[member[o]]);
            }
            g = h;
            size = ns;
            if (ns == 1) {
                break;
            }
        }
        double m2 = 0;
        final double[] k = new double[n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                k[i] += w[i][j];
            }
            m2 += k[i];
        }
        double q = 0;
        if (m2 > 0) {
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    if (member[i] == member[j]) {
                        q += w[i][j] - k[i] * k[j] / m2;
                    }
                }
            }
            q /= m2;
        }
        modularity[0] = q;
        final TreeMap<Integer, List<String>> groups = new TreeMap<>();
        for (int o = 0; o < n; o++) {
            groups.computeIfAbsent(member[o], x -> new ArrayList<>()).add(names.get(o));
        }
        final List<List<String>> out = new ArrayList<>(groups.values());
        out.sort(Comparator.comparingInt((List<String> c) -> -c.size()).thenComparing(c -> c.get(0)));
        return out;
    }

    // ------------------------------------------------------------------
    // Impact
    // ------------------------------------------------------------------

    /** What a module's loss (or a change of it) reaches. */
    public record Impact(String module, Map<String, Integer> downstream, Map<String, Integer> upstream,
                         boolean articulation, List<List<String>> cutOff, List<Synapse> bridges, int pipelinesLost,
                         int pipelines, List<Twin> standIns) {
    }

    public static Impact impact(Net net, String module) {
        final Map<String, Integer> down = bfs(net, module, true, null);
        final Map<String, Integer> up = bfs(net, module, false, null);
        down.remove(module);
        up.remove(module);
        final List<String> wired = net.wired();
        final Set<String> art = new TreeSet<>();
        final List<Synapse> bridges = new ArrayList<>();
        tarjan(net, wired, art, bridges);
        bridges.removeIf(s -> !s.touches(module));
        // The undirected pieces the network falls into without it: all but the largest are cut off.
        final List<List<String>> pieces = new ArrayList<>();
        final Set<String> seen = new HashSet<>(List.of(module));
        for (String v : net.neighbors(module)) {
            if (seen.contains(v)) {
                continue;
            }
            final List<String> piece = new ArrayList<>();
            final Deque<String> q = new ArrayDeque<>(List.of(v));
            seen.add(v);
            while (!q.isEmpty()) {
                final String x = q.poll();
                piece.add(x);
                for (String y : net.neighbors(x)) {
                    if (seen.add(y)) {
                        q.add(y);
                    }
                }
            }
            piece.sort(null);
            pieces.add(piece);
        }
        pieces.sort(Comparator.comparingInt((List<String> p) -> -p.size()).thenComparing(p -> p.get(0)));
        final List<List<String>> cut = pieces.size() > 1 ? new ArrayList<>(pieces.subList(1, pieces.size())) : List.of();
        // Pipelines: ordered pairs of other modules joined by a chain of synapses, with and without it.
        int before = 0;
        int after = 0;
        for (String s : wired) {
            if (s.equals(module)) {
                continue;
            }
            final Map<String, Integer> with = bfs(net, s, true, null);
            final Map<String, Integer> without = bfs(net, s, true, module);
            for (String t : with.keySet()) {
                if (!t.equals(s) && !t.equals(module)) {
                    before++;
                    if (without.containsKey(t)) {
                        after++;
                    }
                }
            }
        }
        return new Impact(module, down, up, art.contains(module), cut, bridges, before - after, before, twins(net, module));
    }

    /** Breadth first along the arcs (or against them): each module reached, how many synapses away. */
    static Map<String, Integer> bfs(Net net, String start, boolean forward, String without) {
        final Map<String, Integer> d = new LinkedHashMap<>();
        d.put(start, 0);
        final Deque<String> q = new ArrayDeque<>(List.of(start));
        while (!q.isEmpty()) {
            final String u = q.poll();
            for (Arc a : forward ? net.out(u) : net.in(u)) {
                final String v = forward ? a.to() : a.from();
                if (!v.equals(without) && !d.containsKey(v)) {
                    d.put(v, d.get(u) + 1);
                    q.add(v);
                }
            }
        }
        return d;
    }

    // ------------------------------------------------------------------
    // Twins: what can stand in for a module
    // ------------------------------------------------------------------

    /** A module that can stand in for another: why, and whether it is installed. */
    public record Twin(String module, String family, String why, boolean held) {
    }

    /** Families of modules doing the same thing (HEP knowledge, beside the synapses that say "the same"). */
    private static final String[][] FAMILIES = {
        {"jet clustering", "the same sequential-recombination algorithms (anti-kt, kt, C/A); jets agree one for one",
            "fastjet", "jetreconstruction", "sphere-java"},
        {"event record", "the HepMC3 event record, in C++, Python (pyhepmc) and Sphere's Java", "hepmc3", "sphere-java"},
        {"minimizers", "MINUIT's MIGRAD, HESSE and MINOS", "minuit2", "iminuit", "sphere-java"},
        {"four-vectors", "Lorentz-vector algebra", "genvector", "vector", "clhep", "lorentzvectorhep"},
        {"ROOT files", "the ROOT file format, written and read", "root", "uproot"},
        {"tensors", "the same tensors shared without a copy (DLPack); models portable through ONNX or Sphere's graphs",
            "torch", "tensorflow", "jax", "keras", "onnx", "sphere-nn"},
        {"event generators", "other parton showers and hadronization models: running both is the usual estimate of the "
            + "modeling uncertainty", "pythia8", "herwig"},
        {"statistical inference", "binned likelihoods, CLs and limits (HistFactory in pyhf and in RooFit/RooStats)",
            "pyhf", "roofit", "spey", "zfit"},
        {"one-loop integrals", "Golem95's tensor integrals, held to the Fortran", "golem95", "sphere-java"},
        {"columnar analysis", "events as columns", "rdataframe", "awkward", "coffea", "pandas"},
        {"histograms and plots", "histograms filled and drawn", "root", "hist", "yoda", "matplotlib", "mplhep"},
    };

    public static List<Twin> twins(Net net, String module) {
        final Map<String, Twin> out = new LinkedHashMap<>();
        for (Synapse s : net.synapses) {
            if (s.touches(module) && s.twin()) {
                final String o = s.other(module);
                out.putIfAbsent(o, new Twin(o, "synapse", s.what(), net.held(o)));
            }
        }
        for (String[] f : FAMILIES) {
            final List<String> members = List.of(f).subList(2, f.length);
            if (!members.contains(module)) {
                continue;
            }
            for (String o : members) {
                if (!o.equals(module)) {
                    out.putIfAbsent(o, new Twin(o, f[0], f[1], net.held(o)));
                }
            }
        }
        return new ArrayList<>(out.values());
    }

    /** Every family, its members as the network holds them. */
    public static Map<String, List<Twin>> families(Net net) {
        final Map<String, List<Twin>> out = new LinkedHashMap<>();
        for (String[] f : FAMILIES) {
            final List<Twin> members = new ArrayList<>();
            for (String o : List.of(f).subList(2, f.length)) {
                members.add(new Twin(o, f[0], f[1], net.held(o)));
            }
            out.put(f[0] + ": " + f[1], members);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Grow: the synapses the network lacks
    // ------------------------------------------------------------------

    /** A synapse the network does not have, how strongly it is suggested and why. */
    public record Proposal(String a, String b, double score, List<String> why) {
    }

    /** Couplings the HEP software ecosystem is known for, that the network has no synapse for. */
    private static final String[][] KNOWN = {
        {"awkward", "vector", "vector gives awkward arrays Lorentz-vector behaviors (vector.register_awkward)"},
        {"hist", "mplhep", "mplhep.histplot draws hist histograms"},
        {"uproot", "hist", "uproot's histograms become hist's (.to_hist())"},
        {"coffea", "awkward", "coffea's NanoEvents are awkward arrays"},
        {"coffea", "uproot", "coffea reads its files with uproot"},
        {"pylhe", "awkward", "pylhe.to_awkward: LHE events as awkward arrays"},
        {"pyhf", "iminuit", "pyhf fits with MINUIT through iminuit (pyhf.optimize.minuit_optimizer)"},
        {"spey", "pyhf", "spey reads pyhf models through its pyhf plug-in"},
        {"zfit", "iminuit", "zfit minimizes with iminuit (zfit.minimize.Minuit)"},
        {"keras", "tensorflow", "Keras 3 runs on TensorFlow"},
        {"keras", "jax", "Keras 3 runs on JAX"},
        {"keras", "torch", "Keras 3 runs on PyTorch"},
        {"onnx", "torch", "torch.onnx.export writes ONNX models"},
        {"numba", "awkward", "awkward arrays are iterated inside numba-compiled functions"},
        {"matplotlib", "mplhep", "mplhep styles matplotlib as the experiments do"},
        {"lhapdf", "madgraph", "MadGraph5_aMC@NLO takes its PDFs from LHAPDF"},
        {"lhapdf", "herwig", "Herwig 7 takes its PDFs from LHAPDF"},
        {"roofit", "minuit2", "RooFit fits with Minuit2 (RooMinimizer)"},
        {"particle", "hepmc3", "particle names and describes an event's PDG ids"},
        {"uproot", "pandas", "uproot reads trees as pandas DataFrames (library=\"pd\")"},
        {"rdataframe", "numpy", "RDataFrame columns as numpy arrays (AsNumpy)"},
    };

    public static List<Proposal> grow(Net net, int top) {
        final List<String> held = net.nodes.stream().filter(net::held)
            .filter(n -> !List.of("java", "julia", "mlink", "pythoncall").contains(n)).toList();
        double maxAa = 0;
        final Map<String, Double> aa = new HashMap<>();
        for (int i = 0; i < held.size(); i++) {
            for (int j = i + 1; j < held.size(); j++) {
                final String a = held.get(i);
                final String b = held.get(j);
                double s = 0;
                for (String z : net.neighbors(a)) {
                    if (net.neighbors(b).contains(z) && net.neighbors(z).size() > 1) {
                        s += 1 / Math.log(net.neighbors(z).size());
                    }
                }
                if (s > 0) {
                    aa.put(pair(a, b), s);
                    maxAa = Math.max(maxAa, s);
                }
            }
        }
        final Map<String, String> known = new HashMap<>();
        for (String[] k : KNOWN) {
            known.put(pair(k[0], k[1]), k[2]);
        }
        final List<Proposal> out = new ArrayList<>();
        for (int i = 0; i < held.size(); i++) {
            for (int j = i + 1; j < held.size(); j++) {
                final String a = held.get(i);
                final String b = held.get(j);
                if (net.between(a, b) != null || partOf(a, b)) {
                    continue;
                }
                final String key = pair(a, b);
                final List<String> why = new ArrayList<>();
                double score = 0;
                final double s = aa.getOrDefault(key, 0.0);
                if (s > 0) {
                    final List<String> common = net.neighbors(a).stream().filter(net.neighbors(b)::contains).toList();
                    score += s / maxAa;
                    why.add("both wired to " + String.join(", ", common) + String.format(Locale.ROOT, " (Adamic-Adar %.2f)", s));
                }
                final double w = net.hebb(a, b);
                final int[] t = net.together(a, b);
                if (w > 0.01 || t[0] > 0) {
                    score += 1.5 * w + Math.min(1, 0.25 * t[0]);
                    why.add("fired together in " + t[0] + " program" + (t[0] == 1 ? "" : "s") + " that worked"
                        + (w > 0.01 ? String.format(Locale.ROOT, " (Hebbian weight %.2f)", w) : ""));
                }
                if (known.containsKey(key)) {
                    score += 1.2;
                    why.add(known.get(key));
                }
                if (why.isEmpty()) {
                    continue;
                }
                final Set<String> la = net.languages(a);
                final Set<String> lb = net.languages(b);
                final Set<String> common = new TreeSet<>(la);
                common.retainAll(lb);
                if (!common.isEmpty()) {
                    final Set<String> union = new TreeSet<>(la);
                    union.addAll(lb);
                    score += 0.2 * common.size() / union.size();
                    why.add("both reached in " + String.join(", ", common.stream().map(SnnInsight::languageTitle).toList()));
                } else if (!la.isEmpty() && !lb.isEmpty()) {
                    score *= 0.6;
                    why.add("no language reaches both: the synapse would go through the gateway");
                }
                if (!net.shareSide(a, b)) {
                    score *= 0.7;
                    why.add("no platform holds both");
                }
                out.add(new Proposal(a, b, score, why));
            }
        }
        out.sort(Comparator.comparingDouble((Proposal p) -> -p.score()).thenComparing(Proposal::a).thenComparing(Proposal::b));
        return out.size() > top ? out.subList(0, top) : out;
    }

    private static boolean partOf(String a, String b) {
        return a.equals("root") && ROOT_PARTS.contains(b) || b.equals("root") && ROOT_PARTS.contains(a)
            || ROOT_PARTS.contains(a) && ROOT_PARTS.contains(b) && !Set.of("roofit|minuit2").contains(pair(a, b))
            || a.startsWith("sphere") && b.startsWith("sphere");
    }

    // ------------------------------------------------------------------
    // The network drawn
    // ------------------------------------------------------------------

    /**
     * The modules in layers, data flowing down: each module one layer below the last that feeds it ('>' synapses;
     * '<>' ones join modules of a layer), modules ordered by the barycenter of those feeding them (two sweeps), so
     * that arrows cross as little as possible.
     */
    public static List<List<String>> layers(Net net) {
        final List<String> nodes = net.wired();
        final Map<String, Integer> layer = new HashMap<>();
        nodes.forEach(v -> layer.put(v, 0));
        boolean changed = true;
        for (int guard = 0; changed && guard <= nodes.size(); guard++) {        // a cycle stops after n rounds
            changed = false;
            for (Synapse s : net.synapses) {
                if (!s.both() && layer.containsKey(s.from()) && layer.get(s.to()) < layer.get(s.from()) + 1) {
                    layer.put(s.to(), layer.get(s.from()) + 1);
                    changed = true;
                }
            }
        }
        // a module joined by '<>' only sits beside the module it is joined to
        for (int pass = 0; pass < 3; pass++) {
            for (Synapse s : net.synapses) {
                if (s.both()) {
                    final boolean fromFed = net.in(s.from()).stream().anyMatch(a -> !a.synapse().both());
                    final boolean toFed = net.in(s.to()).stream().anyMatch(a -> !a.synapse().both());
                    if (!toFed && net.out(s.to()).stream().noneMatch(a -> !a.synapse().both())) {
                        layer.put(s.to(), layer.get(s.from()));
                    } else if (!fromFed && net.out(s.from()).stream().noneMatch(a -> !a.synapse().both())) {
                        layer.put(s.from(), layer.get(s.to()));
                    }
                }
            }
        }
        final int depth = layer.values().stream().max(Integer::compare).orElse(-1) + 1;
        final List<List<String>> out = new ArrayList<>();
        for (int d = 0; d < depth; d++) {
            out.add(new ArrayList<>());
        }
        nodes.forEach(v -> out.get(layer.get(v)).add(v));
        for (int sweep = 0; sweep < 2; sweep++) {
            for (int d = 1; d < depth; d++) {
                final List<String> above = out.get(d - 1);
                final Map<String, Double> bary = new HashMap<>();
                for (String v : out.get(d)) {
                    double sum = 0;
                    int count = 0;
                    for (Arc a : net.in(v)) {
                        final int k = above.indexOf(a.from());
                        if (k >= 0) {
                            sum += k;
                            count++;
                        }
                    }
                    bary.put(v, count == 0 ? Double.MAX_VALUE / 2 : sum / count);
                }
                out.get(d).sort(Comparator.comparingDouble((String v) -> bary.get(v)).thenComparing(v -> v));
            }
        }
        out.removeIf(List::isEmpty);
        return out;
    }

    private static final String[] PALETTE = {"#cfe2f3", "#d9ead3", "#fff2cc", "#f4cccc", "#d9d2e9", "#fce5cd", "#d0e0e3",
        "#ead1dc", "#e6e6e6", "#c9daf8"};

    /** The network for Graphviz: communities colored, arrows as thick as the network's memory of them, failures dashed. */
    public static String dot(Net net) {
        final Anatomy an = anatomy(net);
        final Map<String, Integer> comm = new HashMap<>();
        for (int c = 0; c < an.communities().size(); c++) {
            for (String m : an.communities().get(c)) {
                comm.put(m, c);
            }
        }
        final StringBuilder s = new StringBuilder("// The Sphere Neural Network (Sphere ':snn map --dot'): dot -Tsvg snn.dot -o snn.svg\n")
            .append("digraph snn {\n  rankdir=LR;\n  node [shape=box, style=\"rounded,filled\", fontname=\"Helvetica\"];\n")
            .append("  edge [fontname=\"Helvetica\", fontsize=9];\n");
        for (String v : net.wired()) {
            s.append(String.format(Locale.ROOT, "  \"%s\" [fillcolor=\"%s\"%s, tooltip=\"%s\"];%n", v,
                PALETTE[comm.getOrDefault(v, 0) % PALETTE.length], net.held(v) ? "" : ", fontcolor=\"#999999\", style=\"rounded,dashed\"",
                esc(String.join(", ", net.versions(v).entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList()))));
        }
        for (Synapse x : net.synapses) {
            final int[] k = net.checked(x.id());
            s.append(String.format(Locale.ROOT, "  \"%s\" -> \"%s\" [penwidth=%.1f%s%s, tooltip=\"%s\"];%n", x.from(), x.to(),
                1 + 4 * net.hebb(x.from(), x.to()), x.both() ? ", dir=both" : "",
                k[1] > 0 && k[0] == 0 ? ", style=dashed, color=\"#cc0000\"" : "", esc(x.what())));
        }
        return s.append("}\n").toString();
    }

    /** The network as a Mermaid flowchart, for a Markdown page. */
    public static String mermaid(Net net) {
        final StringBuilder s = new StringBuilder("flowchart LR\n");
        for (Synapse x : net.synapses) {
            s.append("  ").append(mid(x.from())).append(x.both() ? " <--> " : " --> ").append(mid(x.to())).append('\n');
        }
        for (String v : net.wired()) {
            if (!net.held(v)) {
                s.append("  class ").append(mid(v)).append(" missing\n");
            }
        }
        return s.append("  classDef missing stroke-dasharray: 4 3, color:#999\n").toString();
    }

    private static String mid(String id) {
        return id.replaceAll("[^A-Za-z0-9_]", "_") + "[" + id + "]";
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
