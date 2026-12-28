package com.sphere.core.sheaf;

import java.util.Arrays;

/**
 * Reads bzip2 data: the characters of a block come back from their sorted rotations by following one permutation, after the
 * codes, the moves to the front and the runs are undone in a single pass. Files made of several streams are read whole.
 */
final class Bunzip {

    private static final long BLOCK = 0x314159265359L;
    private static final long END = 0x177245385090L;
    private static final int[] CRC = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int c = i << 24;
            for (int k = 0; k < 8; k++) {
                c = c << 1 ^ (c < 0 ? 0x04C11DB7 : 0);
            }
            CRC[i] = c;
        }
    }

    private final byte[] b;
    private final int end;
    private int at;
    private long bits;
    private int have;
    private final Grow.Bytes out = new Grow.Bytes();

    private Bunzip(byte[] b, int at, int n) {
        this.b = b;
        this.at = at;
        this.end = at + n;
    }

    static boolean is(byte[] b, int at, int n) {
        return n >= 14 && b[at] == 'B' && b[at + 1] == 'Z' && b[at + 2] == 'h' && b[at + 3] >= '1' && b[at + 3] <= '9';
    }

    static byte[] decode(byte[] b, int at, int n) {
        final Bunzip z = new Bunzip(b, at, n);
        z.streams();
        return z.out.array();
    }

    private static IllegalArgumentException damaged(String what) {
        return new IllegalArgumentException("the bzip2 data are damaged: " + what);
    }

    private long bits(int n) {
        while (have < n) {
            if (at >= end) {
                throw damaged("they end too early");
            }
            bits = bits << 8 | b[at++] & 0xFF;
            have += 8;
        }
        have -= n;
        return bits >>> have & (1L << n) - 1;
    }

    private void streams() {
        do {
            if (!is(b, at, end - at)) {
                throw damaged("no beginning of a stream at byte " + at);
            }
            final int size = (b[at + 3] - '0') * 100000;
            at += 4;
            int all = 0;
            for (long mark = bits(24) << 24 | bits(24); mark != END; mark = bits(24) << 24 | bits(24)) {
                if (mark != BLOCK) {
                    throw damaged("no beginning of a block before byte " + at);
                }
                final int said = (int) bits(32);
                final int got = block(size);
                if (said != got) {
                    throw damaged("the checksum of a block is not that of its bytes");
                }
                all = Integer.rotateLeft(all, 1) ^ got;
            }
            if ((int) bits(32) != all) {
                throw damaged("the checksum of a stream is not that of its bytes");
            }
            have = 0;
            // some writers fill what is left with zeros
            while (at < end && b[at] == 0) {
                at++;
            }
        } while (at < end);
    }

    /** The code lengths of a table as the first code, the first place and the symbols of each length. */
    private static final class Table {
        final int[] first = new int[22];
        final int[] place = new int[22];
        final int[] symbol;
        final int[] many = new int[22];
        /** For the first ten bits of what comes, the symbol and the length of a code that is no longer. */
        final short[] quick = new short[1 << QUICK];

        Table(int[] length) {
            for (int l : length) {
                many[l]++;
            }
            symbol = new int[length.length];
            int code = 0;
            int p = 0;
            for (int l = 1; l <= 20; l++) {
                first[l] = code;
                place[l] = p;
                for (int s = 0; s < length.length; s++) {
                    if (length[s] == l) {
                        symbol[p++] = s;
                    }
                }
                for (int k = 0; k < many[l] && l <= QUICK && first[l] + k < 1 << l; k++) {
                    final int from = first[l] + k << QUICK - l;
                    Arrays.fill(quick, from, from + (1 << QUICK - l), (short) (symbol[place[l] + k] << 5 | l));
                }
                code = code + many[l] << 1;
            }
        }
    }

    private static final int QUICK = 10;

    private int symbol(Table t) {
        while (have < 20 && at < end) {
            bits = bits << 8 | b[at++] & 0xFF;
            have += 8;
        }
        final int found = have < QUICK ? 0 : t.quick[(int) (bits >>> have - QUICK) & (1 << QUICK) - 1];
        if (found != 0) {
            have -= found & 31;
            return found >>> 5;
        }
        int code = 0;
        for (int l = 1; l <= 20; l++) {
            code = code << 1 | (int) bits(1);
            final int k = code - t.first[l];
            if (k < t.many[l]) {
                if (k < 0) {
                    break;
                }
                return t.symbol[t.place[l] + k];
            }
        }
        throw damaged("a code that no table has");
    }

    private int block(int size) {
        if (bits(1) != 0) {
            throw damaged("a block in the randomised form that no writer has used since 1997");
        }
        final int origin = (int) bits(24);
        // which bytes there are, sixteen of them at a time
        final int rows = (int) bits(16);
        final byte[] front = new byte[256];
        int used = 0;
        for (int i = 0; i < 16; i++) {
            if ((rows >> 15 - i & 1) != 0) {
                final int some = (int) bits(16);
                for (int j = 0; j < 16; j++) {
                    if ((some >> 15 - j & 1) != 0) {
                        front[used++] = (byte) (16 * i + j);
                    }
                }
            }
        }
        final int groups = (int) bits(3);
        final int selectors = (int) bits(15);
        if (used == 0 || groups < 2 || groups > 6 || selectors == 0) {
            throw damaged("a block without codes");
        }
        final byte[] which = new byte[selectors];
        final byte[] order = {0, 1, 2, 3, 4, 5};
        for (int i = 0; i < selectors; i++) {
            int k = 0;
            while (bits(1) != 0) {
                if (++k >= groups) {
                    throw damaged("a table of codes that is not there");
                }
            }
            final byte t = order[k];
            System.arraycopy(order, 0, order, 1, k);
            order[0] = t;
            which[i] = t;
        }
        final int symbols = used + 2;
        final Table[] tables = new Table[groups];
        for (int g = 0; g < groups; g++) {
            final int[] length = new int[symbols];
            int l = (int) bits(5);
            for (int s = 0; s < symbols; s++) {
                while (true) {
                    if (l < 1 || l > 20) {
                        throw damaged("a code of " + l + " bits");
                    }
                    if (bits(1) == 0) {
                        break;
                    }
                    l += bits(1) == 0 ? 1 : -1;
                }
                length[s] = l;
            }
            tables[g] = new Table(length);
        }
        // characters, runs of the one in front as numbers in base two with digits 1 and 2
        final int[] next = new int[size];
        final int[] many = new int[257];
        int n = 0;
        int run = 0;
        int digit = 1;
        for (int k = 0;; k++) {
            if (k / 50 >= selectors) {
                throw damaged("a block that does not end");
            }
            final int s = symbol(tables[which[k / 50]]);
            if (s <= 1) {
                run += digit << s;
                digit <<= 1;
                if (run > size) {
                    throw damaged("a block longer than it may be");
                }
                continue;
            }
            if (run > 0) {
                if (n + run > size) {
                    throw damaged("a block longer than it may be");
                }
                Arrays.fill(next, n, n + run, front[0] & 0xFF);
                many[(front[0] & 0xFF) + 1] += run;
                n += run;
                run = 0;
            }
            digit = 1;
            if (s == symbols - 1) {
                break;
            }
            if (n >= size) {
                throw damaged("a block longer than it may be");
            }
            final byte c = front[s - 1];
            System.arraycopy(front, 0, front, 1, s - 1);
            front[0] = c;
            next[n++] = c & 0xFF;
            many[(c & 0xFF) + 1]++;
        }
        if (origin >= n) {
            throw damaged("a block that begins nowhere");
        }
        for (int i = 0; i < 256; i++) {
            many[i + 1] += many[i];
        }
        // the place of the character after each one goes above its eight bits
        for (int i = 0; i < n; i++) {
            next[many[next[i] & 0xFF]++] |= i << 8;
        }
        int p = next[origin] >>> 8;
        int crc = -1;
        int last = -1;
        int same = 0;
        for (int i = 0; i < n; i++) {
            final int c = next[p] & 0xFF;
            p = next[p] >>> 8;
            if (same == 4) {
                // after four that are the same comes how many more there are
                for (int k = 0; k < c; k++) {
                    out.add(last);
                    crc = crc << 8 ^ CRC[crc >>> 24 ^ last];
                }
                same = 0;
                last = -1;
                continue;
            }
            same = c == last ? same + 1 : 1;
            last = c;
            out.add(c);
            crc = crc << 8 ^ CRC[crc >>> 24 ^ c];
        }
        return ~crc;
    }
}
