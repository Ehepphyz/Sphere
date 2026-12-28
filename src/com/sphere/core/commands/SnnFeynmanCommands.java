package com.sphere.core.commands;

import com.sphere.core.snn.feynman.FeynCheck;
import com.sphere.core.snn.feynman.FeynCode;
import com.sphere.core.snn.feynman.FeynCodeReader;
import com.sphere.core.snn.feynman.FeynDiagram;
import com.sphere.core.snn.feynman.FeynEvents;
import com.sphere.core.snn.feynman.FeynExport;
import com.sphere.core.snn.feynman.FeynGenerator;
import com.sphere.core.snn.feynman.FeynGeometry;
import com.sphere.core.snn.feynman.FeynPainter;
import com.sphere.core.snn.feynman.FeynRun;
import com.sphere.core.snn.feynman.FeynSM;
import com.sphere.core.snn.feynman.FeynTemplates;
import com.sphere.utils.AppLogger;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code :snn feynman}: the Feynman diagrams of a process (as MadGraph writes one: {@code e+ e- > mu+ mu-},
 * {@code p p > t t~ / z}), of a .feyn file, of a template or of a family of templates, opened in the studio, read in
 * the console, or written without a window: a PDF (a page each, or a contact sheet of them all), SVG, PNG, a LaTeX
 * document of TikZ-Feynman pictures, .feyn, the programs drawing them in C++, ROOT, Python and Julia; sent to the
 * Plots tab, or put into the {@code :snn} graph as a cell that draws them at the end of a run.
 *
 * <p>A process giving no diagram is not left there: the model is opened up a step at a time (every order, the effective
 * g g h vertex, the light Yukawas, the CKM mixing) until diagrams come, and the console says which step gave them.
 */
final class SnnFeynmanCommands {

    private SnnFeynmanCommands() {
    }

    static final String USAGE = ":snn feynman [process | file.feyn | template | family | templates | particles | examples]"
        + " [--list] [--pdf [file]] [--sheet [file]] [--svg [file|folder]] [--png [file|folder]] [--tikz [file]] [--feyn [file]]"
        + " [--cpp|--root|--python|--julia [file]] [--scode [cpp|python|julia|root]] [--plots] [--graph [root]] [--send [where]]"
        + " [--studio] [--open] [--only 1,3-5] [--name NAME] [--momenta] [--no-labels] [--dots] [--lib] [--ckm] [--yukawa] [--heft]"
        + " [--all-orders]";

    /** What the studio's File menu does, from the console (':feynman' or ':snn feynman'). */
    static final String FILE_USAGE = ":feynman open <file.feyn | program .cpp .C .py .jl | events .hepmc .lhe[.gz] | N>"
        + " [--event N] [--generate]  |  :feynman save [file]  |  :feynman save-as <file.feyn|.cpp|.C|.py|.jl|.pdf|.svg|.png|.tex>"
        + "  |  :feynman program <cpp|root|python|julia> [file] [what]  |  :feynman run [cpp|root|python|julia | program] [what]"
        + "  |  :feynman events <file> [--event N] [--generate] [--list] [--pdf ...]  |  :feynman hepmc [index] [--generate] [--list]"
        + "  |  :feynman new | recent | tools | close";

    static final String SCODE_USAGE = ":scode feynman [process | file.feyn | template | family]"
        + " [--cpp|--python|--julia|--root [file|folder]] [--name NAME] [--in folder] [--lib] [--momenta] [--only 1,3-5]"
        + " [--ckm] [--yukawa] [--heft] [--all-orders]  |  :scode feynman link|insert|edit <program> [--at LINE]"
        + "  |  :scode feynman show|rewrite|unlink|help";

    static void register() {
        final String what = "Feynman diagrams: the studio (a ribbon after PTC Creo's) on a process written as MadGraph writes it"
            + " (e+ e- > mu+ mu-, g g > t t~, p p > z > e+ e-), a .feyn file or a template; or, without a window, the diagrams read"
            + " in the console and written as PDF (a page each, or a contact sheet), SVG, PNG, LaTeX (TikZ-Feynman), .feyn, a C++,"
            + " ROOT, Python or Julia program that draws them, the Plots tab, or a cell of the :snn graph. Usage: " + USAGE;
        CommandDefinitions.register(":snn feynman", what + "  |  " + FILE_USAGE, SnnFeynmanCommands::feynman);
        CommandDefinitions.register(":feynman", "Feynman Studio on its own, without :snn (" + what.substring(0, 1).toLowerCase(Locale.ROOT)
            + what.substring(1) + ")  |  " + FILE_USAGE, SnnFeynmanCommands::feynman);
        CommandDefinitions.register(":feyn", "Feynman Studio at once (:feynman in short). Alone: the studio as it was left, brought"
            + " forward when it is open. With a process (:feyn e+ e- > mu+ mu-), a file (diagrams .feyn, a program .cpp .C .py .jl,"
            + " events .lhe .hepmc) or the number of a recent file (:feyn 1, the last one): the studio on it, no 'open' needed."
            + " Every form of :feynman works: :feyn open|save|save-as|program|run|events|hepmc|tools|recent|new|close, --pdf,"
            + " --cpp, --list...", SnnFeynmanCommands::feynman);
        // the studio's File menu, a command each (listed under system by :help)
        final String[][] verbs = {
            {"open", "Feynman Studio on a file, as its kind says: diagrams (.feyn); a program of C++, Python or Julia (its diagrams"
                + " taken, the program one with the studio from then on); events of HepMC3, HepMC2, Les Houches or HEPEVT, compressed"
                + " or not (each event's hard process drawn, Alt+→ the next). A number opens a recent file again."
                + " Usage: :feynman open <file | N> [--event N] [--generate]"},
            {"save", "The studio's diagrams saved: in its own file (its .feyn, or the program it is one with), else in the file"
                + " given, as its extension says. Usage: :feynman save [file]"},
            {"save-as", "The studio's diagrams in a file of any kind: .feyn (the studio's file from then on), a program .cpp .C .py"
                + " .jl (one with the studio from then on), .pdf, .svg, .png, .tex. Usage: :feynman save-as <file>"},
            {"program", "A program drawing Feynman diagrams (the studio's, or those of a process, a file, a template, an event),"
                + " written in C++, ROOT, Python or Julia. Usage: :feynman program <cpp|root|python|julia> [file] [what] [--open] [--lib]"},
            {"run", "A program run: one of C++ (compiled by the compiler of settings.conf in its own standard), ROOT, Python or Julia, or that of the diagrams (the studio's,"
                + " a process's, a file's, an event's) written then run; what it says in the console, the PDF it draws opened in"
                + " :spdf. Usage: :feynman run [cpp|root|python|julia | program] [what]"},
            {"events", "Events read and drawn: each event's hard process as its generator marks it (HepMC3, HepMC2, Les Houches,"
                + " HEPEVT; .gz and .zst too), in the studio or the console, written as any flag asks."
                + " Usage: :feynman events <file> [--event N] [--generate] [--list] [--pdf|--svg|--png|--tikz|--feyn|--cpp|--root"
                + "|--python|--julia [file]]"},
            {"hepmc", "The events :hepmc holds drawn in Feynman Studio (Alt+→ the next), or read in the console with --list."
                + " Usage: :feynman hepmc [index] [--generate] [--list]"},
            {"tools", "The compilers and interpreters Feynman Studio runs its programs with (settings.conf: GPP_DIR, PYTHON_EXEC,"
                + " JULIA_DIR, ROOT_DIR)"},
            {"recent", "The files Feynman Studio opened lately (':feyn N' opens one again)"},
            {"new", "A new set of diagrams in Feynman Studio (Ctrl+Z there gives the set before back)"},
            {"close", "Close Feynman Studio (what it holds is kept for the next time)"}};
        for (String[] v : verbs) {
            CommandDefinitions.register(":feynman " + v[0], v[1], SnnFeynmanCommands::feynman);
        }
        CommandDefinitions.register(":scode feynman", "Feynman diagrams in a program of SphereCoder (C++, Python, Julia, or a"
            + " ROOT macro), one with Feynman Studio: changed in the studio, the program follows; changed in the program, the studio"
            + " follows. The diagrams of a process, a .feyn file, a template, or the studio's; or a program of one's own linked."
            + " Usage: " + SCODE_USAGE, SnnFeynmanCommands::scode);
        // the studio made ready a few seconds after Sphere starts, when it was used before: ':feyn' opens it sooner
        com.sphere.core.snn.graph.FeynWarmUp.ahead();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What was asked
    // ------------------------------------------------------------------------------------------------------------------

    /** The flags that write a file, and the language of those writing a program. */
    private static final List<String> FILES = List.of("pdf", "sheet", "svg", "png", "tikz", "feyn", "cpp", "root", "python", "julia");
    private static final Map<String, FeynCode.Language> PROGRAMS = Map.of("cpp", FeynCode.Language.CPP, "root", FeynCode.Language.ROOT,
        "python", FeynCode.Language.PYTHON, "julia", FeynCode.Language.JULIA);
    /** Other spellings of the flags. */
    private static final Map<String, String> ALIASES = Map.ofEntries(Map.entry("tex", "tikz"), Map.entry("latex", "tikz"),
        Map.entry("c++", "cpp"), Map.entry("cxx", "cpp"), Map.entry("cc", "cpp"), Map.entry("py", "python"),
        Map.entry("jl", "julia"), Map.entry("contact-sheet", "sheet"), Map.entry("all", "all-orders"),
        Map.entry("every-order", "all-orders"), Map.entry("allorders", "all-orders"), Map.entry("light-yukawa", "yukawa"),
        Map.entry("light-yukawas", "yukawa"), Map.entry("yukawas", "yukawa"), Map.entry("labels-off", "no-labels"),
        Map.entry("nolabels", "no-labels"), Map.entry("vertex-dots", "dots"), Map.entry("diagram", "only"),
        Map.entry("diagrams", "only"), Map.entry("library", "lib"), Map.entry("window", "studio"), Map.entry("cell", "graph"),
        Map.entry("ls", "list"), Map.entry("read", "list"), Map.entry("plot", "plots"), Map.entry("folder", "in"),
        Map.entry("dir", "in"), Map.entry("into", "in"), Map.entry("spherecoder", "scode"), Map.entry("coder", "scode"),
        Map.entry("live", "scode"), Map.entry("line", "at"), Map.entry("evt", "event"), Map.entry("events", "event"),
        Map.entry("gen", "generate"), Map.entry("all-diagrams", "generate"));
    /** Extensions a word must end with to be read as the file a flag writes. */
    private static final List<String> EXTENSIONS = List.of(".pdf", ".svg", ".png", ".tex", ".tikz", ".feyn", ".cpp", ".cxx",
        ".cc", ".c", ".py", ".jl");
    private static final Set<String> PLACES = Set.of("pdf", "sheet", "tikz", "graph", "cpp", "root", "python", "julia");

    /** The words naming the diagrams, and the flags with their values ("" when none). */
    record Ask(String what, Map<String, String> flags) {
        boolean has(String flag) {
            return flags.containsKey(flag);
        }

        String value(String flag) {
            final String v = flags.get(flag);
            return v == null || v.isBlank() ? null : v;
        }

        boolean writes() {
            for (String f : FILES) {
                if (has(f)) {
                    return true;
                }
            }
            return has("plots") || has("graph");
        }
    }

    static Ask read(String rest) {
        final List<String> words = new ArrayList<>();
        final Map<String, String> flags = new LinkedHashMap<>();
        final List<String> tokens = tokens(rest == null ? "" : rest);
        for (int i = 0; i < tokens.size(); i++) {
            final String t = tokens.get(i);
            if (!t.startsWith("--") || t.length() <= 2) {
                words.add(t);
                continue;
            }
            String name = t.substring(2);
            String value = "";
            final int eq = name.indexOf('=');
            if (eq > 0) {
                value = name.substring(eq + 1);
                name = name.substring(0, eq);
            }
            name = name.toLowerCase(Locale.ROOT);
            name = alias(name);
            if (eq <= 0 && i + 1 < tokens.size() && takes(name, tokens.get(i + 1))) {
                value = tokens.get(++i);
            }
            flags.put(name, value);
        }
        return new Ask(String.join(" ", words).trim(), flags);
    }

    /** Whether the word after a flag is its value (else it is a word of the process). */
    private static boolean takes(String flag, String next) {
        if (next.startsWith("--")) {
            return false;
        }
        return switch (flag) {
            case "name", "in" -> true;
            case "at", "event" -> next.matches("[0-9]+");
            case "scode" -> language(next) != null;
            case "only" -> next.matches("[0-9][0-9,;\\- ]*");
            case "send" -> PLACES.contains(next.toLowerCase(Locale.ROOT)) || PLACES.contains(alias(next.toLowerCase(Locale.ROOT)));
            case "graph" -> next.equalsIgnoreCase("root") || next.equalsIgnoreCase("cpp");
            default -> FILES.contains(flag) && fileLike(next);
        };
    }

    /** A word that names a file or a folder, never one of a process ("/" excludes a particle, "e-" is a particle). */
    static boolean fileLike(String t) {
        if (t.length() < 2) {
            return false;
        }
        final String l = t.toLowerCase(Locale.ROOT);
        for (String e : EXTENSIONS) {
            if (l.endsWith(e) && l.length() > e.length()) {
                return true;
            }
        }
        return t.endsWith("/") || t.endsWith("\\") || t.contains("\\") || t.matches("^[A-Za-z]:.*") || t.startsWith("./")
            || t.startsWith("../") || t.startsWith("~/");
    }

    /** The words of a line, a quoted one ("My diagrams.pdf") kept whole. */
    static List<String> tokens(String s) {
        final List<String> out = new ArrayList<>();
        final StringBuilder b = new StringBuilder();
        char quote = 0;
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    b.append(c);
                }
            } else if ((c == '"' || c == '\'') && b.isEmpty()) {
                quote = c;
                quoted = true;
            } else if (Character.isWhitespace(c)) {
                if (!b.isEmpty() || quoted) {
                    out.add(b.toString());
                    b.setLength(0);
                    quoted = false;
                }
            } else {
                b.append(c);
            }
        }
        if (!b.isEmpty() || quoted) {
            out.add(b.toString());
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The command
    // ------------------------------------------------------------------------------------------------------------------

    static void feynman(String input, CommandExecutionContext ctx) {
        final Ask a = read(rest(input));
        MlCommands.background("snn-feynman", () -> {
            try {
                run(a);
            } catch (RuntimeException | LinkageError e) {
                AppLogger.error("snn feynman: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        });
    }

    /** What follows the command's name in its line: ':snn feynman', ':feynman' or ':feyn' (never ':feyn' cut out of ':feynman'). */
    static String rest(String line) {
        final String t = line == null ? "" : line.trim();
        if (t.toLowerCase(Locale.ROOT).startsWith(":snn")) {
            return Handlers.args(t, ":snn feynman");
        }
        int end = 0;
        while (end < t.length() && !Character.isWhitespace(t.charAt(end))) {
            end++;
        }
        final String head = t.substring(0, end).toLowerCase(Locale.ROOT);
        return head.equals(":feyn") || head.equals(":feynman") ? t.substring(end).trim() : Handlers.args(t, ":feynman");
    }

    /** The diagrams asked for: where they come from, a name for their files, and the process they were generated from. */
    record Source(List<FeynDiagram> diagrams, String what, String name, String process, Path file, FeynSM.Options model,
                  boolean everyOrder) {
    }

    static void run(Ask a) {
        if (verb(a)) {                  // open, save, save-as, program, run, events, hepmc, tools, recent, new, close
            return;
        }
        final String w = a.what();
        final String key = w.toLowerCase(Locale.ROOT);
        final boolean display = !GraphicsEnvironment.isHeadless();
        switch (key) {
            case "help", "?" -> {
                help();
                return;
            }
            case "particles", "particle", "table" -> {
                particles();
                return;
            }
            case "examples", "example", "processes" -> {
                examples();
                return;
            }
            case "templates", "template" -> {
                if (!a.writes() && !a.has("send") && !a.has("studio") && !a.has("list")) {
                    templates();
                    return;
                }
            }
            default -> {
                // diagrams to find
            }
        }
        if (w.isEmpty() && !a.writes() && !a.has("list") && !a.has("send") && !a.has("scode")) {
            if (!display) {
                AppLogger.warn("The Feynman studio needs a display. Without one, ':feyn <process | file> --pdf' (or --sheet,"
                    + " --tikz, --cpp, --python, --julia, --root, --list) writes the diagrams all the same.");
                help();
                return;
            }
            com.sphere.core.snn.graph.FeynStudio.open();
            AppLogger.info("Feynman Studio opens (as it was left); ':feyn help' says what else :feyn does from the console.");
            return;
        }
        if (w.isEmpty() && a.has("scode") && display && !a.has("only") && !a.has("list") && !a.has("send")) {
            // the studio's own diagrams, as they are, in a program one with it (nothing else to write from them)
            final Target t = target(a);
            boolean more = a.has("plots") || a.has("graph");
            for (String f : FILES) {
                more |= a.has(f) && PROGRAMS.get(f) != t.lang();
            }
            if (!more) {
                live(a, null, null, t.lang(), t.path());
                return;
            }
        }
        Source s = source(a);
        if (s == null) {
            return;
        }
        if (s.process() == null) {           // drawn, not generated: read in the model where they hold together
            final FeynSM.Options fit = fitModel(s.diagrams(), s.model());
            if (!fit.equals(s.model())) {
                AppLogger.info("Read with " + modelText(fit, s.model()) + ": the vertices drawn need it");
                s = new Source(s.diagrams(), s.what(), s.name(), s.process(), s.file(), fit, s.everyOrder());
            }
        }
        List<FeynDiagram> ds = s.diagrams();
        if (a.has("only")) {
            ds = only(ds, a.value("only"));
            if (ds.isEmpty()) {
                return;
            }
        }
        final boolean wantsStudio = a.has("studio") || !a.writes() && !a.has("list") && !a.has("send");
        if (a.has("list") || !display && !a.writes()) {
            list(s, ds);
        }
        final FeynGeometry.Options geo = new FeynGeometry.Options(!a.has("no-labels"), a.has("momenta"), a.has("dots"), 1.0, null);
        final String name = a.value("name") != null ? FeynCode.identifier(a.value("name")) : s.name();
        final FeynCode.Options code = new FeynCode.Options(name, !a.has("lib"), a.has("momenta"));
        // --scode: the program one with the studio, in the language it names, else in that of a program flag given
        final Target target = a.has("scode") ? target(a) : new Target(null, null);
        final FeynCode.Language live = target.lang();
        final String livePath = target.path();
        final List<Path> written = new ArrayList<>();
        for (String f : FILES) {
            if (a.has(f) && !(display && live != null && PROGRAMS.get(f) == live)) {
                try {                                   // one that fails leaves the others written
                    written.addAll(write(f, a.value(f), ds, geo, code, name));
                } catch (IOException | RuntimeException e) {
                    AppLogger.error("snn feynman --" + f + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            }
        }
        if (a.has("plots")) {
            plots(ds, geo, name);
        }
        if (a.has("graph")) {
            if (display) {
                final boolean root = "root".equalsIgnoreCase(a.value("graph"));
                com.sphere.core.snn.graph.GraphWindow.insertFeynman(ds, root);
                AppLogger.result("Into the :snn graph: a cell drawing " + count(ds) + (root ? " with ROOT" : "")
                    + " at the end of a run (a double click on it opens the studio)");
            } else {
                AppLogger.warn("The :snn graph needs a display: --cpp, --python, --julia or --root write the program instead.");
            }
        }
        if (a.has("open") && display) {
            open(written);
        }
        if (a.has("scode")) {
            if (display) {
                live(a, w.isEmpty() && !a.has("only") ? null : s, ds, live, livePath);
                return;
            }
            final String flag = live == null ? null : flagOf(live);
            if (flag != null && !a.has(flag)) {
                try {
                    write(flag, livePath, ds, geo, code, name);
                } catch (IOException | RuntimeException e) {
                    AppLogger.error("snn feynman --scode: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            }
            AppLogger.warn("Feynman Studio needs a display: " + (flag == null ? "--cpp, --python, --julia or --root writes the program,"
                : "the program is written,") + " but it cannot be kept one with the studio here.");
            return;
        }
        if (a.has("send") || wantsStudio) {
            if (!display) {
                if (a.has("send") || a.has("studio")) {
                    AppLogger.warn("The Feynman studio needs a display: the diagrams are listed above; --pdf, --tikz or --cpp writes them.");
                }
                return;
            }
            studio(a, s, ds);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Where the diagrams come from
    // ------------------------------------------------------------------------------------------------------------------

    private static Source source(Ask a) {
        final String w = a.what();
        final FeynSM.Options model = new FeynSM.Options(a.has("ckm"), a.has("yukawa"), a.has("heft"));
        final boolean every = a.has("all-orders");
        if (w.isEmpty() || w.equalsIgnoreCase("studio") || w.equalsIgnoreCase("last")) {
            List<FeynDiagram> held = null;
            if (!w.equalsIgnoreCase("last") && !GraphicsEnvironment.isHeadless()) {
                held = com.sphere.core.snn.graph.FeynStudio.held();
            }
            if (held != null && !held.isEmpty()) {
                return new Source(held, "the diagrams in the studio", slugOf(held), null, null, model, every);
            }
            final Path last = com.sphere.core.snn.graph.FeynStudio.home().resolve("last.feyn");
            if (Files.isRegularFile(last)) {
                final Source s = fromFile(last, model, every);
                return s == null ? null : new Source(s.diagrams(), "the diagrams the studio left last time", s.name(), null, last, model, every);
            }
            AppLogger.warn("Which diagrams? Give a process (e+ e- > mu+ mu-), a .feyn file or a template ('" + ":snn feynman templates"
                + "' lists them); the studio's own are taken when it is open.");
            return null;
        }
        // a .feyn file (or any file of diagrams), a program's block, an event of a file of events
        if (!w.contains(">")) {
            try {
                final Path p = Handlers.resolve(w).toPath();
                if (Files.isRegularFile(p)) {
                    if (FeynEvents.isEventFile(p)) {
                        return fromEvents(p, a, model, every);
                    }
                    if (FeynRun.languageOf(p) != null) {
                        return fromProgram(p, model, every);
                    }
                    return fromFile(p, model, every);
                }
                if (!w.toLowerCase(Locale.ROOT).endsWith(".feyn")) {
                    final Path feyn = Handlers.resolve(w + ".feyn").toPath();
                    if (Files.isRegularFile(feyn)) {
                        return fromFile(feyn, model, every);
                    }
                    final Path inHome = com.sphere.core.snn.graph.FeynStudio.home().resolve(w.endsWith(".feyn") ? w : w + ".feyn");
                    if (Files.isRegularFile(inHome)) {
                        return fromFile(inHome, model, every);
                    }
                } else {
                    AppLogger.warn("No file " + p);
                    return null;
                }
            } catch (java.nio.file.InvalidPathException notAPath) {
                // a process or a template
            }
            final Source t = template(w, model, every);
            if (t != null) {
                return t;
            }
        }
        return process(w, model, every);
    }

    private static Source fromFile(Path p, FeynSM.Options model, boolean every) {
        try {
            final List<FeynDiagram> ds = FeynDiagram.parse(Files.readString(p, StandardCharsets.UTF_8));
            if (ds.isEmpty()) {
                AppLogger.warn(p + " holds no diagram.");
                return null;
            }
            String n = p.getFileName().toString();
            n = n.toLowerCase(Locale.ROOT).endsWith(".feyn") ? n.substring(0, n.length() - 5) : n;
            AppLogger.info(p + ": " + count(ds));
            return new Source(ds, p.toString(), FeynCode.identifier(n), null, p, model, every);
        } catch (IOException e) {
            AppLogger.warn(p + " could not be read: " + e.getMessage());
        } catch (FeynDiagram.ParseException e) {
            AppLogger.warn(p + " is not .feyn text: " + e.getMessage());
        }
        return null;
    }

    /** The diagrams of a program's blocks (C++, Python, Julia: blocks the studio wrote, or put into a program of one's own). */
    private static Source fromProgram(Path p, FeynSM.Options model, boolean every) {
        final FeynCode.Language lang = com.sphere.core.snn.feynman.FeynCodeInsert.languageOf(p.getFileName().toString());
        try {
            final String text = Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
            final List<FeynCode.Block> bs = FeynCode.blocks(text);
            if (bs.isEmpty()) {
                AppLogger.warn(p.getFileName() + " holds no block of Feynman diagrams (':scode feynman insert " + p.getFileName()
                    + "' puts the studio's in)");
                return null;
            }
            if (lang == null || lang == FeynCode.Language.ROOT) {
                AppLogger.warn(p.getFileName() + ": a ROOT macro draws with ROOT's own primitives, which are written, not read back;"
                    + " ':feynman run " + p.getFileName() + "' runs it");
                return null;
            }
            final List<FeynDiagram> ds = new ArrayList<>();
            for (FeynCode.Block b : bs) {
                ds.addAll(FeynCodeReader.read(lang, b.text(text), b.name(), List.of()));
            }
            final String stem = p.getFileName().toString().replaceFirst("\\.[^.]+$", "");
            AppLogger.info(p + ": " + count(ds) + " (" + bs.size() + (bs.size() == 1 ? " block" : " blocks") + ", " + lang.title + ")");
            return new Source(ds, p.toString(), FeynCode.identifier(stem), null, null, model, every);
        } catch (IOException e) {
            AppLogger.warn(p + " could not be read: " + e.getMessage());
        } catch (FeynCodeReader.ReadException e) {
            AppLogger.warn(p.getFileName() + ": its block of diagrams cannot be read (" + e.getMessage() + ")");
        }
        return null;
    }

    /** An event of a file of events drawn (--event N, the first by default); every diagram of its process with --generate. */
    private static Source fromEvents(Path p, Ask a, FeynSM.Options model, boolean every) {
        final int n = eventNumber(a);
        try {
            final FeynEvents.Drawn d = FeynEvents.read(p, n);
            AppLogger.info(p.getFileName() + ", " + d.summary() + " — " + d.rule());
            if (a.has("generate") && !d.toGenerate().isEmpty()) {
                AppLogger.info("Every diagram of " + d.toGenerate() + ", the process of event " + n);
                return process(d.toGenerate(), model, every);
            }
            return new Source(List.of(d.diagram()), "event " + n + " of " + p.getFileName(), FeynCode.identifier(stem(p) + "_event" + n),
                null, null, model, every);
        } catch (IOException | RuntimeException e) {
            AppLogger.warn(p.getFileName() + ": " + e.getMessage());
            return null;
        }
    }

    /** A file's name without its extensions: run.lhe.gz is run. */
    private static String stem(Path p) {
        final String n = p.getFileName().toString();
        final int dot = n.indexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    private static int eventNumber(Ask a) {
        final String v = a.value("event");
        if (v == null) {
            return 1;
        }
        try {
            return Math.max(1, Integer.parseInt(v.trim()));
        } catch (NumberFormatException e) {
            AppLogger.warn("--event takes a number (from 1): " + v);
            return 1;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // :feynman open, save, save-as, program, run, events, hepmc, tools, recent, new, close: the studio's File menu
    // ------------------------------------------------------------------------------------------------------------------

    /** A verb of the studio's File menu done; false when the words are none (a process, a file, a template). */
    private static boolean verb(Ask a) {
        final String w = a.what();
        final int sp = w.indexOf(' ');
        final String verb = (sp < 0 ? w : w.substring(0, sp)).toLowerCase(Locale.ROOT);
        final String arg = sp < 0 ? "" : w.substring(sp + 1).trim();
        final boolean display = !GraphicsEnvironment.isHeadless();
        switch (verb) {
            case "open" -> openVerb(arg, a, display);
            case "save" -> saveVerb(arg, display, false);
            case "save-as", "saveas" -> saveVerb(arg, display, true);
            case "program", "programs" -> programVerb(arg, a);
            case "run" -> runVerb(arg, a, display);
            case "events", "event" -> {
                if (arg.isEmpty()) {
                    AppLogger.warn("Which events? Usage: :feynman events <file> [--event N] [--generate] [--list] [--pdf ...]");
                    return true;
                }
                final Path p = existing(arg);
                if (p != null) {
                    if (FeynEvents.isEventFile(p)) {
                        eventsAt(p, a, display);
                    } else {
                        AppLogger.warn(p.getFileName() + " is not a file of events (HepMC3, HepMC2, Les Houches, HEPEVT; .gz and .zst"
                            + " too)");
                    }
                }
            }
            case "hepmc" -> {
                int index = -1;
                if (!arg.isEmpty()) {
                    try {
                        index = Integer.parseInt(arg.trim());
                    } catch (NumberFormatException e) {
                        AppLogger.warn("Usage: :feynman hepmc [index] [--generate] [--list]");
                        return true;
                    }
                }
                held(index, a.has("generate"), a.has("list"));
            }
            case "tools" -> {
                if (!arg.isEmpty()) {
                    return false;
                }
                tools();
            }
            case "recent" -> {
                if (!arg.isEmpty()) {
                    return false;
                }
                recent();
            }
            case "new" -> {
                if (!arg.isEmpty()) {
                    return false;
                }
                if (display) {
                    com.sphere.core.snn.graph.FeynStudio.openNew();
                    AppLogger.info("Feynman Studio: a new set of diagrams (Ctrl+Z there gives the set before back)");
                } else {
                    AppLogger.warn("Feynman Studio needs a display.");
                }
            }
            case "close" -> {
                if (!arg.isEmpty()) {
                    return false;
                }
                com.sphere.core.snn.graph.FeynStudio.closeIfOpen();
                AppLogger.info("Feynman Studio closes (what it holds is kept for the next time)");
            }
            default -> {
                // a file of events, a program or diagrams named alone, or a recent file's number: the studio on it, as
                // File › Open does (':feyn 1' the last file opened)
                if (w.isEmpty() || w.contains(">")) {
                    return false;
                }
                if (w.matches("[0-9]{1,2}")) {
                    final Path r = existing(w);                 // says so when there is no such recent file
                    if (r != null) {
                        if (a.writes() || a.has("list") || a.has("send") || a.has("scode") || a.has("only")) {
                            run(new Ask(r.toString(), a.flags()));          // as if its path were given
                        } else {
                            openVerb(r.toString(), a, display);
                        }
                    }
                    return true;
                }
                final Path p = quietFile(w);
                if (p == null) {
                    return false;
                }
                if (FeynEvents.isEventFile(p)) {
                    eventsAt(p, a, display);
                    return true;
                }
                final boolean plain = !a.writes() && !a.has("list") && !a.has("send") && !a.has("scode") && !a.has("only");
                final boolean feyn = p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".feyn");
                if (display && plain && (FeynRun.languageOf(p) != null || feyn)) {
                    openVerb(w, a, true);               // its own file from then on: Save writes back to it
                    return true;
                }
                return false;
            }
        }
        return true;
    }

    /** A file named in the console, when it is there (else null, said nothing). */
    private static Path quietFile(String w) {
        try {
            final Path p = Handlers.resolve(w).toPath();
            return Files.isRegularFile(p) ? p : null;
        } catch (RuntimeException notAPath) {
            return null;
        }
    }

    /** A file named in the console: as given, from the studio's folder, or one of its recent files by its number. */
    private static Path existing(String arg) {
        if (arg.matches("[0-9]{1,2}")) {
            final List<Path> r = com.sphere.core.snn.graph.FeynStudio.recentFiles();
            final int k = Integer.parseInt(arg);
            if (k >= 1 && k <= r.size()) {
                return r.get(k - 1);
            }
            AppLogger.warn("No recent file " + k + ": ':feyn recent' lists " + (r.isEmpty() ? "none yet" : "1 to " + r.size()));
            return null;
        }
        try {
            final Path p = Handlers.resolve(arg).toPath();
            if (Files.isRegularFile(p)) {
                return p;
            }
            final Path inHome = com.sphere.core.snn.graph.FeynStudio.home().resolve(arg);
            if (Files.isRegularFile(inHome)) {
                return inHome;
            }
            AppLogger.warn("No file " + p);
        } catch (RuntimeException e) {
            AppLogger.warn("Not a file name: " + arg);
        }
        return null;
    }

    /** ':feynman open FILE': the studio on it, as File › Open (Ctrl+O) does. */
    private static void openVerb(String arg, Ask a, boolean display) {
        if (arg.isEmpty()) {
            if (display) {
                com.sphere.core.snn.graph.FeynStudio.open();
                AppLogger.info("Feynman Studio opens (as it was left): File › Open (Ctrl+O) takes diagrams, programs and events");
            } else {
                AppLogger.warn("Feynman Studio needs a display: ':feyn <process | file> --list' reads diagrams in the console.");
            }
            return;
        }
        final Path p = existing(arg);
        if (p == null) {
            return;
        }
        if (FeynEvents.isEventFile(p)) {
            eventsAt(p, a, display);
            return;
        }
        if (!display) {
            final FeynSM.Options model = new FeynSM.Options(a.has("ckm"), a.has("yukawa"), a.has("heft"));
            final Source s = FeynRun.languageOf(p) != null ? fromProgram(p, model, false) : fromFile(p, model, false);
            if (s != null) {
                list(s, s.diagrams());
                com.sphere.core.snn.graph.FeynStudio.remember(p);
            }
            return;
        }
        com.sphere.core.snn.graph.FeynStudio.openPath(p);
        final FeynCode.Language l = FeynRun.languageOf(p);
        AppLogger.info("Feynman Studio opens on " + p.getFileName() + (l == null ? "" : " (" + l.title + ": its diagrams taken, the"
            + " program one with the studio from now on; Ctrl+S saves it, Ctrl+R runs it)"));
    }

    /** ':feynman save [FILE]' and ':feynman save-as FILE': File › Save and Save As. */
    private static void saveVerb(String arg, boolean display, boolean as) {
        if (!display) {
            AppLogger.warn("Feynman Studio needs a display: ':feynman <process | file> --feyn|--pdf|--cpp [file]' writes diagrams"
                + " without it.");
            return;
        }
        if (com.sphere.core.snn.graph.FeynStudio.held() == null) {
            AppLogger.warn("Feynman Studio is not open: ':feynman' opens it, ':feynman open <file>' on a file.");
            return;
        }
        if (arg.isEmpty()) {
            if (as) {
                AppLogger.warn("Usage: :feynman save-as <file.feyn | .cpp | .C | .py | .jl | .pdf | .svg | .png | .tex>");
                return;
            }
            com.sphere.core.snn.graph.FeynStudio.saveTo(null);
            AppLogger.info("Feynman Studio saves its diagrams in its own file (Save As asks where when it has none)");
            return;
        }
        Path p;
        try {
            p = Handlers.resolve(arg).toPath();
        } catch (RuntimeException e) {
            AppLogger.warn("Not a file name: " + arg);
            return;
        }
        if (!p.getFileName().toString().contains(".")) {
            p = p.resolveSibling(p.getFileName() + ".feyn");
        }
        com.sphere.core.snn.graph.FeynStudio.saveTo(p);
        final FeynCode.Language l = FeynRun.languageOf(p);
        AppLogger.result("Feynman Studio saves its diagrams in " + p + (l != null ? " (" + l.title + ", one with the studio from now on)"
            : p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".feyn") ? " (its file from now on)" : ""));
    }

    /** ':feynman program LANG [file] [what]': the program written, as --cpp (--root, --python, --julia) writes it. */
    private static void programVerb(String arg, Ask a) {
        final List<String> words = tokens(arg);
        final FeynCode.Language lang = words.isEmpty() ? null : language(words.get(0));
        if (lang == null) {
            AppLogger.warn("Usage: :feynman program <cpp|root|python|julia> [file] [process | file.feyn | template | events]"
                + " [--open] [--lib]");
            return;
        }
        String file = "";
        final List<String> what = new ArrayList<>();
        for (String x : words.subList(1, words.size())) {
            final String l = x.toLowerCase(Locale.ROOT);
            if (file.isEmpty() && (l.endsWith(".cpp") || l.endsWith(".cxx") || l.endsWith(".cc") || x.endsWith(".C") || l.endsWith(".py")
                || l.endsWith(".jl"))) {
                file = x;
            } else {
                what.add(x);
            }
        }
        final Map<String, String> flags = new LinkedHashMap<>(a.flags());
        flags.put(flagOf(lang), file);
        run(new Ask(String.join(" ", what), flags));
    }

    /**
     * ':feynman run [LANG | program] [what]': a program of one's own run, or the program of the diagrams (the studio's, a
     * process's, a file's, an event's) written in the studio's folder and run; what it says in the console, the PDF it
     * draws opened in :spdf.
     */
    private static void runVerb(String arg, Ask a, boolean display) {
        final List<String> words = tokens(arg);
        FeynCode.Language lang = words.isEmpty() ? null : language(words.get(0));
        final int from = lang == null ? 0 : 1;
        if (lang == null && !arg.isEmpty()) {
            final Path p = quietFile(arg);
            final FeynCode.Language own = p == null ? null : FeynRun.languageOf(p);
            if (own != null) {
                runProgram(p, own, display);
                return;
            }
        }
        if (lang == null) {
            for (String f : List.of("cpp", "root", "python", "julia")) {
                if (a.has(f) && lang == null) {
                    lang = PROGRAMS.get(f);
                }
            }
        }
        if (lang == null) {
            lang = FeynCode.Language.CPP;
        }
        final Source s = source(new Ask(String.join(" ", words.subList(from, words.size())), a.flags()));
        if (s == null) {
            return;
        }
        List<FeynDiagram> ds = s.diagrams();
        if (a.has("only")) {
            ds = only(ds, a.value("only"));
            if (ds.isEmpty()) {
                return;
            }
        }
        final String name = a.value("name") != null ? FeynCode.identifier(a.value("name")) : s.name();
        final FeynCode.Options o = new FeynCode.Options(name, true, a.has("momenta"));
        try {
            final Path dir = com.sphere.core.snn.graph.FeynStudio.home().resolve("programs");
            Files.createDirectories(dir);
            final Path target = dir.resolve(FeynCode.fileName(lang, o));
            Files.writeString(target, FeynCode.program(lang, ds, o), StandardCharsets.UTF_8);
            AppLogger.info("Written: " + target + " — " + count(ds) + " of " + s.what());
            runProgram(target, lang, display);
        } catch (IOException | RuntimeException e) {
            AppLogger.error(":feynman run: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    /** A program run (a C++ one compiled first); what it says in the console, the PDF it draws opened in :spdf. */
    private static void runProgram(Path p, FeynCode.Language lang, boolean display) {
        AppLogger.info("▶ " + p + " (" + lang.title + ")");
        final FeynRun.Result r = FeynRun.run(p, lang, 300);
        final String[] lines = r.text().split("\\R");
        if (r.ok()) {
            AppLogger.result(p.getFileName() + " " + lines[0]);
        } else {
            AppLogger.error(p.getFileName() + " " + lines[0]);
        }
        for (int i = 1; i < lines.length; i++) {
            AppLogger.raw("  " + lines[i]);
        }
        final Path pdf = r.pdf();
        if (pdf != null && display) {
            openPdf(pdf);
        }
    }

    /** A PDF shown in :spdf (or by the system without Sphere's window). */
    private static void openPdf(Path pdf) {
        javax.swing.SwingUtilities.invokeLater(() -> {
            try {
                final com.sphere.ui.SphereCoderFrame fr = com.sphere.Sphere.editorWindow();
                if (fr != null) {
                    if ((fr.getExtendedState() & java.awt.Frame.ICONIFIED) != 0) {
                        fr.setExtendedState(fr.getExtendedState() & ~java.awt.Frame.ICONIFIED);
                    }
                    fr.setVisible(true);
                    fr.toFront();
                    fr.getEditor().openPdf(pdf.toFile());
                    AppLogger.info(pdf.getFileName() + " opened in :spdf");
                    return;
                }
            } catch (RuntimeException | LinkageError e) {
                // the system's viewer then
            }
            try {
                java.awt.Desktop.getDesktop().open(pdf.toFile());
            } catch (IOException | RuntimeException e) {
                AppLogger.info("The PDF is at " + pdf);
            }
        });
    }

    /**
     * Events of a file: their processes listed (--list, or without a display), an event (--event N) read and written as
     * the flags ask (--pdf, --cpp...), the studio opened on it (Alt+→ the next) unless only that was asked.
     */
    private static void eventsAt(Path p, Ask a, boolean display) {
        final int n = eventNumber(a);
        final boolean listing = a.has("list") || !display;
        try {
            if (listing) {
                final FeynEvents.Survey s = FeynEvents.survey(p, 20000, 10000);
                final String[] lines = s.text().split("\n");
                AppLogger.result(p.getFileName() + ": " + lines[0]);
                for (int i = 1; i < lines.length; i++) {
                    AppLogger.raw("  " + lines[i]);
                }
            }
            if (listing || a.writes()) {
                final FeynEvents.Drawn d = FeynEvents.read(p, n);
                said(d);
                if (a.writes()) {
                    final String name = a.value("name") != null ? FeynCode.identifier(a.value("name"))
                        : FeynCode.identifier(stem(p) + "_event" + n);
                    writeAll(a, List.of(d.diagram()), name, display);
                }
                com.sphere.core.snn.graph.FeynStudio.remember(p);
            }
        } catch (IOException | RuntimeException e) {
            AppLogger.warn(p.getFileName() + ": " + e.getMessage());
            return;
        }
        if (display && (a.has("studio") || !a.has("list") && !a.writes())) {
            com.sphere.core.snn.graph.FeynStudio.openEvents(p, n, a.has("generate"));
            AppLogger.info("Feynman Studio opens on " + p.getFileName() + ", event " + n + (a.has("generate")
                ? ", every diagram of its process" : "") + " (Alt+→ the next event, File › Events › Processes in the File)");
        }
    }

    /** An event drawn, in the console: its reaction, how it was found, its production, the process to generate. */
    private static void said(FeynEvents.Drawn d) {
        AppLogger.result(d.summary());
        AppLogger.raw("  " + d.rule());
        if (!d.production().isEmpty() && !d.production().equals(d.process())) {
            AppLogger.raw("  production: " + d.production());
        }
        if (!d.toGenerate().isEmpty()) {
            AppLogger.raw("  every diagram of it: :feynman " + d.toGenerate());
        }
    }

    /** The files the flags ask for written (and opened with --open), the Plots tab and the :snn graph as well. */
    private static void writeAll(Ask a, List<FeynDiagram> ds, String name, boolean display) {
        final FeynGeometry.Options geo = new FeynGeometry.Options(!a.has("no-labels"), a.has("momenta"), a.has("dots"), 1.0, null);
        final FeynCode.Options code = new FeynCode.Options(name, !a.has("lib"), a.has("momenta"));
        final List<Path> written = new ArrayList<>();
        for (String f : FILES) {
            if (a.has(f)) {
                try {
                    written.addAll(write(f, a.value(f), ds, geo, code, name));
                } catch (IOException | RuntimeException e) {
                    AppLogger.error(":feynman --" + f + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            }
        }
        if (a.has("plots")) {
            plots(ds, geo, name);
        }
        if (a.has("graph") && display) {
            com.sphere.core.snn.graph.GraphWindow.insertFeynman(ds, "root".equalsIgnoreCase(a.value("graph")));
            AppLogger.result("Into the :snn graph: a cell drawing " + count(ds) + " at the end of a run");
        }
        if (a.has("open") && display) {
            open(written);
        }
    }

    /**
     * An event ':hepmc' holds (from 0; -1 its current one): in the studio (Alt+→ the next), or read in the console with
     * the processes of them all ('list', or without a display). ':hepmc feynman' and ':feynman hepmc' come here.
     */
    static void held(int index, boolean generate, boolean list) {
        final FeynEvents.Held h = FeynEvents.held();
        if (h == null) {
            AppLogger.warn(":hepmc holds no event: ':hepmc read <file>' (or ':hepmc toy') makes some; ':feynman events <file>' reads"
                + " a file directly.");
            return;
        }
        final int size = h.events().size();
        final int i = index < 0 ? Math.max(0, Math.min(h.current(), size - 1)) : index;
        if (i >= size) {
            AppLogger.warn("No event " + i + ": :hepmc holds " + size + (size == 1 ? " (0)" : " (0 to " + (size - 1) + ")"));
            return;
        }
        final boolean display = !GraphicsEnvironment.isHeadless();
        if (list || !display) {
            final FeynEvents.Survey s = FeynEvents.survey(h.events(), "HepMC3 (:hepmc)");
            final String[] lines = s.text().split("\n");
            AppLogger.result(":hepmc" + (h.source() == null || h.source().isBlank() ? "" : " (" + h.source() + ")") + ": " + lines[0]);
            for (int k = 1; k < lines.length; k++) {
                AppLogger.raw("  " + lines[k]);
            }
            said(FeynEvents.draw(h.events().get(i), i, ":hepmc", "HepMC3 (:hepmc)"));
            return;
        }
        com.sphere.core.snn.graph.FeynStudio.openHeld(i, generate);
        AppLogger.info("Feynman Studio opens on event " + i + " of :hepmc" + (generate ? ", every diagram of its process" : "")
            + " (Alt+→ the next event)");
    }

    private static void tools() {
        AppLogger.result("The tools Feynman Studio runs its programs with (settings.conf names them):");
        for (String line : FeynRun.toolsText().split("\\R")) {
            AppLogger.raw(line);
        }
        AppLogger.raw("  ':feynman run cpp|root|python|julia [process]' writes the program and runs it; ':feynman run <file>' runs"
            + " one of yours.");
    }

    private static void recent() {
        final List<Path> r = com.sphere.core.snn.graph.FeynStudio.recentFiles();
        if (r.isEmpty()) {
            AppLogger.info("Feynman Studio has opened no file yet: ':feynman open <file>' (diagrams, programs, events)");
            return;
        }
        AppLogger.result("Opened lately in Feynman Studio (':feyn N' opens one again):");
        int n = 0;
        for (Path p : r) {
            AppLogger.raw(String.format(Locale.ROOT, "  %2d  %s", ++n, p));
        }
    }

    /** A template by its name (whole, or words of it found in one name alone), a family of them, or all of them. */
    private static Source template(String w, FeynSM.Options model, boolean every) {
        String k = w.trim();
        if (k.toLowerCase(Locale.ROOT).startsWith("template ")) {
            k = k.substring(9).trim();
        }
        final String lk = k.toLowerCase(Locale.ROOT);
        if (lk.equals("templates") || lk.equals("template") || lk.equals("all templates") || lk.equals("catalogue")
            || lk.equals("catalog")) {
            final List<FeynDiagram> ds = new ArrayList<>();
            for (FeynTemplates.Template t : FeynTemplates.all()) {
                ds.add(t.diagram());
            }
            return new Source(ds, "every template", "feynman_templates", null, null, model, every);
        }
        for (Map.Entry<String, List<FeynTemplates.Template>> f : FeynTemplates.byFamily().entrySet()) {
            if (f.getKey().equalsIgnoreCase(k)) {
                final List<FeynDiagram> ds = new ArrayList<>();
                for (FeynTemplates.Template t : f.getValue()) {
                    ds.add(t.diagram());
                }
                return new Source(ds, "the " + f.getKey() + " templates", FeynCode.identifier("templates_" + f.getKey()), null, null,
                    model, every);
            }
        }
        FeynTemplates.Template found = FeynTemplates.find(k);
        if (found == null) {
            final List<FeynTemplates.Template> hits = new ArrayList<>();
            final String[] words = fold(k).split("\\s+");
            for (FeynTemplates.Template t : FeynTemplates.all()) {
                final String n = fold(t.name() + " " + t.note());
                boolean all = true;
                for (String word : words) {
                    all &= !word.isEmpty() && n.contains(word);
                }
                if (all) {
                    hits.add(t);
                }
            }
            if (hits.size() == 1) {
                found = hits.get(0);
            } else if (hits.size() > 1) {
                final List<FeynDiagram> ds = new ArrayList<>();
                for (FeynTemplates.Template t : hits) {
                    ds.add(t.diagram());
                }
                AppLogger.info("'" + k + "': " + hits.size() + " templates — " + String.join(", ", hits.stream().map(FeynTemplates.Template::name).toList()));
                return new Source(ds, hits.size() + " templates matching '" + k + "'", FeynCode.identifier("templates_" + k), null, null,
                    model, every);
            }
        }
        if (found == null) {
            return null;
        }
        final FeynDiagram d = found.diagram();
        AppLogger.info("Template: " + found.name() + " (" + found.family() + ") — " + found.note());
        return new Source(List.of(d), found.name(), FeynCode.identifier(slugOf(List.of(d))), null, null, model, every);
    }

    /** Letters folded to compare words: no case, no accent, Greek and super/subscripts read as Latin words. */
    private static String fold(String s) {
        String n = java.text.Normalizer.normalize(s.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFKD).replaceAll("\\p{M}+", "");
        n = n.replace("γ", " gamma ").replace("μ", " mu ").replace("ν", " nu ").replace("τ", " tau ").replace("π", " pi ")
            .replace("β", " beta ").replace("α", " alpha ").replace("ε", " epsilon ").replace("–", "-").replace("→", " ");
        return n.replaceAll("\\s+", " ").trim();
    }

    /** The order a process asks for, written by itself: "QED<=2", "QCD=0", "WEIGHTED<=99"... */
    private static final Pattern ORDERS = Pattern.compile("(?i)\\b(QED|QCD|HIG|WEIGHTED)\\s*(<=|==|=|<)");

    /**
     * The diagrams of a process, in the model asked; when it gives none, the model opened up a step at a time (every
     * order; the g g h vertex; the light Yukawas; the CKM mixing; all of them) until diagrams come.
     */
    private static Source process(String w, FeynSM.Options model, boolean every) {
        String typed = w.trim();
        if (typed.toLowerCase(Locale.ROOT).startsWith("generate ")) {
            typed = typed.substring(9).trim();
        }
        try {
            FeynGenerator.read(typed);
        } catch (FeynGenerator.ProcessException e) {
            final String why = String.valueOf(e.getMessage());
            AppLogger.warn(why.startsWith("'" + typed + "'") ? why : "'" + typed + "': " + why);
            final List<String> close = closeTemplates(typed);
            if (!close.isEmpty()) {
                AppLogger.info("Templates near it: " + String.join(", ", close) + " (':snn feynman templates' lists them all)");
            } else if (!typed.contains(">")) {
                AppLogger.info("A process is written as MadGraph writes it: e+ e- > mu+ mu-, g g > t t~, p p > z > e+ e- / a."
                    + " ':snn feynman examples' gives some, ':snn feynman templates' the diagrams every physicist draws.");
            }
            return null;
        }
        record Try(FeynSM.Options model, boolean every, String why) {
        }
        final List<Try> tries = new ArrayList<>();
        tries.add(new Try(model, every, null));
        if (!every) {
            tries.add(new Try(model, true, "of every order (--all-orders)"));
        }
        if (!model.heft()) {
            tries.add(new Try(new FeynSM.Options(model.ckm(), model.lightYukawa(), true), every,
                "with the effective g g h vertex of a heavy top (--heft)"));
        }
        if (!model.lightYukawa()) {
            tries.add(new Try(new FeynSM.Options(model.ckm(), true, model.heft()), every,
                "with the Higgs coupled to the light fermions (--yukawa)"));
        }
        if (!model.ckm()) {
            tries.add(new Try(new FeynSM.Options(true, model.lightYukawa(), model.heft()), every,
                "with the CKM mixing between the generations (--ckm)"));
        }
        tries.add(new Try(new FeynSM.Options(true, true, true), true, "with every option of the model and every order"
            + " (--ckm --yukawa --heft --all-orders)"));
        for (int i = 0; i < tries.size(); i++) {
            final Try t = tries.get(i);
            final String process = t.every() && !ORDERS.matcher(typed).find() ? typed + " WEIGHTED<=99" : typed;
            try {
                final long t0 = System.nanoTime();
                final FeynGenerator.Result r = FeynGenerator.generate(process, t.model());
                final long ms = (System.nanoTime() - t0) / 1_000_000;
                if (i == 0) {
                    for (String m : r.messages()) {
                        AppLogger.info("  " + m);
                    }
                    for (FeynGenerator.Subprocess sp : r.subprocesses()) {
                        for (FeynSM.Finding f : sp.findings()) {
                            if (f.error()) {
                                AppLogger.warn("  " + sp.name() + ": " + f.text());
                            } else {
                                AppLogger.info("  " + sp.name() + ": " + f.text());
                            }
                        }
                    }
                }
                if (r.count() == 0) {
                    if (i == 0) {
                        AppLogger.warn(typed + ": no diagram in the model as asked — opening it up a step at a time...");
                    }
                    continue;
                }
                if (i == 0) {
                    AppLogger.result(typed + ": " + r.summary() + " (" + ms + " ms)");
                } else {
                    AppLogger.result(typed + ": " + r.summary() + " " + t.why() + " (none without it)");
                }
                final FeynDiagram named = new FeynDiagram();
                named.process = typed;
                return new Source(r.diagrams(), typed + " — " + r.summary(), named.slug(), typed, null, t.model(), t.every());
            } catch (FeynGenerator.ProcessException e) {
                AppLogger.warn(typed + ": " + e.getMessage());
                return null;
            } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
                AppLogger.warn(typed + ": the diagrams could not be found (" + e + ")");
                return null;
            }
        }
        AppLogger.warn(typed + ": no diagram, even with every option of the model and every order: what it asks is not allowed"
            + " at tree level (a charge, a color or a lepton number not kept), or needs a loop (the templates have some).");
        final List<String> close = closeTemplates(typed);
        if (!close.isEmpty()) {
            AppLogger.info("Templates near it: " + String.join(", ", close));
        }
        return null;
    }

    /**
     * The model diagrams drawn by hand are read in: the one asked, else the least opened up of those in which they break
     * the fewest rules (a g g H vertex needs HEFT, a u s~ W vertex the CKM mixing, an e e H vertex the light Yukawas).
     */
    static FeynSM.Options fitModel(List<FeynDiagram> ds, FeynSM.Options asked) {
        final List<FeynSM.Options> tries = List.of(asked,
            new FeynSM.Options(asked.ckm(), asked.lightYukawa(), true),
            new FeynSM.Options(asked.ckm(), true, asked.heft()),
            new FeynSM.Options(true, asked.lightYukawa(), asked.heft()),
            new FeynSM.Options(true, true, true));
        FeynSM.Options best = asked;
        long fewest = Long.MAX_VALUE;
        for (FeynSM.Options o : tries) {
            long errors = 0;
            for (FeynDiagram d : ds) {
                errors += FeynCheck.analyze(d, o).errors();
            }
            if (errors < fewest) {
                fewest = errors;
                best = o;
            }
            if (errors == 0) {
                break;
            }
        }
        return best;
    }

    /** What a model opens up beyond another, as the flags asking for it. */
    private static String modelText(FeynSM.Options m, FeynSM.Options than) {
        final List<String> on = new ArrayList<>();
        if (m.heft() && !than.heft()) {
            on.add("the effective g g H vertex (--heft)");
        }
        if (m.lightYukawa() && !than.lightYukawa()) {
            on.add("the light Yukawas (--yukawa)");
        }
        if (m.ckm() && !than.ckm()) {
            on.add("the CKM mixing (--ckm)");
        }
        return String.join(", ", on);
    }

    /** The templates whose name or words share a word with what was typed. */
    private static List<String> closeTemplates(String typed) {
        final Set<String> words = new LinkedHashSet<>();
        for (String word : fold(typed).split("[\\s>~+\\-/$]+")) {
            if (word.length() >= 2) {
                words.add(word);
            }
        }
        final List<String> out = new ArrayList<>();
        for (FeynTemplates.Template t : FeynTemplates.all()) {
            final String n = " " + fold(t.name() + " " + t.note()).replaceAll("[^a-z0-9 ]", " ") + " ";
            for (String word : words) {
                if (n.contains(" " + word + " ")) {
                    out.add(t.name());
                    break;
                }
            }
        }
        return out.size() > 6 ? out.subList(0, 6) : out;
    }

    /** "1,3-5": the diagrams kept, counted from 1. */
    static List<FeynDiagram> only(List<FeynDiagram> ds, String spec) {
        if (spec == null) {
            AppLogger.warn("--only wants diagram numbers: --only 1,3-5");
            return List.of();
        }
        final Set<Integer> keep = new TreeSet<>();
        for (String part : spec.split("[,; ]+")) {
            final Matcher m = Pattern.compile("(\\d+)(?:-(\\d+))?").matcher(part.trim());
            if (!m.matches()) {
                continue;
            }
            final int from = Integer.parseInt(m.group(1));
            final int to = m.group(2) == null ? from : Integer.parseInt(m.group(2));
            for (int i = Math.min(from, to); i <= Math.max(from, to) && i <= ds.size(); i++) {
                keep.add(i);
            }
        }
        final List<FeynDiagram> out = new ArrayList<>();
        for (int i : keep) {
            if (i >= 1) {
                out.add(ds.get(i - 1));
            }
        }
        if (out.isEmpty()) {
            AppLogger.warn("--only " + spec + ": no such diagram (there are " + ds.size() + ")");
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Read in the console
    // ------------------------------------------------------------------------------------------------------------------

    /** Every diagram: its channels and order, its shape, and what the physics check finds wrong in it. */
    private static void list(Source s, List<FeynDiagram> ds) {
        AppLogger.result(s.what() + (ds.size() == s.diagrams().size() ? "" : " — " + ds.size() + " of them kept") + ":");
        String sub = null;
        int n = 0;
        for (FeynDiagram d : ds) {
            n++;
            final String inSub = d.info.get("subprocess");
            if (inSub != null && !inSub.equals(sub)) {
                sub = inSub;
                AppLogger.raw("  " + sub);
            }
            final FeynCheck.Report r = FeynCheck.analyze(d, s.model());
            final String title = d.title.isBlank() ? "Diagram " + n : d.title;
            AppLogger.raw(String.format(Locale.ROOT, "  %3d  %s", n, title));
            final StringBuilder b = new StringBuilder("       ").append(r.summary());
            if (d.info.containsKey("orders")) {
                b.append(" · ").append(d.info.get("orders"));
            }
            if (d.info.containsKey("vertices")) {          // what the generator says of it, the order being said already
                b.append(" · ").append(d.info.get("vertices"));
            }
            AppLogger.raw(b.toString());
            if (!d.info.containsKey("vertices") && !d.note.isBlank()) {
                AppLogger.raw("       " + d.note);
            }
            for (FeynCheck.Item it : r.items()) {
                if ("error".equals(it.level()) || "warn".equals(it.level())) {
                    AppLogger.raw("       " + ("error".equals(it.level()) ? "■ " : "▲ ") + it.text());
                }
            }
        }
    }

    private static void help() {
        AppLogger.result("Feynman diagrams in Sphere: the studio (:snn → Feynman, a ribbon after PTC Creo's), and from the console:");
        final String[] rows = {
            ":snn feynman                           the studio, as it was left",
            ":snn feynman e+ e- > mu+ mu-           the studio on the diagrams of a process (as MadGraph writes it: p p > t t~ / z,",
            "                                       u u~ > z > e+ e-, e+ e- > mu+ mu- QED<=2, $ a to keep the photon out of the s-channel)",
            ":snn feynman box.feyn | <template>     the studio on a .feyn file, a template, a family of them (QED, QCD, Higgs...)",
            ":snn feynman templates | particles | examples      what the studio knows",
            "",
            "Feynman Studio on its own (':feynman', ':feyn' in short, with the system commands of :help) -- its File menu too:",
            ":feyn                                  the studio at once, as it was left (brought forward when it is open)",
            ":feyn <process | file | N>             the studio on a process, on a file (no 'open' needed), on recent file N",
            "                                       (:feyn 1 the last one); every :feynman form below works with :feyn",
            ":feynman open <file | N>               diagrams (.feyn), a program (.cpp .py .jl: one with the studio from then on),",
            "                                       events (.hepmc .lhe, .gz too: --event N, --generate every diagram of its process)",
            ":feynman save [file] | save-as <file>  in the studio's own file, or as .feyn .cpp .C .py .jl .pdf .svg .png .tex",
            ":feynman program <cpp|root|python|julia> [file] [what]   the program written (the studio's diagrams by default)",
            ":feynman run [cpp|root|python|julia | program] [what]    compiled and run with settings.conf's tools, its PDF in :spdf",
            ":feynman events <file> [--list] [--event N] [--pdf ...]  each event's hard process; --list the processes it holds",
            ":feynman hepmc [index] [--list]        the events :hepmc holds       :feynman tools | recent | new | close",
            "",
            "Without a window (the console reads them, the files are written in " + homeText() + " unless given):",
            "  --list                       each diagram: its channels, order, propagators, loops, and what is wrong in it",
            "  --pdf [file]                 a PDF, a page for each diagram          --sheet [file]   every diagram on A4 pages",
            "  --svg|--png [file|folder]    a picture for each diagram              --tikz [file]    LaTeX (TikZ-Feynman)",
            "  --feyn [file]                the .feyn text the studio reads         --plots          into Sphere's Plots tab",
            "  --cpp|--root|--python|--julia [file]   a program drawing them (C++, a ROOT macro, matplotlib, plain Julia)",
            "  --scode [cpp|python|julia|root]        that program opened in SphereCoder and one with the studio, both ways",
            "                                         (':scode feynman help': programs of one's own linked, insert, edit...)",
            "  --graph [root]               a cell of the :snn graph drawing them at the end of a run (with ROOT when asked)",
            "  --send [pdf|sheet|tikz|graph|cpp|root|python|julia]   the studio's \"Send to...\", that place chosen first",
            "  --studio  --open             the studio as well; what was written opened (PDF, pictures; programs in SphereCoder)",
            "Options: --only 1,3-5   --name NAME   --momenta   --no-labels   --dots   --lib (the program takes its library from",
            "         beside it)   --ckm --yukawa --heft (the model)   --all-orders.  A process with no diagram is tried again",
            "         with the model opened up a step at a time, and the console says which step gave diagrams.",
            "e.g. :snn feynman g g > t t~ --pdf --cpp --open        :snn feynman p p > z > e+ e- --list --only 1",
            "     :snn feynman g g > h --sheet                      :snn feynman Higgs --sheet higgs.pdf",
        };
        for (String r : rows) {
            AppLogger.raw("  " + r);
        }
    }

    private static String homeText() {
        try {
            return com.sphere.core.snn.graph.FeynStudio.home().toString();
        } catch (RuntimeException | LinkageError e) {
            return "the studio's folder";
        }
    }

    private static void templates() {
        AppLogger.result("The templates of the studio, family by family (':snn feynman <name or family> --sheet' draws them):");
        for (Map.Entry<String, List<FeynTemplates.Template>> f : FeynTemplates.byFamily().entrySet()) {
            AppLogger.raw("  " + f.getKey());
            for (FeynTemplates.Template t : f.getValue()) {
                AppLogger.raw("    " + pad(t.name(), 46) + t.note());
            }
        }
    }

    private static void examples() {
        AppLogger.result("Processes to start from (':snn feynman <process>'; '--list' reads them here):");
        for (String[] e : com.sphere.core.snn.graph.FeynStudio.examples()) {
            AppLogger.raw("  " + pad(e[0], 24) + e[1]);
        }
        final StringBuilder multi = new StringBuilder();
        for (Map.Entry<String, List<String>> m : FeynSM.multiparticles().entrySet()) {
            multi.append(multi.isEmpty() ? "" : ", ").append(m.getKey()).append(" = ").append(String.join(" ", m.getValue()));
        }
        AppLogger.raw("  Multiparticles: " + multi);
        AppLogger.raw("  '/ z' excludes a particle, '$ a' keeps it out of the s-channel, '> z >' asks for it there;"
            + " QED<=2, QCD=0 set the orders; --all-orders every order.");
    }

    private static void particles() {
        AppLogger.result("The particles of the Standard Model as the studio knows them:");
        AppLogger.raw("  " + pad("name", 8) + pad("anti", 8) + pad("charge", 8) + pad("spin", 6) + pad("mass (GeV)", 13) + pad("PDG", 7)
            + pad("kind", 10) + pad("line", 9) + "what it is");
        final Set<String> seen = new LinkedHashSet<>();
        for (FeynSM.Particle p : FeynSM.particles()) {
            if (p.isAnti() || !seen.add(p.name()) || !seen.add(p.anti()) && !p.selfConjugate()) {
                continue;
            }
            final String spin = p.spin2() % 2 == 1 ? p.spin2() + "/2" : Integer.toString(p.spin2() / 2);
            final String mass = p.mass() == 0 ? "0" : p.mass() < 0.01 ? String.format(Locale.ROOT, "%.3g", p.mass())
                : String.format(Locale.ROOT, "%.4g", p.mass());
            AppLogger.raw("  " + pad(p.name(), 8) + pad(p.selfConjugate() ? "(self)" : p.anti(), 8) + pad(p.chargeText(), 8)
                + pad(spin, 6) + pad(mass, 13) + pad(Integer.toString(p.pdg()), 7) + pad(p.kind(), 10)
                + pad(p.style().name().toLowerCase(Locale.ROOT), 9) + (p.title() == null ? "" : p.title()));
        }
    }

    private static String pad(String s, int n) {
        final String v = s == null ? "" : s;
        return v.length() >= n ? v + " " : v + " ".repeat(n - v.length());
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Written
    // ------------------------------------------------------------------------------------------------------------------

    /** The files one flag writes, at the path given (a file, or a folder for the default name), else in the studio's folder. */
    private static List<Path> write(String flag, String given, List<FeynDiagram> ds, FeynGeometry.Options geo, FeynCode.Options code,
                                    String name) throws IOException {
        final List<Path> out = new ArrayList<>();
        final FeynCode.Language lang = PROGRAMS.get(flag);
        final String extension = switch (flag) {
            case "pdf", "sheet" -> "pdf";
            case "svg" -> "svg";
            case "png" -> "png";
            case "tikz" -> "tex";
            case "feyn" -> "feyn";
            default -> lang.extension;
        };
        final String defaultName = lang != null ? FeynCode.fileName(lang, code) : name + ("sheet".equals(flag) ? "_sheet" : "") + "." + extension;
        final Path target = target(given, defaultName);
        final Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        switch (flag) {
            case "pdf" -> {
                Files.write(target, FeynExport.pdf(ds, geo, false));
                say(target, "a PDF, " + pages(ds.size()));
            }
            case "sheet" -> {
                Files.write(target, FeynExport.pdf(ds, geo, true));
                say(target, "a contact sheet of " + count(ds) + " with what each one is");
            }
            case "tikz" -> {
                Files.writeString(target, FeynExport.tikzDocument(ds, geo), StandardCharsets.UTF_8);
                say(target, "LaTeX, a TikZ-Feynman picture for each diagram (lualatex " + target.getFileName() + ")");
            }
            case "feyn" -> {
                Files.writeString(target, FeynDiagram.toText(ds), StandardCharsets.UTF_8);
                say(target, ".feyn text: ':snn feynman " + target.getFileName() + "' opens it in the studio");
            }
            case "svg", "png" -> {
                if (ds.size() == 1) {
                    picture(flag, ds.get(0), geo, target);
                    out.add(target);
                    say(target, flag.toUpperCase(Locale.ROOT));
                    return out;
                }
                final String base = target.getFileName().toString().replaceFirst("\\.[A-Za-z]+$", "");
                for (int i = 0; i < ds.size(); i++) {
                    final Path p = target.resolveSibling(base + "_" + (i + 1) + "." + extension);
                    picture(flag, ds.get(i), geo, p);
                    out.add(p);
                }
                say(target.resolveSibling(base + "_1." + extension), flag.toUpperCase(Locale.ROOT) + ", one for each of the " + ds.size()
                    + " diagrams (" + base + "_1 to _" + ds.size() + ")");
                return out;
            }
            default -> {
                Files.writeString(target, FeynCode.program(lang, ds, code), StandardCharsets.UTF_8);
                say(target, lang.title + ", " + lang.note);
                final String lib = library(lang);
                if (!code.embed() && lib != null) {
                    final Path beside = target.toAbsolutePath().resolveSibling(lib);
                    if (!Files.exists(beside)) {
                        Files.writeString(beside, FeynCode.library(lib), StandardCharsets.UTF_8);
                        say(beside, "its library, beside it");
                    }
                }
            }
        }
        out.add(target);
        return out;
    }

    private static void picture(String kind, FeynDiagram d, FeynGeometry.Options geo, Path p) throws IOException {
        if ("svg".equals(kind)) {
            Files.writeString(p, FeynExport.svg(d, geo), StandardCharsets.UTF_8);
        } else {
            javax.imageio.ImageIO.write(FeynPainter.image(FeynGeometry.of(d, geo), 220, false), "png", p.toFile());
        }
    }

    /** The file written: the path given (a folder takes the default name), else the studio's folder. */
    private static Path target(String given, String defaultName) {
        if (given == null) {
            return com.sphere.core.snn.graph.FeynStudio.home().resolve(defaultName);
        }
        final Path p = Handlers.resolve(given).toPath();
        if (given.endsWith("/") || given.endsWith("\\") || Files.isDirectory(p)) {
            return p.resolve(defaultName);
        }
        return p;
    }

    /** The library a program not carrying its own needs beside it (null: none). */
    private static String library(FeynCode.Language lang) {
        return switch (lang) {
            case CPP -> "sphere_feynman.hpp";
            case PYTHON -> "sphere_feynman.py";
            case JULIA -> "SphereFeynman.jl";
            case ROOT -> null;
        };
    }

    private static void say(Path p, String what) {
        AppLogger.result("Written: " + p.toAbsolutePath() + " — " + what);
    }

    private static void plots(List<FeynDiagram> ds, FeynGeometry.Options geo, String name) {
        if (GraphicsEnvironment.isHeadless()) {
            AppLogger.warn("The Plots tab needs a display: --png writes the pictures instead.");
            return;
        }
        int shown = 0;
        for (int i = 0; i < ds.size(); i++) {
            final java.awt.image.BufferedImage img = FeynPainter.image(FeynGeometry.of(ds.get(i), geo), 220, false);
            try {
                final java.io.File f = com.sphere.core.commands.components.rootview.RootPlotsPanel.showRendered(img,
                    "feynman_" + name + (ds.size() > 1 ? "_" + (i + 1) : ""));
                if (f != null) {
                    shown++;
                }
            } catch (RuntimeException | LinkageError e) {
                AppLogger.warn("The Plots tab is not there (" + e.getMessage() + ")");
                return;
            }
        }
        AppLogger.result("In the Plots tab: " + shown + " picture" + (shown == 1 ? "" : "s"));
    }

    /** What was written opened: a PDF or a picture as the system opens it, a program or a .tex in SphereCoder, .feyn in the studio. */
    private static void open(List<Path> written) {
        for (Path p : written) {
            final String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (n.endsWith(".feyn")) {
                com.sphere.core.snn.graph.FeynStudio.openFile(p);
            } else if (n.endsWith(".pdf") || n.endsWith(".svg") || n.endsWith(".png")) {
                try {
                    if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN)) {
                        java.awt.Desktop.getDesktop().open(p.toFile());
                    }
                } catch (IOException | RuntimeException e) {
                    AppLogger.warn(p + " could not be opened: " + e.getMessage());
                }
            } else {
                final java.io.File f = p.toFile();
                javax.swing.SwingUtilities.invokeLater(() -> {
                    try {
                        com.sphere.ui.SphereCoderFrame fr = null;
                        try {
                            fr = com.sphere.Sphere.editorWindow();
                        } catch (RuntimeException | LinkageError e) {
                            // without Sphere's main window
                        }
                        if (fr != null) {
                            fr.openFileInternally(f);
                            fr.setVisible(true);
                            fr.toFront();
                        } else {
                            com.sphere.ui.WindowManager.showFileInEditor(f);
                        }
                    } catch (RuntimeException | LinkageError e) {
                        AppLogger.warn(f + " could not be opened in SphereCoder: " + e.getMessage());
                    }
                });
            }
        }
    }

    /** The studio on the diagrams (the process generated again there, in the same model), and its "Send to..." when asked. */
    private static void studio(Ask a, Source s, List<FeynDiagram> ds) {
        final boolean send = a.has("send");
        String where = a.value("send");
        if (where != null) {
            where = where.toLowerCase(Locale.ROOT);
            where = alias(where);
            where = PROGRAMS.containsKey(where) ? PROGRAMS.get(where).name() : where;
        }
        if (s.process() != null && !a.has("only")) {
            com.sphere.core.snn.graph.FeynStudio.openProcess(s.process(), s.model(), s.everyOrder(), send, where);
            AppLogger.info("Feynman Studio opens on " + s.process() + (send ? ", then \"Send to...\"" : ""));
            return;
        }
        if (s.file() != null && !a.has("only")) {
            com.sphere.core.snn.graph.FeynStudio.openFile(s.file());
        } else {
            com.sphere.core.snn.graph.FeynStudio.open(ds, s.what());
        }
        if (send) {
            com.sphere.core.snn.graph.FeynStudio.send(where);
        }
        AppLogger.info("Feynman Studio opens on " + s.what() + (send ? ", then \"Send to...\"" : ""));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // :scode feynman -- a program of SphereCoder one with the studio
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * A language named (cpp, c++, cxx, and c++11 to c++26 alike, python, py, julia, jl, root, with or without its "--");
     * null for none.
     */
    static FeynCode.Language language(String word) {
        if (word == null || word.isBlank()) {
            return null;
        }
        String w = word.trim().toLowerCase(Locale.ROOT);
        w = w.startsWith("--") ? w.substring(2) : w;
        return PROGRAMS.get(alias(w));
    }

    /**
     * A flag or word in its usual spelling. A C++ standard (c++11, c++17, c++20, gnu++23 ...) is C++: the program is
     * built in the reader's compiler's own standard, whichever was written.
     */
    static String alias(String name) {
        if (name.matches("(c|gnu)\\+\\+\\s*\\d[0-9a-z]")) {
            return "cpp";
        }
        return ALIASES.getOrDefault(name, name);
    }

    /** The language a program one with the studio is written in (null: to be asked), and the file or folder named for it. */
    private record Target(FeynCode.Language lang, String path) {
    }

    /** --scode's language, else that of a program flag (--cpp, --python...); the file or folder that flag names. */
    private static Target target(Ask a) {
        FeynCode.Language lang = language(a.value("scode"));
        String path = null;
        for (String f : List.of("cpp", "python", "julia", "root")) {
            if (a.has(f) && (lang == null || lang == PROGRAMS.get(f)) && path == null) {
                lang = PROGRAMS.get(f);
                path = a.value(f);
            }
        }
        return new Target(lang, path);
    }

    /** The flag writing a program in a language: "cpp", "root", "python", "julia". */
    private static String flagOf(FeynCode.Language lang) {
        for (Map.Entry<String, FeynCode.Language> e : PROGRAMS.entrySet()) {
            if (e.getValue() == lang) {
                return e.getKey();
            }
        }
        return null;
    }

    static void scode(String input, CommandExecutionContext ctx) {
        final String rest = Handlers.args(input == null ? "" : input.trim(), ":scode feynman");
        final Ask a = read(rest);
        MlCommands.background("scode-feynman", () -> {
            try {
                scode(a);
            } catch (RuntimeException | LinkageError e) {
                AppLogger.error(":scode feynman: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        });
    }

    static void scode(Ask a) {
        final String w = a.what();
        final String[] words = w.isEmpty() ? new String[0] : w.split("\\s+", 2);
        final String verb = words.length == 0 ? "" : words[0].toLowerCase(Locale.ROOT);
        final String arg = words.length > 1 ? words[1].trim() : "";
        final boolean display = !GraphicsEnvironment.isHeadless();
        if (verb.equals("help") || verb.equals("?")) {
            scodeHelp();
            return;
        }
        // the link as it is: shown, written again, undone
        if (arg.isEmpty() && (verb.equals("show") || verb.equals("rewrite") || verb.equals("write") || verb.equals("unlink")
            || verb.equals("state") || verb.equals("status"))) {
            final Path linked = display ? onEdt(com.sphere.core.snn.graph.FeynScode::linked) : null;
            if (linked == null) {
                AppLogger.warn("No program is one with Feynman Studio. '" + ":scode feynman <process> --python" + "' writes one;"
                    + " ':scode feynman link <program>' links one of yours.");
                return;
            }
            switch (verb) {
                case "show" -> {
                    com.sphere.core.snn.graph.FeynScode.showProgram();
                    AppLogger.info("SphereCoder on " + linked);
                }
                case "rewrite", "write" -> {
                    com.sphere.core.snn.graph.FeynScode.rewrite();
                    AppLogger.result("The block of " + linked.getFileName() + " written again from the studio");
                }
                case "unlink" -> {
                    com.sphere.core.snn.graph.FeynScode.unlink();
                    AppLogger.result("Unlinked: " + linked + " stays as it is, the studio and it go their own ways");
                }
                default -> AppLogger.result(onEdt(com.sphere.core.snn.graph.FeynScode::state) + "  (" + linked + ")");
            }
            return;
        }
        // a program of one's own: linked (its block taken, else one put in), the studio's diagrams put in, its block taken
        final boolean own = verb.equals("link") || verb.equals("insert") || verb.equals("put") || verb.equals("edit")
            || verb.equals("take");
        if (own && arg.isEmpty()) {
            AppLogger.warn("Which program? ':scode feynman " + verb + " <file.cpp | file.py | file.jl | file.C>'"
                + (verb.equals("insert") || verb.equals("put") ? " [--at LINE]" : ""));
            return;
        }
        if (own) {
            final Path p = Handlers.resolve(arg).toPath().toAbsolutePath().normalize();
            if (!Files.isRegularFile(p)) {
                AppLogger.warn("No file " + p + (verb.equals("link") || verb.equals("insert") ? " (':scode feynman <process> --cpp "
                    + p.getFileName() + "' writes a new program)" : ""));
                return;
            }
            final FeynCode.Language lang = com.sphere.core.snn.feynman.FeynCodeInsert.languageOf(p.getFileName().toString());
            if (lang == null) {
                AppLogger.warn(p.getFileName() + ": the studio writes C++ (.cpp .h), ROOT macros (.C), Python (.py) and Julia (.jl)");
                return;
            }
            if (!display) {
                AppLogger.warn("Feynman Studio needs a display to be one with " + p.getFileName() + ".");
                return;
            }
            switch (verb) {
                case "insert", "put" -> {
                    int at = -1;
                    if (a.value("at") != null) {
                        try {
                            at = offsetOfLine(Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n"),
                                Integer.parseInt(a.value("at")));
                        } catch (IOException | NumberFormatException e) {
                            AppLogger.warn(p + " could not be read: " + e.getMessage());
                            return;
                        }
                    }
                    com.sphere.core.snn.graph.FeynScode.insertHere(p.toFile(), at);
                    AppLogger.result("⇄ The studio's diagrams into " + p.getFileName() + (at < 0 ? ", before its main"
                        : ", at line " + a.value("at")) + " (what they need included at its head, their library beside it);"
                        + " one with the studio from now on");
                }
                case "edit", "take" -> {
                    com.sphere.core.snn.graph.FeynScode.editHere(p.toFile(), -1);
                    AppLogger.result("⇄ The diagrams of " + p.getFileName() + " taken into the studio, one with it from now on");
                }
                default -> {
                    com.sphere.core.snn.graph.FeynScode.link(p.toFile());
                    AppLogger.result("⇄ " + p.getFileName() + " one with Feynman Studio: its block of diagrams taken into the"
                        + " studio, or (none) the studio's put in before its main");
                }
            }
            return;
        }
        // a program of the diagrams: in the language asked (none: the dialog asks it)
        final Target target = target(a);
        final FeynCode.Language lang = target.lang();
        final String path = target.path();
        if (!display) {
            if (lang == null) {
                AppLogger.warn("Which language? --cpp, --python, --julia or --root (the dialog that asks it needs a display)");
                return;
            }
            final Map<String, String> flags = new LinkedHashMap<>(a.flags());
            flags.put(flagOf(lang), path == null ? "" : path);
            flags.remove("scode");
            AppLogger.warn("Feynman Studio needs a display: the program is written, but it cannot be kept one with the studio here.");
            run(new Ask(w, flags));
            return;
        }
        Source s = null;
        List<FeynDiagram> ds = null;
        if (!w.isEmpty() || a.has("only")) {
            s = source(a);
            if (s == null) {
                return;
            }
            ds = s.diagrams();
            if (a.has("only")) {
                ds = only(ds, a.value("only"));
                if (ds.isEmpty()) {
                    return;
                }
            }
        }
        live(a, s, ds, lang, path);
    }

    /**
     * The diagrams (s null: the studio's as they are) in a program written in 'lang' (null: the studio's dialog asks it,
     * with the name and the folder), opened in SphereCoder and one with the studio, which opens on them. 'path' is the
     * file (or the folder) the program flag named.
     */
    private static void live(Ask a, Source s, List<FeynDiagram> ds, FeynCode.Language lang, String path) {
        Path folder = null;
        String name = a.value("name");
        if (a.value("in") != null) {
            folder = Handlers.resolve(a.value("in")).toPath().toAbsolutePath().normalize();
        }
        if (path != null) {
            final Path p = Handlers.resolve(path).toPath().toAbsolutePath().normalize();
            if (Files.isDirectory(p) || path.endsWith("/") || path.endsWith("\\")) {
                folder = p;
            } else {
                folder = p.getParent();
                if (name == null) {
                    final String n = p.getFileName().toString();
                    name = n.lastIndexOf('.') > 0 ? n.substring(0, n.lastIndexOf('.')) : n;
                }
            }
        }
        if (folder == null) {
            folder = com.sphere.core.fs.WorkingDirectory.get();
        }
        String process = null;
        Path feyn = null;
        List<FeynDiagram> given = null;
        String what = null;
        FeynSM.Options model = null;
        boolean every = false;
        if (s != null) {
            if (s.process() != null && !a.has("only")) {
                process = s.process();
                model = s.model();
                every = s.everyOrder();
            } else if (s.file() != null && !a.has("only")) {
                feyn = s.file();
            } else {
                given = ds;
                what = s.what();
            }
            if (name == null && s.file() == null) {
                name = s.name();
            }
        }
        if (name != null && !FeynCode.identifier(name).equals(name)) {
            AppLogger.info("The program is named " + FeynCode.identifier(name) + " (its name is that of its functions too)");
        }
        com.sphere.core.snn.graph.FeynScode.program(new com.sphere.core.snn.graph.FeynScode.Request(process, model, every, feyn,
            given, what, lang, folder, name, a.has("lib") ? Boolean.FALSE : null, a.has("momenta") ? Boolean.TRUE : null));
        final String of = s == null ? "the studio's diagrams" : s.process() != null && !a.has("only") ? s.process()
            : s.what() + (a.has("only") ? " (" + count(ds) + ")" : "");
        if (lang == null) {
            AppLogger.result("⇄ Feynman Studio opens on " + of + " and asks the program's language (C++, Python, Julia, ROOT),"
                + " its name and its folder (" + folder + ")");
        } else {
            AppLogger.result("⇄ " + of + ": a " + lang.title + (lang == FeynCode.Language.ROOT ? " macro" : " program") + " in "
                + folder + ", opened in SphereCoder and one with Feynman Studio — "
                + (lang == FeynCode.Language.ROOT ? "the macro follows the studio (one way)"
                : "change the diagrams in the studio or in the program, each follows the other; F5 in SphereCoder runs it"));
        }
    }

    /** The offset of the start of a line (from 1) of a text; its end when the line is past it. */
    private static int offsetOfLine(String text, int line) {
        int at = 0;
        for (int k = 1; k < line; k++) {
            final int nl = text.indexOf('\n', at);
            if (nl < 0) {
                return text.length();
            }
            at = nl + 1;
        }
        return at;
    }

    /** A value read on the event thread (null when it cannot be). */
    private static <T> T onEdt(java.util.function.Supplier<T> f) {
        if (javax.swing.SwingUtilities.isEventDispatchThread()) {
            return f.get();
        }
        final java.util.concurrent.atomic.AtomicReference<T> out = new java.util.concurrent.atomic.AtomicReference<>();
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> out.set(f.get()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.lang.reflect.InvocationTargetException e) {
            return null;
        }
        return out.get();
    }

    private static void scodeHelp() {
        AppLogger.result("Feynman diagrams in a program of SphereCoder, one with Feynman Studio: changed in the studio, the program"
            + " follows; changed in the program, the studio follows (ROOT one way: the macro follows the studio).");
        final String[] rows = {
            ":scode feynman                            the studio's diagrams: it asks the language, the name and the folder",
            ":scode feynman e+ e- > mu+ mu- --python    the diagrams of a process in a Python program (--cpp C++, --julia,",
            "                                          --root a ROOT macro), in the console's folder unless --in folder",
            ":scode feynman box.feyn --cpp ana/main.cpp a .feyn file (or a template, a family: QED, Higgs...) in that file",
            "   --name NAME   --in folder   --lib (the library beside the program, not inside)   --momenta   --only 1,3-5",
            "   --ckm --yukawa --heft (the model)   --all-orders",
            ":scode feynman link my.py                 a program of one's own one with the studio: its block of diagrams taken,",
            "                                          else the studio's put in before its main",
            ":scode feynman insert my.cpp [--at 42]    the studio's diagrams put in (at that line, else before main), with what",
            "                                          they need included at its head and their library beside it",
            ":scode feynman edit my.jl                 its block of diagrams taken into the studio",
            ":scode feynman show | rewrite | unlink | state     the program shown; its block written again; the link undone",
            "In SphereCoder, the Feynman menu: Ctrl+K F the studio, Ctrl+K I the diagrams put in at the caret, Ctrl+K D the",
            "diagrams at the caret edited in the studio. In the studio: Insert › Live program. And ':feynman <process> --scode",
            "python' does the same as ':scode feynman <process> --python'.",
        };
        for (String r : rows) {
            AppLogger.raw("  " + r);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------

    private static String slugOf(List<FeynDiagram> ds) {
        return ds.isEmpty() ? "feynman" : ds.get(0).slug();
    }

    private static String count(List<FeynDiagram> ds) {
        return ds.size() + " diagram" + (ds.size() == 1 ? "" : "s");
    }

    private static String pages(int n) {
        return n + " page" + (n == 1 ? "" : "s");
    }
}
