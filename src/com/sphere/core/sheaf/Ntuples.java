package com.sphere.core.sheaf;

import com.sphere.core.commands.components.rootview.RootFile;
import com.sphere.core.commands.components.rootview.RootKey;
import com.sphere.core.rootio.RBuffer;
import com.sphere.core.rootio.RootIO;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * RNTuple, the new format of ROOT, as arrays. What such a file keeps is what arrays are made of: a column of numbers for each
 * leaf, one of the places where lists end, one that says which of several types a value has. Elements are found from the
 * outside in: some entries are some elements of each cluster, these are some elements of the lists in them, and so down to the
 * numbers, so that only the pages which hold what is asked for are read, checked and unpacked.
 */
final class Ntuples {

    private static final int HEADER = 1;
    private static final int FOOTER = 2;
    private static final int PAGES = 3;
    /** Pages closer than this in the file are read at once. */
    private static final int GAP = 1 << 16;
    private static final int RUN = 1 << 23;
    static final String ANCHOR = "ROOT::RNTuple";

    private Ntuples() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What the file says of itself
    // ------------------------------------------------------------------------------------------------------------------

    /** Some bytes of the file, and how many they are once unpacked. */
    private record Place(long at, int size, long whole) {
    }

    private static IllegalArgumentException damaged(String what) {
        return new IllegalArgumentException("the file is damaged: " + what);
    }

    private static Place place(Bytes.In in, long whole) {
        final int size = in.i4();
        if (size >= 0) {
            return new Place(in.i8(), size, whole);
        }
        // another kind of place: its type, some bits kept for later, how many bytes it takes
        final int kind = -size >>> 24;
        if (kind != 1) {
            throw new IllegalArgumentException("a part of it is kept elsewhere than in the file (place of kind " + kind + ")");
        }
        final long n = in.i8();
        return new Place(in.i8(), Math.toIntExact(n), whole);
    }

    /** What an envelope holds, once checked, without its first and last words. */
    private static Bytes.In envelope(Trees.Raw file, Place p, int kind, long[] hash) throws IOException {
        final byte[] b = Trees.unpacked(file.read(p.at, p.size), 0, p.size, Math.toIntExact(p.whole), p.at);
        final long head = b.length < 16 ? 0 : Bytes.long8(b, 0);
        final long n = head >>> 16;
        if ((head & 0xFFFF) != kind || n < 16 || n > b.length) {
            throw damaged("what says " + (kind == HEADER ? "its columns" : kind == FOOTER ? "its clusters" : "where its pages are") + " is not there");
        }
        final long sum = Bytes.long8(b, (int) n - 8);
        if (sum != Xxh3.hash(b, 0, (int) n - 8)) {
            throw damaged("the checksum of what says " + (kind == HEADER ? "its columns" : kind == FOOTER ? "its clusters" : "where its pages are"));
        }
        if (hash != null) {
            hash[0] = sum;
        }
        return new Bytes.In(b, 8, (int) n - 16);
    }

    /** What is in a frame; anything newer versions add at its end is passed over. */
    private static void record(Bytes.In in, Consumer<Bytes.In> body) {
        final int at = in.at;
        final long size = in.i8();
        if (size < 8 || size - 8 > in.left()) {
            throw damaged("a frame of " + size + " bytes");
        }
        body.accept(in);
        in.at = Math.toIntExact(at + size);
    }

    private static void list(Bytes.In in, Consumer<Bytes.In> item, Consumer<Bytes.In> after) {
        final int at = in.at;
        final long size = -in.i8();
        if (size < 12 || size - 8 > in.left()) {
            throw damaged("a list of " + size + " bytes");
        }
        final int n = in.i4();
        for (int i = 0; i < n; i++) {
            item.accept(in);
        }
        if (after != null) {
            after.accept(in);
        }
        in.at = Math.toIntExact(at + size);
    }

    private static void records(Bytes.In in, Consumer<Bytes.In> item) {
        list(in, x -> record(x, item), null);
    }

    private static String text(Bytes.In in) {
        return in.text(in.i4());
    }

    private static void features(Bytes.In in) {
        long f;
        do {
            f = in.i8();
            if ((f & Long.MAX_VALUE) != 0) {
                throw new IllegalArgumentException("it uses something of a later version of the format (features " + Long.toHexString(f & Long.MAX_VALUE) + ")");
            }
        } while (f < 0);
    }

    static final class Field {
        final int id;
        final int parent;
        final int role;
        final int flags;
        final String name;
        final String type;
        final String text;
        final long repeat;
        /** The field it is another view of, or -1. */
        final long source;
        final List<Field> of = new ArrayList<>();
        /** Its columns, in each of the ways they may be written. */
        final List<List<Col>> ways = new ArrayList<>();

        Field(int id, Bytes.In in) {
            this.id = id;
            in.skip(8);
            parent = in.i4();
            role = in.u2();
            flags = in.u2();
            name = Ntuples.text(in);
            type = Ntuples.text(in);
            Ntuples.text(in);
            text = Ntuples.text(in);
            repeat = (flags & 1) != 0 ? in.i8() : 1;
            source = (flags & 2) != 0 ? in.i4() : -1;
        }

        private void add(Col c) {
            while (ways.size() <= c.way) {
                ways.add(new ArrayList<>());
            }
            ways.get(c.way).add(c);
        }

        boolean isTop() {
            return parent == id;
        }
    }

    static final class Col {
        final int id;
        final int kind;
        final int bits;
        final int field;
        final int way;
        double least;
        double most;

        Col(int id, Bytes.In in) {
            this.id = id;
            kind = in.u2();
            bits = in.u2();
            field = in.i4();
            final int flags = in.u2();
            way = in.u2();
            if ((flags & 1) != 0) {
                in.i8();
            }
            if ((flags & 2) != 0) {
                least = in.f8();
                most = in.f8();
            }
            if (kind > 0x1D || bits < 1 || bits > 96 || kind < 0x1C && bits != BITS[kind]) {
                throw new IllegalArgumentException("a column of a kind that is not known, " + kind + " of " + bits + " bits");
            }
        }

        boolean isIndex() {
            return kind == 0x0E || kind == 0x0F || kind == 0x1A || kind == 0x1B;
        }

        boolean isSplit() {
            return kind >= 0x11 && kind <= 0x1B;
        }

        /** The numbers it is made of once unpacked. */
        DType memory() {
            return switch (kind) {
                case 0x00 -> DType.BOOL;
                case 0x01, 0x02, 0x04 -> DType.UINT8;
                case 0x03 -> DType.INT8;
                case 0x05, 0x11 -> DType.INT16;
                case 0x06, 0x12 -> DType.UINT16;
                case 0x07, 0x13, 0x0E, 0x1A -> DType.INT32;
                case 0x08, 0x14 -> DType.UINT32;
                case 0x09, 0x15, 0x0F, 0x1B -> DType.INT64;
                case 0x0A, 0x16 -> DType.UINT64;
                case 0x0B, 0x17 -> DType.FLOAT16;
                case 0x0C, 0x18, 0x1C, 0x1D -> DType.FLOAT32;
                case 0x0D, 0x19 -> DType.FLOAT64;
                default -> throw new IllegalStateException();
            };
        }

        /** The bytes of one element once unpacked. */
        int width() {
            return kind == 0x10 ? 12 : memory().bytes();
        }
    }

    /** How many bits an element of each kind of column takes. */
    static final int[] BITS = {1, 8, 8, 8, 8, 16, 16, 32, 32, 64, 64, 16, 32, 64, 32, 64, 96, 16, 16, 32, 32, 64, 64, 16, 32, 64, 32, 64, 32, 32};

    /** Names of the kinds of columns, for those who ask. */
    static final String[] KINDS = {"Bit", "Byte", "Char", "Int8", "UInt8", "Int16", "UInt16", "Int32", "UInt32", "Int64", "UInt64", "Real16", "Real32",
        "Real64", "Index32", "Index64", "Switch", "SplitInt16", "SplitUInt16", "SplitInt32", "SplitUInt32", "SplitInt64", "SplitUInt64", "SplitReal16",
        "SplitReal32", "SplitReal64", "SplitIndex32", "SplitIndex64", "Real32Trunc", "Real32Quant"};

    /** The pages of a column in a cluster. */
    private static final class Stock {
        private static final Stock NONE = new Stock(0);
        final long[] at;
        final int[] size;
        final boolean[] checked;
        /** How many elements there are before each page. */
        final long[] before;
        /** Written in another way in this cluster. */
        boolean absent;

        Stock(int pages) {
            at = new long[pages];
            size = new int[pages];
            checked = new boolean[pages];
            before = new long[pages + 1];
        }

        long elements() {
            return before[before.length - 1];
        }
    }

    private record Cluster(long first, long entries, Stock[] columns) {
        Stock of(Col c) {
            return c.id < columns.length ? columns[c.id] : Stock.NONE;
        }
    }

    /** Clusters whose pages one envelope lists. */
    private static final class Group {
        final long first;
        final long span;
        final Place place;
        private List<Cluster> clusters;

        Group(Bytes.In in) {
            first = in.i8();
            span = in.i8();
            in.i4();                      // how many clusters: their list says it again
            place = place(in, in.i8());
        }

        synchronized List<Cluster> clusters(Trees.Raw file, long hash) {
            if (clusters == null) {
                try {
                    final Bytes.In in = envelope(file, place, PAGES, null);
                    if (in.i8() != hash) {
                        throw damaged("its pages are listed for other columns");
                    }
                    final List<long[]> rows = new ArrayList<>();
                    records(in, x -> {
                        final long from = x.i8();
                        final long n = x.i8();
                        if (n >>> 56 != 0) {
                            throw new IllegalArgumentException("clusters shared by several files, which no reader knows");
                        }
                        rows.add(new long[] {from, n & 0xFFFFFFFFFFFFFFL});
                    });
                    final List<Cluster> all = new ArrayList<>();
                    list(in, cluster -> {
                        final List<Stock> columns = new ArrayList<>();
                        list(cluster, column -> columns.add(stock(column)), null);
                        final long[] r = rows.get(all.size());
                        all.add(new Cluster(r[0], r[1], columns.toArray(Stock[]::new)));
                    }, null);
                    clusters = all;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            return clusters;
        }

        private static Stock stock(Bytes.In in) {
            final int[] size = new int[1];
            final Stock[] s = {null};
            // how many there are is the first thing a list says
            final int at = in.at;
            in.i8();
            s[0] = new Stock(in.i4());
            in.at = at;
            list(in, page -> {
                final int k = size[0]++;
                final int n = page.i4();
                final Place p = place(page, 0);
                s[0].checked[k] = n < 0;
                s[0].before[k + 1] = s[0].before[k] + Math.abs((long) n);
                s[0].at[k] = p.at;
                s[0].size[k] = p.size;
            }, x -> s[0].absent = x.i8() < 0);
            return s[0];
        }
    }

    /** Elements of a cluster one after another; {@code all} is how many the cluster has of them, or -1 when only the file knows. */
    private record Part(Cluster cluster, long from, long to, long all) {
        int size() {
            return Math.toIntExact(to - from);
        }
    }

    private static int total(List<Part> parts) {
        long n = 0;
        for (Part p : parts) {
            n += p.to - p.from;
        }
        if (n > Integer.MAX_VALUE - 8) {
            throw Spans.tooMany();
        }
        return (int) n;
    }

    /** Some elements of those of parts. */
    private static List<Part> cut(List<Part> parts, int from, int to) {
        final List<Part> out = new ArrayList<>();
        long at = 0;
        for (Part p : parts) {
            final long n = p.to - p.from;
            final long lo = Math.max(from - at, 0);
            final long hi = Math.min(to - at, n);
            if (lo < hi) {
                out.add(new Part(p.cluster, p.from + lo, p.from + hi, p.all));
            }
            at += n;
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Pages
    // ------------------------------------------------------------------------------------------------------------------

    /** Some elements of a page, and where they go. */
    private record Want(long at, int size, boolean checked, int elements, int skip, int take, int to) {
        int stored() {
            return size + (checked ? 8 : 0);
        }
    }

    private static final class Reader {
        final Trees.Raw file;
        final List<Field> fields = new ArrayList<>();
        final List<Col> columns = new ArrayList<>();
        final List<Group> groups = new ArrayList<>();
        final long hash;
        String text;
        String writer;
        final Trees.Classes classes;
        final long entries;

        Reader(Trees.Raw file, String name, byte[] anchor, Trees.Classes classes) throws IOException {
            this.file = file;
            this.classes = classes;
            final ByteBuffer b = ByteBuffer.wrap(anchor);
            if (anchor.length < 78 || b.getLong(70) != Xxh3.hash(anchor, 6, 64)) {
                throw damaged("the checksum of the first record of '" + name + "'");
            }
            if (b.getShort(6) != 1) {
                throw new IllegalArgumentException("'" + name + "' is of version " + b.getShort(6) + "." + b.getShort(8) + "." + b.getShort(10) + "." + b.getShort(12)
                    + " of the format, and those before 1 were not to last: write it again with ROOT 6.34 or later");
            }
            final long[] sum = new long[1];
            final List<int[]> aliases = new ArrayList<>();
            final Bytes.In h = envelope(file, new Place(b.getLong(14), Math.toIntExact(b.getLong(22)), b.getLong(30)), HEADER, sum);
            hash = sum[0];
            features(h);
            text(h);
            text = text(h);
            writer = text(h);
            schema(h, aliases);
            final Bytes.In f = envelope(file, new Place(b.getLong(38), Math.toIntExact(b.getLong(46)), b.getLong(54)), FOOTER, null);
            features(f);
            if (f.i8() != hash) {
                throw damaged("its clusters are those of other columns");
            }
            record(f, x -> schema(x, aliases));
            records(f, x -> groups.add(new Group(x)));
            for (Field x : fields) {
                if (!x.isTop()) {
                    fields.get(x.parent).of.add(x);
                }
            }
            for (Col c : columns) {
                fields.get(c.field).add(c);
            }
            for (int[] a : aliases) {
                fields.get(a[1]).add(columns.get(a[0]));
            }
            long n = 0;
            for (Group g : groups) {
                n = Math.max(n, g.first + g.span);
            }
            entries = n;
        }

        private void schema(Bytes.In in, List<int[]> aliases) {
            records(in, x -> fields.add(new Field(fields.size(), x)));
            records(in, x -> columns.add(new Col(columns.size(), x)));
            records(in, x -> aliases.add(new int[] {x.i4(), x.i4()}));
            records(in, x -> {
            });
        }

        /** The clusters some entries are in. */
        List<Part> entries(long from, long to) {
            final List<Part> out = new ArrayList<>();
            for (Group g : groups) {
                if (g.first < to && g.first + g.span > from) {
                    for (Cluster c : g.clusters(file, hash)) {
                        final long lo = Math.max(from, c.first);
                        final long hi = Math.min(to, c.first + c.entries);
                        if (lo < hi) {
                            out.add(new Part(c, lo - c.first, hi - c.first, c.entries));
                        }
                    }
                }
            }
            out.sort(java.util.Comparator.comparingLong(p -> p.cluster.first));
            if (total(out) != to - from) {
                throw damaged("entries " + from + " to " + to + " are not all in a cluster");
            }
            return out;
        }

        /** The columns a cluster has of a field, of those it may be written with. */
        private static List<Col> way(List<List<Col>> ways, Cluster c) {
            if (ways.size() > 1) {
                for (List<Col> w : ways) {
                    if (!w.isEmpty() && !c.of(w.get(0)).absent) {
                        return w;
                    }
                }
            }
            return ways.get(0);
        }

        /** The numbers of a column in some parts, one after another. */
        Column column(String path, List<List<Col>> ways, int k, List<Part> parts, DType type) {
            final List<Column> out = new ArrayList<>();
            for (int i = 0, j; i < parts.size(); i = j) {
                final Col c = way(ways, parts.get(i).cluster).get(k);
                for (j = i + 1; j < parts.size() && way(ways, parts.get(j).cluster).get(k) == c; j++) {
                    // the same column goes on
                }
                final List<Part> some = parts.subList(i, j);
                final byte[] b = bytes(path, c, some);
                out.add(Bytes.column(c.memory(), b, 0, b.length / c.width()).cast(type));
            }
            return out.isEmpty() ? Column.of(type, type.store(0)) : out.size() == 1 ? out.get(0) : Column.concat(type, out);
        }

        /** The unpacked elements of a column in some parts. */
        byte[] bytes(String path, Col c, List<Part> parts) {
            final int width = c.width();
            final byte[] out = new byte[Math.multiplyExact(total(parts), width)];
            final List<Want> wants = new ArrayList<>();
            int to = 0;
            for (Part p : parts) {
                final Stock s = p.cluster.of(c);
                // a column added while the file was being written has nothing for the entries before it: they are zeros
                final long missing = p.all < 0 ? 0 : Math.max(0, p.all - s.elements());
                final long lo = Math.max(0, p.from - missing);
                final long hi = p.to - missing;
                if (hi > s.elements()) {
                    throw damaged("a cluster has " + s.elements() + " elements of " + path + ", and " + hi + " are needed");
                }
                if (lo < hi) {
                    int k = Arrays.binarySearch(s.before, lo);
                    k = k < 0 ? -k - 2 : k;
                    while (s.before[k + 1] <= lo) {
                        k++;
                    }
                    int at = to + (int) Math.max(0, missing - p.from) * width;
                    for (long from = lo; from < hi; k++) {
                        final int take = (int) (Math.min(hi, s.before[k + 1]) - from);
                        if (take > 0) {
                            wants.add(new Want(s.at[k], s.size[k], s.checked[k], Math.toIntExact(s.before[k + 1] - s.before[k]), (int) (from - s.before[k]), take, at));
                            from += take;
                            at += take * width;
                        }
                    }
                }
                to += p.size() * width;
            }
            fetch(path, c, wants, out);
            return out;
        }

        private void fetch(String path, Col c, List<Want> wants, byte[] out) {
            final List<Want> in = new ArrayList<>(wants);
            in.sort(java.util.Comparator.comparingLong(Want::at));
            long read = 0;
            for (int i = 0, j; i < in.size(); i = j) {
                final long from = in.get(i).at;
                long to = from + in.get(i).stored();
                for (j = i + 1; j < in.size() && in.get(j).at - to <= GAP && in.get(j).at + in.get(j).stored() - from <= RUN; j++) {
                    to = Math.max(to, in.get(j).at + in.get(j).stored());
                }
                final byte[] b;
                try {
                    b = file.read(from, Math.toIntExact(to - from));
                } catch (IOException e) {
                    throw new UncheckedIOException("the pages of " + path + ": " + e.getMessage(), e);
                }
                read += b.length;
                final List<Want> some = in.subList(i, j);
                Par.loop(some.size(), 1, (lo, hi) -> {
                    for (int k = lo; k < hi; k++) {
                        final Want w = some.get(k);
                        try {
                            page(c, b, (int) (w.at - from), w, out);
                        } catch (IOException e) {
                            throw new UncheckedIOException("a page of " + path + ": " + e.getMessage(), e);
                        }
                    }
                });
            }
            if (read > 0) {
                Probe.read(path, read);
            }
        }

        private static void page(Col c, byte[] b, int at, Want w, byte[] out) throws IOException {
            if (w.checked && Bytes.long8(b, at + w.size) != Xxh3.hash(b, at, w.size)) {
                throw new IOException("its checksum is wrong, the data is damaged");
            }
            final int n = w.elements;
            final int whole = Math.toIntExact(((long) n * c.bits + 7) / 8);
            final byte[] d = w.size == whole ? b : Trees.unpacked(b, at, at + w.size, whole, w.at);
            final int o = w.size == whole ? at : 0;
            final int width = c.width();
            if (c.kind == 0) {
                System.arraycopy(Bytes.flags(d, o, w.skip, w.take), 0, out, w.to, w.take);
            } else if (c.kind == 0x1C || c.kind == 0x1D) {
                bits(c, d, o, w, out);
            } else if (!c.isSplit()) {
                System.arraycopy(d, o + w.skip * width, out, w.to, w.take * width);
            } else {
                final boolean sums = c.isIndex();
                // sums need all there is before
                final int skip = sums ? 0 : w.skip;
                final int take = sums ? w.skip + w.take : w.take;
                final byte[] to = sums && w.skip > 0 ? new byte[take * width] : out;
                final int into = to == out ? w.to : 0;
                for (int k = 0; k < width; k++) {
                    for (int i = 0, p = o + k * n + skip, q = into + k; i < take; i++, p++, q += width) {
                        to[q] = d[p];
                    }
                }
                if (sums) {
                    long sum = 0;
                    for (int i = 0, q = into; i < take; i++, q += width) {
                        sum += width == 4 ? Bytes.int4(to, q) : Bytes.long8(to, q);
                        put(to, q, width, sum);
                    }
                    if (to != out) {
                        System.arraycopy(to, w.skip * width, out, w.to, w.take * width);
                    }
                } else if (c.kind == 0x11 || c.kind == 0x13 || c.kind == 0x15) {
                    for (int i = 0, q = into; i < take; i++, q += width) {
                        final long v = width == 2 ? to[q] & 0xFF | (to[q + 1] & 0xFF) << 8 : width == 4 ? Bytes.int4(to, q) & 0xFFFFFFFFL : Bytes.long8(to, q);
                        put(to, q, width, v >>> 1 ^ -(v & 1));
                    }
                }
            }
        }

        private static void put(byte[] b, int at, int width, long v) {
            for (int k = 0; k < width; k++) {
                b[at + k] = (byte) (v >>> 8 * k);
            }
        }

        /** Floats of which only the first bits are kept, or that are steps between two limits. */
        private static void bits(Col c, byte[] d, int o, Want w, byte[] out) {
            final double scale = (c.most - c.least) / ((1L << c.bits) - 1);
            for (int i = 0; i < w.take; i++) {
                final long bit = (long) (w.skip + i) * c.bits;
                int p = o + (int) (bit >> 3);
                long v = 0;
                int got = -(int) (bit & 7);
                while (got < c.bits) {
                    final long x = d[p++] & 0xFF;
                    v |= got < 0 ? x >>> -got : x << got;
                    got += 8;
                }
                v &= (1L << c.bits) - 1;
                put(out, w.to + 4 * i, 4, c.kind == 0x1C ? v << 32 - c.bits : Float.floatToRawIntBits((float) (v * scale + c.least)));
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // From fields to arrays
    // ------------------------------------------------------------------------------------------------------------------

    /** What makes arrays of the elements a field has in parts of clusters. */
    private abstract static class Node {
        final Reader in;
        final String path;
        private Type type;

        Node(Reader in, String path) {
            this.in = in;
            this.path = path;
        }

        abstract Layout read(List<Part> parts);

        Type type() {
            if (type == null) {
                type = read(List.of()).type();
            }
            return type;
        }

        /** The same elements, read when they are needed and only those that are. */
        Layout later(List<Part> parts, int n) {
            return n == 0 ? Shapes.empty(type()) : new Layout.Later(type(), n, path, (from, to, wanted) -> read(cut(parts, from, to)));
        }
    }

    private static final Pattern NOISE = Pattern.compile("\\bstd::|\\bconst\\b|\\s+|_t\\b");

    private static DType memory(String cpp, Col c) {
        return switch (NOISE.matcher(cpp).replaceAll("")) {
            case "bool" -> DType.BOOL;
            case "char", "byte", "uint8", "unsignedchar" -> DType.UINT8;
            case "int8", "signedchar" -> DType.INT8;
            case "int16", "short" -> DType.INT16;
            case "uint16", "unsignedshort" -> DType.UINT16;
            case "int32", "int" -> DType.INT32;
            case "uint32", "unsignedint" -> DType.UINT32;
            case "int64", "long", "longlong", "Long64" -> DType.INT64;
            case "uint64", "unsignedlong", "unsignedlonglong", "ULong64" -> DType.UINT64;
            case "float" -> DType.FLOAT32;
            case "double", "Double32" -> DType.FLOAT64;
            default -> c.memory();
        };
    }

    private static Node node(Reader in, Field f, String over) {
        final String path = over.isEmpty() ? f.name : f.name.matches("_\\d+") && !f.isTop() ? over : over + "." + f.name;
        final int columns = f.ways.isEmpty() ? 0 : f.ways.get(0).size();
        return switch (f.role) {
            case 0 -> {
                if ((f.flags & 1) != 0) {
                    // an array, or bits that have no field of their own
                    final Node of = f.of.isEmpty() ? numbers(in, f, path, DType.BOOL) : node(in, f.of.get(0), path);
                    yield new Fixed(in, path, of, Math.toIntExact(f.repeat));
                }
                if (f.type.contains("RNTupleCardinality<") && columns > 0) {
                    yield new Count(in, path, f.ways, f.type.contains("32") ? DType.UINT32 : DType.UINT64);
                }
                if (columns == 2) {
                    yield new Words(in, path, f.ways, false);
                }
                if (columns == 1) {
                    yield numbers(in, f, path, memory(f.type, f.ways.get(0).get(0)));
                }
                if (f.of.size() == 1) {
                    // an enumeration, or something whose name alone is other
                    yield node(in, f.of.get(0), path);
                }
                throw new Trees.Unread("a field of type " + f.type + ", which has no column");
            }
            case 1 -> {
                if (columns < 1 || f.of.size() != 1) {
                    throw new Trees.Unread("a collection of " + f.of.size() + " fields");
                }
                final Field c = f.of.get(0);
                final String t = NOISE.matcher(f.type).replaceAll("");
                if (t.startsWith("optional<") || t.startsWith("unique_ptr<")) {
                    yield new Maybe(in, path, f.ways, node(in, c, path));
                }
                if (NOISE.matcher(c.type).replaceAll("").equals("byte") && c.of.isEmpty() && c.ways.size() == f.ways.size() && c.ways.get(0).size() == 1) {
                    final List<List<Col>> both = new ArrayList<>();
                    for (int k = 0; k < f.ways.size(); k++) {
                        both.add(List.of(f.ways.get(k).get(0), c.ways.get(k).get(0)));
                    }
                    yield new Words(in, path, both, true);
                }
                final boolean map = t.startsWith("map<") || t.startsWith("multimap<") || t.startsWith("unordered_map<") || t.startsWith("unordered_multimap<");
                yield new Many(in, path, f.ways, map && c.of.size() == 2 ? new Row(in, path, null, List.of("key", "value"), nodes(in, c, path)) : node(in, c, path));
            }
            case 2 -> {
                final List<String> names = new ArrayList<>();
                final List<Node> of = new ArrayList<>();
                members(in, f, path, names, of);
                boolean tuple = !names.isEmpty();
                for (int i = 0; i < names.size(); i++) {
                    tuple &= names.get(i).equals("_" + i);
                }
                final String t = NOISE.matcher(f.type).replaceAll("");
                yield new Row(in, path, tuple || t.isEmpty() || t.startsWith("pair<") || t.startsWith("tuple<") ? null : f.type, tuple ? null : names, of);
            }
            case 3 -> {
                if (columns != 1 || f.of.isEmpty()) {
                    throw new Trees.Unread("a choice between " + f.of.size() + " types");
                }
                yield new Choice(in, path, f.ways, nodes(in, f, path));
            }
            case 4 -> {
                if (columns != 2) {
                    throw new Trees.Unread("objects without their columns");
                }
                yield new Whole(in, path, f.ways, in.classes.of(f.type));
            }
            default -> throw new Trees.Unread("a field of role " + f.role + ", which only later versions know");
        };
    }

    private static List<Node> nodes(Reader in, Field f, String path) {
        final List<Node> out = new ArrayList<>();
        for (Field c : f.of) {
            out.add(node(in, c, path));
        }
        return out;
    }

    /** The fields of a class; what comes from those it is based on is its own. */
    private static void members(Reader in, Field f, String path, List<String> names, List<Node> of) {
        for (Field c : f.of) {
            if (c.name.startsWith(":_")) {
                if (!c.type.equals("TObject") && c.role == 2) {
                    members(in, c, path, names, of);
                }
            } else if (!names.contains(c.name)) {
                names.add(c.name);
                of.add(node(in, c, path));
            }
        }
    }

    private static Node numbers(Reader in, Field f, String path, DType type) {
        if (f.ways.isEmpty()) {
            throw new Trees.Unread("a field of type " + f.type + ", which has no column");
        }
        return new Node(in, path) {
            @Override
            Layout read(List<Part> parts) {
                return new Layout.Numbers(in.column(path, f.ways, 0, parts, type));
            }
        };
    }

    /** Elements in lists: where these end in the elements of a cluster is a column. */
    private abstract static class Listed extends Node {
        final List<List<Col>> ways;

        Listed(Reader in, String path, List<List<Col>> ways) {
            super(in, path);
            this.ways = ways;
        }

        /** The places of the lists among all their elements; which these are in each cluster is added to a list. */
        int[] places(List<Part> parts, List<Part> inside) {
            final List<Part> before = new ArrayList<>();
            for (Part p : parts) {
                // a list starts where the one before ends
                before.add(p.from == 0 ? p : new Part(p.cluster, p.from - 1, p.to, p.all));
            }
            final long[] ends = in.column(path, ways, 0, before, DType.INT64).longs();
            final int[] out = new int[total(parts) + 1];
            int k = 0;
            int n = 0;
            for (Part p : parts) {
                final long first = p.from == 0 ? 0 : ends[k++];
                long last = first;
                for (long i = p.from; i < p.to; i++, k++, n++) {
                    final long size = ends[k] - last;
                    if (size < 0) {
                        throw damaged("a list of " + path + " ends before it starts");
                    }
                    if (out[n] + size > Integer.MAX_VALUE - 8) {
                        throw Spans.tooMany();
                    }
                    out[n + 1] = out[n] + (int) size;
                    last = ends[k];
                }
                if (last > first) {
                    inside.add(new Part(p.cluster, first, last, -1));
                }
            }
            return out;
        }
    }

    private static final class Many extends Listed {
        private final Node of;

        Many(Reader in, String path, List<List<Col>> ways, Node of) {
            super(in, path, ways);
            this.of = of;
        }

        @Override
        Layout read(List<Part> parts) {
            final List<Part> inside = new ArrayList<>();
            final int[] at = places(parts, inside);
            return new Layout.Lists(Spans.offsets(at), of.later(inside, at[at.length - 1]));
        }
    }

    private static final class Words extends Listed {
        private final boolean raw;

        Words(Reader in, String path, List<List<Col>> ways, boolean raw) {
            super(in, path, ways);
            this.raw = raw;
        }

        @Override
        Layout read(List<Part> parts) {
            final List<Part> inside = new ArrayList<>();
            final int[] at = places(parts, inside);
            return new Layout.Text(Spans.offsets(at), in.column(path, ways, 1, inside, DType.UINT8), raw, Meta.NONE);
        }
    }

    /** One element or none: a list of at most one. */
    private static final class Maybe extends Listed {
        private final Node of;

        Maybe(Reader in, String path, List<List<Col>> ways, Node of) {
            super(in, path, ways);
            this.of = of;
        }

        @Override
        Layout read(List<Part> parts) {
            final List<Part> inside = new ArrayList<>();
            final int[] at = places(parts, inside);
            return Layout.options(Index.fill(at.length - 1, i -> at[i + 1] > at[i] ? at[i] : Index.NOWHERE), of.later(inside, at[at.length - 1]));
        }
    }

    /** How many elements the lists of another field have. */
    private static final class Count extends Listed {
        private final DType type;

        Count(Reader in, String path, List<List<Col>> ways, DType type) {
            super(in, path, ways);
            this.type = type;
        }

        @Override
        Layout read(List<Part> parts) {
            final int[] at = places(parts, new ArrayList<>());
            final int[] n = new int[at.length - 1];
            for (int i = 0; i < n.length; i++) {
                n[i] = at[i + 1] - at[i];
            }
            return new Layout.Numbers(Column.of(DType.INT32, n).cast(type));
        }
    }

    private static final class Fixed extends Node {
        private final Node of;
        private final int size;

        Fixed(Reader in, String path, Node of, int size) {
            super(in, path);
            this.of = of;
            this.size = size;
        }

        @Override
        Layout read(List<Part> parts) {
            final List<Part> inside = new ArrayList<>();
            for (Part p : parts) {
                inside.add(new Part(p.cluster, p.from * size, p.to * size, p.all < 0 ? -1 : p.all * size));
            }
            final int n = total(parts);
            return new Layout.Lists(Spans.regular(n, size), size == 0 ? Shapes.empty(of.type()) : of.read(inside));
        }
    }

    private static final class Row extends Node {
        private final String kind;
        private final List<String> names;
        private final List<Node> of;

        Row(Reader in, String path, String kind, List<String> names, List<Node> of) {
            super(in, path);
            this.kind = kind;
            this.names = names;
            this.of = of;
        }

        @Override
        Layout read(List<Part> parts) {
            final int n = total(parts);
            final List<Layout> c = new ArrayList<>();
            final Map<String, Layout> all = new LinkedHashMap<>();
            for (int i = 0; i < of.size(); i++) {
                final Layout x = of.get(i).later(parts, n);
                c.add(x);
                if (names != null) {
                    all.put(names.get(i), x);
                }
            }
            return names == null ? new Layout.Fields(null, c, n, Meta.NONE) : Trees.record(kind, all, n);
        }
    }

    /** One of several types, which one is said with its place among those of that type. */
    private static final class Choice extends Node {
        private final List<List<Col>> ways;
        private final List<Node> of;

        Choice(Reader in, String path, List<List<Col>> ways, List<Node> of) {
            super(in, path);
            this.ways = ways;
            this.of = of;
        }

        @Override
        Layout read(List<Part> parts) {
            final int n = total(parts);
            final byte[] tags = new byte[n];
            final int[] at = new int[n];
            final int[] valid = new int[n];
            final List<List<Part>> inside = new ArrayList<>();
            final int[] had = new int[of.size()];
            of.forEach(x -> inside.add(new ArrayList<>()));
            int k = 0;
            for (Part p : parts) {
                final byte[] b = in.bytes(path, Reader.way(ways, p.cluster).get(0), List.of(p));
                final long[] lo = new long[of.size()];
                final long[] hi = new long[of.size()];
                Arrays.fill(lo, Long.MAX_VALUE);
                for (int i = 0; i < p.size(); i++) {
                    final int t = Bytes.int4(b, 12 * i + 8) - 1;
                    if (t >= of.size()) {
                        throw damaged("a value of " + path + " is of type " + t + " of " + of.size());
                    }
                    if (t >= 0) {
                        final long w = Bytes.long8(b, 12 * i);
                        lo[t] = Math.min(lo[t], w);
                        hi[t] = Math.max(hi[t], w + 1);
                    }
                }
                for (int i = 0; i < p.size(); i++, k++) {
                    final int t = Bytes.int4(b, 12 * i + 8) - 1;
                    valid[k] = t < 0 ? Index.NOWHERE : k;
                    if (t >= 0) {
                        tags[k] = (byte) t;
                        at[k] = had[t] + Math.toIntExact(Bytes.long8(b, 12 * i) - lo[t]);
                    }
                }
                for (int t = 0; t < of.size(); t++) {
                    if (hi[t] > 0) {
                        inside.get(t).add(new Part(p.cluster, lo[t], hi[t], -1));
                        had[t] = Math.toIntExact(had[t] + hi[t] - lo[t]);
                    }
                }
            }
            final List<Layout> c = new ArrayList<>();
            for (int t = 0; t < of.size(); t++) {
                c.add(of.get(t).later(inside.get(t), had[t]));
            }
            final Index there = Index.of(valid);
            if (!there.isTotal()) {
                // only what is there has a type
                final Index some = there.present();
                final byte[] g = new byte[some.length];
                for (int i = 0; i < g.length; i++) {
                    g[i] = tags[some.at(i)];
                }
                return Layout.options(there.ranks(), Layout.variants(g, Index.of(at).take(some), c, Meta.NONE));
            }
            return Layout.options(there, Layout.variants(tags, Index.of(at), c, Meta.NONE));
        }
    }

    /** Objects written as ROOT streams them, each as some bytes. */
    private static final class Whole extends Listed {
        private final Trees.Item item;

        Whole(Reader in, String path, List<List<Col>> ways, Trees.Item item) {
            super(in, path, ways);
            this.item = item;
        }

        @Override
        Layout read(List<Part> parts) {
            final List<Part> inside = new ArrayList<>();
            final int[] at = places(parts, inside);
            final byte[] b = (byte[]) in.column(path, ways, 1, inside, DType.UINT8).cells();
            synchronized (item) {
                for (int i = 0; i + 1 < at.length; i++) {
                    item.read(new RBuffer(Arrays.copyOfRange(b, at[i], at[i + 1]), 0), 1);
                }
                return item.take();
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The file
    // ------------------------------------------------------------------------------------------------------------------

    /** Those of a file, in its first folder. */
    static List<String> names(RootIO io) throws IOException {
        final List<String> out = new ArrayList<>();
        for (RootKey k : io.keys()) {
            if (k.className.equals(ANCHOR) && !out.contains(k.name)) {
                out.add(k.name);
            }
        }
        return out;
    }

    static boolean is(RootKey k) {
        return k != null && k.className.equals(ANCHOR);
    }

    private static Reader open(RootIO io, Trees.Raw file, String name) throws IOException {
        return new Reader(file, name, io.file().payload(io.key(name)), new Trees.Classes(io.streamers(), io.reader()));
    }

    /** What is written after the text of the file about types the format does not have. */
    static final String NOTE = Stored.META + " ";

    static Sheaf read(RootIO io, Trees.Raw file, String name) throws IOException {
        final Reader r = open(io, file, name);
        final int n = Math.toIntExact(r.entries);
        final List<String> names = new ArrayList<>();
        final List<Layout> columns = new ArrayList<>();
        final Map<String, String> skipped = new LinkedHashMap<>();
        final Map<String, Object> texts = new LinkedHashMap<>();
        for (Field f : r.fields) {
            if (f.isTop()) {
                try {
                    final Node x = node(r, f, "");
                    columns.add(new Layout.Later(x.type(), n, f.name, (from, to, wanted) -> x.read(r.entries(from, to))));
                    names.add(f.name);
                    if (!f.text.isEmpty()) {
                        texts.put(f.name, f.text);
                    }
                } catch (Trees.Unread e) {
                    skipped.put(f.name, e.getMessage());
                }
            }
        }
        final int note = r.text.startsWith(NOTE) ? 0 : r.text.indexOf("\n" + NOTE);
        Sheaf x = Sheaf.of(new Layout.Fields(names, columns, n, Meta.NONE));
        if (note >= 0) {
            x = NtupleOut.restored(names, columns, n, r.text.substring(r.text.indexOf(NOTE, note) + NOTE.length()));
        }
        final Map<String, Object> notes = new LinkedHashMap<>(x.notes());
        final String said = note < 0 ? r.text : r.text.substring(0, note);
        if (!said.isEmpty()) {
            notes.put("@text", said);
        }
        if (!texts.isEmpty()) {
            notes.put("@fields", texts);
        }
        if (!skipped.isEmpty()) {
            notes.put("@skipped", skipped);
        }
        return notes.isEmpty() ? x : x.noting(notes);
    }

    /** What is in one, without reading it. */
    static Map<String, Object> describe(RootIO io, Trees.Raw file, String name) throws IOException {
        final Reader r = open(io, file, name);
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("entries", r.entries);
        out.put("written by", r.writer);
        final int note = r.text.startsWith(NOTE) ? 0 : r.text.indexOf("\n" + NOTE);
        if (!r.text.isEmpty() && note != 0) {
            out.put("text", note < 0 ? r.text : r.text.substring(0, note));
        }
        final long[] bytes = new long[r.columns.size()];
        final long[] elements = new long[bytes.length];
        int clusters = 0;
        long pages = 0;
        for (Group g : r.groups) {
            for (Cluster c : g.clusters(r.file, r.hash)) {
                clusters++;
                for (int k = 0; k < c.columns.length; k++) {
                    pages += c.columns[k].at.length;
                    elements[k] += c.columns[k].elements();
                    for (int s : c.columns[k].size) {
                        bytes[k] += s;
                    }
                }
            }
        }
        out.put("clusters", clusters);
        out.put("pages", pages);
        final Map<String, Object> fields = new LinkedHashMap<>();
        for (Field f : r.fields) {
            final StringBuilder path = new StringBuilder(f.name);
            for (Field p = f; !p.isTop(); p = r.fields.get(p.parent)) {
                path.insert(0, r.fields.get(p.parent).name + ".");
            }
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", f.type.isEmpty() ? List.of("leaf", "collection", "record", "choice", "object").get(Math.min(4, f.role)) : f.type);
            final List<String> how = new ArrayList<>();
            long size = 0;
            for (List<Col> w : f.ways) {
                for (Col c : w) {
                    how.add(KINDS[c.kind]);
                    size += f.source < 0 ? bytes[c.id] : 0;
                }
            }
            if (!how.isEmpty()) {
                m.put("columns", how);
                m.put("bytes", size);
                m.put("elements", elements[f.ways.get(0).get(0).id]);
            }
            if (!f.text.isEmpty()) {
                m.put("text", f.text);
            }
            fields.put(path.toString(), m);
        }
        out.put("fields", fields);
        return out;
    }

    static Trees.Raw raw(RootFile f) {
        return (at, size) -> {
            synchronized (f) {
                return f.rawAt(at, size);
            }
        };
    }
}
