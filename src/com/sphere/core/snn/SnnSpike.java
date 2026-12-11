package com.sphere.core.snn;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The Sphere Neural Network spiking: every neuron of the network a leaky integrate-and-fire neuron, every synapse a
 * weighted, delayed connection, so that the network thinks in spikes.
 *
 * <ul>
 *   <li><b>Weights.</b> A synapse of the catalog carries data one way (both for '&lt;&gt;'); what the network learned
 *       from the programs it ran (Hebb) strengthens it; what it learned by replaying your programs and graphs in order
 *       (spike-timing-dependent plasticity: a module used before another strengthens the way from the first to the
 *       second and weakens the way back) gives it its direction; and two neurons the mind ({@link SnnMind}) finds
 *       alike are joined by a weak associative weight, so that a thought can reach a neuron no synapse reaches.</li>
 *   <li><b>Dynamics.</b> The membrane leaks (tau = 4 steps), integrates what arrives one step after a spike, fires at
 *       threshold, is reset and stays silent two steps; a global inhibition proportional to the last step's spikes keeps
 *       the activity sparse (a soft winner-take-all). The neurons asked about are driven in bursts, a rhythm of six
 *       steps. Nothing is random: the same network always thinks the same.</li>
 *   <li><b>Reading a thought.</b> The order of the first spikes is the order data meets the modules; every spike is
 *       traced back to the spike one step before that drove it most, so the way the thought went is known; and a
 *       neuron first driven by the waves of two different stimuli is where those thoughts meet -- the module that joins
 *       them.</li>
 * </ul>
 */
public final class SnnSpike {

    private SnnSpike() {
    }

    static final double TAU = 4.0;
    static final double THRESHOLD = 1.0;
    static final int REFRACTORY = 1;
    static final double INHIBITION = 0.03;
    /** Each spike raises a neuron's threshold by ADAPT, which decays back with TAU_ADAPT: a neuron tires, loops die out. */
    static final double ADAPT = 0.45;
    static final double TAU_ADAPT = 10.0;
    static final double DRIVE = 1.5;
    /** The neurons asked about fire a burst of BURST spikes every RHYTHM steps. */
    static final int BURST = 4;
    static final int RHYTHM = 10;
    /** A synapse of the catalog before anything is learned: alone, it passes half a burst on. */
    static final double FORWARD = 0.72;
    static final double BOTH_WAYS = 0.65;
    /** The way back along a synapse: alone it fires nothing; with the wave coming forward, it makes the two meet. */
    static final double FEEDBACK = 0.4;

    /** A thought: the neurons stimulated, every spike, the first spike of each neuron, the way each one was reached. */
    public record Thought(List<String> stimuli, List<String> neurons, boolean[][] spikes, Map<String, Integer> first,
                          Map<String, String> cause, Map<String, Set<String>> origin, List<String> meeting, int steps) {

        /** The neurons that fired, in the order they first fired. */
        public List<String> order() {
            final List<String> out = new ArrayList<>(first.keySet());
            out.sort(Comparator.comparingInt((String n) -> first.get(n)).thenComparing(n -> n));
            return out;
        }

        public int count(String n) {
            final int i = neurons.indexOf(n);
            int c = 0;
            for (boolean[] t : spikes) {
                c += i >= 0 && t[i] ? 1 : 0;
            }
            return c;
        }

        /** The way the thought went to a neuron: the chain of first causes back to a stimulus. */
        public List<String> chain(String n) {
            final List<String> out = new ArrayList<>(List.of(n));
            String at = n;
            for (int guard = 0; guard < neurons.size() && cause.containsKey(at); guard++) {
                at = cause.get(at);
                if (out.contains(at)) {
                    break;
                }
                out.add(0, at);
            }
            return out;
        }
    }

    /** The directed weight of every pair the thought can cross, from the catalog, memory, replays and the mind. */
    public static Map<String, Map<String, Double>> weights(SnnBrain.Net net, SnnMind.Mind mind, Map<String, Double> stdp) {
        final Map<String, Map<String, Double>> w = new HashMap<>();
        for (SnnBrain.Synapse s : net.synapses) {
            for (String[] way : s.both() ? new String[][] {{s.from(), s.to()}, {s.to(), s.from()}} : new String[][] {{s.from(), s.to()}}) {
                final double base = (s.both() ? BOTH_WAYS : FORWARD) + 0.6 * net.hebb(way[0], way[1]);
                w.computeIfAbsent(way[0], k -> new HashMap<>()).merge(way[1], base, Math::max);
            }
        }
        for (SnnBrain.Synapse s : net.synapses) {              // feedback: the way back, weaker
            if (!s.both()) {
                w.computeIfAbsent(s.to(), k -> new HashMap<>()).merge(s.from(), FEEDBACK + 0.3 * net.hebb(s.from(), s.to()), Math::max);
            }
        }
        for (Map.Entry<String, Double> e : stdp.entrySet()) {
            final String[] ab = e.getKey().split(">", 2);
            if (ab.length == 2 && !ab[0].equals(ab[1])) {
                w.computeIfAbsent(ab[0], k -> new HashMap<>()).merge(ab[1], 0.5 * e.getValue(), Double::sum);
            }
        }
        if (mind != null) {
            for (String a : mind.ids) {
                for (String b : mind.ids) {
                    if (a.compareTo(b) < 0 && net.between(a, b) == null) {
                        final double p = mind.affinity(a, b);
                        if (p >= 0.85) {
                            final double x = 0.3 * (p - 0.85) / 0.15;
                            w.computeIfAbsent(a, k -> new HashMap<>()).merge(b, x, Double::sum);
                            w.computeIfAbsent(b, k -> new HashMap<>()).merge(a, x, Double::sum);
                        }
                    }
                }
            }
        }
        w.values().forEach(m -> m.replaceAll((k, v) -> Math.max(0, Math.min(2, v))));
        return w;
    }

    /** The network thinks of some neurons for a number of steps. */
    public static Thought think(SnnBrain.Net net, SnnMind.Mind mind, Map<String, Double> stdp, List<String> stimuli, int steps) {
        final List<String> neurons = new ArrayList<>(net.nodes);
        final Map<String, Integer> at = new HashMap<>();
        for (int i = 0; i < neurons.size(); i++) {
            at.put(neurons.get(i), i);
        }
        final int n = neurons.size();
        final Map<String, Map<String, Double>> w = weights(net, mind, stdp);
        final double[][] in = new double[n][];             // who drives a neuron: weights from every neuron
        final int[][] from = new int[n][];
        final Map<Integer, List<double[]>> incoming = new HashMap<>();
        w.forEach((a, outs) -> outs.forEach((b, x) -> {
            if (at.containsKey(a) && at.containsKey(b) && x > 0) {
                incoming.computeIfAbsent(at.get(b), k -> new ArrayList<>()).add(new double[] {at.get(a), x});
            }
        }));
        for (int v = 0; v < n; v++) {
            final List<double[]> l = incoming.getOrDefault(v, List.of());
            from[v] = new int[l.size()];
            in[v] = new double[l.size()];
            for (int k = 0; k < l.size(); k++) {
                from[v][k] = (int) l.get(k)[0];
                in[v][k] = l.get(k)[1];
            }
        }
        final Set<Integer> driven = new LinkedHashSet<>();
        for (String s : stimuli) {
            if (at.containsKey(s)) {
                driven.add(at.get(s));
            }
        }
        final double leak = Math.exp(-1 / TAU);
        final double rest = Math.exp(-1 / TAU_ADAPT);
        final double[] tired = new double[n];
        final double[] v = new double[n];
        final int[] silent = new int[n];
        final boolean[][] spikes = new boolean[steps][n];
        final Map<String, Integer> first = new LinkedHashMap<>();
        final Map<String, String> cause = new HashMap<>();
        final Map<String, Set<String>> origin = new LinkedHashMap<>();
        for (int s : driven) {
            origin.put(neurons.get(s), new LinkedHashSet<>(List.of(neurons.get(s))));
        }
        final List<String> meetingAt = new ArrayList<>();
        int fired = 0;
        for (int t = 0; t < steps; t++) {
            final boolean burst = t % RHYTHM < BURST;
            final double inhibition = INHIBITION * fired;
            fired = 0;
            for (int x = 0; x < n; x++) {
                tired[x] *= rest;
                if (silent[x] > 0) {
                    silent[x]--;
                    v[x] *= leak;
                    continue;
                }
                double input = 0;
                int best = -1;
                double strongest = 0;
                if (t > 0) {
                    for (int k = 0; k < from[x].length; k++) {
                        if (spikes[t - 1][from[x][k]]) {
                            input += in[x][k];
                            if (in[x][k] > strongest) {
                                strongest = in[x][k];
                                best = from[x][k];
                            }
                        }
                    }
                }
                if (driven.contains(x) && burst) {
                    input += DRIVE;
                }
                v[x] = v[x] * leak + input - inhibition;
                if (v[x] >= THRESHOLD + tired[x]) {
                    spikes[t][x] = true;
                    fired++;
                    v[x] = 0;
                    silent[x] = REFRACTORY;
                    tired[x] += driven.contains(x) ? 0 : ADAPT;
                    final String name = neurons.get(x);
                    if (best >= 0 && t > 0) {                 // the stimuli whose waves reached it
                        final Set<String> o = origin.computeIfAbsent(name, k -> new LinkedHashSet<>());
                        for (int k = 0; k < from[x].length; k++) {
                            if (spikes[t - 1][from[x][k]]) {
                                o.addAll(origin.getOrDefault(neurons.get(from[x][k]), Set.of()));
                            }
                        }
                    }
                    if (!first.containsKey(name)) {
                        first.put(name, t);
                        if (best >= 0 && !driven.contains(x)) {
                            cause.put(name, neurons.get(best));
                        }
                        // where thoughts meet: a neuron whose very first spike two different stimuli's waves drove
                        if (!driven.contains(x) && origin.getOrDefault(name, Set.of()).size() >= 2) {
                            meetingAt.add(name);
                        }
                    }
                } else if (v[x] < -1) {
                    v[x] = -1;                                // inhibition cannot dig without limit
                }
            }
        }
        // where the thoughts meet: the first neurons the waves of two stimuli drove together (a step of grace, three at most)
        final List<String> meeting = new ArrayList<>();
        if (driven.size() >= 2 && !meetingAt.isEmpty()) {
            final int earliest = meetingAt.stream().mapToInt(first::get).min().getAsInt();
            for (String m : meetingAt) {
                if (first.get(m) <= earliest + 1 && meeting.size() < 3) {
                    meeting.add(m);
                }
            }
        }
        return new Thought(List.copyOf(stimuli), neurons, spikes, first, cause, origin, meeting, steps);
    }

    // ------------------------------------------------------------------
    // Spike-timing-dependent plasticity: replaying programs in order
    // ------------------------------------------------------------------

    /** What a replay taught: the directed weights, and how many programs and graphs it came from. */
    public record Replay(Map<String, Double> weights, int programs, int graphs, Map<String, Integer> seen) {
    }

    static final double A_PLUS = 1.0;
    static final double A_MINUS = 0.6;
    static final double TAU_LINES = 25.0;

    /**
     * Replays the user's programs and graphs: in a graph every wire from one module's cell to another's (through cells
     * of no module) is a spike of the first just before the second; in a program, the line where each module is first
     * used gives the order. Each pair potentiates the way forward (A+ e^(-gap/tau)) and depresses the way back (A-
     * e^(-gap/tau)); the sums are squashed into (-1, 1).
     */
    public static Replay replay(List<Path> files) {
        final Map<String, Double> sum = new TreeMap<>();
        final Map<String, Integer> seen = new TreeMap<>();
        int programs = 0;
        int graphs = 0;
        for (Path p : files) {
            try {
                if (p.getFileName().toString().endsWith(".snng")) {
                    final List<String[]> flows = SnnScience.flows(p);
                    if (!flows.isEmpty()) {
                        graphs++;
                    }
                    for (String[] f : flows) {
                        sum.merge(f[0] + ">" + f[1], A_PLUS, Double::sum);
                        sum.merge(f[1] + ">" + f[0], -A_MINUS, Double::sum);
                        seen.merge(f[0] + ">" + f[1], 1, Integer::sum);
                    }
                    continue;
                }
                final SnnScience.Reading r = SnnScience.read(p);
                final Map<String, Integer> use = SnnScience.usage(r);
                if (use.size() < 2) {
                    continue;
                }
                programs++;
                final List<Map.Entry<String, Integer>> order = new ArrayList<>(use.entrySet());
                for (Map.Entry<String, Integer> a : order) {
                    for (Map.Entry<String, Integer> b : order) {
                        final int gap = b.getValue() - a.getValue();
                        if (gap <= 0 || a.getKey().equals(b.getKey())) {
                            continue;
                        }
                        final double k = Math.exp(-gap / TAU_LINES);
                        sum.merge(a.getKey() + ">" + b.getKey(), A_PLUS * k, Double::sum);
                        sum.merge(b.getKey() + ">" + a.getKey(), -A_MINUS * k, Double::sum);
                        if (k > 0.2) {
                            seen.merge(a.getKey() + ">" + b.getKey(), 1, Integer::sum);
                        }
                    }
                }
            } catch (Exception e) {
                // a file that cannot be read teaches nothing
            }
        }
        final Map<String, Double> w = new TreeMap<>();
        sum.forEach((k, x) -> {
            if (Math.abs(x) > 1e-3) {
                w.put(k, Math.tanh(x));
            }
        });
        return new Replay(w, programs, graphs, seen);
    }
}
