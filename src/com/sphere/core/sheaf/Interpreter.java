package com.sphere.core.sheaf;

import java.util.Arrays;
import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleUnaryOperator;
import java.util.function.LongBinaryOperator;
import java.util.function.LongUnaryOperator;

/**
 * Runs a plan without compiling it: each step on a block of places small enough to stay in the processor's nearest memory,
 * then the next step. Integers of every width are longs here, real numbers doubles, rounded after each step to the type
 * they have, so that the answer is the one the narrow type gives.
 */
final class Interpreter implements Plan.Runner {

    private static final int BLOCK = 512;

    private final Plan plan;
    /** For each step its block: int[] for places, long[], double[], or double[] of pairs for complex numbers. */
    private final Object[] regs;
    private final int block;

    Interpreter(Plan plan, int most) {
        this.plan = plan;
        this.block = Math.max(1, Math.min(BLOCK, most));
        this.regs = new Object[plan.steps.size()];
        for (int i = 0; i < regs.length; i++) {
            final Plan.Step s = plan.steps.get(i);
            regs[i] = s.type() == null ? new int[block] : s.type().isDiscrete() ? new long[block] : new double[block * s.type().cells()];
            if (s.what() == Plan.Do.CONSTANT) {
                if (regs[i] instanceof long[] l) {
                    Arrays.fill(l, plan.longs[s.slot()]);
                } else {
                    final double[] d = (double[]) regs[i];
                    final int c = s.type().cells();
                    for (int k = 0; k < d.length; k++) {
                        d[k] = plan.doubles[s.slot() + k % c];
                    }
                }
            }
        }
    }

    @Override
    public void run(Object out, int at, int from, int to) {
        for (int b = from; b < to; b += block) {
            final int n = Math.min(block, to - b);
            for (int i = 0; i < regs.length; i++) {
                final Plan.Step s = plan.steps.get(i);
                switch (s.what()) {
                    case LOOK -> look(s, (int[]) regs[i], b, n);
                    case RUN -> run(s, (int[]) regs[i], b, n);
                    case READ -> read(s, regs[i], b, n);
                    case COUNT -> count(s, (long[]) regs[i], b, n);
                    case APPLY -> apply(s, regs[i], n);
                    case CONSTANT -> {
                    }
                }
            }
            write(regs[plan.root], out, at + b - from, n);
        }
    }

    private int[] places(int address) {
        return address == Plan.DIRECT ? null : (int[]) regs[address];
    }

    private void look(Plan.Step s, int[] o, int b, int n) {
        final int[] x = (int[]) plan.arrays[s.slot()];
        final int f = plan.froms[s.slot()];
        final int[] p = places(s.a());
        for (int k = 0; k < n; k++) {
            o[k] = x[f + (p == null ? b + k : p[k])];
        }
    }

    private void run(Plan.Step s, int[] o, int b, int n) {
        final int start = (int) plan.longs[s.slot()];
        final int step = (int) plan.longs[s.slot() + 1];
        final int[] p = places(s.a());
        for (int k = 0; k < n; k++) {
            o[k] = start + step * (p == null ? b + k : p[k]);
        }
    }

    private void count(Plan.Step s, long[] o, int b, int n) {
        final long start = plan.longs[s.slot()];
        final long step = plan.longs[s.slot() + 1];
        final int[] p = places(s.a());
        for (int k = 0; k < n; k++) {
            o[k] = start + step * (p == null ? b + k : p[k]);
        }
    }

    private void read(Plan.Step s, Object reg, int b, int n) {
        final Object x = plan.arrays[s.slot()];
        final int[] p = places(s.a());
        final int f = plan.froms[s.slot()] + (p == null ? b : 0);
        if (reg instanceof long[] o) {
            switch (s.type().kind) {
                case BOOL, INT8 -> {
                    final byte[] v = (byte[]) x;
                    for (int k = 0; k < n; k++) {
                        o[k] = v[f + (p == null ? k : p[k])];
                    }
                }
                case UINT8 -> {
                    final byte[] v = (byte[]) x;
                    for (int k = 0; k < n; k++) {
                        o[k] = v[f + (p == null ? k : p[k])] & 0xFF;
                    }
                }
                case INT16 -> {
                    final short[] v = (short[]) x;
                    for (int k = 0; k < n; k++) {
                        o[k] = v[f + (p == null ? k : p[k])];
                    }
                }
                case UINT16 -> {
                    final short[] v = (short[]) x;
                    for (int k = 0; k < n; k++) {
                        o[k] = v[f + (p == null ? k : p[k])] & 0xFFFF;
                    }
                }
                case INT32 -> {
                    final int[] v = (int[]) x;
                    for (int k = 0; k < n; k++) {
                        o[k] = v[f + (p == null ? k : p[k])];
                    }
                }
                case UINT32 -> {
                    final int[] v = (int[]) x;
                    for (int k = 0; k < n; k++) {
                        o[k] = v[f + (p == null ? k : p[k])] & 0xFFFFFFFFL;
                    }
                }
                default -> {
                    final long[] v = (long[]) x;
                    if (p == null) {
                        System.arraycopy(v, f, o, 0, n);
                    } else {
                        for (int k = 0; k < n; k++) {
                            o[k] = v[f + p[k]];
                        }
                    }
                }
            }
            return;
        }
        final double[] o = (double[]) reg;
        switch (s.type().kind) {
            case FLOAT64 -> {
                final double[] v = (double[]) x;
                if (p == null) {
                    System.arraycopy(v, f, o, 0, n);
                } else {
                    for (int k = 0; k < n; k++) {
                        o[k] = v[f + p[k]];
                    }
                }
            }
            case FLOAT32 -> {
                final float[] v = (float[]) x;
                for (int k = 0; k < n; k++) {
                    o[k] = v[f + (p == null ? k : p[k])];
                }
            }
            case FLOAT16 -> {
                final short[] v = (short[]) x;
                for (int k = 0; k < n; k++) {
                    o[k] = Float.float16ToFloat(v[f + (p == null ? k : p[k])]);
                }
            }
            case COMPLEX64 -> {
                final float[] v = (float[]) x;
                for (int k = 0; k < n; k++) {
                    final int j = 2 * (f + (p == null ? k : p[k]));
                    o[2 * k] = v[j];
                    o[2 * k + 1] = v[j + 1];
                }
            }
            default -> {
                final double[] v = (double[]) x;
                for (int k = 0; k < n; k++) {
                    final int j = 2 * (f + (p == null ? k : p[k]));
                    o[2 * k] = v[j];
                    o[2 * k + 1] = v[j + 1];
                }
            }
        }
    }

    private void apply(Plan.Step s, Object reg, int n) {
        final Op op = s.op();
        final DType in = s.in();
        final Object a = regs[s.a()];
        if (op == Op.CAST) {
            cast(a, in, reg, s.type(), n);
            return;
        }
        if (op == Op.CHOOSE) {
            choose((long[]) a, regs[s.b()], regs[s.c()], reg, n, in.cells());
            return;
        }
        if (in.isComplex()) {
            complex(op, (double[]) a, op.arity > 1 ? (double[]) regs[s.b()] : null, reg, s.type(), n);
            return;
        }
        final DType.Kind k = s.type().kind;
        if (in.isDiscrete()) {
            final long[] x = (long[]) a;
            final long[] o = (long[]) reg;
            final boolean unsigned = in.kind == DType.Kind.UINT64;
            if (op.arity == 1) {
                final LongUnaryOperator f = op == Op.BIT_COUNT && unsigned ? Arith::bitCountU : op.l1;
                for (int i = 0; i < n; i++) {
                    o[i] = Arith.wrap(k, f.applyAsLong(x[i]));
                }
            } else if (op.rule == Op.Rule.COMPARE) {
                final long[] y = (long[]) regs[s.b()];
                final Op.LongTest f = unsigned && op.ut != null ? op.ut : op.lt;
                for (int i = 0; i < n; i++) {
                    o[i] = f.test(x[i], y[i]) ? 1 : 0;
                }
            } else {
                final long[] y = (long[]) regs[s.b()];
                final LongBinaryOperator f = unsigned && op.u2 != null ? op.u2 : op.l2;
                for (int i = 0; i < n; i++) {
                    o[i] = Arith.wrap(k, f.applyAsLong(x[i], y[i]));
                }
            }
            return;
        }
        final double[] x = (double[]) a;
        if (reg instanceof long[] o) {
            if (op.arity == 1) {
                for (int i = 0; i < n; i++) {
                    o[i] = op.ask.test(x[i]) ? 1 : 0;
                }
            } else {
                final double[] y = (double[]) regs[s.b()];
                for (int i = 0; i < n; i++) {
                    o[i] = op.dt.test(x[i], y[i]) ? 1 : 0;
                }
            }
            return;
        }
        final double[] o = (double[]) reg;
        if (op.arity == 1) {
            final DoubleUnaryOperator f = op.d1;
            for (int i = 0; i < n; i++) {
                o[i] = f.applyAsDouble(x[i]);
            }
        } else {
            final double[] y = (double[]) regs[s.b()];
            final DoubleBinaryOperator f = op.d2;
            for (int i = 0; i < n; i++) {
                o[i] = f.applyAsDouble(x[i], y[i]);
            }
        }
        round(o, k, n);
    }

    private static void round(double[] o, DType.Kind k, int n) {
        if (k == DType.Kind.FLOAT32 || k == DType.Kind.COMPLEX64) {
            for (int i = 0; i < n; i++) {
                o[i] = (float) o[i];
            }
        } else if (k == DType.Kind.FLOAT16) {
            for (int i = 0; i < n; i++) {
                o[i] = Arith.roundHalf((float) o[i]);
            }
        }
    }

    private static void choose(long[] c, Object a, Object b, Object out, int n, int cells) {
        if (out instanceof long[] o) {
            final long[] x = (long[]) a;
            final long[] y = (long[]) b;
            for (int i = 0; i < n; i++) {
                o[i] = c[i] != 0 ? x[i] : y[i];
            }
        } else {
            final double[] x = (double[]) a;
            final double[] y = (double[]) b;
            final double[] o = (double[]) out;
            for (int i = 0; i < n * cells; i++) {
                o[i] = c[i / cells] != 0 ? x[i] : y[i];
            }
        }
    }

    private static void complex(Op op, double[] a, double[] b, Object reg, DType type, int n) {
        if (reg instanceof long[] o) {
            for (int i = 0; i < n; i++) {
                final double re = a[2 * i];
                final double im = a[2 * i + 1];
                o[i] = switch (op.name) {
                    case "equal" -> re == b[2 * i] && im == b[2 * i + 1];
                    case "not_equal" -> re != b[2 * i] || im != b[2 * i + 1];
                    case "isnan" -> Double.isNaN(re) || Double.isNaN(im);
                    case "isinf" -> Double.isInfinite(re) || Double.isInfinite(im);
                    case "isfinite" -> Arith.isfinite(re) && Arith.isfinite(im);
                    default -> throw new IllegalArgumentException(op.name + " is not defined for complex numbers");
                } ? 1 : 0;
            }
            return;
        }
        final double[] o = (double[]) reg;
        if (op.rule == Op.Rule.PART) {
            for (int i = 0; i < n; i++) {
                final double re = a[2 * i];
                final double im = a[2 * i + 1];
                o[i] = op == Op.REAL ? re : op == Op.IMAG ? im : op == Op.MODULUS ? Math.hypot(re, im) : Math.atan2(im, re);
            }
            round(o, type.kind, n);
            return;
        }
        for (int i = 0; i < n; i++) {
            Arith.complex(op.name, a[2 * i], a[2 * i + 1], b == null ? 0 : b[2 * i], b == null ? 0 : b[2 * i + 1], o, 2 * i);
        }
        round(o, type.kind, 2 * n);
    }

    private static void cast(Object a, DType from, Object reg, DType to, int n) {
        final int c = from.cells();
        if (reg instanceof long[] o) {
            if (a instanceof long[] x) {
                for (int i = 0; i < n; i++) {
                    o[i] = Arith.wrap(to.kind, x[i]);
                }
            } else {
                final double[] x = (double[]) a;
                for (int i = 0; i < n; i++) {
                    final double v = x[i * c];
                    o[i] = to.isBool() ? v != 0 || c == 2 && x[2 * i + 1] != 0 ? 1 : 0 : Arith.wrap(to.kind, Column.toWhole(v, to));
                }
            }
            return;
        }
        final double[] o = (double[]) reg;
        final int d = to.cells();
        if (a instanceof long[] x) {
            final boolean unsigned = from.kind == DType.Kind.UINT64;
            final boolean single = to.kind == DType.Kind.FLOAT32 || to.kind == DType.Kind.COMPLEX64 || to.kind == DType.Kind.FLOAT16;
            for (int i = 0; i < n; i++) {
                // a long rounds to a float once, not through a double
                o[i * d] = unsigned ? Arith.unsignedToDouble(x[i]) : single ? (float) x[i] : x[i];
            }
        } else {
            final double[] x = (double[]) a;
            for (int i = 0; i < n; i++) {
                o[i * d] = x[i * c];
            }
        }
        if (d == 2) {
            for (int i = 0; i < n; i++) {
                o[2 * i + 1] = c == 2 ? ((double[]) a)[2 * i + 1] : 0;
            }
        }
        round(o, to.kind, n * d);
    }

    private void write(Object reg, Object out, int at, int n) {
        if (reg instanceof long[] v) {
            switch (out) {
                case byte[] o -> {
                    for (int k = 0; k < n; k++) {
                        o[at + k] = (byte) v[k];
                    }
                }
                case short[] o -> {
                    for (int k = 0; k < n; k++) {
                        o[at + k] = (short) v[k];
                    }
                }
                case int[] o -> {
                    for (int k = 0; k < n; k++) {
                        o[at + k] = (int) v[k];
                    }
                }
                default -> System.arraycopy(v, 0, out, at, n);
            }
            return;
        }
        final double[] v = (double[]) reg;
        final int c = plan.type.cells();
        switch (out) {
            case short[] o -> {
                for (int k = 0; k < n; k++) {
                    o[at + k] = Float.floatToFloat16((float) v[k]);
                }
            }
            case float[] o -> {
                for (int k = 0; k < n * c; k++) {
                    o[at * c + k] = (float) v[k];
                }
            }
            default -> System.arraycopy(v, 0, out, at * c, n * c);
        }
    }
}
