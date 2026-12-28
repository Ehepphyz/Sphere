package com.sphere.core.hepstats;

import com.sphere.core.bridge.Bridge;
import com.sphere.core.hepstats.Catalog.Entry;
import com.sphere.core.hepstats.HepstatsCode.Lang;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Hepstats held to itself: every entry of the catalog computed on the example by Java, and by the program Hepstats
 * writes in C++, Python or Julia, run with the bridge; then every number compared. What a program prints is then what
 * Sphere shows.
 */
public final class HepstatsCheck {

    private HepstatsCheck() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /** How a language fared: entries compared, those that agree, the differences, and what stopped it. */
    public record Outcome(Lang lang, int compared, int agreed, double worst, List<String> differences, String failure,
                          long millis) {
        public boolean ok() {
            return failure == null && differences.isEmpty();
        }
    }

    /** Every number of a result, in order: records part by part, arrays row by row, lists element by element. */
    public static List<Double> flat(Object o) {
        final List<Double> out = new ArrayList<>();
        flat(o, out, new ArrayList<>(), false);
        return out;
    }

    /**
     * The same, and beside each number whether it is a count of calls, which the minimizers of the languages may
     * reach a few calls apart for the same result: those are not compared.
     */
    private static void flat(Object o, List<Double> out, List<Boolean> calls, boolean call) {
        final int before = out.size();
        flatInto(o, out, calls);
        while (calls.size() < out.size()) {
            calls.add(call);
        }
        if (call) {
            for (int i = before; i < out.size(); i++) {
                calls.set(i, true);
            }
        }
    }

    private static void flatInto(Object o, List<Double> out, List<Boolean> calls) {
        if (o == null) {
            out.add(Double.NaN);
        } else if (o instanceof Boolean b) {
            out.add(b ? 1.0 : 0.0);
        } else if (o instanceof Number n) {
            out.add(n.doubleValue());
        } else if (o instanceof double[] a) {
            for (double v : a) {
                out.add(v);
            }
        } else if (o instanceof double[][] m) {
            for (double[] r : m) {
                flat(r, out, calls, false);
            }
        } else if (o instanceof int[] a) {
            for (int v : a) {
                out.add((double) v);
            }
        } else if (o instanceof List<?> l) {
            for (Object e : l) {
                flat(e, out, calls, false);
            }
        } else if (o instanceof Hepstats.Cls c) {
            out.add(c.cls());
            out.add(c.clsb());
            out.add(c.clb());
            if (c.expected() == null || c.expected().length == 0) {
                out.add(Double.NaN);
            } else {
                flat(c.expected(), out, calls, false);
            }
        } else if (o instanceof Record r) {
            for (RecordComponent c : r.getClass().getRecordComponents()) {
                try {
                    flat(c.getAccessor().invoke(r), out, calls, c.getName().equals("calls"));
                } catch (ReflectiveOperationException e) {
                    out.add(Double.NaN);
                }
            }
        } else if (o instanceof Object[] a) {
            for (Object e : a) {
                flat(e, out, calls, false);
            }
        } else {
            out.add(Double.NaN);
        }
    }

    /** Where the programs of the check are written and run. */
    public static Path folder() {
        return Path.of("config", "hepstats", "check").toAbsolutePath().normalize();
    }

    /** The command running a program of the language, compiling it first for C++; null when the tool is missing. */
    private static List<String> command(Lang lang, Path program, Path dir, StringBuilder log) throws IOException {
        final com.sphere.utils.SettingsManager settings = new com.sphere.utils.SettingsManager();
        switch (lang) {
            case PYTHON: {
                final String py = Bridge.python(settings);
                return py == null ? null : List.of(py, program.toString());
            }
            case JULIA: {
                final String jl = Bridge.julia(settings);
                return jl == null ? null : List.of(jl, "--startup-file=no", program.toString());
            }
            default: {
                final String cxx = Bridge.cppCompiler(settings);
                if (cxx == null) {
                    return null;
                }
                final Path exe = dir.resolve("hepstats_check" + (System.getProperty("os.name", "").startsWith("Windows") ? ".exe" : ""));
                Files.deleteIfExists(exe);
                final List<String> build = new ArrayList<>(List.of(cxx, "-std=c++11", "-O1", "-I", Bridge.libraries().toString(),
                    program.toString(), "-o", exe.toString()));
                if (System.getProperty("os.name", "").startsWith("Windows")) {
                    build.add("-static");
                }
                final Path toolDir = Path.of(cxx).getParent();
                final Bridge.Outcome built = Bridge.run(build, dir, 600, toolDir == null ? null : toolDir.toString());
                if (!built.ok()) {
                    log.append(built.output());
                    throw new IOException("the C++ check did not build:\n" + tail(built.output(), 30));
                }
                return List.of(exe.toString());
            }
        }
    }

    private static String tail(String s, int lines) {
        final String[] ls = s.split("\n");
        final StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, ls.length - lines); i < ls.length; i++) {
            sb.append(ls[i]).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** Java and a language on every entry of the catalog; tolerance relative to the largest number of each result. */
    public static Outcome run(Lang lang, double tolerance) {
        final long started = System.nanoTime();
        final List<Entry> entries = Catalog.all();
        final Sample s = Sample.example();
        final Lang l = lang == Lang.ROOT ? Lang.CPP : lang;
        final Map<String, List<Double>> java = new LinkedHashMap<>();
        final Map<String, List<Boolean>> javaCalls = new LinkedHashMap<>();
        final Map<String, String> javaFailed = new LinkedHashMap<>();
        for (Entry e : entries) {
            try {
                final List<Double> v = new ArrayList<>();
                final List<Boolean> c = new ArrayList<>();
                flat(e.compute(s, Map.of()), v, c, false);
                java.put(e.id, v);
                javaCalls.put(e.id, c);
            } catch (Exception | StackOverflowError x) {
                javaFailed.put(e.id, String.valueOf(x.getMessage()));
            }
        }
        final List<String> differences = new ArrayList<>();
        try {
            Bridge.libraries();
            final Path dir = folder();
            Files.createDirectories(dir);
            final Path program = dir.resolve("hepstats_check." + l.extension);
            Files.writeString(program, HepstatsCode.program(l, "hepstats_check", "Hepstats: the check of every entry",
                entries, s, HepstatsCode.DEFAULTS, true), StandardCharsets.UTF_8);
            final StringBuilder log = new StringBuilder();
            final List<String> command = command(l, program, dir, log);
            if (command == null) {
                return new Outcome(lang, 0, 0, 0, differences, l.title + " is not found (settings.conf)", millis(started));
            }
            final Bridge.Outcome ran = Bridge.run(command, dir, 900, null);
            final Map<String, List<Double>> theirs = new LinkedHashMap<>();
            final Map<String, String> theirsFailed = new LinkedHashMap<>();
            for (String line : ran.output().split("\n")) {
                if (!line.startsWith("@")) {
                    continue;
                }
                final String[] parts = line.substring(1).trim().split("\\s+");
                if (parts.length > 1 && parts[1].equals("!")) {
                    theirsFailed.put(parts[0], line.substring(line.indexOf('!') + 1).trim());
                    continue;
                }
                final List<Double> v = new ArrayList<>();
                for (int i = 1; i < parts.length; i++) {
                    v.add(parse(parts[i]));
                }
                theirs.put(parts[0], v);
            }
            if (theirs.isEmpty() && theirsFailed.isEmpty()) {
                return new Outcome(lang, 0, 0, 0, differences, "the program printed nothing:\n" + tail(ran.output(), 30),
                    millis(started));
            }
            int compared = 0;
            int agreed = 0;
            double worst = 0;
            for (Entry e : entries) {
                final List<Double> a = java.get(e.id);
                final List<Double> b = theirs.get(e.id);
                if (a == null && b == null) {
                    continue;
                }
                compared++;
                if (a == null || b == null) {
                    differences.add(e.id + ": " + (a == null ? "Java failed (" + javaFailed.get(e.id) + ")"
                        : l.title + " failed (" + theirsFailed.getOrDefault(e.id, "nothing printed") + ")"));
                    continue;
                }
                if (a.size() != b.size()) {
                    differences.add(e.id + ": " + a.size() + " numbers in Java, " + b.size() + " in " + l.title);
                    continue;
                }
                double scale = 0;
                for (double v : a) {
                    if (Double.isFinite(v)) {
                        scale = Math.max(scale, Math.abs(v));
                    }
                }
                double off = 0;
                int where = -1;
                final List<Boolean> skip = javaCalls.get(e.id);
                for (int i = 0; i < a.size(); i++) {
                    if (skip.get(i)) {
                        continue;
                    }
                    final double x = a.get(i);
                    final double y = b.get(i);
                    if (Double.isNaN(x) && Double.isNaN(y) || x == y) {
                        continue;
                    }
                    final double d = Double.isFinite(x) && Double.isFinite(y) ? Math.abs(x - y) / Math.max(scale, Double.MIN_NORMAL)
                        : Double.POSITIVE_INFINITY;
                    if (d > off) {
                        off = d;
                        where = i;
                    }
                }
                if (off <= tolerance) {
                    agreed++;
                    worst = Math.max(worst, off);
                } else {
                    differences.add(String.format(Locale.ROOT, "%s: number %d is %s in Java, %s in %s (%.2g of the result's scale)",
                        e.id, where + 1, a.get(where), b.get(where), l.title, off));
                }
            }
            return new Outcome(lang, compared, agreed, worst, differences, null, millis(started));
        } catch (IOException e) {
            return new Outcome(lang, 0, 0, 0, differences, e.getMessage(), millis(started));
        }
    }

    private static double parse(String t) {
        final String s = t.toLowerCase(Locale.ROOT).replace("+", "");
        return switch (s) {
            case "nan", "-nan", "nan(ind)", "-nan(ind)" -> Double.NaN;
            case "inf", "infinity" -> Double.POSITIVE_INFINITY;
            case "-inf", "-infinity" -> Double.NEGATIVE_INFINITY;
            default -> {
                try {
                    yield Double.parseDouble(t);
                } catch (NumberFormatException e) {
                    yield Double.NaN;
                }
            }
        };
    }

    private static long millis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
