package com.sphere.core.sheaf;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * What a program of {@link Forth} reads from and writes to. A read that cannot be done says so and leaves everything as it was,
 * so that it can be tried again when there is more to read.
 */
final class Tape {

    private static final ValueLayout.OfShort SHORT = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfShort TROHS = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt TNI = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
    private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong GNOL = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;
    private static final int PIECE = 1024;

    private Tape() {
    }

    /** How numbers are written, with the method of {@link In} that reads one and its size when that is always the same. */
    enum Form {
        BOOL("bool", 1, false), INT8("i1", 1, false), INT16("i2", 2, false), INT32("i4", 4, false), INT64("i8", 8, false),
        UINT8("u1", 1, false), UINT16("u2", 2, false), UINT32("u4", 4, false), UINT64("i8", 8, false),
        FLOAT16("f2", 2, true), FLOAT32("f4", 4, true), FLOAT64("f8", 8, true),
        VARINT("varint", 0, false), ZIGZAG("zigzag", 0, false), BITS("bits", 0, false),
        TEXTINT("textInt", 0, false), TEXTFLOAT("textFloat", 0, true), QUOTED("quoted", 0, false);

        final String method;
        final int bytes;
        final boolean real;

        Form(String method, int bytes, boolean real) {
            this.method = method;
            this.bytes = bytes;
            this.real = real;
        }

        static Form of(DType t) {
            return switch (t.kind) {
                case BOOL -> BOOL;
                case INT8 -> INT8;
                case INT16 -> INT16;
                case INT32 -> INT32;
                case INT64, DATETIME, TIMEDELTA -> INT64;
                case UINT8 -> UINT8;
                case UINT16 -> UINT16;
                case UINT32 -> UINT32;
                case UINT64 -> UINT64;
                case FLOAT16 -> FLOAT16;
                case FLOAT32 -> FLOAT32;
                case FLOAT64 -> FLOAT64;
                default -> throw new IllegalArgumentException("no word reads or writes " + t.name());
            };
        }
    }

    /** What a word says of the numbers it reads: their form, the order of their bytes, and whether the stack says how many. */
    record Format(Form form, boolean big, boolean many, int bits) {

        /** The bytes one takes, 0 when that depends on what they are. */
        int bytes() {
            return form == Form.BITS ? (bits + 7) / 8 : form.bytes;
        }

        /** The method of {@link In} for it. */
        String method() {
            return big && form.bytes > 1 ? form.method + "b" : form.method;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Inputs
    // ------------------------------------------------------------------------------------------------------------------

    /** Bytes and a place in them. */
    static final class In {
        final String name;
        private MemorySegment data = MemorySegment.ofArray(new byte[0]);
        /** The next byte, and how many there are. */
        long at;
        long end;
        /** The bytes that were read and let go of before those there are. */
        private long gone;
        /** Why the last read could not be done. */
        Forth.Reason wrong;

        In(String name) {
            this.name = name;
        }

        void open(MemorySegment s) {
            data = s;
            at = 0;
            end = s.byteSize();
            gone = 0;
            wrong = null;
        }

        /** Goes on with what comes after; the bytes that were read are let go of. */
        void more(MemorySegment s) {
            final long rest = end - at;
            final byte[] all = new byte[Math.toIntExact(Math.addExact(rest, s.byteSize()))];
            MemorySegment.copy(data, BYTE, at, all, 0, (int) rest);
            MemorySegment.copy(s, BYTE, 0, all, (int) rest, all.length - (int) rest);
            final long before = gone + at;
            open(MemorySegment.ofArray(all));
            gone = before;
        }

        long left() {
            return end - at;
        }

        long length() {
            return gone + end;
        }

        long position() {
            return gone + at;
        }

        long atEnd() {
            return at == end ? -1 : 0;
        }

        boolean seek(long to) {
            if (to < gone || to > gone + end) {
                return false;
            }
            at = to - gone;
            return true;
        }

        boolean skip(long n) {
            if (n > end - at || n < -at) {
                return false;
            }
            at += n;
            return true;
        }

        void blanks() {
            while (at < end && blank(data.get(BYTE, at))) {
                at++;
            }
        }

        private static boolean blank(int c) {
            return c == ' ' || c == '\n' || c == '\r' || c == '\t';
        }

        /** The byte some places after the next one, -1 where there is none; the place stays the same. */
        long peek(long ahead) {
            return ahead < 0 || ahead >= end - at ? -1 : data.get(BYTE, at + ahead) & 0xff;
        }

        /** The first of some words that comes next, which is then read; -1 when none does. */
        long which(byte[][] words) {
            for (int k = 0; k < words.length; k++) {
                final byte[] w = words[k];
                if (w.length <= end - at) {
                    int i = 0;
                    while (i < w.length && data.get(BYTE, at + i) == w[i]) {
                        i++;
                    }
                    if (i == w.length) {
                        at += i;
                        return k;
                    }
                }
            }
            return -1;
        }

        // Numbers of a fixed size: that there is enough was looked at before. The names are those of the forms.

        long bool() {
            return data.get(BYTE, at++) != 0 ? 1 : 0;
        }

        long i1() {
            return data.get(BYTE, at++);
        }

        long u1() {
            return data.get(BYTE, at++) & 0xff;
        }

        long i2() {
            final short v = data.get(SHORT, at);
            at += 2;
            return v;
        }

        long i2b() {
            final short v = data.get(TROHS, at);
            at += 2;
            return v;
        }

        long u2() {
            return i2() & 0xffff;
        }

        long u2b() {
            return i2b() & 0xffff;
        }

        long i4() {
            final int v = data.get(INT, at);
            at += 4;
            return v;
        }

        long i4b() {
            final int v = data.get(TNI, at);
            at += 4;
            return v;
        }

        long u4() {
            return i4() & 0xffffffffL;
        }

        long u4b() {
            return i4b() & 0xffffffffL;
        }

        long i8() {
            final long v = data.get(LONG, at);
            at += 8;
            return v;
        }

        long i8b() {
            final long v = data.get(GNOL, at);
            at += 8;
            return v;
        }

        double f2() {
            return Float.float16ToFloat((short) i2());
        }

        double f2b() {
            return Float.float16ToFloat((short) i2b());
        }

        double f4() {
            return Float.intBitsToFloat((int) i4());
        }

        double f4b() {
            return Float.intBitsToFloat((int) i4b());
        }

        double f8() {
            return Double.longBitsToDouble(i8());
        }

        double f8b() {
            return Double.longBitsToDouble(i8b());
        }

        /** A number of some bits; the next one starts at a whole byte again. */
        long bits(int n, boolean big) {
            final long v = bits(at, 0, n, big);
            at += (n + 7) / 8;
            return v;
        }

        /** The bits from a place on: the first is the lowest of its byte and of the number, or the highest of both. */
        private long bits(long from, long bit, int n, boolean big) {
            long p = from + (bit >>> 3);
            int skip = (int) (bit & 7);
            if (n + skip <= 64 && p + 8 <= data.byteSize()) {
                return big ? data.get(GNOL, p) << skip >>> 64 - n : data.get(LONG, p) << 64 - n - skip >>> 64 - n;
            }
            long v = 0;
            for (int got = 0; got < n; p++, skip = 0) {
                final int b = data.get(BYTE, p) & 0xff;
                final int some = Math.min(8 - skip, n - got);
                if (big) {
                    v = v << some | b >>> 8 - skip - some & (1 << some) - 1;
                } else {
                    v |= (long) (b >>> skip & (1 << some) - 1) << got;
                }
                got += some;
            }
            return v;
        }

        // Numbers that say themselves how long they are

        private long fail(Forth.Reason why) {
            wrong = why;
            return 0;
        }

        /** Seven bits in each byte, the lowest first, as long as the eighth is set: ten bytes at most make 64 bits. */
        long varint() {
            long v = 0;
            long p = at;
            for (int shift = 0; shift < 64; shift += 7) {
                if (p >= end) {
                    return fail(Forth.Reason.READ_BEYOND);
                }
                final byte b = data.get(BYTE, p++);
                v |= (long) (b & 0x7f) << shift;
                if (b >= 0) {
                    if (shift == 63 && b > 1) {
                        break;
                    }
                    at = p;
                    return v;
                }
            }
            return fail(Forth.Reason.VARINT_TOO_BIG);
        }

        /** The same with the sign in the lowest bit. */
        long zigzag() {
            final long v = varint();
            return v >>> 1 ^ -(v & 1);
        }

        private int peekAt(long p) {
            return p < end ? data.get(BYTE, p) : -1;
        }

        private static boolean digit(int c) {
            return c >= '0' && c <= '9';
        }

        long textInt() {
            long p = at;
            final boolean minus = peekAt(p) == '-';
            if (minus || peekAt(p) == '+') {
                p++;
            }
            if (!digit(peekAt(p))) {
                return fail(p >= end ? Forth.Reason.READ_BEYOND : Forth.Reason.TEXT_NUMBER_MISSING);
            }
            // counted downwards, since there is one more number below 0 than above
            long v = 0;
            for (; digit(peekAt(p)); p++) {
                final int d = peekAt(p) - '0';
                if (v < Long.MIN_VALUE / 10 || v * 10 < Long.MIN_VALUE + d) {
                    return fail(Forth.Reason.TEXT_NUMBER_TOO_BIG);
                }
                v = v * 10 - d;
            }
            if (!minus && v == Long.MIN_VALUE) {
                return fail(Forth.Reason.TEXT_NUMBER_TOO_BIG);
            }
            at = p;
            return minus ? v : -v;
        }

        /** The double nearest to a number in digits; also {@code nan} and {@code inf}. */
        double textFloat() {
            long p = at;
            final boolean minus = peekAt(p) == '-';
            if (minus || peekAt(p) == '+') {
                p++;
            }
            final long from = p;
            long w = 0;
            int digits = 0;
            int power = 0;
            boolean any = false;
            boolean point = false;
            while (true) {
                final int c = peekAt(p);
                if (c == '.' && !point) {
                    point = true;
                } else if (digit(c)) {
                    any = true;
                    if (digits > 0 || c != '0') {
                        digits++;
                        w = digits <= 19 ? w * 10 + c - '0' : w;
                    }
                    power -= point ? 1 : 0;
                } else {
                    break;
                }
                p++;
            }
            if (!any) {
                return word(from, minus);
            }
            if ((peekAt(p) | 32) == 'e') {
                long q = p + 1;
                final boolean down = peekAt(q) == '-';
                if (down || peekAt(q) == '+') {
                    q++;
                }
                if (digit(peekAt(q))) {
                    int e = 0;
                    for (; digit(peekAt(q)); q++) {
                        e = Math.min(100_000, e * 10 + peekAt(q) - '0');
                    }
                    power += down ? -e : e;
                    p = q;
                }
            }
            double v = digits <= 19 ? Decimal.of(w, power) : Double.NaN;
            if (v != v) {
                v = Double.parseDouble(text(from, p));
            }
            at = p;
            return minus ? -v : v;
        }

        private String text(long from, long to) {
            return new String(data.asSlice(from, to - from).toArray(BYTE), StandardCharsets.ISO_8859_1);
        }

        private double word(long from, boolean minus) {
            final String s = text(from, Math.min(end, from + 8)).toLowerCase(java.util.Locale.ROOT);
            final double v;
            if (s.startsWith("nan")) {
                at = from + 3;
                v = Double.NaN;
            } else if (s.startsWith("inf")) {
                at = from + (s.startsWith("infinity") ? 8 : 3);
                v = Double.POSITIVE_INFINITY;
            } else {
                return fail(from >= end ? Forth.Reason.READ_BEYOND : Forth.Reason.TEXT_NUMBER_MISSING);
            }
            return minus ? -v : v;
        }

        /** A text between quotes, what is escaped in it as in JSON, to bytes; its length, or -1 when there is none. */
        long quoted(Out y) {
            if (at >= end) {
                fail(Forth.Reason.READ_BEYOND);
                return -1;
            }
            if (data.get(BYTE, at) != '"') {
                fail(Forth.Reason.QUOTED_STRING_MISSING);
                return -1;
            }
            final int before = y.n;
            long p = at + 1;
            while (true) {
                // what needs no looking at goes at once
                long q = p;
                while (q < end && data.get(BYTE, q) != '"' && data.get(BYTE, q) != '\\') {
                    q++;
                }
                final int n = Math.toIntExact(q - p);
                y.room(n);
                MemorySegment.copy(data, BYTE, p, y.store, y.n, n);
                y.n += n;
                if (q >= end) {
                    fail(Forth.Reason.READ_BEYOND);
                    break;
                }
                p = q + 1;
                if (data.get(BYTE, q) == '"') {
                    at = p;
                    return y.n - before;
                }
                p = escaped(p, y);
                if (p < 0) {
                    break;
                }
            }
            y.n = before;
            return -1;
        }

        /** What stands for a character after a backslash; the place after it, or -1. */
        private long escaped(long p, Out y) {
            final int c = peekAt(p);
            final int plain = switch (c) {
                case '"', '\\', '/' -> c;
                case 'b' -> '\b';
                case 'f' -> '\f';
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                default -> -1;
            };
            if (plain >= 0) {
                y.room(1);
                ((byte[]) y.store)[y.n++] = (byte) plain;
                return p + 1;
            }
            int u = c == 'u' ? hex(p + 1) : -1;
            long next = p + 5;
            if (u >= 0xd800 && u < 0xdc00 && peekAt(next) == '\\' && peekAt(next + 1) == 'u') {
                final int low = hex(next + 2);
                u = low >= 0xdc00 && low < 0xe000 ? 0x10000 + (u - 0xd800 << 10) + low - 0xdc00 : -1;
                next += 6;
            }
            if (u < 0 || u >= 0xd800 && u < 0xe000) {
                fail(end - p < 11 ? Forth.Reason.READ_BEYOND : Forth.Reason.QUOTED_STRING_MISSING);
                return -1;
            }
            final byte[] b = Character.toString(u).getBytes(StandardCharsets.UTF_8);
            y.room(b.length);
            System.arraycopy(b, 0, y.store, y.n, b.length);
            y.n += b.length;
            return next;
        }

        private int hex(long p) {
            int v = 0;
            for (int i = 0; i < 4; i++) {
                final int d = Character.digit(peekAt(p + i), 16);
                if (d < 0) {
                    return -1;
                }
                v = v << 4 | d;
            }
            return v;
        }

        /** One number that is not real, of any form; {@link #wrong} says why when there is none. */
        long whole(Format f) {
            if (f.bytes() > end - at) {
                return fail(Forth.Reason.READ_BEYOND);
            }
            return switch (f.form) {
                case BOOL -> bool();
                case INT8 -> i1();
                case INT16 -> f.big ? i2b() : i2();
                case INT32 -> f.big ? i4b() : i4();
                case INT64, UINT64 -> f.big ? i8b() : i8();
                case UINT8 -> u1();
                case UINT16 -> f.big ? u2b() : u2();
                case UINT32 -> f.big ? u4b() : u4();
                case VARINT -> varint();
                case ZIGZAG -> zigzag();
                case BITS -> bits(f.bits, f.big);
                case TEXTINT -> textInt();
                default -> throw new IllegalStateException(f.form.name());
            };
        }

        double real(Format f) {
            if (f.bytes() > end - at) {
                return fail(Forth.Reason.READ_BEYOND);
            }
            return switch (f.form) {
                case FLOAT16 -> f.big ? f2b() : f2();
                case FLOAT32 -> f.big ? f4b() : f4();
                case FLOAT64 -> f.big ? f8b() : f8();
                case TEXTFLOAT -> textFloat();
                default -> throw new IllegalStateException(f.form.name());
            };
        }

        /** Numbers of a fixed size a step apart, from a place on. */
        private void fill(long from, long step, Format f, long[] out, int n) {
            long p = from;
            switch (f.form) {
                case BOOL -> {
                    for (int i = 0; i < n; i++, p += step) {
                        out[i] = data.get(BYTE, p) != 0 ? 1 : 0;
                    }
                }
                case INT8, UINT8 -> {
                    final int mask = f.form == Form.INT8 ? -1 : 0xff;
                    for (int i = 0; i < n; i++, p += step) {
                        out[i] = data.get(BYTE, p) & mask;
                    }
                }
                case INT16, UINT16 -> {
                    final ValueLayout.OfShort l = f.big ? TROHS : SHORT;
                    final int mask = f.form == Form.INT16 ? -1 : 0xffff;
                    for (int i = 0; i < n; i++, p += step) {
                        out[i] = data.get(l, p) & mask;
                    }
                }
                case INT32, UINT32 -> {
                    final ValueLayout.OfInt l = f.big ? TNI : INT;
                    final long mask = f.form == Form.INT32 ? -1 : 0xffffffffL;
                    for (int i = 0; i < n; i++, p += step) {
                        out[i] = data.get(l, p) & mask;
                    }
                }
                case INT64, UINT64 -> {
                    final ValueLayout.OfLong l = f.big ? GNOL : LONG;
                    for (int i = 0; i < n; i++, p += step) {
                        out[i] = data.get(l, p);
                    }
                }
                default -> throw new IllegalStateException(f.form.name());
            }
        }

        private void fill(long from, long step, Format f, double[] out, int n) {
            long p = from;
            switch (f.form) {
                case FLOAT16 -> {
                    final ValueLayout.OfShort l = f.big ? TROHS : SHORT;
                    for (int i = 0; i < n; i++, p += step) {
                        out[i] = Float.float16ToFloat(data.get(l, p));
                    }
                }
                case FLOAT32 -> {
                    final ValueLayout.OfInt l = f.big ? TNI : INT;
                    for (int i = 0; i < n; i++, p += step) {
                        out[i] = Float.intBitsToFloat(data.get(l, p));
                    }
                }
                case FLOAT64 -> {
                    final ValueLayout.OfLong l = f.big ? GNOL : LONG;
                    for (int i = 0; i < n; i++, p += step) {
                        out[i] = Double.longBitsToDouble(data.get(l, p));
                    }
                }
                default -> throw new IllegalStateException(f.form.name());
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Outputs
    // ------------------------------------------------------------------------------------------------------------------

    /** Numbers of one type, one after another. */
    static final class Out {
        final String name;
        final DType type;
        final Form form;
        Object store;
        int n;
        private int room;

        Out(String name, DType type) {
            this.name = name;
            this.type = type;
            this.form = Form.of(type);
            clear();
        }

        void clear() {
            room = 16;
            store = type.store(room);
            n = 0;
        }

        /** The numbers there are; those that are written later do not change them. */
        Column column() {
            final Object a = type.store(n);
            System.arraycopy(store, 0, a, 0, n);
            return Column.of(type, a);
        }

        /** Makes sure there is room for some more. */
        void room(int more) {
            if (more > room - n) {
                if (more > Integer.MAX_VALUE - 8 - n) {
                    throw Spans.tooMany();
                }
                room = (int) Math.min(Integer.MAX_VALUE - 8L, Math.max(n + (long) more, room * 2L));
                final Object a = type.store(room);
                System.arraycopy(store, 0, a, 0, n);
                store = a;
            }
        }

        /** The part of the name of the methods below that is for its type. */
        String letter() {
            return switch (form) {
                case BOOL -> "Bool";
                case INT8, UINT8 -> "1";
                case INT16, UINT16 -> "2";
                case INT32, UINT32 -> "4";
                case INT64 -> "8";
                case UINT64 -> "U8";
                case FLOAT16 -> "F2";
                case FLOAT32 -> "F4";
                default -> "F8";
            };
        }

        boolean real() {
            return form.real;
        }

        void put(long v) {
            switch (form) {
                case BOOL -> putBool(this, v);
                case INT8, UINT8 -> put1(this, v);
                case INT16, UINT16 -> put2(this, v);
                case INT32, UINT32 -> put4(this, v);
                case INT64, UINT64 -> put8(this, v);
                case FLOAT16 -> putF2(this, v);
                case FLOAT32 -> putF4(this, v);
                default -> putF8(this, v);
            }
        }

        void put(double v) {
            switch (form) {
                case BOOL -> putBool(this, v);
                case INT8, UINT8 -> put1(this, v);
                case INT16, UINT16 -> put2(this, v);
                case INT32, UINT32 -> put4(this, v);
                case INT64, UINT64 -> put8(this, v);
                case FLOAT16 -> putF2(this, v);
                case FLOAT32 -> putF4(this, v);
                default -> putF8(this, v);
            }
        }

        /** The last number and another one, together one more; the last of none is 0. */
        void add(long v) {
            if (n == 0) {
                put(v);
                return;
            }
            switch (form) {
                case BOOL -> put(((byte[]) store)[n - 1] != 0 || v != 0 ? 1 : 0);
                case INT8, UINT8 -> put(((byte[]) store)[n - 1] + v);
                case INT16, UINT16 -> put(((short[]) store)[n - 1] + v);
                case INT32, UINT32 -> put(((int[]) store)[n - 1] + v);
                case INT64, UINT64 -> put(((long[]) store)[n - 1] + v);
                case FLOAT16 -> put((double) Float.float16ToFloat(((short[]) store)[n - 1]) + v);
                case FLOAT32 -> put((double) ((float[]) store)[n - 1] + v);
                default -> put(((double[]) store)[n - 1] + v);
            }
        }

        /** The last number again, some times. */
        boolean repeat(long times) {
            if (times <= 0) {
                return true;
            }
            if (n == 0) {
                return false;
            }
            if (times > Integer.MAX_VALUE) {
                throw Spans.tooMany();
            }
            final int k = (int) times;
            room(k);
            switch (store) {
                case byte[] a -> Arrays.fill(a, n, n + k, a[n - 1]);
                case short[] a -> Arrays.fill(a, n, n + k, a[n - 1]);
                case int[] a -> Arrays.fill(a, n, n + k, a[n - 1]);
                case long[] a -> Arrays.fill(a, n, n + k, a[n - 1]);
                case float[] a -> Arrays.fill(a, n, n + k, a[n - 1]);
                default -> Arrays.fill((double[]) store, n, n + k, ((double[]) store)[n - 1]);
            }
            n += k;
            return true;
        }

        /** Forgets the last numbers. */
        boolean rewind(long k) {
            if (k < 0 || k > n) {
                return false;
            }
            n -= (int) k;
            return true;
        }

        private void all(long[] v, int k, boolean unsigned) {
            switch (form) {
                case BOOL -> {
                    final byte[] a = (byte[]) store;
                    for (int i = 0; i < k; i++) {
                        a[n + i] = (byte) (v[i] != 0 ? 1 : 0);
                    }
                }
                case INT8, UINT8 -> {
                    final byte[] a = (byte[]) store;
                    for (int i = 0; i < k; i++) {
                        a[n + i] = (byte) v[i];
                    }
                }
                case INT16, UINT16 -> {
                    final short[] a = (short[]) store;
                    for (int i = 0; i < k; i++) {
                        a[n + i] = (short) v[i];
                    }
                }
                case INT32, UINT32 -> {
                    final int[] a = (int[]) store;
                    for (int i = 0; i < k; i++) {
                        a[n + i] = (int) v[i];
                    }
                }
                case INT64, UINT64 -> System.arraycopy(v, 0, store, n, k);
                default -> {
                    for (int i = 0; i < k; i++) {
                        if (unsigned) {
                            putUnsigned(this, v[i]);
                        } else {
                            put(v[i]);
                        }
                    }
                    return;
                }
            }
            n += k;
        }

        private void all(double[] v, int k) {
            switch (form) {
                case FLOAT32 -> {
                    final float[] a = (float[]) store;
                    for (int i = 0; i < k; i++) {
                        a[n + i] = (float) v[i];
                    }
                }
                case FLOAT64 -> System.arraycopy(v, 0, store, n, k);
                default -> {
                    for (int i = 0; i < k; i++) {
                        put(v[i]);
                    }
                    return;
                }
            }
            n += k;
        }
    }

    // One number to an output whose type is known: what compiled programs call

    static void putBool(Out o, long v) {
        o.room(1);
        ((byte[]) o.store)[o.n++] = (byte) (v != 0 ? 1 : 0);
    }

    static void putBool(Out o, double v) {
        putBool(o, v != 0 ? 1L : 0L);
    }

    static void put1(Out o, long v) {
        o.room(1);
        ((byte[]) o.store)[o.n++] = (byte) v;
    }

    static void put1(Out o, double v) {
        put1(o, Column.toWhole(v, o.type));
    }

    static void put2(Out o, long v) {
        o.room(1);
        ((short[]) o.store)[o.n++] = (short) v;
    }

    static void put2(Out o, double v) {
        put2(o, Column.toWhole(v, o.type));
    }

    static void put4(Out o, long v) {
        o.room(1);
        ((int[]) o.store)[o.n++] = (int) v;
    }

    static void put4(Out o, double v) {
        put4(o, Column.toWhole(v, o.type));
    }

    static void put8(Out o, long v) {
        o.room(1);
        ((long[]) o.store)[o.n++] = v;
    }

    static void put8(Out o, double v) {
        put8(o, Column.toWhole(v, o.type));
    }

    static void putU8(Out o, long v) {
        put8(o, v);
    }

    static void putU8(Out o, double v) {
        put8(o, v);
    }

    static void putF2(Out o, long v) {
        o.room(1);
        ((short[]) o.store)[o.n++] = Float.floatToFloat16((float) v);
    }

    static void putF2(Out o, double v) {
        o.room(1);
        ((short[]) o.store)[o.n++] = Float.floatToFloat16((float) v);
    }

    static void putF4(Out o, long v) {
        o.room(1);
        ((float[]) o.store)[o.n++] = v;
    }

    static void putF4(Out o, double v) {
        o.room(1);
        ((float[]) o.store)[o.n++] = (float) v;
    }

    static void putF8(Out o, long v) {
        o.room(1);
        ((double[]) o.store)[o.n++] = v;
    }

    static void putF8(Out o, double v) {
        o.room(1);
        ((double[]) o.store)[o.n++] = v;
    }

    /** An integer of 64 bits without a sign to an output of real numbers. */
    static void putUnsigned(Out o, long v) {
        o.put(Arith.unsignedToDouble(v));
    }

    /** A sum so far and another number, for the outputs that say where lists end. */
    static void add8(Out o, long v) {
        put8(o, o.n == 0 ? v : ((long[]) o.store)[o.n - 1] + v);
    }

    static void add4(Out o, long v) {
        put4(o, o.n == 0 ? v : ((int[]) o.store)[o.n - 1] + v);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Many at once
    // ------------------------------------------------------------------------------------------------------------------

    /** Numbers of a fixed size, a step apart, to an output that has room for them. The place in the input stays the same. */
    static void copy(In x, long from, long step, Format f, Out y, int n) {
        y.room(n);
        if (step == f.form.bytes && f.form == y.form && f.form != Form.BOOL) {
            final ValueLayout l = switch (f.form.bytes) {
                case 1 -> BYTE;
                case 2 -> f.big ? TROHS : SHORT;
                case 4 -> y.form == Form.FLOAT32 ? ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(order(f)) : f.big ? TNI : INT;
                default -> y.form == Form.FLOAT64 ? ValueLayout.JAVA_DOUBLE_UNALIGNED.withOrder(order(f)) : f.big ? GNOL : LONG;
            };
            MemorySegment.copy(x.data, l, from, y.store, y.n, n);
            y.n += n;
            return;
        }
        final long[] whole = f.form.real ? null : new long[Math.min(n, PIECE)];
        final double[] real = f.form.real ? new double[Math.min(n, PIECE)] : null;
        for (int i = 0; i < n; i += PIECE) {
            final int k = Math.min(PIECE, n - i);
            if (f.form.real) {
                x.fill(from + i * step, step, f, real, k);
                y.all(real, k);
            } else {
                x.fill(from + i * step, step, f, whole, k);
                y.all(whole, k, f.form == Form.UINT64);
            }
        }
    }

    private static ByteOrder order(Format f) {
        return f.big ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN;
    }

    /** One number to an output, whatever they are. */
    private static boolean one(In x, Format f, Out y) {
        x.wrong = null;
        if (f.form.real) {
            final double v = x.real(f);
            if (x.wrong == null) {
                y.put(v);
            }
        } else {
            final long v = x.whole(f);
            if (x.wrong == null) {
                if (f.form == Form.UINT64 && y.real()) {
                    putUnsigned(y, v);
                } else {
                    y.put(v);
                }
            }
        }
        return x.wrong == null;
    }

    /** Some numbers to an output: all of them, or none when that cannot be done, and then the input says why. */
    static boolean many(In x, Format f, Out y, long count) {
        if (count <= 0) {
            return true;
        }
        final long before = x.at;
        final int written = y.n;
        if (f.form.bytes > 0) {
            if (x.left() / f.form.bytes < count) {
                x.wrong = Forth.Reason.READ_BEYOND;
                return false;
            }
            copy(x, x.at, f.form.bytes, f, y, small(count));
            x.at += count * f.form.bytes;
            return true;
        }
        if (f.form == Form.BITS) {
            if (count > (Long.MAX_VALUE >> 4) / f.bits || (count * f.bits + 7) / 8 > x.left()) {
                x.wrong = Forth.Reason.READ_BEYOND;
                return false;
            }
            y.room(small(count));
            for (long i = 0; i < count; i++) {
                y.put(x.bits(x.at, i * f.bits, f.bits, f.big));
            }
            x.at += (count * f.bits + 7) / 8;
            return true;
        }
        for (long i = 0; i < count; i++) {
            if (f.form == Form.TEXTINT || f.form == Form.TEXTFLOAT) {
                x.blanks();
            }
            if (!one(x, f, y)) {
                x.at = before;
                y.n = written;
                return false;
            }
        }
        return true;
    }

    /** Some numbers to an array, all or none; for texts between quotes, the lengths of what goes to an output. */
    static boolean many(In x, Format f, Out texts, long[] out, int at, int count) {
        final long before = x.at;
        final int written = texts == null ? 0 : texts.n;
        x.wrong = null;
        if (f.form == Form.BITS && ((long) count * f.bits + 7) / 8 > x.left()) {
            x.wrong = Forth.Reason.READ_BEYOND;
            return false;
        }
        for (int i = 0; i < count && x.wrong == null; i++) {
            if (f.form == Form.TEXTINT || f.form == Form.TEXTFLOAT || f.form == Form.QUOTED) {
                x.blanks();
            }
            out[at + i] = f.form == Form.QUOTED ? x.quoted(texts) : f.form == Form.BITS ? x.bits(before, (long) i * f.bits, f.bits, f.big)
                : f.form.real ? (long) x.real(f) : x.whole(f);
        }
        if (x.wrong != null) {
            x.at = before;
            if (texts != null) {
                texts.n = written;
            }
            return false;
        }
        if (f.form == Form.BITS) {
            x.at += ((long) count * f.bits + 7) / 8;
        }
        return true;
    }

    static int small(long n) {
        if (n > Integer.MAX_VALUE - 8) {
            throw Spans.tooMany();
        }
        return (int) n;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Loops that only take numbers apart
    // ------------------------------------------------------------------------------------------------------------------

    /** Numbers that a turn of a loop takes from an input to an output, some bytes after where the turn begins. */
    record Take(int input, long after, Format format, int output) {
    }

    /** What a loop does whose every turn does the same: the numbers it takes and the bytes it goes on by in each input. */
    record Turns(java.util.List<Take> takes, java.util.Map<Integer, Long> steps) {

        /** All turns, one output after another; false, with nothing done, when an input ends before. */
        boolean all(In[] inputs, Out[] outputs, long n) {
            if (n > Integer.MAX_VALUE - 8) {
                return false;
            }
            for (var s : steps.entrySet()) {
                if (s.getValue() > 0 && inputs[s.getKey()].left() / s.getValue() < n) {
                    return false;
                }
            }
            for (Take t : takes) {
                final In x = inputs[t.input];
                copy(x, x.at + t.after, steps.get(t.input), t.format, outputs[t.output], (int) n);
            }
            steps.forEach((k, s) -> inputs[k].at += s * n);
            return true;
        }
    }
}
