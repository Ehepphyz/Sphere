package com.sphere.core.commands;

import com.sphere.core.fs.WorkingDirectory;
import com.sphere.core.snn.Snn;
import com.sphere.core.snn.SnnAsk;
import com.sphere.core.snn.SnnBrain;
import com.sphere.core.snn.SnnInsight;
import com.sphere.core.snn.SnnMind;
import com.sphere.core.snn.SnnPulse;
import com.sphere.core.snn.SnnScience;
import com.sphere.core.snn.SnnSpike;
import com.sphere.core.snn.SnnTime;
import com.sphere.utils.AppLogger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The Sphere Neural Network's brain, and the network at the service of research: the ':snn' commands that reason on
 * the network itself (its best pipelines and how likely each is to work, its anatomy, what a module's loss reaches,
 * what can stand in for it, the synapses it lacks, its map, its pulse, the numbers it agrees on, its history), those
 * that serve the research done with it (a lint that knows physics, the references to cite, the methods paragraph of a
 * paper, lock files and their verification, an analysis's passport), and a question in English or French read as any
 * of them. Everything here is computed in Java from what the platforms wrote: nothing is started.
 */
final class SnnBrainCommands {

    private SnnBrainCommands() {
    }

    /** The subcommands defined here (for ':snn' to understand them mistyped). */
    static final List<String> NAMES = List.of("path", "anatomy", "impact", "twins", "grow", "map", "draw", "pulse", "agree", "snapshot",
        "diff", "ask", "lint", "cite", "methods", "lock", "verify", "passport", "dream", "think", "similar", "mind", "brain");

    static void register() {
        CommandDefinitions.register(":snn path", "The K best pipelines from one module to another (Yen's algorithm on a cost that says why: "
            + "languages, platforms, what the network learned, the last check), each with how likely it is to work (Beta posteriors); with "
            + "three modules or more, the cheapest way to wire them all (a Steiner tree). Usage: :snn path <from> <to> [more modules] "
            + "[--lang cpp|python|julia|java] [--via a,b] [--avoid c,d] [--top K] [--why]", SnnBrainCommands::path);
        CommandDefinitions.register(":snn anatomy", "The network's anatomy: where data ends up (PageRank), its crossroads (betweenness), "
            + "the modules and synapses it cannot lose (articulation points, bridges), its innermost core, its regions (Louvain)", SnnBrainCommands::anatomy);
        CommandDefinitions.register(":snn impact", "What a module's loss or upgrade reaches: what it feeds and is fed by, what is cut off "
            + "without it, the pipelines lost, what can stand in for it, your programs and graphs using it. Usage: :snn impact <module>",
            SnnBrainCommands::impact);
        CommandDefinitions.register(":snn twins", "Modules that can stand in for one another (FastJet, JetReconstruction.jl and Sphere's "
            + "Java FastJet; Minuit2 and iminuit; Pythia and Herwig for a modeling uncertainty...). Usage: :snn twins [module]", SnnBrainCommands::twins);
        CommandDefinitions.register(":snn grow", "The synapses the network lacks, by link prediction: shared neighbors (Adamic-Adar), "
            + "modules fired together, couplings the HEP ecosystem is known for. Usage: :snn grow [how many]", SnnBrainCommands::grow);
        CommandDefinitions.register(":snn map", "The network drawn in layers, data flowing down; or written for Graphviz or Mermaid. "
            + "Usage: :snn map [--dot [file.dot]] [--mermaid [file.mmd]]", SnnBrainCommands::map);
        CommandDefinitions.register(":snn draw", "The network drawn into an SVG or PNG, every way the brain's window draws it: in layers, "
            + "organic (stress majorization), radial around a module, a ring of regions with bundled synapses, the lanes of the physics "
            + "chain, a matrix, or auto (every layout measured, the clearest kept, and why); colored by region, physics domain, PageRank, "
            + "betweenness, k-core, platform or health. Usage: :snn draw [--layout layers|organic|radial|ring|lanes|matrix|auto] "
            + "[--color region|domain|pagerank|betweenness|core|platform|health] [--size pagerank|betweenness|degree|uniform] "
            + "[--edges curved|straight|bundled] [--focus module] [--hulls] [--no-labels] [--no-unwired] [--no-critical] [--no-legend] "
            + "[--dark] [--svg [file.svg]] [--png [file.png]] [--scale 2]", SnnBrainCommands::draw);
        CommandDefinitions.register(":snn pulse", "The network's health, platform by platform: a score out of 100 and every point lost, "
            + "with why", SnnBrainCommands::pulse);
        CommandDefinitions.register(":snn agree", "The numbers the last checks computed, held to one another across languages and "
            + "platforms: bit for bit, within a few ulp, or apart", SnnBrainCommands::agree);
        CommandDefinitions.register(":snn snapshot", "Write down the network as every platform holds it (one is taken at each ':snn detect'). "
            + "Usage: :snn snapshot [label] | list", SnnBrainCommands::snapshot);
        CommandDefinitions.register(":snn diff", "What changed in the network: modules added, removed, upgraded, downgraded, moved, "
            + "languages gained or lost. Usage: :snn diff [from] [to]   (snapshots: last, -1, #3, a label, now)", SnnBrainCommands::diff);
        CommandDefinitions.register(":snn ask", "A question to the network, in plain English, read as its command and run. "
            + "Usage: :snn ask <question>   e.g. :snn ask how do I get from pythia8 to pyhf in python without root", SnnBrainCommands::ask);
        CommandDefinitions.register(":snn lint", "The pitfalls of HEP programs, read by a lint that knows physics (phi from atan, "
            + "unwrapped delta phi, jets outliving their ClusterSequence, GeV given to Geant4's MeV, units, ROOT ownership, seeds...). "
            + "Usage: :snn lint <file>", SnnBrainCommands::lint);
        CommandDefinitions.register(":snn cite", "The papers to cite for a program, a graph or modules: every module and method used, each "
            + "with why. Usage: :snn cite <file|graph|modules> [--bib [file.bib]] [--inspire]", SnnBrainCommands::cite);
        CommandDefinitions.register(":snn methods", "The methods paragraph of a paper, written from what a program or graph really does, "
            + "with versions and citations. Usage: :snn methods <file|graph> [--tex [file.tex]]", SnnBrainCommands::methods);
        CommandDefinitions.register(":snn lock", "Lock a program: its fingerprint, every module's version and installation, its physics, "
            + "beside it in <file>.snnlock. Usage: :snn lock <file> [--force]", SnnBrainCommands::lock);
        CommandDefinitions.register(":snn verify", "Hold the network to a lock: can the result still be reproduced, and what may differ. "
            + "Usage: :snn verify <file.snnlock | file>", SnnBrainCommands::verify);
        CommandDefinitions.register(":snn passport", "An analysis's passport: modules, where it runs, its data flow, its physics, the lint, "
            + "the methods paragraph, the references and its lock, in one Markdown page. Usage: :snn passport <file|graph>", SnnBrainCommands::passport);
        CommandDefinitions.register(":snn dream", "The network dreams: it replays your programs and graphs in order (spike-timing-dependent "
            + "plasticity) and learns the state of each neuron from its API and its synapses (message passing, Adam, gradients checked), "
            + "validated by cross-validation. Usage: :snn dream [--folds K] [--epochs N]", SnnBrainCommands::dream);
        CommandDefinitions.register(":snn think", "The network thinks in spikes: leaky integrate-and-fire neurons driven from the modules "
            + "given; the wave shows the pipeline in order, the way each neuron was reached, and where the thoughts meet. "
            + "Usage: :snn think <modules> [--steps N]", SnnBrainCommands::think);
        CommandDefinitions.register(":snn similar", "The neurons that fire alike with a module: the closest learned states, and the words "
            + "their APIs share. Usage: :snn similar <module>", SnnBrainCommands::similar);
        CommandDefinitions.register(":snn mind", "The network's mind seen in a plane: every neuron's learned state along its two principal axes",
            SnnBrainCommands::mind);
        CommandDefinitions.register(":snn brain", "The Sphere Neural Network in its window: the network drawn and alive, its pipelines, "
            + "its mind, its thoughts in spikes, its health, its history, the research tools and its questions, all with the mouse",
            SnnBrainCommands::brain);
    }

    private static void brain(String input, CommandExecutionContext ctx) {
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            AppLogger.warn("The brain's window needs a display: every one of its views is a ':snn' command too (':snn help').");
            return;
        }
        com.sphere.core.snn.graph.BrainWindow.open();
        AppLogger.info("Sphere Neural Network: the brain's window opens.");
    }

    // ------------------------------------------------------------------
    // Words, flags, modules
    // ------------------------------------------------------------------

    /** The words of a command and its --flags. */
    record Opts(List<String> words, Map<String, String> flags) {
        String flag(String k) {
            return flags.get(k);
        }

        boolean has(String k) {
            return flags.containsKey(k);
        }
    }

    private static final Pattern TOKEN = Pattern.compile("\"([^\"]*)\"|'([^']*)'|(\\S+)");

    static List<String> tokens(String s) {
        final List<String> out = new ArrayList<>();
        final Matcher m = TOKEN.matcher(s == null ? "" : s);
        while (m.find()) {
            out.add(m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3));
        }
        return out;
    }

    /** Flags in 'valued' take the next word; those in 'optional' take it when it names a file. */
    static Opts opts(String rest, Set<String> valued, Set<String> optional) {
        final List<String> t = tokens(rest);
        final List<String> words = new ArrayList<>();
        final Map<String, String> flags = new LinkedHashMap<>();
        for (int k = 0; k < t.size(); k++) {
            final String w = t.get(k);
            if (w.startsWith("--") && w.length() > 2) {
                String name = w.substring(2);
                String value = "";
                if (name.contains("=")) {
                    value = name.substring(name.indexOf('=') + 1);
                    name = name.substring(0, name.indexOf('='));
                } else if (valued.contains(name) && k + 1 < t.size()) {
                    value = t.get(++k);
                } else if (optional.contains(name) && k + 1 < t.size() && !t.get(k + 1).startsWith("--") && t.get(k + 1).contains(".")) {
                    value = t.get(++k);
                }
                flags.put(name.toLowerCase(Locale.ROOT), value);
            } else {
                words.add(w);
            }
        }
        return new Opts(words, flags);
    }

    private static void line(String s) {
        AppLogger.raw(Snn.plain(s));
    }

    /** Modules as typed (comma or space separated), as the network names them; null (and said) when one is not a module. */
    private static List<String> modules(SnnBrain.Net net, List<String> words) {
        final List<String> out = new ArrayList<>();
        for (String w : words) {
            for (String part : w.split(",")) {
                if (part.isBlank()) {
                    continue;
                }
                final String id = net.resolve(part.trim());
                if (id == null) {
                    AppLogger.warn("'" + part + "' is no module of the network (':snn status' lists them, ':snn map' draws them)");
                    return null;
                }
                if (!id.equals(Snn.neuronId(part.trim()))) {
                    AppLogger.info("'" + part.trim() + "' read as " + id);
                }
                if (!out.contains(id)) {
                    out.add(id);
                }
            }
        }
        return out;
    }

    private static String language(String given) {
        if (given == null || given.isBlank()) {
            return null;
        }
        final String l = given.toLowerCase(Locale.ROOT);
        final String id = switch (l) {
            case "c++", "cpp", "cxx", "c" -> "cpp";
            case "py", "python", "python3" -> "python";
            case "jl", "julia" -> "julia";
            case "java" -> "java";
            case "fortran", "f90" -> "fortran";
            default -> null;
        };
        if (id == null) {
            AppLogger.warn("'" + given + "' is no language of the network: cpp, python, julia, java or fortran");
        }
        return id;
    }

    private static int number(String s, int fallback) {
        try {
            return s == null || s.isBlank() ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** A file as typed, or a graph by name in the network's graphs folder. */
    private static Path file(String given) {
        final java.io.File f = Handlers.resolve(given);
        if (f.isFile()) {
            return f.toPath();
        }
        final Path graphs = Snn.folder().resolve("graphs");
        for (Path p : List.of(graphs.resolve(given), graphs.resolve(given + ".snng"), graphs.resolve("examples").resolve(given),
            graphs.resolve("examples").resolve(given + ".snng"))) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    private static SnnScience.Reading reading(String command, String usage, List<String> words) {
        if (words.isEmpty()) {
            Handlers.usage(usage);
            return null;
        }
        final Path p = file(String.join(" ", words));
        if (p == null) {
            AppLogger.warn(command + ": no file '" + String.join(" ", words) + "' (from " + WorkingDirectory.get() + ")");
            return null;
        }
        try {
            return SnnScience.read(p);
        } catch (IOException | RuntimeException e) {
            AppLogger.error(command + ": " + p.getFileName() + " cannot be read: " + e.getMessage());
            return null;
        }
    }

    private static String stem(Path p) {
        final String n = p.getFileName().toString();
        return n.contains(".") ? n.substring(0, n.lastIndexOf('.')) : n;
    }

    private static boolean write(Path target, String text, boolean overwrite, String what) {
        try {
            if (Files.exists(target) && !overwrite) {
                AppLogger.warn(target + " exists: it was left as it is (--force writes over it).");
                return false;
            }
            Files.writeString(target, text, StandardCharsets.UTF_8);
            AppLogger.success(what + ": " + target);
            return true;
        } catch (IOException e) {
            AppLogger.error("snn: " + target + " cannot be written: " + e.getMessage());
            return false;
        }
    }

    private static void priors(SnnBrain.Net net) {
        if (net.declaredOnly()) {
            line("  No platform has been read yet: this is the network's own catalog of synapses, nothing known installed"
                + " (':snn detect' reads them).");
        } else if (!net.checkedAny() && net.runs() == 0) {
            line("  The likelihoods are the network's priors until ':snn check' runs its synapses and ':snn run' its programs.");
        }
    }

    // ------------------------------------------------------------------
    // The brain
    // ------------------------------------------------------------------

    private static void path(String input, CommandExecutionContext ctx) {
        final Opts o = opts(Handlers.args(input, ":snn path"), Set.of("lang", "top", "via", "avoid"), Set.of());
        if (o.words().size() < 2) {
            Handlers.usage(":snn path <from> <to> [more modules] [--lang cpp|python|julia|java] [--via a,b] [--avoid c,d] [--top K] [--why]"
                + "   e.g. :snn path pythia8 pyhf --lang python --top 3");
            return;
        }
        MlCommands.background("snn-path", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            final List<String> mods = modules(net, o.words());
            final List<String> via = o.has("via") ? modules(net, List.of(o.flag("via"))) : List.of();
            final List<String> avoid = o.has("avoid") ? modules(net, List.of(o.flag("avoid"))) : List.of();
            if (mods == null || via == null || avoid == null) {
                return;
            }
            final String lang = language(o.flag("lang"));
            if (o.has("lang") && lang == null) {
                return;
            }
            final boolean why = o.has("why");
            final String in = lang == null ? "" : " for a program in " + SnnInsight.languageTitle(lang);
            if (mods.size() > 2) {
                steiner(net, mods, lang, in, why);
                return;
            }
            final String a = mods.get(0);
            final String b = mods.get(1);
            if (a.equals(b)) {
                AppLogger.warn("snn path: " + a + " to itself is no pipeline");
                return;
            }
            final int top = Math.max(1, Math.min(12, number(o.flag("top"), 3)));
            final List<SnnBrain.Pipeline> ps = SnnBrain.pipelines(net, a, b, lang, top, avoid, via);
            if (ps.isEmpty()) {
                AppLogger.warn("No synapse leads from " + a + " to " + b + in + (avoid.isEmpty() ? "" : ", avoiding " + String.join(", ", avoid))
                    + (via.isEmpty() ? "" : ", through " + String.join(", ", via)) + ".");
                if (!avoid.isEmpty() || !via.isEmpty()) {
                    // what made it impossible: the modules avoided that every route needs
                    final List<SnnBrain.Pipeline> free = SnnBrain.pipelines(net, a, b, lang, 1, List.of(), List.of());
                    if (!free.isEmpty()) {
                        // a module avoided is needed when letting it alone back in opens a route
                        final List<String> needed = avoid.stream().filter(x -> !SnnBrain.pipelines(net, a, b, lang, 1,
                            avoid.stream().filter(y -> !y.equals(x)).toList(), via).isEmpty()).toList();
                        line("  Without those conditions: " + free.get(0).chain() + (needed.isEmpty() ? ""
                            : "   (every route from " + a + " to " + b + " goes through " + String.join(", ", needed) + ")"));
                    }
                }
                final List<SnnBrain.Pipeline> back = SnnBrain.pipelines(net, b, a, lang, 1, avoid, List.of());
                if (!back.isEmpty()) {
                    line("  The other way round there is: " + back.get(0).chain() + "   (':snn path " + b + " " + a + "')");
                }
                for (String end : List.of(a, b)) {
                    final List<SnnBrain.Twin> t = SnnBrain.twins(net, end);
                    if (!t.isEmpty()) {
                        line("  Stand-ins for " + end + ": " + String.join(", ", t.stream().map(SnnBrain.Twin::module).toList()));
                    }
                }
                return;
            }
            AppLogger.result((ps.size() == 1 ? "The best pipeline" : "The " + ps.size() + " best pipelines") + " from " + a + " to " + b + in
                + (via.isEmpty() ? "" : ", through " + String.join(", ", via)) + (avoid.isEmpty() ? "" : ", avoiding " + String.join(", ", avoid))
                + " (Yen's K shortest paths; how likely each works: Beta posteriors, 4000 draws):");
            int k = 1;
            for (SnnBrain.Pipeline p : ps) {
                final Snn.Placement place = Snn.place(lang, p.nodes(), Snn.side());
                line(String.format(Locale.ROOT, "  %d. %s", k++, p.chain()));
                line(String.format(Locale.ROOT, "     cost %.2f · works %.0f%% (90%%: %.0f-%.0f%%) · runs on %s%s", p.cost(), 100 * p.p(),
                    100 * p.low(), 100 * p.high(), place.scores().isEmpty() ? "no platform" : place.summary(),
                    place.missing().isEmpty() ? "" : (lang == null ? " · installed nowhere: " : " · reached in "
                        + SnnInsight.languageTitle(lang) + " nowhere: ") + String.join(", ", place.missing())));
                for (SnnBrain.Step s : p.steps()) {
                    step(s, why);
                }
            }
            priors(net);
        });
    }

    private static void step(SnnBrain.Step s, boolean why) {
        final String hop = s.arc().from() + (s.arc().synapse().both() ? " ⇄ " : " → ") + s.arc().to();
        final List<String> said = s.why().stream().filter(w -> !w.startsWith("in ")).toList();
        line(String.format(Locale.ROOT, "       %-28s %s%s", hop, s.arc().synapse().what(),
            why || said.isEmpty() ? "" : "   [" + String.join("; ", said.subList(0, Math.min(2, said.size()))) + "]"));
        if (why) {
            for (String w : s.why()) {
                line("           · " + w);
            }
            line(String.format(Locale.ROOT, "           · cost %.2f; works with p = %.2f (Beta %.1f, %.1f)", s.cost(), s.p(), s.alpha(), s.beta()));
        }
    }

    private static void steiner(SnnBrain.Net net, List<String> mods, String lang, String in, boolean why) {
        final SnnBrain.Tree t = SnnBrain.steiner(net, mods, lang);
        if (t.steps().isEmpty()) {
            AppLogger.warn("No synapse joins " + String.join(", ", mods) + in + ".");
            return;
        }
        AppLogger.result("The cheapest wiring of " + String.join(", ", mods) + in + " (a Steiner tree over the network, after Kou, Markowsky"
            + " and Berman):");
        for (SnnBrain.Step s : t.steps()) {
            step(s, why);
        }
        if (!t.implied().isEmpty()) {
            line("  Needed between them: " + String.join(", ", t.implied()) + " (no one named them: the wiring goes through them)");
        }
        if (!t.unreached().isEmpty()) {
            line("  Not reached: " + String.join("; ", t.unreached()));
        }
        final List<String> all = new ArrayList<>(t.terminals());
        all.addAll(t.implied());
        final Snn.Placement place = Snn.place(lang, all, Snn.side());
        line(String.format(Locale.ROOT, "  cost %.2f · works %.0f%% · runs on %s", t.cost(), 100 * t.p(),
            place.scores().isEmpty() ? "no platform" : place.summary()));
        priors(net);
    }

    private static void anatomy(String input, CommandExecutionContext ctx) {
        MlCommands.background("snn-anatomy", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            final SnnBrain.Anatomy a = SnnBrain.anatomy(net);
            AppLogger.result(String.format(Locale.ROOT, "The network's anatomy: %d neurons, %d synapses, %d neurons wired; %d regions"
                + " (modularity %.2f)", net.nodes.size(), net.synapses.size(), net.wired().size(), a.communities().size(), a.modularity()));
            line("  Where data ends up (PageRank, links weighing more the more their ends ran together):");
            ranked(a.pagerank(), 8);
            line("  The crossroads (betweenness: the share of shortest routes going through):");
            ranked(a.betweenness(), 8);
            if (a.articulation().isEmpty()) {
                line("  No single module splits the network.");
            } else {
                line("  What it cannot lose (articulation points: without one, the network falls apart):");
                for (String m : a.articulation()) {
                    final SnnBrain.Impact im = SnnBrain.impact(net, m);
                    line(String.format(Locale.ROOT, "    %-18s cuts off %s", m, String.join(" | ", im.cutOff().stream()
                        .map(g -> String.join(", ", g.subList(0, Math.min(6, g.size()))) + (g.size() > 6 ? ", …" : "")).toList())));
                }
            }
            if (!a.bridges().isEmpty()) {
                line("  Single synapses holding parts together (bridges): " + String.join(", ", a.bridges().stream().map(SnnBrain.Synapse::id).toList()));
            }
            line("  Its regions (Louvain communities, each named after its most central module):");
            for (List<String> c : a.communities()) {
                line(String.format(Locale.ROOT, "    ● %-14s %2d  %s", a.name(c), c.size(), String.join(", ", c)));
            }
            final int k = a.core().values().stream().max(Integer::compare).orElse(0);
            if (k > 1) {
                line("  Its innermost core (k = " + k + ": each module there joined to at least " + k + " others there): "
                    + String.join(", ", a.core().entrySet().stream().filter(e -> e.getValue() == k).map(Map.Entry::getKey).toList()));
            }
            if (!a.unwired().isEmpty()) {
                line("  Not wired yet (" + a.unwired().size() + "): " + String.join(", ", a.unwired().subList(0, Math.min(16, a.unwired().size())))
                    + (a.unwired().size() > 16 ? ", …" : "") + "   (':snn grow' proposes synapses)");
            }
            priors(net);
        });
    }

    private static void ranked(Map<String, Double> values, int n) {
        final List<Map.Entry<String, Double>> e = new ArrayList<>(values.entrySet());
        e.sort(Comparator.comparingDouble((Map.Entry<String, Double> x) -> -x.getValue()).thenComparing(Map.Entry::getKey));
        final double max = e.isEmpty() ? 1 : Math.max(1e-12, e.get(0).getValue());
        for (Map.Entry<String, Double> x : e.subList(0, Math.min(n, e.size()))) {
            line(String.format(Locale.ROOT, "    %-18s %.3f  %s", x.getKey(), x.getValue(), "▇".repeat((int) Math.round(20 * x.getValue() / max))));
        }
    }

    private static void impact(String input, CommandExecutionContext ctx) {
        final List<String> w = tokens(Handlers.args(input, ":snn impact"));
        if (w.isEmpty()) {
            Handlers.usage(":snn impact <module>   e.g. :snn impact fastjet");
            return;
        }
        MlCommands.background("snn-impact", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            final List<String> mods = modules(net, w.subList(0, 1));
            if (mods == null) {
                return;
            }
            final String m = mods.get(0);
            final SnnBrain.Impact im = SnnBrain.impact(net, m);
            final Map<String, String> v = net.versions(m);
            AppLogger.result("What '" + m + "' reaches" + (v.isEmpty() ? " (installed on no platform)" : " (" + String.join(", ",
                v.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList()) + ")") + ":");
            line("  It feeds     " + byDepth(im.downstream()));
            line("  It is fed by " + byDepth(im.upstream()));
            final double lost = im.pipelines() == 0 ? 0 : 100.0 * im.pipelinesLost() / im.pipelines();
            line("  Without it   " + (im.articulation() ? "the network splits; cut off: " + String.join(" | ", im.cutOff().stream()
                .map(g -> String.join(", ", g)).toList()) : "the network holds together")
                + String.format(Locale.ROOT, "; %d of the %d pipelines between other modules are lost (%.0f%%)", im.pipelinesLost(), im.pipelines(), lost));
            if (!im.bridges().isEmpty()) {
                line("  Bridges      " + String.join(", ", im.bridges().stream().map(SnnBrain.Synapse::id).toList()) + " (each the only way through)");
            }
            if (!im.standIns().isEmpty()) {
                line("  Stand-ins    " + String.join(" · ", im.standIns().stream().map(t -> t.module() + (t.held() ? " ✓" : " (not installed)")
                    + " — " + t.why()).toList()));
            }
            final List<String> work = yourWork(m);
            line("  Your work    " + (work.isEmpty() ? "no program or graph of yours names it (Sphere's graphs, the console's folder, WorkSpace, snippets)"
                : work.size() + " using it: " + String.join("; ", work.subList(0, Math.min(12, work.size()))) + (work.size() > 12 ? "; …" : "")));
            final boolean physics = Set.of("pythia8", "herwig", "madgraph", "geant4", "delphes", "lhapdf", "golem95", "vecgeom", "thepeg").contains(m);
            line("  Upgrading it " + (physics ? "can change the physics itself (a generator, a simulation or PDFs): " : "")
                + "':snn lock' the programs above first, ':snn verify' them after.");
        });
    }

    private static String byDepth(Map<String, Integer> reached) {
        if (reached.isEmpty()) {
            return "nothing";
        }
        final TreeMap<Integer, List<String>> by = new TreeMap<>();
        reached.forEach((k, d) -> by.computeIfAbsent(d, x -> new ArrayList<>()).add(k));
        final List<String> parts = new ArrayList<>();
        by.forEach((d, ms) -> parts.add(String.join(", ", ms) + " (" + d + ")"));
        return String.join(" · ", parts);
    }

    private static final Set<String> SKIP = Set.of("bin", "config", "src", ".git", "node_modules", "__pycache__", "build", "plots",
        "sessions", "themes", "variables", "rootbackend", "history", "pycache", "home", "golem95", "julia", "cmake", "pkgconfig");
    private static final Pattern WORK = Pattern.compile("(?i).*\\.(snng|cpp|cc|cxx|c|h|hh|hpp|py|ipynb|jl|f90|cmnd|mac)$");

    /** The folders the user's programs and graphs are in: Sphere's graphs, the console's folder, WorkSpace and snippets. */
    private static List<Path> workRoots() {
        final List<Path> roots = new ArrayList<>();
        for (Path p : List.of(Snn.folder().resolve("graphs"), WorkingDirectory.get(), Path.of("WorkSpace").toAbsolutePath(),
            Path.of("snippets").toAbsolutePath())) {
            final Path n = p.toAbsolutePath().normalize();
            if (Files.isDirectory(n) && roots.stream().noneMatch(r -> n.startsWith(r))) {
                roots.add(n);
            }
        }
        return roots;
    }

    /** The user's programs and graphs (each once, at most 2500, none above 1 MB). */
    static List<Path> workFiles() {
        final List<Path> out = new ArrayList<>();
        final Set<Path> read = new java.util.HashSet<>();
        for (Path root : workRoots()) {
            try (Stream<Path> s = Files.walk(root, 6)) {
                s.filter(p -> {
                    for (Path part : root.relativize(p)) {
                        if (SKIP.contains(part.toString())) {
                            return false;
                        }
                    }
                    return Files.isRegularFile(p) && WORK.matcher(p.getFileName().toString()).matches();
                }).limit(2500).forEach(p -> {
                    try {
                        if (read.size() < 2500 && Files.size(p) <= 1 << 20 && read.add(p.toRealPath())) {
                            out.add(p);
                        }
                    } catch (IOException ignored) {
                        // gone since
                    }
                });
            } catch (IOException | RuntimeException e) {
                // a folder that cannot be read
            }
        }
        return out;
    }

    /** Programs and graphs of the user's naming a module. */
    private static List<String> yourWork(String module) {
        final List<String> out = new ArrayList<>();
        final List<Path> roots = workRoots();
        for (Path p : workFiles()) {
            try {
                final SnnScience.Reading r = SnnScience.read(p);
                final SnnScience.Evidence e = r.modules().get(module);
                if (e != null) {
                    final String where = r.language().equals("graph") ? " (" + e.text() + ")" : " (line " + e.line() + ")";
                    final Path root = roots.stream().filter(p::startsWith).findFirst().orElse(null);
                    out.add((root == null || root.getParent() == null ? p.toString() : root.getParent().relativize(p).toString()) + where);
                }
            } catch (IOException | RuntimeException ignored) {
                // not a program Sphere reads
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // The mind: dreaming, thinking, neurons alike, the mind seen
    // ------------------------------------------------------------------

    private static void dream(String input, CommandExecutionContext ctx) {
        final Opts o = opts(Handlers.args(input, ":snn dream"), Set.of("folds", "epochs"), Set.of());
        MlCommands.background("snn-dream", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            AppLogger.info("The network dreams: it replays your programs and graphs, then learns the state of each of its neurons...");
            final List<Path> files = workFiles();
            final SnnSpike.Replay replay = SnnSpike.replay(files);
            final int folds = Math.max(0, Math.min(10, number(o.flag("folds"), 5)));
            final int epochs = Math.max(50, Math.min(3000, number(o.flag("epochs"), 300)));
            final long t0 = System.nanoTime();
            final SnnMind.Mind mind = SnnMind.learn(net, folds, epochs);
            final double secs = (System.nanoTime() - t0) / 1e9;
            AppLogger.result("The network dreamed:");
            line("  Replayed      " + replay.programs() + " program" + (replay.programs() == 1 ? "" : "s") + " and " + replay.graphs() + " graph"
                + (replay.graphs() == 1 ? "" : "s") + " of yours (" + files.size() + " files read): " + replay.weights().size()
                + " directed weights (spike-timing-dependent plasticity: what is used first leads to what follows)");
            final List<Map.Entry<String, Double>> ways = new ArrayList<>(replay.weights().entrySet());
            ways.removeIf(e -> e.getValue() <= 0.2);
            ways.sort(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
            for (Map.Entry<String, Double> e : ways.subList(0, Math.min(8, ways.size()))) {
                final String[] ab = e.getKey().split(">", 2);
                final SnnBrain.Synapse s = net.between(ab[0], ab[1]);
                final String verdict = s == null ? "no synapse says so: a way of yours the network did not know"
                    : s.both() || s.from().equals(ab[0]) ? "as the network's synapse goes" : "the network's synapse goes the other way";
                line(String.format(Locale.ROOT, "                %-30s %+.2f  (%d time%s)  %s", ab[0] + " → " + ab[1], e.getValue(),
                    replay.seen().getOrDefault(e.getKey(), 0), replay.seen().getOrDefault(e.getKey(), 0) == 1 ? "" : "s", verdict));
            }
            line(String.format(Locale.ROOT, "  Learned       the state of %d neurons from their APIs, languages, platforms and synapses (%d joined pairs,"
                + " %d epochs of Adam, %.1f s)", mind.ids.size(), mind.joined, epochs, secs));
            if (!mind.curve.isEmpty()) {
                line(String.format(Locale.ROOT, "  Loss          %s  %.3f → %.3f", SnnMind.sparkline(mind.curve, 48), mind.curve.get(0),
                    mind.curve.get(mind.curve.size() - 1)));
            }
            if (!Double.isNaN(mind.auc)) {
                line(String.format(Locale.ROOT, "  Validated     %d folds: held-out synapses told from pairs never joined with an AUC of %.2f ± %.2f"
                    + " (shared neighbors alone: %.2f ± %.2f)", mind.folds, mind.auc, mind.aucStd, mind.heuristic, mind.heuristicStd));
            } else {
                line("  Validated     too few synapses to hold some out (':snn dream --folds 0' skips it)");
            }
            line(String.format(Locale.ROOT, "  Checked       its gradients, written by hand, held to finite differences: largest relative error %.1e",
                SnnMind.gradientCheck()));
            final List<Map.Entry<String, Double>> expect = mind.proposals(net, 6);
            if (!expect.isEmpty()) {
                line("  It now expects synapses it was never shown:");
                for (Map.Entry<String, Double> e : expect) {
                    final String[] ab = e.getKey().split("\\|");
                    final List<String> words = mind.shared(ab[0], ab[1]);
                    line(String.format(Locale.ROOT, "                %-30s p = %.2f%s", ab[0] + " — " + ab[1], e.getValue(),
                        words.isEmpty() ? "" : "   their APIs both speak of " + String.join(", ", words)));
                }
            }
            try {
                SnnMind.save(mind, replay.weights());
                line("  Kept in " + SnnMind.file() + ": ':snn think <modules>' thinks with it, ':snn similar <module>' and ':snn mind' show it.");
            } catch (IOException e) {
                AppLogger.error("snn dream: the mind cannot be kept: " + e.getMessage());
            }
        });
    }

    private static void think(String input, CommandExecutionContext ctx) {
        final Opts o = opts(Handlers.args(input, ":snn think"), Set.of("steps"), Set.of());
        if (o.words().isEmpty()) {
            Handlers.usage(":snn think <modules> [--steps N]   e.g. :snn think pythia8 pyhf");
            return;
        }
        MlCommands.background("snn-think", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            final List<String> mods = modules(net, o.words());
            if (mods == null) {
                return;
            }
            final SnnMind.Mind mind = SnnMind.current(net);
            final Map<String, Double> stdp = SnnMind.loadStdp();
            final int steps = Math.max(8, Math.min(200, number(o.flag("steps"), 36)));
            final SnnSpike.Thought th = SnnSpike.think(net, mind, stdp, mods, steps);
            AppLogger.result("The network thinks of " + String.join(", ", mods) + " (" + steps + " steps of spiking neurons; "
                + (stdp.isEmpty() ? "no replay yet: ':snn dream' teaches it the order of your programs" : stdp.size() + " weights from replays")
                + "):");
            for (String row : raster(th, 22)) {
                line(row);
            }
            final List<String> order = th.order().stream().filter(n -> !mods.contains(n)).toList();
            if (order.isEmpty()) {
                line("  Nothing else fired: no synapse leads anywhere from there.");
                return;
            }
            line("  The thought, in the order it went (each neuron with the way the first spike reached it):");
            for (String n : order.subList(0, Math.min(12, order.size()))) {
                final List<String> chain = th.chain(n);
                final String last = chain.size() > 1 ? chain.get(chain.size() - 2) : null;
                final boolean associative = last != null && net.between(last, n) == null;
                line(String.format(Locale.ROOT, "    t=%-3d %-18s %s%s", th.first().get(n), n, String.join(" → ", chain),
                    associative ? "   (by association: the mind finds them alike, no synapse joins them)" : ""));
            }
            if (!th.meeting().isEmpty()) {
                line("  Where the thoughts meet: " + String.join(", ", th.meeting()) + " -- driven first by the waves of "
                    + String.join(" and ", mods) + ": what joins them.");
            }
        });
    }

    /** The spikes of a thought as rows of text: the neurons in the order they first fired. */
    static List<String> raster(SnnSpike.Thought th, int rows) {
        final List<String> out = new ArrayList<>();
        final List<String> order = th.order();
        final StringBuilder ticks = new StringBuilder();
        for (int t = 0; t < th.steps(); t++) {
            ticks.append(t % 10 == 0 ? "┼" : t % 5 == 0 ? "+" : "─");
        }
        out.add(String.format(Locale.ROOT, "  %-20s %s  spikes", "time →", ticks));
        for (String n : order.subList(0, Math.min(rows, order.size()))) {
            final int i = th.neurons().indexOf(n);
            final StringBuilder s = new StringBuilder();
            for (int t = 0; t < th.steps(); t++) {
                s.append(th.spikes()[t][i] ? "│" : "·");
            }
            out.add(String.format(Locale.ROOT, "  %-20s %s  %d", (th.stimuli().contains(n) ? "* " : "  ") + n, s, th.count(n)));
        }
        if (order.size() > rows) {
            out.add("  … and " + (order.size() - rows) + " more neurons fired");
        }
        return out;
    }

    private static void similar(String input, CommandExecutionContext ctx) {
        final List<String> w = tokens(Handlers.args(input, ":snn similar"));
        if (w.isEmpty()) {
            Handlers.usage(":snn similar <module>   e.g. :snn similar fastjet");
            return;
        }
        MlCommands.background("snn-similar", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            final List<String> mods = modules(net, w.subList(0, 1));
            if (mods == null) {
                return;
            }
            final SnnMind.Mind mind = SnnMind.current(net);
            final String m = mods.get(0);
            AppLogger.result("Neurons that fire alike with " + m + " (the cosine of their learned states):");
            for (Map.Entry<String, Double> e : mind.similar(m, 10)) {
                final List<String> words = mind.shared(m, e.getKey());
                line(String.format(Locale.ROOT, "  %-18s %+.2f  %-11s %s%s", e.getKey(), e.getValue(), SnnMind.domain(e.getKey()),
                    net.between(m, e.getKey()) != null ? "joined by a synapse" : String.format(Locale.ROOT, "p(synapse) = %.2f", mind.affinity(m, e.getKey())),
                    words.isEmpty() ? "" : "; both speak of " + String.join(", ", words)));
            }
        });
    }

    private static void mind(String input, CommandExecutionContext ctx) {
        MlCommands.background("snn-mind", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            final SnnMind.Mind mind = SnnMind.current(net);
            final double[][] pl = mind.plane();
            final int width = 96;
            final int height = 26;
            double x0 = Double.MAX_VALUE;
            double x1 = -Double.MAX_VALUE;
            double y0 = Double.MAX_VALUE;
            double y1 = -Double.MAX_VALUE;
            for (double[] p : pl) {
                x0 = Math.min(x0, p[0]);
                x1 = Math.max(x1, p[0]);
                y0 = Math.min(y0, p[1]);
                y1 = Math.max(y1, p[1]);
            }
            final char[][] grid = new char[height][width];
            for (char[] row : grid) {
                Arrays.fill(row, ' ');
            }
            final List<String> hidden = new ArrayList<>();
            final Integer[] order = new Integer[pl.length];
            for (int i = 0; i < order.length; i++) {
                order[i] = i;
            }
            Arrays.sort(order, Comparator.comparingInt((Integer i) -> -net.neighbors(mind.ids.get(i)).size()).thenComparing(i -> mind.ids.get(i)));
            for (int i : order) {
                final int c = (int) Math.round((pl[i][0] - x0) / Math.max(1e-12, x1 - x0) * (width - 12));
                final int r = (int) Math.round((y1 - pl[i][1]) / Math.max(1e-12, y1 - y0) * (height - 1));
                final String label = "•" + mind.ids.get(i);
                boolean free = c + label.length() <= width;
                for (int k = 0; free && k < label.length(); k++) {
                    free = grid[r][c + k] == ' ' && (c + k + 1 >= width || grid[r][c + k + 1] == ' ' || k == label.length() - 1);
                }
                if (free) {
                    for (int k = 0; k < label.length(); k++) {
                        grid[r][c + k] = label.charAt(k);
                    }
                } else {
                    if (grid[r][Math.min(width - 1, c)] == ' ') {
                        grid[r][Math.min(width - 1, c)] = '•';
                    }
                    hidden.add(mind.ids.get(i));
                }
            }
            AppLogger.result("The network's mind: every neuron's learned state, seen along its two principal axes"
                + (Double.isNaN(mind.auc) ? "" : String.format(Locale.ROOT, " (validated AUC %.2f)", mind.auc)) + ":");
            line("  ┌" + "─".repeat(width) + "┐");
            for (char[] row : grid) {
                line("  │" + new String(row) + "│");
            }
            line("  └" + "─".repeat(width) + "┘");
            if (!hidden.isEmpty()) {
                line("  Too close to be written: " + String.join(", ", hidden));
            }
            line("  Neurons near one another fire alike: ':snn similar <module>' says how much, and why.");
        });
    }

    private static void twins(String input, CommandExecutionContext ctx) {
        final List<String> w = tokens(Handlers.args(input, ":snn twins"));
        MlCommands.background("snn-twins", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            if (w.isEmpty()) {
                AppLogger.result("Modules that can stand in for one another (✓ installed on some platform):");
                for (Map.Entry<String, List<SnnBrain.Twin>> e : SnnBrain.families(net).entrySet()) {
                    line("  " + e.getKey());
                    line("      " + String.join("   ", e.getValue().stream().map(t -> (t.held() ? "✓ " : "· ") + t.module()).toList()));
                }
                return;
            }
            final List<String> mods = modules(net, w.subList(0, 1));
            if (mods == null) {
                return;
            }
            final List<SnnBrain.Twin> t = SnnBrain.twins(net, mods.get(0));
            if (t.isEmpty()) {
                AppLogger.info("Nothing in the network stands in for " + mods.get(0) + ".");
                return;
            }
            AppLogger.result("What can stand in for " + mods.get(0) + ":");
            for (SnnBrain.Twin x : t) {
                line(String.format(Locale.ROOT, "  %s %-18s %s%s", x.held() ? "✓" : "·", x.module(), x.why(),
                    x.held() ? "" : "   (not installed)"));
            }
        });
    }

    private static void grow(String input, CommandExecutionContext ctx) {
        final int n = Math.max(1, Math.min(40, number(Handlers.args(input, ":snn grow"), 12)));
        MlCommands.background("snn-grow", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            // what the structure and the ecosystem say, and what the network's learned neurons say, together
            final SnnMind.Mind mind = SnnMind.current(net);
            final Map<String, SnnBrain.Proposal> all = new LinkedHashMap<>();
            for (SnnBrain.Proposal p : SnnBrain.grow(net, 400)) {
                all.put(p.a() + "|" + p.b(), p);
            }
            for (Map.Entry<String, Double> e : mind.proposals(net, 3 * n)) {
                final String[] ab = e.getKey().split("\\|");
                final String key = ab[0].compareTo(ab[1]) <= 0 ? ab[0] + "|" + ab[1] : ab[1] + "|" + ab[0];
                if (!all.containsKey(key) && e.getValue() >= 0.8) {
                    final String[] k = key.split("\\|");
                    all.put(key, new SnnBrain.Proposal(k[0], k[1], 0, new ArrayList<>()));
                }
            }
            final List<SnnBrain.Proposal> ps = new ArrayList<>();
            for (SnnBrain.Proposal p : all.values()) {
                final double learned = mind.affinity(p.a(), p.b());
                final List<String> why = new ArrayList<>(p.why());
                if (!Double.isNaN(learned)) {
                    final List<String> words = mind.shared(p.a(), p.b());
                    why.add(String.format(Locale.ROOT, "the network's learned neurons: p = %.2f%s", learned,
                        words.isEmpty() ? "" : " (their APIs both speak of " + String.join(", ", words) + ")"));
                }
                ps.add(new SnnBrain.Proposal(p.a(), p.b(), p.score() + (Double.isNaN(learned) ? 0 : 2 * (learned - 0.5)), why));
            }
            ps.sort(Comparator.comparingDouble((SnnBrain.Proposal p) -> -p.score()).thenComparing(SnnBrain.Proposal::a)
                .thenComparing(SnnBrain.Proposal::b));
            if (ps.size() > n) {
                ps.subList(n, ps.size()).clear();
            }
            if (ps.isEmpty()) {
                AppLogger.info("The network sees no synapse it lacks" + (net.declaredOnly() ? " (no platform read yet: ':snn detect')." : "."));
                return;
            }
            AppLogger.result("Synapses the network lacks (shared neighbors, modules fired together, known couplings, and its learned neurons):");
            int k = 1;
            for (SnnBrain.Proposal p : ps) {
                line(String.format(Locale.ROOT, "  %2d. %-30s %.2f", k++, p.a() + " — " + p.b(), p.score()));
                for (String why : p.why()) {
                    line("        · " + why);
                }
            }
        });
    }

    /**
     * Where a drawing of the network is written: where Sphere puts every figure (RootPlotsPanel.plotsFolder), the plots
     * folder of the project open (':project open') or else of the folder the console is in (':cd'), so that it also
     * shows in the Plots tab. The drawings used to land in the folder the console happened to be in, Sphere's own
     * folder when it had not moved, among Sphere's files. A full path is written as given; a bare or relative name
     * goes into that folder too, its subfolders made.
     */
    static Path figure(String name, String fallback) throws IOException {
        final Path folder = com.sphere.core.commands.components.rootview.RootPlotsPanel.plotsFolder().toAbsolutePath().normalize();
        Path target = folder.resolve(fallback);
        if (name != null && !name.isBlank()) {
            final Path given = Path.of(com.sphere.core.fs.FsSupport.expandHome(name.trim()));
            target = given.isAbsolute() ? given : folder.resolve(given).normalize();
        }
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        return target;
    }

    /** Said once a drawing is written while no folder of the user's was given: how to send drawings there. */
    private static void sayWhereFiguresGo() {
        final Path console = WorkingDirectory.get().toAbsolutePath().normalize();
        final Path launched = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        final Path figures = com.sphere.core.commands.components.rootview.RootPlotsPanel.plotsFolder().toAbsolutePath().normalize();
        if (console.equals(launched) && figures.equals(console.resolve("plots"))) {
            line("  Drawings go to the plots folder of your project (':project open <name>') or of your folder (':cd <folder>');"
                + " with neither, to " + figures + ".");
        }
    }

    private static void map(String input, CommandExecutionContext ctx) {
        final Opts o = opts(Handlers.args(input, ":snn map"), Set.of(), Set.of("dot", "mermaid"));
        MlCommands.background("snn-map", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            if (o.has("dot") || o.has("mermaid")) {
                final boolean dot = o.has("dot");
                final String name = dot ? o.flag("dot") : o.flag("mermaid");
                final Path target;
                try {
                    target = figure(name, dot ? "snn_network.dot" : "snn_network.mmd");
                } catch (IOException | java.nio.file.InvalidPathException e) {
                    AppLogger.error("snn map: " + e.getMessage());
                    return;
                }
                if (write(target, dot ? SnnBrain.dot(net) : SnnBrain.mermaid(net), true, "The network for " + (dot ? "Graphviz" : "Mermaid"))) {
                    line(dot ? "  dot -Tsvg " + target.getFileName() + " -o snn_network.svg   (regions colored, arrows as thick as the network's"
                        + " memory of them, failed synapses dashed in red)" : "  In a Markdown page: ```mermaid ... ```");
                    sayWhereFiguresGo();
                }
                return;
            }
            final List<List<String>> layers = SnnBrain.layers(net);
            final int platforms = Math.max(1, Snn.sides().size());
            AppLogger.result("The network, data flowing down (● on every platform read · ◐ on some · ○ on none;"
                + " ⇒ strengthened by use · ⇢ failed at the last check · ⇄ both ways):");
            int d = 1;
            for (List<String> layer : layers) {
                line("  ── " + d++ + " " + "─".repeat(60));
                for (String m : layer) {
                    final int held = net.sides(m).size();
                    final String mark = net.held(m) && (held >= platforms || m.startsWith("sphere") || m.equals("mlink")) ? "●" : held > 0 ? "◐" : "○";
                    final List<String> arcs = new ArrayList<>();
                    for (SnnBrain.Arc a : net.out(m)) {
                        final int[] k = net.checked(a.synapse().id());
                        final String arrow = a.synapse().both() ? "⇄ " : k[1] > 0 && k[0] == 0 ? "⇢ " : net.hebb(a.from(), a.to()) >= 0.25 ? "⇒ " : "→ ";
                        if (!a.synapse().both() || a.from().compareTo(a.to()) < 0) {
                            arcs.add(arrow + a.to());
                        }
                    }
                    line(String.format(Locale.ROOT, "   %s %-18s %s", mark, m, String.join("   ", arcs)));
                }
            }
            final List<String> unwired = net.nodes.stream().filter(n -> net.neighbors(n).isEmpty()).toList();
            if (!unwired.isEmpty()) {
                line("  Not wired yet: " + String.join(", ", unwired));
            }
            line("  ':snn map --dot' writes it for Graphviz, ':snn map --mermaid' for a Markdown page; ':snn' alone opens the graph window.");
        });
    }

    /**
     * The network drawn into a file by the brain window's own drawing (NetDraw): the same options, the same picture.
     * No display is needed. The layout's measures are said, and with --layout auto every layout's, best first.
     */
    private static void draw(String input, CommandExecutionContext ctx) {
        final Opts o = opts(Handlers.args(input, ":snn draw"), Set.of("layout", "color", "size", "edges", "focus", "scale"), Set.of("svg", "png"));
        final com.sphere.core.snn.graph.NetDraw.Options d;
        final double scale;
        try {
            d = com.sphere.core.snn.graph.NetDraw.Options.of(o.flags());
            scale = o.has("scale") ? Double.parseDouble(o.flag("scale")) : 2;
            if (!(scale > 0 && scale <= 8)) {
                throw new IllegalArgumentException("--scale is between 0 and 8 (not " + o.flag("scale") + ")");
            }
        } catch (IllegalArgumentException bad) {
            AppLogger.error("snn draw: " + bad.getMessage());
            return;
        }
        MlCommands.background("snn-draw", () -> {
            final SnnBrain.Net net = SnnBrain.load();
            final SnnBrain.Anatomy an = SnnBrain.anatomy(net);
            if (d.focus != null && net.resolve(d.focus) == null) {
                AppLogger.warn("'" + d.focus + "' is no module of the network (':snn status' lists them)");
                return;
            }
            final com.sphere.core.snn.graph.NetDraw.Drawing drawing = com.sphere.core.snn.graph.NetDraw.draw(net, an, d);
            final boolean svg = o.has("svg") || !o.has("png");
            final List<Path> written = new ArrayList<>();
            try {
                if (svg) {
                    final Path target = figure(o.has("svg") ? o.flag("svg") : "", "snn_network.svg");
                    Files.writeString(target, drawing.svg(), StandardCharsets.UTF_8);
                    written.add(target);
                }
                if (o.has("png")) {
                    final Path target = figure(o.flag("png"), "snn_network.png");
                    if (!javax.imageio.ImageIO.write(drawing.png(scale), "png", target.toFile())) {
                        throw new IOException("this Java writes no PNG");
                    }
                    written.add(target);
                }
            } catch (IOException | java.nio.file.InvalidPathException e) {
                AppLogger.error("snn draw: the drawing cannot be written: " + e.getMessage());
                return;
            }
            AppLogger.success("The network drawn (" + drawing.neurons() + " neurons, " + drawing.layout().title + "): "
                + String.join(", ", written.stream().map(Path::toString).toList()));
            sayWhereFiguresGo();
            if (drawing.measured().size() > 1) {
                line("  Every layout measured on straight synapses, the clearest first (the score weighs crossings, stress,"
                    + " the share read left to right and overlaps):");
            }
            for (com.sphere.core.snn.graph.NetDraw.Quality q : drawing.measured()) {
                line("  " + (q.layout() == drawing.layout() ? "▸ " : "  ") + q.line());
            }
            if (svg) {
                line("  The SVG answers the mouse: each neuron and synapse says what it is.");
            }
            line("  ':snn brain' draws it alive: data flowing, a lens, a click to center, the same options under 'Draw'.");
        });
    }

    // ------------------------------------------------------------------
    // Health and history
    // ------------------------------------------------------------------

    private static void pulse(String input, CommandExecutionContext ctx) {
        MlCommands.background("snn-pulse", () -> {
            final List<SnnPulse.Vital> vitals = SnnPulse.pulse();
            if (vitals.isEmpty()) {
                AppLogger.warn("The network has not been read on this machine: ':snn detect'.");
                return;
            }
            AppLogger.result("The network's pulse:");
            for (SnnPulse.Vital v : vitals) {
                line(String.format(Locale.ROOT, "  %-8s %s %3d/100  %s   %d neurons · %s · checks: %s", v.platform(), SnnPulse.bar(v.score()),
                    v.score(), v.grade(), v.neurons(), String.join(" ", v.languages().stream().map(SnnInsight::languageTitle).toList()),
                    v.ok() + v.failed() == 0 ? "never run" : v.ok() + " held, " + v.failed() + " failed"));
                for (SnnPulse.Factor f : v.factors()) {
                    if (f.points() < 0) {
                        line(String.format(Locale.ROOT, "      %5.1f  %s", f.points(), f.what()));
                    }
                }
            }
            final SnnBrain.Net net = SnnBrain.load();
            final SnnBrain.Anatomy a = SnnBrain.anatomy(net);
            line(String.format(Locale.ROOT, "  The whole network: %d neurons, %d synapses, %d articulation point%s (%s), modularity %.2f, %d runs"
                + " remembered.", net.nodes.size(), net.synapses.size(), a.articulation().size(), a.articulation().size() == 1 ? "" : "s",
                a.articulation().isEmpty() ? "nothing it cannot lose" : String.join(", ", a.articulation()), a.modularity(), net.runs()));
            line("  ':snn doctor --fix' sets right what it can; ':snn anatomy' shows where the network is fragile.");
        });
    }

    private static void agree(String input, CommandExecutionContext ctx) {
        MlCommands.background("snn-agree", () -> {
            final List<SnnPulse.Agreement> all = SnnPulse.agree();
            if (all.isEmpty()) {
                AppLogger.info("No check has left numbers to hold to one another yet (or none computed in two languages or on two"
                    + " platforms): ':snn check', then ':snn agree'.");
                return;
            }
            AppLogger.result("The numbers of the last checks, held to one another across languages and platforms:");
            int bits = 0;
            int close = 0;
            int apart = 0;
            for (SnnPulse.Agreement x : all) {
                line(String.format(Locale.ROOT, "  %-40s %-22s %4d value%s  %s", x.quantity(), x.a() + " ↔ " + x.b(), x.n(), x.n() == 1 ? " " : "s",
                    x.verdict()));
                if (x.maxUlp() == 0) {
                    bits++;
                } else if (x.verdict().startsWith("APART")) {
                    apart++;
                } else {
                    close++;
                }
            }
            line(String.format(Locale.ROOT, "  %d bit for bit, %d close, %d apart.", bits, close, apart));
        });
    }

    private static void snapshot(String input, CommandExecutionContext ctx) {
        final String rest = Handlers.args(input, ":snn snapshot").trim();
        MlCommands.background("snn-snapshot", () -> {
            if (rest.equalsIgnoreCase("list")) {
                final List<SnnTime.Snapshot> all = SnnTime.list();
                if (all.isEmpty()) {
                    AppLogger.info("No snapshot yet: ':snn snapshot [label]' writes one (and ':snn detect' does).");
                    return;
                }
                AppLogger.result("The network's history (" + SnnTime.folder() + "):");
                for (int k = 0; k < all.size(); k++) {
                    final SnnTime.Snapshot s = all.get(k);
                    line(String.format(Locale.ROOT, "  #%-3d %s  %-28s %3d modules  %s", k + 1, s.when(), s.name(), s.size(), s.label()));
                }
                line("  ':snn diff #1 #" + all.size() + "' says what changed between two of them; ':snn diff' since the last.");
                return;
            }
            try {
                final SnnTime.Written w = SnnTime.snapshot(rest, !rest.isEmpty());
                if (w == null) {
                    AppLogger.warn("The network has not been read on this machine: ':snn detect' first.");
                } else if (w.fresh()) {
                    AppLogger.success("The network written down: " + w.snapshot().path() + " (" + w.snapshot().size() + " modules)");
                } else {
                    AppLogger.info("Nothing changed since " + w.snapshot().name() + ": not written again (':snn snapshot <label>' writes one anyway).");
                }
            } catch (IOException e) {
                AppLogger.error("snn snapshot: " + e.getMessage());
            }
        });
    }

    private static void diff(String input, CommandExecutionContext ctx) {
        final List<String> w = tokens(Handlers.args(input, ":snn diff"));
        MlCommands.background("snn-diff", () -> {
            try {
                SnnTime.Snapshot a;
                SnnTime.Snapshot b = null;
                if (w.isEmpty()) {
                    a = SnnTime.select("last");
                } else {
                    a = SnnTime.select(w.get(0));
                    b = w.size() > 1 ? SnnTime.select(w.get(1)) : null;
                }
                List<SnnTime.Change> changes = SnnTime.diff(SnnTime.entries(a), SnnTime.entries(b));
                String from = a == null ? "now" : a.name() + " (" + a.when() + ")";
                String to = b == null ? "now" : b.name() + " (" + b.when() + ")";
                if (changes.isEmpty() && w.isEmpty() && SnnTime.list().size() > 1) {
                    line("  Nothing changed since the last snapshot; between the two before:");
                    final SnnTime.Snapshot prev = SnnTime.select("-1");
                    changes = SnnTime.diff(SnnTime.entries(prev), SnnTime.entries(a));
                    from = prev.name() + " (" + prev.when() + ")";
                    to = a.name() + " (" + a.when() + ")";
                }
                if (changes.isEmpty()) {
                    AppLogger.info("Nothing changed from " + from + " to " + to + ".");
                    return;
                }
                AppLogger.result("What changed in the network from " + from + " to " + to + ":");
                for (SnnTime.Change c : changes) {
                    final String mark = switch (c.kind()) {
                        case "added" -> "+";
                        case "removed" -> "−";
                        case "upgraded" -> "▲";
                        case "downgraded" -> "▼";
                        case "moved" -> "↔";
                        case "languages" -> "≈";
                        default -> "~";
                    };
                    final String what = switch (c.kind()) {
                        case "added" -> c.after() + "  " + c.note();
                        case "removed" -> "was " + c.before();
                        case "upgraded", "downgraded", "changed" -> c.before() + " → " + c.after() + "  (" + c.note() + ")";
                        case "moved" -> c.before() + " → " + c.after();
                        default -> c.note();
                    };
                    line(String.format(Locale.ROOT, "  %s %-18s %-8s %s", mark, c.id(), c.platform(), what));
                }
                final long risky = changes.stream().filter(c -> Set.of("upgraded", "downgraded", "removed").contains(c.kind())
                    && Set.of("pythia8", "herwig", "madgraph", "geant4", "delphes", "lhapdf").contains(c.id())).count();
                if (risky > 0) {
                    line("  " + risky + " of these change a generator, a simulation or PDFs: results made before may not be made again"
                        + " the same (':snn verify' a program's lock).");
                }
            } catch (IOException | IllegalArgumentException e) {
                AppLogger.warn("snn diff: " + e.getMessage());
            }
        });
    }

    /** At ':snn detect': the network written down before and after it is read again, and what changed said. */
    static void detectAround(Runnable readAgain) {
        SnnTime.Written before = null;
        try {
            before = SnnTime.snapshot("", false);
        } catch (IOException e) {
            // no history: the reading goes on
        }
        readAgain.run();
        try {
            final SnnTime.Written after = SnnTime.snapshot("detect", false);
            if (after == null) {
                return;
            }
            if (before == null) {
                line("  The network's first snapshot is written (':snn diff' will say what changes from now on).");
                return;
            }
            if (!after.fresh()) {
                line("  Nothing changed since the last reading.");
                return;
            }
            final List<SnnTime.Change> changes = SnnTime.diff(SnnTime.read(before.snapshot().path()), SnnTime.read(after.snapshot().path()));
            final Map<String, Long> count = new TreeMap<>();
            changes.forEach(c -> count.merge(c.kind(), 1L, Long::sum));
            line("  Since the last reading: " + (changes.isEmpty() ? "nothing changed" : String.join(", ", count.entrySet().stream()
                .map(e -> e.getValue() + " " + e.getKey()).toList()) + " (':snn diff' says which)"));
        } catch (IOException e) {
            // the reading is done; its history is not written
        }
    }

    // ------------------------------------------------------------------
    // A question
    // ------------------------------------------------------------------

    private static void ask(String input, CommandExecutionContext ctx) {
        final String q = Handlers.args(input, ":snn ask").trim();
        if (q.isEmpty()) {
            Handlers.usage(":snn ask <a question, in plain English>");
            line("  :snn ask how do I get from pythia8 to pyhf in python without root");
            line("  :snn ask what breaks if I remove fastjet?");
            line("  :snn ask which papers should I cite for analysis.cpp");
            line("  :snn ask is analysis.py.snnlock still reproducible?   ·   :snn ask how healthy is the network?");
            return;
        }
        understandAndRun(q, ctx);
    }

    /** A question read as a command, said with how sure the reading is, and run. */
    static void understandAndRun(String question, CommandExecutionContext ctx) {
        final SnnBrain.Net net = SnnBrain.load();
        final SnnAsk.Understanding u = SnnAsk.understand(question, net.nodes, f -> file(f) != null);
        AppLogger.info(String.format(Locale.ROOT, "Read as  %s   (%s; %.0f%% sure)", u.command(), String.join("; ", u.because()),
            100 * u.confidence()));
        if (!u.others().isEmpty()) {
            line("  or perhaps: " + String.join("   ", u.others()));
        }
        if (u.command().startsWith(":snn ask")) {
            return;
        }
        final CommandDefinitions.CommandInfo info = CommandDefinitions.find(u.command());
        if (info != null && info.handler != null) {
            info.handler.accept(u.command(), ctx);
        }
    }

    // ------------------------------------------------------------------
    // Research
    // ------------------------------------------------------------------

    private static void lint(String input, CommandExecutionContext ctx) {
        final List<String> w = tokens(Handlers.args(input, ":snn lint"));
        MlCommands.background("snn-lint", () -> {
            final SnnScience.Reading r = reading("snn lint", ":snn lint <file>   (C++, a ROOT macro, Python, a notebook, Julia, Geant4 or Pythia files)", w);
            if (r == null) {
                return;
            }
            final List<SnnScience.Hint> hints = SnnScience.lint(r);
            final String uses = r.ids().isEmpty() ? "no module of the network" : String.join(", ", r.ids());
            if (hints.isEmpty()) {
                AppLogger.success(r.file().getFileName() + ": no pitfall found by the physics lint (" + r.lines().size() + " lines; uses " + uses + ").");
                return;
            }
            final long errors = hints.stream().filter(h -> h.severity().equals("error")).count();
            final long warns = hints.stream().filter(h -> h.severity().equals("warn")).count();
            AppLogger.result(r.file().getFileName() + " (" + uses + "): " + errors + " error" + (errors == 1 ? "" : "s") + ", " + warns
                + " warning" + (warns == 1 ? "" : "s") + ", " + (hints.size() - errors - warns) + " hint" + (hints.size() - errors - warns == 1 ? "" : "s"));
            for (SnnScience.Hint h : hints) {
                final String mark = switch (h.severity()) {
                    case "error" -> "■";
                    case "warn" -> "▲";
                    default -> "●";
                };
                line(String.format(Locale.ROOT, "  %s %4d  %-20s %s", mark, h.line(), h.rule(), h.text()));
                line(String.format(Locale.ROOT, "         %-20s → %s", "", h.fix()));
            }
        });
    }

    private static void cite(String input, CommandExecutionContext ctx) {
        final Opts o = opts(Handlers.args(input, ":snn cite"), Set.of(), Set.of("bib"));
        if (o.words().isEmpty()) {
            Handlers.usage(":snn cite <file|graph|modules> [--bib [file.bib]] [--inspire]   e.g. :snn cite analysis.cpp --bib   or   :snn cite fastjet root pyhf");
            return;
        }
        MlCommands.background("snn-cite", () -> {
            final Path p = o.words().size() == 1 ? file(o.words().get(0)) : null;
            final Map<SnnScience.Ref, List<String>> refs;
            final String what;
            Path beside = null;
            if (p != null) {
                try {
                    final SnnScience.Reading r = SnnScience.read(p);
                    refs = SnnScience.cited(r, null);
                    what = p.getFileName().toString();
                    beside = p;
                } catch (IOException | RuntimeException e) {
                    AppLogger.error("snn cite: " + e.getMessage());
                    return;
                }
            } else {
                final SnnBrain.Net net = SnnBrain.load();
                final List<String> mods = modules(net, o.words());
                if (mods == null) {
                    return;
                }
                refs = SnnScience.cited(mods);
                what = String.join(", ", mods);
                final List<String> none = mods.stream().filter(m -> !SnnScience.citable(m)).toList();
                if (!none.isEmpty()) {
                    line("  Sphere has nothing to cite for " + String.join(", ", none) + ".");
                }
            }
            if (refs.isEmpty()) {
                AppLogger.info("Nothing to cite for " + what + " in Sphere's table.");
                return;
            }
            AppLogger.result("To cite for " + what + " (" + refs.size() + " references):");
            int k = 1;
            for (Map.Entry<SnnScience.Ref, List<String>> e : refs.entrySet()) {
                line(String.format(Locale.ROOT, "  [%d] %s", k++, e.getKey().line()));
                line("       for " + String.join(", ", e.getValue()) + (o.has("inspire") && e.getKey().inspire() != null ? "   " + e.getKey().inspire() : ""));
            }
            line("  From Sphere's table of references: check each against INSPIRE before submitting.");
            if (o.has("bib")) {
                final String name = o.flag("bib");
                final Path target = !name.isEmpty() ? Handlers.resolve(name).toPath()
                    : beside != null ? beside.resolveSibling(stem(beside) + ".snn.bib") : WorkingDirectory.get().resolve("snn_references.bib");
                write(target, SnnScience.bibtex(new ArrayList<>(refs.keySet())), name.isEmpty() || o.has("force"), "BibTeX");
            }
        });
    }

    private static void methods(String input, CommandExecutionContext ctx) {
        final Opts o = opts(Handlers.args(input, ":snn methods"), Set.of(), Set.of("tex"));
        MlCommands.background("snn-methods", () -> {
            final SnnScience.Reading r = reading("snn methods", ":snn methods <file|graph> [--tex [file.tex]]", o.words());
            if (r == null) {
                return;
            }
            final Map<String, String> versions = SnnScience.versions(r);
            final SnnScience.Citer plain = new SnnScience.Citer(false);
            final String text = SnnScience.methods(r, versions, plain);
            if (text.isBlank()) {
                AppLogger.info(r.file().getFileName() + ": nothing the network can describe (no module or physics setting it knows).");
                return;
            }
            AppLogger.result("Methods, as " + r.file().getFileName() + " does it (versions where it runs):");
            for (String l : wrap(text, 116)) {
                line("  " + l);
            }
            int k = 1;
            for (SnnScience.Ref ref : plain.cited()) {
                line(String.format(Locale.ROOT, "  [%d] %s", k++, ref.line()));
            }
            line("  Every sentence is read from the program: check it says what you did, and the references against INSPIRE.");
            if (o.has("tex")) {
                final SnnScience.Citer latex = new SnnScience.Citer(true);
                final String tex = "% The methods of " + r.file().getFileName() + ", written by Sphere (':snn methods --tex'). Bibliography: "
                    + stem(r.file()) + ".snn.bib\n" + String.join("\n", wrap(latex(SnnScience.methods(r, versions, latex)), 100)) + "\n";
                final String name = o.flag("tex");
                final Path target = name.isEmpty() ? r.file().resolveSibling(stem(r.file()) + ".methods.tex") : Handlers.resolve(name).toPath();
                if (write(target, tex, name.isEmpty() || o.has("force"), "LaTeX")) {
                    write(r.file().resolveSibling(stem(r.file()) + ".snn.bib"), SnnScience.bibtex(latex.cited()), true, "BibTeX");
                }
            }
        });
    }

    /** The symbols of the methods paragraph as LaTeX writes them, and what LaTeX would read as commands escaped. */
    static String latex(String text) {
        final String[][] math = {{"sqrt(s)", "$\\sqrt{s}$"}, {"alpha_s(M_Z)", "$\\alpha_s(M_Z)$"}, {"|eta|", "$|\\eta|$"},
            {"|y|", "$|y|$"}, {"pT", "$p_T$"}, {"q~_mu", "$\\tilde{q}_\\mu$"}, {"q_mu", "$q_\\mu$"}, {"q_0", "$q_0$"},
            {"z_cut", "$z_\\mathrm{cut}$"}, {"beta", "$\\beta$"}, {"anti-kt", "anti-$k_t$"}, {"e+e-", "$e^+e^-$"}};
        final List<String> kept = new ArrayList<>();
        String s = text;
        for (String[] m : math) {                         // set aside, so that what follows does not touch them
            while (s.contains(m[0])) {
                s = s.replaceFirst(Pattern.quote(m[0]), "\u0001" + kept.size() + "\u0002");
                kept.add(m[1]);
            }
        }
        final Matcher cites = Pattern.compile("\\\\cite\\{[^}]*\\}").matcher(s);
        final StringBuilder b = new StringBuilder();
        while (cites.find()) {
            cites.appendReplacement(b, Matcher.quoteReplacement("\u0001" + kept.size() + "\u0002"));
            kept.add(cites.group());
        }
        cites.appendTail(b);
        s = b.toString().replace("\\", "\\textbackslash{}").replace("_", "\\_").replace("%", "\\%").replace("&", "\\&")
            .replace("#", "\\#").replace(">", "$>$").replace("<", "$<$");
        for (int k = kept.size() - 1; k >= 0; k--) {
            s = s.replace("\u0001" + k + "\u0002", kept.get(k));
        }
        return s;
    }

    private static List<String> wrap(String text, int width) {
        final List<String> out = new ArrayList<>();
        final StringBuilder s = new StringBuilder();
        for (String w : text.split(" ")) {
            if (s.length() + w.length() + 1 > width && s.length() > 0) {
                out.add(s.toString());
                s.setLength(0);
            }
            s.append(s.length() == 0 ? "" : " ").append(w);
        }
        if (s.length() > 0) {
            out.add(s.toString());
        }
        return out;
    }

    private static void lock(String input, CommandExecutionContext ctx) {
        final Opts o = opts(Handlers.args(input, ":snn lock"), Set.of(), Set.of());
        MlCommands.background("snn-lock", () -> {
            final SnnScience.Reading r = reading("snn lock", ":snn lock <file> [--force]", o.words());
            if (r == null) {
                return;
            }
            final Path target = r.file().resolveSibling(r.file().getFileName() + ".snnlock");
            final String text = SnnScience.lock(r);
            if (write(target, text, o.has("force"), "Locked")) {
                final Object lock = com.sphere.core.commands.components.rootview.Json.parse(text);
                line("  " + com.sphere.core.commands.components.rootview.Json.list(lock, "modules").size() + " modules, "
                    + com.sphere.core.commands.components.rootview.Json.list(lock, "physics").size() + " physics settings, fingerprint "
                    + com.sphere.core.commands.components.rootview.Json.text(lock, "fingerprint", "") + "; ':snn verify " + target.getFileName()
                    + "' holds the network to it, here or elsewhere.");
            }
        });
    }

    private static void verify(String input, CommandExecutionContext ctx) {
        final List<String> w = tokens(Handlers.args(input, ":snn verify"));
        if (w.isEmpty()) {
            Handlers.usage(":snn verify <file.snnlock | file>");
            return;
        }
        MlCommands.background("snn-verify", () -> {
            Path p = file(String.join(" ", w));
            if (p != null && !p.getFileName().toString().endsWith(".snnlock")) {
                p = p.resolveSibling(p.getFileName() + ".snnlock");
            }
            if (p == null || !Files.isRegularFile(p)) {
                AppLogger.warn("snn verify: no lock " + (p == null ? "'" + String.join(" ", w) + "'" : p) + " (':snn lock <file>' writes one)");
                return;
            }
            try {
                final List<SnnScience.Check> checks = SnnScience.verify(p);
                AppLogger.result(p.getFileName() + ": " + SnnScience.verdict(checks));
                for (SnnScience.Check c : checks) {
                    final String mark = switch (c.level()) {
                        case "high" -> "■";
                        case "medium" -> "▲";
                        case "low" -> "●";
                        default -> "✓";
                    };
                    line("  " + mark + " " + c.what());
                }
            } catch (IOException | RuntimeException e) {
                AppLogger.error("snn verify: " + e.getMessage());
            }
        });
    }

    private static void passport(String input, CommandExecutionContext ctx) {
        final Opts o = opts(Handlers.args(input, ":snn passport"), Set.of(), Set.of());
        MlCommands.background("snn-passport", () -> {
            final SnnScience.Reading r = reading("snn passport", ":snn passport <file|graph>", o.words());
            if (r == null) {
                return;
            }
            final List<SnnScience.Hint> hints = SnnScience.lint(r);
            final SnnBrain.Tree tree = r.ids().size() >= 2 ? SnnBrain.steiner(SnnBrain.load(), r.ids(), r.runLanguage()) : null;
            final Path lockPath = r.file().resolveSibling(r.file().getFileName() + ".snnlock");
            String lockText;
            try {
                lockText = Files.isRegularFile(lockPath) ? Files.readString(lockPath, StandardCharsets.UTF_8) : null;
            } catch (IOException e) {
                lockText = null;
            }
            final boolean newLock = lockText == null;
            if (newLock) {
                lockText = SnnScience.lock(r);
            }
            final String md = SnnScience.passport(r, hints, tree, lockText);
            final Path target = r.file().resolveSibling(stem(r.file()) + ".passport.md");
            if (!write(target, md, true, "The passport of " + r.file().getFileName())) {
                return;
            }
            if (newLock) {
                write(lockPath, lockText, false, "Locked");
            }
            write(r.file().resolveSibling(stem(r.file()) + ".snn.bib"), SnnScience.bibtex(SnnScience.references(r, null)), true, "BibTeX");
            final long errors = hints.stream().filter(h -> h.severity().equals("error")).count();
            line("  " + r.ids().size() + " modules, " + r.physics().size() + " physics settings, " + hints.size() + " lint finding"
                + (hints.size() == 1 ? "" : "s") + (errors > 0 ? " (" + errors + " errors: ':snn lint " + r.file().getFileName() + "')" : "")
                + ", " + SnnScience.references(r, null).size() + " references.");
        });
    }
}
