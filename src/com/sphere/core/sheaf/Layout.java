package com.sphere.core.sheaf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * How the elements of an array are held: a tree of a few kinds of node over columns of numbers. Every node is a sequence of
 * {@link #length} elements and can be read at the places of a map, which moves no element that lies deeper than lists.
 *
 * <p>There is one kind of node for one meaning: lists are {@link Lists} however their places are written ({@link Spans}),
 * what may be missing is {@link Options} however that is written ({@link Index}). An operation is so written once.
 */
public abstract sealed class Layout {

    public final int length;
    public final Meta meta;

    private Layout(int length, Meta meta) {
        this.length = length;
        this.meta = meta;
    }

    /** No element, of no known type. */
    public static final class Nothing extends Layout {
        public Nothing() {
            this(Meta.NONE);
        }

        public Nothing(Meta meta) {
            super(0, meta);
        }
    }

    public static final class Numbers extends Layout {
        public final Column column;

        public Numbers(Column column) {
            this(column, Meta.NONE);
        }

        public Numbers(Column column, Meta meta) {
            super(column.length, meta);
            this.column = column;
        }
    }

    /** Text as UTF-8, or raw bytes: one element each, whatever its length. */
    public static final class Text extends Layout {
        public final Spans spans;
        public final Column chars;
        public final boolean raw;
        private byte[] data;

        public Text(Spans spans, Column chars, boolean raw, Meta meta) {
            super(spans.count, meta);
            this.spans = spans;
            this.chars = chars;
            this.raw = raw;
        }

        /** The bytes of all the elements, {@link #spans} saying which are whose. */
        byte[] data() {
            if (data == null) {
                data = (byte[]) chars.cells();
            }
            return data;
        }

        public byte[] bytes(int i) {
            return Arrays.copyOfRange(data(), spans.lo(i), spans.hi(i));
        }

        public String string(int i) {
            return new String(data(), spans.lo(i), spans.length(i), raw ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_8);
        }

        /** The same bytes end to end, each once. */
        Text packed() {
            final Spans p = spans.packed();
            return p == spans && spans.total() == chars.length ? this : new Text(p, chars.take(spans.elements()).force(), raw, meta);
        }
    }

    public static final class Lists extends Layout {
        public final Spans spans;
        public final Layout content;

        public Lists(Spans spans, Layout content) {
            this(spans, content, Meta.NONE);
        }

        public Lists(Spans spans, Layout content, Meta meta) {
            super(spans.count, meta);
            this.spans = spans;
            this.content = content;
        }

        /** The same lists end to end from 0 over elements that are all in one of them. */
        Lists packed() {
            final Spans p = spans.packed();
            final Index e = spans.elements();
            return p == spans && e.isIdentity(content.length) ? this : new Lists(p, content.take(e), meta);
        }

        Layout elements() {
            return content.take(spans.elements());
        }
    }

    /** Elements of the content, or nothing where the index is -1. */
    public static final class Options extends Layout {
        public final Index index;
        public final Layout content;

        private Options(Index index, Layout content, Meta meta) {
            super(index.length, meta);
            this.index = index;
            this.content = content;
        }

        /** What is not missing, in order. */
        Layout present() {
            return content.take(index.present());
        }
    }

    /** Records: a layout for each field, as long as there are records. The names are null for a tuple. */
    public static final class Fields extends Layout {
        public final List<String> names;
        public final List<Layout> contents;

        public Fields(List<String> names, List<Layout> contents, int length, Meta meta) {
            super(length, meta);
            this.names = names == null ? null : List.copyOf(names);
            this.contents = List.copyOf(contents);
            for (int i = 0; i < contents.size(); i++) {
                if (contents.get(i).length != length) {
                    throw new IllegalArgumentException("field " + name(i) + " has " + contents.get(i).length + " elements, not " + length);
                }
            }
        }

        public boolean isTuple() {
            return names == null;
        }

        public String name(int i) {
            return names == null ? Integer.toString(i) : names.get(i);
        }

        /** Where a field is; -1 when there is none of this name. */
        public int find(String name) {
            if (names != null) {
                return names.indexOf(name);
            }
            try {
                final int i = Integer.parseInt(name);
                return i >= 0 && i < contents.size() ? i : -1;
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        Fields with(List<Layout> other) {
            return new Fields(names, other, length, meta);
        }
    }

    /** Elements of several types: which one, and where among those of that type. */
    public static final class Variants extends Layout {
        public final byte[] tags;
        public final Index index;
        public final List<Layout> contents;

        private Variants(byte[] tags, Index index, List<Layout> contents, Meta meta) {
            super(index.length, meta);
            this.tags = tags;
            this.index = index;
            this.contents = List.copyOf(contents);
        }

        /** The places that hold elements of one type. */
        Index of(int tag) {
            int n = 0;
            for (int i = 0; i < length; i++) {
                n += tags[i] == tag ? 1 : 0;
            }
            final int[] a = new int[n];
            for (int i = 0, k = 0; i < length; i++) {
                if (tags[i] == tag) {
                    a[k++] = i;
                }
            }
            return Index.of(a);
        }

        /** The elements of one type, in order. */
        Layout project(int tag) {
            return contents.get(tag).take(index.take(of(tag)));
        }

        /** The same, each type holding its elements only, in order. */
        Variants packed() {
            final int[] next = new int[contents.size()];
            final int[] at = new int[length];
            for (int i = 0; i < length; i++) {
                at[i] = next[tags[i]]++;
            }
            final List<Layout> c = new ArrayList<>();
            for (int t = 0; t < contents.size(); t++) {
                c.add(project(t));
            }
            return new Variants(tags, Index.of(at), c, meta);
        }
    }

    /** Values of a small set held once each: a code for each element. */
    public static final class Coded extends Layout {
        public final Index codes;
        public final Layout dictionary;

        public Coded(Index codes, Layout dictionary, Meta meta) {
            super(codes.length, meta);
            this.codes = codes;
            this.dictionary = dictionary;
        }

        Layout decoded() {
            return dictionary.take(codes);
        }
    }

    /** Where what is not read yet comes from, all of it or some elements. */
    @FunctionalInterface
    public interface Source {
        /**
         * The elements from one place to before another. Of records, some fields may be wanted first, given by the path to them
         * (null when it is not known): lists of records are best read from the columns that will be read anyway.
         */
        Layout read(int from, int to, String wanted);
    }

    /** What is not read yet: its type and length are known, the rest comes when it is needed. */
    public static final class Later extends Layout {
        public final Type type;
        public final String name;
        /** Whether a part can be read without the rest. */
        private final boolean ranged;
        private final int from;
        /** Whether it only tells that it would be read: nothing that is made of it may forget it, not even when no element is left. */
        private final boolean ghost;
        private Source source;
        private Layout got;
        /** The columns its fields come from, by the paths to these, when they have names of their own; empty when they have not. */
        private Map<String, String> columns = Map.of();
        /** So many elements that nobody wants are better not read. */
        private static final int FAR = 1 << 14;

        public Later(Type type, int length, String name, Supplier<Layout> source) {
            this(type, length, name, (a, b, wanted) -> source.get(), 0, false, false);
        }

        /** One whose elements can be read from one place to another. */
        public Later(Type type, int length, String name, Source source) {
            this(type, length, name, source, 0, true, false);
        }

        /** One that stands for a column when a computation is tried without its values. */
        static Later ghost(Type type, int length, String name, Supplier<Layout> source) {
            return new Later(type, length, name, (a, b, wanted) -> source.get(), 0, false, true);
        }

        private Later(Type type, int length, String name, Source source, int from, boolean ranged, boolean ghost) {
            super(length, type.meta());
            this.ghost = ghost;
            this.type = type;
            this.name = name;
            this.source = source;
            this.from = from;
            this.ranged = ranged;
        }

        /** Says which columns its fields come from. */
        Later from(Map<String, String> names) {
            columns = names;
            return this;
        }

        Map<String, String> columns() {
            return columns;
        }

        Layout get() {
            return get(null);
        }

        synchronized Layout get(String wanted) {
            if (got == null) {
                final Layout l = source.read(from, from + length, wanted).now();
                if (l.length != length) {
                    throw new IllegalStateException(name + " gave " + l.length + " elements, not " + length);
                }
                got = l;
                source = null;
            }
            return got;
        }

        synchronized boolean isRead() {
            return got != null;
        }

        /** Some of its elements, nothing else being read when that can be. */
        private Layout part(int a, int b, String wanted) {
            final Source s;
            synchronized (this) {
                s = got == null && ranged && b - a < length ? source : null;
            }
            return s == null ? get(wanted).slice(a, b) : s.read(from + a, from + b, wanted);
        }

        /** Those at the places of a map, read when they are needed: from the first to the last if they are in order. */
        private Layout at(Index which) {
            if (isRead()) {
                return get().take(which);
            }
            if (which.length == 0 && !ghost) {
                return Shapes.empty(type);
            }
            if (!ranged || !which.isIncreasing()) {
                return new Later(type, which.length, name, (a, b, wanted) -> get(wanted).take(which), 0, false, ghost).from(columns);
            }
            final int first = which.at(0);
            final int last = which.at(which.length - 1) + 1;
            return (last - first == which.length ? new Later(type, which.length, name, (a, b, wanted) -> part(first + a, first + b, wanted))
                : new Later(type, which.length, name, (a, b, wanted) -> some(which, wanted), 0, false, false)).from(columns);
        }

        /** What is far from any of these elements is not read. */
        private Layout some(Index which, String wanted) {
            final List<Layout> parts = new ArrayList<>();
            int from = 0;
            for (int i = 1; i <= which.length; i++) {
                if (i == which.length || which.at(i) - which.at(i - 1) > FAR) {
                    final int start = from;
                    final int first = which.at(from);
                    parts.add(part(first, which.at(i - 1) + 1, wanted).take(Index.fill(i - from, k -> which.at(start + k) - first)));
                    from = i;
                }
            }
            return Stored.joined(parts, type);
        }

        /** What is found in it, read from it when it is needed. */
        Later inside(Type found, String field, Change find) {
            final Map<String, String> below = columns.isEmpty() ? columns : new LinkedHashMap<>();
            columns.forEach((k, v) -> {
                if (k.equals(field)) {
                    below.put("", v);
                } else if (k.startsWith(field + ".")) {
                    below.put(k.substring(field.length() + 1), v);
                }
            });
            return new Later(found, length, Stored.below(name, field), (a, b, wanted) -> find.of(part(a, b, wanted == null ? field : field + "." + wanted)),
                0, ranged, ghost).from(below);
        }

        /** The same elements seen in another way, once they are read. */
        Later changed(Type to, Change change) {
            return new Later(to, length, name, (a, b, wanted) -> change.of(part(a, b, wanted)), 0, ranged, ghost).from(columns);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Making them
    // ------------------------------------------------------------------------------------------------------------------

    /** The content at the places of a map, missing where it goes nowhere. Something missing in something missing is missing. */
    public static Layout options(Index index, Layout content) {
        return options(index, content, Meta.NONE);
    }

    static Layout options(Index index, Layout content, Meta meta) {
        final Layout c = content.now();
        return c instanceof Options o ? new Options(o.index.take(index), o.content, Meta.common(o.meta, meta).isEmpty() && !meta.isEmpty() ? meta : o.meta)
            : new Options(index, c, meta);
    }

    /** Something that is never missing, given a type that could be. */
    static Layout optional(Layout x) {
        final Layout c = x.now();
        return c instanceof Options ? c : new Options(Index.identity(c.length), c, Meta.NONE);
    }

    /**
     * One of several types for each element. A type that may be missing makes the whole such, so that what is missing is always
     * found at one place; variants among the variants are laid flat; one type left is that type.
     */
    public static Layout variants(byte[] tags, Index index, List<Layout> contents, Meta meta) {
        final int n = index.length;
        final List<Layout> kinds = new ArrayList<>();
        boolean flat = true;
        for (Layout c : contents) {
            final Layout k = c.now();
            flat &= !(k instanceof Options) && !(k instanceof Variants);
            kinds.add(k);
        }
        if (flat) {
            return kinds.size() == 1 ? kinds.get(0).take(index) : new Variants(tags, index, kinds, meta);
        }
        final byte[] t = new byte[n];
        final int[] at = new int[n];
        boolean missing = false;
        Meta outer = null;
        final List<Layout> out = new ArrayList<>();
        final List<int[]> first = new ArrayList<>();
        for (Layout k : kinds) {
            final Layout inner = k instanceof Options o ? o.content.now() : k;
            missing |= k instanceof Options;
            final Meta m = k instanceof Options ? k.meta : Meta.NONE;
            outer = outer == null ? m : Meta.common(outer, m);
            first.add(new int[] {out.size()});
            if (inner instanceof Variants v) {
                out.addAll(v.contents);
            } else {
                out.add(inner);
            }
        }
        for (int i = 0; i < n; i++) {
            final int k = tags[i];
            int p = index.at(i);
            Layout c = kinds.get(k);
            if (c instanceof Options o) {
                p = o.index.at(p);
                c = o.content.now();
            }
            if (p >= 0 && c instanceof Variants v) {
                t[i] = (byte) (first.get(k)[0] + v.tags[p]);
                p = v.index.at(p);
            } else {
                t[i] = (byte) first.get(k)[0];
            }
            at[i] = p;
        }
        if (!missing) {
            return out.size() == 1 ? out.get(0).take(Index.of(at)) : new Variants(t, Index.of(at), out, meta);
        }
        final Index where = Index.of(at);
        final Index valid = where.valid();
        final byte[] kept = new byte[valid.length];
        for (int i = 0; i < kept.length; i++) {
            kept[i] = t[valid.at(i)];
        }
        final Layout present = out.size() == 1 ? out.get(0).take(where.present()) : new Variants(kept, where.present(), out, meta);
        return options(where.ranks(), present, outer);
    }

    public static Fields record(Map<String, Layout> fields, String name) {
        final int n = fields.isEmpty() ? 0 : fields.values().iterator().next().length;
        return new Fields(List.copyOf(fields.keySet()), List.copyOf(fields.values()), n, Meta.named(name));
    }

    static Fields tuple(Layout... contents) {
        return new Fields(null, List.of(contents), contents.length == 0 ? 0 : contents[0].length, Meta.NONE);
    }

    static Numbers numbers(Column c) {
        return new Numbers(c);
    }

    /** Text from Java strings. */
    static Text strings(List<String> values) {
        final int[] o = new int[values.size() + 1];
        final java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < values.size(); i++) {
            b.writeBytes(values.get(i).getBytes(StandardCharsets.UTF_8));
            o[i + 1] = b.size();
        }
        return new Text(Spans.offsets(o), Column.of(DType.UINT8, b.toByteArray()), false, Meta.NONE);
    }

    static Text bytes(byte[] one) {
        return new Text(Spans.offsets(new int[] {0, one.length}), Column.of(DType.UINT8, one.clone()), true, Meta.NONE);
    }

    /** Numbers in lists of fixed sizes, the first dimension that of the array. */
    static Layout dense(Column c, int... shape) {
        long all = 1;
        for (int d : shape) {
            all *= d;
        }
        if (all != c.length) {
            throw new IllegalArgumentException(c.length + " numbers do not fill dimensions of " + java.util.Arrays.toString(shape));
        }
        Layout x = new Numbers(c);
        int n = c.length;
        for (int d = shape.length - 1; d > 0; d--) {
            int outer = 1;
            for (int k = 0; k < d; k++) {
                outer = Math.multiplyExact(outer, shape[k]);
            }
            n = outer;
            x = new Lists(Spans.regular(n, shape[d]), x);
        }
        return x;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading them
    // ------------------------------------------------------------------------------------------------------------------

    /** Itself, read now if it was not. */
    public final Layout now() {
        return this instanceof Later l ? l.get() : this;
    }

    public final Layout with(Meta m) {
        if (m.equals(meta)) {
            return this;
        }
        return switch (this) {
            case Nothing _ -> new Nothing(m);
            case Numbers x -> new Numbers(x.column, m);
            case Text x -> new Text(x.spans, x.chars, x.raw, m);
            case Lists x -> new Lists(x.spans, x.content, m);
            case Options x -> new Options(x.index, x.content, m);
            case Fields x -> new Fields(x.names, x.contents, x.length, m);
            case Variants x -> new Variants(x.tags, x.index, x.contents, m);
            case Coded x -> new Coded(x.codes, x.dictionary, m);
            case Later x -> x.changed(x.type.with(m), l -> l.with(m));
        };
    }

    /** Its elements at the places of a map that goes nowhere never ({@link #options} for one that does). */
    public final Layout take(Index which) {
        if (which.isIdentity(length)) {
            return this;
        }
        return switch (this) {
            case Nothing x -> {
                if (which.length > 0) {
                    throw new IndexOutOfBoundsException("no element to take from an array of none");
                }
                yield x;
            }
            case Numbers x -> new Numbers(x.column.take(which), meta);
            case Text x -> new Text(x.spans.take(which), x.chars, x.raw, meta);
            case Lists x -> new Lists(x.spans.take(which), x.content, meta);
            case Options x -> new Options(x.index.take(which), x.content, meta);
            case Fields x -> {
                final List<Layout> c = new ArrayList<>(x.contents.size());
                for (Layout f : x.contents) {
                    c.add(f.take(which));
                }
                yield new Fields(x.names, c, which.length, meta);
            }
            case Variants x -> {
                final byte[] t = new byte[which.length];
                for (int i = 0; i < t.length; i++) {
                    t[i] = x.tags[which.at(i)];
                }
                yield new Variants(t, x.index.take(which), x.contents, meta);
            }
            case Coded x -> new Coded(x.codes.take(which), x.dictionary, meta);
            case Later x -> x.at(which);
        };
    }

    public final Layout slice(int from, int to) {
        return take(Index.run(from, 1, to - from));
    }

    public final Type type() {
        return switch (this) {
            case Nothing _ -> new Type.Unknown(meta);
            case Numbers x -> new Type.Num(x.column.type, meta);
            case Text x -> new Type.Str(x.raw, meta);
            case Lists x -> new Type.ListOf(x.spans.isRegular() ? x.spans.size : Type.VAR, x.content.type(), meta);
            case Options x -> new Type.Opt(x.content.type(), meta);
            case Fields x -> new Type.Rec(x.names, x.contents.stream().map(Layout::type).toList(), meta);
            case Variants x -> new Type.Uni(x.contents.stream().map(Layout::type).toList(), meta);
            case Coded x -> new Type.Cat(x.dictionary.type(), meta);
            case Later x -> x.type;
        };
    }

    /**
     * One element as Java holds it: a number, a string (bytes when raw), null when missing, a List of the elements of a list,
     * a Map of the fields of a record (a List of those of a tuple).
     */
    public final Object get(int i) {
        return switch (this) {
            case Nothing _ -> throw new IndexOutOfBoundsException(i);
            case Numbers x -> x.column.get(i);
            case Text x -> x.raw ? x.bytes(i) : x.string(i);
            case Lists x -> {
                final List<Object> l = new ArrayList<>(x.spans.length(i));
                final Layout c = x.content.now();
                for (int e = x.spans.lo(i), end = x.spans.hi(i); e < end; e++) {
                    l.add(c.get(e));
                }
                yield l;
            }
            case Options x -> x.index.at(i) < 0 ? null : x.content.get(x.index.at(i));
            case Fields x -> {
                if (x.names == null) {
                    final List<Object> t = new ArrayList<>();
                    for (Layout c : x.contents) {
                        t.add(c.get(i));
                    }
                    yield new Tuple(t);
                }
                final Map<String, Object> m = new LinkedHashMap<>();
                for (int k = 0; k < x.contents.size(); k++) {
                    m.put(x.names.get(k), x.contents.get(k).get(i));
                }
                yield m;
            }
            case Variants x -> x.contents.get(x.tags[i]).get(x.index.at(i));
            case Coded x -> x.dictionary.get(x.codes.at(i));
            case Later x -> x.get().get(i);
        };
    }

    public final List<Object> list() {
        final List<Object> out = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            out.add(get(i));
        }
        return out;
    }

    /** The values of a record without names, written in parentheses. */
    public static final class Tuple extends java.util.AbstractList<Object> {
        private final List<Object> values;

        public Tuple(List<Object> values) {
            this.values = values;
        }

        @Override
        public Object get(int i) {
            return values.get(i);
        }

        @Override
        public int size() {
            return values.size();
        }

        @Override
        public String toString() {
            final StringBuilder sb = new StringBuilder("(");
            for (int i = 0; i < values.size(); i++) {
                sb.append(i == 0 ? "" : ", ").append(values.get(i));
            }
            return sb.append(values.size() == 1 ? ",)" : ")").toString();
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Going over them
    // ------------------------------------------------------------------------------------------------------------------

    /** What each part of an array becomes. */
    interface Change {
        Layout of(Layout x);
    }

    /** The same node over changed parts; the changes keep the lengths. */
    final Layout map(Change change) {
        return switch (this) {
            case Lists x -> new Lists(x.spans, change.of(x.content), meta);
            case Options x -> options(x.index, change.of(x.content), meta);
            case Fields x -> x.with(x.contents.stream().map(change::of).toList());
            case Variants x -> variants(x.tags, x.index, x.contents.stream().map(change::of).toList(), meta);
            case Coded x -> new Coded(x.codes, change.of(x.dictionary), meta);
            case Later x -> x.get().map(change);
            default -> this;
        };
    }

    /** The parts directly below this node. */
    final List<Layout> parts() {
        return switch (this) {
            case Lists x -> List.of(x.content);
            case Options x -> List.of(x.content);
            case Fields x -> x.contents;
            case Variants x -> x.contents;
            case Coded x -> List.of(x.dictionary);
            case Later x -> x.get().parts();
            default -> List.of();
        };
    }

    /** The same elements in arrays that hold nothing else: what is written to a file or sent elsewhere. */
    final Layout compact() {
        return switch (this) {
            case Nothing x -> x;
            case Numbers x -> new Numbers(Column.of(x.column.type, x.column.cells()), meta);
            case Text x -> x.packed();
            case Lists x -> {
                final Lists p = x.packed();
                yield new Lists(p.spans, p.content.compact(), meta);
            }
            case Options x -> new Options(x.index.ranks(), x.present().compact(), meta);
            case Fields x -> x.with(x.contents.stream().map(Layout::compact).toList());
            case Variants x -> {
                final Variants p = x.packed();
                yield new Variants(p.tags, p.index, p.contents.stream().map(Layout::compact).toList(), meta);
            }
            case Coded x -> new Coded(x.codes.explicit(), x.dictionary.compact(), meta);
            case Later x -> x.get().compact();
        };
    }

    /** Computes and reads all it is made of. */
    final Layout force() {
        switch (this) {
            case Later x -> {
                return x.get().force();
            }
            case Numbers x -> x.column.force();
            case Text x -> x.data();
            default -> parts().forEach(Layout::force);
        }
        return this;
    }

    /** The memory its arrays take, those of a column not computed yet not counted; what is shared counts once for each. */
    final long bytes() {
        if (this instanceof Later l) {
            return l.isRead() ? l.get().bytes() : 0;
        }
        long n = switch (this) {
            case Numbers x -> x.column.memory();
            case Text x -> x.spans.bytes() + x.chars.memory();
            case Lists x -> x.spans.bytes();
            case Options x -> x.index.bytes();
            case Variants x -> x.tags.length + x.index.bytes();
            case Coded x -> x.codes.bytes();
            default -> 0;
        };
        for (Layout p : parts()) {
            n += p.bytes();
        }
        return n;
    }

    /** What a node is, for a reader of the structure. */
    final String kind() {
        return switch (this) {
            case Nothing _ -> "nothing";
            case Numbers x -> x.column.type.name() + (x.column.isReady() ? "" : ", not computed");
            case Text x -> x.raw ? "bytes" : "text";
            case Lists x -> x.spans.isRegular() ? "lists of " + x.spans.size : x.spans.isEndToEnd() ? "lists end to end" : "lists";
            case Options x -> x.index.isMask() ? "optional, by mask" : x.index.isTotal() ? "optional, none missing" : "optional";
            case Fields x -> x.isTuple() ? "tuple" : "record";
            case Variants x -> "one of " + x.contents.size() + " types";
            case Coded _ -> "codes of a dictionary";
            case Later _ -> "not read yet";
        };
    }

    /** The tree of its nodes. */
    final String structure() {
        final StringBuilder sb = new StringBuilder();
        structure(this, "", "", sb);
        return sb.toString();
    }

    private static void structure(Layout x, String label, String indent, StringBuilder sb) {
        sb.append(indent).append(label).append(x.length).append(" x ").append(x.kind());
        if (!x.meta.isEmpty()) {
            sb.append("  ").append(x.meta);
        }
        sb.append('\n');
        if (x instanceof Later l && !l.isRead()) {
            sb.append(indent).append("  ").append(l.type.text()).append('\n');
            return;
        }
        final Layout y = x.now();
        final List<Layout> parts = y.parts();
        for (int i = 0; i < parts.size(); i++) {
            final String name = y instanceof Fields f ? f.name(i) + ": " : y instanceof Variants ? "type " + i + ": " : "";
            structure(parts.get(i), name, indent + "  ", sb);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Whether it holds together
    // ------------------------------------------------------------------------------------------------------------------

    /** What is wrong with it, and where; null when every place it names exists. */
    final String invalid() {
        return invalid("the array");
    }

    private String invalid(String path) {
        switch (this) {
            case Text x -> {
                final String e = outside(x.spans, x.chars.length, path, "bytes");
                if (e != null) {
                    return e;
                }
                if (!x.raw) {
                    for (int i = 0; i < length; i++) {
                        if (!isText(x.data(), x.spans.lo(i), x.spans.hi(i))) {
                            return path + ": string " + i + " is not UTF-8";
                        }
                    }
                }
            }
            case Lists x -> {
                final String e = outside(x.spans, x.content.length, path, "elements");
                if (e != null) {
                    return e;
                }
            }
            case Options x -> {
                for (int i = 0; i < length; i++) {
                    if (x.index.at(i) >= x.content.length) {
                        return path + ": element " + i + " is said to be at place " + x.index.at(i) + " of " + x.content.length;
                    }
                }
            }
            case Variants x -> {
                for (int i = 0; i < length; i++) {
                    if (x.tags[i] < 0 || x.tags[i] >= x.contents.size()) {
                        return path + ": element " + i + " is of type " + x.tags[i] + " of " + x.contents.size();
                    }
                    if (x.index.at(i) < 0 || x.index.at(i) >= x.contents.get(x.tags[i]).length) {
                        return path + ": element " + i + " is said to be at place " + x.index.at(i) + " of "
                            + x.contents.get(x.tags[i]).length;
                    }
                }
                for (int a = 0; a < x.contents.size(); a++) {
                    for (int b = 0; b < a; b++) {
                        if (x.contents.get(a).type().equals(x.contents.get(b).type())) {
                            return path + ": two of its types are the same, " + x.contents.get(a).type().text();
                        }
                    }
                }
            }
            case Fields x -> {
                if (x.names != null && new java.util.HashSet<>(x.names).size() < x.names.size()) {
                    return path + ": two fields have the same name";
                }
            }
            case Coded x -> {
                for (int i = 0; i < length; i++) {
                    if (x.codes.at(i) < 0 || x.codes.at(i) >= x.dictionary.length) {
                        return path + ": code " + x.codes.at(i) + " of element " + i + " is outside its " + x.dictionary.length + " values";
                    }
                }
                final java.util.Set<Object> seen = new java.util.HashSet<>(x.dictionary.list());
                if (seen.size() < x.dictionary.length) {
                    return path + ": a value is twice in the dictionary";
                }
            }
            default -> {
            }
        }
        final Layout y = now();
        final List<Layout> parts = y.parts();
        for (int i = 0; i < parts.size(); i++) {
            final String name = y instanceof Fields f ? path + ", field " + f.name(i) : y instanceof Variants ? path + ", type " + i
                : path + ", inside";
            final String e = parts.get(i).invalid(name);
            if (e != null) {
                return e;
            }
        }
        return null;
    }

    private static String outside(Spans s, int n, String path, String what) {
        for (int i = 0; i < s.count; i++) {
            if (s.length(i) < 0) {
                return path + ": list " + i + " ends at " + s.hi(i) + ", before its start " + s.lo(i);
            }
            if (s.length(i) > 0 && (s.lo(i) < 0 || s.hi(i) > n)) {
                return path + ": list " + i + " goes from " + s.lo(i) + " to " + s.hi(i) + " in " + n + " " + what;
            }
        }
        return null;
    }

    /** Whether bytes are well-formed UTF-8. */
    static boolean isText(byte[] b, int from, int to) {
        for (int i = from; i < to;) {
            final int c = b[i++];
            if (c >= 0) {
                continue;
            }
            final int more = (c & 0xE0) == 0xC0 ? 1 : (c & 0xF0) == 0xE0 ? 2 : (c & 0xF8) == 0xF0 ? 3 : -1;
            if (more < 0 || i + more > to) {
                return false;
            }
            int v = c & 0x3F >> more;
            for (int k = 0; k < more; k++) {
                if ((b[i] & 0xC0) != 0x80) {
                    return false;
                }
                v = v << 6 | b[i++] & 0x3F;
            }
            if (v < (more == 1 ? 0x80 : more == 2 ? 0x800 : 0x10000) || v > 0x10FFFF || v >= 0xD800 && v < 0xE000) {
                return false;
            }
        }
        return true;
    }
}
