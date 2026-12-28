package com.sphere.core.snn;

import com.sphere.core.commands.components.rootview.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

/**
 * The Sphere Neural Network's mind: every neuron of the network given a state it learns.
 *
 * <p>A neuron starts from what it is: the languages that reach it, the platforms it is on, the part of physics it
 * serves, and what its API speaks of (the classes, namespaces and headers the network indexed, weighed by how
 * distinctive each word is among all neurons). Two layers of message passing along the synapses then make its state:
 * each neuron listens to the mean of its neighbors, mixes it with its own, and passes it on (a ReLU between the two
 * layers). The states are learned so that two neurons joined by a synapse (or fired together in programs that worked)
 * score high, and pairs never joined score low: the binary cross-entropy of sigmoid(s_a . s_b + c), negatives sampled,
 * gradients written by hand, Adam steps, L2 on the weights, a fixed seed -- the same network always learns the same.
 *
 * <p>How well it learned is measured, not assumed: the synapses are split in K folds, each held out in turn, the
 * neurons trained without it and asked to tell the held-out synapses from pairs never joined (the area under the ROC
 * curve), beside the same question asked of shared neighbors alone (Adamic-Adar). A neuron no synapse reaches still
 * gets a state, from its API: the mind proposes synapses for it.
 *
 * <p>What it gives: the affinity of two neurons, the neurons that fire alike (with the words their APIs share), the
 * mind seen in a plane (its two principal axes), and the states the spiking layer ({@link SnnSpike}) thinks with.
 */
public final class SnnMind {

    private SnnMind() {
    }

    public static final int HIDDEN = 32;
    public static final int STATE = 16;
    public static final int API = 48;
    private static final long SEED = 20261202L;

    static final String[] LANGS = {"cpp", "python", "julia", "java", "fortran", "cling", "tool"};
    static final String[] PLATFORMS = {"Windows", "Linux", "MacOS"};
    static final String[] DOMAINS = {"generator", "pdf", "event", "simulation", "jets", "io", "analysis", "ml", "statistics",
        "loops", "sphere"};

    /** The part of physics a neuron serves. */
    static final Map<String, String> DOMAIN = new HashMap<>();

    static {
        final String[][] d = {
            {"generator", "pythia8", "herwig", "madgraph", "thepeg"},
            {"pdf", "lhapdf"},
            {"event", "hepmc3", "pylhe", "particle"},
            {"simulation", "geant4", "delphes", "vecgeom", "clhep", "pyg4ometry", "tgeo"},
            {"jets", "fastjet", "fjcontrib", "jetreconstruction"},
            {"io", "root", "uproot", "rntuple", "awkward", "coffea", "rdataframe"},
            {"analysis", "rivet", "yoda", "hist", "mplhep", "matplotlib", "pandas", "numpy", "scipy", "numba", "vector", "genvector",
                "lorentzvectorhep"},
            {"ml", "torch", "tensorflow", "jax", "keras", "sklearn", "onnx", "sphere-nn", "tmva"},
            {"statistics", "pyhf", "iminuit", "minuit2", "roofit", "zfit", "spey", "mathmore"},
            {"loops", "golem95"},
            {"sphere", "mlink", "sphere-java", "java", "julia", "pythoncall"},
        };
        for (String[] row : d) {
            for (int k = 1; k < row.length; k++) {
                DOMAIN.put(row[k], row[0]);
            }
        }
    }

    public static String domain(String neuron) {
        return DOMAIN.getOrDefault(neuron, "");
    }

    // ------------------------------------------------------------------
    // What a neuron is: its features
    // ------------------------------------------------------------------

    /** The neurons, what each one is (a row of features), and the words that make its API distinctive. */
    public record Features(List<String> ids, double[][] x, Map<String, List<String>> words) {
    }

    private static final Set<String> COMMON = Set.of("include", "detail", "details", "impl", "internal", "std", "hpp", "hxx", "inl",
        "test", "tests", "util", "utils", "the", "and", "for", "base", "type", "types", "config", "version", "export", "api", "core",
        "common", "src", "lib", "python", "site", "packages", "init", "fwd", "private", "public", "tools", "helper", "helpers",
        "interface", "global", "globals", "def", "defs", "main", "data", "info", "object", "objects", "manager", "dict", "linkdef");

    /** Words of an identifier: "ClusterSequenceArea" -> cluster, sequence, area; "G4VPhysicalVolume" -> physical, volume. */
    static List<String> words(String name) {
        final List<String> out = new ArrayList<>();
        for (String part : name.split("[^A-Za-z0-9]+")) {
            for (String w : part.split("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=[0-9])|(?<=[0-9])(?=[A-Za-z])")) {
                final String l = w.toLowerCase(Locale.ROOT);
                if (l.length() >= 3 && !COMMON.contains(l) && !l.chars().allMatch(Character::isDigit)) {
                    out.add(l);
                }
            }
        }
        return out;
    }

    /** What every neuron is, read from the network and from what its API index knows. */
    public static Features features(SnnBrain.Net net) {
        final List<String> ids = new ArrayList<>(net.nodes);
        final Map<String, Integer> at = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            at.put(ids.get(i), i);
        }
        // the words of every neuron's API, as often as they come
        final Map<String, Map<String, Integer>> tf = new HashMap<>();
        for (String side : Snn.sides()) {
            final Path knows = Snn.sideFolder(side).resolve("knows.tsv");
            if (!Files.isRegularFile(knows)) {
                continue;
            }
            try (BufferedReader in = Files.newBufferedReader(knows, StandardCharsets.UTF_8)) {
                String line;
                while ((line = in.readLine()) != null) {
                    if (line.startsWith("#")) {
                        continue;
                    }
                    final String[] f = line.split("\t", -1);
                    if (f.length < 3 || f[0].equals("base") || !at.containsKey(f[2])) {
                        continue;                       // a header's base name says again what its path said
                    }
                    final Map<String, Integer> mine = tf.computeIfAbsent(f[2], k -> new HashMap<>());
                    for (String w : words(f[1])) {
                        mine.merge(w, 1, Integer::sum);
                    }
                }
            } catch (IOException e) {
                // an index that cannot be read: those neurons speak of nothing
            }
        }
        final Map<String, Integer> df = new HashMap<>();
        tf.values().forEach(m -> m.keySet().forEach(w -> df.merge(w, 1, Integer::sum)));
        final int n = ids.size();
        final int f = LANGS.length + PLATFORMS.length + DOMAINS.length + API;
        final double[][] x = new double[n][f];
        final Map<String, List<String>> top = new HashMap<>();
        for (int i = 0; i < n; i++) {
            final String id = ids.get(i);
            final Set<String> langs = net.languages(id);
            int col = 0;
            for (String l : LANGS) {
                x[i][col++] = langs.contains(l) || l.equals("cpp") && langs.contains("cling") ? 1.0 / Math.sqrt(Math.max(1, langs.size())) : 0;
            }
            final Set<String> platforms = new HashSet<>();
            net.sides(id).forEach(s -> platforms.add(Snn.platform(s)));
            for (String p : PLATFORMS) {
                x[i][col++] = platforms.contains(p) ? 0.7 : 0;
            }
            final String dom = domain(id);
            for (String d : DOMAINS) {
                x[i][col++] = d.equals(dom) ? 1 : 0;
            }
            final Map<String, Integer> mine = tf.getOrDefault(id, Map.of());
            final Map<String, Double> weight = new HashMap<>();
            for (Map.Entry<String, Integer> e : mine.entrySet()) {
                final double idf = Math.log((n + 1.0) / (df.get(e.getKey()) + 1.0)) + 1;
                weight.put(e.getKey(), (1 + Math.log(e.getValue())) * idf);
            }
            double norm = 0;
            final double[] api = new double[API];
            for (Map.Entry<String, Double> e : weight.entrySet()) {
                final int h = e.getKey().hashCode();
                api[Math.floorMod(h, API)] += (Integer.rotateLeft(h, 13) & 1) == 0 ? e.getValue() : -e.getValue();
            }
            for (double v : api) {
                norm += v * v;
            }
            norm = Math.sqrt(norm);
            for (int k = 0; k < API; k++) {
                x[i][col + k] = norm == 0 ? 0 : api[k] / norm;
            }
            top.put(id, weight.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey())).limit(24).map(Map.Entry::getKey).toList());
        }
        return new Features(ids, x, top);
    }

    // ------------------------------------------------------------------
    // The layers, their gradients, Adam
    // ------------------------------------------------------------------

    /** The weights of the two layers and the decoder's bias, in one array (what Adam steps). */
    static final class Model {
        final int f;
        final int h = HIDDEN;
        final int s = STATE;
        final int o1s;
        final int o1n;
        final int ob1;
        final int o2s;
        final int o2n;
        final int ob2;
        final int oc;
        final int ou;
        final double[] t;

        Model(int f, long seed) {
            this.f = f;
            o1s = 0;
            o1n = o1s + h * f;
            ob1 = o1n + h * f;
            o2s = ob1 + h;
            o2n = o2s + s * h;
            ob2 = o2n + s * h;
            oc = ob2 + s;
            ou = oc + 1;
            t = new double[ou + PAIR];
            final Random r = new Random(seed);
            xavier(r, o1s, h, f);
            xavier(r, o1n, h, f);
            xavier(r, o2s, s, h);
            xavier(r, o2n, s, h);
        }

        private void xavier(Random r, int off, int rows, int cols) {
            final double a = Math.sqrt(6.0 / (rows + cols));
            for (int k = 0; k < rows * cols; k++) {
                t[off + k] = (2 * r.nextDouble() - 1) * a;
            }
        }

        boolean isWeight(int k) {
            return k < ob1 || k >= o2s && k < ob2;
        }
    }

    /** One pass forward: the means listened to, the hidden layer before and after its ReLU, the states. */
    static final class Pass {
        double[][] m1;
        double[][] a1;
        double[][] hid;
        double[][] m2;
        double[][] z;
    }

    static double[][] mean(double[][] x, int[][] nbr) {
        final double[][] out = new double[x.length][x[0].length];
        for (int v = 0; v < x.length; v++) {
            if (nbr[v].length == 0) {
                continue;
            }
            for (int u : nbr[v]) {
                for (int j = 0; j < x[u].length; j++) {
                    out[v][j] += x[u][j];
                }
            }
            for (int j = 0; j < out[v].length; j++) {
                out[v][j] /= nbr[v].length;
            }
        }
        return out;
    }

    static Pass forward(Model m, double[][] x, int[][] nbr) {
        final int n = x.length;
        final double[] t = m.t;
        final Pass p = new Pass();
        p.m1 = mean(x, nbr);
        p.a1 = new double[n][m.h];
        p.hid = new double[n][m.h];
        for (int v = 0; v < n; v++) {
            for (int i = 0; i < m.h; i++) {
                double a = t[m.ob1 + i];
                final int rs = m.o1s + i * m.f;
                final int rn = m.o1n + i * m.f;
                for (int j = 0; j < m.f; j++) {
                    a += t[rs + j] * x[v][j] + t[rn + j] * p.m1[v][j];
                }
                p.a1[v][i] = a;
                p.hid[v][i] = Math.max(0, a);
            }
        }
        p.m2 = mean(p.hid, nbr);
        p.z = new double[n][m.s];
        for (int v = 0; v < n; v++) {
            for (int i = 0; i < m.s; i++) {
                double a = t[m.ob2 + i];
                final int rs = m.o2s + i * m.h;
                final int rn = m.o2n + i * m.h;
                for (int j = 0; j < m.h; j++) {
                    a += t[rs + j] * p.hid[v][j] + t[rn + j] * p.m2[v][j];
                }
                p.z[v][i] = a;
            }
        }
        return p;
    }

    static double sigmoid(double s) {
        return s >= 0 ? 1 / (1 + Math.exp(-s)) : Math.exp(s) / (1 + Math.exp(s));
    }

    /** What a pair of neurons is, beside their states: how many neighbors they share and how distinctive (Adamic-Adar,
     * common neighbors), whether they serve the same physics, the languages they share, how alike their APIs speak. */
    static final int PAIR = 5;
    static final int F_LANG = 0;
    static final int F_DOMAIN = LANGS.length + PLATFORMS.length;
    static final int F_API = F_DOMAIN + DOMAINS.length;

    static void pairFeatures(double[][] x, int[][] nbr, int a, int b, double[] f) {
        double aa = 0;
        int common = 0;
        int i = 0;
        int j = 0;
        while (i < nbr[a].length && j < nbr[b].length) {
            if (nbr[a][i] == nbr[b][j]) {
                common++;
                final int deg = nbr[nbr[a][i]].length;
                aa += deg > 1 ? 1 / Math.log(deg) : 0;
                i++;
                j++;
            } else if (nbr[a][i] < nbr[b][j]) {
                i++;
            } else {
                j++;
            }
        }
        f[0] = Math.log1p(aa);
        f[1] = Math.log1p(common);
        double dom = 0;
        for (int k = F_DOMAIN; k < Math.min(F_API, x[a].length); k++) {
            dom += x[a][k] * x[b][k];
        }
        f[2] = dom;
        int both = 0;
        int either = 0;
        for (int k = F_LANG; k < Math.min(LANGS.length, x[a].length); k++) {
            both += x[a][k] > 0 && x[b][k] > 0 ? 1 : 0;
            either += x[a][k] > 0 || x[b][k] > 0 ? 1 : 0;
        }
        f[3] = either == 0 ? 0 : (double) both / either;
        double api = 0;
        for (int k = F_API; k < x[a].length; k++) {
            api += x[a][k] * x[b][k];
        }
        f[4] = api;
    }

    static double score(Model m, double[][] z, double[][] x, int[][] nbr, int a, int b) {
        double s = m.t[m.oc];
        for (int i = 0; i < m.s; i++) {
            s += z[a][i] * z[b][i];
        }
        final double[] f = new double[PAIR];
        pairFeatures(x, nbr, a, b, f);
        for (int k = 0; k < PAIR; k++) {
            s += m.t[m.ou + k] * f[k];
        }
        return s;
    }

    /** A pair to learn from: two neurons, whether they are joined (1) or not (0), how much it counts. */
    record Pair(int a, int b, double y, double w) {
    }

    /** The loss over the pairs, and its gradient in g (written by hand, layer by layer, back from the decoder). */
    static double lossAndGradient(Model m, double[][] x, int[][] nbr, List<Pair> pairs, double[] g, double l2) {
        Arrays.fill(g, 0);
        final double[] t = m.t;
        final Pass p = forward(m, x, nbr);
        final int n = x.length;
        final double[][] dz = new double[n][m.s];
        double loss = 0;
        double wsum = 0;
        final double[] f = new double[PAIR];
        for (Pair q : pairs) {
            final double sc = score(m, p.z, x, nbr, q.a(), q.b());
            final double pr = sigmoid(sc);
            // binary cross-entropy from the logit, stable however large it is: softplus(s) - y s
            loss += q.w() * (Math.max(sc, 0) + Math.log1p(Math.exp(-Math.abs(sc))) - q.y() * sc);
            wsum += q.w();
            final double ds = q.w() * (pr - q.y());
            for (int i = 0; i < m.s; i++) {
                dz[q.a()][i] += ds * p.z[q.b()][i];
                dz[q.b()][i] += ds * p.z[q.a()][i];
            }
            g[m.oc] += ds;
            pairFeatures(x, nbr, q.a(), q.b(), f);
            for (int k = 0; k < PAIR; k++) {
                g[m.ou + k] += ds * f[k];
            }
        }
        if (wsum == 0) {
            return 0;
        }
        loss /= wsum;
        g[m.oc] /= wsum;
        for (int k = 0; k < PAIR; k++) {
            g[m.ou + k] /= wsum;
        }
        for (double[] row : dz) {
            for (int i = 0; i < row.length; i++) {
                row[i] /= wsum;
            }
        }
        // second layer
        final double[][] dh = new double[n][m.h];
        final double[][] dm2 = new double[n][m.h];
        for (int v = 0; v < n; v++) {
            for (int i = 0; i < m.s; i++) {
                final double d = dz[v][i];
                if (d == 0) {
                    continue;
                }
                g[m.ob2 + i] += d;
                final int rs = m.o2s + i * m.h;
                final int rn = m.o2n + i * m.h;
                for (int j = 0; j < m.h; j++) {
                    g[rs + j] += d * p.hid[v][j];
                    g[rn + j] += d * p.m2[v][j];
                    dh[v][j] += t[rs + j] * d;
                    dm2[v][j] += t[rn + j] * d;
                }
            }
        }
        for (int v = 0; v < n; v++) {                       // the mean a neuron listened to, back to who said it
            if (nbr[v].length == 0) {
                continue;
            }
            for (int u : nbr[v]) {
                for (int j = 0; j < m.h; j++) {
                    dh[u][j] += dm2[v][j] / nbr[v].length;
                }
            }
        }
        // first layer, through its ReLU
        for (int v = 0; v < n; v++) {
            for (int i = 0; i < m.h; i++) {
                if (p.a1[v][i] <= 0 || dh[v][i] == 0) {
                    continue;
                }
                final double d = dh[v][i];
                g[m.ob1 + i] += d;
                final int rs = m.o1s + i * m.f;
                final int rn = m.o1n + i * m.f;
                for (int j = 0; j < m.f; j++) {
                    g[rs + j] += d * x[v][j];
                    g[rn + j] += d * p.m1[v][j];
                }
            }
        }
        for (int k = 0; k < t.length; k++) {
            if (m.isWeight(k)) {
                g[k] += l2 * t[k];
                loss += 0.5 * l2 * t[k] * t[k];
            }
        }
        return loss;
    }

    /** Adam, as torch.optim.Adam steps it. */
    static void adam(double[] t, double[] g, double[] mo, double[] ve, int step, double lr) {
        final double b1 = 0.9;
        final double b2 = 0.999;
        final double c1 = 1 - Math.pow(b1, step);
        final double c2 = 1 - Math.pow(b2, step);
        for (int k = 0; k < t.length; k++) {
            mo[k] = b1 * mo[k] + (1 - b1) * g[k];
            ve[k] = b2 * ve[k] + (1 - b2) * g[k] * g[k];
            t[k] -= lr * (mo[k] / c1) / (Math.sqrt(ve[k] / c2) + 1e-8);
        }
    }

    // ------------------------------------------------------------------
    // Learning
    // ------------------------------------------------------------------

    /** The pairs of neurons known to be joined: synapses, and neurons fired together often in programs that worked. */
    static List<Pair> joined(SnnBrain.Net net, Map<String, Integer> at) {
        final Map<String, Pair> out = new LinkedHashMap<>();
        for (SnnBrain.Synapse s : net.synapses) {
            final Integer a = at.get(s.from());
            final Integer b = at.get(s.to());
            if (a != null && b != null && !a.equals(b)) {
                out.putIfAbsent(SnnBrain.pair(s.from(), s.to()), new Pair(Math.min(a, b), Math.max(a, b), 1, 1));
            }
        }
        final List<String> ids = new ArrayList<>(at.keySet());
        for (int i = 0; i < ids.size(); i++) {
            for (int j = i + 1; j < ids.size(); j++) {
                final String key = SnnBrain.pair(ids.get(i), ids.get(j));
                if (!out.containsKey(key) && net.hebb(ids.get(i), ids.get(j)) >= 0.3) {
                    final int a = at.get(ids.get(i));
                    final int b = at.get(ids.get(j));
                    out.put(key, new Pair(Math.min(a, b), Math.max(a, b), 1, 0.6));
                }
            }
        }
        return new ArrayList<>(out.values());
    }

    static int[][] neighbors(int n, List<Pair> edges) {
        final List<List<Integer>> nb = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            nb.add(new ArrayList<>());
        }
        for (Pair e : edges) {
            nb.get(e.a()).add(e.b());
            nb.get(e.b()).add(e.a());
        }
        final int[][] out = new int[n][];
        for (int i = 0; i < n; i++) {
            out[i] = nb.get(i).stream().distinct().sorted().mapToInt(Integer::intValue).toArray();
        }
        return out;
    }

    private static long key(int a, int b) {
        return (long) Math.min(a, b) << 32 | Math.max(a, b);
    }

    /** Pairs never joined, drawn at random (none in 'known'), as many as asked. */
    static List<Pair> unjoined(int n, Set<Long> known, int count, Random r, double w) {
        final List<Pair> out = new ArrayList<>();
        final Set<Long> drawn = new HashSet<>();
        final long possible = (long) n * (n - 1) / 2 - known.size();
        for (int tries = 0; out.size() < Math.min(count, possible) && tries < 50 * count + 100; tries++) {
            final int a = r.nextInt(n);
            final int b = r.nextInt(n);
            if (a == b || known.contains(key(a, b)) || !drawn.add(key(a, b))) {
                continue;
            }
            out.add(new Pair(Math.min(a, b), Math.max(a, b), 0, w));
        }
        return out;
    }

    /** Trains the layers on the joined pairs (3 unjoined ones drawn each epoch for each). */
    static Model train(double[][] x, int[][] nbr, List<Pair> pos, Set<Long> known, int epochs, long seed, List<Double> curve) {
        final int n = x.length;
        final Model m = new Model(x[0].length, seed);
        final double[] g = new double[m.t.length];
        final double[] mo = new double[m.t.length];
        final double[] ve = new double[m.t.length];
        final Random r = new Random(seed * 31 + 7);
        for (int e = 1; e <= epochs; e++) {
            // Each epoch, a third of the synapses are the ones to predict, and the neurons listen through the others
            // only: what is predicted is never what was listened to, as when a synapse is held out or never known.
            final List<Pair> pairs = new ArrayList<>();
            int[][] listen = nbr;
            if (pos.size() >= 4) {
                final List<Pair> shuffled = new ArrayList<>(pos);
                java.util.Collections.shuffle(shuffled, r);
                final int predict = Math.max(1, (int) Math.round(shuffled.size() / 3.0));
                pairs.addAll(shuffled.subList(0, predict));
                listen = neighbors(n, shuffled.subList(predict, shuffled.size()));
            } else {
                pairs.addAll(pos);
            }
            pairs.addAll(unjoined(n, known, 3 * pairs.size(), r, 1.0 / 3));
            final double loss = lossAndGradient(m, x, listen, pairs, g, 5e-4);
            adam(m.t, g, mo, ve, e, 0.01);
            if (curve != null) {
                curve.add(loss);
            }
        }
        return m;
    }

    /** The area under the ROC curve: the chance a joined pair scores above an unjoined one (ties count half). */
    static double auc(double[] pos, double[] neg) {
        if (pos.length == 0 || neg.length == 0) {
            return Double.NaN;
        }
        double wins = 0;
        for (double p : pos) {
            for (double q : neg) {
                wins += p > q ? 1 : p == q ? 0.5 : 0;
            }
        }
        return wins / ((double) pos.length * neg.length);
    }

    static double adamicAdar(int[][] nbr, int a, int b) {
        double s = 0;
        int i = 0;
        int j = 0;
        while (i < nbr[a].length && j < nbr[b].length) {
            if (nbr[a][i] == nbr[b][j]) {
                final int deg = nbr[nbr[a][i]].length;
                s += deg > 1 ? 1 / Math.log(deg) : 0;
                i++;
                j++;
            } else if (nbr[a][i] < nbr[b][j]) {
                i++;
            } else {
                j++;
            }
        }
        return s;
    }

    /** What the mind learned, and how well. */
    public static final class Mind {
        public final List<String> ids;
        final Map<String, Integer> at = new HashMap<>();
        public final double[][] states;
        final double bias;
        final double[][] x;
        final int[][] nbr;
        final double[] u;
        public final Map<String, List<String>> words;
        public final double auc;
        public final double aucStd;
        public final double heuristic;
        public final double heuristicStd;
        public final int folds;
        public final List<Double> curve;
        public final int joined;
        public final String made;

        Mind(List<String> ids, double[][] states, double bias, double[][] x, int[][] nbr, double[] u, Map<String, List<String>> words,
             double[] cv, int folds, List<Double> curve, int joined, String made) {
            this.ids = ids;
            this.x = x;
            this.nbr = nbr;
            this.u = u;
            for (int i = 0; i < ids.size(); i++) {
                at.put(ids.get(i), i);
            }
            this.states = states;
            this.bias = bias;
            this.words = words;
            this.auc = cv[0];
            this.aucStd = cv[1];
            this.heuristic = cv[2];
            this.heuristicStd = cv[3];
            this.folds = folds;
            this.curve = curve;
            this.joined = joined;
            this.made = made;
        }

        public boolean knows(String id) {
            return at.containsKey(id);
        }

        /** How likely two neurons are joined, as the mind sees them (0 to 1). */
        public double affinity(String a, String b) {
            final Integer i = at.get(a);
            final Integer j = at.get(b);
            if (i == null || j == null) {
                return Double.NaN;
            }
            double s = bias;
            for (int k = 0; k < states[i].length; k++) {
                s += states[i][k] * states[j][k];
            }
            if (x != null && nbr != null && u != null) {
                final double[] f = new double[PAIR];
                pairFeatures(x, nbr, Math.min(i, j), Math.max(i, j), f);
                for (int k = 0; k < PAIR; k++) {
                    s += u[k] * f[k];
                }
            }
            return sigmoid(s);
        }

        public double cosine(String a, String b) {
            final double[] x = states[at.get(a)];
            final double[] y = states[at.get(b)];
            double xy = 0;
            double xx = 0;
            double yy = 0;
            for (int k = 0; k < x.length; k++) {
                xy += x[k] * y[k];
                xx += x[k] * x[k];
                yy += y[k] * y[k];
            }
            return xx == 0 || yy == 0 ? 0 : xy / Math.sqrt(xx * yy);
        }

        /** The neurons whose states point the same way as this one's. */
        public List<Map.Entry<String, Double>> similar(String id, int k) {
            final List<Map.Entry<String, Double>> out = new ArrayList<>();
            for (String o : ids) {
                if (!o.equals(id)) {
                    out.add(Map.entry(o, cosine(id, o)));
                }
            }
            out.sort(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
            return out.subList(0, Math.min(k, out.size()));
        }

        /** The words two neurons' APIs share, the most distinctive first. */
        public List<String> shared(String a, String b) {
            final List<String> wb = words.getOrDefault(b, List.of());
            return words.getOrDefault(a, List.of()).stream().filter(wb::contains).limit(6).toList();
        }

        /** The states seen in a plane: their two principal axes (power iteration, the first deflated from the second). */
        public double[][] plane() {
            final int n = states.length;
            final int d = states[0].length;
            final double[] mean = new double[d];
            for (double[] s : states) {
                for (int k = 0; k < d; k++) {
                    mean[k] += s[k] / n;
                }
            }
            final double[][] c = new double[d][d];
            for (double[] s : states) {
                for (int i = 0; i < d; i++) {
                    for (int j = 0; j < d; j++) {
                        c[i][j] += (s[i] - mean[i]) * (s[j] - mean[j]) / n;
                    }
                }
            }
            final double[][] axes = new double[2][];
            for (int a = 0; a < 2; a++) {
                double[] v = new double[d];
                for (int k = 0; k < d; k++) {
                    v[k] = 1.0 / (k + 1 + a);
                }
                for (int it = 0; it < 300; it++) {
                    final double[] w = new double[d];
                    for (int i = 0; i < d; i++) {
                        for (int j = 0; j < d; j++) {
                            w[i] += c[i][j] * v[j];
                        }
                    }
                    if (a == 1) {                           // deflated: nothing along the first axis
                        double dot = 0;
                        for (int k = 0; k < d; k++) {
                            dot += w[k] * axes[0][k];
                        }
                        for (int k = 0; k < d; k++) {
                            w[k] -= dot * axes[0][k];
                        }
                    }
                    double norm = 0;
                    for (double x : w) {
                        norm += x * x;
                    }
                    norm = Math.sqrt(norm);
                    if (norm == 0) {
                        break;
                    }
                    for (int k = 0; k < d; k++) {
                        w[k] /= norm;
                    }
                    v = w;
                }
                axes[a] = v;
            }
            final double[][] out = new double[n][2];
            for (int i = 0; i < n; i++) {
                for (int a = 0; a < 2; a++) {
                    for (int k = 0; k < d; k++) {
                        out[i][a] += (states[i][k] - mean[k]) * axes[a][k];
                    }
                }
            }
            return out;
        }

        /** The pairs never joined that the mind joins most surely. */
        public List<Map.Entry<String, Double>> proposals(SnnBrain.Net net, int k) {
            final List<Map.Entry<String, Double>> out = new ArrayList<>();
            for (int i = 0; i < ids.size(); i++) {
                for (int j = i + 1; j < ids.size(); j++) {
                    final String a = ids.get(i);
                    final String b = ids.get(j);
                    if (net.between(a, b) == null && net.held(a) && net.held(b) && !(a.startsWith("sphere") && b.startsWith("sphere"))) {
                        out.add(Map.entry(a + "|" + b, affinity(a, b)));
                    }
                }
            }
            out.sort(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
            return out.subList(0, Math.min(k, out.size()));
        }
    }

    /**
     * Learns the mind: K folds of cross-validation first (0 skips them), then the layers trained on every joined pair,
     * the states of all neurons taken from them.
     */
    public static Mind learn(SnnBrain.Net net, int folds, int epochs) {
        final Features feat = features(net);
        final List<String> ids = feat.ids();
        final Map<String, Integer> at = new LinkedHashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            at.put(ids.get(i), i);
        }
        final int n = ids.size();
        final List<Pair> pos = joined(net, at);
        final Set<Long> known = new HashSet<>();
        pos.forEach(p -> known.add(key(p.a(), p.b())));
        final double[] cv = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        if (folds >= 2 && pos.size() >= 2 * folds) {
            final List<Pair> shuffled = new ArrayList<>(pos);
            java.util.Collections.shuffle(shuffled, new Random(SEED));
            final double[] mine = new double[folds];
            final double[] theirs = new double[folds];
            for (int k = 0; k < folds; k++) {
                final List<Pair> test = new ArrayList<>();
                final List<Pair> train = new ArrayList<>();
                for (int i = 0; i < shuffled.size(); i++) {
                    (i % folds == k ? test : train).add(shuffled.get(i));
                }
                final int[][] nbr = neighbors(n, train);
                final Model m = train(feat.x(), nbr, train, known, epochs, SEED + k, null);
                final double[][] z = forward(m, feat.x(), nbr).z;
                final List<Pair> neg = unjoined(n, known, 3 * test.size(), new Random(SEED * 17 + k), 1);
                final double[] ps = new double[test.size()];
                final double[] ns = new double[neg.size()];
                final double[] pa = new double[test.size()];
                final double[] na = new double[neg.size()];
                for (int i = 0; i < test.size(); i++) {
                    ps[i] = score(m, z, feat.x(), nbr, test.get(i).a(), test.get(i).b());
                    pa[i] = adamicAdar(nbr, test.get(i).a(), test.get(i).b());
                }
                for (int i = 0; i < neg.size(); i++) {
                    ns[i] = score(m, z, feat.x(), nbr, neg.get(i).a(), neg.get(i).b());
                    na[i] = adamicAdar(nbr, neg.get(i).a(), neg.get(i).b());
                }
                mine[k] = auc(ps, ns);
                theirs[k] = auc(pa, na);
            }
            cv[0] = Arrays.stream(mine).average().orElse(Double.NaN);
            cv[1] = std(mine);
            cv[2] = Arrays.stream(theirs).average().orElse(Double.NaN);
            cv[3] = std(theirs);
        }
        final List<Double> curve = new ArrayList<>();
        final int[][] nbr = neighbors(n, pos);
        final Model m = train(feat.x(), nbr, pos, known, epochs, SEED, curve);
        final double[][] z = forward(m, feat.x(), nbr).z;
        return new Mind(ids, z, m.t[m.oc], feat.x(), nbr, Arrays.copyOfRange(m.t, m.ou, m.ou + PAIR), feat.words(), cv, folds, curve,
            pos.size(), Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
    }

    private static double std(double[] v) {
        final double mean = Arrays.stream(v).average().orElse(0);
        double s = 0;
        for (double x : v) {
            s += (x - mean) * (x - mean);
        }
        return v.length > 1 ? Math.sqrt(s / (v.length - 1)) : 0;
    }

    /**
     * The hand-written gradient held to finite differences on a small network: the largest relative error over the
     * parameters checked. What says the mind learns what its loss says.
     */
    public static double gradientCheck() {
        final int n = 7;
        final Random r = new Random(5);
        final int width = F_API + API;
        final double[][] x = new double[n][width];
        for (double[] row : x) {
            for (int j = 0; j < row.length; j++) {
                row[j] = r.nextGaussian();
            }
        }
        final List<Pair> pairs = List.of(new Pair(0, 1, 1, 1), new Pair(1, 2, 1, 1), new Pair(2, 3, 1, 0.6), new Pair(4, 5, 1, 1),
            new Pair(0, 4, 0, 1.0 / 3), new Pair(3, 6, 0, 1.0 / 3), new Pair(1, 5, 0, 1.0 / 3));
        final int[][] nbr = neighbors(n, pairs.subList(0, 4));
        final Model m = new Model(width, 11);
        for (int k = 0; k < m.t.length; k++) {
            m.t[k] += 0.05 * r.nextGaussian();
        }
        final double[] g = new double[m.t.length];
        lossAndGradient(m, x, nbr, pairs, g, 1e-3);
        double worst = 0;
        final double[] scratch = new double[m.t.length];
        for (int k = 0; k < m.t.length; k += Math.max(1, m.t.length / 400)) {
            final double keep = m.t[k];
            final double eps = 1e-5;
            m.t[k] = keep + eps;
            final double up = lossAndGradient(m, x, nbr, pairs, scratch, 1e-3);
            m.t[k] = keep - eps;
            final double down = lossAndGradient(m, x, nbr, pairs, scratch, 1e-3);
            m.t[k] = keep;
            final double numeric = (up - down) / (2 * eps);
            final double err = Math.abs(numeric - g[k]) / Math.max(1e-7, Math.abs(numeric) + Math.abs(g[k]));
            worst = Math.max(worst, err);
        }
        return worst;
    }

    // ------------------------------------------------------------------
    // Kept between sessions
    // ------------------------------------------------------------------

    public static Path file() {
        return Snn.folder().resolve("mind.json");
    }

    public static void save(Mind m, Map<String, Double> stdp) throws IOException {
        final StringBuilder s = new StringBuilder("{\n \"format\": \"sphere-snn-mind\",\n \"version\": 1,\n");
        s.append(" \"made\": ").append(SnnScience.q(m.made)).append(",\n");
        s.append(String.format(Locale.ROOT, " \"bias\": %.17g,%n \"joined\": %d,%n \"folds\": %d,%n", m.bias, m.joined, m.folds));
        s.append(" \"pair\": [");
        for (int k = 0; k < m.u.length; k++) {
            s.append(k == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%.17g", m.u[k]));
        }
        s.append("],\n");
        s.append(String.format(Locale.ROOT, " \"auc\": %s, \"aucStd\": %s, \"heuristic\": %s, \"heuristicStd\": %s,%n",
            num(m.auc), num(m.aucStd), num(m.heuristic), num(m.heuristicStd)));
        s.append(" \"neurons\": {");
        for (int i = 0; i < m.ids.size(); i++) {
            s.append(i == 0 ? "\n" : ",\n").append("  ").append(SnnScience.q(m.ids.get(i))).append(": {\"state\": [");
            for (int k = 0; k < m.states[i].length; k++) {
                s.append(k == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%.9g", m.states[i][k]));
            }
            s.append("], \"x\": [");
            for (int k = 0; k < m.x[i].length; k++) {
                s.append(k == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%.6g", m.x[i][k]));
            }
            s.append("], \"next\": [");
            for (int k = 0; k < m.nbr[i].length; k++) {
                s.append(k == 0 ? "" : ", ").append(m.nbr[i][k]);
            }
            s.append("], \"words\": [");
            final List<String> w = m.words.getOrDefault(m.ids.get(i), List.of());
            for (int k = 0; k < w.size(); k++) {
                s.append(k == 0 ? "" : ", ").append(SnnScience.q(w.get(k)));
            }
            s.append("]}");
        }
        s.append("\n },\n \"stdp\": {");
        int k = 0;
        for (Map.Entry<String, Double> e : new TreeMap<>(stdp).entrySet()) {
            s.append(k++ == 0 ? "\n" : ",\n").append("  ").append(SnnScience.q(e.getKey())).append(": ")
                .append(String.format(Locale.ROOT, "%.6f", e.getValue()));
        }
        s.append("\n }\n}\n");
        Files.createDirectories(file().getParent());
        Files.writeString(file(), s.toString(), StandardCharsets.UTF_8);
    }

    private static String num(double v) {
        return Double.isNaN(v) ? "null" : String.format(Locale.ROOT, "%.6f", v);
    }

    /** The mind the network dreamed last, or null. */
    public static Mind load() {
        final Object o = SnnBrain.parseFile(file());
        if (o == null || !"sphere-snn-mind".equals(Json.text(o, "format", ""))) {
            return null;
        }
        if (!(Json.get(o, "neurons") instanceof Map<?, ?> ns) || ns.isEmpty()) {
            return null;
        }
        final List<String> ids = new ArrayList<>();
        final List<double[]> states = new ArrayList<>();
        final List<double[]> rows = new ArrayList<>();
        final List<int[]> next = new ArrayList<>();
        final Map<String, List<String>> words = new HashMap<>();
        for (Map.Entry<?, ?> e : ns.entrySet()) {
            ids.add(String.valueOf(e.getKey()));
            states.add(numbers(Json.list(e.getValue(), "state")));
            rows.add(numbers(Json.list(e.getValue(), "x")));
            next.add(Arrays.stream(numbers(Json.list(e.getValue(), "next"))).mapToInt(d -> (int) d).toArray());
            words.put(String.valueOf(e.getKey()), Json.list(e.getValue(), "words").stream().map(String::valueOf).toList());
        }
        final double[] u = numbers(Json.list(o, "pair"));
        final double[] cv = {SnnBrain.num(o, "auc", Double.NaN), SnnBrain.num(o, "aucStd", Double.NaN),
            SnnBrain.num(o, "heuristic", Double.NaN), SnnBrain.num(o, "heuristicStd", Double.NaN)};
        final boolean complete = u.length == PAIR && rows.stream().allMatch(r -> r.length > 0);
        return new Mind(ids, states.toArray(double[][]::new), SnnBrain.num(o, "bias", 0), complete ? rows.toArray(double[][]::new) : null,
            complete ? next.toArray(int[][]::new) : null, complete ? u : null, words, cv,
            (int) SnnBrain.num(o, "folds", 0), List.of(), (int) SnnBrain.num(o, "joined", 0), Json.text(o, "made", ""));
    }

    private static double[] numbers(List<Object> l) {
        final double[] v = new double[l.size()];
        for (int k = 0; k < v.length; k++) {
            v[k] = l.get(k) instanceof Number x ? x.doubleValue() : 0;
        }
        return v;
    }

    /** The directed weights the network's replays of programs taught it (from 'a>b'), or none. */
    public static Map<String, Double> loadStdp() {
        final Object o = SnnBrain.parseFile(file());
        final Map<String, Double> out = new HashMap<>();
        if (Json.get(o, "stdp") instanceof Map<?, ?> m) {
            m.forEach((k, v) -> {
                if (v instanceof Number x) {
                    out.put(String.valueOf(k), x.doubleValue());
                }
            });
        }
        return out;
    }

    /** The mind dreamed last when it knows every neuron of the network now; else one learned at once (no folds). */
    public static Mind current(SnnBrain.Net net) {
        final Mind saved = load();
        if (saved != null && net.nodes.stream().allMatch(saved::knows)) {
            return saved;
        }
        return learn(net, 0, 250);
    }

    /** A line of eight levels for a curve: how the loss came down. */
    public static String sparkline(List<Double> v, int width) {
        if (v.isEmpty()) {
            return "";
        }
        final String bars = "▁▂▃▄▅▆▇█";
        final double lo = v.stream().min(Comparator.naturalOrder()).get();
        final double hi = v.stream().max(Comparator.naturalOrder()).get();
        final StringBuilder s = new StringBuilder();
        for (int c = 0; c < width; c++) {
            final double x = v.get((int) ((long) c * (v.size() - 1) / Math.max(1, width - 1)));
            s.append(bars.charAt(hi == lo ? 0 : (int) Math.round(7 * (x - lo) / (hi - lo))));
        }
        return s.toString();
    }
}
