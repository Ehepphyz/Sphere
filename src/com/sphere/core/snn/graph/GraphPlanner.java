package com.sphere.core.snn.graph;

import com.sphere.core.snn.graph.GraphCatalog.Kind;
import com.sphere.core.snn.graph.GraphCatalog.PortInfo;
import com.sphere.core.snn.graph.GraphModel.Cell;
import com.sphere.core.snn.graph.GraphModel.Wire;

import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The network's sense of a graph. Which output can feed which input, directly or over each element of a collection;
 * the cells to put between two that do not fit, the cheapest meaningful chain, as the network's synapses route data
 * from one module to another; a new cell wired where it belongs; and a whole graph built from a sentence, in English or
 * in plain English ("pythia8 at 13 TeV, anti-kt jets R=0.4, histogram of the leading jet pT, 1000 events"), every choice
 * it made said, with the physics it assumed.
 */
final class GraphPlanner {

    private final GraphCatalog catalog;

    GraphPlanner(GraphCatalog catalog) {
        this.catalog = catalog;
    }

    // ==================================================================================================================
    // Ports and types
    // ==================================================================================================================

    List<PortInfo> inputs(Cell c) {
        final Kind k = catalog.kind(c.kind);
        if (k == null || k.custom()) {
            final List<PortInfo> out = new ArrayList<>();
            for (GraphModel.Port p : c.inputs) {
                out.add(new PortInfo(p.name(), p.type(), p.optional()));
            }
            return out;
        }
        return k.inputs();
    }

    List<PortInfo> outputs(Cell c) {
        final Kind k = catalog.kind(c.kind);
        if (k == null || k.custom()) {
            final List<PortInfo> out = new ArrayList<>();
            for (GraphModel.Port p : c.outputs) {
                out.add(new PortInfo(p.name(), p.type(), p.optional()));
            }
            return out;
        }
        return k.outputs();
    }

    /** What an input takes, strictly: particles are not jets here (the meaning would be lost), though one may draw it. */
    boolean takes(String wanted, String given) {
        return wanted.equals(given) || catalog.typeAccepts.getOrDefault(wanted, List.of()).contains(given);
    }

    /** How a value of that type reaches an input of this one: "data", "foreach" (each element), or null. */
    String how(String wanted, String given) {
        if (takes(wanted, given)) {
            return "data";
        }
        final String e = catalog.elementOf(given);
        return e != null && takes(wanted, e) ? "foreach" : null;
    }

    static boolean fed(GraphModel g, Cell c, String input) {
        for (Wire w : g.wires) {
            if (w.isData() && w.toCell().equals(c.id) && w.toPort().equals(input)) {
                return true;
            }
        }
        return false;
    }

    // ==================================================================================================================
    // Arrows between two cells
    // ==================================================================================================================

    /** A possible arrow from an output of one cell to an input of another, and how good it is. */
    record Link(String out, String in, String function, double score) {
    }

    List<Link> links(GraphModel g, Cell from, Cell to) {
        final List<Link> found = new ArrayList<>();
        for (PortInfo o : outputs(from)) {
            for (PortInfo i : inputs(to)) {
                final String fn = how(i.type(), o.type());
                if (fn == null) {
                    continue;
                }
                double s = (i.optional() ? 0 : 4) + (fed(g, to, i.name()) ? -8 : 0) + ("data".equals(fn) ? 1 : 0);
                s += i.type().equals(o.type()) || i.type().equals(catalog.elementOf(o.type())) ? 2 : 1;
                s -= portRank(o.name()) * 0.4;
                found.add(new Link(o.name(), i.name(), fn, s));
            }
        }
        found.sort(Comparator.comparingDouble(Link::score).reversed());
        return found;
    }

    /** The outputs a reader most likely means first: pT before eta, the energy deposited before its fraction. */
    private static int portRank(String port) {
        return switch (port) {
            case "pt", "edep", "particles", "jets", "count", "value", "pdf", "xf", "y" -> 0;
            case "eta", "fraction", "alphas_mz" -> 1;
            case "e" -> 2;
            case "phi", "m" -> 3;
            default -> 1;
        };
    }

    // ==================================================================================================================
    // Routes: the cells to put between
    // ==================================================================================================================

    /** One new cell of a route: entered at an input (by a gray or an orange arrow), left at an output. */
    record Step(String kind, String in, String out, String function) {
    }

    /** A chain of new cells from an output of a cell to an input of another, its cost, and what flows in, in words. */
    record Route(String out, List<Step> steps, String in, String function, double cost, String says) {
    }

    /** What each kind of cell costs between two others: the light ones first, a simulation only when it fits best. */
    private static double weight(String kind) {
        return switch (kind) {
            case "collection.count" -> 1.25;
            case "jets.leading" -> 1.2;
            case "element.kinematics" -> 1.3;
            case "fastjet.cluster" -> 1.5;
            case "geant4.calorimeter" -> 3.5;
            default -> 2.5;
        };
    }

    /** Kinds that can stand between two cells: one input to enter by (the others optional), a value out, no side effect. */
    private boolean between(Kind k) {
        if (k.custom() || k.outputs().isEmpty() || !List.of("process", "module").contains(k.role())) {
            return false;
        }
        int required = 0;
        for (PortInfo p : k.inputs()) {
            required += p.optional() ? 0 : 1;
        }
        // a cell whose only input and output carry the same type changes nothing a route needs (a selection, an expression)
        final boolean same = k.inputs().size() == 1 && k.outputs().size() == 1 && k.inputs().get(0).type().equals(k.outputs().get(0).type());
        return required == 1 && !same;
    }

    /**
     * The cheapest chains (at most three cells) taking an output of `from` to one of the inputs given: shortest
     * first, then the lighter cells, an orange arrow costing a little more than a gray one.
     */
    List<Route> routes(Cell from, List<PortInfo> targets, int max) {
        return routes(from, null, targets, max);
    }

    /** The same from one output only (the one an arrow was pulled from), or from every output when it is null. */
    List<Route> routes(Cell from, String onlyPort, List<PortInfo> targets, int max) {
        record State(String type, String out, List<Step> steps, double cost, Set<String> used) {
        }
        final List<Route> found = new ArrayList<>();
        final Deque<State> queue = new ArrayDeque<>();
        for (PortInfo o : outputs(from)) {
            if (onlyPort == null || onlyPort.equals(o.name())) {
                queue.add(new State(o.type(), o.name(), List.of(), portRank(o.name()) * 0.05, Set.of()));
            }
        }
        while (!queue.isEmpty()) {
            final State s = queue.poll();
            if (!s.steps().isEmpty()) {
                for (PortInfo t : targets) {
                    final String fn = how(t.type(), s.type());
                    if (fn != null) {
                        final double cost = s.cost() + ("foreach".equals(fn) ? 0.3 : 0) + (t.optional() ? 0.5 : 0);
                        found.add(new Route(s.out(), s.steps(), t.name(), fn, cost, says(s.steps(), from)));
                    }
                }
            }
            if (s.steps().size() >= 3) {
                continue;
            }
            for (Kind k : catalog.kinds.values()) {
                if (!between(k) || s.used().contains(k.kind())) {
                    continue;
                }
                for (PortInfo in : k.inputs()) {
                    if (in.optional()) {
                        continue;
                    }
                    final String fn = how(in.type(), s.type());
                    if (fn == null) {
                        continue;
                    }
                    for (PortInfo o : k.outputs()) {
                        final List<Step> steps = new ArrayList<>(s.steps());
                        steps.add(new Step(k.kind(), in.name(), o.name(), fn));
                        final Set<String> used = new LinkedHashSet<>(s.used());
                        used.add(k.kind());
                        queue.add(new State(o.type(), s.steps().isEmpty() ? s.out() : s.out(), steps,
                            s.cost() + weight(k.kind()) + ("foreach".equals(fn) ? 0.3 : 0) + portRank(o.name()) * 0.08, used));
                    }
                }
            }
        }
        found.sort(Comparator.comparingDouble(Route::cost));
        final List<Route> best = new ArrayList<>();
        final Set<String> seen = new LinkedHashSet<>();
        for (Route r : found) {
            final StringBuilder key = new StringBuilder(r.out() + ">" + r.in());
            for (Step st : r.steps()) {
                key.append('|').append(st.kind()).append('.').append(st.out());
            }
            if (seen.add(key.toString())) {
                best.add(r);
                if (best.size() >= max) {
                    break;
                }
            }
        }
        return best;
    }

    /** What a route brings, in words: "pT of the leading jet", "eta of each jet", "number of particles". */
    String says(List<Step> steps, Cell from) {
        if (steps.isEmpty()) {
            return "";
        }
        final Step last = steps.get(steps.size() - 1);
        final String object = steps.size() >= 2 ? objectOf(steps.get(steps.size() - 2).kind(), null) : objectOf(null, from);
        return switch (last.kind()) {
            case "jets.leading" -> label(last.out()) + " of the leading " + (object.contains("jet") || steps.size() >= 2 ? "jet" : "particle");
            case "element.kinematics" -> label(last.out()) + " of each " + singular(object);
            case "collection.count" -> "number of " + object;
            case "geant4.calorimeter" -> "fraction".equals(last.out()) ? "fraction of the energy deposited in the calorimeter"
                : "energy deposited in the calorimeter";
            case "fastjet.cluster" -> "jets of the " + object;
            default -> label(last.out()) + " of " + (catalog.kind(last.kind()) == null ? last.kind() : catalog.kind(last.kind()).title());
        };
    }

    private String objectOf(String kind, Cell from) {
        if (kind != null) {
            return "fastjet.cluster".equals(kind) ? "jets" : "particles";
        }
        if (from == null) {
            return "particles";
        }
        for (PortInfo o : outputs(from)) {
            if ("jets".equals(o.type())) {
                return "jets";
            }
        }
        return "particles";
    }

    private static String singular(String plural) {
        return plural.endsWith("s") ? plural.substring(0, plural.length() - 1) : plural;
    }

    static String label(String port) {
        return switch (port) {
            case "pt" -> "pT";
            case "eta" -> "eta";
            case "phi" -> "phi";
            case "m" -> "mass";
            case "e" -> "energy";
            case "edep" -> "energy deposited";
            case "fraction" -> "fraction deposited";
            case "count" -> "number";
            case "alphas_mz" -> "alpha_s(mZ)";
            default -> port;
        };
    }

    // ==================================================================================================================
    // A new cell, wired where it belongs
    // ==================================================================================================================

    /** What wiring a new cell did: the cells put between (in order), the arrows drawn, in words. */
    record Wiring(List<Cell> added, List<Wire> wires, String says) {
    }

    /**
     * Wires `to` (just added) to the graph: from `from` (the cell it was added after) directly when an output fits an
     * input, else through the cheapest chain of new cells; then its other inputs that one output of the graph alone
     * can feed (the PDF set of a generator, say). Null when nothing fits.
     */
    Wiring wire(GraphModel g, Cell from, Cell to) {
        final List<Cell> added = new ArrayList<>();
        final List<Wire> wires = new ArrayList<>();
        String says = null;
        if (from != null && from != to) {
            final List<Link> direct = links(g, from, to);
            if (!direct.isEmpty() && direct.get(0).score() > 0) {
                final Link l = direct.get(0);
                wires.add(wire(from.id + "." + l.out(), to.id + "." + l.in(), l.function()));
                says = from.title + "." + l.out() + (l.function().equals("foreach") ? " (each element)" : "") + " → " + to.title + "." + l.in();
            } else {
                final List<PortInfo> open = new ArrayList<>();
                for (PortInfo p : inputs(to)) {
                    if (!fed(g, to, p.name())) {
                        open.add(p);
                    }
                }
                final List<Route> rs = routes(from, open, 1);
                if (!rs.isEmpty()) {
                    final Route r = rs.get(0);
                    String prev = from.id + "." + r.out();
                    final StringBuilder chain = new StringBuilder(from.title);
                    for (Step st : r.steps()) {
                        final Cell c = cell(g, st.kind(), null, added);
                        added.add(c);
                        wires.add(wire(prev, c.id + "." + st.in(), st.function()));
                        prev = c.id + "." + st.out();
                        chain.append(" → ").append(c.title);
                    }
                    wires.add(wire(prev, to.id + "." + r.in(), r.function()));
                    says = r.says() + ": " + chain + " → " + to.title;
                }
            }
        }
        // the inputs one output alone can feed
        for (PortInfo p : inputs(to)) {
            final boolean already = fed(g, to, p.name()) || wires.stream().anyMatch(w -> w.to.equals(to.id + "." + p.name()));
            if (already || (p.optional() && !"pdf".equals(p.type()))) {
                continue;
            }
            String only = null;
            int count = 0;
            for (Cell c : g.cells) {
                if (c == to || added.contains(c)) {
                    continue;
                }
                for (PortInfo o : outputs(c)) {
                    if (takes(p.type(), o.type())) {
                        count++;
                        only = c.id + "." + o.name();
                    }
                }
            }
            if (count == 1) {
                wires.add(wire(only, to.id + "." + p.name(), "data"));
                says = (says == null ? "" : says + "; ") + only + " → " + to.title + "." + p.name();
            }
        }
        return wires.isEmpty() ? null : new Wiring(added, wires, says);
    }

    static Wire wire(String from, String to, String function) {
        final Wire w = new Wire();
        w.from = from;
        w.to = to;
        w.function = function;
        return w;
    }

    /** A new cell of a kind, its parameters at their defaults, with an id of its own in the graph (and among `also`). */
    Cell cell(GraphModel g, String kind, String id, List<Cell> also) {
        final Kind k = catalog.kind(kind);
        final Cell c = new Cell();
        c.kind = kind;
        c.title = k == null ? kind : k.title();
        if (k != null) {
            for (GraphCatalog.ParamInfo p : k.params()) {
                if (p.fallback() != null) {
                    c.params.put(p.name(), p.fallback());
                }
            }
        }
        String base = id != null ? id : g.newId(kind);
        String unique = base;
        for (int n = 2; g.cell(unique) != null || taken(also, unique); n++) {
            unique = base + n;
        }
        c.id = unique;
        return c;
    }

    private static boolean taken(List<Cell> cells, String id) {
        for (Cell c : cells) {
            if (c.id.equals(id)) {
                return true;
            }
        }
        return false;
    }

    // ==================================================================================================================
    // A graph from a sentence
    // ==================================================================================================================

    /** What a sentence built: the graph, what was understood, what was assumed (said so the reader can change it). */
    record Built(GraphModel graph, List<String> understood, List<String> assumed) {
    }

    /** One result asked for: a histogram, statistics, a print, a tree branch, of an observable of an object. */
    private record Want(String result, String object, String observable, Integer bins, Double lo, Double hi) {
    }

    /** One threshold of a cut: an observable of an object compared with a number. */
    private record Term(String object, String observable, String op, double value, boolean abs) {
    }

    private static final Pattern NUMBER = Pattern.compile("-?\\d+(?:\\.\\d+)?");
    private static final Pattern PDF_SET = Pattern.compile("(?i)\\b(NNPDF[\\w.]*|CT1\\d\\w*|MSHT\\w*|MMHT\\w*|CTEQ\\w*|HERAPDF[\\w.]*|PDF4LHC\\w*)\\b");

    static String fold(String s) {
        final String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toLowerCase(Locale.ROOT).replace('’', '\'').replace("≥", ">=").replace("≤", "<=").replace("η", " eta ")
            .replace("φ", " phi ").replace("αs", " alphas ").replace("α_s", " alphas ").replace("–", "-").replace("→", " ");
    }

    private static boolean any(String text, String... words) {
        for (String w : words) {
            if (Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(w) + "(?![a-z0-9_])").matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    private static int at(String text, String... words) {
        int best = -1;
        for (String w : words) {
            final Matcher m = Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(w) + "(?![a-z0-9_])").matcher(text);
            if (m.find() && (best < 0 || m.start() < best)) {
                best = m.start();
            }
        }
        return best;
    }

    private static Double number(String text, String regex) {
        final Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? Double.valueOf(m.group(1)) : null;
    }

    private static final String[] PYTHIA = {"pythia", "pythia8", "lhc", "pp", "proton-proton", "collision", "collisions", "generate",
        "generator", "tev", "qcd", "hardqcd", "ttbar", "tt", "top", "higgs", "drell-yan", "dijet", "dijets", "minimum bias", "min bias",
        "minbias", "w boson", "z boson", "z", "w"};
    private static final String[] GUN = {"gun", "beam", "single particle", "particle gun"};
    private static final String[] JETS = {"jet", "jets", "fastjet", "anti-kt", "antikt", "anti kt", "akt", "kt", "cambridge", "aachen",
        "clustering", "clustered"};
    private static final String[] GEANT4 = {"geant4", "geant", "g4", "calorimeter", "calo", "detector", "shower", "showers", "simulate",
        "simulation", "simulated", "deposited", "edep"};
    private static final String[] PDF = {"lhapdf", "pdf", "pdfs", "parton density", "nnpdf", "ct18", "ct14", "msht", "mmht", "cteq",
        "alphas", "alpha_s", "alpha s", "strong coupling"};
    private static final String[] SELECT = {"select", "selected", "selection", "charged", "tracks", "acceptance"};
    private static final String[] HEPMC = {"hepmc", "hepmc3"};
    private static final String[] TREE = {"tree", "ttree", "ntuple", "root file"};
    private static final String[] HIST = {"histogram", "histograms", "histo", "histos", "th1", "th1d", "distribution", "distributions",
        "spectrum", "spectra", "plot", "plots", "draw"};
    private static final String[] STATS = {"mean", "average", "statistics", "stats", "rms", "summary"};
    private static final String[] PRINT = {"print", "show", "display", "value of"};
    private static final String[] LEADING = {"leading", "hardest", "first jet", "highest", "lead"};
    private static final String[] EACH = {"each", "every", "all", "per jet"};
    private static final String[] PARTICLES = {"particle", "particles", "tracks", "hadrons"};
    private static final String[] JETWORD = {"jet", "jets"};
    private static final String[] COUNT = {"number of", "count", "counts", "multiplicity", "how many", "njets", "n jets", "njet"};
    private static final String[] CUT = {"if", "only", "cut", "cuts", "keep", "events with", "require", "requiring", "when", "provided",
        "at least", "at most", "more than", "less than"};
    private static final Map<String, Integer> SPECIES = new LinkedHashMap<>();
    private static final Map<String, String> MATERIALS = new LinkedHashMap<>();

    static {
        SPECIES.put("positron", -11);
        SPECIES.put("positrons", -11);
        SPECIES.put("e+", -11);
        SPECIES.put("electron", 11);
        SPECIES.put("electrons", 11);
        SPECIES.put("e-", 11);
        SPECIES.put("antimuon", -13);
        SPECIES.put("mu+", -13);
        SPECIES.put("muon", 13);
        SPECIES.put("muons", 13);
        SPECIES.put("mu-", 13);
        SPECIES.put("pi0", 111);
        SPECIES.put("pi-", -211);
        SPECIES.put("pi+", 211);
        SPECIES.put("pion", 211);
        SPECIES.put("pions", 211);
        SPECIES.put("photon", 22);
        SPECIES.put("photons", 22);
        SPECIES.put("gamma", 22);
        SPECIES.put("gammas", 22);
        SPECIES.put("neutron", 2112);
        SPECIES.put("neutrons", 2112);
        SPECIES.put("kaon", 321);
        SPECIES.put("kaons", 321);
        SPECIES.put("proton", 2212);
        SPECIES.put("protons", 2212);
        MATERIALS.put("pbwo4", "G4_PbWO4");
        MATERIALS.put("lead tungstate", "G4_PbWO4");
        MATERIALS.put("lead", "G4_Pb");
        MATERIALS.put("tungsten", "G4_W");
        MATERIALS.put("iron", "G4_Fe");
        MATERIALS.put("steel", "G4_STAINLESS-STEEL");
        MATERIALS.put("copper", "G4_Cu");
        MATERIALS.put("liquid argon", "G4_lAr");
        MATERIALS.put("argon", "G4_lAr");
        MATERIALS.put("water", "G4_WATER");
        MATERIALS.put("csi", "G4_CESIUM_IODIDE");
        MATERIALS.put("cesium iodide", "G4_CESIUM_IODIDE");
        MATERIALS.put("bgo", "G4_BGO");
        MATERIALS.put("silicon", "G4_Si");
        MATERIALS.put("brass", "G4_BRASS");
        MATERIALS.put("scintillator", "G4_PLASTIC_SC_VINYLTOLUENE");
    }

    /** The observables a clause names, in their order: pt, eta, phi, m, e, edep, fraction, count, alphas. */
    private static List<String> observables(String c, boolean calo) {
        final Map<Integer, String> found = new java.util.TreeMap<>();
        final String[][] words = {
            {"pt", "pt", "p_t", "transverse momentum"},
            {"eta", "eta", "pseudorapidity", "pseudo-rapidity", "rapidity"},
            {"phi", "phi", "azimuth", "azimuthal angle"},
            {"m", "mass", "masses"},
            {"edep", "deposited", "deposited energy", "edep", "energy deposit", "deposit"},
            {"fraction", "fraction", "containment"},
            {"count", "number of", "count", "multiplicity", "how many", "njets", "njet"},
            {"alphas", "alphas", "alpha_s", "alpha s", "strong coupling"},
            {"e", "energy", "energies"}};
        for (String[] w : words) {
            final String[] syn = java.util.Arrays.copyOfRange(w, 1, w.length);
            final int pos = at(c, syn);
            if (pos >= 0) {
                String obs = w[0];
                if ("e".equals(obs) && (calo || any(c, "deposited", "deposit"))) {
                    obs = "edep";
                }
                if (!found.containsValue(obs)) {
                    found.put(pos, obs);
                }
            }
        }
        // "energy deposited": one observable, not two
        if (found.containsValue("edep")) {
            found.values().removeIf("e"::equals);
        }
        return new ArrayList<>(found.values());
    }

    /** Clauses: split at commas, semicolons, "and", "then", "plus", "also", never inside a number. */
    private static List<String> clauses(String folded) {
        final List<String> out = new ArrayList<>();
        for (String part : folded.split("[;,]|\\s(?:and|then|plus|also|with also)\\s|\\.(?!\\d)|\\n")) {
            final String t = part.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    /** The object a clause speaks of: the leading jet, each jet, the jets (to count), each particle, the calorimeter. */
    private static String object(String c, String obs, boolean jets, boolean calo) {
        if ("alphas".equals(obs)) {
            return "pdf";
        }
        if ("edep".equals(obs) || "fraction".equals(obs)) {
            return "calo";
        }
        final boolean particles = any(c, PARTICLES);
        final boolean jet = any(c, JETWORD);
        if ("count".equals(obs)) {
            return particles && !jet ? "particles" : jets || jet ? "jets" : "particles";
        }
        if (any(c, LEADING)) {
            return particles && !jet ? "leadparticle" : "leading";
        }
        if (particles && !jet) {
            return "particles";
        }
        if (jet || jets) {
            return any(c, EACH) || c.contains("jets") || !jets ? "jets" : "leading";
        }
        return calo ? "calo" : "particles";
    }

    /** Whether a clause asks for a result: a histogram, statistics, a print, a tree. */
    private static boolean results(String c) {
        return any(c, HIST) || any(c, STATS) || any(c, PRINT) || any(c, TREE);
    }

    /** Whether a clause names what it speaks of: jets, particles, the leading jet, the calorimeter. */
    private static boolean names(String c) {
        return any(c, JETWORD) || any(c, PARTICLES) || any(c, LEADING) || any(c, "calorimeter", "calo");
    }

    private static String op(String c) {
        if (any(c, "at least") || c.contains(">=")) {
            return ">=";
        }
        if (any(c, "at most") || c.contains("<=")) {
            return "<=";
        }
        if (any(c, "above", "greater than", "more than", "exceeds")
            || c.contains(">")) {
            return ">";
        }
        if (any(c, "below", "under", "less than")
            || c.contains("<")) {
            return "<";
        }
        if (any(c, "exactly") || c.contains("==")) {
            return "==";
        }
        return null;
    }

    /** A graph from a sentence: each module it names, each result it asks for, each cut, wired and arranged. */
    Built describe(String sentence) {
        final String original = sentence == null ? "" : sentence.trim();
        final String text = " " + fold(original) + " ";
        final List<String> understood = new ArrayList<>();
        final List<String> assumed = new ArrayList<>();
        final GraphModel g = new GraphModel();
        final List<String> cls = clauses(text);

        // ---- what the sentence names --------------------------------------------------------------------------------
        final boolean wantsJets = any(text, JETS);
        final boolean wantsCalo = any(text, GEANT4);
        final boolean wantsPdf = any(text, PDF) || PDF_SET.matcher(original).find();
        Integer species = null;
        String speciesWord = null;
        for (Map.Entry<String, Integer> e : SPECIES.entrySet()) {
            final String w = e.getKey();
            final boolean found = w.endsWith("+") || w.endsWith("-") ? text.contains(" " + w) : any(text, w);
            if (found && !(w.startsWith("proton") && (text.contains("proton-proton") || text.contains("protons collisions")))) {
                species = e.getValue();
                speciesWord = w;
                break;
            }
        }
        final boolean gun = any(text, GUN) || (species != null && !any(text, "pythia", "pythia8", "lhc", "pp", "collision", "collisions"))
            || (wantsCalo && !any(text, "pythia", "pythia8", "lhc", "pp", "collision", "collisions") && !wantsJets);
        final boolean pythia = !gun && (any(text, PYTHIA) || wantsJets || (!wantsCalo && !wantsPdf) || any(text, "events"));

        // events, seed
        final Matcher ev = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(k|m|thousand)?\\s*(?:events|event|evts|evt|collisions)")
            .matcher(text);
        if (ev.find()) {
            double n = Double.parseDouble(ev.group(1));
            if (ev.group(2) != null) {
                n *= "m".equals(ev.group(2)) ? 1e6 : 1e3;
            }
            g.events = (int) Math.max(1, Math.min(1e8, n));
        } else {
            g.events = gun ? 50 : 200;
            assumed.add(g.events + " events (\"1000 events\" sets them)");
        }
        final Double seed = number(text, "seed\\s*=?\\s*(\\d+)");
        if (seed != null) {
            g.seed = seed.longValue();
        }

        // ---- the source ---------------------------------------------------------------------------------------------
        Cell pdf = null;
        Cell source = null;
        double pthat = 100;
        double gunMomentum = 10;
        if (wantsPdf || (pythia && any(text, "nnpdf", "ct18", "ct14", "msht", "mmht", "cteq", "lhapdf"))) {
            pdf = add(g, "lhapdf.pdf", "pdf");
            final Matcher set = PDF_SET.matcher(original);
            if (set.find()) {
                pdf.params.put("set", set.group(1));
                understood.add("PDF set " + set.group(1) + " from LHAPDF");
            } else {
                understood.add("a PDF set from LHAPDF (" + pdf.params.get("set") + ")");
            }
        }
        if (gun) {
            source = add(g, "source.gun", "gun");
            if (species != null) {
                source.params.put("pid", species);
            } else {
                assumed.add("electrons (\"10 GeV pions\" chooses others)");
            }
            // the energy said next to the particles, else the first one said
            final Double energy = gunEnergy(text, speciesWord);
            if (energy != null) {
                gunMomentum = energy;
            } else {
                assumed.add("10 GeV each");
            }
            source.params.put("momentum", gunMomentum);
            source.title = speciesTitle(species == null ? 11 : species) + " of " + trim(gunMomentum) + " GeV";
            understood.add("a gun of " + source.title.toLowerCase(Locale.ROOT));
        } else if (pythia) {
            source = add(g, "pythia8.generator", "gen");
            final Double tev = number(text, "(\\d+(?:\\.\\d+)?)\\s*tev");
            final double ecm = tev == null ? 13000 : tev * 1000;
            if (tev == null) {
                assumed.add("13 TeV proton-proton collisions");
            }
            String process;
            if (any(text, "ttbar", "tt", "top", "tops", "top quark", "quark top")) {
                process = "Top:gg2ttbar = on\nTop:qqbar2ttbar = on";
                understood.add("top-quark pairs");
            } else if (any(text, "higgs")) {
                process = "HiggsSM:all = on";
                understood.add("Higgs bosons");
            } else if (any(text, "z boson", "boson z", "drell-yan", "drell yan", "z")) {
                process = "WeakSingleBoson:ffbar2gmZ = on";
                understood.add("Z / gamma* bosons (Drell-Yan)");
            } else if (any(text, "w boson", "boson w", "w")) {
                process = "WeakSingleBoson:ffbar2W = on";
                understood.add("W bosons");
            } else if (wantsJets || any(text, "qcd", "hardqcd", "dijet", "dijets", "hard")) {
                final Double hat = number(text, "(?:pthat|pt hat|pthatmin|phat)\\s*(?:min)?\\s*(?:>|>=|=|of|de)?\\s*(\\d+(?:\\.\\d+)?)");
                if (hat != null) {
                    pthat = hat;
                } else {
                    assumed.add("hard QCD above pTHat = 100 GeV (\"pthat > 50\" sets it)");
                }
                process = "HardQCD:all = on\nPhaseSpace:pTHatMin = " + trim(pthat) + ".";
                understood.add("hard QCD, pTHat > " + trim(pthat) + " GeV");
            } else {
                process = "SoftQCD:inelastic = on";
                understood.add("minimum-bias (inelastic) collisions");
            }
            source.params.put("settings", "Beams:eCM = " + trim(ecm) + ".\n" + process);
            source.title = "Pythia8 " + trim(ecm / 1000) + " TeV";
            understood.add(0, "Pythia8 at " + trim(ecm / 1000) + " TeV, " + g.events + " events");
            if (pdf != null) {
                g.wires.add(wire(pdf.id + ".pdf", source.id + ".pdf", "data"));
            }
        }

        // ---- particles, jets, the detector ------------------------------------------------------------------------------
        String particlesOut = source == null ? null : source.id + ".particles";
        Cell select = null;
        for (String c : cls) {
            if (any(c, SELECT) || (any(c, PARTICLES) && !any(c, JETWORD) && Pattern.compile("\\|?\\s*eta\\s*\\|?\\s*<").matcher(c).find())) {
                if (select == null && particlesOut != null) {
                    select = add(g, "particles.select", "sel");
                    g.wires.add(wire(particlesOut, select.id + ".particles", "data"));
                    particlesOut = select.id + ".particles";
                }
                if (select != null) {
                    if (any(c, "charged", "charge", "charges", "chargees", "chargee", "tracks", "traces")) {
                        select.params.put("charged", Boolean.TRUE);
                    }
                    final Double eta = number(c, "\\|?\\s*eta\\s*\\|?\\s*<=?\\s*(\\d+(?:\\.\\d+)?)");
                    if (eta != null) {
                        select.params.put("etamax", eta);
                    }
                    final Double pt = number(c, "pt\\s*(?:>|>=|min|above|over)\\s*(\\d+(?:\\.\\d+)?)");
                    if (pt != null) {
                        select.params.put("ptmin", pt);
                    }
                }
            }
        }
        Cell jets = null;
        if (wantsJets && particlesOut != null) {
            jets = add(g, "fastjet.cluster", "jets");
            g.wires.add(wire(particlesOut, jets.id + ".particles", "data"));
            String algorithm = "antikt";
            if (any(text, "cambridge", "aachen", "c/a", "ca")) {
                algorithm = "cambridge";
            } else if (Pattern.compile("(?<![a-z-])kt(?![a-z])").matcher(text.replace("anti-kt", "").replace("anti kt", "")).find()
                && !any(text, "antikt", "anti-kt", "anti kt", "akt")) {
                algorithm = "kt";
            }
            jets.params.put("algorithm", algorithm);
            final Double r = number(text, "(?:\\br\\s*=\\s*|radius\\s*=?\\s*|\\br\\s)(\\d*\\.\\d+|\\d+(?:\\.\\d+)?)");
            if (r != null && r > 0 && r <= 2) {
                jets.params.put("R", r);
            } else if (r == null) {
                assumed.add("jet radius R = 0.4");
            }
            for (String c : cls) {
                if (any(c, JETWORD) && !any(c, CUT) && !any(c, LEADING)) {
                    // "pt > 30", "above 30 GeV": the threshold the jets start at
                    Double ptmin = number(c, "pt\\s*(?:>|>=|min|minimum|above|over)\\s*(\\d+(?:\\.\\d+)?)");
                    if (ptmin == null) {
                        ptmin = number(c, "(?:above|over|>=?|more than)\\s*(\\d+(?:\\.\\d+)?)\\s*gev");
                    }
                    if (ptmin != null) {
                        jets.params.put("ptmin", ptmin);
                    }
                }
            }
            jets.title = ("antikt".equals(algorithm) ? "Anti-kt" : "kt".equals(algorithm) ? "kt" : "Cambridge/Aachen") + " jets R="
                + trim(num(jets.params.get("R")));
        }
        Cell calo = null;
        if (wantsCalo && particlesOut != null) {
            calo = add(g, "geant4.calorimeter", "calo");
            g.wires.add(wire(particlesOut, calo.id + ".particles", "data"));
            for (Map.Entry<String, String> m : MATERIALS.entrySet()) {
                if (any(text, m.getKey())) {
                    calo.params.put("material", m.getValue());
                    break;
                }
            }
            final Double depth = number(text, "(\\d+(?:\\.\\d+)?)\\s*cm\\s*(?:deep|thick|of depth|depth)?");
            if (depth != null) {
                calo.params.put("depth", depth);
            }
            final Double radius = number(text, "radius\\s*(?:of)?\\s*(\\d+(?:\\.\\d+)?)\\s*cm");
            if (radius != null) {
                calo.params.put("radius", radius);
            }
            final Matcher physics = Pattern.compile("(?i)\\b(FTFP_BERT\\w*|QGSP_BERT\\w*|QGSP_BIC\\w*|QBBC|Shielding\\w*|FTFP_INCLXX\\w*)\\b").matcher(original);
            if (physics.find()) {
                calo.params.put("physics", physics.group(1).toUpperCase(Locale.ROOT).replace("SHIELDING", "Shielding"));
            }
            calo.title = "Geant4 " + String.valueOf(calo.params.get("material")).replace("G4_", "") + " calorimeter";
            understood.add("a Geant4 calorimeter of " + String.valueOf(calo.params.get("material")).replace("G4_", "") + ", "
                + trim(num(calo.params.get("depth"))) + " cm deep, physics " + calo.params.get("physics"));
            final Cell lost = add(g, "flow.skip", "lost");
            lost.title = "Skip a failed event";
            g.wires.add(wire(calo.id, lost.id, "onerror"));
            understood.add("an event Geant4 fails on is skipped, the run goes on (red arrow)");
        }
        if (any(text, HEPMC) && particlesOut != null) {
            final Cell file = add(g, "hepmc3.writer", "file");
            g.wires.add(wire(source.id + ".particles", file.id + ".particles", "data"));
            final Matcher name = Pattern.compile("([\\w./-]+\\.hepmc3?)").matcher(original);
            if (name.find()) {
                file.params.put("file", name.group(1));
            }
            file.title = "Events to HepMC3";
            understood.add("the events written to HepMC3 (" + file.params.get("file") + ")");
        }

        // ---- the results and the cuts -----------------------------------------------------------------------------------
        final List<Want> wants = new ArrayList<>();
        final List<Term> cut = new ArrayList<>();
        String result = null;
        String lastObject = null;
        String state = null;          // what the clause before was: "select", "jets", "cut", "result"
        final List<String> orphans = new ArrayList<>();
        String cutObject = null;
        for (int ci = 0; ci < cls.size(); ci++) {
            final String c = cls.get(ci);
            final List<String> obs = observables(c, calo != null);
            final String o = op(c);
            final boolean hasNumber = NUMBER.matcher(c).find();
            final boolean gating = any(c, CUT);
            final boolean resultWords = results(c);
            final boolean namesObject = names(c);
            // "... and pt > 0.5", "... et |eta| < 2": a threshold alone continues what the clause before defined
            if (o != null && hasNumber && !resultWords && !namesObject && !gating && state != null && !"result".equals(state)) {
                final Matcher m = NUMBER.matcher(c);
                final double v = m.find() ? Double.parseDouble(m.group()) : 0;
                final String ob = obs.isEmpty() ? "pt" : obs.get(0);
                if ("select".equals(state) && select != null) {
                    select.params.put("eta".equals(ob) ? "etamax" : "ptmin", v);
                } else if ("jets".equals(state) && jets != null && "pt".equals(ob)) {
                    jets.params.put("ptmin", v);
                } else if ("cut".equals(state)) {
                    cut.add(new Term(cutObject, ob, o, v, Pattern.compile("\\|\\s*eta").matcher(c).find()));
                }
                continue;
            }
            // a clause defines the jets when it says how they are made, or the threshold they start at
            final boolean jetDefinition = any(c, JETWORD) && !gating && !any(c, LEADING) && !any(c, COUNT) && !resultWords
                && (any(c, "fastjet", "anti-kt", "antikt", "anti kt", "akt", "kt", "cambridge", "aachen", "clustering", "radius")
                || c.contains("r=") || c.contains("r =") || (o != null && hasNumber));
            final boolean selection = any(c, SELECT) && !gating && !resultWords;
            if (jetDefinition || selection) {
                state = jetDefinition ? "jets" : "select";     // their numbers were read when the cells were made
                continue;
            }
            final boolean isCut = o != null && hasNumber && (gating || !resultWords)
                && (gating || any(c, LEADING) || any(c, COUNT) || obs.contains("edep") || obs.contains("fraction"));
            if (isCut) {
                state = "cut";
                final int sign = c.indexOf(o.substring(0, 1));
                final Matcher m = NUMBER.matcher(sign >= 0 ? c.substring(sign) : c);
                final double v = m.find() ? Double.parseDouble(m.group()) : 0;
                String ob = obs.isEmpty() ? (any(c, JETWORD) ? "count" : "pt") : obs.get(0);
                if (any(c, "at least", "at most", "more than", "less than", "exactly")
                    && (any(c, JETWORD) || any(c, PARTICLES)) && !any(c, LEADING)) {
                    ob = "count";
                }
                final String target = object(c, ob, jets != null, calo != null);
                if (("jets".equals(target) || "particles".equals(target)) && !"count".equals(ob)) {
                    // a threshold on each jet or each particle is their definition, not a cut on the event
                    state = "jets".equals(target) ? "jets" : "select";
                    if ("jets".equals(target) && jets != null && "pt".equals(ob)) {
                        jets.params.put("ptmin", v);
                    } else if ("particles".equals(target) && particlesOut != null) {
                        if (select == null) {
                            select = add(g, "particles.select", "sel");
                            final String from = source.id + ".particles";
                            g.wires.add(wire(from, select.id + ".particles", "data"));
                            for (Wire w : g.wires) {
                                if (w.from.equals(from) && !w.to.startsWith(select.id + ".") && !w.to.startsWith("file.")) {
                                    w.from = select.id + ".particles";
                                }
                            }
                            particlesOut = select.id + ".particles";
                        }
                        select.params.put("eta".equals(ob) ? "etamax" : "ptmin", v);
                    }
                    continue;
                }
                cut.add(new Term(target, ob, o, v, Pattern.compile("\\|\\s*eta").matcher(c).find()));
                cutObject = target;
                continue;
            }
            final String r = any(c, HIST) ? "hist" : any(c, STATS) ? "stats" : any(c, PRINT) ? "print" : any(c, TREE) ? "tree" : null;
            if (r != null) {
                result = r;
            } else if (!"result".equals(state)) {
                if (!obs.isEmpty() && o == null) {
                    orphans.add(c);              // an observable named alone: the result asked for, if no other is
                }
                continue;                        // a clause that asks for nothing, nor continues a request
            }
            state = "result";
            if (obs.isEmpty()) {
                if (r == null) {
                    continue;
                }
                // a result named without an observable: the natural one of what it names
                final String fallback = any(c, "alphas", "alpha_s", "alpha s") || (pdf != null && source == null) ? "alphas"
                    : any(c, COUNT) ? "count" : calo != null && !any(c, JETWORD) ? "edep" : jets != null ? "pt" : "count";
                obs.add(fallback);
            }
            // the object may come later ("histogram of the pt and the eta of each jet"), when no clause before named one
            String about = c;
            if (!namesObject && lastObject == null) {
                for (int k = ci + 1; k < cls.size() && !results(cls.get(k)); k++) {
                    if (names(cls.get(k))) {
                        about = cls.get(k);
                        break;
                    }
                }
            }
            for (String ob : obs) {
                String target = names(about) || lastObject == null ? object(about, ob, jets != null, calo != null)
                    : "count".equals(ob) ? ("particles".equals(lastObject) ? "particles" : "jets")
                    : "alphas".equals(ob) ? "pdf" : "edep".equals(ob) || "fraction".equals(ob) ? "calo" : lastObject;
                if (("leading".equals(target) || "leadparticle".equals(target)) && !List.of("pt", "eta").contains(ob)) {
                    // the leading cell gives pT and eta: the other observables are read on each one
                    final String each = "leading".equals(target) ? "jets" : "particles";
                    assumed.add("the leading " + singular(each) + " gives pT and eta: its " + label(ob) + " is read on each " + singular(each));
                    target = each;
                }
                lastObject = target;
                final Double binsSaid = number(c, "(\\d+)\\s*(?:bins|bin)");
                final Integer bins = binsSaid == null ? null : binsSaid.intValue();
                Double lo = null;
                Double hi = null;
                final Matcher range = Pattern.compile("(?:from|between|in|range|over|\\[)\\s*(-?\\d+(?:\\.\\d+)?)\\s*"
                    + "(?:gev)?\\s*(?:to|-|,|and|\\.\\.)\\s*(-?\\d+(?:\\.\\d+)?)").matcher(c);
                if (range.find()) {
                    lo = Double.valueOf(range.group(1));
                    hi = Double.valueOf(range.group(2));
                }
                wants.add(new Want(result == null ? ("alphas".equals(ob) ? "print" : "hist") : result, target, ob, bins, lo, hi));
            }
        }
        if (wants.isEmpty() && !orphans.isEmpty()) {
            // observables named without a result: their histograms
            for (String c : orphans) {
                for (String ob : observables(c, calo != null)) {
                    final String target = object(c, ob, jets != null, calo != null);
                    wants.add(new Want("alphas".equals(ob) ? "print" : "hist", ("leading".equals(target) && !List.of("pt", "eta").contains(ob))
                        ? "jets" : target, ob, null, null, null));
                }
            }
            assumed.add("named without a result: histogrammed (\"statistics of ...\" or \"print ...\" choose otherwise)");
        }
        if (wants.isEmpty()) {
            // nothing asked: the natural first result of what was built
            if (jets != null) {
                wants.add(new Want("hist", "leading", "pt", null, null, null));
                wants.add(new Want("stats", "jets", "count", null, null, null));
            } else if (calo != null) {
                wants.add(new Want("hist", "calo", "edep", null, null, null));
                wants.add(new Want("stats", "calo", "fraction", null, null, null));
            } else if (source != null) {
                wants.add(new Want("hist", "particles", "count", null, null, null));
            } else if (pdf != null) {
                wants.add(new Want("print", "pdf", "alphas", null, null, null));
            }
            assumed.add("no result named: the natural ones of the graph (\"histogram of ...\" chooses)");
        }

        // what the selection and the jets are, now that every clause has spoken
        int place = understood.isEmpty() ? 0 : 1;
        for (String u : understood) {
            if (u.startsWith("hard QCD") || u.startsWith("minimum-bias") || u.startsWith("top-quark") || u.startsWith("Higgs")
                || u.startsWith("Z /") || u.startsWith("W bosons")) {
                place = understood.indexOf(u) + 1;
            }
        }
        if (select != null) {
            understood.add(Math.min(place++, understood.size()), "a selection of the" + (Boolean.TRUE.equals(select.params.get("charged")) ? " charged" : "")
                + " particles with pT > " + trim(num(select.params.get("ptmin"))) + " GeV and |eta| < " + trim(num(select.params.get("etamax"))));
        }
        if (jets != null) {
            understood.add(Math.min(place, understood.size()), jets.title + ", above " + trim(num(jets.params.get("ptmin"))) + " GeV");
        }

        // ---- the producers each result and cut reads ---------------------------------------------------------------------
        final Map<String, Cell> made = new LinkedHashMap<>();
        final List<Cell> results = new ArrayList<>();
        final Set<String> seenResults = new LinkedHashSet<>();
        Cell tree = null;
        final List<String> branches = new ArrayList<>();
        for (Want w : wants) {
            final String port = producer(g, made, w.object(), w.observable(), particlesOut, jets, calo, pdf, assumed);
            if (port == null) {
                assumed.add("nothing in the graph gives " + label(w.observable()) + " of " + w.object() + ": left out");
                continue;
            }
            if (!seenResults.add(w.result() + "|" + port)) {
                continue;
            }
            final String what = describeValue(w.object(), w.observable());
            if ("tree".equals(w.result())) {
                // one tree, a branch for each value (four at most: its inputs a, b, c, d)
                if (tree == null) {
                    tree = add(g, "root.tree", "tree");
                    tree.title = "ROOT tree";
                    final Matcher file = Pattern.compile("([\\w./-]+\\.root)").matcher(original);
                    if (file.find()) {
                        tree.params.put("file", file.group(1));
                    }
                    results.add(tree);
                }
                if (branches.size() >= 4) {
                    assumed.add("a ROOT tree holds four values here: " + what + " left out");
                    continue;
                }
                final String slot = String.valueOf((char) ('a' + branches.size()));
                branches.add(what.replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_|_$", ""));
                tree.params.put("names", String.join(",", branches));
                g.wires.add(wire(port, tree.id + "." + slot, "data"));
                understood.add("the " + what + " in a ROOT tree (" + tree.params.get("file") + ", branch " + branches.get(branches.size() - 1) + ")");
                continue;
            }
            final Cell r = switch (w.result()) {
                case "stats" -> add(g, "stats", resultId(w));
                case "print" -> add(g, "print", resultId(w));
                default -> add(g, "root.hist1d", resultId(w));
            };
            r.title = "stats".equals(w.result()) ? capital(what) + " (statistics)" : capital(what);
            final String unit = List.of("pt", "e", "m", "edep").contains(w.observable()) ? " (GeV)" : "";
            r.params.put("title", what + unit);
            if ("root.hist1d".equals(r.kind)) {
                final double[] range = range(w, pthat, gun ? gunMomentum : 0, select);
                final int bins = w.bins() != null ? w.bins() : "count".equals(w.observable()) && "jets".equals(w.object()) ? 21 : 50;
                r.params.put("bins", (long) bins);
                r.params.put("xmin", w.lo() != null ? w.lo() : range[0]);
                r.params.put("xmax", w.hi() != null ? w.hi() : range[1]);
                understood.add("a histogram of the " + what + ", " + bins + " bins in [" + trim(num(r.params.get("xmin"))) + ", "
                    + trim(num(r.params.get("xmax"))) + "]" + (w.lo() == null ? " (range chosen from the physics)" : ""));
            } else {
                understood.add(("stats".equals(w.result()) ? "statistics of the " : "the ") + what + ("print".equals(w.result()) ? ", printed" : ""));
            }
            final String fn = how(inputs(r).get(0).type(), typeOf(g, port));
            g.wires.add(wire(port, r.id + ".value", fn == null ? "data" : fn));
            results.add(r);
        }

        // ---- a cut: a decision whose yellow 'if' gates every result ------------------------------------------------------
        if (!cut.isEmpty() && !results.isEmpty()) {
            final Cell decision = add(g, "flow.decision", "cut");
            final List<String> conds = new ArrayList<>();
            final String[] names = {"a", "b", "c", "d"};
            final List<String> said = new ArrayList<>();
            for (int i = 0; i < Math.min(4, cut.size()); i++) {
                final Term t = cut.get(i);
                final String port = producer(g, made, t.object(), t.observable(), particlesOut, jets, calo, pdf, assumed);
                if (port == null) {
                    continue;
                }
                g.wires.add(wire(port, decision.id + "." + names[i], "data"));
                final String v = t.abs() ? "abs(" + names[i] + ")" : names[i];
                conds.add(v + " " + t.op() + " " + trim(t.value()));
                said.add((t.abs() ? "|" + describeValue(t.object(), t.observable()) + "|" : describeValue(t.object(), t.observable())) + " "
                    + t.op() + " " + trim(t.value()));
            }
            if (!conds.isEmpty()) {
                final String cond = String.join(" && ", conds);
                decision.title = "Cut: " + String.join(", ", said);
                for (Cell r : results) {
                    final Wire w = wire(decision.id, r.id, "if");
                    w.condition = cond;
                    g.wires.add(w);
                }
                understood.add("a cut, " + String.join(" and ", said) + ": the results are filled only then (yellow 'if' arrows)");
            } else {
                g.cells.remove(decision);
            }
        }

        // ---- its name ------------------------------------------------------------------------------------------------
        final StringBuilder name = new StringBuilder();
        for (Cell c : g.cells) {
            if (name.length() < 40 && List.of("pythia8.generator", "source.gun", "fastjet.cluster", "geant4.calorimeter").contains(c.kind)) {
                name.append(name.length() == 0 ? "" : "-").append(switch (c.kind) {
                    case "pythia8.generator" -> "pythia";
                    case "source.gun" -> "gun";
                    case "fastjet.cluster" -> "jets";
                    default -> "calo";
                });
            }
        }
        g.name = name.length() == 0 ? "described" : name.toString();
        return new Built(g, understood, assumed);
    }

    /** The output a result or a cut reads: made once (one leading jet, one per-jet kinematics...), shared after. */
    private String producer(GraphModel g, Map<String, Cell> made, String object, String observable, String particlesOut, Cell jets,
                            Cell calo, Cell pdf, List<String> assumed) {
        if (object == null) {
            return null;
        }
        switch (object) {
            case "pdf" -> {
                return pdf == null ? null : pdf.id + ".alphas_mz";
            }
            case "calo" -> {
                if (calo == null) {
                    return null;
                }
                return calo.id + "." + ("fraction".equals(observable) ? "fraction" : "edep");
            }
            case "leading", "leadparticle" -> {
                final String from = "leading".equals(object) && jets != null ? jets.id + ".jets" : particlesOut;
                if (from == null) {
                    return null;
                }
                final String key = "lead:" + from;
                Cell lead = made.get(key);
                if (lead == null) {
                    lead = add(g, "jets.leading", "leading".equals(object) && jets != null ? "lead" : "leadp");
                    lead.title = "leading".equals(object) && jets != null ? "Leading jet" : "Leading particle";
                    g.wires.add(wire(from, lead.id + ".jets", "data"));
                    made.put(key, lead);
                }
                if (!List.of("pt", "eta").contains(observable)) {
                    assumed.add("the leading " + ("leading".equals(object) ? "jet" : "particle") + " gives pT and eta: " + label(observable)
                        + " read as pT");
                    return lead.id + ".pt";
                }
                return lead.id + "." + observable;
            }
            case "jets", "particles" -> {
                final String from = "jets".equals(object) ? (jets == null ? null : jets.id + ".jets") : particlesOut;
                if (from == null) {
                    return null;
                }
                if ("count".equals(observable)) {
                    final String key = "count:" + from;
                    Cell count = made.get(key);
                    if (count == null) {
                        count = add(g, "collection.count", "jets".equals(object) ? "njet" : "npart");
                        count.title = "jets".equals(object) ? "Jets per event" : "Particles per event";
                        g.wires.add(wire(from, count.id + ".items", "data"));
                        made.put(key, count);
                    }
                    return count.id + ".count";
                }
                final String key = "kin:" + from;
                Cell kin = made.get(key);
                if (kin == null) {
                    kin = add(g, "element.kinematics", "jets".equals(object) ? "kin" : "pkin");
                    kin.title = "jets".equals(object) ? "Each jet" : "Each particle";
                    g.wires.add(wire(from, kin.id + ".item", "foreach"));
                    made.put(key, kin);
                }
                final String port = switch (observable) {
                    case "pt", "eta", "phi", "m", "e" -> observable;
                    default -> "pt";
                };
                return kin.id + "." + port;
            }
            default -> {
                return null;
            }
        }
    }

    private String typeOf(GraphModel g, String end) {
        final Cell c = g.cell(GraphModel.cellOf(end));
        if (c == null) {
            return "number";
        }
        for (PortInfo p : outputs(c)) {
            if (p.name().equals(GraphModel.portOf(end))) {
                return p.type();
            }
        }
        return "number";
    }

    private Cell add(GraphModel g, String kind, String id) {
        final Cell c = cell(g, kind, id, List.of());
        g.cells.add(c);
        return c;
    }

    private static String resultId(Want w) {
        final String o = switch (w.object()) {
            case "leading" -> "lead";
            case "leadparticle" -> "leadp";
            case "jets" -> "jet";
            case "particles" -> "part";
            case "calo" -> "calo";
            default -> w.object();
        };
        final String obs = "count".equals(w.observable()) ? "n" : w.observable();
        return ("stats".equals(w.result()) ? "s_" : "print".equals(w.result()) ? "p_" : "h_") + ("count".equals(w.observable()) ? obs + o : o + "_" + obs);
    }

    /** The value a result holds, in words: "leading jet pT", "jet eta", "jets per event". */
    static String describeValue(String object, String observable) {
        if ("count".equals(observable)) {
            return switch (object) {
                case "jets" -> "jets per event";
                default -> "particles per event";
            };
        }
        final String obs = label(observable);
        return switch (object) {
            case "leading" -> "leading jet " + obs;
            case "leadparticle" -> "leading particle " + obs;
            case "jets" -> "jet " + obs;
            case "particles" -> "particle " + obs;
            case "calo" -> "fraction".equals(observable) ? "fraction of the energy deposited" : "energy deposited";
            case "pdf" -> "alpha_s(mZ)";
            default -> obs;
        };
    }

    /**
     * A histogram's range from the physics the graph holds: four times the hard scale for jets (whose spectrum falls
     * from it), the gun's energy for what it shoots and deposits, the selection's acceptance for eta.
     */
    private static double[] range(Want w, double pthat, double gun, Cell select) {
        final double etamax = select == null ? 5 : num(select.params.get("etamax"));
        return switch (w.observable()) {
            case "pt" -> switch (w.object()) {
                case "leading", "jets" -> new double[]{0, Math.max(200, Math.ceil(4 * pthat / 50) * 50)};
                default -> new double[]{0, gun > 0 ? Math.ceil(gun * 1.2) : 20};
            };
            case "eta" -> new double[]{-etamax, etamax};
            case "phi" -> new double[]{-3.1416, 3.1416};
            case "m" -> new double[]{0, 100};
            case "e" -> "particles".equals(w.object()) ? new double[]{0, gun > 0 ? Math.ceil(gun * 1.2) : 100}
                : new double[]{0, Math.max(500, 8 * pthat)};
            case "edep" -> new double[]{0, Math.ceil(Math.max(gun, 1) * 1.1)};
            case "fraction" -> new double[]{0, 1.05};
            case "count" -> "jets".equals(w.object()) ? new double[]{-0.5, 20.5} : new double[]{0, gun > 0 ? 50 : 500};
            default -> new double[]{0, 100};
        };
    }

    /** The energy said next to the particles shot ("10 GeV electrons", "electrons of 50 GeV"), else the first said. */
    private static Double gunEnergy(String text, String species) {
        final String unit = "\\s*(gev|tev|mev)";
        if (species != null) {
            final String s = Pattern.quote(species);
            for (String re : new String[]{"(\\d+(?:\\.\\d+)?)" + unit + "\\s+" + s, s + "\\s+(?:of|at|with)?\\s*(\\d+(?:\\.\\d+)?)" + unit}) {
                final Matcher m = Pattern.compile(re).matcher(text);
                if (m.find()) {
                    return scale(Double.parseDouble(m.group(1)), m.group(2));
                }
            }
        }
        final Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?)" + unit).matcher(text);
        return m.find() ? scale(Double.parseDouble(m.group(1)), m.group(2)) : null;
    }

    private static double scale(double v, String unit) {
        return switch (unit) {
            case "tev" -> v * 1000;
            case "mev" -> v / 1000;
            default -> v;
        };
    }

    private static String speciesTitle(int pid) {
        return switch (pid) {
            case 11 -> "Electrons";
            case -11 -> "Positrons";
            case 13 -> "Muons";
            case -13 -> "Antimuons";
            case 211 -> "Pions+";
            case -211 -> "Pions-";
            case 111 -> "Neutral pions";
            case 22 -> "Photons";
            case 2112 -> "Neutrons";
            case 321 -> "Kaons";
            case 2212 -> "Protons";
            default -> "Particles " + pid;
        };
    }

    /** The words a reader may type for a kind of cell. */
    static String synonyms(String kind) {
        return switch (kind) {
            case "pythia8.generator" -> "pythia generator events collisions lhc pp proton";
            case "source.gun" -> "gun particle gun electron pion muon photon beam";
            case "particles.select" -> "select selection cut charged tracks acceptance";
            case "fastjet.cluster" -> "jets fastjet anti-kt antikt kt cambridge clustering";
            case "jets.leading" -> "leading jet hardest first";
            case "collection.count" -> "count number multiplicity how many";
            case "element.kinematics" -> "kinematics each element pt eta phi mass energy for each";
            case "stats" -> "statistics mean rms average min max";
            case "print" -> "print show display";
            case "lhapdf.pdf" -> "pdf lhapdf parton density set nnpdf ct18 alpha_s alphas";
            case "lhapdf.xfx" -> "xf x f(x q) parton density value gluon quark";
            case "hepmc3.writer" -> "hepmc hepmc3 write events file store";
            case "geant4.calorimeter" -> "geant4 g4 calorimeter detector shower simulation";
            case "root.hist1d" -> "histogram histo th1 th1d plot distribution spectrum";
            case "root.tree" -> "tree ttree ntuple root file";
            case "flow.decision" -> "decision if else elif cut condition branch";
            case "flow.skip" -> "skip stop veto drop event";
            case "flow.expr" -> "expression formula compute calculate math";
            case "param" -> "parameter constant value number";
            case "code" -> "code c++ python julia custom own script program";
            default -> "";
        };
    }

    static double num(Object o) {
        return o instanceof Number n ? n.doubleValue() : o == null ? 0 : Double.parseDouble(String.valueOf(o));
    }

    static String trim(double d) {
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String plural(String w) {
        return w.endsWith("s") || w.endsWith("+") || w.endsWith("-") ? w : w + "s";
    }
}
