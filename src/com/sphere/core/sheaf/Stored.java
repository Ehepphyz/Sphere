package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * An array as the columns of a file. What columns have no word for is written in words they have, with a note of what it was:
 * complex numbers as records of two parts, and, where a format has none, one of several types as a record of which one field
 * is there. Others read something sensible, and what is read back here is what was written.
 */
final class Stored {

    /** Where the notes are kept in a file. */
    static final String META = "sphere:meta";
    private static final String COMPLEX = "__complex__";
    private static final String UNION = "__union__";
    private static final String EMPTY = "__empty__";

    private Stored() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // To columns
    // ------------------------------------------------------------------------------------------------------------------

    /** Columns with their names; an array that is not of records is one without a name. */
    record Table(List<String> names, List<Layout> columns, int rows, String about) {

        /** The same columns between two rows. */
        Table slice(int from, int to) {
            return new Table(names, columns.stream().map(c -> c.slice(from, to)).toList(), to - from, about);
        }
    }

    /** The columns of an array, for a format that has unions or not. */
    static Table table(Sheaf x, boolean unions) {
        final Layout y = lowered(x.layout(), unions).now();
        final Map<String, Object> said = new LinkedHashMap<>();
        if (x.isSingle()) {
            said.put("single", true);
        }
        if (x.axes() != null) {
            said.put("axes", x.axes());
        }
        final Map<String, Object> notes = new LinkedHashMap<>();
        x.notes().forEach((k, v) -> {
            if (!k.startsWith("@")) {
                notes.put(k, v);
            }
        });
        if (!notes.isEmpty()) {
            said.put("notes", notes);
        }
        if (y instanceof Layout.Fields r && y.meta.get(COMPLEX) == null && y.meta.get(UNION) == null && y.meta.get(EMPTY) == null) {
            if (!r.meta.isEmpty()) {
                said.put("parameters", r.meta.map());
            }
            final List<String> names = new ArrayList<>();
            for (int i = 0; i < r.contents.size(); i++) {
                names.add(r.name(i));
            }
            // one field without a name would be taken for no record
            if (r.isTuple() || names.equals(List.of(""))) {
                said.put(r.isTuple() ? "tuple" : "record", true);
            }
            return new Table(names, r.contents, r.length, said.isEmpty() ? null : Json.text(said));
        }
        return new Table(List.of(""), List.of(y), y.length, said.isEmpty() ? null : Json.text(said));
    }

    private static Layout lowered(Layout x, boolean unions) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Numbers n when n.column.type.isComplex() -> {
                final Column cells = Column.of(n.column.type.real(), n.column.cells());
                yield new Layout.Fields(List.of("real", "imag"), List.of(new Layout.Numbers(cells.take(Index.run(0, 2, n.length))),
                    new Layout.Numbers(cells.take(Index.run(1, 2, n.length)))), n.length, n.meta.with(COMPLEX, n.column.type.name()));
            }
            case Layout.Variants v when !unions -> {
                final List<String> names = new ArrayList<>();
                final List<Layout> c = new ArrayList<>();
                for (int k = 0; k < v.contents.size(); k++) {
                    final int tag = k;
                    names.add(Integer.toString(k));
                    c.add(Layout.options(Index.fill(v.length, i -> v.tags[i] == tag ? v.index.at(i) : Index.NOWHERE), lowered(v.contents.get(k), false)));
                }
                yield new Layout.Fields(names, c, v.length, v.meta.with(UNION, true));
            }
            case Layout.Fields r when r.contents.isEmpty() -> new Layout.Fields(List.of("none"),
                List.of(Layout.options(Index.constant(Index.NOWHERE, r.length), new Layout.Nothing())), r.length, r.meta.with(EMPTY, r.isTuple() ? "tuple" : "record"));
            default -> y.map(c -> lowered(c, unions));
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // From columns
    // ------------------------------------------------------------------------------------------------------------------

    /** The array of some columns, with what a file says of them. */
    static Sheaf sheaf(List<String> names, List<Layout> columns, int rows, Map<String, String> said) {
        final Map<String, Object> about = new LinkedHashMap<>();
        said.forEach((k, v) -> {
            // what others say of the records goes under names of their own
            if (k.equals(META) || k.endsWith(":parameters") || k.endsWith(":attrs")) {
                final Object o = parsed(v);
                if (k.equals(META) && o instanceof Map<?, ?> m) {
                    m.forEach((a, b) -> about.put(a.toString(), b));
                } else if (!said.containsKey(META)) {
                    final Map<String, Object> all = new LinkedHashMap<>();
                    for (Object p : o instanceof List<?> l ? l : Arrays.asList(o)) {
                        if (p instanceof Map<?, ?> m) {
                            m.forEach((a, b) -> all.put(a.toString(), b));
                        }
                    }
                    about.put(k.endsWith(":attrs") ? "notes" : "parameters", all);
                }
            }
        });
        final List<Layout> c = columns.stream().map(Stored::raised).toList();
        final Layout x;
        if (names.equals(List.of("")) && !Boolean.TRUE.equals(about.get("record")) && !Boolean.TRUE.equals(about.get("tuple"))) {
            x = c.get(0);
        } else {
            x = new Layout.Fields(Boolean.TRUE.equals(about.get("tuple")) ? null : names, c, rows, about.get("parameters") instanceof Map<?, ?> m ? meta(m) : Meta.NONE);
        }
        Sheaf s = Boolean.TRUE.equals(about.get("single")) ? Sheaf.single(x) : Sheaf.of(x);
        if (about.get("axes") instanceof List<?> l) {
            s = Sheaf.named(s, new ArrayList<>(l.stream().map(a -> a == null ? null : a.toString()).toList()));
        }
        return about.get("notes") instanceof Map<?, ?> m ? s.noting(meta(m).map()) : s;
    }

    private static Object parsed(String s) {
        try {
            return Json.parse(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static Meta meta(Map<?, ?> m) {
        final Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> {
            if (!"__array__".equals(k)) {
                out.put(k.toString(), v);
            }
        });
        return Meta.of(out);
    }

    private static boolean isLowered(Type t) {
        return switch (t) {
            case Type.Rec r -> r.meta().get(COMPLEX) != null || r.meta().get(UNION) != null || r.meta().get(EMPTY) != null
                || r.types().stream().anyMatch(Stored::isLowered);
            case Type.ListOf l -> isLowered(l.of());
            case Type.Opt o -> isLowered(o.of());
            case Type.Cat c -> isLowered(c.of());
            case Type.Uni u -> u.types().stream().anyMatch(Stored::isLowered);
            default -> false;
        };
    }

    static Type raised(Type t) {
        if (!isLowered(t)) {
            return t;
        }
        return switch (t) {
            case Type.Rec r when r.meta().get(COMPLEX) instanceof String s -> new Type.Num(DType.of(s), r.meta().with(COMPLEX, null));
            case Type.Rec r when r.meta().get(UNION) != null -> new Type.Uni(r.types().stream().map(p -> raised(p instanceof Type.Opt o ? o.of() : p)).toList(),
                r.meta().with(UNION, null));
            case Type.Rec r when r.meta().get(EMPTY) != null -> new Type.Rec("tuple".equals(r.meta().get(EMPTY)) ? null : List.of(), List.of(), r.meta().with(EMPTY, null));
            case Type.Rec r -> new Type.Rec(r.names(), r.types().stream().map(Stored::raised).toList(), r.meta());
            case Type.ListOf l -> new Type.ListOf(l.size(), raised(l.of()), l.meta());
            case Type.Opt o -> new Type.Opt(raised(o.of()), o.meta());
            case Type.Cat c -> new Type.Cat(raised(c.of()), c.meta());
            case Type.Uni u -> new Type.Uni(u.types().stream().map(Stored::raised).toList(), u.meta());
            default -> t;
        };
    }

    /** What was written in other words, as it was; what is not read yet stays so. */
    static Layout raised(Layout x) {
        final Type t = x.type();
        if (!isLowered(t)) {
            return x;
        }
        if (x instanceof Layout.Later l && !l.isRead()) {
            return l.changed(raised(t), Stored::raised);
        }
        final Layout y = x.now();
        if (y instanceof Layout.Fields r && r.meta.get(COMPLEX) instanceof String s) {
            final DType c = DType.of(s);
            final Column re = column(r.contents.get(0)).cast(c.real());
            final Column im = column(r.contents.get(1)).cast(c.real());
            final Object cells = c.store(r.length);
            for (int i = 0; i < r.length; i++) {
                if (cells instanceof float[] f) {
                    f[2 * i] = (float) re.real(i);
                    f[2 * i + 1] = (float) im.real(i);
                } else {
                    ((double[]) cells)[2 * i] = re.real(i);
                    ((double[]) cells)[2 * i + 1] = im.real(i);
                }
            }
            return new Layout.Numbers(Column.of(c, cells), r.meta.with(COMPLEX, null));
        }
        if (y instanceof Layout.Fields r && r.meta.get(UNION) != null) {
            final byte[] tags = new byte[r.length];
            final int[] at = new int[r.length];
            final List<Layout> c = new ArrayList<>();
            for (int k = 0; k < r.contents.size(); k++) {
                final Layout p = r.contents.get(k).now();
                final Index index = p instanceof Layout.Options o ? o.index : Index.identity(p.length);
                for (int i = 0; i < r.length; i++) {
                    if (index.at(i) >= 0) {
                        tags[i] = (byte) k;
                        at[i] = index.at(i);
                    }
                }
                c.add(raised(p instanceof Layout.Options o ? o.content : p));
            }
            return Layout.variants(tags, Index.of(at), c, r.meta.with(UNION, null));
        }
        if (y instanceof Layout.Fields r && r.meta.get(EMPTY) != null) {
            return new Layout.Fields("tuple".equals(r.meta.get(EMPTY)) ? null : List.of(), List.of(), r.length, r.meta.with(EMPTY, null));
        }
        return y.map(Stored::raised);
    }

    /**
     * Elements read as the type they were written from, by a format with fewer types: the structure is the same, only names,
     * sizes and kinds of numbers differ.
     */
    static Layout shaped(Layout x, Type t) {
        final Layout y = x.now();
        if (y.type().equals(t)) {
            return y;
        }
        if (y instanceof Layout.Options p && !(t instanceof Type.Opt)) {
            if (!p.index.isTotal()) {
                throw new IllegalArgumentException("something is missing where the type " + t.text() + " has everything");
            }
            return shaped(p.present(), t);
        }
        if (y instanceof Layout.Nothing && !(t instanceof Type.Unknown)) {
            return Shapes.empty(t);
        }
        return switch (t) {
            case Type.Unknown u -> new Layout.Nothing(u.meta());
            case Type.Num n -> {
                Column c = ((Layout.Numbers) y).column;
                if (n.of().isTime() && !c.type.isTime()) {
                    c = Column.of(n.of(), c.cast(DType.INT64).cells());
                } else if (n.of() == DType.UINT64 && c.type == DType.INT64) {
                    c = Column.of(DType.UINT64, c.cells());
                } else {
                    c = c.cast(n.of());
                }
                yield new Layout.Numbers(c, n.meta());
            }
            case Type.Str s -> {
                final Layout.Text e = (Layout.Text) (y instanceof Layout.Coded c ? c.decoded().now() : y);
                yield new Layout.Text(e.spans, e.chars, s.raw(), s.meta());
            }
            case Type.ListOf l -> {
                final Layout.Lists p = (Layout.Lists) y;
                Spans s = p.spans;
                if (l.size() == Type.VAR) {
                    s = s.toRagged();
                } else {
                    s = s.count == 0 ? Spans.regular(0, l.size()) : s.toRegular();
                }
                yield new Layout.Lists(s, shaped(s.count == 0 ? p.content.take(Index.identity(0)) : p.content, l.of()), l.meta());
            }
            case Type.Opt o -> y instanceof Layout.Options p ? Layout.options(p.index, shaped(p.content, o.of()), o.meta())
                : Layout.options(Index.identity(y.length), shaped(y, o.of()), o.meta());
            case Type.Rec r -> {
                final Layout.Fields p = (Layout.Fields) y;
                if (p.contents.size() != r.types().size()) {
                    throw new IllegalArgumentException(p.contents.size() + " fields where the type " + r.text() + " has " + r.types().size());
                }
                final List<Layout> c = new ArrayList<>();
                for (int i = 0; i < r.types().size(); i++) {
                    final Layout f = p.contents.get(i);
                    final Type to = r.types().get(i);
                    c.add(f instanceof Layout.Later l && !l.isRead() ? l.changed(to, z -> shaped(z, to)) : shaped(f, to));
                }
                yield new Layout.Fields(r.names(), c, p.length, r.meta());
            }
            case Type.Uni u -> {
                final Layout.Variants v = (Layout.Variants) y;
                final List<Layout> c = new ArrayList<>();
                for (int k = 0; k < u.types().size(); k++) {
                    c.add(shaped(v.contents.get(k), u.types().get(k)));
                }
                yield Layout.variants(v.tags, v.index, c, u.meta());
            }
            case Type.Cat c -> {
                final Layout.Coded d = (Layout.Coded) (y instanceof Layout.Coded q ? q : Groups.toCategorical(shaped(y, c.of()), false).now());
                yield new Layout.Coded(d.codes, shaped(d.dictionary, c.of()), c.meta());
            }
        };
    }

    /**
     * The type that has the elements of two: records have the fields of both, which are missing in those that did not have
     * them; lists of lists of one, numbers of the wider.
     */
    static Type common(Type a, Type b) {
        if (a.equals(b) || b instanceof Type.Unknown) {
            return a;
        }
        if (a instanceof Type.Unknown) {
            return b;
        }
        if (a instanceof Type.Opt || b instanceof Type.Opt) {
            final Type p = common(a instanceof Type.Opt o ? o.of() : a, b instanceof Type.Opt o ? o.of() : b);
            return Type.option(p, a instanceof Type.Opt o ? o.meta() : b.meta());
        }
        if (a instanceof Type.Rec r && b instanceof Type.Rec s && (r.names() == null) == (s.names() == null)
            && (r.names() != null || r.types().size() == s.types().size())) {
            final List<Type> types = new ArrayList<>();
            if (r.names() == null) {
                for (int i = 0; i < r.types().size(); i++) {
                    types.add(common(r.types().get(i), s.types().get(i)));
                }
                return new Type.Rec(null, types, Meta.common(r.meta(), s.meta()));
            }
            final List<String> names = new ArrayList<>(r.names());
            s.names().stream().filter(n -> !names.contains(n)).forEach(names::add);
            for (String n : names) {
                final int i = r.names().indexOf(n);
                final int j = s.names().indexOf(n);
                types.add(i >= 0 && j >= 0 ? common(r.types().get(i), s.types().get(j)) : Type.option(i >= 0 ? r.types().get(i) : s.types().get(j)));
            }
            return new Type.Rec(names, types, Meta.common(r.meta(), s.meta()));
        }
        if (a instanceof Type.ListOf l && b instanceof Type.ListOf m) {
            return new Type.ListOf(l.size() == m.size() ? l.size() : Type.VAR, common(l.of(), m.of()), Meta.common(l.meta(), m.meta()));
        }
        if (a instanceof Type.Cat c && b instanceof Type.Cat d) {
            return new Type.Cat(common(c.of(), d.of()), Meta.common(c.meta(), d.meta()));
        }
        if (a instanceof Type.Cat || b instanceof Type.Cat) {
            return common(a instanceof Type.Cat c ? c.of() : a, b instanceof Type.Cat c ? c.of() : b);
        }
        return Merge.concat(List.of(Shapes.empty(a), Shapes.empty(b)), false).type();
    }

    /** Elements as those of a wider type; what is not read yet stays so. */
    static Layout widened(Layout x, Type t) {
        if (x.type().equals(t)) {
            return x;
        }
        if (x instanceof Layout.Later l && !l.isRead()) {
            return l.changed(t, y -> widened(y, t));
        }
        final Layout y = x.now();
        if (t instanceof Type.Opt o && !(y instanceof Layout.Nothing)) {
            return y instanceof Layout.Options p ? Layout.options(p.index, widened(p.content, o.of()), o.meta())
                : Layout.options(Index.identity(y.length), widened(y, o.of()), o.meta());
        }
        if (t instanceof Type.Rec r && y instanceof Layout.Fields f && (r.names() == null) == f.isTuple()) {
            final List<Layout> c = new ArrayList<>();
            for (int i = 0; i < r.types().size(); i++) {
                final int at = r.names() == null ? i : f.find(r.names().get(i));
                final Type to = r.types().get(i);
                c.add(at >= 0 ? widened(f.contents.get(at), to) : Layout.options(Index.constant(Index.NOWHERE, f.length), Shapes.empty(to instanceof Type.Opt o
                    ? o.of() : to)));
            }
            return new Layout.Fields(r.names(), c, f.length, r.meta());
        }
        if (t instanceof Type.ListOf l && l.size() == Type.VAR && y instanceof Layout.Lists p) {
            return new Layout.Lists(p.spans.toRagged(), widened(p.content, l.of()), l.meta());
        }
        return Shapes.enforce(y, t);
    }

    private static Column column(Layout x) {
        final Layout y = x.now();
        return y instanceof Layout.Options o ? column(o.present()) : ((Layout.Numbers) y).column;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Columns in pieces
    // ------------------------------------------------------------------------------------------------------------------

    /** One of the pieces a column is stored in; see {@link Layout.Source} for what is wanted. */
    interface Piece {
        Layout read(int k, String wanted);
    }

    /** Where each piece starts and where the last one ends. */
    static int[] starts(int[] rows) {
        final int[] at = new int[rows.length + 1];
        for (int k = 0; k < rows.length; k++) {
            at[k + 1] = Math.addExact(at[k], rows[k]);
        }
        return at;
    }

    /** The first piece that has a row, given where they start. */
    static int pieceOf(int[] starts, int row) {
        int k = Arrays.binarySearch(starts, row);
        k = k < 0 ? -k - 2 : k;
        // empty pieces start where the next one does
        while (k + 1 < starts.length - 1 && starts[k + 1] <= row) {
            k++;
        }
        return Math.max(0, k);
    }

    /** A column in pieces of rows: those that hold what is needed are read, and no other. */
    static Layout.Later pieces(Type t, int[] starts, String name, Piece p) {
        final int n = starts[starts.length - 1];
        return new Layout.Later(t, n, name, (from, to, wanted) -> {
            if (from == to) {
                return Shapes.empty(t);
            }
            final List<Layout> parts = new ArrayList<>();
            int first = -1;
            for (int k = pieceOf(starts, from); k < starts.length - 1 && starts[k] < to; k++) {
                if (starts[k + 1] > starts[k]) {
                    first = first < 0 ? starts[k] : first;
                    parts.add(p.read(k, wanted));
                }
            }
            return joined(parts, t).slice(from - first, to - first);
        });
    }

    static Layout joined(List<Layout> parts, Type t) {
        final List<Layout> some = parts.stream().filter(p -> p.length > 0).toList();
        return some.isEmpty() ? Shapes.empty(t) : some.size() == 1 ? some.get(0) : Merge.concat(some, false);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Some columns
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * The fields some patterns say, with those they are in: {@code muon} is all there is of muon, {@code muon.pt} one of its
     * fields; {@code *} stands for anything, {@code ?} for one character, {@code [ab]} for one of these and {@code {pt,eta}} for
     * one of several words. Nothing is read.
     */
    static Layout only(Layout x, List<String> patterns) {
        final List<Predicate<String>> tests = new ArrayList<>();
        final List<String> all = new ArrayList<>();
        paths(x.type(), "", all);
        for (String p : patterns) {
            final Predicate<String> t = glob(p).asMatchPredicate();
            if (all.stream().noneMatch(t)) {
                throw new IllegalArgumentException("no column is '" + p + "': there are " + String.join(", ", all.size() > 60 ? all.subList(0, 60) : all));
            }
            tests.add(t);
        }
        final Predicate<String> any = path -> tests.stream().anyMatch(t -> t.test(path));
        final Layout y = only(x, "", any);
        return y;
    }

    static Pattern glob(String p) {
        final StringBuilder sb = new StringBuilder();
        int deep = 0;
        for (int i = 0; i < p.length(); i++) {
            final char c = p.charAt(i);
            switch (c) {
                case '*' -> sb.append(".*");
                case '?' -> sb.append('.');
                case '{' -> {
                    sb.append("(?:");
                    deep++;
                }
                case '}' -> {
                    sb.append(deep > 0 ? ")" : "\\}");
                    deep = Math.max(0, deep - 1);
                }
                case ',' -> sb.append(deep > 0 ? "|" : ",");
                case '[' -> {
                    final int end = p.indexOf(']', i + 2);
                    if (end < 0) {
                        sb.append("\\[");
                    } else {
                        final String in = p.substring(i + 1, end);
                        sb.append('[').append(in.startsWith("!") ? "^" + in.substring(1).replace("\\", "\\\\") : in.replace("\\", "\\\\")).append(']');
                        i = end;
                    }
                }
                default -> sb.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(sb.toString(), Pattern.DOTALL);
    }

    /** The names of all fields, those inside others after them with a dot between. */
    static void paths(Type t, String path, List<String> out) {
        switch (t) {
            case Type.Rec r -> {
                for (int i = 0; i < r.types().size(); i++) {
                    final String p = below(path, r.names() == null ? Integer.toString(i) : r.names().get(i));
                    out.add(p);
                    paths(r.types().get(i), p, out);
                }
            }
            case Type.ListOf l -> paths(l.of(), path, out);
            case Type.Opt o -> paths(o.of(), path, out);
            case Type.Cat c -> paths(c.of(), path, out);
            case Type.Uni u -> u.types().forEach(p -> paths(p, path, out));
            default -> {
            }
        }
    }

    /** The path to what is in something, which has none itself when it is all there is. */
    static String below(String path, String name) {
        return path.isEmpty() ? name : path + "." + name;
    }

    private static boolean anyBelow(Type t, String path, Predicate<String> p) {
        final List<String> all = new ArrayList<>();
        paths(t, path, all);
        return all.stream().anyMatch(p);
    }

    private static Type only(Type t, String path, Predicate<String> p) {
        return switch (t) {
            case Type.Rec r -> {
                final List<String> names = new ArrayList<>();
                final List<Type> types = new ArrayList<>();
                for (int i = 0; i < r.types().size(); i++) {
                    final String name = r.names() == null ? Integer.toString(i) : r.names().get(i);
                    final String at = below(path, name);
                    if (p.test(at)) {
                        names.add(name);
                        types.add(r.types().get(i));
                    } else if (anyBelow(r.types().get(i), at, p)) {
                        names.add(name);
                        types.add(only(r.types().get(i), at, p));
                    }
                }
                yield new Type.Rec(r.names() == null ? null : names, types, r.meta());
            }
            case Type.ListOf l -> new Type.ListOf(l.size(), only(l.of(), path, p), l.meta());
            case Type.Opt o -> new Type.Opt(only(o.of(), path, p), o.meta());
            case Type.Cat c -> new Type.Cat(only(c.of(), path, p), c.meta());
            case Type.Uni u -> new Type.Uni(u.types().stream().map(q -> only(q, path, p)).toList(), u.meta());
            default -> t;
        };
    }

    private static Layout only(Layout x, String path, Predicate<String> p) {
        if (x instanceof Layout.Later l && !l.isRead()) {
            final Type t = only(l.type, path, p);
            return t.equals(l.type) ? l : l.changed(t, c -> only(c, path, p));
        }
        final Layout y = x.now();
        if (!(y instanceof Layout.Fields r)) {
            return y.map(c -> only(c, path, p));
        }
        final List<String> names = new ArrayList<>();
        final List<Layout> contents = new ArrayList<>();
        for (int i = 0; i < r.contents.size(); i++) {
            final String at = below(path, r.name(i));
            if (p.test(at)) {
                names.add(r.name(i));
                contents.add(r.contents.get(i));
            } else if (anyBelow(r.contents.get(i).type(), at, p)) {
                names.add(r.name(i));
                contents.add(only(r.contents.get(i), at, p));
            }
        }
        return new Layout.Fields(r.isTuple() ? null : names, contents, r.length, r.meta);
    }
}
