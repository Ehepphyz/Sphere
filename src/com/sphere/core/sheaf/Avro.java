package com.sphere.core.sheaf;

import com.sphere.core.commands.components.rootview.XzBlock;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.SoftReference;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.zip.CRC32;

/**
 * Avro files: rows one after another, in blocks. The schema is turned once into a tree of small readers, each adding to a
 * column; a block is read when some row of it is used.
 */
final class Avro {

    private static final String MAGIC = "Obj\u0001";

    private Avro() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    /** What reads one value after another of a schema into columns. */
    private abstract static class Node {
        abstract void read(Bytes.In in);

        /** The columns, and new empty ones in their place. */
        abstract Layout take();
    }

    /** Integers and dates, booleans, and real numbers by their bits. */
    private static final class Plain extends Node {
        private final char kind;
        private final DType type;
        private Grow.Longs of = new Grow.Longs();

        Plain(char kind, DType type) {
            this.kind = kind;
            this.type = type;
        }

        @Override
        void read(Bytes.In in) {
            of.add(switch (kind) {
                case 'b' -> in.u1();
                case 'f' -> in.i4();
                case 'd' -> in.i8();
                default -> in.zigzag();
            });
        }

        @Override
        Layout take() {
            final long[] v = of.array();
            of = new Grow.Longs();
            final Object store = type.store(v.length);
            for (int i = 0; i < v.length; i++) {
                switch (store) {
                    case byte[] a -> a[i] = (byte) v[i];
                    case int[] a -> a[i] = (int) v[i];
                    case long[] a -> a[i] = v[i];
                    case float[] a -> a[i] = Float.intBitsToFloat((int) v[i]);
                    case double[] a -> a[i] = Double.longBitsToDouble(v[i]);
                    default -> throw new IllegalStateException();
                }
            }
            return new Layout.Numbers(Column.of(type, store));
        }
    }

    private static final class Words extends Node {
        private final boolean raw;
        /** The size of each when all have one, -1 when it comes before. */
        private final int size;
        /** Digits after the point when the bytes are a number, -1 when they are not; -2 for a duration of three numbers. */
        private final int scale;
        private Grow.Bytes of = new Grow.Bytes();
        private Grow.Ints ends = new Grow.Ints().add(0);

        Words(boolean raw, int size, int scale) {
            this.raw = raw;
            this.size = size;
            this.scale = scale;
        }

        @Override
        void read(Bytes.In in) {
            final long n = size >= 0 ? size : in.zigzag();
            if (n < 0 || n > in.left()) {
                throw new IllegalArgumentException("a string of " + n + " bytes in a block that has " + in.left() + " left: the file is damaged");
            }
            of.add(in.data, in.at, in.at + (int) n);
            in.skip((int) n);
            ends.add(of.size());
        }

        @Override
        Layout take() {
            final byte[] b = of.array();
            final int[] o = ends.array();
            final int n = o.length - 1;
            of = new Grow.Bytes();
            ends = new Grow.Ints().add(0);
            if (scale >= 0) {
                final double[] v = new double[n];
                for (int i = 0; i < n; i++) {
                    v[i] = o[i] == o[i + 1] ? 0 : new BigDecimal(new BigInteger(b, o[i], o[i + 1] - o[i]), scale).doubleValue();
                }
                return new Layout.Numbers(Column.of(v));
            }
            if (scale == -2) {
                final List<Layout> c = new ArrayList<>();
                for (int k = 0; k < 3; k++) {
                    final int[] v = new int[n];
                    for (int i = 0; i < n; i++) {
                        v[i] = Bytes.int4(b, 12 * i + 4 * k);
                    }
                    c.add(new Layout.Numbers(Column.of(DType.UINT32, v)));
                }
                return new Layout.Fields(List.of("months", "days", "milliseconds"), c, n, Meta.NONE);
            }
            return new Layout.Text(size >= 0 ? Spans.regular(n, size) : Spans.offsets(o), Column.of(DType.UINT8, b), raw, Meta.NONE);
        }
    }

    private static final class Enum extends Node {
        private final Layout words;
        private Grow.Ints of = new Grow.Ints();

        Enum(List<String> words) {
            this.words = Layout.strings(words);
        }

        @Override
        void read(Bytes.In in) {
            of.add((int) in.zigzag());
        }

        @Override
        Layout take() {
            final int[] c = of.array();
            of = new Grow.Ints();
            for (int k : c) {
                if (k < 0 || k >= words.length) {
                    throw new IllegalArgumentException("code " + k + " of a choice of " + words.length + ": the file is damaged");
                }
            }
            return new Layout.Coded(Index.of(c), words, Meta.NONE);
        }
    }

    /** Lists, and maps as lists of a key and a value. */
    private static final class Many extends Node {
        private final Node key;
        private final Node item;
        private Grow.Ints ends = new Grow.Ints().add(0);
        private int size;

        Many(Node key, Node item) {
            this.key = key;
            this.item = item;
        }

        @Override
        void read(Bytes.In in) {
            for (long n = in.zigzag(); n != 0; n = in.zigzag()) {
                if (n < 0) {
                    n = -n;
                    in.varint();
                }
                for (long i = 0; i < n; i++) {
                    if (key != null) {
                        key.read(in);
                    }
                    item.read(in);
                }
                size = Math.addExact(size, Math.toIntExact(n));
            }
            ends.add(size);
        }

        @Override
        Layout take() {
            final int[] o = ends.array();
            ends = new Grow.Ints().add(0);
            size = 0;
            final Layout c = item.take();
            return new Layout.Lists(Spans.offsets(o), key == null ? c : new Layout.Fields(List.of("key", "value"), List.of(key.take(), c), c.length, Meta.NONE));
        }
    }

    private static final class Row extends Node {
        private final List<String> names;
        private final List<Node> of;
        private final Meta meta;
        private int n;

        Row(List<String> names, List<Node> of, Meta meta) {
            this.names = names;
            this.of = of;
            this.meta = meta;
        }

        @Override
        void read(Bytes.In in) {
            for (Node f : of) {
                f.read(in);
            }
            n++;
        }

        @Override
        Layout take() {
            final int k = n;
            n = 0;
            return new Layout.Fields(names, of.stream().map(Node::take).toList(), k, meta);
        }
    }

    /** One of several schemas; a null among them is what is missing. */
    private static final class Choice extends Node {
        private final List<Node> of;
        private final int[] count;
        private Grow.Bytes tags = new Grow.Bytes();
        private Grow.Ints at = new Grow.Ints();

        /** null stands for the schema of nothing. */
        Choice(List<Node> of) {
            this.of = of;
            this.count = new int[of.size()];
        }

        @Override
        void read(Bytes.In in) {
            final int k = (int) in.zigzag();
            if (k < 0 || k >= of.size()) {
                throw new IllegalArgumentException("choice " + k + " of " + of.size() + ": the file is damaged");
            }
            tags.add(k);
            if (of.get(k) == null) {
                at.add(Index.NOWHERE);
            } else {
                of.get(k).read(in);
                at.add(count[k]++);
            }
        }

        @Override
        Layout take() {
            final byte[] t = tags.array();
            final int[] a = at.array();
            tags = new Grow.Bytes();
            at = new Grow.Ints();
            Arrays.fill(count, 0);
            final List<Layout> c = new ArrayList<>();
            final byte[] place = new byte[of.size()];
            for (int k = 0; k < place.length; k++) {
                place[k] = (byte) c.size();
                if (of.get(k) != null) {
                    c.add(of.get(k).take());
                }
            }
            if (c.isEmpty()) {
                return Layout.options(Index.of(a), new Layout.Nothing());
            }
            final boolean gaps = c.size() < of.size();
            if (c.size() == 1) {
                return gaps ? Layout.options(Index.of(a), c.get(0)) : c.get(0);
            }
            final Index there = Index.of(a);
            final Index present = there.valid();
            final byte[] kinds = new byte[present.length];
            final int[] in = new int[present.length];
            for (int i = 0; i < kinds.length; i++) {
                kinds[i] = place[t[present.at(i)]];
                in[i] = a[present.at(i)];
            }
            final Layout v = Layout.variants(kinds, Index.of(in), c, Meta.NONE);
            final Layout w = v instanceof Layout.Variants u ? Merge.simplify(u) : v;
            return gaps ? Layout.options(there.ranks(), w) : w;
        }
    }

    /** What a schema of nothing reads: nothing, so many times. */
    private static final class Gap extends Node {
        private int n;

        @Override
        void read(Bytes.In in) {
            n++;
        }

        @Override
        Layout take() {
            final int k = n;
            n = 0;
            return Layout.options(Index.constant(Index.NOWHERE, k), new Layout.Nothing());
        }
    }

    private static final class Schemas {
        private final Map<String, Object> named = new HashMap<>();
        private int deep;

        Node node(Object schema, String space) {
            if (++deep > 200) {
                throw new IllegalArgumentException("the schema has records inside themselves, of which there are no columns");
            }
            try {
                return switch (schema) {
                    case String s -> simple(s, space, null);
                    case List<?> l -> new Choice(new ArrayList<>(l.stream().map(k -> "null".equals(k) || k instanceof Map<?, ?> m && "null".equals(m.get("type")) ? null
                        : node(k, space)).toList()));
                    case Map<?, ?> m -> complex(m, space);
                    default -> throw new IllegalArgumentException("not a schema: " + schema);
                };
            } finally {
                deep--;
            }
        }

        private Node simple(String s, String space, Map<?, ?> m) {
            final String logical = m != null && m.get("logicalType") instanceof String l ? l : "";
            return switch (s) {
                case "null" -> new Gap();
                case "boolean" -> new Plain('b', DType.BOOL);
                case "int" -> new Plain('i', switch (logical) {
                    case "date" -> DType.datetime("D");
                    case "time-millis" -> DType.timedelta("ms");
                    default -> DType.INT32;
                });
                case "long" -> new Plain('l', switch (logical) {
                    case "time-micros" -> DType.timedelta("us");
                    case "timestamp-millis", "local-timestamp-millis" -> DType.datetime("ms");
                    case "timestamp-micros", "local-timestamp-micros" -> DType.datetime("us");
                    case "timestamp-nanos", "local-timestamp-nanos" -> DType.datetime("ns");
                    default -> DType.INT64;
                });
                case "float" -> new Plain('f', DType.FLOAT32);
                case "double" -> new Plain('d', DType.FLOAT64);
                case "bytes" -> new Words(true, -1, logical.equals("decimal") ? scale(m) : -1);
                case "string" -> new Words(false, -1, -1);
                default -> {
                    Object known = named.get(s.indexOf('.') < 0 && !space.isEmpty() ? space + "." + s : s);
                    known = known == null ? named.get(s) : known;
                    if (known == null) {
                        throw new IllegalArgumentException("the schema names a type that is nowhere, " + s);
                    }
                    yield node(known, space);
                }
            };
        }

        private static int scale(Map<?, ?> m) {
            return m.get("scale") instanceof Number n ? n.intValue() : 0;
        }

        private Node complex(Map<?, ?> m, String space) {
            if (!(m.get("type") instanceof String kind)) {
                return node(m.get("type"), space);
            }
            String in = space;
            if (m.get("name") instanceof String name && List.of("record", "error", "enum", "fixed").contains(kind)) {
                final int dot = name.lastIndexOf('.');
                in = dot >= 0 ? name.substring(0, dot) : m.get("namespace") instanceof String n ? n : space;
                named.put(in.isEmpty() || dot >= 0 ? name : in + "." + name, m);
            }
            switch (kind) {
                case "record", "error" -> {
                    final List<String> names = new ArrayList<>();
                    final List<Node> of = new ArrayList<>();
                    for (Object f : (List<?>) m.get("fields")) {
                        names.add((String) ((Map<?, ?>) f).get("name"));
                        of.add(node(((Map<?, ?>) f).get("type"), in));
                    }
                    final String name = (String) m.get("name");
                    return new Row(names, of, name == null ? Meta.NONE : Meta.named(name.substring(name.lastIndexOf('.') + 1)));
                }
                case "enum" -> {
                    return new Enum(((List<?>) m.get("symbols")).stream().map(Object::toString).toList());
                }
                case "array" -> {
                    return new Many(null, node(m.get("items"), in));
                }
                case "map" -> {
                    return new Many(new Words(false, -1, -1), node(m.get("values"), in));
                }
                case "fixed" -> {
                    final Object logical = m.get("logicalType");
                    return new Words(true, ((Number) m.get("size")).intValue(), "decimal".equals(logical) ? scale(m) : "duration".equals(logical) ? -2 : -1);
                }
                default -> {
                    return simple(kind, space, m);
                }
            }
        }
    }

    private record Block(long at, int size, int rows) {
    }

    static Sheaf read(Bytes.Source s) {
        if (!s.startsWith(MAGIC)) {
            throw new IllegalArgumentException(s.name + " is not an Avro file");
        }
        // the notes at the start are short, or as long as the schema is
        Bytes.In in = null;
        final Map<String, byte[]> meta = new LinkedHashMap<>();
        for (int room = 1 << 14;; room *= 4) {
            in = new Bytes.In(s.read(0, Math.min(s.size, room)));
            in.skip(4);
            meta.clear();
            try {
                for (long n = in.zigzag(); n != 0; n = in.zigzag()) {
                    if (n < 0) {
                        n = -n;
                        in.varint();
                    }
                    for (long i = 0; i < n; i++) {
                        final String k = in.text(Math.toIntExact(in.zigzag()));
                        meta.put(k, in.bytes(Math.toIntExact(in.zigzag())));
                    }
                }
                in.skip(16);
                break;
            } catch (IllegalArgumentException e) {
                if (room >= s.size) {
                    throw new IllegalArgumentException(s.name + " is cut short", e);
                }
            }
        }
        final String codec = meta.containsKey("avro.codec") ? new String(meta.get("avro.codec"), StandardCharsets.UTF_8) : "null";
        final Object schema = schema(meta.get("avro.schema"));
        final byte[] mark = Arrays.copyOfRange(in.data, in.at - 16, in.at);
        final List<Block> blocks = new ArrayList<>();
        long at = in.at;
        while (at < s.size) {
            final Bytes.In head = new Bytes.In(s.read(at, Math.min(20, s.size - at)));
            final long rows = head.zigzag();
            final long size = head.zigzag();
            if (rows < 0 || size < 0 || at + head.at + size + 16 > s.size) {
                throw new IllegalArgumentException(s.name + " is cut short, or damaged at byte " + at);
            }
            blocks.add(new Block(at + head.at, Math.toIntExact(size), Math.toIntExact(rows)));
            at += head.at + size;
            if (!Arrays.equals(s.read(at, 16), mark)) {
                throw new IllegalArgumentException(s.name + " is damaged: the mark after the block that ends at byte " + at + " is missing");
            }
            at += 16;
        }
        final int[] starts = Stored.starts(blocks.stream().mapToInt(Block::rows).toArray());
        final Type type = new Schemas().node(schema, "").take().type();
        final List<SoftReference<Layout>> read = new ArrayList<>();
        blocks.forEach(b -> read.add(new SoftReference<>(null)));
        final Stored.Piece piece = (k, wanted) -> {
            synchronized (read) {
                Layout x = read.get(k).get();
                if (x == null) {
                    final Block b = blocks.get(k);
                    Probe.read("rows", b.size);
                    final Bytes.In data = new Bytes.In(unpacked(s.read(b.at, b.size), codec));
                    final Node node = new Schemas().node(schema, "");
                    for (int i = 0; i < b.rows; i++) {
                        node.read(data);
                    }
                    x = node.take();
                    read.set(k, new SoftReference<>(x));
                }
                return x;
            }
        };
        final Map<String, String> said = new LinkedHashMap<>();
        Type to = type;
        boolean one = false;
        if (meta.containsKey(Stored.META)) {
            final Map<?, ?> m = (Map<?, ?>) Json.parse(new String(meta.get(Stored.META), StandardCharsets.UTF_8));
            to = Buffers.type(m.get("form"));
            one = Boolean.TRUE.equals(m.get("one"));
            if (m.get("about") instanceof Map<?, ?> a) {
                said.put(Stored.META, Json.text(a));
            }
        }
        final Type was = to;
        final int n = starts[starts.length - 1];
        // written from here, records of columns are the array itself; from elsewhere the records keep their name
        if (!one && to instanceof Type.Rec r) {
            final List<Layout> c = new ArrayList<>();
            final List<String> names = new ArrayList<>();
            for (int i = 0; i < r.types().size(); i++) {
                final int f = i;
                names.add(r.names() == null ? Integer.toString(i) : r.names().get(i));
                c.add(Stored.pieces(r.types().get(i), starts, names.get(i), (k, wanted) -> Stored.shaped(((Layout.Fields) piece.read(k, null)).contents.get(f),
                    r.types().get(f))));
            }
            if (!meta.containsKey(Stored.META) && !r.meta().isEmpty()) {
                said.put(Stored.META, Json.text(Map.of("parameters", r.meta().map())));
            }
            return Stored.sheaf(names, c, n, said);
        }
        return Stored.sheaf(List.of(""), List.of(Stored.pieces(was, starts, "", (k, wanted) -> Stored.shaped(piece.read(k, null), was))), n, said);
    }

    private static Object schema(byte[] b) {
        if (b == null) {
            throw new IllegalArgumentException("the file has no schema");
        }
        final String s = new String(b, StandardCharsets.UTF_8).strip();
        return s.startsWith("{") || s.startsWith("[") || s.startsWith("\"") ? Json.parse(s) : s;
    }

    private static byte[] unpacked(byte[] b, String codec) {
        return switch (codec) {
            case "null" -> b;
            case "deflate" -> Codec.decode("deflate", b, 0, b.length, -1);
            case "snappy" -> {
                final byte[] out = Codec.decode("snappy", b, 0, b.length - 4, -1);
                final CRC32 crc = new CRC32();
                crc.update(out);
                if ((int) crc.getValue() != Integer.reverseBytes(Bytes.int4(b, b.length - 4))) {
                    throw new IllegalArgumentException("a block is damaged: its checksum is not that of its bytes");
                }
                yield out;
            }
            case "zstandard" -> Codec.decode("zstd", b, 0, b.length, -1);
            case "xz" -> {
                try {
                    yield XzBlock.decodeAll(b, 0, b.length, Integer.MAX_VALUE - 8, null);
                } catch (java.util.zip.DataFormatException e) {
                    throw new IllegalArgumentException("a block is damaged: " + e.getMessage(), e);
                }
            }
            case "bzip2" -> Codec.decode("bzip2", b, 0, b.length, -1);
            default -> throw new IllegalArgumentException("blocks compressed by " + codec + " are not read here");
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Writer {
        private final Bytes.Out out = new Bytes.Out(1 << 16);
        private final java.util.Set<String> names = new java.util.HashSet<>();

        private static String safe(String s) {
            final String t = s.replaceAll("[^A-Za-z0-9_]", "_");
            return t.isEmpty() || Character.isDigit(t.charAt(0)) ? "_" + t : t;
        }

        private String name(String wanted) {
            String n = safe(wanted);
            for (int k = 2; !names.add(n); k++) {
                n = safe(wanted) + "_" + k;
            }
            return n;
        }

        private static Map<String, Object> said(String type, Object... more) {
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type);
            for (int i = 0; i < more.length; i += 2) {
                m.put((String) more[i], more[i + 1]);
            }
            return m;
        }

        Object schema(Type t) {
            return switch (t) {
                case Type.Unknown _ -> "null";
                case Type.Opt o when o.of() instanceof Type.Unknown -> "null";
                case Type.Opt o -> {
                    final List<Object> l = new ArrayList<>(List.of("null"));
                    if (schema(o.of()) instanceof List<?> many) {
                        l.addAll(many);
                    } else {
                        l.add(schema(o.of()));
                    }
                    yield l;
                }
                case Type.Uni u -> u.types().stream().map(this::schema).toList();
                case Type.Str s -> s.raw() ? "bytes" : "string";
                case Type.Cat c -> schema(c.of());
                case Type.ListOf l -> said("array", "items", schema(l.of()));
                case Type.Rec r -> {
                    final List<Object> fields = new ArrayList<>();
                    final java.util.Set<String> used = new java.util.HashSet<>();
                    final String name = name(r.meta().record() == null ? "row" : r.meta().record());
                    for (int i = 0; i < r.types().size(); i++) {
                        final String wanted = r.names() == null ? "_" + i : safe(r.names().get(i));
                        String f = wanted;
                        for (int k = 2; !used.add(f); k++) {
                            f = wanted + "_" + k;
                        }
                        final Map<String, Object> m = new LinkedHashMap<>();
                        m.put("name", f);
                        m.put("type", schema(r.types().get(i)));
                        fields.add(m);
                    }
                    yield said("record", "name", name, "fields", fields);
                }
                case Type.Num n -> {
                    final DType k = n.of();
                    if (k.kind == DType.Kind.DATETIME) {
                        yield switch (Arrow.stored(k).unit) {
                            case "D" -> said("int", "logicalType", "date");
                            case "us" -> said("long", "logicalType", "timestamp-micros");
                            case "ns" -> said("long", "logicalType", "timestamp-nanos");
                            default -> said("long", "logicalType", "timestamp-millis");
                        };
                    }
                    yield k.isBool() ? "boolean" : k.isFloat() ? k.bytes() < 8 ? "float" : "double" : k.isTime() || k.bytes() == 8 || k == DType.UINT32 ? "long" : "int";
                }
            };
        }

        /** What writes the element at a place. */
        IntConsumer put(Layout x) {
            final Layout y = x.now();
            return switch (y) {
                case Layout.Nothing _ -> i -> {
                };
                case Layout.Options o when o.content.now() instanceof Layout.Nothing -> i -> {
                };
                case Layout.Options o -> {
                    final boolean many = o.content.now() instanceof Layout.Variants;
                    final IntConsumer in = many ? choice((Layout.Variants) o.content.now(), 1) : put(o.content);
                    yield i -> {
                        final int p = o.index.at(i);
                        if (p < 0) {
                            out.zigzag(0);
                        } else {
                            if (!many) {
                                out.zigzag(1);
                            }
                            in.accept(p);
                        }
                    };
                }
                case Layout.Variants v -> choice(v, 0);
                case Layout.Text t -> i -> out.zigzag(t.spans.length(i)).bytes(t.data(), t.spans.lo(i), t.spans.length(i));
                case Layout.Coded c -> {
                    final IntConsumer in = put(c.dictionary);
                    yield i -> in.accept(c.codes.at(i));
                }
                case Layout.Lists l -> {
                    final IntConsumer in = put(l.content);
                    yield i -> {
                        final int n = l.spans.length(i);
                        if (n > 0) {
                            out.zigzag(n);
                            for (int k = l.spans.lo(i); k < l.spans.hi(i); k++) {
                                in.accept(k);
                            }
                        }
                        out.zigzag(0);
                    };
                }
                case Layout.Fields r -> {
                    final List<IntConsumer> in = r.contents.stream().map(this::put).toList();
                    yield i -> in.forEach(f -> f.accept(i));
                }
                case Layout.Numbers n -> {
                    final DType t = n.column.type;
                    if (t.isBool()) {
                        final byte[] f = n.column.flags();
                        yield i -> out.u1(f[i]);
                    }
                    if (t.isFloat()) {
                        final double[] d = n.column.doubles();
                        yield t.bytes() < 8 ? i -> out.i4(Float.floatToRawIntBits((float) d[i])) : i -> out.f8(d[i]);
                    }
                    Column c = n.column;
                    if (t.isTime()) {
                        final DType u = Arrow.stored(t);
                        c = c.cast(u.unit.equals("s") && t.kind == DType.Kind.DATETIME ? DType.datetime("ms") : u).cast(DType.INT64);
                    }
                    final long[] w = t == DType.UINT64 ? (long[]) c.cells() : c.cast(DType.INT64).longs();
                    yield i -> out.zigzag(w[i]);
                }
                case Layout.Later _ -> throw new IllegalStateException();
            };
        }

        private IntConsumer choice(Layout.Variants v, int first) {
            final List<IntConsumer> in = v.contents.stream().map(this::put).toList();
            return i -> {
                out.zigzag(v.tags[i] + first);
                in.get(v.tags[i]).accept(v.index.at(i));
            };
        }
    }

    /** Whether the types that stand for each other in a union are different ones in Avro. */
    private static boolean fits(Type t) {
        return switch (t) {
            case Type.Uni u -> {
                final java.util.Set<String> seen = new java.util.HashSet<>();
                boolean ok = true;
                for (Type p : u.types()) {
                    final Object s = new Writer().schema(p);
                    ok &= fits(p) && !(s instanceof List<?>) && seen.add(s instanceof Map<?, ?> m ? m.get("type").equals("record") ? "record " + seen.size() : (String) m.get("type")
                        : (String) s) && !(p instanceof Type.Num n && n.of().isComplex());
                }
                yield ok;
            }
            case Type.Opt o -> fits(o.of());
            case Type.ListOf l -> fits(l.of());
            case Type.Rec r -> r.types().stream().allMatch(Avro::fits);
            default -> true;
        };
    }

    static void write(Sheaf x, OutputStream to, String codec) throws IOException {
        final String name = switch (codec) {
            case "none", "null" -> "null";
            case "zstd", "zstandard" -> "zstandard";
            case "deflate", "gzip" -> "deflate";
            case "snappy" -> "snappy";
            default -> throw new IllegalArgumentException("no compression '" + codec + "' in an Avro file: none, deflate, snappy or zstd");
        };
        final Stored.Table t = Stored.table(x, fits(x.type()));
        final boolean one = t.names().equals(List.of("")) && t.columns().size() == 1;
        final boolean tuple = t.about() != null && Json.parse(t.about()) instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("tuple"));
        final Layout all = one ? t.columns().get(0).now() : new Layout.Fields(tuple ? null : t.names(), t.columns(), t.rows(),
            x.layout().now().meta);
        final Writer w = new Writer();
        final Object schema = w.schema(all.type());
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("form", Buffers.form(all.type()));
        if (one) {
            said.put("one", true);
        }
        if (t.about() != null) {
            said.put("about", Json.parse(t.about()));
        }
        final byte[] mark = new byte[16];
        final long h = com.sphere.core.commands.components.rootview.XxHash64.hash(Json.text(schema).getBytes(StandardCharsets.UTF_8), 0, 1, t.rows());
        for (int k = 0; k < 16; k++) {
            mark[k] = (byte) ((h ^ 0x5DEECE66DL * (k + 1)) >>> 3 * k);
        }
        final Bytes.Out head = new Bytes.Out();
        head.text(MAGIC).zigzag(3);
        for (Map.Entry<String, String> e : Map.of("avro.schema", Json.text(schema), "avro.codec", name, Stored.META, Json.text(said)).entrySet()) {
            final byte[] k = e.getKey().getBytes(StandardCharsets.UTF_8);
            final byte[] v = e.getValue().getBytes(StandardCharsets.UTF_8);
            head.zigzag(k.length).bytes(k).zigzag(v.length).bytes(v);
        }
        to.write(head.zigzag(0).bytes(mark).done());
        final IntConsumer put = w.put(all);
        int from = 0;
        for (int i = 0; i < all.length; i++) {
            put.accept(i);
            if (w.out.size > 1 << 18 || i == all.length - 1) {
                byte[] b = w.out.done();
                w.out.size = 0;
                if (name.equals("snappy")) {
                    final CRC32 crc = new CRC32();
                    crc.update(b);
                    b = new Bytes.Out(b.length).bytes(Codec.encode("snappy", b, 0, b.length)).i4(Integer.reverseBytes((int) crc.getValue())).done();
                } else if (!name.equals("null")) {
                    b = Codec.encode(name.equals("zstandard") ? "zstd" : "deflate", b, 0, b.length);
                }
                to.write(new Bytes.Out(b.length + 40).zigzag(i + 1 - from).zigzag(b.length).bytes(b).bytes(mark).done());
                from = i + 1;
            }
        }
    }
}
