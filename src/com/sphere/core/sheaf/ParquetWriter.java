package com.sphere.core.sheaf;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.CRC32;

/**
 * Writes Parquet files. Each column of each group of rows is tried on a few of its values in every form that may suit it (as
 * it is, codes of a dictionary, differences, bytes sorted by weight, lengths apart) and written in the one that comes out
 * smallest.
 */
final class ParquetWriter {

    private static final int PLAIN = 0;
    private static final int RUNS = 3;
    private static final int DIFFERENCES = 5;
    private static final int LENGTHS = 6;
    private static final int SHARED = 7;
    private static final int CODES = 8;
    private static final int SPLIT = 9;
    private static final List<String> CODECS = List.of("none", "snappy", "gzip", "lzo", "brotli", "?", "zstd", "lz4");

    /**
     * How a file is written: its compression, the rows of a group, the bytes of a page, pages of the first or the second kind,
     * and for a column by name (or "*") the way it is packed: auto, plain, dictionary, differences, split, lengths, shared.
     */
    record Style(String codec, int rows, int page, int version, Map<String, String> ways, boolean notes) {
        static final Style USUAL = new Style("zstd", 1 << 20, 1 << 20, 1, Map.of(), true);
    }

    /** A column of the file: the names on the way to it, the type of its numbers, how many lists and possible gaps are above. */
    private record Column0(List<String> path, String name, Type type, int physical, int width, int reps, int defs) {
    }

    private final OutputStream out;
    private final Style style;
    private final List<Thrift.Struct> schema = new ArrayList<>();
    private final List<Column0> columns = new ArrayList<>();
    private final List<Thrift.Struct> groups = new ArrayList<>();
    private List<Type> types;
    private List<String> names;
    private byte[] hints;
    private String about;
    private long at;
    private long rows;

    ParquetWriter(OutputStream out, Style style) throws IOException {
        if (!CODECS.contains(style.codec) || style.codec.equals("lzo") || style.codec.equals("brotli") || style.codec.equals("?")) {
            throw new IllegalArgumentException("no compression '" + style.codec + "': zstd, snappy, gzip, lz4 or none");
        }
        if (style.rows < 1 || style.page < 1) {
            throw new IllegalArgumentException("groups of " + style.rows + " rows and pages of " + style.page + " bytes");
        }
        this.out = out;
        this.style = style;
        put(new byte[] {'P', 'A', 'R', '1'});
    }

    private void put(byte[] b) throws IOException {
        out.write(b);
        at += b.length;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The schema
    // ------------------------------------------------------------------------------------------------------------------

    private void begin(Stored.Table t) {
        names = t.names();
        types = t.columns().stream().map(Layout::type).toList();
        about = t.about();
        hints = Arrow.schema(t);
        schema.add(Thrift.struct().set(4, Thrift.text("schema")).set(5, types.size()));
        for (int i = 0; i < types.size(); i++) {
            schema(types.get(i), names.get(i), 0, List.of(names.get(i)), names.get(i), 0, 0);
        }
    }

    private void schema(Type t, String name, int repetition, List<String> path, String said, int r, int d) {
        final Thrift.Struct s = Thrift.struct().set(3, repetition).set(4, Thrift.text(name));
        switch (t) {
            case Type.Opt o when repetition == 0 -> schema(o.of(), name, 1, path, said, r, d + 1);
            case Type.Opt _ -> throw new IllegalStateException();
            case Type.Unknown u when repetition == 0 -> schema(u, name, 1, path, said, r, d + 1);
            case Type.ListOf l -> {
                schema.add(s.set(5, 1).set(6, 3).set(10, Thrift.struct().set(3, Thrift.struct())));
                schema.add(Thrift.struct().set(3, 2).set(4, Thrift.text("list")).set(5, 1));
                final List<String> down = new ArrayList<>(path);
                down.addAll(List.of("list", "element"));
                schema(l.of(), "element", 0, down, said, r + 1, d + 1);
            }
            case Type.Rec c -> {
                schema.add(s.set(5, c.types().size()));
                for (int i = 0; i < c.types().size(); i++) {
                    final String n = c.names() == null ? Integer.toString(i) : c.names().get(i);
                    final List<String> down = new ArrayList<>(path);
                    down.add(n);
                    schema(c.types().get(i), n, 0, down, said + "." + n, r, d);
                }
            }
            case Type.Uni _ -> throw new IllegalStateException();
            default -> {
                final Type of = t instanceof Type.Cat c ? c.of() : t;
                int physical = 1;
                int width = 4;
                switch (of) {
                    case Type.Unknown _ -> s.set(10, Thrift.struct().set(11, Thrift.struct()));
                    case Type.Str x -> {
                        physical = 6;
                        width = 0;
                        if (!x.raw()) {
                            s.set(6, 0).set(10, Thrift.struct().set(1, Thrift.struct()));
                        }
                    }
                    case Type.Num n -> {
                        final DType k = n.of();
                        physical = physical(k);
                        width = physical == 0 ? 0 : physical == 7 ? 2 : physical == 2 || physical == 5 ? 8 : 4;
                        note(s, k);
                    }
                    default -> throw new IllegalArgumentException("no categories of " + of.text() + " in a Parquet file");
                }
                schema.add(s.set(1, physical).set(2, physical == 7 ? width : null));
                columns.add(new Column0(path, said, of, physical, width, r, d));
            }
        }
    }

    private static int physical(DType k) {
        if (k.isBool()) {
            return 0;
        }
        if (k.isFloat()) {
            return k.bytes() == 2 ? 7 : k.bytes() == 4 ? 4 : 5;
        }
        if (k.isTime()) {
            return Arrow.stored(k).unit.equals("D") ? 1 : 2;
        }
        return k.bytes() < 8 ? 1 : 2;
    }

    /** What numbers mean besides their bits. */
    private static void note(Thrift.Struct s, DType k) {
        if (k.kind == DType.Kind.DATETIME) {
            final String u = Arrow.stored(k).unit;
            s.set(10, u.equals("D") ? Thrift.struct().set(6, Thrift.struct()) : Thrift.struct().set(8, Thrift.struct().set(1, false)
                .set(2, Thrift.struct().set(u.equals("us") ? 2 : u.equals("ns") ? 3 : 1, Thrift.struct()))));
            s.set(6, u.equals("D") ? 6 : null);
        } else if (k.isInteger() && k != DType.INT32 && k != DType.INT64) {
            final int bits = 8 * k.bytes();
            s.set(6, (k.isUnsigned() ? 11 : 15) + (bits == 8 ? 0 : bits == 16 ? 1 : bits == 32 ? 2 : 3));
            s.set(10, Thrift.struct().set(10, Thrift.struct().set(1, (byte) bits).set(2, !k.isUnsigned())));
        } else if (k == DType.FLOAT16) {
            s.set(10, Thrift.struct().set(15, Thrift.struct()));
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // From lists to levels
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * The entries of a column on the way down to it: at which depth each begins, how far its path exists, and the place of its
     * element at this point, -1 when there is none.
     */
    private record Walk(byte[] rep, byte[] def, int[] place) {

        static Walk rows(int n) {
            return new Walk(new byte[n], new byte[n], Index.identity(n).array());
        }

        Walk present(Index index, int d) {
            final byte[] f = def.clone();
            final int[] p = new int[place.length];
            for (int i = 0; i < p.length; i++) {
                p[i] = place[i] < 0 ? -1 : index.at(place[i]);
                if (p[i] >= 0) {
                    f[i] = (byte) (d + 1);
                }
            }
            return new Walk(rep, f, p);
        }

        Walk down(Spans s, int r, int d) {
            long n = 0;
            for (int p : place) {
                n += p < 0 ? 1 : Math.max(1, s.length(p));
            }
            final byte[] a = new byte[Math.toIntExact(n)];
            final byte[] f = new byte[a.length];
            final int[] q = new int[a.length];
            int k = 0;
            for (int i = 0; i < place.length; i++) {
                final int p = place[i];
                final int size = p < 0 ? 0 : s.length(p);
                if (size == 0) {
                    a[k] = rep[i];
                    f[k] = def[i];
                    q[k++] = -1;
                    continue;
                }
                final int lo = s.lo(p);
                for (int j = 0; j < size; j++) {
                    a[k] = j == 0 ? rep[i] : (byte) (r + 1);
                    f[k] = (byte) (d + 1);
                    q[k++] = lo + j;
                }
            }
            return new Walk(a, f, q);
        }
    }

    /** A column of a group of rows. */
    private record Sheet(Walk walk, Layout values) {
    }

    private static void shred(Layout x, Type t, Walk w, int r, int d, List<Sheet> to) {
        final Layout y = x.now();
        switch (t) {
            case Type.Opt o -> {
                final Index index = y instanceof Layout.Options p ? p.index : Index.identity(y.length);
                shred(y instanceof Layout.Options p ? p.content : y, o.of(), w.present(index, d), r, d + 1, to);
            }
            case Type.ListOf l -> {
                final Layout.Lists p = (Layout.Lists) y;
                shred(p.content, l.of(), w.down(p.spans, r, d), r + 1, d + 1, to);
            }
            case Type.Rec c -> {
                for (int i = 0; i < c.types().size(); i++) {
                    shred(((Layout.Fields) y).contents.get(i), c.types().get(i), w, r, d, to);
                }
            }
            default -> {
                int n = 0;
                for (int p : w.place) {
                    n += p >= 0 ? 1 : 0;
                }
                final int[] there = new int[n];
                int k = 0;
                for (int p : w.place) {
                    if (p >= 0) {
                        there[k++] = p;
                    }
                }
                to.add(new Sheet(w, t instanceof Type.Unknown ? new Layout.Nothing() : y.take(Index.of(there))));
            }
        }
    }

    /** Some more rows, of the type of the first ones. */
    void write(Sheaf x) throws IOException {
        final Stored.Table t = Stored.table(x, false);
        if (types == null) {
            begin(t);
        } else if (!t.names().equals(names)) {
            throw new IllegalArgumentException("columns " + t.names() + " after rows with columns " + names);
        }
        for (int from = 0; from < t.rows() || t.rows() == 0 && rows == 0 && groups.isEmpty(); from += style.rows) {
            final int n = Math.min(style.rows, t.rows() - from);
            final List<Sheet> sheets = new ArrayList<>();
            for (int i = 0; i < types.size(); i++) {
                Layout c = t.columns().get(i).slice(from, from + n).now();
                c = c.type().equals(types.get(i)) ? c : Shapes.enforce(c, types.get(i));
                shred(c, types.get(i), Walk.rows(n), 0, 0, sheets);
            }
            group(sheets, n);
            if (t.rows() == 0) {
                break;
            }
        }
    }

    private void group(List<Sheet> sheets, int n) throws IOException {
        final Chunk[] done = new Chunk[sheets.size()];
        Par.loop(done.length, 1, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                done[i] = new Chunk(columns.get(i), sheets.get(i));
            }
        });
        final long start = at;
        final List<Thrift.Struct> chunks = new ArrayList<>();
        long whole = 0;
        for (Chunk c : done) {
            chunks.add(Thrift.struct().set(2, 0L).set(3, c.meta(at)));
            whole += c.whole;
            put(c.pages.done());
        }
        groups.add(Thrift.struct().set(1, chunks).set(2, whole).set(3, (long) n).set(5, start).set(6, at - start).set(7, (short) groups.size()));
        rows += n;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // One column of one group
    // ------------------------------------------------------------------------------------------------------------------

    private final class Chunk {
        private final Column0 of;
        private final Walk walk;
        /** The numbers as they are written, or null for text. */
        private byte[] fixed;
        private Layout.Text text;
        private byte[] flags;
        private long[] whole64;
        private final int n;
        private int[] codes;
        private byte[] words;
        private int distinct;
        private final Set<Integer> used = new TreeSet<>(Set.of(RUNS));
        final Bytes.Out pages = new Bytes.Out(1 << 12);
        long whole;
        private int data;
        private byte[] least;
        private byte[] most;

        Chunk(Column0 of, Sheet s) {
            this.of = of;
            this.walk = s.walk;
            final Layout v = s.values.now();
            n = v.length;
            if (v instanceof Layout.Coded c && c.dictionary.length > 0) {
                values(c.dictionary.now());
                words = plain(0, c.dictionary.length);
                distinct = c.dictionary.length;
                codes = c.codes.array();
                fixed = null;
                text = null;
                flags = null;
                whole64 = null;
                values(c.decoded().now());
            } else {
                values(v instanceof Layout.Coded ? Shapes.empty(of.type) : v);
            }
            final String said = style.ways.getOrDefault(of.name, style.ways.getOrDefault("*", "auto"));
            final int way = codes != null && said.equals("auto") ? CODES : choose(said);
            range();
            write(way);
        }

        /** The numbers in the bits of the file. */
        private void values(Layout v) {
            switch (v) {
                case Layout.Nothing _ -> fixed = new byte[0];
                case Layout.Text t -> text = t.packed();
                case Layout.Numbers m when of.physical == 0 -> flags = m.column.flags();
                case Layout.Numbers m -> {
                    Column c = m.column;
                    if (c.type.isTime()) {
                        final DType u = Arrow.stored(c.type);
                        c = c.cast(u.kind == DType.Kind.DATETIME && u.unit.equals("s") ? DType.datetime("ms") : u).cast(DType.INT64);
                    }
                    if (of.physical == 1 || of.physical == 2) {
                        whole64 = c.type == DType.UINT64 ? Column.of(DType.INT64, c.cells()).longs() : c.cast(DType.INT64).longs();
                        c = of.physical == 2 ? Column.of(DType.INT64, whole64) : Column.of(DType.INT32, narrow(whole64));
                    }
                    fixed = Bytes.of(c);
                }
                default -> throw new IllegalArgumentException("no column of " + v.type().text());
            }
        }

        private static int[] narrow(long[] v) {
            final int[] out = new int[v.length];
            for (int i = 0; i < out.length; i++) {
                out[i] = (int) v[i];
            }
            return out;
        }

        // Ways to write some of the values ..................................................................................

        private byte[] plain(int from, int to) {
            if (text != null) {
                final byte[] d = text.data();
                final Bytes.Out b = new Bytes.Out(4 * (to - from) + (to == from ? 0 : text.spans.hi(to - 1) - text.spans.lo(from)));
                for (int i = from; i < to; i++) {
                    b.i4(text.spans.length(i)).bytes(d, text.spans.lo(i), text.spans.length(i));
                }
                return b.done();
            }
            if (flags != null) {
                final byte[] b = new byte[(to - from + 7) / 8];
                for (int i = from; i < to; i++) {
                    b[i - from >> 3] |= (byte) (flags[i] << (i - from & 7));
                }
                return b;
            }
            return Arrays.copyOfRange(fixed, from * of.width, to * of.width);
        }

        private byte[] lengths(int from, int to) {
            final long[] size = new long[to - from];
            for (int i = from; i < to; i++) {
                size[i - from] = text.spans.length(i);
            }
            final Bytes.Out b = new Bytes.Out(1 << 10);
            Pages.differences(b, size, 0, size.length, true);
            return to == from ? b.done() : b.bytes(text.data(), text.spans.lo(from), text.spans.hi(to - 1) - text.spans.lo(from)).done();
        }

        private byte[] shared(int from, int to) {
            final long[] same = new long[to - from];
            final long[] size = new long[to - from];
            final byte[] d = text.data();
            final Bytes.Out rest = new Bytes.Out(1 << 10);
            for (int i = from; i < to; i++) {
                final int lo = text.spans.lo(i);
                int k = 0;
                if (i > from) {
                    final int m = Math.min(text.spans.length(i), text.spans.length(i - 1));
                    while (k < m && d[lo + k] == d[text.spans.lo(i - 1) + k]) {
                        k++;
                    }
                }
                same[i - from] = k;
                size[i - from] = text.spans.length(i) - k;
                rest.bytes(d, lo + k, (int) size[i - from]);
            }
            final Bytes.Out b = new Bytes.Out(1 << 10);
            Pages.differences(b, same, 0, same.length, true);
            Pages.differences(b, size, 0, size.length, true);
            return b.bytes(rest.data, 0, rest.size).done();
        }

        private byte[] body(int way, int from, int to) {
            return switch (way) {
                case CODES -> {
                    final int width = Math.max(1, Pages.width(Math.max(0, distinct - 1)));
                    final Bytes.Out b = new Bytes.Out(1 << 10);
                    b.u1(width);
                    Pages.runs(b, codes, from, to - from, width);
                    yield b.done();
                }
                case DIFFERENCES -> {
                    final Bytes.Out b = new Bytes.Out(1 << 10);
                    Pages.differences(b, whole64, from, to - from, of.physical == 1);
                    yield b.done();
                }
                case SPLIT -> Pages.scattered(fixed, from * of.width, to - from, of.width);
                case LENGTHS -> lengths(from, to);
                case SHARED -> shared(from, to);
                default -> plain(from, to);
            };
        }

        // Which one ...........................................................................................................

        private int choose(String said) {
            final List<Integer> ways = new ArrayList<>(List.of(PLAIN));
            if (n > 0 && flags == null) {
                if (text != null) {
                    ways.addAll(List.of(LENGTHS, SHARED));
                } else if (whole64 != null) {
                    ways.add(DIFFERENCES);
                } else if (of.width > 2) {
                    ways.add(SPLIT);
                }
                if (codes != null || dictionary(said.equals("dictionary"))) {
                    ways.add(CODES);
                }
            }
            final int asked = switch (said) {
                case "auto" -> -1;
                case "plain" -> PLAIN;
                case "dictionary" -> CODES;
                case "differences" -> DIFFERENCES;
                case "split" -> SPLIT;
                case "lengths" -> LENGTHS;
                case "shared" -> SHARED;
                default -> throw new IllegalArgumentException("a column is packed auto, plain, dictionary, differences, split, lengths or shared, not " + said);
            };
            if (asked >= 0) {
                return ways.contains(asked) ? asked : PLAIN;
            }
            if (ways.size() == 1) {
                return PLAIN;
            }
            int best = PLAIN;
            double least = Double.MAX_VALUE;
            for (int w : ways) {
                double size = 0;
                int seen = 0;
                // some values here and there; all of them when there are few
                final int windows = n > 16384 ? 4 : 1;
                final int each = n > 16384 ? 2048 : n;
                for (int k = 0; k < windows; k++) {
                    final int from = windows == 1 ? 0 : (int) ((long) (n - each) * k / (windows - 1));
                    size += packed(body(w, from, from + each)).length;
                    seen += each;
                }
                size = size * n / seen + (w == CODES ? packed(words).length : 0);
                // the simplest form unless another gains something
                if (size < least * (w == PLAIN ? 1 : 0.98)) {
                    least = size;
                    best = w;
                }
            }
            return best;
        }

        /** Tries a dictionary; false when it would be nearly as long as the values. */
        private boolean dictionary(boolean asked) {
            final int most = asked ? n : Math.max(16, n / 3);
            if (!asked && n > 4096 && distinctIn(0, 2048) > 1300 && distinctIn(n - 2048, n) > 1300) {
                return false;
            }
            if (text != null) {
                final Layout.Coded c = (Layout.Coded) Groups.toCategorical(text, true);
                if (c.dictionary.length > most) {
                    return false;
                }
                final Layout.Text all = text;
                text = ((Layout.Text) c.dictionary.now()).packed();
                words = plain(0, text.length);
                text = all;
                distinct = c.dictionary.length;
                codes = c.codes.array();
                return true;
            }
            final Codes c = Codes.of(fixed, of.width, 0, n, most);
            if (c == null) {
                return false;
            }
            codes = c.codes;
            distinct = c.distinct;
            words = new byte[distinct * of.width];
            for (int k = 0; k < distinct; k++) {
                System.arraycopy(fixed, c.first[k] * of.width, words, k * of.width, of.width);
            }
            return true;
        }

        private int distinctIn(int from, int to) {
            if (text != null) {
                return ((Layout.Coded) Groups.toCategorical(text.slice(from, to), true)).dictionary.length;
            }
            return Codes.of(fixed, of.width, from, to - from, to - from).distinct;
        }

        /** The smallest and the largest value, as readers compare them. */
        private void range() {
            if (n == 0 || of.physical == 7) {
                return;
            }
            int a = -1;
            int b = -1;
            if (flags != null) {
                boolean no = false;
                boolean yes = false;
                for (byte f : flags) {
                    no |= f == 0;
                    yes |= f != 0;
                }
                least = new byte[] {(byte) (no ? 0 : 1)};
                most = new byte[] {(byte) (yes ? 1 : 0)};
                return;
            }
            if (text != null) {
                final byte[] d = text.data();
                a = 0;
                b = 0;
                for (int i = 1; i < n; i++) {
                    a = Arrays.compareUnsigned(d, text.spans.lo(i), text.spans.hi(i), d, text.spans.lo(a), text.spans.hi(a)) < 0 ? i : a;
                    b = Arrays.compareUnsigned(d, text.spans.lo(i), text.spans.hi(i), d, text.spans.lo(b), text.spans.hi(b)) > 0 ? i : b;
                }
                if (text.spans.length(a) <= 128 && text.spans.length(b) <= 128) {
                    least = text.bytes(a);
                    most = text.bytes(b);
                }
                return;
            }
            if (whole64 != null) {
                final long flip = of.type instanceof Type.Num t && t.of().isUnsigned() && of.physical == 2 ? Long.MIN_VALUE : 0;
                final long mask = of.type instanceof Type.Num t && t.of() == DType.UINT32 ? 0xFFFFFFFFL : -1;
                a = 0;
                b = 0;
                for (int i = 1; i < n; i++) {
                    a = ((whole64[i] & mask) ^ flip) < ((whole64[a] & mask) ^ flip) ? i : a;
                    b = ((whole64[i] & mask) ^ flip) > ((whole64[b] & mask) ^ flip) ? i : b;
                }
                least = Arrays.copyOfRange(fixed, a * of.width, (a + 1) * of.width);
                most = Arrays.copyOfRange(fixed, b * of.width, (b + 1) * of.width);
                return;
            }
            double lo = Double.POSITIVE_INFINITY;
            double hi = Double.NEGATIVE_INFINITY;
            boolean some = false;
            for (int i = 0; i < n; i++) {
                final double v = of.width == 4 ? Float.intBitsToFloat(Bytes.int4(fixed, 4 * i)) : Double.longBitsToDouble(Bytes.long8(fixed, 8 * i));
                if (v == v) {
                    lo = Math.min(lo, v);
                    hi = Math.max(hi, v);
                    some = true;
                }
            }
            if (some) {
                // zeros of both signs are equal: the range says so
                lo = lo == 0 ? -0.0 : lo;
                hi = hi == 0 ? 0.0 : hi;
                least = real(lo);
                most = real(hi);
            }
        }

        private byte[] real(double v) {
            return of.width == 4 ? new Bytes.Out(4).i4(Float.floatToRawIntBits((float) v)).done() : new Bytes.Out(8).f8(v).done();
        }

        // The pages .............................................................................................................

        private byte[] packed(byte[] b) {
            return style.codec.equals("none") ? b : Codec.encode(style.codec, b, 0, b.length);
        }

        private void page(Thrift.Struct head, byte[] body, int whole0) {
            final CRC32 crc = new CRC32();
            crc.update(body);
            head.set(2, whole0).set(3, body.length).set(4, (int) crc.getValue());
            final byte[] h = Thrift.write(head);
            pages.bytes(h).bytes(body);
            whole += h.length + whole0;
        }

        private void write(int way) {
            if (way == CODES) {
                used.add(PLAIN);
                page(Thrift.struct().set(1, 2).set(7, Thrift.struct().set(1, distinct).set(2, PLAIN)), packed(words), words.length);
            }
            data = pages.size;
            used.add(way);
            final int all = walk.place.length;
            final long bytes = text != null ? text.data().length + 4L * n : flags != null ? n / 8 : fixed.length;
            final int each = (int) Math.max(1, Math.min(1 << 20, (double) style.page * all / Math.max(1, (way == CODES ? 2L * n : bytes) + all / 4)));
            int value = 0;
            for (int from = 0; from < all || all == 0 && from == 0;) {
                int to = Math.min(all, from + each);
                // a page ends where a row does
                while (to < all && walk.rep[to] != 0) {
                    to++;
                }
                int there = 0;
                int starts = 0;
                for (int i = from; i < to; i++) {
                    there += walk.place[i] >= 0 ? 1 : 0;
                    starts += walk.rep[i] == 0 ? 1 : 0;
                }
                final byte[] body = body(way, value, value + there);
                final byte[] rep = of.reps == 0 ? new byte[0] : levels(walk.rep, from, to, of.reps);
                final byte[] def = of.defs == 0 ? new byte[0] : levels(walk.def, from, to, of.defs);
                if (style.version == 2) {
                    final byte[] small = packed(body);
                    final boolean gains = small.length < body.length;
                    page(Thrift.struct().set(1, 3).set(8, Thrift.struct().set(1, to - from).set(2, to - from - there).set(3, starts).set(4, way)
                        .set(5, def.length).set(6, rep.length).set(7, gains)), new Bytes.Out(rep.length + def.length + body.length).bytes(rep).bytes(def)
                        .bytes(gains ? small : body).done(), rep.length + def.length + body.length);
                } else {
                    final Bytes.Out b = new Bytes.Out(rep.length + def.length + body.length + 8);
                    if (of.reps > 0) {
                        b.i4(rep.length).bytes(rep);
                    }
                    if (of.defs > 0) {
                        b.i4(def.length).bytes(def);
                    }
                    final byte[] raw = b.bytes(body).done();
                    page(Thrift.struct().set(1, 0).set(5, Thrift.struct().set(1, to - from).set(2, way).set(3, RUNS).set(4, RUNS)), packed(raw), raw.length);
                }
                value += there;
                from = to;
                if (all == 0) {
                    break;
                }
            }
        }

        private static byte[] levels(byte[] v, int from, int to, int most) {
            final int[] w = new int[to - from];
            for (int i = 0; i < w.length; i++) {
                w[i] = v[from + i];
            }
            final Bytes.Out b = new Bytes.Out(64);
            Pages.runs(b, w, 0, w.length, Pages.width(most));
            return b.done();
        }

        Thrift.Struct meta(long start) {
            final Thrift.Struct stats = Thrift.struct().set(3, (long) (walk.place.length - n)).set(5, most).set(6, least);
            return Thrift.struct().set(1, of.physical).set(2, new ArrayList<Object>(used)).set(3, of.path.stream().map(Thrift::text).toList())
                .set(4, CODECS.indexOf(style.codec)).set(5, (long) walk.place.length).set(6, whole).set(7, (long) pages.size).set(9, start + data)
                .set(11, data > 0 ? start : null).set(12, stats);
        }
    }

    /** The different values of fixed size among some, and the place of each in their list, up to a number of them. */
    private record Codes(int[] codes, int[] first, int distinct) {

        static Codes of(byte[] b, int width, int from, int n, int most) {
            final int size = Integer.highestOneBit(Math.max(16, Math.min(n, most + 1L) > 1 << 28 ? 1 << 28 : (int) Math.min(n, most + 1L))) << 2;
            final int[] table = new int[size];
            Arrays.fill(table, -1);
            final int[] codes = new int[n];
            int[] first = new int[64];
            int distinct = 0;
            for (int i = 0; i < n; i++) {
                final long k = key(b, width, from + i);
                int h = (int) (k * 0x9E3779B97F4A7C15L >>> 40) & size - 1;
                while (table[h] >= 0 && key(b, width, first[table[h]]) != k) {
                    h = h + 1 & size - 1;
                }
                if (table[h] < 0) {
                    if (distinct >= most) {
                        return null;
                    }
                    if (distinct == first.length) {
                        first = Arrays.copyOf(first, 2 * distinct);
                    }
                    first[distinct] = from + i;
                    table[h] = distinct++;
                }
                codes[i] = table[h];
            }
            return new Codes(codes, first, distinct);
        }

        private static long key(byte[] b, int width, int i) {
            return width == 8 ? Bytes.long8(b, 8 * i) : width == 4 ? Bytes.int4(b, 4 * i) : b[2 * i] & 0xFF | (b[2 * i + 1] & 0xFF) << 8;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The end
    // ------------------------------------------------------------------------------------------------------------------

    /** Writes the end of the file, which says what is in it, and gives it. */
    Thrift.Struct finish() throws IOException {
        if (types == null) {
            throw new IllegalArgumentException("a Parquet file of nothing: not even its type is known");
        }
        final Thrift.Struct meta = footer(schema, rows, groups, columns.size(), hints, about, style.notes);
        end(meta, this::put);
        return meta;
    }

    interface Put {
        void bytes(byte[] b) throws IOException;
    }

    static void end(Thrift.Struct meta, Put to) throws IOException {
        final byte[] b = Thrift.write(meta);
        to.bytes(b);
        to.bytes(new Bytes.Out(8).i4(b.length).text("PAR1").done());
    }

    private static Thrift.Struct footer(List<Thrift.Struct> schema, long rows, List<Thrift.Struct> groups, int columns, byte[] hints, String about, boolean notes) {
        final List<Thrift.Struct> said = new ArrayList<>();
        if (notes) {
            said.add(Thrift.struct().set(1, Thrift.text("ARROW:schema")).set(2, Thrift.text(Base64.getEncoder().encodeToString(hints))));
            if (about != null) {
                said.add(Thrift.struct().set(1, Thrift.text(Stored.META)).set(2, Thrift.text(about)));
            }
        }
        final List<Thrift.Struct> orders = new ArrayList<>();
        for (int i = 0; i < columns; i++) {
            orders.add(Thrift.struct().set(1, Thrift.struct()));
        }
        return Thrift.struct().set(1, 2).set(2, schema).set(3, rows).set(4, groups).set(5, said.isEmpty() ? null : said)
            .set(6, Thrift.text("sphere-sheaf version 1.0.0")).set(7, orders);
    }
}
