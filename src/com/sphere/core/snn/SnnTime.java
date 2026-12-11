package com.sphere.core.snn;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The network's history. What every platform holds is written down when asked (':snn snapshot') and each time the
 * network is read again (':snn detect'), in bridge/snn/history, so that what changed can be said -- a module
 * installed, upgraded, downgraded, gone, moved to another installation, a language gained or lost -- and a result
 * put back beside the network it was made with. A snapshot is written only when the network changed since the last
 * one (unless asked by name); the 200 newest are kept.
 */
public final class SnnTime {

    private SnnTime() {
    }

    private static final int KEEP = 200;
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT);
    private static final DateTimeFormatter SHOWN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    /** A module on a platform, as a snapshot holds it. */
    public record Entry(String id, String side, String version, String languages, String where) {
        String key() {
            return id + "\t" + side;
        }
    }

    /** A snapshot on disk: its file, when, its label, how many modules. */
    public record Snapshot(Path path, long time, String label, int size) {
        public String name() {
            final String n = path.getFileName().toString();
            return n.endsWith(".tsv") ? n.substring(0, n.length() - 4) : n;
        }

        public String when() {
            return SHOWN.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(time), ZoneId.systemDefault()));
        }
    }

    /** A snapshot written, or the last one when nothing had changed. */
    public record Written(Snapshot snapshot, boolean fresh) {
    }

    /** What changed for a module on a platform: added, removed, upgraded, downgraded, moved, languages. */
    public record Change(String kind, String id, String platform, String before, String after, String note) {
    }

    public static Path folder() {
        return Snn.folder().resolve("history");
    }

    /** The network as every platform holds it now. */
    public static List<Entry> now() {
        final List<Entry> out = new ArrayList<>();
        for (Snn.Neuron n : Snn.everyNeuron()) {
            out.add(new Entry(n.id(), n.side(), n.version(), n.languages(), n.where()));
        }
        out.sort(Comparator.comparing(Entry::id).thenComparing(Entry::side));
        return out;
    }

    private static String body(List<Entry> entries) {
        final StringBuilder s = new StringBuilder();
        for (Entry e : entries) {
            s.append(clean(e.id())).append('\t').append(clean(e.side())).append('\t').append(clean(e.version())).append('\t')
                .append(clean(e.languages())).append('\t').append(clean(e.where())).append('\n');
        }
        return s.toString();
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
    }

    /** The network written down now, unless the last snapshot already holds it (forced: written anyway). */
    public static Written snapshot(String label, boolean force) throws IOException {
        final List<Entry> now = now();
        if (now.isEmpty()) {
            return null;
        }
        final String body = body(now);
        final List<Snapshot> all = list();
        if (!force && !all.isEmpty() && body(read(all.get(all.size() - 1).path())).equals(body)) {
            return new Written(all.get(all.size() - 1), false);
        }
        Files.createDirectories(folder());
        final long t = System.currentTimeMillis();
        final String tag = label == null ? "" : label.trim().replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        final String base = NAME.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(t), ZoneId.systemDefault()))
            + (tag.isEmpty() ? "" : "-" + (tag.length() > 40 ? tag.substring(0, 40) : tag));
        Path p = folder().resolve(base + ".tsv");
        for (int k = 2; Files.exists(p); k++) {
            p = folder().resolve(base + "-" + k + ".tsv");
        }
        Files.writeString(p, "# Sphere Neural Network snapshot\t" + t + "\t" + clean(label == null ? "" : label.trim()) + "\n" + body,
            StandardCharsets.UTF_8);
        prune();
        return new Written(new Snapshot(p, t, label == null ? "" : label.trim(), now.size()), true);
    }

    private static void prune() {
        final List<Snapshot> all = list();
        for (int k = 0; k < all.size() - KEEP; k++) {
            try {
                Files.deleteIfExists(all.get(k).path());
            } catch (IOException e) {
                // kept: tried again next time
            }
        }
    }

    /** Every snapshot, the oldest first. */
    public static List<Snapshot> list() {
        final List<Snapshot> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(folder())) {
            s.filter(p -> p.getFileName().toString().endsWith(".tsv")).sorted().forEach(p -> {
                long t = 0;
                String label = "";
                int n = 0;
                try {
                    for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                        if (line.startsWith("# Sphere Neural Network snapshot")) {
                            final String[] f = line.split("\t", -1);
                            t = f.length > 1 ? Long.parseLong(f[1].trim()) : 0;
                            label = f.length > 2 ? f[2] : "";
                        } else if (!line.isBlank() && !line.startsWith("#")) {
                            n++;
                        }
                    }
                    if (t == 0) {
                        t = Files.getLastModifiedTime(p).toMillis();
                    }
                } catch (IOException | NumberFormatException e) {
                    return;
                }
                out.add(new Snapshot(p, t, label, n));
            });
        } catch (IOException e) {
            // none yet
        }
        out.sort(Comparator.comparingLong(Snapshot::time).thenComparing(sn -> sn.path().toString()));
        return out;
    }

    public static List<Entry> read(Path p) throws IOException {
        final List<Entry> out = new ArrayList<>();
        for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            final String[] f = java.util.Arrays.copyOf(line.split("\t", -1), 5);
            for (int k = 0; k < 5; k++) {
                f[k] = f[k] == null ? "" : f[k];
            }
            out.add(new Entry(f[0], f[1], f[2], f[3], f[4]));
        }
        return out;
    }

    /**
     * A snapshot by what the user typed: nothing or 'last' the last one, 'now' the network as it is (null), '-1' or
     * '~1' the one before the last, '#3' or '3' the third of the list, else a name or label holding the words.
     */
    public static Snapshot select(String ref) {
        final List<Snapshot> all = list();
        final String r = ref == null ? "" : ref.trim();
        if (r.equalsIgnoreCase("now") || r.equalsIgnoreCase("live")) {
            return null;
        }
        if (all.isEmpty()) {
            throw new IllegalArgumentException("no snapshot yet: ':snn snapshot' writes one, ':snn detect' too");
        }
        if (r.isEmpty() || r.equalsIgnoreCase("last")) {
            return all.get(all.size() - 1);
        }
        final Matcher back = Pattern.compile("^[-~](\\d+)$").matcher(r);
        if (back.matches()) {
            final int k = all.size() - 1 - Integer.parseInt(back.group(1));
            if (k < 0) {
                throw new IllegalArgumentException("only " + all.size() + " snapshots");
            }
            return all.get(k);
        }
        final Matcher index = Pattern.compile("^#?(\\d{1,3})$").matcher(r);
        if (index.matches()) {
            final int k = Integer.parseInt(index.group(1)) - 1;
            if (k < 0 || k >= all.size()) {
                throw new IllegalArgumentException("no snapshot #" + (k + 1) + " (" + all.size() + " written)");
            }
            return all.get(k);
        }
        for (int k = all.size() - 1; k >= 0; k--) {
            final Snapshot s = all.get(k);
            if (s.name().startsWith(r) || s.label().toLowerCase(Locale.ROOT).contains(r.toLowerCase(Locale.ROOT))) {
                return s;
            }
        }
        throw new IllegalArgumentException("no snapshot '" + r + "' (':snn snapshot list')");
    }

    /** The entries of a snapshot, or of the network now for null. */
    public static List<Entry> entries(Snapshot s) throws IOException {
        return s == null ? now() : read(s.path());
    }

    /** What changed from one state of the network to another, module by module, platform by platform. */
    public static List<Change> diff(List<Entry> before, List<Entry> after) {
        final Map<String, Entry> a = new LinkedHashMap<>();
        before.forEach(e -> a.put(e.key(), e));
        final Map<String, Entry> b = new LinkedHashMap<>();
        after.forEach(e -> b.put(e.key(), e));
        final List<Change> out = new ArrayList<>();
        for (Entry x : before) {
            final Entry y = b.get(x.key());
            final String platform = Snn.platform(x.side());
            if (y == null) {
                out.add(new Change("removed", x.id(), platform, x.version(), "", x.where()));
                continue;
            }
            final int c = compareVersions(x.version(), y.version());
            if (!x.version().equals(y.version())) {
                out.add(new Change(c < 0 ? "upgraded" : c > 0 ? "downgraded" : "changed", x.id(), platform, x.version(), y.version(),
                    drift(x.version(), y.version()) + (x.where().equals(y.where()) ? "" : "; now " + y.where())));
            } else if (!x.where().equals(y.where())) {
                out.add(new Change("moved", x.id(), platform, x.where(), y.where(), "same version, another installation"));
            }
            final Set<String> la = set(x.languages());
            final Set<String> lb = set(y.languages());
            if (!la.equals(lb)) {
                final Set<String> gained = new TreeSet<>(lb);
                gained.removeAll(la);
                final Set<String> lost = new TreeSet<>(la);
                lost.removeAll(lb);
                out.add(new Change("languages", x.id(), platform, String.join(",", lost), String.join(",", gained),
                    (gained.isEmpty() ? "" : "reached now in " + titles(gained)) + (gained.isEmpty() || lost.isEmpty() ? "" : "; ")
                        + (lost.isEmpty() ? "" : "no longer in " + titles(lost))));
            }
        }
        for (Entry y : after) {
            if (!a.containsKey(y.key())) {
                out.add(new Change("added", y.id(), Snn.platform(y.side()), "", y.version(), y.where()));
            }
        }
        out.sort(Comparator.comparing(Change::id).thenComparing(Change::platform).thenComparing(Change::kind));
        return out;
    }

    private static Set<String> set(String csv) {
        final Set<String> s = new TreeSet<>();
        for (String x : csv.split(",")) {
            if (!x.isBlank()) {
                s.add(x.trim());
            }
        }
        return s;
    }

    private static String titles(Set<String> langs) {
        return String.join(", ", langs.stream().map(SnnInsight::languageTitle).toList());
    }

    // ------------------------------------------------------------------
    // Versions
    // ------------------------------------------------------------------

    private static final Pattern TOKEN = Pattern.compile("\\d+|[A-Za-z]+");
    private static final Pattern RELEASE = Pattern.compile("(?<![A-Za-z0-9])\\d+(?:\\.\\d+)*");

    private static int preRank(String w) {
        return switch (w.toLowerCase(Locale.ROOT)) {
            case "dev" -> -4;
            case "a", "alpha" -> -3;
            case "b", "beta" -> -2;
            case "c", "rc", "pre", "preview" -> -1;
            case "post", "p", "patch" -> 1;
            default -> 0;
        };
    }

    /**
     * Two versions compared as releases are: numbers as numbers (6.9 before 6.10), a pre-release (rc, beta, alpha,
     * dev) before its release, a post-release after. Words that say nothing of order (Geant4's "own") are passed over.
     */
    public static int compareVersions(String a, String b) {
        final List<Object> x = tokens(a);
        final List<Object> y = tokens(b);
        for (int i = 0; i < Math.max(x.size(), y.size()); i++) {
            final Object p = i < x.size() ? x.get(i) : null;
            final Object q = i < y.size() ? y.get(i) : null;
            if (p == null || q == null) {
                final Object rest = p == null ? q : p;
                final int sign = p == null ? -1 : 1;
                if (rest instanceof Long) {
                    return sign;                                // 1.0 < 1.0.1
                }
                final int r = preRank((String) rest);
                return r == 0 ? 0 : sign * Integer.signum(r);   // 1.0rc1 < 1.0 < 1.0.post1
            }
            if (p instanceof Long l && q instanceof Long m) {
                final int c = Long.compare(l, m);
                if (c != 0) {
                    return c;
                }
            } else if (p instanceof Long) {
                return preRank((String) q) < 0 ? 1 : -1;
            } else if (q instanceof Long) {
                return preRank((String) p) < 0 ? -1 : 1;
            } else {
                final int c = Integer.compare(preRank((String) p), preRank((String) q));
                if (c != 0) {
                    return c;
                }
            }
        }
        return 0;
    }

    private static List<Object> tokens(String v) {
        final List<Object> out = new ArrayList<>();
        final Matcher r = RELEASE.matcher(v == null ? "" : v);
        if (!r.find()) {
            return out;
        }
        final Matcher m = TOKEN.matcher(v.substring(r.start()));
        while (m.find()) {
            final String t = m.group();
            if (Character.isDigit(t.charAt(0))) {
                try {
                    out.add(Long.parseLong(t));
                } catch (NumberFormatException e) {
                    out.add(Long.MAX_VALUE);
                }
            } else if (preRank(t) != 0) {
                out.add(t);
            }
        }
        return out;
    }

    /** How far apart two versions are: same, patch, minor, major, or other (not numbers, or not comparable). */
    public static String drift(String a, String b) {
        if (a.equals(b)) {
            return "same";
        }
        final long[] x = release(a);
        final long[] y = release(b);
        if (x.length == 0 || y.length == 0) {
            return "other";
        }
        if (x[0] != y[0]) {
            return "major";
        }
        if ((x.length > 1 ? x[1] : 0) != (y.length > 1 ? y[1] : 0)) {
            return "minor";
        }
        return "patch";
    }

    private static long[] release(String v) {
        final Matcher r = RELEASE.matcher(v == null ? "" : v);
        if (!r.find()) {
            return new long[0];
        }
        final String[] parts = r.group().split("\\.");
        final long[] out = new long[parts.length];
        for (int k = 0; k < parts.length; k++) {
            try {
                out[k] = Long.parseLong(parts[k]);
            } catch (NumberFormatException e) {
                out[k] = Long.MAX_VALUE;
            }
        }
        return out;
    }
}
