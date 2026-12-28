package com.sphere.core.rootio;

import com.sphere.core.commands.components.rootview.RootKey;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * A TTree read in Java: its branches, and the value of any branch at any
 * entry, out of baskets read from the file or kept inside the tree itself.
 *
 * <p>Plain branches (TBranch with TLeafI, TLeafD, ... and variable arrays
 * counted by another leaf) and the branches ROOT makes of objects
 * (TBranchElement, and TBranchObject before it) are read: members of a split
 * object, the counts and the members of split collections (types 3, 4, 31,
 * 41), STL collections, strings and whole unsplit objects.
 *
 * <p>The bytes of an entry are those of its value and no others. A value whose
 * reading does not end where its entry ends was not read for what it is, and
 * is refused rather than given.
 */
public final class RTree {

    private final RootIO io;
    private final RObject tree;
    private final List<RBranch> top = new ArrayList<>();
    private final List<RBranch> all = new ArrayList<>();
    private final Map<RObject, RBranch> byObject = new IdentityHashMap<>();
    private final Map<RObject, RBranch> byLeaf = new IdentityHashMap<>();

    RTree(RootIO io, RObject tree) {
        this.io = io;
        this.tree = tree;
        for (Object o : tree.list("fBranches")) {
            if (o instanceof RObject b) top.add(build(b, null));
        }
    }

    private RBranch build(RObject b, RBranch parent) {
        final RBranch br = new RBranch(this, b, parent);
        byObject.put(b, br);
        for (Object l : b.list("fLeaves")) if (l instanceof RObject leaf) byLeaf.put(leaf, br);
        all.add(br);
        for (Object o : b.list("fBranches")) {
            if (o instanceof RObject child) br.children.add(build(child, br));
        }
        return br;
    }

    public RObject object() {
        return tree;
    }

    public String name() {
        return tree.string("fName");
    }

    public String title() {
        return tree.string("fTitle");
    }

    public long entries() {
        return tree.number("fEntries");
    }

    /** The top-level branches. */
    public List<RBranch> branches() {
        return top;
    }

    /** Every branch, depth first. */
    public List<RBranch> allBranches() {
        return all;
    }

    /** The first branch of that name, depth first; null when absent. */
    public RBranch branch(String name) {
        for (RBranch b : all) if (b.name().equals(name)) return b;
        return null;
    }

    /** The branch of that name under another one (a name may be used twice in a tree). */
    public RBranch branch(String under, String name) {
        final RBranch parent = branch(under);
        if (parent == null) return null;
        return parent.find(name);
    }

    RBranch of(RObject branchObject) {
        return branchObject == null ? null : byObject.get(branchObject);
    }

    RBranch ofLeaf(RObject leaf) {
        final RBranch b = leaf == null ? null : byLeaf.get(leaf);
        if (b != null || leaf == null) return b;
        // a copy of the leaf, as of a branch whose own is written elsewhere
        for (Map.Entry<RObject, RBranch> e : byLeaf.entrySet()) {
            if (e.getKey().string("fName").equals(leaf.string("fName"))) return e.getValue();
        }
        return null;
    }

    RootIO io() {
        return io;
    }

    /**
     * Where the bytes ROOT wrote for a branch at an entry come from: the
     * baskets of the file (null, the reader's own way), or a store that kept
     * them, such as {@link CoordStore}. The bytes are decoded the same way
     * whichever gives them, so the values are the same.
     */
    public interface Entries {
        RBuffer entry(RBranch branch, long entry) throws IOException;
    }

    /** One branch, and the baskets holding its entries. */
    public static final class RBranch {
        private final RTree tree;
        private final RObject b;
        private final RBranch parent;
        private final List<RBranch> children = new ArrayList<>();
        private List<Basket> baskets;
        private int cached = -1;
        private byte[] data;
        private int[] offsets;
        private int fixedSize;
        /** The key header in front of the basket's data: ROOT's buffer positions count it. */
        private int basketKeylen;
        /** Whether the numbers are 64-bit ones without a sign; null as long as nobody asked. */
        private Boolean unsigned64;

        RBranch(RTree tree, RObject b, RBranch parent) {
            this.tree = tree;
            this.b = b;
            this.parent = parent;
        }

        public String name() {
            return b.string("fName");
        }

        public String title() {
            return b.string("fTitle");
        }

        public RObject object() {
            return b;
        }

        public RBranch parent() {
            return parent;
        }

        public List<RBranch> children() {
            return children;
        }

        public boolean isElement() {
            return b.className.equals("TBranchElement");
        }

        /** TBranchElement's fType: 0 member, 3/4 collection count, 31/41 member of a collection, -1/-2 top. */
        public int type() {
            return b.integer("fType");
        }

        public int streamerType() {
            return b.integer("fStreamerType");
        }

        public int id() {
            return b.integer("fID");
        }

        public String elementClass() {
            return b.string("fClassName");
        }

        public long entries() {
            return b.number("fEntries");
        }

        public List<RObject> leaves() {
            final List<RObject> out = new ArrayList<>();
            for (Object o : b.list("fLeaves")) if (o instanceof RObject r) out.add(r);
            return out;
        }

        /** The branch of that name among this one's descendants. */
        public RBranch find(String name) {
            for (RBranch c : children) {
                if (c.name().equals(name)) return c;
                final RBranch deeper = c.find(name);
                if (deeper != null) return deeper;
            }
            return null;
        }

        /** True when the branch holds data of its own (not only sub-branches). */
        public boolean hasData() {
            if (!isElement()) return !leaves().isEmpty();
            final int t = type();
            return t == 3 || t == 4 || children.isEmpty();
        }

        /** What the branch holds, as a reader of the tree would say it. */
        public String typeName() {
            if (!isElement()) {
                final List<RObject> ls = leaves();
                if (ls.isEmpty()) return "";
                final RObject leaf = ls.get(0);
                if (leaf.className.equals("TLeafObject")) return b.string("fClassName");
                final String cls = leaf.className.replace("TLeaf", "");
                final RObject count = leaf.object("fLeafCount");
                final int len = leaf.integer("fLen");
                return cls + (count != null ? "[" + count.string("fName") + "]" : len > 1 ? "[" + len + "]" : "");
            }
            final int t = type();
            if (t == 3 || t == 4) return "count of " + b.string("fClonesName");
            final Streamers.Element el = element();
            if (el != null) return (t == 31 || t == 41 ? el.typeName() + "[]" : el.typeName());
            return elementClass();
        }

        /** The description of the member this branch holds, when it holds one. */
        public Streamers.Element element() {
            final Streamers.Info info = info();
            return info == null ? null : info.element(id());
        }

        /** The description of the class whose objects the branch has, or whose member: the version it was written with. */
        public Streamers.Info info() {
            if (!isElement()) return null;
            try {
                return tree.io().streamers().find(elementClass(), b.integer("fClassVersion"), b.number("fCheckSum"));
            } catch (IOException e) {
                return null;
            }
        }

        /* ---- baskets ---------------------------------------------------------------- */

        private record Basket(long first, long seek, RObject embedded) {
        }

        private synchronized List<Basket> baskets() throws IOException {
            if (baskets != null) return baskets;
            final List<Basket> out = new ArrayList<>();
            final long[] seeks = b.longs("fBasketSeek");
            final long[] firsts = b.longs("fBasketEntry");
            final int write = b.integer("fWriteBasket");
            for (int i = 0; i < seeks.length; i++) {
                if (seeks[i] != 0) out.add(new Basket(i < firsts.length ? firsts[i] : 0, seeks[i], null));
            }
            long next = write < firsts.length ? firsts[write] : 0;
            for (Object o : b.list("fBaskets")) {
                if (o instanceof RObject basket && basket.className.equals("TBasket") && basket.has("data")) {
                    out.add(new Basket(next, 0, basket));
                    next += basket.integer("fNevBuf");
                }
            }
            out.sort((x, y) -> Long.compare(x.first(), y.first()));
            baskets = out;
            return out;
        }

        public int basketCount() throws IOException {
            return baskets().size();
        }

        /** Loads the basket holding an entry; answers the index of the entry inside it. */
        private int load(long entry) throws IOException {
            final List<Basket> list = baskets();
            int lo = 0;
            int hi = list.size() - 1;
            int found = -1;
            while (lo <= hi) {
                final int mid = (lo + hi) >>> 1;
                if (list.get(mid).first() <= entry) {
                    found = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            if (found < 0) throw new IOException("entry " + entry + " of " + name() + " is in no basket");
            if (found != cached) readBasket(list.get(found));
            cached = found;
            return (int) (entry - list.get(found).first());
        }

        private void readBasket(Basket bk) throws IOException {
            if (bk.embedded() != null) {
                data = (byte[]) bk.embedded().get("data");
                offsets = (int[]) bk.embedded().get("offsets");
                basketKeylen = bk.embedded().integer("fKeylen");
                place(bk.first(), bk.embedded().integer("fNevBuf"));
                return;
            }
            final RootKey k = tree.io().file().keyAt(bk.seek());
            if (k == null) throw new IOException("no basket at " + bk.seek() + " for " + name());
            final byte[] head = tree.io().file().rawAt(bk.seek(), k.keylen);
            final RBuffer h = new RBuffer(head, 0);
            // Read forward through the key rather than back from its end: when
            // TBasket writes fIOBits (a negative fNevBufSize) the basket fields
            // take one byte more, and counting 19 bytes back from fKeylen landed
            // one byte off.
            h.position(18 + (k.version > 1000 ? 16 : 8));
            h.tstring();                   // class name
            h.tstring();                   // name
            h.tstring();                   // title
            h.u16();                       // basket version
            h.i32();                       // fBufferSize
            if (h.i32() < 0) h.u8();       // fNevBufSize, then fIOBits when it is negative
            final int nevBuf = h.i32();
            final int last = h.i32();
            final byte[] payload = tree.io().file().payload(k);
            basketKeylen = k.keylen;
            final int border = last - k.keylen;
            data = border == payload.length ? payload : java.util.Arrays.copyOf(payload, Math.max(0, border));
            if (border != payload.length && border >= 0) {
                final RBuffer o = new RBuffer(payload, border, payload.length, 0);
                if (o.i32() < nevBuf) throw new IOException(name() + ": the places of the entries of a basket are damaged");
                final int[] at = new int[nevBuf + 1];
                for (int i = 0; i < nevBuf; i++) at[i] = o.i32();
                // A place counts the key in front, so it is never 0. When the first one is, what is there are the sizes
                // of the entries, each with the one that follows it (TBasket's kGenerateOffsetMap).
                final boolean sizes = nevBuf > 0 && at[0] == 0;
                for (int i = 0; i < nevBuf; i++) at[i] = !sizes ? at[i] - k.keylen : i == 0 ? 0 : at[i - 1] + at[i];
                at[nevBuf] = border;
                offsets = at;
            } else {
                offsets = null;
            }
            place(bk.first(), nevBuf);
        }

        /**
         * Where the entries of a basket begin that does not say it. All take the same number of bytes, unless a leaf counts
         * their elements: then each element does, and ROOT left the places out because they follow from the counts.
         */
        private void place(long first, int n) throws IOException {
            fixedSize = 0;
            if (offsets != null || n <= 0) return;
            final List<RObject> ls = leaves();
            final RObject count = ls.size() == 1 ? ls.get(0).object("fLeafCount") : null;
            final long[] many = new long[n];
            long all = 0;
            for (int i = 0; i < n; i++) all += many[i] = count == null ? 1 : countOf(count, first + i, null);
            if (all == 0 ? data.length != 0 : data.length % all != 0) {
                throw new IOException(name() + ": nothing says where the " + n + " entries in the " + data.length
                    + " bytes of a basket begin");
            }
            final int size = all == 0 ? 0 : (int) (data.length / all);
            if (count == null) {
                fixedSize = size;
                return;
            }
            final int[] at = new int[n + 1];
            for (int i = 0; i < n; i++) at[i + 1] = (int) (at[i] + many[i] * size);
            offsets = at;
        }

        /** The bytes of one entry, as a buffer positioned on them. */
        public synchronized RBuffer entry(long entry) throws IOException {
            final int i = load(entry);
            if (offsets != null) return new RBuffer(data, offsets[i], offsets[i + 1], basketKeylen);
            return new RBuffer(data, i * fixedSize, (i + 1) * fixedSize, basketKeylen);
        }

        /* ---- values -------------------------------------------------------------------- */

        /**
         * The value at an entry: a boxed number, a primitive array, a String,
         * a List (STL collection of strings or objects), an RObject, or a
         * List of the leaves' values for a branch of several leaves.
         */
        public Object value(long entry) throws IOException {
            return value(entry, null);
        }

        /** The same, the entry's bytes taken from a store rather than from the baskets (null: the baskets). */
        public Object value(long entry, Entries from) throws IOException {
            if (b.has("@unread")) throw new IOException(name() + ": " + b.string("@unread"));
            final RBuffer e = from == null ? entry(entry) : from.entry(this, entry);
            final int bytes = e.remaining();
            final Object v = decoded(e, entry, from);
            if (e.remaining() != 0) {
                throw new IOException(name() + ", entry " + entry + ": "
                    + ObjectReader.explained(typeName(), bytes - e.remaining(), bytes));
            }
            return v;
        }

        private Object decoded(RBuffer e, long entry, Entries from) throws IOException {
            final ObjectReader r = tree.io().reader();
            if (!isElement()) return leafValues(e, entry, r, from);
            final int t = type();
            final int st = streamerType();
            if (t == 3 || t == 4) return e.i32();
            if (t <= 0 && id() < 0) return r.readWhole(e, elementClass(), b.integer("fClassVersion"), b.number("fCheckSum"));
            final Streamers.Element el = element();
            final boolean number = st > 0 && st < Streamers.K_OFFSET_L && st != Streamers.K_CHARSTAR;
            if (t == 31 || t == 41) {
                // the same member of all the elements of a collection, one after the other
                final int n = countAt(entry, from);
                if (number) return r.readBasicArray(e, st, n, el == null ? "" : el.title());
                if (n == 0) {
                    // nothing, or the header of a member that no object has
                    e.position(e.limit());
                    return new ArrayList<Object>();
                }
                if (el != null) return r.readElements(e, el, n, owners(el, n, entry, from));
                if (st == Streamers.K_TSTRING) {
                    final List<Object> out = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) out.add(e.tstring());
                    return out;
                }
            } else if (number) {
                return r.readBasic(e, st, el == null ? "" : el.title());
            } else if (el != null) {
                final List<RObject> owner = owners(el, 1, entry, from);
                return r.readElement(e, el, owner == null ? null : owner.get(0));
            } else if (st == Streamers.K_TSTRING) {
                return e.tstring();
            }
            throw new IOException(name() + ": a branch of type " + t + "/" + st + " is not read by this reader");
        }

        /** The size of the collection a member of a split collection belongs to, at an entry. */
        private int countAt(long entry, Entries from) throws IOException {
            final RBranch count = tree.of(b.object("fBranchCount"));
            if (count == null) throw new IOException(name() + ": its collection's count branch is missing");
            return ((Number) count.value(entry, from)).intValue();
        }

        /**
         * What reading an array of a size told by another member takes: that member of each of the n objects, which has a
         * branch of its own. Null when the member is no such array.
         */
        private List<RObject> owners(Streamers.Element el, int n, long entry, Entries from) throws IOException {
            if (el.countName().isEmpty()) return null;
            final RBranch c = sizes();
            final double[] many = c == null ? new double[0] : c.numbers(entry, from);
            if (many.length < n) throw new IOException(name() + ": the branch of its size, " + el.countName() + ", is missing");
            final List<RObject> owners = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                final RObject o = new RObject(elementClass(), 0);
                o.members.put(el.countName(), (int) many[i]);
                owners.add(o);
            }
            return owners;
        }

        /** The branch of the member that says how many elements the arrays have that this one holds; null when there is none. */
        public RBranch sizes() {
            final Streamers.Element el = isElement() && id() >= 0 ? element() : null;
            if (el == null || el.countName().isEmpty()) return null;
            for (String of : new String[]{"fBranchCount2", "fBranchCount"}) {
                final RBranch c = tree.of(b.object(of));
                if (c != null && c.holds(el)) return c;
            }
            for (RBranch c : parent == null ? tree.top : parent.children) if (c.holds(el)) return c;
            return null;
        }

        /** Whether this is the branch of the member that says the size of an array. */
        private boolean holds(Streamers.Element array) {
            if (!isElement() || id() < 0 || type() == 3 || type() == 4) return false;
            final Streamers.Element el = element();
            return el != null && el.name().equals(array.countName())
                && (array.countClass().isEmpty() || elementClass().equals(array.countClass()));
        }

        private Object leafValues(RBuffer e, long entry, ObjectReader r, Entries from) throws IOException {
            final List<RObject> ls = leaves();
            final List<Object> values = new ArrayList<>(ls.size());
            for (RObject leaf : ls) {
                int n = Math.max(1, leaf.integer("fLen"));
                final RObject countLeaf = leaf.object("fLeafCount");
                if (countLeaf != null) {
                    // the leaf that counts may be one of this very branch, read just before
                    final int here = ls.indexOf(countLeaf);
                    if (here >= values.size()) throw new IOException(name() + ": the count of a leaf comes behind it");
                    n *= here >= 0 ? ((Number) values.get(here)).intValue() : countOf(countLeaf, entry, from);
                }
                values.add(readLeaf(e, leaf, n, r, countLeaf != null || leaf.integer("fLen") > 1));
            }
            return values.size() == 1 ? values.get(0) : values;
        }

        /** The number that a leaf counting the elements of others has at an entry. */
        private int countOf(RObject leaf, long entry, Entries from) throws IOException {
            final RBranch c = tree.ofLeaf(leaf);
            if (c == null || c == this) {
                throw new IOException(name() + ": the leaf that counts its elements, " + leaf.string("fName") + ", is missing");
            }
            Object v = c.value(entry, from);
            if (v instanceof List<?> several) {
                final List<RObject> ls = c.leaves();
                int at = 0;
                while (at < ls.size() - 1 && !ls.get(at).string("fName").equals(leaf.string("fName"))) at++;
                v = several.get(at);
            }
            if (!(v instanceof Number k)) throw new IOException(name() + ": " + leaf.string("fName") + " is no count");
            return k.intValue();
        }

        private Object readLeaf(RBuffer e, RObject leaf, int n, ObjectReader r, boolean array) {
            // what is not known of it cannot be taken for what is usual
            if (leaf.has("@unread")) throw new IllegalStateException(leaf.string("@unread"));
            if (leaf.className.equals("TLeafObject")) {
                // TLeafObject::FillBasket: the name of the class of the object, unless all are of the same, and the object
                String cls = b.string("fClassName");
                if (!leaf.has("fVirtual") || leaf.number("fVirtual") != 0) {
                    e.u8();
                    cls = e.cstring();
                }
                return r.readClass(e, cls);
            }
            final boolean unsigned = leaf.number("fIsUnsigned") != 0;
            final int type = switch (leaf.className) {
                case "TLeafB" -> unsigned ? Streamers.K_UCHAR : Streamers.K_CHAR;
                case "TLeafS" -> unsigned ? Streamers.K_USHORT : Streamers.K_SHORT;
                case "TLeafI" -> unsigned ? Streamers.K_UINT : Streamers.K_INT;
                case "TLeafL", "TLeafG" -> unsigned ? Streamers.K_ULONG64 : Streamers.K_LONG64;
                case "TLeafF" -> Streamers.K_FLOAT;
                case "TLeafD" -> Streamers.K_DOUBLE;
                case "TLeafO" -> Streamers.K_BOOL;
                case "TLeafD32" -> Streamers.K_DOUBLE32;
                case "TLeafF16" -> Streamers.K_FLOAT16;
                case "TLeafC" -> -1;
                default -> 0;
            };
            if (type == -1) return e.tstring();
            if (type == 0) throw new IllegalStateException("leaves of class " + leaf.className + " are not read by this reader");
            if (!array) return r.readBasic(e, type, leaf.string("fTitle"));
            return r.readBasicArray(e, type, n, leaf.string("fTitle"));
        }

        /** The numbers at an entry, flattened (an array, a collection, a single value). */
        public double[] numbers(long entry) throws IOException {
            return flatten(value(entry));
        }

        /** The same, from a store (null: the baskets). */
        public double[] numbers(long entry, Entries from) throws IOException {
            final double[] out = flatten(value(entry, from));
            // A long cannot hold the upper half of the 64-bit numbers without a sign, so these come as negative ones.
            if (unsigned64()) for (int i = 0; i < out.length; i++) if (out[i] < 0) out[i] += 0x1p64;
            return out;
        }

        private boolean unsigned64() {
            if (unsigned64 == null) {
                final List<RObject> ls = leaves();
                final int st = isElement() ? streamerType() : 0;
                final int bare = st > 0 && st < Streamers.K_OBJECT ? st % Streamers.K_OFFSET_L
                    : st == 0 ? 0 : ObjectReader.basicType(ObjectReader.innerType(typeName().replace("[]", "")));
                unsigned64 = bare == Streamers.K_ULONG || bare == Streamers.K_ULONG64
                    || !isElement() && ls.size() == 1 && ls.get(0).className.matches("TLeaf[LG]")
                    && ls.get(0).number("fIsUnsigned") != 0;
            }
            return unsigned64;
        }

        public static double[] flatten(Object v) {
            if (v == null) return new double[0];
            if (v instanceof Number n) return new double[]{n.doubleValue()};
            if (v instanceof Boolean bo) return new double[]{bo ? 1 : 0};
            if (v instanceof double[] a) return a;
            if (v instanceof float[] a) {
                final double[] out = new double[a.length];
                for (int i = 0; i < a.length; i++) out[i] = a[i];
                return out;
            }
            if (v instanceof int[] a) {
                final double[] out = new double[a.length];
                for (int i = 0; i < a.length; i++) out[i] = a[i];
                return out;
            }
            if (v instanceof long[] a) {
                final double[] out = new double[a.length];
                for (int i = 0; i < a.length; i++) out[i] = a[i];
                return out;
            }
            if (v instanceof short[] a) {
                final double[] out = new double[a.length];
                for (int i = 0; i < a.length; i++) out[i] = a[i];
                return out;
            }
            if (v instanceof byte[] a) {
                final double[] out = new double[a.length];
                for (int i = 0; i < a.length; i++) out[i] = a[i];
                return out;
            }
            if (v instanceof boolean[] a) {
                final double[] out = new double[a.length];
                for (int i = 0; i < a.length; i++) out[i] = a[i] ? 1 : 0;
                return out;
            }
            if (v instanceof List<?> l) {
                final List<double[]> parts = new ArrayList<>();
                int n = 0;
                for (Object o : l) {
                    final double[] p = flatten(o);
                    parts.add(p);
                    n += p.length;
                }
                final double[] out = new double[n];
                int at = 0;
                for (double[] p : parts) {
                    System.arraycopy(p, 0, out, at, p.length);
                    at += p.length;
                }
                return out;
            }
            return new double[0];
        }

        /** Every number of the branch over all entries: what a histogram of it is filled with. */
        public double[] column() throws IOException {
            final long n = entries();
            // Grown as needed: sizing it by the entry count up front asked for
            // gigabytes for a large tree whose branch is often empty (a vector).
            double[] out = new double[(int) Math.min(1 << 16, Math.max(16, n))];
            int at = 0;
            for (long i = 0; i < n; i++) {
                final double[] v = numbers(i);
                if (at + v.length > out.length) out = java.util.Arrays.copyOf(out, Math.max(out.length * 2, at + v.length));
                System.arraycopy(v, 0, out, at, v.length);
                at += v.length;
            }
            return java.util.Arrays.copyOf(out, at);
        }

        @Override
        public String toString() {
            return name() + " (" + b.className + ")";
        }
    }
}
