package com.sphere.core.sheaf;

import com.sphere.core.commands.components.rootview.RootFile;
import com.sphere.core.commands.components.rootview.RootNode;
import com.sphere.core.rootio.ObjectReader;
import com.sphere.core.rootio.RBuffer;
import com.sphere.core.rootio.RObject;
import com.sphere.core.rootio.RTree;
import com.sphere.core.rootio.RootIO;
import com.sphere.core.rootio.Streamers;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.SoftReference;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The trees of ROOT files as arrays. A branch is not read entry by entry: a basket is turned at once into a column, its
 * numbers in one pass, the bounds of its entries into those of lists. Objects are read by a tree of small readers made from the
 * descriptions of classes the file carries, each filling a column of its own; the members of a collection, which a file may
 * keep in as many branches, become one list of records again, and four-vectors have the coordinates they were written with.
 */
final class Trees {

    private static final Pattern DIMENSION = Pattern.compile("\\[([^\\]]*)\\]");

    private Trees() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Baskets
    // ------------------------------------------------------------------------------------------------------------------

    /** Reads bytes of the file, wherever it is. */
    interface Raw {
        byte[] read(long at, int n) throws IOException;
    }

    /** What was packed in blocks, each behind nine bytes that say how. */
    static byte[] unpacked(byte[] b, int from, int to, int whole, long place) throws IOException {
        if (to - from == whole) {
            return from == 0 && to == b.length ? b : Arrays.copyOfRange(b, from, to);
        }
        final byte[] out = new byte[whole];
        int done = 0;
        for (int at = from; done < whole && at + 9 <= to;) {
            final int packed = b[at + 3] & 0xFF | (b[at + 4] & 0xFF) << 8 | (b[at + 5] & 0xFF) << 16;
            final int plain = b[at + 6] & 0xFF | (b[at + 7] & 0xFF) << 8 | (b[at + 8] & 0xFF) << 16;
            if (packed <= 0 || at + 9 + packed > to) {
                break;
            }
            done += RootFile.unpackBlock(new String(b, at, 2, StandardCharsets.US_ASCII), Arrays.copyOfRange(b, at + 9, at + 9 + packed), plain, out, done,
                Math.min(plain, whole - done), place + at - from);
            at += 9 + packed;
        }
        if (done < whole) {
            throw new IOException("only " + done + " of its " + whole + " bytes could be recovered");
        }
        return out;
    }

    /** The entries of one basket, without what is in front of them. */
    private record Basket(byte[] data, int[] ends, int keylen, int entries) {

        int from(int i) {
            return ends == null ? (int) ((long) i * data.length / entries) : ends[i];
        }

        int to(int i) {
            return from(i + 1);
        }

        /** How many bytes its entries have together. */
        int bytes() {
            return ends == null ? data.length : ends[entries];
        }
    }

    /** Where the baskets of a branch are, and which entries they have. */
    private static final class Baskets {
        private final Raw file;
        final String name;
        private final long[] seek;
        private final int[] size;
        private final RObject[] kept;
        final int[] starts;

        Baskets(Raw file, RObject b, int entries) {
            this.file = file;
            this.name = b.string("fName");
            final long[] seeks = b.longs("fBasketSeek");
            final long[] firsts = b.longs("fBasketEntry");
            final int[] sizes = b.ints("fBasketBytes");
            final int written = b.integer("fWriteBasket");
            record One(long first, long seek, int size, RObject kept) {
            }
            final List<One> all = new ArrayList<>();
            for (int k = 0; k < seeks.length; k++) {
                if (seeks[k] != 0) {
                    all.add(new One(k < firsts.length ? firsts[k] : 0, seeks[k], k < sizes.length ? sizes[k] : 0, null));
                }
            }
            long next = written < firsts.length ? firsts[written] : 0;
            for (Object o : b.list("fBaskets")) {
                if (o instanceof RObject r && r.className.equals("TBasket") && r.has("data")) {
                    all.add(new One(next, 0, 0, r));
                    next += r.integer("fNevBuf");
                }
            }
            all.sort(java.util.Comparator.comparingLong(One::first));
            all.removeIf(o -> o.first >= entries);
            seek = all.stream().mapToLong(One::seek).toArray();
            size = all.stream().mapToInt(One::size).toArray();
            kept = all.stream().map(One::kept).toArray(RObject[]::new);
            starts = new int[seek.length + 1];
            for (int k = 0; k < seek.length; k++) {
                starts[k] = (int) all.get(k).first;
            }
            starts[seek.length] = entries;
            if (seek.length > 0 && starts[0] != 0) {
                throw new IllegalArgumentException("branch " + name + " has no basket for entries 0 to " + starts[0]);
            }
        }

        Basket basket(int k, Counts counts) {
            try {
                return kept[k] != null ? inTree(kept[k], starts[k], counts) : read(k, counts);
            } catch (IOException e) {
                throw new UncheckedIOException("basket " + k + " of branch " + name + ": " + e.getMessage(), e);
            }
        }

        private static Basket inTree(RObject b, int first, Counts counts) throws IOException {
            return placed((byte[]) b.get("data"), (int[]) b.get("offsets"), b.integer("fKeylen"), b.integer("fNevBuf"), first, counts);
        }

        /**
         * A basket that may not say where its entries begin: all have as many bytes then, or as many as the elements which
         * something else says they have.
         */
        private static Basket placed(byte[] data, int[] ends, int keylen, int n, int first, Counts counts) throws IOException {
            if (ends != null || n == 0) {
                return new Basket(data, ends, keylen, n);
            }
            final int[] at = counts == null ? null : counts.places(first, n, data.length);
            if (counts == null ? data.length % n != 0 : at == null) {
                throw new IOException("nothing says where its " + n + " entries begin in its " + data.length + " bytes");
            }
            return new Basket(data, at, keylen, n);
        }

        private Basket read(int k, Counts counts) throws IOException {
            int bytes = size[k];
            if (bytes <= 0) {
                bytes = Integer.reverseBytes(Bytes.int4(file.read(seek[k], 4), 0));
            }
            final byte[] b = file.read(seek[k], bytes);
            Probe.read(name, bytes);
            final RBuffer h = new RBuffer(b, 0);
            final int all = h.i32();
            final int version = h.i16();
            final int whole = h.i32();
            h.skip(4);
            final int keylen = h.u16();
            h.skip(2 + (version > 1000 ? 16 : 8));
            h.tstring();
            h.tstring();
            h.tstring();
            h.skip(6);
            if (h.i32() < 0) {
                h.skip(1);
            }
            final int n = h.i32();
            final int last = h.i32();
            if (all != bytes || keylen > bytes || whole < 0) {
                throw new IOException("its header is damaged");
            }
            final byte[] data = unpacked(b, keylen, all, whole, seek[k] + keylen);
            final int border = last - keylen;
            if (border < 0 || border >= whole) {
                return placed(data, null, keylen, n, starts[k], counts);
            }
            final int count = Integer.reverseBytes(Bytes.int4(data, border));
            if (count < n || border + 4L + 4L * n > whole) {
                throw new IOException("the places of its entries are damaged");
            }
            final int[] ends = new int[n + 1];
            for (int i = 0; i < n; i++) {
                ends[i] = Integer.reverseBytes(Bytes.int4(data, border + 4 + 4 * i));
            }
            // A place counts what is in front of the entries, so none is zero: when the first one is, these are how many bytes
            // they have, each beside the one that follows it.
            final boolean sizes = n > 0 && ends[0] == 0;
            for (int i = 0; i < n; i++) {
                ends[i] = !sizes ? ends[i] - keylen : i == 0 ? 0 : ends[i - 1] + ends[i];
            }
            ends[n] = border;
            return new Basket(data, ends, keylen, n);
        }
    }

    /** How many elements entries have, for what is not written with its places. */
    private interface Counts {
        /** Where so many entries begin and the last one ends that have so many bytes together; null when these cannot be theirs. */
        int[] places(int first, int n, int bytes);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Values one after another
    // ------------------------------------------------------------------------------------------------------------------

    /** Thrown when the elements of a branch are of a kind that has no columns. */
    static final class Unread extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unread(String why) {
            super(why, null, false, false);
        }
    }

    /** What reads values that follow each other into columns. */
    abstract static class Item {
        abstract void read(RBuffer b, int n);

        /** What was read, and new empty columns in its place. */
        abstract Layout take();
    }

    /** What was read has to end where it says that it does: otherwise it is not what it was taken for. */
    private static void end(RBuffer b, long end, String what) {
        if (b.position() != end) {
            throw new IllegalArgumentException(what + " ends " + Math.abs(b.position() - end) + " bytes " + (b.position() < end ? "after" : "before")
                + " what the file says of it");
        }
    }

    private static DType basic(int kind) {
        return switch (kind) {
            case Streamers.K_CHAR, Streamers.K_LEGACYCHAR -> DType.INT8;
            case Streamers.K_UCHAR -> DType.UINT8;
            case Streamers.K_SHORT -> DType.INT16;
            case Streamers.K_USHORT -> DType.UINT16;
            case Streamers.K_INT, Streamers.K_COUNTER -> DType.INT32;
            case Streamers.K_UINT, Streamers.K_BITS -> DType.UINT32;
            case Streamers.K_LONG, Streamers.K_LONG64 -> DType.INT64;
            case Streamers.K_ULONG, Streamers.K_ULONG64 -> DType.UINT64;
            case Streamers.K_FLOAT -> DType.FLOAT32;
            case Streamers.K_DOUBLE -> DType.FLOAT64;
            case Streamers.K_BOOL -> DType.BOOL;
            default -> null;
        };
    }

    private static final class Plain extends Item {
        final DType type;
        private Grow.Bytes of = new Grow.Bytes();
        /** Whether another member needs the last numbers read, which say how many it has. */
        boolean counts;
        int[] last;

        Plain(DType type) {
            this.type = type;
        }

        @Override
        void read(RBuffer b, int n) {
            final byte[] x = b.bytes(Math.multiplyExact(n, type.bytes()));
            of.add(x, 0, x.length);
            if (counts) {
                last = Column.of(type, Bytes.store(type, x, 0, n, ByteOrder.BIG_ENDIAN)).ints();
            }
        }

        @Override
        Layout take() {
            final byte[] b = of.array();
            of = new Grow.Bytes();
            return numbers(type, b, 0, b.length / type.bytes());
        }
    }

    private static Layout.Numbers numbers(DType t, byte[] b, int at, int n) {
        return new Layout.Numbers(Column.of(t, Bytes.store(t, b, at, n, ByteOrder.BIG_ENDIAN)));
    }

    /** Numbers kept with fewer bits, as the comment of the member says. */
    private static final class Short extends Item {
        private final ObjectReader reader;
        private final int kind;
        private final String comment;
        private Grow.Longs of = new Grow.Longs();

        Short(ObjectReader reader, int kind, String comment) {
            this.reader = reader;
            this.kind = kind;
            this.comment = comment;
        }

        @Override
        void read(RBuffer b, int n) {
            for (int i = 0; i < n; i++) {
                of.add(Double.doubleToRawLongBits(((Number) reader.readBasic(b, kind, comment)).doubleValue()));
            }
        }

        @Override
        Layout take() {
            final double[] v = new double[of.size()];
            of.doubles(v, 0, 1);
            of = new Grow.Longs();
            final Column c = Column.of(v);
            return new Layout.Numbers(kind == Streamers.K_FLOAT16 ? c.cast(DType.FLOAT32) : c);
        }
    }

    private static final class Words extends Item {
        /** Whether their size comes in four bytes. */
        private final boolean wide;
        private Grow.Bytes of = new Grow.Bytes();
        private Grow.Ints ends = new Grow.Ints().add(0);

        Words(boolean wide) {
            this.wide = wide;
        }

        @Override
        void read(RBuffer b, int n) {
            // members of a class have a header in front of them, one for all when there are several
            final boolean one = !wide && headed(b, n);
            if (one) {
                b.skip(6);
            }
            for (int i = 0; i < n; i++) {
                if (!wide && !one && n > 1 && headed(b, 1)) {
                    b.skip(6);
                }
                int size = wide ? b.i32() : b.u8();
                if (!wide && size == 255) {
                    size = b.i32();
                }
                if (size < 0 || size > b.remaining()) {
                    throw new IllegalArgumentException("a string of " + size + " characters where " + b.remaining() + " bytes are left");
                }
                final byte[] x = b.bytes(size);
                of.add(x, 0, size);
                ends.add(of.size());
            }
        }

        /**
         * Whether a header is in front of some strings, which nothing says: the bytes it counts are then exactly theirs. All that
         * could be taken for one is a string of 64 characters or more that begins with zeros.
         */
        private static boolean headed(RBuffer b, int n) {
            if (b.remaining() < 6) {
                return false;
            }
            final int at = b.position();
            final long first = b.u32();
            final long end = at + 4 + (first & 0x3FFFFFFFL);
            boolean fits = (first & 0xC0000000L) == 0x40000000L && end >= at + 6 && end <= b.limit();
            if (fits) {
                b.skip(2);
                for (int i = 0; i < n && fits; i++) {
                    long size = b.position() < end ? b.u8() : end;
                    if (size == 255) {
                        size = b.position() + 4 <= end ? b.u32() : end;
                    }
                    fits = size <= end - b.position();
                    if (fits) {
                        b.skip((int) size);
                    }
                }
                fits &= b.position() == end;
            }
            b.position(at);
            return fits;
        }

        @Override
        Layout take() {
            final Layout x = text(of.array(), Spans.offsets(ends.array()));
            of = new Grow.Bytes();
            ends = new Grow.Ints().add(0);
            return x;
        }
    }

    /** Dates of ROOT: the years since 1995 and all that follows them, down to the seconds, in the bits of one number. */
    private static final class Dated extends Item {
        private Grow.Longs of = new Grow.Longs();

        @Override
        void read(RBuffer b, int n) {
            for (int i = 0; i < n; i++) {
                final int x = b.i32();
                final int month = x >>> 22 & 15;
                final int day = x >>> 17 & 31;
                of.add(month < 1 || month > 12 || day < 1 ? Long.MIN_VALUE : java.time.LocalDate.of(1995 + (x >>> 26), month, 1).plusDays(day - 1L).toEpochDay() * 86400
                    + (x >>> 12 & 31) * 3600L + (x >>> 6 & 63) * 60L + (x & 63));
            }
        }

        @Override
        Layout take() {
            final Column c = Column.of(DType.datetime("s"), of.array());
            of = new Grow.Longs();
            return new Layout.Numbers(c);
        }
    }

    private static Layout text(byte[] b, Spans at) {
        return new Layout.Text(at, Column.of(DType.UINT8, b), false, Meta.NONE);
    }

    /** As many values as the dimensions of an array say. */
    private static final class Fixed extends Item {
        private final Item of;
        private final int[] dims;
        private int n;

        Fixed(Item of, int[] dims) {
            this.of = of;
            this.dims = dims;
        }

        @Override
        void read(RBuffer b, int many) {
            int all = many;
            for (int d : dims) {
                all = Math.multiplyExact(all, d);
            }
            of.read(b, all);
            n += many;
        }

        @Override
        Layout take() {
            final int k = n;
            n = 0;
            return dense(of.take(), k, dims);
        }
    }

    private static Layout dense(Layout x, int n, int[] dims) {
        Layout y = x;
        for (int d = dims.length - 1; d >= 0; d--) {
            int count = n;
            for (int k = 0; k < d; k++) {
                count *= dims[k];
            }
            y = new Layout.Lists(Spans.regular(count, dims[d]), y);
        }
        return y;
    }

    /** As many values as another member says, behind a byte that tells whether there are any when a pointer points to them. */
    private static final class Pointed extends Item {
        private final Plain count;
        private final Item of;
        private final boolean said;
        /** How many of them each object has, all of the size it says. */
        private final int each;
        private final Grow.Ints sizes = new Grow.Ints();

        Pointed(Plain count, Item of, boolean said, int each) {
            this.count = count;
            this.of = of;
            this.said = said;
            this.each = each;
            count.counts = true;
        }

        @Override
        void read(RBuffer b, int n) {
            for (int i = 0; i < n; i++) {
                final int k = said && b.i8() == 0 ? 0 : count.last[count.last.length - n / each + i / each];
                if (k < 0 || k > b.remaining()) {
                    throw new IllegalArgumentException("an array of " + k + " elements where " + b.remaining() + " bytes are left");
                }
                of.read(b, k);
                sizes.add(k);
            }
        }

        @Override
        Layout take() {
            final Spans s = Spans.counts(sizes.array());
            sizes.clear();
            return new Layout.Lists(s, of.take());
        }
    }

    /** As many objects as another member says, all behind one header. */
    private static final class Looped extends Item {
        private final Pointed of;

        Looped(Plain count, Item of, int each) {
            this.of = new Pointed(count, of, false, each);
        }

        @Override
        void read(RBuffer b, int n) {
            final RBuffer.Header h = b.header();
            of.read(b, n);
            end(b, h.end(), "an array of objects");
        }

        @Override
        Layout take() {
            return of.take();
        }
    }

    /**
     * Whether how many bytes something has comes next, marked by a bit. Of objects in objects it is sure to come, and of
     * collections what comes otherwise is how many elements they have, which is never that many.
     */
    private static boolean headed(RBuffer b) {
        if (b.remaining() < 6) {
            return false;
        }
        final int at = b.position();
        final long first = b.u32();
        b.position(at);
        return (first & 0xC0000000L) == 0x40000000L && (first & 0x3FFFFFFFL) + 4 <= b.remaining();
    }

    /** Collections, and those of pairs as records of a key and a value. */
    private static final class Many extends Item {
        private final Item of;
        private final Item values;
        private final Grow.Ints sizes = new Grow.Ints();

        Many(Item of, Item values) {
            this.of = some(of);
            this.values = values == null ? null : some(values);
        }

        /** The header in front of the collections, which version of a class it tells, and the checksum of one without any. */
        private RBuffer.Header front;
        private int version;
        private long sum;

        /** Passes over headers: one for all collections, or one for each; with nothing behind it, it is that of a member nothing has. */
        private void pass(RBuffer b, long until) {
            while (b.position() < until && headed(b)) {
                final RBuffer.Header x = b.header();
                final boolean apart = x.memberWise() && x.end() > b.position();
                final int v = apart ? b.u16() : 0;
                final long s = apart && v == 0 ? b.u32() : 0;
                if (x.end() > b.position()) {
                    front = x;
                    version = v;
                    sum = s;
                }
            }
        }

        @Override
        void read(RBuffer b, int n) {
            front = null;
            for (int i = 0; i < n; i++) {
                pass(b, Long.MAX_VALUE);
                final RBuffer.Header h = front;
                final int k = b.i32();
                if (k < 0) {
                    throw new IllegalArgumentException("a collection of " + k + " elements");
                }
                sizes.add(k);
                final boolean apart = h != null && h.memberWise();
                if (k == 0) {
                    continue;
                }
                if (values == null) {
                    if (apart && of instanceof Row r) {
                        r.apart(b, k, version, sum);
                    } else if (apart && of instanceof Versions v) {
                        v.apart(b, k, version, sum);
                    } else {
                        of.read(b, k);
                    }
                } else if (apart) {
                    of.read(b, k);
                    values.read(b, k);
                } else {
                    for (int j = 0; j < k; j++) {
                        of.read(b, 1);
                        values.read(b, 1);
                    }
                }
            }
            final RBuffer.Header h = front;
            if (h != null) {
                pass(b, h.end());
                end(b, h.end(), "a collection");
            }
        }

        @Override
        Layout take() {
            final Spans s = Spans.counts(sizes.array());
            sizes.clear();
            final Layout x = of.take();
            return new Layout.Lists(s, values == null ? x : new Layout.Fields(List.of("key", "value"), List.of(x, values.take()), x.length, Meta.NONE));
        }
    }

    /** What has a column of its own. */
    private static Item some(Item x) {
        if (x instanceof Base) {
            throw new Unread("objects of which nothing is known but that they are some");
        }
        return x;
    }

    /** What every object of ROOT has, which nobody asks for: passed over. */
    private static final class Base extends Item {
        @Override
        void read(RBuffer b, int n) {
            for (int i = 0; i < n; i++) {
                if (headed(b)) {
                    b.skip(4);
                }
                b.skip(6);
                final long bits = b.u32();
                if ((bits & 1 << 4) != 0) {
                    b.skip(2);
                }
            }
        }

        @Override
        Layout take() {
            return null;
        }
    }

    /** Objects, by the description of their class. */
    private static final class Row extends Item {
        private final String name;
        private final int version;
        private final long sum;
        private final List<String> names = new ArrayList<>();
        private final List<Item> of = new ArrayList<>();
        private int n;
        private boolean isBase;

        /** Of a class at a version, or with a checksum when it has none; zeros are those of any. */
        Row(String name, int version, long sum) {
            this.name = name;
            this.version = version;
            this.sum = sum;
        }

        Row(String name) {
            this(name, 0, 0);
        }

        /** Whether what stands in front of objects says that they are of this version. */
        private boolean fits(int told, long toldSum) {
            return told != 0 ? version <= 0 || told == version : sum == 0 || toldSum == 0 || toldSum == sum;
        }

        private void expect(int told, long toldSum) {
            if (!fits(told, toldSum)) {
                throw new IllegalArgumentException(told != 0 ? "an object of version " + told + " of " + name + " among those of version " + version
                    : "an object of another version of " + name + " than the one the file describes");
            }
        }

        /** Objects whole, one after another, each behind how many bytes it has and the version of its class. */
        @Override
        void read(RBuffer b, int many) {
            for (int i = 0; i < many; i++) {
                if (headed(b)) {
                    final RBuffer.Header h = b.header();
                    expect(h.version(), h.checksum());
                    members(b, 1, false);
                    end(b, h.end(), "an object of class " + name);
                } else {
                    members(b, 1, false);
                }
            }
        }

        /** Objects of a collection that says of which version they are, their members one at a time. */
        void apart(RBuffer b, int many, int told, long toldSum) {
            expect(told, toldSum);
            members(b, many, true);
        }

        /**
         * The first member of all of them, then the second one of all, ... What they have from a class they are based on is an
         * object in each of them, but when members are kept apart it may be the members of that class, apart as well.
         */
        void members(RBuffer b, int many, boolean apart) {
            for (Item x : of) {
                if (apart && x instanceof Row r && r.isBase && !r.whole(b, many)) {
                    r.members(b, many, true);
                } else {
                    x.read(b, many);
                }
            }
            n += many;
        }

        /** Whether as many objects of this class come next, each behind a header of its own. */
        private boolean whole(RBuffer b, int many) {
            final int at = b.position();
            boolean all = true;
            for (int i = 0; i < many && all; i++) {
                all = headed(b);
                if (all) {
                    final RBuffer.Header h = b.header();
                    all = h.end() >= b.position() && (h.version() != 0 ? h.version() == version : h.checksum() != 0 && h.checksum() == sum);
                    b.end(h);
                }
            }
            b.position(at);
            return all;
        }

        @Override
        Layout take() {
            final int k = n;
            n = 0;
            final Map<String, Layout> all = new LinkedHashMap<>();
            for (int i = 0; i < of.size(); i++) {
                final Layout x = of.get(i).take();
                if (of.get(i) instanceof Row r && r.isBase) {
                    final Layout.Fields f = (Layout.Fields) x;
                    for (int j = 0; j < f.contents.size(); j++) {
                        all.putIfAbsent(f.name(j), f.contents.get(j));
                    }
                } else if (x != null) {
                    all.put(names.get(i), x);
                }
            }
            return record(name, all, k);
        }
    }

    /**
     * Objects of a class that the file describes in several versions, as one made of older ones does: what comes with the
     * objects says which is theirs. They have the members of all versions, and what theirs did not have yet is missing.
     */
    private static final class Versions extends Item {
        private final String name;
        /** One for each version, the newest first; null for one that cannot be read. */
        private final List<Row> of;
        private final Grow.Ints which = new Grow.Ints();
        private final Grow.Ints where = new Grow.Ints();

        Versions(String name, List<Row> of) {
            this.name = name;
            this.of = of;
        }

        /** The version that is told by what stands in front of objects, which become the next ones of it. */
        private Row next(int told, long sum, int many) {
            for (int k = 0; k < of.size(); k++) {
                final Row r = of.get(k);
                if (r != null && r.fits(told, sum)) {
                    for (int i = 0; i < many; i++) {
                        which.add(k);
                        where.add(r.n + i);
                    }
                    return r;
                }
            }
            throw new IllegalArgumentException("objects of " + (told != 0 ? "version " + told : "an unknown version") + " of " + name + ", which cannot be read");
        }

        @Override
        void read(RBuffer b, int many) {
            for (int i = 0; i < many; i++) {
                if (!headed(b)) {
                    throw new IllegalArgumentException("an object of " + name + " that does not say of which version it is");
                }
                final int at = b.position();
                final RBuffer.Header h = b.header();
                b.position(at);
                next(h.version(), h.checksum(), 1).read(b, 1);
            }
        }

        void apart(RBuffer b, int many, int told, long sum) {
            next(told, sum, many).members(b, many, true);
        }

        @Override
        Layout take() {
            final int[] k = which.array();
            final int[] at = where.array();
            which.clear();
            where.clear();
            final List<Layout.Fields> parts = of.stream().filter(java.util.Objects::nonNull).map(r -> (Layout.Fields) r.take()).toList();
            final int[] part = new int[of.size()];
            for (int i = 0, p = 0; i < part.length; i++) {
                part[i] = of.get(i) == null ? -1 : p++;
            }
            final Set<String> names = new LinkedHashSet<>();
            parts.forEach(f -> names.addAll(f.names));
            final List<Layout> all = new ArrayList<>();
            for (String s : names) {
                // the member of all versions one after another, then those of the objects in their order
                final int[] starts = new int[parts.size()];
                final List<Layout> have = new ArrayList<>();
                int n = 0;
                for (int p = 0; p < starts.length; p++) {
                    final int f = parts.get(p).names.indexOf(s);
                    starts[p] = f < 0 ? Index.NOWHERE : n;
                    if (f >= 0) {
                        have.add(parts.get(p).contents.get(f));
                        n += parts.get(p).length;
                    }
                }
                final int[] index = new int[k.length];
                for (int i = 0; i < index.length; i++) {
                    final int from = starts[part[k[i]]];
                    index[i] = from < 0 ? Index.NOWHERE : from + at[i];
                }
                final Layout one = Merge.concat(have, true);
                all.add(have.size() == starts.length ? one.take(Index.of(index)) : Layout.options(Index.of(index), one));
            }
            return new Layout.Fields(new ArrayList<>(names), all, k.length, parts.get(0).meta);
        }
    }

    /** Symmetric matrices: what a matrix has, then the elements, of which ROOT writes the upper half behind what the header counts. */
    private static final class Symmetric extends Item {
        private final Row head;
        private final Plain rows;
        private final DType type;
        private final Grow.Ints sizes = new Grow.Ints();
        private Grow.Longs of = new Grow.Longs();

        Symmetric(Row head, Plain rows, DType type) {
            this.head = head;
            this.rows = rows;
            this.type = type;
            rows.counts = true;
        }

        @Override
        void read(RBuffer b, int n) {
            for (int i = 0; i < n; i++) {
                final RBuffer.Header h = b.header();
                head.members(b, 1, false);
                end(b, h.end(), "a matrix");
                final int k = rows.last[0];
                final double[] x = new double[Math.multiplyExact(k, k)];
                for (int r = 0; r < k; r++) {
                    for (int c = r; c < k; c++) {
                        x[r * k + c] = x[c * k + r] = type == DType.FLOAT32 ? b.f32() : b.f64();
                    }
                }
                for (double v : x) {
                    of.add(Double.doubleToRawLongBits(v));
                }
                sizes.add(x.length);
            }
        }

        @Override
        Layout take() {
            final Layout.Fields f = (Layout.Fields) head.take();
            final double[] v = new double[of.size()];
            of.doubles(v, 0, 1);
            of = new Grow.Longs();
            final List<String> names = new ArrayList<>(f.names);
            final List<Layout> all = new ArrayList<>(f.contents);
            names.add("fElements");
            all.add(new Layout.Lists(Spans.counts(sizes.array()), new Layout.Numbers(Column.of(v).cast(type))));
            sizes.clear();
            return new Layout.Fields(names, all, f.length, f.meta);
        }
    }

    /**
     * What pointers point to: nothing, an object behind the name of its class, or one there was before, which is read again
     * where it is. An object of a class based on the one that is expected is read as one of that.
     */
    private static final class Pointer extends Item {
        private final String type;
        private final Item of;
        private final Classes classes;
        private final Grow.Ints index = new Grow.Ints();
        private int n;

        Pointer(String type, Item of, Classes classes) {
            this.type = type;
            this.of = some(of);
            this.classes = classes;
        }

        @Override
        void read(RBuffer b, int many) {
            for (int i = 0; i < many; i++) {
                final int at = b.position();
                final long first = b.u32();
                if (first == 0) {
                    index.add(Index.NOWHERE);
                    continue;
                }
                final int back = b.position();
                final boolean known = (first & 0xC0000000L) != 0x40000000L;
                b.position(known ? place(first, b) : at);
                object(b);
                if (known) {
                    b.position(back);
                }
                index.add(n++);
            }
        }

        /** Where in these bytes something is that is told by its place in those of the whole basket. */
        private int place(long told, RBuffer b) {
            final long at = (told & 0x3FFFFFFFL) - 2 - classes.head[0];
            if (at < 0 || at + 4 > b.limit()) {
                throw new IllegalArgumentException("a pointer to what is not there");
            }
            return (int) at;
        }

        private void object(RBuffer b) {
            final long end = (b.u32() & 0x3FFFFFFFL) + b.position();
            final long tag = b.u32();
            final int back = b.position();
            if (tag != 0xFFFFFFFFL) {
                b.position(place(tag, b) + 4);
            }
            final StringBuilder name = new StringBuilder();
            for (int c = b.u8(); c != 0; c = b.u8()) {
                name.append((char) c);
            }
            if (tag != 0xFFFFFFFFL) {
                b.position(back);
            }
            if (!part(b, name.toString())) {
                throw new IllegalArgumentException("a pointer to a " + name + " where one to a " + type + " is expected");
            }
            b.position(Math.toIntExact(end));
        }

        /** Reads what an object of a class has of the one that is expected. */
        private boolean part(RBuffer b, String actual) {
            if (actual.equals(type)) {
                of.read(b, 1);
                return true;
            }
            final RBuffer.Header h = b.header();
            final Streamers.Info info = classes.streamers().find(actual, h.version(), h.checksum());
            if (info == null) {
                return false;
            }
            for (Streamers.Element e : info.elements()) {
                if (!e.isBase()) {
                    break;
                }
                final int at = b.position();
                if (e.name().equals("TObject")) {
                    new Base().read(b, 1);
                } else if (part(b, e.name())) {
                    return true;
                } else {
                    b.position(at);
                    b.end(b.header());
                }
            }
            return false;
        }

        @Override
        Layout take() {
            n = 0;
            final Index i = Index.of(index.array());
            index.clear();
            return Layout.options(i, of.take());
        }
    }

    /** Fields of an object; those of four-vectors by the names everybody gives them. */
    static Layout.Fields record(String type, Map<String, Layout> of, int n) {
        final Layout.Fields plain = new Layout.Fields(new ArrayList<>(of.keySet()), new ArrayList<>(of.values()), n, named(type));
        if (type == null) {
            return plain;
        }
        if (type.equals("TLorentzVector") && of.get("fE") != null) {
            final Layout p = of.get("fP");
            return vector(plain, new String[] {"px", "py", "pz", "E"}, inner(p, "x", "px"), inner(p, "y", "py"), inner(p, "z", "pz"), of.get("fE"));
        }
        if (type.equals("TVector3")) {
            return vector(plain, new String[] {"x", "y", "z"}, of.get("fX"), of.get("fY"), of.get("fZ"));
        }
        if (type.equals("TVector2")) {
            return vector(plain, new String[] {"x", "y"}, of.get("fX"), of.get("fY"));
        }
        final boolean four = type.startsWith("ROOT::Math::LorentzVector<");
        if (four || type.startsWith("ROOT::Math::PositionVector") || type.startsWith("ROOT::Math::DisplacementVector")) {
            final Layout c = of.get("fCoordinates");
            for (String set : four ? List.of("fPt fEta fPhi fM", "fPt fEta fPhi fE", "fX fY fZ fT", "fX fY fZ fM")
                : List.of("fX fY fZ", "fRho fEta fPhi", "fR fTheta fPhi", "fRho fZ fPhi", "fX fY", "fR fPhi")) {
                final String[] from = set.split(" ");
                final Layout[] x = Arrays.stream(from).map(f -> inner(c, f)).toArray(Layout[]::new);
                if (Arrays.stream(x).allMatch(java.util.Objects::nonNull)) {
                    final String[] to = new String[from.length];
                    for (int i = 0; i < to.length; i++) {
                        to[i] = switch (from[i]) {
                            case "fPt" -> "pt";
                            case "fM" -> "mass";
                            case "fT" -> "E";
                            case "fX", "fY", "fZ" -> (four ? "p" : "") + (char) (from[i].charAt(1) + 32);
                            case "fR" -> to.length == 2 ? "rho" : "mag";
                            default -> from[i].equals("fE") ? "E" : from[i].substring(1).toLowerCase(java.util.Locale.ROOT);
                        };
                    }
                    return vector(plain, to, x);
                }
            }
        }
        return plain;
    }

    private static Layout.Fields vector(Layout.Fields plain, String[] names, Layout... of) {
        for (Layout x : of) {
            if (x == null) {
                return plain;
            }
        }
        return new Layout.Fields(List.of(names), List.of(of), plain.length, Meta.named(Kinematics.name(names.length == 4, names.length)));
    }

    /** A field of records, by any of some names; null when there is none. */
    private static Layout inner(Layout x, String... names) {
        if (x == null || !(x.type() instanceof Type.Rec r) || r.names() == null) {
            return null;
        }
        for (String n : names) {
            if (r.names().contains(n)) {
                return Slicer.find(x, n);
            }
        }
        return null;
    }

    private static Meta named(String type) {
        if (type == null) {
            return Meta.NONE;
        }
        return Meta.named(type);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Readers from descriptions of classes
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * @param head how many bytes are in front of those that are read, which the places pointers tell count too
     * @param within the classes that something is made for at the moment, one in the other
     */
    record Classes(Streamers streamers, ObjectReader reader, int[] head, Set<String> within) {

        Classes(Streamers streamers, ObjectReader reader) {
            this(streamers, reader, new int[1], new LinkedHashSet<>());
        }

        /** The same for another branch, which other bytes are read for. */
        Classes anew() {
            return new Classes(streamers, reader);
        }

        private static final Pattern NOISE = Pattern.compile("\\bstd::|\\bconst\\b|\\bROOT::VecOps::(?=RVec)");

        /** The arguments of a template. */
        private static List<String> arguments(String type) {
            final int a = type.indexOf('<');
            final int z = type.lastIndexOf('>');
            final List<String> out = new ArrayList<>();
            int depth = 0;
            int from = a + 1;
            for (int i = a + 1; i <= z; i++) {
                final char c = type.charAt(i);
                if (i == z || c == ',' && depth == 0) {
                    out.add(type.substring(from, i).strip());
                    from = i + 1;
                } else if (c == '<') {
                    depth++;
                } else if (c == '>') {
                    depth--;
                }
            }
            return out;
        }

        /** Reads values of a type of C++. */
        Item of(String declared) {
            return of(declared, null);
        }

        /** The same for a class of which something says which description is its own (null: the objects themselves). */
        Item of(String declared, Streamers.Info own) {
            final String type = NOISE.matcher(declared).replaceAll("").strip();
            final int kind = ObjectReader.basicType(type);
            if (kind != 0) {
                return number(kind, "");
            }
            if (type.endsWith("*")) {
                final String to = type.substring(0, type.length() - 1).strip();
                return new Pointer(to, of(to), this);
            }
            final int at = type.indexOf('<');
            final String outer = at < 0 ? type : type.substring(0, at).strip();
            switch (outer) {
                case "string", "TString", "basic_string" -> {
                    return new Words(false);
                }
                case "vector", "list", "deque", "set", "multiset", "unordered_set", "unordered_multiset", "forward_list", "RVec" -> {
                    return new Many(of(arguments(type).get(0)), null);
                }
                case "map", "multimap", "unordered_map", "unordered_multimap" -> {
                    return new Many(of(arguments(type).get(0)), of(arguments(type).get(1)));
                }
                case "bitset" -> {
                    return new Many(new Plain(DType.BOOL), null);
                }
                case "TArrayC", "TArrayS", "TArrayI", "TArrayL", "TArrayL64", "TArrayF", "TArrayD" -> {
                    final String c = type.substring(6);
                    return new Many(new Plain(switch (c) {
                        case "C" -> DType.INT8;
                        case "S" -> DType.INT16;
                        case "I" -> DType.INT32;
                        case "F" -> DType.FLOAT32;
                        case "D" -> DType.FLOAT64;
                        default -> DType.INT64;
                    }), null);
                }
                case "TObject" -> {
                    return new Base();
                }
                case "TNamed" -> {
                    final Row r = new Row("TNamed", 1, 0);
                    r.names.addAll(List.of("", "fName", "fTitle"));
                    r.of.addAll(List.of(new Base(), new Words(false), new Words(false)));
                    return r;
                }
                case "TDatime" -> {
                    return new Dated();
                }
                case "TMatrixTSym", "TMatrixDSym", "TMatrixFSym" -> {
                    final boolean single = type.contains("float") || type.equals("TMatrixFSym");
                    final String base = single ? "TMatrixTBase<float>" : "TMatrixTBase<double>";
                    final Streamers.Info info = streamers.find(base, -1);
                    final Row r = info == null ? null : row(info);
                    final Plain rows = r == null ? null : counter(r, "fNrows");
                    if (rows == null) {
                        throw new Unread("the class " + base + ", which the file does not describe");
                    }
                    return new Symmetric(r, rows, single ? DType.FLOAT32 : DType.FLOAT64);
                }
                case "TClonesArray" -> throw new Unread("clones in one branch, of a class that only the entries name");
                default -> {
                    if (own != null) {
                        return row(own);
                    }
                    final List<Streamers.Info> known = streamers.versions(streamers.knows(type) ? type : declared.strip());
                    if (known.size() > 1) {
                        return new Versions(type, versions(known));
                    }
                    if (known.size() == 1) {
                        return row(known.get(0));
                    }
                    if (outer.equals("pair")) {
                        final Row r = new Row(null);
                        r.names.addAll(List.of("first", "second"));
                        r.of.add(of(arguments(type).get(0)));
                        r.of.add(of(arguments(type).get(1)));
                        return r;
                    }
                    throw new Unread("the class " + type + ", which the file does not describe");
                }
            }
        }

        /** What reads each version of a class; null for one that cannot be read, which may be one that no object is of. */
        private List<Row> versions(List<Streamers.Info> of) {
            final List<Row> out = new ArrayList<>();
            Unread why = null;
            for (Streamers.Info i : of) {
                try {
                    out.add(row(i));
                } catch (Unread e) {
                    out.add(null);
                    why = e;
                }
            }
            if (out.stream().allMatch(java.util.Objects::isNull)) {
                throw why;
            }
            return out;
        }

        Item number(int kind, String comment) {
            if (kind == Streamers.K_DOUBLE32 || kind == Streamers.K_FLOAT16) {
                return new Short(reader, kind, comment);
            }
            final DType t = basic(kind);
            if (t == null) {
                throw new Unread("numbers of kind " + kind);
            }
            return new Plain(t);
        }

        Row row(Streamers.Info info) {
            if (!within.add(info.name())) {
                throw new Unread("a class that has itself inside, " + info.name());
            }
            try {
                final Row r = new Row(info.name(), info.version(), info.checksum());
                for (Streamers.Element e : info.elements()) {
                    final Item x;
                    if (e.isBase()) {
                        x = e.name().equals("TObject") ? new Base() : of(e.name(), streamers.find(e.name(), e.baseVersion(), e.baseChecksum()));
                        if (x instanceof Row b) {
                            b.isBase = true;
                        }
                    } else {
                        x = member(e, r);
                    }
                    r.names.add(e.isBase() && x instanceof Many ? "fArray" : e.name());
                    r.of.add(x);
                }
                return r;
            } finally {
                within.remove(info.name());
            }
        }

        private static Plain counter(Row r, String name) {
            for (int i = 0; i < r.of.size(); i++) {
                if (r.of.get(i) instanceof Plain p && r.names.get(i).equals(name)) {
                    return p;
                }
                if (r.of.get(i) instanceof Row b && b.isBase) {
                    final Plain p = counter(b, name);
                    if (p != null) {
                        return p;
                    }
                }
            }
            return null;
        }

        private static int[] dims(Streamers.Element e) {
            return e.arrayDim() > 0 ? Arrays.copyOf(e.maxIndex(), e.arrayDim()) : new int[] {e.arrayLength()};
        }

        /** The type of a member of a class or of one it is based on; null when there is none of that name. */
        String member(String type, String name) {
            final Streamers.Info info = type == null ? null : streamers.find(type, -1);
            if (info != null) {
                for (Streamers.Element e : info.elements()) {
                    final String t = !e.isBase() && e.name().equals(name) ? e.typeName().replace("*", "").strip() : e.isBase() ? member(e.name(), name) : null;
                    if (t != null) {
                        return t;
                    }
                }
            }
            return null;
        }

        /** A member of a class, among those before it one that says how many elements it has when that changes. */
        Item member(Streamers.Element e, Row in) {
            final int t = e.type();
            final boolean number = t > 0 && t < Streamers.K_OBJECT && t % Streamers.K_OFFSET_L != Streamers.K_CHARSTAR && !e.isSTL();
            if (number && t < Streamers.K_OFFSET_L) {
                return number(t, e.title());
            }
            if (number && t > Streamers.K_OFFSET_L && t < Streamers.K_OFFSET_P) {
                return new Fixed(number(t - Streamers.K_OFFSET_L, e.title()), dims(e));
            }
            final Item x = number && t > Streamers.K_OFFSET_P ? new Pointed(size(in, e), number(t - Streamers.K_OFFSET_P, e.title()), true, Math.max(1, e.arrayLength()))
                : whole(e, in);
            return e.arrayLength() > 0 ? new Fixed(x, dims(e)) : x;
        }

        private static Plain size(Row in, Streamers.Element e) {
            final Plain count = in == null ? null : counter(in, e.countName());
            if (count == null) {
                throw new Unread("an array whose size, " + e.countName() + ", is nowhere");
            }
            return count;
        }

        /** What is not a number. */
        private Item whole(Streamers.Element e, Row in) {
            if (e.kind().equals("TStreamerSTLstring") || e.type() == Streamers.K_STLSTRING) {
                return new Words(false);
            }
            if (e.isSTL()) {
                // a pointer to a collection is written as what it points to
                final String type = e.typeName().replaceFirst("[*\\s]+$", "");
                final List<String> of = arguments(type);
                if (of.size() == 1 && e.ctype() > 0 && e.ctype() < Streamers.K_OFFSET_L && ObjectReader.basicType(of.get(0)) == 0 && !streamers.knows(of.get(0))) {
                    // names given to numbers
                    return new Many(number(e.ctype(), ""), null);
                }
                return of(type);
            }
            // that it is an array is told by the kind, too
            final int t = e.type() > Streamers.K_OFFSET_L + Streamers.K_OBJECT - 1 && e.type() < Streamers.K_STL || e.type() == Streamers.K_OFFSET_L + Streamers.K_CHARSTAR
                || e.type() == Streamers.K_OFFSET_L + Streamers.K_STREAMLOOP ? e.type() - Streamers.K_OFFSET_L : e.type();
            return switch (t) {
                case Streamers.K_TSTRING -> new Words(false);
                case Streamers.K_CHARSTAR -> new Words(true);
                case Streamers.K_OBJECT, Streamers.K_ANY, Streamers.K_OBJECTP, Streamers.K_ANYP, Streamers.K_TOBJECT, Streamers.K_TNAMED ->
                    of(e.typeName().replace("*", "").strip());
                case Streamers.K_OBJECTPP, Streamers.K_ANYPP -> of(e.typeName().replace("*", "").strip() + "*");
                case Streamers.K_STREAMLOOP -> {
                    final boolean pointers = e.typeName().strip().endsWith("**");
                    yield new Looped(size(in, e), of(e.typeName().replace("*", "").strip() + (pointers ? "*" : "")), Math.max(1, e.arrayLength()));
                }
                default -> throw new Unread("a member of kind " + t + ", " + e.typeName() + " " + e.name());
            };
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Branches
    // ------------------------------------------------------------------------------------------------------------------

    /** What makes elements of a basket; {@code first} is the entry it begins with. */
    private interface Decode {
        Layout of(Basket b, int first);
    }

    /** Fields by name, those of a member that is an object together under its own; and the class they are of. */
    private static final class Group extends LinkedHashMap<String, Object> {
        private static final long serialVersionUID = 1L;
        final String type;

        Group(String type) {
            this.type = type;
        }

        static String type(Map<?, ?> m) {
            return m instanceof Group g ? g.type : null;
        }
    }

    /** The branches that say how many elements others have. */
    private static final class Leaves {
        private final Map<RObject, RTree.RBranch> of = new java.util.IdentityHashMap<>();
        private final Map<String, RTree.RBranch> byName = new LinkedHashMap<>();

        Leaves(RTree t) {
            for (RTree.RBranch b : t.allBranches()) {
                for (RObject f : b.leaves()) {
                    of.put(f, b);
                    byName.putIfAbsent(f.string("fName"), b);
                }
            }
        }

        RTree.RBranch branch(RObject leaf) {
            final RTree.RBranch b = of.get(leaf);
            return b != null ? b : byName.get(leaf.string("fName"));
        }
    }

    private static final class Reading {
        private final Raw file;
        private final Classes classes;
        private final int entries;
        final Map<String, String> skipped = new LinkedHashMap<>();

        Reading(Raw file, Classes classes, int entries) {
            this.file = file;
            this.classes = classes;
            this.entries = entries;
        }

        /** The column of a branch that has data, its baskets read when they are needed. */
        private Layout column(RTree.RBranch b, Counts counts, Decode how) {
            final Baskets k = new Baskets(file, b.object(), entries);
            final Type t = how.of(new Basket(new byte[0], new int[1], 0, 0), 0).type();
            if (k.seek.length == 0 && entries > 0) {
                throw new Unread("a branch of no data");
            }
            final List<SoftReference<Layout>> read = new ArrayList<>();
            for (int i = 0; i < k.seek.length; i++) {
                read.add(new SoftReference<>(null));
            }
            final int[] starts = k.seek.length == 0 ? new int[] {0, 0} : k.starts;
            return Stored.pieces(t, starts, k.name, (i, wanted) -> {
                Layout x;
                synchronized (read) {
                    x = read.get(i).get();
                }
                if (x == null) {
                    final Basket q = k.basket(i, counts);
                    try {
                        x = how.of(q, starts[i]);
                    } catch (RuntimeException e) {
                        throw new IllegalArgumentException("basket " + i + " of branch " + k.name + " cannot be read: " + e.getMessage(), e);
                    }
                    final int n = starts[i + 1] - starts[i];
                    if (x.length < n) {
                        throw new IllegalArgumentException("basket " + i + " of branch " + k.name + " has " + x.length + " entries, not " + n);
                    }
                    x = x.slice(0, n);
                    synchronized (read) {
                        read.set(i, new SoftReference<>(x));
                    }
                }
                return x;
            });
        }

        /** Reads something at the beginning of each entry. */
        private interface Start {
            void read(RBuffer b, int entry);
        }

        /**
         * What an item makes of the entries of baskets, each read in some way: what is read of one has to be all there is of it,
         * or nothing.
         */
        private static Decode entries(Classes in, Item x, java.util.function.Function<Basket, Start> way) {
            return (b, first) -> {
                synchronized (x) {
                    if (b.entries > 0) {
                        in.head[0] = b.keylen;
                        final Start s = way.apply(b);
                        final RBuffer r = new RBuffer(b.data, 0, b.bytes(), b.keylen);
                        for (int i = 0; i < b.entries; i++) {
                            r.position(b.from(i));
                            s.read(r, i);
                            if (r.position() != b.from(i)) {
                                end(r, b.to(i), "entry " + ((long) first + i));
                            }
                        }
                    }
                    return x.take();
                }
            };
        }

        /** Each entry one value read by an item. */
        private static Decode each(Classes in, Item x) {
            return entries(in, x, b -> (r, i) -> x.read(r, 1));
        }

        /**
         * Whole objects: nothing is in front of their members, for the branch says of which class they are. When the class writes
         * them itself they are behind a header, which then counts exactly the bytes of each entry.
         */
        private static Decode objects(Classes in, Row x) {
            return entries(in, x, b -> {
                boolean headed = true;
                for (int i = 0; i < b.entries && headed; i++) {
                    final int n = b.to(i) - b.from(i);
                    headed = n >= 6 && Integer.reverseBytes(Bytes.int4(b.data, b.from(i))) == (0x40000000 | n - 4);
                }
                return headed ? (r, i) -> x.read(r, 1) : (r, i) -> x.members(r, 1, false);
            });
        }

        /** Numbers of a type after some bytes, as many as there is room for: lists, or those of rows of several. */
        private static Decode lists(DType t, int head, int[] dims) {
            int row = t.bytes();
            for (int d : dims) {
                row *= d;
            }
            final int step = row;
            return (b, first) -> {
                final int[] sizes = new int[b.entries];
                long all = 0;
                for (int i = 0; i < b.entries; i++) {
                    final int n = b.to(i) - b.from(i) - head;
                    if (n < 0 && b.to(i) != b.from(i) || step != 0 && n > 0 && n % step != 0) {
                        throw new IllegalArgumentException("entry " + ((long) first + i) + " has " + (n + head) + " bytes, which are no whole number of " + t);
                    }
                    sizes[i] = step == 0 || n < 0 ? 0 : n / step;
                    all += (long) sizes[i] * step;
                }
                final byte[] x = new byte[Math.toIntExact(all)];
                int at = 0;
                for (int i = 0; i < b.entries; i++) {
                    final int n = sizes[i] * step;
                    System.arraycopy(b.data, b.from(i) + head, x, at, n);
                    at += n;
                }
                return new Layout.Lists(Spans.counts(sizes), dense(numbers(t, x, 0, x.length / t.bytes()), step == 0 ? 0 : x.length / step, dims));
            };
        }

        private static Decode fixed(DType t, int[] dims) {
            int many = 1;
            for (int d : dims) {
                many *= d;
            }
            final int all = many;
            return (b, first) -> {
                if (b.bytes() != (long) b.entries * all * t.bytes()) {
                    throw new IllegalArgumentException("its " + b.entries + " entries have " + b.bytes() + " bytes, not those of " + all + " " + t + " each");
                }
                return dense(numbers(t, b.data, 0, b.entries * all), b.entries, dims);
            };
        }

        /** The values of a number of elements at each entry, which another branch has. */
        private static Decode counted(Classes in, Item x, Layout counts, Sizes size) {
            return (b, first) -> {
                final int[] sizes = b.entries == 0 ? new int[0] : ints(counts, first, first + b.entries);
                final Start before = size == null ? null : size.of(first, b.entries);
                return new Layout.Lists(Spans.counts(sizes), entries(in, x, q -> (r, i) -> {
                    if (sizes[i] > 0) {
                        if (before != null) {
                            before.read(r, i);
                        }
                        x.read(r, sizes[i]);
                    }
                }).of(b, first));
            };
        }

        private static int[] ints(Layout counts, int from, int to) {
            return ((Layout.Numbers) counts.slice(from, to).now()).column.ints();
        }

        /**
         * How many elements arrays have when that is a member with a branch of its own: before an entry is read, what reads them
         * is told those of its objects.
         */
        private record Sizes(Plain told, Layout column) {

            Start of(int first, int n) {
                if (n == 0) {
                    return null;
                }
                final Layout x = column.slice(first, first + n).now();
                if (x instanceof Layout.Lists l) {
                    final int[] all = l.packed().content.now() instanceof Layout.Numbers v ? v.column.ints() : new int[0];
                    final int[] at = new int[n + 1];
                    for (int i = 0; i < n; i++) {
                        at[i + 1] = at[i] + l.spans.length(i);
                    }
                    return (r, i) -> told.last = Arrays.copyOfRange(all, at[i], at[i + 1]);
                }
                final int[] all = ((Layout.Numbers) x).column.ints();
                return (r, i) -> told.last = new int[] {all[i]};
            }
        }

        /** A member that is an array of a size told by another one, which has to be known. */
        private static Row told(String name, Plain size) {
            final Row r = new Row(null);
            r.names.add(name);
            r.of.add(size);
            return r;
        }

        private Layout leaves(RTree.RBranch b, Leaves by) {
            final List<RObject> all = b.leaves();
            if (all.size() == 1) {
                return leaf(b, all.get(0), by);
            }
            // several numbers in each entry, one after another
            final Classes in = classes.anew();
            final Row r = new Row(null);
            final List<Sizes> outside = new ArrayList<>();
            for (RObject f : all) {
                Item x = f.className.equals("TLeafC") ? new Words(false) : in.number(kind(f), f.string("fTitle"));
                final int[] dims = dims(f);
                x = dims.length > 0 && !(x instanceof Words) ? new Fixed(x, dims) : x;
                final RObject count = f.object("fLeafCount");
                if (count != null) {
                    final int at = all.indexOf(count);
                    if (at < 0) {
                        final Layout sizes = count(count, by);
                        if (sizes == null) {
                            throw new Unread("an array whose size, " + count.string("fName") + ", is nowhere");
                        }
                        outside.add(new Sizes(new Plain(DType.INT32), sizes));
                        x = new Pointed(outside.get(outside.size() - 1).told, x, false, 1);
                    } else if (r.of.size() > at && r.of.get(at) instanceof Plain p) {
                        x = new Pointed(p, x, false, 1);
                    } else {
                        throw new Unread("an array whose size, " + count.string("fName") + ", comes after it");
                    }
                }
                r.names.add(f.string("fName"));
                r.of.add(x);
            }
            return column(b, null, (q, first) -> {
                final List<Start> before = outside.stream().map(s -> s.of(first, q.entries)).toList();
                return entries(in, r, z -> (s, i) -> {
                    before.forEach(o -> o.read(s, i));
                    r.members(s, 1, false);
                }).of(q, first);
            });
        }

        /** How many elements a leaf says others have. */
        private Layout count(RObject leaf, Leaves by) {
            final RTree.RBranch b = by.branch(leaf);
            if (b == null) {
                return null;
            }
            final Layout x = leaves(b, by);
            return b.leaves().size() == 1 ? x : Slicer.find(x, leaf.string("fName"));
        }

        private static int kind(RObject leaf) {
            if (leaf.has("@unread")) {
                throw new Unread(leaf.string("@unread"));
            }
            final boolean u = leaf.number("fIsUnsigned") != 0;
            return switch (leaf.className) {
                case "TLeafB" -> u ? Streamers.K_UCHAR : Streamers.K_CHAR;
                case "TLeafS" -> u ? Streamers.K_USHORT : Streamers.K_SHORT;
                case "TLeafI" -> u ? Streamers.K_UINT : Streamers.K_INT;
                case "TLeafL", "TLeafG" -> u ? Streamers.K_ULONG64 : Streamers.K_LONG64;
                case "TLeafF" -> Streamers.K_FLOAT;
                case "TLeafD" -> Streamers.K_DOUBLE;
                case "TLeafO" -> Streamers.K_BOOL;
                case "TLeafD32" -> Streamers.K_DOUBLE32;
                case "TLeafF16" -> Streamers.K_FLOAT16;
                default -> throw new Unread("leaves of class " + leaf.className);
            };
        }

        /** The sizes that do not change, from the title or else from how many numbers there are. */
        private static int[] dims(RObject leaf) {
            final List<Integer> d = new ArrayList<>();
            final Matcher m = DIMENSION.matcher(leaf.string("fTitle"));
            int all = 1;
            while (m.find()) {
                if (m.group(1).matches("\\d+")) {
                    d.add(Integer.parseInt(m.group(1)));
                    all *= d.get(d.size() - 1);
                }
            }
            final int n = Math.max(1, leaf.integer("fLen"));
            if (all != n) {
                return n == 1 ? new int[0] : new int[] {n};
            }
            return d.stream().mapToInt(Integer::intValue).toArray();
        }

        private Layout leaf(RTree.RBranch b, RObject f, Leaves by) {
            final Classes in = classes.anew();
            if (f.className.equals("TLeafC")) {
                return column(b, null, each(in, new Words(false)));
            }
            if (f.className.equals("TLeafObject")) {
                // the name of the class, then the object
                final boolean named = f.number("fVirtual") != 0;
                final Item x = some(in.of(b.object().string("fClassName")));
                return column(b, null, entries(in, x, q -> (r, i) -> {
                    if (named) {
                        r.skip(r.u8() + 1);
                    }
                    x.read(r, 1);
                }));
            }
            final int kind = kind(f);
            final DType t = basic(kind);
            final int[] dims = dims(f);
            final Item one = in.number(kind, f.string("fTitle"));
            final Item x = dims.length == 0 ? one : new Fixed(one, dims);
            final RObject count = f.object("fLeafCount");
            if (count == null) {
                return column(b, null, t != null ? fixed(t, dims) : each(in, x));
            }
            final Layout counts = count(count, by);
            if (t == null) {
                if (counts == null) {
                    throw new Unread("an array whose size, " + count.string("fName") + ", is nowhere");
                }
                return column(b, places(counts), counted(in, x, counts, null));
            }
            return column(b, counts == null ? null : places(counts), lists(t, 0, dims));
        }

        /** The places of entries of elements that have as many bytes each. */
        private static Counts places(Layout counts) {
            return (first, n, bytes) -> {
                final int[] c = ints(counts, first, first + n);
                long all = 0;
                for (int k : c) {
                    all += k;
                }
                if (all == 0 ? bytes != 0 : bytes % all != 0) {
                    return null;
                }
                final int[] at = new int[n + 1];
                for (int i = 0; i < n; i++) {
                    at[i + 1] = at[i] + (int) (c[i] * (bytes / Math.max(1, all)));
                }
                return at;
            };
        }

        /** The column of the member that says how many elements the arrays of a branch have, and what is told them. */
        private Sizes sizes(RTree.RBranch b, Layout counts) {
            final Streamers.Element e = b.element();
            final RTree.RBranch c = b.sizes();
            if (c == null) {
                throw new Unread("an array whose size, " + e.countName() + ", is nowhere");
            }
            final Classes in = classes.anew();
            final Layout x = counts == null ? whole(c, in, in.member(c.element(), null)) : member(c, counts);
            if (x == null) {
                throw new Unread("an array whose size, " + e.countName() + ", cannot be read");
            }
            return new Sizes(new Plain(DType.INT32), x);
        }

        /** A branch and those under it; null when there is nothing in it that can be read. */
        Layout branch(RTree.RBranch b, List<String> over, Leaves by) {
            try {
                if (b.object().has("@unread")) {
                    throw new Unread(b.object().string("@unread"));
                }
                if (!b.isElement()) {
                    return b.children().isEmpty() || !b.leaves().isEmpty() ? leaves(b, by) : fields(b, over, by, null);
                }
                final int type = b.type();
                if (type == 3 || type == 4) {
                    return collection(b, over);
                }
                if (!b.children().isEmpty()) {
                    return fields(b, over, by, b.id() < 0 ? b.elementClass() : b.element() == null ? null : b.element().typeName());
                }
                final int kind = b.streamerType();
                final Classes in = classes.anew();
                if (b.id() >= 0) {
                    final Streamers.Element e = b.element();
                    if (e == null) {
                        if (basic(kind) != null) {
                            return column(b, null, fixed(basic(kind), new int[0]));
                        }
                        throw new Unread("a member its class, " + b.elementClass() + ", does not have");
                    }
                    final DType t = kind > Streamers.K_OFFSET_P && kind < Streamers.K_OBJECT && e.arrayLength() <= 1 ? basic(kind - Streamers.K_OFFSET_P) : null;
                    if (t != null) {
                        // a pointer: a byte that says whether there is anything, then it
                        return column(b, null, lists(t, 1, new int[0]));
                    }
                    if (!e.countName().isEmpty()) {
                        final Sizes s = sizes(b, null);
                        final Item x = some(in.member(e, told(e.countName(), s.told)));
                        return column(b, null, (q, first) -> {
                            final Start before = s.of(first, q.entries);
                            return entries(in, x, z -> (r, i) -> {
                                before.read(r, i);
                                x.read(r, 1);
                            }).of(q, first);
                        });
                    }
                    return whole(b, in, some(in.member(e, null)));
                }
                final Item x = some(in.of(b.elementClass(), b.info()));
                return x instanceof Row r ? column(b, null, objects(in, r)) : whole(b, in, x);
            } catch (Unread e) {
                skipped.put(b.name(), e.getMessage());
                return null;
            }
        }

        private Layout whole(RTree.RBranch b, Classes in, Item x) {
            if (x instanceof Plain p) {
                return column(b, null, fixed(p.type, new int[0]));
            }
            if (x instanceof Fixed f && f.of instanceof Plain p) {
                return column(b, null, fixed(p.type, f.dims));
            }
            if (x instanceof Many m && m.values == null && m.of instanceof Plain p) {
                // most common: a header of ten bytes, then the numbers
                final Decode fast = lists(p.type, 10, new int[0]);
                final Decode slow = each(in, x);
                return column(b, null, (q, first) -> {
                    for (int i = 0; i < q.entries; i++) {
                        final int at = q.from(i);
                        final int n = q.to(i) - at;
                        if (n < 10 || (q.data[at] & 0xC0) != 0x40 || (n - 10) != (long) Integer.reverseBytes(Bytes.int4(q.data, at + 6)) * p.type.bytes()) {
                            return slow.of(q, first);
                        }
                    }
                    return fast.of(q, first);
                });
            }
            return column(b, null, each(in, x));
        }

        /** The name of a branch without those of the ones it is under, nor its dimensions. */
        private static String shortName(String name, List<String> over) {
            String s = name;
            final int d = s.indexOf('[');
            s = d > 0 ? s.substring(0, d) : s;
            for (int i = over.size() - 1; i >= 0; i--) {
                final String p = over.get(i).endsWith(".") ? over.get(i) : over.get(i) + ".";
                if (s.length() > p.length() && s.startsWith(p)) {
                    s = s.substring(p.length());
                    break;
                }
            }
            return s.endsWith(".") && s.length() > 1 ? s.substring(0, s.length() - 1) : s;
        }

        private static List<String> under(List<String> over, String name) {
            final List<String> all = new ArrayList<>(over);
            all.add(name);
            return all;
        }

        /** The columns of the branches under one, by name; a name with points in it is that of a field of a record. */
        private Group columns(RTree.RBranch b, String type, List<String> over, java.util.function.Function<RTree.RBranch, Layout> read) {
            final Group out = new Group(type);
            for (RTree.RBranch c : b.children()) {
                final Streamers.Element e = c.isElement() && c.id() >= 0 ? c.element() : null;
                if (e != null && e.isBase() && !c.children().isEmpty()) {
                    // what comes from a class it is based on is its own
                    columns(c, e.name(), under(over, c.name()), read).forEach(out::putIfAbsent);
                    continue;
                }
                if (e != null && (e.name().equals("TObject") || e.name().equals("fUniqueID") || e.name().equals("fBits")) && c.elementClass().equals("TObject")
                    || e != null && e.isBase() && e.name().equals("TObject")) {
                    continue;
                }
                final Layout x = read.apply(c);
                if (x != null) {
                    put(out, shortName(c.name(), over), x);
                }
            }
            return out;
        }

        private void put(Group out, String name, Layout x) {
            final int dot = name.indexOf('.');
            if (dot > 0 && dot < name.length() - 1) {
                final String first = name.substring(0, dot);
                if (out.computeIfAbsent(first, k -> new Group(classes.member(out.type, k))) instanceof Group g) {
                    put(g, name.substring(dot + 1), x);
                    return;
                }
            }
            String free = name;
            for (int k = 2; out.containsKey(free); k++) {
                free = name + "_" + k;
            }
            out.put(free, x);
        }

        /** Records of columns, one of them for each entry. */
        private static Layout.Fields together(Map<String, Object> of, int n, String type) {
            final Map<String, Layout> all = new LinkedHashMap<>();
            of.forEach((k, v) -> all.put(k, v instanceof Group g ? together(g, n, g.type) : (Layout) v));
            return record(type, all, n);
        }

        private Layout fields(RTree.RBranch b, List<String> over, Leaves by, String declared) {
            final List<String> in = under(over, b.name());
            final String type = declared == null || declared.isEmpty() ? null : declared.replace("*", "").strip();
            final Group of = columns(b, type, in, c -> branch(c, in, by));
            if (of.isEmpty()) {
                throw new Unread("nothing under it can be read");
            }
            return together(of, entries, type);
        }

        /** A collection whose members have a branch each. */
        private Layout collection(RTree.RBranch b, List<String> over) {
            final Layout counts = column(b, null, fixed(DType.INT32, new int[0]));
            final List<String> in = under(over, b.name());
            final String type = b.object().string("fClonesName");
            Group of = columns(b, type, in, c -> member(c, counts));
            if (of.isEmpty()) {
                throw new Unread("nothing under it can be read");
            }
            if (MAP.matcher(b.elementClass()).find()) {
                // pairs of a map have a key and a value however they are written
                final Group named = new Group(null);
                of.forEach((k, v) -> named.put(k.equals("first") ? "key" : k.equals("second") ? "value" : k, v));
                of = named;
            }
            return zipped(b.name(), counts, of, of.type == null || type.isEmpty() ? null : type);
        }

        private static final Pattern MAP = Pattern.compile("^(?:std::)?(?:unordered_)?(?:multi)?map<");

        private Layout member(RTree.RBranch b, Layout counts) {
            try {
                if (!b.children().isEmpty()) {
                    throw new Unread("a collection in a collection, in branches of its own");
                }
                final Classes in = classes.anew();
                final Streamers.Element e = b.element();
                if (e == null && basic(b.streamerType()) == null) {
                    throw new Unread("a member its class, " + b.elementClass() + ", does not have");
                }
                final Sizes size = e == null || e.countName().isEmpty() ? null : sizes(b, counts);
                final Item x = e == null ? new Plain(basic(b.streamerType())) : some(in.member(e, size == null ? null : told(e.countName(), size.told)));
                if (x instanceof Plain p) {
                    return column(b, places(counts), lists(p.type, 0, new int[0]));
                }
                if (x instanceof Fixed f && f.of instanceof Plain p) {
                    return column(b, places(counts), lists(p.type, 0, f.dims));
                }
                return column(b, x instanceof Short || x instanceof Fixed f && f.of instanceof Short ? places(counts) : null, counted(in, x, counts, size));
            } catch (Unread u) {
                skipped.put(b.name(), u.getMessage());
                return null;
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Lists put side by side
    // ------------------------------------------------------------------------------------------------------------------

    /** One list of records from lists that have as many elements each; the columns are read when their fields are. */
    static Layout zipped(String name, Layout counts, Map<String, Object> of, String type) {
        final int n = counts.length;
        final Map<String, Object> least = empties(of);
        final Type t = new Type.ListOf(Type.VAR, Reading.together(least, 0, type).type(), Meta.NONE);
        final Map<String, String> columns = new LinkedHashMap<>();
        columns(of, "", columns);
        return new Layout.Later(t, n, name, (from, to, wanted) -> {
            final Spans s = Spans.counts(Reading.ints(counts, from, to));
            return new Layout.Lists(s, Reading.together(inside(of, s, from, to), s.total(), type));
        }).from(columns);
    }

    /** The names of the columns that are read for the fields of records, by the paths to these. */
    private static void columns(Map<String, Object> of, String path, Map<String, String> out) {
        of.forEach((k, v) -> {
            if (v instanceof Group g) {
                columns(g, path + k + ".", out);
            } else if (v instanceof Layout.Later l) {
                out.put(path + k, l.name);
            }
        });
    }

    private static Map<String, Object> empties(Map<String, Object> of) {
        final Map<String, Object> out = new Group(Group.type(of));
        of.forEach((k, v) -> out.put(k, v instanceof Group g ? empties(g) : Shapes.empty(((Type.ListOf) ((Layout) v).type()).of())));
        return out;
    }

    private static Map<String, Object> inside(Map<String, Object> of, Spans s, int from, int to) {
        final Map<String, Object> out = new Group(Group.type(of));
        of.forEach((k, v) -> out.put(k, v instanceof Group g ? inside(g, s, from, to) : elements(k, (Layout) v, s, from, to)));
        return out;
    }

    private static Layout elements(String name, Layout x, Spans s, int from, int to) {
        final Type of = ((Type.ListOf) x.type()).of();
        return new Layout.Later(of, s.total(), name, () -> {
            final Layout.Lists l = ((Layout.Lists) x.slice(from, to).now()).packed();
            final int bad = l.spans.mismatch(s);
            if (bad >= 0) {
                throw new IllegalArgumentException("entry " + (from + bad) + " has " + l.spans.length(bad) + " elements in " + name + " and " + s.length(bad)
                    + " in what it goes with");
            }
            return l.content;
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The file
    // ------------------------------------------------------------------------------------------------------------------

    private static boolean isRemote(String place) {
        return place.contains("://") || place.contains("#");
    }

    static RootIO open(String place) throws IOException {
        return isRemote(place) ? RootIO.open(place) : RootIO.open(Path.of(place));
    }

    /** A tree as an array of its entries: the one of a name, or the only one of the file. */
    static Sheaf read(String place, String which) throws IOException {
        final RootIO io = open(place);
        boolean keep = false;
        try {
            String name = which;
            if (name == null) {
                final List<String> all = names(io);
                final List<String> first = all.stream().filter(s -> s.indexOf('/') < 0).toList();
                if (all.size() != 1 && first.size() != 1) {
                    throw new IllegalArgumentException(all.isEmpty() ? place + " has no tree; it has " + some(io.paths())
                        : place + " has several trees: say which one, as " + io.file().getPath().getFileName() + "#" + all.get(0) + " or with tree=\"" + all.get(0) + "\"; it has "
                            + some(all));
                }
                name = first.isEmpty() ? all.get(0) : first.get(0);
            } else if (io.key(name) == null) {
                final List<String> all = names(io);
                final String last = name.substring(name.lastIndexOf('/') + 1);
                final List<String> near = all.stream().filter(s -> s.equals(last) || s.endsWith("/" + last)).toList();
                throw new IllegalArgumentException("there is no tree '" + name + "' in " + place + (all.isEmpty() ? "" : ": there is " + some(near.isEmpty() ? all : near)));
            }
            final Raw file;
            if (isRemote(place)) {
                keep = true;
                file = Ntuples.raw(io.file());
            } else {
                final Bytes.Source s = Bytes.Source.of(Path.of(place));
                file = s::read;
            }
            if (Ntuples.is(io.key(name))) {
                return Ntuples.read(io, file, name);
            }
            final RTree t = io.tree(name);
            final int n = Math.toIntExact(t.entries());
            final Reading r = new Reading(file, new Classes(io.streamers(), io.reader()), n);
            final Leaves by = new Leaves(t);
            final Map<String, Object> of = new LinkedHashMap<>();
            for (RTree.RBranch b : t.branches()) {
                final Layout x = r.branch(b, List.of(), by);
                if (x != null) {
                    final String s = Reading.shortName(b.name(), List.of());
                    String free = s;
                    for (int k = 2; of.containsKey(free); k++) {
                        free = s + "_" + k;
                    }
                    of.put(free, x);
                }
            }
            final Map<String, Layout> all = new LinkedHashMap<>();
            of.forEach((k, v) -> all.put(k, (Layout) v));
            final Sheaf x = Sheaf.of(new Layout.Fields(new ArrayList<>(all.keySet()), new ArrayList<>(all.values()), n, Meta.NONE));
            return r.skipped.isEmpty() ? x : x.noting(Map.of("@skipped", r.skipped));
        } finally {
            if (!keep) {
                io.close();
            }
        }
    }

    /** The trees of a file, of the old kind and of the new one: those of its first folder, then those of the folders in it by their paths. */
    static List<String> names(RootIO io) throws IOException {
        final Set<String> all = new LinkedHashSet<>(io.trees());
        all.addAll(Ntuples.names(io));
        folders(io.file().tree(), "", all);
        return new ArrayList<>(all);
    }

    private static void folders(RootNode in, String path, Set<String> out) {
        for (RootNode x : in.children) {
            if (x.directory) {
                folders(x, path + x.name + "/", out);
            } else if (!path.isEmpty() && x.key != null && (x.key.className.equals("TTree") || x.key.className.startsWith("TNtuple") || Ntuples.is(x.key))) {
                out.add(path + x.name);
            }
        }
    }

    /** The first of names that may be many. */
    private static String some(List<String> names) {
        return names.size() <= 12 ? String.join(", ", names) : String.join(", ", names.subList(0, 12)) + " and " + (names.size() - 12) + " more";
    }

    /** The trees of a file, and the branches of each with what they hold. */
    static Map<String, Object> describe(String place) throws IOException {
        final Map<String, Object> out = new LinkedHashMap<>();
        try (RootIO io = open(place)) {
            for (String name : names(io)) {
                if (Ntuples.is(io.key(name))) {
                    out.put(name, Ntuples.describe(io, Ntuples.raw(io.file()), name));
                    continue;
                }
                final RTree t = io.tree(name);
                final Map<String, Object> m = new LinkedHashMap<>();
                m.put("title", t.title());
                m.put("entries", t.entries());
                final Map<String, Object> branches = new LinkedHashMap<>();
                t.allBranches().forEach(b -> branches.put(b.name(), b.typeName()));
                m.put("branches", branches);
                out.put(name, m);
            }
        }
        return out;
    }

    static boolean is(Path p) throws IOException {
        try (java.io.InputStream in = Files.newInputStream(p)) {
            return new String(in.readNBytes(4), StandardCharsets.ISO_8859_1).equals("root");
        }
    }
}
