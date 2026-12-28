package com.sphere.core.sheaf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The FlatBuffers encoding of the headers of Arrow: tables read where they lie, and written from a tree of values. */
final class Flat {

    private Flat() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    /** A table in some bytes; what it does not say has the value given with the question. */
    record Table(byte[] b, int at) {

        static Table root(byte[] b, int at) {
            return new Table(b, at + Bytes.int4(b, at));
        }

        private int slot(int i) {
            final int v = at - Bytes.int4(b, at);
            final int size = b[v] & 0xFF | (b[v + 1] & 0xFF) << 8;
            final int o = 4 + 2 * i;
            final int off = o + 2 <= size ? b[v + o] & 0xFF | (b[v + o + 1] & 0xFF) << 8 : 0;
            return off == 0 ? 0 : at + off;
        }

        boolean has(int i) {
            return slot(i) != 0;
        }

        int u1(int i, int other) {
            final int p = slot(i);
            return p == 0 ? other : b[p] & 0xFF;
        }

        boolean flag(int i) {
            return u1(i, 0) != 0;
        }

        int i2(int i, int other) {
            final int p = slot(i);
            return p == 0 ? other : (short) (b[p] & 0xFF | b[p + 1] << 8);
        }

        int i4(int i, int other) {
            final int p = slot(i);
            return p == 0 ? other : Bytes.int4(b, p);
        }

        long i8(int i, long other) {
            final int p = slot(i);
            return p == 0 ? other : Bytes.long8(b, p);
        }

        Table table(int i) {
            final int p = slot(i);
            return p == 0 ? null : new Table(b, p + Bytes.int4(b, p));
        }

        String text(int i) {
            final int p = slot(i);
            if (p == 0) {
                return null;
            }
            final int s = p + Bytes.int4(b, p);
            return new String(b, s + 4, Bytes.int4(b, s), StandardCharsets.UTF_8);
        }

        int count(int i) {
            final int p = slot(i);
            return p == 0 ? 0 : Bytes.int4(b, p + Bytes.int4(b, p));
        }

        /** Where the elements of a vector start. */
        int vector(int i) {
            final int p = slot(i);
            return p + Bytes.int4(b, p) + 4;
        }

        Table element(int i, int k) {
            final int p = vector(i) + 4 * k;
            return new Table(b, p + Bytes.int4(b, p));
        }

        /** Pairs of a key and a value. */
        Map<String, String> pairs(int i) {
            final Map<String, String> m = new LinkedHashMap<>();
            for (int k = 0; k < count(i); k++) {
                final Table t = element(i, k);
                m.put(t.text(0), t.text(1));
            }
            return m;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    sealed interface Value {
    }

    /** A number of 1, 2, 4 or 8 bytes. */
    record Num(long of, int bytes) implements Value {
    }

    record Text(String of) implements Value {
    }

    /** The fields by their places; null for those that are not said. */
    record Tab(Value... of) implements Value {
    }

    record Vec(List<? extends Value> of) implements Value {
    }

    /** Elements of a fixed size, as they are. */
    record Raw(byte[] data, int count, int align) implements Value {
    }

    static Num u1(int v) {
        return new Num(v, 1);
    }

    static Num flag(boolean v) {
        return new Num(v ? 1 : 0, 1);
    }

    static Num i2(int v) {
        return new Num(v, 2);
    }

    static Num i4(int v) {
        return new Num(v, 4);
    }

    static Num i8(long v) {
        return new Num(v, 8);
    }

    static Vec pairs(Map<String, String> m) {
        final List<Tab> l = new ArrayList<>();
        m.forEach((k, v) -> l.add(new Tab(new Text(k), new Text(v))));
        return new Vec(l);
    }

    static byte[] write(Tab root) {
        final Bytes.Out out = new Bytes.Out(1024);
        out.i4(0);
        patch(out, 0, put(out, root));
        return out.align(8).done();
    }

    private static void patch(Bytes.Out out, int where, int target) {
        final int v = target - where;
        for (int k = 0; k < 4; k++) {
            out.data[where + k] = (byte) (v >> 8 * k);
        }
    }

    private static int put(Bytes.Out out, Value v) {
        return switch (v) {
            case Text t -> {
                final byte[] b = t.of.getBytes(StandardCharsets.UTF_8);
                out.align(4);
                final int at = out.size;
                out.i4(b.length).bytes(b).u1(0);
                yield at;
            }
            case Raw r -> {
                // the elements are aligned, their number just before them
                while ((out.size + 4) % Math.max(4, r.align) != 0) {
                    out.u1(0);
                }
                final int at = out.size;
                out.i4(r.count).bytes(r.data);
                yield at;
            }
            case Vec l -> {
                out.align(4);
                final int at = out.size;
                out.i4(l.of.size()).zeros(4 * l.of.size());
                for (int i = 0; i < l.of.size(); i++) {
                    patch(out, at + 4 + 4 * i, put(out, l.of.get(i)));
                }
                yield at;
            }
            case Tab t -> table(out, t);
            case Num _ -> throw new IllegalStateException();
        };
    }

    private static int table(Bytes.Out out, Tab t) {
        final int n = t.of.length;
        final int[] at = new int[n];
        int size = 4;
        // the widest first: nothing is lost between them
        for (int width = 8; width >= 1; width /= 2) {
            for (int i = 0; i < n; i++) {
                if (t.of[i] != null && width(t.of[i]) == width) {
                    size += (width - (size + 4) % width) % width;
                    at[i] = size;
                    size += width;
                }
            }
        }
        out.align(2);
        // the table itself starts 4 bytes after a multiple of 8, so that its 8-byte fields are at multiples of 8
        while ((out.size + 4 + 2 * n) % 8 != 4) {
            out.u2(0);
        }
        final int vtable = out.size;
        out.u2(4 + 2 * n).u2(size);
        for (int a : at) {
            out.u2(a);
        }
        final int table = out.size;
        out.i4(table - vtable).zeros(size - 4);
        for (int i = 0; i < n; i++) {
            if (t.of[i] instanceof Num k) {
                for (int b = 0; b < k.bytes; b++) {
                    out.data[table + at[i] + b] = (byte) (k.of >> 8 * b);
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (t.of[i] != null && !(t.of[i] instanceof Num)) {
                patch(out, table + at[i], put(out, t.of[i]));
            }
        }
        return table;
    }

    private static int width(Value v) {
        return v instanceof Num n ? n.bytes : 4;
    }
}
