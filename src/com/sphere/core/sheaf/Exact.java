package com.sphere.core.sheaf;

/**
 * Sums of real numbers rounded once: the double nearest to the true sum, whatever the order of the numbers, how they are
 * cut over the processors, or how much they cancel.
 *
 * <p>A sum is first made of two numbers, the rounded sum and what the roundings lost, with a bound on what the second one
 * lost in turn. When every number within that bound rounds to the same double, that double is the answer, proven; it costs
 * a few additions more than an ordinary sum. Otherwise (a sum that falls between two doubles, about once in 10^15, an
 * infinity, a NaN) the numbers are added again in an integer wide enough for any double, which loses nothing.
 */
final class Exact {

    private static final double U = 0x1p-53;
    /** 32 bits each, the lowest worth 2^-1074; the upper half of a long is room for carries. */
    private static final int LIMBS = 68;
    private static final long LOW = 0xFFFFFFFFL;

    private final long[] limb = new long[LIMBS];
    private int added;
    private boolean nan;
    private boolean plus;
    private boolean minus;

    void add(double x) {
        final long bits = Double.doubleToRawLongBits(x);
        final int e = (int) (bits >>> 52) & 0x7FF;
        if (e == 0x7FF) {
            nan |= x != x;
            plus |= x == Double.POSITIVE_INFINITY;
            minus |= x == Double.NEGATIVE_INFINITY;
            return;
        }
        long m = bits & 0xFFFFFFFFFFFFFL;
        int p = 0;
        if (e > 0) {
            m |= 1L << 52;
            p = e - 1;
        }
        final int i = p >> 5;
        final int s = p & 31;
        final long a = m << s & LOW;
        final long b = m >>> 32 - s & LOW;
        final long c = s > 11 ? m >>> 64 - s : 0;
        if (bits < 0) {
            limb[i] -= a;
            limb[i + 1] -= b;
            limb[i + 2] -= c;
        } else {
            limb[i] += a;
            limb[i + 1] += b;
            limb[i + 2] += c;
        }
        if (++added == 1 << 30) {
            carry();
        }
    }

    void add(double[] v, int at, int n) {
        for (int i = at, end = at + n; i < end; i++) {
            add(v[i]);
        }
    }

    Exact clear() {
        java.util.Arrays.fill(limb, 0);
        added = 0;
        nan = false;
        plus = false;
        minus = false;
        return this;
    }

    private void carry() {
        for (int i = 0; i < LIMBS - 1; i++) {
            final long c = limb[i] >> 32;
            limb[i] &= LOW;
            limb[i + 1] += c;
        }
        added = 1;
    }

    /**
     * The sum rounded to the nearest double, to the even one of two as near; or, with {@code odd}, to the odd one of the two
     * around it when it is neither, which rounds again to a float as the sum itself would.
     */
    double value(boolean odd) {
        if (nan || plus && minus) {
            return Double.NaN;
        }
        if (plus || minus) {
            return plus ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
        }
        carry();
        final boolean negative = limb[LIMBS - 1] < 0;
        if (negative) {
            for (int i = 0; i < LIMBS; i++) {
                limb[i] = -limb[i];
            }
            carry();
        }
        int h = LIMBS - 1;
        while (h >= 0 && limb[h] == 0) {
            h--;
        }
        double r = 0;
        if (h >= 0) {
            final int top = h * 32 + 63 - Long.numberOfLeadingZeros(limb[h]);
            if (top <= 52) {
                r = Double.longBitsToDouble(limb[1] << 32 | limb[0]);
            } else {
                // the 53 bits from the highest one, the next one, and whether anything lies below
                final long m = bits(top - 52, 53);
                final boolean half = bits(top - 53, 1) != 0;
                final boolean more = below(top - 53);
                final boolean up = odd ? (half || more) && (m & 1) == 0 : half && (more || (m & 1) != 0);
                final long field = (long) (top - 51) << 52;
                r = top - 51 >= 0x7FF ? Double.POSITIVE_INFINITY : Double.longBitsToDouble(field + (m - (1L << 52)) + (up ? 1 : 0));
            }
        }
        if (negative) {
            for (int i = 0; i < LIMBS; i++) {
                limb[i] = -limb[i];
            }
            return -r;
        }
        return r;
    }

    private long bits(int from, int n) {
        long v = 0;
        for (int k = n - 1; k >= 0; k--) {
            final int b = from + k;
            v = v << 1 | (limb[b >> 5] >>> (b & 31) & 1);
        }
        return v;
    }

    private boolean below(int bit) {
        for (int i = 0; i < bit >> 5; i++) {
            if (limb[i] != 0) {
                return true;
            }
        }
        return (bit & 31) != 0 && (limb[bit >> 5] & (1L << (bit & 31)) - 1) != 0;
    }

    /** A double rounded to odd, as {@link #value} gives it, made the nearest float, or the nearest half-precision one. */
    static double narrow(double v, DType.Kind to) {
        if (to == DType.Kind.FLOAT32) {
            return (float) v;
        }
        if (to != DType.Kind.FLOAT16) {
            return v;
        }
        final float f = (float) v;
        final boolean even = (Float.floatToRawIntBits(f) & 1) == 0;
        return Arith.roundHalf(f == v || !even || f != f ? f : f < v ? Math.nextUp(f) : Math.nextDown(f));
    }

    /** The numbers seen so far as a sum, what it lost, and a bound on what is still unknown. */
    static final class Running {
        double s;
        double c;
        double a;
        long n;

        void clear() {
            s = 0;
            c = 0;
            a = 0;
            n = 0;
        }

        void add(double[] v, int at, int count) {
            double sum = s;
            double lost = c;
            double size = a;
            for (int i = at, end = at + count; i < end; i++) {
                final double x = v[i];
                final double t = sum + x;
                final double z = t - sum;
                final double e = (sum - (t - z)) + (x - z);
                sum = t;
                lost += e;
                size += Math.abs(e);
            }
            s = sum;
            c = lost;
            a = size;
            n += count;
        }

        void add(Running o) {
            final double t = s + o.s;
            final double z = t - s;
            final double e = (s - (t - z)) + (o.s - z);
            s = t;
            c += e + o.c;
            a += o.a + Math.abs(e);
            n += o.n + 2;
        }

        /** The sum, or NaN when it is not known to the last bit (or is NaN). */
        double value(boolean odd) {
            final double r = s + c;
            final double z = r - s;
            final double d = (s - (r - z)) + (c - z);
            if (a == 0) {
                return r;
            }
            final double b = 2 * n * U * a;
            if (r + (d - b) == r && r + (d + b) == r) {
                if (!odd) {
                    return r;
                }
                if (d - b > 0 || d + b < 0) {
                    return (Double.doubleToRawLongBits(r) & 1) != 0 ? r : d > 0 ? Math.nextUp(r) : Math.nextDown(r);
                }
            }
            return Double.NaN;
        }

        /** What the sum lacks to be the two-number sum: for sums used in further arithmetic. */
        double rest() {
            final double r = s + c;
            final double z = r - s;
            return (s - (r - z)) + (c - z);
        }
    }
}
