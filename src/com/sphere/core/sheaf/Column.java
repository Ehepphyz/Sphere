package com.sphere.core.sheaf;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

/**
 * A sequence of numbers of one type: an array, or what will give one.
 *
 * <p>An operation on columns computes nothing. It says what its answer is made of, and the numbers are computed when
 * something reads them, all the operations of an expression in one pass over its operands ({@link Plan}): the intermediate
 * columns of {@code sqrt(px*px + py*py)} never exist, and what no one reads is never computed, nor read from its file.
 *
 * <p>Whether a column read by several expressions is computed again for each or once and kept is decided as one decides
 * between renting and buying: it is computed on the fly until the work spent on it reaches what keeping it would have cost,
 * then it is kept. The work done is so at most about twice the least possible, whatever is asked next.
 */
public final class Column {

    /** What a column that is not an array yet is made of. */
    sealed interface Node {
        /** Read from somewhere (a file, a tree) when it is first needed, which is told or is by what reads it. */
        record Load(String name, Supplier<Object> source, boolean told) implements Node {
        }

        /** One number everywhere. */
        record Fill(long whole, double re, double im) implements Node {
        }

        /** start, start + step, start + 2 step... */
        record Steps(long start, long step) implements Node {
        }

        /** An operation on columns of the same length, made of the type it computes in first. */
        record Apply(Op op, DType in, Column[] args) implements Node {
        }

        /** Another column at the places of a map. */
        record Take(Column base, Index index) implements Node {
        }
    }

    /** Where a column comes from, kept only for the derivatives ({@link Grad}): its operands and how its adjoint gives theirs. */
    record Trace(List<Column> from, Pull pull) {
    }

    /** From the adjoint of an answer, those of its operands (null for one it does not depend on). */
    interface Pull {
        Column[] back(Column adjoint);
    }

    /** How deep an expression may grow before its operands are computed. */
    private static final int DEEPEST = 96;

    public final DType type;
    public final int length;
    private volatile Object store;
    private int from;
    private volatile Node node;
    /** The work computing one number of it takes, in additions; 0 when it is an array. */
    final int cost;
    private final int depth;
    /** How many times over it was computed without being kept. */
    float spent;
    /** A number written in a program, which takes the type of the column it meets. */
    final boolean literal;
    Trace trace;

    private Column(DType type, int length, Object store, int from, Node node, int cost, int depth, boolean literal) {
        this.type = type;
        this.length = length;
        this.from = from;
        this.node = node;
        this.cost = cost;
        this.depth = depth;
        this.literal = literal;
        this.store = store;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Making one
    // ------------------------------------------------------------------------------------------------------------------

    /** Over an array of the type's kind (see {@link DType}), not copied. */
    public static Column of(DType type, Object array) {
        return of(type, array, 0, java.lang.reflect.Array.getLength(array) / type.cells());
    }

    static Column of(DType type, Object array, int from, int length) {
        return new Column(type, length, array, from, null, 0, 0, false);
    }

    public static Column of(double... v) {
        return of(DType.FLOAT64, v);
    }

    public static Column of(long... v) {
        return of(DType.INT64, v);
    }

    static Column of(boolean[] v) {
        final byte[] b = new byte[v.length];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (v[i] ? 1 : 0);
        }
        return of(DType.BOOL, b);
    }

    /** A column read when it is first needed; the name is what {@link Probe} reports. */
    public static Column load(DType type, int length, String name, Supplier<Object> source) {
        return new Column(type, length, null, 0, new Node.Load(name, source, true), 0, 0, false);
    }

    /** The same, by something that tells what it reads itself. */
    static Column quiet(DType type, int length, String name, Supplier<Object> source) {
        return new Column(type, length, null, 0, new Node.Load(name, source, false), 0, 0, false);
    }

    static Column steps(long start, long step, int n) {
        return new Column(DType.INT64, n, null, 0, new Node.Steps(start, step), 1, 0, false);
    }

    /** One value n times. */
    static Column fill(DType type, Object value, int n) {
        return fill(type, value, n, false);
    }

    private static Column fill(DType type, Object value, int n, boolean literal) {
        final Node.Fill f;
        if (type.isDiscrete()) {
            f = new Node.Fill(Arith.wrap(type.kind, wholeOf(value, type)), 0, 0);
        } else if (value instanceof Complex c) {
            f = new Node.Fill(0, Arith.wrap(type.kind, c.re()), Arith.wrap(type.kind, c.im()));
        } else {
            f = new Node.Fill(0, Arith.wrap(type.kind, realOf(value)), 0);
        }
        return new Column(type, n, null, 0, f, 0, 0, literal);
    }

    /** A number written in a program: an integer, a real or a complex one, of no width of its own. */
    static Column literal(Object value) {
        final DType t = value instanceof Integer || value instanceof Short || value instanceof Byte ? DType.INT64
            : value instanceof Float ? DType.FLOAT64 : DType.ofValue(value);
        return fill(t, value, 1, !t.isTime());
    }

    static long wholeOf(Object v, DType t) {
        return switch (v) {
            case Boolean b -> b ? 1 : 0;
            case Double d -> (long) (double) d;
            case Float f -> (long) (float) f;
            case BigInteger b -> b.longValue();
            case Number n -> n.longValue();
            case Complex c -> (long) c.re();
            case Instant i -> Numerals.count(i, t.unit);
            case Duration d -> Numerals.count(d, t.unit);
            case Moment m -> Numerals.convertDate(m.count(), m.type().unit, t.unit);
            case java.time.temporal.Temporal d -> Numerals.count(d, t.unit);
            case String s when t.kind == DType.Kind.DATETIME -> Numerals.parseDate(s, t.unit)[0];
            default -> throw new IllegalArgumentException("not a " + t.name() + ": " + v);
        };
    }

    static double realOf(Object v) {
        return switch (v) {
            case Boolean b -> b ? 1 : 0;
            case BigInteger b -> b.doubleValue();
            case Number n -> n.doubleValue();
            case Complex c -> c.re();
            default -> throw new IllegalArgumentException("not a number: " + v);
        };
    }

    /** What the others are made of, when they are all arrays or one of them is not. */
    static Column apply(Op op, DType in, DType out, Column... args) {
        final int n = args[0].length;
        int cost = op.cost;
        int depth = 0;
        boolean fixed = true;
        for (Column a : args) {
            if (a.length != n) {
                throw new IllegalArgumentException("columns of " + n + " and " + a.length + " numbers do not go together");
            }
            if (a.depth > DEEPEST) {
                a.force();
            }
            cost = Math.min(1 << 20, cost + (a.isReady() ? 0 : a.cost));
            depth = Math.max(depth, a.isReady() ? 0 : a.depth);
            fixed &= a.node instanceof Node.Fill;
        }
        final Column c = new Column(out, n, null, 0, new Node.Apply(op, in, args), cost, depth + 1, false);
        if (fixed && n > 0 && !Grad.traced(args)) {
            // one number, computed once
            boolean literal = true;
            for (Column a : args) {
                literal &= a.literal;
            }
            final Column one = n == 1 ? c : new Column(out, 1, null, 0, new Node.Apply(op, in, first(args)), cost, 1, false);
            return fill(out, one.get(0), n, literal);
        }
        return c;
    }

    private static Column[] first(Column[] args) {
        final Column[] f = new Column[args.length];
        for (int i = 0; i < f.length; i++) {
            f[i] = args[i].take(Index.identity(1));
        }
        return f;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Elsewhere, in another type
    // ------------------------------------------------------------------------------------------------------------------

    /** Its numbers at the places of a map, which may go nowhere only where nothing will read. */
    Column take(Index index) {
        if (index.isIdentity(length)) {
            return this;
        }
        final Node n = node;
        Column out;
        if (n instanceof Node.Fill) {
            out = new Column(type, index.length, null, 0, n, 0, 0, literal);
        } else if (index.isRun() && index.step == 1 && store != null) {
            out = of(type, store, from + index.start, index.length);
        } else if (index.isRun() && n instanceof Node.Steps s) {
            out = steps(s.start + s.step * index.start, s.step * index.step, index.length);
        } else {
            if (depth > DEEPEST) {
                force();
            }
            out = new Column(type, index.length, null, 0, new Node.Take(this, index.isMask() ? index.explicit() : index),
                isReady() ? 1 : cost + 1, isReady() ? 1 : depth + 1, false);
        }
        if (trace != null) {
            out.trace = new Trace(List.of(this), adj -> new Column[] {Grad.scatter(adj, index, length)});
        }
        return out;
    }

    Column slice(int lo, int hi) {
        return take(Index.run(lo, 1, hi - lo));
    }

    /** The same numbers as a variable: something the derivatives are taken with respect to. */
    Column variable() {
        final Column v = copy();
        v.trace = new Trace(List.of(), null);
        return v;
    }

    /** The same numbers, of which the derivatives know nothing. */
    Column copy() {
        return isReady() ? of(type, store, from, length)
            : new Column(type, length, null, 0, new Node.Take(this, Index.identity(length)), cost, depth + 1, literal);
    }

    /** The same numbers in another type, rounded or wrapped as it needs. */
    public Column cast(DType to) {
        if (type.equals(to)) {
            return this;
        }
        if (type.isTime() && to.isTime() && !type.unit.equals(to.unit)) {
            return convertTime(to);
        }
        if (node instanceof Node.Fill f && trace == null) {
            if (to.isDiscrete() && !type.isDiscrete()) {
                return fill(to, to.isBool() ? (Object) (f.re != 0 || f.im != 0) : (Object) Arith.wrap(to.kind, toWhole(f.re, to)), length, literal);
            }
            return fill(to, type.isDiscrete() ? type.kind == DType.Kind.UINT64 && !to.isDiscrete()
                ? (Object) Arith.unsignedToDouble(f.whole) : (Object) f.whole : new Complex(f.re, f.im), length, literal);
        }
        final Column c = apply(Op.CAST, type, to, this);
        if (trace != null && !to.isDiscrete()) {
            final DType was = type;
            c.trace = new Trace(List.of(this), adj -> new Column[] {adj.cast(was)});
        }
        return c;
    }

    static long toWhole(double v, DType to) {
        return to.kind == DType.Kind.UINT64 ? Arith.doubleToUnsigned(v) : (long) v;
    }

    private Column convertTime(DType to) {
        if (type.unit.isEmpty() || to.unit.isEmpty()) {
            return of(to, longs());
        }
        final long[] in = longs();
        final long[] out = new long[length];
        final long[] r = DType.ratio(type.unit, to.unit);
        if (r == null && (type.kind == DType.Kind.TIMEDELTA || to.kind == DType.Kind.TIMEDELTA)) {
            throw new IllegalArgumentException("a duration in " + type.unit + " has no fixed length in " + to.unit);
        }
        for (int i = 0; i < length; i++) {
            out[i] = Numerals.convertDate(in[i], type.unit, to.unit);
        }
        return of(to, out);
    }

    /** One after another, in one type. */
    static Column concat(DType type, List<Column> parts) {
        if (parts.size() == 1) {
            return parts.get(0).cast(type);
        }
        int n = 0;
        for (Column p : parts) {
            n = Math.addExact(n, p.length);
        }
        final Object out = type.store(n);
        int at = 0;
        for (Column p : parts) {
            p.cast(type).writeTo(out, at);
            at += p.length;
        }
        final Column c = of(type, out);
        if (Grad.traced(parts)) {
            c.trace = new Trace(List.copyOf(parts), adj -> {
                final Column[] back = new Column[parts.size()];
                int from = 0;
                for (int i = 0; i < back.length; i++) {
                    back[i] = adj.slice(from, from + parts.get(i).length);
                    from += parts.get(i).length;
                }
                return back;
            });
        }
        return c;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Computing it
    // ------------------------------------------------------------------------------------------------------------------

    /** Whether it is an array already. */
    public boolean isReady() {
        return store != null;
    }

    Node node() {
        return node;
    }

    /** Whether something has to be read before it can be computed. */
    boolean isUnread() {
        return isUnread(java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    }

    private boolean isUnread(java.util.Set<Column> seen) {
        final Node n = node;
        // what an expression uses many times is looked at once
        return store == null && seen.add(this) && switch (n) {
            case Node.Load _ -> true;
            case Node.Take t -> t.base.isUnread(seen);
            case Node.Apply a -> Arrays.stream(a.args).anyMatch(c -> c.isUnread(seen));
            case null, default -> false;
        };
    }

    /** The array holding it, computed or read now if it was not; its first number is at {@link #at()}. */
    Object store() {
        if (store == null) {
            force();
        }
        return store;
    }

    int at() {
        return from;
    }

    /** Computes it, or reads it, and keeps it. */
    public Column force() {
        if (store != null) {
            return this;
        }
        synchronized (this) {
            if (store != null) {
                return this;
            }
            final Object out;
            if (node instanceof Node.Load load) {
                out = load.source.get();
                if (java.lang.reflect.Array.getLength(out) < length * type.cells()) {
                    throw new IllegalStateException(load.name + " gave " + java.lang.reflect.Array.getLength(out) / type.cells()
                        + " numbers, not " + length);
                }
                if (load.told) {
                    Probe.read(load.name, (long) length * type.bytes());
                }
            } else {
                out = type.store(length);
                compute(out, 0);
            }
            from = 0;
            store = out;
            node = null;
        }
        return this;
    }

    private void compute(Object out, int at) {
        if (length == 0) {
            return;
        }
        final Plan p = Plan.of(this);
        Par.loop(length, (lo, hi) -> p.runner(hi - lo).run(out, at + lo, lo, hi));
    }

    /** Writes it into an array of its type, without keeping it when it was not an array. */
    void writeTo(Object out, int at) {
        if (store != null || node instanceof Node.Load) {
            System.arraycopy(store(), from * type.cells(), out, at * type.cells(), length * type.cells());
        } else {
            compute(out, at);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading it
    // ------------------------------------------------------------------------------------------------------------------

    /** A number as a real one; a complex number gives its real part. */
    public double real(int i) {
        if (node instanceof Node.Fill f) {
            return type.isDiscrete() ? type.kind == DType.Kind.UINT64 ? Arith.unsignedToDouble(f.whole) : f.whole : f.re;
        }
        final Object s = store();
        final int k = (from + i) * type.cells();
        return switch (type.kind) {
            case FLOAT64, COMPLEX128 -> ((double[]) s)[k];
            case FLOAT32, COMPLEX64 -> ((float[]) s)[k];
            case FLOAT16 -> Float.float16ToFloat(((short[]) s)[k]);
            case UINT64 -> Arith.unsignedToDouble(((long[]) s)[k]);
            default -> whole(i);
        };
    }

    public double imaginary(int i) {
        if (!type.isComplex()) {
            return 0;
        }
        if (node instanceof Node.Fill f) {
            return f.im;
        }
        final Object s = store();
        final int k = (from + i) * 2 + 1;
        return s instanceof double[] d ? d[k] : ((float[]) s)[k];
    }

    /** A number as an integer: the bits of an unsigned 64-bit one, the count of a date. */
    public long whole(int i) {
        if (node instanceof Node.Fill f) {
            return type.isDiscrete() ? f.whole : (long) f.re;
        }
        final Object s = store();
        final int k = from + i;
        return switch (type.kind) {
            case BOOL, INT8 -> ((byte[]) s)[k];
            case UINT8 -> ((byte[]) s)[k] & 0xFF;
            case INT16 -> ((short[]) s)[k];
            case UINT16 -> ((short[]) s)[k] & 0xFFFF;
            case INT32 -> ((int[]) s)[k];
            case UINT32 -> ((int[]) s)[k] & 0xFFFFFFFFL;
            case INT64, UINT64, DATETIME, TIMEDELTA -> ((long[]) s)[k];
            default -> (long) real(i);
        };
    }

    public boolean truth(int i) {
        return type.isDiscrete() ? whole(i) != 0 : real(i) != 0 || imaginary(i) != 0;
    }

    /** As Java holds it: Boolean, Long (BigInteger beyond it), Float, Double, Complex; a date and a duration as a {@link Moment}. */
    public Object get(int i) {
        return switch (type.kind) {
            case BOOL -> whole(i) != 0;
            case UINT64 -> {
                final long v = whole(i);
                yield v >= 0 ? (Object) v : new BigInteger(Long.toUnsignedString(v));
            }
            case FLOAT16, FLOAT32 -> (float) real(i);
            case FLOAT64 -> real(i);
            case COMPLEX64, COMPLEX128 -> new Complex(real(i), imaginary(i));
            case DATETIME, TIMEDELTA -> new Moment(whole(i), type);
            default -> whole(i);
        };
    }

    /** An array of its own length, not to be written to. */
    public double[] doubles() {
        if (type.kind != DType.Kind.FLOAT64) {
            return cast(DType.FLOAT64).doubles();
        }
        final double[] s = (double[]) store();
        return from == 0 && s.length == length ? s : Arrays.copyOfRange(s, from, from + length);
    }

    public long[] longs() {
        if (type.bytes() != 8 || !type.isDiscrete()) {
            return cast(DType.INT64).longs();
        }
        final long[] s = (long[]) store();
        return from == 0 && s.length == length ? s : Arrays.copyOfRange(s, from, from + length);
    }

    int[] ints() {
        if (type.kind == DType.Kind.INT32) {
            final int[] s = (int[]) store();
            return from == 0 && s.length == length ? s : Arrays.copyOfRange(s, from, from + length);
        }
        final int[] out = new int[length];
        if (type.bytes() == 8 && type.isDiscrete()) {
            final long[] s = (long[]) store();
            for (int i = 0; i < length; i++) {
                out[i] = Math.toIntExact(s[from + i]);
            }
        } else {
            for (int i = 0; i < length; i++) {
                out[i] = Math.toIntExact(whole(i));
            }
        }
        return out;
    }

    /** Its cells in the array of its type, exactly: what a file holds. */
    Object cells() {
        final Object s = store();
        final int c = type.cells();
        if (from == 0 && java.lang.reflect.Array.getLength(s) == length * c) {
            return s;
        }
        final Object out = type.store(length);
        System.arraycopy(s, from * c, out, 0, length * c);
        return out;
    }

    /** Booleans, one byte each. */
    byte[] flags() {
        return (byte[]) cast(DType.BOOL).cells();
    }

    /** The places where it is true. */
    Index where() {
        final byte[] b = flags();
        int n = 0;
        for (byte x : b) {
            n += x;
        }
        if (n == b.length) {
            return Index.identity(n);
        }
        final int[] out = new int[n];
        for (int i = 0, k = 0; i < b.length; i++) {
            if (b[i] != 0) {
                out[k++] = i;
            }
        }
        return Index.of(out);
    }

    /** As the places of a map. */
    Index index() {
        return node instanceof Node.Steps s && s.start == (int) s.start && s.step == (int) s.step
            ? Index.run((int) s.start, (int) s.step, length) : Index.of(ints());
    }

    /** The memory it takes now; 0 for what is not computed. */
    long memory() {
        return store == null ? 0 : (long) length * type.bytes();
    }

    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder(type.name()).append('[');
        for (int i = 0; i < Math.min(length, 12); i++) {
            sb.append(i == 0 ? "" : ", ").append(get(i));
        }
        return sb.append(length > 12 ? ", ... " + length + "]" : "]").toString();
    }
}
