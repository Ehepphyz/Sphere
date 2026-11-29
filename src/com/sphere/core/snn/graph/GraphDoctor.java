package com.sphere.core.snn.graph;

import com.sphere.core.snn.graph.GraphCatalog.Kind;
import com.sphere.core.snn.graph.GraphCatalog.PortInfo;
import com.sphere.core.snn.graph.GraphModel.Cell;
import com.sphere.core.snn.graph.GraphModel.Wire;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What is wrong with a graph, seen as it is drawn and not when it runs: an input nothing feeds, a decision without its
 * 'if', a branch without its condition, a loop of arrows, a cell two arrows of control reach, a cell the language of
 * the program cannot reach, a histogram most values miss. Each with the fix the network would make, made in one click.
 * And what the graph does, written out as the methods section of a paper would say it.
 */
final class GraphDoctor {

    private GraphDoctor() {
    }

    /** A problem: the cell it is on (or none), how bad (error, warning, info), in words, and the fix (or none). */
    record Problem(String cell, String severity, String text, String fix, Runnable apply) {
    }

    static List<Problem> examine(GraphModel g, GraphCatalog catalog, GraphPlanner planner, String language,
                                 java.util.function.Function<Cell, String> reach) {
        final List<Problem> out = new ArrayList<>();
        final Map<String, Cell> byId = new LinkedHashMap<>();
        for (Cell c : g.cells) {
            byId.put(c.id, c);
        }
        // inputs nothing feeds
        for (Cell c : g.cells) {
            for (PortInfo p : planner.inputs(c)) {
                if (p.optional() || GraphPlanner.fed(g, c, p.name())) {
                    continue;
                }
                final String[] best = feeder(g, planner, c, p);
                final Cell giver = best == null ? null : g.cell(GraphModel.cellOf(best[0]));
                out.add(new Problem(c.id, "error", c.title + ": nothing feeds its input '" + p.name() + "' (" + p.type() + ")",
                    best == null ? null : "Feed it from " + (giver == null ? best[0] : giver.title + "." + GraphModel.portOf(best[0]))
                        + (best[1].equals("foreach") ? ", each element" : ""),
                    best == null ? null : () -> g.wires.add(GraphPlanner.wire(best[0], c.id + "." + p.name(), best[1]))));
            }
        }
        // decisions and their branches
        for (Cell d : g.cells) {
            final Kind k = catalog.kind(d.kind);
            if (k == null || !"decision".equals(k.role())) {
                continue;
            }
            final List<Wire> ifs = new ArrayList<>();
            final List<Wire> elses = new ArrayList<>();
            for (Wire w : g.wires) {
                if (w.fromCell().equals(d.id) && "if".equals(w.function)) {
                    ifs.add(w);
                }
                if (w.fromCell().equals(d.id) && "else".equals(w.function)) {
                    elses.add(w);
                }
            }
            final Set<String> conditions = new LinkedHashSet<>();
            for (Wire w : ifs) {
                conditions.add(w.condition == null ? "" : w.condition.trim());
            }
            if (ifs.isEmpty()) {
                out.add(new Problem(d.id, "error", d.title + ": a decision needs one yellow 'if' arrow, from its handle to the cell it gates",
                    null, null));
            } else if (conditions.size() > 1) {
                out.add(new Problem(d.id, "error", d.title + ": " + conditions.size() + " different 'if' conditions; a decision has one 'if', the "
                    + "others are 'else if'", "Make the others 'else if'", () -> {
                        final String first = ifs.get(0).condition == null ? "" : ifs.get(0).condition.trim();
                        for (Wire w : ifs) {
                            if (!first.equals(w.condition == null ? "" : w.condition.trim())) {
                                w.function = "elif";
                            }
                        }
                    }));
            }
            if (elses.size() > 1) {
                out.add(new Problem(d.id, "error", d.title + ": " + elses.size() + " 'else' arrows to different cells, one only is taken",
                    null, null));
            }
        }
        for (Wire w : g.wires) {
            if (("if".equals(w.function) || "elif".equals(w.function)) && (w.condition == null || w.condition.isBlank())) {
                out.add(new Problem(w.fromCell(), "error", "the '" + w.function + "' arrow " + w.fromCell() + " → " + w.toCell()
                    + " has no condition", "Condition a > 0", () -> w.condition = "a > 0"));
            }
        }
        // loops of arrows
        final List<String> cycle = cycle(g, byId.keySet());
        if (!cycle.isEmpty()) {
            out.add(new Problem(cycle.get(0), "error", "the arrows make a loop: " + String.join(" → ", cycle)
                + "; a value cannot wait for itself (an orange 'for each' runs over a collection instead)", null, null));
        }
        // a cell two arrows of control reach
        final Map<String, Set<String>> control = new HashMap<>();
        for (Wire w : g.wires) {
            final String ctx = switch (w.function) {
                case "if", "elif", "else" -> "a branch of " + w.fromCell();
                case "foreach" -> "the loop over " + w.from;
                case "onerror" -> "the error handler of " + w.fromCell();
                default -> null;
            };
            if (ctx != null) {
                control.computeIfAbsent(w.toCell(), x -> new LinkedHashSet<>()).add(ctx);
            }
        }
        for (Map.Entry<String, Set<String>> e : control.entrySet()) {
            if (e.getValue().size() > 1 && byId.containsKey(e.getKey())) {
                out.add(new Problem(e.getKey(), "error", byId.get(e.getKey()).title + " is in " + String.join(" and in ", e.getValue())
                    + ": a cell lives in one of them", null, null));
            }
        }
        // what the language cannot reach
        for (Cell c : g.cells) {
            if (reach.apply(c).isEmpty()) {
                out.add(new Problem(c.id, "warning", c.title + " is not reached in " + languageTitle(language) + " on this machine", null, null));
            }
        }
        // cells joined to nothing
        if (g.cells.size() > 1) {
            for (Cell c : g.cells) {
                if (g.wiresOf(c).isEmpty() && !planner.outputs(c).isEmpty() && planner.inputs(c).stream().allMatch(PortInfo::optional)) {
                    out.add(new Problem(c.id, "warning", c.title + " gives its values to no cell", null, null));
                }
            }
        }
        // histograms, against what flowed into them in the last run
        final Set<String> probed = new LinkedHashSet<>();
        for (Cell c : g.cells) {
            if (!"root.hist1d".equals(c.kind)) {
                continue;
            }
            for (Wire w : g.wires) {
                if ("data".equals(w.function) && w.toCell().equals(c.id) && "value".equals(w.toPort()) && g.probe(w) != null) {
                    final Problem p = range(c, g.probe(w));
                    probed.add(c.id);
                    if (p != null) {
                        out.add(p);
                    }
                }
            }
        }
        // results the last run filled badly (when no probe says what flowed in)
        for (Cell c : g.cells) {
            if (probed.contains(c.id)) {
                continue;
            }
            if (c.result != null && "hist".equals(String.valueOf(c.result.get("kind"))) && c.result.get("bins") instanceof List<?> bins
                && bins.size() >= 3) {
                final double under = GraphPlanner.num(bins.get(0));
                final double over = GraphPlanner.num(bins.get(bins.size() - 1));
                double inside = 0;
                for (int i = 1; i < bins.size() - 1; i++) {
                    inside += GraphPlanner.num(bins.get(i));
                }
                final double all = under + over + inside;
                if (all > 0 && (under + over) / all > 0.1) {
                    final double lo = GraphPlanner.num(c.params.get("xmin"));
                    final double hi = GraphPlanner.num(c.params.get("xmax"));
                    final double width = hi - lo;
                    final double newLo = under / all > 0.05 ? lo - width : lo;
                    final double newHi = over / all > 0.05 ? hi + width : hi;
                    out.add(new Problem(c.id, "warning", c.title + ": " + Math.round(100 * (under + over) / all) + " % of the values fell outside ["
                        + GraphPlanner.trim(lo) + ", " + GraphPlanner.trim(hi) + "] (" + (long) under + " below, " + (long) over + " above)",
                        "Range [" + GraphPlanner.trim(newLo) + ", " + GraphPlanner.trim(newHi) + "]", () -> {
                            c.params.put("xmin", newLo);
                            c.params.put("xmax", newHi);
                        }));
                }
            }
        }
        return out;
    }

    /**
     * A histogram's range and bins from what flowed into it: a warning when values fell outside its range, a
     * suggestion when they fill only a small part of it. The range holds 99 % of the values with a margin, rounded to a
     * round step (and centered on zero for a quantity centered there); whole numbers get a bin each, the others
     * Freedman–Diaconis bins, 2 IQR / n^(1/3) wide.
     */
    private static Problem range(Cell c, Map<String, Object> p) {
        final double n = GraphPlanner.num(p.get("count"));
        if (n < 5) {
            return null;
        }
        final double xmin = GraphPlanner.num(c.params.get("xmin"));
        final double xmax = GraphPlanner.num(c.params.get("xmax"));
        final double bins = GraphPlanner.num(c.params.get("bins"));
        final double min = GraphPlanner.num(p.get("min"));
        final double max = GraphPlanner.num(p.get("max"));
        final double q005 = GraphPlanner.num(p.get("q005"));
        final double q995 = GraphPlanner.num(p.get("q995"));
        final double iqr = GraphPlanner.num(p.get("q75")) - GraphPlanner.num(p.get("q25"));
        final boolean lost = min < xmin || max > xmax;
        final boolean wide = !lost && (q995 - q005) < 0.35 * (xmax - xmin);
        if (!lost && !wide) {
            return null;
        }
        double lo;
        double hi;
        long nb;
        if (Boolean.TRUE.equals(p.get("integers")) && q995 - q005 <= 200) {
            lo = Math.floor(q005) - 0.5;
            hi = Math.ceil(q995) + 0.5;
            nb = Math.round(hi - lo);
        } else {
            final double span = Math.max(q995 - q005, 1e-12);
            final double step = nice(span / 10);
            lo = Math.floor((q005 - 0.05 * span) / step) * step;
            hi = Math.ceil((q995 + 0.05 * span) / step) * step;
            if (min >= 0 && lo < 0) {
                lo = 0;
            }
            // a quantity centered on zero (an eta, a phi, a rapidity) keeps a range centered on zero
            if (lo < 0 && hi > 0 && Math.abs(GraphPlanner.num(p.get("mean"))) < 0.25 * GraphPlanner.num(p.get("rms"))) {
                hi = Math.max(-lo, hi);
                lo = -hi;
            }
            final double width = 2 * iqr / Math.cbrt(n);
            nb = width > 0 ? Math.max(10, Math.min(100, Math.round((hi - lo) / width))) : 20;
        }
        if (lo == xmin && hi == xmax && nb == Math.round(bins)) {
            return null;
        }
        final double fLo = lo;
        final double fHi = hi;
        final long fNb = nb;
        final String values = GraphPlanner.trim(round(min)) + " to " + GraphPlanner.trim(round(max));
        final String text = lost
            ? c.title + ": its values ran from " + values + ", beyond its range [" + GraphPlanner.trim(xmin) + ", " + GraphPlanner.trim(xmax) + "]"
            : c.title + ": 99 % of its values lie in [" + GraphPlanner.trim(round(q005)) + ", " + GraphPlanner.trim(round(q995))
            + "], a small part of its range [" + GraphPlanner.trim(xmin) + ", " + GraphPlanner.trim(xmax) + "]";
        return new Problem(c.id, lost ? "warning" : "info", text, "Range [" + GraphPlanner.trim(round(lo)) + ", " + GraphPlanner.trim(round(hi))
            + "] in " + nb + " bins", () -> {
                c.params.put("xmin", round(fLo));
                c.params.put("xmax", round(fHi));
                c.params.put("bins", fNb);
            });
    }

    /** A round step near a value: 1, 2 or 5 times a power of ten. */
    private static double nice(double x) {
        final double p = Math.pow(10, Math.floor(Math.log10(x)));
        final double f = x / p;
        return (f < 1.5 ? 1 : f < 3.5 ? 2 : f < 7.5 ? 5 : 10) * p;
    }

    /** A value with no more digits than it needs (the floating-point dust of a step taken away). */
    private static double round(double v) {
        return v == 0 || !Double.isFinite(v) ? v : Double.parseDouble(String.format(java.util.Locale.ROOT, "%.6g", v));
    }

    /** The output that should feed an input: the nearest fitting one upstream that makes no loop. */
    private static String[] feeder(GraphModel g, GraphPlanner planner, Cell c, PortInfo p) {
        final Set<String> downstream = reachable(g, c.id);
        String[] best = null;
        double bestScore = -1e9;
        for (Cell o : g.cells) {
            if (o == c || downstream.contains(o.id)) {
                continue;
            }
            for (PortInfo out : planner.outputs(o)) {
                final String fn = planner.how(p.type(), out.type());
                if (fn == null) {
                    continue;
                }
                double score = ("data".equals(fn) ? 2 : 1) + (out.type().equals(p.type()) ? 1 : 0) - Math.hypot(o.x - c.x, o.y - c.y) / 400
                    + (o.x <= c.x ? 1 : 0);
                if (score > bestScore) {
                    bestScore = score;
                    best = new String[]{o.id + "." + out.name(), fn};
                }
            }
        }
        return best;
    }

    /** The cells an arrow leads to from this one, at any distance. */
    static Set<String> reachable(GraphModel g, String from) {
        final Set<String> seen = new LinkedHashSet<>();
        final Deque<String> todo = new ArrayDeque<>(List.of(from));
        while (!todo.isEmpty()) {
            final String a = todo.poll();
            for (Wire w : g.wires) {
                if (w.fromCell().equals(a) && seen.add(w.toCell())) {
                    todo.add(w.toCell());
                }
            }
        }
        return seen;
    }

    /** A loop of arrows, as the cells it goes through (empty when there is none). */
    private static List<String> cycle(GraphModel g, Set<String> ids) {
        final Map<String, Integer> state = new HashMap<>();
        final Deque<String> path = new ArrayDeque<>();
        for (String id : ids) {
            final List<String> found = visit(g, id, state, path);
            if (!found.isEmpty()) {
                return found;
            }
        }
        return List.of();
    }

    private static List<String> visit(GraphModel g, String id, Map<String, Integer> state, Deque<String> path) {
        final Integer s = state.get(id);
        if (s != null && s == 2) {
            return List.of();
        }
        if (s != null && s == 1) {
            final List<String> loop = new ArrayList<>();
            boolean in = false;
            for (java.util.Iterator<String> it = path.descendingIterator(); it.hasNext(); ) {
                final String x = it.next();
                in |= x.equals(id);
                if (in) {
                    loop.add(x);
                }
            }
            loop.add(id);
            return loop;
        }
        state.put(id, 1);
        path.push(id);
        for (Wire w : g.wires) {
            if (w.fromCell().equals(id) && !w.toCell().equals(id)) {
                final List<String> found = visit(g, w.toCell(), state, path);
                if (!found.isEmpty()) {
                    return found;
                }
            }
        }
        path.pop();
        state.put(id, 2);
        return List.of();
    }

    static String languageTitle(String l) {
        return switch (l) {
            case "cpp" -> "C++";
            case "python" -> "Python";
            default -> "Julia";
        };
    }

    // ==================================================================================================================
    // What the graph does, in words
    // ==================================================================================================================

    static String explain(GraphModel g, GraphCatalog catalog, GraphPlanner planner) {
        if (g.cells.isEmpty()) {
            return "The graph is empty.";
        }
        final List<Cell> order = order(g);
        final StringBuilder s = new StringBuilder();
        s.append("The graph '").append(g.name).append("' runs ").append(g.events).append(" events (seed ").append(g.seed).append(").\n\n");
        int n = 1;
        for (Cell c : order) {
            final String line = sentence(g, c, catalog, planner);
            if (line != null && !line.isBlank()) {
                s.append(n++).append(". ").append(line).append('\n');
            }
        }
        return s.toString().trim();
    }

    private static List<Cell> order(GraphModel g) {
        final Map<String, Integer> missing = new LinkedHashMap<>();
        for (Cell c : g.cells) {
            missing.put(c.id, 0);
        }
        for (Wire w : g.wires) {
            if (missing.containsKey(w.toCell()) && missing.containsKey(w.fromCell()) && !w.toCell().equals(w.fromCell())) {
                missing.merge(w.toCell(), 1, Integer::sum);
            }
        }
        final List<Cell> out = new ArrayList<>();
        final Deque<String> ready = new ArrayDeque<>();
        for (Map.Entry<String, Integer> e : missing.entrySet()) {
            if (e.getValue() == 0) {
                ready.add(e.getKey());
            }
        }
        while (!ready.isEmpty()) {
            final Cell c = g.cell(ready.poll());
            out.add(c);
            for (Wire w : g.wires) {
                if (w.fromCell().equals(c.id) && missing.containsKey(w.toCell()) && !w.toCell().equals(c.id)
                    && missing.merge(w.toCell(), -1, Integer::sum) == 0) {
                    ready.add(w.toCell());
                }
            }
        }
        for (Cell c : g.cells) {
            if (!out.contains(c)) {
                out.add(c);
            }
        }
        return out;
    }

    /** What flows into an input, in words: "the pT of the leading jet", "the eta of each jet". */
    private static String source(GraphModel g, Cell c, String input, GraphPlanner planner) {
        for (Wire w : g.wires) {
            if (w.isData() && w.toCell().equals(c.id) && w.toPort().equals(input)) {
                return value(g, g.cell(w.fromCell()), w.fromPort(), "foreach".equals(w.function));
            }
        }
        return "nothing (its input " + input + " is not fed)";
    }

    private static String value(GraphModel g, Cell from, String port, boolean each) {
        if (from == null) {
            return "?";
        }
        final String of = upstreamObject(g, from);
        return switch (from.kind) {
            case "jets.leading" -> "the " + GraphPlanner.label(port) + " of the leading " + ("particles".equals(of) ? "particle" : "jet");
            case "element.kinematics" -> "the " + GraphPlanner.label(port) + " of each " + ("jets".equals(of) ? "jet" : "particle");
            case "collection.count" -> "the number of " + of;
            case "geant4.calorimeter" -> "fraction".equals(port) ? "the fraction of the energy deposited" : "the energy deposited";
            case "lhapdf.pdf" -> "pdf".equals(port) ? "the PDF set" : "alpha_s(mZ)";
            case "pythia8.generator", "source.gun", "particles.select" -> (each ? "each of " : "") + "the particles";
            case "fastjet.cluster" -> (each ? "each of " : "") + "the jets";
            default -> "'" + from.title + "'." + port;
        };
    }

    private static String upstreamObject(GraphModel g, Cell c) {
        for (Wire w : g.wires) {
            if (w.isData() && w.toCell().equals(c.id)) {
                final Cell f = g.cell(w.fromCell());
                if (f != null) {
                    return "fastjet.cluster".equals(f.kind) ? "jets" : "particles";
                }
            }
        }
        return "particles";
    }

    private static String sentence(GraphModel g, Cell c, GraphCatalog catalog, GraphPlanner planner) {
        final Map<String, Object> p = c.params;
        String text = switch (c.kind) {
            case "lhapdf.pdf" -> "The PDF set " + p.get("set") + " (member " + GraphPlanner.trim(GraphPlanner.num(p.get("member")))
                + ") is read from LHAPDF once, before the events.";
            case "pythia8.generator" -> "Pythia 8 generates " + g.events + " " + settings(String.valueOf(p.get("settings")))
                + (feeds(g, c, "pdf") ? ", with that PDF set" : "") + ".";
            case "source.gun" -> "A particle gun shoots, at each event, one " + species(GraphPlanner.num(p.get("pid"))) + " of "
                + GraphPlanner.trim(GraphPlanner.num(p.get("momentum"))) + " GeV" + (GraphPlanner.num(p.get("spread")) > 0
                ? " (spread " + GraphPlanner.trim(GraphPlanner.num(p.get("spread"))) + ")" : "") + ".";
            case "particles.select" -> "The " + (Boolean.TRUE.equals(p.get("charged")) ? "charged " : "") + "particles with pT > "
                + GraphPlanner.trim(GraphPlanner.num(p.get("ptmin"))) + " GeV and |eta| < " + GraphPlanner.trim(GraphPlanner.num(p.get("etamax")))
                + " are kept.";
            case "fastjet.cluster" -> "FastJet clusters " + source(g, c, "particles", planner) + " into " + algorithm(String.valueOf(p.get("algorithm")))
                + " jets of radius R = " + GraphPlanner.trim(GraphPlanner.num(p.get("R"))) + ", above " + GraphPlanner.trim(GraphPlanner.num(p.get("ptmin")))
                + " GeV, the hardest first.";
            case "jets.leading" -> "The leading " + ("particles".equals(upstreamObject(g, c)) ? "particle" : "jet") + " is taken, its pT and eta.";
            case "element.kinematics" -> "For each " + ("jets".equals(upstreamObject(g, c)) ? "jet" : "particle")
                + " (an orange loop), its pT, eta, phi, mass and energy are read.";
            case "collection.count" -> "The " + upstreamObject(g, c) + " of each event are counted.";
            case "geant4.calorimeter" -> "Geant4 (" + p.get("physics") + ") simulates them in a calorimeter of "
                + String.valueOf(p.get("material")).replace("G4_", "") + ", " + GraphPlanner.trim(GraphPlanner.num(p.get("depth"))) + " cm deep and "
                + GraphPlanner.trim(GraphPlanner.num(p.get("radius"))) + " cm in radius (production cut " + GraphPlanner.trim(GraphPlanner.num(p.get("cut")))
                + " mm), and measures the energy deposited and its fraction" + (handled(g, c) ? "; an event it fails on is skipped" : "") + ".";
            case "flow.decision" -> decision(g, c, planner);
            case "flow.skip" -> null;
            case "root.hist1d" -> "A histogram '" + p.get("title") + "' (" + GraphPlanner.trim(GraphPlanner.num(p.get("bins"))) + " bins in ["
                + GraphPlanner.trim(GraphPlanner.num(p.get("xmin"))) + ", " + GraphPlanner.trim(GraphPlanner.num(p.get("xmax"))) + "]) is filled with "
                + source(g, c, "value", planner) + gate(g, c) + ".";
            case "stats" -> "The count, mean, RMS, minimum and maximum of " + source(g, c, "value", planner) + " are gathered" + gate(g, c) + ".";
            case "print" -> "Over the first " + GraphPlanner.trim(GraphPlanner.num(p.get("first"))) + " events, " + source(g, c, "value", planner)
                + " is printed" + gate(g, c) + ".";
            case "hepmc3.writer" -> "The events are written to " + p.get("file") + " (HepMC3)" + gate(g, c) + ".";
            case "root.tree" -> "The tree '" + p.get("tree") + "' of " + p.get("file") + " receives " + p.get("names") + gate(g, c) + ".";
            case "lhapdf.xfx" -> "x f(x, Q) of the parton " + GraphPlanner.trim(GraphPlanner.num(p.get("parton"))) + " is read from the PDF set.";
            case "param" -> "A parameter '" + c.title + "' = " + p.get("value") + ".";
            case "flow.expr" -> "'" + c.title + "' computes " + p.get("expression") + ".";
            default -> {
                final Kind k = catalog.kind(c.kind);
                yield k != null && k.custom() ? "'" + c.title + "' is code of one's own (" + String.join(", ", langs(c)) + ")" + gate(g, c) + "."
                    : "'" + c.title + "' (" + c.kind + ").";
            }
        };
        return text;
    }

    private static boolean feeds(GraphModel g, Cell c, String input) {
        return GraphPlanner.fed(g, c, input);
    }

    private static boolean handled(GraphModel g, Cell c) {
        for (Wire w : g.wires) {
            if (w.fromCell().equals(c.id) && "onerror".equals(w.function)) {
                return true;
            }
        }
        return false;
    }

    private static String gate(GraphModel g, Cell c) {
        for (Wire w : g.wires) {
            if (w.toCell().equals(c.id) && ("if".equals(w.function) || "elif".equals(w.function) || "else".equals(w.function))) {
                final Cell d = g.cell(w.fromCell());
                return "else".equals(w.function) ? ", when no condition of '" + (d == null ? w.fromCell() : d.title) + "' holds"
                    : ", only when " + readable(g, d, w.condition);
            }
        }
        return "";
    }

    private static String decision(GraphModel g, Cell d, GraphPlanner planner) {
        final List<String> parts = new ArrayList<>();
        for (Wire w : g.wires) {
            if (w.fromCell().equals(d.id) && List.of("if", "elif", "else").contains(w.function)) {
                final Cell t = g.cell(w.toCell());
                parts.add(("else".equals(w.function) ? "otherwise" : ("if".equals(w.function) ? "if " : "else if ") + readable(g, d, w.condition))
                    + ", '" + (t == null ? w.toCell() : t.title) + "'");
            }
        }
        return "A decision on each event: " + (parts.isEmpty() ? "no branch yet" : String.join("; ", parts)) + ".";
    }

    /** A condition with its letters replaced by what feeds them: "a > 200" → "the pT of the leading jet > 200". */
    private static String readable(GraphModel g, Cell d, String condition) {
        if (d == null || condition == null) {
            return String.valueOf(condition);
        }
        String out = condition;
        for (String v : List.of("a", "b", "c", "d")) {
            if (GraphPlanner.fed(g, d, v)) {
                for (Wire w : g.wires) {
                    if (w.isData() && w.toCell().equals(d.id) && w.toPort().equals(v)) {
                        out = out.replaceAll("\\b" + v + "\\b", value(g, g.cell(w.fromCell()), w.fromPort(), false).replace("$", "\\$"));
                    }
                }
            }
        }
        return out.replace("&&", "and").replace("||", "or");
    }

    private static List<String> langs(Cell c) {
        final List<String> l = new ArrayList<>();
        for (String lang : GraphModel.LANGUAGES) {
            if (!c.code(lang, "event").isBlank() || !c.code(lang, "setup").isBlank()) {
                l.add(languageTitle(lang));
            }
        }
        return l;
    }

    private static String algorithm(String a) {
        return switch (a) {
            case "kt" -> "kt";
            case "cambridge" -> "Cambridge/Aachen";
            default -> "anti-kt";
        };
    }

    private static String species(double pid) {
        return switch ((int) pid) {
            case 11 -> "electron";
            case -11 -> "positron";
            case 13 -> "muon";
            case -13 -> "antimuon";
            case 211 -> "positive pion";
            case -211 -> "negative pion";
            case 111 -> "neutral pion";
            case 22 -> "photon";
            case 2112 -> "neutron";
            case 2212 -> "proton";
            case 321 -> "kaon";
            default -> "particle of PDG code " + (int) pid;
        };
    }

    /** Pythia's settings, read: "13 TeV collisions of hard QCD above pTHat = 100 GeV". */
    static String settings(String s) {
        double ecm = 13000;
        double pthat = -1;
        final List<String> what = new ArrayList<>();
        for (String line : s.split("\\n")) {
            final String l = line.trim().toLowerCase(Locale.ROOT);
            if (l.startsWith("beams:ecm")) {
                try {
                    ecm = Double.parseDouble(l.substring(l.indexOf('=') + 1).trim().replaceAll("\\.$", ""));
                } catch (NumberFormatException e) {
                    // left at 13 TeV
                }
            } else if (l.startsWith("phasespace:pthatmin")) {
                try {
                    pthat = Double.parseDouble(l.substring(l.indexOf('=') + 1).trim().replaceAll("\\.$", ""));
                } catch (NumberFormatException e) {
                    // none
                }
            } else if (l.startsWith("hardqcd")) {
                what.add("hard QCD");
            } else if (l.startsWith("softqcd")) {
                what.add("minimum-bias (inelastic)");
            } else if (l.startsWith("top:")) {
                if (!what.contains("top-quark pair")) {
                    what.add("top-quark pair");
                }
            } else if (l.contains("ffbar2gmz")) {
                what.add("Z/gamma*");
            } else if (l.contains("ffbar2w")) {
                what.add("W boson");
            } else if (l.startsWith("higgs")) {
                what.add("Higgs boson");
            }
        }
        return "proton-proton collisions at " + GraphPlanner.trim(ecm / 1000) + " TeV" + (what.isEmpty() ? "" : ", " + String.join(" and ", what)
            + " events") + (pthat > 0 ? " above pTHat = " + GraphPlanner.trim(pthat) + " GeV" : "");
    }

    /** Is a cell marked by any problem, and how badly (for its badge on the canvas): "error", "warning" or null. */
    static Map<String, String> marks(List<Problem> problems) {
        final Map<String, String> m = new HashMap<>();
        for (Problem p : problems) {
            if (p.cell() != null && !"info".equals(p.severity())) {
                m.merge(p.cell(), p.severity(), (a, b) -> "error".equals(a) || "error".equals(b) ? "error" : "warning");
            }
        }
        return m;
    }
}
