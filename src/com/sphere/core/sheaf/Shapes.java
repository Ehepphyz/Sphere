package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Operations on the lists, the missing values and the records themselves: none computes a number, each makes a new map of
 * where the elements are.
 */
final class Shapes {

    private Shapes() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Lists
    // ------------------------------------------------------------------------------------------------------------------

    /** How many elements each list of an axis has. */
    static Layout num(Layout x, int axis) {
        return Axis.at(x, axis, l -> new Layout.Numbers(Reduce.count(l.spans)));
    }

    /** The place of each element along an axis. */
    static Layout localIndex(Layout x, int axis) {
        return Axis.keep(x, axis, l -> {
            final Spans p = l.spans.packed();
            return new Layout.Lists(p, new Layout.Numbers(p.locals().column()));
        });
    }

    /** What may be missing lists as lists, an empty one where one is missing; something else as lists of itself alone. */
    private static Layout.Lists asLists(Layout x) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Lists l -> l;
            case Layout.Nothing n -> new Layout.Lists(Spans.offsets(new int[1]), n);
            case Layout.Options o -> {
                final Layout.Lists l = asLists(o.content);
                final int[] lo = new int[o.length];
                final int[] hi = new int[o.length];
                for (int i = 0; i < lo.length; i++) {
                    final int p = o.index.at(i);
                    lo[i] = p < 0 ? 0 : l.spans.lo(p);
                    hi[i] = p < 0 ? 0 : l.spans.hi(p);
                }
                yield new Layout.Lists(Spans.ranges(lo, hi), l.content, l.meta);
            }
            case Layout.Variants v -> {
                final List<Layout> c = new ArrayList<>();
                for (Layout p : v.contents) {
                    c.add(p.now() instanceof Layout.Lists ? p : new Layout.Lists(Spans.regular(p.length, 1), p));
                }
                yield asLists(Merge.simplify((Layout.Variants) Layout.variants(v.tags, v.index, c, v.meta)));
            }
            case Layout.Fields _ -> throw new IllegalArgumentException("records are not lists: flatten a field of them");
            default -> new Layout.Lists(Spans.regular(y.length, 1), y);
        };
    }


    /** Lists of an axis put end to end in those outside them; null forgets every list, and what is missing with them. */
    static Layout flatten(Layout x, Integer axis) {
        if (axis == null) {
            return Merge.concat(leaves(x, true), true);
        }
        if (Axis.isOuter(x, axis)) {
            return x.now() instanceof Layout.Options o ? o.present() : x.now();
        }
        final Type t = x.type();
        if (t instanceof Type.Unknown) {
            return x;
        }
        if (axis > 0 ? axis >= t.most() : t.most() + axis < 1) {
            throw Axis.tooDeep(axis, t);
        }
        return Axis.keep(x, axis - 1, l -> {
            final Layout.Lists p = l.packed();
            return end(p.spans, p.content, p.meta);
        });
    }

    private static Layout end(Spans outer, Layout content, Meta meta) {
        final Layout y = content.now();
        if (y instanceof Layout.Text) {
            throw new IllegalArgumentException("strings are not lists of characters: there is no axis inside them");
        }
        if (y instanceof Layout.Fields r) {
            final List<Layout> c = new ArrayList<>();
            for (Layout f : r.contents) {
                c.add(end(outer, f, Meta.NONE));
            }
            return new Layout.Fields(r.names, c, outer.count, r.meta);
        }
        final Layout.Lists in = asLists(y).packed();
        return new Layout.Lists(in.spans.under(outer), in.content, meta);
    }

    /** What holds no list, in order: the numbers and texts of every field and depth. */
    static List<Layout> leaves(Layout x, boolean drop) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Lists l -> leaves(l.elements(), drop);
            case Layout.Options o -> {
                if (drop || !(Broadcast.isLeaf(o.content) && !(o.content.now() instanceof Layout.Fields))) {
                    yield leaves(o.present(), drop);
                }
                yield List.of(o);
            }
            case Layout.Fields r -> {
                final List<Layout> out = new ArrayList<>();
                for (Layout c : r.contents) {
                    out.addAll(leaves(c, drop));
                }
                yield out;
            }
            case Layout.Variants v -> {
                if (v.contents.stream().allMatch(c -> Broadcast.isLeaf(c) && !(c.now() instanceof Layout.Fields))) {
                    yield List.of(v);
                }
                // type after type when they are not all of one depth
                final List<Layout> out = new ArrayList<>();
                for (int t = 0; t < v.contents.size(); t++) {
                    out.addAll(leaves(v.project(t), drop));
                }
                yield out;
            }
            case Layout.Coded c -> List.of(c.decoded());
            default -> List.of(y);
        };
    }

    static Layout ravel(Layout x) {
        return Merge.concat(leaves(x, false), true);
    }

    /** Lists of a size. */
    static Layout unflatten(Layout x, int size, int axis) {
        return cut(x, axis, n -> {
            if (size < 1 || n % size != 0) {
                throw new IllegalArgumentException(n + " elements do not make lists of " + size);
            }
            return Spans.regular(n / size, size);
        });
    }

    /** Lists of these lengths, one after another; a missing length is a missing list. Along an inner axis no list is cut in two. */
    static Layout unflatten(Layout x, Layout counts, int axis) {
        Layout c = counts.now();
        // lengths in lists themselves say which list each new one belongs to
        Spans outer = null;
        while (c instanceof Layout.Lists l) {
            outer = l.spans.packed();
            c = l.elements().now();
        }
        Index known = null;
        if (c instanceof Layout.Options o) {
            known = o.index;
            c = o.content.now();
        }
        if (c instanceof Layout.Nothing) {
            c = new Layout.Numbers(Column.of(new long[0]));
        }
        if (!(c instanceof Layout.Numbers m) || !m.column.type.isInteger()) {
            throw new IllegalArgumentException("lengths of lists are integers, not " + counts.type().text());
        }
        final int[] lengths = new int[known == null ? m.length : known.length];
        for (int i = 0; i < lengths.length; i++) {
            final int p = known == null ? i : known.at(i);
            lengths[i] = p < 0 ? 0 : Math.toIntExact(m.column.whole(p));
            if (lengths[i] < 0) {
                throw new IllegalArgumentException("a list of " + lengths[i] + " elements");
            }
        }
        final Spans s = Spans.counts(lengths);
        final Index present = known;
        return cut(x, axis, n -> {
            if (s.total() != n) {
                throw new IllegalArgumentException("lists of " + s.total() + " elements in all for " + n + " elements");
            }
            return s;
        }, present, outer);
    }

    private interface Cut {
        Spans of(int elements);
    }

    private static Layout cut(Layout x, int axis, Cut cut) {
        return cut(x, axis, cut, null, null);
    }

    private static Layout cut(Layout x, int axis, Cut cut, Index known, Spans outer) {
        if (Axis.isOuter(x, axis)) {
            final Layout l = new Layout.Lists(cut.of(x.length), x);
            return known == null || known.isTotal() && !(known.isMask()) ? l : Layout.options(maskOf(known), l);
        }
        return Axis.keep(x, axis, l -> {
            final Layout.Lists p = l.packed();
            final Spans in = cut.of(p.content.length);
            final Layout.Lists lists = new Layout.Lists(in, p.content);
            final int[] o = new int[p.length + 1];
            final boolean said = outer != null && outer.count == p.length;
            int k = 0;
            for (int i = 0; i < p.length; i++) {
                final int end = p.spans.hi(i);
                while (k < in.count && (said ? k < outer.hi(i) : in.hi(k) <= end)) {
                    k++;
                }
                if ((k == 0 ? 0 : in.hi(k - 1)) != end) {
                    throw new IllegalArgumentException("the new lists do not end where list " + i + " does, at element " + end);
                }
                o[i + 1] = k;
            }
            return new Layout.Lists(Spans.offsets(o), known == null ? lists : Layout.options(maskOf(known), lists), p.meta);
        });
    }

    private static Index maskOf(Index known) {
        return Index.fill(known.length, i -> known.at(i) < 0 ? Index.NOWHERE : i);
    }

    /** One element of each list of an axis (the first at 0, the last at -1), missing where the list has not as many. */
    static Layout element(Layout x, int axis, int which) {
        return Axis.at(x, axis, l -> {
            final Spans s = l.spans;
            if (s.isRegular() && (which >= 0 ? which < s.size : -which <= s.size)) {
                return l.content.take(Index.fill(l.length, i -> which < 0 ? s.hi(i) + which : s.lo(i) + which));
            }
            return Layout.options(Index.fill(l.length, i -> {
                final int n = s.length(i);
                return which < 0 ? -which <= n ? s.hi(i) + which : Index.NOWHERE : which < n ? s.lo(i) + which : Index.NOWHERE;
            }), l.content);
        });
    }

    /** What may be missing as lists of one element or none. */
    static Layout singletons(Layout x, int axis) {
        return onElements(x, axis, y -> {
            if (y instanceof Layout.Options o) {
                final int[] n = new int[o.length + 1];
                for (int i = 0; i < o.length; i++) {
                    n[i + 1] = n[i] + (o.index.at(i) < 0 ? 0 : 1);
                }
                return new Layout.Lists(Spans.offsets(n), o.present());
            }
            return new Layout.Lists(Spans.regular(y.length, 1), y);
        });
    }

    /** Changes the elements along an axis, their number kept. */
    static Layout onElements(Layout x, int axis, Layout.Change f) {
        return Axis.keep(x, axis, l -> {
            final Layout.Lists p = l.packed();
            return new Layout.Lists(p.spans, f.of(p.content.now()), p.meta);
        });
    }

    /** Lists made at least so long with missing elements; exactly so long with {@code clip}. */
    static Layout pad(Layout x, int target, int axis, boolean clip) {
        if (target < 0) {
            throw new IllegalArgumentException("lists of " + target + " elements");
        }
        return Axis.keep(x, axis, l -> {
            final Spans s = l.spans;
            final Spans to;
            if (clip || s.isRegular()) {
                to = Spans.regular(l.length, clip ? target : Math.max(s.size, target));
            } else {
                final int[] n = s.lengths();
                for (int i = 0; i < n.length; i++) {
                    n[i] = Math.max(n[i], target);
                }
                to = Spans.counts(n);
            }
            final int[] p = new int[to.total()];
            Par.loop(l.length, 1 << 12, (a, b) -> {
                for (int i = a; i < b; i++) {
                    final int lo = s.lo(i);
                    final int n = s.length(i);
                    final int from = to.lo(i);
                    for (int k = 0, m = to.length(i); k < m; k++) {
                        p[from + k] = k < n ? lo + k : Index.NOWHERE;
                    }
                }
            });
            return new Layout.Lists(to, Layout.options(Index.of(p), l.content), l.meta);
        });
    }

    static Layout toRegular(Layout x, Integer axis) {
        if (axis == null) {
            final Layout y = x.now().map(c -> toRegular(c, null));
            return y instanceof Layout.Lists l ? regular(l) : y;
        }
        if (Axis.isOuter(x, axis)) {
            return x;
        }
        return Axis.keep(x, axis, Shapes::regular);
    }

    private static Layout.Lists regular(Layout.Lists l) {
        return l.spans.isRegular() ? l : new Layout.Lists(l.spans.toRegular(), l.content, l.meta);
    }

    static Layout fromRegular(Layout x, Integer axis) {
        if (axis == null) {
            final Layout y = x.now().map(c -> fromRegular(c, null));
            return y instanceof Layout.Lists l ? new Layout.Lists(l.spans.toRagged(), l.content, l.meta) : y;
        }
        if (Axis.isOuter(x, axis)) {
            return x;
        }
        return Axis.keep(x, axis, l -> new Layout.Lists(l.spans.toRagged(), l.content, l.meta));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Missing values
    // ------------------------------------------------------------------------------------------------------------------

    static Layout isNone(Layout x, int axis) {
        return onElements(x, axis, y -> {
            if (!(y instanceof Layout.Options o)) {
                return new Layout.Numbers(Column.fill(DType.BOOL, false, y.length));
            }
            final byte[] b = new byte[o.length];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (o.index.at(i) < 0 ? 1 : 0);
            }
            return new Layout.Numbers(Column.of(DType.BOOL, b));
        });
    }

    /** Without what is missing, along an axis or at every depth. */
    static Layout dropNone(Layout x, Integer axis) {
        if (axis == null) {
            final Layout y = x.now();
            final Layout c = y instanceof Layout.Options o ? o.present().now() : y;
            return deepDrop(c);
        }
        return Axis.keep(x, axis, Shapes::drop);
    }

    private static Layout deepDrop(Layout x) {
        final Layout y = x.now();
        if (y instanceof Layout.Lists l) {
            final Layout.Lists d = drop(l);
            return new Layout.Lists(d.spans, deepDrop(d.content), d.meta);
        }
        return y.map(Shapes::deepDrop);
    }

    private static Layout.Lists drop(Layout.Lists l) {
        if (!(l.content.now() instanceof Layout.Options)) {
            return l;
        }
        final Layout.Lists p = l.packed();
        final Layout.Options o = (Layout.Options) p.content.now();
        if (o.index.isTotal()) {
            return new Layout.Lists(p.spans, o.present(), p.meta);
        }
        final int[] n = new int[p.length + 1];
        for (int i = 0; i < p.length; i++) {
            int m = 0;
            for (int e = p.spans.lo(i), end = p.spans.hi(i); e < end; e++) {
                m += o.index.at(e) < 0 ? 0 : 1;
            }
            n[i + 1] = n[i] + m;
        }
        return new Layout.Lists(Spans.offsets(n), o.present(), p.meta);
    }

    /** NaN made missing. */
    static Layout nanToNone(Layout x) {
        final Layout y = x.now();
        if (y instanceof Layout.Numbers n && (!n.column.type.isDiscrete() || n.column.type.isTime())) {
            final Column c = n.column;
            final byte[] nan = Calc.apply(Op.ISNAN, c).flags();
            final long[] some = Bits.of(nan.length);
            for (int i = 0; i < nan.length; i++) {
                if (nan[i] == 0) {
                    Bits.set(some, i);
                }
            }
            return Layout.options(Index.masked(some, 0, nan.length), y);
        }
        return y.map(Shapes::nanToNone);
    }

    /** x where the mask says so (or, without {@code when}, where it does not), missing elsewhere and where the mask is. */
    static Broadcast.Action masked(boolean when) {
        return (y, depth) -> {
            Layout m = y[1];
            Index known = null;
            if (m instanceof Layout.Options o) {
                known = o.index;
                m = o.content.now();
            }
            if (!(m instanceof Layout.Numbers n)) {
                return null;
            }
            final byte[] b = n.column.flags();
            final int length = y[0].length;
            final long[] some = Bits.of(length);
            for (int i = 0; i < length; i++) {
                final int p = known == null ? i : known.at(i);
                if (p >= 0 && b[p] != 0 == when) {
                    Bits.set(some, i);
                }
            }
            return new Layout[] {Layout.options(Index.masked(some, 0, length), y[0])};
        };
    }

    /**
     * x where the condition is true, y elsewhere, missing where the condition is. A list of x that is missing is missing only
     * for the elements that are taken from it.
     */
    static Broadcast.Action where(boolean bools) {
        return (x, depth) -> {
            if (x[0] instanceof Layout.Options o) {
                // what is missing in x and y counts only where it is chosen
                final Index valid = o.index.valid();
                final Layout y = Broadcast.goOn(new Layout[] {o.present(), x[1].take(valid), x[2].take(valid)}, depth, where(bools))[0];
                return new Layout[] {Layout.options(o.index.ranks(), y, o.meta)};
            }
            if (x[0] instanceof Layout.Lists l && (x[1] instanceof Layout.Options || x[2] instanceof Layout.Options)) {
                final Layout.Lists c = l.packed();
                return Broadcast.goOn(new Layout[] {c, spread(x[1], c), spread(x[2], c)}, depth, where(bools));
            }
            if (!(x[0] instanceof Layout.Numbers c)) {
                return null;
            }
            if (x[1] instanceof Layout.Numbers a && x[2] instanceof Layout.Numbers b && a.column.type.isTime() == b.column.type.isTime()
                && (bools || a.column.type.isBool() == b.column.type.isBool())) {
                return new Layout[] {new Layout.Numbers(Calc.choose(c.column.cast(DType.BOOL), a.column, b.column), Meta.common(a.meta, b.meta))};
            }
            final byte[] f = c.column.flags();
            final int n = f.length;
            return new Layout[] {Merge.pick(Index.fill(n, i -> f[i] != 0 ? i : n + i), List.of(x[1], x[2]), bools)};
        };
    }

    /** What may be missing for a list as what may be missing for each element of the list. */
    private static Layout spread(Layout x, Layout.Lists as) {
        if (!(x instanceof Layout.Options o)) {
            return x;
        }
        final Layout y = o.content.now();
        final Index parents = as.spans.parents();
        if (!(y instanceof Layout.Lists l)) {
            return new Layout.Lists(as.spans, x.take(parents));
        }
        final int[] p = new int[parents.length];
        for (int i = 0; i < as.length; i++) {
            final int k = o.index.at(i);
            final int from = as.spans.lo(i);
            final int n = as.spans.length(i);
            if (k >= 0 && l.spans.length(k) != n) {
                throw new IllegalArgumentException("the lists do not line up: list " + i + " has " + n + " elements in the condition and "
                    + l.spans.length(k) + " in what is taken");
            }
            for (int e = 0; e < n; e++) {
                p[from + e] = k < 0 ? Index.NOWHERE : l.spans.lo(k) + e;
            }
        }
        return new Layout.Lists(as.spans, Layout.options(Index.of(p), l.content), l.meta);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Records
    // ------------------------------------------------------------------------------------------------------------------

    /** Records of one field for each array, as deep as they all go; what is missing inside them, or they themselves. */
    static Broadcast.Action zip(List<String> names, int limit, boolean optionOutside, Meta meta) {
        return (x, depth) -> {
            if (limit > 0 ? depth < limit : !Arrays.stream(x).allMatch(Broadcast::isLeaf)) {
                return null;
            }
            if (optionOutside) {
                for (Layout y : x) {
                    if (y instanceof Layout.Options) {
                        return null;
                    }
                }
            }
            return new Layout[] {new Layout.Fields(names, List.of(x), x[0].length, meta)};
        };
    }

    /** Records of arrays already of one shape, checked, nothing repeated. */
    static Layout zipSame(List<String> names, List<Layout> x, int limit, boolean optionOutside, Meta meta) {
        return Broadcast.run(x, null, new Broadcast.Rules(false, false), zip(names, limit, optionOutside, meta)).layouts()[0];
    }

    /** An array for each field. */
    static List<Layout> unzip(Layout x) {
        final List<Layout> out = new ArrayList<>();
        final List<String> names = x.type().fields();
        if (names.isEmpty()) {
            return List.of(x);
        }
        for (String n : names) {
            out.add(Slicer.field(x, n));
        }
        return out;
    }

    /** With one more field, or another in the place of one, down a path of fields. */
    static Layout withField(Layout x, Layout what, boolean single, List<String> path) {
        if (path.size() > 1) {
            final Layout inner = Slicer.find(x, path.get(0));
            final Layout next = inner == null ? null : withField(inner, what, single, path.subList(1, path.size()));
            if (next == null) {
                throw new IllegalArgumentException("no field '" + path.get(0) + "' to put '" + path.get(1) + "' in");
            }
            return withField(x, next, false, path.subList(0, 1));
        }
        final String name = path.get(0);
        return Broadcast.run(List.of(x, what), new boolean[] {false, single}, Broadcast.Rules.ALL, (y, depth) -> {
            final Layout base = y[0];
            if (base instanceof Layout.Fields r) {
                final Layout w = y[1];
                List<String> names = r.names;
                final List<Layout> c = new ArrayList<>(r.contents);
                final int at = name == null ? -1 : r.find(name);
                if (at >= 0) {
                    c.set(at, w);
                } else {
                    c.add(w);
                    if (names != null || name != null) {
                        final List<String> all = new ArrayList<>();
                        for (int i = 0; i < r.contents.size(); i++) {
                            all.add(r.name(i));
                        }
                        all.add(name == null ? Integer.toString(r.contents.size()) : name);
                        names = all;
                    }
                }
                return new Layout[] {new Layout.Fields(names, c, r.length, r.meta)};
            }
            if (base instanceof Layout.Options o && Broadcast.isLeaf(o)) {
                // the records that are missing stay so
                return null;
            }
            if (Broadcast.isLeaf(base) && !(base instanceof Layout.Options) && !(base instanceof Layout.Variants)) {
                throw new IllegalArgumentException("no records to add a field to in " + x.type().text());
            }
            return null;
        }).layouts()[0];
    }

    static Layout withoutField(Layout x, List<String> path) {
        final Layout y = x.now();
        if (y instanceof Layout.Fields r) {
            final int at = r.find(path.get(0));
            if (at < 0) {
                throw new IllegalArgumentException("no field '" + path.get(0) + "' in " + y.type().text());
            }
            final List<Layout> c = new ArrayList<>(r.contents);
            if (path.size() > 1) {
                c.set(at, withoutField(c.get(at), path.subList(1, path.size())));
                return r.with(c);
            }
            c.remove(at);
            List<String> names = r.names;
            if (names != null) {
                names = new ArrayList<>(names);
                names.remove(at);
            }
            return new Layout.Fields(names, c, r.length, r.meta);
        }
        if (y.parts().isEmpty()) {
            throw new IllegalArgumentException("no field '" + path.get(0) + "' in " + y.type().text());
        }
        return y.map(c -> withoutField(c, path));
    }

    /** The name of the records found first on the way down, or of the array itself when it has none. */
    static Layout withName(Layout x, String name) {
        final Layout y = x.now();
        if (y instanceof Layout.Fields r) {
            return r.with(r.meta.with(Meta.RECORD, name));
        }
        return y.map(c -> withName(c, name));
    }

    /** Records that may be missing as records whose fields may be. */
    static Layout mergeOptionOfRecords(Layout x, int axis) {
        return onElements(x, axis, y -> y instanceof Layout.Options o && o.content.now() instanceof Layout.Fields r
            ? new Layout.Fields(r.names, r.contents.stream().map(c -> Layout.options(o.index, c)).toList(), o.length, r.meta) : y);
    }

    /** Records of several types as records of the fields of all, missing where a record had not one. */
    static Layout mergeUnionOfRecords(Layout x, int axis) {
        return onElements(x, axis, y -> {
            final Index outer = y instanceof Layout.Options o ? o.index.ranks() : null;
            final Layout in = y instanceof Layout.Options o ? o.present().now() : y;
            if (!(in instanceof Layout.Variants v)) {
                return y;
            }
            final Set<String> names = new LinkedHashSet<>();
            for (Layout c : v.contents) {
                if (!(c.now() instanceof Layout.Fields r) || r.isTuple()) {
                    throw new IllegalArgumentException("not all of these are records with names: " + in.type().text());
                }
                names.addAll(((Layout.Fields) c.now()).names);
            }
            final List<Layout> fields = new ArrayList<>();
            for (String n : names) {
                final List<Layout> parts = new ArrayList<>();
                final int[] shift = new int[v.contents.size()];
                int at = 0;
                for (int t = 0; t < shift.length; t++) {
                    final Layout.Fields r = (Layout.Fields) v.contents.get(t).now();
                    final int i = r.find(n);
                    shift[t] = i < 0 ? -1 : at;
                    if (i >= 0) {
                        parts.add(r.contents.get(i));
                        at += r.length;
                    }
                }
                final Index where = Index.fill(v.length, i -> shift[v.tags[i]] < 0 ? Index.NOWHERE : shift[v.tags[i]] + v.index.at(i));
                fields.add(Layout.options(where, Merge.concat(parts, false)));
            }
            final Layout out = new Layout.Fields(List.copyOf(names), fields, v.length, Meta.NONE);
            return outer == null ? out : Layout.options(outer, out);
        });
    }

    /** Arrays of records given the same fields, missing everywhere where an array had not one. */
    static List<Layout> broadcastFields(List<Layout> x) {
        Type common = null;
        for (Layout y : x) {
            common = common == null ? y.type() : fieldsOf(common, y.type());
        }
        final List<Layout> out = new ArrayList<>();
        for (Layout y : x) {
            out.add(withFieldsOf(y, common));
        }
        return out;
    }

    private static Type fieldsOf(Type a, Type b) {
        if (a instanceof Type.Opt o) {
            return new Type.Opt(fieldsOf(o.of(), b), o.meta());
        }
        if (b instanceof Type.Opt o) {
            return fieldsOf(a, o.of());
        }
        if (a instanceof Type.ListOf l && b instanceof Type.ListOf m) {
            return new Type.ListOf(l.size(), fieldsOf(l.of(), m.of()), l.meta());
        }
        if (a instanceof Type.Rec r && b instanceof Type.Rec s && r.names() != null && s.names() != null) {
            final List<String> names = new ArrayList<>(r.names());
            final List<Type> types = new ArrayList<>(r.types());
            for (int i = 0; i < s.names().size(); i++) {
                final int at = names.indexOf(s.names().get(i));
                if (at < 0) {
                    names.add(s.names().get(i));
                    types.add(s.types().get(i));
                } else {
                    types.set(at, fieldsOf(types.get(at), s.types().get(i)));
                }
            }
            return new Type.Rec(names, types, r.meta());
        }
        return a;
    }

    private static Layout withFieldsOf(Layout x, Type t) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Options o -> Layout.options(o.index, withFieldsOf(o.content, t instanceof Type.Opt p ? p.of() : t), o.meta);
            case Layout.Lists l when bare(t) instanceof Type.ListOf m -> new Layout.Lists(l.spans, withFieldsOf(l.content, m.of()), l.meta);
            case Layout.Fields r when bare(t) instanceof Type.Rec s && !r.isTuple() && s.names() != null -> {
                final List<Layout> c = new ArrayList<>();
                for (int i = 0; i < s.names().size(); i++) {
                    final int at = r.find(s.names().get(i));
                    c.add(at < 0 ? Layout.options(Index.constant(Index.NOWHERE, r.length), new Layout.Nothing())
                        : withFieldsOf(r.contents.get(at), s.types().get(i)));
                }
                yield new Layout.Fields(s.names(), c, r.length, r.meta);
            }
            default -> y;
        };
    }

    private static Type bare(Type t) {
        return t instanceof Type.Opt o ? o.of() : t;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Types
    // ------------------------------------------------------------------------------------------------------------------

    /** Every number in another type; the unknown too with {@code unknown}. */
    static Layout cast(Layout x, DType t, boolean unknown) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Numbers n -> new Layout.Numbers(n.column.cast(t), n.meta);
            case Layout.Nothing n -> unknown ? new Layout.Numbers(Column.of(t, t.store(0)), n.meta) : n;
            default -> y.map(c -> cast(c, t, unknown));
        };
    }

    /** Made of a type exactly: numbers converted, lists given one size, fields put in order, what may be missing said so or not. */
    static Layout enforce(Layout x, Type t) {
        return enforce(x, t, "the array");
    }

    private static Layout enforce(Layout x, Type t, String path) {
        final Layout y = x.now();
        if (y.type().equals(t)) {
            return y;
        }
        if (t instanceof Type.Opt o) {
            return y instanceof Layout.Options p ? Layout.options(p.index, enforce(p.content, o.of(), path), o.meta())
                : Layout.options(Index.identity(y.length), enforce(y, o.of(), path), o.meta());
        }
        if (y instanceof Layout.Options p && !(t instanceof Type.Uni)) {
            if (!p.index.isTotal()) {
                throw new IllegalArgumentException(path + " has " + p.index.missing() + " missing elements: it cannot be " + t.text());
            }
            return enforce(p.present(), t, path);
        }
        if (y instanceof Layout.Nothing) {
            return empty(t);
        }
        if (y instanceof Layout.Variants v && !(t instanceof Type.Uni)) {
            final Layout one = Merge.simplify(v);
            if (!(one instanceof Layout.Variants u)) {
                return enforce(one, t, path);
            }
            final List<Layout> c = new ArrayList<>();
            final Layout.Variants p = u.packed();
            for (Layout k : p.contents) {
                c.add(k.length == 0 ? empty(t) : enforce(k, t, path));
            }
            return enforce(Merge.simplify((Layout.Variants) keepVariants(p, c)), t, path);
        }
        return switch (t) {
            case Type.Num n when y instanceof Layout.Numbers m -> new Layout.Numbers(m.column.cast(n.of()), n.meta());
            // dates and complex numbers as text formats have them
            case Type.Num n when n.of().kind == DType.Kind.DATETIME && y instanceof Layout.Text m && !m.raw ->
                Strings.toNumbers(m, n.of()).with(n.meta());
            case Type.Num n when n.of().isComplex() && y instanceof Layout.Fields f && f.contents.size() == 2 && f.find("real") == 0 && f.find("imag") == 1 ->
                new Layout.Numbers(Calc.complex(real(f, 0, n.of(), path), real(f, 1, n.of(), path)), n.meta());
            case Type.Str s when y instanceof Layout.Text m -> new Layout.Text(m.spans, m.chars, s.raw(), s.meta());
            case Type.Str _ when y instanceof Layout.Coded c -> enforce(c.decoded(), t, path);
            // strings of bytes are lists of whole numbers from 0 to 255, and the other way round
            case Type.Str s when s.raw() && y instanceof Layout.Lists m && m.content.now() instanceof Layout.Numbers k && k.column.type.isInteger() ->
                new Layout.Text(m.spans, toBytes(k.column, path), true, s.meta());
            case Type.ListOf l when y instanceof Layout.Text m && m.raw && l.of() instanceof Type.Num ->
                enforce(new Layout.Lists(m.spans, new Layout.Numbers(m.chars)), t, path);
            case Type.ListOf l when y instanceof Layout.Lists m -> {
                final Layout.Lists p = l.size() == Type.VAR ? m : m.packed();
                final Spans s = l.size() == Type.VAR ? p.spans.toRagged() : p.length == 0 ? Spans.regular(0, l.size()) : p.spans.toRegular();
                if (l.size() != Type.VAR && s.size != l.size()) {
                    throw new IllegalArgumentException(path + " has lists of " + s.size + " elements, not " + l.size());
                }
                yield new Layout.Lists(s, enforce(p.content, l.of(), path + ", inside"), l.meta());
            }
            case Type.Rec r when y instanceof Layout.Fields f -> {
                final List<Layout> c = new ArrayList<>();
                for (int i = 0; i < r.types().size(); i++) {
                    final String name = r.names() == null ? Integer.toString(i) : r.names().get(i);
                    final int at = r.names() != null && f.isTuple() ? i < f.contents.size() ? i : -1 : f.find(name);
                    if (at < 0) {
                        if (!(r.types().get(i) instanceof Type.Opt o)) {
                            throw new IllegalArgumentException(path + " has no field " + name + ", which " + r.types().get(i).text() + " needs");
                        }
                        c.add(Layout.options(Index.constant(Index.NOWHERE, f.length), empty(o.of())));
                    } else {
                        c.add(enforce(f.contents.get(at), r.types().get(i), path + ", field " + name));
                    }
                }
                yield new Layout.Fields(r.names(), c, f.length, r.meta());
            }
            case Type.Cat c -> {
                final Layout.Coded k = y instanceof Layout.Coded d ? d : Groups.encode(y);
                yield new Layout.Coded(k.codes, enforce(k.dictionary, c.of(), path), c.meta());
            }
            case Type.Uni u -> union(y, u, path);
            case Type.Unknown _ -> throw new IllegalArgumentException(path + " has elements of type " + y.type().text() + ", not of none");
            default -> throw new IllegalArgumentException(path + " is " + y.type().text() + ", which does not make " + t.text());
        };
    }

    private static Column toBytes(Column c, String path) {
        if (c.type == DType.UINT8) {
            return c;
        }
        final long[] v = c.cast(DType.INT64).longs();
        final byte[] b = new byte[v.length];
        for (int i = 0; i < b.length; i++) {
            if (v[i] < 0 || v[i] > 255) {
                throw new IllegalArgumentException(path + " has a " + v[i] + ", which is no byte");
            }
            b[i] = (byte) v[i];
        }
        return Column.of(DType.UINT8, b);
    }

    private static Column real(Layout.Fields f, int i, DType complex, String path) {
        return ((Layout.Numbers) enforce(f.contents.get(i), new Type.Num(complex.real(), Meta.NONE), path + ", field " + f.name(i))).column;
    }

    private static Layout keepVariants(Layout.Variants v, List<Layout> contents) {
        final Layout w = Layout.variants(v.tags, v.index, contents, v.meta);
        return w instanceof Layout.Variants ? w : v;
    }

    /** Each element of the first of the types it is of: exactly if it can be, or by its kind and what is in it. */
    private static Layout union(Layout x, Type.Uni u, String path) {
        final int types = u.types().size();
        final byte[] tags = new byte[x.length];
        java.util.Arrays.fill(tags, (byte) -1);
        for (int exact = 1; exact >= 0; exact--) {
            for (int k = 0; k < types; k++) {
                final boolean[] f = fits(x, u.types().get(k), exact == 1);
                for (int i = 0; i < tags.length; i++) {
                    if (tags[i] < 0 && f[i]) {
                        tags[i] = (byte) k;
                    }
                }
            }
        }
        final int[] n = new int[types];
        final int[] rank = new int[tags.length];
        for (int i = 0; i < tags.length; i++) {
            if (tags[i] < 0) {
                throw new IllegalArgumentException(path + " has at " + i + " an element that is of none of the types of " + u.text() + ": "
                    + Show.element(x, i, 60, 6));
            }
            rank[i] = n[tags[i]]++;
        }
        final List<Layout> contents = new ArrayList<>();
        for (int k = 0; k < types; k++) {
            final int[] of = new int[n[k]];
            for (int i = 0; i < tags.length; i++) {
                if (tags[i] == k) {
                    of[rank[i]] = i;
                }
            }
            contents.add(n[k] == 0 ? empty(u.types().get(k)) : enforce(x.take(Index.of(of)).compact(), u.types().get(k), path));
        }
        return Layout.variants(tags, Index.of(rank), contents, u.meta());
    }

    /** Whether each element is of a type: the very one, or one it is brought to without losing anything. */
    private static boolean[] fits(Layout x, Type t, boolean exact) {
        final Layout y = x.now();
        final int n = y.length;
        final boolean[] out = new boolean[n];
        final Type u = bare(t);
        switch (y) {
            case Layout.Options o -> {
                final boolean[] in = fits(o.content, u, exact);
                for (int i = 0; i < n; i++) {
                    final int p = o.index.at(i);
                    out[i] = p < 0 ? t instanceof Type.Opt : in[p];
                }
            }
            case Layout.Variants v -> {
                final boolean[][] in = new boolean[v.contents.size()][];
                for (int k = 0; k < in.length; k++) {
                    in[k] = fits(v.contents.get(k), u, exact);
                }
                for (int i = 0; i < n; i++) {
                    out[i] = in[v.tags[i]][v.index.at(i)];
                }
            }
            case Layout.Coded c -> {
                final boolean[] in = fits(c.dictionary, u instanceof Type.Cat k ? k.of() : u, exact);
                for (int i = 0; i < n; i++) {
                    out[i] = in[c.codes.at(i)];
                }
            }
            case Layout.Numbers m when u instanceof Type.Num k -> {
                final DType a = m.column.type;
                final DType b = k.of();
                final boolean same = a.equals(b);
                if (same || !exact && a.isBool() == b.isBool() && a.isTime() == b.isTime() && (b.isComplex() || !a.isComplex())) {
                    for (int i = 0; i < n; i++) {
                        out[i] = same || !b.isInteger() || a.isInteger() || m.column.real(i) == Math.rint(m.column.real(i));
                    }
                }
            }
            case Layout.Text s when u instanceof Type.Str k -> Arrays.fill(out, s.raw == k.raw());
            case Layout.Lists l when u instanceof Type.ListOf k -> {
                final boolean[] in = fits(l.content, k.of(), exact);
                for (int i = 0; i < n; i++) {
                    out[i] = k.size() == Type.VAR || l.spans.length(i) == k.size();
                    for (int e = l.spans.lo(i), end = l.spans.hi(i); e < end && out[i]; e++) {
                        out[i] = in[e];
                    }
                }
            }
            case Layout.Fields f when u instanceof Type.Rec r -> {
                Arrays.fill(out, f.isTuple() == (r.names() == null) || f.isTuple());
                final boolean[] used = new boolean[f.contents.size()];
                for (int k = 0; k < r.types().size(); k++) {
                    final int at = r.names() == null || f.isTuple() ? k < used.length ? k : -1 : f.find(r.names().get(k));
                    final boolean[] in = at < 0 ? null : fits(f.contents.get(at), r.types().get(k), exact);
                    for (int i = 0; i < n; i++) {
                        out[i] &= at < 0 ? r.types().get(k) instanceof Type.Opt : in[i];
                    }
                    if (at >= 0) {
                        used[at] = true;
                    }
                }
                for (int k = 0; k < used.length; k++) {
                    if (!used[k]) {
                        // a field the type has not: missing in the elements that are of the type
                        final Layout.Options o = f.contents.get(k).now() instanceof Layout.Options p ? p : null;
                        for (int i = 0; i < n; i++) {
                            out[i] &= o != null && o.index.at(i) < 0;
                        }
                    }
                }
            }
            default -> {
                if (u instanceof Type.Uni a) {
                    for (Type k : a.types()) {
                        final boolean[] in = fits(y, k, exact);
                        for (int i = 0; i < n; i++) {
                            out[i] |= in[i];
                        }
                    }
                } else if (u instanceof Type.Cat k) {
                    return fits(y, k.of(), exact);
                }
            }
        }
        return out;
    }

    /** No element, of a type. */
    static Layout empty(Type t) {
        return switch (t) {
            case Type.Unknown u -> new Layout.Nothing(u.meta());
            case Type.Num n -> new Layout.Numbers(Column.of(n.of(), n.of().store(0)), n.meta());
            case Type.Str s -> new Layout.Text(Spans.offsets(new int[1]), Column.of(DType.UINT8, new byte[0]), s.raw(), s.meta());
            case Type.ListOf l -> new Layout.Lists(l.size() == Type.VAR ? Spans.offsets(new int[1]) : Spans.regular(0, l.size()),
                empty(l.of()), l.meta());
            case Type.Opt o -> Layout.options(Index.identity(0), empty(o.of()), o.meta());
            case Type.Rec r -> new Layout.Fields(r.names(), r.types().stream().map(Shapes::empty).toList(), 0, r.meta());
            case Type.Uni u -> Layout.variants(new byte[0], Index.identity(0), u.types().stream().map(Shapes::empty).toList(), u.meta());
            case Type.Cat c -> new Layout.Coded(Index.identity(0), empty(c.of()), c.meta());
        };
    }

    /** So many elements of a type that say nothing: zeros, empty strings and lists, what is missing where something may be. */
    static Layout blank(Type t, int n) {
        return switch (t) {
            case Type.Unknown u -> Layout.options(Index.constant(Index.NOWHERE, n), new Layout.Nothing(u.meta()));
            case Type.Num m -> new Layout.Numbers(Column.of(m.of(), m.of().store(n)), m.meta());
            case Type.Str s -> new Layout.Text(Spans.offsets(new int[n + 1]), Column.of(DType.UINT8, new byte[0]), s.raw(), s.meta());
            case Type.ListOf l when l.size() == Type.VAR -> new Layout.Lists(Spans.offsets(new int[n + 1]), empty(l.of()), l.meta());
            case Type.ListOf l -> new Layout.Lists(Spans.regular(n, l.size()), blank(l.of(), Math.multiplyExact(n, l.size())), l.meta());
            case Type.Opt o -> Layout.options(Index.constant(Index.NOWHERE, n), empty(o.of()), o.meta());
            case Type.Rec r -> new Layout.Fields(r.names(), r.types().stream().map(f -> blank(f, n)).toList(), n, r.meta());
            case Type.Uni u -> {
                final List<Layout> c = new ArrayList<>();
                for (int k = 0; k < u.types().size(); k++) {
                    c.add(k == 0 ? blank(u.types().get(0), n) : empty(u.types().get(k)));
                }
                yield Layout.variants(new byte[n], Index.identity(n), c, u.meta());
            }
            case Type.Cat c -> new Layout.Coded(Index.constant(0, n), blank(c.of(), n == 0 ? 0 : 1), c.meta());
        };
    }

    /** The elements at the places of a map, and where it goes nowhere one that says nothing: for formats that keep a place for it. */
    static Layout filled(Layout x, Index index) {
        final Layout y = x.now();
        if (index.isTotal()) {
            return y.take(index);
        }
        final int n = index.length;
        return switch (y) {
            case Layout.Nothing e -> blank(new Type.Unknown(e.meta), n);
            case Layout.Numbers m -> new Layout.Numbers(Column.concat(m.column.type, List.of(m.column, Column.of(m.column.type, m.column.type.store(1))))
                .take(Index.fill(n, i -> index.at(i) < 0 ? m.length : index.at(i))), m.meta);
            case Layout.Text t -> new Layout.Text(filled(t.spans, index), t.chars, t.raw, t.meta);
            case Layout.Lists l when !l.spans.isRegular() -> new Layout.Lists(filled(l.spans, index), l.content, l.meta);
            case Layout.Lists l -> {
                final int size = l.spans.size;
                yield new Layout.Lists(Spans.regular(n, size), size == 0 ? l.content.take(Index.identity(0)) : filled(l.content,
                    Index.fill(Math.multiplyExact(n, size), i -> index.at(i / size) < 0 ? Index.NOWHERE : l.spans.lo(index.at(i / size)) + i % size)), l.meta);
            }
            case Layout.Options o -> Layout.options(index, o);
            case Layout.Fields r -> new Layout.Fields(r.names, r.contents.stream().map(c -> filled(c, index)).toList(), n, r.meta);
            case Layout.Variants v -> {
                final List<Layout> c = new ArrayList<>(v.contents);
                if (c.get(0).length == 0) {
                    c.set(0, blank(c.get(0).type(), 1));
                }
                final byte[] tags = new byte[n];
                for (int i = 0; i < n; i++) {
                    tags[i] = index.at(i) < 0 ? 0 : v.tags[index.at(i)];
                }
                yield Layout.variants(tags, Index.fill(n, i -> index.at(i) < 0 ? 0 : v.index.at(index.at(i))), c, v.meta);
            }
            case Layout.Coded c -> new Layout.Coded(Index.fill(n, i -> index.at(i) < 0 ? 0 : c.codes.at(index.at(i))),
                c.dictionary.length == 0 ? blank(c.dictionary.type(), 1) : c.dictionary, c.meta);
            case Layout.Later _ -> throw new IllegalStateException();
        };
    }

    private static Spans filled(Spans s, Index index) {
        final int[] lo = new int[index.length];
        final int[] hi = new int[index.length];
        for (int i = 0; i < lo.length; i++) {
            final int p = index.at(i);
            if (p >= 0) {
                lo[i] = s.lo(p);
                hi[i] = s.hi(p);
            }
        }
        return Spans.ranges(lo, hi);
    }

    /** Numbers replaced by one value and strings by a text, in another type if one is given; everything else kept. */
    static Layout full(Layout x, Object value, String text, DType type) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Numbers n -> new Layout.Numbers(Column.fill(type != null ? type : n.column.type, value, n.length), n.meta);
            case Layout.Text t -> {
                if (type != null) {
                    yield new Layout.Numbers(Column.fill(type, value, t.length));
                }
                final Layout.Text one = Layout.strings(List.of(text));
                yield new Layout.Text(one.spans, one.chars, t.raw, t.meta).take(Index.constant(0, t.length));
            }
            case Layout.Coded c -> full(c.decoded(), value, text, type);
            default -> y.map(c -> full(c, value, text, type));
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Equality
    // ------------------------------------------------------------------------------------------------------------------

    /** What two comparisons of arrays may overlook. */
    record Tolerance(double relative, double absolute, boolean equalNan, boolean types, boolean metas, boolean regular) {
        static final Tolerance NONE = new Tolerance(0, 0, false, true, true, true);
    }

    /** The first difference of two arrays, null when there is none. */
    static String difference(Layout x, Layout y, Tolerance t) {
        return difference(x, y, t, "the arrays");
    }

    private static String difference(Layout x, Layout y, Tolerance t, String path) {
        final Layout a = x.now();
        final Layout b = y.now();
        if (a.length != b.length) {
            return path + " have " + a.length + " and " + b.length + " elements";
        }
        if (t.metas && !a.meta.equals(b.meta)) {
            return path + " are said to be " + a.meta + " and " + b.meta;
        }
        if (!t.metas && !java.util.Objects.equals(a.meta.record(), b.meta.record())) {
            return path + " are records named " + a.meta.record() + " and " + b.meta.record();
        }
        if (a instanceof Layout.Coded != b instanceof Layout.Coded && !t.types) {
            return difference(a instanceof Layout.Coded c ? c.decoded() : a, b instanceof Layout.Coded c ? c.decoded() : b, t, path);
        }
        if (a instanceof Layout.Options || b instanceof Layout.Options) {
            if (t.types && a instanceof Layout.Options != b instanceof Layout.Options) {
                return path + " are of types " + a.type().text() + " and " + b.type().text();
            }
            final Layout.Options p = (Layout.Options) Layout.optional(a);
            final Layout.Options q = (Layout.Options) Layout.optional(b);
            for (int i = 0; i < p.length; i++) {
                if (p.index.at(i) < 0 != q.index.at(i) < 0) {
                    return path + ": element " + i + " is missing in one only";
                }
            }
            return difference(p.present(), q.present(), t, path);
        }
        if (a instanceof Layout.Nothing || b instanceof Layout.Nothing) {
            return t.types && a.getClass() != b.getClass() ? path + " are of types " + a.type().text() + " and " + b.type().text() : null;
        }
        if (a.getClass() != b.getClass()) {
            return path + " are of types " + a.type().text() + " and " + b.type().text();
        }
        return switch (a) {
            case Layout.Numbers n -> numbers(n.column, ((Layout.Numbers) b).column, t, path);
            case Layout.Text s -> {
                final Layout.Text u = (Layout.Text) b;
                if (s.raw != u.raw) {
                    yield path + " are strings and bytes";
                }
                for (int i = 0; i < s.length; i++) {
                    if (Order.compare(s.data(), s.spans.lo(i), s.spans.hi(i), u.data(), u.spans.lo(i), u.spans.hi(i)) != 0) {
                        yield path + ": element " + i + " is " + s.get(i) + " in one, " + u.get(i) + " in the other";
                    }
                }
                yield null;
            }
            case Layout.Lists l -> {
                final Layout.Lists m = (Layout.Lists) b;
                final int bad = l.spans.mismatch(m.spans);
                if (bad >= 0) {
                    yield path + ": list " + bad + " has " + l.spans.length(bad) + " and " + m.spans.length(bad) + " elements";
                }
                if (t.regular && l.spans.isRegular() != m.spans.isRegular()) {
                    yield path + ": lists of one size and lists of any";
                }
                yield difference(l.elements(), m.elements(), t, path + ", inside");
            }
            case Layout.Fields r -> {
                final Layout.Fields s = (Layout.Fields) b;
                if (r.contents.size() != s.contents.size() || r.isTuple() != s.isTuple()
                    || !r.isTuple() && !(r.names.equals(s.names) || r.names.containsAll(s.names))) {
                    yield path + " are of types " + a.type().text() + " and " + b.type().text();
                }
                for (int i = 0; i < r.contents.size(); i++) {
                    final String d = difference(r.contents.get(i), s.contents.get(s.find(r.name(i))), t, path + ", field " + r.name(i));
                    if (d != null) {
                        yield d;
                    }
                }
                yield null;
            }
            case Layout.Variants v -> {
                final Layout.Variants w = (Layout.Variants) b;
                for (int i = 0; i < v.length; i++) {
                    final String d = difference(v.contents.get(v.tags[i]).take(Index.run(v.index.at(i), 1, 1)),
                        w.contents.get(w.tags[i]).take(Index.run(w.index.at(i), 1, 1)), t, path + ", element " + i);
                    if (d != null) {
                        yield d;
                    }
                }
                yield null;
            }
            case Layout.Coded c -> difference(c.decoded(), ((Layout.Coded) b).decoded(), t, path);
            default -> null;
        };
    }

    private static String numbers(Column a, Column b, Tolerance t, String path) {
        if (t.types && !a.type.equals(b.type)) {
            return path + " are of types " + a.type.name() + " and " + b.type.name();
        }
        if (a.type.isTime() != b.type.isTime() || a.type.isTime() && a.type.kind != b.type.kind) {
            return path + " are of types " + a.type.name() + " and " + b.type.name();
        }
        final byte[] same;
        if (a.type.isDiscrete() && b.type.isDiscrete() || t.relative == 0 && t.absolute == 0) {
            final Column e = Calc.apply(Op.EQUAL, a, b);
            same = (a.type.isDiscrete() || !t.equalNan ? e
                : Calc.apply(Op.LOGICAL_OR, e, Calc.apply(Op.LOGICAL_AND, Calc.apply(Op.ISNAN, a), Calc.apply(Op.ISNAN, b)))).flags();
        } else {
            same = Calc.isClose(a, b, t.relative, t.absolute, t.equalNan).flags();
        }
        for (int i = 0; i < same.length; i++) {
            if (same[i] == 0) {
                return path + ": element " + i + " is " + a.get(i) + " in one, " + b.get(i) + " in the other";
            }
        }
        return null;
    }
}
