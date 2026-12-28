package com.sphere.core.rootio;

import com.sphere.core.commands.components.rootview.RootFile;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/**
 * Sphere's tree reader against the coordinate stores of the same tree, on the
 * same file: every event in order, a list of events in no particular order,
 * the same list sorted, consecutive events, and two columns over every event.
 * Each row gives the wall time, the read calls made (the requests: one
 * positional read of the store counts one, as each read of the ROOT file
 * does) and whether the values are those the baskets give.
 *
 * <p>Each store row is timed twice in a row: the first pass may find the store
 * out of the system's memory (on a machine short of it, a long row before is
 * enough), the second finds it there. For the list in no particular order, rows
 * "from disk" read with the system's cache bypassed: what the list costs when
 * the store is not in memory, in the order of the list and in file order.
 *
 * <p>For TTree only: an RNTuple is not concerned.
 *
 * <p>Run from Sphere as {@code :root coord bench}, or on its own, on any of
 * the systems Sphere runs on:
 * <pre>
 *   java -cp Sphere.jar com.sphere.core.rootio.CoordBench file.root [tree] [--events N] [--seed S]
 *        [--columns a,b] [--media nvme|ssd|hdd] [--no-disk] [--zip] [--rebuild] [--check] [--dir folder] [--json rows.json]
 * </pre>
 */
public final class CoordBench {

    private CoordBench() {
    }

    /** One measured row: the first pass, and the second (NaN when there was one only). */
    public record Row(String workload, String path, long events, double seconds, double seconds2, long requests, double megabytes,
                      String values) {

        public double requestsPerEvent() {
            return events == 0 ? 0 : requests / (double) events;
        }
    }

    /** What a check found: every field of every event compared with the baskets. */
    public record Checked(CoordStore.Kind kind, long events, int fields, long compared, long differing, String first) {
    }

    /** The settings of a run. */
    public static final class Options {
        public Path file;
        public String tree;
        public int events = 2000;
        public long seed = 7;
        public List<String> columns;
        public boolean deflate;
        public boolean rebuild;
        public boolean check;
        /** Where the stores are (null: beside the ROOT file). */
        public Path dir;
        public Path json;
        /** How a list read in file order joins neighbours into one request. */
        public CoordStore.Coalescing media = CoordStore.Coalescing.NVME;
        /** Whether to time the list read with the system's cache bypassed. */
        public boolean disk = true;
    }

    /* ---- a ROOT file read through a channel that counts ------------------------------ */

    /** A channel that counts the reads made through it. */
    static final class Counting implements SeekableByteChannel {
        private final SeekableByteChannel in;
        final LongAdder reads = new LongAdder();
        final LongAdder bytes = new LongAdder();

        Counting(SeekableByteChannel in) {
            this.in = in;
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            reads.increment();
            final int n = in.read(dst);
            if (n > 0) bytes.add(n);
            return n;
        }

        @Override
        public int write(ByteBuffer src) throws IOException {
            return in.write(src);
        }

        @Override
        public long position() throws IOException {
            return in.position();
        }

        @Override
        public SeekableByteChannel position(long p) throws IOException {
            in.position(p);
            return this;
        }

        @Override
        public long size() throws IOException {
            return in.size();
        }

        @Override
        public SeekableByteChannel truncate(long s) throws IOException {
            in.truncate(s);
            return this;
        }

        @Override
        public boolean isOpen() {
            return in.isOpen();
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private record Opened(RootIO io, Counting counting) {
    }

    private static Opened openCounted(Path file) throws IOException {
        final Counting c = new Counting(Files.newByteChannel(file));
        try {
            return new Opened(RootIO.of(new RootFile(c, Files.size(file), file, file.toString())), c);
        } catch (IOException | RuntimeException e) {
            c.close();
            throw e;
        }
    }

    /**
     * The TTree of that name, or the file's first one. The stores are for TTree
     * only: an RNTuple is named as such and refused.
     */
    public static RTree tree(RootIO io, String name) throws IOException {
        if (name != null && !name.isBlank()) {
            final com.sphere.core.commands.components.rootview.RootKey k = io.key(name);
            if (k != null && k.className.contains("RNTuple")) {
                throw new IOException(name + " is an RNTuple: the coordinate store is for TTree only");
            }
            return io.tree(name);
        }
        final List<String> trees = io.trees();
        if (trees.isEmpty()) {
            final List<String> ntuples = new ArrayList<>();
            for (com.sphere.core.commands.components.rootview.RootKey k : io.keys()) {
                if (k.className.contains("RNTuple") && !ntuples.contains(k.name)) ntuples.add(k.name);
            }
            throw new IOException(ntuples.isEmpty() ? "the file holds no TTree"
                : "the file holds no TTree, only the RNTuple " + String.join(", ", ntuples) + ": the coordinate store is for TTree only");
        }
        return io.tree(trees.get(0));
    }

    static List<RTree.RBranch> dataBranches(RTree t) {
        final List<RTree.RBranch> out = new ArrayList<>();
        for (RTree.RBranch b : t.allBranches()) if (b.hasData()) out.add(b);
        return out;
    }

    /* ---- stores ---------------------------------------------------------------------- */

    /**
     * The store of a kind beside the file, built (or rebuilt when stale, or
     * when asked) first.
     */
    public static Path ensure(Path file, RTree t, CoordStore.Kind kind, boolean deflate, boolean rebuild, Path dir,
                              Consumer<String> say) throws IOException {
        final Path at = CoordStore.besides(file, t.name(), kind, dir);
        String why = rebuild ? "asked for" : null;
        if (!rebuild && Files.isRegularFile(at)) {
            try (CoordStore s = CoordStore.open(at, false)) {
                why = s.staleness(file);
            } catch (IOException unreadable) {
                why = unreadable.getMessage();
            }
            if (why == null) return at;
        } else if (!rebuild) {
            why = "none yet";
        }
        say.accept("Building the " + describe(kind) + " of " + t.name() + " (" + why + ")...");
        final CoordStore.Built b = CoordStore.build(file, t, kind, null, deflate, at);
        say.accept(built(b));
        return at;
    }

    static String describe(CoordStore.Kind kind) {
        return kind == CoordStore.Kind.PROJECTION ? "projection store" : "whole-event store";
    }

    /** One line saying what a build made. */
    public static String built(CoordStore.Built b) {
        final StringBuilder s = new StringBuilder(String.format(Locale.ROOT,
            "%s: %,d events, %d fields, %s, %.2f times the ROOT file (%s), built in %.1f s -> %s",
            describe(b.kind()), b.events(), b.fields(),
            b.kind() == CoordStore.Kind.PROJECTION ? "records of " + b.width() + " bytes" : "largest event " + b.largestSlice() + " bytes",
            b.bytes() / (double) Math.max(1, b.sourceBytes()), megabytes(b.sourceBytes()), b.seconds(), b.path()));
        if (!b.leftOut().isEmpty()) {
            s.append(String.format(Locale.ROOT, "%n  left out of the projection (no numbers): %s",
                String.join(", ", b.leftOut().size() > 12 ? b.leftOut().subList(0, 12) : b.leftOut())
                    + (b.leftOut().size() > 12 ? " and " + (b.leftOut().size() - 12) + " more" : "")));
        }
        return s.toString();
    }

    static String megabytes(long bytes) {
        return bytes >= 1e9 ? String.format(Locale.ROOT, "%.2f GB", bytes / 1e9) : String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
    }

    /* ---- checking -------------------------------------------------------------------- */

    /**
     * Every field of every event of a store against the baskets: the bytes of
     * a whole-event store decoded by the reader, and the numbers of a
     * projection, compared bit for bit.
     */
    public static Checked check(Path file, String treeName, CoordStore.Kind kind, Path dir, Consumer<String> say) throws IOException {
        try (RootIO io = RootIO.open(file)) {
            final RTree t = tree(io, treeName);
            final Path at = CoordStore.besides(file, t.name(), kind, dir);
            if (!Files.isRegularFile(at)) throw new IOException("no " + describe(kind) + " beside " + file.getFileName() + " (build it first)");
            try (CoordStore s = CoordStore.open(at, true)) {
                final String stale = s.staleness(file);
                if (stale != null) throw new IOException(at.getFileName() + " is stale: " + stale);
                long compared = 0;
                long differing = 0;
                String first = null;
                if (kind == CoordStore.Kind.EVENT) {
                    s.bind(t);
                    final List<RTree.RBranch> data = dataBranches(t);
                    for (long e = 0; e < t.entries(); e++) {
                        for (RTree.RBranch b : data) {
                            final Object fromBaskets = b.value(e);
                            final Object fromStore = b.value(e, s);
                            compared++;
                            if (!same(fromBaskets, fromStore)) {
                                differing++;
                                if (first == null) first = "event " + e + ", " + CoordStore.path(b);
                            }
                        }
                    }
                } else {
                    final List<RTree.RBranch> all = t.allBranches();
                    final Object[] values = new Object[all.size()];
                    final long[] filled = new long[all.size()];
                    Arrays.fill(filled, -1);
                    for (long e = 0; e < t.entries(); e++) {
                        for (int f = 0; f < s.fieldCount(); f++) {
                            final int bi = s.branchIndex(f);
                            if (filled[bi] != e) {
                                values[bi] = all.get(bi).value(e);
                                filled[bi] = e;
                            }
                            final long want = projected(values[bi], s.role(f));
                            compared++;
                            if (want != s.bits(e, f)) {
                                differing++;
                                if (first == null) first = "event " + e + ", " + s.fieldName(f);
                            }
                        }
                    }
                }
                final Checked c = new Checked(kind, t.entries(), s.fieldCount(), compared, differing, first);
                say.accept(String.format(Locale.ROOT, "%s of %s: %,d values compared with the baskets, %,d differ%s",
                    describe(kind), t.name(), compared, differing, first == null ? "" : " (first: " + first + ")"));
                return c;
            }
        }
    }

    /** The bits a projection keeps for a value. */
    static long projected(Object v, int role) {
        return switch (role) {
            case CoordStore.I64 -> v instanceof Boolean bo ? (bo ? 1 : 0) : ((Number) v).longValue();
            case CoordStore.F64 -> Double.doubleToRawLongBits(((Number) v).doubleValue());
            case CoordStore.COUNT -> RTree.RBranch.flatten(v).length;
            default -> {
                final double[] d = RTree.RBranch.flatten(v);
                yield Double.doubleToRawLongBits(d.length > 0 ? d[0] : Double.NaN);
            }
        };
    }

    /** Two values as the reader gives them, equal member for member, numbers bit for bit. */
    public static boolean same(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof Double x && b instanceof Double y) return Double.doubleToRawLongBits(x) == Double.doubleToRawLongBits(y);
        if (a instanceof Float x && b instanceof Float y) return Float.floatToRawIntBits(x) == Float.floatToRawIntBits(y);
        if (a instanceof double[] x && b instanceof double[] y) {
            if (x.length != y.length) return false;
            for (int i = 0; i < x.length; i++) if (Double.doubleToRawLongBits(x[i]) != Double.doubleToRawLongBits(y[i])) return false;
            return true;
        }
        if (a instanceof float[] x && b instanceof float[] y) {
            if (x.length != y.length) return false;
            for (int i = 0; i < x.length; i++) if (Float.floatToRawIntBits(x[i]) != Float.floatToRawIntBits(y[i])) return false;
            return true;
        }
        if (a instanceof int[] x && b instanceof int[] y) return Arrays.equals(x, y);
        if (a instanceof long[] x && b instanceof long[] y) return Arrays.equals(x, y);
        if (a instanceof short[] x && b instanceof short[] y) return Arrays.equals(x, y);
        if (a instanceof byte[] x && b instanceof byte[] y) return Arrays.equals(x, y);
        if (a instanceof boolean[] x && b instanceof boolean[] y) return Arrays.equals(x, y);
        if (a instanceof char[] x && b instanceof char[] y) return Arrays.equals(x, y);
        if (a instanceof List<?> x && b instanceof List<?> y) {
            if (x.size() != y.size()) return false;
            for (int i = 0; i < x.size(); i++) if (!same(x.get(i), y.get(i))) return false;
            return true;
        }
        if (a instanceof RObject x && b instanceof RObject y) {
            if (!x.className.equals(y.className) || x.version != y.version || !x.members.keySet().equals(y.members.keySet())) return false;
            for (Map.Entry<String, Object> m : x.members.entrySet()) if (!same(m.getValue(), y.members.get(m.getKey()))) return false;
            return true;
        }
        return a.equals(b);
    }

    /* ---- measuring ------------------------------------------------------------------- */

    /** The sum of every number a value holds, and how many there are: what two reads of the same events must agree on. */
    private static final class Sum {
        double total;
        long count;

        void add(Object v) {
            for (double d : RTree.RBranch.flatten(v)) {
                total += d;
                count++;
            }
        }

        void add(double d) {
            total += d;
            count++;
        }

        boolean equals(Sum o) {
            return count == o.count && Double.doubleToRawLongBits(total) == Double.doubleToRawLongBits(o.total);
        }
    }

    /** What one pass measured. */
    private record Pass(double seconds, long requests, long bytes, Sum sum) {
    }

    @FunctionalInterface
    private interface Measure {
        Pass run() throws IOException;
    }

    /**
     * A row: one pass, or two in a row. The first may find the store out of the
     * system's memory, the second finds it there (and finds the code compiled).
     */
    private static Row row(String workload, String path, long events, int passes, boolean mapped, Sum reference, Measure m)
        throws IOException {
        final Pass first = m.run();
        final Pass second = passes > 1 ? m.run() : null;
        final boolean same = reference == null
            || first.sum().equals(reference) && (second == null || second.sum().equals(reference));
        return new Row(workload, path, events, first.seconds(), second == null ? Double.NaN : second.seconds(),
            first.requests(), mapped ? -1 : first.bytes() / 1e6, reference == null ? "" : same ? "same as the baskets" : "DIFFER");
    }

    private static Row baskets(String workload, RTree t, Counting counting, long[] events, Sum sum) throws IOException {
        final List<RTree.RBranch> data = dataBranches(t);
        final long r0 = counting.reads.sum();
        final long b0 = counting.bytes.sum();
        final long t0 = System.nanoTime();
        for (long e : events) for (RTree.RBranch b : data) sum.add(b.value(e));
        final double s = (System.nanoTime() - t0) / 1e9;
        return new Row(workload, "Sphere's reader, baskets", events.length, s, Double.NaN, counting.reads.sum() - r0,
            (counting.bytes.sum() - b0) / 1e6, "reference");
    }

    /** Every branch of the listed events from the whole-event store: in the order of the list, or read in file order. */
    private static Pass wholeEvents(RTree t, Path store, CoordStore.Access access, CoordStore.Coalescing fileOrder, long[] events)
        throws IOException {
        final List<RTree.RBranch> data = dataBranches(t);
        try (CoordStore s = CoordStore.open(store, access)) {
            s.bind(t);
            final Sum sum = new Sum();
            final long t0 = System.nanoTime();
            if (fileOrder == null) {
                for (long e : events) for (RTree.RBranch b : data) sum.add(b.value(e, s));
            } else {
                s.inFileOrder(events, fileOrder, e -> {
                    for (RTree.RBranch b : data) sum.add(b.value(e, s));
                });
            }
            return new Pass((System.nanoTime() - t0) / 1e9, s.requests(), s.bytesRead(), sum);
        }
    }

    /** Every field of the listed events from the projection. */
    private static Pass projection(Path store, CoordStore.Access access, CoordStore.Coalescing fileOrder, long[] events) throws IOException {
        try (CoordStore s = CoordStore.open(store, access)) {
            final int nf = s.fieldCount();
            final Sum sum = new Sum();
            final long t0 = System.nanoTime();
            if (fileOrder == null) {
                for (long e : events) for (int f = 0; f < nf; f++) sum.add(s.number(e, f));
            } else {
                s.inFileOrder(events, fileOrder, e -> {
                    for (int f = 0; f < nf; f++) sum.add(s.number(e, f));
                });
            }
            return new Pass((System.nanoTime() - t0) / 1e9, s.requests(), s.bytesRead(), sum);
        }
    }

    /** The projection's fields of those events, read from the baskets: what the projection rows must give. */
    private static Sum projectionReference(RTree t, Path store, long[] events) throws IOException {
        try (CoordStore s = CoordStore.open(store, false)) {
            final List<RTree.RBranch> all = t.allBranches();
            final long[] sortedEvents = events.clone();
            Arrays.sort(sortedEvents);
            final java.util.HashMap<Long, double[]> byEvent = new java.util.HashMap<>();
            for (long e : sortedEvents) {
                if (byEvent.containsKey(e)) continue;
                final double[] row = new double[s.fieldCount()];
                final Object[] values = new Object[all.size()];
                for (int f = 0; f < s.fieldCount(); f++) {
                    final int bi = s.branchIndex(f);
                    if (values[bi] == null) values[bi] = all.get(bi).value(e);
                    final long bits = projected(values[bi], s.role(f));
                    row[f] = s.role(f) == CoordStore.I64 || s.role(f) == CoordStore.COUNT ? (double) bits : Double.longBitsToDouble(bits);
                }
                byEvent.put(e, row);
            }
            // The same numbers in the same order as the rows add them.
            final Sum sum = new Sum();
            for (long e : events) for (double d : byEvent.get(e)) sum.add(d);
            return sum;
        }
    }

    /** Why reads that bypass the system's cache cannot be measured here; null when they can. */
    private static String noDisk(Path store) {
        try (CoordStore s = CoordStore.open(store, CoordStore.Access.DISK)) {
            return s.access() == CoordStore.Access.DISK ? null : "the store did not open for direct reads";
        } catch (IOException | RuntimeException refused) {
            return refused.getMessage();
        }
    }

    /**
     * Runs every row. Builds the stores beside the file first when they are
     * missing or stale.
     */
    public static List<Row> run(Options o, Consumer<String> say) throws IOException {
        final List<Row> rows = new ArrayList<>();
        final String treeName;
        final long entries;
        final Path projectionStore;
        final Path eventStore;
        try (RootIO io = RootIO.open(o.file)) {
            final RTree t = tree(io, o.tree);
            treeName = t.name();
            entries = t.entries();
            say.accept(String.format(Locale.ROOT, "%s of %s: %,d events, %d branches holding data, %s",
                treeName, o.file.getFileName(), entries, dataBranches(t).size(), megabytes(Files.size(o.file))));
            projectionStore = ensure(o.file, t, CoordStore.Kind.PROJECTION, false, o.rebuild, o.dir, say);
            eventStore = ensure(o.file, t, CoordStore.Kind.EVENT, o.deflate, o.rebuild, o.dir, say);
        }
        if (o.check) {
            check(o.file, treeName, CoordStore.Kind.PROJECTION, o.dir, say);
            check(o.file, treeName, CoordStore.Kind.EVENT, o.dir, say);
        }
        boolean disk = o.disk;
        if (disk) {
            final String why = noDisk(eventStore);
            if (why != null) {
                say.accept("No rows from the disk: " + why + ".");
                disk = false;
            }
        }
        say.accept("Each store row is timed twice in a row: the first pass may find the store out of the system's memory, "
            + "the second finds it there.");
        if (disk) {
            say.accept("The rows \"from disk\" bypass the system's cache (one pass): what a list costs when the store is not in memory.");
        }
        say.accept("File order: the list read in the order its events lie in the store, neighbours within " + o.media.gap() / 1024
            + " KiB sharing a request (preset " + o.media.name() + "), handed back in the order of the list.");
        final int n = (int) Math.min(o.events, entries);
        final Random r = new Random(o.seed);
        final long[] every = new long[(int) entries];
        for (int i = 0; i < every.length; i++) every[i] = i;
        final long[] list = new long[n];
        for (int i = 0; i < n; i++) list[i] = (long) (r.nextDouble() * entries);
        final long[] sorted = list.clone();
        Arrays.sort(sorted);
        final long[] consecutive = new long[n];
        final long start = Math.max(0, Math.min(entries / 3, entries - n));
        for (int i = 0; i < n; i++) consecutive[i] = start + i;

        final Object[][] workloads = {
            {"every event, in order", every},
            {n + " events, list order", list},
            {n + " events, the list sorted", sorted},
            {n + " consecutive events", consecutive},
        };
        final String fo = "file order (" + o.media.name() + ")";
        for (Object[] w : workloads) {
            final String name = (String) w[0];
            final long[] events = (long[]) w[1];
            final boolean listOrder = name.endsWith("list order");
            say.accept("Measuring: " + name + "...");
            final int before = rows.size();
            final Sum reference = new Sum();
            final Opened counted = openCounted(o.file);
            try (RootIO io = counted.io()) {
                final RTree t = tree(io, treeName);
                rows.add(baskets(name, t, counted.counting(), events, reference));
                say.accept(line(rows.get(rows.size() - 1)));
                final int ne = events.length;
                rows.add(row(name, "whole-event store, read", ne, 2, false, reference,
                    () -> wholeEvents(t, eventStore, CoordStore.Access.READ, null, events)));
                rows.add(row(name, "whole-event store, mapped", ne, 2, true, reference,
                    () -> wholeEvents(t, eventStore, CoordStore.Access.MAPPED, null, events)));
                rows.add(row(name, "whole-event store, " + fo, ne, 2, false, reference,
                    () -> wholeEvents(t, eventStore, CoordStore.Access.READ, o.media, events)));
                final Sum projected = projectionReference(t, projectionStore, events);
                rows.add(row(name, "projection store, read", ne, 2, false, projected,
                    () -> projection(projectionStore, CoordStore.Access.READ, null, events)));
                rows.add(row(name, "projection store, mapped", ne, 2, true, projected,
                    () -> projection(projectionStore, CoordStore.Access.MAPPED, null, events)));
                rows.add(row(name, "projection store, " + fo, ne, 2, false, projected,
                    () -> projection(projectionStore, CoordStore.Access.READ, o.media, events)));
                if (disk && listOrder) {
                    rows.add(row(name, "whole-event store, from disk", ne, 1, false, reference,
                        () -> wholeEvents(t, eventStore, CoordStore.Access.DISK, null, events)));
                    for (CoordStore.Coalescing c : CoordStore.Coalescing.all()) {
                        rows.add(row(name, "whole-event store, from disk, file order (" + c.name() + ")", ne, 1, false, reference,
                            () -> wholeEvents(t, eventStore, CoordStore.Access.DISK, c, events)));
                    }
                    rows.add(row(name, "projection store, from disk", ne, 1, false, projected,
                        () -> projection(projectionStore, CoordStore.Access.DISK, null, events)));
                    rows.add(row(name, "projection store, from disk, " + fo, ne, 1, false, projected,
                        () -> projection(projectionStore, CoordStore.Access.DISK, o.media, events)));
                }
            }
            for (int i = before + 1; i < rows.size(); i++) say.accept(line(rows.get(i)));
        }
        rows.addAll(columns(o, treeName, entries, projectionStore, say));
        if (o.json != null) {
            Files.writeString(o.json, json(rows, o, treeName, entries), StandardCharsets.UTF_8);
            say.accept("Rows written to " + o.json);
        }
        return rows;
    }

    /** Two numbers per event over every event: the reader's column against the projection's. */
    private static List<Row> columns(Options o, String treeName, long entries, Path store, Consumer<String> say) throws IOException {
        final List<Row> rows = new ArrayList<>();
        final int[] fields = new int[2];
        final String[] names = new String[2];
        final int[] branchAt = new int[2];
        try (RootIO io = RootIO.open(o.file); CoordStore s = CoordStore.open(store, false)) {
            final List<RTree.RBranch> all = tree(io, treeName).allBranches();
            int k = 0;
            if (o.columns != null && o.columns.size() >= 2) {
                for (int i = 0; i < 2; i++) {
                    fields[i] = s.field(o.columns.get(i));
                    if (fields[i] == -2) throw new IOException(o.columns.get(i) + " names several fields: give its full name");
                    if (fields[i] < 0) throw new IOException("the projection has no field " + o.columns.get(i));
                    if (s.role(fields[i]) != CoordStore.F64 && s.role(fields[i]) != CoordStore.I64) {
                        throw new IOException(o.columns.get(i) + " is not a branch of one number per event");
                    }
                }
                k = 2;
            } else {
                // The two branches of one number per event that hold the most, so that the row is not about two constants.
                final List<Integer> scalars = new ArrayList<>();
                for (int f = 0; f < s.fieldCount(); f++) {
                    if (s.role(f) == CoordStore.F64 || s.role(f) == CoordStore.I64) scalars.add(f);
                }
                scalars.sort((x, y) -> Long.compare(all.get(s.branchIndex(y)).object().number("fZipBytes"),
                                                    all.get(s.branchIndex(x)).object().number("fZipBytes")));
                for (; k < 2 && k < scalars.size(); k++) fields[k] = scalars.get(k);
            }
            if (k < 2) {
                say.accept("Two columns: the projection has fewer than two branches of one number per event.");
                return rows;
            }
            for (int i = 0; i < 2; i++) {
                names[i] = s.fieldName(fields[i]);
                branchAt[i] = s.branchIndex(fields[i]);
            }
        }
        final String name = "2 columns, every event (" + names[0] + ", " + names[1] + ")";
        say.accept("Measuring: " + name + "...");
        final Sum reference = new Sum();
        final Opened op = openCounted(o.file);
        try (RootIO io = op.io()) {
            final RTree t = tree(io, treeName);
            final RTree.RBranch a = t.allBranches().get(branchAt[0]);
            final RTree.RBranch b = t.allBranches().get(branchAt[1]);
            final long r0 = op.counting().reads.sum();
            final long b0 = op.counting().bytes.sum();
            final long t0 = System.nanoTime();
            for (long e = 0; e < entries; e++) {
                reference.add(a.value(e));
                reference.add(b.value(e));
            }
            rows.add(new Row(name, "Sphere's reader, baskets", entries, (System.nanoTime() - t0) / 1e9, Double.NaN,
                op.counting().reads.sum() - r0, (op.counting().bytes.sum() - b0) / 1e6, "reference"));
        }
        for (boolean map : new boolean[]{false, true}) {
            rows.add(row(name, "projection store, " + (map ? "mapped" : "read"), entries, 2, map, reference, () -> {
                try (CoordStore s = CoordStore.open(store, map)) {
                    final Sum sum = new Sum();
                    final double[] two = new double[2];
                    final long t0 = System.nanoTime();
                    s.scan(0, entries, fields, two, e -> {
                        sum.add(two[0]);
                        sum.add(two[1]);
                    });
                    return new Pass((System.nanoTime() - t0) / 1e9, s.requests(), s.bytesRead(), sum);
                }
            }));
        }
        for (int i = rows.size() - 3; i < rows.size(); i++) say.accept(line(rows.get(i)));
        return rows;
    }

    /** A row as one line of the table: the first pass, then the second when there was one. */
    public static String line(Row r) {
        return String.format(Locale.ROOT, "  %-50s %9.3f s %14s %9d requests %8.2f per event %10s  %s",
            r.path(), r.seconds(), Double.isNaN(r.seconds2()) ? "" : String.format(Locale.ROOT, "then %.3f s", r.seconds2()),
            r.requests(), r.requestsPerEvent(),
            r.megabytes() < 0 ? "mapped" : String.format(Locale.ROOT, "%.1f MB", r.megabytes()), r.values());
    }

    /** The rows as JSON, with what they were measured on. */
    public static String json(List<Row> rows, Options o, String tree, long entries) throws IOException {
        final StringBuilder s = new StringBuilder();
        s.append("{\n  \"file\": ").append(quote(o.file.toAbsolutePath().toString()))
            .append(",\n  \"tree\": ").append(quote(tree))
            .append(",\n  \"entries\": ").append(entries)
            .append(",\n  \"file_bytes\": ").append(Files.size(o.file))
            .append(",\n  \"java\": ").append(quote(System.getProperty("java.version")))
            .append(",\n  \"os\": ").append(quote(System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch")))
            .append(",\n  \"cores\": ").append(Runtime.getRuntime().availableProcessors())
            .append(",\n  \"seed\": ").append(o.seed)
            .append(",\n  \"file_order\": ").append(quote(o.media.name() + ": gap " + o.media.gap() + " bytes, request " + o.media.span() + " bytes at most"))
            .append(",\n  \"protocol\": ").append(quote("one thread; Sphere's reader timed once; each store row timed twice in a row "
                + "(seconds, then seconds_second_pass: the first may find the store out of the system's memory); rows 'from disk' "
                + "bypass the system's cache and are timed once; requests are read calls on the ROOT file (Sphere's reader) or on "
                + "the store; a mapped store makes none"))
            .append(",\n  \"rows\": [\n");
        for (int i = 0; i < rows.size(); i++) {
            final Row r = rows.get(i);
            s.append(String.format(Locale.ROOT,
                "    {\"workload\": %s, \"path\": %s, \"events\": %d, \"seconds\": %.6f, \"seconds_second_pass\": %s, \"requests\": %d, "
                    + "\"requests_per_event\": %.4f, \"megabytes_read\": %s, \"values\": %s}%s%n",
                quote(r.workload()), quote(r.path()), r.events(), r.seconds(),
                Double.isNaN(r.seconds2()) ? "null" : String.format(Locale.ROOT, "%.6f", r.seconds2()),
                r.requests(), r.requestsPerEvent(),
                r.megabytes() < 0 ? "null" : String.format(Locale.ROOT, "%.3f", r.megabytes()), quote(r.values()),
                i + 1 < rows.size() ? "," : ""));
        }
        return s.append("  ]\n}\n").toString();
    }

    private static String quote(String v) {
        return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** Parses the words of a command line: the file, the tree, then the options. */
    public static Options options(String[] w) {
        final Options o = new Options();
        int i = 0;
        for (; i < w.length; i++) {
            final String a = w[i];
            switch (a) {
                case "--events" -> o.events = Integer.parseInt(w[++i]);
                case "--seed" -> o.seed = Long.parseLong(w[++i]);
                case "--columns" -> o.columns = List.of(w[++i].split(","));
                case "--zip" -> o.deflate = true;
                case "--rebuild" -> o.rebuild = true;
                case "--check" -> o.check = true;
                case "--json" -> o.json = Path.of(w[++i]);
                case "--dir" -> o.dir = Path.of(w[++i]);
                case "--media" -> o.media = CoordStore.Coalescing.of(w[++i]);
                case "--no-disk" -> o.disk = false;
                default -> {
                    if (a.startsWith("--")) throw new IllegalArgumentException("no option " + a);
                    if (o.file == null) o.file = Path.of(a);
                    else if (o.tree == null) o.tree = a;
                    else throw new IllegalArgumentException("what is " + a + "?");
                }
            }
        }
        if (o.file == null) throw new IllegalArgumentException("which ROOT file?");
        return o;
    }

    /** How to call it, for the usage lines. */
    public static final String USAGE = "<file> [tree] [--events N] [--seed S] [--columns a,b] [--media nvme|ssd|hdd] [--no-disk]"
        + " [--zip] [--rebuild] [--check] [--dir <folder>] [--json <file>]";

    public static void main(String[] args) throws Exception {
        final Options o;
        try {
            o = options(args);
        } catch (RuntimeException e) {
            System.err.println("CoordBench: " + e.getMessage());
            System.err.println("usage: java -cp Sphere.jar com.sphere.core.rootio.CoordBench " + USAGE);
            System.exit(2);
            return;
        }
        System.out.println(String.format(Locale.ROOT, "CoordBench, Java %s on %s %s, %d cores", System.getProperty("java.version"),
            System.getProperty("os.name"), System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors()));
        run(o, System.out::println);
    }
}
