package com.sphere.core.sheaf;

/**
 * The 64-bit hash XXH3, which the newest files of ROOT are checked with. Short inputs are folded in one product, those up to 240
 * bytes in sixteen-byte steps, longer ones in eight sums of products over stripes of 64 bytes.
 */
final class Xxh3 {

    private static final long P32A = 0x9E3779B1L;
    private static final long P32B = 0x85EBCA77L;
    private static final long P32C = 0xC2B2AE3DL;
    private static final long A = 0x9E3779B185EBCA87L;
    private static final long B = 0xC2B2AE3D27D4EB4FL;
    private static final long C = 0x165667B19E3779F9L;
    private static final long D = 0x85EBCA77C2B2AE63L;
    private static final long E = 0x27D4EB2F165667C5L;

    /** The key everybody uses when none is chosen, eight bytes in each number. */
    private static final byte[] KEY = key(0xBE4BA423396CFEB8L, 0x1CAD21F72C81017CL, 0xDB979083E96DD4DEL, 0x1F67B3B7A4A44072L, 0x78E5C0CC4EE679CBL,
        0x2172FFCC7DD05A82L, 0x8E2443F7744608B8L, 0x4C263A81E69035E0L, 0xCB00C391BB52283CL, 0xA32E531B8B65D088L, 0x4EF90DA297486471L,
        0xD8ACDEA946EF1938L, 0x3F349CE33F76FAA8L, 0x1D4F0BC7C7BBDCF9L, 0x3159B4CD4BE0518AL, 0x647378D9C97E9FC8L, 0xC3EBD33483ACC5EAL,
        0xEB6313FAFFA081C5L, 0x49DAF0B751DD0D17L, 0x9E68D429265516D3L, 0xFCA1477D58BE162BL, 0xCE31D07AD1B8F88FL, 0x280416958F3ACB45L,
        0x7E404BBBCAFBD7AFL);

    private Xxh3() {
    }

    private static byte[] key(long... words) {
        final Bytes.Out o = new Bytes.Out(8 * words.length);
        for (long w : words) {
            o.i8(w);
        }
        return o.done();
    }

    private static long k(int at) {
        return Bytes.long8(KEY, at);
    }

    /** The two halves of a product of 128 bits in one. */
    private static long fold(long x, long y) {
        return x * y ^ Math.unsignedMultiplyHigh(x, y);
    }

    private static long mix(long h) {
        final long x = (h ^ h >>> 37) * 0x165667919E3779F9L;
        return x ^ x >>> 32;
    }

    private static long old(long h) {
        long x = (h ^ h >>> 33) * B;
        x = (x ^ x >>> 29) * C;
        return x ^ x >>> 32;
    }

    private static long pair(byte[] b, int at, int key) {
        return fold(Bytes.long8(b, at) ^ k(key), Bytes.long8(b, at + 8) ^ k(key + 8));
    }

    static long hash(byte[] b, int at, int n) {
        if (n <= 16) {
            return few(b, at, n);
        }
        final int end = at + n;
        if (n <= 240) {
            long h = n * A;
            if (n <= 128) {
                for (int i = (n - 1) / 32; i >= 0; i--) {
                    h += pair(b, at + 16 * i, 32 * i) + pair(b, end - 16 * (i + 1), 32 * i + 16);
                }
                return mix(h);
            }
            for (int i = 0; i < 8; i++) {
                h += pair(b, at + 16 * i, 16 * i);
            }
            h = mix(h);
            for (int i = 8; i < n / 16; i++) {
                h += pair(b, at + 16 * i, 16 * (i - 8) + 3);
            }
            return mix(h + pair(b, end - 16, 119));
        }
        final long[] s = {P32C, A, B, C, D, P32B, E, P32A};
        final int stripes = (KEY.length - 64) / 8;
        final int last = (n - 1) / 64;
        for (int i = 0; i < last; i++) {
            stripe(s, b, at + 64 * i, 8 * (i % stripes));
            if (i % stripes == stripes - 1) {
                for (int j = 0; j < 8; j++) {
                    s[j] = (s[j] ^ s[j] >>> 47 ^ k(KEY.length - 64 + 8 * j)) * P32A;
                }
            }
        }
        stripe(s, b, end - 64, KEY.length - 64 - 7);
        long h = n * A;
        for (int j = 0; j < 8; j += 2) {
            h += fold(s[j] ^ k(11 + 8 * j), s[j + 1] ^ k(19 + 8 * j));
        }
        return mix(h);
    }

    private static void stripe(long[] s, byte[] b, int at, int key) {
        for (int j = 0; j < 8; j++) {
            final long v = Bytes.long8(b, at + 8 * j);
            final long w = v ^ k(key + 8 * j);
            s[j ^ 1] += v;
            s[j] += (w & 0xFFFFFFFFL) * (w >>> 32);
        }
    }

    private static long few(byte[] b, int at, int n) {
        if (n > 8) {
            final long lo = Bytes.long8(b, at) ^ k(24) ^ k(32);
            final long hi = Bytes.long8(b, at + n - 8) ^ k(40) ^ k(48);
            return mix(n + Long.reverseBytes(lo) + hi + fold(lo, hi));
        }
        if (n >= 4) {
            final long v = (Bytes.int4(b, at + n - 4) & 0xFFFFFFFFL) + ((long) Bytes.int4(b, at) << 32) ^ k(8) ^ k(16);
            long h = (v ^ Long.rotateLeft(v, 49) ^ Long.rotateLeft(v, 24)) * 0x9FB21C651E98DF25L;
            h = (h ^ (h >>> 35) + n) * 0x9FB21C651E98DF25L;
            return h ^ h >>> 28;
        }
        if (n > 0) {
            final int v = (b[at] & 0xFF) << 16 | b[at + (n >> 1)] << 24 | b[at + n - 1] & 0xFF | n << 8;
            return old((v ^ Bytes.int4(KEY, 0) ^ Bytes.int4(KEY, 4)) & 0xFFFFFFFFL);
        }
        return old(k(56) ^ k(64));
    }
}
