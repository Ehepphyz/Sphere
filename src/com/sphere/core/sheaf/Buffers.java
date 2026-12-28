package com.sphere.core.sheaf;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * An array as its form and its buffers: a small tree written in JSON that says how the lists, the records and what is missing
 * are laid out, and plain arrays of numbers, each under a name. The tree knows the twelve ways columnar memory is laid out
 * (offsets, or starts and stops; masks of bytes or of bits; indexes...), all of which are read; an array is written in the
 * fewest and smallest of them.
 */
final class Buffers {

    private Buffers() {
    }

    /** Where the buffers are, by name: only those of what is used are asked for. */
    interface Store {
        byte[] bytes(String name);
    }

    /** Which column each node of a form is of, by its key. */
    static Map<String, String> columns(Object form) {
        final Map<String, String> out = new HashMap<>();
        columns(form, "", out);
        return out;
    }

    private static void columns(Object form, String path, Map<String, String> out) {
        if (!(form instanceof Map<?, ?> f)) {
            return;
        }
        if (f.get("form_key") != null) {
            out.put(f.get("form_key").toString(), path);
        }
        if ("RecordArray".equals(f.get("class"))) {
            final List<String> names = names(f);
            final List<?> of = contents(f);
            for (int i = 0; i < of.size(); i++) {
                final String name = names == null ? Integer.toString(i) : names.get(i);
                columns(of.get(i), path.isEmpty() ? name : path + "." + name, out);
            }
        } else if (f.get("contents") instanceof List<?> l) {
            l.forEach(c -> columns(c, path, out));
        } else {
            columns(f.get("content"), path, out);
        }
    }

    /** What an array was taken apart into. */
    record Parts(Map<String, Object> form, int length, Map<String, Column> buffers) {
    }

    private static String key(String template, String form, String attribute) {
        return template.replace("{form_key}", form).replace("{attribute}", attribute);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Apart
    // ------------------------------------------------------------------------------------------------------------------

    static Parts apart(Layout x, String bufferKey, String formKey, int first) {
        final Map<String, Column> out = new LinkedHashMap<>();
        final int[] id = {first};
        final Map<String, Object> form = apart(x.compact(), bufferKey, formKey, id, out);
        return new Parts(form, x.length, out);
    }

    private static Map<String, Object> node(String kind, Meta meta, String key) {
        final Map<String, Object> m = new LinkedHashMap<>();
        m.put("class", kind);
        m.put("parameters", meta.map());
        if (!key.isEmpty()) {
            m.put("form_key", key);
        }
        return m;
    }

    private static Map<String, Object> apart(Layout x, String bufferKey, String formKey, int[] id, Map<String, Column> out) {
        final Layout y = x.now();
        final String k = formKey.replace("{id}", Integer.toString(id[0]++));
        final Function<String, String> name = a -> key(bufferKey, k, a);
        switch (y) {
            case Layout.Nothing n -> {
                return node("EmptyArray", n.meta, k);
            }
            case Layout.Numbers n -> {
                final Map<String, Object> m = node("NumpyArray", n.meta, k);
                m.put("primitive", n.column.type.name());
                m.put("inner_shape", List.of());
                out.put(name.apply("data"), n.column);
                return m;
            }
            case Layout.Text t -> {
                final Layout.Text p = (Layout.Text) t.compact();
                final Map<String, Object> m = node("ListOffsetArray", p.meta.with("__array__", p.raw ? "bytestring" : "string"), k);
                m.put("offsets", "i32");
                out.put(name.apply("offsets"), column(p.spans.packedOffsets()));
                final String c = formKey.replace("{id}", Integer.toString(id[0]++));
                final Map<String, Object> chars = node("NumpyArray", Meta.NONE.with("__array__", p.raw ? "byte" : "char"), c);
                chars.put("primitive", "uint8");
                chars.put("inner_shape", List.of());
                out.put(key(bufferKey, c, "data"), p.chars);
                m.put("content", chars);
                return m;
            }
            case Layout.Lists l -> {
                final Map<String, Object> m = node(l.spans.isRegular() ? "RegularArray" : "ListOffsetArray", l.meta, k);
                if (l.spans.isRegular()) {
                    m.put("size", (long) l.spans.size);
                } else {
                    m.put("offsets", "i32");
                    out.put(name.apply("offsets"), column(l.spans.packedOffsets()));
                }
                m.put("content", apart(l.content, bufferKey, formKey, id, out));
                return m;
            }
            case Layout.Options o when o.content.now() instanceof Layout.Variants v -> {
                // others keep what is missing in each of the types: these take turns with the keys as they would there
                final Map<String, Object> m = node("UnionArray", v.meta, k);
                m.put("tags", "i8");
                m.put("index", "i32");
                final int rest = v.contents.get(0).length;
                final byte[] tags = new byte[o.length];
                final int[] at = new int[o.length];
                for (int i = 0; i < o.length; i++) {
                    final int p = o.index.at(i);
                    tags[i] = p < 0 ? 0 : v.tags[p];
                    at[i] = p < 0 ? rest : v.index.at(p);
                }
                out.put(name.apply("tags"), Column.of(DType.INT8, tags));
                out.put(name.apply("index"), column(at));
                final List<Object> contents = new ArrayList<>();
                for (int c = 0; c < v.contents.size(); c++) {
                    final Layout of = v.contents.get(c);
                    final boolean some = c == 0 && !o.index.isTotal();
                    contents.add(apart(Layout.options(some ? Index.fill(rest + 1, i -> i < rest ? i : Index.NOWHERE) : Index.identity(of.length), of, o.meta), bufferKey,
                        formKey, id, out));
                }
                m.put("contents", contents);
                return m;
            }
            case Layout.Options o when o.content.now() instanceof Layout.Coded c && c.meta.isEmpty() -> {
                final Map<String, Object> m = node("IndexedOptionArray", o.meta.with("__array__", "categorical"), k);
                m.put("index", "i32");
                out.put(name.apply("index"), c.codes.take(o.index).column().cast(DType.INT32));
                m.put("content", apart(c.dictionary, bufferKey, formKey, id, out));
                return m;
            }
            case Layout.Options o -> {
                if (o.index.isTotal() && o.index.isIdentity(o.content.length)) {
                    final Map<String, Object> m = node("UnmaskedArray", o.meta, k);
                    m.put("content", apart(o.content, bufferKey, formKey, id, out));
                    return m;
                }
                final Map<String, Object> m = node("IndexedOptionArray", o.meta, k);
                m.put("index", "i32");
                out.put(name.apply("index"), o.index.column().cast(DType.INT32));
                m.put("content", apart(o.content, bufferKey, formKey, id, out));
                return m;
            }
            case Layout.Fields r -> {
                final Map<String, Object> m = node("RecordArray", r.meta, k);
                m.put("fields", r.names);
                final List<Object> contents = new ArrayList<>();
                for (Layout c : r.contents) {
                    contents.add(apart(c, bufferKey, formKey, id, out));
                }
                m.put("contents", contents);
                return m;
            }
            case Layout.Variants v -> {
                final Map<String, Object> m = node("UnionArray", v.meta, k);
                m.put("tags", "i8");
                m.put("index", "i32");
                out.put(name.apply("tags"), Column.of(DType.INT8, v.tags));
                out.put(name.apply("index"), v.index.column().cast(DType.INT32));
                final List<Object> contents = new ArrayList<>();
                for (Layout c : v.contents) {
                    contents.add(apart(c, bufferKey, formKey, id, out));
                }
                m.put("contents", contents);
                return m;
            }
            case Layout.Coded c -> {
                final Map<String, Object> m = node("IndexedArray", c.meta.with("__array__", "categorical"), k);
                m.put("index", "i32");
                out.put(name.apply("index"), c.codes.column().cast(DType.INT32));
                m.put("content", apart(c.dictionary, bufferKey, formKey, id, out));
                return m;
            }
            case Layout.Later _ -> throw new IllegalStateException();
        }
    }

    private static Column column(int[] a) {
        return Column.of(DType.INT32, a);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Together
    // ------------------------------------------------------------------------------------------------------------------

    /** The form as a tree, whatever it was given as: text, a tree, or the name of a number type alone. */
    static Object form(Object given) {
        if (given instanceof String s) {
            final String t = s.strip();
            return t.startsWith("{") || t.startsWith("\"") ? Json.parse(t) : t;
        }
        return given;
    }

    private record Reader(Store store, String names, ByteOrder order, Map<String, String> columns) {

        /** The column a node is of, or its key where that has no name. */
        private String column(Map<?, ?> f) {
            final String key = String.valueOf(f.get("form_key"));
            final String name = columns.getOrDefault(key, "");
            return name.isEmpty() ? key : name;
        }

        private byte[] bytes(Map<?, ?> f, String attribute) {
            final Object k = f.get("form_key");
            if (k == null) {
                throw new IllegalArgumentException("a form without form_key has no buffers: " + f.get("class"));
            }
            final String name = key(names, k.toString(), attribute);
            final byte[] b = store.bytes(name);
            if (b == null) {
                throw new IllegalArgumentException("no buffer '" + name + "'");
            }
            return b;
        }

        private int[] places(Map<?, ?> f, String attribute, int n) {
            final byte[] b = bytes(f, attribute);
            final String t = String.valueOf(f.get(attribute) == null ? "i64" : f.get(attribute));
            
            final DType type = switch (t) {
                case "i8", "int8" -> DType.INT8;
                case "u8", "uint8" -> DType.UINT8;
                case "i32", "int32" -> DType.INT32;
                case "u32", "uint32" -> DType.UINT32;
                case "i64", "int64" -> DType.INT64;
                default -> throw new IllegalArgumentException("an index is of i8, u8, i32, u32 or i64, not " + t);
            };
            if ((long) n * type.bytes() > b.length) {
                throw new IllegalArgumentException("buffer '" + key(names, String.valueOf(f.get("form_key")), attribute) + "' has " + b.length
                    + " bytes, where " + n + " of " + type.name() + " are needed");
            }
            final Column c = Column.of(type, Bytes.store(type, b, 0, n, order));
            if (type == DType.INT64) {
                final long[] v = c.longs();
                final int[] out = new int[n];
                for (int i = 0; i < n; i++) {
                    if (v[i] > Integer.MAX_VALUE) {
                        throw Spans.tooMany();
                    }
                    out[i] = (int) Math.max(-1, v[i]);
                }
                return out;
            }
            return c.ints();
        }
    }

    private static Meta meta(Map<?, ?> f, String... drop) {
        if (!(f.get("parameters") instanceof Map<?, ?> p) || p.isEmpty()) {
            return Meta.NONE;
        }
        final Map<String, Object> m = new LinkedHashMap<>();
        p.forEach((k, v) -> m.put(k.toString(), v));
        for (String d : drop) {
            m.remove(d);
        }
        return m.isEmpty() ? Meta.NONE : Meta.of(m);
    }

    private static String array(Map<?, ?> f) {
        return f.get("parameters") instanceof Map<?, ?> p && p.get("__array__") instanceof String s ? s : "";
    }

    private static Map<?, ?> tree(Object form) {
        return switch (form) {
            case Map<?, ?> m -> m;
            case String s -> Map.of("class", "NumpyArray", "primitive", s);
            case null, default -> throw new IllegalArgumentException("a form is a tree or the name of a number type, not " + form);
        };
    }

    /** The name of the class of a node, without the kind of its index that old forms add. */
    private static String kind(Map<?, ?> f) {
        final String k = String.valueOf(f.get("class"));
        final java.util.regex.Matcher m = java.util.regex.Pattern.compile("(.*Array)(8_)?(U?32|64|U8|8)?(_32|_U32|_64)?").matcher(k);
        return m.matches() ? m.group(1) : k;
    }

    private static List<?> contents(Map<?, ?> f) {
        return f.get("contents") instanceof Map<?, ?> m ? List.copyOf(m.values()) : (List<?>) f.get("contents");
    }

    private static List<String> names(Map<?, ?> f) {
        if (f.get("contents") instanceof Map<?, ?> m) {
            return m.keySet().stream().map(Object::toString).toList();
        }
        return f.get("fields") instanceof List<?> l ? l.stream().map(Object::toString).toList() : null;
    }

    /** The form of arrays of a type. */
    static Map<String, Object> form(Type t) {
        return apart(Shapes.empty(t), "{form_key}-{attribute}", "", 0).form();
    }

    /** The type an array of a form has, before any buffer is read. */
    static Type type(Object form) {
        final Map<?, ?> f = tree(form);
        final Meta m = meta(f);
        return switch (kind(f)) {
            case "EmptyArray" -> new Type.Unknown(m);
            case "NumpyArray" -> {
                Type t = new Type.Num(DType.of(String.valueOf(f.get("primitive"))), f.get("inner_shape") instanceof List<?> l && !l.isEmpty()
                    ? Meta.NONE : m);
                if (f.get("inner_shape") instanceof List<?> l) {
                    for (int d = l.size() - 1; d >= 0; d--) {
                        t = new Type.ListOf(((Number) l.get(d)).intValue(), t, d == 0 ? m : Meta.NONE);
                    }
                }
                yield t;
            }
            case "RegularArray", "ListArray", "ListOffsetArray" -> {
                final String a = array(f);
                if (a.equals("string") || a.equals("bytestring")) {
                    yield new Type.Str(a.equals("bytestring"), meta(f, "__array__"));
                }
                yield new Type.ListOf(f.get("size") instanceof Number n ? n.intValue() : Type.VAR, type(f.get("content")), m);
            }
            case "IndexedArray" -> array(f).equals("categorical") ? new Type.Cat(type(f.get("content")), meta(f, "__array__")) : type(f.get("content"));
            case "IndexedOptionArray", "ByteMaskedArray", "BitMaskedArray", "UnmaskedArray" -> array(f).equals("categorical")
                ? new Type.Opt(new Type.Cat(type(f.get("content")), Meta.NONE), meta(f, "__array__")) : Type.option(type(f.get("content")), m);
            case "RecordArray" -> new Type.Rec(names(f), contents(f).stream().map(Buffers::type).toList(), m);
            case "UnionArray" -> Type.union(contents(f).stream().map(Buffers::type).toList(), m);
            default -> throw new IllegalArgumentException("no layout is called " + f.get("class"));
        };
    }

    static Layout together(Object form, long length, Store store, String bufferKey, ByteOrder order) {
        if (length < 0 || length > Integer.MAX_VALUE - 8) {
            throw new IllegalArgumentException("no array has " + length + " elements");
        }
        final Object f = form(form);
        return read(f, (int) length, new Reader(store, bufferKey, order, columns(f)));
    }

    private static Layout read(Object form, int n, Reader r) {
        final Map<?, ?> f = tree(form);
        final Meta m = meta(f);
        switch (kind(f)) {
            case "EmptyArray" -> {
                if (n != 0) {
                    throw new IllegalArgumentException("an array of nothing has no " + n + " elements");
                }
                return new Layout.Nothing(m);
            }
            case "NumpyArray" -> {
                final DType t = DType.of(String.valueOf(f.get("primitive")));
                int all = n;
                final List<Integer> shape = new ArrayList<>();
                if (f.get("inner_shape") instanceof List<?> l) {
                    for (Object d : l) {
                        shape.add(((Number) d).intValue());
                        all = Math.multiplyExact(all, shape.getLast());
                    }
                }
                final int size = all;
                Layout x = new Layout.Numbers(Column.quiet(t, size, r.column(f), () -> {
                    final byte[] b = r.bytes(f, "data");
                    if ((long) size * t.bytes() > b.length) {
                        throw new IllegalArgumentException("the numbers of " + f.get("form_key") + " are " + b.length / t.bytes() + ", not " + size);
                    }
                    return Bytes.store(t, b, 0, size, r.order);
                }), shape.isEmpty() ? m : Meta.NONE);
                for (int d = shape.size() - 1; d >= 0; d--) {
                    int count = n;
                    for (int k = 0; k < d; k++) {
                        count *= shape.get(k);
                    }
                    x = new Layout.Lists(Spans.regular(count, shape.get(d)), x, d == 0 ? m : Meta.NONE);
                }
                return x;
            }
            case "RegularArray" -> {
                final int size = ((Number) f.get("size")).intValue();
                return lists(f, Spans.regular(n, size), Math.multiplyExact(n, size), r);
            }
            case "ListOffsetArray" -> {
                final int[] o = r.places(f, "offsets", n + 1);
                return lists(f, Spans.offsets(o), o[n], r);
            }
            case "ListArray" -> {
                final int[] lo = r.places(f, "starts", n);
                final int[] hi = r.places(f, "stops", n);
                int most = 0;
                for (int i = 0; i < n; i++) {
                    most = lo[i] == hi[i] ? most : Math.max(most, hi[i]);
                }
                return lists(f, Spans.ranges(lo, hi), most, r);
            }
            case "IndexedArray" -> {
                final Index index = Index.of(r.places(f, "index", n));
                final Layout c = read(f.get("content"), index.max() + 1, r);
                return array(f).equals("categorical") ? new Layout.Coded(index, c, meta(f, "__array__")) : c.take(index);
            }
            case "IndexedOptionArray" -> {
                final Index index = Index.of(r.places(f, "index", n));
                final Layout c = read(f.get("content"), index.max() + 1, r);
                return array(f).equals("categorical") ? Layout.options(index.ranks(), new Layout.Coded(index.present(), c, Meta.NONE), meta(f, "__array__"))
                    : Layout.options(index, c, m);
            }
            case "ByteMaskedArray" -> {
                final byte[] b = r.bytes(f, "mask");
                final boolean when = Boolean.TRUE.equals(f.get("valid_when"));
                return Layout.options(Index.fill(n, i -> b[i] != 0 == when ? i : Index.NOWHERE), read(f.get("content"), n, r), m);
            }
            case "BitMaskedArray" -> {
                final long[] bits = Bits.of(r.bytes(f, "mask"), n, Boolean.TRUE.equals(f.get("lsb_order")), Boolean.TRUE.equals(f.get("valid_when")));
                return Layout.options(Index.masked(bits, 0, n), read(f.get("content"), n, r), m);
            }
            case "UnmaskedArray" -> {
                return Layout.options(Index.identity(n), read(f.get("content"), n, r), m);
            }
            case "RecordArray" -> {
                final List<Layout> c = new ArrayList<>();
                final List<String> names = names(f);
                final List<?> of = contents(f);
                for (int i = 0; i < of.size(); i++) {
                    final Object k = of.get(i);
                    // the lists of a field are read when the field is
                    c.add(new Layout.Later(type(k), n, names == null ? Integer.toString(i) : names.get(i), () -> read(k, n, r)));
                }
                return new Layout.Fields(names, c, n, m);
            }
            case "UnionArray" -> {
                final int[] t = r.places(f, "tags", n);
                final int[] index = r.places(f, "index", n);
                final List<?> of = contents(f);
                final int[] most = new int[of.size()];
                final byte[] tags = new byte[n];
                for (int i = 0; i < n; i++) {
                    most[t[i]] = Math.max(most[t[i]], index[i] + 1);
                    tags[i] = (byte) t[i];
                }
                final List<Layout> c = new ArrayList<>();
                for (int k = 0; k < most.length; k++) {
                    c.add(read(of.get(k), most[k], r));
                }
                return Layout.variants(tags, Index.of(index), c, m);
            }
            default -> throw new IllegalArgumentException("no layout is called " + f.get("class"));
        }
    }

    private static Layout lists(Map<?, ?> f, Spans s, int size, Reader r) {
        final String a = array(f);
        final Layout content = read(f.get("content"), size, r);
        if (a.equals("string") || a.equals("bytestring")) {
            final Layout c = content.now();
            return new Layout.Text(s, ((Layout.Numbers) c).column.cast(DType.UINT8), a.equals("bytestring"), meta(f, "__array__"));
        }
        return new Layout.Lists(s, content, meta(f));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Containers
    // ------------------------------------------------------------------------------------------------------------------

    /** Buffers given as arrays or as bytes, by name. */
    static Store of(Map<?, ?> container) {
        final Map<String, Object> m = new HashMap<>();
        container.forEach((k, v) -> m.put(k.toString(), v));
        return name -> switch (m.get(name)) {
            case null -> null;
            case byte[] b -> b;
            case Column c -> Bytes.of(c);
            case Sheaf s -> bytes(s);
            case Object o -> bytes(Sheaf.of(o));
        };
    }

    static byte[] bytes(Sheaf s) {
        final Layout x = s.layout().now();
        if (s.isSingle() && x instanceof Layout.Text t) {
            return t.bytes(0);
        }
        Layout y = x;
        while (y instanceof Layout.Lists l && l.spans.isRegular()) {
            y = l.packed().content.now();
        }
        if (y instanceof Layout.Nothing) {
            return new byte[0];
        }
        if (y instanceof Layout.Numbers n) {
            return Bytes.of(n.column);
        }
        throw new IllegalArgumentException("a buffer is an array of numbers or bytes, not " + s.typeText());
    }
}
