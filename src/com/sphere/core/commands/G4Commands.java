package com.sphere.core.commands;

import com.sphere.core.commands.components.g4editor.G4CodeFrame;
import com.sphere.core.commands.components.g4editor.G4EditorFrame;
import com.sphere.core.geant4.Budget;
import com.sphere.core.geant4.CodeAdvisor;
import com.sphere.core.geant4.CppExport;
import com.sphere.core.geant4.CppGeometry;
import com.sphere.core.geant4.Geometry;
import com.sphere.core.geant4.GeometryFiles;
import com.sphere.core.geant4.Mass;
import com.sphere.core.geant4.Overlaps;
import com.sphere.core.geant4.Script;
import com.sphere.core.geant4.UiCommands;
import com.sphere.core.geant4.Units;
import com.sphere.core.geant4.Vec3;
import com.sphere.core.geantbackend.FateComparison;
import com.sphere.core.geantbackend.G4Json;
import com.sphere.core.geantbackend.Geant4AppBuilder;
import com.sphere.core.geantbackend.Geant4Bridge;
import com.sphere.core.geantbackend.Geant4BridgeCompiler;
import com.sphere.core.geantbackend.Geant4Locator;
import com.sphere.core.geantbackend.RunAdvisor;
import com.sphere.utils.AppLogger;
import com.sphere.utils.SettingsManager;

import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * :g4editor and :g4 -- Geant4 in Sphere. The editor needs nothing installed;
 * the engine (geant4-bridge, built into geantbackend/) needs a Geant4, found
 * through settings.conf, the PATH, conda or a virtual environment, and never
 * ROOT.
 */
public final class G4Commands {

    private G4Commands() {
    }

    static Function<String, String> settings() {
        final SettingsManager s = new SettingsManager();
        return key -> {
            try {
                return s.getProperty(key);
            } catch (RuntimeException e) {
                return null;
            }
        };
    }

    private static Path local(String spec) {
        try {
            return com.sphere.core.fs.WorkingDirectory.get().resolve(spec).normalize();
        } catch (RuntimeException e) {
            return Path.of(spec);
        }
    }

    /** A word: what stands between quotes is one with what touches them. */
    private static final Pattern WORD = Pattern.compile("(?:[^\\s\"]++|\"[^\"]*+(?:\"|$))++");

    /** The words of a command, a name in quotes being one: "my design.gdml", hepmc="my events.hepmc3". */
    static List<String> words(String input, String command) {
        final List<String> out = new ArrayList<>();
        for (String w : quotedWords(input, command)) {
            final String plain = w.replace("\"", "");
            if (!plain.isBlank()) {
                out.add(plain);
            }
        }
        return out;
    }

    /** The same words with their quotes. */
    private static List<String> quotedWords(String input, String command) {
        final List<String> out = new ArrayList<>();
        final Matcher m = WORD.matcher(Handlers.args(input, command));
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    /** A file's name as a command takes it, in quotes when it holds a space. */
    static String quoted(String name) {
        return name.contains(" ") ? '"' + name + '"' : name;
    }

    /** Opens G4editor, on a GDML file when one is given. */
    public static void openEditor(Path file) {
        SwingUtilities.invokeLater(() -> G4EditorFrame.show(file, settings()));
    }

    public static void editor(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4editor");
        final Path p = w.isEmpty() ? null : local(w.get(0));
        if (p != null && !Files.isRegularFile(p)) {
            AppLogger.error("No file " + p + ". :g4editor opens a GDML design or a ROOT geometry, or an empty design"
                + " without argument.");
            return;
        }
        openEditor(p);
        AppLogger.info("G4editor " + (p == null ? "opened" : "opened " + p.getFileName()));
    }

    /** :g4code: a Geant4 application in C++, its detector drawn as the code is typed (needs no Geant4 for that). */
    public static void code(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4code");
        final Path p = w.isEmpty() ? null : local(w.get(0));
        if (p != null && !Files.exists(p)) {
            AppLogger.error("No file or folder " + p + ". :g4code opens a Geant4 application folder (a DetectorConstruction"
                + " inside), one of its files, or a GDML file; :g4code new <folder> writes a new application.");
            return;
        }
        SwingUtilities.invokeLater(() -> G4CodeFrame.show(p, settings()));
        AppLogger.info("G4code " + (p == null ? "opened" : "opened " + p.getFileName()));
    }

    /** :g4code new: an application written by CppExport from a template or a GDML design, opened in :g4code. */
    public static void codeNew(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4code new");
        if (w.isEmpty()) {
            Handlers.usage(":g4code new <folder> [" + String.join("|", com.sphere.core.geant4.Templates.kinds())
                + "|design.gdml]");
            return;
        }
        final Path folder = local(w.get(0));
        final String from = w.size() > 1 ? w.get(1) : "calorimeter";
        Geometry g;
        if (from.toLowerCase(Locale.ROOT).endsWith(".gdml") || from.toLowerCase(Locale.ROOT).endsWith(".root")) {
            g = read(from);
            if (g == null) {
                return;
            }
        } else {
            g = Geometry.blank();
            try {
                com.sphere.core.geant4.Templates.build(g, from, Map.of(), "mm");
            } catch (Exception e) {
                AppLogger.error(e.getMessage());
                return;
            }
            g.rebuild();
        }
        try {
            if (Files.isDirectory(folder)) {
                try (var s = Files.list(folder)) {
                    if (s.findAny().isPresent()) {
                        AppLogger.error(folder + " is not empty: give a new folder");
                        return;
                    }
                }
            }
            g.setTitle(folder.getFileName().toString());
            // G4code's application: the detector is its C++, with no GDML file beside it
            final List<Path> files = new CppExport(g, CppExport.Options.defaults(g).cppOnly()).write(folder);
            AppLogger.success("Geant4 application written: " + files.size() + " files in " + folder);
        } catch (Exception e) {
            AppLogger.error("Cannot write the application: " + e.getMessage());
            return;
        }
        SwingUtilities.invokeLater(() -> G4CodeFrame.show(folder, settings()));
    }

    /** :g4 fastsim plan: what a learned fast simulation of a design should be, from the design and shower physics. */
    public static void fastsimPlan(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 fastsim plan");
        if (w.isEmpty()) {
            Handlers.usage(":g4 fastsim plan <design.gdml>");
            return;
        }
        final Geometry g = read(w.get(0));
        if (g != null) {
            AppLogger.raw(com.sphere.core.geant4.FastSimPlanner.plan(g, CppExport.Options.defaults(g).cppOnly()).describe());
        }
    }

    /** :g4 fastsim run: from a design to a validated Geant4 application with a learned fast simulation. */
    public static void fastsimRun(String input, CommandExecutionContext ctx) {
        final MlCommands.Args a = MlCommands.Args.of(input, ":g4 fastsim run");
        if (a.words().size() < 2) {
            Handlers.usage(":g4 fastsim run <design.gdml> <folder> [--minutes 20]");
            return;
        }
        final Geometry g = read(a.word(0, ""));
        if (g == null) {
            return;
        }
        final Path folder = local(a.word(1, ""));
        final double minutes = Double.parseDouble(a.flags().getOrDefault("minutes", "20"));
        MlCommands.background("g4-fastsim", () -> {
            try {
                final var r = com.sphere.core.geant4.FastSimPipeline.run(g, CppExport.Options.defaults(g), folder, settings(),
                    new com.sphere.core.geant4.FastSimPipeline.Settings(minutes, 20261109L, 0, 4), AppLogger::raw);
                if (r.validated()) {
                    AppLogger.success(r.verdict());
                } else {
                    AppLogger.error(r.verdict() + " The application stays on its full physics.");
                }
            } catch (Exception e) {
                AppLogger.error(":g4 fastsim run: " + e.getMessage());
            }
        });
    }

    /** :g4 model: the graphs a Geant4 application can take, as with G4code's Insert menu. */
    public static void models(String input, CommandExecutionContext ctx) {
        try {
            final List<Path> graphs = com.sphere.core.ml.GraphCpp.graphs();
            if (graphs.isEmpty()) {
                AppLogger.info("No graph yet: :torch export <model.py|model.pt>, :tf export <model.keras>, :tf import <saved_model>");
            }
            for (Path p : graphs) {
                AppLogger.raw("  " + p.getFileName().toString().replace(".sng.spx", ""));
            }
            AppLogger.raw(":g4 model cpp <graph> <application folder> [--name Class] [--batch 1]   the graph as C++ in the application");
        } catch (java.io.IOException e) {
            AppLogger.error("Cannot read the graphs: " + e.getMessage());
        }
    }

    /** :g4 model cpp: a graph as a header of a Geant4 application, compiled and held to the interpreter first. */
    public static void modelCpp(String input, CommandExecutionContext ctx) {
        final MlCommands.Args a = MlCommands.Args.of(input, ":g4 model cpp");
        if (a.words().size() < 2) {
            Handlers.usage(":g4 model cpp <graph> <application folder> [--name Class] [--batch 1]");
            return;
        }
        final Path graph = TorchCommands.graphPath(a.word(0, ""));
        final Path folder = local(a.word(1, ""));
        if (!Files.isRegularFile(graph) || !Files.isDirectory(folder)) {
            AppLogger.error("Need a graph (" + graph + ") and an application folder (" + folder + ")");
            return;
        }
        MlCommands.background("g4-model-cpp", () -> {
            try {
                final com.sphere.core.ml.NeuralGraph g = com.sphere.core.ml.NeuralGraph.load(graph);
                final String name = a.flags().getOrDefault("name", com.sphere.core.ml.GraphCpp.classNameFor(g.name));
                final Path existing = com.sphere.core.ml.GraphCpp.target(name, folder);
                if (Files.exists(existing) && !com.sphere.core.ml.GraphCpp.generated(existing) && !a.flags().containsKey("force")) {
                    AppLogger.error(existing + " exists and was not written by Sphere: give another --name, or --force to replace it");
                    return;
                }
                final int batch = Integer.parseInt(a.flags().getOrDefault("batch", "1"));
                final var t = com.sphere.core.ml.GraphCpp.transcribe(g, name, batch);
                final String compiler = com.sphere.core.bridge.Bridge.cppCompiler(new SettingsManager());
                if (compiler == null) {
                    AppLogger.info("No C++ compiler here: the header is written unchecked");
                } else {
                    final var v = com.sphere.core.ml.GraphCpp.verify(t, compiler, com.sphere.core.bridge.Bridge.buildFolder().resolve("g4model"), AppLogger::raw);
                    if (t.selfTest() && (!v.compiled() || !(v.error() <= 1e-9))) {
                        AppLogger.error("Nothing written: " + v.detail());
                        return;
                    }
                    AppLogger.info(v.detail());
                }
                final Path out = com.sphere.core.ml.GraphCpp.write(t, folder);
                AppLogger.success("Written: " + out);
                AppLogger.raw(t.report());
                AppLogger.raw("#include \"" + t.fileName() + "\"");
                AppLogger.raw(t.usage());
            } catch (Exception e) {
                AppLogger.error(":g4 model cpp: " + e.getMessage());
            }
        });
    }

    public static void overview(String input, CommandExecutionContext ctx) {
        AppLogger.result("Geant4 in Sphere: G4editor (works without Geant4) and geant4-bridge (needs Geant4, not ROOT)");
        AppLogger.raw("  :g4code [folder|file]                Geant4 in C++, three columns: the code drawn live in 3D");
        AppLogger.raw("  :g4 model cpp <graph> <folder>       a PyTorch or TensorFlow graph as C++ source in the application");
        AppLogger.raw("  :g4 fastsim plan <design.gdml>       what a learned fast simulation of the detector should be");
        AppLogger.raw("  :g4 fastsim run <design> <folder>    trained, written as C++, held to Geant4: a validated application");
        AppLogger.raw("  :g4code new <folder> [template]      a new Geant4 application from a template or a GDML design");
        AppLogger.raw("  :g4editor [design.gdml|geo.root]     the geometry editor: draw, dimension, analyze, run");
        AppLogger.raw("  :g4 convert <in> <out> [portable]    GDML <-> ROOT geometry (TGeoManager), without ROOT");
        AppLogger.raw("  :g4 locate                           Geant4 installations found (settings, PATH, conda, venv)");
        AppLogger.raw("  :g4 material <name> [thickness]      X0, lambda_I, Moliere radius of a NIST or GDML material");
        AppLogger.raw("  :g4 check <design.gdml> [points]     overlap check, as G4PVPlacement::CheckOverlaps");
        AppLogger.raw("  :g4 info <design.gdml>               volumes, masses, material budget along z");
        AppLogger.raw("  :g4 advise <folder|design> [fix]     the assistant: the code's mistakes (angles in radians, NIST");
        AppLogger.raw("                                       names, copy numbers, threads) and the detector's (showers)");
        AppLogger.raw("  :g4 design <e-|gamma> <E> [asks]     a calorimeter designed from what it must do: the Pareto front");
        AppLogger.raw("                                       of resolution, depth and mass, simulated, written as designs");
        AppLogger.raw("  :g4 fate <design|layers> [beam]      what becomes of a particle in a design or in water:40cm, in a");
        AppLogger.raw("                                       second: decay, collision, stop, shower, energy, what gets out");
        AppLogger.raw("  :g4 export <design.gdml> <folder>    a complete Geant4 C++ application (CMake)");
        AppLogger.raw("  :g4 do <design.gdml> <command...>    a G4editor console command, saved back to the file");
        AppLogger.raw("  :g4 bridge build|status|test|stop    the engine in geantbackend/");
        AppLogger.raw("  :g4 run <design.gdml> <events> [particle] [energy] [B=4] [hepmc=f]   a run in Geant4, read back:");
        AppLogger.raw("                                       steps, shower profile, energy kept, resolution; each volume's");
        AppLogger.raw("                                       energy beside what :g4 fate expects of the same beam");
        AppLogger.raw("  :g4 commands [/dir/|/command|word]   Geant4's UI commands: browse, help, search");
        AppLogger.raw("  :g4 ui <command>                     a Geant4 UI command, applied by the engine");
        AppLogger.raw("  :g4 macro <file.mac>                 check a macro against Geant4's commands");
        AppLogger.raw("  :g4 build <folder> [clean]           compile a Geant4 application (CMake, as the examples)");
        AppLogger.raw("  :g4 sim <folder> [macro args...]     compile if needed, then run it in batch | :g4 sim stop");
        AppLogger.raw("  :g4 bib <file.bib>                   the Geant4 papers to cite (Citations > Citation Geant4)");
        AppLogger.raw("  Geant4's units, constants, vectors and random engines are CLHEP's: ':clhep help'.");
    }

    /** The BibTeX of the papers Geant4 asks its users to cite. */
    public static void bib(String input, CommandExecutionContext ctx) {
        final String file = Handlers.args(input, ":g4 bib");
        if (file.isBlank()) {
            Handlers.usage(":g4 bib <file.bib>");
            return;
        }
        final Path out = Handlers.resolve(file.trim()).toPath();
        try {
            Files.writeString(out, com.sphere.core.geant4.Geant4Citations.bibtex(), java.nio.charset.StandardCharsets.UTF_8);
            AppLogger.result(com.sphere.core.geant4.Geant4Citations.bibliography().size() + " references written to " + out + ".");
        } catch (java.io.IOException e) {
            AppLogger.error("Cannot write " + out + ": " + e.getMessage());
        }
    }

    public static void locate(String input, CommandExecutionContext ctx) {
        final List<Geant4Locator.Install> all = Geant4Locator.find(settings());
        if (all.isEmpty()) {
            AppLogger.warn("No Geant4 found. Set GEANT4_DIR in settings.conf (on Windows a Linux path such as "
                + "/home/me/geant4 names a Geant4 inside WSL), put geant4-config on the PATH, or use a conda "
                + "environment (conda install -c conda-forge geant4). G4editor works without it.");
            return;
        }
        for (Geant4Locator.Install i : all) {
            AppLogger.raw("  " + i + (i.buildable() ? "" : "  (no CMake package: cannot build)")
                + ", " + i.datasets().size() + " data sets");
        }
    }

    public static void material(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 material");
        if (w.isEmpty()) {
            Handlers.usage(":g4 material <name> [thickness]");
            return;
        }
        final Geometry g = Geometry.blank();
        final Script s = new Script(g, host());
        s.run("x0 " + String.join(" ", w));
    }

    private static Script.Host host() {
        return new Script.Host() {
            public void print(String t) {
                AppLogger.raw(t);
            }

            public void error(String t) {
                AppLogger.error(t);
            }
        };
    }

    /** A design from a GDML file or from the geometry of a ROOT file, recognized by its content. */
    private static Geometry read(String spec) {
        final Path p = local(spec);
        try {
            final GeometryFiles.Loaded r = GeometryFiles.read(p, null);
            for (String w : r.warnings()) {
                AppLogger.warn(w);
            }
            return r.geometry();
        } catch (Exception e) {
            AppLogger.error("Cannot read " + p + ": " + e.getMessage());
            return null;
        }
    }

    /** :g4 convert: GDML to ROOT, ROOT to GDML, without ROOT and without opening the editor. */
    public static void convert(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 convert");
        if (w.size() < 2) {
            Handlers.usage(":g4 convert <in.gdml|in.root> <out.root|out.gdml> [portable]");
            return;
        }
        final Path in = local(w.get(0));
        final Path out = local(w.get(1));
        final GeometryFiles.Format f = GeometryFiles.byName(out) == GeometryFiles.Format.ROOT ? GeometryFiles.Format.ROOT
            : w.size() > 2 && w.get(2).startsWith("port") ? GeometryFiles.Format.GDML_PORTABLE : GeometryFiles.Format.GDML;
        try {
            final long t0 = System.nanoTime();
            final List<String> notes = GeometryFiles.convert(in, out, f);
            AppLogger.success(String.format(java.util.Locale.ROOT, "%s -> %s (%s, %.2f s)", in.getFileName(), out, f.label,
                (System.nanoTime() - t0) / 1e9));
            for (String n : notes) {
                AppLogger.raw("  " + n);
            }
        } catch (Exception e) {
            AppLogger.error("Cannot convert " + in + ": " + e.getMessage());
        }
    }

    public static void check(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 check");
        if (w.isEmpty()) {
            Handlers.usage(":g4 check <design.gdml> [points]");
            return;
        }
        final Geometry g = read(w.get(0));
        if (g == null) {
            return;
        }
        final int res = w.size() > 1 ? Integer.parseInt(w.get(1)) : 1000;
        final long t0 = System.nanoTime();
        final List<Overlaps.Fault> f = Overlaps.check(g, res, 0, null);
        for (Overlaps.Fault x : f) {
            AppLogger.warn(x.describe());
        }
        final String msg = String.format(Locale.ROOT, "%d placements checked with %d points each in %.0f ms: %s",
            g.placements().size(), res, (System.nanoTime() - t0) / 1e6, f.isEmpty() ? "no overlap" : f.size() + " problems");
        if (f.isEmpty()) {
            AppLogger.success(msg);
        } else {
            AppLogger.error(msg);
        }
    }

    public static void info(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 info");
        if (w.isEmpty()) {
            Handlers.usage(":g4 info <design.gdml>");
            return;
        }
        final Geometry g = read(w.get(0));
        if (g == null) {
            return;
        }
        AppLogger.result(g.volumes().size() + " volumes, " + g.placements().size() + " placements, " + g.instances().size()
            + " copies, " + g.defines().size() + " variables");
        for (Mass.Line l : Mass.report(g)) {
            AppLogger.raw(String.format(Locale.ROOT, "  %-24s %-26s x%-5d own %-12s total %s", l.lv().name(), l.lv().material(),
                l.placements(), Units.best(l.ownMass(), Units.Category.MASS), Units.best(l.totalMass(), Units.Category.MASS)));
        }
        final Budget.RayReport r = Budget.ray(g, Vec3.ZERO, Vec3.Z, true);
        AppLogger.raw(String.format(Locale.ROOT, "  along +z from the origin: %.4g X0, %.4g lambda_I over %s", r.x0(), r.lambda(),
            Units.best(r.path(), Units.Category.LENGTH)));
        for (Geometry.Issue i : g.issues()) {
            AppLogger.error(i.message());
        }
    }

    /** One finding of the assistant in the log, its fixes as the commands that apply them. */
    private static void advice(com.sphere.core.geant4.Advisor.Advice a, String prefix) {
        final String line = a.title() + ". " + a.detail();
        switch (a.level()) {
            case ERROR -> AppLogger.error(line);
            case WARNING -> AppLogger.warn(line);
            default -> AppLogger.info(line);
        }
        for (com.sphere.core.geant4.Advisor.Fix f : a.fixes()) {
            AppLogger.raw("    " + f.label() + ":" + prefix + f.command());
        }
    }

    /**
     * :g4 advise: the assistant on a Geant4 application (its C++ read as G4code reads it) or on a design. The
     * code's mistakes come with their fixes, which 'fix' writes into the files, each where the text it expects
     * still is; the detector's with the console command that fixes it.
     */
    public static void advise(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 advise");
        if (w.isEmpty()) {
            Handlers.usage(":g4 advise <application folder|design.gdml|geometry.root> [fix]");
            return;
        }
        final Path p = local(w.get(0));
        final boolean fix = w.size() > 1 && w.get(1).equalsIgnoreCase("fix");
        if (!Files.isDirectory(p)) {
            final Geometry g = read(w.get(0));
            if (g == null) {
                return;
            }
            final List<com.sphere.core.geant4.Advisor.Advice> all = com.sphere.core.geant4.Advisor.review(g);
            AppLogger.result(p.getFileName() + ": " + all.size() + " findings of the design assistant");
            for (com.sphere.core.geant4.Advisor.Advice a : all) {
                advice(a, " :g4 do " + w.get(0) + " ");
            }
            return;
        }
        final List<CppGeometry.Source> src = CppGeometry.sourcesOf(p);
        final CppGeometry.Result r = CppGeometry.read(src, p);
        final Map<Path, String> texts = new LinkedHashMap<>();
        for (CppGeometry.Source s : src) {
            texts.put(s.path().toAbsolutePath().normalize(), s.text());
        }
        final List<CodeAdvisor.Finding> code = CodeAdvisor.review(r, texts);
        AppLogger.result(p.getFileName() + ": " + (r.entry().isEmpty() ? "no detector read" : r.entry() + " read, "
            + r.geometry().volumes().size() + " volumes") + "; " + code.size() + " finding" + (code.size() == 1 ? "" : "s")
            + " in the code");
        final List<CodeAdvisor.Edit> edits = new ArrayList<>();
        for (CodeAdvisor.Finding f : code) {
            final String at = p.relativize(f.file().toAbsolutePath().normalize()) + ":" + f.line() + ":" + f.column() + "  ";
            switch (f.severity()) {
                case ERROR -> AppLogger.error(at + f.title());
                case WARNING -> AppLogger.warn(at + f.title());
                default -> AppLogger.info(at + f.title());
            }
            AppLogger.raw("    " + f.detail() + (f.fix() == null ? "" : "  Fix: " + f.fix().label()));
            if (f.fix() != null) {
                edits.addAll(f.fix().edits());
            }
        }
        if (r.geometry().world() != null) {
            r.geometry().settings().putAll(CodeAdvisor.gun(texts, p));
            for (com.sphere.core.geant4.Advisor.Advice a : com.sphere.core.geant4.Advisor.review(r.geometry())) {
                if (!a.title().contains("share copy numbers")) {
                    advice(a.fixes().isEmpty() ? a : new com.sphere.core.geant4.Advisor.Advice(a.level(), a.title(),
                        a.detail(), a.target(), List.of()), "");
                }
            }
        }
        if (!fix) {
            if (!edits.isEmpty()) {
                AppLogger.raw("  :g4 advise " + w.get(0) + " fix   writes the " + edits.size() + " fixes into the code"
                    + " (or open it in :g4code, Assistant tab)");
            }
            return;
        }
        // the fixes, file by file, the last first so that the earlier offsets hold
        int written = 0;
        final Map<Path, List<CodeAdvisor.Edit>> byFile = new LinkedHashMap<>();
        for (CodeAdvisor.Edit e : edits) {
            byFile.computeIfAbsent(e.file().toAbsolutePath().normalize(), k -> new ArrayList<>()).add(e);
        }
        for (Map.Entry<Path, List<CodeAdvisor.Edit>> e : byFile.entrySet()) {
            final StringBuilder b = new StringBuilder(texts.get(e.getKey()));
            final List<CodeAdvisor.Edit> list = new ArrayList<>(e.getValue());
            list.sort((x, y) -> y.start() - x.start());
            int floor = Integer.MAX_VALUE, n = 0;
            for (CodeAdvisor.Edit x : list) {
                if (x.end() <= floor && x.end() <= b.length() && b.substring(x.start(), x.end()).equals(x.expected())) {
                    b.replace(x.start(), x.end(), x.text());
                    floor = x.start();
                    n++;
                }
            }
            try {
                Files.writeString(e.getKey(), b.toString());
                written += n;
            } catch (Exception ex) {
                AppLogger.error("Cannot write " + e.getKey() + ": " + ex.getMessage());
            }
        }
        AppLogger.success(written + " fixes written into " + byFile.size() + " file" + (byFile.size() == 1 ? "" : "s"));
    }

    public static void export(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 export");
        if (w.size() < 2) {
            Handlers.usage(":g4 export <design.gdml> <folder>");
            return;
        }
        final Geometry g = read(w.get(0));
        if (g == null) {
            return;
        }
        try {
            final List<Path> files = new CppExport(g, CppExport.Options.defaults(g)).write(local(w.get(1)));
            AppLogger.success("Geant4 application written: " + files.size() + " files in " + local(w.get(1)));
        } catch (Exception e) {
            AppLogger.error("Cannot export: " + e.getMessage());
        }
    }

    public static void doCommand(String input, CommandExecutionContext ctx) {
        // the script keeps its own quotes
        final List<String> w = quotedWords(input, ":g4 do");
        if (w.size() < 2) {
            Handlers.usage(":g4 do <design.gdml> <G4editor command>");
            return;
        }
        final String file = w.get(0).replace("\"", "");
        final Path p = local(file);
        final Geometry g = Files.isRegularFile(p) ? read(file) : Geometry.blank();
        if (g == null) {
            return;
        }
        final Script s = new Script(g, new Script.Host() {
            public void print(String t) {
                AppLogger.raw(t);
            }

            public void error(String t) {
                AppLogger.error(t);
            }

            public void edit(String label, Runnable r) {
                r.run();
                g.rebuild();
            }
        });
        s.run(String.join(" ", w.subList(1, w.size())));
        try {
            final GeometryFiles.Format f = Files.isRegularFile(p) ? GeometryFiles.detect(p) : GeometryFiles.byName(p);
            for (String n : GeometryFiles.write(g, p, f)) {
                AppLogger.warn(n);
            }
            AppLogger.success("saved " + p);
        } catch (Exception e) {
            AppLogger.error("Cannot save " + p + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // The engine
    // ------------------------------------------------------------------

    private static volatile Geant4Bridge bridge;

    public static void bridge(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 bridge");
        final String what = w.isEmpty() ? "status" : w.get(0);
        switch (what) {
            case "build" -> new Thread(() -> {
                final Geant4BridgeCompiler.Result r = Geant4BridgeCompiler.getOrBuild(settings(), AppLogger::raw, true);
                if (r.ok()) {
                    AppLogger.success(r.message() + ": " + r.binary());
                } else {
                    AppLogger.error(r.message());
                }
            }, "g4-bridge-build").start();
            case "test" -> new Thread(() -> {
                // The channel without Geant4: the transport engine, both transports, a round trip each
                final Geant4BridgeCompiler.Result r = Geant4BridgeCompiler.buildTestEngine(settings(), AppLogger::debug);
                if (!r.ok()) {
                    AppLogger.error(r.message());
                    return;
                }
                for (Geant4Bridge.Transport t : Geant4Bridge.Transport.values()) {
                    final long t0 = System.nanoTime();
                    try (Geant4Bridge b = Geant4Bridge.start(List.of(r.binary().toString()), Map.of(),
                        Geant4BridgeCompiler.runtimeDir(), t, AppLogger::warn)) {
                        final Map<String, Object> pong = b.call("ping", Map.of()).get();
                        AppLogger.success(String.format(Locale.ROOT, "%s transport: %s in %.0f ms", t,
                            G4Json.str(pong, "engine", "?"), (System.nanoTime() - t0) / 1e6));
                    } catch (Exception e) {
                        AppLogger.error(t + " transport failed: " + e.getMessage());
                    }
                }
            }, "g4-bridge-test").start();
            case "stop" -> {
                if (bridge != null) {
                    bridge.close();
                    bridge = null;
                    AppLogger.info("geant4-bridge stopped");
                }
            }
            default -> {
                final Path bin = Geant4BridgeCompiler.binary();
                AppLogger.raw("  engine: " + (Files.isRegularFile(bin) ? bin : "not built (:g4 bridge build)"));
                AppLogger.raw("  running: " + (bridge != null && bridge.alive() ? bridge.description() : "no"));
                final Geant4Locator.Install i = Geant4Locator.best(settings());
                AppLogger.raw("  Geant4: " + (i == null ? "none found (:g4 locate)" : i.toString()));
            }
        }
    }

    public static void run(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 run");
        if (w.size() < 2) {
            Handlers.usage(":g4 run <design.gdml> <events> [particle] [energy, e.g. 1GeV] [B=4 | B=bx,by,bz, in tesla] "
                + "[hepmc=events.hepmc3, the particles of each event in place of the gun]");
            return;
        }
        // a uniform field, in tesla: B=4 along z, or its three components; events to shoot in place of the gun
        final List<String> rest = new ArrayList<>(w.subList(2, w.size()));
        final double[] field = new double[3];
        Path events = null;
        for (java.util.Iterator<String> it = rest.iterator(); it.hasNext(); ) {
            final String t = it.next();
            if (t.toLowerCase(Locale.ROOT).startsWith("hepmc=")) {
                events = local(t.substring(6));
                if (!Files.isRegularFile(events)) {
                    AppLogger.error("hepmc=" + t.substring(6) + ": no such file");
                    return;
                }
                it.remove();
            } else if (t.toLowerCase(Locale.ROOT).startsWith("b=")) {
                final String[] c = t.substring(2).split(",");
                try {
                    for (int i = 0; i < c.length && i < 3; i++) {
                        field[c.length == 1 ? 2 : i] = Double.parseDouble(c[i].replaceAll("(?i)t(esla)?$", ""));
                    }
                } catch (NumberFormatException e) {
                    AppLogger.error("B=" + t.substring(2) + ": the field is in tesla, B=4 along z or B=bx,by,bz");
                    return;
                }
                it.remove();
            }
        }
        final Path design = local(w.get(0));
        final Path hepmc = events;
        new Thread(() -> {
            try {
                if (bridge == null || !bridge.alive()) {
                    final Geant4BridgeCompiler.Result r = Geant4BridgeCompiler.getOrBuild(settings(), AppLogger::raw, false);
                    if (!r.ok()) {
                        AppLogger.error(r.message());
                        return;
                    }
                    bridge = Geant4BridgeCompiler.start(r, settings(), AppLogger::warn);
                } else {
                    bridge.close();
                    bridge = null;
                    run(input, ctx);
                    return;
                }
                bridge.call("load", Map.of("path", bridge.enginePath(design))).get();
                final Map<String, Object> args = new LinkedHashMap<>();
                args.put("events", Integer.parseInt(w.get(1)));
                args.put("particle", rest.size() > 0 ? rest.get(0) : "e-");
                args.put("energy_MeV", rest.size() > 1 ? com.sphere.core.geant4.Expr.eval(com.sphere.core.geant4.Inputs.normalize(
                    rest.get(1), Units.Category.ENERGY, "mm"), null) : 1000.0);
                args.put("field_T", List.of(field[0], field[1], field[2]));
                args.put("trackEvents", 0);
                if (hepmc != null) {
                    // the particles that leave each event, from where they were made, in place of the gun
                    final com.sphere.core.geant4.HepMCPrimaries.Written p = com.sphere.core.geant4.HepMCPrimaries.write(
                        hepmc, Integer.parseInt(w.get(1)), hepmc.resolveSibling(hepmc.getFileName() + ".primaries.txt"));
                    args.put("primaries", bridge.enginePath(p.file()));
                    AppLogger.info(String.format(Locale.ROOT, "Primaries from %s: %d events, %.1f particles each%s",
                        hepmc.getFileName(), p.events(), (double) p.particles() / p.events(), p.events() < Integer.parseInt(
                        w.get(1)) ? ", taken again in turn" : ""));
                }
                final Geometry g = read(w.get(0));
                if (g != null) {
                    args.put("physics", com.sphere.core.geant4.Advisor.recommendedPhysicsList(g));
                    args.put("position_mm", List.of(0, 0, -0.99 * g.world().solid().extent().maxZ()));
                }
                final Map<String, Object> r = bridge.call("run", args,
                    (f, m) -> AppLogger.stream(String.format(Locale.ROOT, "  %3.0f%% %s", 100 * f, m))).get();
                AppLogger.success(String.format(Locale.ROOT, "%d events in %.1f s (%s)", (int) G4Json.num(r, "events", 0),
                    G4Json.num(r, "time_ms", 0) / 1000, G4Json.str(r, "physics", "")));
                if (G4Json.num(r, "primaries_events", 0) > 0 && G4Json.num(r, "primaries_unknown", 0) > 0) {
                    AppLogger.warn(String.format(Locale.ROOT, "%d primaries Geant4 has no particle for were left out",
                        (int) G4Json.num(r, "primaries_unknown", 0)));
                }
                for (Map.Entry<String, Object> e : G4Json.obj(r, "edep").entrySet()) {
                    AppLogger.raw(String.format(Locale.ROOT, "  %-24s mean %s  rms %s", e.getKey(),
                        Units.best(G4Json.num(e.getValue(), "mean_MeV", 0), Units.Category.ENERGY),
                        Units.best(G4Json.num(e.getValue(), "rms_MeV", 0), Units.Category.ENERGY)));
                }
                for (String l : RunAdvisor.report(r)) {
                    AppLogger.raw(l);
                }
                if (g != null && hepmc == null) {
                    estimate(r, g, design.getFileName().toString(), field);
                }
                if (g != null) {
                    for (com.sphere.core.geant4.Advisor.Advice a : RunAdvisor.review(r, g)) {
                        advice(a, "  :g4 do " + w.get(0) + " ");
                    }
                }
            } catch (Exception e) {
                AppLogger.error("geant4-bridge: " + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage()));
            }
        }, "g4-run").start();
    }

    /** The run beside what :g4 fate expects of the same beam, shot along z from the back of the world. */
    private static void estimate(Map<String, Object> r, Geometry g, String design, double[] field) {
        if (field[0] != 0 || field[1] != 0 || field[2] != 0) {
            AppLogger.raw("  No estimate beside it: :g4 fate knows no magnetic field.");
            return;
        }
        try {
            final Vec3 from = new Vec3(0, 0, -0.99 * g.world().solid().extent().maxZ());
            for (String l : ParticleCommands.wrap(FateComparison.lines(r, g, design, from, Vec3.Z), 110)) {
                AppLogger.raw(l);
            }
        } catch (RuntimeException e) {
            AppLogger.debug(":g4 fate has no estimate for this run: " + e);
        }
    }

    // ------------------------------------------------------------------
    // Geant4's UI commands
    // ------------------------------------------------------------------

    private static UiCommands catalog() {
        try {
            return UiCommands.get();
        } catch (Exception e) {
            AppLogger.error("Cannot read the Geant4 command catalog: " + e.getMessage());
            return null;
        }
    }

    /** :g4 commands: the top directories, a directory's content, a command's help, or the commands holding a word. */
    public static void uiCommands(String input, CommandExecutionContext ctx) {
        final UiCommands u = catalog();
        if (u == null) {
            return;
        }
        final String q = Handlers.args(input, ":g4 commands");
        if (q.isEmpty() || q.equals("/")) {
            AppLogger.result(u.size() + " Geant4 UI commands (" + u.version() + "), by directory:");
            for (String d : u.subdirectories("/")) {
                listDirectory(u, d);
            }
            AppLogger.raw("  :g4 commands /run/   a directory     :g4 commands /run/beamOn   a command     "
                + ":g4 commands energy   a search");
            return;
        }
        if (q.startsWith("/")) {
            final UiCommands.Command c = u.find(q);
            if (c != null) {
                for (String l : u.describe(c)) {
                    AppLogger.raw(l);
                }
                return;
            }
            final UiCommands.Directory d = u.directory(q);
            if (d != null) {
                AppLogger.result(d.path() + (d.guidance().isEmpty() ? "" : "  " + d.guidance().get(0)));
                for (String sub : u.subdirectories(d.path())) {
                    listDirectory(u, sub);
                }
                for (UiCommands.Command x : u.in(d.path())) {
                    AppLogger.raw(String.format(Locale.ROOT, "  %-44s %s", x.path(), x.summary()));
                }
                return;
            }
            final List<String> near = u.complete(q);
            if (!near.isEmpty()) {
                AppLogger.result("Commands and directories beginning with " + q + ":");
                near.forEach(p -> AppLogger.raw("  " + p));
                return;
            }
        }
        final List<UiCommands.Command> found = u.search(q.startsWith("/") ? q.substring(q.lastIndexOf('/') + 1) : q);
        if (found.isEmpty()) {
            AppLogger.warn("No Geant4 command matches " + q);
            return;
        }
        AppLogger.result(found.size() + " commands match " + q + (found.size() > 60 ? " (the first 60)" : "") + ":");
        for (UiCommands.Command x : found.subList(0, Math.min(60, found.size()))) {
            AppLogger.raw(String.format(Locale.ROOT, "  %-44s %s", x.path(), x.summary()));
        }
    }

    private static void listDirectory(UiCommands u, String d) {
        final UiCommands.Directory dir = u.directory(d);
        AppLogger.raw(String.format(Locale.ROOT, "  %-34s %4d  %s", d, u.countUnder(d),
            dir == null || dir.guidance().isEmpty() ? "" : dir.guidance().get(0).strip()));
    }

    /** The engine, started when it is not running (built first when needed). */
    private static Geant4Bridge engine() throws Exception {
        if (bridge != null && bridge.alive()) {
            return bridge;
        }
        final Geant4BridgeCompiler.Result r = Geant4BridgeCompiler.getOrBuild(settings(), AppLogger::raw, false);
        if (!r.ok()) {
            throw new IllegalStateException(r.message());
        }
        bridge = Geant4BridgeCompiler.start(r, settings(), AppLogger::warn);
        return bridge;
    }

    /** :g4 ui: one Geant4 UI command applied by geant4-bridge, checked against the catalog first. */
    public static void ui(String input, CommandExecutionContext ctx) {
        final String command = Handlers.args(input, ":g4 ui");
        if (!command.startsWith("/")) {
            Handlers.usage(":g4 ui </directory/command> [parameters]   e.g. :g4 ui /run/verbose 1");
            return;
        }
        final UiCommands u = catalog();
        if (u != null) {
            for (UiCommands.Finding f : u.check(command)) {
                if (f.kind() != UiCommands.Finding.Kind.FOREIGN) {
                    AppLogger.warn(f.message());
                }
            }
        }
        new Thread(() -> {
            try {
                final Map<String, Object> r = engine().call("ui", Map.of("command", command)).get();
                final String out = G4Json.str(r, "output", "");
                if (!out.isBlank()) {
                    out.lines().forEach(AppLogger::stream);
                }
                final int code = (int) G4Json.num(r, "code", -1);
                if (code == 0) {
                    AppLogger.success(command);
                } else {
                    AppLogger.error(command + ": " + uiFailure(code));
                }
            } catch (Exception e) {
                AppLogger.error("geant4-bridge: " + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage()));
            }
        }, "g4-ui").start();
    }

    /** G4UImanager::ApplyCommand's code: the hundreds say what, the units which parameter. */
    private static String uiFailure(int code) {
        final String what = switch (code / 100) {
            case 1 -> "command not found";
            case 2 -> "not available in the current application state";
            case 3 -> "parameter out of range";
            case 4 -> "parameter unreadable";
            case 5 -> "parameter not among the candidates";
            case 6 -> "alias not found";
            default -> "failed (code " + code + ")";
        };
        return code % 100 != 0 && code / 100 >= 3 && code / 100 <= 5 ? what + " (parameter " + code % 100 + ")" : what;
    }

    /** :g4 macro: every line of a macro checked as G4UImanager would, without Geant4. */
    public static void macro(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 macro");
        if (w.isEmpty()) {
            Handlers.usage(":g4 macro <file.mac>");
            return;
        }
        final UiCommands u = catalog();
        if (u == null) {
            return;
        }
        final Path p = local(w.get(0));
        checkMacro(u, p, true);
    }

    /** Problems of a macro, printed with their line numbers; the count of them. */
    private static int checkMacro(UiCommands u, Path p, boolean verbose) {
        final List<String> lines;
        try {
            lines = Files.readAllLines(p);
        } catch (Exception e) {
            AppLogger.error("Cannot read " + p + ": " + e.getMessage());
            return -1;
        }
        int problems = 0, commands = 0;
        final List<String> foreign = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            final String l = lines.get(i).strip();
            if (l.startsWith("/")) {
                commands++;
            }
            for (UiCommands.Finding f : u.check(l)) {
                if (f.error()) {
                    AppLogger.warn(p.getFileName() + ":" + (i + 1) + "  " + f.message());
                    problems++;
                } else if (verbose || f.kind() == UiCommands.Finding.Kind.NOTE) {
                    AppLogger.info(p.getFileName() + ":" + (i + 1) + "  " + f.message());
                } else {
                    foreign.add(UiCommands.tokens(l).get(0));
                }
            }
        }
        if (!foreign.isEmpty()) {
            AppLogger.info(p.getFileName() + ": not Geant4's, so the application's own: "
                + String.join(" ", new java.util.LinkedHashSet<>(foreign)));
        }
        if (problems == 0 && verbose) {
            AppLogger.success(p.getFileName() + ": " + commands + " commands, none Geant4 would refuse");
        } else if (problems > 0) {
            AppLogger.warn(p.getFileName() + ": " + problems + " problem(s) in " + commands + " commands");
        }
        return problems;
    }

    // ------------------------------------------------------------------
    // A Geant4 application in C++: compiled with CMake, run in batch
    // ------------------------------------------------------------------

    /** :g4 build: configure and compile an application folder against the Geant4 found. */
    public static void buildApp(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 build");
        if (w.isEmpty()) {
            Handlers.usage(":g4 build <application folder> [clean]");
            return;
        }
        if (Geant4AppBuilder.running()) {
            AppLogger.error("A Geant4 build or run is going on (:g4 sim stop ends it)");
            return;
        }
        final Path folder = local(w.get(0));
        final boolean clean = w.size() > 1 && w.get(1).equalsIgnoreCase("clean");
        new Thread(() -> {
            final long t0 = System.nanoTime();
            final Geant4AppBuilder.Build b = Geant4AppBuilder.build(folder, clean, settings(), AppLogger::stream);
            if (b.ok()) {
                AppLogger.success(String.format(Locale.ROOT, "%s (%.0f s)", b.message(), (System.nanoTime() - t0) / 1e9));
            } else {
                AppLogger.error(b.message());
            }
        }, "g4-build").start();
    }

    /** :g4 sim: build (incrementally), then run the program in batch on a macro, from its build directory. */
    public static void sim(String input, CommandExecutionContext ctx) {
        final List<String> w = words(input, ":g4 sim");
        if (w.isEmpty()) {
            Handlers.usage(":g4 sim <application folder> [macro.mac] [arguments...]   |   :g4 sim stop");
            return;
        }
        if (w.get(0).equals("stop")) {
            if (Geant4AppBuilder.stop()) {
                AppLogger.info("Geant4 build or run stopped");
            } else {
                AppLogger.info("No Geant4 build or run is going on");
            }
            return;
        }
        if (Geant4AppBuilder.running()) {
            AppLogger.error("A Geant4 build or run is going on (:g4 sim stop ends it)");
            return;
        }
        final Path folder = local(w.get(0));
        final List<String> given = w.subList(1, w.size());
        new Thread(() -> {
            final Geant4AppBuilder.Build b = Geant4AppBuilder.build(folder, false, settings(), AppLogger::stream);
            if (!b.ok()) {
                AppLogger.error(b.message());
                return;
            }
            final List<String> args = new ArrayList<>(given);
            if (args.isEmpty()) {
                // Without a macro the examples start an interactive session, which Sphere's console cannot drive
                final String m = Geant4AppBuilder.defaultMacro(b);
                if (m == null) {
                    AppLogger.error("Give the macro to run: :g4 sim " + w.get(0) + " <macro.mac> (no run1.mac, run.mac"
                        + " nor " + b.program() + ".in in " + b.folder() + ")");
                    return;
                }
                args.add(m);
            }
            final UiCommands u = catalog();
            final Path macro = b.folder().resolve(args.get(0));
            if (u != null && Files.isRegularFile(macro) && (args.get(0).endsWith(".mac") || args.get(0).endsWith(".in"))) {
                checkMacro(u, macro, false);
            }
            if (b.g4().datasets().isEmpty() && System.getenv("G4LEDATA") == null) {
                AppLogger.warn("No Geant4 data sets found with " + b.g4() + ": a run needing physics data will stop at"
                    + " /run/initialize (GEANT4_DATA_DIR, or install them with the Geant4 build)");
            }
            final long start = System.currentTimeMillis();
            try {
                AppLogger.info("Running " + b.program() + " " + String.join(" ", args) + " in " + b.buildDir());
                final int code = Geant4AppBuilder.run(b, b.program(), args, settings(), AppLogger::stream);
                final String took = String.format(Locale.ROOT, "%.1f s", (System.currentTimeMillis() - start) / 1000.0);
                if (code == 0) {
                    AppLogger.success(b.program() + " finished in " + took);
                } else {
                    AppLogger.error(b.program() + " exited with code " + code + " after " + took);
                }
                for (Path out : Geant4AppBuilder.outputs(b, start)) {
                    AppLogger.raw("  wrote " + out);
                }
                if (b.inWsl()) {
                    final String distro = b.g4().wsl().distro();
                    AppLogger.raw("  its files are in " + b.buildDir() + (distro == null ? "" : ", from Windows \\\\wsl.localhost\\"
                        + distro + b.buildDir().replace('/', '\\')));
                }
            } catch (Exception e) {
                AppLogger.error("Cannot run " + b.program() + ": " + e.getMessage());
            }
        }, "g4-sim").start();
    }
}
