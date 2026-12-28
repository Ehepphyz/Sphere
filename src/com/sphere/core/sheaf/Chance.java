package com.sphere.core.sheaf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Arrays of any type made at random, and held in any way they can be: lists end to end or anywhere in their content, what is
 * missing by a mask or by places, contents with elements nobody uses. The checks are run on these.
 */
final class Chance {

    private static final DType[] NUMBERS = {DType.BOOL, DType.INT8, DType.INT16, DType.INT32, DType.INT64, DType.UINT8, DType.UINT16, DType.UINT32,
        DType.UINT64, DType.FLOAT16, DType.FLOAT32, DType.FLOAT64, DType.COMPLEX64, DType.COMPLEX128, DType.datetime("D"), DType.datetime("s"),
        DType.datetime("ms"), DType.datetime("us"), DType.datetime("ns"), DType.timedelta("s"), DType.timedelta("ms"), DType.timedelta("us"),
        DType.timedelta("ns")};
    private static final String[] WORDS = {"", "a", "pt", "eta", "muon", "électron", "κ", "日本", "🙂", "a longer piece of text than the others", " x ",
        "\"quoted\"", "line\nbreak", "tab\t", "back\\slash"};

    private final Random r;

    Chance(long seed) {
        r = new Random(seed);
    }

    int less(int n) {
        return r.nextInt(n);
    }

    boolean one(int in) {
        return r.nextInt(in) == 0;
    }

    /** A type with no more than so many levels; one of several types only if asked for. */
    Type type(int depth, boolean unions) {
        return type(depth, unions, true);
    }

    private Type type(int depth, boolean unions, boolean option) {
        final Meta m = one(12) ? Meta.NONE.with("unit", "GeV") : Meta.NONE;
        if (option && one(4)) {
            return new Type.Opt(type(depth, unions, false), Meta.NONE);
        }
        final int k = r.nextInt(depth > 0 ? 10 : 5);
        switch (k) {
            case 0, 1, 2 -> {
                return new Type.Num(NUMBERS[one(2) ? 11 : r.nextInt(NUMBERS.length)], m);
            }
            case 3 -> {
                return new Type.Str(one(4), m);
            }
            case 4 -> {
                return one(3) ? new Type.Cat(new Type.Str(false, Meta.NONE), Meta.NONE) : new Type.Num(DType.INT64, m);
            }
            case 5, 6 -> {
                return new Type.ListOf(one(4) ? r.nextInt(4) : Type.VAR, type(depth - 1, unions, true), m);
            }
            case 7, 8 -> {
                final int n = one(20) ? 0 : 1 + r.nextInt(3);
                final List<String> names = new ArrayList<>();
                final List<Type> types = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    names.add(new String[] {"x", "y", "z t"}[i]);
                    types.add(type(depth - 1, unions, true));
                }
                return new Type.Rec(one(4) ? null : names, types, one(3) ? m.with(Meta.RECORD, "Point") : m);
            }
            default -> {
                if (!unions) {
                    return new Type.Num(DType.FLOAT32, m);
                }
                final List<Type> types = new ArrayList<>(List.of(new Type.Num(NUMBERS[1 + r.nextInt(11)], Meta.NONE), new Type.Str(false, Meta.NONE)));
                if (one(2)) {
                    types.add(new Type.ListOf(Type.VAR, type(depth - 1, false, true), Meta.NONE));
                }
                java.util.Collections.shuffle(types, r);
                return new Type.Uni(types, Meta.NONE);
            }
        }
    }

    /** So many elements of a type. */
    Layout array(Type t, int n) {
        switch (t) {
            case Type.Unknown u -> {
                return n == 0 ? new Layout.Nothing(u.meta()) : Shapes.blank(u, n);
            }
            case Type.Num m -> {
                final int extra = one(3) ? r.nextInt(3) : 0;
                final Column c = numbers(m.of(), n + extra);
                return new Layout.Numbers(extra == 0 ? c : c.slice(extra, n + extra), m.meta());
            }
            case Type.Str s -> {
                final List<byte[]> b = new ArrayList<>();
                int size = 0;
                final int kinds = 1 + r.nextInt(WORDS.length);
                for (int i = 0; i < n; i++) {
                    byte[] w = WORDS[r.nextInt(kinds)].getBytes(StandardCharsets.UTF_8);
                    if (s.raw() && one(2)) {
                        w = new byte[r.nextInt(5)];
                        r.nextBytes(w);
                    } else if (one(5)) {
                        w = Integer.toString(r.nextInt(1000)).getBytes(StandardCharsets.UTF_8);
                    }
                    b.add(w);
                    size += w.length;
                }
                final int[] lo = new int[n];
                final int[] hi = new int[n];
                final byte[] all = new byte[size + 3];
                int at = r.nextInt(4);
                for (int i = 0; i < n; i++) {
                    System.arraycopy(b.get(i), 0, all, at, b.get(i).length);
                    lo[i] = at;
                    at += b.get(i).length;
                    hi[i] = at;
                }
                return new Layout.Text(Spans.ranges(lo, hi), Column.of(DType.UINT8, all), s.raw(), s.meta());
            }
            case Type.ListOf l -> {
                if (l.size() != Type.VAR) {
                    return new Layout.Lists(Spans.regular(n, l.size()), array(l.of(), n * l.size()), l.meta());
                }
                final int[] size = new int[n];
                int all = 0;
                final int most = one(3) ? 8 : 4;
                for (int i = 0; i < n; i++) {
                    size[i] = one(3) ? 0 : r.nextInt(most);
                    all += size[i];
                }
                if (one(2)) {
                    return new Layout.Lists(Spans.counts(size), array(l.of(), all + (one(3) ? 2 : 0)), l.meta());
                }
                // lists in any order in their content, with holes
                final int[] lo = new int[n];
                final int[] hi = new int[n];
                final List<Integer> order = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    order.add(i);
                }
                java.util.Collections.shuffle(order, r);
                int at = 0;
                for (int i : order) {
                    at += one(4) ? 1 : 0;
                    lo[i] = at;
                    at += size[i];
                    hi[i] = at;
                }
                return new Layout.Lists(Spans.ranges(lo, hi), array(l.of(), at), l.meta());
            }
            case Type.Opt o -> {
                final int gaps = 1 + r.nextInt(4);
                if (one(2)) {
                    final long[] bits = Bits.of(n);
                    for (int i = 0; i < n; i++) {
                        if (r.nextInt(5) >= gaps) {
                            Bits.set(bits, i);
                        }
                    }
                    return Layout.options(one(4) ? Index.identity(n) : Index.masked(bits, 0, n), array(o.of(), n), o.meta());
                }
                final int m = 1 + n;
                return Layout.options(Index.fill(n, i -> Index.NOWHERE).take(Index.identity(n)).length == 0 ? Index.identity(0) : places(n, m, gaps),
                    array(o.of(), m), o.meta());
            }
            case Type.Rec c -> {
                final List<Layout> f = new ArrayList<>();
                for (Type p : c.types()) {
                    f.add(array(p, n));
                }
                return new Layout.Fields(c.names(), f, n, c.meta());
            }
            case Type.Uni u -> {
                final byte[] tags = new byte[n];
                final int[] at = new int[n];
                final int[] count = new int[u.types().size()];
                for (int i = 0; i < n; i++) {
                    tags[i] = (byte) r.nextInt(count.length);
                    at[i] = count[tags[i]]++;
                }
                final List<Layout> c = new ArrayList<>();
                for (int k = 0; k < count.length; k++) {
                    c.add(array(u.types().get(k), count[k]));
                }
                return Layout.variants(tags, Index.of(at), c, u.meta());
            }
            case Type.Cat c -> {
                final int m = 1 + r.nextInt(WORDS.length);
                final int[] codes = new int[n];
                for (int i = 0; i < n; i++) {
                    codes[i] = r.nextInt(m);
                }
                return new Layout.Coded(Index.of(codes), Layout.strings(List.of(WORDS).subList(0, m)), c.meta());
            }
        }
    }

    private Index places(int n, int m, int gaps) {
        final int[] p = new int[n];
        for (int i = 0; i < n; i++) {
            p[i] = r.nextInt(5) < gaps ? Index.NOWHERE : r.nextInt(m);
        }
        return Index.of(p);
    }

    Column numbers(DType t, int n) {
        final Object store = t.store(n);
        final int style = r.nextInt(5);
        long walk = r.nextInt(100);
        for (int i = 0; i < n * t.cells(); i++) {
            walk += r.nextInt(5);
            final double real = one(12) ? new double[] {0, -0.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e-300, 1e300}[r.nextInt(7)]
                : style == 0 ? r.nextInt(10) - 5 : style == 1 ? Math.round(r.nextGaussian() * 100) / 8.0 : r.nextGaussian() * 50;
            final long whole = one(20) ? new long[] {Long.MIN_VALUE + 1, Long.MAX_VALUE, -1, 0}[r.nextInt(4)] : style < 2 ? r.nextInt(7) - 3 : style == 2 ? walk
                : style == 3 ? r.nextLong() : r.nextInt(100000);
            switch (store) {
                case byte[] a -> a[i] = (byte) (t.isBool() ? whole & 1 : whole);
                case short[] a -> a[i] = t.isFloat() ? Float.floatToFloat16((float) real) : (short) whole;
                case int[] a -> a[i] = (int) whole;
                // dates far from now overflow when they are written in another unit
                case long[] a -> a[i] = t.isTime() ? whole % 1000000 : whole;
                case float[] a -> a[i] = (float) real;
                case double[] a -> a[i] = real;
                default -> throw new IllegalStateException();
            }
        }
        return Column.of(t, store);
    }
}
