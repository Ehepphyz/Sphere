package com.sphere.core.sheaf;

import java.lang.ref.SoftReference;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;

/**
 * Parquet files. Beside each number a column has two small ones: at which list a new element begins, and how far down the
 * path to the number exists. Lists and what is missing are found from these in one pass for each: an element of the lists of
 * depth r is where a list no deeper than r begins and the path goes far enough. A column is read when it is used, for the
 * groups of rows that are used; the lists of records come from the column that is read anyway.
 */
final class Parquet {

    private static final String MAGIC = "PAR1";
    private static final int BOOLEAN = 0;
    private static final int INT32 = 1;
    private static final int INT64 = 2;
    private static final int INT96 = 3;
    private static final int FLOAT = 4;
    private static final int DOUBLE = 5;
    private static final int BYTES = 6;
    private static final int FIXED = 7;
    private static final int REQUIRED = 0;
    private static final int OPTIONAL = 1;
    private static final int REPEATED = 2;
    /** Places among the possible notes of a type. */
    private static final int STRING = 1;
    private static final int MAP = 2;
    private static final int LIST = 3;
    private static final int ENUM = 4;
    private static final int DECIMAL = 5;
    private static final int DATE = 6;
    private static final int TIME = 7;
    private static final int TIMESTAMP = 8;
    private static final int INTEGER = 10;
    private static final int UNKNOWN = 11;
    private static final int JSON = 12;
    private static final int HALF = 15;
    private static final String[] CODECS = {"none", "snappy", "gzip", "lzo", "brotli", "lz4", "zstd", "lz4_raw"};
    private static final String[] UNITS = {"", "ms", "us", "ns"};

    private Parquet() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Schemas
    // ------------------------------------------------------------------------------------------------------------------

    /** What a schema says: a column of numbers, or a group of others. */
    private static final class Element {
        final String name;
        final int physical;
        final int width;
        final int repetition;
        final int converted;
        final int scale;
        final Thrift.Struct logical;
        final List<Element> parts = new ArrayList<>();
        int column = -1;

        Element(Thrift.Struct s) {
            name = s.text(4) == null ? "" : s.text(4);
            physical = s.i4(1, -1);
            width = s.i4(2, 0);
            repetition = s.i4(3, REQUIRED);
            converted = s.i4(6, -1);
            logical = s.in(10) == null ? Thrift.struct() : s.in(10);
            scale = logical.has(DECIMAL) ? logical.in(DECIMAL).i4(1, 0) : s.i4(7, 0);
        }

        boolean isGroup() {
            return physical < 0;
        }
    }

    private static Element element(List<Thrift.Struct> all, int[] at, List<Element> columns) {
        final Thrift.Struct s = all.get(at[0]++);
        final Element e = new Element(s);
        for (int i = s.i4(5, 0); i > 0; i--) {
            e.parts.add(element(all, at, columns));
        }
        if (!e.isGroup()) {
            e.column = columns.size();
            columns.add(e);
        }
        return e;
    }

    /** What the elements of an array are made of, and how deep they are: r lists down, d of what may not be there being there. */
    private sealed interface Node {
        Type type();
    }

    private record Leaf(Element of, Type type, String path) implements Node {
    }

    private record Rec(List<String> names, List<Node> of, Type type, String path) implements Node {
    }

    private record Opt(Node of, int r, int d, Type type) implements Node {
    }

    private record Many(Node of, int r, int d, Type type) implements Node {
    }

    /** An element of the schema, with the note of Arrow that goes with it, if there is one. */
    private static Node node(Element e, int r, int d, Arrow.Field h, String path) {
        return switch (e.repetition) {
            case OPTIONAL -> {
                final Node in = content(e, r, d + 1, h, path);
                yield new Opt(in, r, d, new Type.Opt(in.type(), h == null ? Meta.NONE : h.outer()));
            }
            case REPEATED -> {
                final Node in = content(e, r + 1, d + 1, null, path);
                yield new Many(in, r, d, new Type.ListOf(Type.VAR, in.type(), Meta.NONE));
            }
            default -> content(e, r, d, h, path);
        };
    }

    private static boolean isList(Element e) {
        return (e.converted == 3 || e.logical.has(LIST)) && e.parts.size() == 1 && e.parts.get(0).repetition == REPEATED;
    }

    private static boolean isMap(Element e) {
        return (e.converted == 1 || e.converted == 2 || e.logical.has(MAP)) && e.parts.size() == 1 && e.parts.get(0).repetition == REPEATED;
    }

    private static Node content(Element e, int r, int d, Arrow.Field h, String path) {
        final Meta m = h == null ? Meta.NONE : h.parameters();
        if (!e.isGroup()) {
            final Type t = typeOf(e, h, m);
            return new Leaf(e, h != null && h.dictionary() >= 0 ? new Type.Cat(t, Meta.NONE) : t, path);
        }
        if (isList(e) || isMap(e)) {
            final Element mid = e.parts.get(0);
            final Arrow.Field inner = h == null || h.children().size() != 1 ? null : h.children().get(0);
            final Node in;
            // who wrote the file may have said the element itself is what is repeated, or put it in a group of one
            if (mid.isGroup() && mid.parts.size() == 1 && !isMap(e) && !mid.name.equals("array") && !mid.name.equals(e.name + "_tuple")
                && mid.parts.get(0).repetition != REPEATED) {
                in = node(mid.parts.get(0), r + 1, d + 1, inner, path);
            } else {
                in = content(mid, r + 1, d + 1, inner, path);
            }
            return new Many(in, r, d, new Type.ListOf(h != null && h.kind() == 16 ? h.type().i4(0, 0) : Type.VAR, in.type(), m));
        }
        final List<String> names = new ArrayList<>();
        final List<Node> parts = new ArrayList<>();
        final boolean tuple = h != null && h.isTuple();
        for (int i = 0; i < e.parts.size(); i++) {
            final Element p = e.parts.get(i);
            Arrow.Field f = h != null && i < h.children().size() ? h.children().get(i) : null;
            if (f != null && !f.name().equals(p.name)) {
                f = null;
            }
            names.add(p.name);
            parts.add(node(p, r, d, f, path.isEmpty() ? p.name : path + "." + p.name));
        }
        return new Rec(tuple ? null : names, parts, new Type.Rec(tuple ? null : names, parts.stream().map(Node::type).toList(), m), path);
    }

    /** The type of the numbers or the text of a column. */
    private static Type typeOf(Element e, Arrow.Field h, Meta m) {
        final int kind = h == null ? 0 : h.kind();
        final Thrift.Struct l = e.logical;
        if (kind == 1 || l.has(UNKNOWN)) {
            return new Type.Unknown(m);
        }
        final boolean decimal = e.converted == 5 || l.has(DECIMAL);
        final Thrift.Struct time = l.has(TIME) ? l.in(TIME) : l.has(TIMESTAMP) ? l.in(TIMESTAMP) : null;
        final String unit = time == null || time.in(2) == null || time.in(2).fields().isEmpty() ? "ms"
            : UNITS[Math.min(3, time.in(2).fields().keySet().iterator().next())];
        return switch (e.physical) {
            case BOOLEAN -> new Type.Num(DType.BOOL, m);
            case INT32, INT64 -> {
                final int bits = l.has(INTEGER) ? l.in(INTEGER).i4(1, 32) : switch (e.converted) {
                    case 11, 15 -> 8;
                    case 12, 16 -> 16;
                    case 13, 17 -> 32;
                    case 14, 18 -> 64;
                    default -> e.physical == INT32 ? 32 : 64;
                };
                final boolean signed = l.has(INTEGER) ? l.in(INTEGER).flag(2, true) : e.converted < 11 || e.converted > 14;
                yield new Type.Num(decimal ? DType.FLOAT64
                    : kind == 18 ? DType.timedelta(h.unit())
                    : kind == 10 ? DType.datetime(h.unit())
                    : e.converted == 6 || l.has(DATE) ? DType.datetime("D")
                    : e.converted == 7 ? DType.timedelta("ms")
                    : e.converted == 8 ? DType.timedelta("us")
                    : e.converted == 9 ? DType.datetime("ms")
                    : e.converted == 10 ? DType.datetime("us")
                    : l.has(TIME) ? DType.timedelta(unit)
                    : l.has(TIMESTAMP) ? DType.datetime(unit)
                    : DType.of((signed ? "int" : "uint") + bits), m);
            }
            case INT96 -> new Type.Num(DType.datetime("ns"), m);
            case FLOAT -> new Type.Num(DType.FLOAT32, m);
            case DOUBLE -> new Type.Num(DType.FLOAT64, m);
            case FIXED -> decimal ? new Type.Num(DType.FLOAT64, m) : l.has(HALF) || kind == 3 ? new Type.Num(DType.FLOAT16, m)
                : e.converted == 21 ? new Type.Rec(List.of("months", "days", "milliseconds"), List.of(Type.num(DType.UINT32), Type.num(DType.UINT32),
                    Type.num(DType.UINT32)), m) : new Type.Str(true, m);
            default -> decimal ? new Type.Num(DType.FLOAT64, m) : new Type.Str(!(e.converted == 0 || e.converted == 4 || e.converted == 19
                || l.has(STRING) || l.has(ENUM) || l.has(JSON) || kind == 5 || kind == 20 || kind == 24), m);
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Pages
    // ------------------------------------------------------------------------------------------------------------------

    /** One column of one group of rows: the levels of each entry, null where all are the same, and the numbers there are. */
    private record Piece(byte[] rep, byte[] def, int entries, Layout values) {
    }

    /** Numbers as they are in a file, in the array of their physical type; text as the places of its bytes in some buffers. */
    private static final class Raw {
        final Element of;
        final Object store;
        final int[] hi;
        final List<byte[]> pool = new ArrayList<>();
        private int room;
        int count;

        Raw(Element of, int n) {
            this.of = of;
            this.store = switch (of.physical) {
                case BOOLEAN -> new byte[n];
                case INT32, BYTES, FIXED -> new int[n];
                case INT64, INT96 -> new long[n];
                case FLOAT -> new float[n];
                case DOUBLE -> new double[n];
                default -> throw new IllegalArgumentException("column '" + of.name + "' is of a type nobody knows, " + of.physical);
            };
            this.hi = of.physical >= BYTES ? new int[n] : null;
        }

        private int keep(byte[] b) {
            final int at = room;
            pool.add(b);
            room = Math.addExact(room, b.length);
            return at;
        }

        private int width() {
            return switch (of.physical) {
                case INT32, FLOAT -> 4;
                case INT64, DOUBLE -> 8;
                case INT96 -> 12;
                default -> of.width;
            };
        }

        /** One number after another; the text of a page stays where it is in it. */
        void plain(byte[] b, int from, int end, int n) {
            final int at = count;
            if (of.physical == BYTES) {
                final int base = keep(b);
                final int[] lo = (int[]) store;
                int p = from;
                for (int i = 0; i < n; i++) {
                    if (p + 4 > end) {
                        throw short_();
                    }
                    final int size = Bytes.int4(b, p);
                    p += 4;
                    if (size < 0 || size > end - p) {
                        throw short_();
                    }
                    lo[at + i] = base + p;
                    hi[at + i] = base + p + size;
                    p += size;
                }
                count += n;
                return;
            }
            if (of.physical == BOOLEAN) {
                if ((n + 7) / 8 > end - from) {
                    throw short_();
                }
                System.arraycopy(Bytes.flags(b, from, 0, n), 0, (byte[]) store, at, n);
                count += n;
                return;
            }
            final int width = width();
            if ((long) n * width > end - from) {
                throw short_();
            }
            if (of.physical == FIXED) {
                final int base = keep(b);
                for (int i = 0; i < n; i++) {
                    ((int[]) store)[at + i] = base + from + i * width;
                    hi[at + i] = base + from + (i + 1) * width;
                }
            } else {
                final java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(b, from, n * width).slice().order(java.nio.ByteOrder.LITTLE_ENDIAN);
                switch (store) {
                    case int[] a -> in.asIntBuffer().get(a, at, n);
                    case float[] a -> in.asFloatBuffer().get(a, at, n);
                    case double[] a -> in.asDoubleBuffer().get(a, at, n);
                    case long[] a when of.physical == INT64 -> in.asLongBuffer().get(a, at, n);
                    case long[] a -> {
                        // nanoseconds of a day, and the day counted from the start of the Julian period
                        for (int i = 0; i < n; i++) {
                            a[at + i] = (in.getInt(12 * i + 8) - 2440588L) * 86400000000000L + in.getLong(12 * i);
                        }
                    }
                    default -> throw new IllegalStateException();
                }
            }
            count += n;
        }

        /** Those of a dictionary with some codes. */
        void coded(Raw words, int[] codes, int n) {
            for (int i = 0; i < n; i++) {
                if (codes[i] < 0 || codes[i] >= words.count) {
                    throw new IllegalArgumentException("column '" + of.name + "' has code " + codes[i] + " in a dictionary of " + words.count);
                }
            }
            final int at = count;
            switch (store) {
                case byte[] a -> {
                    for (int i = 0; i < n; i++) {
                        a[at + i] = ((byte[]) words.store)[codes[i]];
                    }
                }
                case int[] a -> {
                    final int[] w = (int[]) words.store;
                    for (int i = 0; i < n; i++) {
                        a[at + i] = w[codes[i]];
                    }
                    if (hi != null) {
                        for (int i = 0; i < n; i++) {
                            hi[at + i] = words.hi[codes[i]];
                        }
                    }
                }
                case long[] a -> {
                    for (int i = 0; i < n; i++) {
                        a[at + i] = ((long[]) words.store)[codes[i]];
                    }
                }
                case float[] a -> {
                    for (int i = 0; i < n; i++) {
                        a[at + i] = ((float[]) words.store)[codes[i]];
                    }
                }
                case double[] a -> {
                    for (int i = 0; i < n; i++) {
                        a[at + i] = ((double[]) words.store)[codes[i]];
                    }
                }
                default -> throw new IllegalStateException();
            }
            count += n;
        }

        void differences(byte[] b, int from, int end, int n) {
            final long[] v = Pages.differences(new Bytes.In(b, from, end - from));
            if (v.length < n) {
                throw short_();
            }
            for (int i = 0; i < n; i++) {
                if (store instanceof int[] a) {
                    a[count + i] = (int) v[i];
                } else {
                    ((long[]) store)[count + i] = v[i];
                }
            }
            count += n;
        }

        /** Text whose lengths come first, each perhaps after a number of characters shared with the one before. */
        void lengths(byte[] b, int from, int end, int n, boolean shared) {
            final Bytes.In in = new Bytes.In(b, from, end - from);
            final long[] same = shared ? Pages.differences(in) : null;
            final long[] size = Pages.differences(in);
            if (size.length < n) {
                throw short_();
            }
            final int[] lo = (int[]) store;
            if (!shared) {
                int p = keep(b) + in.at;
                for (int i = 0; i < n; i++) {
                    lo[count + i] = p;
                    p += (int) size[i];
                    hi[count + i] = p;
                }
            } else {
                final Bytes.Out out = new Bytes.Out(end - from);
                int last = 0;
                final int base = room;
                for (int i = 0; i < n; i++) {
                    final int at = out.size;
                    if (same[i] > at - last || same[i] < 0) {
                        throw short_();
                    }
                    if (same[i] > 0) {
                        out.bytes(Arrays.copyOfRange(out.data, last, last + (int) same[i]));
                    }
                    out.bytes(in.bytes((int) size[i]));
                    lo[count + i] = base + at;
                    hi[count + i] = base + out.size;
                    last = at;
                }
                keep(out.done());
            }
            count += n;
        }

        private IllegalArgumentException short_() {
            return new IllegalArgumentException("a page of column '" + of.name + "' ends before its last value");
        }

        /** As the array says it is. */
        Layout layout(Type t) {
            if (t instanceof Type.Unknown u) {
                return new Layout.Nothing(u.meta());
            }
            if (t instanceof Type.Str s) {
                return new Layout.Text(Spans.ranges(cut((int[]) store), cut(hi)), chars(), s.raw(), s.meta());
            }
            if (t instanceof Type.Rec r) {
                final byte[] b = (byte[]) chars().cells();
                final List<Layout> c = new ArrayList<>();
                for (int k = 0; k < 3; k++) {
                    final int[] v = new int[count];
                    for (int i = 0; i < count; i++) {
                        v[i] = Bytes.int4(b, ((int[]) store)[i] + 4 * k);
                    }
                    c.add(new Layout.Numbers(Column.of(DType.UINT32, v)));
                }
                return new Layout.Fields(r.names(), c, count, r.meta());
            }
            final Type.Num num = (Type.Num) t;
            final DType to = num.of();
            final boolean decimal = of.converted == 5 || of.logical.has(DECIMAL);
            final Column c;
            if (decimal) {
                final double[] v = new double[count];
                final byte[] b = of.physical >= BYTES ? (byte[]) chars().cells() : null;
                for (int i = 0; i < count; i++) {
                    v[i] = new BigDecimal(switch (store) {
                        case int[] a when b == null -> BigInteger.valueOf(a[i]);
                        case long[] a -> BigInteger.valueOf(a[i]);
                        default -> hi[i] == ((int[]) store)[i] ? BigInteger.ZERO : new BigInteger(b, ((int[]) store)[i], hi[i] - ((int[]) store)[i]);
                    }, of.scale).doubleValue();
                }
                c = Column.of(v);
            } else if (of.physical == FIXED) {
                final byte[] b = (byte[]) chars().cells();
                final short[] v = new short[count];
                for (int i = 0; i < count; i++) {
                    final int p = ((int[]) store)[i];
                    v[i] = (short) (b[p] & 0xFF | b[p + 1] << 8);
                }
                c = Column.of(DType.FLOAT16, v);
            } else if (of.physical == INT32) {
                c = to.equals(DType.UINT32) ? Column.of(to, store, 0, count)
                    : to.isTime() ? unit(to, Column.of(DType.INT32, store, 0, count).cast(DType.INT64)) : Column.of(DType.INT32, store, 0, count).cast(to);
            } else if (of.physical == INT64) {
                c = to.isTime() ? unit(to, Column.of(DType.INT64, store, 0, count)) : to.bytes() == 8 ? Column.of(to, store, 0, count)
                    : Column.of(DType.INT64, store, 0, count).cast(to);
            } else {
                c = Column.of(to, store, 0, count);
            }
            return new Layout.Numbers(c.force(), num.meta());
        }

        /** Dates in the unit the file has them in, given in the one that was written. */
        private Column unit(DType to, Column c) {
            final Thrift.Struct s = of.logical.in(TIMESTAMP);
            final String u = s == null || s.in(2) == null || s.in(2).fields().isEmpty() ? to.unit : UNITS[Math.min(3, s.in(2).fields().keySet().iterator().next())];
            final DType is = to.kind == DType.Kind.DATETIME ? DType.datetime(u) : DType.timedelta(u);
            final Column v = Column.of(is, c.cells());
            return is.equals(to) ? v : v.cast(to);
        }

        private int[] cut(int[] a) {
            return a.length == count ? a : Arrays.copyOf(a, count);
        }

        private Column chars() {
            if (pool.size() == 1) {
                return Column.of(DType.UINT8, pool.get(0));
            }
            final byte[] all = new byte[room];
            int at = 0;
            for (byte[] b : pool) {
                System.arraycopy(b, 0, all, at, b.length);
                at += b.length;
            }
            return Column.of(DType.UINT8, all);
        }
    }

    /** A column of a group of rows, from the bytes of its pages. */
    private static Piece decode(byte[] b, Thrift.Struct meta, Element e, Type t, int reps, int defs, String name) {
        final int n = Math.toIntExact(meta.whole(5, 0));
        final String codec = CODECS[Math.min(CODECS.length - 1, meta.i4(4, 0))];
        final byte[] rep = reps > 0 ? new byte[n] : null;
        final byte[] def = defs > 0 ? new byte[n] : null;
        final boolean categories = t instanceof Type.Cat;
        final Raw raw = new Raw(e, n);
        final int[] all = categories ? new int[n] : null;
        Raw words = null;
        boolean coded = categories;
        int got = 0;
        final Bytes.In in = new Bytes.In(b);
        while (got < n) {
            final Thrift.Struct head = Thrift.read(in);
            final int kind = head.i4(1, 0);
            final int whole = head.i4(2, 0);
            final int size = head.i4(3, 0);
            final int at = in.at;
            in.skip(size);
            if (head.has(4)) {
                final CRC32 crc = new CRC32();
                crc.update(b, at, size);
                if ((int) crc.getValue() != head.i4(4, 0)) {
                    throw new IllegalArgumentException("a page of column '" + name + "' is damaged: its checksum is not that of its bytes");
                }
            }
            if (kind == 2) {
                final byte[] page = Codec.decode(codec, b, at, size, whole);
                words = new Raw(e, head.in(7).i4(1, 0));
                words.plain(page, 0, page.length, words.hi == null ? java.lang.reflect.Array.getLength(words.store) : words.hi.length);
                // the text of the dictionary is where the codes say; its buffer is the first one
                words.pool.forEach(raw::keep);
                continue;
            }
            if (kind != 0 && kind != 3) {
                continue;
            }
            final int many;
            final int encoding;
            final byte[] page;
            int p;
            if (kind == 0) {
                final Thrift.Struct h = head.in(5);
                many = h.i4(1, 0);
                encoding = h.i4(2, 0);
                page = Codec.decode(codec, b, at, size, whole);
                p = 0;
                for (int k = 0; k < 2; k++) {
                    final int most = k == 0 ? reps : defs;
                    if (most > 0) {
                        final int width = Pages.width(most);
                        if (h.i4(k == 0 ? 4 : 3, 3) == 4) {
                            Pages.highFirst(page, p, width, many, k == 0 ? rep : def, got);
                            p += (many * width + 7) / 8;
                        } else {
                            final int length = Bytes.int4(page, p);
                            Pages.runs(page, p + 4, p + 4 + length, width, many, k == 0 ? rep : def, got);
                            p += 4 + length;
                        }
                    }
                }
            } else {
                // the levels of a page of the second kind are not compressed
                final Thrift.Struct h = head.in(8);
                many = h.i4(1, 0);
                encoding = h.i4(4, 0);
                final int first = h.i4(6, 0);
                final int second = h.i4(5, 0);
                if (reps > 0) {
                    Pages.runs(b, at, at + first, Pages.width(reps), many, rep, got);
                }
                if (defs > 0) {
                    Pages.runs(b, at + first, at + first + second, Pages.width(defs), many, def, got);
                }
                final int levels = first + second;
                page = h.flag(7, true) && whole > levels ? Codec.decode(codec, b, at + levels, size - levels, whole - levels)
                    : Arrays.copyOfRange(b, at + levels, at + size);
                p = 0;
            }
            int there = many;
            if (defs > 0) {
                there = 0;
                for (int i = got; i < got + many; i++) {
                    there += def[i] == defs ? 1 : 0;
                }
            }
            got += many;
            if (there == 0) {
                continue;
            }
            switch (encoding) {
                case 0 -> raw.plain(page, p, page.length, there);
                case 2, 8 -> {
                    if (words == null) {
                        throw new IllegalArgumentException("column '" + name + "' has codes and no dictionary");
                    }
                    final int[] codes = new int[there];
                    Pages.runs(page, p + 1, page.length, page[p], there, codes, 0);
                    if (categories) {
                        System.arraycopy(codes, 0, all, raw.count, there);
                    }
                    raw.coded(words, codes, there);
                }
                case 3 -> {
                    final int[] flags = new int[there];
                    Pages.runs(page, p + 4, p + 4 + Bytes.int4(page, p), 1, there, flags, 0);
                    for (int i = 0; i < there; i++) {
                        ((byte[]) raw.store)[raw.count + i] = (byte) flags[i];
                    }
                    raw.count += there;
                }
                case 5 -> raw.differences(page, p, page.length, there);
                case 6, 7 -> raw.lengths(page, p, page.length, there, encoding == 7);
                case 9 -> {
                    final int width = raw.width();
                    if ((long) there * width > page.length - p) {
                        throw raw.short_();
                    }
                    final byte[] g = Pages.gathered(page, p, there, width);
                    raw.plain(g, 0, g.length, there);
                }
                default -> throw new IllegalArgumentException("column '" + name + "' is packed in a way that is not known here, " + encoding);
            }
            coded &= encoding == 2 || encoding == 8;
        }
        final Layout values;
        if (t instanceof Type.Cat c) {
            values = coded && words != null ? new Layout.Coded(Index.of(all, 0, raw.count), words.layout(c.of()), c.meta())
                : Groups.toCategorical(raw.layout(c.of()), false);
        } else {
            values = raw.layout(t);
        }
        return new Piece(rep, def, n, values);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------------------------------------------------------

    /** What the end of a file says is in it. */
    static final class File {
        final Bytes.Source from;
        final Thrift.Struct meta;
        final List<Thrift.Struct> groups;
        private final Element root;
        private final List<Element> columns = new ArrayList<>();
        private final int[] reps;
        private final int[] defs;
        private final Rec tree;
        private final int[] starts;
        final Map<String, String> notes = new LinkedHashMap<>();
        private final Map<Long, SoftReference<Piece>> read = new ConcurrentHashMap<>();

        File(Bytes.Source from, List<Integer> chosen) {
            this.from = from;
            if (from.size < 12 || !from.startsWith(MAGIC)) {
                throw new IllegalArgumentException(from.name + (from.startsWith("PARE") ? " is encrypted" : " is not a Parquet file"));
            }
            final byte[] tail = from.read(from.size - 8, 8);
            if (!new String(tail, 4, 4, StandardCharsets.ISO_8859_1).equals(MAGIC)) {
                throw new IllegalArgumentException(from.name + (new String(tail, 4, 4, StandardCharsets.ISO_8859_1).equals("PARE") ? " is encrypted"
                    : " is not complete: its end is missing"));
            }
            final int size = Bytes.int4(tail, 0);
            meta = Thrift.read(new Bytes.In(from.read(from.size - 8 - size, size)));
            root = element(meta.structs(2), new int[1], columns);
            for (Thrift.Struct kv : meta.structs(5)) {
                notes.put(kv.text(1), kv.text(2) == null ? "" : kv.text(2));
            }
            List<Arrow.Field> hints = null;
            if (notes.containsKey("ARROW:schema")) {
                try {
                    hints = Arrow.fields(Base64.getDecoder().decode(notes.get("ARROW:schema")));
                } catch (IllegalArgumentException e) {
                    // the types of the file itself are enough
                }
            }
            reps = new int[columns.size()];
            defs = new int[columns.size()];
            levels(root, 0, 0);
            final List<Node> parts = new ArrayList<>();
            for (int i = 0; i < root.parts.size(); i++) {
                final Element e = root.parts.get(i);
                final Arrow.Field h = hints != null && i < hints.size() && hints.get(i).name().equals(e.name) ? hints.get(i) : null;
                parts.add(node(e, 0, 0, h, e.name));
            }
            tree = new Rec(root.parts.stream().map(e -> e.name).toList(), parts, null, "");
            final List<Thrift.Struct> all = meta.structs(4);
            if (chosen != null) {
                for (int k : chosen) {
                    if (k < -all.size() || k >= all.size()) {
                        throw new IllegalArgumentException("no group of rows " + k + ": there are " + all.size());
                    }
                }
            }
            groups = chosen == null ? all : chosen.stream().map(k -> all.get(k < 0 ? k + all.size() : k)).toList();
            starts = Stored.starts(groups.stream().mapToInt(g -> Math.toIntExact(g.whole(3, 0))).toArray());
        }

        private void levels(Element e, int r, int d) {
            for (Element p : e.parts) {
                final int down = r + (p.repetition == REPEATED ? 1 : 0);
                final int there = d + (p.repetition == REQUIRED ? 0 : 1);
                if (p.isGroup()) {
                    levels(p, down, there);
                } else {
                    reps[p.column] = down;
                    defs[p.column] = there;
                }
            }
        }

        int rows() {
            return starts[starts.length - 1];
        }

        private long key(int group, int column) {
            return (long) group << 32 | column;
        }

        private Thrift.Struct chunk(int group, int column) {
            final String elsewhere = ((Thrift.Struct) groups.get(group).list(1).get(column)).text(1);
            if (elsewhere != null) {
                throw new IllegalArgumentException(from.name + " has its columns in other files (" + elsewhere + "): open those");
            }
            return said(group, column);
        }

        /** What is said of a column in a group of rows, which may be in another file. */
        private Thrift.Struct said(int group, int column) {
            final Thrift.Struct c = ((Thrift.Struct) groups.get(group).list(1).get(column)).in(3);
            if (c == null) {
                throw new IllegalArgumentException(from.name + " has encrypted columns");
            }
            return c;
        }

        private boolean isRead(int a, int b, int column) {
            for (int g = a; g < b; g++) {
                final SoftReference<Piece> r = read.get(key(g, column));
                if (r == null || r.get() == null) {
                    return false;
                }
            }
            return true;
        }

        /** A column in some groups of rows, those not in memory read together. */
        private List<Piece> pieces(int a, int b, Leaf leaf) {
            final int column = leaf.of.column;
            final Piece[] out = new Piece[b - a];
            long bytes = 0;
            for (int g = a; g < b; g++) {
                final SoftReference<Piece> r = read.get(key(g, column));
                out[g - a] = r == null ? null : r.get();
                bytes += out[g - a] == null ? chunk(g, column).whole(7, 0) : 0;
            }
            if (bytes > 0) {
                Probe.read(leaf.path, bytes);
            }
            Par.loop(b - a, 1, (lo, hi) -> {
                for (int k = lo; k < hi; k++) {
                    if (out[k] == null) {
                        final Thrift.Struct m = chunk(a + k, column);
                        final long words = m.whole(11, 0);
                        final long at = words > 0 ? Math.min(words, m.whole(9, 0)) : m.whole(9, 0);
                        out[k] = decode(from.read(at, m.whole(7, 0)), m, leaf.of, leaf.type, reps[column], defs[column], leaf.path);
                        read.put(key(a + k, column), new SoftReference<>(out[k]));
                    }
                }
            });
            return Arrays.asList(out);
        }

        /** The leaves of a part of the tree; of a field only, when it has records with such a field. */
        private static void leaves(Node n, String wanted, List<Leaf> out) {
            switch (n) {
                case Leaf l -> out.add(l);
                case Opt o -> leaves(o.of, wanted, out);
                case Many m -> leaves(m.of, wanted, out);
                case Rec r -> {
                    final int dot = wanted == null ? -1 : wanted.indexOf('.');
                    final String first = dot < 0 ? wanted : wanted.substring(0, dot);
                    int k = -1;
                    for (int i = 0; first != null && i < r.of.size(); i++) {
                        k = (r.names == null ? Integer.toString(i) : r.names.get(i)).equals(first) ? i : k;
                    }
                    if (k >= 0) {
                        leaves(r.of.get(k), dot < 0 ? null : wanted.substring(dot + 1), out);
                    } else {
                        r.of.forEach(p -> leaves(p, null, out));
                    }
                }
            }
        }

        /** From which column lists are best read: one in memory, else the smallest of those that are wanted. */
        private Leaf guide(Node n, String wanted, int a, int b) {
            final List<Leaf> all = new ArrayList<>();
            leaves(n, wanted, all);
            Leaf best = null;
            long least = Long.MAX_VALUE;
            for (Leaf l : all) {
                if (isRead(a, b, l.of.column)) {
                    return l;
                }
                long size = 0;
                for (int g = a; g < b; g++) {
                    size += chunk(g, l.of.column).whole(7, 0);
                }
                if (size < least) {
                    least = size;
                    best = l;
                }
            }
            if (best == null) {
                throw new IllegalArgumentException(from.name + " has a group without columns, whose lists cannot be known");
            }
            return best;
        }

        private static final class Levels {
            final List<Piece> of;
            final int defs;

            Levels(List<Piece> of, int defs) {
                this.of = of;
                this.defs = defs;
            }

            /** What is said of an entry. */
            interface See {
                void entry(int rep, int def);
            }

            void each(See s) {
                for (Piece p : of) {
                    for (int i = 0; i < p.entries; i++) {
                        s.entry(p.rep == null ? 0 : p.rep[i], p.def == null ? defs : p.def[i]);
                    }
                }
            }
        }

        /** The elements of a part of the tree in some groups of rows, their places found from a column that lies below. */
        private Layout layout(Node node, int n, int a, int b, Leaf guide) {
            return switch (node) {
                case Leaf l -> {
                    final Layout x = Stored.joined(pieces(a, b, l).stream().map(Piece::values).toList(), l.type);
                    if (x.length != n && !(l.type instanceof Type.Unknown)) {
                        throw new IllegalArgumentException("column '" + l.path + "' has " + x.length + " values, not " + n);
                    }
                    yield x;
                }
                case Rec r -> {
                    final List<Layout> parts = new ArrayList<>();
                    for (int i = 0; i < r.of.size(); i++) {
                        final Node p = r.of.get(i);
                        final String name = r.names == null ? Integer.toString(i) : r.names.get(i);
                        parts.add(new Layout.Later(p.type(), n, r.path.isEmpty() ? name : r.path + "." + name, (from, to, wanted) ->
                            layout(p, n, a, b, guide(p, wanted, a, b)).slice(from, to)));
                    }
                    yield new Layout.Fields(r.names, parts, n, r.type.meta());
                }
                case Opt o -> {
                    final long[] bits = Bits.of(n);
                    final int[] at = new int[2];
                    levels(guide, a, b).each((rep, def) -> {
                        if (rep <= o.r && def >= o.d) {
                            if (def > o.d) {
                                Bits.set(bits, at[0]);
                                at[1]++;
                            }
                            at[0]++;
                        }
                    });
                    expect(at[0], n, guide);
                    yield Layout.options(at[1] == n ? Index.identity(n) : Index.masked(bits, 0, n).ranks(), layout(o.of, at[1], a, b, guide), o.type.meta());
                }
                case Many m -> {
                    final int[] offsets = new int[n + 1];
                    final int[] at = {-1, 0};
                    levels(guide, a, b).each((rep, def) -> {
                        if (rep <= m.r && def >= m.d) {
                            offsets[++at[0]] = at[1];
                        }
                        if (rep <= m.r + 1 && def > m.d) {
                            at[1]++;
                        }
                    });
                    expect(at[0] + 1, n, guide);
                    offsets[n] = at[1];
                    Spans s = Spans.offsets(offsets);
                    final Type.ListOf t = (Type.ListOf) m.type;
                    if (t.size() != Type.VAR) {
                        s = n == 0 ? Spans.regular(0, t.size()) : s.toRegular();
                    }
                    yield new Layout.Lists(s, layout(m.of, at[1], a, b, guide), t.meta());
                }
            };
        }

        private static void expect(int got, int n, Leaf l) {
            if (got != n) {
                throw new IllegalArgumentException("the levels of column '" + l.path + "' make " + got + " elements, not " + n);
            }
        }

        private Levels levels(Leaf l, int a, int b) {
            return new Levels(pieces(a, b, l), defs[l.of.column]);
        }

        Sheaf array() {
            final List<Layout> parts = new ArrayList<>();
            for (Node p : tree.of) {
                final String name = tree.names.get(parts.size());
                parts.add(new Layout.Later(p.type(), rows(), name, (lo, hi, wanted) -> {
                    if (lo == hi) {
                        return Shapes.empty(p.type());
                    }
                    final int a = Stored.pieceOf(starts, lo);
                    final int b = Stored.pieceOf(starts, hi - 1) + 1;
                    return layout(p, starts[b] - starts[a], a, b, guide(p, wanted, a, b)).slice(lo - starts[a], hi - starts[a]);
                }));
            }
            return Stored.sheaf(tree.names, parts, rows(), notes);
        }

        /** The groups of rows, and between what the values of each column are in them. */
        Bounds.Blocks blocks() {
            final Map<String, Type> types = new java.util.HashMap<>();
            all().forEach(l -> types.put(l.path, l.type));
            return new Bounds.Blocks(starts, (g, path) -> {
                final Object[] r = types.containsKey(path) ? range(g, path) : null;
                return r == null ? null : Bounds.between(r[0], r[1], types.get(path));
            });
        }

        /** The smallest and the largest value of a column in a group of rows, as far as the file says; null when it does not. */
        Object[] range(int group, String path) {
            for (Leaf l : all()) {
                if (l.path.equals(path)) {
                    final Thrift.Struct s = chunk(group, l.of.column).in(12);
                    final boolean old = s != null && !s.has(5) && !s.has(6) && l.of.physical >= INT32 && l.of.physical <= DOUBLE && l.of.physical != INT96;
                    final byte[] least = s == null ? null : old ? s.bytes(2) : s.bytes(6);
                    final byte[] most = s == null ? null : old ? s.bytes(1) : s.bytes(5);
                    if (least == null || most == null) {
                        return null;
                    }
                    return new Object[] {value(least, l), value(most, l)};
                }
            }
            return null;
        }

        private static Object value(byte[] b, Leaf l) {
            final Raw r = new Raw(l.of, 1);
            if (l.of.physical == BYTES) {
                r.keep(b);
                r.hi[0] = b.length;
                r.count = 1;
            } else {
                r.plain(l.of.physical == BOOLEAN || b.length >= r.width() ? b : Arrays.copyOf(b, r.width()), 0, Math.max(b.length, r.width()), 1);
            }
            return r.layout(l.type instanceof Type.Cat c ? c.of() : l.type).get(0);
        }

        private List<Leaf> all() {
            final List<Leaf> l = new ArrayList<>();
            leaves(tree, null, l);
            return l;
        }

        /** What there is in the file, as records and lists of simple things. */
        Map<String, Object> describe() {
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put("file", from.name);
            m.put("size", from.size);
            m.put("created_by", meta.text(6));
            m.put("version", meta.whole(1, 0));
            m.put("num_rows", meta.whole(3, 0));
            m.put("num_row_groups", (long) groups.size());
            m.put("type", array().type().text());
            final List<Object> cols = new ArrayList<>();
            for (Leaf l : all()) {
                final Map<String, Object> c = new LinkedHashMap<>();
                long small = 0;
                long whole = 0;
                long values = 0;
                String codec = "";
                final java.util.Set<String> ways = new java.util.TreeSet<>();
                for (int g = 0; g < groups.size(); g++) {
                    final Thrift.Struct k = said(g, l.of.column);
                    small += k.whole(7, 0);
                    whole += k.whole(6, 0);
                    values += k.whole(5, 0);
                    codec = CODECS[Math.min(CODECS.length - 1, k.i4(4, 0))];
                    k.list(2).forEach(w -> ways.add(way(((Number) w).intValue())));
                }
                c.put("column", l.path);
                c.put("type", l.type.text());
                c.put("values", values);
                c.put("bytes", whole);
                c.put("compressed", small);
                c.put("codec", codec);
                c.put("encodings", new ArrayList<Object>(ways));
                cols.add(c);
            }
            m.put("columns", cols);
            final List<Object> rows = new ArrayList<>();
            for (int g = 0; g < groups.size(); g++) {
                rows.add((long) (starts[g + 1] - starts[g]));
            }
            m.put("row_groups", rows);
            return m;
        }
    }

    private static String way(int encoding) {
        return switch (encoding) {
            case 0 -> "plain";
            case 2, 8 -> "dictionary";
            case 3 -> "runs";
            case 4 -> "packed";
            case 5 -> "differences";
            case 6 -> "lengths";
            case 7 -> "shared starts";
            case 9 -> "split bytes";
            default -> "way " + encoding;
        };
    }
}
