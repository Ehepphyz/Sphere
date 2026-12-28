package com.sphere.core.sheaf;

import java.util.function.LongBinaryOperator;

/**
 * Operations on dates and durations: their units made one, and what has no date (NaT) staying so. The difference of two
 * dates is a duration, the quotient of two durations a number.
 */
final class Times {

    private Times() {
    }

    static Column apply(Op op, Column... args) {
        return args.length == 1 ? one(op, args[0]) : args.length == 2 ? two(op, args[0], args[1]) : choose(args);
    }

    private static Column choose(Column[] args) {
        final DType t = DType.common(args[1].type, args[2].type);
        final byte[] c = args[0].flags();
        final long[] a = args[1].cast(t).longs();
        final long[] b = args[2].cast(t).longs();
        final long[] out = new long[c.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = c[i] != 0 ? a[i] : b[i];
        }
        return Column.of(t, out);
    }

    private static Column one(Op op, Column x) {
        final long[] v = x.longs();
        if (op == Op.ISFINITE || op == Op.ISNAN) {
            final byte[] b = new byte[v.length];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (v[i] == Numerals.NAT == (op == Op.ISNAN) ? 1 : 0);
            }
            return Column.of(DType.BOOL, b);
        }
        if (op == Op.POSITIVE) {
            return x;
        }
        if (x.type.kind == DType.Kind.TIMEDELTA && (op == Op.NEGATIVE || op == Op.ABSOLUTE || op == Op.SIGN)) {
            final long[] out = new long[v.length];
            for (int i = 0; i < out.length; i++) {
                out[i] = v[i] == Numerals.NAT ? v[i] : op.l1.applyAsLong(v[i]);
            }
            return Column.of(op == Op.SIGN ? DType.INT64 : x.type, out);
        }
        throw refuse(op, x.type, null);
    }

    private static IllegalArgumentException refuse(Op op, DType a, DType b) {
        return new IllegalArgumentException(op.name + " is not defined for " + a.name() + (b == null ? "" : " and " + b.name()));
    }

    private static Column two(Op op, Column a, Column b) {
        final boolean da = a.type.kind == DType.Kind.DATETIME;
        final boolean db = b.type.kind == DType.Kind.DATETIME;
        final boolean ta = a.type.kind == DType.Kind.TIMEDELTA;
        final boolean tb = b.type.kind == DType.Kind.TIMEDELTA;
        final boolean na = !da && !ta;
        final boolean nb = !db && !tb;
        if (op.rule == Op.Rule.COMPARE || op == Op.MAXIMUM || op == Op.MINIMUM || op == Op.FMAX || op == Op.FMIN) {
            if (na || nb || da != db) {
                throw refuse(op, a.type, b.type);
            }
            return compare(op, a, b);
        }
        if (op == Op.ADD || op == Op.SUBTRACT) {
            if (da && db ? op == Op.ADD : db && op == Op.SUBTRACT || (na && !a.type.isDiscrete()) || (nb && !b.type.isDiscrete())) {
                throw refuse(op, a.type, b.type);
            }
            final DType t = DType.common(a.type, b.type);
            final DType duration = DType.timedelta(t.unit);
            final DType gives = da == db ? duration : t;
            final long[] x = (na ? a : a.cast(da ? DType.datetime(t.unit) : duration)).longs();
            final long[] y = (nb ? b : b.cast(db ? DType.datetime(t.unit) : duration)).longs();
            return Column.of(gives, combine(x, y, op == Op.ADD ? Long::sum : (p, q) -> p - q));
        }
        if (op == Op.MULTIPLY && (ta && nb || na && tb)) {
            return scale(ta ? a : b, ta ? b : a, false);
        }
        if (op == Op.DIVIDE && ta && nb) {
            return scale(a, b, true);
        }
        if (ta && tb && (op == Op.DIVIDE || op == Op.FLOOR_DIVIDE || op == Op.REMAINDER || op == Op.FMOD)) {
            final DType t = DType.common(a.type, b.type);
            final long[] x = a.cast(t).longs();
            final long[] y = b.cast(t).longs();
            if (op == Op.DIVIDE) {
                final double[] out = new double[x.length];
                for (int i = 0; i < out.length; i++) {
                    out[i] = x[i] == Numerals.NAT || y[i] == Numerals.NAT ? Double.NaN : (double) x[i] / y[i];
                }
                return Column.of(DType.FLOAT64, out);
            }
            return Column.of(op == Op.FLOOR_DIVIDE ? DType.INT64 : t, combine(x, y, op.l2));
        }
        if (op == Op.FLOOR_DIVIDE && ta && b.type.isInteger()) {
            return Column.of(a.type, combine(a.longs(), b.longs(), op.l2));
        }
        throw refuse(op, a.type, b.type);
    }

    private static long[] combine(long[] x, long[] y, LongBinaryOperator f) {
        final long[] out = new long[x.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = x[i] == Numerals.NAT || y[i] == Numerals.NAT ? Numerals.NAT : f.applyAsLong(x[i], y[i]);
        }
        return out;
    }

    private static Column scale(Column t, Column by, boolean divide) {
        final long[] x = t.longs();
        final long[] out = new long[x.length];
        for (int i = 0; i < out.length; i++) {
            if (x[i] == Numerals.NAT) {
                out[i] = Numerals.NAT;
            } else if (by.type.isDiscrete() && !divide) {
                out[i] = x[i] * by.whole(i);
            } else {
                final double v = divide ? x[i] / by.real(i) : x[i] * by.real(i);
                out[i] = Double.isNaN(v) || Double.isInfinite(v) ? Numerals.NAT : (long) v;
            }
        }
        return Column.of(t.type, out);
    }

    private static Column compare(Op op, Column a, Column b) {
        final DType t = DType.common(a.type, b.type);
        final long[] x = a.cast(t).longs();
        final long[] y = b.cast(t).longs();
        if (op.rule != Op.Rule.COMPARE) {
            final boolean skip = op == Op.FMAX || op == Op.FMIN;
            final long[] out = new long[x.length];
            for (int i = 0; i < out.length; i++) {
                out[i] = x[i] == Numerals.NAT ? skip ? y[i] : x[i] : y[i] == Numerals.NAT ? skip ? x[i] : y[i] : op.l2.applyAsLong(x[i], y[i]);
            }
            return Column.of(t, out);
        }
        final byte[] out = new byte[x.length];
        for (int i = 0; i < out.length; i++) {
            final boolean none = x[i] == Numerals.NAT || y[i] == Numerals.NAT;
            out[i] = (byte) ((none ? op == Op.NOT_EQUAL : op.lt.test(x[i], y[i])) ? 1 : 0);
        }
        return Column.of(DType.BOOL, out);
    }
}
