package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Arrays put one after another, whatever their types. Each kind of element (numbers, text, lists, records of the same
 * fields...) is brought together with its own, as deep as it goes: what differs becomes variants there and no higher, so that
 * lists stay lists whatever is in them.
 */
final class Merge {

    private Merge() {
    }

    /** What two types must share to become one. Unknown goes with anything; whether something may be missing does not count. */
    private static String kind(Type t, boolean bools) {
        return switch (t) {
            case Type.Unknown _ -> "";
            case Type.Num n -> n.of().isTime() ? n.of().kind.label : n.of().isBool() && !bools ? "bool" : "number";
            case Type.Str s -> s.raw() ? "bytes" : "string";
            case Type.ListOf _ -> "list";
            case Type.Opt o -> kind(o.of(), bools);
            case Type.Cat c -> kind(c.of(), bools);
            case Type.Rec r -> {
                final String name = r.meta().record();
                if (r.names() == null) {
                    yield "tuple " + r.types().size() + " " + name;
                }
                final List<String> n = new ArrayList<>(r.names());
                n.sort(null);
                yield "record " + n + " " + name;
            }
            case Type.Uni _ -> null;
        };
    }

    /** Whether two arrays make one of one type. */
    static boolean goTogether(Type a, Type b, boolean bools) {
        final String x = kind(a, bools);
        final String y = kind(b, bools);
        return x != null && y != null && (x.isEmpty() || y.isEmpty() || x.equals(y));
    }

    /** One after another. With {@code bools}, booleans beside numbers become numbers. */
    static Layout concat(List<Layout> parts, boolean bools) {
        final List<Layout> p = new ArrayList<>();
        int n = 0;
        boolean options = false;
        boolean variants = false;
        for (Layout x : parts) {
            final Layout y = x.now();
            n = Math.addExact(n, y.length);
            options |= y instanceof Layout.Options;
            variants |= y instanceof Layout.Variants;
            p.add(y);
        }
        if (p.size() == 1 && !variants) {
            return p.get(0);
        }
        if (p.isEmpty()) {
            return new Layout.Nothing();
        }
        if (options) {
            return options(p, bools);
        }
        final List<Layout> known = new ArrayList<>();
        for (Layout x : p) {
            if (!(x instanceof Layout.Nothing)) {
                known.add(x);
            }
        }
        if (known.isEmpty()) {
            return p.get(0);
        }
        if (!variants) {
            String kind = null;
            boolean same = true;
            for (Layout x : known) {
                final String k = kind(x.type(), bools);
                same &= kind == null || k.equals(kind);
                kind = k;
            }
            if (same) {
                return known.size() == 1 ? known.get(0) : alike(known, bools);
            }
        }
        return variants(known, n, bools);
    }

    private static Layout options(List<Layout> parts, boolean bools) {
        final List<Layout> contents = new ArrayList<>();
        final List<Index> index = new ArrayList<>();
        int at = 0;
        Meta m = null;
        for (Layout x : parts) {
            final Layout c;
            if (x instanceof Layout.Options o) {
                c = o.content.now();
                index.add(o.index.shifted(at));
                m = m == null ? o.meta : Meta.common(m, o.meta);
            } else {
                c = x;
                index.add(Index.run(at, 1, x.length));
            }
            contents.add(c);
            at = Math.addExact(at, c.length);
        }
        return Layout.options(Index.concat(index.toArray(new Index[0])), concat(contents, bools), m);
    }

    private static Meta common(List<Layout> parts) {
        Meta m = parts.get(0).meta;
        for (Layout x : parts) {
            m = Meta.common(m, x.meta);
        }
        return m;
    }

    /** Parts of one kind. */
    private static Layout alike(List<Layout> parts, boolean bools) {
        final Meta m = common(parts);
        boolean coded = false;
        boolean all = true;
        for (Layout x : parts) {
            coded |= x instanceof Layout.Coded;
            all &= x instanceof Layout.Coded;
        }
        if (all) {
            return coded(parts, bools, m);
        }
        if (coded) {
            return concat(parts.stream().map(x -> x instanceof Layout.Coded c ? c.decoded() : x).toList(), bools);
        }
        final Layout first = parts.get(0);
        return switch (first) {
            case Layout.Numbers n -> {
                DType t = n.column.type;
                final List<Column> c = new ArrayList<>();
                for (Layout x : parts) {
                    c.add(((Layout.Numbers) x).column);
                    t = DType.common(t, ((Layout.Numbers) x).column.type);
                }
                yield new Layout.Numbers(Column.concat(t, c), m);
            }
            case Layout.Text t -> {
                final List<Column> c = new ArrayList<>();
                final List<Spans> s = new ArrayList<>();
                for (Layout x : parts) {
                    final Layout.Text u = ((Layout.Text) x).packed();
                    c.add(u.chars);
                    s.add(u.spans);
                }
                yield new Layout.Text(join(s, c.stream().mapToInt(x -> x.length).toArray()), Column.concat(DType.UINT8, c), t.raw, m);
            }
            case Layout.Lists _ -> {
                final List<Layout> c = new ArrayList<>();
                final List<Spans> s = new ArrayList<>();
                for (Layout x : parts) {
                    final Layout.Lists u = (Layout.Lists) x;
                    // lists that leave most of their content unread are not worth carrying it along
                    final Layout.Lists v = u.spans.total() < u.content.length / 2 || u.spans.isRegular() ? u.packed() : u;
                    c.add(v.content);
                    s.add(v.spans);
                }
                yield new Layout.Lists(join(s, c.stream().mapToInt(x -> x.length).toArray()), concat(c, bools), m);
            }
            case Layout.Fields f -> {
                final List<Layout> c = new ArrayList<>();
                int n = 0;
                for (Layout x : parts) {
                    n = Math.addExact(n, x.length);
                }
                for (int i = 0; i < f.contents.size(); i++) {
                    final List<Layout> of = new ArrayList<>();
                    for (Layout x : parts) {
                        final Layout.Fields g = (Layout.Fields) x;
                        of.add(g.contents.get(f.names == null ? i : g.find(f.names.get(i))));
                    }
                    c.add(field(f.name(i), of, bools));
                }
                yield new Layout.Fields(f.names, c, n, m);
            }
            default -> throw new IllegalStateException(first.kind());
        };
    }

    /** A field of records put one after another: one that is not read in all of them yet is read when it is used. */
    private static Layout field(String name, List<Layout> parts, boolean bools) {
        final Type t = parts.get(0).type();
        if (parts.size() < 2 || parts.stream().noneMatch(x -> x instanceof Layout.Later l && !l.isRead()) || !parts.stream().allMatch(x -> x.type().equals(t))) {
            return concat(parts, bools);
        }
        return Stored.pieces(t, Stored.starts(parts.stream().mapToInt(x -> x.length).toArray()), name,
            (k, wanted) -> parts.get(k) instanceof Layout.Later l ? l.get(wanted) : parts.get(k));
    }

    /** Lists over parts put one after another, each starting where the one before ends. */
    static Spans join(List<Spans> parts, int[] sizes) {
        int count = 0;
        boolean regular = true;
        boolean endToEnd = true;
        long at = 0;
        for (int i = 0; i < parts.size(); i++) {
            final Spans s = parts.get(i);
            count = Math.addExact(count, s.count);
            regular &= s.isRegular() && s.size == parts.get(0).size && s.total() == sizes[i] && s.isEndToEnd() && (s.count == 0 || s.lo(0) == 0);
            endToEnd &= s.isEndToEnd() && (s.count == 0 ? sizes[i] == 0 : s.lo(0) == 0 && s.hi(s.count - 1) == sizes[i]);
            at += sizes[i];
        }
        if (at > Integer.MAX_VALUE) {
            throw Spans.tooMany();
        }
        if (regular) {
            return Spans.regular(count, parts.get(0).size);
        }
        final int[] lo = new int[count + 1];
        final int[] hi = endToEnd ? null : new int[count];
        int k = 0;
        int shift = 0;
        for (int i = 0; i < parts.size(); i++) {
            final Spans s = parts.get(i);
            for (int j = 0; j < s.count; j++, k++) {
                lo[k] = s.lo(j) + shift;
                if (hi != null) {
                    hi[k] = s.hi(j) + shift;
                }
            }
            shift += sizes[i];
        }
        lo[count] = shift;
        return hi == null ? Spans.offsets(lo) : Spans.ranges(Arrays.copyOf(lo, count), hi);
    }

    /** Dictionaries made one, a value of several once. */
    private static Layout coded(List<Layout> parts, boolean bools, Meta m) {
        boolean one = true;
        final Layout.Coded first = (Layout.Coded) parts.get(0);
        for (Layout x : parts) {
            one &= ((Layout.Coded) x).dictionary == first.dictionary;
        }
        final Index[] codes = new Index[parts.size()];
        if (one) {
            for (int i = 0; i < codes.length; i++) {
                codes[i] = ((Layout.Coded) parts.get(i)).codes;
            }
            return new Layout.Coded(Index.concat(codes), first.dictionary, m);
        }
        final List<Layout> d = new ArrayList<>();
        int at = 0;
        for (int i = 0; i < codes.length; i++) {
            final Layout.Coded c = (Layout.Coded) parts.get(i);
            codes[i] = c.codes.shifted(at);
            at += c.dictionary.length;
            d.add(c.dictionary);
        }
        final Layout.Coded all = Groups.encode(concat(d, bools));
        return new Layout.Coded(all.codes.take(Index.concat(codes)), all.dictionary, m);
    }

    /** Parts of several kinds, variants among them or not: one content for each kind. */
    private static Layout variants(List<Layout> parts, int n, boolean bools) {
        final Map<String, Integer> tags = new LinkedHashMap<>();
        final List<List<Layout>> of = new ArrayList<>();
        final List<Integer> sizes = new ArrayList<>();
        final byte[] tag = new byte[n];
        final int[] index = new int[n];
        int at = 0;
        Meta m = null;
        for (Layout x : parts) {
            final Layout.Variants v = x instanceof Layout.Variants u ? u.packed() : null;
            final List<Layout> contents = v == null ? List.of(x) : v.contents;
            if (v != null) {
                m = m == null ? v.meta : Meta.common(m, v.meta);
            }
            final int[] t = new int[contents.size()];
            final int[] from = new int[contents.size()];
            for (int i = 0; i < t.length; i++) {
                final Layout c = contents.get(i).now();
                if (c instanceof Layout.Nothing) {
                    continue;
                }
                final String k = kind(c.type(), bools);
                Integer where = tags.get(k);
                if (where == null) {
                    where = of.size();
                    if (where > Byte.MAX_VALUE) {
                        throw new IllegalArgumentException("more than " + Byte.MAX_VALUE + " different types in one array");
                    }
                    tags.put(k, where);
                    of.add(new ArrayList<>());
                    sizes.add(0);
                }
                t[i] = where;
                from[i] = sizes.get(where);
                of.get(where).add(c);
                sizes.set(where, from[i] + c.length);
            }
            for (int i = 0; i < x.length; i++, at++) {
                final int k = v == null ? 0 : v.tags[i];
                tag[at] = (byte) t[k];
                index[at] = from[k] + (v == null ? i : v.index.at(i));
            }
        }
        if (of.isEmpty()) {
            return new Layout.Nothing();
        }
        final List<Layout> contents = new ArrayList<>();
        for (List<Layout> l : of) {
            contents.add(l.size() == 1 ? l.get(0) : concat(l, bools));
        }
        return Layout.variants(tag, Index.of(index), contents, m == null ? Meta.NONE : m);
    }

    /** Variants whose types can become one made so; the same variants when they cannot. */
    static Layout simplify(Layout.Variants v) {
        return variants(List.of(v), v.length, true);
    }

    /** The elements of one or another array, element by element: from {@code a} where the place is below its length. */
    static Layout pick(Index where, List<Layout> from, boolean bools) {
        return concat(from, bools).take(where);
    }

    /** Lists put end to end list by list: list i of the answer is list i of the first, then list i of the second... */
    static Layout side(List<Layout.Lists> parts, boolean bools) {
        final int n = parts.get(0).length;
        for (Layout.Lists l : parts) {
            if (l.length != n) {
                throw new IllegalArgumentException("arrays of " + n + " and " + l.length + " lists are not joined list by list");
            }
        }
        final List<Layout> contents = new ArrayList<>();
        final int[] shift = new int[parts.size()];
        int at = 0;
        boolean regular = true;
        int size = 0;
        for (int k = 0; k < shift.length; k++) {
            shift[k] = at;
            contents.add(parts.get(k).content);
            at = Math.addExact(at, parts.get(k).content.length);
            regular &= parts.get(k).spans.isRegular();
            size += Math.max(0, parts.get(k).spans.size);
        }
        final int[] lengths = new int[n];
        for (Layout.Lists l : parts) {
            for (int i = 0; i < n; i++) {
                lengths[i] = Math.addExact(lengths[i], l.spans.length(i));
            }
        }
        final Spans s = regular ? Spans.regular(n, size) : Spans.counts(lengths);
        final int[] index = new int[s.total()];
        for (int i = 0, o = 0; i < n; i++) {
            for (int k = 0; k < shift.length; k++) {
                final Spans p = parts.get(k).spans;
                for (int e = p.lo(i), end = p.hi(i); e < end; e++) {
                    index[o++] = e + shift[k];
                }
            }
        }
        return new Layout.Lists(s, concat(contents, bools).take(Index.of(index)), common(new ArrayList<>(parts)));
    }

    /**
     * Arrays joined along an axis; along an inner one, what is not a list there counts as a list of one element, and a missing
     * list as an empty one: the whole is missing only where every part is.
     */
    static Layout concatenate(List<Layout> parts, int axis, boolean bools) {
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("nothing to concatenate");
        }
        int a = axis;
        if (a < 0) {
            int depth = 0;
            for (Layout x : parts) {
                final Type t = x.type();
                if (t.least() != t.most()) {
                    throw new IllegalArgumentException("axis=" + axis + " means different lists for the parts of " + t.text()
                        + ": count it from the outside");
                }
                depth = Math.max(depth, t.least());
            }
            a += depth;
            if (a < 0) {
                throw Axis.tooDeep(axis, parts.get(0).type());
            }
        }
        if (a == 0) {
            return concat(parts, bools);
        }
        final int at = a;
        return Broadcast.together(parts, (x, depth) -> {
            if (depth < at) {
                return null;
            }
            boolean lists = false;
            boolean all = true;
            for (Layout y : x) {
                if (y instanceof Layout.Fields && y.type().most() > 1) {
                    return null;
                }
            }
            for (Layout y : x) {
                final boolean missing = y instanceof Layout.Options o && o.content.now() instanceof Layout.Lists;
                if (!missing && (y instanceof Layout.Options || y instanceof Layout.Variants) && y.type().most() > 1) {
                    return null;
                }
                lists |= missing || y instanceof Layout.Lists;
                all &= missing;
            }
            if (!lists) {
                throw Axis.tooDeep(axis, x[0].type());
            }
            final int n = x[0].length;
            final int[] some = new int[n];
            final List<Layout.Lists> l = new ArrayList<>();
            for (Layout y : x) {
                if (y instanceof Layout.Options o && o.content.now() instanceof Layout.Lists k) {
                    final int[] lo = new int[n];
                    final int[] hi = new int[n];
                    for (int i = 0; i < n; i++) {
                        final int p = o.index.at(i);
                        if (p >= 0) {
                            lo[i] = k.spans.lo(p);
                            hi[i] = k.spans.hi(p);
                            some[i]++;
                        }
                    }
                    l.add(new Layout.Lists(Spans.ranges(lo, hi), k.content, k.meta));
                } else {
                    l.add(y instanceof Layout.Lists k ? k : new Layout.Lists(Spans.regular(n, 1), y));
                }
            }
            final Layout joined = side(l, bools);
            return new Layout[] {all ? Layout.options(Index.fill(n, i -> some[i] == 0 ? Index.NOWHERE : i), joined) : joined};
        })[0];
    }

    /** What is missing replaced; at every level, or at one axis only. */
    static Layout fill(Layout x, Layout value, Integer axis) {
        if (axis == null) {
            return fillAll(x, value);
        }
        return Axis.keep(x, axis, l -> {
            final Layout.Lists p = l.packed();
            return new Layout.Lists(p.spans, fillHere(p.content, value), p.meta);
        });
    }

    private static Layout fillHere(Layout x, Layout value) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Options o -> {
                if (o.index.isTotal()) {
                    yield o.present();
                }
                final Layout c = o.content.now();
                if (c instanceof Layout.Numbers n && value.now() instanceof Layout.Numbers v
                    && kind(n.type(), true).equals(kind(v.type(), true)) && (v.column.literal || n.column.type.equals(v.column.type))
                    && !(n.column.type.isBool() ^ v.column.type.isBool())) {
                    // the numbers keep their type, a number written in the program takes it unless it is a finer one
                    final DType t = v.column.literal ? DType.commonWithLiteral(n.column.type, v.column.type) : n.column.type;
                    final Column all = Column.concat(t, List.of(n.column, v.column));
                    yield new Layout.Numbers(all.take(Index.fill(o.length, i -> o.index.at(i) < 0 ? n.length : o.index.at(i))), n.meta);
                }
                yield concat(List.of(c, value), false).take(Index.fill(o.length, i -> o.index.at(i) < 0 ? c.length : o.index.at(i)));
            }
            case Layout.Fields r -> r.with(r.contents.stream().map(c -> fillHere(c, value)).toList());
            default -> y;
        };
    }

    private static Layout fillAll(Layout x, Layout value) {
        final Layout y = x.now().map(c -> fillAll(c, value));
        return y instanceof Layout.Options ? fillHere(y, value) : y;
    }
}
