package com.sphere.core.snn.feynman;

import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Style;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;
import com.sphere.core.snn.feynman.FeynSM.Particle;
import com.sphere.core.snn.feynman.FeynSM.Rule;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a diagram is, read as a physicist reads it, whether generated or drawn by hand: the process its free ends
 * make and the conservation laws it keeps; each vertex, found among the Standard Model's (its coupling given) or
 * not (and why not: the charge, the fermion number, the color...); the flow of fermion number along its arrows; its
 * loops (L = I − V + 1), a closed fermion loop's sign, Furry's theorem; and the order of its squared amplitude.
 */
public final class FeynCheck {

    private FeynCheck() {
    }

    /** A finding: "ok", "info", "warn" or "error", its words, and the vertex or line it is about (or null). */
    public record Item(String level, String text, String about) {
    }

    /** The reading of a diagram. */
    public record Report(List<Item> items, String process, String order, int loops, int vertices, int internal, int external,
                         int qcd, int qed, boolean complete) {
        public long errors() {
            return items.stream().filter(i -> "error".equals(i.level())).count();
        }

        public String topology() {
            return loops == 0 ? "tree" : loops == 1 ? "one loop" : loops + " loops";
        }

        public String summary() {
            return topology() + " · " + vertices + (vertices == 1 ? " vertex" : " vertices") + " · " + internal + " propagator"
                + (internal == 1 ? "" : "s") + " · " + external + " external" + (complete ? " · " + order : "");
        }
    }

    public static Report analyze(FeynDiagram d) {
        return analyze(d, FeynSM.Options.DEFAULT);
    }

    public static Report analyze(FeynDiagram d, FeynSM.Options options) {
        final FeynSM.Model model = FeynSM.model(options);
        final List<Item> items = new ArrayList<>();
        final Set<String> ends = new HashSet<>();
        for (Vertex v : d.vertices) {
            if (d.external(v)) {
                ends.add(v.id);
            }
        }
        final List<Vertex> inner = new ArrayList<>();
        for (Vertex v : d.vertices) {
            if (!ends.contains(v.id) && d.degree(v.id) > 0) {
                inner.add(v);
            }
        }
        int internal = 0;
        int external = 0;
        for (Line l : d.lines) {
            if (ends.contains(l.from) || ends.contains(l.to)) {
                external++;
            } else {
                internal++;
            }
        }
        for (Vertex v : d.vertices) {
            if (d.degree(v.id) == 0) {
                items.add(new Item("warn", "vertex " + v.id + " holds no line", v.id));
            }
        }
        // the topology: loops = I - V + C over the inner vertices
        final int components = components(d, ends);
        final int loops = Math.max(0, internal - inner.size() + components);
        if (components > 1) {
            items.add(new Item("warn", "the diagram falls into " + components + " pieces: a disconnected diagram (vacuum bubbles factor out)", null));
        }
        // the lines' particles
        boolean complete = true;
        for (Line l : d.lines) {
            if (l.particle.isBlank()) {
                complete = false;
                continue;
            }
            final Particle p = FeynSM.particle(l.particle);
            if (p == null) {
                items.add(new Item("info", "line " + l.id + ": '" + l.particle + "' is no particle of the Standard Model (a new one?)", l.id));
                complete = false;
                continue;
            }
            if (p.style() != l.style && !(p.style() == Style.FERMION && (l.style == Style.DOUBLE || l.style == Style.MAJORANA))
                && !(p.style() == Style.SCALAR && l.style == Style.CHARGED_SCALAR)) {
                items.add(new Item("info", "line " + l.id + " carries " + p.title() + " but is drawn as " + l.style.title.toLowerCase()
                    + " (the usual drawing is " + p.style().title.toLowerCase() + ")", l.id));
            }
            if (p.fermion() && l.style != Style.MAJORANA) {
                final int want = p.isAnti() ? -1 : 1;
                if (l.arrow != want) {
                    items.add(new Item("warn", "line " + l.id + ": " + p.title() + " going " + l.from + " → " + l.to + " has its arrow "
                        + (l.arrow == 0 ? "missing" : "the wrong way") + " (the arrow follows the fermion number: "
                        + (want > 0 ? "forwards" : "backwards") + ")", l.id));
                }
            }
        }
        // each vertex
        int qcd = 0;
        int qed = 0;
        final Map<String, Integer> kinds = new LinkedHashMap<>();
        for (Vertex v : inner) {
            final List<String> in = new ArrayList<>();
            boolean known = true;
            int arrowsIn = 0;
            int arrowsOut = 0;
            for (Line l : d.lines) {
                final boolean at = l.to.equals(v.id);
                final boolean from = l.from.equals(v.id);
                if (!at && !from) {
                    continue;
                }
                if (isFermionLine(l)) {
                    if (l.loop()) {
                        arrowsIn++;
                        arrowsOut++;
                    } else if (at) {
                        if (l.arrow > 0) {
                            arrowsIn++;
                        } else if (l.arrow < 0) {
                            arrowsOut++;
                        }
                    } else {
                        if (l.arrow > 0) {
                            arrowsOut++;
                        } else if (l.arrow < 0) {
                            arrowsIn++;
                        }
                    }
                }
                final Particle p = FeynSM.particle(l.particle);
                if (p == null) {
                    known = false;
                    continue;
                }
                if (l.loop()) {
                    in.add(p.name());
                    in.add(p.anti());
                } else {
                    in.add(at ? p.name() : p.anti());       // a particle leaving is its antiparticle coming in
                }
            }
            if (arrowsIn != arrowsOut && !"blob".equals(v.marker) && !"cross".equals(v.marker)) {
                items.add(new Item("warn", "vertex " + v.id + ": " + arrowsIn + " arrow" + (arrowsIn == 1 ? "" : "s") + " in, " + arrowsOut
                    + " out: the fermion number does not flow through it", v.id));
            }
            final int deg = d.degree(v.id);
            if ("blob".equals(v.marker)) {
                items.add(new Item("info", "vertex " + v.id + " is a blob: whatever happens inside (a form factor, a hadron, loops) is not drawn", v.id));
                continue;
            }
            if (deg > 4) {
                items.add(new Item("warn", "vertex " + v.id + " joins " + deg + " lines: no renormalizable theory has such a vertex (an effective one?)", v.id));
            }
            if (deg < 3 && !"cross".equals(v.marker)) {
                items.add(new Item("info", "vertex " + v.id + " joins " + deg + " line" + (deg == 1 ? "" : "s") + ": a two-point insertion "
                    + "(a mass or a counterterm) is usually marked with a cross", v.id));
                continue;
            }
            if ("cross".equals(v.marker)) {
                items.add(new Item("info", "vertex " + v.id + " is a cross: a counterterm, a mass insertion or an effective vertex", v.id));
                continue;
            }
            if (!known) {
                continue;
            }
            final Rule r = model.vertex(in);
            if (r != null) {
                qcd += r.qcd();
                qed += r.qed();
                kinds.merge(r.kind(), 1, Integer::sum);
                items.add(new Item("ok", "vertex " + v.id + " (" + r.text() + "): " + r.kind() + ", " + r.coupling(), v.id));
            } else {
                items.add(new Item("error", "vertex " + v.id + " (" + text(in) + ") is no vertex of the Standard Model: " + whyNot(in, options), v.id));
            }
        }
        // the process its free ends make
        final List<String> initial = new ArrayList<>();
        final List<String> fin = new ArrayList<>();
        boolean endsKnown = true;
        for (Line l : d.lines) {
            final Particle p = FeynSM.particle(l.particle);
            final boolean fromEnd = ends.contains(l.from);
            final boolean toEnd = ends.contains(l.to);
            if (!fromEnd && !toEnd) {
                continue;
            }
            if (p == null) {
                endsKnown = false;
                continue;
            }
            if (fromEnd && toEnd) {          // a line passing by (a spectator)
                initial.add(p.name());
                fin.add(p.name());
            } else if (fromEnd) {
                initial.add(p.name());
            } else {
                fin.add(p.name());
            }
        }
        String process = "";
        if (endsKnown && !initial.isEmpty() && !fin.isEmpty()) {
            process = String.join(" ", initial) + " > " + String.join(" ", fin);
            for (FeynSM.Finding f : FeynSM.check(initial, fin)) {
                items.add(new Item(f.error() ? "error" : "info", f.text(), null));
            }
        }
        // closed loops of fermions, of ghosts
        for (List<Line> cycle : cycles(d, ends)) {
            final boolean fermions = cycle.stream().allMatch(FeynCheck::isFermionLine);
            final boolean ghosts = cycle.stream().allMatch(l -> l.style == Style.GHOST);
            if (fermions) {
                final Set<String> on = new HashSet<>();
                for (Line l : cycle) {
                    on.add(l.from);
                    on.add(l.to);
                }
                int photons = 0;
                boolean onlyPhotons = true;
                for (Line l : d.lines) {
                    if (cycle.contains(l)) {
                        continue;
                    }
                    if (on.contains(l.from) || on.contains(l.to)) {
                        if ("a".equals(FeynSM.normalize(l.particle)) || l.style == Style.PHOTON && l.particle.isBlank()) {
                            photons++;
                        } else {
                            onlyPhotons = false;
                        }
                    }
                }
                items.add(new Item("info", "a closed fermion loop: a factor −1 and a trace over its Dirac matrices", null));
                if (onlyPhotons && photons % 2 == 1) {
                    items.add(new Item("info", "Furry's theorem: a fermion loop with an odd number (" + photons + ") of photons cancels "
                        + "against the same loop turning the other way", null));
                }
            } else if (ghosts) {
                items.add(new Item("info", "a closed ghost loop: a factor −1 (Faddeev–Popov ghosts are scalars that anticommute)", null));
            }
        }
        final StringBuilder order = new StringBuilder("|M|² ∝ ");
        if (qed == 0 && qcd == 0) {
            order.append("1");
        }
        if (qed > 0) {
            order.append("α").append(sup(qed));
        }
        if (qcd > 0) {
            order.append(qed > 0 ? " " : "").append("αₛ").append(sup(qcd));
        }
        if (kinds.isEmpty() && !inner.isEmpty() && complete) {
            items.add(new Item("info", "no vertex of the Standard Model to count the order from", null));
        }
        if (!complete) {
            items.add(new Item("info", "lines without a particle are drawn, not checked: give each one its particle (Properties) to have "
                + "the diagram read", null));
        }
        return new Report(items, process, order.toString(), loops, inner.size(), internal, external, qcd, qed, complete);
    }

    static boolean isFermionLine(Line l) {
        return l.style == Style.FERMION || l.style == Style.MAJORANA || l.style == Style.DOUBLE && l.arrow != 0
            || l.style == Style.PLAIN && l.arrow != 0;
    }

    private static String text(List<String> in) {
        final StringBuilder b = new StringBuilder();
        for (String s : in) {
            if (!b.isEmpty()) {
                b.append(' ');
            }
            final Particle p = FeynSM.particle(s);
            b.append(p == null ? s : FeynMarkup.toPlain(p.tex()));
        }
        return b.toString();
    }

    /** Why particles coming together are no vertex: the law they break, or what the model lacks. */
    private static String whyNot(List<String> in, FeynSM.Options options) {
        int q = 0;
        int b = 0;
        int fermions = 0;
        int n3 = 0;
        int le = 0;
        int lm = 0;
        int lt = 0;
        for (String s : in) {
            final Particle p = FeynSM.particle(s);
            q += p.charge3();
            b += p.baryon3();
            le += p.le();
            lm += p.lm();
            lt += p.lt();
            if (p.fermion()) {
                fermions++;
            }
            if (Math.abs(p.color()) == 3) {
                n3 += Integer.signum(p.color());
            }
        }
        if (q != 0) {
            return "the charge is not conserved (" + (q > 0 ? "+" : "") + (q % 3 == 0 ? q / 3 + "" : q + "/3") + " left over)";
        }
        if (fermions % 2 != 0) {
            return "an odd number of fermions";
        }
        if (b != 0) {
            return "the baryon number is not conserved";
        }
        if (le != 0 || lm != 0 || lt != 0) {
            return "a lepton number is not conserved (the Standard Model has no flavor-changing lepton vertex)";
        }
        if (n3 % 3 != 0) {
            return "no color singlet";
        }
        final long photons = in.stream().filter("a"::equals).count();
        final long gluons = in.stream().filter("g"::equals).count();
        final long higgs = in.stream().filter("h"::equals).count();
        if (photons > 0 && in.stream().allMatch(s -> s.equals("a") || s.equals("g") || s.equals("z") || s.equals("h"))) {
            return "the photon couples only to charged particles";
        }
        if (gluons > 0 && in.stream().anyMatch(s -> {
            final Particle p = FeynSM.particle(s);
            return p.color() == 1;
        })) {
            return gluons == 2 && higgs == 1 ? "g g H is a top-quark loop (the effective vertex: tick HEFT)" : "the gluon couples only to colored particles";
        }
        if (higgs > 0 && !options.lightYukawa()) {
            return "the Higgs' couplings to light fermions are neglected here (tick Light Yukawas)";
        }
        if (fermions == 2) {
            return "the Standard Model has no flavor-changing neutral current at tree level";
        }
        return "the model has none";
    }

    private static String sup(int k) {
        if (k == 1) {
            return "";
        }
        final String s = "⁰¹²³⁴⁵⁶⁷⁸⁹";
        final StringBuilder b = new StringBuilder();
        for (char c : Integer.toString(k).toCharArray()) {
            b.append(s.charAt(c - '0'));
        }
        return b.toString();
    }

    private static int components(FeynDiagram d, Set<String> ends) {
        final Map<String, String> parent = new HashMap<>();
        for (Vertex v : d.vertices) {
            if (d.degree(v.id) > 0) {
                parent.put(v.id, v.id);
            }
        }
        for (Line l : d.lines) {
            if (parent.containsKey(l.from) && parent.containsKey(l.to)) {
                parent.put(find(parent, l.from), find(parent, l.to));
            }
        }
        final Set<String> roots = new HashSet<>();
        for (String v : parent.keySet()) {
            roots.add(find(parent, v));
        }
        return Math.max(1, roots.size());
    }

    private static String find(Map<String, String> p, String x) {
        String r = x;
        while (!p.get(r).equals(r)) {
            r = p.get(r);
        }
        return r;
    }

    /** The independent cycles among the internal lines (a loop line is a cycle of its own). */
    static List<List<Line>> cycles(FeynDiagram d, Set<String> ends) {
        final List<List<Line>> out = new ArrayList<>();
        final List<Line> inner = new ArrayList<>();
        for (Line l : d.lines) {
            if (!ends.contains(l.from) && !ends.contains(l.to)) {
                if (l.loop()) {
                    out.add(List.of(l));
                } else {
                    inner.add(l);
                }
            }
        }
        // a spanning forest; each line left out closes one cycle, the path between its ends in the forest
        final Map<String, List<Line>> tree = new HashMap<>();
        final Map<String, String> parent = new HashMap<>();
        final List<Line> chords = new ArrayList<>();
        for (Line l : inner) {
            parent.putIfAbsent(l.from, l.from);
            parent.putIfAbsent(l.to, l.to);
            final String a = find(parent, l.from);
            final String b = find(parent, l.to);
            if (a.equals(b)) {
                chords.add(l);
            } else {
                parent.put(a, b);
                tree.computeIfAbsent(l.from, k -> new ArrayList<>()).add(l);
                tree.computeIfAbsent(l.to, k -> new ArrayList<>()).add(l);
            }
        }
        for (Line c : chords) {
            final List<Line> path = path(tree, c.from, c.to, null, new HashSet<>());
            if (path != null) {
                final List<Line> cycle = new ArrayList<>(path);
                cycle.add(c);
                out.add(cycle);
            }
        }
        return out;
    }

    private static List<Line> path(Map<String, List<Line>> tree, String at, String goal, Line via, Set<String> seen) {
        if (at.equals(goal)) {
            return new ArrayList<>();
        }
        seen.add(at);
        for (Line l : tree.getOrDefault(at, List.of())) {
            if (l == via) {
                continue;
            }
            final String next = l.from.equals(at) ? l.to : l.from;
            if (seen.contains(next)) {
                continue;
            }
            final List<Line> rest = path(tree, next, goal, l, seen);
            if (rest != null) {
                rest.add(0, l);
                return rest;
            }
        }
        return null;
    }
}
