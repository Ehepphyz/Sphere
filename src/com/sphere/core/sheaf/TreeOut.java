package com.sphere.core.sheaf;

import com.sphere.Sphere;
import com.sphere.core.hepmc3.RootStreamerInfo;
import com.sphere.core.rootio.ObjectWriter;
import com.sphere.core.rootio.RFileWriter;
import com.sphere.core.rootio.Streamers;
import com.sphere.core.rootio.WBuffer;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Arrays written as trees of ROOT, in the way everybody lays them out: numbers and dense arrays in branches of their own, lists
 * of numbers after the branch that counts them, a list of records as one such branch for each field ({@code nMuon},
 * {@code Muon_pt}, {@code Muon_eta}) and what is nested more deeply as vectors of vectors. Entries go into baskets of the same
 * entries for all branches, so that reading some of them costs that many bytes.
 */
final class TreeOut {

    private static final int BASKET = 1 << 17;

    private TreeOut() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What each branch holds
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Branch {
        final String name;
        /** The numbers, or the characters. */
        final Layout content;
        final DType type;
        final int[] dims;
        /** The elements of each entry; null when there is one. */
        final Spans spans;
        Branch count;
        /** The class of the vectors when there are lists in lists. */
        final String vector;
        final boolean words;
        int most;

        final List<long[]> baskets = new ArrayList<>();
        final List<Long> firsts = new ArrayList<>();
        long plain;
        long stored;

        Branch(String name, Layout content, DType type, int[] dims, Spans spans, String vector, boolean words) {
            this.name = name;
            this.content = content;
            this.type = type;
            this.dims = dims;
            this.spans = spans;
            this.vector = vector;
            this.words = words;
        }

        boolean placed() {
            return spans != null || vector != null || words;
        }

        int row() {
            int n = type.bytes();
            for (int d : dims) {
                n *= d;
            }
            return n;
        }

        long bytes() {
            return content.bytes();
        }
    }

    private static String cpp(DType t) {
        return switch (t.name()) {
            case "bool" -> "bool";
            case "int8" -> "char";
            case "uint8" -> "unsigned char";
            case "int16" -> "short";
            case "uint16" -> "unsigned short";
            case "int32" -> "int";
            case "uint32" -> "unsigned int";
            case "int64" -> "Long64_t";
            case "uint64" -> "ULong64_t";
            case "float32" -> "float";
            case "float64" -> "double";
            default -> throw new IllegalArgumentException("no type of C++ for " + t.name());
        };
    }

    private static char code(DType t) {
        return switch (t.name()) {
            case "bool" -> 'O';
            case "int8" -> 'B';
            case "uint8" -> 'b';
            case "int16" -> 'S';
            case "uint16" -> 's';
            case "int32" -> 'I';
            case "uint32" -> 'i';
            case "int64" -> 'L';
            case "uint64" -> 'l';
            case "float32" -> 'F';
            default -> 'D';
        };
    }

    private static final class Plan {
        final List<Branch> all = new ArrayList<>();
        private final java.util.Set<String> names = new java.util.HashSet<>();

        private String name(String wanted) {
            // these mean something in the title of a leaf
            final String s = wanted.replaceAll("[\\[\\]/:]", "_");
            String n = s;
            for (int k = 2; !names.add(n); k++) {
                n = s + "_" + k;
            }
            return n;
        }

        /** Numbers of a kind ROOT has. */
        private static Column plain(Column c) {
            if (c.type.isTime()) {
                return c.cast(DType.INT64);
            }
            return c.type.isFloat() && c.type.bytes() == 2 ? c.cast(DType.FLOAT32) : c;
        }

        private static Layout seen(Layout x, String name) {
            final Layout y = x.now();
            return switch (y) {
                case Layout.Coded c -> seen(c.decoded(), name);
                case Layout.Options o when o.index.isTotal() -> seen(o.present(), name);
                case Layout.Options _ -> throw new IllegalArgumentException("a tree has no missing values, which '" + name + "' has: "
                    + "fill them first, fill_none(x, nan) say");
                case Layout.Variants _ -> throw new IllegalArgumentException("a tree has no unions, which '" + name + "' is");
                default -> y;
            };
        }

        /** What an entry has under a name. */
        void add(String name, Layout x) {
            switch (seen(x, name)) {
                case Layout.Fields r -> {
                    for (int i = 0; i < r.contents.size(); i++) {
                        add(name.isEmpty() ? r.name(i) : name + "_" + r.name(i), r.contents.get(i));
                    }
                }
                case Layout.Text t -> all.add(new Branch(name(name), t, DType.UINT8, new int[0], t.spans, null, true));
                case Layout.Lists l when l.spans.isRegular() && dense(l) != null -> all.add(dense(name, l, null, null));
                case Layout.Lists l -> lists(name, l.packed());
                case Layout.Nothing _ -> all.add(new Branch(name(name), new Layout.Numbers(Column.of(new double[0])), DType.FLOAT64, new int[0], null, null, false));
                case Layout.Numbers n when n.column.type.isComplex() -> add(name, Stored.table(Sheaf.of(n), true).columns().get(0));
                case Layout n -> all.add(dense(name, n, null, null));
            }
        }

        /** The sizes of a dense array of numbers after its first one; null when it is not one. */
        private static int[] dense(Layout x) {
            final List<Integer> d = new ArrayList<>();
            Layout y = x.now();
            while (y instanceof Layout.Lists l && l.spans.isRegular()) {
                d.add(l.spans.size);
                y = l.content.now();
            }
            return y instanceof Layout.Numbers n && !n.column.type.isComplex() ? d.stream().mapToInt(Integer::intValue).toArray() : null;
        }

        private Branch dense(String name, Layout x, Spans spans, Branch count) {
            final int[] dims = dense(x);
            Layout y = x.now();
            while (y instanceof Layout.Lists l) {
                y = l.packed().content.now();
            }
            final Column c = plain(((Layout.Numbers) y).column);
            final Branch b = new Branch(name(name), new Layout.Numbers(c), c.type, dims, spans, null, false);
            b.count = count;
            return b;
        }

        private void lists(String name, Layout.Lists l) {
            final int[] sizes = new int[l.length];
            int most = 0;
            for (int i = 0; i < sizes.length; i++) {
                sizes[i] = l.spans.length(i);
                most = Math.max(most, sizes[i]);
            }
            final Layout.Numbers counts = new Layout.Numbers(Column.of(DType.INT32, sizes));
            final Branch count = new Branch(name("n" + name), counts, DType.INT32, new int[0], null, null, false);
            count.most = most;
            final int before = all.size();
            all.add(count);
            elements(name, l, count);
            if (all.stream().skip(before + 1).noneMatch(b -> b.count == count)) {
                // vectors have their sizes with them
                names.remove(count.name);
                all.remove(count);
            }
        }

        private void elements(String name, Layout.Lists l, Branch count) {
            final Layout in = seen(l.content, name);
            if (in instanceof Layout.Fields r) {
                for (int i = 0; i < r.contents.size(); i++) {
                    elements(name + "_" + r.name(i), new Layout.Lists(l.spans, r.contents.get(i)), count);
                }
            } else if (dense(in) != null) {
                all.add(dense(name, in, l.spans, count));
            } else if (in instanceof Layout.Nothing) {
                all.add(dense(name, new Layout.Numbers(Column.of(new double[0])), l.spans, count));
            } else if (in instanceof Layout.Numbers n) {
                elements(name, new Layout.Lists(l.spans, Stored.table(Sheaf.of(n), true).columns().get(0)), count);
            } else {
                all.add(new Branch(name(name), l, DType.INT8, new int[0], null, "vector<" + inner(in, name) + (inner(in, name).endsWith(">") ? " >" : ">"), false));
            }
        }

        private static String inner(Layout x, String name) {
            return switch (seen(x, name)) {
                case Layout.Text _ -> "string";
                case Layout.Lists l -> {
                    final String s = inner(l.content, name);
                    yield "vector<" + s + (s.endsWith(">") ? " >" : ">");
                }
                case Layout.Numbers n when !n.column.type.isComplex() -> cpp(plain(n.column).type);
                case Layout.Nothing _ -> "double";
                default -> throw new IllegalArgumentException("records in lists of lists, in '" + name + "', have no place in a tree: take the fields one by one");
            };
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Baskets
    // ------------------------------------------------------------------------------------------------------------------

    private static void vector(Bytes.Out out, Layout x, int lo, int hi) {
        out.i4(Integer.reverseBytes(hi - lo));
        final Layout y = Plan.seen(x, "");
        switch (y) {
            case Layout.Lists l -> {
                for (int i = lo; i < hi; i++) {
                    vector(out, l.content, l.spans.lo(i), l.spans.hi(i));
                }
            }
            case Layout.Text t -> {
                for (int i = lo; i < hi; i++) {
                    word(out, t, i);
                }
            }
            case Layout.Numbers n -> out.bytes(Bytes.of(Plan.plain(n.column.slice(lo, hi)), ByteOrder.BIG_ENDIAN));
            default -> {
            }
        }
    }

    private static void word(Bytes.Out out, Layout.Text t, int i) {
        final int n = t.spans.length(i);
        if (n < 255) {
            out.u1(n);
        } else {
            out.u1(255).i4(Integer.reverseBytes(n));
        }
        out.bytes(t.data(), t.spans.lo(i), n);
    }

    /** The bytes of some entries of a branch, and where each begins when they are not all as long. */
    private static byte[] entries(Branch b, int from, int to, int[] places) {
        if (b.words || b.vector != null) {
            final Bytes.Out out = new Bytes.Out();
            for (int i = from; i < to; i++) {
                places[i - from] = out.size;
                if (b.words) {
                    word(out, (Layout.Text) b.content, i);
                } else {
                    final Layout.Lists l = (Layout.Lists) b.content;
                    final int head = out.size;
                    out.i4(0).u1(0).u1(ObjectWriter.STL_VERSION);
                    vector(out, l.content, l.spans.lo(i), l.spans.hi(i));
                    // how many bytes follow, with the bit that says it is that
                    final int n = out.size - head - 4;
                    out.data[head] = (byte) (n >>> 24 | 0x40);
                    out.data[head + 1] = (byte) (n >>> 16);
                    out.data[head + 2] = (byte) (n >>> 8);
                    out.data[head + 3] = (byte) n;
                }
            }
            return out.done();
        }
        final Column c = ((Layout.Numbers) b.content).column;
        int many = 1;
        for (int d : b.dims) {
            many *= d;
        }
        if (b.spans == null) {
            return Bytes.of(c.slice(from * many, to * many), ByteOrder.BIG_ENDIAN);
        }
        final int first = from == to ? 0 : b.spans.lo(from);
        for (int i = from; i < to; i++) {
            places[i - from] = (b.spans.lo(i) - first) * b.row();
        }
        return Bytes.of(c.slice(first * many, (from == to ? 0 : b.spans.hi(to - 1)) * many), ByteOrder.BIG_ENDIAN);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The tree itself
    // ------------------------------------------------------------------------------------------------------------------

    /** Objects written behind a key: each class is named once, and objects already written are pointed to. */
    private static final class Objects {
        final WBuffer b = new WBuffer(0);
        private final int keylen;
        private final Map<String, Long> classes = new HashMap<>();
        private final Map<Object, Long> places = new IdentityHashMap<>();

        Objects(int keylen) {
            this.keylen = keylen;
        }

        void pointer(Object o) {
            b.u32(o == null ? 0 : places.get(o));
        }

        void object(String type, Object o, Runnable body) {
            final int count = b.reserveCount();
            if (o != null) {
                places.put(o, (long) count + keylen + 2);
            }
            final Long seen = classes.get(type);
            if (seen != null) {
                b.u32(seen | 0x80000000L);
            } else {
                classes.put(type, (long) b.length() + keylen + 2);
                b.u32(0xFFFFFFFFL);
                b.bytes(type.getBytes(java.nio.charset.StandardCharsets.UTF_8)).i8(0);
            }
            body.run();
            b.setCount(count);
        }

        void part(int version, Runnable body) {
            final int count = b.reserveCount();
            b.i16(version);
            body.run();
            b.setCount(count);
        }

        void base() {
            b.i16(1).u32(0).u32(0x03000000L);
        }

        void named(String name, String title) {
            part(1, () -> {
                base();
                b.tstring(name).tstring(title);
            });
        }

        void list(int n, Runnable items) {
            part(3, () -> {
                base();
                b.tstring("").i32(n).i32(0);
                items.run();
            });
        }

        void features() {
            final int count = b.reserveCount();
            b.i16(0).u32(0x1AA12F10L).i8(0);
            b.setCount(count);
        }

        void leaf(Branch x) {
            final StringBuilder title = new StringBuilder(x.name);
            if (x.count != null) {
                title.append('[').append(x.count.name).append(']');
            }
            int len = 1;
            for (int d : x.dims) {
                title.append('[').append(d).append(']');
                len *= d;
            }
            final int n = x.words ? x.most + 1 : len;
            final char c = x.words ? 'C' : code(x.type);
            final String type = x.vector != null ? "TLeafElement" : "TLeaf" + (c == 'b' ? 'B' : c == 's' ? 'S' : c == 'i' ? 'I' : c == 'l' ? 'L' : c);
            object(type, x, () -> part(1, () -> {
                part(2, () -> {
                    named(x.name, title.toString());
                    b.i32(n).i32(x.vector != null ? 0 : x.words ? 1 : x.type.bytes()).i32(0).bool(x.words || x.most > 0).bool(x.type.isUnsigned() && !x.words);
                    pointer(x.count);
                });
                if (x.vector != null) {
                    b.i32(-1).i32(-1);
                    return;
                }
                switch (c) {
                    case 'C' -> b.i32(0).i32(n);
                    case 'O', 'B', 'b' -> b.i8(0).i8(0);
                    case 'S', 's' -> b.i16(0).i16(0);
                    case 'I', 'i' -> b.i32(0).i32(x.most);
                    case 'L', 'l' -> b.i64(0).i64(0);
                    case 'F' -> b.f32(0).f32(0);
                    default -> b.f64(0).f64(0);
                }
            }));
        }

        void branch(Branch x, int entries) {
            if (x.vector == null) {
                object("TBranch", null, () -> plain(x, entries));
                return;
            }
            object("TBranchElement", null, () -> part(10, () -> {
                plain(x, entries);
                b.tstring(x.vector).tstring("").tstring("").u32(0).i16(6).i32(-1).i32(0).i32(-1).i32(0).u32(0).u32(0);
            }));
        }

        private void plain(Branch x, int entries) {
            final int n = x.baskets.size();
            final int room = Math.max(10, n + 1);
            part(13, () -> {
                final StringBuilder title = new StringBuilder(x.name);
                if (x.vector == null) {
                    if (x.count != null) {
                        title.append('[').append(x.count.name).append(']');
                    }
                    for (int d : x.dims) {
                        title.append('[').append(d).append(']');
                    }
                    title.append('/').append(x.words ? 'C' : code(x.type));
                }
                named(x.name, title.toString());
                part(2, () -> b.i16(0).i16(1001));
                b.i32(101).i32(BASKET).i32(x.placed() ? 1000 : 0).i32(n).i64(entries);
                features();
                b.i32(0).i32(room).i32(x.vector != null ? 99 : 0).i64(entries).i64(0).i64(x.plain).i64(x.stored);
                list(0, () -> {
                });
                list(1, () -> leaf(x));
                list(0, () -> {
                });
                b.i8(1);
                for (int k = 0; k < room; k++) {
                    b.i32(k < n ? (int) x.baskets.get(k)[1] : 0);
                }
                b.i8(1);
                for (int k = 0; k < room; k++) {
                    b.i64(k < n ? x.firsts.get(k) : k == n ? entries : 0);
                }
                b.i8(1);
                for (int k = 0; k < room; k++) {
                    b.i64(k < n ? x.baskets.get(k)[0] : 0);
                }
                b.tstring("");
            });
        }

        void tree(String name, String title, List<Branch> all, int entries, int cluster) {
            final long plain = all.stream().mapToLong(x -> x.plain).sum();
            final long stored = all.stream().mapToLong(x -> x.stored).sum();
            part(20, () -> {
                named(name, title);
                part(2, () -> b.i16(602).i16(1).i16(1));
                part(2, () -> b.i16(0).i16(1001));
                part(2, () -> b.i16(1).i16(1).f32(1));
                b.i64(entries).i64(plain).i64(stored).i64(0).i64(stored).f64(1).i32(0).i32(25).i32(0).i32(1000).i32(0);
                b.i64(1000000000000L).i64(1000000000000L).i64(0).i64(-300000000L).i64(cluster).i64(1000000L);
                b.i8(0).i8(0);
                features();
                list(all.size(), () -> all.forEach(x -> branch(x, entries)));
                list(all.size(), () -> all.forEach(this::pointer));
                b.u32(0).i32(0).i32(0).u32(0).u32(0).u32(0).u32(0);
            });
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    /** The leaves of each kind: what they add to a leaf are the least and the most of their numbers. */
    private static Streamers.Info leaf(String type, int kind, int size, String cpp, long checksum) {
        final List<Streamers.Element> of = List.of(new Streamers.Element("TStreamerBase", "TLeaf", "What all leaves have", 0, 0, 0, 0,
            new int[] {0x6D1E8152, 0, 0, 0, 0}, "BASE", 2, "", "", 0, 0, null), member("fMinimum", "The least value", kind, size, cpp),
            member("fMaximum", "The largest value", kind, size, cpp));
        return new Streamers.Info(type, "", checksum, 1, of, null);
    }

    private static Streamers.Element member(String name, String title, int kind, int size, String cpp) {
        return new Streamers.Element("TStreamerBasicType", name, title, kind, size, 0, 0, new int[5], cpp, 0, "", "", 0, 0, null);
    }

    /** The descriptions of the classes of trees, which readers of any version find their way with. */
    private static byte[] classes() {
        final Streamers known = Streamers.read(RootStreamerInfo.list("TTree", "TNamed", "TObject", "TAttLine", "TAttFill", "TAttMarker", "ROOT::TIOFeatures",
            "TBranch", "TLeaf", "TBranchElement", "TLeafElement"), RootStreamerInfo.KEYLEN);
        final List<Object> all = known.items();
        all.add(leaf("TLeafB", Streamers.K_CHAR, 1, "char", 0x0F1E4B5EL));
        all.add(leaf("TLeafS", Streamers.K_SHORT, 2, "short", 0x150CEECFL));
        all.add(leaf("TLeafI", Streamers.K_INT, 4, "int", 0x7E6AAE19L));
        all.add(leaf("TLeafL", Streamers.K_LONG64, 8, "long long", 0xDE320862L));
        all.add(leaf("TLeafF", Streamers.K_FLOAT, 4, "float", 0x3ADD9D72L));
        all.add(leaf("TLeafD", Streamers.K_DOUBLE, 8, "double", 0x118E8776L));
        all.add(leaf("TLeafO", Streamers.K_BOOL, 1, "bool", 0x02AE48D3L));
        all.add(leaf("TLeafC", Streamers.K_INT, 4, "int", 0xFBE3B2F3L));
        return Streamers.write(all, RootStreamerInfo.KEYLEN, known.listBits());
    }

    /** Writes an array as a tree: to a new file, or as one more object of a file there is. */
    static void write(Sheaf x, Path path, String name, String title, boolean append, int compression) throws IOException {
        final Plan plan = new Plan();
        final Layout y = x.layout().now();
        plan.add(y instanceof Layout.Fields ? "" : "values", y);
        final int n = y.length;
        final List<Branch> all = plan.all;
        long bytes = 0;
        for (Branch b : all) {
            bytes += b.bytes();
            if (b.words) {
                final Layout.Text t = (Layout.Text) b.content;
                for (int i = 0; i < n; i++) {
                    b.most = Math.max(b.most, t.spans.length(i));
                }
            }
        }
        // the same entries in the baskets of all branches, about a hundred thousand bytes in each
        final int cluster = (int) Math.max(1, Math.min(Math.max(1, n), n * (double) BASKET * Math.max(1, all.size()) / Math.max(1, bytes)));
        final String file = path.getFileName().toString();
        final RFileWriter w = append ? RFileWriter.update(path, file) : new RFileWriter(path, file, "", Sphere.ROOT_FILE_VERSION, compression, classes(),
            RootStreamerInfo.KEYLEN);
        boolean done = false;
        try {
            final int cycle = w.key(name) == null ? 1 : w.key(name).cycle() + 1;
            for (int from = 0; from < n; from += cluster) {
                final int to = (int) Math.min(n, (long) from + cluster);
                for (Branch b : all) {
                    basket(w, b, name, cycle, from, to);
                }
            }
            w.writeObject("TTree", name, title, keylen -> {
                final Objects o = new Objects(keylen);
                o.tree(name, title, all, n, cluster);
                return o.b.toByteArray();
            });
            w.close();
            done = true;
        } finally {
            if (!done) {
                w.abandon();
            }
        }
    }

    private static void basket(RFileWriter w, Branch b, String tree, int cycle, int from, int to) throws IOException {
        final int n = to - from;
        final int[] places = b.placed() ? new int[n + 1] : null;
        final byte[] data = entries(b, from, to, places);
        final int keylen = RFileWriter.keylen("TBasket", b.name, tree, true) + 19;
        byte[] all = data;
        if (places != null) {
            places[n] = data.length;
            final Bytes.Out out = new Bytes.Out(data.length + 4 * n + 8).bytes(data).i4(Integer.reverseBytes(n + 1));
            for (int p : places) {
                out.i4(Integer.reverseBytes(p + keylen));
            }
            all = out.done();
        }
        final WBuffer f = new WBuffer(0);
        f.i16(3).i32(Math.max(BASKET, keylen + all.length)).i32(places != null ? n + 1 : b.row()).i32(n).i32(keylen + data.length).i8(0);
        final long[] at = w.writeBasket(b.name, tree, cycle, f.toByteArray(), all);
        b.baskets.add(at);
        b.firsts.add((long) from);
        b.plain += keylen + all.length;
        b.stored += at[1];
    }
}
