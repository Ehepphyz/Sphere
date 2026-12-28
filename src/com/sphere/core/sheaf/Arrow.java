package com.sphere.core.sheaf;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Arrow streams, and Arrow files, which Feather files are. The headers alone are read when one is opened: the buffers of a
 * column are read, and decompressed, when the column is used.
 */
final class Arrow {

    private static final String MAGIC = "ARROW1";

    private Arrow() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Types
    // ------------------------------------------------------------------------------------------------------------------

    private static final String[] UNITS = {"s", "ms", "us", "ns"};

    /** A field of a schema, with what a reader needs of it. */
    record Field(String name, boolean nullable, int kind, Flat.Table type, List<Field> children, long dictionary, Flat.Table index,
        Map<String, String> meta) {

        static Field of(Flat.Table t) {
            final List<Field> children = new ArrayList<>();
            for (int i = 0; i < t.count(5); i++) {
                children.add(of(t.element(5, i)));
            }
            final Flat.Table d = t.table(4);
            return new Field(t.text(0) == null ? "" : t.text(0), t.flag(1), t.u1(2, 0), t.table(3), children, d == null ? -1 : d.i8(0, 0),
                d == null ? null : d.table(1), t.pairs(6));
        }

        /** What is said of it, from here or from others who keep such things under names of their own. */
        Map<?, ?> said() {
            for (String k : new String[] {Stored.META, "ARROW:extension:metadata"}) {
                final String s = meta.get(k);
                if (s != null && s.startsWith("{")) {
                    try {
                        return (Map<?, ?>) Json.parse(s);
                    } catch (IllegalArgumentException e) {
                        // not for us
                    }
                }
            }
            return Map.of();
        }

        Meta parameters() {
            return said().get(meta.containsKey(Stored.META) ? "parameters" : "node_parameters") instanceof Map<?, ?> m ? Stored.meta(m) : Meta.NONE;
        }

        /** What is said of the values that may be missing rather than of the values. */
        Meta outer() {
            return said().get("mask_parameters") instanceof Map<?, ?> m ? Stored.meta(m) : Meta.NONE;
        }

        /** The unit of a date or a duration. */
        String unit() {
            return UNITS[type.i2(0, kind == 10 ? 0 : 1)];
        }

        boolean isTuple() {
            return Boolean.TRUE.equals(said().get("tuple")) || Boolean.TRUE.equals(said().get("record_is_tuple"));
        }

        List<String> names() {
            return isTuple() ? null : children.stream().map(Field::name).toList();
        }
    }

    /** The type of the elements, without what nullable adds. */
    private static Type inner(Field f) {
        final Meta m = f.parameters();
        final Flat.Table t = f.type;
        return switch (f.kind) {
            case 1 -> new Type.Unknown(m);
            case 2, 3, 6, 7, 8, 9, 10, 18 -> new Type.Num(number(f), m);
            case 11 -> t.i2(0, 0) == 0 ? new Type.Num(DType.timedelta("M"), m) : t.i2(0, 0) == 1
                ? new Type.Rec(List.of("days", "milliseconds"), List.of(Type.num(DType.INT32), Type.num(DType.INT32)), m)
                : new Type.Rec(List.of("months", "days", "nanoseconds"), List.of(Type.num(DType.INT32), Type.num(DType.INT32), Type.num(DType.INT64)), m);
            case 4, 15, 19, 23 -> new Type.Str(true, m);
            case 5, 20, 24 -> new Type.Str(false, m);
            case 12, 17, 21, 25, 26 -> new Type.ListOf(Type.VAR, type(f.children.get(0)), m);
            case 16 -> new Type.ListOf(t.i4(0, 0), type(f.children.get(0)), m);
            case 13 -> new Type.Rec(f.names(), f.children.stream().map(Arrow::type).toList(), m);
            case 14 -> Type.union(f.children.stream().map(Arrow::type).toList(), m);
            case 22 -> inner(f.children.get(1));
            default -> throw new IllegalArgumentException("column '" + f.name + "' is of an Arrow type (" + f.kind + ") that is not read here");
        };
    }

    static Type type(Field f) {
        Type t = inner(f);
        if (f.dictionary >= 0) {
            t = new Type.Cat(t, Meta.NONE);
        }
        final boolean may = f.nullable || f.kind == 1 || f.kind == 22 && f.children.get(1).nullable;
        return may && !(t instanceof Type.Opt) ? new Type.Opt(t, f.outer()) : t;
    }

    private static DType number(Field f) {
        final Flat.Table t = f.type;
        return switch (f.kind) {
            case 2 -> DType.of((t.flag(1) ? "int" : "uint") + t.i4(0, 0));
            case 3 -> switch (t.i2(0, 0)) {
                case 0 -> DType.FLOAT16;
                case 1 -> DType.FLOAT32;
                default -> DType.FLOAT64;
            };
            case 6 -> DType.BOOL;
            case 7 -> DType.FLOAT64;
            case 8 -> DType.datetime(t.i2(0, 1) == 0 ? "D" : "ms");
            case 10 -> DType.datetime(f.unit());
            default -> DType.timedelta(f.unit());
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    /** A batch of rows: its header, and where its body starts. */
    private record Batch(Flat.Table head, long body, boolean old) {
        int rows() {
            return Math.toIntExact(head.i8(0, 0));
        }

        /** Moves over the nodes, the buffers and the numbers of more buffers of a field. */
        void skip(Field f, int[] at) {
            at[0]++;
            if (f.dictionary >= 0) {
                at[1] += 2;
                return;
            }
            at[1] += switch (f.kind) {
                case 1, 22 -> 0;
                case 13, 16 -> 1;
                case 14 -> (old ? 1 : 0) + (f.type.i2(0, 0) == 1 ? 2 : 1);
                case 4, 5, 19, 20, 25, 26 -> 3;
                case 23, 24 -> 2 + more(at[2]++);
                default -> 2;
            };
            f.children.forEach(c -> skip(c, at));
        }

        private int more(int k) {
            return Math.toIntExact(Bytes.long8(head.b(), head.vector(4) + 8 * k));
        }

        /** Where the parts of a column start. */
        int[] start(List<Field> fields, Field f) {
            final int[] at = new int[3];
            for (Field g : fields) {
                if (g == f) {
                    break;
                }
                skip(g, at);
            }
            return at;
        }
    }

    /** What a stream or a file has: its schema, its batches and its dictionaries. */
    private static final class Content {
        final Bytes.Source from;
        final List<Field> fields = new ArrayList<>();
        final List<Batch> batches = new ArrayList<>();
        final Map<Long, List<Batch>> dictionaries = new HashMap<>();
        final Map<Long, Layout> read = new HashMap<>();
        Map<String, String> meta = Map.of();

        Content(Bytes.Source from) {
            this.from = from;
        }

        void schema(Flat.Table s) {
            if (s.i2(0, 0) != 0) {
                throw new IllegalArgumentException(from.name + " has its high bytes first, which is not read here");
            }
            for (int i = 0; i < s.count(1); i++) {
                fields.add(Field.of(s.element(1, i)));
            }
            meta = s.pairs(2);
        }

        /** Takes in one message; where the next one starts, -1 at the end. */
        long message(long at) {
            if (at + 4 > from.size) {
                return -1;
            }
            int size = Bytes.int4(from.read(at, 4), 0);
            long start = at + 4;
            if (size == -1) {
                size = Bytes.int4(from.read(start, 4), 0);
                start += 4;
            }
            if (size == 0) {
                return -1;
            }
            final Flat.Table m = Flat.Table.root(from.read(start, size), 0);
            final long body = start + size;
            final Flat.Table head = m.table(2);
            final boolean old = m.i2(0, 0) < 4;
            switch (m.u1(1, 0)) {
                case 1 -> schema(head);
                case 2 -> {
                    final List<Batch> of = dictionaries.computeIfAbsent(head.i8(0, 0), k -> new ArrayList<>());
                    if (!head.flag(2)) {
                        of.clear();
                    }
                    of.add(new Batch(head.table(1), body, old));
                }
                case 3 -> batches.add(new Batch(head, body, old));
                default -> throw new IllegalArgumentException(from.name + " has a message of kind " + m.u1(1, 0) + ", which is not read here");
            }
            return body + m.i8(3, 0);
        }
    }

    private static Content open(Bytes.Source s) {
        final Content c = new Content(s);
        if (s.startsWith("FEA1")) {
            throw new IllegalArgumentException(s.name + " is a Feather file of the first version, which nothing writes any more");
        }
        if (!s.startsWith(MAGIC)) {
            for (long at = 0; at >= 0;) {
                at = c.message(at);
            }
            return c;
        }
        final byte[] tail = s.read(s.size - 10, 10);
        if (!new String(tail, 4, 6, java.nio.charset.StandardCharsets.ISO_8859_1).equals(MAGIC)) {
            throw new IllegalArgumentException(s.name + " is not complete: its end is missing");
        }
        final int size = Bytes.int4(tail, 0);
        final Flat.Table foot = Flat.Table.root(s.read(s.size - 10 - size, size), 0);
        c.schema(foot.table(1));
        for (int slot : new int[] {2, 3}) {
            for (int i = 0; i < foot.count(slot); i++) {
                c.message(Bytes.long8(foot.b(), foot.vector(slot) + 24 * i));
            }
        }
        return c;
    }

    static Sheaf read(Bytes.Source s) {
        final Content c = open(s);
        final int[] rows = Stored.starts(c.batches.stream().mapToInt(Batch::rows).toArray());
        final List<String> names = new ArrayList<>();
        final List<Layout> contents = new ArrayList<>();
        for (Field f : c.fields) {
            names.add(f.name);
            contents.add(Stored.pieces(type(f), rows, f.name, (k, wanted) -> {
                final Batch b = c.batches.get(k);
                final int[] at = b.start(c.fields, f);
                final Reader r = new Reader(c, b, at);
                final Layout x = r.field(f);
                Probe.read(f.name, r.bytes);
                return x;
            }));
        }
        return Stored.sheaf(names, contents, rows[rows.length - 1], c.meta);
    }

    /** The fields of a schema message, as Parquet files keep one; null when it is not one. */
    static List<Field> fields(byte[] message) {
        final Content c = new Content(Bytes.Source.of(message));
        try {
            c.message(0);
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            return null;
        }
        return c.fields;
    }

    /** The type of the array a stream or a file holds, or only the schema of one. */
    static Type schema(Bytes.Source s) {
        final Content c = open(s);
        final List<Layout> none = new ArrayList<>();
        c.fields.forEach(f -> none.add(Shapes.empty(type(f))));
        return Stored.sheaf(c.fields.stream().map(Field::name).toList(), none, 0, c.meta).type();
    }

    /** Reads the fields of a batch, one node and some buffers after another. */
    private static final class Reader {
        private final Content in;
        private final Batch batch;
        private int node;
        private int buffer;
        private int more;
        long bytes;

        Reader(Content in, Batch batch, int[] at) {
            this.in = in;
            this.batch = batch;
            this.node = at[0];
            this.buffer = at[1];
            this.more = at[2];
        }

        private byte[] next() {
            final Flat.Table h = batch.head;
            final int p = h.vector(2) + 16 * buffer++;
            final long offset = Bytes.long8(h.b(), p);
            final int size = Math.toIntExact(Bytes.long8(h.b(), p + 8));
            if (size == 0) {
                return new byte[0];
            }
            final byte[] b = in.from.read(batch.body + offset, size);
            bytes += size;
            final Flat.Table codec = h.table(3);
            if (codec == null) {
                return b;
            }
            final long whole = Bytes.long8(b, 0);
            return whole < 0 ? Arrays.copyOfRange(b, 8, size) : Codec.decode(codec.u1(0, 0) == 0 ? "lz4" : "zstd", b, 8, size - 8, Math.toIntExact(whole));
        }

        Layout field(Field f) {
            final Flat.Table h = batch.head;
            final int p = h.vector(1) + 16 * node++;
            final int n = Math.toIntExact(Bytes.long8(h.b(), p));
            final long nulls = Bytes.long8(h.b(), p + 8);
            if (f.kind == 1) {
                return Layout.options(Index.constant(Index.NOWHERE, n), new Layout.Nothing(f.parameters()));
            }
            byte[] valid = f.kind == 14 && !batch.old || f.kind == 22 ? new byte[0] : next();
            if (nulls == 0) {
                valid = new byte[0];
            }
            Layout x = f.dictionary >= 0 ? coded(f, n) : content(f, n, valid);
            if (x instanceof Layout.Options) {
                return x;
            }
            if (f.nullable || nulls > 0) {
                x = Layout.options(valid.length == 0 ? Index.identity(n) : Index.masked(Bits.of(valid, n, true, true), 0, n), x, f.outer());
            }
            return x;
        }

        private Layout coded(Field f, int n) {
            final DType t = f.index == null ? DType.INT32 : DType.of((f.index.flag(1) ? "int" : "uint") + f.index.i4(0, 0));
            final int[] codes = Bytes.places(next(), 0, n, t.bytes(), t.isUnsigned());
            Layout words;
            synchronized (in) {
                words = in.read.get(f.dictionary);
                if (words == null) {
                    final Field plain = new Field(f.name, false, f.kind, f.type, f.children, -1, null, f.meta);
                    final List<Layout> parts = new ArrayList<>();
                    for (Batch b : in.dictionaries.getOrDefault(f.dictionary, List.of())) {
                        parts.add(new Reader(in, b, new int[3]).field(plain));
                    }
                    words = Stored.joined(parts, inner(plain));
                    in.read.put(f.dictionary, words);
                }
            }
            for (int i = 0; i < n; i++) {
                // what is missing may have any code
                codes[i] = codes[i] < 0 || codes[i] >= words.length ? 0 : codes[i];
            }
            if (words.length == 0) {
                return n == 0 ? new Layout.Coded(Index.identity(0), words, Meta.NONE) : Layout.options(Index.constant(Index.NOWHERE, n), words);
            }
            return new Layout.Coded(Index.of(codes), words, Meta.NONE);
        }

        private Spans offsets(int n, boolean large) {
            final byte[] b = next();
            return n == 0 || b.length == 0 ? Spans.offsets(new int[n + 1]) : Spans.offsets(Bytes.places(b, 0, n + 1, large ? 8 : 4, false));
        }

        private Layout content(Field f, int n, byte[] valid) {
            final Meta m = f.parameters();
            switch (f.kind) {
                case 2, 3, 6, 7, 8, 9, 10, 18 -> {
                    return new Layout.Numbers(numbers(f, n), m);
                }
                case 11 -> {
                    final byte[] b = next();
                    final int unit = f.type.i2(0, 0);
                    if (unit == 0) {
                        return new Layout.Numbers(Bytes.column(DType.INT32, b, 0, n).cast(DType.INT64).cast(DType.timedelta("M")), m);
                    }
                    final int size = unit == 1 ? 8 : 16;
                    final int[] days = new int[n];
                    final int[] first = new int[n];
                    final long[] ns = new long[n];
                    for (int i = 0; i < n; i++) {
                        first[i] = Bytes.int4(b, i * size);
                        days[i] = Bytes.int4(b, i * size + 4);
                        ns[i] = unit == 1 ? 0 : Bytes.long8(b, i * size + 8);
                    }
                    final List<Layout> c = new ArrayList<>(List.of(new Layout.Numbers(Column.of(DType.INT32, first)), new Layout.Numbers(Column.of(DType.INT32, days))));
                    if (unit != 1) {
                        c.add(new Layout.Numbers(Column.of(ns)));
                    }
                    return new Layout.Fields(unit == 1 ? List.of("days", "milliseconds") : List.of("months", "days", "nanoseconds"), c, n, m);
                }
                case 4, 5, 19, 20 -> {
                    final Spans s = offsets(n, f.kind >= 19);
                    return new Layout.Text(s, Column.of(DType.UINT8, next()), f.kind == 4 || f.kind == 19, m);
                }
                case 15 -> {
                    return new Layout.Text(Spans.regular(n, f.type.i4(0, 0)), Column.of(DType.UINT8, next()), true, m);
                }
                case 23, 24 -> {
                    // short strings are in the views themselves, long ones in other buffers: all of them end to end
                    final byte[] views = next();
                    final int k = batch.more(more++);
                    final List<Column> all = new ArrayList<>(List.of(Column.of(DType.UINT8, views)));
                    final int[] start = new int[k];
                    int size = views.length;
                    for (int i = 0; i < k; i++) {
                        final byte[] b = next();
                        start[i] = size;
                        size = Math.addExact(size, b.length);
                        all.add(Column.of(DType.UINT8, b));
                    }
                    final int[] lo = new int[n];
                    final int[] hi = new int[n];
                    for (int i = 0; i < n; i++) {
                        final int many = Bytes.int4(views, 16 * i);
                        final boolean there = valid.length == 0 || (valid[i >> 3] >> (i & 7) & 1) != 0;
                        lo[i] = !there ? 0 : many <= 12 ? 16 * i + 4 : start[Bytes.int4(views, 16 * i + 8)] + Bytes.int4(views, 16 * i + 12);
                        hi[i] = there ? lo[i] + many : 0;
                    }
                    return new Layout.Text(Spans.ranges(lo, hi), all.size() == 1 ? all.get(0) : Column.concat(DType.UINT8, all), f.kind == 23, m);
                }
                case 12, 17, 21 -> {
                    final Spans s = offsets(n, f.kind == 21);
                    return new Layout.Lists(s, field(f.children.get(0)), m);
                }
                case 25, 26 -> {
                    final int width = f.kind == 25 ? 4 : 8;
                    final int[] lo = Bytes.places(next(), 0, n, width, false);
                    final int[] hi = Bytes.places(next(), 0, n, width, false);
                    for (int i = 0; i < n; i++) {
                        hi[i] += lo[i];
                    }
                    return new Layout.Lists(Spans.ranges(lo, hi), field(f.children.get(0)), m);
                }
                case 16 -> {
                    return new Layout.Lists(Spans.regular(n, f.type.i4(0, 0)), field(f.children.get(0)), m);
                }
                case 13 -> {
                    final List<Layout> c = new ArrayList<>();
                    for (Field k : f.children) {
                        c.add(field(k));
                    }
                    return new Layout.Fields(f.names(), c, n, m);
                }
                case 14 -> {
                    final byte[] ids = next();
                    final boolean dense = f.type.i2(0, 0) == 1;
                    final Index at = dense ? Index.of(Bytes.places(next(), 0, n, 4, false)) : Index.identity(n);
                    final int[] place = new int[128];
                    for (int i = 0; i < f.children.size(); i++) {
                        place[f.type.count(1) > i ? Bytes.int4(f.type.b(), f.type.vector(1) + 4 * i) : i] = i;
                    }
                    final byte[] tags = new byte[n];
                    for (int i = 0; i < n; i++) {
                        tags[i] = (byte) place[ids[i]];
                    }
                    final List<Layout> c = new ArrayList<>();
                    for (Field k : f.children) {
                        c.add(field(k));
                    }
                    return Layout.variants(tags, at, c, m);
                }
                case 22 -> {
                    final Layout ends = field(new Field("", false, f.children.get(0).kind, f.children.get(0).type, List.of(), -1, null, Map.of()));
                    final Column e = ((Layout.Numbers) ends.now()).column;
                    final Layout values = field(f.children.get(1));
                    final int[] of = new int[n];
                    for (int i = 0, r = 0; i < n; i++) {
                        while (r + 1 < e.length && e.whole(r) <= i) {
                            r++;
                        }
                        of[i] = r;
                    }
                    return values.take(Index.of(of));
                }
                default -> throw new IllegalStateException();
            }
        }

        private Column numbers(Field f, int n) {
            final byte[] b = next();
            final DType t = number(f);
            if (n == 0) {
                return Column.of(t, t.store(0));
            }
            return switch (f.kind) {
                case 6 -> Column.of(DType.BOOL, Bytes.flags(b, 0, 0, n));
                case 7 -> {
                    final int width = f.type.i4(2, 128) / 8;
                    yield decimals(b, n, width, f.type.i4(1, 0), false);
                }
                case 8 -> f.type.i2(0, 1) == 0 ? widened(b, n, t) : Bytes.column(t, b, 0, n);
                case 9 -> f.type.i4(1, 32) == 32 ? widened(b, n, t) : Bytes.column(t, b, 0, n);
                default -> Bytes.column(t, b, 0, n);
            };
        }
    }

    /** 32-bit integers as dates or durations of 64. */
    static Column widened(byte[] b, int n, DType to) {
        final long[] v = new long[n];
        for (int i = 0; i < n; i++) {
            v[i] = Bytes.int4(b, 4 * i);
        }
        return Column.of(to, v);
    }

    /** Integers of any width divided by a power of ten, each the nearest number there is. */
    static Column decimals(byte[] b, int n, int width, int scale, boolean highFirst) {
        final double[] out = new double[n];
        final byte[] one = new byte[width];
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < width; k++) {
                one[k] = b[i * width + (highFirst ? k : width - 1 - k)];
            }
            out[i] = new BigDecimal(new BigInteger(one), scale).doubleValue();
        }
        return Column.of(out);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    /** A column to write: the field that says what it is, and how its parts are laid out. */
    static final class Writer {
        final Map<Long, Layout> words = new LinkedHashMap<>();
        private final Map<Layout, Long> ids = new java.util.IdentityHashMap<>();
        private final String codec;
        private Bytes.Out nodes = new Bytes.Out();
        private Bytes.Out buffers = new Bytes.Out();
        private Bytes.Out body = new Bytes.Out(1 << 16);

        Writer(String codec) {
            this.codec = codec;
        }

        private static Flat.Tab int32(int bits, boolean signed) {
            return new Flat.Tab(Flat.i4(bits), Flat.flag(signed));
        }

        Flat.Tab field(String name, Layout x) {
            Layout y = x.now();
            boolean nullable = false;
            if (y instanceof Layout.Options o) {
                nullable = true;
                y = o.content.now();
            }
            Flat.Tab dictionary = null;
            if (y instanceof Layout.Coded c) {
                Long id = ids.get(c.dictionary);
                if (id == null) {
                    id = (long) words.size();
                    ids.put(c.dictionary, id);
                    words.put(id, plain(c.dictionary).compact());
                }
                dictionary = new Flat.Tab(Flat.i8(id), int32(32, true));
                y = plain(c.dictionary).now();
            }
            final Map<String, Object> said = new LinkedHashMap<>();
            if (!y.meta.isEmpty()) {
                said.put("parameters", y.meta.map());
            }
            int kind;
            Flat.Tab type;
            final List<Flat.Tab> children = new ArrayList<>();
            switch (y) {
                case Layout.Nothing _ -> {
                    kind = 1;
                    type = new Flat.Tab();
                    nullable = true;
                }
                case Layout.Numbers n -> {
                    final DType t = n.column.type;
                    if (t.isBool()) {
                        kind = 6;
                        type = new Flat.Tab();
                    } else if (t.isInteger()) {
                        kind = 2;
                        type = int32(8 * t.bytes(), !t.isUnsigned());
                    } else if (t.isFloat()) {
                        kind = 3;
                        type = new Flat.Tab(Flat.i2(t.bytes() == 2 ? 0 : t.bytes() == 4 ? 1 : 2));
                    } else if (t.kind == DType.Kind.DATETIME) {
                        final DType u = stored(t);
                        kind = u.unit.equals("D") ? 8 : 10;
                        type = new Flat.Tab(Flat.i2(u.unit.equals("D") ? 0 : List.of(UNITS).indexOf(u.unit)));
                    } else {
                        kind = 18;
                        type = new Flat.Tab(Flat.i2(List.of(UNITS).indexOf(stored(t).unit)));
                    }
                }
                case Layout.Text t -> {
                    kind = t.raw ? 4 : 5;
                    type = new Flat.Tab();
                }
                case Layout.Lists l -> {
                    kind = l.spans.isRegular() ? 16 : 12;
                    type = l.spans.isRegular() ? new Flat.Tab(Flat.i4(l.spans.size)) : new Flat.Tab();
                    children.add(field("item", l.content));
                }
                case Layout.Fields r -> {
                    kind = 13;
                    type = new Flat.Tab();
                    if (r.isTuple()) {
                        said.put("tuple", true);
                    }
                    for (int i = 0; i < r.contents.size(); i++) {
                        children.add(field(r.name(i), r.contents.get(i)));
                    }
                }
                case Layout.Variants v -> {
                    kind = 14;
                    final Bytes.Out of = new Bytes.Out();
                    for (int i = 0; i < v.contents.size(); i++) {
                        children.add(field(Integer.toString(i), nullable && i == 0 ? Layout.options(Index.identity(v.contents.get(0).length), v.contents.get(0))
                            : v.contents.get(i)));
                        of.i4(i);
                    }
                    type = new Flat.Tab(Flat.i2(1), new Flat.Raw(of.done(), v.contents.size(), 4));
                }
                default -> throw new IllegalArgumentException("no Arrow type for " + y.type().text());
            }
            return new Flat.Tab(new Flat.Text(name), Flat.flag(nullable), Flat.u1(kind), type, dictionary, new Flat.Vec(children),
                said.isEmpty() ? null : Flat.pairs(Map.of(Stored.META, Json.text(said))));
        }

        private static Layout plain(Layout x) {
            return x.now() instanceof Layout.Coded c ? c.decoded().now() : x;
        }

        private void buffer(byte[] b) {
            byte[] c = b;
            if (codec != null && b.length > 0) {
                final byte[] small = Codec.encode(codec, b, 0, b.length);
                c = small.length < b.length ? new Bytes.Out(small.length + 8).i8(b.length).bytes(small).done()
                    : new Bytes.Out(b.length + 8).i8(-1).bytes(b).done();
            }
            buffers.i8(body.size).i8(c.length);
            body.bytes(c).align(64);
        }

        private void node(int n, int nulls) {
            nodes.i8(n).i8(nulls);
        }

        /** The nodes and buffers of a column. */
        void put(Layout x) {
            Layout y = x.now();
            int nulls = 0;
            byte[] valid = new byte[0];
            if (y instanceof Layout.Options o) {
                nulls = o.index.missing();
                if (o.content.now() instanceof Layout.Nothing) {
                    node(o.length, o.length);
                    return;
                }
                valid = nulls == 0 ? valid : Bytes.bits(o.index);
                y = (nulls == 0 ? o.present() : Shapes.filled(o.content, o.index)).now();
            }
            if (y instanceof Layout.Variants v) {
                // a union has no mask of its own: what is missing is so in its first type
                buffersOf(v, nulls == 0 ? null : ((Layout.Options) x.now()).index);
                return;
            }
            node(y.length, nulls);
            if (y instanceof Layout.Nothing) {
                return;
            }
            buffer(valid);
            switch (y) {
                case Layout.Numbers n -> {
                    final DType t = n.column.type;
                    if (t.isBool()) {
                        buffer(Bytes.bits(n.column));
                    } else if (t.isTime()) {
                        final Column c = n.column.cast(stored(t));
                        buffer(Bytes.of(c.type.unit.equals("D") ? Column.of(DType.INT32, c.cast(DType.INT64).ints()) : c));
                    } else {
                        buffer(Bytes.of(n.column));
                    }
                }
                case Layout.Text t -> {
                    final Layout.Text p = (Layout.Text) t.compact();
                    buffer(Bytes.of(p.spans.packedOffsets()));
                    buffer(p.data());
                }
                case Layout.Lists l -> {
                    final Layout.Lists p = l.packed();
                    if (!p.spans.isRegular()) {
                        buffer(Bytes.of(p.spans.packedOffsets()));
                    }
                    put(p.content);
                }
                case Layout.Fields r -> r.contents.forEach(this::put);
                case Layout.Coded c -> buffer(Bytes.of(c.codes.array()));
                default -> throw new IllegalStateException();
            }
        }

        private void buffersOf(Layout.Variants v, Index mask) {
            final Layout.Variants p = v.packed();
            node(p.length, 0);
            byte[] tags = p.tags;
            int[] at = p.index.array();
            final List<Layout> contents = new ArrayList<>(p.contents);
            if (mask != null) {
                final int n = contents.get(0).length;
                tags = tags.clone();
                at = at.clone();
                for (int i = 0; i < at.length; i++) {
                    if (mask.at(i) < 0) {
                        tags[i] = 0;
                        at[i] = n;
                    }
                }
                final Index one = Index.concat(Index.identity(n), Index.constant(Index.NOWHERE, 1));
                contents.set(0, Layout.options(one, contents.get(0)));
            }
            buffer(tags);
            buffer(Bytes.of(at));
            contents.forEach(this::put);
        }

        /** The header of what was put since the last one, and its body. */
        Flat.Tab batch(int rows) {
            final Flat.Tab t = new Flat.Tab(Flat.i8(rows), new Flat.Raw(nodes.done(), nodes.size / 16, 8), new Flat.Raw(buffers.done(), buffers.size / 16, 8),
                codec == null ? null : new Flat.Tab(Flat.u1(codec.startsWith("lz4") ? 0 : 1), Flat.u1(0)));
            nodes = new Bytes.Out();
            buffers = new Bytes.Out();
            return t;
        }

        byte[] body() {
            final byte[] b = body.done();
            body = new Bytes.Out(1 << 16);
            return b;
        }
    }

    /** The unit a date or a duration is written in: the nearest that Arrow has. */
    static DType stored(DType t) {
        final String u = t.unit;
        if (List.of(UNITS).contains(u)) {
            return t;
        }
        if (t.kind == DType.Kind.DATETIME) {
            return DType.datetime(switch (u) {
                case "Y", "M", "W", "D", "" -> "D";
                case "h", "m" -> "s";
                default -> "ns";
            });
        }
        return DType.timedelta(switch (u) {
            case "W", "D", "h", "m", "" -> "s";
            case "Y", "M" -> throw new IllegalArgumentException("Arrow has no durations of years or months");
            default -> "ns";
        });
    }

    private static final class Sink {
        private final OutputStream out;
        long size;

        Sink(OutputStream out) {
            this.out = out;
        }

        void write(byte[] b) throws IOException {
            out.write(b);
            size += b.length;
        }

        /** A message and its body; where it is, for the end of the file: place, size of the header, size of the body. */
        long[] message(int kind, Flat.Tab head, byte[] body) throws IOException {
            final byte[] h = Flat.write(new Flat.Tab(Flat.i2(4), Flat.u1(kind), head, Flat.i8(body.length)));
            final long at = size;
            write(new Bytes.Out(8).i4(-1).i4(h.length).done());
            write(h);
            write(body);
            return new long[] {at, h.length + 8, body.length};
        }
    }

    private static Flat.Tab schema(Stored.Table t, Writer w) {
        final List<Flat.Tab> fields = new ArrayList<>();
        for (int i = 0; i < t.columns().size(); i++) {
            fields.add(w.field(t.names().get(i), t.columns().get(i)));
        }
        return new Flat.Tab(Flat.i2(0), new Flat.Vec(fields), t.about() == null ? null : Flat.pairs(Map.of(Stored.META, t.about())));
    }

    /** The message that says what some columns are, for a file of another format to keep. */
    static byte[] schema(Stored.Table t) {
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try {
            new Sink(out).message(1, schema(t, new Writer(null)), new byte[0]);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** Batches of so many rows, one after another as a stream, or with a table of where each is at the end of a file. */
    static void write(Sheaf x, OutputStream to, boolean file, String codec, int rows) throws IOException {
        final Stored.Table t = Stored.table(x, true);
        final Writer w = new Writer(codec == null || codec.equals("none") ? null : codec.equals("lz4") ? "lz4frame" : codec);
        final Flat.Tab schema = schema(t, w);
        final Sink out = new Sink(to);
        if (file) {
            out.write(new byte[] {'A', 'R', 'R', 'O', 'W', '1', 0, 0});
        }
        out.message(1, schema, new byte[0]);
        final List<long[]> dictionaries = new ArrayList<>();
        final List<long[]> batches = new ArrayList<>();
        for (Map.Entry<Long, Layout> d : w.words.entrySet()) {
            w.put(d.getValue());
            dictionaries.add(out.message(2, new Flat.Tab(Flat.i8(d.getKey()), w.batch(d.getValue().length)), w.body()));
        }
        for (int from = 0; from == 0 || from < t.rows(); from += rows) {
            final int n = Math.min(rows, t.rows() - from);
            for (Layout c : t.columns()) {
                w.put(c.slice(from, from + n).compact());
            }
            batches.add(out.message(3, w.batch(n), w.body()));
        }
        out.write(new Bytes.Out(8).i4(-1).i4(0).done());
        if (file) {
            final byte[] foot = Flat.write(new Flat.Tab(Flat.i2(4), schema, blocks(dictionaries), blocks(batches)));
            out.write(foot);
            out.write(new Bytes.Out(10).i4(foot.length).text(MAGIC).done());
        }
    }

    private static Flat.Raw blocks(List<long[]> of) {
        final Bytes.Out b = new Bytes.Out();
        for (long[] m : of) {
            b.i8(m[0]).i4((int) m[1]).i4(0).i8(m[2]);
        }
        return new Flat.Raw(b.done(), of.size(), 8);
    }
}
