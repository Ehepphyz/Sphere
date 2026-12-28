package com.sphere.core.snn;

import com.sphere.core.commands.components.rootview.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * How the network is, in numbers.
 *
 * <ul>
 *   <li>{@link #pulse} -- a health index for every platform, out of 100, and every point it lost with why: what the
 *       doctor found, the languages no module is reached in, the checks that failed or never ran, how long ago the
 *       platform was read.</li>
 *   <li>{@link #agree} -- the numbers the last checks computed, held to one another across languages and across
 *       platforms: bit for bit, a few units in the last place, or apart (and by how much).</li>
 * </ul>
 */
public final class SnnPulse {

    private SnnPulse() {
    }

    /** Points lost (negative) or a fact (zero), and why. */
    public record Factor(String what, double points) {
    }

    /** A platform's vital signs. */
    public record Vital(String side, String platform, int score, String grade, List<Factor> factors, int neurons,
                        Set<String> languages, int ok, int failed) {
    }

    private static final List<String> LANGUAGES = List.of("cpp", "python", "julia", "java");

    public static List<Vital> pulse() {
        final List<SnnInsight.Finding> findings = SnnInsight.diagnose();
        final List<Vital> out = new ArrayList<>();
        for (String side : Snn.sides()) {
            final String platform = Snn.platform(side);
            final List<Factor> f = new ArrayList<>();
            final List<Snn.Neuron> mine = Snn.neurons(side).stream().filter(n -> n.side().equals(side)).toList();
            if (mine.isEmpty()) {
                continue;
            }
            final Set<String> langs = new TreeSet<>();
            for (Snn.Neuron n : mine) {
                if (n.id().startsWith("sphere") || n.id().equals("mlink") || n.id().equals("golem95")) {
                    continue;
                }
                for (String l : n.languages().split(",")) {
                    if (LANGUAGES.contains(l.trim())) {
                        langs.add(l.trim());
                    }
                }
            }
            for (String l : LANGUAGES) {
                if (!langs.contains(l)) {
                    f.add(new Factor("no module reached in " + SnnInsight.languageTitle(l), -6));
                }
            }
            int ok = 0;
            int failed = 0;
            final Path matrix = Snn.sideFolder(side).resolve("matrix.json");
            final Object m = SnnBrain.parseFile(matrix);
            if (m == null) {
                f.add(new Factor("never checked: nothing says its modules really run (':snn check --quick')", -12));
            } else {
                for (Object r : Json.list(m, "results")) {
                    final Object v = Json.get(r, "ok");
                    if (Boolean.TRUE.equals(v)) {
                        ok++;
                    } else if (Boolean.FALSE.equals(v)) {
                        failed++;
                    }
                }
                if (ok + failed > 0 && failed > 0) {
                    f.add(new Factor(failed + " of " + (ok + failed) + " checks failed", -30.0 * failed / (ok + failed)));
                }
                final long days = age(matrix);
                if (days > 30) {
                    f.add(new Factor("last checked " + days + " days ago", -5));
                }
            }
            final long days = age(Snn.sideFolder(side).resolve("neurons.tsv"));
            if (days > 14) {
                f.add(new Factor("read " + days + " days ago: what was installed since is not known", -Math.min(12, days / 3.0)));
            }
            for (SnnInsight.Finding x : findings) {
                if (x.fix() != null && x.fix().startsWith(":snn check")) {
                    continue;                   // the checks are counted above
                }
                final boolean here = x.platform().equals(platform);
                final boolean everywhere = x.platform().isEmpty();
                if (!here && !everywhere) {
                    continue;
                }
                final double w = switch (x.severity()) {
                    case "error" -> -15;
                    case "warn" -> -6;
                    default -> -1;
                };
                f.add(new Factor(cut(x.text(), 110), everywhere ? w / 2 : w));
            }
            double score = 100;
            for (Factor x : f) {
                score += x.points();
            }
            final int s = (int) Math.round(Math.max(0, Math.min(100, score)));
            f.sort(Comparator.comparingDouble(Factor::points));
            out.add(new Vital(side, platform, s, grade(s), f, mine.size(), langs, ok, failed));
        }
        return out;
    }

    static String grade(int s) {
        return s >= 90 ? "A" : s >= 75 ? "B" : s >= 60 ? "C" : s >= 40 ? "D" : "E";
    }

    /** A bar of 20 cells for a score out of 100. */
    public static String bar(int score) {
        final int full = (int) Math.round(score / 5.0);
        return "█".repeat(full) + "░".repeat(20 - full);
    }

    private static long age(Path p) {
        try {
            return (System.currentTimeMillis() - Files.getLastModifiedTime(p).toMillis()) / 86_400_000L;
        } catch (IOException e) {
            return 0;
        }
    }

    private static String cut(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    // ------------------------------------------------------------------
    // Numbers held across languages and platforms
    // ------------------------------------------------------------------

    /** Two series of the same quantity, held to each other: how many values, how far apart, the verdict. */
    public record Agreement(String quantity, String a, String b, int n, double maxAbs, double maxRel, long maxUlp, String verdict) {
    }

    private static final Set<String> PREFIXES = Set.of("cpp", "python", "julia", "java", "cling", "gateway", "fortran");

    /**
     * The values of every platform's last check (matrix.json "values"), each key "language.quantity": the same quantity
     * computed in two languages on a platform, and the same key on two platforms, held to each other.
     */
    public static List<Agreement> agree() {
        final Map<String, Map<String, double[]>> bySide = new TreeMap<>();
        for (String side : Snn.sides()) {
            final Object m = SnnBrain.parseFile(Snn.sideFolder(side).resolve("matrix.json"));
            if (!(Json.get(m, "values") instanceof Map<?, ?> values)) {
                continue;
            }
            final Map<String, double[]> v = new TreeMap<>();
            for (Map.Entry<?, ?> e : values.entrySet()) {
                final double[] x = numbers(e.getValue());
                if (x != null) {
                    v.put(String.valueOf(e.getKey()), x);
                }
            }
            bySide.put(side, v);
        }
        final List<Agreement> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, double[]>> s : bySide.entrySet()) {
            final String platform = Snn.platform(s.getKey());
            final Map<String, Map<String, double[]>> byQuantity = new TreeMap<>();
            for (Map.Entry<String, double[]> e : s.getValue().entrySet()) {
                final int dot = e.getKey().indexOf('.');
                if (dot > 0 && PREFIXES.contains(e.getKey().substring(0, dot))) {
                    byQuantity.computeIfAbsent(e.getKey().substring(dot + 1), k -> new LinkedHashMap<>())
                        .put(e.getKey().substring(0, dot), e.getValue());
                }
            }
            for (Map.Entry<String, Map<String, double[]>> q : byQuantity.entrySet()) {
                final List<String> langs = new ArrayList<>(q.getValue().keySet());
                for (int i = 0; i < langs.size(); i++) {
                    for (int j = i + 1; j < langs.size(); j++) {
                        out.add(compare(q.getKey() + " (" + platform + ")", SnnInsight.languageTitle(langs.get(i)),
                            SnnInsight.languageTitle(langs.get(j)), q.getValue().get(langs.get(i)), q.getValue().get(langs.get(j))));
                    }
                }
            }
        }
        final List<String> sides = new ArrayList<>(bySide.keySet());
        for (int i = 0; i < sides.size(); i++) {
            for (int j = i + 1; j < sides.size(); j++) {
                final Map<String, double[]> a = bySide.get(sides.get(i));
                final Map<String, double[]> b = bySide.get(sides.get(j));
                for (String k : new TreeSet<>(a.keySet())) {
                    if (b.containsKey(k)) {
                        out.add(compare(k, Snn.platform(sides.get(i)), Snn.platform(sides.get(j)), a.get(k), b.get(k)));
                    }
                }
            }
        }
        return out;
    }

    private static double[] numbers(Object v) {
        if (v instanceof Number n) {
            return new double[] {n.doubleValue()};
        }
        if (v instanceof List<?> l && !l.isEmpty()) {
            final double[] x = new double[l.size()];
            for (int k = 0; k < l.size(); k++) {
                if (!(l.get(k) instanceof Number n)) {
                    return null;
                }
                x[k] = n.doubleValue();
            }
            return x;
        }
        return null;
    }

    static Agreement compare(String quantity, String a, String b, double[] x, double[] y) {
        if (x.length != y.length) {
            return new Agreement(quantity, a, b, Math.min(x.length, y.length), Double.NaN, Double.NaN, Long.MAX_VALUE,
                "APART: " + x.length + " values against " + y.length);
        }
        double maxAbs = 0;
        double maxRel = 0;
        long maxUlp = 0;
        for (int k = 0; k < x.length; k++) {
            final double d = Math.abs(x[k] - y[k]);
            maxAbs = Math.max(maxAbs, d);
            final double scale = Math.max(Math.abs(x[k]), Math.abs(y[k]));
            if (scale > 0) {
                maxRel = Math.max(maxRel, d / scale);
            }
            maxUlp = Math.max(maxUlp, ulps(x[k], y[k]));
        }
        final String verdict = maxUlp == 0 ? "bit for bit"
            : maxUlp <= 4 ? "within " + maxUlp + " ulp"
            : maxRel <= 1e-12 ? String.format(Locale.ROOT, "within %.1e (relative)", maxRel)
            : maxRel <= 1e-6 ? String.format(Locale.ROOT, "close, %.1e apart (float precision?)", maxRel)
            : String.format(Locale.ROOT, "APART: %.3g relative", maxRel);
        return new Agreement(quantity, a, b, x.length, maxAbs, maxRel, maxUlp, verdict);
    }

    /** Units in the last place between two doubles: how many doubles lie between them. */
    static long ulps(double a, double b) {
        if (Double.isNaN(a) || Double.isNaN(b)) {
            return Double.isNaN(a) && Double.isNaN(b) ? 0 : Long.MAX_VALUE;
        }
        try {
            return Math.abs(Math.subtractExact(ordered(a), ordered(b)));
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    private static long ordered(double x) {
        final long bits = Double.doubleToLongBits(x == 0.0 ? 0.0 : x);     // -0.0 and 0.0 are the same number
        return bits < 0 ? Long.MIN_VALUE - bits : bits;
    }
}
