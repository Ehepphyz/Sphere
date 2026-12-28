package com.sphere.core.sheaf;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.WildcardType;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.RandomAccess;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.stream.Stream;

/**
 * An array as Java likes it: a list whose elements are seen through an interface. Its methods have the names of the fields.
 *
 * <pre>{@code
 * interface Muon {
 *     float pt();
 *     float eta();
 *     default boolean good() { return pt() > 20 && Math.abs(eta()) < 2.4; }
 * }
 * interface Event {
 *     long run();
 *     List<Muon> muon();
 * }
 * for (Event e : Sheaf.open("events.parquet").as(Event.class)) {
 *     for (Muon m : e.muon()) {
 *         if (m.good()) { h.fill(m.pt()); }
 *     }
 * }
 * }</pre>
 *
 * <p>No object is filled. An element is where it is in the columns, and a class made for the interface, with one method for each
 * of its methods, goes to the number itself: most of the time the machine sees through it and nothing is left but the arrays. Only
 * the columns that the interface names are read. What a kind of record finds from others, as {@code mass()} of a vector, has a
 * method like the rest.
 *
 * <p>A record class of Java is filled instead, one for each element. A method may give any number, a text, a list, an array, an
 * optional value, another view, an enum, or, for elements of several types, a sealed interface whose cases have their names.
 */
public final class Views {

    /** The field a method or a component stands for, when its name is not one Java takes. */
    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.METHOD, ElementType.RECORD_COMPONENT})
    public @interface Field {
        String value();
    }

    /** Gives elements by their places. */
    public abstract static class Each {
        Each() {
        }

        public abstract Object get(int i);

        Rows rows(int lo, int n) {
            return new Rows(this, lo, n);
        }

        /** The same as a list of what the elements are seen as, each looked at when it is given. */
        <T> List<T> rows(Class<T> view, int lo, int n) {
            return new Looked<>(rows(lo, n), view);
        }
    }

    /** What every view is too: something seen at a place of a table. */
    public interface Seen {
        Table table$();

        int place$();
    }

    /** How elements of a table are made, one or a list of them: for a view, code that the classes that use it hold as constants. */
    private record Maker(Class<?> of, MethodHandle one, MethodHandle rows, Listing listing) {
    }

    /** Makes lists of one kind of view: the class made here for the kind says what its lists hold. */
    interface Listing {
        <T> List<T> of(Class<T> view, Table t, int lo, int n);
    }

    /** The columns a view looks at, those of a kind together. The classes made here read them; nobody writes to them. */
    public static final class Table extends Each {
        public final double[][] d;
        public final float[][] f;
        public final long[][] l;
        public final int[][] i;
        public final short[][] s;
        public final byte[][] b;
        /** Where the values are of fields that may be missing. */
        public final int[][] at;
        /** The lists of the fields that have lists of records. */
        public final Spans[] p;
        public final Each[] o;
        private final Maker maker;
        private final Layout.Fields from;

        private Table(Maker maker, Layout.Fields from, Slots slots) {
            this.maker = maker;
            this.from = from;
            this.d = slots.all('d', double[][]::new);
            this.f = slots.all('f', float[][]::new);
            this.l = slots.all('l', long[][]::new);
            this.i = slots.all('i', int[][]::new);
            this.s = slots.all('s', short[][]::new);
            this.b = slots.all('b', byte[][]::new);
            this.at = slots.all('a', int[][]::new);
            this.p = slots.all('p', Spans[]::new);
            this.o = slots.all('o', Each[]::new);
        }

        @Override
        public Object get(int i) {
            try {
                return (Object) maker.one.invokeExact(this, i);
            } catch (Throwable e) {
                throw thrown(e);
            }
        }

        @Override
        Rows rows(int lo, int n) {
            try {
                return (Rows) (List<?>) maker.rows.invokeExact(this, lo, n);
            } catch (Throwable e) {
                throw thrown(e);
            }
        }

        /** Its elements are all of the class it was made for, so that is looked at once. */
        @Override
        <T> List<T> rows(Class<T> view, int lo, int n) {
            if (!view.isAssignableFrom(maker.of)) {
                throw new ClassCastException(maker.of.getName() + " is no " + view.getName());
            }
            return maker.listing.of(view, this, lo, n);
        }

        private static RuntimeException thrown(Throwable e) {
            if (e instanceof Error x) {
                throw x;
            }
            return e instanceof RuntimeException r ? r : new IllegalStateException(e);
        }
    }

    /** What the columns of a table are, before there is one. */
    private static final class Slots {
        private final Map<Character, List<Object>> all = new HashMap<>();

        int add(char kind, Object array) {
            final List<Object> l = all.computeIfAbsent(kind, k -> new ArrayList<>());
            l.add(array);
            return l.size() - 1;
        }

        <T> T[] all(char kind, IntFunction<T[]> of) {
            return all.getOrDefault(kind, List.of()).toArray(of);
        }
    }

    /** Elements one after another, as a list. For each kind of view there is a class of these made here, that goes over them itself. */
    public static class Rows extends AbstractList<Object> implements RandomAccess {
        protected final Each each;
        protected final int lo;
        protected final int n;

        protected Rows(Each each, int lo, int n) {
            this.each = each;
            this.lo = lo;
            this.n = n;
        }

        @Override
        public Object get(int i) {
            return each.get(lo + Objects.checkIndex(i, n));
        }

        @Override
        public int size() {
            return n;
        }

        @Override
        public Iterator<Object> iterator() {
            return new Iterator<>() {
                private int i = lo;

                @Override
                public boolean hasNext() {
                    return i < lo + n;
                }

                @Override
                public Object next() {
                    if (i >= lo + n) {
                        throw new NoSuchElementException();
                    }
                    return each.get(i++);
                }
            };
        }

        @Override
        public void forEach(Consumer<? super Object> action) {
            for (int i = lo; i < lo + n; i++) {
                action.accept(each.get(i));
            }
        }

        @Override
        public Rows subList(int from, int to) {
            Objects.checkFromToIndex(from, to, n);
            return each.rows(lo + from, to - from);
        }
    }

    /** Elements that no class made here goes over: numbers, texts, arrays, or views of several kinds. */
    private static final class Looked<T> extends AbstractList<T> implements RandomAccess {
        private final Rows rows;
        private final Class<T> view;

        Looked(Rows rows, Class<T> view) {
            this.rows = rows;
            this.view = view;
        }

        @Override
        public T get(int i) {
            return view.cast(rows.get(i));
        }

        @Override
        public int size() {
            return rows.size();
        }

        @Override
        public Iterator<T> iterator() {
            final Iterator<Object> all = rows.iterator();
            return new Iterator<>() {
                @Override
                public boolean hasNext() {
                    return all.hasNext();
                }

                @Override
                public T next() {
                    return view.cast(all.next());
                }
            };
        }

        @Override
        public void forEach(Consumer<? super T> action) {
            rows.forEach(e -> action.accept(view.cast(e)));
        }

        @Override
        public List<T> subList(int from, int to) {
            return new Looked<>(rows.subList(from, to), view);
        }
    }

    /** Goes over elements; the classes made here say what comes next. */
    public abstract static class Walk implements Iterator<Object> {
        protected final Table t;
        protected int i;
        private final int end;

        protected Walk(Table t, int lo, int end) {
            this.t = t;
            this.i = lo;
            this.end = end;
        }

        @Override
        public final boolean hasNext() {
            return i < end;
        }

        /** The next place. */
        protected final int step() {
            if (i >= end) {
                throw new NoSuchElementException();
            }
            return i++;
        }
    }

    private Views() {
    }

    /** The elements of an array through an interface or as records, numbers, texts, arrays. */
    static <T> List<T> over(Layout x, Class<T> view) {
        return each(view, x, "an element").rows(view, 0, x.length);
    }

    /** The array of elements that are all seen in one array, as those a stream left; null when they are not. */
    static Layout back(Iterable<?> all) {
        Table t = null;
        final Grow.Ints at = new Grow.Ints();
        for (Object o : all) {
            if (!(o instanceof Seen m) || t != null && m.table$() != t) {
                return null;
            }
            t = m.table$();
            at.add(m.place$());
        }
        return t == null ? null : t.from.take(Index.of(at.array()));
    }

    /** The element a view is of, in an array that has it alone; null for anything else. */
    static Layout element(Object o) {
        return o instanceof Seen m ? m.table$().from.slice(m.place$(), m.place$() + 1) : null;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What gives elements of a type
    // ------------------------------------------------------------------------------------------------------------------

    private static Each of(IntFunction<Object> f) {
        return new Each() {
            @Override
            public Object get(int i) {
                return f.apply(i);
            }
        };
    }

    private static IllegalArgumentException wrong(String path, Layout x, java.lang.reflect.Type want, String more) {
        final String t = x.type().text();
        return new IllegalArgumentException(path + " is " + (t.length() > 200 ? t.substring(0, 200) + "..." : t) + ", which is no " + want.getTypeName().replaceAll("[\\w.]+[.$](\\w+)", "$1") + more);
    }

    private static Class<?> raw(java.lang.reflect.Type t) {
        return switch (t) {
            case Class<?> c -> c;
            case ParameterizedType p -> (Class<?>) p.getRawType();
            case WildcardType w -> raw(w.getUpperBounds()[0]);
            default -> Object.class;
        };
    }

    private static java.lang.reflect.Type inside(java.lang.reflect.Type t) {
        return t instanceof ParameterizedType p ? p.getActualTypeArguments()[0] instanceof WildcardType w ? w.getUpperBounds()[0] : p.getActualTypeArguments()[0] : Object.class;
    }

    private static Each each(java.lang.reflect.Type want, Layout given, String path) {
        final Class<?> c = raw(want);
        final Layout x = given.now();
        if (c == Optional.class) {
            final Each e = each(inside(want), x, path);
            return of(i -> Optional.ofNullable(e.get(i)));
        }
        if (c == OptionalDouble.class || c == OptionalInt.class || c == OptionalLong.class) {
            final Each e = each(c == OptionalDouble.class ? Double.class : c == OptionalInt.class ? Integer.class : Long.class, x, path);
            return c == OptionalDouble.class ? of(i -> e.get(i) instanceof Double v ? OptionalDouble.of(v) : OptionalDouble.empty())
                : c == OptionalInt.class ? of(i -> e.get(i) instanceof Integer v ? OptionalInt.of(v) : OptionalInt.empty())
                    : of(i -> e.get(i) instanceof Long v ? OptionalLong.of(v) : OptionalLong.empty());
        }
        if (c == Object.class || c == Map.class) {
            return of(x::get);
        }
        if (x instanceof Layout.Nothing) {
            return of(i -> {
                throw new IndexOutOfBoundsException(i);
            });
        }
        if (x instanceof Layout.Options o) {
            final Each e = each(want, o.content, path);
            return of(i -> {
                final int j = o.index.at(i);
                return j < 0 ? null : e.get(j);
            });
        }
        if (x instanceof Layout.Coded k) {
            // each entry once
            final Each e = each(want, k.dictionary, path);
            final Object[] all = new Object[k.dictionary.length];
            for (int i = 0; i < all.length; i++) {
                all[i] = e.get(i);
            }
            return of(i -> all[k.codes.at(i)]);
        }
        if (x instanceof Layout.Variants v) {
            final Each[] e = new Each[v.contents.size()];
            for (int k = 0; k < e.length; k++) {
                e[k] = each(want, v.contents.get(k), path);
            }
            return of(i -> e[v.tags[i]].get(v.index.at(i)));
        }
        if (c.isArray()) {
            return array(c, x, want, path);
        }
        if (c.isAssignableFrom(Rows.class) && c != Rows.class) {
            if (!(x instanceof Layout.Lists l)) {
                throw wrong(path, x, want, "");
            }
            final Each e = each(inside(want), l.content, "an element of " + path);
            return of(i -> e.rows(l.spans.lo(i), l.spans.length(i)));
        }
        if (c == Stream.class) {
            final Each e = each(new Listed(inside(want)), x, path);
            return of(i -> ((List<?>) e.get(i)).stream());
        }
        if (x instanceof Layout.Text t) {
            if (c.isAssignableFrom(String.class)) {
                return of(t::string);
            }
            if (c.isEnum()) {
                final Map<String, Object> all = new HashMap<>();
                for (Object e : c.getEnumConstants()) {
                    all.put(((Enum<?>) e).name(), e);
                }
                return of(i -> {
                    final Object e = all.get(t.string(i));
                    if (e == null) {
                        throw new IllegalArgumentException(path + " " + i + " is " + Json.text(t.string(i)) + ": " + c.getSimpleName() + " has " + String.join(", ", new java.util.TreeSet<>(all.keySet())));
                    }
                    return e;
                });
            }
            throw wrong(path, x, want, "");
        }
        if (x instanceof Layout.Numbers a) {
            return number(c, a.column, x, want, path);
        }
        if (x instanceof Layout.Fields f) {
            if (c.isRecord()) {
                return table(c, f, path);
            }
            if (c.isSealed()) {
                return each(kind(c, f, path), f, path);
            }
            if (c.isInterface()) {
                return table(c, f, path);
            }
        }
        throw wrong(path, x, want, c.isInterface() || c.isRecord() || c.isPrimitive() ? "" : " (views are interfaces and records)");
    }

    /** {@code List<T>} for a T known only here. */
    private record Listed(java.lang.reflect.Type of) implements ParameterizedType {
        @Override
        public java.lang.reflect.Type[] getActualTypeArguments() {
            return new java.lang.reflect.Type[] {of};
        }

        @Override
        public java.lang.reflect.Type getRawType() {
            return List.class;
        }

        @Override
        public java.lang.reflect.Type getOwnerType() {
            return null;
        }
    }

    /** The case of a sealed interface that has the name of a kind of record, or else the only one whose names it has. */
    private static Class<?> kind(Class<?> c, Layout.Fields f, String path) {
        final List<Class<?>> all = new ArrayList<>();
        cases(c, all);
        final String name = f.meta.record();
        for (Class<?> k : all) {
            if (k.getSimpleName().equals(name)) {
                return k;
            }
        }
        final List<Class<?>> fit = all.stream().filter(k -> parts(k).stream().allMatch(p -> found(f, p) != null)).sorted(Comparator.comparing((Class<?> k) -> -parts(k).size())).toList();
        if (name != null || fit.isEmpty() || fit.size() > 1 && parts(fit.get(0)).size() == parts(fit.get(1)).size()) {
            throw new IllegalArgumentException(path + ": which case of " + c.getSimpleName() + " a " + f.type().text() + " is cannot be told: its cases are "
                + String.join(", ", all.stream().map(Class::getSimpleName).toList()) + " (with_name gives records a name)");
        }
        return fit.get(0);
    }

    private static void cases(Class<?> c, List<Class<?>> out) {
        for (Class<?> k : c.getPermittedSubclasses()) {
            if (k.isSealed()) {
                cases(k, out);
            } else {
                out.add(k);
            }
        }
    }

    /** Lists as arrays of Java: copies. */
    private static Each array(Class<?> c, Layout x, java.lang.reflect.Type want, String path) {
        final Class<?> of = c.getComponentType();
        if (of == byte.class && x instanceof Layout.Text t) {
            return of(t::bytes);
        }
        if (!(x instanceof Layout.Lists l)) {
            throw wrong(path, x, want, "");
        }
        final Spans s = l.spans;
        if (of.isPrimitive() && l.content.now() instanceof Layout.Numbers a) {
            whole(of, a.column.type, path);
            final Column k = a.column;
            if (of == double.class) {
                final double[] v = k.doubles();
                return of(i -> Arrays.copyOfRange(v, s.lo(i), s.hi(i)));
            }
            if (of == float.class) {
                final float[] v = (float[]) k.cast(DType.FLOAT32).cells();
                return of(i -> Arrays.copyOfRange(v, s.lo(i), s.hi(i)));
            }
            if (of == long.class) {
                final long[] v = k.longs();
                return of(i -> Arrays.copyOfRange(v, s.lo(i), s.hi(i)));
            }
            if (of == int.class) {
                final int[] v = k.ints();
                return of(i -> Arrays.copyOfRange(v, s.lo(i), s.hi(i)));
            }
        }
        final Each e = each(of.isPrimitive() ? MethodType.methodType(of).wrap().returnType() : of, l.content, "an element of " + path);
        return of(i -> {
            final int lo = s.lo(i);
            final Object out = java.lang.reflect.Array.newInstance(of, s.length(i));
            for (int j = 0; j < s.length(i); j++) {
                java.lang.reflect.Array.set(out, j, e.get(lo + j));
            }
            return out;
        });
    }

    private static void whole(Class<?> want, DType is, String path) {
        final boolean ok = want == boolean.class || want == Boolean.class ? is.isBool()
            : want == double.class || want == float.class || want == Double.class || want == Float.class ? is.isFloat() || is.isInteger() || is.isBool() : !is.isFloat() && !is.isComplex();
        if (!ok) {
            throw new IllegalArgumentException(path + " is " + is.name() + ", which is no " + want.getSimpleName()
                + (is.isFloat() ? ": round it first, or take double" : is.isComplex() ? ": take " + Complex.class.getSimpleName() : ""));
        }
    }

    private static Each number(Class<?> c, Column a, Layout x, java.lang.reflect.Type want, String path) {
        final Column k = a.force();
        final DType t = k.type;
        if (c == Number.class || c == Comparable.class) {
            return of(k::get);
        }
        if (c == Double.class || c == Float.class || c == Long.class || c == Integer.class || c == Short.class || c == Byte.class || c == Boolean.class) {
            whole(c, t, path);
            final boolean unsigned = t.kind == DType.Kind.UINT64;
            if (c == Double.class) {
                return t.isFloat() ? of(k::real) : of(i -> unsigned ? unsigned(k.whole(i)) : (double) k.whole(i));
            }
            if (c == Float.class) {
                return t.isFloat() ? of(i -> (float) k.real(i)) : of(i -> unsigned ? (float) unsigned(k.whole(i)) : (float) k.whole(i));
            }
            return c == Boolean.class ? of(k::truth) : c == Long.class ? of(k::whole) : c == Integer.class ? of(i -> Math.toIntExact(k.whole(i)))
                : c == Short.class ? of(i -> small(k.whole(i))) : of(i -> tiny(k.whole(i)));
        }
        if (c == Complex.class && (t.isComplex() || t.isFloat())) {
            return of(i -> new Complex(k.real(i), t.isComplex() ? k.imaginary(i) : 0));
        }
        if (t.isTime()) {
            final boolean date = t.name().startsWith("datetime");
            final IntFunction<Moment> m = i -> new Moment(k.whole(i), t);
            if (c == Moment.class) {
                return of(m::apply);
            }
            if (c == Duration.class && !date) {
                return of(i -> m.apply(i).isNone() ? null : m.apply(i).duration());
            }
            if (date && (c == Instant.class || c == LocalDateTime.class || c == LocalDate.class)) {
                return of(i -> {
                    final Moment v = m.apply(i);
                    return v.isNone() ? null : c == Instant.class ? v.instant() : c == LocalDate.class ? LocalDate.ofInstant(v.instant(), ZoneOffset.UTC)
                        : LocalDateTime.ofInstant(v.instant(), ZoneOffset.UTC);
                });
            }
        }
        throw wrong(path, x, want, "");
    }

    // For the classes made here

    public static double unsigned(long v) {
        return v >= 0 ? v : ((v >>> 1 | v & 1) * 2.0);
    }

    public static short small(long v) {
        if (v != (short) v) {
            throw new ArithmeticException(v + " has no room in short");
        }
        return (short) v;
    }

    public static byte tiny(long v) {
        if (v != (byte) v) {
            throw new ArithmeticException(v + " has no room in byte");
        }
        return (byte) v;
    }

    public static RuntimeException missing(String name, int i) {
        return new NoSuchElementException("'" + name + "' is missing in element " + i + ": a method that returns Optional or an object says so");
    }

    /** An element as JSON. */
    public static String text(Table t, int i) {
        return JsonIO.text(t.from.slice(i, i + 1), true, JsonIO.Style.PLAIN);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Records
    // ------------------------------------------------------------------------------------------------------------------

    /** A method without arguments, or a component of a record: what it is called and what it gives. */
    private record Part(String name, String field, java.lang.reflect.Type type) {
        Class<?> raw() {
            return Views.raw(type);
        }
    }

    private static List<Part> parts(Class<?> c) {
        final List<Part> all = new ArrayList<>();
        if (c.isRecord()) {
            for (RecordComponent p : c.getRecordComponents()) {
                final Field f = p.getAnnotation(Field.class);
                all.add(new Part(p.getName(), f == null ? null : f.value(), p.getGenericType()));
            }
            return all;
        }
        final Map<String, Part> named = new LinkedHashMap<>();
        for (Method m : c.getMethods()) {
            if (!Modifier.isAbstract(m.getModifiers()) || m.getParameterCount() == 1 && m.getName().equals("equals") || m.getParameterCount() == 0 && (m.getName().equals("toString") || m.getName().equals("hashCode"))) {
                continue;
            }
            if (m.getParameterCount() > 0 || m.getReturnType() == void.class) {
                throw new IllegalArgumentException(c.getSimpleName() + "." + m.getName() + ": the methods of a view give a field, and take nothing (give it a body with 'default' if it is not one)");
            }
            final Field f = m.getAnnotation(Field.class);
            final Part before = named.get(m.getName());
            if (before == null || before.raw().isAssignableFrom(m.getReturnType())) {
                named.put(m.getName(), new Part(m.getName(), f == null ? null : f.value(), m.getGenericReturnType()));
            }
        }
        all.addAll(named.values());
        all.sort(Comparator.comparing(Part::name));
        return all;
    }

    /** The field for a method: of the same name, or as {@code hit_count} for {@code hitCount()}, or {@code pt} for {@code getPt()}. */
    private static Layout found(Layout.Fields f, Part p) {
        if (p.field != null) {
            return Slicer.find(f, p.field);
        }
        final String name = p.name;
        final String plain = name.replaceFirst("^(get|is)(?=[A-Z])", "");
        for (String s : List.of(name, snake(name), Character.toLowerCase(plain.charAt(0)) + plain.substring(1), snake(plain), plain)) {
            final Layout x = Slicer.find(f, s);
            if (x != null) {
                return x;
            }
        }
        return null;
    }

    private static String snake(String s) {
        return s.replaceAll("(?<=[a-z0-9])(?=[A-Z])", "_").toLowerCase(java.util.Locale.ROOT);
    }

    /** What a method does: which array it looks into, what it makes of the number, and what makes the records it gives. */
    private record Access(String name, Class<?> gives, char kind, int slot, int at, DType.Kind type, MethodHandle made) {
    }

    private static boolean isView(Class<?> c) {
        return c.isRecord() || c.isInterface() && !c.isSealed() && !c.isAssignableFrom(Rows.class) && c != Map.class && c != Stream.class && c != Comparable.class;
    }

    private static Table table(Class<?> c, Layout.Fields x, String path) {
        final Slots slots = new Slots();
        final List<Access> all = new ArrayList<>();
        for (Part p : parts(c)) {
            final Layout found = found(x, p);
            final String where = c.getSimpleName() + "." + p.name;
            if (found == null) {
                // says which there are
                Slicer.field(x, p.field == null ? p.name : p.field);
                throw new IllegalStateException(where);
            }
            final Class<?> gives = p.raw();
            if (gives == char.class) {
                throw new IllegalArgumentException(where + ": no field is a char");
            }
            if (!gives.isPrimitive()) {
                final Access direct = direct(p, found, where, slots);
                all.add(direct != null ? direct : new Access(p.name, gives, 'o', slots.add('o', each(p.type, found, where)), -1, null, null));
                continue;
            }
            Layout y = found.now();
            int at = -1;
            if (y instanceof Layout.Options o) {
                at = slots.add('a', o.index.array());
                y = o.content.now();
            }
            if (y instanceof Layout.Nothing) {
                y = new Layout.Numbers(Column.fill(DType.BOOL, 0, 0));
            }
            if (!(y instanceof Layout.Numbers a)) {
                throw wrong(where, found, gives, "");
            }
            whole(gives, a.column.type, where);
            final Column k = a.column.force();
            final Object cells = k.cells();
            final char kind = switch (cells) {
                case double[] _ -> 'd';
                case float[] _ -> 'f';
                case long[] _ -> 'l';
                case int[] _ -> 'i';
                case short[] _ -> 's';
                default -> 'b';
            };
            all.add(new Access(p.name, gives, kind, slots.add(kind, cells), at, k.type.kind, null));
        }
        return new Table(maker(c, all), x, slots);
    }

    /** Records in records, and lists of records: the class made for one knows the class made for the other. Null for anything else. */
    private static Access direct(Part p, Layout found, String where, Slots slots) {
        Layout y = found.now();
        final Layout.Options o = y instanceof Layout.Options k ? k : null;
        y = o == null ? y : o.content.now();
        final Class<?> gives = p.raw();
        if (y instanceof Layout.Fields f && isView(gives)) {
            final Table t = table(gives, f, where);
            return new Access(p.name, gives, 'r', slots.add('o', t), o == null ? -1 : slots.add('a', o.index.array()), null, t.maker.one);
        }
        if (y instanceof Layout.Lists l && l.content.now() instanceof Layout.Fields f && gives.isAssignableFrom(Rows.class) && gives != Object.class && isView(Views.raw(inside(p.type)))) {
            final Table t = table(Views.raw(inside(p.type)), f, "an element of " + where);
            final int slot = slots.add('o', t);
            while (slots.add('p', l.spans) < slot) {
                // the lists have the number of the table
            }
            return new Access(p.name, gives, 'p', slot, o == null ? -1 : slots.add('a', o.index.array()), null, t.maker.rows);
        }
        return null;
    }

    /** The makers there are, by what they look at; they go with their class. */
    private static final Map<Class<?>, Map<List<Access>, Maker>> MADE = Collections.synchronizedMap(new WeakHashMap<>());

    private static Maker maker(Class<?> c, List<Access> all) {
        // an annotated method with another name is the same code: the names of methods are those of the interface
        return MADE.computeIfAbsent(c, k -> Collections.synchronizedMap(new HashMap<>())).computeIfAbsent(all, k -> {
            try {
                final MethodHandles.Lookup here = MethodHandles.lookup();
                final List<MethodHandle> others = new ArrayList<>(all.stream().map(Access::made).filter(Objects::nonNull).toList());
                final byte[] b = c.isRecord() ? filler(c, all, others) : viewer(c, all, others);
                final MethodHandles.Lookup made = MethodHandles.privateLookupIn(c, here).defineHiddenClassWithClassData(b, others, true, MethodHandles.Lookup.ClassOption.NESTMATE);
                final MethodHandle one = made.findStatic(made.lookupClass(), "make", ONE);
                final MethodHandles.Lookup walk = here.defineHiddenClassWithClassData(walk(), List.of(one), true);
                final MethodHandle walks = walk.findConstructor(walk.lookupClass(), MethodType.methodType(void.class, Table.class, int.class, int.class))
                    .asType(MethodType.methodType(Iterator.class, Table.class, int.class, int.class));
                final MethodHandles.Lookup rows = here.defineHiddenClassWithClassData(rows(), List.of(one, walks), true);
                final MethodHandle many = rows.findConstructor(rows.lookupClass(), MethodType.methodType(void.class, Table.class, int.class, int.class))
                    .asType(MethodType.methodType(List.class, Table.class, int.class, int.class));
                final Class<? extends Listing> listing = here.defineHiddenClassWithClassData(listing(), List.of(many), true).lookupClass().asSubclass(Listing.class);
                return new Maker(c, one, many, listing.getDeclaredConstructor().newInstance());
            } catch (IllegalAccessException e) {
                throw new IllegalArgumentException(c.getName() + " cannot be seen from here: is its module open?", e);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(c.getName(), e);
            }
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The classes made
    // ------------------------------------------------------------------------------------------------------------------

    private static final ClassDesc VIEWS = Views.class.describeConstable().orElseThrow();
    private static final ClassDesc TABLE = Table.class.describeConstable().orElseThrow();
    private static final ClassDesc EACH = Each.class.describeConstable().orElseThrow();
    private static final ClassDesc SEEN = Seen.class.describeConstable().orElseThrow();
    private static final ClassDesc ROWS = Rows.class.describeConstable().orElseThrow();
    private static final ClassDesc WALK = Walk.class.describeConstable().orElseThrow();
    private static final ClassDesc SPANS = Spans.class.describeConstable().orElseThrow();
    private static final ClassDesc ITERATOR = Iterator.class.describeConstable().orElseThrow();
    private static final ClassDesc LISTING = Listing.class.describeConstable().orElseThrow();
    private static final MethodType ONE = MethodType.methodType(Object.class, Table.class, int.class);
    private static final MethodTypeDesc MAKE = MethodTypeDesc.of(ConstantDescs.CD_Object, TABLE, ConstantDescs.CD_int);
    private static final MethodTypeDesc MANY = MethodTypeDesc.of(ConstantDescs.CD_void, TABLE, ConstantDescs.CD_int, ConstantDescs.CD_int);
    private static final MethodTypeDesc LIST = MethodTypeDesc.of(ConstantDescs.CD_List, TABLE, ConstantDescs.CD_int, ConstantDescs.CD_int);
    private static final DirectMethodHandleDesc GIVEN = ConstantDescs.ofConstantBootstrap(ConstantDescs.CD_MethodHandles, "classDataAt", ConstantDescs.CD_Object, ConstantDescs.CD_int);

    /** One of the things a class was given when it was made: to the machine a constant, so what it does is seen through. */
    private static DynamicConstantDesc<MethodHandle> given(int k) {
        return DynamicConstantDesc.ofNamed(GIVEN, ConstantDescs.DEFAULT_NAME, ConstantDescs.CD_MethodHandle, k);
    }

    /** Lists of a kind of view. */
    private static byte[] rows() {
        final ClassDesc self = ClassDesc.of(Views.class.getPackageName() + ".ViewRows");
        return ClassFile.of().build(self, w -> {
            w.withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            w.withSuperclass(ROWS);
            w.withMethodBody(ConstantDescs.INIT_NAME, MANY, 0, k -> k.aload(0).aload(1).iload(2).iload(3)
                .invokespecial(ROWS, ConstantDescs.INIT_NAME, MethodTypeDesc.of(ConstantDescs.CD_void, EACH, ConstantDescs.CD_int, ConstantDescs.CD_int)).return_());
            w.withMethodBody("get", MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_int), ClassFile.ACC_PUBLIC, k -> k.loadConstant(given(0))
                .aload(0).getfield(self, "each", EACH).checkcast(TABLE).iload(1).aload(0).getfield(self, "n", ConstantDescs.CD_int)
                .invokestatic(ClassDesc.of("java.util.Objects"), "checkIndex", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int))
                .aload(0).getfield(self, "lo", ConstantDescs.CD_int).iadd().invokevirtual(ConstantDescs.CD_MethodHandle, "invokeExact", MAKE).areturn());
            w.withMethodBody("iterator", MethodTypeDesc.of(ITERATOR), ClassFile.ACC_PUBLIC, k -> k.loadConstant(given(1))
                .aload(0).getfield(self, "each", EACH).checkcast(TABLE).aload(0).getfield(self, "lo", ConstantDescs.CD_int).dup().aload(0).getfield(self, "n", ConstantDescs.CD_int).iadd()
                .invokevirtual(ConstantDescs.CD_MethodHandle, "invokeExact", MethodTypeDesc.of(ITERATOR, TABLE, ConstantDescs.CD_int, ConstantDescs.CD_int)).areturn());
        });
    }

    private static byte[] walk() {
        final ClassDesc self = ClassDesc.of(Views.class.getPackageName() + ".ViewWalk");
        return ClassFile.of().build(self, w -> {
            w.withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            w.withSuperclass(WALK);
            w.withMethodBody(ConstantDescs.INIT_NAME, MANY, 0, k -> k.aload(0).aload(1).iload(2).iload(3).invokespecial(WALK, ConstantDescs.INIT_NAME, MANY).return_());
            w.withMethodBody("next", MethodTypeDesc.of(ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, k -> k.loadConstant(given(0))
                .aload(0).getfield(self, "t", TABLE).aload(0).invokevirtual(self, "step", MethodTypeDesc.of(ConstantDescs.CD_int))
                .invokevirtual(ConstantDescs.CD_MethodHandle, "invokeExact", MAKE).areturn());
        });
    }

    /** Makes the lists of rows(). */
    private static byte[] listing() {
        final ClassDesc self = ClassDesc.of(Views.class.getPackageName() + ".ViewListing");
        return ClassFile.of().build(self, w -> {
            w.withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            w.withInterfaceSymbols(LISTING);
            w.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, 0, k -> k.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_());
            w.withMethodBody("of", MethodTypeDesc.of(ConstantDescs.CD_List, ConstantDescs.CD_Class, TABLE, ConstantDescs.CD_int, ConstantDescs.CD_int), ClassFile.ACC_PUBLIC,
                k -> k.loadConstant(given(0)).aload(2).iload(3).iload(4).invokevirtual(ConstantDescs.CD_MethodHandle, "invokeExact", LIST).areturn());
        });
    }

    private static ClassDesc self(Class<?> c) {
        final String p = c.getPackageName();
        return ClassDesc.of(p.isEmpty() ? c.getSimpleName() + "$View" : p + "." + c.getSimpleName() + "$View");
    }

    private static byte[] viewer(Class<?> c, List<Access> all, List<MethodHandle> others) {
        final ClassDesc self = self(c);
        final ClassDesc view = c.describeConstable().orElseThrow();
        return ClassFile.of().build(self, w -> {
            w.withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            w.withInterfaceSymbols(view, SEEN);
            w.withField("t", TABLE, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL);
            w.withField("i", ConstantDescs.CD_int, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL);
            w.withMethodBody(ConstantDescs.INIT_NAME, MethodTypeDesc.of(ConstantDescs.CD_void, TABLE, ConstantDescs.CD_int), 0, k -> k
                .aload(0).aload(1).putfield(self, "t", TABLE).aload(0).iload(2).putfield(self, "i", ConstantDescs.CD_int)
                .aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_());
            w.withMethodBody("make", MAKE, ClassFile.ACC_STATIC, k -> k.new_(self).dup().aload(0).iload(1)
                .invokespecial(self, ConstantDescs.INIT_NAME, MethodTypeDesc.of(ConstantDescs.CD_void, TABLE, ConstantDescs.CD_int)).areturn());
            for (Access a : all) {
                final ClassDesc gives = a.gives.describeConstable().orElseThrow();
                w.withMethodBody(a.name, MethodTypeDesc.of(gives), ClassFile.ACC_PUBLIC, k -> {
                    k.aload(0).getfield(self, "t", TABLE).astore(1).aload(0).getfield(self, "i", ConstantDescs.CD_int).istore(2);
                    access(k, a, 1, 2, 3, others);
                    k.return_(java.lang.classfile.TypeKind.from(gives));
                });
            }
            w.withMethodBody("table$", MethodTypeDesc.of(TABLE), ClassFile.ACC_PUBLIC, k -> k.aload(0).getfield(self, "t", TABLE).areturn());
            w.withMethodBody("place$", MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC, k -> k.aload(0).getfield(self, "i", ConstantDescs.CD_int).ireturn());
            w.withMethodBody("toString", MethodTypeDesc.of(ConstantDescs.CD_String), ClassFile.ACC_PUBLIC, k -> k.aload(0).getfield(self, "t", TABLE)
                .aload(0).getfield(self, "i", ConstantDescs.CD_int).invokestatic(VIEWS, "text", MethodTypeDesc.of(ConstantDescs.CD_String, TABLE, ConstantDescs.CD_int)).areturn());
            w.withMethodBody("hashCode", MethodTypeDesc.of(ConstantDescs.CD_int), ClassFile.ACC_PUBLIC, k -> k.aload(0).getfield(self, "t", TABLE)
                .invokestatic(ClassDesc.of("java.lang.System"), "identityHashCode", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_Object))
                .bipush(31).imul().aload(0).getfield(self, "i", ConstantDescs.CD_int).iadd().ireturn());
            // the same element of the same array
            w.withMethodBody("equals", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object), ClassFile.ACC_PUBLIC, k -> {
                final Label no = k.newLabel();
                k.aload(1).instanceOf(self).ifeq(no);
                k.aload(1).checkcast(self).astore(2);
                k.aload(2).getfield(self, "t", TABLE).aload(0).getfield(self, "t", TABLE).if_acmpne(no);
                k.aload(2).getfield(self, "i", ConstantDescs.CD_int).aload(0).getfield(self, "i", ConstantDescs.CD_int).if_icmpne(no);
                k.iconst_1().ireturn().labelBinding(no).iconst_0().ireturn();
            });
        });
    }

    private static byte[] filler(Class<?> c, List<Access> all, List<MethodHandle> others) {
        final ClassDesc self = self(c);
        final ClassDesc record = c.describeConstable().orElseThrow();
        return ClassFile.of().build(self, w -> {
            w.withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            w.withMethodBody("make", MAKE, ClassFile.ACC_STATIC, k -> {
                k.new_(record).dup();
                for (Access a : all) {
                    access(k, a, 0, 1, 2, others);
                }
                k.invokespecial(record, ConstantDescs.INIT_NAME, MethodTypeDesc.of(ConstantDescs.CD_void, all.stream().map(a -> a.gives.describeConstable().orElseThrow()).toList())).areturn();
            });
        });
    }

    /** Leaves what a method gives on the stack; a table, a place, and a variable to write to. */
    private static void access(CodeBuilder k, Access a, int table, int place, int free, List<MethodHandle> others) {
        if (a.kind == 'o') {
            k.aload(table).getfield(TABLE, "o", EACH.arrayType()).loadConstant(a.slot).aaload().iload(place)
                .invokevirtual(EACH, "get", MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_int)).checkcast(a.gives.describeConstable().orElseThrow());
            return;
        }
        final Label there = k.newLabel();
        final Label done = k.newLabel();
        int at = place;
        if (a.at >= 0) {
            at = free;
            k.aload(table).getfield(TABLE, "at", ConstantDescs.CD_int.arrayType(2)).loadConstant(a.at).aaload().iload(place).iaload().istore(free);
            k.iload(free).ifge(there);
            if (a.gives == double.class) {
                k.loadConstant(Double.NaN).goto_(done);
            } else if (a.gives == float.class) {
                k.loadConstant(Float.NaN).goto_(done);
            } else if (a.made != null) {
                k.aconst_null().goto_(done);
            } else {
                k.loadConstant(a.name).iload(place).invokestatic(VIEWS, "missing", MethodTypeDesc.of(ClassDesc.of("java.lang.RuntimeException"), ConstantDescs.CD_String, ConstantDescs.CD_int)).athrow();
            }
            k.labelBinding(there);
        }
        if (a.made != null) {
            int same = 0;
            while (others.get(same) != a.made) {
                same++;
            }
            k.loadConstant(given(same)).aload(table).getfield(TABLE, "o", EACH.arrayType()).loadConstant(a.slot).aaload().checkcast(TABLE);
            if (a.kind == 'r') {
                k.iload(at).invokevirtual(ConstantDescs.CD_MethodHandle, "invokeExact", MAKE);
            } else {
                for (String s : List.of("lo", "length")) {
                    k.aload(table).getfield(TABLE, "p", SPANS.arrayType()).loadConstant(a.slot).aaload().iload(at)
                        .invokevirtual(SPANS, s, MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
                }
                k.invokevirtual(ConstantDescs.CD_MethodHandle, "invokeExact", LIST);
            }
            // both ways of coming here leave one of these
            k.labelBinding(done).checkcast(a.gives.describeConstable().orElseThrow());
            return;
        }
        final ClassDesc cell = switch (a.kind) {
            case 'd' -> ConstantDescs.CD_double;
            case 'f' -> ConstantDescs.CD_float;
            case 'l' -> ConstantDescs.CD_long;
            case 'i' -> ConstantDescs.CD_int;
            case 's' -> ConstantDescs.CD_short;
            default -> ConstantDescs.CD_byte;
        };
        k.aload(table).getfield(TABLE, String.valueOf(a.kind), cell.arrayType(2)).loadConstant(a.slot).aaload().iload(at);
        final Class<?> g = a.gives;
        // what is on the stack then: I, J, F or D
        final char on = switch (a.type) {
            case BOOL, INT8 -> {
                k.baload();
                yield 'I';
            }
            case UINT8 -> {
                k.baload().sipush(255).iand();
                yield 'I';
            }
            case INT16 -> {
                k.saload();
                yield 'I';
            }
            case UINT16 -> {
                k.saload().loadConstant(0xffff).iand();
                yield 'I';
            }
            case FLOAT16 -> {
                k.saload().invokestatic(ConstantDescs.CD_Float, "float16ToFloat", MethodTypeDesc.of(ConstantDescs.CD_float, ConstantDescs.CD_short));
                yield 'F';
            }
            case INT32 -> {
                k.iaload();
                yield 'I';
            }
            case UINT32 -> {
                k.iaload().i2l().loadConstant(0xffffffffL).land();
                yield 'J';
            }
            case FLOAT32 -> {
                k.faload();
                yield 'F';
            }
            case FLOAT64 -> {
                k.daload();
                yield 'D';
            }
            default -> {
                k.laload();
                yield 'J';
            }
        };
        if (g == double.class || g == float.class) {
            if (a.type == DType.Kind.UINT64) {
                k.invokestatic(VIEWS, "unsigned", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_long));
                if (g == float.class) {
                    k.d2f();
                }
            } else if (g == double.class) {
                switch (on) {
                    case 'I' -> k.i2d();
                    case 'J' -> k.l2d();
                    case 'F' -> k.f2d();
                    default -> {
                    }
                }
            } else {
                switch (on) {
                    case 'I' -> k.i2f();
                    case 'J' -> k.l2f();
                    case 'D' -> k.d2f();
                    default -> {
                    }
                }
            }
        } else if (g == long.class) {
            if (on == 'I') {
                k.i2l();
            }
        } else if (g == int.class) {
            if (on == 'J') {
                k.invokestatic(ClassDesc.of("java.lang.Math"), "toIntExact", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long));
            }
        } else if (g == short.class && a.type != DType.Kind.INT16 && a.type != DType.Kind.INT8 && a.type != DType.Kind.UINT8 || g == byte.class && a.type != DType.Kind.INT8) {
            if (on == 'I') {
                k.i2l();
            }
            k.invokestatic(VIEWS, g == short.class ? "small" : "tiny", MethodTypeDesc.of(g.describeConstable().orElseThrow(), ConstantDescs.CD_long));
        }
        k.labelBinding(done);
    }
}
