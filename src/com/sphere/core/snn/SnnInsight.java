package com.sphere.core.snn;

import com.sphere.core.commands.components.rootview.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * What the network knows of itself, read from the files every platform wrote (neurons.tsv, matrix.json, its Golem95
 * folder, settings.conf): no platform is assumed to hold anything, every one is read the same way.
 *
 * <ul>
 *   <li>{@link #diagnose()} -- the network's doctor: stale platforms, languages missing everywhere, versions that
 *       differ from one platform to another, modules held by one platform only, what the last check found broken,
 *       builds stopped half-way; each finding with the command that fixes it.</li>
 *   <li>{@link #versions(String)} -- one module, platform by platform.</li>
 *   <li>{@link #closest(String, List)} -- what a mistyped command most likely was (U.S. English).</li>
 * </ul>
 */
public final class SnnInsight {

    private SnnInsight() {
    }

    /** A finding of the doctor: how bad (error, warn, info), what, and the command that fixes it (or null). */
    public record Finding(String severity, String platform, String text, String fix) {
    }

    private static final List<String> LANGUAGES = List.of("cpp", "python", "julia", "java");
    private static final Map<String, String> LANGUAGE_TITLES = Map.of("cpp", "C++", "python", "Python", "julia", "Julia",
        "java", "Java", "cling", "Cling", "tool", "generators");

    public static String languageTitle(String l) {
        return LANGUAGE_TITLES.getOrDefault(l, l);
    }

    // ------------------------------------------------------------------
    // The doctor
    // ------------------------------------------------------------------

    public static List<Finding> diagnose() {
        final List<Finding> out = new ArrayList<>();
        final List<String> sides = Snn.sides();
        if (sides.isEmpty()) {
            out.add(new Finding("error", "", "The network has never been read on this machine.", ":snn detect"));
            return out;
        }
        final List<Snn.Neuron> all = Snn.everyNeuron();
        final List<String> reached = Snn.startable();

        // 1. Platforms read long ago, or before settings.conf last changed
        final long conf = mtime(Path.of("settings.conf").toAbsolutePath());
        for (String side : sides) {
            final long seen = mtime(Snn.sideFolder(side).resolve("neurons.tsv"));
            final long days = (System.currentTimeMillis() - seen) / 86_400_000L;
            if (conf > seen + 1000) {
                out.add(new Finding("warn", Snn.platform(side), "settings.conf changed after the network was read here: what runs may "
                    + "not be what [SNN] says.", ":snn detect"));
            } else if (days >= 14) {
                out.add(new Finding("info", Snn.platform(side), "read " + days + " days ago: what was installed since is not known.", ":snn detect"));
            }
            if (!reached.contains(side) && !side.equals(Snn.side())) {
                out.add(new Finding("info", Snn.platform(side), "known from an earlier reading, not reached from here now "
                    + "(its programs cannot be started from this Sphere).", null));
            }
        }

        // 2. Languages: reached nowhere, or by one platform only
        for (String lang : LANGUAGES) {
            final TreeSet<String> where = new TreeSet<>();
            for (Snn.Neuron n : all) {
                if (n.reaches(lang) && !n.id().startsWith("sphere") && !n.id().equals("mlink") && !n.id().equals("golem95")) {
                    where.add(Snn.platform(n.side()));
                }
            }
            if (where.isEmpty()) {
                out.add(new Finding("warn", "", "No module is reached in " + languageTitle(lang) + " on any platform: graphs and "
                    + "programs in " + languageTitle(lang) + " have nothing of the network to use.", null));
            }
        }

        // 3. A module in different versions on different platforms: results held across them may differ
        final Map<String, Map<String, String>> byModule = new TreeMap<>();
        for (Snn.Neuron n : all) {
            byModule.computeIfAbsent(n.id(), k -> new TreeMap<>()).merge(Snn.platform(n.side()), n.version(), (a, b) -> a.equals(b) ? a : a + " / " + b);
        }
        final List<String> onlyOne = new ArrayList<>();
        final List<String> differ = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> e : byModule.entrySet()) {
            if (e.getKey().startsWith("sphere") || e.getKey().equals("mlink")) {
                continue;
            }
            final Map<String, String> v = e.getValue();
            if (new TreeSet<>(v.values()).size() > 1 && majorDiffers(v.values())) {
                final StringBuilder s = new StringBuilder();
                v.forEach((p, ver) -> s.append(s.length() == 0 ? "" : " / ").append(p).append(' ').append(ver));
                differ.add(e.getKey() + " (" + s + ")");
            }
            if (v.size() == 1 && Snn.startable().size() > 1) {
                onlyOne.add(e.getKey() + " (" + v.keySet().iterator().next() + ")");
            }
        }
        if (differ.size() == 1) {
            out.add(new Finding("warn", "", differ.get(0) + " is not the same version everywhere: the same graph may give other "
                + "numbers on another platform.", ":snn versions " + differ.get(0).substring(0, differ.get(0).indexOf(' '))));
        } else if (!differ.isEmpty()) {
            out.add(new Finding("warn", "", differ.size() + " modules are not the same version everywhere, so the same graph may give "
                + "other numbers on another platform: " + String.join(", ", differ.subList(0, Math.min(6, differ.size())))
                + (differ.size() > 6 ? ", and " + (differ.size() - 6) + " more" : "") + ".", ":snn versions"));
        }
        if (!onlyOne.isEmpty()) {
            out.add(new Finding("info", "", onlyOne.size() + " module" + (onlyOne.size() > 1 ? "s are" : " is") + " held by one platform only: "
                + String.join(", ", onlyOne.subList(0, Math.min(12, onlyOne.size()))) + (onlyOne.size() > 12 ? ", …" : "")
                + ". A program using them runs there, wherever it is started from.", null));
        }

        // 4. What the last check found broken, platform by platform
        for (String side : sides) {
            final Path m = Snn.sideFolder(side).resolve("matrix.json");
            if (!Files.isRegularFile(m)) {
                out.add(new Finding("info", Snn.platform(side), "never checked: nothing says its modules really run.", ":snn check --quick"));
                continue;
            }
            try {
                final Object root = Json.parse(Files.readString(m, StandardCharsets.UTF_8));
                final Map<String, List<String>> failed = new LinkedHashMap<>();
                for (Object r : Json.list(root, "results")) {
                    if (r instanceof Map<?, ?> row && Boolean.FALSE.equals(row.get("ok"))) {
                        failed.computeIfAbsent(String.valueOf(row.get("lang")), k -> new ArrayList<>()).add(String.valueOf(row.get("id")));
                    }
                }
                for (Map.Entry<String, List<String>> f : failed.entrySet()) {
                    final List<String> ids = f.getValue();
                    out.add(new Finding("error", Snn.platform(side), ids.size() + " failed in " + languageTitle(f.getKey()) + " at the last check: "
                        + String.join(", ", ids.subList(0, Math.min(8, ids.size()))) + (ids.size() > 8 ? ", …" : ""),
                        ":snn check --only " + f.getKey()));
                }
                final long days = (System.currentTimeMillis() - mtime(m)) / 86_400_000L;
                if (days >= 30) {
                    out.add(new Finding("info", Snn.platform(side), "last checked " + days + " days ago.", ":snn check --quick"));
                }
            } catch (IOException | RuntimeException e) {
                out.add(new Finding("warn", Snn.platform(side), "its last check cannot be read: " + e.getMessage(), ":snn check --quick"));
            }
        }

        // 5. Builds stopped half-way (Golem95's), locks a dead process left
        for (String side : sides) {
            final Path dir = Snn.sideFolder(side);
            final List<String> parts = new ArrayList<>();
            try (Stream<Path> s = Files.list(dir)) {
                s.map(p -> p.getFileName().toString()).filter(n -> n.startsWith("golem95.part-") || n.startsWith("golem95.old-")).forEach(parts::add);
            } catch (IOException e) {
                // nothing there
            }
            final Path lock = dir.resolve("golem95.lock");
            final boolean built = Files.isDirectory(dir.resolve("golem95"));
            if (Files.exists(lock)) {
                final long minutes = (System.currentTimeMillis() - mtime(lock)) / 60_000L;
                out.add(new Finding(minutes > 90 ? "warn" : "info", Snn.platform(side), minutes > 90
                    ? "a Golem95 build started " + minutes + " minutes ago and never ended (its lock is still there): the next build takes it over."
                    : "Golem95 is being built (" + minutes + " min so far).", minutes > 90 ? ":snn doctor --fix" : null));
            } else if (!parts.isEmpty()) {
                out.add(new Finding("warn", Snn.platform(side), "a Golem95 build stopped half-way (" + String.join(", ", parts) + ").", ":snn doctor --fix"));
            }
            if (!built && !Files.exists(lock)) {
                out.add(new Finding("info", Snn.platform(side), "Golem95 is not built in C, C++, Python and Julia here (Sphere's Java one "
                    + "is used meanwhile).", ":snn doctor --fix"));
            }
        }
        if (out.isEmpty()) {
            out.add(new Finding("info", "", "Nothing to say: every platform read, checked, in step with settings.conf.", null));
        }
        out.sort((a, b) -> rank(a.severity()) - rank(b.severity()));
        return out;
    }

    /** The platforms whose Golem95 is to be built again: a build stopped, a lock left, never built. */
    public static List<String> golem95ToBuild() {
        final List<String> out = new ArrayList<>();
        for (String side : Snn.startable()) {
            final Path dir = Snn.sideFolder(side);
            if (!Files.isDirectory(dir.resolve("golem95")) || Files.exists(dir.resolve("golem95.lock"))) {
                out.add(side);
            }
        }
        return out;
    }

    private static int rank(String s) {
        return switch (s) {
            case "error" -> 0;
            case "warn" -> 1;
            default -> 2;
        };
    }

    /** True when two versions differ before their last part (3.5.1 / 3.5.2 is the same release line; 6.30 / 6.36 is not). */
    private static boolean majorDiffers(java.util.Collection<String> versions) {
        final TreeSet<String> heads = new TreeSet<>();
        for (String v : versions) {
            for (String one : v.split(" / ")) {
                final java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)(?:\\.(\\d+))?").matcher(one);
                heads.add(m.find() ? m.group(1) + "." + (m.group(2) == null ? "0" : m.group(2)) : one);
            }
        }
        return heads.size() > 1;
    }

    private static long mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------
    // One module, platform by platform
    // ------------------------------------------------------------------

    /** Every neuron whose id or title holds the words, grouped by id: platform, version, languages, installation. */
    public static Map<String, List<Snn.Neuron>> versions(String query) {
        final String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        final Map<String, List<Snn.Neuron>> out = new TreeMap<>();
        final String id = Snn.neuronId(q);
        for (Snn.Neuron n : Snn.everyNeuron()) {
            if (q.isEmpty() || n.id().equals(id) || n.id().contains(q) || n.title().toLowerCase(Locale.ROOT).contains(q)) {
                out.computeIfAbsent(n.id(), k -> new ArrayList<>()).add(n);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // What a mistyped command was
    // ------------------------------------------------------------------

    /** U.S. English synonyms for the network's commands. */
    private static final Map<String, String> WORDS = Map.ofEntries(
        Map.entry("state", "status"), Map.entry("find", "detect"), Map.entry("scan", "detect"), Map.entry("test", "check"),
        Map.entry("verify", "check"), Map.entry("execute", "run"), Map.entry("launch", "run"), Map.entry("start", "run"),
        Map.entry("pipeline", "path"), Map.entry("pipelines", "path"), Map.entry("chain", "path"), Map.entry("example", "code"),
        Map.entry("template", "code"), Map.entry("fit", "train"), Map.entry("guess", "predict"), Map.entry("recommend", "suggest"),
        Map.entry("history", "memory"), Map.entry("diagnose", "doctor"), Map.entry("diagnostic", "doctor"), Map.entry("health", "pulse"),
        Map.entry("score", "pulse"), Map.entry("vitals", "pulse"), Map.entry("platform", "where"), Map.entry("platforms", "where"),
        Map.entry("version", "versions"), Map.entry("environment", "env"), Map.entry("flags", "config"), Map.entry("doc", "help"),
        Map.entry("docs", "help"), Map.entry("hubs", "anatomy"), Map.entry("centrality", "anatomy"), Map.entry("structure", "anatomy"),
        Map.entry("critical", "anatomy"), Map.entry("blast", "impact"), Map.entry("remove", "impact"), Map.entry("depends", "impact"),
        Map.entry("alternatives", "twins"), Map.entry("equivalents", "twins"), Map.entry("standins", "twins"),
        Map.entry("missing", "grow"), Map.entry("links", "grow"), Map.entry("draw", "map"), Map.entry("dot", "map"),
        Map.entry("mermaid", "map"), Map.entry("ulp", "agree"), Map.entry("bits", "agree"), Map.entry("consistency", "agree"),
        Map.entry("save", "snapshot"), Map.entry("changes", "diff"), Map.entry("changed", "diff"), Map.entry("question", "ask"),
        Map.entry("audit", "lint"), Map.entry("review", "lint"), Map.entry("pitfalls", "lint"), Map.entry("bibtex", "cite"),
        Map.entry("references", "cite"), Map.entry("bibliography", "cite"), Map.entry("paper", "methods"), Map.entry("freeze", "lock"),
        Map.entry("pin", "lock"), Map.entry("reproduce", "verify"), Map.entry("report", "passport"), Map.entry("provenance", "passport"),
        Map.entry("sleep", "dream"), Map.entry("replay", "dream"), Map.entry("consolidate", "dream"), Map.entry("spike", "think"),
        Map.entry("spikes", "think"), Map.entry("stimulate", "think"), Map.entry("alike", "similar"), Map.entry("neighbors", "similar"),
        Map.entry("embedding", "mind"), Map.entry("states", "mind"), Map.entry("window", "brain"), Map.entry("gui", "brain"),
        Map.entry("lab", "brain"), Map.entry("studio", "brain"));

    /** The command a word most likely meant, or null: a synonym, a unique prefix, else the nearest by spelling. */
    public static String closest(String word, List<String> commands) {
        final String w = word == null ? "" : word.trim().toLowerCase(Locale.ROOT);
        if (w.isEmpty()) {
            return null;
        }
        if (WORDS.containsKey(w) && commands.contains(WORDS.get(w))) {
            return WORDS.get(w);
        }
        final List<String> prefixed = commands.stream().filter(c -> c.startsWith(w)).toList();
        if (prefixed.size() == 1) {
            return prefixed.get(0);
        }
        String best = null;
        int bestD = Integer.MAX_VALUE;
        for (String c : commands) {
            final int d = distance(w, c);
            if (d < bestD) {
                best = c;
                bestD = d;
            }
        }
        return bestD <= Math.max(1, Math.min(3, w.length() / 3)) ? best : null;
    }

    /** Damerau-Levenshtein (optimal string alignment): a swapped pair of letters counts once. */
    static int distance(String a, String b) {
        final int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                final int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }
}
