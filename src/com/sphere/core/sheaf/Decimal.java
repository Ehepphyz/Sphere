package com.sphere.core.sheaf;

import java.math.BigInteger;

/**
 * Decimal numbers read to the nearest double. The digits, an integer w, times a power of ten known to 128 bits give two
 * bounds a 2^-120th apart; when both round to the same double it is the answer, and they nearly always do. When they do not
 * the exact and slow way decides, so the answer is always the right one.
 */
final class Decimal {

    private static final int LEAST = -342;
    private static final int MOST = 308;
    /** The first 128 bits of each power of ten, cut, and the power of two they are to be multiplied by. */
    private static final long[] HIGH = new long[MOST - LEAST + 1];
    private static final long[] LOW = new long[MOST - LEAST + 1];
    private static final int[] TWO = new int[MOST - LEAST + 1];
    private static final double[] EXACT = {1, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15, 1e16,
        1e17, 1e18, 1e19, 1e20, 1e21, 1e22};

    static {
        for (int q = LEAST; q <= MOST; q++) {
            // 10^q = m * 2^e with m of 128 bits
            BigInteger m;
            int e;
            if (q >= 0) {
                final BigInteger p = BigInteger.TEN.pow(q);
                e = p.bitLength() - 128;
                m = e >= 0 ? p.shiftRight(e) : p.shiftLeft(-e);
            } else {
                final BigInteger p = BigInteger.TEN.pow(-q);
                final int shift = p.bitLength() + 128;
                m = BigInteger.ONE.shiftLeft(shift).divide(p);
                final int more = m.bitLength() - 128;
                m = m.shiftRight(more);
                e = more - shift;
            }
            HIGH[q - LEAST] = m.shiftRight(64).longValue();
            LOW[q - LEAST] = m.longValue();
            TWO[q - LEAST] = e;
        }
    }

    private Decimal() {
    }

    /** w times 10^q, w being unsigned; NaN when it takes the slow way to know. */
    static double of(long w, int q) {
        if (w >= 0 && w <= 1L << 53 && q >= -22 && q <= 22) {
            return q < 0 ? w / EXACT[-q] : w * EXACT[q];
        }
        if (w == 0) {
            return 0;
        }
        if (q < LEAST || q > MOST) {
            return Double.NaN;
        }
        final int z = Long.numberOfLeadingZeros(w);
        final long n = w << z;
        final long ph = HIGH[q - LEAST];
        final long pl = LOW[q - LEAST];
        // the first 128 of the 192 bits of n times the power: the true ones are these or up to two more
        final long mid = Math.unsignedMultiplyHigh(n, pl);
        long lo = n * ph;
        long hi = Math.unsignedMultiplyHigh(n, ph);
        lo += mid;
        if (Long.compareUnsigned(lo, mid) < 0) {
            hi++;
        }
        final long lo2 = lo + 2;
        final long hi2 = lo2 >= 0 && lo < 0 ? hi + 1 : hi;
        final int e = TWO[q - LEAST] + 128 - z;
        final double a = round(hi, lo, e);
        return a == round(hi2, lo2, e) ? a : Double.NaN;
    }

    /** The nearest double to 128 bits (the first or the second one set) times 2^(e - 64)... NaN when it is not a normal one. */
    private static double round(long hi, long lo, int e) {
        final int z = Long.numberOfLeadingZeros(hi);
        if (z > 1) {
            return Double.NaN;
        }
        final long h = z == 0 ? hi : hi << 1 | lo >>> 63;
        final long l = z == 0 ? lo : lo << 1;
        // 53 bits are kept of the 64 of h
        long m = h >>> 11;
        final long rest = h & 0x7FF;
        if (rest > 0x400 || rest == 0x400 && (l != 0 || (m & 1) != 0)) {
            m++;
        }
        int two = e - z + 11 + 64 - 64;
        if (m == 1L << 53) {
            m >>>= 1;
            two++;
        }
        final int exponent = two + 52 + 1023;
        return exponent < 1 || exponent > 2046 ? Double.NaN : Double.longBitsToDouble((long) exponent << 52 | m & (1L << 52) - 1);
    }
}
