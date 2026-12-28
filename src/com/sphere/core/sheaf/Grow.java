package com.sphere.core.sheaf;

import java.util.Arrays;
import java.util.function.LongUnaryOperator;

/**
 * Arrays that grow without being copied: when a piece is full another one begins, twice as long up to a limit. What they hold
 * is put in one array once, when it is asked for.
 */
final class Grow {

    private static final int FIRST = 16;
    private static final int MOST = 1 << 20;

    private Grow() {
    }

    static final class Longs {
        private long[][] full = new long[8][];
        private int pieces;
        private long[] now = new long[FIRST];
        private int at;
        private int before;

        int size() {
            return before + at;
        }

        void add(long v) {
            if (at == now.length) {
                next();
            }
            now[at++] = v;
        }

        private void next() {
            if (pieces == full.length) {
                full = Arrays.copyOf(full, pieces * 2);
            }
            full[pieces++] = now;
            before = Math.addExact(before, at);
            now = new long[Math.min(MOST, now.length * 2)];
            at = 0;
        }

        /** Changes every number there is. */
        void each(LongUnaryOperator f) {
            for (int p = 0; p < pieces; p++) {
                each(full[p], full[p].length, f);
            }
            each(now, at, f);
        }

        private static void each(long[] a, int n, LongUnaryOperator f) {
            for (int i = 0; i < n; i++) {
                a[i] = f.applyAsLong(a[i]);
            }
        }

        long[] array() {
            final long[] out = new long[size()];
            int o = 0;
            for (int p = 0; p < pieces; p++) {
                System.arraycopy(full[p], 0, out, o, full[p].length);
                o += full[p].length;
            }
            System.arraycopy(now, 0, out, o, at);
            return out;
        }

        /** The numbers as the doubles whose bits they are, {@code step} apart from a place on. */
        void doubles(double[] out, int from, int step) {
            int o = from;
            for (int p = 0; p <= pieces; p++) {
                final long[] a = p < pieces ? full[p] : now;
                for (int i = 0, n = p < pieces ? a.length : at; i < n; i++, o += step) {
                    out[o] = Double.longBitsToDouble(a[i]);
                }
            }
        }

        void clear() {
            pieces = 0;
            before = 0;
            at = 0;
            full = new long[8][];
        }
    }

    static final class Ints {
        private int[][] full = new int[8][];
        private int pieces;
        private int[] now = new int[FIRST];
        private int at;
        private int before;

        int size() {
            return before + at;
        }

        Ints add(int v) {
            if (at == now.length) {
                next();
            }
            now[at++] = v;
            return this;
        }

        private void next() {
            if (pieces == full.length) {
                full = Arrays.copyOf(full, pieces * 2);
            }
            full[pieces++] = now;
            before = Math.addExact(before, at);
            now = new int[Math.min(MOST, now.length * 2)];
            at = 0;
        }

        /** From a value on, by steps of 0 or 1. */
        void run(int from, int step, int n) {
            for (int i = 0, v = from; i < n; i++, v += step) {
                add(v);
            }
        }

        int[] array() {
            final int[] out = new int[size()];
            int o = 0;
            for (int p = 0; p < pieces; p++) {
                System.arraycopy(full[p], 0, out, o, full[p].length);
                o += full[p].length;
            }
            System.arraycopy(now, 0, out, o, at);
            return out;
        }

        void clear() {
            pieces = 0;
            before = 0;
            at = 0;
            full = new int[8][];
        }
    }

    static final class Bytes {
        private byte[][] full = new byte[8][];
        private int pieces;
        private byte[] now = new byte[FIRST];
        private int at;
        private int before;

        int size() {
            return before + at;
        }

        void add(int v) {
            if (at == now.length) {
                next();
            }
            now[at++] = (byte) v;
        }

        void add(byte[] from, int lo, int hi) {
            int i = lo;
            while (i < hi) {
                if (at == now.length) {
                    next();
                }
                final int n = Math.min(hi - i, now.length - at);
                System.arraycopy(from, i, now, at, n);
                at += n;
                i += n;
            }
        }

        private void next() {
            if (pieces == full.length) {
                full = Arrays.copyOf(full, pieces * 2);
            }
            full[pieces++] = now;
            before = Math.addExact(before, at);
            now = new byte[Math.min(8 * MOST, now.length * 2)];
            at = 0;
        }

        void run(int v, int n) {
            for (int i = 0; i < n; i++) {
                add(v);
            }
        }

        byte[] array() {
            final byte[] out = new byte[size()];
            int o = 0;
            for (int p = 0; p < pieces; p++) {
                System.arraycopy(full[p], 0, out, o, full[p].length);
                o += full[p].length;
            }
            System.arraycopy(now, 0, out, o, at);
            return out;
        }

        void clear() {
            pieces = 0;
            before = 0;
            at = 0;
            full = new byte[8][];
        }
    }
}
