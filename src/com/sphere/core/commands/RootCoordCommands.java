package com.sphere.core.commands;

import com.sphere.core.commandrouterincludes.Tokenizer;
import com.sphere.core.rootio.CoordBench;
import com.sphere.core.rootio.CoordStore;
import com.sphere.core.rootio.RObject;
import com.sphere.core.rootio.RTree;
import com.sphere.core.rootio.RootIO;
import com.sphere.utils.AppLogger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The coordinate store of a TTree: an event found by arithmetic, read with one
 * request in whatever order the events are asked for.
 *
 * <p>Sphere's tree reader keeps one basket per branch. Events read in order
 * cost little, but a list of events in no particular order (a selection, a
 * sample, a scan) leaves that basket at nearly every event, and every branch
 * then reads and inflates another one: on a HepMC3 tree of 34 branches, about
 * 120 reads per event. A store sits beside the ROOT file and holds the tree's
 * events laid out by event number, either as numbers (the projection) or as
 * the very bytes ROOT wrote (the whole event), decoded by the same reader, so
 * the values are those the baskets give, bit for bit.
 *
 * <p>Everything here is Sphere's own Java reader: neither ROOT nor the engine
 * is needed. The ROOT file is never written to; a store records the file's
 * size and modification time and is refused once the file has changed.
 *
 * <p>For TTree only: an RNTuple is not concerned, and is refused by name.
 */
public final class RootCoordCommands {

    private RootCoordCommands() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /* ------------------------------------------------------------------ */
    /* Words                                                              */
    /* ------------------------------------------------------------------ */

    /** What a command was given: positional words, then its options. */
    private static final class Given {
        final List<String> words = new ArrayList<>();
        String tree;
        Path dir;
        boolean projection;
        boolean event;
        boolean zip;
        List<String> fields;

        /** The kinds asked for; both when neither was named. */
        List<CoordStore.Kind> kinds() {
            if (projection == event) return List.of(CoordStore.Kind.PROJECTION, CoordStore.Kind.EVENT);
            return List.of(projection ? CoordStore.Kind.PROJECTION : CoordStore.Kind.EVENT);
        }
    }

    /**
     * The words after a command, a quoted path kept whole ("C:\My data\x.root"),
     * and the options every :root coord command understands.
     */
    private static Given given(String input, String command) {
        final List<String> w = Tokenizer.DEFAULT.tokenize(Handlers.args(input, command));
        final Given g = new Given();
        for (int k = 0; k < w.size(); k++) {
            final String a = w.get(k);
            switch (a.toLowerCase(Locale.ROOT)) {
                case "--tree" -> g.tree = next(w, ++k, a);
                case "--dir" -> g.dir = Handlers.resolve(next(w, ++k, a)).toPath();
                case "--proj", "--projection" -> g.projection = true;
                case "--event", "--events-whole", "--whole" -> g.event = true;
                case "--both" -> {
                    g.projection = true;
                    g.event = true;
                }
                case "--zip" -> g.zip = true;
                case "--fields" -> g.fields = List.of(next(w, ++k, a).split(","));
                default -> g.words.add(a);
            }
        }
        return g;
    }

    private static String next(List<String> w, int k, String option) {
        if (k >= w.size()) throw new IllegalArgumentException(option + " needs a value");
        return w.get(k);
    }

    /** A ROOT file named on the command line, from the console's folder when relative. */
    private static Path rootFile(String token) throws IOException {
        final Path p = Handlers.resolve(token).toPath();
        if (!Files.isRegularFile(p)) throw new IOException("no file " + p);
        return p;
    }

    /** The TTree named, or the file's first; an RNTuple is refused by name. */
    private static RTree tree(RootIO io, String name) throws IOException {
        return CoordBench.tree(io, name);
    }

    private static void failed(Exception e) {
        AppLogger.error(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
    }

    /* ------------------------------------------------------------------ */
    /* :root coord                                                        */
    /* ------------------------------------------------------------------ */

    public static void overview(String i, CommandExecutionContext c) {
        AppLogger.result("Coordinate store of a TTree: one event, one request, in any order (Sphere's own ROOT reader, no engine;"
            + " TTree only, not RNTuple).");
        AppLogger.raw("  Sphere's tree reader keeps one basket per branch: events in order cost little, but a list of events in");
        AppLogger.raw("  no particular order makes every branch read and inflate another basket at nearly every event.");
        AppLogger.raw("  A store sits beside the ROOT file, which is never changed, and is refused once the file changes:");
        AppLogger.raw("    projection   one record per event, 8 bytes per number          <file>.<tree>.proj.coord");
        AppLogger.raw("    whole event  every branch's bytes for the event, decoded by    <file>.<tree>.event.coord");
        AppLogger.raw("                 the same reader: the values of the baskets, bit for bit");
        AppLogger.raw("  :root coord build <file> [tree] [--proj|--event] [--fields a,b] [--zip] [--dir <folder>]");
        AppLogger.raw("  :root coord info  <file|store> [tree] [--dir <folder>]");
        AppLogger.raw("  :root coord get   <file> <entry> [branch ...] [--tree <tree>] [--proj] [--dir <folder>]");
        AppLogger.raw("  :root coord check <file> [tree] [--proj|--event] [--dir <folder>]");
        AppLogger.raw("  :root coord bench <file> [tree] [--events N] [--seed S] [--columns a,b] [--media nvme|ssd|hdd] [--no-disk]");
        AppLogger.raw("                    [--zip] [--rebuild] [--check] [--dir <folder>] [--json <file>]");
        AppLogger.raw("  A list of events can be read in the order they lie in the store, neighbours sharing a request, and handed");
        AppLogger.raw("  back in the order of the list: on a disk that seeks, one sweep instead of a seek per event (--media sets how");
        AppLogger.raw("  far apart two events may be and still share a request, as Sphere's C++ loader does).");
        AppLogger.raw("  Outside Sphere: java -cp Sphere.jar com.sphere.core.rootio.CoordBench <file> [tree] [options of bench]");
    }

    /* ------------------------------------------------------------------ */
    /* :root coord build                                                  */
    /* ------------------------------------------------------------------ */

    public static void build(String i, CommandExecutionContext c) {
        final Given g;
        try {
            g = given(i, ":root coord build");
        } catch (IllegalArgumentException bad) {
            failed(bad);
            return;
        }
        if (g.words.isEmpty()) {
            Handlers.usage(":root coord build <file> [tree] [--proj|--event] [--fields a,b] [--zip] [--dir <folder>]");
            return;
        }
        try {
            final Path file = rootFile(g.words.get(0));
            final String treeName = g.words.size() > 1 ? g.words.get(1) : g.tree;
            if (g.dir != null) Files.createDirectories(g.dir);
            try (RootIO io = RootIO.open(file)) {
                final RTree t = tree(io, treeName);
                for (CoordStore.Kind kind : g.kinds()) {
                    final Path at = CoordStore.besides(file, t.name(), kind, g.dir);
                    final String room = room(at, t, kind);
                    if (room != null) {
                        AppLogger.error(room);
                        continue;
                    }
                    AppLogger.info("Building the " + (kind == CoordStore.Kind.PROJECTION ? "projection" : "whole-event")
                        + " store of " + t.name() + " (" + String.format(Locale.ROOT, "%,d", t.entries()) + " events)...");
                    final CoordStore.Built b;
                    try {
                        b = CoordStore.build(file, t, kind,
                            kind == CoordStore.Kind.PROJECTION ? g.fields : null, kind == CoordStore.Kind.EVENT && g.zip, at);
                    } catch (java.nio.file.AccessDeniedException denied) {
                        AppLogger.error("Cannot write " + denied.getFile() + " (access denied): name another folder with --dir <folder>");
                        continue;
                    }
                    AppLogger.result(CoordBench.built(b));
                }
            }
        } catch (IOException | RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Why there is no room for a store, or null: a whole-event store holds about
     * what the tree holds once inflated.
     */
    private static String room(Path at, RTree t, CoordStore.Kind kind) throws IOException {
        final Path folder = at.toAbsolutePath().getParent();
        if (folder == null || !Files.isDirectory(folder)) return "no folder " + folder;
        if (!Files.isWritable(folder)) {
            return "cannot write in " + folder + ": name another folder with --dir <folder>";
        }
        final long need = kind == CoordStore.Kind.EVENT
            ? t.object().number("fTotBytes") + 16L * t.entries()
            : 8L * t.entries() * Math.max(1, t.allBranches().size());
        final long free = Files.getFileStore(folder).getUsableSpace();
        if (need > 0 && free > 0 && free < need + need / 10) {
            return String.format(Locale.ROOT, "%s needs about %s and %s has %s free: name another folder with --dir <folder>",
                at.getFileName(), size(need), folder, size(free));
        }
        return null;
    }

    private static String size(long bytes) {
        return bytes >= 1e9 ? String.format(Locale.ROOT, "%.2f GB", bytes / 1e9) : String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
    }

    /* ------------------------------------------------------------------ */
    /* :root coord info                                                   */
    /* ------------------------------------------------------------------ */

    public static void info(String i, CommandExecutionContext c) {
        final Given g;
        try {
            g = given(i, ":root coord info");
        } catch (IllegalArgumentException bad) {
            failed(bad);
            return;
        }
        if (g.words.isEmpty()) {
            Handlers.usage(":root coord info <file|store> [tree] [--dir <folder>]");
            return;
        }
        try {
            final Path p = Handlers.resolve(g.words.get(0)).toPath();
            if (p.getFileName().toString().endsWith(".coord")) {
                describe(p, true);
                return;
            }
            final Path file = rootFile(g.words.get(0));
            final String treeName = g.words.size() > 1 ? g.words.get(1) : g.tree;
            try (RootIO io = RootIO.open(file)) {
                final List<String> trees = treeName != null ? List.of(treeName) : io.trees();
                if (trees.isEmpty()) tree(io, null); // says why: no TTree at all, or only an RNTuple
                for (String name : trees) {
                    final RTree t = tree(io, name);
                    AppLogger.result(String.format(Locale.ROOT, "%s of %s: %,d events, %d branches holding data", t.name(),
                        file.getFileName(), t.entries(), t.allBranches().stream().filter(RTree.RBranch::hasData).count()));
                    for (CoordStore.Kind kind : CoordStore.Kind.values()) {
                        final Path at = CoordStore.besides(file, t.name(), kind, g.dir);
                        if (Files.isRegularFile(at)) {
                            describe(at, false);
                        } else {
                            AppLogger.raw("  no " + (kind == CoordStore.Kind.PROJECTION ? "projection" : "whole-event")
                                + " store (" + at.getFileName() + "): :root coord build " + quoted(file) + " " + t.name()
                                + (kind == CoordStore.Kind.PROJECTION ? " --proj" : " --event"));
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            failed(e);
        }
    }

    private static String quoted(Path p) {
        final String s = p.toString();
        return s.indexOf(' ') >= 0 ? "\"" + s + "\"" : s;
    }

    private static void describe(Path store, boolean fields) throws IOException {
        try (CoordStore s = CoordStore.open(store, false)) {
            final Path source = Path.of(s.source());
            String state;
            if (!Files.isRegularFile(source)) {
                state = "its ROOT file is not where it was";
            } else {
                final String stale = s.staleness(source);
                state = stale == null ? "up to date" : "STALE: " + stale + " (build it again)";
            }
            AppLogger.raw(String.format(Locale.ROOT, "  %s store of %s: %,d events, %d fields, %s, %s; %s -> %s",
                s.kind() == CoordStore.Kind.PROJECTION ? "projection" : "whole-event", s.tree(), s.events(), s.fieldCount(),
                size(s.size()), s.kind() == CoordStore.Kind.PROJECTION ? "records of " + s.width() + " bytes"
                    : "largest event " + s.largestSlice() + " bytes" + (s.deflated() ? ", deflated" : ""),
                state, store));
            if (!fields) return;
            final int shown = Math.min(s.fieldCount(), 80);
            for (int f = 0; f < shown; f++) {
                AppLogger.raw(String.format(Locale.ROOT, "    %-48s %s", s.fieldName(f), role(s.role(f))));
            }
            if (shown < s.fieldCount()) AppLogger.raw("    ... and " + (s.fieldCount() - shown) + " more");
        }
    }

    private static String role(int r) {
        return switch (r) {
            case CoordStore.F64 -> "float64";
            case CoordStore.I64 -> "int64";
            case CoordStore.COUNT -> "how many the branch holds (int64)";
            case CoordStore.FIRST -> "the first of them (float64, NaN when none)";
            case CoordStore.BYTES -> "the bytes ROOT wrote";
            default -> "?";
        };
    }

    /* ------------------------------------------------------------------ */
    /* :root coord get                                                    */
    /* ------------------------------------------------------------------ */

    public static void get(String i, CommandExecutionContext c) {
        final Given g;
        try {
            g = given(i, ":root coord get");
        } catch (IllegalArgumentException bad) {
            failed(bad);
            return;
        }
        if (g.words.size() < 2) {
            Handlers.usage(":root coord get <file> <entry> [branch ...] [--tree <tree>] [--proj] [--dir <folder>]");
            return;
        }
        final long entry;
        try {
            entry = Long.parseLong(g.words.get(1));
        } catch (NumberFormatException notANumber) {
            AppLogger.error("The entry is a number, not " + g.words.get(1) + ".");
            return;
        }
        final List<String> wanted = g.words.subList(2, g.words.size());
        try {
            final Path file = rootFile(g.words.get(0));
            try (RootIO io = RootIO.open(file)) {
                final RTree t = tree(io, g.tree);
                final CoordStore.Kind kind = g.projection && !g.event ? CoordStore.Kind.PROJECTION : CoordStore.Kind.EVENT;
                final Path at = CoordStore.besides(file, t.name(), kind, g.dir);
                if (!Files.isRegularFile(at)) {
                    AppLogger.error("No " + (kind == CoordStore.Kind.PROJECTION ? "projection" : "whole-event") + " store of "
                        + t.name() + " yet: :root coord build " + quoted(file) + " " + t.name()
                        + (kind == CoordStore.Kind.PROJECTION ? " --proj" : " --event"));
                    return;
                }
                try (CoordStore s = CoordStore.open(at, false)) {
                    final String stale = s.staleness(file);
                    if (stale != null) {
                        AppLogger.error(at.getFileName() + " no longer describes the file (" + stale + "): build it again.");
                        return;
                    }
                    if (entry < 0 || entry >= s.events()) {
                        AppLogger.error(t.name() + " has entries 0 to " + (s.events() - 1) + ".");
                        return;
                    }
                    if (kind == CoordStore.Kind.PROJECTION) {
                        AppLogger.result(t.name() + ", entry " + entry + ", from the projection store:");
                        for (int f = 0; f < s.fieldCount(); f++) {
                            if (!selected(wanted, s.fieldName(f))) continue;
                            final int r = s.role(f);
                            AppLogger.raw("  " + s.fieldName(f) + " = " + (r == CoordStore.I64 || r == CoordStore.COUNT
                                ? Long.toString(s.integer(entry, f)) : Double.toString(s.number(entry, f))));
                        }
                    } else {
                        s.bind(t);
                        AppLogger.result(t.name() + ", entry " + entry + ", from the whole-event store:");
                        for (RTree.RBranch b : t.allBranches()) {
                            if (!b.hasData() || !selected(wanted, CoordStore.path(b))) continue;
                            String shown;
                            try {
                                shown = show(b.value(entry, s), 200);
                            } catch (IOException | RuntimeException e) {
                                shown = "(" + e.getMessage() + ")";
                            }
                            AppLogger.raw("  " + CoordStore.path(b) + " = " + shown);
                        }
                    }
                    AppLogger.raw(String.format(Locale.ROOT, "  read with %d request(s), %,d bytes of %s", s.requests(),
                        s.bytesRead(), at.getFileName()));
                }
            }
        } catch (IOException | RuntimeException e) {
            failed(e);
        }
    }

    /** True when no branch was named, or this one was: by its full name or its own. */
    private static boolean selected(List<String> wanted, String path) {
        if (wanted.isEmpty()) return true;
        for (String w : wanted) {
            if (path.equals(w) || path.endsWith("." + w) || path.startsWith(w + "#") || path.startsWith(w + "[")
                || path.contains("." + w + "#") || path.contains("." + w + "[")) {
                return true;
            }
        }
        return false;
    }

    /** A value as one line, cut once it is long. */
    private static String show(Object v, int budget) {
        final StringBuilder s = new StringBuilder();
        append(s, v, budget);
        return s.length() > budget ? s.substring(0, budget) + " ..." : s.toString();
    }

    private static void append(StringBuilder s, Object v, int budget) {
        if (s.length() > budget) return;
        if (v == null) {
            s.append("null");
        } else if (v instanceof double[] a) {
            s.append('[');
            for (int k = 0; k < a.length && s.length() <= budget; k++) s.append(k > 0 ? ", " : "").append(a[k]);
            s.append(']').append(a.length > 8 ? " (" + a.length + ")" : "");
        } else if (v instanceof float[] a) {
            s.append('[');
            for (int k = 0; k < a.length && s.length() <= budget; k++) s.append(k > 0 ? ", " : "").append(a[k]);
            s.append(']').append(a.length > 8 ? " (" + a.length + ")" : "");
        } else if (v instanceof int[] a) {
            s.append('[');
            for (int k = 0; k < a.length && s.length() <= budget; k++) s.append(k > 0 ? ", " : "").append(a[k]);
            s.append(']').append(a.length > 8 ? " (" + a.length + ")" : "");
        } else if (v instanceof long[] a) {
            s.append('[');
            for (int k = 0; k < a.length && s.length() <= budget; k++) s.append(k > 0 ? ", " : "").append(a[k]);
            s.append(']').append(a.length > 8 ? " (" + a.length + ")" : "");
        } else if (v instanceof short[] || v instanceof byte[] || v instanceof boolean[] || v instanceof char[]) {
            final String text = switch (v) {
                case short[] a -> java.util.Arrays.toString(a);
                case byte[] a -> java.util.Arrays.toString(a);
                case boolean[] a -> java.util.Arrays.toString(a);
                case char[] a -> java.util.Arrays.toString(a);
                default -> String.valueOf(v);
            };
            s.append(text);
        } else if (v instanceof List<?> l) {
            s.append('[');
            for (int k = 0; k < l.size() && s.length() <= budget; k++) {
                if (k > 0) s.append(", ");
                append(s, l.get(k), budget);
            }
            s.append(']').append(l.size() > 8 ? " (" + l.size() + ")" : "");
        } else if (v instanceof RObject r) {
            s.append(r.className).append('{');
            boolean first = true;
            for (Map.Entry<String, Object> m : r.members.entrySet()) {
                if (s.length() > budget) break;
                if (!first) s.append(", ");
                first = false;
                s.append(m.getKey()).append('=');
                append(s, m.getValue(), budget);
            }
            s.append('}');
        } else {
            s.append(v);
        }
    }

    /* ------------------------------------------------------------------ */
    /* :root coord check                                                  */
    /* ------------------------------------------------------------------ */

    public static void check(String i, CommandExecutionContext c) {
        final Given g;
        try {
            g = given(i, ":root coord check");
        } catch (IllegalArgumentException bad) {
            failed(bad);
            return;
        }
        if (g.words.isEmpty()) {
            Handlers.usage(":root coord check <file> [tree] [--proj|--event] [--dir <folder>]");
            return;
        }
        try {
            final Path file = rootFile(g.words.get(0));
            final String treeName = g.words.size() > 1 ? g.words.get(1) : g.tree;
            String name;
            try (RootIO io = RootIO.open(file)) {
                name = tree(io, treeName).name();
            }
            boolean any = false;
            for (CoordStore.Kind kind : g.kinds()) {
                final Path at = CoordStore.besides(file, name, kind, g.dir);
                if (!Files.isRegularFile(at)) {
                    if (g.projection != g.event) AppLogger.error("No store " + at.getFileName() + " to check.");
                    continue;
                }
                any = true;
                AppLogger.info("Comparing every value of " + at.getFileName() + " with the baskets...");
                final CoordBench.Checked r = CoordBench.check(file, name, kind, g.dir, line -> { });
                final String line = String.format(Locale.ROOT, "%s store of %s: %,d events, %,d values compared with the baskets, %,d differ%s",
                    kind == CoordStore.Kind.PROJECTION ? "projection" : "whole-event", name, r.events(), r.compared(), r.differing(),
                    r.first() == null ? "" : " (first: " + r.first() + ")");
                if (r.differing() == 0) AppLogger.result(line);
                else AppLogger.error(line);
            }
            if (!any && g.projection == g.event) AppLogger.error("No store of " + name + " to check: :root coord build " + quoted(file));
        } catch (IOException | RuntimeException e) {
            failed(e);
        }
    }

    /* ------------------------------------------------------------------ */
    /* :root coord bench                                                  */
    /* ------------------------------------------------------------------ */

    public static void bench(String i, CommandExecutionContext c) {
        final List<String> w = Tokenizer.DEFAULT.tokenize(Handlers.args(i, ":root coord bench"));
        if (w.isEmpty()) {
            Handlers.usage(":root coord bench " + CoordBench.USAGE);
            return;
        }
        final CoordBench.Options o;
        try {
            o = CoordBench.options(w.toArray(new String[0]));
            o.file = rootFile(o.file.toString());
            if (o.dir != null) {
                o.dir = Handlers.resolve(o.dir.toString()).toPath();
                Files.createDirectories(o.dir);
            }
            if (o.json != null) o.json = Handlers.resolve(o.json.toString()).toPath();
        } catch (IOException | RuntimeException bad) {
            failed(bad);
            return;
        }
        AppLogger.info(String.format(Locale.ROOT, "Java %s on %s %s, %d cores. The list-order row of Sphere's reader is the slow one: "
                + "it is what the store is for.", System.getProperty("java.version"), System.getProperty("os.name"),
            System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors()));
        try {
            final List<CoordBench.Row> rows = CoordBench.run(o, AppLogger::raw);
            summary(rows);
        } catch (IOException | RuntimeException e) {
            failed(e);
        }
    }

    /** The list in no particular order, in a few sentences: the reader against the whole-event store. */
    private static void summary(List<CoordBench.Row> rows) {
        CoordBench.Row reader = null;
        CoordBench.Row read = null;
        CoordBench.Row mapped = null;
        CoordBench.Row ordered = null;
        CoordBench.Row disk = null;
        CoordBench.Row bestDisk = null;
        boolean same = true;
        for (CoordBench.Row r : rows) {
            if (!r.workload().endsWith("list order")) continue;
            if (!r.values().isEmpty() && !r.values().equals("reference") && !r.values().startsWith("same")) same = false;
            final String p = r.path();
            if (p.startsWith("Sphere's reader")) reader = r;
            else if (p.equals("whole-event store, read")) read = r;
            else if (p.equals("whole-event store, mapped")) mapped = r;
            else if (p.startsWith("whole-event store, file order")) ordered = r;
            else if (p.equals("whole-event store, from disk")) disk = r;
            else if (p.startsWith("whole-event store, from disk, file order") && (bestDisk == null || r.seconds() < bestDisk.seconds())) {
                bestDisk = r;
            }
        }
        if (reader == null || read == null || mapped == null) return;
        final StringBuilder s = new StringBuilder(String.format(Locale.ROOT,
            "%,d events in list order: Sphere's reader %.3f s (%.1f requests per event, %.1f MB read). Whole-event store, two passes:"
                + " read %s, mapped %s",
            reader.events(), reader.seconds(), reader.requestsPerEvent(), reader.megabytes(), passes(read), passes(mapped)));
        if (ordered != null) s.append(", ").append(ordered.path().substring("whole-event store, ".length())).append(' ').append(passes(ordered));
        s.append(String.format(Locale.ROOT, " (second pass %.0f times faster than the reader).",
            reader.seconds() / Math.max(1e-6, Double.isNaN(read.seconds2()) ? read.seconds() : read.seconds2())));
        if (disk != null) {
            s.append(String.format(Locale.ROOT, " From the disk, cache bypassed: %.3f s in the order of the list", disk.seconds()));
            if (bestDisk != null) {
                s.append(String.format(Locale.ROOT, ", %.3f s in %s", bestDisk.seconds(),
                    bestDisk.path().substring("whole-event store, from disk, ".length())));
            }
            s.append('.');
        }
        s.append(same ? " The same values." : " VALUES DIFFER.");
        if (same) AppLogger.result(s.toString());
        else AppLogger.error(s.toString());
    }

    private static String passes(CoordBench.Row r) {
        return Double.isNaN(r.seconds2()) ? String.format(Locale.ROOT, "%.3f s", r.seconds())
            : String.format(Locale.ROOT, "%.3f s then %.3f s", r.seconds(), r.seconds2());
    }
}
