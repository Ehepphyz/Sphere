package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The one pass that computes a column: what to read, where, and what to do with it, for each place in turn. What appears
 * twice in the expression is computed once, a column read at the places of a map is read there directly (what was asked of
 * the whole is computed only where it is wanted), and what other expressions have computed enough is kept instead.
 *
 * <p>A plan is run by an interpreter, block by block, until its shape has been used on enough numbers to be worth a
 * compiler: it is then written as a class of the Java machine, whose processor code the machine makes as it does for any
 * loop. The two give the same bits. Plans of one shape share one class, whatever columns they read.
 */
final class Plan {

    /** The place asked for itself, rather than what a map says of it. */
    static final int DIRECT = -1;
    /** The most steps of one pass: beyond, the machine refuses to compile it. */
    private static final int LONGEST = 240;

    enum Do {
        /** The place a written-out map gives. */
        LOOK,
        /** The place a run gives. */
        RUN,
        /** A number of an array. */
        READ,
        /** The same number everywhere. */
        CONSTANT,
        /** start + step * place. */
        COUNT,
        /** An operation. */
        APPLY
    }

    /** One step: a and b, c the steps it uses; slot its first place among the plan's arrays or numbers. */
    record Step(Do what, DType type, Op op, DType in, int a, int b, int c, int slot) {
    }

    private record At(Object of, int address) {
        @Override
        public boolean equals(Object o) {
            return o instanceof At x && x.of == of && x.address == address;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(of) * 31 + address;
        }
    }

    final List<Step> steps = new ArrayList<>();
    final int root;
    final DType type;
    final int length;
    Object[] arrays = new Object[4];
    int[] froms = new int[4];
    private int nArrays;
    long[] longs = new long[4];
    private int nLongs;
    double[] doubles = new double[4];
    private int nDoubles;
    /** Whether every step is of numbers the compiler knows (complex ones are interpreted). */
    private boolean compilable = true;
    private final Map<At, Integer> known = new HashMap<>();
    private final Column asked;
    private Kernel kernel;

    private Plan(Column c) {
        asked = c;
        type = c.type;
        length = c.length;
        root = emit(c, DIRECT, c.length);
    }

    /** The plan of a column, compiled when its shape is worth it. */
    static Plan of(Column c) {
        final Plan p = new Plan(c);
        p.prepare();
        return p;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Making it
    // ------------------------------------------------------------------------------------------------------------------

    private int emit(Column c, int address, int times) {
        final At key = new At(c, address);
        final Integer done = known.get(key);
        if (done != null) {
            return done;
        }
        final Column.Node n = c.isReady() ? null : c.node();
        final int step = switch (n) {
            case null -> read(c, address);
            case Column.Node.Load _ -> read(c.force(), address);
            case Column.Node.Fill f -> constant(c.type, f);
            case Column.Node.Steps s -> {
                final int slot = number(s.start());
                number(s.step());
                yield add(new Step(Do.COUNT, c.type, null, null, address, -1, -1, slot));
            }
            case Column.Node.Take t -> emit(t.base(), address(t.index(), address), times);
            case Column.Node.Apply a -> {
                final float part = c.length == 0 ? 0 : (float) times / c.length;
                if (c != asked && (steps.size() > LONGEST || (c.spent + part - 1) * c.cost > 2)) {
                    yield read(c.force(), address);
                }
                c.spent += part;
                final int[] of = {-1, -1, -1};
                for (int i = 0; i < a.args().length; i++) {
                    of[i] = emit(a.args()[i], address, times);
                }
                compilable &= !c.type.isComplex() && !a.in().isComplex();
                yield add(new Step(Do.APPLY, c.type, a.op(), a.in(), of[0], of[1], of[2], -1));
            }
        };
        known.put(key, step);
        return step;
    }

    private int read(Column c, int address) {
        compilable &= !c.type.isComplex();
        return add(new Step(Do.READ, c.type, null, null, address, -1, -1, array(c.store(), c.at())));
    }

    private int constant(DType t, Column.Node.Fill f) {
        compilable &= !t.isComplex();
        final int slot = t.isDiscrete() ? number(f.whole()) : number(f.re());
        if (t.isComplex()) {
            number(f.im());
        }
        return add(new Step(Do.CONSTANT, t, null, null, -1, -1, -1, slot));
    }

    /** The place an index gives for the place another address gives. */
    private int address(Index x, int inner) {
        if (x.isRun() && x.start == 0 && x.step == 1) {
            return inner;
        }
        final At key = new At(x, inner);
        final Integer done = known.get(key);
        if (done != null) {
            return done;
        }
        final int step;
        if (x.isRun()) {
            final int slot = number((long) x.start);
            number((long) x.step);
            step = add(new Step(Do.RUN, null, null, null, inner, -1, -1, slot));
        } else {
            final Index w = x.explicit();
            step = add(new Step(Do.LOOK, null, null, null, inner, -1, -1, array(w.data, w.from)));
        }
        known.put(key, step);
        return step;
    }

    private int add(Step s) {
        steps.add(s);
        return steps.size() - 1;
    }

    private int array(Object a, int from) {
        for (int i = 0; i < nArrays; i++) {
            if (arrays[i] == a && froms[i] == from) {
                return i;
            }
        }
        if (nArrays == arrays.length) {
            arrays = Arrays.copyOf(arrays, nArrays * 2);
            froms = Arrays.copyOf(froms, nArrays * 2);
        }
        arrays[nArrays] = a;
        froms[nArrays] = from;
        return nArrays++;
    }

    private int number(long v) {
        if (nLongs == longs.length) {
            longs = Arrays.copyOf(longs, nLongs * 2);
        }
        longs[nLongs] = v;
        return nLongs++;
    }

    private int number(double v) {
        if (nDoubles == doubles.length) {
            doubles = Arrays.copyOf(doubles, nDoubles * 2);
        }
        doubles[nDoubles] = v;
        return nDoubles++;
    }

    int arrayCount() {
        return nArrays;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Running it
    // ------------------------------------------------------------------------------------------------------------------

    /** Computes the numbers of places [from, to) into out[at...]; not shared between threads. */
    interface Runner {
        void run(Object out, int at, int from, int to);
    }

    /** What the compiler makes: the same, given everything the plan reads. */
    interface Kernel {
        void run(Object[] arrays, int[] froms, long[] longs, double[] doubles, Object out, int at, int from, int to);
    }

    /** Which of the two ways plans are run: AUTO compiles what is used enough. */
    enum Mode {
        AUTO, INTERPRET, COMPILE
    }

    static volatile Mode mode = Mode.AUTO;
    /** The numbers a shape computes before it is compiled: compiling takes about as long as interpreting this many. */
    private static final long WORTH = 1 << 18;
    /** The shapes met, how many numbers each has computed, and its class once it has one. */
    private static final Map<String, Shape> SHAPES = new ConcurrentHashMap<>();

    private static final class Shape {
        final AtomicLong numbers = new AtomicLong();
        volatile Kernel kernel;
        volatile boolean refused;
    }

    private void prepare() {
        final Mode m = mode;
        if (!compilable || m == Mode.INTERPRET || length == 0) {
            return;
        }
        if (SHAPES.size() > 4096) {
            SHAPES.clear();
        }
        final Shape s = SHAPES.computeIfAbsent(shape(), k -> new Shape());
        final long seen = s.numbers.addAndGet((long) length * steps.size());
        if (s.kernel == null && !s.refused && (m == Mode.COMPILE || seen > WORTH)) {
            synchronized (s) {
                if (s.kernel == null && !s.refused) {
                    try {
                        s.kernel = Jit.compile(this);
                    } catch (RuntimeException | LinkageError | ReflectiveOperationException e) {
                        s.refused = true;
                        if (m == Mode.COMPILE) {
                            throw new IllegalStateException("cannot compile " + this, e);
                        }
                    }
                }
            }
        }
        kernel = s.kernel;
    }

    Runner runner(int most) {
        return kernel == null ? new Interpreter(this, most)
            : (out, at, from, to) -> kernel.run(arrays, froms, longs, doubles, out, at, from, to);
    }

    boolean isCompiled() {
        return kernel != null;
    }

    static int compiledShapes() {
        int n = 0;
        for (Shape s : SHAPES.values()) {
            n += s.kernel != null ? 1 : 0;
        }
        return n;
    }

    /** What two plans run by one class have in common. */
    private String shape() {
        final StringBuilder sb = new StringBuilder();
        for (Step s : steps) {
            sb.append(s.what.ordinal()).append(':');
            if (s.type != null) {
                sb.append(s.type.kind.ordinal());
            }
            if (s.op != null) {
                sb.append(s.op.name).append(s.in.kind.ordinal());
            }
            sb.append(',').append(s.a).append(',').append(s.b).append(',').append(s.c).append(',').append(s.slot).append(';');
        }
        return sb.append(root).append('>').append(type.kind.ordinal()).toString();
    }

    /** The plan as a reader follows it. */
    String explain() {
        final StringBuilder sb = new StringBuilder();
        sb.append(isCompiled() ? "compiled" : "interpreted").append(", ").append(length).append(" numbers, ")
            .append(steps.size()).append(steps.size() == 1 ? " step" : " steps").append(" in one pass\n");
        for (int i = 0; i < steps.size(); i++) {
            final Step s = steps.get(i);
            final String at = s.a == DIRECT ? "i" : "r" + s.a;
            sb.append(String.format(java.util.Locale.ROOT, "  r%-3d = ", i));
            switch (s.what) {
                case LOOK -> sb.append("map#").append(s.slot).append('[').append(at).append(']');
                case RUN -> sb.append(longs[s.slot]).append(" + ").append(longs[s.slot + 1]).append(" * ").append(at);
                case READ -> sb.append(s.type.name()).append(" column#").append(s.slot).append('[').append(at).append(']');
                case CONSTANT -> sb.append(s.type.isDiscrete() ? Long.toString(longs[s.slot]) : Numerals.text(doubles[s.slot]));
                case COUNT -> sb.append(longs[s.slot]).append(" + ").append(longs[s.slot + 1]).append(" * ").append(at);
                case APPLY -> {
                    sb.append(s.op == Op.CAST ? s.type.name() : s.op.name).append('(');
                    for (int k = 0; k < s.op.arity; k++) {
                        sb.append(k == 0 ? "r" : ", r").append(k == 0 ? s.a : k == 1 ? s.b : s.c);
                    }
                    sb.append(')');
                }
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return explain();
    }
}
