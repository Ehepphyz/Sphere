package com.sphere.core.sheaf;

import com.sphere.core.commands.components.rootview.XxHash64;
import java.util.Arrays;

/**
 * Zstandard compression. Repetitions are looked for with two tables, one of long and one of short beginnings; what repeats is
 * written as sequences in an entropy code fitted to each block, what does not in a Huffman code, and whatever would come out
 * larger than it went in is written as it is.
 */
final class Zstd {

    private static final int BLOCK = 1 << 17;

    private static final int[] LL_BASE = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 18, 20, 22, 24, 28, 32, 40, 48, 64, 128,
        256, 512, 1024, 2048, 4096, 8192, 16384, 32768, 65536};
    private static final int[] LL_BITS = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 3, 3, 4, 6, 7, 8, 9, 10, 11, 12,
        13, 14, 15, 16};
    private static final int[] ML_BASE = new int[53];
    private static final int[] ML_BITS = new int[53];

    static {
        // up to 34 a code each, then ranges that widen
        final int[] bits = {1, 1, 1, 1, 2, 2, 3, 3, 4, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
        for (int c = 0, base = 3; c < 53; c++) {
            ML_BITS[c] = c < 32 ? 0 : bits[c - 32];
            ML_BASE[c] = base;
            base += 1 << ML_BITS[c];
        }
    }

    private static final int[] LL_USUAL = {4, 3, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 2, 1, 1, 1, 1, 1,
        -1, -1, -1, -1};
    private static final int[] ML_USUAL = {1, 4, 3, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1, -1, -1};
    private static final int[] OF_USUAL = {1, 1, 1, 1, 1, 1, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1};

    private Zstd() {
    }

    static byte[] encode(byte[] src, int at, int n) {
        final Bytes.Out out = new Bytes.Out(64 + n / 2);
        out.i4(0xFD2FB528);
        // one segment with its size, and a checksum
        final int f = n < 256 ? 0 : n < 65792 ? 1 : 2;
        out.u1(f << 6 | 0x20 | 4);
        switch (f) {
            case 0 -> out.u1(n);
            case 1 -> out.u2(n - 256);
            default -> out.i4(n);
        }
        final Matches m = new Matches(src, at, n);
        int i = at;
        do {
            final int k = Math.min(BLOCK, at + n - i);
            block(out, m, i, k, i + k == at + n);
            i += k;
        } while (i < at + n);
        return out.i4((int) XxHash64.hash(src, at, n, 0)).done();
    }

    private static void header(Bytes.Out out, int type, int size, boolean last) {
        final int h = (last ? 1 : 0) | type << 1 | size << 3;
        out.u1(h).u1(h >> 8).u1(h >> 16);
    }

    private static void block(Bytes.Out out, Matches m, int at, int n, boolean last) {
        final byte[] src = m.src;
        boolean one = n > 0;
        for (int i = at + 1; i < at + n && one; i++) {
            one = src[i] == src[at];
        }
        if (one && n > 1) {
            header(out, 1, n, last);
            out.u1(src[at]);
            m.pass(at, n);
            return;
        }
        final int before = m.last;
        m.find(at, n);
        final Bytes.Out b = new Bytes.Out(n / 2 + 64);
        literals(b, m.literals, m.lits);
        sequences(b, m);
        if (b.size >= n) {
            // what the block changed of the distances is not known to who reads it
            m.last = before;
            header(out, 0, n, last);
            out.bytes(src, at, n);
        } else {
            header(out, 2, b.size, last);
            out.bytes(b.data, 0, b.size);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What repeats
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Matches {
        private static final int LONG = 17;
        private static final int SHORT = 16;
        final byte[] src;
        private final int start;
        private final int end;
        private final int[] far = new int[1 << LONG];
        private final int[] near = new int[1 << SHORT];
        /** The distance of the last repetition, which is written in no bit. */
        int last = 1;
        final byte[] literals = new byte[BLOCK];
        int lits;
        /** Of each sequence: the literals before it, how long it is, and its distance plus 3, or 1 for the last distance. */
        int[] ll = new int[1024];
        int[] ml = new int[1024];
        int[] of = new int[1024];
        int count;

        Matches(byte[] src, int at, int n) {
            this.src = src;
            this.start = at;
            this.end = at + n;
        }

        private static int hash8(long v) {
            return (int) (v * 0x9E3779B185EBCA87L >>> 64 - LONG);
        }

        private static int hash5(long v) {
            return (int) ((v << 24) * 0x9E3779B185EBCA87L >>> 64 - SHORT);
        }

        /** Places are kept from 1 on: 0 is none. */
        private void put(int i, long v) {
            far[hash8(v)] = i - start + 1;
            near[hash5(v)] = i - start + 1;
        }

        void pass(int at, int n) {
            for (int i = at; i < at + n && i + 8 <= end; i += 16) {
                put(i, Bytes.long8(src, i));
            }
        }

        void find(int at, int n) {
            lits = 0;
            count = 0;
            final int stop = at + n;
            int from = at;
            int i = at;
            while (i + 8 < stop) {
                final long v = Bytes.long8(src, i);
                final int a = far[hash8(v)] - 1 + start;
                final int b = near[hash5(v)] - 1 + start;
                put(i, v);
                int where = -1;
                int size = 0;
                if (i > from && i - last >= start && Bytes.int4(src, i - last) == (int) v) {
                    where = i - last;
                    size = length(where, i, stop);
                }
                if (size < 32 && a >= start && a < i && Bytes.long8(src, a) == v) {
                    final int m = length(a, i, stop);
                    if (m > size + 2) {
                        where = a;
                        size = m;
                    }
                }
                if (size < 6 && b >= start && b < i && Bytes.int4(src, b) == (int) v) {
                    final int m = length(b, i, stop);
                    if (m > Math.max(4, size + 1)) {
                        where = b;
                        size = m;
                    }
                }
                if (where < 0) {
                    i += 1 + (i - from >> 7);
                    continue;
                }
                // what comes before may repeat too
                while (i > from && where > start && src[i - 1] == src[where - 1]) {
                    i--;
                    where--;
                    size++;
                }
                add(i, from, size, i - where);
                for (int k = i + 1; k < i + size && k + 8 <= stop; k += size < 32 ? 2 : 8) {
                    put(k, Bytes.long8(src, k));
                }
                i += size;
                from = i;
            }
            System.arraycopy(src, from, literals, lits, stop - from);
            lits += stop - from;
        }

        private int length(int a, int b, int stop) {
            int n = 0;
            while (b + n + 8 <= stop) {
                final long d = Bytes.long8(src, a + n) ^ Bytes.long8(src, b + n);
                if (d != 0) {
                    return n + (Long.numberOfTrailingZeros(d) >> 3);
                }
                n += 8;
            }
            while (b + n < stop && src[a + n] == src[b + n]) {
                n++;
            }
            return n;
        }

        private void add(int i, int from, int size, int back) {
            if (count == ll.length) {
                ll = Arrays.copyOf(ll, 2 * count);
                ml = Arrays.copyOf(ml, 2 * count);
                of = Arrays.copyOf(of, 2 * count);
            }
            System.arraycopy(src, from, literals, lits, i - from);
            lits += i - from;
            ll[count] = i - from;
            ml[count] = size;
            of[count++] = back == last && i > from ? 1 : back + 3;
            last = back;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Bits, written forwards and read backwards
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Bits {
        private final Bytes.Out out;
        private long held;
        private int n;

        Bits(Bytes.Out out) {
            this.out = out;
        }

        void add(long v, int bits) {
            held |= (v & (1L << bits) - 1) << n;
            n += bits;
            while (n >= 8) {
                out.u1((int) held);
                held >>>= 8;
                n -= 8;
            }
        }

        /** A last bit says where they end. */
        void close() {
            add(1, 1);
            flush();
        }

        void flush() {
            if (n > 0) {
                out.u1((int) held);
                held = 0;
                n = 0;
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The entropy code of small alphabets
    // ------------------------------------------------------------------------------------------------------------------

    /** Symbols as moves between states, a frequent one costing less than a bit. */
    private static final class Fse {
        final int log;
        final int[] norm;
        private final int[] next;
        private final int[] bits;
        private final int[] find;

        Fse(int[] norm, int log) {
            this.log = log;
            this.norm = norm;
            final int size = 1 << log;
            final int[] symbol = new int[size];
            int high = size - 1;
            final int[] cumul = new int[norm.length + 1];
            for (int s = 0; s < norm.length; s++) {
                cumul[s + 1] = cumul[s] + Math.abs(norm[s]);
                if (norm[s] == -1) {
                    symbol[high--] = s;
                }
            }
            int p = 0;
            for (int s = 0; s < norm.length; s++) {
                for (int i = 0; i < norm[s]; i++) {
                    symbol[p] = s;
                    do {
                        p = p + (size >> 1) + (size >> 3) + 3 & size - 1;
                    } while (p > high);
                }
            }
            next = new int[size];
            final int[] at = cumul.clone();
            for (int u = 0; u < size; u++) {
                next[at[symbol[u]]++] = size + u;
            }
            bits = new int[norm.length];
            find = new int[norm.length];
            for (int s = 0; s < norm.length; s++) {
                final int k = Math.abs(norm[s]);
                if (k == 0) {
                    continue;
                }
                if (k == 1) {
                    bits[s] = (log << 16) - size;
                    find[s] = cumul[s] - 1;
                } else {
                    final int most = log - (31 - Integer.numberOfLeadingZeros(k - 1));
                    bits[s] = (most << 16) - (k << most);
                    find[s] = cumul[s] - k;
                }
            }
        }

        int start(int s) {
            final int n = bits[s] + (1 << 15) >> 16;
            return next[((n << 16) - bits[s] >> n) + find[s]];
        }

        int move(Bits out, int state, int s) {
            final int n = state + bits[s] >> 16;
            out.add(state, n);
            return next[(state >> n) + find[s]];
        }

        /** The bits a symbol costs, about, in 256ths. */
        static long cost(int[] counts, int[] norm, int log) {
            long all = 0;
            for (int s = 0; s < counts.length; s++) {
                if (counts[s] > 0) {
                    if (s >= norm.length || norm[s] == 0) {
                        return Long.MAX_VALUE;
                    }
                    all += (long) (counts[s] * 256.0 * (log - Math.log(Math.abs(norm[s])) / Math.log(2)));
                }
            }
            return all;
        }

        /** Counts brought to a total of 2^log, none that is there becoming 0. */
        static int[] normalize(int[] counts, int total, int log) {
            final int size = 1 << log;
            final int[] n = new int[counts.length];
            int sum = 0;
            int big = 0;
            for (int s = 0; s < n.length; s++) {
                if (counts[s] > 0) {
                    n[s] = Math.max(1, (int) Math.round((double) counts[s] * size / total));
                    sum += n[s];
                    big = counts[s] > counts[big] ? s : big;
                }
            }
            while (sum != size) {
                // the largest gives or takes what is over, others when it cannot
                int at = big;
                if (sum > size) {
                    for (int s = 0; s < n.length; s++) {
                        at = n[s] > n[at] ? s : at;
                    }
                    final int d = Math.min(sum - size, Math.max(1, n[at] / 4));
                    n[at] -= d;
                    sum -= d;
                } else {
                    n[at] += size - sum;
                    sum = size;
                }
            }
            return n;
        }

        void describe(Bytes.Out to) {
            final Bits out = new Bits(to);
            out.add(log - 5, 4);
            int left = (1 << log) + 1;
            int threshold = 1 << log;
            int width = log + 1;
            boolean zero = false;
            int s = 0;
            while (s < norm.length && left > 1) {
                if (zero) {
                    int start = s;
                    while (norm[s] == 0) {
                        s++;
                    }
                    while (s >= start + 3) {
                        start += 3;
                        out.add(3, 2);
                    }
                    out.add(s - start, 2);
                }
                int c = norm[s++];
                final int most = 2 * threshold - 1 - left;
                left -= Math.abs(c);
                c++;
                if (c >= threshold) {
                    c += most;
                }
                out.add(c, c < most ? width - 1 : width);
                zero = c == 1;
                while (left < threshold) {
                    width--;
                    threshold >>= 1;
                }
            }
            out.flush();
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Sequences
    // ------------------------------------------------------------------------------------------------------------------

    private static int code(int[] base, int v) {
        final int i = Arrays.binarySearch(base, v);
        return i >= 0 ? i : -i - 2;
    }

    private static void sequences(Bytes.Out out, Matches m) {
        final int n = m.count;
        if (n < 128) {
            out.u1(n);
        } else if (n < 0x7F00) {
            out.u1((n >> 8) + 128).u1(n);
        } else {
            out.u1(255).u2(n - 0x7F00);
        }
        if (n == 0) {
            return;
        }
        final int[] ll = new int[n];
        final int[] ml = new int[n];
        final int[] of = new int[n];
        for (int i = 0; i < n; i++) {
            ll[i] = m.ll[i] < 16 ? m.ll[i] : code(LL_BASE, m.ll[i]);
            ml[i] = m.ml[i] < 35 ? m.ml[i] - 3 : code(ML_BASE, m.ml[i]);
            of[i] = 31 - Integer.numberOfLeadingZeros(m.of[i]);
        }
        final int modes = out.size;
        out.u1(0);
        final Fse a = table(out, modes, 6, ll, 36, LL_USUAL, 6, 9);
        final Fse b = table(out, modes, 4, of, 32, OF_USUAL, 5, 8);
        final Fse c = table(out, modes, 2, ml, 53, ML_USUAL, 6, 9);
        final Bits bits = new Bits(out);
        int sm = c == null ? 0 : c.start(ml[n - 1]);
        int so = b == null ? 0 : b.start(of[n - 1]);
        int sl = a == null ? 0 : a.start(ll[n - 1]);
        for (int i = n - 1; i >= 0; i--) {
            if (i < n - 1) {
                so = b == null ? 0 : b.move(bits, so, of[i]);
                sm = c == null ? 0 : c.move(bits, sm, ml[i]);
                sl = a == null ? 0 : a.move(bits, sl, ll[i]);
            }
            bits.add(m.ll[i] - LL_BASE[ll[i]], LL_BITS[ll[i]]);
            bits.add(m.ml[i] - ML_BASE[ml[i]], ML_BITS[ml[i]]);
            bits.add(m.of[i], of[i]);
        }
        if (c != null) {
            bits.add(sm, c.log);
        }
        if (b != null) {
            bits.add(so, b.log);
        }
        if (a != null) {
            bits.add(sl, a.log);
        }
        bits.close();
    }

    /** The code of one kind of symbols, said in the block when it is not the usual one; null for one symbol all along. */
    private static Fse table(Bytes.Out out, int modes, int shift, int[] symbols, int kinds, int[] usual, int usualLog, int most) {
        final int[] counts = new int[kinds];
        int top = 0;
        int different = 0;
        for (int s : symbols) {
            different += counts[s]++ == 0 ? 1 : 0;
            top = Math.max(top, s);
        }
        final int n = symbols.length;
        final int[] have = Arrays.copyOf(counts, top + 1);
        if (different == 1 && n > 2) {
            out.data[modes] |= (byte) (1 << shift);
            out.u1(symbols[0]);
            return null;
        }
        final int log = Math.clamp(29 - Integer.numberOfLeadingZeros(n), Math.max(5, 33 - Integer.numberOfLeadingZeros(different)), most);
        final int[] norm = Fse.normalize(have, n, log);
        final Fse own = new Fse(norm, log);
        final Bytes.Out text = new Bytes.Out(64);
        own.describe(text);
        if (Fse.cost(have, usual, usualLog) <= Fse.cost(have, norm, log) + text.size * 8L * 256) {
            return new Fse(usual, usualLog);
        }
        out.data[modes] |= (byte) (2 << shift);
        out.bytes(text.data, 0, text.size);
        return own;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Literals
    // ------------------------------------------------------------------------------------------------------------------

    private static void literals(Bytes.Out out, byte[] lit, int n) {
        final int[] counts = new int[256];
        int top = 0;
        for (int i = 0; i < n; i++) {
            counts[lit[i] & 0xFF]++;
        }
        int most = 0;
        for (int s = 0; s < 256; s++) {
            top = counts[s] > 0 ? s : top;
            most = Math.max(most, counts[s]);
        }
        if (n > 0 && most == n) {
            size(out, 1, n);
            out.u1(lit[0]);
            return;
        }
        if (n >= 64 && most > n / 128) {
            final Bytes.Out b = new Bytes.Out(n);
            if (huffman(b, lit, n, counts, top) && b.size < n - n / 64) {
                final long regen = n;
                final long comp = b.size;
                final int format = n < 256 ? 0 : Math.max(n, b.size) < 1024 ? 1 : Math.max(n, b.size) < 16384 ? 2 : 3;
                final int width = format < 2 ? 10 : format == 2 ? 14 : 18;
                final long h = 2 | format << 2 | regen << 4 | comp << 4 + width;
                for (int i = 0; i < (format < 2 ? 3 : format + 2); i++) {
                    out.u1((int) (h >> 8 * i));
                }
                out.bytes(b.data, 0, b.size);
                return;
            }
        }
        size(out, 0, n);
        out.bytes(lit, 0, n);
    }

    private static void size(Bytes.Out out, int type, int n) {
        if (n < 32) {
            out.u1(type | n << 3);
        } else if (n < 4096) {
            out.u2(type | 1 << 2 | n << 4);
        } else {
            final int h = type | 3 << 2 | n << 4;
            out.u2(h).u1(h >> 16);
        }
    }

    private static boolean huffman(Bytes.Out out, byte[] lit, int n, int[] counts, int top) {
        final int[] length = lengths(counts, 11);
        int max = 0;
        for (int l : length) {
            max = Math.max(max, l);
        }
        final int[] weight = new int[top];
        for (int s = 0; s < top; s++) {
            weight[s] = length[s] == 0 ? 0 : max + 1 - length[s];
        }
        if (!weights(out, weight)) {
            return false;
        }
        final int[] per = new int[max + 2];
        for (int s = 0; s <= top; s++) {
            per[length[s]]++;
        }
        final int[] value = new int[max + 1];
        for (int l = max, min = 0; l > 0; l--) {
            value[l] = min;
            min = min + per[l] >> 1;
        }
        final int[] code = new int[256];
        for (int s = 0; s <= top; s++) {
            code[s] = length[s] == 0 ? 0 : value[length[s]]++;
        }
        if (n < 256) {
            stream(out, lit, 0, n, code, length);
            return true;
        }
        final int jump = out.size;
        out.zeros(6);
        final int part = (n + 3) / 4;
        for (int k = 0; k < 4; k++) {
            final int was = out.size;
            stream(out, lit, k * part, Math.min(n, (k + 1) * part), code, length);
            final int size = out.size - was;
            if (size > 0xFFFF) {
                return false;
            }
            if (k < 3) {
                out.data[jump + 2 * k] = (byte) size;
                out.data[jump + 2 * k + 1] = (byte) (size >> 8);
            }
        }
        return true;
    }

    private static void stream(Bytes.Out out, byte[] lit, int from, int to, int[] code, int[] length) {
        final Bits b = new Bits(out);
        for (int i = to - 1; i >= from; i--) {
            final int s = lit[i] & 0xFF;
            b.add(code[s], length[s]);
        }
        b.close();
    }

    /** The weights of all symbols but the last, which follows from them: in the entropy code when that is shorter, else in 4 bits each. */
    private static boolean weights(Bytes.Out out, int[] w) {
        final int[] counts = new int[13];
        int different = 0;
        int top = 0;
        for (int v : w) {
            different += counts[v]++ == 0 ? 1 : 0;
            top = Math.max(top, v);
        }
        if (w.length > 2 && different > 1) {
            final int log = Math.clamp(29 - Integer.numberOfLeadingZeros(w.length), 5, 6);
            final Fse f = new Fse(Fse.normalize(Arrays.copyOf(counts, top + 1), w.length, log), log);
            final Bytes.Out b = new Bytes.Out(128);
            f.describe(b);
            final Bits bits = new Bits(b);
            // two states take turns, the first the even places
            final int[] state = new int[2];
            final int n = w.length;
            state[n - 1 & 1] = f.start(w[n - 1]);
            state[n - 2 & 1] = f.start(w[n - 2]);
            for (int i = n - 3; i >= 0; i--) {
                state[i & 1] = f.move(bits, state[i & 1], w[i]);
            }
            bits.add(state[1], log);
            bits.add(state[0], log);
            bits.close();
            if (b.size < 128 && (b.size < (w.length + 1) / 2 || w.length > 128)) {
                out.u1(b.size).bytes(b.data, 0, b.size);
                return true;
            }
        }
        if (w.length > 128) {
            return false;
        }
        out.u1(127 + w.length);
        for (int i = 0; i < w.length; i += 2) {
            out.u1(w[i] << 4 | (i + 1 < w.length ? w[i + 1] : 0));
        }
        return true;
    }

    /** The lengths of the shortest code of which none is longer than a limit. */
    private static int[] lengths(int[] counts, int limit) {
        final int[] symbols = java.util.stream.IntStream.range(0, counts.length).filter(s -> counts[s] > 0).boxed()
            .sorted((a, b) -> counts[a] != counts[b] ? Integer.compare(counts[a], counts[b]) : Integer.compare(a, b)).mapToInt(i -> i).toArray();
        final int n = symbols.length;
        // pairs of the two lightest, level by level, no level deeper than the limit: the packages of each level
        long[] weights = new long[n];
        for (int i = 0; i < n; i++) {
            weights[i] = counts[symbols[i]];
        }
        final int[] uses = new int[n];
        final java.util.List<boolean[]> isLeaf = new java.util.ArrayList<>();
        long[] row = weights;
        boolean[] leaf = new boolean[n];
        Arrays.fill(leaf, true);
        isLeaf.add(leaf);
        for (int level = 1; level < limit; level++) {
            final int pairs = row.length / 2;
            final long[] merged = new long[n + pairs];
            leaf = new boolean[n + pairs];
            for (int i = 0, a = 0, b = 0; i < merged.length; i++) {
                final long pair = b < pairs ? row[2 * b] + row[2 * b + 1] : Long.MAX_VALUE;
                if (a < n && weights[a] <= pair) {
                    merged[i] = weights[a++];
                    leaf[i] = true;
                } else {
                    merged[i] = pair;
                    b++;
                }
            }
            row = merged;
            isLeaf.add(leaf);
        }
        int take = 2 * n - 2;
        for (int level = limit - 1; level >= 0 && take > 0; level--) {
            final boolean[] l = isLeaf.get(level);
            int leaves = 0;
            for (int i = 0; i < take; i++) {
                leaves += l[i] ? 1 : 0;
            }
            for (int i = 0; i < leaves; i++) {
                uses[i]++;
            }
            take = 2 * (take - leaves);
        }
        final int[] out = new int[counts.length];
        for (int i = 0; i < n; i++) {
            out[symbols[i]] = uses[i];
        }
        return out;
    }
}
