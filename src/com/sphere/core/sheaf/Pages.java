package com.sphere.core.sheaf;

import java.util.Arrays;

/** How Parquet packs numbers in few bits: runs, differences, bytes sorted by their weight. */
final class Pages {

    private Pages() {
    }

    /** The bits it takes to write any number up to one. */
    static int width(int most) {
        return 32 - Integer.numberOfLeadingZeros(most);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Runs and packed groups
    // ------------------------------------------------------------------------------------------------------------------

    /** Small numbers, in runs of one of them or packed by eight. */
    static void runs(byte[] b, int from, int end, int width, int n, int[] out, int at) {
        final Bytes.In in = new Bytes.In(b, from, end - from);
        int got = 0;
        while (got < n) {
            final long head = in.varint();
            if ((head & 1) == 0) {
                int v = 0;
                for (int k = 0; k < (width + 7) / 8; k++) {
                    v |= in.u1() << 8 * k;
                }
                final int run = (int) Math.min(n - got, head >>> 1);
                Arrays.fill(out, at + got, at + got + run, v);
                got += run;
            } else {
                final long bytes = (head >>> 1) * width;
                final int many = (int) Math.min(n - got, (head >>> 1) * 8);
                if (((long) many * width + 7) / 8 > in.left()) {
                    throw new IllegalArgumentException("a page ends in the middle of its numbers");
                }
                unpack(b, in.at, width, many, out, at + got);
                // the last group may be cut short
                in.skip((int) Math.min(in.left(), bytes));
                got += many;
            }
        }
    }

    /** The same for numbers below 128, as bytes. */
    static void runs(byte[] b, int from, int end, int width, int n, byte[] out, int at) {
        final Bytes.In in = new Bytes.In(b, from, end - from);
        final int[] few = new int[1024];
        int got = 0;
        while (got < n) {
            final long head = in.varint();
            if ((head & 1) == 0) {
                final int v = width == 0 ? 0 : in.u1();
                final int run = (int) Math.min(n - got, head >>> 1);
                Arrays.fill(out, at + got, at + got + run, (byte) v);
                got += run;
            } else {
                final long bytes = (head >>> 1) * width;
                final int many = (int) Math.min(n - got, (head >>> 1) * 8);
                if (((long) many * width + 7) / 8 > in.left()) {
                    throw new IllegalArgumentException("a page ends in the middle of its levels");
                }
                for (int done = 0; done < many;) {
                    final int k = Math.min(few.length, many - done);
                    unpack(b, in.at + done / 8 * width, width, k, few, 0);
                    for (int i = 0; i < k; i++) {
                        out[at + got + done + i] = (byte) few[i];
                    }
                    done += k;
                }
                in.skip((int) Math.min(in.left(), bytes));
                got += many;
            }
        }
    }

    /** Numbers of so many bits one after another, the low bits first. */
    private static void unpack(byte[] b, int from, int width, int n, int[] out, int at) {
        final long mask = (1L << width) - 1;
        long bits = 0;
        int have = 0;
        int p = from;
        for (int i = 0; i < n; i++) {
            while (have < width) {
                bits |= (b[p++] & 0xFFL) << have;
                have += 8;
            }
            out[at + i] = (int) (bits & mask);
            bits >>>= width;
            have -= width;
        }
    }

    /** The old way of levels: the high bits first, without runs. */
    static void highFirst(byte[] b, int from, int width, int n, byte[] out, int at) {
        for (int i = 0; i < n; i++) {
            int v = 0;
            for (int k = 0; k < width; k++) {
                final int bit = i * width + k;
                v = v << 1 | b[from + (bit >> 3)] >> 7 - (bit & 7) & 1;
            }
            out[at + i] = (byte) v;
        }
    }

    /** Runs where a number comes eight times or more, packed groups elsewhere. */
    static void runs(Bytes.Out out, int[] v, int from, int n, int width) {
        final int end = from + n;
        int packed = from;
        int i = from;
        while (i < end) {
            int run = 1;
            while (i + run < end && v[i + run] == v[i]) {
                run++;
            }
            // numbers before the run are packed by eight: the run gives those that lack
            final int lack = (8 - (i - packed) % 8) % 8;
            if (run - lack >= 8) {
                pack(out, v, packed, i + lack - packed, width);
                out.varint((long) (run - lack) << 1);
                for (int k = 0; k < (width + 7) / 8; k++) {
                    out.u1(v[i] >> 8 * k);
                }
                packed = i + run;
            }
            i += run;
        }
        pack(out, v, packed, end - packed, width);
    }

    private static void pack(Bytes.Out out, int[] v, int from, int n, int width) {
        if (n == 0) {
            return;
        }
        final int groups = (n + 7) / 8;
        out.varint((long) groups << 1 | 1);
        long bits = 0;
        int have = 0;
        for (int i = 0; i < groups * 8; i++) {
            bits |= (i < n ? v[from + i] & 0xFFFFFFFFL : 0) << have;
            have += width;
            while (have >= 8) {
                out.u1((int) bits);
                bits >>>= 8;
                have -= 8;
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Differences
    // ------------------------------------------------------------------------------------------------------------------

    /** Integers as their differences, those of a block written from the smallest one in as few bits as they need. */
    static long[] differences(Bytes.In in) {
        final int block = (int) in.varint();
        final int minis = (int) in.varint();
        final int total = (int) in.varint();
        if (block <= 0 || minis <= 0 || block % minis != 0 || total < 0) {
            throw new IllegalArgumentException("a page of differences is damaged");
        }
        final long[] out = new long[total];
        long last = in.zigzag();
        if (total > 0) {
            out[0] = last;
        }
        final int per = block / minis;
        int got = 1;
        while (got < total) {
            final long least = in.zigzag();
            final byte[] widths = in.bytes(minis);
            for (int m = 0; m < minis && got < total; m++) {
                final int w = widths[m] & 0xFF;
                final int many = Math.min(per, total - got);
                if (w > 64 || ((long) many * w + 7) / 8 > in.left()) {
                    throw new IllegalArgumentException("a page of differences is damaged");
                }
                for (int i = 0; i < many; i++) {
                    last += least + bits(in.data, in.at, (long) i * w, w);
                    out[got++] = last;
                }
                in.skip((int) Math.min(in.left(), (long) per * w / 8));
            }
        }
        return out;
    }

    private static long bits(byte[] b, int from, long bit, int width) {
        if (width == 0) {
            return 0;
        }
        long v = 0;
        int have = -(int) (bit & 7);
        for (int p = from + (int) (bit >> 3); have < width; p++, have += 8) {
            final long x = b[p] & 0xFFL;
            v |= have < 0 ? x >> -have : x << have;
        }
        return width == 64 ? v : v & (1L << width) - 1;
    }

    static void differences(Bytes.Out out, long[] v, int from, int n, boolean narrow) {
        final int block = 128;
        final int minis = 4;
        out.varint(block).varint(minis).varint(n).zigzag(n == 0 ? 0 : v[from]);
        final long[] d = new long[block];
        for (int at = 1; at < n; at += block) {
            final int k = Math.min(block, n - at);
            long least = Long.MAX_VALUE;
            for (int i = 0; i < k; i++) {
                // integers of 32 bits have differences of 32 bits, whatever they overflow
                d[i] = narrow ? (int) (v[from + at + i] - v[from + at + i - 1]) : v[from + at + i] - v[from + at + i - 1];
                least = Math.min(least, d[i]);
            }
            out.zigzag(least);
            final int[] widths = new int[minis];
            for (int m = 0; m < minis; m++) {
                long all = 0;
                for (int i = m * 32; i < Math.min(k, m * 32 + 32); i++) {
                    all |= narrow ? d[i] - least & 0xFFFFFFFFL : d[i] - least;
                }
                widths[m] = 64 - Long.numberOfLeadingZeros(all);
                out.u1(widths[m]);
            }
            for (int m = 0; m < minis && m * 32 < k; m++) {
                final int w = widths[m];
                final byte[] packed = new byte[4 * w];
                for (int i = 0; i < 32 && m * 32 + i < k; i++) {
                    final long x = d[m * 32 + i] - least;
                    for (int s = 0; s < w; s++) {
                        final int bit = i * w + s;
                        packed[bit >> 3] |= (byte) ((x >>> s & 1) << (bit & 7));
                    }
                }
                out.bytes(packed);
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Bytes by weight
    // ------------------------------------------------------------------------------------------------------------------

    /** The first bytes of all numbers, then the second ones, and so on; back in order. */
    static byte[] gathered(byte[] b, int from, int n, int size) {
        final byte[] out = new byte[Math.multiplyExact(n, size)];
        for (int k = 0; k < size; k++) {
            for (int i = 0, p = from + k * n, q = k; i < n; i++, p++, q += size) {
                out[q] = b[p];
            }
        }
        return out;
    }

    static byte[] scattered(byte[] b, int from, int n, int size) {
        final byte[] out = new byte[Math.multiplyExact(n, size)];
        for (int k = 0; k < size; k++) {
            for (int i = 0, q = k * n, p = from + k; i < n; i++, q++, p += size) {
                out[q] = b[p];
            }
        }
        return out;
    }
}
