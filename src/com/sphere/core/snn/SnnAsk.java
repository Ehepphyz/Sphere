package com.sphere.core.snn;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A question to the network, in plain U.S. English, read as one of its commands. The modules are found in the words
 * (names, the usual short names and synonyms, a slip of the fingers), and so are the languages, the files, where a
 * pipeline starts and ends ("from... to", "between... and"), what it must avoid ("without", "avoiding") and go through
 * ("via", "through"), how many answers are wanted. The intent is scored from what is asked and from the shape of the
 * question (two modules and "to" make a path, a file and "cite" a bibliography), and said with how sure the reading is
 * and the other readings close to it: never run in silence.
 *
 * <pre>
 *   how do I get from pythia8 to pyhf in python without root   ->  :snn path pythia8 pyhf --lang python --avoid root
 *   what breaks if I remove fastjet?                            ->  :snn impact fastjet
 *   which papers should I cite for analysis.cpp                 ->  :snn cite analysis.cpp
 * </pre>
 */
public final class SnnAsk {

    private SnnAsk() {
    }

    /** What a question was read as: the command, its intent, how sure, why, and the other readings. */
    public record Understanding(String command, String intent, double confidence, List<String> because, List<String> others) {
    }

    /** The usual short names and synonyms of modules (beside Snn's aliases). */
    private static final Map<String, String> NAMES = Map.ofEntries(
        Map.entry("pytorch", "torch"), Map.entry("tf", "tensorflow"), Map.entry("fj", "fastjet"), Map.entry("g4", "geant4"),
        Map.entry("geant", "geant4"), Map.entry("pythia", "pythia8"), Map.entry("hepmc", "hepmc3"), Map.entry("lhapdf6", "lhapdf"),
        Map.entry("rdf", "rdataframe"), Map.entry("minuit", "minuit2"), Map.entry("jetreco", "jetreconstruction"),
        Map.entry("contrib", "fjcontrib"), Map.entry("softdrop", "fjcontrib"), Map.entry("mg5", "madgraph"),
        Map.entry("madgraph5", "madgraph"), Map.entry("mg5_amc", "madgraph"), Map.entry("herwig7", "herwig"),
        Map.entry("delphes3", "delphes"), Map.entry("ak", "awkward"), Map.entry("scikit-learn", "sklearn"),
        Map.entry("histfactory", "pyhf"), Map.entry("roostats", "roofit"), Map.entry("pyhepmc", "hepmc3"),
        Map.entry("jetreconstruction.jl", "jetreconstruction"), Map.entry("rivet3", "rivet"), Map.entry("rivet4", "rivet"),
        Map.entry("yoda2", "yoda"), Map.entry("libtorch", "torch"), Map.entry("cppyy", "root"));

    private static final Map<String, String> LANGUAGES = Map.ofEntries(
        Map.entry("c++", "cpp"), Map.entry("cpp", "cpp"), Map.entry("cxx", "cpp"), Map.entry("python", "python"),
        Map.entry("python3", "python"), Map.entry("julia", "julia"), Map.entry("java", "java"), Map.entry("fortran", "fortran"),
        Map.entry("cmake", "cmake"));

    /** Words never read as a module, however close their spelling. */
    private static final Set<String> STOP = Set.of("route", "where", "which", "what", "versions", "version", "check", "graph",
        "python", "julia", "platform", "modules", "module", "neurons", "program", "rooted", "roots", "every", "there", "their",
        "these", "those", "about", "should", "would", "could", "since", "change", "changes", "pipeline", "network", "without",
        "through", "between", "running", "think", "similar");

    /** Intents: the command, then (phrase, weight) pairs, the question normalized (lower case, no accents). */
    private static final Map<String, Map<String, Double>> INTENTS = new LinkedHashMap<>();

    private static void intent(String name, Object... pairs) {
        final Map<String, Double> m = new LinkedHashMap<>();
        for (int k = 0; k + 1 < pairs.length; k += 2) {
            m.put((String) pairs[k], ((Number) pairs[k + 1]).doubleValue());
        }
        INTENTS.put(name, m);
    }

    static {
        intent("path", "path", 3, "route", 3, "pipeline", 3, "get from", 2.5, "go from", 2.5, "get to", 1.5, "connect", 2.5,
            "join", 1.5, "chain", 2, "flow", 1.5, "convert", 1.5, "wire", 2, "best way", 1.5, "how do i get", 2, "->", 3, "→", 3);
        intent("where", "where", 2.5, "which platform", 3, "platform", 1.5, "run on", 2, "runs on", 2, "where does", 2.5,
            "where can", 2.5);
        intent("versions", "version", 3, "versions", 3, "release", 2, "which version", 4, "what version", 4, "how old", 1.5);
        intent("impact", "impact", 3, "remove", 2.5, "uninstall", 3, "upgrade", 2, "update", 1.5, "break", 2.5, "breaks", 2.5,
            "depend", 2, "depends", 2, "dependency", 2, "dependencies", 2, "consequence", 2, "consequences", 2, "risk", 1.5,
            "what if", 2, "blast", 2, "lose", 1.5, "without it", 2);
        intent("twins", "alternative", 3, "alternatives", 3, "replace", 2.5, "replacement", 2.5, "equivalent", 3, "equivalents", 3,
            "twin", 3, "twins", 3, "instead", 2, "instead of", 2.5, "substitute", 2.5, "stand in", 2.5, "other than", 2);
        intent("doctor", "wrong", 2.5, "broken", 2.5, "problem", 2.5, "problems", 2.5, "error", 2, "errors", 2, "fail", 1.5,
            "failing", 1.5, "fix", 2, "repair", 2.5, "not working", 3, "doesn't work", 3, "bug", 1.5, "diagnose", 3, "diagnostic", 3,
            "doctor", 3);
        intent("pulse", "health", 3, "healthy", 2.5, "pulse", 3, "score", 2, "how is", 2, "how healthy", 3, "state", 1.5,
            "vital", 2, "vitals", 2, "overall", 1.5, "shape", 1);
        intent("anatomy", "important", 2, "critical", 2.5, "central", 2.5, "hub", 3, "hubs", 3, "essential", 2, "key modules", 2,
            "anatomy", 3, "structure", 2, "fragile", 2.5, "weak point", 3, "weak points", 3, "spof", 3, "single point", 2.5,
            "community", 2, "communities", 2, "regions", 2, "pagerank", 3, "betweenness", 3, "centrality", 3);
        intent("grow", "missing", 2, "lacks", 2, "lacking", 2, "propose", 1.5, "new synapse", 3, "new synapses", 3, "grow", 3,
            "link prediction", 3, "missing links", 3, "should connect", 2, "should be connected", 2);
        intent("diff", "changed", 2.5, "change", 1.5, "changes", 2, "since", 1.5, "new", 0.5, "installed recently", 3,
            "recently", 2, "yesterday", 2, "diff", 3, "difference", 2, "differences", 2, "history", 2, "before", 1,
            "what changed", 3, "what's new", 2.5);
        intent("snapshot", "snapshot", 3, "save state", 3, "save the state", 3, "remember the state", 2, "record the network", 2.5);
        intent("map", "map", 3, "draw", 2.5, "diagram", 2.5, "overview", 1.5, "graphviz", 3, "dot", 2, "mermaid", 3, "layers", 2,
            "picture", 2);
        intent("status", "list", 1.5, "installed", 2, "what do i have", 3, "neurons", 1.5, "status", 3, "inventory", 2.5);
        intent("code", "code", 2, "example", 2.5, "template", 3, "skeleton", 3, "starter", 2.5, "start from", 2,
            "write a program", 3, "generate a program", 3);
        intent("config", "flags", 3, "compile", 2.5, "link", 1.5, "linker", 2.5, "cflags", 3, "libs", 2, "build", 1.5,
            "include paths", 3, "g++", 2.5);
        intent("env", "environment", 2.5, "variables", 2, "export", 1.5, "shell", 1.5, "bashrc", 2, "env", 3);
        intent("check", "check", 3, "test", 1.5, "validate", 2, "run all", 2, "test everything", 3, "is it working", 2);
        intent("lint", "lint", 3, "review", 2.5, "audit", 3, "pitfalls", 3, "mistakes", 2.5, "bugs in", 3, "physics bugs", 3,
            "analyze my", 1.5, "is my code", 2, "correct", 1);
        intent("cite", "cite", 3, "citation", 3, "citations", 3, "references", 3, "reference", 2, "bibtex", 3, "bib", 2.5,
            "bibliography", 3, "acknowledge", 2, "inspire", 2, "papers", 2);
        intent("methods", "methods", 3, "methodology", 3, "paragraph", 2.5, "describe", 1.5, "write up", 2.5, "paper", 2,
            "article", 2, "publication", 2, "latex", 2, "section", 1.5);
        intent("passport", "passport", 3, "report", 2, "provenance", 3, "preserve", 2.5, "preservation", 3, "archive", 2,
            "document", 1.5, "everything about", 2);
        intent("lock", "lock", 3, "freeze", 2.5, "pin", 2, "reproducible", 2, "lockfile", 3);
        intent("verify", "verify", 3, "still reproducible", 4, "reproduce", 2.5, "same result", 2.5, "drift", 2.5);
        intent("agree", "agree", 3, "agreement", 3, "bit", 2, "bits", 2, "ulp", 3, "numerical", 2, "identical", 2,
            "same numbers", 3, "consistency", 2.5, "across languages", 3, "precision", 1.5);
        intent("run", "run", 2, "execute", 2, "launch", 2);
        intent("suggest", "next", 2, "suggest", 3, "what else", 2.5, "likely want", 2);
        intent("predict", "predict", 3, "belongs", 2.5, "which module", 2.5, "comes from", 2);
        intent("memory", "learned", 2.5, "memory", 2.5, "remember", 1.5, "hebb", 3);
        intent("matrix", "matrix", 3, "last check", 3, "results of the check", 3);
        intent("detect", "detect", 3, "scan", 2.5, "rescan", 3, "find again", 2.5, "refresh", 2.5, "redetect", 3);
        intent("help", "help", 3, "how to use", 2.5, "commands", 2, "usage", 2);
        intent("dream", "dream", 3, "sleep", 2.5, "learn yourself", 3, "train yourself", 3, "consolidate", 2.5, "replay", 2.5);
        intent("think", "think", 3, "think of", 3.5, "think about", 3.5, "imagine", 2, "spike", 3, "spikes", 3, "stimulate", 3,
            "excite", 2.5, "fire", 1.5, "activate", 2);
        intent("similar", "similar", 3, "similar to", 3.5, "resemble", 3, "resembles", 3, "close to", 2.5, "fire alike", 3,
            "alike", 2.5, "like", 1, "neighbors", 2);
        intent("mind", "mind", 3, "mental map", 4, "embedding", 3, "embeddings", 3, "representation", 2, "learned states", 3,
            "your brain", 2.5);
        intent("brain", "window", 3, "graphical", 3, "gui", 3, "interface", 2.5, "show me", 1.5, "open", 1.5, "visual", 2);
    }

    private static final Pattern FILE = Pattern.compile("(?i)[\\w./\\\\:~-]+\\.(cpp|cc|cxx|c|h|hh|hpp|py|ipynb|jl|java|f|f90|f95|snng|snnlock"
        + "|cmnd|mac|mg5|dat)");

    /** Lower case, accents removed, quotes straightened, punctuation that separates words made a space. */
    static String normalize(String s) {
        final String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return n.replace('’', '\'').replace("→", " -> ").replace("->", " -> ").replaceAll("[?!,;()\\[\\]{}\"]", " ")
            .replaceAll("\\s+", " ").trim();
    }

    /** A word as a module of the network, or null. */
    static String module(String word, Collection<String> known) {
        final String w = word.replaceAll("^[.'-]+|[.'-]+$", "");
        if (w.isEmpty() || LANGUAGES.containsKey(w) && !w.equals("java")) {
            return null;
        }
        final String named = NAMES.getOrDefault(w, Snn.neuronId(w));
        if (known.contains(named)) {
            return named;
        }
        if (w.length() >= 5 && !STOP.contains(w)) {
            String best = null;
            int bestD = Integer.MAX_VALUE;
            for (String k : known) {
                if (Math.abs(k.length() - w.length()) > 1) {
                    continue;
                }
                final int d = SnnInsight.distance(w, k);
                if (d < bestD) {
                    best = k;
                    bestD = d;
                }
            }
            if (bestD <= (w.length() >= 8 ? 2 : 1)) {
                return best;
            }
        }
        return null;
    }

    public static Understanding understand(String question, Collection<String> known, Predicate<String> isFile) {
        final List<String> because = new ArrayList<>();
        // files, as typed (their case kept)
        final List<String> files = new ArrayList<>();
        final Matcher fm = FILE.matcher(question);
        while (fm.find()) {
            final String f = fm.group().replaceAll("^[\"']|[\"'.,;:]+$", "");
            if (isFile.test(f) && !files.contains(f)) {
                files.add(f);
            }
        }
        final String norm = normalize(question);
        final String text = " " + norm + " ";
        final List<String> words = new ArrayList<>(List.of(norm.split(" ")));
        // two words that make one module: "pythia 8", "geant 4"
        for (int k = 0; k + 1 < words.size(); k++) {
            if (words.get(k + 1).matches("\\d") && module(words.get(k) + words.get(k + 1), known) != null) {
                words.set(k, words.get(k) + words.get(k + 1));
                words.remove(k + 1);
            }
        }
        final List<String> modules = new ArrayList<>();
        final List<Integer> at = new ArrayList<>();
        final Set<String> fileWords = new LinkedHashSet<>();
        for (String f : files) {
            fileWords.add(normalize(f));
        }
        for (int k = 0; k < words.size(); k++) {
            final String w = words.get(k);
            if (fileWords.stream().anyMatch(f -> f.contains(w) && w.contains("."))) {
                continue;
            }
            final String m = module(w, known);
            if (m != null && !modules.contains(m)) {
                modules.add(m);
                at.add(k);
            }
        }
        String language = null;
        for (int k = 0; k < words.size(); k++) {
            final String w = words.get(k);
            final String prev = k > 0 ? words.get(k - 1) : "";
            if (LANGUAGES.containsKey(w) && (!w.equals("java") || List.of("in", "with", "from", "using").contains(prev))) {
                language = LANGUAGES.get(w);
            }
        }
        if (text.contains(" root macro ")) {
            language = "root";
        }
        // avoid and via
        final List<String> avoid = new ArrayList<>();
        final List<String> via = new ArrayList<>();
        for (int i = 0; i < modules.size(); i++) {
            final int k = at.get(i);
            final String before = String.join(" ", words.subList(Math.max(0, k - 3), k));
            if (before.matches(".*\\b(without|avoid|avoiding|except|not through|not via|skipping|no)\\b.*")) {
                avoid.add(modules.get(i));
            } else if (before.matches(".*\\b(via|through|by way of|passing through)\\b.*")) {
                via.add(modules.get(i));
            }
        }
        final List<String> main = new ArrayList<>(modules);
        main.removeAll(avoid);
        main.removeAll(via);
        // from and to, when said
        final Matcher ft = Pattern.compile("(?:\\b(?:from|between)\\s+)?(\\S+)\\s+(?:(?:to|and|into|onto)\\b|->)\\s*(\\S+)").matcher(norm);
        boolean directed = false;
        while (ft.find() && !directed) {
            final String a = module(ft.group(1), known);
            final String b = module(ft.group(2), known);
            if (a != null && b != null && !a.equals(b) && !avoid.contains(a) && !avoid.contains(b)) {
                main.remove(a);
                main.remove(b);
                main.add(0, b);
                main.add(0, a);
                because.add("from " + a + " to " + b);
                directed = true;
            }
        }
        int top = 0;
        final Matcher tm = Pattern.compile("\\b(?:top|the|best)\\s+(\\d{1,2})\\b|\\b(\\d{1,2})\\s+(?:paths|pipelines|routes|best|ways)\\b")
            .matcher(norm);
        if (tm.find()) {
            top = Integer.parseInt(tm.group(1) != null ? tm.group(1) : tm.group(2));
        }

        // the intent: the words, then the shape of the question
        final Map<String, Double> score = new LinkedHashMap<>();
        final Map<String, List<String>> heard = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Double>> e : INTENTS.entrySet()) {
            double s = 0;
            for (Map.Entry<String, Double> p : e.getValue().entrySet()) {
                final String ph = p.getKey();
                final boolean hit = ph.matches("[a-z0-9' +]+") ? text.contains(" " + ph + " ") : text.contains(ph);
                if (hit) {
                    s += p.getValue();
                    heard.computeIfAbsent(e.getKey(), x -> new ArrayList<>()).add(ph);
                }
            }
            score.put(e.getKey(), s);
        }
        final boolean lockFile = files.stream().anyMatch(f -> f.toLowerCase(Locale.ROOT).endsWith(".snnlock"));
        final boolean program = files.stream().anyMatch(f -> !f.toLowerCase(Locale.ROOT).endsWith(".snnlock"));
        if (main.size() >= 2) {
            score.merge("path", directed ? 2.5 : 1.0, Double::sum);
            score.merge("where", 0.5, Double::sum);
        }
        if (main.size() == 1) {
            score.merge("versions", 0.6, Double::sum);
            score.merge("impact", 0.4, Double::sum);
            score.merge("twins", 0.3, Double::sum);
            score.merge("path", -2.0, Double::sum);
        }
        if (main.isEmpty()) {
            score.merge("path", -3.0, Double::sum);
            score.merge("impact", -2.0, Double::sum);
            score.merge("twins", -2.0, Double::sum);
            score.merge("versions", -1.0, Double::sum);
        }
        if (lockFile) {
            score.merge("verify", 4.0, Double::sum);
        }
        if (program) {
            for (String i : List.of("lint", "cite", "methods", "passport", "lock", "run", "suggest")) {
                score.merge(i, 0.8, Double::sum);
            }
            score.merge("where", 0.3, Double::sum);
            score.merge("passport", 0.4, Double::sum);
            for (String i : List.of("path", "impact", "twins", "versions", "status", "grow", "anatomy", "snapshot", "diff", "map")) {
                score.merge(i, -1.0, Double::sum);
            }
        } else {
            for (String i : List.of("lint", "methods", "passport", "lock", "run", "suggest")) {
                score.merge(i, -2.5, Double::sum);
            }
            score.merge("verify", lockFile ? 0 : -2.5, Double::sum);
        }
        if (language != null) {
            score.merge("code", 0.7, Double::sum);
        }
        final List<Map.Entry<String, Double>> ranked = new ArrayList<>(score.entrySet());
        ranked.sort(Comparator.comparingDouble((Map.Entry<String, Double> e) -> -e.getValue()).thenComparing(Map.Entry::getKey));
        String intent = ranked.get(0).getValue() > 0.5 ? ranked.get(0).getKey() : null;
        if (intent == null) {                   // nothing heard: what the question holds decides
            intent = lockFile ? "verify" : program ? "passport" : main.size() >= 2 ? "path" : main.size() == 1 ? "versions" : "help";
            because.add("no command word heard: read from what the question holds");
        } else if (heard.containsKey(intent)) {
            because.add("heard \"" + String.join("\", \"", heard.get(intent)) + "\"");
        }
        final double first = Math.max(0, ranked.get(0).getValue());
        final double second = ranked.size() > 1 ? Math.max(0, ranked.get(1).getValue()) : 0;
        final double confidence = first <= 0 ? 0.3 : first / (first + second + 0.5);
        if (!modules.isEmpty()) {
            because.add("modules: " + String.join(", ", modules));
        }
        if (language != null) {
            because.add("language: " + SnnInsight.languageTitle(language));
        }
        if (!files.isEmpty()) {
            because.add("file: " + String.join(", ", files));
        }
        final String command = command(intent, main, avoid, via, language, files, top);
        final List<String> others = new ArrayList<>();
        for (int k = 1; k < ranked.size() && others.size() < 2; k++) {
            final Map.Entry<String, Double> e = ranked.get(k);
            if (e.getValue() > 0.5 && e.getValue() >= 0.6 * first && !e.getKey().equals(intent)) {
                final String c = command(e.getKey(), main, avoid, via, language, files, top);
                if (!c.equals(command)) {
                    others.add(c);
                }
            }
        }
        return new Understanding(command, intent, confidence, because, others);
    }

    private static String command(String intent, List<String> mods, List<String> avoid, List<String> via, String language,
                                  List<String> files, int top) {
        final String file = files.stream().filter(f -> !f.toLowerCase(Locale.ROOT).endsWith(".snnlock")).findFirst().orElse(null);
        final String lock = files.stream().filter(f -> f.toLowerCase(Locale.ROOT).endsWith(".snnlock")).findFirst().orElse(null);
        final String first = mods.isEmpty() ? "" : mods.get(0);
        final String lang = language == null || language.equals("cmake") || language.equals("root") ? "" : " --lang " + language;
        final String q = file == null ? "" : file.contains(" ") ? " \"" + file + "\"" : " " + file;
        return switch (intent) {
            case "path" -> {
                final StringBuilder s = new StringBuilder(":snn path ").append(String.join(" ", mods)).append(lang);
                if (!via.isEmpty()) {
                    s.append(" --via ").append(String.join(",", via));
                }
                if (!avoid.isEmpty()) {
                    s.append(" --avoid ").append(String.join(",", avoid));
                }
                if (top > 0) {
                    s.append(" --top ").append(top);
                }
                yield s.toString();
            }
            case "where" -> file != null ? ":snn where" + q : ":snn where " + String.join(" ", mods);
            case "versions" -> (":snn versions " + first).trim();
            case "impact" -> mods.isEmpty() ? ":snn anatomy" : ":snn impact " + first;
            case "twins" -> (":snn twins " + first).trim();
            case "code" -> ":snn code " + (language == null ? "cpp" : language.equals("java") || language.equals("fortran") ? "cpp" : language);
            case "config" -> mods.isEmpty() ? ":snn config root" : ":snn config " + String.join(" ", mods);
            case "env" -> (":snn env " + String.join(" ", mods)).trim();
            case "lint", "methods", "passport", "lock", "run", "suggest" -> file == null ? ":snn help" : ":snn " + intent + q;
            case "cite" -> file != null ? ":snn cite" + q : mods.isEmpty() ? ":snn help" : ":snn cite " + String.join(" ", mods);
            case "verify" -> lock != null ? ":snn verify " + lock : file != null ? ":snn verify" + q : ":snn help";
            case "think" -> mods.isEmpty() ? ":snn dream" : ":snn think " + String.join(" ", mods);
            case "similar" -> mods.isEmpty() ? ":snn mind" : ":snn similar " + first;
            default -> ":snn " + intent;
        };
    }
}
