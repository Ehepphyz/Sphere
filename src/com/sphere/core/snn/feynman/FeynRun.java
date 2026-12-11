package com.sphere.core.snn.feynman;

import com.sphere.core.bridge.Bridge;
import com.sphere.core.bridge.Toolchain;
import com.sphere.core.rootbackend.RootBridgeCompiler;
import com.sphere.utils.SettingsManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs a program of Feynman diagrams with the tools settings.conf names: the C++ compiler (GPP_DIR, else CLANGPP_DIR)
 * for C++, PYTHON_EXEC for Python, JULIA_DIR for Julia, ROOT_DIR for a ROOT macro. Each is used as the machine has it:
 * the compiler builds in its own default standard (Toolchain reads which; only one whose default is older than C++11 is
 * given a -std), Python is given -X utf8 only from 3.7 on. The program runs in its own
 * folder with Sphere's bridge in its environment, where the drawing libraries are, and the figures it made or changed
 * there (PDF, SVG, PNG, EPS, TeX) are listed.
 */
public final class FeynRun {

    private FeynRun() {
    }

    /** What a run gave: whether it worked, the tool, the command, what it said, how long it took, the figures made. */
    public record Result(boolean ok, FeynCode.Language language, String tool, String command, String output, long millis,
                         List<Path> made) {

        /** The first PDF it made, or null. */
        public Path pdf() {
            for (Path p : made) {
                if (p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                    return p;
                }
            }
            return null;
        }

        public String text() {
            final StringBuilder b = new StringBuilder();
            b.append(ok ? "ran" : "failed").append(" in ").append(millis < 1000 ? millis + " ms" : String.format(Locale.ROOT, "%.1f s", millis / 1000.0));
            if (!command.isEmpty()) {
                b.append(": ").append(command);
            }
            if (!output.isBlank()) {
                b.append('\n').append(output.strip());
            }
            if (!made.isEmpty()) {
                b.append("\nmade:");
                for (Path p : made) {
                    b.append(' ').append(p.getFileName());
                }
            }
            return b.toString();
        }
    }

    /**
     * A tool a language needs: its name, the program found (null when none), what to do without it and what it is on
     * this machine ("g++ 16.2.0 · C++20 by default · up to C++26", "Python 3.14.3 · matplotlib 3.10.8").
     */
    public record Tool(String language, String path, String note, String what) {
        public boolean found() {
            return path != null;
        }
    }

    /** The language of a program file: .C a ROOT macro, .cpp/.cc/.cxx C++ (ROOT when it draws with ROOT), .py, .jl. */
    public static FeynCode.Language languageOf(Path p) {
        if (p == null || p.getFileName() == null) {
            return null;
        }
        final String name = p.getFileName().toString();
        final String low = name.toLowerCase(Locale.ROOT);
        if (low.endsWith(".py")) {
            return FeynCode.Language.PYTHON;
        }
        if (low.endsWith(".jl")) {
            return FeynCode.Language.JULIA;
        }
        if (name.endsWith(".C") || low.endsWith(".cpp") || low.endsWith(".cc") || low.endsWith(".cxx") || low.endsWith(".c++")
            || low.endsWith(".c")) {
            try {
                final String text = Files.isRegularFile(p) ? Files.readString(p) : "";
                if (text.contains("TCanvas") || text.contains("TCurlyLine") || text.contains("TLatex")) {
                    return FeynCode.Language.ROOT;
                }
            } catch (IOException | RuntimeException unreadable) {
                // judged by its name
            }
            return name.endsWith(".C") ? FeynCode.Language.ROOT : FeynCode.Language.CPP;
        }
        return null;
    }

    /** The tools each language would run with now, and what each is as far as it is known yet (never waits). */
    public static List<Tool> tools() {
        return tools(Toolchain.current());
    }

    private static List<Tool> tools(Toolchain.Machine m) {
        final SettingsManager s = new SettingsManager();
        final List<Tool> out = new ArrayList<>();
        out.add(new Tool(FeynCode.Language.CPP.title, Bridge.cppCompiler(s), "set GPP_DIR (or CLANGPP_DIR) in settings.conf",
            m.cxx().describe()));
        out.add(new Tool("Python", Bridge.python(s), "set PYTHON_EXEC in settings.conf", m.python().describe()));
        out.add(new Tool("Julia", Bridge.julia(s), "set JULIA_DIR in settings.conf", m.julia().describe()));
        out.add(new Tool("ROOT", RootBridgeCompiler.rootExecutable(s), rootMissing(s), m.root().describe()));
        return out;
    }

    private static String rootMissing(SettingsManager s) {
        return s.isDeclaredEmpty("ROOT_DIR") ? "ROOT_DIR is empty in settings.conf, which disables ROOT"
            : "ROOT was not found: set ROOT_DIR in settings.conf";
    }

    /**
     * The tools, two lines each: where each is and what it is on this machine, asked to it (off the Swing thread the
     * answers are waited for; on it, what is known yet is said).
     */
    public static String toolsText() {
        final StringBuilder b = new StringBuilder();
        final Toolchain.Machine m = javax.swing.SwingUtilities.isEventDispatchThread() ? Toolchain.current() : Toolchain.now();
        for (Tool t : tools(m)) {
            b.append(String.format(Locale.ROOT, "  %-7s %s%n", t.language(), t.found() ? t.path() : "— " + t.note()));
            if (t.found() && !t.what().isBlank()) {
                b.append(String.format(Locale.ROOT, "  %-7s %s%n", "", t.what()));
            }
        }
        b.append(String.format(Locale.ROOT, "  %-7s %s", "Events", "Sphere's HepMC3: HepMC3, HepMC2, Les Houches, HEPEVT (.gz too)"));
        return b.toString();
    }

    /** Runs a program; a C++ one is compiled first. Never throws: a failure is said in the result. */
    public static Result run(Path program, FeynCode.Language lang, long timeoutSeconds) {
        final long started = System.currentTimeMillis();
        final FeynCode.Language language = lang != null ? lang : languageOf(program);
        if (language == null) {
            return fail(null, "", "", program.getFileName() + " is not a program Sphere runs (.cpp, .C, .py, .jl)", started);
        }
        if (!Files.isRegularFile(program)) {
            return fail(language, "", "", "no such file: " + program, started);
        }
        final Path dir = program.toAbsolutePath().getParent();
        final String file = program.getFileName().toString();
        final SettingsManager s = new SettingsManager();
        final Map<Path, Long> before = figures(dir);
        try {
            final String tool;
            final List<String> command;
            switch (language) {
                case CPP -> {
                    tool = Bridge.cppCompiler(s);
                    if (tool == null) {
                        return fail(language, "", "", "no C++ compiler: set GPP_DIR (or CLANGPP_DIR) in settings.conf", started);
                    }
                    final String stem = stem(file);
                    final Path exe = dir.resolve(stem + (isWindows() ? ".exe" : ""));
                    // The compiler's own standard: no -std unless its default is older than C++11 (the programs and
                    // sphere_feynman.hpp build from C++11 to C++26), so a newer compiler keeps its newer default.
                    final Toolchain.Cxx cxx = Toolchain.cxx();
                    final List<String> flags = tool.equals(cxx.path()) ? cxx.flags() : List.of();
                    List<String> compile = compileCommand(tool, flags, exe, file);
                    Bridge.Outcome c = Bridge.run(compile, dir, 300, parentOf(tool));
                    if (!c.ok() && flags.isEmpty() && !(tool.equals(cxx.path()) && cxx.known())) {
                        // its standard could not be read: one older than C++11 by default says so in its errors
                        final List<String> again = compileCommand(tool, List.of("-std=c++11"), exe, file);
                        final Bridge.Outcome c11 = Bridge.run(again, dir, 300, parentOf(tool));
                        if (c11.ok()) {
                            compile = again;
                            c = c11;
                        }
                    }
                    if (!c.ok()) {
                        return new Result(false, language, tool, String.join(" ", compile), "it did not compile:\n" + c.output(),
                            System.currentTimeMillis() - started, List.of());
                    }
                    final Bridge.Outcome ran = Bridge.run(List.of(exe.toString()), dir, timeoutSeconds, parentOf(tool));
                    return result(language, tool, String.join(" ", shortened(compile)) + " && " + exe.getFileName(), ran, dir,
                        before, started, c.output());
                }
                case PYTHON -> {
                    tool = Bridge.python(s);
                    if (tool == null) {
                        return fail(language, "", "", "no Python: set PYTHON_EXEC in settings.conf", started);
                    }
                    // -X utf8 from Python 3.7 on; an older Python (2.7 too) runs the program without it
                    command = Toolchain.python().takesUtf8Mode() ? List.of(tool, "-X", "utf8", file) : List.of(tool, file);
                }
                case JULIA -> {
                    tool = Bridge.julia(s);
                    if (tool == null) {
                        return fail(language, "", "", "no Julia: set JULIA_DIR in settings.conf", started);
                    }
                    command = List.of(tool, "--startup-file=no", file);
                }
                case ROOT -> {
                    tool = RootBridgeCompiler.rootExecutable(s);
                    if (tool == null) {
                        return fail(language, "", "", rootMissing(s) + ". The macro is saved: run it with root -l -b -q " + file
                            + " where ROOT is.", started);
                    }
                    final String function = macroFunction(Files.readString(program));
                    if (function == null || function.equals(stem(file))) {
                        command = List.of(tool, "-l", "-b", "-q", file);
                    } else {
                        command = List.of(tool, "-l", "-b", "-q", "-e", ".L " + file, "-e", function + "()");
                    }
                }
                default -> throw new IllegalStateException(language.name());
            }
            final Bridge.Outcome o = Bridge.run(command, dir, timeoutSeconds, parentOf(tool));
            return result(language, tool, String.join(" ", shortened(command)), o, dir, before, started, "");
        } catch (IOException e) {
            return fail(language, "", "", "could not run " + file + ": " + e.getMessage(), started);
        }
    }

    private static List<String> compileCommand(String tool, List<String> flags, Path exe, String file) {
        final List<String> c = new ArrayList<>();
        c.add(tool);
        c.addAll(flags);
        c.addAll(List.of("-O1", "-o", exe.getFileName().toString(), file));
        return c;
    }

    private static Result result(FeynCode.Language language, String tool, String command, Bridge.Outcome o, Path dir,
                                 Map<Path, Long> before, long started, String compiler) {
        final List<Path> made = new ArrayList<>();
        final Map<Path, Long> after = figures(dir);
        for (Map.Entry<Path, Long> f : after.entrySet()) {
            final Long was = before.get(f.getKey());
            if (was == null || was < f.getValue()) {
                made.add(f.getKey());
            }
        }
        made.sort(null);
        final String said = (compiler.isBlank() ? "" : compiler.strip() + "\n") + o.output();
        return new Result(o.ok(), language, tool, command, o.ok() ? said : "it stopped with status " + o.status() + ":\n" + said,
            System.currentTimeMillis() - started, made);
    }

    private static Result fail(FeynCode.Language language, String tool, String command, String why, long started) {
        return new Result(false, language, tool, command, why, System.currentTimeMillis() - started, List.of());
    }

    /** The figures of a folder and when each was last written. */
    private static Map<Path, Long> figures(Path dir) {
        final Map<Path, Long> out = new HashMap<>();
        if (dir == null || !Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(Files::isRegularFile).forEach(p -> {
                final String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (n.endsWith(".pdf") || n.endsWith(".svg") || n.endsWith(".png") || n.endsWith(".eps") || n.endsWith(".tex")) {
                    try {
                        out.put(p, Files.getLastModifiedTime(p).toMillis());
                    } catch (IOException gone) {
                        // left out
                    }
                }
            });
        } catch (IOException e) {
            // an unreadable folder lists nothing
        }
        return out;
    }

    private static final Pattern MACRO = Pattern.compile("(?m)^void\\s+([A-Za-z_]\\w*)\\s*\\(\\s*const\\s+char\\s*\\*\\s*base");

    /** The function a ROOT macro of the studio draws with: void feyn_ee(const char *base = "ee"). */
    static String macroFunction(String source) {
        final Matcher m = MACRO.matcher(source);
        return m.find() ? m.group(1) : null;
    }

    private static String stem(String file) {
        final int dot = file.lastIndexOf('.');
        return dot < 0 ? file : file.substring(0, dot);
    }

    private static List<String> shortened(List<String> command) {
        final List<String> out = new ArrayList<>(command);
        if (!out.isEmpty()) {
            out.set(0, Path.of(out.get(0)).getFileName().toString());
        }
        return out;
    }

    private static String parentOf(String tool) {
        if (tool == null) {
            return null;
        }
        final Path p = Path.of(tool).toAbsolutePath().getParent();
        return p == null ? null : p.toString();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
