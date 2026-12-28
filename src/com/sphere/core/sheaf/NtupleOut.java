package com.sphere.core.sheaf;

import com.sphere.Sphere;
import com.sphere.core.commands.components.rootview.XxHash64;
import com.sphere.core.rootio.RFileWriter;
import com.sphere.core.rootio.Streamers;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.Deflater;

/**
 * Arrays written as RNTuples, the new format of ROOT, some entries at a time: an array that is itself read from a file goes
 * from one to the other without ever being whole in memory. Each column is kept in the way that turns out smaller on its first
 * page. Lists of records may also show their fields as columns of their own ({@code nMuon}, {@code Muon_pt}): these are other
 * views of the same pages, and take no room.
 */
final class NtupleOut {

    private NtupleOut() {
    }

    /** How a file is written: what it is packed with, the bytes of a cluster and of a page, whether lists also show as columns, a text. */
    record Style(String codec, long cluster, int page, boolean flat, String text) {
        static final Style USUAL = new Style("zstd", 64 << 20, 1 << 18, false, "");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Types
    // ------------------------------------------------------------------------------------------------------------------

    /** The type of C++ of some elements; null for records, which have a class only there, and what has some in it. */
    private static String cpp(Type t) {
        return switch (t) {
            case Type.Unknown _ -> "std::byte";
            case Type.Num n when n.of().isTime() -> "std::int64_t";
            case Type.Num n when n.of().isFloat() -> n.of().bytes() == 8 ? "double" : "float";
            case Type.Num n when n.of().isBool() -> "bool";
            case Type.Num n -> "std::" + n.of().name() + "_t";
            case Type.Str s -> s.raw() ? "std::vector<std::byte>" : "std::string";
            case Type.ListOf l -> {
                final String s = cpp(l.of());
                // an array of none is not one there
                yield s == null ? null : l.size() <= 0 ? "std::vector<" + s + ">" : "std::array<" + s + "," + l.size() + ">";
            }
            // one of several types may be none of them
            case Type.Opt o when o.of() instanceof Type.Uni u -> cpp(u);
            case Type.Opt o -> {
                final String s = cpp(o.of());
                yield s == null ? null : "std::optional<" + s + ">";
            }
            case Type.Rec r when r.names() == null && !r.types().isEmpty() -> several("std::tuple<", r.types());
            case Type.Rec _ -> null;
            case Type.Uni u -> several("std::variant<", u.types());
            case Type.Cat c -> cpp(c.of());
        };
    }

    private static String several(String what, List<Type> of) {
        final List<String> s = new ArrayList<>();
        for (Type t : of) {
            final String c = cpp(t);
            if (c == null) {
                return null;
            }
            s.add(c);
        }
        return what + String.join(",", s) + ">";
    }

    /** Whether one of several types can be told by the format: each has to have a name. */
    private static boolean choices(Type t) {
        return switch (t) {
            case Type.Uni u -> cpp(u) != null;
            case Type.ListOf l -> choices(l.of());
            case Type.Opt o -> choices(o.of());
            case Type.Cat c -> choices(c.of());
            case Type.Rec r -> r.types().stream().allMatch(NtupleOut::choices);
            default -> true;
        };
    }

    /** What elements of a type are once read back, by those who have nothing but the file. */
    private static Type read(Type t) {
        return switch (t) {
            case Type.Unknown _ -> new Type.Num(DType.UINT8, Meta.NONE);
            case Type.Num n when n.of().isTime() -> new Type.Num(DType.INT64, Meta.NONE);
            case Type.Num n when n.of().isFloat() && n.of().bytes() == 2 -> new Type.Num(DType.FLOAT32, Meta.NONE);
            case Type.Num n -> new Type.Num(n.of(), Meta.NONE);
            case Type.Str s -> new Type.Str(s.raw(), Meta.NONE);
            case Type.ListOf l -> new Type.ListOf(cpp(l.of()) == null || l.size() == 0 ? Type.VAR : l.size(), read(l.of()), Meta.NONE);
            case Type.Opt o when o.of() instanceof Type.Uni u -> read(u);
            case Type.Opt o when cpp(o.of()) == null -> new Type.ListOf(Type.VAR, read(o.of()), Meta.NONE);
            case Type.Opt o -> Type.option(read(o.of()));
            case Type.Rec r -> new Type.Rec(r.names() == null ? null : clean(r.names()), r.types().stream().map(NtupleOut::read).toList(), Meta.NONE);
            case Type.Uni u -> Type.option(new Type.Uni(u.types().stream().map(NtupleOut::read).toList(), Meta.NONE));
            case Type.Cat c -> read(c.of());
        };
    }

    /** Names the format takes: some characters have a meaning there, and no name is empty or there twice. */
    private static List<String> clean(List<String> names) {
        final List<String> out = new ArrayList<>();
        final Set<String> had = new HashSet<>();
        for (String s : names) {
            String c = s.replaceAll("[./\\\\ \\p{Cntrl}]", "_");
            c = c.isEmpty() ? "values" : c.startsWith(":") ? "_" + c.substring(1) : c;
            String free = c;
            for (int k = 2; !had.add(free); k++) {
                free = c + "_" + k;
            }
            out.add(free);
        }
        return out;
    }

    /** Elements as they were before they were written, from what is read back. */
    private static Layout back(Layout x, Type t) {
        if (x.type().equals(t)) {
            return x;
        }
        if (x instanceof Layout.Later l && !l.isRead()) {
            return l.changed(t, y -> back(y, t));
        }
        final Layout y = x.now();
        return switch (t) {
            case Type.ListOf l -> {
                final Layout.Lists p = (Layout.Lists) y;
                final Spans s = l.size() == Type.VAR ? p.spans.toRagged() : p.spans.count == 0 ? Spans.regular(0, l.size()) : p.spans.toRegular();
                yield new Layout.Lists(s, back(s.count == 0 && s.isRegular() ? p.content.take(Index.identity(0)) : p.content, l.of()), l.meta());
            }
            case Type.Opt o when o.of() instanceof Type.Uni u -> {
                final Layout.Options p = (Layout.Options) y;
                yield Layout.options(p.index, back(p.content, u), o.meta());
            }
            case Type.Opt o when cpp(o.of()) == null -> {
                final Layout.Lists p = (Layout.Lists) y;
                yield Layout.options(Index.fill(p.length, i -> p.spans.length(i) == 0 ? Index.NOWHERE : p.spans.lo(i)), back(p.content, o.of()), o.meta());
            }
            case Type.Opt o -> {
                final Layout.Options p = (Layout.Options) y;
                yield Layout.options(p.index, back(p.content, o.of()), o.meta());
            }
            case Type.Rec r -> {
                final Layout.Fields p = (Layout.Fields) y;
                final List<Layout> c = new ArrayList<>();
                for (int i = 0; i < r.types().size(); i++) {
                    c.add(back(p.contents.get(i), r.types().get(i)));
                }
                yield new Layout.Fields(r.names(), c, p.length, r.meta());
            }
            case Type.Uni u -> {
                // a choice may have no value at all there; what was missing around it is already apart
                final Layout.Variants v = (Layout.Variants) (y instanceof Layout.Options p ? p.present().now() : y);
                final List<Layout> c = new ArrayList<>();
                for (int k = 0; k < u.types().size(); k++) {
                    c.add(back(v.contents.get(k), u.types().get(k)));
                }
                yield Layout.variants(v.tags, v.index, c, u.meta());
            }
            case Type.Cat c -> Stored.shaped(back(y, c.of()), c);
            default -> Stored.shaped(y, t);
        };
    }

    /** The array some columns were written from, by the note that goes with them. */
    static Sheaf restored(List<String> names, List<Layout> columns, int rows, String note) {
        if (!(Json.parse(note) instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("the note of the file cannot be read");
        }
        final int n = m.get("columns") instanceof Number k ? Math.min(k.intValue(), columns.size()) : columns.size();
        final List<String> as = new ArrayList<>(names.subList(0, n));
        if (m.get("names") instanceof List<?> l && l.size() == n) {
            for (int i = 0; i < n; i++) {
                as.set(i, l.get(i).toString());
            }
        }
        final List<Layout> c = new ArrayList<>(columns.subList(0, n));
        if (m.get("types") instanceof Map<?, ?> types) {
            types.forEach((k, form) -> {
                final int i = Integer.parseInt(k.toString());
                c.set(i, back(c.get(i), Buffers.type(form)));
            });
        }
        return Stored.sheaf(as, c, rows, m.get("about") == null ? Map.of() : Map.of(Stored.META, m.get("about").toString()));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Fields and their columns
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Field {
        final String name;
        final Type of;
        final String type;
        final int role;
        final long repeat;
        final String text;
        final Field parent;
        final List<Field> in = new ArrayList<>();
        final List<Col> columns = new ArrayList<>();
        /** What it is another view of. */
        Field source;
        int id;

        Field(Field parent, String name, Type of, String type, int role, long repeat) {
            this.parent = parent;
            this.name = name;
            this.of = of;
            this.type = type == null ? "" : type;
            this.role = role;
            this.repeat = repeat;
            this.text = of != null && of.meta().get("__doc__") instanceof String s ? s : "";
            if (parent != null) {
                parent.in.add(this);
            }
        }
    }

    /** A column, and the elements of it that wait to be written. */
    private static final class Col {
        final Field field;
        /** Its kind as it is, and in bytes by weight; the one it has once that is known. */
        final int plain;
        final int split;
        int kind = -1;
        int id;
        byte[] data = new byte[0];
        int n;
        long before;
        final List<Page> pages = new ArrayList<>();

        Col(Field field, int plain, int split) {
            this.field = field;
            this.plain = plain;
            this.split = split;
            field.columns.add(this);
        }

        int width() {
            return plain == 0 || plain == 0x10 ? plain == 0 ? 1 : 12 : Ntuples.BITS[plain] / 8;
        }

        void put(byte[] bytes, int elements) {
            data = bytes;
            n = elements;
        }
    }

    private static final class Page {
        final Col of;
        final int from;
        final int n;
        byte[] packed;
        /** How many bytes it takes once packed, without its checksum. */
        int stored;
        long hash;
        long at;

        Page(Col of, int from, int n) {
            this.of = of;
            this.from = from;
            this.n = n;
        }
    }

    private static Field field(Field parent, String name, Type t) {
        final String s = cpp(t);
        return switch (t) {
            case Type.Unknown _ -> leaf(new Field(parent, name, t, s, 0, 0), 0x01, 0x01);
            case Type.Num n -> {
                final Field f = new Field(parent, name, t, s, 0, 0);
                final DType d = n.of();
                if (d.isTime()) {
                    yield leaf(f, 0x09, 0x15);
                }
                if (d.isFloat()) {
                    yield leaf(f, d.bytes() == 2 ? 0x0B : d.bytes() == 4 ? 0x0C : 0x0D, d.bytes() == 2 ? 0x17 : d.bytes() == 4 ? 0x18 : 0x19);
                }
                yield switch (d.name()) {
                    case "bool" -> leaf(f, 0x00, 0x00);
                    case "int8" -> leaf(f, 0x03, 0x03);
                    case "uint8" -> leaf(f, 0x04, 0x04);
                    case "int16" -> leaf(f, 0x05, 0x11);
                    case "uint16" -> leaf(f, 0x06, 0x12);
                    case "int32" -> leaf(f, 0x07, 0x13);
                    case "uint32" -> leaf(f, 0x08, 0x14);
                    case "int64" -> leaf(f, 0x09, 0x15);
                    default -> leaf(f, 0x0A, 0x16);
                };
            }
            case Type.Str r when !r.raw() -> leaf(leaf(new Field(parent, name, t, s, 0, 0), 0x0E, 0x1A), 0x02, 0x02);
            case Type.Str _ -> {
                final Field f = leaf(new Field(parent, name, t, s, 1, 0), 0x0E, 0x1A);
                leaf(new Field(f, "_0", null, "std::byte", 0, 0), 0x01, 0x01);
                yield f;
            }
            case Type.ListOf l when l.size() > 0 && s != null -> {
                final Field f = new Field(parent, name, t, s, 0, l.size());
                field(f, "_0", l.of());
                yield f;
            }
            case Type.ListOf l -> collection(new Field(parent, name, t, s, 1, 0), l.of());
            case Type.Opt o when o.of() instanceof Type.Uni u -> choice(new Field(parent, name, t, s, 3, 0), u);
            case Type.Opt o -> collection(new Field(parent, name, t, s, 1, 0), o.of());
            case Type.Rec r -> {
                final Field f = new Field(parent, name, t, s, 2, 0);
                final List<String> names = r.names() == null ? null : clean(r.names());
                for (int i = 0; i < r.types().size(); i++) {
                    field(f, names == null ? "_" + i : names.get(i), r.types().get(i));
                }
                yield f;
            }
            case Type.Uni u -> choice(new Field(parent, name, t, s, 3, 0), u);
            case Type.Cat c -> field(parent, name, c.of());
        };
    }

    private static Field choice(Field f, Type.Uni u) {
        leaf(f, 0x10, 0x10);
        for (int i = 0; i < u.types().size(); i++) {
            field(f, "_" + i, u.types().get(i));
        }
        return f;
    }

    private static Field leaf(Field f, int plain, int split) {
        new Col(f, plain, split);
        return f;
    }

    private static Field collection(Field f, Type of) {
        leaf(f, 0x0E, 0x1A);
        field(f, "_0", of);
        return f;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The elements of a cluster
    // ------------------------------------------------------------------------------------------------------------------

    private static byte[] ends(int n, java.util.function.IntUnaryOperator size) {
        final int[] at = new int[n];
        int sum = 0;
        for (int i = 0; i < n; i++) {
            sum = Math.addExact(sum, size.applyAsInt(i));
            at[i] = sum;
        }
        return Bytes.of(at);
    }

    /** Gives the columns of a field what they have of some elements. */
    private static void put(Field f, Layout x) {
        final Layout y = x.now();
        final int n = y.length;
        if (y instanceof Layout.Coded c) {
            put(f, c.decoded());
            return;
        }
        final Type t = f.of instanceof Type.Cat c ? c.of() : f.of;
        switch (t) {
            case Type.Unknown _ -> f.columns.get(0).put(new byte[0], 0);
            case Type.Num _ -> f.columns.get(0).put(Bytes.of(((Layout.Numbers) y).column.force()), n);
            case Type.Str s -> {
                final Layout.Text w = (Layout.Text) y;
                final Layout.Lists p = new Layout.Lists(w.spans, new Layout.Numbers(w.chars)).packed();
                f.columns.get(0).put(ends(n, p.spans::length), n);
                final byte[] chars = (byte[]) ((Layout.Numbers) p.content.now()).column.cells();
                (s.raw() ? f.in.get(0).columns.get(0) : f.columns.get(1)).put(chars, chars.length);
            }
            case Type.ListOf _ -> {
                final Layout.Lists p = ((Layout.Lists) y).packed();
                if (f.role == 1) {
                    f.columns.get(0).put(ends(n, p.spans::length), n);
                }
                put(f.in.get(0), p.content);
            }
            case Type.Opt o when o.of() instanceof Type.Uni -> choices(f, ((Layout.Options) y).index, ((Layout.Options) y).content);
            case Type.Opt _ -> {
                final Layout.Options p = (Layout.Options) y;
                f.columns.get(0).put(ends(n, i -> p.index.at(i) >= 0 ? 1 : 0), n);
                put(f.in.get(0), p.present());
            }
            case Type.Rec _ -> {
                for (int i = 0; i < f.in.size(); i++) {
                    put(f.in.get(i), ((Layout.Fields) y).contents.get(i));
                }
            }
            case Type.Uni _ -> choices(f, Index.identity(n), y);
            default -> throw new IllegalStateException();
        }
    }

    /** Which type each value has and its place among those of that type; none is written as a type before the first. */
    private static void choices(Field f, Index of, Layout content) {
        final Layout.Variants v = ((Layout.Variants) content.take(of.present()).now()).packed();
        final Bytes.Out out = new Bytes.Out(12 * of.length);
        for (int i = 0, k = 0; i < of.length; i++) {
            if (of.at(i) < 0) {
                out.i8(0).i4(0);
            } else {
                out.i8(v.index.at(k)).i4(v.tags[k] + 1);
                k++;
            }
        }
        f.columns.get(0).put(out.done(), of.length);
        for (int k = 0; k < f.in.size(); k++) {
            put(f.in.get(k), v.contents.get(k));
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Pages
    // ------------------------------------------------------------------------------------------------------------------

    /** Some elements of a column as a kind of column keeps them, not packed yet. */
    private static byte[] kept(Col c, int kind, int from, int n) {
        final int w = c.width();
        if (kind == 0) {
            final byte[] out = new byte[(n + 7) / 8];
            for (int i = 0; i < n; i++) {
                out[i >> 3] |= (byte) (c.data[from + i] << (i & 7));
            }
            return out;
        }
        if (kind == c.plain) {
            return Arrays.copyOfRange(c.data, from * w, (from + n) * w);
        }
        if (c.field.columns.get(0) == c && kind == 0x1A) {
            // what each one adds to the one before; the first of a page is as it is
            final Bytes.Out d = new Bytes.Out(4 * n);
            int last = 0;
            for (int i = 0; i < n; i++) {
                final int v = Bytes.int4(c.data, 4 * (from + i));
                d.i4(v - last);
                last = v;
            }
            return Pages.scattered(d.data, 0, n, 4);
        }
        if (kind == 0x11 || kind == 0x13 || kind == 0x15) {
            // the sign goes to the last bit, so that small numbers are small
            final byte[] z = new byte[n * w];
            for (int i = 0; i < n; i++) {
                final int p = (from + i) * w;
                final long v = w == 2 ? (short) (c.data[p] & 0xFF | c.data[p + 1] << 8) : w == 4 ? Bytes.int4(c.data, p) : Bytes.long8(c.data, p);
                final long u = v << 1 ^ v >> 63;
                for (int k = 0; k < w; k++) {
                    z[i * w + k] = (byte) (u >>> 8 * k);
                }
            }
            return Pages.scattered(z, 0, n, w);
        }
        return Pages.scattered(c.data, from * w, n, w);
    }

    /** Bytes in the blocks of ROOT, each behind nine bytes that say how it is packed; as they are when that is not longer. */
    private static byte[] packed(byte[] b, String codec) {
        if (codec.equals("none") || b.length < 16) {
            return b;
        }
        final Bytes.Out out = new Bytes.Out(b.length / 2 + 32);
        for (int at = 0; at < b.length; at += 0xFFFFFF) {
            final int n = Math.min(0xFFFFFF, b.length - at);
            final byte[] z;
            switch (codec) {
                case "zstd" -> {
                    z = Codec.encode("zstd", b, at, n);
                    out.u1('Z').u1('S').u1(1);
                }
                case "lz4" -> {
                    final byte[] l = Codec.encode("lz4", b, at, n);
                    // its checksum goes first
                    z = ByteBuffer.allocate(l.length + 8).putLong(XxHash64.hash(l, 0, l.length, 0)).put(l).array();
                    out.u1('L').u1('4').u1(1);
                }
                default -> {
                    final Bytes.Out o = new Bytes.Out(n / 2 + 64);
                    final byte[] some = new byte[1 << 14];
                    try (Deflater d = new Deflater(1)) {
                        d.setInput(b, at, n);
                        d.finish();
                        while (!d.finished()) {
                            o.bytes(some, 0, d.deflate(some));
                        }
                    }
                    z = o.done();
                    out.u1('Z').u1('L').u1(8);
                }
            }
            if (z.length > 0xFFFFFF) {
                return b;
            }
            out.u2(z.length & 0xFFFF).u1(z.length >>> 16).u2(n & 0xFFFF).u1(n >>> 16).bytes(z);
            if (out.size >= b.length) {
                return b;
            }
        }
        return out.done();
    }

    private static int setting(String codec) {
        return switch (codec) {
            case "none" -> 0;
            case "zlib" -> 101;
            case "lz4" -> 404;
            case "zstd" -> 505;
            default -> throw new IllegalArgumentException("a file of ROOT is packed with zstd, lz4, zlib or none here, not with '" + codec + "'");
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The file
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Blobs {
        private final RFileWriter out;
        private final List<Page> waiting = new ArrayList<>();
        private int bytes;

        Blobs(RFileWriter out) {
            this.out = out;
        }

        /** An envelope: what it is and how long, what it says, its checksum. Gives where it is, how long it is there and unpacked. */
        long[] envelope(int kind, Bytes.Out what, String codec, long[] hash) throws IOException {
            final Bytes.Out e = new Bytes.Out(what.size + 16).i8((long) (what.size + 16) << 16 | kind).bytes(what.data, 0, what.size);
            hash[0] = Xxh3.hash(e.data, 0, e.size);
            final byte[] all = e.i8(hash[0]).done();
            final byte[] b = packed(all, codec);
            return new long[] {out.writeBlob(b), b.length, all.length};
        }

        void page(Page p) throws IOException {
            waiting.add(p);
            bytes += p.packed.length + 8;
            if (bytes > 1 << 25) {
                flush();
            }
        }

        void flush() throws IOException {
            if (waiting.isEmpty()) {
                return;
            }
            final Bytes.Out o = new Bytes.Out(bytes);
            for (Page p : waiting) {
                p.at = o.size;
                o.bytes(p.packed).i8(p.hash);
            }
            final long at = out.writeBlob(o.done());
            for (Page p : waiting) {
                p.at += at;
                p.packed = Arrays.copyOf(p.packed, 0);
            }
            waiting.clear();
            bytes = 0;
        }
    }

    private static Bytes.Out text(Bytes.Out o, String s) {
        final byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return o.i4(b.length).bytes(b);
    }

    /** Something in a frame, which says how long it is. */
    private static void record(Bytes.Out o, Runnable body) {
        final int at = o.size;
        o.i8(0);
        body.run();
        size(o, at, o.size - at);
    }

    private static void size(Bytes.Out o, int at, long n) {
        for (int k = 0; k < 8; k++) {
            o.data[at + k] = (byte) (n >>> 8 * k);
        }
    }

    private static <T> void list(Bytes.Out o, List<T> of, java.util.function.Consumer<T> item) {
        final int at = o.size;
        o.i8(0).i4(of.size());
        of.forEach(item);
        size(o, at, -(long) (o.size - at));
    }

    private static <T> void records(Bytes.Out o, List<T> of, java.util.function.Consumer<T> item) {
        list(o, of, x -> record(o, () -> item.accept(x)));
    }

    /** The columns the file has besides: how many elements each list of records has, and their fields as lists of their own. */
    private static List<Field> views(List<Field> top) {
        final List<Field> out = new ArrayList<>();
        final Set<String> names = new HashSet<>();
        top.forEach(f -> names.add(f.name));
        for (Field f : top) {
            final boolean list = f.of instanceof Type.ListOf && f.role == 1 && f.in.get(0).of instanceof Type.Rec r && r.names() != null;
            if (!list && !(f.of instanceof Type.Rec r && r.names() != null)) {
                continue;
            }
            if (list && names.add("n" + f.name)) {
                final Field n = new Field(null, "n" + f.name, null, "ROOT::RNTupleCardinality<std::uint32_t>", 0, 0);
                n.source = f;
                n.columns.add(f.columns.get(0));
                out.add(n);
            }
            for (Field m : list ? f.in.get(0).in : f.in) {
                final String name = f.name + "_" + m.name;
                if (!names.add(name)) {
                    continue;
                }
                if (list) {
                    final Field v = new Field(null, name, null, m.type.isEmpty() ? "" : "std::vector<" + m.type + ">", 1, 0);
                    v.source = f;
                    v.columns.add(f.columns.get(0));
                    view(v, "_0", m);
                    out.add(v);
                } else {
                    out.add(view(null, name, m));
                }
            }
        }
        return out;
    }

    private static Field view(Field parent, String name, Field m) {
        final Field v = new Field(parent, name, null, m.type, m.role, m.repeat);
        v.source = m;
        v.columns.addAll(m.columns);
        m.in.forEach(c -> view(v, c.name, c));
        return v;
    }

    /** Writes an array to a new file, or as one more object of a file there is. */
    static void write(Sheaf x, Path path, String name, boolean append, Style style) throws IOException {
        final int code = setting(style.codec);
        Stored.Table table = Stored.table(x, true);
        if (!table.columns().stream().allMatch(c -> choices(c.type()))) {
            final List<Layout> other = Stored.table(x, false).columns();
            final List<Layout> c = new ArrayList<>(table.columns());
            for (int i = 0; i < c.size(); i++) {
                c.set(i, choices(c.get(i).type()) ? c.get(i) : other.get(i));
            }
            table = new Stored.Table(table.names(), c, table.rows(), table.about());
        }
        final List<String> names = clean(table.names());
        final List<Field> top = new ArrayList<>();
        final Map<String, Object> types = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            final Type t = table.columns().get(i).type();
            top.add(field(null, names.get(i), t));
            if (!read(t).equals(t)) {
                types.put(Integer.toString(i), Buffers.form(t));
            }
        }
        final List<Field> views = style.flat ? views(top) : List.of();
        final Map<String, Object> note = new LinkedHashMap<>();
        if (!names.equals(table.names())) {
            note.put("names", table.names());
        }
        if (!types.isEmpty()) {
            note.put("types", types);
        }
        if (table.about() != null) {
            note.put("about", table.about());
        }
        if (!note.isEmpty() || !views.isEmpty()) {
            note.put("columns", names.size());
        }
        // fields one level after another, each after the one it is in
        final List<Field> fields = new ArrayList<>(top);
        fields.addAll(views);
        for (int i = 0; i < fields.size(); i++) {
            fields.get(i).id = i;
            fields.addAll(fields.get(i).in);
        }
        final List<Col> columns = new ArrayList<>();
        for (Field f : fields) {
            if (f.source == null) {
                for (Col c : f.columns) {
                    c.id = columns.size();
                    columns.add(c);
                }
            }
        }
        final String file = path.getFileName().toString();
        final RFileWriter w = append ? RFileWriter.update(path, file) : new RFileWriter(path, file, "", Sphere.ROOT_FILE_VERSION, code,
            Streamers.write(List.of(), 64, 0), 64);
        boolean done = false;
        try {
            final Blobs blobs = new Blobs(w);
            final List<int[]> clusters = new ArrayList<>();
            final Bytes.Out pages = new Bytes.Out();
            final int n = table.rows();
            long rows = 1000;
            for (int from = 0; from < n;) {
                final int to = (int) Math.min(n, from + rows);
                long bytes = 0;
                for (int i = 0; i < top.size(); i++) {
                    put(top.get(i), table.columns().get(i).slice(from, to));
                }
                for (Col c : columns) {
                    bytes += c.data.length;
                }
                // the first entries tell how many go together
                final long better = Math.max(1, (long) (style.cluster * (double) (to - from) / Math.max(1, bytes)));
                if (from == 0 && rows == 1000 && to < n && better > 2000) {
                    rows = better;
                    continue;
                }
                rows = better;
                cluster(columns, blobs, style);
                list(pages, columns, c -> list(pages, c));
                clusters.add(new int[] {from, to - from});
                from = to;
            }
            blobs.flush();
            finish(w, blobs, fields, columns, clusters, pages, name, style, note, n, code);
            w.close();
            done = true;
        } finally {
            if (!done) {
                w.abandon();
            }
        }
    }

    /** The pages of the elements that wait. */
    private static void cluster(List<Col> columns, Blobs blobs, Style style) throws IOException {
        final List<Page> all = new ArrayList<>();
        for (Col c : columns) {
            c.pages.clear();
            final int most = Math.max(1, style.page / c.width() * (c.plain == 0 ? 8 : 1));
            for (int from = 0; from < c.n; from += most) {
                final Page p = new Page(c, from, Math.min(most, c.n - from));
                c.pages.add(p);
                all.add(p);
            }
        }
        Par.loop(columns.size(), 1, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                final Col c = columns.get(i);
                if (c.kind < 0 && c.n > 0) {
                    final int n = Math.min(c.n, (1 << 16) / c.width());
                    c.kind = c.plain == c.split || style.codec.equals("none") || packed(kept(c, c.plain, 0, n), style.codec).length <= packed(kept(c, c.split, 0, n),
                        style.codec).length ? c.plain : c.split;
                }
            }
        });
        // some at a time, so that no more than these are there twice
        for (int from = 0; from < all.size(); from += 64) {
            final List<Page> some = all.subList(from, Math.min(all.size(), from + 64));
            Par.loop(some.size(), 1, (lo, hi) -> {
                for (int i = lo; i < hi; i++) {
                    final Page p = some.get(i);
                    p.packed = packed(kept(p.of, p.of.kind, p.from, p.n), style.codec);
                    p.stored = p.packed.length;
                    p.hash = Xxh3.hash(p.packed, 0, p.stored);
                }
            });
            for (Page p : some) {
                blobs.page(p);
            }
        }
        blobs.flush();
        for (Col c : columns) {
            c.data = new byte[0];
        }
    }


    private static void list(Bytes.Out o, Col c) {
        final int at = o.size;
        o.i8(0).i4(c.pages.size());
        for (Page p : c.pages) {
            // fewer than none: there is a checksum behind it
            o.i4(-p.n).i4(p.stored).i8(p.at);
        }
        o.i8(c.before).i4(0);
        size(o, at, -(long) (o.size - at));
        c.before += c.n;
    }

    private static void finish(RFileWriter w, Blobs blobs, List<Field> fields, List<Col> columns, List<int[]> clusters, Bytes.Out pages, String name, Style style,
        Map<String, Object> note, int n, int code) throws IOException {
        final Bytes.Out h = new Bytes.Out().i8(0);
        text(h, name);
        text(h, style.text + (note.isEmpty() ? "" : (style.text.isEmpty() ? "" : "\n") + Ntuples.NOTE + Json.text(note)));
        text(h, "Sphere " + Sphere.VERSION);
        records(h, fields, f -> {
            h.i4(0).i4(0).i4(f.parent == null ? f.id : f.parent.id).u2(f.role).u2((f.role == 0 && f.repeat > 0 || f.role == 0 && !f.in.isEmpty() ? 1 : 0)
                | (f.source != null ? 2 : 0));
            text(h, f.name);
            text(h, f.type);
            text(h, "");
            text(h, f.text);
            if (f.role == 0 && (f.repeat > 0 || !f.in.isEmpty())) {
                h.i8(f.repeat);
            }
            if (f.source != null) {
                h.i4(f.source.id);
            }
        });
        records(h, columns, c -> {
            final int kind = c.kind < 0 ? c.plain : c.kind;
            h.u2(kind).u2(Ntuples.BITS[kind]).i4(c.field.id).u2(0).u2(0);
        });
        final List<int[]> aliases = new ArrayList<>();
        for (Field f : fields) {
            if (f.source != null) {
                f.columns.forEach(c -> aliases.add(new int[] {c.id, f.id}));
            }
        }
        records(h, aliases, a -> h.i4(a[0]).i4(a[1]));
        records(h, List.of(), a -> {
        });
        final long[] hash = new long[1];
        final long[] header = blobs.envelope(1, h, style.codec, hash);
        final long sum = hash[0];
        final Bytes.Out l = new Bytes.Out(pages.size + 64).i8(sum);
        records(l, clusters, c -> l.i8(c[0]).i8(c[1]));
        final int at = l.size;
        l.i8(0).i4(clusters.size()).bytes(pages.data, 0, pages.size);
        size(l, at, -(long) (l.size - at));
        final long[] places = blobs.envelope(3, l, style.codec, hash);
        final Bytes.Out f = new Bytes.Out().i8(0).i8(sum);
        record(f, () -> {
            for (int i = 0; i < 4; i++) {
                records(f, List.of(), a -> {
                });
            }
        });
        records(f, clusters.isEmpty() ? List.<int[]>of() : List.of(new int[0]), g -> f.i8(0).i8(n).i4(clusters.size()).i8(places[2]).i4((int) places[1]).i8(places[0]));
        final long[] footer = blobs.envelope(2, f, style.codec, hash);
        w.writeObject(Ntuples.ANCHOR, name, "", keylen -> {
            final ByteBuffer b = ByteBuffer.allocate(78);
            // the checksum is not among the bytes counted
            b.putInt(0x40000000 | 66).putShort((short) 2);
            // the version of the format
            b.putShort((short) 1).putShort((short) 0).putShort((short) 0).putShort((short) 0);
            b.putLong(header[0]).putLong(header[1]).putLong(header[2]).putLong(footer[0]).putLong(footer[1]).putLong(footer[2]).putLong(1L << 30);
            b.putLong(Xxh3.hash(b.array(), 6, 64));
            return b.array();
        });
    }
}
