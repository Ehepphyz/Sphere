package com.sphere.core.bridge;

import com.sphere.core.rootbackend.RootBridgeCompiler;
import com.sphere.utils.SettingsManager;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the user's machine has, asked to the machine itself: the C++ compiler, Python, Julia and ROOT that settings.conf
 * names, each with its own version, and for the compiler the standard it builds by default and every one it takes.
 * <p>
 * Nothing here assumes a version. Sphere runs on machines other than the one it was written on, with older tools and
 * newer ones alike, so a compiler is never told which standard to use while its own default covers what a program
 * needs: a compiler defaulting to C++20 or C++26 keeps it for a program of C++17 ({@link Cxx#flagsFor}). A compiler
 * whose default is older than what a program needs is given the oldest {@code -std} it takes that covers it, in the
 * dialect it uses by default ({@code gnu++17} for GCC's and Clang's own, so that what their extensions give the
 * program, MinGW's {@code M_PI} among them, stays). Only a library that insists on its own standard, as ROOT's headers
 * do, fixes one exactly ({@link Cxx#exactly}), older than the compiler's default as well as newer.
 * <p>
 * Asking costs a process per standard (a twentieth of a second each), so it is done in the background and kept on disk
 * ({@code config/bridge/build/toolchain.properties}), keyed by each tool's path, size and date: a tool that changes is
 * asked again, and listeners hear when an answer comes in. A compiler other than settings.conf's is asked once a
 * session ({@link #cxxOf}); one Sphere cannot run from here (inside WSL) is asked by the script that uses it
 * ({@link #shellStd}).
 */
public final class Toolchain {

    private Toolchain() {
    }

    /** __cplusplus of C++11, the oldest standard Sphere's C++ programs and headers need. */
    public static final long CXX11 = 201103L;
    /** __cplusplus of C++14. */
    public static final long CXX14 = 201402L;
    /** __cplusplus of C++17: std::filesystem, std::optional (sphere_spx.hpp, sphere_graph.hpp, sphere_mlink.hpp...). */
    public static final long CXX17 = 201703L;
    /** __cplusplus of C++20. */
    public static final long CXX20 = 202002L;
    /** __cplusplus of C++23. */
    public static final long CXX23 = 202302L;

    /**
     * The standards asked for, oldest first, each as its -std suffixes: its own spelling, then the draft's an older
     * compiler knows it by (GCC 8 takes c++2a, not c++20).
     */
    private static final List<List<String>> LEVELS = List.of(List.of("11", "0x"), List.of("14", "1y"), List.of("17", "1z"),
        List.of("20", "2a"), List.of("23", "2b"), List.of("26", "2c"), List.of("29", "2d"));

    /* ------------------------------------------------------------------ */
    /* What was found                                                      */
    /* ------------------------------------------------------------------ */

    /**
     * A C++ compiler: its path (null when none is set), what it is ("g++ 16.2.0"), the __cplusplus it builds by
     * default, whether that default is GNU's dialect (gnu++NN, GCC's and Clang's own, with their extensions) rather
     * than strict ISO C++, and every standard it takes, each with the -std value that gives it ("gnu++17" -> 201703),
     * oldest first. A standard of 0 was not read.
     */
    public record Cxx(String path, String compiler, long byDefault, boolean gnu, Map<String, Long> accepted,
                      String problem) {

        public Cxx {
            accepted = Collections.unmodifiableMap(new LinkedHashMap<>(accepted));
            compiler = compiler == null ? "" : compiler;
            problem = problem == null ? "" : problem;
        }

        static Cxx missing() {
            return new Cxx(null, "", 0, true, Map.of(), "");
        }

        public boolean found() {
            return path != null;
        }

        /** Whether the compiler said which standard it builds. */
        public boolean known() {
            return byDefault > 0;
        }

        /** The newest standard it builds, by default or with a -std (0 when not known). */
        public long newest() {
            long n = byDefault;
            for (long v : accepted.values()) {
                n = Math.max(n, v);
            }
            return n;
        }

        /** The -std value of its newest standard ("gnu++26"); "" when none is newer than its default. */
        public String newestFlag() {
            String flag = "";
            long best = byDefault;
            for (Map.Entry<String, Long> e : accepted.entrySet()) {
                if (e.getValue() > best) {
                    best = e.getValue();
                    flag = e.getKey();
                }
            }
            return flag;
        }

        /**
         * The flags of a program that needs the standard {@code need} (a __cplusplus: {@link #CXX17} for C++17):
         * nothing when the compiler's own default covers it, so that a newer compiler is never taken back to an older
         * standard; else the oldest -std it takes that covers it, in its own dialect. Nothing either when its standard
         * is not known: its own default, whose errors then say what is missing. A need it cannot meet gets its newest.
         */
        public List<String> flagsFor(long need) {
            if (!known() || need <= 0 || year(byDefault) >= year(need)) {
                return List.of();
            }
            for (Map.Entry<String, Long> e : accepted.entrySet()) {
                if (year(e.getValue()) >= year(need)) {
                    return List.of("-std=" + e.getKey());
                }
            }
            final String newest = newestFlag();
            return newest.isEmpty() ? List.of() : List.of("-std=" + newest);
        }

        /**
         * The flags of a program built with a library that insists on its own standard (ROOT, as its root-config
         * says): nothing when the compiler's default is that standard, else the -std giving it -- older than the
         * default as well as newer, the library's headers requiring it. One it does not take: as {@link #flagsFor}.
         */
        public List<String> exactly(long standard) {
            if (!known() || standard <= 0 || year(byDefault) == year(standard)) {
                return List.of();
            }
            for (Map.Entry<String, Long> e : accepted.entrySet()) {
                if (year(e.getValue()) == year(standard)) {
                    return List.of("-std=" + e.getKey());
                }
            }
            return flagsFor(standard);
        }

        /** The __cplusplus a program built with these flags gets: their last -std's, else the compiler's default. */
        public long standardOf(List<String> flags) {
            long v = byDefault;
            for (String f : flags) {
                if (f.startsWith("-std=")) {
                    final Long given = accepted.get(f.substring(5));
                    final long named = given != null ? given : flagValue(f.replaceFirst("^-std=(?:c|gnu)\\+\\+", ""));
                    v = named > 0 ? named : v;
                }
            }
            return v;
        }

        /** The flags of Sphere's own programs, which need C++11: none, unless the compiler's default is older. */
        public List<String> flags() {
            return flagsFor(CXX11);
        }

        /** The standard Sphere's programs are built in on this machine: the compiler's own, or the -std Sphere adds. */
        public long standard() {
            return standardOf(flags());
        }

        /** "C++20" when the standard is known, else "C++". */
        public String label() {
            return standardName(standard());
        }

        /** The standard a program needing {@code need} is built in here, named: "C++20"; "C++" when not known. */
        public String labelFor(long need) {
            return standardName(standardOf(flagsFor(need)));
        }

        /** "g++ 16.2.0 · C++20 by default · up to C++26", or why it is not known. */
        public String describe() {
            if (!found()) {
                return "no C++ compiler: set GPP_DIR (or CLANGPP_DIR) in settings.conf";
            }
            final String who = compiler.isBlank() ? Path.of(path).getFileName().toString() : compiler;
            if (!known()) {
                return who + (problem.isBlank() ? " (its standard is being read)" : " (its standard was not read: " + problem
                    + "; programs are built with its own default)");
            }
            final StringBuilder b = new StringBuilder(who).append(" · ").append(standardName(byDefault)).append(" by default");
            if (newest() > byDefault) {
                b.append(" · up to ").append(standardName(newest()));
            }
            if (!flags().isEmpty()) {
                b.append(" · older than C++11 by default, so Sphere builds with ").append(String.join(" ", flags()));
            }
            return b.toString();
        }
    }

    /** A Python: its version ("3.14.3", "2.7.18") and matplotlib's ("" when absent). */
    public record Python(String path, String version, String matplotlib, String problem) {

        static Python missing() {
            return new Python(null, "", "", "");
        }

        public boolean found() {
            return path != null;
        }

        public boolean known() {
            return !version.isBlank();
        }

        /** The major and minor version, or {0, 0} when not known. */
        public int[] number() {
            return Toolchain.number(version);
        }

        /** Whether this Python takes -X utf8 (3.7 and later; an unknown one is given it, as every current Python is). */
        public boolean takesUtf8Mode() {
            final int[] n = number();
            return n[0] == 0 || n[0] > 3 || (n[0] == 3 && n[1] >= 7);
        }

        public String label() {
            return known() ? "Python " + version : "Python";
        }

        public String describe() {
            if (!found()) {
                return "no Python: set PYTHON_EXEC in settings.conf";
            }
            if (!known()) {
                return problem.isBlank() ? "Python (its version is being read)" : "Python (not read: " + problem + ")";
            }
            return "Python " + version + (matplotlib.isBlank() ? " · no matplotlib (SVG and PDF in plain Python)"
                : " · matplotlib " + matplotlib);
        }
    }

    /** A Julia and its version. */
    public record Julia(String path, String version, String problem) {

        static Julia missing() {
            return new Julia(null, "", "");
        }

        public boolean found() {
            return path != null;
        }

        public boolean known() {
            return !version.isBlank();
        }

        public String label() {
            return known() ? "Julia " + version : "Julia";
        }

        public String describe() {
            if (!found()) {
                return "no Julia: set JULIA_DIR in settings.conf";
            }
            if (!known()) {
                return problem.isBlank() ? "Julia (its version is being read)" : "Julia (not read: " + problem + ")";
            }
            return "Julia " + version;
        }
    }

    /** A ROOT: its release ("6.32/02") and the C++ standard it was built with (0 when not read). */
    public record Root(String path, String version, long standard, String problem) {

        static Root missing() {
            return new Root(null, "", 0, "");
        }

        public boolean found() {
            return path != null;
        }

        public boolean known() {
            return !version.isBlank();
        }

        public String label() {
            return known() ? "ROOT " + version : "ROOT";
        }

        public String describe() {
            if (!found()) {
                return "no ROOT";
            }
            if (!known()) {
                return problem.isBlank() ? "ROOT (its release is being read)" : "ROOT (not read: " + problem + ")";
            }
            return "ROOT " + version + (standard > 0 ? " · built as " + standardName(standard) : "");
        }
    }

    /** Everything at once. */
    public record Machine(Cxx cxx, Python python, Julia julia, Root root) {

        /** One line per tool, for a report. */
        public String describe() {
            return "C++     " + cxx.describe() + "\nPython  " + python.describe() + "\nJulia   " + julia.describe()
                + "\nROOT    " + root.describe();
        }
    }

    /* ------------------------------------------------------------------ */
    /* Asking                                                              */
    /* ------------------------------------------------------------------ */

    private static volatile Machine known;
    /** The tools asked this session, by part ("cxx" -> the path asked), so each is asked once a session. */
    private static final Map<String, String> asked = new ConcurrentHashMap<>();
    private static final AtomicBoolean running = new AtomicBoolean();
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    /** Called (on a background thread) each time an answer comes in; a Swing listener goes through invokeLater. */
    public static void listen(Runnable r) {
        listeners.add(Objects.requireNonNull(r));
    }

    public static void unlisten(Runnable r) {
        listeners.remove(r);
    }

    /**
     * What is known now, at once: the answers kept from an earlier session when the tools have not changed, the rest
     * "being read". The first call of a session starts the asking in the background; listeners hear when it is done.
     */
    public static Machine current() {
        final Paths p = paths();
        Machine m = known;
        if (m == null || !p.matches(m)) {
            synchronized (Toolchain.class) {          // the same lock as merge(): an answer coming in is never lost
                m = known;
                if (m == null || !p.matches(m)) {
                    m = fromDisk(p);
                    known = m;
                }
            }
        }
        if (!p.askedThisSession()) {
            startAsking();
        }
        return m;
    }

    /**
     * Asks every tool now, waiting for the answers: for a caller off the Swing thread. Each tool is asked on its own and
     * its answer kept at once, so a build waiting for the compiler never waits for Python's matplotlib to load.
     */
    public static Machine now() {
        final Paths p = paths();
        cxxFor(p.cxx, true);
        pythonFor(p.python, true);
        juliaFor(p.julia, true);
        rootFor(p.root, true);
        return known;
    }

    /** The C++ compiler for a build: what is known of it (kept while the compiler has not changed), else asked now. */
    public static Cxx cxx() {
        return cxxFor(current().cxx().path(), false);
    }

    /** The Python for a run: what is known of it, else asked now. */
    public static Python python() {
        return pythonFor(current().python().path(), false);
    }

    /** The Julia for a run: what is known of it, else asked now. */
    public static Julia julia() {
        return juliaFor(current().julia().path(), false);
    }

    private static final Object CXX = new Object(), PYTHON = new Object(), JULIA = new Object(), ROOT = new Object();

    private static Cxx cxxFor(String path, boolean again) {
        final Machine seen = known;
        if (!again && seen != null && Objects.equals(seen.cxx().path(), path) && (seen.cxx().known() || path == null)) {
            return seen.cxx();   // known, kept while the tool has not changed: no waiting on an asking under way
        }
        synchronized (CXX) {
            final Machine m = machine();
            if (Objects.equals(m.cxx().path(), path) && (m.cxx().known() || path == null)
                && !(again && !String.valueOf(path).equals(asked.get("cxx")))) {
                return m.cxx();
            }
            final Cxx c = askCxx(path);
            asked.put("cxx", String.valueOf(path));
            merge(k -> new Machine(c, k.python(), k.julia(), k.root()));
            return c;
        }
    }

    private static Python pythonFor(String path, boolean again) {
        final Machine seen = known;
        if (!again && seen != null && Objects.equals(seen.python().path(), path) && (seen.python().known() || path == null)) {
            return seen.python();   // known, kept while the tool has not changed: no waiting on an asking under way
        }
        synchronized (PYTHON) {
            final Machine m = machine();
            if (Objects.equals(m.python().path(), path) && (m.python().known() || path == null)
                && !(again && !String.valueOf(path).equals(asked.get("python")))) {
                return m.python();
            }
            final Python py = askPython(path);
            asked.put("python", String.valueOf(path));
            merge(k -> new Machine(k.cxx(), py, k.julia(), k.root()));
            return py;
        }
    }

    private static Julia juliaFor(String path, boolean again) {
        final Machine seen = known;
        if (!again && seen != null && Objects.equals(seen.julia().path(), path) && (seen.julia().known() || path == null)) {
            return seen.julia();   // known, kept while the tool has not changed: no waiting on an asking under way
        }
        synchronized (JULIA) {
            final Machine m = machine();
            if (Objects.equals(m.julia().path(), path) && (m.julia().known() || path == null)
                && !(again && !String.valueOf(path).equals(asked.get("julia")))) {
                return m.julia();
            }
            final Julia jl = askJulia(path);
            asked.put("julia", String.valueOf(path));
            merge(k -> new Machine(k.cxx(), k.python(), jl, k.root()));
            return jl;
        }
    }

    private static Root rootFor(String path, boolean again) {
        final Machine seen = known;
        if (!again && seen != null && Objects.equals(seen.root().path(), path) && (seen.root().known() || path == null)) {
            return seen.root();   // known, kept while the tool has not changed: no waiting on an asking under way
        }
        synchronized (ROOT) {
            final Machine m = machine();
            if (Objects.equals(m.root().path(), path) && (m.root().known() || path == null)
                && !(again && !String.valueOf(path).equals(asked.get("root")))) {
                return m.root();
            }
            final Root r = askRoot(path);
            asked.put("root", String.valueOf(path));
            merge(k -> new Machine(k.cxx(), k.python(), k.julia(), r));
            return r;
        }
    }

    /** What is known, read from the disk the first time. */
    private static Machine machine() {
        Machine m = known;
        if (m == null) {
            synchronized (Toolchain.class) {
                m = known;
                if (m == null) {
                    m = fromDisk(paths());
                    known = m;
                }
            }
        }
        return m;
    }

    /** Forgets what was asked this session, so the next current() asks again (after settings.conf changed). */
    public static void forget() {
        asked.clear();
    }

    /** Keeps an answer, on disk too, and tells the listeners when it changed something. Quick: no tool runs inside. */
    private static void merge(java.util.function.UnaryOperator<Machine> change) {
        final boolean changed;
        final Machine m;
        synchronized (Toolchain.class) {
            final Machine was = machine();
            m = change.apply(was);
            changed = !m.equals(was);
            known = m;
            toDisk(m);
        }
        if (changed) {
            for (Runnable r : listeners) {
                try {
                    r.run();
                } catch (RuntimeException listenerFailed) {
                    // one listener does not stop the others
                }
            }
        }
    }

    private static void startAsking() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        final Thread t = new Thread(() -> {
            try {
                now();
            } catch (RuntimeException failed) {
                // what could not be read stays "not read"
            } finally {
                running.set(false);
            }
        }, "sphere-toolchain");
        t.setDaemon(true);
        t.start();
    }

    /** The tools settings.conf names now. */
    private record Paths(String cxx, String python, String julia, String root) {

        boolean matches(Machine m) {
            return Objects.equals(cxx, m.cxx().path()) && Objects.equals(python, m.python().path())
                && Objects.equals(julia, m.julia().path()) && Objects.equals(root, m.root().path());
        }

        /** Whether this part was asked this session with this path. */
        boolean fresh(String part, String path) {
            return String.valueOf(path).equals(asked.get(part));
        }

        boolean askedThisSession() {
            return fresh("cxx", cxx) && fresh("python", python) && fresh("julia", julia) && fresh("root", root);
        }
    }

    private static volatile Paths lastPaths;
    private static volatile long lastPathsAt;

    /** The tools settings.conf names, read again at most every two seconds (a tab renamed four times reads it once). */
    private static Paths paths() {
        final long t = System.nanoTime();
        final Paths was = lastPaths;
        if (was != null && t - lastPathsAt < 2_000_000_000L) {
            return was;
        }
        final Paths p = readPaths();
        lastPaths = p;
        lastPathsAt = t;
        return p;
    }

    private static Paths readPaths() {
        final SettingsManager s = new SettingsManager();
        String root = null;
        try {
            root = RootBridgeCompiler.rootExecutable(s);
        } catch (RuntimeException noRoot) {
            // no ROOT
        }
        return new Paths(Bridge.cppCompiler(s), Bridge.python(s), Bridge.julia(s), root);
    }

    /* ------------------------------------------------------------------ */
    /* The C++ compiler                                                    */
    /* ------------------------------------------------------------------ */

    /**
     * Asks a C++ compiler what it is and which standards it builds: its predefined macros by default, then with each
     * standard's -std, oldest first, in its own dialect first (the other when it refuses that one), until it refuses
     * one: no compiler takes C++29 and refuses C++26.
     */
    public static Cxx askCxx(String path) {
        if (path == null) {
            return Cxx.missing();
        }
        try {
            final Path dir = workFolder();
            final Map<String, String> byDefault = macros(path, dir, null);
            if (byDefault == null) {
                return new Cxx(path, "", 0, true, Map.of(), "it did not answer " + Path.of(path).getFileName() + " -dM -E");
            }
            final long def = cplusplus(byDefault);
            final boolean gnu = !byDefault.containsKey("__STRICT_ANSI__");
            final Map<String, Long> accepted = new LinkedHashMap<>();
            for (List<String> level : LEVELS) {
                final String taken = firstTaken(path, dir, level, gnu ? List.of("gnu++", "c++") : List.of("c++", "gnu++"),
                    accepted);
                if (taken == null && !accepted.isEmpty()) {
                    break;
                }
            }
            return new Cxx(path, identity(byDefault, path), def, gnu, accepted, "");
        } catch (IOException | RuntimeException e) {
            return new Cxx(path, "", 0, true, Map.of(), why(e));
        }
    }

    /** The first of a standard's -std values the compiler takes, kept with the __cplusplus it gives; null if none. */
    private static String firstTaken(String cxx, Path dir, List<String> suffixes, List<String> dialects,
                                     Map<String, Long> into) throws IOException {
        for (String dialect : dialects) {
            for (String suffix : suffixes) {
                final Map<String, String> m = macros(cxx, dir, dialect + suffix);
                if (m != null) {
                    // GCC before 4.7 said 1 whatever the -std: the standard is then the one the flag names
                    final long v = cplusplus(m);
                    into.put(dialect + suffix, v >= CXX11 ? v : flagValue(suffix));
                    return dialect + suffix;
                }
            }
        }
        return null;
    }

    /** The predefined macros of a compiler on an empty file, with a -std or its default; null when it refused. */
    private static Map<String, String> macros(String cxx, Path dir, String std) throws IOException {
        final Path empty = dir.resolve("probe.cpp");
        if (!Files.isRegularFile(empty)) {
            Files.writeString(empty, "\n", StandardCharsets.UTF_8);
        }
        final List<String> cmd = new ArrayList<>();
        cmd.add(cxx);
        if (std != null) {
            cmd.add("-std=" + std);
        }
        cmd.addAll(List.of("-dM", "-E", "-x", "c++", empty.getFileName().toString()));
        final Bridge.Outcome o = Bridge.run(cmd, dir, 60, Bridge.parentOf(cxx));
        if (!o.ok()) {
            return null;
        }
        final Map<String, String> out = new HashMap<>();
        for (String line : o.output().split("\\R")) {
            if (line.startsWith("#define ")) {
                final String rest = line.substring(8);
                final int sp = rest.indexOf(' ');
                if (sp > 0) {
                    out.put(rest.substring(0, sp), rest.substring(sp + 1).strip());
                } else {
                    out.put(rest.strip(), "");
                }
            }
        }
        return out.containsKey("__cplusplus") ? out : null;
    }

    /** __cplusplus as a number; GCC before 4.7 said 1, which is C++98. */
    static long cplusplus(Map<String, String> m) {
        final String v = m.getOrDefault("__cplusplus", "").replaceAll("[^0-9]", "");
        if (v.isEmpty()) {
            return 0;
        }
        try {
            final long n = Long.parseLong(v);
            return n < 199711L ? 199711L : n;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** "g++ 16.2.0", "clang++ 23.1.4", "Apple clang++ 15.0.0", "icpx 2025.0.4", from the predefined macros. */
    static String identity(Map<String, String> m, String path) {
        try {
            return identityOf(m, path);
        } catch (RuntimeException odd) {
            return Path.of(path).getFileName().toString();      // a version macro of an unexpected form: the name will do
        }
    }

    private static String identityOf(Map<String, String> m, String path) {
        final String file = Path.of(path).getFileName().toString().replaceFirst("(?i)\\.exe$", "");
        if (m.containsKey("__INTEL_LLVM_COMPILER")) {
            final String v = m.get("__INTEL_LLVM_COMPILER");
            return "Intel " + file + " " + (v.length() >= 8 ? v.substring(0, 4) + "." + Integer.parseInt(v.substring(4, 6))
                + "." + Integer.parseInt(v.substring(6, 8)) : v);
        }
        if (m.containsKey("__clang__")) {
            final String v = m.getOrDefault("__clang_major__", "?") + "." + m.getOrDefault("__clang_minor__", "?") + "."
                + m.getOrDefault("__clang_patchlevel__", "?");
            return (m.containsKey("__apple_build_version__") ? "Apple " : "") + (file.contains("clang") ? file : "clang++")
                + " " + v;
        }
        if (m.containsKey("__GNUC__")) {
            final String v = m.getOrDefault("__GNUC__", "?") + "." + m.getOrDefault("__GNUC_MINOR__", "0") + "."
                + m.getOrDefault("__GNUC_PATCHLEVEL__", "0");
            return (file.matches("(?i).*(g\\+\\+|c\\+\\+|gcc).*") ? file : "g++") + " " + v;
        }
        return file;
    }

    /**
     * The standard a __cplusplus names: "C++11" ... "C++26", and so on for later ones; drafts count as the standard
     * they lead to (201709, GCC 8's C++2a, is C++20; 202400 is C++26). "C++" when not known.
     */
    public static String standardName(long v) {
        final int year = year(v);
        return year == 0 ? "C++" : String.format(Locale.ROOT, "C++%02d", year % 100);
    }

    /**
     * The year of the standard a __cplusplus names: 2011, 2014, 2017, 2020, 2023, 2026 and so on, a draft counting as
     * the standard it leads to (201709 is C++20, 202400 C++26); 1998 before C++11, 0 when not known. A compiler covers
     * a need when its year is the need's or later: GCC 5's C++1z (201500) covers a need of C++17.
     */
    public static int year(long v) {
        if (v <= 0) {
            return 0;
        }
        if (v < CXX11) {
            return 1998;
        }
        // A standard's own value is its year and month (201103, 201402, 201703, 202002, 202302); a later value is a
        // draft of the next one, three years on.
        int year = 2011;
        while (year * 100L + 6 < v) {
            year += 3;
        }
        return year;
    }

    /** The __cplusplus a -std value names ("c++17", "gnu++2a", "-std=c++20"), 0 when it names none. */
    public static long valueOfStd(String std) {
        if (std == null) {
            return 0;
        }
        final Matcher m = Pattern.compile("(?:^|=)(?:c|gnu)\\+\\+(\\w+)$").matcher(std.strip());
        return m.find() ? flagValue(m.group(1)) : 0;
    }

    /** The highest standard of several needs (0 for none). */
    public static long max(long... needs) {
        long n = 0;
        for (long v : needs) {
            n = year(v) > year(n) ? v : n;
        }
        return n;
    }

    /* ------------------------------------------------------------------ */
    /* Any compiler, and a compiler asked by a script                      */
    /* ------------------------------------------------------------------ */

    /** Compilers other than settings.conf's, asked this session, by path and stamp. */
    private static final Map<String, Cxx> others = new ConcurrentHashMap<>();

    /**
     * What a C++ compiler is and builds: settings.conf's as {@link #cxx()} knows it (kept between sessions), another
     * asked once a session. Asks and waits when it is not known yet: for a caller off the Swing thread, before a build.
     */
    public static Cxx cxxOf(String compiler) {
        if (compiler == null || compiler.isBlank()) {
            return Cxx.missing();
        }
        final String mine = current().cxx().path();
        if (mine != null && same(mine, compiler)) {
            return cxx();
        }
        final String key = compiler + "|" + stamp(compiler);
        final Cxx seen = others.get(key);
        if (seen != null) {
            return seen;
        }
        final Cxx asked = askCxx(compiler);
        if (asked.known()) {
            others.put(key, asked);
        }
        return asked;
    }

    /** What a compiler is known to build, without asking it: for the Swing thread (labels, hints). */
    public static Cxx cxxKnown(String compiler) {
        final Cxx mine = current().cxx();
        if (compiler == null || (mine.path() != null && same(mine.path(), compiler))) {
            return mine;
        }
        final Cxx seen = others.get(compiler + "|" + stamp(compiler));
        return seen != null ? seen : new Cxx(compiler, "", 0, true, Map.of(), "");
    }

    private static boolean same(String a, String b) {
        if (a.equals(b)) {
            return true;
        }
        try {
            return Path.of(a).toAbsolutePath().normalize().equals(Path.of(b).toAbsolutePath().normalize());
        } catch (RuntimeException notAPath) {
            return false;
        }
    }

    /** The -std a program needing {@code need} is built with by this compiler: see {@link Cxx#flagsFor}. */
    public static List<String> flagsFor(String compiler, long need) {
        return cxxOf(compiler).flagsFor(need);
    }

    /** The -std that gives the standard a library insists on, with this compiler: see {@link Cxx#exactly}. */
    public static List<String> exactly(String compiler, long standard) {
        return cxxOf(compiler).exactly(standard);
    }

    /**
     * Flags without their -std, and the standard the last of those named: a library's flags (root-config's,
     * geant4-config's) read for the standard they ask, which the caller then honours as the library requires.
     */
    public record Split(List<String> rest, long standard) {
    }

    public static Split splitStd(List<String> flags) {
        final List<String> rest = new ArrayList<>();
        long standard = 0;
        for (String f : flags == null ? List.<String>of() : flags) {
            if (f.startsWith("-std=")) {
                final long v = valueOfStd(f);
                standard = v > 0 ? v : standard;
            } else {
                rest.add(f);
            }
        }
        return new Split(rest, standard);
    }

    /**
     * A POSIX shell function, {@code sphere_std <compiler> <__cplusplus needed>}, printing what {@link Cxx#flagsFor}
     * would give for a compiler Sphere cannot run from here -- inside WSL, on another machine: asked when the script
     * runs, as {@link #askCxx} asks. Put it at the top of the script; {@link #shellStd} calls it.
     */
    public static final String SHELL_STD = """
        # sphere_std <compiler> <__cplusplus needed>: the -std a program needing that standard is built with. Nothing
        # when the compiler's own default covers it (a newer compiler is never taken back to an older standard); else
        # the oldest -std it takes that does, in the dialect it uses by default (gnu++17 for GCC's and Clang's own).
        sphere_std() {
          _sv=$("$1" -dM -E -x c++ /dev/null 2>/dev/null) || return 0
          _sn=$(printf '%s\\n' "$_sv" | sed -n 's/^#define __cplusplus \\([0-9]*\\).*/\\1/p')
          _sy=$(( $2 / 100 ))
          while [ $(( (_sy - 2011) % 3 )) -ne 0 ]; do _sy=$(( _sy + 1 )); done
          if [ "$_sy" -le 2011 ]; then _smin=201103; else _smin=$(( (_sy - 3) * 100 + 7 )); fi
          [ "${_sn:-0}" -ge "$_smin" ] && return 0
          case "$_sv" in *__STRICT_ANSI__*) _sd="c gnu" ;; *) _sd="gnu c" ;; esac
          for _sl in "2011 11 0x" "2014 14 1y" "2017 17 1z" "2020 20 2a" "2023 23 2b" "2026 26 2c" "2029 29 2d"; do
            [ "${_sl%% *}" -lt "$_sy" ] && continue
            for _sp in $_sd; do
              for _ss in ${_sl#* }; do
                if "$1" "-std=$_sp++$_ss" -E -x c++ /dev/null >/dev/null 2>&1; then echo "-std=$_sp++$_ss"; return 0; fi
              done
            done
          done
          return 0
        }
        """;

    /** {@code $(sphere_std <compiler> <need>)}: the shell words of {@link #SHELL_STD}'s answer, for a script holding it. */
    public static String shellStd(String compilerWord, long need) {
        return "$(sphere_std " + compilerWord + " " + need + ")";
    }

    /* ------------------------------------------------------------------ */
    /* Python, Julia, ROOT                                                 */
    /* ------------------------------------------------------------------ */

    /** Asks a Python its version and matplotlib's; the questions are written for Python 2 and 3 alike. */
    public static Python askPython(String path) {
        if (path == null) {
            return Python.missing();
        }
        try {
            final Path dir = workFolder();
            final Bridge.Outcome v = Bridge.run(List.of(path, "-c",
                "import sys; print('.'.join([str(n) for n in sys.version_info[:3]]))"), dir, 60, Bridge.parentOf(path));
            final String version = v.ok() ? lastMatch(v.output(), "(\\d+\\.\\d+\\.\\d+)") : "";
            if (version.isEmpty()) {
                return new Python(path, "", "", "it did not say its version");
            }
            final Bridge.Outcome mpl = Bridge.run(List.of(path, "-c", "import matplotlib; print(matplotlib.__version__)"),
                dir, 120, Bridge.parentOf(path));
            final String matplotlib = mpl.ok() ? lastMatch(mpl.output(), "(\\d+\\.\\d+(?:\\.\\d+)?\\S*)") : "";
            return new Python(path, version, matplotlib, "");
        } catch (IOException | RuntimeException e) {
            return new Python(path, "", "", why(e));
        }
    }

    /** Asks a Julia its version (julia --version, a tenth of a second). */
    public static Julia askJulia(String path) {
        if (path == null) {
            return Julia.missing();
        }
        try {
            final Bridge.Outcome o = Bridge.run(List.of(path, "--version"), workFolder(), 60, Bridge.parentOf(path));
            final String version = o.ok() ? lastMatch(o.output(), "(\\d+\\.\\d+\\.\\d+\\S*)") : "";
            return new Julia(path, version, version.isEmpty() ? "it did not say its version" : "");
        } catch (IOException | RuntimeException e) {
            return new Julia(path, "", why(e));
        }
    }

    /**
     * Reads a ROOT's release from its include/RVersion.h, and the standard it was built with from root-config or
     * RConfigure.h, without starting ROOT.
     */
    public static Root askRoot(String path) {
        if (path == null) {
            return Root.missing();
        }
        try {
            final Path bin = Path.of(path).toAbsolutePath().getParent();
            final Path home = bin == null ? null : bin.getParent();
            String version = "";
            long standard = 0;
            if (home != null) {
                final String rv = read(home.resolve("include").resolve("RVersion.h"));
                version = firstMatch(rv, "ROOT_RELEASE\\s+\"([^\"]+)\"");
                final String config = read(bin.resolve("root-config"));
                final String std = firstMatch(config, "-std=(?:c|gnu)\\+\\+(\\w+)");
                if (!std.isEmpty()) {
                    standard = flagValue(std);
                }
                if (standard == 0) {
                    final String cxxversion = firstMatch(config, "cxxversion=cxx(\\d\\d)");
                    standard = cxxversion.isEmpty() ? 0 : flagValue(cxxversion);
                }
                if (standard == 0) {
                    final String rc = read(home.resolve("include").resolve("RConfigure.h"));
                    final Matcher m = Pattern.compile("R__USE_CXX(\\d\\d)").matcher(rc);
                    while (m.find()) {
                        standard = Math.max(standard, flagValue(m.group(1)));
                    }
                }
            }
            if (version.isEmpty() && bin != null) {
                final Path rc = bin.resolve("root-config");
                if (Files.isRegularFile(rc) && !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
                    final Bridge.Outcome o = Bridge.run(List.of(rc.toString(), "--version"), workFolder(), 30, bin.toString());
                    version = o.ok() ? lastMatch(o.output(), "(\\d+\\.\\d+[/.]\\d+)") : "";
                }
            }
            return new Root(path, version, standard, version.isEmpty() ? "its RVersion.h was not found" : "");
        } catch (IOException | RuntimeException e) {
            return new Root(path, "", 0, why(e));
        }
    }

    /** The __cplusplus of a -std suffix ("17", "2a", "20", "1z"): the year's standard value. */
    private static long flagValue(String suffix) {
        final String s = suffix.toLowerCase(Locale.ROOT);
        return switch (s) {
            case "0x", "11" -> 201103L;
            case "1y", "14" -> 201402L;
            case "1z", "17" -> 201703L;
            case "2a", "20" -> 202002L;
            case "2b", "23" -> 202302L;
            case "2c", "26" -> 202400L;
            case "2d" -> 202900L;
            default -> s.matches("\\d\\d") ? (2000 + Integer.parseInt(s)) * 100L + 3 : 0;
        };
    }

    /* ------------------------------------------------------------------ */
    /* Kept between sessions                                               */
    /* ------------------------------------------------------------------ */

    private static Path cacheFile() {
        return Bridge.buildFolder().resolve("toolchain.properties");
    }

    private static Path workFolder() throws IOException {
        return Files.createDirectories(Bridge.buildFolder().resolve("toolchain"));
    }

    /** A tool's size and date: an answer kept for it holds while they do not change. */
    private static String stamp(String path) {
        if (path == null) {
            return "";
        }
        try {
            final Path p = Path.of(path);
            return Files.isRegularFile(p) ? Files.size(p) + ":" + Files.getLastModifiedTime(p).toMillis() : "";
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    /** What the disk keeps for these tools, each part only when its tool has not changed; the rest "being read". */
    private static Machine fromDisk(Paths p) {
        final Properties k = new Properties();
        try (InputStream in = Files.newInputStream(cacheFile())) {
            k.load(in);
        } catch (IOException | RuntimeException none) {
            // nothing kept yet
        }
        // kept before Sphere read every standard a compiler takes (cxx.accepted): asked again
        final Cxx cxx = holds(k, "cxx", p.cxx) && k.getProperty("cxx.accepted") != null
            ? new Cxx(p.cxx, k.getProperty("cxx.compiler", ""), parse(k.getProperty("cxx.default")),
                !"false".equals(k.getProperty("cxx.gnu")), acceptedOf(k.getProperty("cxx.accepted")), "")
            : p.cxx == null ? Cxx.missing() : new Cxx(p.cxx, "", 0, true, Map.of(), "");
        final Python py = holds(k, "python", p.python)
            ? new Python(p.python, k.getProperty("python.version", ""), k.getProperty("python.matplotlib", ""), "")
            : p.python == null ? Python.missing() : new Python(p.python, "", "", "");
        final Julia jl = holds(k, "julia", p.julia)
            ? new Julia(p.julia, k.getProperty("julia.version", ""), "")
            : p.julia == null ? Julia.missing() : new Julia(p.julia, "", "");
        final Root root = holds(k, "root", p.root)
            ? new Root(p.root, k.getProperty("root.version", ""), parse(k.getProperty("root.standard")), "")
            : p.root == null ? Root.missing() : new Root(p.root, "", 0, "");
        return new Machine(cxx, py, jl, root);
    }

    private static boolean holds(Properties k, String part, String path) {
        if (path == null) {
            return false;
        }
        final String stamp = stamp(path);
        return path.equals(k.getProperty(part + ".path")) && !stamp.isEmpty() && stamp.equals(k.getProperty(part + ".stamp"));
    }

    private static void toDisk(Machine m) {
        final Properties k = new Properties();
        if (m.cxx().known()) {
            k.setProperty("cxx.path", m.cxx().path());
            k.setProperty("cxx.stamp", stamp(m.cxx().path()));
            k.setProperty("cxx.compiler", m.cxx().compiler());
            k.setProperty("cxx.default", Long.toString(m.cxx().byDefault()));
            k.setProperty("cxx.gnu", Boolean.toString(m.cxx().gnu()));
            final StringBuilder accepted = new StringBuilder();
            m.cxx().accepted().forEach((flag, v) -> accepted.append(accepted.isEmpty() ? "" : " ").append(flag).append('=').append(v));
            k.setProperty("cxx.accepted", accepted.toString());
        }
        if (m.python().known()) {
            k.setProperty("python.path", m.python().path());
            k.setProperty("python.stamp", stamp(m.python().path()));
            k.setProperty("python.version", m.python().version());
            k.setProperty("python.matplotlib", m.python().matplotlib());
        }
        if (m.julia().known()) {
            k.setProperty("julia.path", m.julia().path());
            k.setProperty("julia.stamp", stamp(m.julia().path()));
            k.setProperty("julia.version", m.julia().version());
        }
        if (m.root().known()) {
            k.setProperty("root.path", m.root().path());
            k.setProperty("root.stamp", stamp(m.root().path()));
            k.setProperty("root.version", m.root().version());
            k.setProperty("root.standard", Long.toString(m.root().standard()));
        }
        try {
            Files.createDirectories(cacheFile().getParent());
            try (OutputStream out = Files.newOutputStream(cacheFile())) {
                k.store(out, "What Sphere read of this machine's tools; asked again when a tool changes");
            }
        } catch (IOException | RuntimeException unwritable) {
            // asked again next session
        }
    }

    /* ------------------------------------------------------------------ */
    /* Small helpers                                                       */
    /* ------------------------------------------------------------------ */

    /** Why a tool could not be asked, short: "it could not be started" rather than the operating system's sentence. */
    private static String why(Exception e) {
        final String m = String.valueOf(e.getMessage());
        return m.contains("Cannot run program") || m.contains("error=2") || m.contains("No such file")
            ? "it could not be started" : m;
    }

    private static long parse(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** "gnu++11=201103 gnu++14=201402 ..." back into its map, in its order. */
    private static Map<String, Long> acceptedOf(String s) {
        final Map<String, Long> out = new LinkedHashMap<>();
        if (s != null && !s.isBlank()) {
            for (String pair : s.strip().split("\\s+")) {
                final int eq = pair.indexOf('=');
                if (eq > 0) {
                    out.put(pair.substring(0, eq), parse(pair.substring(eq + 1)));
                }
            }
        }
        return out;
    }

    static int[] number(String version) {
        final Matcher m = Pattern.compile("(\\d+)\\.(\\d+)").matcher(version == null ? "" : version);
        return m.find() ? new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))} : new int[]{0, 0};
    }

    private static String read(Path p) {
        try {
            return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.ISO_8859_1) : "";
        } catch (IOException e) {
            return "";
        }
    }

    private static String firstMatch(String text, String regex) {
        final Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : "";
    }

    private static String lastMatch(String text, String regex) {
        final Matcher m = Pattern.compile(regex).matcher(text);
        String last = "";
        while (m.find()) {
            last = m.group(1);
        }
        return last;
    }
}
