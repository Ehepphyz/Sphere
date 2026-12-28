package com.sphere.core.sheaf;

import com.sphere.core.rootio.HttpRangeChannel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Bytes as they are in files: where they are read from, one value after another, and numbers to bytes and back. */
final class Bytes {

    private Bytes() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Where they are
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * A file, on this machine or on a server, or some bytes in memory, any part of which may be read at any time. A file is
     * read when something of it is needed, which may be long after it was opened: one that has changed since then is refused
     * rather than misread.
     */
    static final class Source {
        final String name;
        final long size;
        private final byte[] memory;
        private final Path path;
        /** Where it is when it is not here. */
        private final URI address;
        private SeekableByteChannel channel;
        /** When the file was written last, and how long it is: longer than what this knows of it when more was added after. */
        private long changed;
        private long length;
        /** Whether another file has its name now, and only the channel still leads to what was in it. */
        private boolean replaced;

        /** The files that arrays may still read from. */
        private static final Map<Source, Path> LIVE = Collections.synchronizedMap(new WeakHashMap<>());

        private Source(String name, long size, byte[] memory, Path path, long changed, URI address) {
            this.name = name;
            this.size = size;
            this.memory = memory;
            this.path = path;
            this.changed = changed;
            this.address = address;
            this.length = size;
            if (path != null) {
                LIVE.put(this, path);
            }
        }

        private static List<Source> reading(Path p) {
            final Path q = p.toAbsolutePath().normalize();
            synchronized (LIVE) {
                return LIVE.entrySet().stream().filter(e -> e.getValue().equals(q)).map(Map.Entry::getKey).toList();
            }
        }

        /** A file is about to be replaced: arrays that still read from it hold on to what is in it now. */
        static void keep(Path p) {
            for (Source s : reading(p)) {
                synchronized (s) {
                    try {
                        if (!s.replaced) {
                            s.ready();
                            s.replaced = true;
                        }
                    } catch (IOException e) {
                        // it was changed by others before: what reads from it is told so
                    }
                }
            }
        }

        /** More was written after what a file had, which stays where it is. */
        static void grown(Path p) throws IOException {
            final BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
            for (Source s : reading(p)) {
                synchronized (s) {
                    if (!s.replaced && a.size() >= s.length) {
                        s.length = a.size();
                        s.changed = a.lastModifiedTime().toMillis();
                    }
                }
            }
        }

        static Source of(byte[] bytes) {
            return of(bytes, "the bytes given");
        }

        static Source of(byte[] bytes, String name) {
            return new Source(name, bytes.length, bytes, null, 0, null);
        }

        /** A file on a server that gives parts of it. */
        static Source at(String address) throws IOException {
            final URI u;
            try {
                u = URI.create(address);
            } catch (IllegalArgumentException e) {
                throw new IOException("not an address: " + address);
            }
            final HttpRangeChannel c = HttpRangeChannel.open(u);
            final Source s = new Source(address, c.size(), null, null, 0, u);
            s.channel = c;
            return s;
        }

        static Source of(Path p) throws IOException {
            final BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
            if (a.isDirectory()) {
                throw new IOException(p + " is a directory");
            }
            return new Source(p.getFileName().toString(), a.size(), null, p.toAbsolutePath().normalize(), a.lastModifiedTime().toMillis(), null);
        }

        Path path() {
            return path;
        }

        byte[] read(long at, long n) {
            if (at < 0 || n < 0 || at + n > size) {
                throw new IllegalArgumentException(name + " ends before what it says it has: bytes " + at + " to " + (at + n) + " of " + size);
            }
            if (n > Integer.MAX_VALUE - 8) {
                throw new IllegalArgumentException(name + " has a part of " + n + " bytes: 2^31 - 9 is the most for one");
            }
            if (memory != null) {
                return at == 0 && n == size ? memory : Arrays.copyOfRange(memory, (int) at, (int) (at + n));
            }
            try {
                return fromFile(at, (int) n);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private void ready() throws IOException {
            if (channel == null || !channel.isOpen()) {
                // let go of by the garbage collector with the arrays that still need it
                channel = address != null ? HttpRangeChannel.open(address) : FileChannel.open(path, StandardOpenOption.READ);
            }
            if (channel.size() != length || address == null && Files.getLastModifiedTime(path).toMillis() != changed) {
                throw new IOException(name + " has changed since it was opened: open it again");
            }
        }

        private synchronized byte[] fromFile(long at, int n) throws IOException {
            if (!replaced) {
                ready();
            }
            final ByteBuffer b = ByteBuffer.allocate(n);
            channel.position(at);
            while (b.hasRemaining()) {
                if (channel.read(b) < 0) {
                    throw new IOException(name + " ends at byte " + channel.position());
                }
            }
            return b.array();
        }

        byte[] all() {
            return read(0, size);
        }

        boolean startsWith(String magic) {
            final byte[] m = magic.getBytes(StandardCharsets.ISO_8859_1);
            return size >= m.length && Arrays.equals(read(0, m.length), m);
        }

        /** Lets go of the file, which is opened again when more is read from it. */
        synchronized void close() {
            if (channel != null && !replaced) {
                try {
                    channel.close();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // One value after another
    // ------------------------------------------------------------------------------------------------------------------

    /** Values read from bytes, the low byte first. */
    static final class In {
        final byte[] data;
        int at;
        final int end;

        In(byte[] data) {
            this(data, 0, data.length);
        }

        In(byte[] data, int at, int length) {
            this.data = data;
            this.at = at;
            this.end = at + length;
        }

        int left() {
            return end - at;
        }

        private int step(int n) {
            if (n < 0 || at + (long) n > end) {
                throw new IllegalArgumentException("the data end in the middle of a value");
            }
            final int from = at;
            at += n;
            return from;
        }

        int u1() {
            return data[step(1)] & 0xFF;
        }

        int u2() {
            final int i = step(2);
            return data[i] & 0xFF | (data[i + 1] & 0xFF) << 8;
        }

        int i4() {
            return int4(data, step(4));
        }

        long i8() {
            return long8(data, step(8));
        }

        double f8() {
            return Double.longBitsToDouble(i8());
        }

        float f4() {
            return Float.intBitsToFloat(i4());
        }

        /** Seven bits a byte, the low ones first. */
        long varint() {
            long v = 0;
            for (int shift = 0; shift < 70; shift += 7) {
                final int b = u1();
                v |= (long) (b & 0x7F) << shift;
                if (b < 0x80) {
                    return v;
                }
            }
            throw new IllegalArgumentException("an integer of more than 64 bits: the data are damaged");
        }

        /** The same for small numbers of any sign. */
        long zigzag() {
            final long v = varint();
            return v >>> 1 ^ -(v & 1);
        }

        byte[] bytes(int n) {
            final int from = step(n);
            return Arrays.copyOfRange(data, from, from + n);
        }

        String text(int n) {
            final int from = step(n);
            return new String(data, from, n, StandardCharsets.UTF_8);
        }

        void skip(int n) {
            step(n);
        }
    }

    static int int4(byte[] b, int i) {
        return (int) INT.get(b, i);
    }

    static long long8(byte[] b, int i) {
        return (long) LONG.get(b, i);
    }

    private static final java.lang.invoke.VarHandle INT =
        java.lang.invoke.MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final java.lang.invoke.VarHandle LONG =
        java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    /** Values written to bytes, the low byte first. */
    static final class Out {
        byte[] data;
        int size;

        Out() {
            this(256);
        }

        Out(int room) {
            data = new byte[Math.max(16, room)];
        }

        private int step(int n) {
            if (size + (long) n > Integer.MAX_VALUE - 8) {
                throw new IllegalArgumentException("more than 2^31 bytes in one part");
            }
            if (size + n > data.length) {
                data = Arrays.copyOf(data, (int) Math.min(Integer.MAX_VALUE - 8L, Math.max(size + (long) n, 2L * data.length)));
            }
            final int from = size;
            size += n;
            return from;
        }

        Out u1(int v) {
            // the place first: finding it may move the data
            final int i = step(1);
            data[i] = (byte) v;
            return this;
        }

        Out u2(int v) {
            return u1(v).u1(v >> 8);
        }

        Out i4(int v) {
            final int i = step(4);
            INT.set(data, i, v);
            return this;
        }

        Out i8(long v) {
            final int i = step(8);
            LONG.set(data, i, v);
            return this;
        }

        Out f8(double v) {
            return i8(Double.doubleToRawLongBits(v));
        }

        Out varint(long v) {
            long r = v;
            while ((r & ~0x7FL) != 0) {
                u1((int) (r & 0x7F | 0x80));
                r >>>= 7;
            }
            return u1((int) r);
        }

        Out zigzag(long v) {
            return varint(v << 1 ^ v >> 63);
        }

        Out bytes(byte[] b) {
            return bytes(b, 0, b.length);
        }

        Out bytes(byte[] b, int from, int n) {
            final int i = step(n);
            System.arraycopy(b, from, data, i, n);
            return this;
        }

        Out text(String s) {
            return bytes(s.getBytes(StandardCharsets.UTF_8));
        }

        Out zeros(int n) {
            step(n);
            return this;
        }

        /** Up to a multiple of a size. */
        Out align(int to) {
            return zeros((to - size % to) % to);
        }

        byte[] done() {
            return Arrays.copyOf(data, size);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Numbers
    // ------------------------------------------------------------------------------------------------------------------

    /** The array of a type from n numbers as bytes. */
    static Object store(DType t, byte[] from, int at, int n, ByteOrder order) {
        final int cells = Math.multiplyExact(n, t.cells());
        final ByteBuffer b = ByteBuffer.wrap(from, at, Math.multiplyExact(n, t.bytes())).slice().order(order);
        final Object out = t.store(n);
        switch (out) {
            case byte[] a -> b.get(a, 0, cells);
            case short[] a -> b.asShortBuffer().get(a, 0, cells);
            case int[] a -> b.asIntBuffer().get(a, 0, cells);
            case long[] a -> b.asLongBuffer().get(a, 0, cells);
            case float[] a -> b.asFloatBuffer().get(a, 0, cells);
            case double[] a -> b.asDoubleBuffer().get(a, 0, cells);
            default -> throw new IllegalStateException();
        }
        return out;
    }

    static Column column(DType t, byte[] from, int at, int n) {
        return Column.of(t, store(t, from, at, n, ByteOrder.LITTLE_ENDIAN));
    }

    static Column column(DType t, byte[] from) {
        return column(t, from, 0, from.length / t.bytes());
    }

    /** The bytes of the numbers of a column. */
    static byte[] of(Column c) {
        return of(c, ByteOrder.LITTLE_ENDIAN);
    }

    static byte[] of(Column c, ByteOrder order) {
        final Object cells = c.cells();
        final ByteBuffer b = ByteBuffer.allocate(Math.multiplyExact(c.length, c.type.bytes())).order(order);
        switch (cells) {
            case byte[] a -> b.put(a);
            case short[] a -> b.asShortBuffer().put(a);
            case int[] a -> b.asIntBuffer().put(a);
            case long[] a -> b.asLongBuffer().put(a);
            case float[] a -> b.asFloatBuffer().put(a);
            case double[] a -> b.asDoubleBuffer().put(a);
            default -> throw new IllegalStateException();
        }
        return b.array();
    }

    static byte[] of(int[] a) {
        final ByteBuffer b = ByteBuffer.allocate(Math.multiplyExact(a.length, 4)).order(ByteOrder.LITTLE_ENDIAN);
        b.asIntBuffer().put(a);
        return b.array();
    }

    /** One bit each, the low bit first. */
    static byte[] bits(Column flags) {
        final byte[] f = flags.flags();
        final byte[] out = new byte[(f.length + 7) / 8];
        for (int i = 0; i < f.length; i++) {
            if (f[i] != 0) {
                out[i >> 3] |= (byte) (1 << (i & 7));
            }
        }
        return out;
    }

    /** One bit each for the places that are not missing. */
    static byte[] bits(Index places) {
        final byte[] out = new byte[(places.length + 7) / 8];
        for (int i = 0; i < places.length; i++) {
            if (places.at(i) >= 0) {
                out[i >> 3] |= (byte) (1 << (i & 7));
            }
        }
        return out;
    }

    static byte[] flags(byte[] bits, int at, int offset, int n) {
        final byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            final int k = offset + i;
            out[i] = (byte) (bits[at + (k >> 3)] >> (k & 7) & 1);
        }
        return out;
    }

    /** 32-bit places from integers of any size. */
    static int[] places(byte[] from, int at, int n, int bytes, boolean unsigned) {
        final int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            final int p = at + i * bytes;
            final long v = switch (bytes) {
                case 1 -> unsigned ? from[p] & 0xFF : from[p];
                case 2 -> {
                    final int s = from[p] & 0xFF | from[p + 1] << 8;
                    yield unsigned ? s & 0xFFFF : s;
                }
                case 4 -> unsigned ? int4(from, p) & 0xFFFFFFFFL : int4(from, p);
                default -> long8(from, p);
            };
            if (v > Integer.MAX_VALUE) {
                throw Spans.tooMany();
            }
            out[i] = (int) Math.max(v, Index.NOWHERE);
        }
        return out;
    }
}
