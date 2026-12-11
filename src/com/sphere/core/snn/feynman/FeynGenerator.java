package com.sphere.core.snn.feynman;

import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;
import com.sphere.core.snn.feynman.FeynSM.Completion;
import com.sphere.core.snn.feynman.FeynSM.Finding;
import com.sphere.core.snn.feynman.FeynSM.Particle;
import com.sphere.core.snn.feynman.FeynSM.Rule;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Every tree-level Feynman diagram of a process of the Standard Model, written as MadGraph writes processes:
 * {@code e+ e- > mu+ mu-}, {@code p p > t t~} (multiparticles p, j, l+, l-, vl, vl~ expanded into subprocesses),
 * {@code e+ e- > mu+ mu- / h} (no H propagator), {@code e+ e- > mu+ mu- $ z} (no s-channel Z),
 * {@code u u~ > z > e+ e-} (an s-channel Z required), {@code u d~ > w+ g QCD<=1 QED<=1} (coupling orders).
 *
 * <p>The diagrams are built from off-shell currents, as Berends and Giele build amplitudes: every set of external
 * legs but the first is joined, two or three sets at a time, through the vertices of the model, each joining once
 * whatever the order of its parts; the first leg closes the diagram. Without orders given, the diagrams kept are
 * those of the lowest WEIGHTED order (QCD + 2 QED + HIG), as MadGraph keeps them by default. Each diagram is laid out
 * (incoming legs on the left, outgoing ones on the right, the order of the legs chosen so that no lines cross), its
 * lines labelled with their particles and momenta, and described: its channels, its vertices, its order.
 */
public final class FeynGenerator {

    private FeynGenerator() {
    }

    /** A process read: its initial and final words, what is excluded, what is required, its orders. */
    public record Request(List<String> initial, List<String> fin, Set<String> excluded, Set<String> noSChannel,
                          Set<String> requiredS, Map<String, Integer> maxOrders, boolean allOrders, List<String> notes) {
    }

    /** The diagrams of one subprocess (u u~ > t t~ of p p > t t~), and what is known of it. */
    public record Subprocess(String name, List<String> initial, List<String> fin, List<FeynDiagram> diagrams, List<Finding> findings) {
    }

    /** All that a process gives. */
    public record Result(String process, List<Subprocess> subprocesses, List<String> messages, int weighted) {
        public List<FeynDiagram> diagrams() {
            final List<FeynDiagram> all = new ArrayList<>();
            for (Subprocess s : subprocesses) {
                all.addAll(s.diagrams());
            }
            return all;
        }

        public int count() {
            int n = 0;
            for (Subprocess s : subprocesses) {
                n += s.diagrams().size();
            }
            return n;
        }

        /** In a few words, as MadGraph says it: "2 processes with 7 diagrams". */
        public String summary() {
            final int n = count();
            final long withDiagrams = subprocesses.stream().filter(s -> !s.diagrams().isEmpty()).count();
            return withDiagrams + " process" + (withDiagrams == 1 ? "" : "es") + " with " + n + " diagram" + (n == 1 ? "" : "s");
        }
    }

    /** Thrown for a process that cannot be read. */
    public static final class ProcessException extends Exception {
        private static final long serialVersionUID = 1L;
        public ProcessException(String message) {
            super(message);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading a process
    // ------------------------------------------------------------------------------------------------------------------

    public static Request read(String process) throws ProcessException {
        if (process == null || process.isBlank()) {
            throw new ProcessException("no process: write one as MadGraph does, e.g. e+ e- > mu+ mu-");
        }
        final List<String> notes = new ArrayList<>();
        String p = process.trim();
        if (p.startsWith("generate ")) {
            p = p.substring(9).trim();
        } else if (p.startsWith("add process ")) {
            p = p.substring(12).trim();
        }
        p = p.replace("→", " > ").replace("->", " > ");
        final int bracket = p.indexOf('[');
        if (bracket >= 0) {
            notes.add("'" + p.substring(bracket).trim() + "': loop processes are not generated; the tree-level diagrams are drawn "
                + "(the studio's templates hold the classic loops)");
            p = p.substring(0, bracket).trim();
        }
        final int comma = p.indexOf(',');
        if (comma >= 0) {
            notes.add("decay chains are drawn as processes of their own: only '" + p.substring(0, comma).trim() + "' is generated here");
            p = p.substring(0, comma).trim();
        }
        final int at = p.indexOf('@');
        if (at >= 0) {
            p = p.substring(0, at).trim();
        }
        final List<String> words = new ArrayList<>(List.of(p.split("\\s+")));
        final List<List<String>> parts = new ArrayList<>();
        parts.add(new ArrayList<>());
        final Set<String> excluded = new LinkedHashSet<>();
        final Set<String> noS = new LinkedHashSet<>();
        final Map<String, Integer> orders = new LinkedHashMap<>();
        String mode = "particles";
        for (String w : words) {
            if (w.isEmpty()) {
                continue;
            }
            final String up = w.toUpperCase(Locale.ROOT);
            if (up.matches("(QED|QCD|HIG|WEIGHTED)(<=|==|=|<)\\d+")) {
                final String[] kv = up.split("<=|==|=|<");
                int v = Integer.parseInt(kv[1]);
                if (up.contains("<") && !up.contains("<=")) {
                    v--;
                }
                orders.put(kv[0], v);
                continue;
            }
            if (up.matches("(QED|QCD|HIG)\\^2.*")) {
                notes.add("'" + w + "': squared orders are a matter of the matrix element, not of its diagrams; ignored");
                continue;
            }
            switch (w) {
                case ">" -> {
                    parts.add(new ArrayList<>());
                    mode = "particles";
                    continue;
                }
                case "/" -> {
                    mode = "exclude";
                    continue;
                }
                case "$", "$$" -> {
                    mode = "nos";
                    continue;
                }
                default -> {
                }
            }
            switch (mode) {
                case "exclude" -> {
                    final List<String> e = FeynSM.expand(w);
                    if (e.isEmpty()) {
                        throw new ProcessException("'" + w + "' after / is no particle");
                    }
                    for (String x : e) {
                        excluded.add(x);
                        excluded.add(FeynSM.anti(x));
                    }
                }
                case "nos" -> {
                    final List<String> e = FeynSM.expand(w);
                    if (e.isEmpty()) {
                        throw new ProcessException("'" + w + "' after $ is no particle");
                    }
                    for (String x : e) {
                        noS.add(x);
                        noS.add(FeynSM.anti(x));
                    }
                }
                default -> parts.get(parts.size() - 1).add(w);
            }
        }
        if (parts.size() < 2) {
            throw new ProcessException("'" + process.trim() + "': the initial and the final particles are parted by '>'");
        }
        final List<String> init = parts.get(0);
        final List<String> fin = parts.get(parts.size() - 1);
        final Set<String> required = new LinkedHashSet<>();
        for (int k = 1; k < parts.size() - 1; k++) {
            for (String w : parts.get(k)) {
                final List<String> e = FeynSM.expand(w);
                if (e.isEmpty()) {
                    throw new ProcessException("'" + w + "' (a required s-channel) is no particle");
                }
                for (String x : e) {
                    required.add(x);
                    required.add(FeynSM.anti(x));
                }
            }
        }
        if (init.isEmpty() || init.size() > 2) {
            throw new ProcessException(init.isEmpty() ? "no initial particle" : "one particle decays or two collide: " + init.size() + " in the initial state");
        }
        if (fin.isEmpty()) {
            throw new ProcessException("no final particle");
        }
        if (init.size() + fin.size() > 7) {
            throw new ProcessException("at most 7 external particles (" + (init.size() + fin.size()) + " here): their diagrams would be thousands");
        }
        for (String w : concat(init, fin)) {
            if (FeynSM.expand(w).isEmpty()) {
                final String guess = closest(w);
                throw new ProcessException("'" + w + "' is no particle of the Standard Model" + (guess == null ? "" : " (did you mean " + guess + "?)")
                    + ". Names: e- e+ mu- mu+ ta- ta+ ve vm vt (~ for antineutrinos) u d c s t b (~ for antiquarks) g a z w+ w- h; "
                    + "multiparticles p j l+ l- vl vl~ q");
            }
        }
        final boolean all = orders.containsKey("QED") || orders.containsKey("QCD") || orders.containsKey("WEIGHTED");
        return new Request(List.copyOf(init), List.copyOf(fin), excluded, noS, required, orders, all, notes);
    }

    private static List<String> concat(List<String> a, List<String> b) {
        final List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    private static String closest(String w) {
        String best = null;
        int bestD = 3;
        for (String n : FeynSM.names()) {
            final int d = distance(w.toLowerCase(Locale.ROOT), n);
            if (d < bestD) {
                bestD = d;
                best = n;
            }
        }
        return best;
    }

    private static int distance(String a, String b) {
        final int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
        }
        return d[a.length()][b.length()];
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Generating
    // ------------------------------------------------------------------------------------------------------------------

    /** The diagrams of a process, in the Standard Model with its default options. */
    public static Result generate(String process) throws ProcessException {
        return generate(process, FeynSM.Options.DEFAULT);
    }

    public static Result generate(String process, FeynSM.Options options) throws ProcessException {
        final Request r = read(process);
        final FeynSM.Model model = FeynSM.model(options);
        final List<String> messages = new ArrayList<>(r.notes());
        // the subprocesses: each choice of the multiparticles, those the same up to the order of their particles once
        final List<List<String>> inChoices = choices(r.initial());
        final List<List<String>> outChoices = choices(r.fin());
        final Map<String, List<List<String>>> subs = new LinkedHashMap<>();
        final boolean multi = inChoices.size() > 1 || outChoices.size() > 1;
        for (List<String> i : inChoices) {
            for (List<String> o : outChoices) {
                final List<String> si = new ArrayList<>(i);
                final List<String> so = new ArrayList<>(o);
                final List<String> ki = new ArrayList<>(si);
                final List<String> ko = new ArrayList<>(so);
                ki.sort(null);
                ko.sort(null);
                final String key = String.join(" ", ki) + " > " + String.join(" ", ko);
                subs.putIfAbsent(key, List.of(si, so));
                if (subs.size() > 400) {
                    break;
                }
            }
        }
        final List<Subprocess> out = new ArrayList<>();
        final List<List<Gen>> raw = new ArrayList<>();
        int minWeighted = Integer.MAX_VALUE;
        int rejected = 0;
        for (List<List<String>> s : subs.values()) {
            final List<String> i = s.get(0);
            final List<String> o = s.get(1);
            final List<Finding> findings = FeynSM.check(i, o);
            final boolean broken = findings.stream().anyMatch(Finding::error);
            if (broken && multi) {
                rejected++;
                continue;
            }
            final List<Gen> gens = broken ? List.of() : trees(i, o, model, r);
            for (Gen g : gens) {
                minWeighted = Math.min(minWeighted, g.weighted());
            }
            raw.add(gens);
            out.add(new Subprocess(String.join(" ", i) + " > " + String.join(" ", o), i, o, new ArrayList<>(), new ArrayList<>(findings)));
        }
        if (out.isEmpty() && rejected > 0) {
            messages.add("none of the " + rejected + " subprocesses keeps the conservation laws");
        }
        // the orders kept
        final int cap = r.maxOrders().getOrDefault("WEIGHTED", r.allOrders() ? Integer.MAX_VALUE : minWeighted);
        int number = 0;
        for (int k = 0; k < out.size(); k++) {
            final Subprocess s = out.get(k);
            for (Gen g : raw.get(k)) {
                if (g.weighted() > cap) {
                    continue;
                }
                number++;
                s.diagrams().add(diagram(g, s, number, r));
            }
            if (s.diagrams().isEmpty() && s.findings().stream().noneMatch(Finding::error)) {
                s.findings().add(new Finding(true, "no tree-level diagram" + why(s.initial(), s.fin(), model, r)));
            }
        }
        if (multi) {
            out.removeIf(s -> s.diagrams().isEmpty());
        }
        if (minWeighted != Integer.MAX_VALUE && !r.allOrders()) {
            messages.add("orders kept: WEIGHTED ≤ " + cap + " (QCD + 2·QED" + (options.heft() ? " + HIG" : "") + "), the lowest this process has;"
                + " write e.g. QED<=4 to see more");
        }
        return new Result(process.trim(), out, messages, minWeighted == Integer.MAX_VALUE ? -1 : minWeighted);
    }

    /** Why a process has no tree-level diagram, in the words a physicist would use. */
    private static String why(List<String> in, List<String> fin, FeynSM.Model model, Request r) {
        final List<String> all = concat(in, fin);
        final long gluons = all.stream().filter("g"::equals).count();
        final long photons = all.stream().filter("a"::equals).count();
        final boolean higgs = all.contains("h");
        if (higgs && gluons >= 2 && all.size() == 3 && !model.options.heft()) {
            return ": g g ↔ H goes through a top-quark loop. Tick 'HEFT' (the effective g g H vertex of the heavy-top limit), "
                + "or open the template 'Gluon fusion (top loop)'";
        }
        if (higgs && photons >= 1 && all.size() == 3) {
            return ": H → γγ and H → Zγ go through W and top loops (see the template 'H → γγ (W loop)')";
        }
        if (all.contains("z") && photons == 2 && all.size() == 3) {
            return ": Z → γγ is forbidden by the Landau–Yang theorem";
        }
        if (all.stream().allMatch(x -> x.equals("a") || x.equals("g") || x.equals("z")) && photons > 0) {
            return ": photons couple neither to photons nor to gluons at tree level; this goes through a loop of charged "
                + "fermions (light-by-light scattering is a box)";
        }
        if (higgs && !model.options.lightYukawa()) {
            for (String x : all) {
                final Particle p = FeynSM.particle(x);
                if (p != null && p.fermion() && !List.of("t", "t~", "b", "b~", "ta-", "ta+").contains(x)) {
                    return ": the Higgs couples to " + p.title() + "s through a Yukawa coupling this model neglects; tick 'Light Yukawas'";
                }
            }
        }
        if (!r.excluded().isEmpty() || !r.requiredS().isEmpty() || !r.noSChannel().isEmpty()) {
            return " with the exclusions and requirements given";
        }
        if (!r.maxOrders().isEmpty()) {
            return " within the orders given " + r.maxOrders();
        }
        boolean fcnc = false;
        for (String x : all) {
            final Particle p = FeynSM.particle(x);
            fcnc |= p != null && "quark".equals(p.kind());
        }
        if (fcnc && !model.options.ckm()) {
            return ": it may need quarks of different generations to meet (tick 'Full CKM'), or happen first at one loop";
        }
        return ": it may first happen at one loop";
    }

    private static List<List<String>> choices(List<String> words) {
        List<List<String>> acc = new ArrayList<>();
        acc.add(new ArrayList<>());
        for (String w : words) {
            final List<List<String>> next = new ArrayList<>();
            for (List<String> a : acc) {
                for (String x : FeynSM.expand(w)) {
                    final List<String> b = new ArrayList<>(a);
                    b.add(x);
                    next.add(b);
                }
            }
            acc = next;
            if (acc.size() > 5000) {
                break;
            }
        }
        return acc;
    }

    // ---- the currents

    /** A tree: a leaf is an external leg; a node a vertex joining its children, its own line going up as 'q'. */
    private record Tree(int leg, Rule rule, List<Tree> kids, String q, int mask) {
        boolean leaf() {
            return leg >= 0;
        }
    }

    /** A current: the particle its top line carries upwards (incoming at the vertex above), the tree, its orders. */
    private record Cur(String q, Tree tree, int qcd, int qed, int hig) {
    }

    /** A diagram found: its tree (the first leg its top line) and its orders. */
    private record Gen(Tree tree, int qcd, int qed, int hig, String[] ext, int nIn) {
        int weighted() {
            return qcd + 2 * qed + hig;
        }
    }

    private static final int MAX_DIAGRAMS = 2000;

    private static List<Gen> trees(List<String> in, List<String> fin, FeynSM.Model model, Request r) {
        final int n = in.size() + fin.size();
        final String[] ext = new String[n];
        for (int i = 0; i < in.size(); i++) {
            ext[i] = in.get(i);
        }
        for (int i = 0; i < fin.size(); i++) {
            ext[in.size() + i] = FeynSM.anti(fin.get(i));     // an outgoing particle is its antiparticle coming in
        }
        final int maxQcd = r.maxOrders().getOrDefault("QCD", 99);
        final int maxQed = r.maxOrders().getOrDefault("QED", 99);
        final int maxHig = r.maxOrders().getOrDefault("HIG", 99);
        final Map<Integer, List<Cur>> memo = new HashMap<>();
        final Builder b = new Builder(ext, in.size(), model, r, memo, maxQcd, maxQed, maxHig);
        final int full = ((1 << n) - 1) & ~1;
        final List<Gen> out = new ArrayList<>();
        final String close = FeynSM.anti(ext[0]);
        for (Cur c : b.build(full)) {
            if (c.q().equals(close)) {
                out.add(new Gen(c.tree(), c.qcd(), c.qed(), c.hig(), ext, in.size()));
                if (out.size() >= MAX_DIAGRAMS) {
                    break;
                }
            }
        }
        // a required s-channel: some propagator of the diagram must be one, and s-like
        if (!r.requiredS().isEmpty()) {
            out.removeIf(g -> !hasS(g.tree(), in.size(), r.requiredS(), g.tree()));
        }
        return out;
    }

    private static boolean hasS(Tree t, int nIn, Set<String> wanted, Tree root) {
        if (t.leaf()) {
            return false;
        }
        for (Tree k : t.kids()) {
            if (!k.leaf() && sLike(k.mask(), nIn) && wanted.contains(k.q())) {
                return true;
            }
            if (hasS(k, nIn, wanted, root)) {
                return true;
            }
        }
        return false;
    }

    /** A propagator is s-like when the side away from the first leg holds no initial particle (or, for a decay, always). */
    static boolean sLike(int mask, int nIn) {
        if (nIn == 1) {
            return true;
        }
        return (mask & 2) == 0;      // the side away from leg 0 does not hold leg 1
    }

    private static final class Builder {
        final String[] ext;
        final int nIn;
        final FeynSM.Model model;
        final Request r;
        final Map<Integer, List<Cur>> memo;
        final int maxQcd;
        final int maxQed;
        final int maxHig;

        Builder(String[] ext, int nIn, FeynSM.Model model, Request r, Map<Integer, List<Cur>> memo, int maxQcd, int maxQed, int maxHig) {
            this.ext = ext;
            this.nIn = nIn;
            this.model = model;
            this.r = r;
            this.memo = memo;
            this.maxQcd = maxQcd;
            this.maxQed = maxQed;
            this.maxHig = maxHig;
        }

        /** May this current be a propagator (an internal line)? Not if its particle is excluded, nor an s-channel refused. */
        boolean propagates(Cur c) {
            if (c.tree().leaf()) {
                return true;
            }
            if (r.excluded().contains(c.q())) {
                return false;
            }
            return !(r.noSChannel().contains(c.q()) && sLike(c.tree().mask(), nIn));
        }

        List<Cur> build(int mask) {
            final List<Cur> have = memo.get(mask);
            if (have != null) {
                return have;
            }
            final List<Cur> out = new ArrayList<>();
            if (Integer.bitCount(mask) == 1) {
                final int leg = Integer.numberOfTrailingZeros(mask);
                out.add(new Cur(ext[leg], new Tree(leg, null, List.of(), ext[leg], mask), 0, 0, 0));
                memo.put(mask, out);
                return out;
            }
            final int low = mask & -mask;
            // two parts: the one holding the lowest leg first, so that each split is made once
            for (int a = (mask - 1) & mask; a > 0; a = (a - 1) & mask) {
                if ((a & low) == 0) {
                    continue;
                }
                final int bm = mask & ~a;
                for (Cur ca : build(a)) {
                    if (!propagates(ca)) {
                        continue;
                    }
                    for (Cur cb : build(bm)) {
                        if (!propagates(cb)) {
                            continue;
                        }
                        for (Completion c : model.third(ca.q(), cb.q())) {
                            join(out, c, List.of(ca, cb), mask);
                        }
                    }
                }
                if (out.size() > 20 * MAX_DIAGRAMS) {
                    break;
                }
            }
            // three parts, for the vertices of four
            if (Integer.bitCount(mask) >= 3) {
                for (int a = (mask - 1) & mask; a > 0; a = (a - 1) & mask) {
                    if ((a & low) == 0) {
                        continue;
                    }
                    final int rest = mask & ~a;
                    final int low2 = rest & -rest;
                    for (int bm = (rest - 1) & rest; bm > 0; bm = (bm - 1) & rest) {
                        if ((bm & low2) == 0) {
                            continue;
                        }
                        final int cm = rest & ~bm;
                        for (Cur ca : build(a)) {
                            if (!propagates(ca)) {
                                continue;
                            }
                            for (Cur cb : build(bm)) {
                                if (!propagates(cb)) {
                                    continue;
                                }
                                for (Cur cc : build(cm)) {
                                    if (!propagates(cc)) {
                                        continue;
                                    }
                                    for (Completion c : model.fourth(ca.q(), cb.q(), cc.q())) {
                                        join(out, c, List.of(ca, cb, cc), mask);
                                    }
                                }
                            }
                        }
                    }
                }
            }
            memo.put(mask, out);
            return out;
        }

        private void join(List<Cur> out, Completion c, List<Cur> parts, int mask) {
            int qcd = c.rule().qcd();
            int qed = c.rule().qed();
            int hig = c.rule().hig();
            for (Cur p : parts) {
                qcd += p.qcd();
                qed += p.qed();
                hig += p.hig();
            }
            if (qcd > maxQcd || qed > maxQed || hig > maxHig) {
                return;
            }
            final List<Tree> kids = new ArrayList<>();
            for (Cur p : parts) {
                kids.add(p.tree());
            }
            final String q = FeynSM.anti(c.leg());
            out.add(new Cur(q, new Tree(-1, c.rule(), kids, q, mask), qcd, qed, hig));
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // A tree drawn
    // ------------------------------------------------------------------------------------------------------------------

    private static FeynDiagram diagram(Gen g, Subprocess s, int number, Request r) {
        final FeynDiagram d = new FeynDiagram();
        final int n = g.ext().length;
        final int nIn = g.nIn();
        final List<String> left = new ArrayList<>();
        final List<String> right = new ArrayList<>();
        final String[] endId = new String[n];
        for (int i = 0; i < n; i++) {
            endId[i] = (i < nIn ? "i" + (i + 1) : "o" + (i - nIn + 1));
            d.vertices.add(new Vertex(endId[i], 0, 0));
            (i < nIn ? left : right).add(endId[i]);
        }
        final int[] count = {0};
        final List<String> channels = new ArrayList<>();
        final Map<String, Integer> kinds = new LinkedHashMap<>();
        final String top = place(g.tree(), d, endId, nIn, count, channels, kinds, n);
        // the first leg, into the top vertex
        final Line first = d.addParticle(endId[0], top, s.initial().get(0));
        first.momentum = "p_1";
        d.process = s.name();
        // its words
        final String order = orderText(g);
        d.info.put("subprocess", s.name());
        d.info.put("number", Integer.toString(number));
        d.info.put("orders", "QCD=" + g.qcd() + " QED=" + g.qed() + (g.hig() > 0 ? " HIG=" + g.hig() : ""));
        d.info.put("|M|^2", order);
        d.info.put("channels", channels.isEmpty() ? "contact (one vertex)" : String.join(", ", channels));
        final StringBuilder vk = new StringBuilder();
        for (Map.Entry<String, Integer> e : kinds.entrySet()) {
            if (!vk.isEmpty()) {
                vk.append(", ");
            }
            vk.append(e.getKey()).append(e.getValue() > 1 ? " ×" + e.getValue() : "");
        }
        d.info.put("vertices", vk.toString());
        d.title = "Diagram " + number + " · " + FeynMarkup.toPlain(processTex(s)) + " · "
            + (channels.isEmpty() ? "contact" : String.join(", ", channels));
        d.note = order + "; " + vk;
        FeynLayout.arrange(d, left, right);
        return d;
    }

    /** The process as a label: e^+ e^- \to \mu^+ \mu^-. */
    static String processTex(Subprocess s) {
        final StringBuilder b = new StringBuilder();
        for (String x : s.initial()) {
            b.append(FeynSM.particle(x).tex()).append(' ');
        }
        b.append("\\to ");
        for (String x : s.fin()) {
            b.append(FeynSM.particle(x).tex()).append(' ');
        }
        return b.toString().trim();
    }

    /** |M|² goes as α^QED α_s^QCD. */
    private static String orderText(Gen g) {
        final StringBuilder b = new StringBuilder("|M|² ∝ ");
        boolean any = false;
        if (g.qed() > 0) {
            b.append("α").append(power(g.qed()));
            any = true;
        }
        if (g.qcd() > 0) {
            if (any) {
                b.append(' ');
            }
            b.append("αₛ").append(power(g.qcd()));
            any = true;
        }
        if (g.hig() > 0) {
            b.append(" (effective vertex ×").append(g.hig()).append(')');
        }
        if (!any) {
            b.append("1");
        }
        return b.toString();
    }

    private static String power(int k) {
        if (k == 1) {
            return "";
        }
        final String sup = "⁰¹²³⁴⁵⁶⁷⁸⁹";
        final StringBuilder b = new StringBuilder();
        for (char c : Integer.toString(k).toCharArray()) {
            b.append(sup.charAt(c - '0'));
        }
        return b.toString();
    }

    /** Places a node's vertex and its lines downwards; returns the vertex id. */
    private static String place(Tree t, FeynDiagram d, String[] endId, int nIn, int[] count, List<String> channels,
                                Map<String, Integer> kinds, int n) {
        count[0]++;
        final String id = "v" + count[0];
        d.vertices.add(new Vertex(id, 0, 0));
        kinds.merge(t.rule().kind(), 1, Integer::sum);
        for (Tree k : t.kids()) {
            if (k.leaf()) {
                final int leg = k.leg();
                final Line l;
                if (leg < nIn) {
                    l = d.addParticle(endId[leg], id, k.q());
                } else {
                    l = d.addParticle(id, endId[leg], FeynSM.anti(k.q()));     // outgoing: the particle itself
                }
                l.momentum = "p_" + (leg + 1);
            } else {
                final String child = place(k, d, endId, nIn, count, channels, kinds, n);
                // the propagator: its particle flows up from the child to this vertex. A charged boson the child's
                // outgoing legs alone come from is drawn the way time runs, towards them, as its antiparticle: in
                // u d~ > e+ ve a W+ going right, not a W- going left (a fermion's arrow says it either way)
                final Particle p = FeynSM.particle(k.q());
                final boolean toFinal = (k.mask() & ((1 << nIn) - 1)) == 0;
                final boolean turn = toFinal && p != null && !p.fermion() && !p.anti().equals(p.name());
                final Line l = turn ? d.addParticle(id, child, p.anti()) : d.addParticle(child, id, k.q());
                if (p != null && p.fermion()) {
                    l.label = propagatorLabel(p);
                }
                momentum(l, k.mask(), nIn, n);
                if (turn) {
                    l.momentumDir = -l.momentumDir;
                }
                final Particle shown = turn ? FeynSM.particle(p.anti()) : p;
                final String ch = channel(k.mask(), nIn, n);
                channels.add(ch + " " + FeynMarkup.toPlain(propagatorLabel(shown == null ? FeynSM.particle("a") : shown)));
            }
        }
        return id;
    }

    /** A fermion's propagator is named after the particle, not its charge: e, μ, ν_e, u, t. A boson as it goes: W⁻. */
    static String propagatorLabel(Particle p) {
        if (p.fermion()) {
            final Particle q = p.isAnti() ? FeynSM.particle(p.anti()) : p;
            return q.tex().replace("^-", "").replace("^+", "");
        }
        return p.tex();
    }

    /** The momentum the line carries, from the momenta of the legs on the side it comes from. */
    private static void momentum(Line l, int mask, int nIn, int n) {
        final List<String> plus = new ArrayList<>();
        final List<String> minus = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if ((mask >> i & 1) == 1) {
                (i < nIn ? plus : minus).add("p_" + (i + 1));
            }
        }
        if (plus.isEmpty()) {          // only outgoing legs below: the momentum flows down to them
            l.momentum = String.join("+", minus);
            l.momentumDir = -1;
        } else {
            l.momentum = String.join("+", plus) + (minus.isEmpty() ? "" : "-" + String.join("-", minus));
            l.momentumDir = 1;
        }
    }

    /** s, t or u for a 2 → 2 propagator; s-channel or t-channel otherwise; a decay's are s-like. */
    private static String channel(int mask, int nIn, int n) {
        if (nIn == 1) {
            return "decay via";
        }
        if (sLike(mask, nIn)) {
            return "s-channel";
        }
        if (n == 4) {
            // the side away from leg 0 holds leg 1 and one outgoing leg: with leg 3 (p2 - p4)² = t, with leg 2 (p2 - p3)² = u
            return (mask & 8) != 0 ? "t-channel" : "u-channel";
        }
        return "t-channel";
    }
}
