package com.sphere.core.sheaf;


import com.sphere.core.commands.components.rootview.XzBlock;
import com.sphere.core.commands.components.rootview.ZstdBlock;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;

/** The compressions columnar files use, both ways: gzip and deflate, Snappy, LZ4 as a block or in a frame, Zstandard. */
final class Codec {

    private Codec() {
    }

    /** The bytes back; {@code size} is how many there are, -1 when the file does not say. */
    static byte[] decode(String codec, byte[] src, int at, int n, int size) {
        try {
            return switch (codec) {
                case "none" -> Arrays.copyOfRange(src, at, at + n);
                case "gzip" -> gunzip(src, at, n, size);
                case "deflate" -> inflate(src, at, n, size);
                case "snappy" -> unsnap(src, at, n);
                case "lz4_raw" -> lz4Block(src, at, n, size);
                case "lz4" -> isFrame(src, at, n) ? lz4Frame(src, at, n, size) : isHadoop(src, at, n, size) ? hadoop(src, at, n, size)
                    : lz4Block(src, at, n, size);
                case "zstd" -> ZstdBlock.decode(src, at, n, size >= 0 ? size : zstdBound(src, at, n));
                case "bzip2" -> Bunzip.decode(src, at, n);
                case "xz" -> XzBlock.decodeAll(src, at, n, Integer.MAX_VALUE - 8, null);
                default -> throw new IllegalArgumentException("compression '" + codec + "' is not read here: gzip, deflate, snappy, lz4, zstd, bzip2, xz are");
            };
        } catch (DataFormatException | IOException | IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("the " + codec + " data are damaged" + (e.getMessage() == null ? "" : ": " + e.getMessage()), e);
        }
    }

    /** The compression some bytes begin like, or null. */
    static String found(byte[] b, int n) {
        return n >= 2 && (b[0] & 0xFF) == 0x1F && (b[1] & 0xFF) == 0x8B ? "gzip"
            : n >= 4 && Bytes.int4(b, 0) == 0xFD2FB528 ? "zstd" : n >= 4 && Bytes.int4(b, 0) == 0x184D2204 ? "lz4" : Bunzip.is(b, 0, n) ? "bzip2"
            : n >= 6 && XzBlock.isXz(b, 0, n) ? "xz" : null;
    }

    static byte[] encode(String codec, byte[] src, int at, int n) {
        return switch (codec) {
            case "none" -> Arrays.copyOfRange(src, at, at + n);
            case "gzip" -> gzip(src, at, n);
            case "deflate" -> deflate(src, at, n);
            case "snappy" -> snap(src, at, n);
            case "lz4" -> lz4Encode(src, at, n);
            case "lz4frame" -> lz4Frame(src, at, n);
            case "zstd" -> Zstd.encode(src, at, n);
            default -> throw new IllegalArgumentException("compression '" + codec + "' is not written here: none, gzip, snappy, lz4, zstd are");
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Deflate
    // ------------------------------------------------------------------------------------------------------------------

    private static byte[] gunzip(byte[] src, int at, int n, int size) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(src, at, n), 1 << 14)) {
            if (size < 0) {
                return in.readAllBytes();
            }
            final byte[] out = in.readNBytes(size);
            return out;
        }
    }

    private static byte[] inflate(byte[] src, int at, int n, int size) throws DataFormatException {
        try (Inflater f = new Inflater(true)) {
            f.setInput(src, at, n);
            byte[] out = new byte[size >= 0 ? size : Math.max(64, 4 * n)];
            int k = 0;
            while (!f.finished()) {
                if (k == out.length) {
                    out = Arrays.copyOf(out, Math.max(64, 2 * k));
                }
                final int m = f.inflate(out, k, out.length - k);
                if (m == 0 && !f.finished() && (f.needsInput() || f.needsDictionary())) {
                    throw new DataFormatException("they end too soon");
                }
                k += m;
            }
            return k == out.length ? out : Arrays.copyOf(out, k);
        }
    }

    private static byte[] deflate(byte[] src, int at, int n) {
        try (Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION, true)) {
            d.setInput(src, at, n);
            d.finish();
            byte[] out = new byte[64 + n / 2];
            int k = 0;
            while (!d.finished()) {
                if (k == out.length) {
                    out = Arrays.copyOf(out, 2 * k);
                }
                k += d.deflate(out, k, out.length - k);
            }
            return Arrays.copyOf(out, k);
        }
    }

    private static byte[] gzip(byte[] src, int at, int n) {
        final java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(src, at, n);
        final byte[] body = deflate(src, at, n);
        return new Bytes.Out(body.length + 18).u1(0x1F).u1(0x8B).u1(8).zeros(6).u1(255).bytes(body).i4((int) crc.getValue()).i4(n).done();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Snappy
    // ------------------------------------------------------------------------------------------------------------------

    private static byte[] unsnap(byte[] src, int at, int n) {
        final Bytes.In in = new Bytes.In(src, at, n);
        final byte[] out = new byte[Math.toIntExact(in.varint())];
        int k = 0;
        while (in.left() > 0) {
            final int tag = in.u1();
            int length;
            final int back;
            switch (tag & 3) {
                case 0 -> {
                    length = tag >> 2;
                    if (length >= 60) {
                        final int more = length - 59;
                        length = 0;
                        for (int i = 0; i < more; i++) {
                            length |= in.u1() << 8 * i;
                        }
                    }
                    length++;
                    System.arraycopy(src, in.at, out, k, length);
                    in.skip(length);
                    k += length;
                    continue;
                }
                case 1 -> {
                    length = (tag >> 2 & 7) + 4;
                    back = (tag >> 5) << 8 | in.u1();
                }
                case 2 -> {
                    length = (tag >> 2) + 1;
                    back = in.u2();
                }
                default -> {
                    length = (tag >> 2) + 1;
                    back = in.i4();
                }
            }
            copy(out, k, back, length);
            k += length;
        }
        if (k != out.length) {
            throw new IndexOutOfBoundsException(k + " bytes instead of " + out.length);
        }
        return out;
    }

    /** What was written so far back, again; it may overlap what is being written. */
    private static void copy(byte[] out, int at, int back, int length) {
        if (back <= 0 || back > at) {
            throw new IndexOutOfBoundsException("a repetition of what is not there");
        }
        if (back >= length) {
            System.arraycopy(out, at - back, out, at, length);
        } else {
            for (int i = 0; i < length; i++) {
                out[at + i] = out[at + i - back];
            }
        }
    }

    private static final int BITS = 14;

    private static int hash(int v) {
        return v * 0x9E3779B1 >>> 32 - BITS;
    }

    /** How long the bytes at two places are the same. */
    private static int same(byte[] src, int a, int b, int end) {
        int n = 0;
        while (b + n + 8 <= end) {
            final long d = Bytes.long8(src, a + n) ^ Bytes.long8(src, b + n);
            if (d != 0) {
                return n + (Long.numberOfTrailingZeros(d) >> 3);
            }
            n += 8;
        }
        while (b + n < end && src[a + n] == src[b + n]) {
            n++;
        }
        return n;
    }

    private static byte[] snap(byte[] src, int at, int n) {
        final Bytes.Out out = new Bytes.Out(32 + n / 2);
        out.varint(n);
        final int end = at + n;
        final int[] table = new int[1 << BITS];
        for (int start = at; start < end; start += 1 << 16) {
            // places are written in 16 bits: each piece of 64 KB stands alone
            final int stop = Math.min(end, start + (1 << 16));
            Arrays.fill(table, -1);
            int from = start;
            for (int i = start; i + 4 <= stop;) {
                final int v = Bytes.int4(src, i);
                final int h = hash(v);
                final int was = table[h];
                table[h] = i;
                if (was < 0 || Bytes.int4(src, was) != v) {
                    i += 1 + (i - from >> 5);
                    continue;
                }
                literal(out, src, from, i - from);
                int m = 4 + same(src, was + 4, i + 4, stop);
                final int back = i - was;
                i += m;
                from = i;
                while (m > 0) {
                    final int k = m > 64 ? m < 68 ? 60 : 64 : m;
                    if (k < 12 && k >= 4 && back < 2048) {
                        out.u1(1 | k - 4 << 2 | back >> 8 << 5).u1(back);
                    } else {
                        out.u1(2 | k - 1 << 2).u2(back);
                    }
                    m -= k;
                }
            }
            literal(out, src, from, stop - from);
        }
        return out.done();
    }

    private static void literal(Bytes.Out out, byte[] src, int from, int n) {
        if (n == 0) {
            return;
        }
        final int m = n - 1;
        if (m < 60) {
            out.u1(m << 2);
        } else if (m < 256) {
            out.u1(60 << 2).u1(m);
        } else {
            out.u1(61 << 2).u2(m);
        }
        out.bytes(src, from, n);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // LZ4
    // ------------------------------------------------------------------------------------------------------------------

    private static final int LZ4 = 0x184D2204;

    private static boolean isFrame(byte[] src, int at, int n) {
        return n >= 7 && Bytes.int4(src, at) == LZ4;
    }

    private static int big(byte[] b, int i) {
        return Integer.reverseBytes(Bytes.int4(b, i));
    }

    /** Blocks with their two sizes before them, high byte first. */
    private static boolean isHadoop(byte[] src, int at, int n, int size) {
        long whole = 0;
        int i = at;
        while (i + 8 <= at + n) {
            final int out = big(src, i);
            final int in = big(src, i + 4);
            if (out < 0 || in < 0 || i + 8L + in > at + n) {
                return false;
            }
            whole += out;
            i += 8 + in;
        }
        return i == at + n && whole == size;
    }

    private static byte[] hadoop(byte[] src, int at, int n, int size) throws IOException, DataFormatException {
        final byte[] out = new byte[size];
        int k = 0;
        for (int i = at; i < at + n;) {
            final int m = big(src, i);
            final byte[] b = lz4Block(src, i + 8, big(src, i + 4), m);
            System.arraycopy(b, 0, out, k, m);
            k += m;
            i += 8 + big(src, i + 4);
        }
        return out;
    }

    private static byte[] lz4Block(byte[] src, int at, int n, int size) throws IOException, DataFormatException {
        final byte[] out = new byte[size];
        final int k = unlz4(src, at, at + n, out, 0);
        if (k != size) {
            throw new IndexOutOfBoundsException(k + " bytes instead of " + size);
        }
        return out;
    }

    /** One block after what is there already, which it may refer to; where it ends. */
    private static int unlz4(byte[] src, int at, int end, byte[] out, int to) {
        int i = at;
        int k = to;
        while (i < end) {
            final int token = src[i++] & 0xFF;
            int lit = token >> 4;
            if (lit == 15) {
                int b;
                do {
                    b = src[i++] & 0xFF;
                    lit += b;
                } while (b == 255);
            }
            System.arraycopy(src, i, out, k, lit);
            i += lit;
            k += lit;
            if (i >= end) {
                break;
            }
            final int back = src[i] & 0xFF | (src[i + 1] & 0xFF) << 8;
            i += 2;
            int m = token & 15;
            if (m == 15) {
                int b;
                do {
                    b = src[i++] & 0xFF;
                    m += b;
                } while (b == 255);
            }
            m += 4;
            copy(out, k, back, m);
            k += m;
        }
        return k;
    }

    private static byte[] lz4Frame(byte[] src, int at, int n, int size) {
        final Bytes.In in = new Bytes.In(src, at, n);
        byte[] out = new byte[Math.max(0, size)];
        int k = 0;
        while (in.left() > 0) {
            in.skip(4);
            final int flags = in.u1();
            final int most = 1 << 8 + 2 * (in.u1() >> 4 & 7);
            if ((flags & 8) != 0) {
                final int whole = Math.toIntExact(in.i8());
                if (out.length < k + whole) {
                    out = Arrays.copyOf(out, k + whole);
                }
            }
            in.skip((flags & 1) != 0 ? 5 : 1);
            while (true) {
                final int b = in.i4();
                if (b == 0) {
                    break;
                }
                final int m = b & 0x7FFFFFFF;
                if (size < 0 && out.length < k + most) {
                    out = Arrays.copyOf(out, Math.max(k + most, 2 * out.length));
                }
                if (b < 0) {
                    System.arraycopy(src, in.at, out, k, m);
                    k += m;
                } else {
                    k = unlz4(src, in.at, in.at + m, out, k);
                }
                in.skip((flags & 16) != 0 ? m + 4 : m);
            }
            if ((flags & 4) != 0) {
                in.skip(4);
            }
        }
        return k == out.length ? out : Arrays.copyOf(out, k);
    }

    /** One block. */
    private static byte[] lz4Encode(byte[] src, int at, int n) {
        final Bytes.Out out = new Bytes.Out(32 + n / 2);
        final int end = at + n;
        final int[] table = new int[1 << BITS];
        Arrays.fill(table, -1);
        int from = at;
        // the last five bytes are always as they are, and nothing is looked for in the last twelve
        for (int i = at; i + 12 < end;) {
            final int v = Bytes.int4(src, i);
            final int h = hash(v);
            final int was = table[h];
            table[h] = i;
            if (was < 0 || i - was > 0xFFFF || Bytes.int4(src, was) != v) {
                i += 1 + (i - from >> 6);
                continue;
            }
            final int m = same(src, was + 4, i + 4, end - 5);
            token(out, src, from, i - from, m);
            out.u2(i - was);
            more(out, m);
            i += 4 + m;
            from = i;
        }
        token(out, src, from, end - from, 0);
        return out.done();
    }

    private static void token(Bytes.Out out, byte[] src, int from, int literals, int match) {
        out.u1(Math.min(15, literals) << 4 | Math.min(15, match));
        more(out, literals);
        out.bytes(src, from, literals);
    }

    private static void more(Bytes.Out out, int n) {
        if (n >= 15) {
            int left = n - 15;
            while (left >= 255) {
                out.u1(255);
                left -= 255;
            }
            out.u1(left);
        }
    }

    private static byte[] lz4Frame(byte[] src, int at, int n) {
        final Bytes.Out out = new Bytes.Out(32 + n / 2);
        out.i4(LZ4);
        final byte[] head = new Bytes.Out().u1(0x40 | 0x20 | 0x08).u1(7 << 4).i8(n).done();
        out.bytes(head).u1(xxh32(head, 0, head.length) >>> 8);
        for (int i = at; i < at + n; i += 1 << 22) {
            final int m = Math.min(1 << 22, at + n - i);
            final byte[] b = lz4Encode(src, i, m);
            if (b.length < m) {
                out.i4(b.length).bytes(b);
            } else {
                out.i4(m | 0x80000000).bytes(src, i, m);
            }
        }
        return out.i4(0).done();
    }

    /** The 32-bit XXH32 with seed 0. */
    static int xxh32(byte[] b, int at, int n) {
        final int p1 = 0x9E3779B1;
        final int p2 = 0x85EBCA77;
        final int p3 = 0xC2B2AE3D;
        final int p4 = 0x27D4EB2F;
        final int p5 = 0x165667B1;
        final int end = at + n;
        int i = at;
        int h;
        if (n >= 16) {
            final int[] v = {p1 + p2, p2, 0, -p1};
            for (; i + 16 <= end; i += 16) {
                for (int k = 0; k < 4; k++) {
                    v[k] = Integer.rotateLeft(v[k] + Bytes.int4(b, i + 4 * k) * p2, 13) * p1;
                }
            }
            h = Integer.rotateLeft(v[0], 1) + Integer.rotateLeft(v[1], 7) + Integer.rotateLeft(v[2], 12) + Integer.rotateLeft(v[3], 18);
        } else {
            h = p5;
        }
        h += n;
        for (; i + 4 <= end; i += 4) {
            h = Integer.rotateLeft(h + Bytes.int4(b, i) * p3, 17) * p4;
        }
        for (; i < end; i++) {
            h = Integer.rotateLeft(h + (b[i] & 0xFF) * p5, 11) * p1;
        }
        h = (h ^ h >>> 15) * p2;
        h = (h ^ h >>> 13) * p3;
        return h ^ h >>> 16;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Zstandard
    // ------------------------------------------------------------------------------------------------------------------

    /** The most bytes the frames may hold, from what their headers say. */
    private static int zstdBound(byte[] src, int at, int n) {
        final Bytes.In in = new Bytes.In(src, at, n);
        long all = 0;
        while (in.left() >= 5) {
            final int magic = in.i4();
            if ((magic & 0xFFFFFFF0) == 0x184D2A50) {
                in.skip(in.i4());
                continue;
            }
            final int d = in.u1();
            final boolean single = (d & 0x20) != 0;
            if (!single) {
                in.skip(1);
            }
            in.skip(new int[] {0, 1, 2, 4}[d & 3]);
            final int f = d >> 6;
            long size = -1;
            if (f == 0 && single) {
                size = in.u1();
            } else if (f == 1) {
                size = in.u2() + 256;
            } else if (f == 2) {
                size = in.i4() & 0xFFFFFFFFL;
            } else if (f == 3) {
                size = in.i8();
            }
            long bound = 0;
            boolean last = false;
            while (!last) {
                final int h = in.u1() | in.u2() << 8;
                last = (h & 1) != 0;
                final int type = h >> 1 & 3;
                bound += type == 2 ? 1 << 17 : h >> 3;
                in.skip(type == 1 ? 1 : h >> 3);
            }
            if ((d & 4) != 0) {
                in.skip(4);
            }
            all += size >= 0 ? size : bound;
        }
        return Math.toIntExact(all);
    }
}
