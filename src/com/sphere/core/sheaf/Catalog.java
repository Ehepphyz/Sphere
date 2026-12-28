package com.sphere.core.sheaf;

import com.sphere.utils.JsonObject;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Every function there is, by its name: how it is written, what it does, and what it is made of. The expression language, the
 * commands and {@link Sheaf#call} all go through here.
 */
public final class Catalog {

    interface Body {
        Object of(Call c);
    }

    /** The same for what reads or writes files. */
    interface Disk {
        Object of(Call c) throws IOException;
    }

    /** What becomes of the names of the dimensions: they stay, the one of the axis goes, or all are forgotten. */
    enum Axes { KEPT, REDUCED, FORGOTTEN }

    private record Param(String name, String usual, boolean needed, boolean many, boolean named) {
    }

    /** A function: its group, how it is written, what it does. */
    public static final class Entry {
        public final String name;
        public final String group;
        public final String signature;
        public final String help;
        private final List<Param> params;
        private final Axes axes;
        private final Body body;

        private Entry(String name, String group, String signature, String help, List<Param> params, Axes axes, Body body) {
            this.name = name;
            this.group = group;
            this.signature = signature;
            this.help = help;
            this.params = params;
            this.axes = axes;
            this.body = body;
        }

        /** As it is written: {@code sum(array, axis=None, ...)}. */
        public String written() {
            return name + "(" + signature + ")";
        }
    }

    private static final Map<String, Entry> ALL = new TreeMap<>();
    private static final Map<String, String> ALSO = new HashMap<>();
    /** Those that make an array of what is in files. */
    private static final Set<String> READERS = new java.util.HashSet<>();
    /** What is taken for arguments that are not given, by how it is written. */
    private static final Map<String, java.util.Optional<Object>> USUAL = new java.util.concurrent.ConcurrentHashMap<>();
    private static String group = "";
    private static Axes axes = Axes.KEPT;

    private Catalog() {
    }

    private static void def(String name, String signature, String help, Body body) {
        final List<Param> params = new ArrayList<>();
        for (String p : split(signature)) {
            final int e = p.indexOf('=');
            final String n = e < 0 ? p : p.substring(0, e);
            if (n.startsWith("**")) {
                params.add(new Param(n.substring(2), null, false, true, true));
            } else if (n.startsWith("*")) {
                params.add(new Param(n.substring(1), null, false, true, false));
            } else {
                params.add(new Param(n, e < 0 ? null : p.substring(e + 1), e < 0, false, false));
            }
        }
        ALL.put(name, new Entry(name, group, signature, help, List.copyOf(params), axes, body));
    }

    private static List<String> split(String s) {
        final List<String> out = new ArrayList<>();
        int depth = 0;
        int from = 0;
        char quote = 0;
        for (int i = 0; i <= s.length(); i++) {
            final char c = i < s.length() ? s.charAt(i) : ',';
            if (quote != 0) {
                quote = c == quote ? 0 : quote;
                continue;
            }
            quote = c == '"' || c == '\'' ? c : 0;
            depth += "([{".indexOf(c) >= 0 ? 1 : ")]}".indexOf(c) >= 0 ? -1 : 0;
            if (c == ',' && depth == 0) {
                final String p = s.substring(from, i).strip();
                if (!p.isEmpty()) {
                    out.add(p);
                }
                from = i + 1;
            }
        }
        return out;
    }

    static void also(String name, String... others) {
        for (String o : others) {
            ALSO.put(o, name);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Calling them
    // ------------------------------------------------------------------------------------------------------------------

    public static boolean has(String name) {
        return ALL.containsKey(ALSO.getOrDefault(name, name));
    }

    public static Entry find(String name) {
        return ALL.get(ALSO.getOrDefault(name, name));
    }

    /** Which argument in order one of a name is; a number beyond all when there is none. */
    static int place(String function, String argument) {
        final List<Param> all = find(function).params;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).name.equals(argument)) {
                return i;
            }
        }
        return Integer.MAX_VALUE;
    }

    public static Collection<Entry> all() {
        return java.util.Collections.unmodifiableCollection(ALL.values());
    }

    /** With some arguments in order. */
    public static Object call(String name, Object... args) {
        return call(name, Arrays.asList(args), Map.of());
    }

    public static Object call(String name, List<Object> args, Map<String, Object> named) {
        final Entry f = find(name);
        if (f == null) {
            throw new IllegalArgumentException("no function '" + name + "'" + near(name));
        }
        final Map<String, Object> values = new LinkedHashMap<>();
        final Set<String> said = new HashSet<>();
        int at = 0;
        final Map<String, Object> rest = new LinkedHashMap<>(named);
        for (Param p : f.params) {
            if (p.many && p.named) {
                values.put(p.name, new JsonObject(rest));
                rest.clear();
            } else if (p.many) {
                values.put(p.name, new ArrayList<>(args.subList(Math.min(at, args.size()), args.size())));
                at = args.size();
            } else if (at < args.size()) {
                if (rest.containsKey(p.name)) {
                    throw new IllegalArgumentException(name + ": " + p.name + " is given twice");
                }
                values.put(p.name, args.get(at++));
                said.add(p.name);
            } else if (rest.containsKey(p.name)) {
                values.put(p.name, rest.remove(p.name));
                said.add(p.name);
            } else if (p.needed) {
                throw new IllegalArgumentException(name + " needs " + p.name + ": " + f.written());
            } else {
                values.put(p.name, USUAL.computeIfAbsent(p.usual, u -> java.util.Optional.ofNullable(new Lang(new HashMap<>()).run(u))).orElse(null));
            }
        }
        if (at < args.size()) {
            throw new IllegalArgumentException(name + " takes at most " + f.params.size() + " arguments: " + f.written());
        }
        if (!rest.isEmpty()) {
            throw new IllegalArgumentException(name + " has no argument " + rest.keySet().iterator().next() + ": " + f.written());
        }
        final Object out = f.body.of(new Call(name, values, said));
        return out instanceof Sheaf s ? named(f, s, args, values) : out;
    }

    private static Sheaf named(Entry f, Sheaf out, List<Object> args, Map<String, Object> values) {
        Sheaf first = null;
        final List<Sheaf> all = new ArrayList<>();
        for (Object a : values.values()) {
            if (a instanceof Sheaf s) {
                first = first == null ? s : first;
                all.add(s);
            }
        }
        if (first == null) {
            return out;
        }
        Sheaf x = out.noting(Sheaf.notes(all.toArray(new Sheaf[0])));
        if (x.axes() == null && first.axes() != null && !x.isSingle()) {
            final Object axis = values.get("axis");
            final boolean keep = Boolean.TRUE.equals(values.get("keepdims"));
            if (f.axes == Axes.KEPT || f.axes == Axes.REDUCED && keep) {
                final List<String> n = first.axes();
                x = Sheaf.named(x, n.subList(0, Math.min(n.size(), x.type().most())));
            } else if (f.axes == Axes.REDUCED && axis != null && !(axis instanceof List<?>)) {
                x = Sheaf.named(x, Names.without(first, Names.place(first, axis)));
            }
        }
        return x;
    }

    /** Names close to one that is not there, to be added to an error. */
    static String near(String name) {
        final Set<String> all = new LinkedHashSet<>(ALL.keySet());
        Op.all().forEach(o -> all.add(o.name));
        final List<String> out = new ArrayList<>();
        for (String n : all) {
            if (distance(n, name) <= Math.max(1, name.length() / 4) || name.length() > 3 && n.contains(name) || n.length() > 3 && name.contains(n)) {
                out.add(n);
            }
        }
        return out.isEmpty() ? "" : ": there is " + String.join(", ", out.subList(0, Math.min(6, out.size())));
    }

    private static int distance(String a, String b) {
        int[] row = new int[b.length() + 1];
        for (int j = 0; j < row.length; j++) {
            row[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            final int[] next = new int[row.length];
            next[0] = i;
            for (int j = 1; j < row.length; j++) {
                next[j] = Math.min(Math.min(next[j - 1], row[j]) + 1, row[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
            row = next;
        }
        return row[b.length()];
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What several of them share
    // ------------------------------------------------------------------------------------------------------------------

    private static Sheaf array(Layout x) {
        return Sheaf.of(x);
    }

    /** The same kind of thing as the first argument, an array or one element. */
    static Sheaf like(Sheaf x, Layout y) {
        return x.isSingle() ? Sheaf.single(y) : Sheaf.of(y);
    }

    /** Along the axis of the call: one, several, or all of them. */
    private static Sheaf reduce(Call c, String of, Layout x, Reducer r) {
        final Object axis = c.value("axis");
        final boolean keep = c.flag("keepdims");
        if (c.array(of).isSingle()) {
            if (axis != null && !(x.now() instanceof Layout.Fields)) {
                throw new IllegalArgumentException("one element has no dimension to go along");
            }
            if (x.now() instanceof Layout.Fields f && f.type().most() > 1) {
                // a record of lists: each field is reduced for itself
                final List<Layout> parts = new ArrayList<>();
                for (Layout p : f.contents) {
                    parts.add(p);
                }
                return Sheaf.single(new Layout.Fields(f.names, parts.stream().map(p -> Reducer.reduce(p, null, false, r)).toList(), 1, f.meta));
            }
        }
        if (axis == null || axis instanceof List<?>) {
            Set<Integer> which = null;
            if (axis instanceof List<?> l) {
                which = new HashSet<>();
                final Type t = x.type();
                int last = -1;
                for (Object a : l) {
                    if (a instanceof Slicer.Item.Rest) {
                        // (1, ...): that one and all that are deeper
                        for (int d = last + 1; d < t.most(); d++) {
                            which.add(d);
                        }
                        continue;
                    }
                    final int p = Names.place(c.array(of), a);
                    if (p < 0 && t.least() != t.most()) {
                        throw new IllegalArgumentException("count several axes from the outside: the parts have different depths");
                    }
                    last = p < 0 ? p + t.most() : p;
                    which.add(last);
                }
            }
            final boolean outer = which == null || which.contains(0);
            final Layout out = Reducer.reduce(x, which, keep, r);
            return outer ? keep ? array(Axis.unwrap(out)) : Sheaf.one(out) : array(out);
        }
        final int a = c.axis(of);
        final Layout out = Reducer.reduce(x, a, keep, r);
        return Axis.isOuter(x, a) ? keep ? array(Axis.unwrap(out)) : Sheaf.one(out) : array(out);
    }

    /** The numbers of several arrays at the same places as tuples, for statistics of more than one. */
    private static Layout joined(Sheaf... x) {
        if (x.length == 1) {
            return x[0].layout();
        }
        return Sheaf.together(Broadcast.Rules.ALL, (y, depth) -> {
            for (Layout l : y) {
                if (!(l instanceof Layout.Numbers) && !(l instanceof Layout.Nothing)) {
                    return null;
                }
            }
            return new Layout[] {Reducer.together(List.of(y))};
        }, x)[0].layout();
    }

    private static Sheaf statistic(Call c, Reducer r, String... operands) {
        final List<Sheaf> x = new ArrayList<>();
        for (String o : operands) {
            if (c.given(o)) {
                x.add(c.array(o));
            }
        }
        return reduce(c, operands[0], joined(x.toArray(new Sheaf[0])), r);
    }

    private static Sheaf within(Call c, Stats.Within f) {
        final Sheaf x = c.array("array");
        final Integer axis = c.axis("array");
        if (axis == null) {
            return array(Stats.within(c.function, Shapes.flatten(x.layout(), null), 0, f));
        }
        return array(Stats.within(c.function, x.layout(), axis, f));
    }

    /** A condition on tuples from a function of the language, of the tuple or of what is in it; null when there is none. */
    private static Combine.Test test(Call c) {
        final Lang.Function f = c.function("where");
        return f == null ? null : t -> {
            final List<Object> given = f.takes() > 1 && t.now() instanceof Layout.Fields r && r.contents.size() == f.takes()
                ? new ArrayList<>(r.contents.stream().map(Sheaf::of).toList()) : List.of(Sheaf.of(t));
            final Sheaf s = Sheaf.of(f.call(given, Map.of()));
            return s.isSingle() ? s.layout().take(Index.constant(0, t.length)) : s.layout();
        };
    }

    private static List<String> names(Call c, String arrays) {
        return c.value(arrays) instanceof Map<?, ?> m ? m.keySet().stream().map(String::valueOf).toList() : null;
    }

    private static Sheaf product(Call c, boolean places) {
        final List<Sheaf> x = c.arrays("arrays");
        final List<String> names = names(c, "arrays");
        final boolean[] nested = new boolean[x.size()];
        final Object n = c.value("nested");
        if (n instanceof Boolean b) {
            Arrays.fill(nested, 0, Math.max(0, nested.length - 1), b);
        } else if (n != null) {
            for (Object o : n instanceof Iterable<?> l ? l : List.of(n)) {
                final int at = o instanceof Number k ? k.intValue() : names == null ? -1 : names.indexOf(o.toString());
                if (at < 0 || at >= nested.length - 1) {
                    throw new IllegalArgumentException("nested is said of any array but the last, not of " + o);
                }
                nested[at] = true;
            }
        }
        final Integer axis = c.axis("arrays");
        return array(Combine.cartesian(x.stream().map(Sheaf::layout).toList(), names, axis == null ? 0 : axis, nested, c.meta(), places, test(c)));
    }

    private static Sheaf choices(Call c, boolean places) {
        return array(Combine.combinations(c.layout("array"), c.integer("n"), c.flag("replacement"), c.integer("axis"), c.names("fields"),
            c.meta(), places, test(c)));
    }

    /** How far two things are: what a function says, dR for vectors, |a - b| for numbers. */
    private static Combine.Distance distance(Call c) {
        final Lang.Function f = c.function("metric");
        return pairs -> {
            final Layout.Fields t = (Layout.Fields) pairs;
            final Sheaf a = Sheaf.of(t.contents.get(0));
            final Sheaf b = Sheaf.of(t.contents.get(1));
            if (f != null) {
                final Sheaf d = Sheaf.of(f.call(List.of(a, b), Map.of()));
                return d.isSingle() ? d.layout().take(Index.constant(0, t.length)) : d.layout();
            }
            final Behaviors.Method m = Behaviors.method(a, "deltaR");
            return m != null ? ((Sheaf) m.call(a, List.of(b), Map.of())).layout() : a.minus(b).apply("absolute").layout();
        };
    }

    private static List<String> path(Object where) {
        if (where == null) {
            return Arrays.asList((String) null);
        }
        if (where instanceof Iterable<?> l) {
            final List<String> out = new ArrayList<>();
            l.forEach(x -> out.add(x.toString()));
            return out;
        }
        return List.of(where.toString());
    }

    /** The places of what is true, an array for each dimension. */
    private static Object places(Sheaf x) {
        Layout y = x.layout().now();
        final List<Column> at = new ArrayList<>();
        at.add(Index.identity(y.length).column());
        while (true) {
            if (y instanceof Layout.Options o) {
                final Index valid = o.index.valid();
                at.replaceAll(c -> c.take(valid));
                y = o.present().now();
            } else if (y instanceof Layout.Lists l) {
                final Layout.Lists p = l.packed();
                final Index parents = p.spans.parents();
                at.replaceAll(c -> c.take(parents));
                at.add(p.spans.locals().column());
                y = p.content.now();
            } else {
                break;
            }
        }
        if (!(y instanceof Layout.Numbers n)) {
            throw new IllegalArgumentException("where of one array is of booleans or numbers, not of " + y.type().text());
        }
        final Index some = n.column.cast(DType.BOOL).where();
        final List<Object> out = new ArrayList<>();
        at.forEach(c -> out.add(array(new Layout.Numbers(c.take(some)))));
        return new Layout.Tuple(out);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The functions
    // ------------------------------------------------------------------------------------------------------------------

    static {
        making();
        looking();
        reducing();
        statistics();
        lists();
        missing();
        records();
        combining();
        ordering();
        sets();
        numbers();
        types();
        text();
        files();
        derivatives();
    }

    private static void making() {
        group = "making";
        axes = Axes.KEPT;
        def("array", "values, type=None, dtype=None", "An array of the values of lists, records and numbers, of a type if one is given; dtype is the type of its numbers.", c -> {
            final Sheaf x = Sheaf.of(c.value("values"), c.type("type"));
            return c.given("dtype") ? Catalog.call("values_astype", x, c.dtype("dtype").name()) : x;
        });
        also("array", "from_iter");
        def("record", "**fields", "One record, or records of arrays that go together: record(pt=x, eta=y).",
            c -> call("zip", c.map("fields")));
        def("arange", "start, stop=None, step=1", "Numbers from start to before stop.", c -> {
            final double from = c.given("stop") ? c.real("start") : 0;
            final double to = c.given("stop") ? c.real("stop") : c.real("start");
            final double step = c.real("step");
            final double many = Math.max(0, Math.ceil((to - from) / step));
            if (!(many <= Integer.MAX_VALUE - 8)) {
                throw new IllegalArgumentException(step == 0 ? "a step of 0 goes nowhere" : "an array has at most " + (Integer.MAX_VALUE - 8) + " elements, not " + Numerals.text(many));
            }
            final int n = (int) many;
            if (from == Math.rint(from) && step == Math.rint(step) && to == Math.rint(to)) {
                return array(new Layout.Numbers(Column.steps((long) from, (long) step, n)));
            }
            final double[] v = new double[n];
            for (int i = 0; i < n; i++) {
                v[i] = from + i * step;
            }
            return Sheaf.of(v);
        });
        also("arange", "range");
        def("linspace", "start, stop, num=50, endpoint=True", "Numbers evenly apart from start to stop.", c -> {
            final int n = c.integer("num");
            final double a = c.real("start");
            final double b = c.real("stop");
            final int parts = c.flag("endpoint") ? n - 1 : n;
            final double[] v = new double[n];
            for (int i = 0; i < n; i++) {
                v[i] = i == parts ? b : a + (b - a) * i / Math.max(1, parts);
            }
            return Sheaf.of(v);
        });
        for (String name : List.of("zeros", "ones", "full")) {
            def(name, "shape" + (name.equals("full") ? ", fill_value" : "") + ", dtype=None",
                "Numbers in dimensions of fixed sizes, all " + (name.equals("zeros") ? "0" : name.equals("ones") ? "1" : "the same") + ".", c -> {
                    final int[] shape = c.shape("shape");
                    int n = 1;
                    for (int d : shape) {
                        n = Math.multiplyExact(n, d);
                    }
                    final Object v = name.equals("full") ? c.value("fill_value") : name.equals("ones") ? 1.0 : 0.0;
                    final DType t = c.dtype("dtype");
                    return array(Layout.dense(Column.fill(t != null ? t : DType.ofValue(v), v, n), shape));
                });
        }
        def("full_like", "array, fill_value, dtype=None", "The same structure, every number replaced by one value.",
            c -> {
                final Object v = Lang.plain(c.value("fill_value"));
                final String t = v instanceof byte[] b ? new String(b, java.nio.charset.StandardCharsets.UTF_8) : v instanceof String s ? s : Lang.text(v);
                return like(c.array("array"), Shapes.full(c.layout("array"), v instanceof byte[] ? t : v, t, c.dtype("dtype")));
            });
        def("zeros_like", "array, dtype=None", "The same structure, every number 0 and every string empty.",
            c -> like(c.array("array"), Shapes.full(c.layout("array"), 0L, "", c.dtype("dtype"))));
        def("ones_like", "array, dtype=None", "The same structure, every number 1.",
            c -> like(c.array("array"), Shapes.full(c.layout("array"), 1L, "1", c.dtype("dtype"))));
        def("slice", "start, stop=None, step=None", "What start:stop:step is between brackets, to be kept or passed on.", c -> c.given("stop") || c.said("stop")
            ? Sheaf.range(c.whole("start"), c.whole("stop"), c.whole("step")) : Sheaf.range(null, c.whole("start"), null));
        def("copy", "array", "The same elements in arrays of their own.", c -> like(c.array("array"), c.layout("array").compact()));
        also("copy", "to_packed");
        def("reshape", "array, shape", "Its numbers in dimensions of other fixed sizes, one of which may be -1: what is left.", c -> {
            final Column v = array(Shapes.flatten(c.layout("array"), null)).numbers();
            final int[] shape = c.shape("shape");
            int known = 1;
            int open = -1;
            for (int d = 0; d < shape.length; d++) {
                if (shape[d] >= 0) {
                    known = Math.multiplyExact(known, shape[d]);
                } else if (open < 0) {
                    open = d;
                } else {
                    throw new IllegalArgumentException("one size only can be left open");
                }
            }
            if (open >= 0) {
                shape[open] = known == 0 ? 0 : v.length / known;
            }
            return array(Layout.dense(v, shape));
        });
        def("datetime64", "text, unit=None", "A date and time such as '2026-12-23T14:30', to the unit it is written to, or another.",
            c -> Moment.date(c.text("text"), c.text("unit")));
        also("datetime64", "datetime");
        def("timedelta64", "count, unit='s'", "A time that goes by: so many days (D), hours (h), minutes (m), seconds (s), ms, us or ns.",
            c -> Moment.span(c.whole("count"), c.text("unit")));
        also("timedelta64", "timedelta");
    }

    private static void looking() {
        group = "looking";
        axes = Axes.FORGOTTEN;
        def("type", "array", "The type of an array, as in 3 * var * float64.", c -> c.array("array").shaped());
        def("fields", "array", "The names of the fields of its records.", c -> c.array("array").fields());
        def("is_tuple", "array", "Whether its records have places rather than names.", c -> {
            Type t = c.array("array").type();
            while (t instanceof Type.ListOf || t instanceof Type.Opt) {
                t = t instanceof Type.ListOf l ? l.of() : ((Type.Opt) t).of();
            }
            return t instanceof Type.Rec r && r.names() == null;
        });
        def("is_categorical", "array", "Whether its elements are codes of a dictionary.", c -> {
            Type t = c.array("array").type();
            while (t instanceof Type.ListOf || t instanceof Type.Opt) {
                t = t instanceof Type.ListOf l ? l.of() : ((Type.Opt) t).of();
            }
            return t instanceof Type.Cat;
        });
        def("is_valid", "array", "Whether every place its structure names exists.", c -> c.layout("array").invalid() == null);
        def("validity_error", "array", "What is wrong with its structure; empty when nothing is.", c -> {
            final String e = c.layout("array").invalid();
            return e == null ? "" : e;
        });
        def("ndim", "array", "How many dimensions it has at most.", c -> (long) c.array("array").type().most());
        def("len", "array", "How many elements it has, or characters, or fields of a record.", c -> switch (c.value("array")) {
            case String s -> (long) s.codePointCount(0, s.length());
            case byte[] b -> (long) b.length;
            case Map<?, ?> m -> (long) m.size();
            case java.util.Collection<?> l -> (long) l.size();
            case Sheaf s when !s.isSingle() -> (long) s.length();
            case Sheaf s when s.layout().now() instanceof Layout.Fields f -> (long) f.contents.size();
            case null, default -> throw new IllegalArgumentException("len: one number has no length");
        });
        def("nbytes", "array", "The memory its arrays take.", c -> c.array("array").bytes());
        def("structure", "array", "The nodes it is made of, those not read or computed yet included.", c -> c.array("array").structure().stripTrailing());
        also("structure", "to_layout");
        def("explain", "array", "How what is left to compute will be.", c -> c.array("array").explain());
        def("show", "array, rows=20, cols=100, digits=6", "A few lines that show it.",
            c -> c.array("array").show(c.integer("rows"), c.integer("cols"), c.integer("digits")));
        def("to_list", "array", "Its elements as lists, records and numbers.", c -> c.array("array").value());
        def("parameters", "array", "What is said of the array besides its numbers.", c -> c.layout("array").meta.map());
        def("needs", "function, array", "The columns of files a function of the array would read, without reading any.", c -> {
            final Lang.Function f = c.function("function");
            return new ArrayList<Object>(c.array("array").needs(x -> f.call(List.of(x), Map.of())));
        });
        def("backend", "array", "Where its numbers come from: 'array' when they are there, 'deferred' when some are not computed or read.",
            c -> isThere(c.layout("array")) ? "array" : "deferred");
        axes = Axes.KEPT;
        def("materialize", "array", "The array with everything computed and read.", c -> c.array("array").force());
        def("to_backend", "array, backend=\"array\"", "The array with its numbers there ('array'), or left to be read and computed when they are needed ('deferred').",
            c -> switch (c.text("backend")) {
                case "array", "cpu", "jvm" -> c.array("array").force();
                case "deferred" -> c.array("array");
                default -> throw new IllegalArgumentException("to_backend: numbers are \"array\" or \"deferred\" here; sphere_sheaf.py gives arrays to JAX, CuPy, Torch and TensorFlow");
            });
        def("with_parameter", "array, name, value", "With something more said of it.", c -> {
            final Sheaf x = c.array("array");
            return like(x, x.layout().with(x.layout().meta.with(c.text("name"), c.value("value"))));
        });
        def("without_parameters", "array", "With nothing said of any of its parts.", c -> like(c.array("array"), bare(c.layout("array"))));
        axes = Axes.FORGOTTEN;
        def("with_named_axis", "array, named_axis", "With names for its dimensions: a list of names, or a record {name: axis}.",
            c -> Sheaf.named(c.array("array"), Names.of(c.value("named_axis"), c.array("array"))));
        def("without_named_axis", "array", "Its dimensions without names.", c -> Sheaf.named(c.array("array"), null));
        def("named_axis", "array", "The names of its dimensions and their places.", c -> {
            final Map<String, Object> m = new LinkedHashMap<>();
            final List<String> n = c.array("array").axes();
            for (int i = 0; n != null && i < n.size(); i++) {
                if (n.get(i) != null) {
                    m.put(n.get(i), (long) i);
                }
            }
            return m;
        });
        axes = Axes.KEPT;
        def("with_attrs", "array, attrs", "With notes about the array as a whole.", c -> Sheaf.named(array(c.layout("array")).noting(c.map("attrs")),
            c.array("array").axes()));
    }

    private static boolean isThere(Layout x) {
        return switch (x) {
            case Layout.Later l -> l.isRead() && isThere(l.now());
            case Layout.Numbers n -> n.column.isReady();
            default -> x.parts().stream().allMatch(Catalog::isThere);
        };
    }

    private static Layout bare(Layout x) {
        return x.now().map(Catalog::bare).with(Meta.NONE);
    }

    private static final String ALONG = "array, axis=None, keepdims=False, mask_identity=";

    private static void reducing() {
        group = "reducing";
        axes = Axes.REDUCED;
        final Map<Reducer.Kind, String> help = new LinkedHashMap<>();
        help.put(Reducer.Kind.COUNT, "How many elements there are, those missing not counted.");
        help.put(Reducer.Kind.COUNT_NONZERO, "How many are not zero (are true).");
        help.put(Reducer.Kind.SUM, "Their sum, rounded once: the same whatever the order and the number of processors.");
        help.put(Reducer.Kind.PROD, "Their product.");
        help.put(Reducer.Kind.ANY, "Whether one is true at least.");
        help.put(Reducer.Kind.ALL, "Whether all are true.");
        help.forEach((k, h) -> {
            def(k.label(), ALONG + "False", h, c -> reduce(c, "array", c.layout("array"), Reducer.of(k, c.flag("mask_identity"), null)));
            if (k == Reducer.Kind.SUM || k == Reducer.Kind.PROD) {
                def("nan" + k.label(), ALONG + "False", h.replace(".", ", NaN left out.").replace(", rounded once: the same whatever the order and "
                    + "the number of processors", ""), c -> reduce(c, "array", Shapes.nanToNone(c.layout("array")),
                        Reducer.of(k, c.flag("mask_identity"), null)));
            }
        });
        for (boolean most : new boolean[] {false, true}) {
            final String word = most ? "largest" : "smallest";
            final Reducer.Kind k = most ? Reducer.Kind.MAX : Reducer.Kind.MIN;
            final Reducer.Kind a = most ? Reducer.Kind.ARGMAX : Reducer.Kind.ARGMIN;
            for (boolean nan : new boolean[] {false, true}) {
                final String p = nan ? "nan" : "";
                final String more = nan ? ", NaN left out" : ", NaN if one is";
                def(p + k.label(), "array, axis=None, keepdims=False, initial=None, mask_identity=True", "The " + word + " one" + more
                    + "; None for no element, or the initial value when it is not masked.", c -> reduce(c, "array",
                        nan ? Shapes.nanToNone(c.layout("array")) : c.layout("array"),
                        Reducer.of(k, c.flag("mask_identity"), Lang.plain(value(c.value("initial"))))));
                def(p + a.label(), ALONG + "True", "Where the " + word + " one is, the first of equal ones" + (nan ? ", NaN left out" : "")
                    + "; None for no element.", c -> {
                        final Layout x = nan ? Shapes.nanToNone(c.layout("array")) : c.layout("array");
                        // over everything, the place among all the elements one after another
                        return !c.given("axis") && x.type().most() > 1 && !c.flag("keepdims")
                            ? Sheaf.single(Reducer.reduce(flat(x), 0, false, Reducer.of(a, c.flag("mask_identity"), null)))
                            : reduce(c, "array", x, Reducer.of(a, c.flag("mask_identity"), null));
                    });
            }
        }
        def("ptp", ALONG + "True", "The largest less the smallest.", c -> statistic(c, Stats.spread(c.flag("mask_identity")), "array"));
    }

    /** Whether what an axis goes along are the characters of texts. */
    private static boolean isText(Type type, int axis) {
        Type t = type;
        for (int a = axis; ; ) {
            if (t instanceof Type.Opt o) {
                t = o.of();
            } else if (t instanceof Type.ListOf l && a > 1) {
                t = l.of();
                a--;
            } else {
                return a == 1 && t instanceof Type.Str;
            }
        }
    }

    /** An axis counted from the outside. */
    private static int inside(Layout x, Integer axis) {
        final Type t = x.type();
        if (axis == null) {
            throw new IllegalArgumentException("axis=None is no axis to go along");
        }
        if (axis >= 0) {
            return axis;
        }
        if (t.least() != t.most()) {
            throw new IllegalArgumentException("the parts of the array have different depths: count the axis from the outside");
        }
        if (axis + t.most() < 0) {
            throw Axis.tooDeep(axis, t);
        }
        return axis + t.most();
    }

    /** What is at places given for each list along an axis counted from the outside; along 0 the array is the list. */
    private static Sheaf pick(Sheaf x, Sheaf where, int axis, int first) {
        final Layout out = Slicer.pick(x.layout(), where.layout(), where.isSingle(), axis, first);
        return axis > 0 ? like(x, out) : where.isSingle() ? Sheaf.one(out) : array(out);
    }

    /** All elements one after another, what is missing kept in its place. */
    private static Layout flat(Layout x) {
        final List<Layout> l = Shapes.leaves(x, false);
        return l.size() == 1 ? l.get(0) : Merge.concat(l, true);
    }

    private static Object value(Object v) {
        return v instanceof Sheaf s && s.isSingle() ? s.value() : v;
    }

    /** The rows of one table of numbers times the columns of another, for each element of the arrays: tables of any sizes. */
    private static Layout[] product(Layout[] x) {
        if (!(x[0] instanceof Layout.Lists a) || !(x[1] instanceof Layout.Lists b)) {
            return null;
        }
        if (!(a.content.now() instanceof Layout.Lists) || !(b.content.now() instanceof Layout.Lists)) {
            if (a.content.type() instanceof Type.Num && b.content.type() instanceof Type.Num) {
                throw new IllegalArgumentException("matmul is of tables, lists of rows of numbers: dot is of lists");
            }
            return null;
        }
        final Layout.Lists ar = a.packed();
        final Layout.Lists br = b.packed();
        final Layout.Lists rows = ((Layout.Lists) ar.content.now()).packed();
        final Layout.Lists terms = ((Layout.Lists) br.content.now()).packed();
        if (!(rows.content.now() instanceof Layout.Numbers u) || !(terms.content.now() instanceof Layout.Numbers v)) {
            if (rows.content.type().most() > 1 || terms.content.type().most() > 1) {
                return null;
            }
            throw new IllegalArgumentException("tables of numbers needed, without missing ones: " + a.type().text() + " and " + b.type().text());
        }
        final int[] wide = new int[ar.length];
        for (int i = 0; i < wide.length; i++) {
            final int k = br.spans.length(i);
            wide[i] = k == 0 ? 0 : terms.spans.length(br.spans.lo(i));
            for (int r = br.spans.lo(i); r < br.spans.hi(i); r++) {
                if (terms.spans.length(r) != wide[i]) {
                    throw new IllegalArgumentException("the rows of table " + i + " have " + wide[i] + " and " + terms.spans.length(r) + " numbers");
                }
            }
            for (int r = ar.spans.lo(i); r < ar.spans.hi(i); r++) {
                if (rows.spans.length(r) != k) {
                    throw new IllegalArgumentException("table " + i + " has rows of " + rows.spans.length(r) + " numbers, the other " + k + " rows");
                }
            }
        }
        final Index table = ar.spans.parents();
        final int[] n = new int[rows.length];
        for (int r = 0; r < n.length; r++) {
            n[r] = wide[table.at(r)];
        }
        final Spans out = Spans.counts(n);
        final int[] each = new int[out.total()];
        long size = 0;
        for (int r = 0, o = 0; r < n.length; r++) {
            for (int c = 0; c < n[r]; c++) {
                each[o++] = rows.spans.length(r);
                size += rows.spans.length(r);
            }
        }
        Math.toIntExact(size);
        final Spans sums = Spans.counts(each);
        final int[] left = new int[(int) size];
        final int[] right = new int[(int) size];
        Par.loop(n.length, 64, (from, to) -> {
            for (int r = from; r < to; r++) {
                final int i = table.at(r);
                int p = n[r] == 0 ? 0 : sums.lo(out.lo(r));
                for (int c = 0; c < n[r]; c++) {
                    for (int k = 0, m = rows.spans.length(r); k < m; k++, p++) {
                        left[p] = rows.spans.lo(r) + k;
                        right[p] = terms.spans.lo(br.spans.lo(i) + k) + c;
                    }
                }
            }
        });
        final Column s = Reduce.sum(Calc.apply(Op.MULTIPLY, u.column.take(Index.of(left)), v.column.take(Index.of(right))), sums);
        final boolean dense = ar.spans.isRegular() && br.spans.isRegular() && rows.spans.isRegular() && terms.spans.isRegular();
        return new Layout[] {new Layout.Lists(ar.spans, new Layout.Lists(dense ? out.toRegular() : out, new Layout.Numbers(s)))};
    }

    /** An array that is one table, as the one element that it is. */
    private static Sheaf table(Sheaf x) {
        return !x.isSingle() && x.type().most() == 2 ? Sheaf.single(Axis.whole(x.layout())) : x;
    }

    private static void statistics() {
        group = "statistics";
        axes = Axes.FORGOTTEN;
        def("dot", "a, b", "The sum of the products of two lists of numbers; of vectors, their product.", c -> {
            final Sheaf a = c.array("a");
            final Behaviors.Method m = Behaviors.method(a, "dot");
            return m != null ? m.call(a, List.of(c.value("b")), Map.of()) : call("sum", a.apply("multiply", c.value("b")), -1);
        });
        def("matmul", "a, b", "The product of tables of numbers (lists of rows), one for each element of the arrays, each of its own size; "
            + "also written a @ b, which is the dot product of vectors and of flat arrays.", c -> {
                final Sheaf a = c.array("a");
                final Sheaf b = c.array("b");
                if (Behaviors.method(a, "dot") != null || a.type().most() == 1 && b.type().most() == 1) {
                    return call("dot", a, b);
                }
                return Sheaf.together(Broadcast.Rules.ALL, (x, depth) -> product(x), table(a), table(b))[0];
            });
        axes = Axes.REDUCED;
        final String tail = ", axis=None, keepdims=False, mask_identity=False";
        for (boolean nan : new boolean[] {false, true}) {
            final String p = nan ? "nan" : "";
            final String more = nan ? ", NaN left out" : "";
            def(p + "mean", "array, weight=None" + tail, "The mean, weighted if there are weights" + more + ".",
                c -> statistic(nan(c, nan), Stats.mean(c.flag("mask_identity")), "array", "weight"));
            def(p + "var", "array, weight=None, ddof=0" + tail, "The mean square of the deviations from the mean; ddof is taken from the "
                + "number of elements" + more + ".", c -> statistic(nan(c, nan), Stats.variance(c.real("ddof"), false, c.flag("mask_identity")),
                    "array", "weight"));
            def(p + "std", "array, weight=None, ddof=0" + tail, "The square root of the variance" + more + ".",
                c -> statistic(nan(c, nan), Stats.variance(c.real("ddof"), true, c.flag("mask_identity")), "array", "weight"));
        }
        def("moment", "array, n, weight=None" + tail, "The mean of the n-th powers.",
            c -> statistic(c, Stats.moment(c.integer("n"), c.flag("mask_identity")), "array", "weight"));
        def("sumofsquares", "array, weight=None" + tail, "The sum of the squares.",
            c -> statistic(c, Stats.powers(2, false, c.flag("mask_identity")), "array", "weight"));
        def("centered_sumofsquares", "array, weight=None" + tail, "The sum of the squares of the deviations from the mean.",
            c -> statistic(c, Stats.powers(2, true, c.flag("mask_identity")), "array", "weight"));
        def("sumofpowers", "array, n, weight=None" + tail, "The sum of the n-th powers.",
            c -> statistic(c, Stats.powers(c.integer("n"), false, c.flag("mask_identity")), "array", "weight"));
        def("covar", "x, y, weight=None, ddof=0" + tail, "The covariance.",
            c -> statistic(c, Stats.covariance(c.real("ddof"), c.flag("mask_identity")), "x", "y", "weight"));
        def("corr", "x, y, weight=None" + tail, "The coefficient of correlation.",
            c -> statistic(c, Stats.correlation(c.flag("mask_identity")), "x", "y", "weight"));
        def("linear_fit", "x, y, weight=None" + tail, "The line nearest to the points: intercept, slope and the errors of both.",
            c -> statistic(c, Stats.line(c.flag("mask_identity")), "x", "y", "weight"));
        def("quantile", "array, q" + tail.replace("False", "True").replace("keepdims=True", "keepdims=False"),
            "The value a fraction q of the elements lie below, between two when it falls there; a list for several q.", c -> {
                final boolean one = !(c.value("q") instanceof List<?>) && c.array("q").isSingle();
                return statistic(c, Stats.quantile(one ? new double[] {c.real("q")} : c.array("q").doubles(), one, c.flag("mask_identity")), "array");
            });
        def("median", ALONG + "True", "The value half of the elements lie below.",
            c -> statistic(c, Stats.quantile(new double[] {0.5}, true, c.flag("mask_identity")), "array"));
        axes = Axes.KEPT;
        def("softmax", "array, axis=-1", "exp(x) over their sum: positive numbers whose sum is 1.", c -> within(c, Stats.SOFTMAX));
        def("cumsum", "array, axis=-1", "The sums up to each element, each rounded once.", c -> within(c, Stats.running(false)));
        def("cumprod", "array, axis=-1", "The products up to each element.", c -> within(c, Stats.running(true)));
        axes = Axes.FORGOTTEN;
        def("histogram", "array, bins=10, range=None, weight=None", "How many elements (or the sum of their weights) fall in each bin; "
            + "bins is their number or their edges.", c -> {
                Sheaf x = c.array("array");
                Column w = null;
                if (c.given("weight")) {
                    final Column[] both = Histogram.beside(List.of(x, c.array("weight")));
                    x = array(new Layout.Numbers(both[0]));
                    w = both[1];
                } else {
                    x = array(Shapes.flatten(x.layout(), null));
                }
                final Column v = x.numbers();
                double[] edges;
                if (c.value("bins") instanceof Number n) {
                    double lo = Double.POSITIVE_INFINITY;
                    double hi = Double.NEGATIVE_INFINITY;
                    if (c.given("range")) {
                        final double[] r = c.array("range").doubles();
                        lo = r[0];
                        hi = r[1];
                    } else {
                        for (double d : v.doubles()) {
                            lo = Math.min(lo, d);
                            hi = Math.max(hi, d);
                        }
                        if (!(lo <= hi)) {
                            lo = 0;
                            hi = 1;
                        }
                        if (lo == hi) {
                            lo -= 0.5;
                            hi += 0.5;
                        }
                    }
                    final int k = n.intValue();
                    edges = new double[k + 1];
                    for (int i = 0; i <= k; i++) {
                        edges[i] = i == k ? hi : lo + (hi - lo) * i / k;
                    }
                } else {
                    edges = c.array("bins").doubles();
                }
                final double[] h = Groups.histogram(v, edges, w);
                final Map<String, Object> m = new LinkedHashMap<>();
                m.put("counts", w == null ? array(new Layout.Numbers(Column.of(h).cast(DType.INT64))) : Sheaf.of(h));
                m.put("edges", Sheaf.of(edges));
                return m;
            });
    }

    /** The call with the NaN of its array made missing. */
    private static Call nan(Call c, boolean nan) {
        if (!nan) {
            return c;
        }
        final Sheaf x = c.array("array");
        final Map<String, Object> m = new LinkedHashMap<>();
        for (String p : List.of("array", "weight", "axis", "keepdims", "mask_identity")) {
            m.put(p, p.equals("array") ? x.with(Shapes.nanToNone(x.layout()), x.isSingle(), x.axes()) : c.value(p));
        }
        return new Call(c.function, m, Set.of());
    }

    private static void lists() {
        group = "lists";
        axes = Axes.REDUCED;
        def("num", "array, axis=1", "How many elements each list has, or characters each text; along axis 0, the length of the array.", c -> {
            final Sheaf x = c.array("array");
            final Integer a = c.axis("array");
            if (a == null) {
                throw new IllegalArgumentException("num is along one axis");
            }
            final Layout n = isText(x.type(), a) ? Strings.length(x.layout()) : Shapes.num(x.layout(), a);
            return Axis.isOuter(x.layout(), a) ? Sheaf.one(n) : array(n);
        });
        axes = Axes.KEPT;
        def("local_index", "array, axis=-1", "The place of each element along an axis.", c -> array(Shapes.localIndex(c.layout("array"), c.axis("array"))));
        axes = Axes.REDUCED;
        def("flatten", "array, axis=1", "The lists of an axis put end to end, missing ones left out; of None, every number in one list.",
            c -> array(Shapes.flatten(c.layout("array"), c.axis("array"))));
        axes = Axes.FORGOTTEN;
        def("ravel", "array", "Every number in one list, what is missing kept.", c -> array(Shapes.ravel(c.layout("array"))));
        def("unflatten", "array, counts, axis=0", "New lists of the lengths given (one number for lists all of one size) from the elements of an axis.", c -> {
            final Layout x = c.layout("array");
            final Integer a = c.axis("array");
            return array(c.array("counts").isSingle() ? Shapes.unflatten(x, c.integer("counts"), a) : Shapes.unflatten(x, c.layout("counts"), a));
        });
        axes = Axes.REDUCED;
        for (boolean last : new boolean[] {false, true}) {
            def(last ? "lasts" : "firsts", "array, axis=1", "The " + (last ? "last" : "first") + " element of each list, None for an empty one.", c -> {
                final Layout x = c.layout("array");
                final Integer a = c.axis("array");
                final Layout y = Shapes.element(x, a, last ? -1 : 0);
                return Axis.isOuter(x, a) ? Sheaf.one(y) : array(y);
            });
        }
        axes = Axes.FORGOTTEN;
        def("singletons", "array, axis=0", "A list of one element for what is there, an empty one for what is missing.",
            c -> array(Shapes.singletons(c.layout("array"), c.axis("array"))));
        axes = Axes.KEPT;
        def("to_regular", "array, axis=1", "Lists that all have the same length, known to; None for every axis.",
            c -> array(Shapes.toRegular(c.layout("array"), c.axis("array"))));
        def("from_regular", "array, axis=1", "Lists of one size as lists of any; None for every axis.",
            c -> array(Shapes.fromRegular(c.layout("array"), c.axis("array"))));
        def("concatenate", "arrays, axis=0, mergebool=False", "Arrays one after another, or their lists side by side along an inner axis.", c -> {
            final List<Layout> x = new ArrayList<>();
            for (Sheaf s : c.arrays("arrays")) {
                x.add(s.layout());
            }
            final Object a = c.value("axis");
            return array(Merge.concatenate(x, a instanceof String ? Names.place(c.arrays("arrays").get(0), a) : c.integer("axis"), c.flag("mergebool")));
        });
        def("run_lengths", "array", "How many equal elements follow one another, for each run in the innermost lists.",
            c -> array(Groups.runLengths(c.layout("array"))));
        def("reverse", "array, axis=-1", "The elements of each list from the last to the first.", c -> array(Axis.keep(c.layout("array"), c.axis("array"), l -> {
            final Layout.Lists p = l.packed();
            final int[] at = new int[p.content.length];
            for (int i = 0; i < p.length; i++) {
                for (int e = p.spans.lo(i), end = p.spans.hi(i), k = end - 1; e < end; e++, k--) {
                    at[e] = k;
                }
            }
            return new Layout.Lists(p.spans, p.content.take(Index.of(at)), p.meta);
        })));
    }

    private static void missing() {
        group = "missing";
        axes = Axes.KEPT;
        def("is_none", "array, axis=0", "Whether each element along an axis is missing.", c -> array(Shapes.isNone(c.layout("array"), c.axis("array"))));
        def("drop_none", "array, axis=None", "Without what is missing, along an axis or everywhere.",
            c -> array(Shapes.dropNone(c.layout("array"), c.axis("array"))));
        def("fill_none", "array, value, axis=-1", "A value in place of what is missing along an axis; None for everywhere.", c -> {
            final Sheaf x = c.array("array");
            if (x.isSingle()) {
                return x.value() == null ? c.array("value") : x;
            }
            final Layout v = c.layout("value");
            return array(Merge.fill(x.layout(), c.array("value").isSingle() ? v : new Layout.Lists(Spans.regular(1, v.length), v), c.axis("array")));
        });
        def("pad_none", "array, target, axis=1, clip=False", "Lists made at least so long with None, or exactly with clip.",
            c -> array(Shapes.pad(c.layout("array"), c.integer("target"), c.axis("array"), c.flag("clip"))));
        def("mask", "array, mask, valid_when=True", "None where the mask is not true (or, with valid_when=False, where it is).", c -> {
            final Sheaf x = c.array("array");
            final Sheaf m = c.array("mask");
            return Sheaf.together(Broadcast.Rules.ALL, Shapes.masked(c.flag("valid_when")), x, m)[0];
        });
        def("nan_to_none", "array", "None in place of NaN.", c -> like(c.array("array"), Shapes.nanToNone(c.layout("array"))));
        axes = Axes.FORGOTTEN;
        def("to_dense", "array, fill_value=0, clip=None, dtype=None", "Numbers in dimensions of fixed sizes: shorter lists and missing elements "
            + "are filled, longer ones cut to clip, the fields of records put along a last dimension.", c -> {
                final Sheaf fill = c.array("fill_value");
                final List<Integer> clip = new ArrayList<>();
                if (c.given("clip")) {
                    if (c.value("clip") instanceof List<?> l) {
                        l.forEach(v -> clip.add(v == null ? null : ((Number) v).intValue()));
                    } else {
                        clip.add(c.integer("clip"));
                    }
                }
                Layout x = dense(c.layout("array"), fill.layout(), clip, 0);
                final DType t = c.dtype("dtype");
                return array(t == null ? x : Shapes.cast(x, t, true));
            });
        also("to_dense", "to_numpy");
    }

    private static Layout dense(Layout x, Layout fill, List<Integer> clip, int level) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Lists l -> {
                final Integer most = level < clip.size() ? clip.get(level) : null;
                final Layout.Lists p = (Layout.Lists) Shapes.pad(y, most != null ? most : l.spans.longest(), 1, true).now();
                final Layout in = p.content.now();
                // what was padded: numbers are filled here, lists by lists of what fills them
                yield new Layout.Lists(p.spans, dense(in, fill, clip, level + 1), Meta.NONE);
            }
            case Layout.Options o -> {
                final Layout in = o.content.now();
                if (in instanceof Layout.Lists l) {
                    final int[] lo = new int[o.length];
                    final int[] hi = new int[o.length];
                    for (int i = 0; i < lo.length; i++) {
                        final int k = o.index.at(i);
                        lo[i] = k < 0 ? 0 : l.spans.lo(k);
                        hi[i] = k < 0 ? 0 : l.spans.hi(k);
                    }
                    yield dense(new Layout.Lists(Spans.ranges(lo, hi), l.content), fill, clip, level);
                }
                if (in instanceof Layout.Fields r) {
                    yield dense(r.contents.isEmpty() ? r : new Layout.Fields(r.names, r.contents.stream().map(k -> Layout.options(o.index, k)).toList(),
                        o.length, r.meta), fill, clip, level);
                }
                yield Merge.fill(o, fill, 0).now();
            }
            case Layout.Fields r -> {
                if (r.contents.isEmpty()) {
                    throw new IllegalArgumentException("records without a field make no numbers");
                }
                final List<Layout> parts = new ArrayList<>();
                for (Layout k : r.contents) {
                    final Layout d = dense(k, fill, clip, level);
                    parts.add(k.type().least() == 1 && !(bareType(k) instanceof Type.Rec) ? new Layout.Lists(Spans.regular(d.length, 1), d) : d);
                }
                yield Merge.concatenate(parts, -1, true);
            }
            case Layout.Nothing _ -> new Layout.Numbers(Column.of(new double[0]));
            case Layout.Variants v -> {
                final Layout one = Merge.simplify(v);
                if (one instanceof Layout.Variants) {
                    throw new IllegalArgumentException("elements of different types make no dense array: " + y.type().text());
                }
                yield dense(one, fill, clip, level);
            }
            default -> y;
        };
    }

    private static Type bareType(Layout x) {
        final Type t = x.type();
        return t instanceof Type.Opt o ? o.of() : t;
    }

    private static void records() {
        group = "records";
        axes = Axes.KEPT;
        def("zip", "arrays, depth_limit=None, parameters=None, with_name=None, optiontype_outside_record=False",
            "Records of a field for each array of a record of them, tuples of a list of them, as deep as they all go.", c -> {
                final List<Sheaf> x = c.arrays("arrays");
                if (x.isEmpty()) {
                    throw new IllegalArgumentException("no array to zip");
                }
                final boolean single = x.stream().allMatch(Sheaf::isSingle);
                final int limit = c.given("depth_limit") && !single ? c.integer("depth_limit") : 0;
                return Sheaf.together(Broadcast.Rules.ALL, Shapes.zip(names(c, "arrays"), limit, c.flag("optiontype_outside_record"), c.meta()),
                    x.toArray(new Sheaf[0]))[0];
            });
        def("zip_no_broadcast", "arrays, depth_limit=None, parameters=None, with_name=None, optiontype_outside_record=False",
            "The same of arrays whose lists have the same lengths already, none repeated.", c -> array(Shapes.zipSame(names(c, "arrays"),
                c.arrays("arrays").stream().map(Sheaf::layout).toList(), c.given("depth_limit") ? c.integer("depth_limit") : 0,
                c.flag("optiontype_outside_record"), c.meta())));
        def("unzip", "array", "An array for each field, in a tuple.", c -> {
            final Sheaf x = c.array("array");
            final List<Object> out = new ArrayList<>();
            Shapes.unzip(x.layout()).forEach(f -> out.add(x.part(f)));
            return new Layout.Tuple(out);
        });
        def("with_field", "array, what, where=None", "With one more field, or another in place of one; where may be a path of names.", c -> {
            final Sheaf x = c.array("array");
            final Sheaf w = c.array("what");
            return like(x, Shapes.withField(x.layout(), w.layout(), w.isSingle(), path(c.value("where"))));
        });
        def("without_field", "array, where", "Without a field; where may be a path of names.",
            c -> like(c.array("array"), Shapes.withoutField(c.layout("array"), path(c.value("where")))));
        def("with_name", "array, name", "Its records under a name, which gives them the behaviors of their kind; None takes it off.",
            c -> like(c.array("array"), Shapes.withName(c.layout("array"), c.text("name"))));
        def("merge_option_of_records", "array, axis=-1", "Records that may be missing as records of fields that may be.",
            c -> array(Shapes.mergeOptionOfRecords(c.layout("array"), recordAxis(c))));
        def("merge_union_of_records", "array, axis=-1", "Records of several types as records of all their fields, None where one had not it.",
            c -> array(Shapes.mergeUnionOfRecords(c.layout("array"), recordAxis(c))));
        def("broadcast_fields", "*arrays", "Arrays of records given the fields of one another, missing where they had not them.", c -> {
            final List<Object> out = new ArrayList<>();
            Shapes.broadcastFields(c.arrays("arrays").stream().map(Sheaf::layout).toList()).forEach(x -> out.add(array(x)));
            return new Layout.Tuple(out);
        });
    }

    /** The innermost axis of records is where they are, not where the lists in their fields are. */
    private static int recordAxis(Call c) {
        final int a = c.axis("array");
        if (a >= 0) {
            return a;
        }
        int depth = 0;
        Type t = c.array("array").type();
        while (t instanceof Type.ListOf || t instanceof Type.Opt) {
            depth += t instanceof Type.ListOf ? 1 : 0;
            t = t instanceof Type.ListOf l ? l.of() : ((Type.Opt) t).of();
        }
        return depth + 1 + a;
    }

    private static void combining() {
        group = "combining";
        axes = Axes.KEPT;
        def("broadcast_arrays", "*arrays, depth_limit=None, left_broadcast=True, right_broadcast=True",
            "The arrays brought to one shape, numbers repeated for each element of the lists beside them.", c -> {
                final Sheaf[] x = c.arrays("arrays").toArray(new Sheaf[0]);
                return new Layout.Tuple(List.of((Object[]) Sheaf.together(new Broadcast.Rules(c.flag("left_broadcast"), c.flag("right_broadcast")),
                    Broadcast.same(c.given("depth_limit") ? c.integer("depth_limit") : 0), x)));
            });
        def("where", "condition, x=None, y=None, mergebool=True", "x where the condition is true and y elsewhere; alone, the places of what is true.", c -> {
            if (!c.said("x") && !c.said("y")) {
                return places(c.array("condition"));
            }
            return Sheaf.together(Broadcast.Rules.ALL, Shapes.where(c.flag("mergebool")), c.array("condition"), c.array("x"), c.array("y"))[0];
        });
        final String tail = ", parameters=None, with_name=None, where=None";
        def("cartesian", "arrays, axis=1, nested=None" + tail, "One element of each array in every way, list by list; where keeps the tuples for "
            + "which a function is true, and the others are never kept in memory.", c -> product(c, false));
        def("argcartesian", "arrays, axis=1, nested=None" + tail, "The same, giving the places of the elements.", c -> product(c, true));
        def("combinations", "array, n, replacement=False, axis=1, fields=None" + tail, "Every n different elements of each list, in order; "
            + "where keeps those for which a function is true.", c -> choices(c, false));
        def("argcombinations", "array, n, replacement=False, axis=1, fields=None" + tail, "The same, giving the places of the elements.",
            c -> choices(c, true));
        def("nearest", "x, y, metric=None, threshold=inf", "For each element of the lists of x the nearest of y beside it, its place and how far it is; "
            + "metric(a, b) says how far, dR for vectors if not given.", c -> {
                final Layout[] n = Combine.nearest(c.layout("x"), c.layout("y"), distance(c), c.real("threshold"));
                final Map<String, Object> m = new LinkedHashMap<>();
                m.put("value", array(Slicer.choose(c.layout("y"), n[0])));
                m.put("index", array(n[0]));
                m.put("distance", array(n[1]));
                return call("zip", List.of(m), Map.of());
            });
        def("match", "x, y, metric=None, threshold=inf", "Pairs of elements of the lists of x and y, the nearest pair first, no element in two: "
            + "for each of x the place of its partner in y, or None.", c -> array(Combine.match(c.layout("x"), c.layout("y"), distance(c), c.real("threshold"))));
        def("transform", "function, array, *more", "An array changed by a function given each part from the outside in, with its depth: it answers with "
            + "what to put there, or None to go on inside.", c -> {
                final Lang.Function f = c.function("function");
                final List<Sheaf> x = new ArrayList<>(List.of(c.array("array")));
                x.addAll(c.arrays("more"));
                final Sheaf[] out = Sheaf.together(Broadcast.Rules.ALL, (y, depth) -> {
                    final List<Object> args = new ArrayList<>();
                    for (Layout k : y) {
                        args.add(array(k));
                    }
                    args.add((long) depth);
                    final Object r = f.call(args, Map.of());
                    if (r == null) {
                        return null;
                    }
                    final List<Layout> all = new ArrayList<>();
                    for (Object o : r instanceof Layout.Tuple t ? t : List.of(r)) {
                        final Sheaf s = Sheaf.of(o);
                        all.add(s.isSingle() ? s.layout().take(Index.constant(0, y[0].length)) : s.layout());
                    }
                    return all.toArray(new Layout[0]);
                }, x.toArray(new Sheaf[0]));
                return out.length == 1 ? out[0] : new Layout.Tuple(List.of((Object[]) out));
            });
        group = "comparing";
        axes = Axes.FORGOTTEN;
        def("isclose", "a, b, rtol=1e-05, atol=1e-08, equal_nan=False", "Whether |a - b| <= atol + rtol |b|, number by number.",
            c -> Sheaf.together(Broadcast.Rules.ALL, Broadcast.columns("isclose", x -> Calc.isClose(x[0], x[1], c.real("rtol"), c.real("atol"),
                c.flag("equal_nan"))), c.array("a"), c.array("b"))[0]);
        def("almost_equal", "left, right, rtol=1e-05, atol=1e-08, dtype_exact=True, check_parameters=True, check_regular=True, equal_nan=False",
            "Whether two arrays have the same structure and numbers that are close.", c -> Shapes.difference(c.layout("left"), c.layout("right"),
                new Shapes.Tolerance(c.real("rtol"), c.real("atol"), c.flag("equal_nan"), c.flag("dtype_exact"), c.flag("check_parameters"),
                    c.flag("check_regular"))) == null);
        def("array_equal", "a1, a2, equal_nan=False, dtype_exact=True, check_parameters=True, check_regular=True",
            "Whether two arrays have the same structure and the same numbers.", c -> Shapes.difference(c.layout("a1"), c.layout("a2"),
                new Shapes.Tolerance(0, 0, c.flag("equal_nan"), c.flag("dtype_exact"), c.flag("check_parameters"), c.flag("check_regular"))) == null);
        def("difference", "left, right, rtol=0, atol=0", "The first difference of two arrays in words; None when there is none.",
            c -> Shapes.difference(c.layout("left"), c.layout("right"), new Shapes.Tolerance(c.real("rtol"), c.real("atol"), true, false, false, false)));
    }

    private static void ordering() {
        group = "ordering";
        axes = Axes.KEPT;
        def("sort", "array, axis=-1, ascending=True, stable=True", "The elements of each list in order, NaN after the numbers and what is missing after all.",
            c -> array(Order.sort(c.layout("array"), c.axis("array"), !c.flag("ascending"), false)));
        def("argsort", "array, axis=-1, ascending=True, stable=True", "The places that put the elements of each list in order.",
            c -> array(Order.sort(c.layout("array"), c.axis("array"), !c.flag("ascending"), true)));
        def("sort_by", "array, key, axis=-1, ascending=True", "The elements of each list in the order of a key: a field, a function of them, or an array.", c -> {
            final Sheaf x = c.array("array");
            final Object k = c.value("key");
            final Sheaf key = k instanceof String s ? x.field(s) : k instanceof Lang.Function f ? Sheaf.of(f.call(List.of(x), Map.of())) : Sheaf.of(k);
            final int axis = inside(x.layout(), c.axis("array"));
            return pick(x, Sheaf.of(call("argsort", List.of(key), Map.of("axis", axis, "ascending", c.value("ascending")))), axis, 0);
        });
        axes = Axes.FORGOTTEN;
        def("take", "array, places, axis=1, first=0", "The element of each list at the place given for it, as argmax gives them, None where there is "
            + "none; or, with a list of places or of booleans for each, those elements. first=1 when places are counted from 1.", c -> {
                final Sheaf x = c.array("array");
                final int axis = inside(x.layout(), c.axis("array"));
                final int first = c.integer("first");
                if (first != 0 && first != 1) {
                    throw new IllegalArgumentException("places are counted from 0 or from 1, not from " + first);
                }
                final Sheaf out = pick(x, c.array("places"), axis, first);
                return x.axes() == null || out.isSingle() ? out
                    : Sheaf.named(out, out.type().most() < x.type().most() ? Names.without(x, axis) : x.axes());
            });
        axes = Axes.KEPT;
        final String top = "array, k, axis=-1, largest=True";
        def("top_k", top, "The k largest elements of each list and their places, or the smallest ones.",
            c -> array(Order.top(c.layout("array"), c.integer("k"), c.axis("array"), c.flag("largest"))));
        def("top_k_values", top, "The k largest elements of each list, the largest first.",
            c -> array(Order.top(c.layout("array"), c.integer("k"), c.axis("array"), c.flag("largest")).contents.get(0)));
        def("top_k_indices", top, "The places of the k largest elements of each list.",
            c -> array(Order.top(c.layout("array"), c.integer("k"), c.axis("array"), c.flag("largest")).contents.get(1)));
    }

    private static void sets() {
        group = "sets";
        axes = Axes.KEPT;
        def("unique", "array, axis=-1", "Each different element of each list once, in the order they are met.",
            c -> array(Groups.unique(c.layout("array"), c.axis("array"))));
        def("value_counts", "array, axis=-1", "Each different element of each list and how often it is there.",
            c -> array(Groups.valueCounts(c.layout("array"), c.axis("array"))));
        axes = Axes.FORGOTTEN;
        def("group_by", "array, key", "The elements with the same key together: records of a key and its group, ready for sums along axis 1.", c -> {
            final Sheaf x = c.array("array");
            final Object k = c.value("key");
            final Sheaf key = k instanceof String s ? x.field(s) : k instanceof Lang.Function f ? Sheaf.of(f.call(List.of(x), Map.of())) : Sheaf.of(k);
            return array(Groups.groupBy(x.layout(), key.layout()));
        });
        axes = Axes.KEPT;
        def("is_in", "array, values", "Whether each element is one of the values.", c -> array(Groups.indexIn(c.layout("array"), c.layout("values"), true, true)));
        def("index_in", "array, values", "The place of each element among the values, None when it is not one of them.",
            c -> array(Groups.indexIn(c.layout("array"), c.layout("values"), false, true)));
        def("searchsorted", "edges, array, side='left'", "Where each number goes among increasing edges.",
            c -> Sheaf.together(Broadcast.Rules.ALL, Broadcast.columns("searchsorted", x -> Groups.searchSorted(c.array("edges").numbers(), x[0],
                "right".equals(c.text("side")))), c.array("array"))[0]);
        def("to_categorical", "array", "Elements as codes of a dictionary that holds each different one once.",
            c -> array(Groups.toCategorical(c.layout("array"), false)));
        def("from_categorical", "array", "The elements themselves in place of their codes.", c -> array(Groups.fromCategorical(c.layout("array"))));
        axes = Axes.FORGOTTEN;
        def("categories", "array", "The different elements of an array of codes; None if it is not one.", c -> {
            final Layout d = Groups.categories(c.layout("array"));
            return d == null ? null : array(d);
        });
    }

    private static Sheaf numbers(Call c, String name, java.util.function.Function<Column[], Column> f, String... arrays) {
        final Sheaf[] x = new Sheaf[arrays.length];
        for (int i = 0; i < x.length; i++) {
            x[i] = c.array(arrays[i]);
        }
        return Sheaf.together(Broadcast.Rules.ALL, Broadcast.columns(name, f), x)[0];
    }

    private static void numbers() {
        group = "numbers";
        axes = Axes.KEPT;
        def("real", "array", "The real part.", c -> numbers(c, "real", x -> Calc.part(Op.REAL, x[0]), "array"));
        def("imag", "array", "The imaginary part.", c -> numbers(c, "imag", x -> Calc.part(Op.IMAG, x[0]), "array"));
        def("angle", "array, deg=False", "The angle of complex numbers.", c -> numbers(c, "angle", x -> c.flag("deg")
            ? Calc.apply(Op.DEGREES, Calc.part(Op.ANGLE, x[0])) : Calc.part(Op.ANGLE, x[0]), "array"));
        def("complex", "real, imag=0", "Complex numbers of their two parts.", c -> numbers(c, "complex", x -> Calc.complex(x[0], x[1]), "real", "imag"));
        def("round", "array, decimals=0", "Rounded to so many decimals, the even one of two as near.",
            c -> numbers(c, "round", x -> Calc.round(x[0], c.integer("decimals")), "array"));
        def("nan_to_num", "array, nan=0.0, posinf=None, neginf=None", "Numbers in place of NaN and infinities (the largest there are when not said).",
            c -> {
                final List<String> with = new ArrayList<>(List.of("array"));
                boolean several = false;
                for (String p : List.of("nan", "posinf", "neginf")) {
                    if (c.given(p)) {
                        with.add(p);
                        several |= !c.array(p).isSingle();
                    }
                }
                if (!several) {
                    return numbers(c, "nan_to_num", x -> Calc.nanToNum(x[0], c.real("nan"), c.real("posinf"), c.real("neginf")), "array");
                }
                // numbers of an array in place of each: what is not said stays the largest there are
                return numbers(c, "nan_to_num", x -> {
                    Column y = Calc.nanToNum(x[0], 0.0, null, null);
                    for (int i = 1; i < x.length; i++) {
                        final Column at = switch (with.get(i)) {
                            case "nan" -> Calc.apply(Op.find("isnan"), x[0]);
                            case "posinf" -> Calc.apply(Op.find("equal"), x[0], Column.literal(Double.POSITIVE_INFINITY).take(Index.constant(0, x[0].length)));
                            default -> Calc.apply(Op.find("equal"), x[0], Column.literal(Double.NEGATIVE_INFINITY).take(Index.constant(0, x[0].length)));
                        };
                        y = Calc.choose(at, x[i].cast(y.type), y);
                    }
                    return y;
                }, with.toArray(new String[0]));
            });
        def("clip", "array, a_min=None, a_max=None", "Numbers kept between two others.", c -> {
            Sheaf x = c.array("array");
            x = c.given("a_min") ? x.apply("maximum", c.value("a_min")) : x;
            return c.given("a_max") ? x.apply("minimum", c.value("a_max")) : x;
        });
    }

    private static void types() {
        group = "types";
        axes = Axes.KEPT;
        def("values_astype", "array, to, including_unknown=False", "Every number in another type.",
            c -> like(c.array("array"), Shapes.cast(c.layout("array"), c.dtype("to"), c.flag("including_unknown"))));
        also("values_astype", "astype");
        def("strings_astype", "array, to", "Strings read as numbers of a type.", c -> like(c.array("array"), Strings.toNumbers(c.layout("array"), c.dtype("to"))));
        def("to_string", "array", "Numbers written as text.", c -> like(c.array("array"), Strings.fromNumbers(c.layout("array"))));
        def("enforce_type", "array, type", "Made of a type exactly, such as 'var * ?float32'; an error says what does not go.",
            c -> like(c.array("array"), Shapes.enforce(c.layout("array"), c.type("type"))));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------------------------------------------------------

    private interface OnText {
        Layout of(Call c, Layout x);
    }

    private static void str(String name, String more, String help, OnText f) {
        def("str." + name, "array" + (more.isEmpty() ? "" : ", " + more), help, c -> {
            final Layout x = c.layout("array");
            final boolean sets = name.equals("is_in") || name.equals("index_in") || name.equals("to_categorical");
            return like(c.array("array"), sets || !Strings.areBytes(x) ? f.of(c, x) : Strings.toBytes(f.of(c.ofBytes(), Strings.toCharacters(x))));
        });
    }

    private static void text() {
        group = "text";
        axes = Axes.KEPT;
        str("upper", "", "In capitals.", (c, x) -> Strings.upper(x));
        str("lower", "", "In small letters.", (c, x) -> Strings.lower(x));
        str("swapcase", "", "Capitals small and small letters capital.", (c, x) -> Strings.swapcase(x));
        str("capitalize", "", "The first letter capital, the others small.", (c, x) -> Strings.capitalize(x));
        str("title", "", "The first letter of each word capital, the others small.", (c, x) -> Strings.title(x));
        str("reverse", "", "From the last character to the first.", (c, x) -> Strings.reverse(x));
        str("length", "", "How many characters (bytes for bytes) each has.", (c, x) -> Strings.length(x));
        final Map<String, String> is = new LinkedHashMap<>();
        is.put("is_alnum", "letters or digits");
        is.put("is_alpha", "letters");
        is.put("is_ascii", "ASCII");
        is.put("is_decimal", "decimal digits");
        is.put("is_digit", "digits, superscripts included");
        is.put("is_numeric", "numerals of any kind");
        is.put("is_printable", "printable");
        is.put("is_space", "spaces");
        is.forEach((n, w) -> str(n, "", "Whether all characters are " + w + ".", (c, x) -> Strings.is(n, x)));
        str("is_lower", "", "Whether all letters are small.", (c, x) -> Strings.is("is_lower", x));
        str("is_upper", "", "Whether all letters are capital.", (c, x) -> Strings.is("is_upper", x));
        str("is_title", "", "Whether each word begins with a capital, the rest small.", (c, x) -> Strings.is("is_title", x));
        str("center", "width, padding=' '", "Padded on both sides to a width.", (c, x) -> Strings.pad("center", x, c.integer("width"), c.text("padding"), 0));
        str("lpad", "width, padding=' '", "Padded on the left to a width.", (c, x) -> Strings.pad("lpad", x, c.integer("width"), c.text("padding"), -1));
        str("rpad", "width, padding=' '", "Padded on the right to a width.", (c, x) -> Strings.pad("rpad", x, c.integer("width"), c.text("padding"), 1));
        str("trim", "characters", "Without the characters given at both ends.", (c, x) -> Strings.trim("trim", x, c.text("characters"), 0));
        str("ltrim", "characters", "Without them at the start.", (c, x) -> Strings.trim("ltrim", x, c.text("characters"), -1));
        str("rtrim", "characters", "Without them at the end.", (c, x) -> Strings.trim("rtrim", x, c.text("characters"), 1));
        str("trim_whitespace", "", "Without spaces at both ends.", (c, x) -> Strings.trim("trim_whitespace", x, null, 0));
        str("ltrim_whitespace", "", "Without spaces at the start.", (c, x) -> Strings.trim("ltrim_whitespace", x, null, -1));
        str("rtrim_whitespace", "", "Without spaces at the end.", (c, x) -> Strings.trim("rtrim_whitespace", x, null, 1));
        str("slice", "start, stop=None, step=1", "The characters of a range.", (c, x) -> Strings.slice(x, c.whole("start"), c.whole("stop"), c.whole("step")));
        str("replace_slice", "start, stop, replacement", "Another text in place of the characters of a range.",
            (c, x) -> Strings.replaceSlice(x, c.whole("start"), c.whole("stop"), c.text("replacement")));
        def("str.repeat", "array, num_repeats", "Each so many times over, one number for all or one for each.", c -> {
            final Sheaf x = c.array("array");
            final Sheaf n = c.array("num_repeats");
            return like(x, Strings.repeat(x.layout(), n.layout(), n.isSingle()));
        });
        str("starts_with", "pattern, ignore_case=False", "Whether each starts with a text.",
            (c, x) -> Strings.startsWith(x, c.text("pattern"), c.flag("ignore_case")));
        str("ends_with", "pattern, ignore_case=False", "Whether each ends with a text.",
            (c, x) -> Strings.endsWith(x, c.text("pattern"), c.flag("ignore_case")));
        str("match_like", "pattern, ignore_case=False, escape='\\\\'", "Whether each is like a pattern where % stands for any text and _ for a character.",
            (c, x) -> Strings.like(x, c.text("pattern"), c.flag("ignore_case"), c.text("escape")));
        for (boolean re : new boolean[] {false, true}) {
            final String end = re ? "_regex" : "";
            final String what = re ? "a regular expression" : "a text";
            str("match_substring" + end, "pattern, ignore_case=False", "Whether " + what + " is found in each.",
                (c, x) -> Strings.contains("match_substring" + end, x, c.text("pattern"), re, c.flag("ignore_case")));
            str("count_substring" + end, "pattern, ignore_case=False", "How many times " + what + " is found in each.",
                (c, x) -> Strings.countOf("count_substring" + end, x, c.text("pattern"), re, c.flag("ignore_case")));
            str("find_substring" + end, "pattern, ignore_case=False", "The character where " + what + " is found first, -1 when it is not.",
                (c, x) -> Strings.find("find_substring" + end, x, c.text("pattern"), re, c.flag("ignore_case")));
            str("replace_substring" + end, "pattern, replacement, max_replacements=None", "Another text in place of " + what
                + (re ? "; \\1 stands for its first group." : "."), (c, x) -> Strings.replace("replace_substring" + end, x, c.text("pattern"),
                    c.text("replacement"), re, c.whole("max_replacements")));
            str("split_pattern" + end, "pattern, max_splits=None, reverse=False", "Lists of what stands between " + (re ? "matches of " : "") + what + ".",
                (c, x) -> Strings.split("split_pattern" + end, x, c.text("pattern"), re, c.whole("max_splits"), c.flag("reverse")));
        }
        str("split_whitespace", "max_splits=None, reverse=False", "Lists of the words between spaces.",
            (c, x) -> Strings.split("split_whitespace", x, null, false, c.whole("max_splits"), c.flag("reverse")));
        str("extract_regex", "pattern", "Records of the named groups of a regular expression, None where it is not found.",
            (c, x) -> Strings.extract(x, c.text("pattern")));
        def("str.join", "array, separator", "The strings of each innermost list in one, a text between them.", c -> {
            final Sheaf s = c.array("separator");
            return array(Strings.join(c.layout("array"), s.layout(), s.isSingle()));
        });
        def("str.join_element_wise", "*arrays", "The strings at the same places in one, the last array saying what goes between.",
            c -> Sheaf.together(Broadcast.Rules.ALL, Strings.joinElements(), c.arrays("arrays").toArray(new Sheaf[0]))[0]);
        str("is_in", "value_set, skip_nones=False", "Whether each is one of the values.", (c, x) -> Groups.indexIn(x, c.layout("value_set"), true, c.flag("skip_nones")));
        str("index_in", "value_set, skip_nones=False", "The place of each among the values, None when it is not there.",
            (c, x) -> Groups.indexIn(x, c.layout("value_set"), false, c.flag("skip_nones")));
        str("to_categorical", "", "Strings as codes of a dictionary.", (c, x) -> Groups.toCategorical(x, true));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------------------------------------------------------

    private static void files() {
        group = "files";
        axes = Axes.FORGOTTEN;
        Formats.define();
        Packed.define();
    }

    /** For the functions of files, which are where the formats are. */
    static void file(String name, String signature, String help, Disk body) {
        final String first = signature.replaceFirst("[^\\w].*", "");
        final boolean reads = first.equals("source") && (name.equals("read") || name.equals("unpack") || name.startsWith("from_"));
        final boolean writes = signature.matches(".*\\bpath\\b.*") || name.equals("to_parquet_dataset");
        if (reads) {
            READERS.add(name);
        }
        def(name, signature, help, c -> {
            try {
                final Probe.Trial t = Probe.trial();
                return t == null ? body.of(c) : tried(t, c, first, reads, writes, body);
            } catch (IOException e) {
                throw new UncheckedIOException(reason(e), e);
            }
        });
    }

    /** While a computation is only tried, a file is opened to know what is in it, and none is written. */
    private static Object tried(Probe.Trial t, Call c, String first, boolean reads, boolean writes, Disk body) throws IOException {
        if (writes && (!c.has("path") || c.given("path"))) {
            t.looked(c.value(first));
            return c.has("path") ? c.value("path") : null;
        }
        try {
            final Probe.Watched<Object> seen = Probe.in(null, () -> Probe.watch(() -> {
                try {
                    return body.of(c);
                } catch (IOException e) {
                    throw new UncheckedIOException(reason(e), e);
                }
            }));
            return reads && seen.value() instanceof Sheaf s && !(c.value(first) instanceof byte[]) && !(c.value(first) instanceof Sheaf)
                ? t.opened(String.valueOf(c.value(first)), s, c.has("where") && c.given("where") ? seen.reads().keySet() : Set.of()) : seen.value();
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Whether a function makes an array of what is in files. */
    static boolean reads(String name) {
        return READERS.contains(ALSO.getOrDefault(name, name));
    }

    /** What went wrong with a file, in words: the message of the system is often the name alone. */
    static String reason(IOException e) {
        final String m = e.getMessage();
        return switch (e) {
            case java.nio.file.NoSuchFileException _ -> "there is no file " + m;
            case java.io.FileNotFoundException _ -> "there is no file " + m;
            case java.nio.file.AccessDeniedException _ -> "the system refuses access to " + m;
            case java.nio.file.FileAlreadyExistsException _ -> m + " is there already";
            case java.nio.file.DirectoryNotEmptyException _ -> "the folder " + m + " is not empty";
            default -> m == null ? e.getClass().getSimpleName() : m;
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Derivatives
    // ------------------------------------------------------------------------------------------------------------------

    private static void derivatives() {
        group = "derivatives";
        axes = Axes.KEPT;
        def("grad", "function, *arrays", "The derivative of the sum of what a function gives with respect to every number of its arrays: "
            + "arrays of the same shape.", c -> Derive.grad(c.function("function"), c.arrays("arrays"), false));
        def("value_and_grad", "function, *arrays", "What a function gives and its derivatives, in a tuple.",
            c -> Derive.grad(c.function("function"), c.arrays("arrays"), true));
        def("jvp", "function, arrays, directions", "How what a function gives changes when its arrays move along directions.",
            c -> Derive.along(c.function("function"), c.arrays("arrays"), c.arrays("directions")));
    }
}
