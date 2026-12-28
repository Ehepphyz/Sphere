package com.sphere.core.sheaf;

/** Sets of places, one bit each, the lowest first. */
final class Bits {

    private Bits() {
    }

    static long[] of(int n) {
        return new long[(n + 63) >> 6];
    }

    static boolean get(long[] bits, int i) {
        return (bits[i >> 6] >>> i & 1) != 0;
    }

    static void set(long[] bits, int i) {
        bits[i >> 6] |= 1L << i;
    }

    /** How many of the n bits from one place on are set. */
    static int count(long[] bits, int from, int n) {
        int c = 0;
        int i = from;
        final int end = from + n;
        for (; i < end && (i & 63) != 0; i++) {
            c += (int) (bits[i >> 6] >>> i & 1);
        }
        for (; i + 64 <= end; i += 64) {
            c += Long.bitCount(bits[i >> 6]);
        }
        for (; i < end; i++) {
            c += (int) (bits[i >> 6] >>> i & 1);
        }
        return c;
    }

    /** From bytes holding eight each, the lowest or the highest bit first; set where the bit is {@code when}. */
    static long[] of(byte[] packed, int n, boolean lowestFirst, boolean when) {
        final long[] bits = of(n);
        for (int i = 0; i < n; i++) {
            final int b = packed[i >> 3] >>> (lowestFirst ? i & 7 : 7 - (i & 7)) & 1;
            if (b == 1 == when) {
                set(bits, i);
            }
        }
        return bits;
    }
}
