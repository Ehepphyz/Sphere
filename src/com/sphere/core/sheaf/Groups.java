package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Elements that are equal, found by hashing: dictionaries, distinct values, how often each is there, elements gathered by a
 * key, runs of equal neighbors. The elements may be anything, records and lists too: what is hashed is their content.
 */
final class Groups {

    private Groups() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Which are equal
    // ------------------------------------------------------------------------------------------------------------------

    private static long mix(long h, long v) {
        long x = (h ^ v) * 0x9E3779B97F4A7C15L;
        x ^= x >>> 32;
        x *= 0xD6E8FEB86659FD93L;
        return x ^ x >>> 29;
    }

    /** A hash of each element; equal elements have the same. */
    static long[] hashes(Layout x) {
        final Layout y = x.now();
        final long[] h = new long[y.length];
        switch (y) {
            case Layout.Numbers n -> {
                final Column c = n.column;
                if (c.type.isDiscrete()) {
                    final long[] v = c.type.bytes() == 8 ? c.longs() : c.cast(DType.INT64).longs();
                    Par.loop(h.length, (a, b) -> {
                        for (int i = a; i < b; i++) {
                            h[i] = mix(1, v[i]);
                        }
                    });
                } else {
                    c.force();
                    for (int i = 0; i < h.length; i++) {
                        h[i] = mix(mix(1, bits(c.real(i))), bits(c.imaginary(i)));
                    }
                }
            }
            case Layout.Text t -> {
                final byte[] d = t.data();
                Par.loop(h.length, 1 << 12, (a, b) -> {
                    for (int i = a; i < b; i++) {
                        long v = t.spans.length(i);
                        long part = 0;
                        int k = 0;
                        for (int e = t.spans.lo(i), end = t.spans.hi(i); e < end; e++) {
                            part = part << 8 | d[e] & 0xFF;
                            if (++k == 8) {
                                v = mix(v, part);
                                part = 0;
                                k = 0;
                            }
                        }
                        h[i] = mix(v, part);
                    }
                });
            }
            case Layout.Lists l -> {
                final Layout.Lists p = l.packed();
                final long[] in = hashes(p.content);
                for (int i = 0; i < h.length; i++) {
                    long v = 17 + p.spans.length(i);
                    for (int e = p.spans.lo(i), end = p.spans.hi(i); e < end; e++) {
                        v = mix(v, in[e]);
                    }
                    h[i] = v;
                }
            }
            case Layout.Options o -> {
                final long[] in = hashes(o.content);
                for (int i = 0; i < h.length; i++) {
                    h[i] = o.index.at(i) < 0 ? 0x5bd1e995 : in[o.index.at(i)];
                }
            }
            case Layout.Fields r -> {
                Arrays.fill(h, 3);
                for (Layout c : r.contents) {
                    final long[] in = hashes(c);
                    for (int i = 0; i < h.length; i++) {
                        h[i] = mix(h[i], in[i]);
                    }
                }
            }
            case Layout.Variants v -> {
                final List<long[]> in = v.contents.stream().map(Groups::hashes).toList();
                for (int i = 0; i < h.length; i++) {
                    h[i] = mix(v.tags[i], in.get(v.tags[i])[v.index.at(i)]);
                }
            }
            case Layout.Coded c -> {
                final long[] in = hashes(c.dictionary);
                for (int i = 0; i < h.length; i++) {
                    h[i] = in[c.codes.at(i)];
                }
            }
            default -> {
            }
        }
        return h;
    }

    /** All NaN the same, and the two zeros. */
    private static long bits(double v) {
        return v != v ? 0x7ff8000000000000L : Double.doubleToRawLongBits(v + 0.0);
    }

    /** Whether two elements are the same: NaN is itself here. */
    static boolean same(Layout x, int i, Layout y, int j) {
        final Layout a = x.now();
        final Layout b = y.now();
        if (a instanceof Layout.Options p) {
            return p.index.at(i) < 0 ? b instanceof Layout.Options q && q.index.at(j) < 0 : same(p.content, p.index.at(i), y, j);
        }
        if (b instanceof Layout.Options q) {
            return q.index.at(j) >= 0 && same(x, i, q.content, q.index.at(j));
        }
        if (a instanceof Layout.Variants v) {
            return same(v.contents.get(v.tags[i]), v.index.at(i), y, j);
        }
        if (b instanceof Layout.Variants v) {
            return same(x, i, v.contents.get(v.tags[j]), v.index.at(j));
        }
        if (a instanceof Layout.Coded c) {
            return same(c.dictionary, c.codes.at(i), y, j);
        }
        if (b instanceof Layout.Coded c) {
            return same(x, i, c.dictionary, c.codes.at(j));
        }
        return switch (a) {
            case Layout.Numbers n when b instanceof Layout.Numbers m -> n.column.type.isDiscrete() && m.column.type.isDiscrete()
                ? n.column.whole(i) == m.column.whole(j) : bits(n.column.real(i)) == bits(m.column.real(j))
                    && bits(n.column.imaginary(i)) == bits(m.column.imaginary(j));
            case Layout.Text s when b instanceof Layout.Text t -> Arrays.equals(s.data(), s.spans.lo(i), s.spans.hi(i), t.data(),
                t.spans.lo(j), t.spans.hi(j));
            case Layout.Lists l when b instanceof Layout.Lists m -> {
                boolean same = l.spans.length(i) == m.spans.length(j);
                for (int k = 0, n = l.spans.length(i); k < n && same; k++) {
                    same = same(l.content, l.spans.lo(i) + k, m.content, m.spans.lo(j) + k);
                }
                yield same;
            }
            case Layout.Fields r when b instanceof Layout.Fields s && r.contents.size() == s.contents.size() -> {
                boolean same = true;
                for (int k = 0; k < r.contents.size() && same; k++) {
                    final int o = s.find(r.name(k));
                    same = o >= 0 && same(r.contents.get(k), i, s.contents.get(o), j);
                }
                yield same;
            }
            default -> false;
        };
    }

    /** The elements known so far, each once; finds the place of one, or gives it one. */
    private static final class Table {
        private final Layout x;
        private final long[] hash;
        private int[] slots;
        private long[] of;
        int[] first = new int[16];
        int count;

        Table(Layout x, int expected) {
            this.x = x;
            this.hash = hashes(x);
            this.slots = new int[Integer.highestOneBit(Math.max(16, expected)) * 4];
            this.of = new long[slots.length];
        }

        /** The number of the element among the distinct ones; -1 - it when it is new and was added. */
        int put(int i) {
            final int mask = slots.length - 1;
            int s = (int) (hash[i] >>> 7) & mask;
            while (slots[s] != 0) {
                if (of[s] == hash[i] && same(x, first[slots[s] - 1], x, i)) {
                    return slots[s] - 1;
                }
                s = s + 1 & mask;
            }
            if (count == first.length) {
                first = Arrays.copyOf(first, count * 2);
            }
            first[count++] = i;
            slots[s] = count;
            of[s] = hash[i];
            if (count * 2 > slots.length) {
                grow();
            }
            return -count;
        }

        private void grow() {
            final int[] was = slots;
            final long[] h = of;
            slots = new int[was.length * 2];
            of = new long[slots.length];
            final int mask = slots.length - 1;
            for (int k = 0; k < was.length; k++) {
                if (was[k] != 0) {
                    int s = (int) (h[k] >>> 7) & mask;
                    while (slots[s] != 0) {
                        s = s + 1 & mask;
                    }
                    slots[s] = was[k];
                    of[s] = h[k];
                }
            }
        }

        /** The number of an element of another array equal to it, -1 when there is none. */
        int find(Layout y, int j, long h) {
            final int mask = slots.length - 1;
            for (int s = (int) (h >>> 7) & mask; slots[s] != 0; s = s + 1 & mask) {
                if (of[s] == h && same(x, first[slots[s] - 1], y, j)) {
                    return slots[s] - 1;
                }
            }
            return -1;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Categories
    // ------------------------------------------------------------------------------------------------------------------

    /** Each distinct element once, in the order they are met, and which one each is. */
    static Layout.Coded encode(Layout x) {
        final Layout y = x.now();
        if (y instanceof Layout.Coded c) {
            return c;
        }
        final Table t = new Table(y, Math.min(y.length, 1 << 16));
        final int[] codes = new int[y.length];
        for (int i = 0; i < codes.length; i++) {
            final int k = t.put(i);
            codes[i] = k < 0 ? -1 - k : k;
        }
        final Layout d = y.take(Index.of(Arrays.copyOf(t.first, t.count)));
        return new Layout.Coded(Index.of(codes), d.compact(), y.meta);
    }

    /** The innermost elements (text, or numbers) as categories. */
    static Layout toCategorical(Layout x, boolean textOnly) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Text t -> encode(t);
            case Layout.Numbers n -> textOnly ? n : encode(n);
            case Layout.Coded c -> c;
            default -> y.map(c -> toCategorical(c, textOnly));
        };
    }

    static Layout fromCategorical(Layout x) {
        final Layout y = x.now();
        return y instanceof Layout.Coded c ? c.decoded() : y.map(Groups::fromCategorical);
    }

    /** The dictionary of the first categories on the way down; null when there are none. */
    static Layout categories(Layout x) {
        final Layout y = x.now();
        if (y instanceof Layout.Coded c) {
            return c.dictionary;
        }
        for (Layout p : y.parts()) {
            final Layout d = categories(p);
            if (d != null) {
                return d;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // One set in another
    // ------------------------------------------------------------------------------------------------------------------

    /** The place in a set of each innermost element of x, missing where it has none; whether it has one with {@code only}. */
    static Layout indexIn(Layout x, Layout set, boolean only, boolean skipMissing) {
        final Layout s = set.now() instanceof Layout.Options o && skipMissing ? o.present() : set.now();
        final Table t = new Table(s, Math.max(16, s.length));
        for (int i = 0; i < s.length; i++) {
            t.put(i);
        }
        return indexIn(x, t, only);
    }

    private static Layout indexIn(Layout x, Table t, boolean only) {
        final Layout y = x.now();
        final boolean leaf = y instanceof Layout.Text || y instanceof Layout.Numbers || y instanceof Layout.Coded
            || y instanceof Layout.Fields || y instanceof Layout.Options o && Broadcast.isLeaf(o);
        if (!leaf) {
            return y.map(c -> indexIn(c, t, only));
        }
        final Layout z = alike(y, t.x);
        final long[] h = hashes(z);
        final int[] at = new int[y.length];
        for (int i = 0; i < at.length; i++) {
            final int k = t.find(z, i, h[i]);
            at[i] = k < 0 ? Index.NOWHERE : t.first[k];
        }
        if (only) {
            final byte[] b = new byte[at.length];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (at[i] < 0 ? 0 : 1);
            }
            return new Layout.Numbers(Column.of(DType.BOOL, b));
        }
        final Index found = Index.of(at);
        return Layout.options(found.ranks(), new Layout.Numbers(found.present().column()));
    }

    /** Integers looked for among real numbers, or the other way round, hashed as what they are looked for among. */
    private static Layout alike(Layout x, Layout set) {
        final Layout s = set instanceof Layout.Options o ? o.content.now() : set;
        if (s instanceof Layout.Numbers n) {
            final Layout y = x instanceof Layout.Options o ? o.content.now() : x;
            if (y instanceof Layout.Numbers m && n.column.type.isDiscrete() != m.column.type.isDiscrete() && !n.column.type.isTime()) {
                if (!n.column.type.isDiscrete()) {
                    return Shapes.cast(x, n.column.type, false);
                }
                // a real number that is no integer is not among integers
                final Column c = m.column;
                final int[] at = new int[m.length];
                for (int i = 0; i < at.length; i++) {
                    at[i] = c.real(i) == Math.rint(c.real(i)) ? i : Index.NOWHERE;
                }
                final Index known = Index.of(at);
                final Layout whole = Layout.options(known, new Layout.Numbers(c.cast(DType.INT64)));
                return x instanceof Layout.Options o ? Layout.options(o.index, whole) : whole;
            }
        }
        return x;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Gathering
    // ------------------------------------------------------------------------------------------------------------------

    /** The elements along an axis numbered by which are equal, list by list, the numbers in the order they are first met. */
    private static Layout.Lists distinct(Layout.Lists l, boolean counts) {
        final Layout.Lists p = l.packed();
        final Layout c = p.content.now();
        final long[] h = hashes(c);
        final int[] offsets = new int[p.length + 1];
        final int[] first = new int[c.length];
        final long[] many = new long[c.length];
        int n = 0;
        // a table for each list, small ones by looking at all
        for (int i = 0; i < p.length; i++) {
            final int start = n;
            final int lo = p.spans.lo(i);
            final int hi = p.spans.hi(i);
            final java.util.HashMap<Long, int[]> seen = hi - lo > 16 ? new java.util.HashMap<>() : null;
            for (int e = lo; e < hi; e++) {
                int k = -1;
                if (seen == null) {
                    for (int q = start; q < n && k < 0; q++) {
                        k = h[first[q]] == h[e] && same(c, first[q], c, e) ? q : -1;
                    }
                } else {
                    final int[] at = seen.get(h[e]);
                    for (int q = 0; at != null && q < at.length && k < 0; q++) {
                        k = same(c, first[at[q]], c, e) ? at[q] : -1;
                    }
                    if (k < 0) {
                        final int[] more = at == null ? new int[1] : Arrays.copyOf(at, at.length + 1);
                        more[more.length - 1] = n;
                        seen.put(h[e], more);
                    }
                }
                if (k < 0) {
                    k = n++;
                    first[k] = e;
                }
                many[k]++;
            }
            offsets[i + 1] = n;
        }
        final Layout values = c.take(Index.of(Arrays.copyOf(first, n)));
        final Spans s = Spans.offsets(offsets);
        if (!counts) {
            return new Layout.Lists(s, values, p.meta);
        }
        return new Layout.Lists(s, new Layout.Fields(List.of("value", "count"), List.of(values,
            new Layout.Numbers(Column.of(Arrays.copyOf(many, n)))), n, Meta.NONE), p.meta);
    }

    static Layout unique(Layout x, int axis) {
        return Axis.keep(x, axis, l -> distinct(l, false));
    }

    /** Each distinct element with how often it is there, in the order they are first met. */
    static Layout valueCounts(Layout x, int axis) {
        return Axis.keep(x, axis, l -> distinct(l, true));
    }

    /** For each distinct key, in the order they are met, a record of the key and the elements that have it. */
    static Layout groupBy(Layout x, Layout key) {
        if (x.length != key.length) {
            throw new IllegalArgumentException(x.length + " elements and " + key.length + " keys");
        }
        final Layout.Coded c = encode(key);
        final int k = c.dictionary.length;
        final int[] offsets = new int[k + 1];
        for (int i = 0; i < c.length; i++) {
            offsets[c.codes.at(i) + 1]++;
        }
        for (int i = 0; i < k; i++) {
            offsets[i + 1] += offsets[i];
        }
        final int[] next = Arrays.copyOf(offsets, k);
        final int[] order = new int[c.length];
        for (int i = 0; i < order.length; i++) {
            order[next[c.codes.at(i)]++] = i;
        }
        return new Layout.Fields(List.of("key", "group"), List.of(c.dictionary, new Layout.Lists(Spans.offsets(offsets),
            x.take(Index.of(order)))), k, Meta.NONE);
    }

    /** How long each run of equal neighbors is, in the innermost lists. */
    static Layout runLengths(Layout x) {
        final Layout y = x.now();
        if (Broadcast.isLeaf(y)) {
            return ((Layout.Lists) runs(Axis.whole(y))).elements();
        }
        if (y instanceof Layout.Lists l) {
            return Broadcast.isLeaf(l.content) ? runs(l) : new Layout.Lists(l.spans, runLengths(l.content), l.meta);
        }
        return y.map(Groups::runLengths);
    }

    private static Layout runs(Layout.Lists l) {
        final Layout.Lists p = l.packed();
        final Layout c = p.content.now();
        final int[] offsets = new int[p.length + 1];
        final long[] many = new long[c.length];
        final long[] h = hashes(c);
        int n = 0;
        for (int i = 0; i < p.length; i++) {
            for (int e = p.spans.lo(i), end = p.spans.hi(i); e < end; e++) {
                if (e > p.spans.lo(i) && h[e] == h[e - 1] && same(c, e, c, e - 1)) {
                    many[n - 1]++;
                } else {
                    many[n++] = 1;
                }
            }
            offsets[i + 1] = n;
        }
        return new Layout.Lists(Spans.offsets(offsets), new Layout.Numbers(Column.of(Arrays.copyOf(many, n))), p.meta);
    }

    /** Where each number would go in increasing edges to keep them so: after the ones equal to it with {@code right}. */
    static Column searchSorted(Column edges, Column x, boolean right) {
        final double[] e = edges.doubles();
        final double[] v = x.doubles();
        final long[] out = new long[v.length];
        Par.loop(out.length, 1 << 12, (a, b) -> {
            for (int i = a; i < b; i++) {
                int lo = 0;
                int hi = e.length;
                while (lo < hi) {
                    final int m = lo + hi >>> 1;
                    if (right ? e[m] <= v[i] : e[m] < v[i]) {
                        lo = m + 1;
                    } else {
                        hi = m;
                    }
                }
                out[i] = v[i] != v[i] ? e.length : lo;
            }
        });
        return Column.of(out);
    }

    /** The counts, or the sums of the weights, of the numbers in the bins between increasing edges; the last one is closed. */
    static double[] histogram(Column x, double[] edges, Column weights) {
        final double[] v = x.doubles();
        final double[] w = weights == null ? null : weights.doubles();
        final int bins = edges.length - 1;
        final double width = (edges[bins] - edges[0]) / bins;
        boolean even = true;
        for (int i = 0; i <= bins; i++) {
            even &= Math.abs(edges[i] - (edges[0] + i * width)) <= 1e-12 * Math.max(Math.abs(edges[0]), Math.abs(edges[bins]));
        }
        final int[] bin = new int[v.length];
        final boolean regular = even;
        Par.loop(v.length, (a, b) -> {
            for (int i = a; i < b; i++) {
                final double d = v[i];
                int k = -1;
                if (d >= edges[0] && d <= edges[bins]) {
                    if (regular) {
                        // the quotient may be one bin off at an edge: the edges decide
                        k = Math.min(bins - 1, (int) ((d - edges[0]) / width));
                        if (d < edges[k]) {
                            k--;
                        } else if (k + 1 < bins && d >= edges[k + 1]) {
                            k++;
                        }
                    } else {
                        final int s = Arrays.binarySearch(edges, d);
                        k = Math.min(bins - 1, s >= 0 ? s : -s - 2);
                    }
                }
                bin[i] = k;
            }
        });
        final double[] out = new double[bins];
        if (w == null) {
            for (int k : bin) {
                if (k >= 0) {
                    out[k]++;
                }
            }
            return out;
        }
        final Index at = Index.of(bin);
        final Column s = Grad.scatter(Column.of(w), at, bins);
        return at.isIdentity(bins) ? w : s.doubles().clone();
    }

    /** Several columns of one length hashed as records, for keys of several parts. */
    static Layout key(List<Layout> parts) {
        return parts.size() == 1 ? parts.get(0) : new Layout.Fields(null, new ArrayList<>(parts), parts.get(0).length, Meta.NONE);
    }
}
