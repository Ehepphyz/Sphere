package com.sphere.core.sheaf;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * An array whose elements may be anything: numbers, text, lists of any length, records with fields, things that are missing,
 * nested as deep as needed. The events of an experiment are such an array: each has as many tracks as it has, each track its
 * own hits.
 *
 * <p>A sheaf never changes. An operation on one gives another that shares with it what stays the same, and arithmetic is put
 * off: {@code pt * cos(phi)} is computed when it is looked at, in one pass over the numbers with whatever was asked of it
 * since, by code made for it.
 *
 * <pre>{@code
 * Sheaf events = Sheaf.open("events.parquet");
 * Sheaf good = events.field("muon").where(events.field("muon", "pt").gt(20));
 * double[] ht = good.field("pt").sum(1).doubles();
 * }</pre>
 *
 * <p>One element (what a sum over everything is, or one record) is a sheaf too, marked {@link #isSingle}: it goes with every
 * element of an array it meets, as a number does.
 */
public final class Sheaf implements Iterable<Object> {

    /** Between the brackets, as many whole dimensions as the other items leave. */
    public static final Object REST = new Slicer.Item.Rest();
    /** Between the brackets, a new dimension of one element. */
    public static final Object NEW = new Slicer.Item.Fresh();

    private final Layout layout;
    private final boolean single;
    /** The names of the dimensions from the outside, null for one without; null when none has. */
    private final List<String> axes;
    private final Map<String, Object> notes;

    private Sheaf(Layout layout, boolean single, List<String> axes, Map<String, Object> notes) {
        this.layout = layout;
        this.single = single;
        this.axes = axes == null || axes.stream().allMatch(a -> a == null) ? null : axes;
        this.notes = notes;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Making one
    // ------------------------------------------------------------------------------------------------------------------

    public static Sheaf of(Layout layout) {
        return new Sheaf(layout, false, null, Map.of());
    }

    /** One element: the layout holds it alone. */
    public static Sheaf single(Layout one) {
        return new Sheaf(one, true, null, Map.of());
    }

    /** One element found in an array: when it is a list, an array. */
    static Sheaf one(Layout found) {
        return new Sheaf(found, true, null, Map.of()).part(found);
    }

    static Sheaf of(Slicer.Slice s) {
        return new Sheaf(s.layout(), s.single(), null, Map.of());
    }

    /**
     * Of the values of Java: a list, an array of any dimensions, a stream's list, with maps, records of Java, strings,
     * numbers, dates and null inside. Something that is no list becomes one element.
     */
    public static Sheaf of(Object values) {
        return of(values, null);
    }

    /** The same, of a type: numbers are converted, lists checked, and a field the type has not is left out. */
    public static Sheaf of(Object values, Type type) {
        return switch (values) {
            case Sheaf s -> type == null ? s : s.as(type);
            case Layout l -> of(type == null ? l : Shapes.enforce(l, type));
            case null -> single(typed(Layout.options(Index.constant(Index.NOWHERE, 1), new Layout.Nothing()), type));
            case double[] a -> of(typed(new Layout.Numbers(Column.of(a.clone())), type));
            case float[] a -> of(typed(new Layout.Numbers(Column.of(DType.FLOAT32, a.clone())), type));
            case long[] a -> of(typed(new Layout.Numbers(Column.of(a.clone())), type));
            case int[] a -> of(typed(new Layout.Numbers(Column.of(DType.INT32, a.clone())), type));
            case short[] a -> of(typed(new Layout.Numbers(Column.of(DType.INT16, a.clone())), type));
            case byte[] a -> single(typed(Layout.bytes(a), type));
            case boolean[] a -> of(typed(new Layout.Numbers(Column.of(a)), type));
            case Object[] a -> of(Builder.of(Arrays.asList(a), type));
            case Layout.Tuple t -> single(Builder.of(Collections.singletonList(t), type));
            case Iterable<?> it -> {
                final Layout seen = Views.back(it);
                yield of(seen == null ? Builder.of(it, type) : typed(seen, type));
            }
            case Views.Seen m -> one(typed(Views.element(m), type));
            case CharSequence s -> single(typed(Layout.strings(List.of(s.toString())), type));
            case Number n -> single(typed(new Layout.Numbers(Column.literal(n)), type));
            case Boolean b -> single(typed(new Layout.Numbers(Column.literal(b)), type));
            case Complex c -> single(typed(new Layout.Numbers(Column.literal(c)), type));
            case Moment m -> single(typed(new Layout.Numbers(Column.literal(m)), type));
            default -> single(Builder.of(Collections.singletonList(values), type));
        };
    }

    private static Layout typed(Layout x, Type type) {
        return type == null ? x : Shapes.enforce(x, type);
    }

    /** Lists of numbers from all of them end to end and where each list begins; the last place is where the last one ends. */
    public static Sheaf jagged(double[] values, int[] offsets) {
        return of(new Layout.Lists(Spans.offsets(offsets), new Layout.Numbers(Column.of(values))));
    }

    /** Numbers in dimensions of fixed sizes, the last one changing fastest. */
    public static Sheaf dense(double[] values, int... shape) {
        return of(Layout.dense(Column.of(values), shape));
    }

    /** Records of a field for each array; arrays of numbers beside arrays of lists are repeated along them. */
    public static Sheaf zip(Map<String, ?> fields) {
        return (Sheaf) Catalog.call("zip", fields);
    }

    /** An array in a file, in the format its name or its first bytes say: only what is used of it is read, later. */
    public static Sheaf open(String path) throws IOException {
        return Formats.open(path, Map.of());
    }

    /** To a file of the kind its name says. */
    public void write(String path) {
        Catalog.call("write", this, path);
    }

    public static Sheaf fromJson(String text) {
        return of(JsonIO.read(text.getBytes(java.nio.charset.StandardCharsets.UTF_8), JsonIO.Style.PLAIN));
    }

    /** The value of an expression such as {@code "sum(x.pt[x.pt > 20], axis=1)"}, with the names it uses. */
    public static Object eval(String expression, Map<String, ?> names) {
        return new Lang(new LinkedHashMap<>(names)).run(expression);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Looking at it
    // ------------------------------------------------------------------------------------------------------------------

    public int length() {
        return layout.length;
    }

    /** Whether it is one element rather than an array. */
    public boolean isSingle() {
        return single;
    }

    public Layout layout() {
        return layout;
    }

    /** The type of the elements, or of the element. */
    public Type type() {
        return layout.type();
    }

    /** The type with the number of elements, as in {@code 3 * var * float64}. */
    public String typeText() {
        return (single ? "" : layout.length + " * ") + layout.type().text();
    }

    /** The type, to be shown or given to what makes arrays of a type. */
    Type.Shaped shaped() {
        return new Type.Shaped(single ? -1 : layout.length, layout.type());
    }

    /** The names of the fields of its records. */
    public List<String> fields() {
        return layout.type().fields();
    }

    public Object get(int i) {
        return layout.get(place(i));
    }

    private int place(int i) {
        final int p = i < 0 ? i + layout.length : i;
        if (p < 0 || p >= layout.length) {
            throw new IndexOutOfBoundsException("element " + i + " of an array of " + layout.length);
        }
        return p;
    }

    /** What a single element is as Java holds it (see {@link Layout#get}), or the list of all elements. */
    public Object value() {
        return single ? layout.get(0) : layout.list();
    }

    /** A single number. */
    public double number() {
        if (!single || !(value() instanceof Object v) || !(v instanceof Number || v instanceof Boolean)) {
            throw new IllegalStateException("not one number: " + typeText());
        }
        return v instanceof Boolean b ? b ? 1 : 0 : ((Number) v).doubleValue();
    }

    public List<Object> list() {
        return layout.list();
    }

    /** Its numbers in one array, that of a dense one row after row. */
    public double[] doubles() {
        return numbers().doubles();
    }

    public long[] longs() {
        return numbers().longs();
    }

    /** The column of an array of numbers, dense or flat. */
    Column numbers() {
        Layout x = layout.now();
        while (x instanceof Layout.Lists l) {
            if (!l.spans.isRegular()) {
                throw new IllegalStateException("lists of different lengths are not one array of numbers: flatten them, or pad them");
            }
            x = l.elements().now();
        }
        if (x instanceof Layout.Options o) {
            if (!o.index.isTotal()) {
                throw new IllegalStateException(o.index.missing() + " elements are missing: fill them first");
            }
            x = o.present().now();
        }
        if (x instanceof Layout.Nothing) {
            return Column.of(new double[0]);
        }
        if (x instanceof Layout.Numbers n) {
            return n.column;
        }
        throw new IllegalStateException("not an array of numbers: " + typeText());
    }

    /** An element as a sheaf, whose fields and lists can be taken in turn. */
    public Sheaf row(int i) {
        final int p = place(i);
        return new Sheaf(layout, true, null, notes).part(layout.slice(p, p + 1));
    }

    @Override
    public Iterator<Object> iterator() {
        return new Iterator<>() {
            private int i;

            @Override
            public boolean hasNext() {
                return i < layout.length;
            }

            @Override
            public Object next() {
                if (i >= layout.length) {
                    throw new java.util.NoSuchElementException();
                }
                return layout.get(i++);
            }
        };
    }

    /**
     * Its elements seen through an interface whose methods are the names of its fields, or as records, numbers or texts of Java;
     * see {@link Views}. What a stream leaves of them is an array again: {@code Sheaf.of(list)}.
     */
    public <T> List<T> as(Class<T> view) {
        return Views.over(layout, view);
    }

    /** A few lines that show it; a table when its elements are records. */
    public String show() {
        return show(20, 100, 6);
    }

    /** At most so many lines of so many characters, real numbers to so many digits (0 for all of them). */
    public String show(int rows, int cols, int digits) {
        return Show.array(layout, single, new Show.Look(rows, cols, digits));
    }

    /** What nodes it is made of, and which of them are computed or read. */
    public String structure() {
        return layout.structure();
    }

    /** What is left to compute, column by column, and how it will be. */
    public String explain() {
        return Explain.of(layout);
    }

    public long bytes() {
        return layout.bytes();
    }

    /** What is wrong with its structure; null when nothing is. */
    public String invalid() {
        return layout.invalid();
    }

    @Override
    public String toString() {
        final String t = typeText();
        return Show.array(layout, single, Show.Look.LINE) + "  " + (t.length() > 120 ? t.substring(0, 117) + "..." : t);
    }

    /** The same elements, of the same type. */
    @Override
    public boolean equals(Object o) {
        return o instanceof Sheaf s && s.single == single && Shapes.difference(layout, s.layout, new Shapes.Tolerance(0, 0, true, true,
            true, true)) == null;
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(Groups.hashes(layout));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Parts of it
    // ------------------------------------------------------------------------------------------------------------------

    /** A field of its records, or what their kind computes from the others; several names go down into records of records. */
    public Sheaf field(String... path) {
        Layout x = layout;
        for (String p : path) {
            x = Slicer.field(x, p);
        }
        return part(x);
    }

    /** Something found in it, as long as it; the list that one element is becomes an array. */
    Sheaf part(Layout x) {
        if (!single) {
            return with(x, false, axes);
        }
        final Layout y = Slicer.own(x);
        return y instanceof Layout.Lists ? with(Axis.unwrap(y), false, null) : with(y, true, null);
    }

    /**
     * What is between the brackets: integers (from the end when negative), {@link #range}, {@link #REST}, {@link #NEW},
     * names of fields (a list for several), arrays of places or of booleans.
     */
    public Sheaf slice(Object... items) {
        final List<Slicer.Item> all = new ArrayList<>();
        for (Object o : items) {
            all.add(item(o));
        }
        if (single) {
            // the element is where a first dimension would be
            all.add(0, new Slicer.Item.At(0));
        }
        return named(of(Slicer.slice(layout, all)), Names.sliced(axes, all, single)).noting(notes);
    }

    static Slicer.Item item(Object o) {
        return switch (o) {
            case null -> new Slicer.Item.Fresh();
            case Slicer.Item i -> i;
            case Boolean b -> new Slicer.Item.Of(new Layout.Numbers(Column.of(new boolean[] {b})));
            case Number n when !(n instanceof Double) && !(n instanceof Float) -> new Slicer.Item.At(n.longValue());
            case String s -> new Slicer.Item.Field(s);
            case Sheaf s when s.single && s.layout.now() instanceof Layout.Numbers n && n.column.type.isInteger() -> new Slicer.Item.At(n.column.whole(0));
            case Sheaf s when s.single -> throw new IllegalArgumentException("not a place: " + s);
            case Sheaf s -> new Slicer.Item.Of(s.layout);
            case List<?> l when !l.isEmpty() && l.stream().allMatch(e -> e instanceof String) -> new Slicer.Item.Some(l.stream()
                .map(e -> (String) e).toList());
            case Double d -> throw new IllegalArgumentException("a place is an integer, not " + d);
            default -> {
                final Sheaf s = of(o);
                yield s.single ? item(s) : new Slicer.Item.Of(s.layout);
            }
        };
    }

    /** From start to before stop by steps, for {@link #slice}; null for an end that is not said. */
    public static Object range(Long start, Long stop, Long step) {
        return new Slicer.Item.Range(start, stop, step);
    }

    /** The elements where a condition holds, list by list when it has lists. */
    public Sheaf where(Sheaf condition) {
        return slice(condition);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Arithmetic
    // ------------------------------------------------------------------------------------------------------------------

    /** An operation of {@link Op} on it and others, element by element. */
    public Sheaf apply(String op, Object... others) {
        final Op o = Op.find(op);
        if (o == null) {
            throw new IllegalArgumentException("no operation '" + op + "' on numbers");
        }
        final Sheaf[] all = new Sheaf[others.length + 1];
        all[0] = this;
        for (int i = 0; i < others.length; i++) {
            all[i + 1] = of(others[i]);
        }
        return each(o, all);
    }

    static Sheaf each(Op op, Sheaf... x) {
        if (x.length != op.arity) {
            throw new IllegalArgumentException(op.name + " is of " + op.arity + (op.arity == 1 ? " array" : " arrays") + ", not " + x.length);
        }
        return together(Broadcast.Rules.ALL, Broadcast.numbers(op), x)[0];
    }

    /** Something done with arrays brought together, dimensions named as theirs. */
    static Sheaf[] together(Broadcast.Rules rules, Broadcast.Action action, Sheaf... x) {
        final List<Layout> l = new ArrayList<>();
        final boolean[] one = new boolean[x.length];
        for (int i = 0; i < x.length; i++) {
            l.add(x[i].layout);
            one[i] = x[i].single;
        }
        final Broadcast.Answer a = Broadcast.run(l, one, rules, action);
        final List<String> names = Names.together(x);
        final Map<String, Object> notes = notes(x);
        final Sheaf[] out = new Sheaf[a.layouts().length];
        for (int i = 0; i < out.length; i++) {
            out[i] = new Sheaf(a.layouts()[i], a.single(), names, notes);
        }
        return out;
    }

    public Sheaf plus(Object o) {
        return each(Op.ADD, this, of(o));
    }

    public Sheaf minus(Object o) {
        return each(Op.SUBTRACT, this, of(o));
    }

    public Sheaf times(Object o) {
        return each(Op.MULTIPLY, this, of(o));
    }

    public Sheaf over(Object o) {
        return each(Op.DIVIDE, this, of(o));
    }

    public Sheaf power(Object o) {
        return each(Op.POWER, this, of(o));
    }

    public Sheaf negative() {
        return each(Op.NEGATIVE, this);
    }

    public Sheaf eq(Object o) {
        return each(Op.EQUAL, this, of(o));
    }

    public Sheaf ne(Object o) {
        return each(Op.NOT_EQUAL, this, of(o));
    }

    public Sheaf lt(Object o) {
        return each(Op.LESS, this, of(o));
    }

    public Sheaf le(Object o) {
        return each(Op.LESS_EQUAL, this, of(o));
    }

    public Sheaf gt(Object o) {
        return each(Op.GREATER, this, of(o));
    }

    public Sheaf ge(Object o) {
        return each(Op.GREATER_EQUAL, this, of(o));
    }

    public Sheaf and(Object o) {
        return each(Op.LOGICAL_AND, this, of(o));
    }

    public Sheaf or(Object o) {
        return each(Op.LOGICAL_OR, this, of(o));
    }

    public Sheaf not() {
        return each(Op.LOGICAL_NOT, this);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Everything else, by name
    // ------------------------------------------------------------------------------------------------------------------

    /** Any function there is ({@link Catalog}), this array first: {@code x.call("pad_none", 3, "axis=1")}. */
    public Object call(String function, Object... args) {
        final List<Object> all = new ArrayList<>();
        final Map<String, Object> named = new LinkedHashMap<>();
        all.add(this);
        for (Object a : args) {
            if (a instanceof String s && s.matches("[a-z_]+=.*")) {
                final int e = s.indexOf('=');
                named.put(s.substring(0, e), new Lang(new LinkedHashMap<>()).run(s.substring(e + 1)));
            } else {
                all.add(a);
            }
        }
        return Catalog.call(function, all, named);
    }

    private Sheaf along(String function, int axis) {
        return (Sheaf) Catalog.call(function, List.of(this), Map.of("axis", (long) axis));
    }

    /** Over everything: one element. */
    public Sheaf sum() {
        return (Sheaf) call("sum");
    }

    /** Along a dimension, 0 being that of the array and -1 the innermost one. */
    public Sheaf sum(int axis) {
        return along("sum", axis);
    }

    public Sheaf count(int axis) {
        return along("count", axis);
    }

    public Sheaf max(int axis) {
        return along("max", axis);
    }

    public Sheaf min(int axis) {
        return along("min", axis);
    }

    public Sheaf any(int axis) {
        return along("any", axis);
    }

    public Sheaf all(int axis) {
        return along("all", axis);
    }

    public Sheaf argmax(int axis) {
        return along("argmax", axis);
    }

    public Sheaf argmin(int axis) {
        return along("argmin", axis);
    }

    public Sheaf mean(int axis) {
        return along("mean", axis);
    }

    public Sheaf std(int axis) {
        return along("std", axis);
    }

    /** How many elements each list has. */
    public Sheaf num(int axis) {
        return along("num", axis);
    }

    public Sheaf flatten(int axis) {
        return along("flatten", axis);
    }

    public Sheaf sort(int axis) {
        return along("sort", axis);
    }

    /** Made of a type exactly; an error says where it does not go. */
    public Sheaf as(Type type) {
        return with(Shapes.enforce(layout, type), single, axes);
    }

    /** With one more field, or another in place of one. */
    public Sheaf withField(String name, Object value) {
        return (Sheaf) call("with_field", value, name);
    }

    /** Computes and reads all it is made of, and keeps it so. */
    public Sheaf force() {
        layout.force();
        return this;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Names of dimensions, notes
    // ------------------------------------------------------------------------------------------------------------------

    /** The same axes and notes over something else. */
    Sheaf with(Layout other, boolean one, List<String> names) {
        return new Sheaf(other, one, names, notes);
    }

    List<String> axes() {
        return axes;
    }

    static Sheaf named(Sheaf x, List<String> names) {
        return new Sheaf(x.layout, x.single, names, x.notes);
    }

    /** What is said of the array as a whole; a note whose name starts with @ is not written to files. */
    public Map<String, Object> notes() {
        return notes;
    }

    /** With the notes of others where it has none itself. */
    Sheaf noting(Map<String, Object> more) {
        if (more.isEmpty() || more.equals(notes)) {
            return this;
        }
        final Map<String, Object> all = new LinkedHashMap<>(more);
        all.putAll(notes);
        return new Sheaf(layout, single, axes, Collections.unmodifiableMap(all));
    }

    static Map<String, Object> notes(Sheaf... x) {
        Map<String, Object> all = Map.of();
        for (Sheaf s : x) {
            if (!s.notes.isEmpty() && !s.notes.equals(all)) {
                final Map<String, Object> m = new LinkedHashMap<>(s.notes);
                m.putAll(all);
                all = Collections.unmodifiableMap(m);
            }
        }
        return all;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What a computation reads
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * The columns of a file a computation would read, found by trying it on an array of the same type with no element: nothing
     * is read. Where only the lists of a column count, one column in them is named. What is asked of the values themselves
     * (their number, a loop over them) sees none.
     */
    public List<String> needs(Function<Sheaf, ?> work) {
        return Probe.needs(this, work);
    }

    /** One of its kind, an element or an array, with its names of dimensions and notes. */
    Sheaf like(Layout x) {
        return with(x, single, axes);
    }

    /** Runs a computation and says which columns of files it read, and their bytes. */
    public static <T> Probe.Watched<T> watch(Supplier<T> work) {
        return Probe.watch(work);
    }

    /**
     * Goes over a long array by pieces of so many elements and puts the answers together: what a piece needs is read,
     * computed and forgotten before the next one.
     */
    public <T> T scan(int step, Function<Sheaf, T> work, java.util.function.BinaryOperator<T> merge) {
        T all = null;
        for (int at = 0; at < layout.length || at == 0; at += step) {
            final T part = work.apply(with(layout.slice(at, Math.min(layout.length, at + step)), false, axes));
            all = all == null ? part : merge.apply(all, part);
            if (layout.length - at <= step) {
                break;
            }
        }
        return all;
    }
}
