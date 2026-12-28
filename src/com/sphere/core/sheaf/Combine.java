package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Every pair, triple... of the elements of lists. Their number is known before any is made, and with a condition to keep them
 * by ({@link Test}) they never all exist: they are tried by pieces, and only those that pass are written down.
 */
final class Combine {

    /** The tuples tried at a time when only some are kept. */
    private static final int PIECE = 1 << 18;

    private Combine() {
    }

    /** Whether tuples are kept: from records of the elements, a boolean for each. */
    interface Test {
        Layout of(Layout tuples);
    }

    /** How the lists of an axis make tuples: how many list i gives, and the places of tuples from one on in a list. */
    private abstract static class Maker {
        /** How many elements a tuple has. */
        final int width;

        Maker(int width) {
            this.width = width;
        }

        abstract long count(int list);

        /** Writes the places of the tuples [from, to) of a list into each array at o... */
        abstract void write(int list, long from, long to, int[][] out, int at);
    }

    /** One element of each of several lists, the last one changing fastest. */
    private static final class Product extends Maker {
        private final Spans[] of;

        Product(Spans[] of) {
            super(of.length);
            this.of = of;
        }

        @Override
        long count(int list) {
            long n = 1;
            for (Spans s : of) {
                n = Math.multiplyExact(n, (long) s.length(list));
            }
            return n;
        }

        @Override
        void write(int list, long from, long to, int[][] out, int at) {
            long below = 1;
            for (int k = width - 1; k >= 0; k--) {
                final int lo = of[k].lo(list);
                final int n = of[k].length(list);
                final int[] o = out[k];
                int digit = (int) (from / below % n);
                long left = below - from % below;
                for (long t = from, w = at; t < to; t++, w++) {
                    o[(int) w] = lo + digit;
                    if (--left == 0) {
                        left = below;
                        if (++digit == n) {
                            digit = 0;
                        }
                    }
                }
                below *= n;
            }
        }
    }

    /** n different elements of one list, in order; or not all different, with replacement. */
    private static final class Choose extends Maker {
        private final Spans of;
        private final boolean replacement;

        Choose(Spans of, int n, boolean replacement) {
            super(n);
            this.of = of;
            this.replacement = replacement;
        }

        @Override
        long count(int list) {
            return binomial(of.length(list) + (replacement ? width - 1 : 0), width);
        }

        @Override
        void write(int list, long from, long to, int[][] out, int at) {
            final int lo = of.lo(list);
            final int m = of.length(list);
            final int shift = replacement ? 0 : 1;
            // the tuple of rank from, digit by digit
            final int[] c = new int[width];
            long rank = from;
            int first = 0;
            for (int k = 0; k < width; k++) {
                int v = first;
                while (true) {
                    final int left = width - k - 1;
                    final long n = binomial(replacement ? m - v + left - 1 : m - v - 1, left);
                    if (rank < n) {
                        break;
                    }
                    rank -= n;
                    v++;
                }
                c[k] = v;
                first = v + shift;
            }
            for (long t = from; t < to; t++) {
                final int o = at + (int) (t - from);
                for (int k = 0; k < width; k++) {
                    out[k][o] = lo + c[k];
                }
                int k = width - 1;
                while (k >= 0 && c[k] == m - 1 - (width - 1 - k) * shift) {
                    k--;
                }
                if (k < 0) {
                    break;
                }
                c[k]++;
                for (int j = k + 1; j < width; j++) {
                    c[j] = c[j - 1] + shift;
                }
            }
        }
    }

    static long binomial(long n, long k) {
        if (k < 0 || n < k) {
            return 0;
        }
        long r = 1;
        for (long i = 1; i <= Math.min(k, n - k); i++) {
            r = Math.multiplyExact(r, n - Math.min(k, n - k) + i) / i;
        }
        return r;
    }

    /** The tuples of every list: where the lists of tuples lie, and for each position the places of its elements. */
    private record Tuples(Spans lists, int[][] places) {
    }

    private static Tuples all(Maker m, int lists) {
        final int[] offsets = new int[lists + 1];
        long total = 0;
        for (int i = 0; i < lists; i++) {
            total += m.count(i);
            if (total > Integer.MAX_VALUE) {
                throw new IllegalStateException("more than 2147483647 tuples: say which to keep (where=...), or work by pieces (scan)");
            }
            offsets[i + 1] = (int) total;
        }
        final int[][] out = new int[m.width][(int) total];
        Par.loop(lists, Math.max(1, (int) (Par.GRAIN * (long) lists / Math.max(1, total))), (a, b) -> {
            for (int i = a; i < b; i++) {
                if (offsets[i + 1] > offsets[i]) {
                    m.write(i, 0, offsets[i + 1] - offsets[i], out, offsets[i]);
                }
            }
        });
        return new Tuples(Spans.offsets(offsets), out);
    }

    /** Only those that pass, never more than a piece of the others at a time. */
    private static Tuples some(Maker m, int lists, Function<int[][], byte[]> test) {
        final int[] counts = new int[lists];
        int[][] kept = new int[m.width][1024];
        int n = 0;
        int list = 0;
        long done = 0;
        while (list < lists) {
            // as many lists, or parts of lists, as fill a piece
            final List<long[]> parts = new ArrayList<>();
            int size = 0;
            while (list < lists && size < PIECE) {
                final long left = m.count(list) - done;
                final int take = (int) Math.min(left, PIECE - size);
                if (take > 0) {
                    parts.add(new long[] {list, done, done + take, size});
                    size += take;
                }
                if (take == left) {
                    list++;
                    done = 0;
                } else {
                    done += take;
                }
            }
            if (size == 0) {
                continue;
            }
            final int[][] tried = new int[m.width][size];
            Par.loop(parts.size(), Math.max(1, 256), (a, b) -> {
                for (int p = a; p < b; p++) {
                    final long[] q = parts.get(p);
                    m.write((int) q[0], q[1], q[2], tried, (int) q[3]);
                }
            });
            final byte[] pass = test.apply(tried);
            for (long[] q : parts) {
                final int end = (int) (q[3] + q[2] - q[1]);
                for (int t = (int) q[3]; t < end; t++) {
                    if (pass[t] != 0) {
                        if (n == kept[0].length) {
                            for (int k = 0; k < kept.length; k++) {
                                kept[k] = Arrays.copyOf(kept[k], Math.max(n + 1, n + (n >> 1)));
                            }
                        }
                        for (int k = 0; k < kept.length; k++) {
                            kept[k][n] = tried[k][t];
                        }
                        n++;
                        counts[(int) q[0]]++;
                    }
                }
            }
        }
        for (int k = 0; k < kept.length; k++) {
            kept[k] = Arrays.copyOf(kept[k], n);
        }
        return new Tuples(Spans.counts(counts), kept);
    }

    private static Tuples make(Maker m, int lists, Layout[] contents, List<String> names, Meta meta, Test test) {
        if (test == null) {
            return all(m, lists);
        }
        return some(m, lists, places -> {
            final List<Layout> c = new ArrayList<>();
            for (int k = 0; k < places.length; k++) {
                c.add(contents[k].take(Index.of(places[k])));
            }
            Layout t = test.of(new Layout.Fields(names, c, places[0].length, meta)).now();
            Index known = null;
            if (t instanceof Layout.Options o) {
                known = o.index;
                t = o.content.now();
            }
            if (!(t instanceof Layout.Numbers b)) {
                throw new IllegalArgumentException("a condition on tuples gives one boolean for each, not " + t.type().text());
            }
            final byte[] f = b.column.flags();
            if (known == null) {
                return f;
            }
            final byte[] out = new byte[known.length];
            for (int i = 0; i < out.length; i++) {
                out[i] = known.at(i) < 0 ? 0 : f[known.at(i)];
            }
            return out;
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Of one array
    // ------------------------------------------------------------------------------------------------------------------

    /** The n-tuples of the elements of each list; their places in the list instead with {@code places}. */
    static Layout combinations(Layout x, int n, boolean replacement, int axis, List<String> names, Meta meta, boolean places, Test test) {
        if (n < 1) {
            throw new IllegalArgumentException("combinations of " + n + " elements");
        }
        if (names != null && names.size() != n) {
            throw new IllegalArgumentException(names.size() + " names for " + n + " elements");
        }
        return Axis.keep(x, axis, l -> {
            final Layout.Lists p = l.packed();
            final Layout[] contents = new Layout[n];
            Arrays.fill(contents, p.content);
            final Tuples t = make(new Choose(p.spans, n, replacement), p.length, contents, names, meta, test);
            final List<Layout> c = new ArrayList<>();
            for (int k = 0; k < n; k++) {
                c.add(places ? inList(t.places[k], t.lists, p.spans) : p.content.take(Index.of(t.places[k])));
            }
            return new Layout.Lists(t.lists, new Layout.Fields(names, c, t.lists.total(), meta), p.meta);
        });
    }

    private static Layout inList(int[] places, Spans tuples, Spans lists) {
        final long[] v = new long[places.length];
        Par.loop(tuples.count, 1 << 12, (a, b) -> {
            for (int i = a; i < b; i++) {
                final int lo = lists.lo(i);
                for (int t = tuples.lo(i), end = tuples.hi(i); t < end; t++) {
                    v[t] = places[t] - lo;
                }
            }
        });
        return new Layout.Numbers(Column.of(v));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Of several arrays
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * One element of each array in every way, list by list along an axis. Where {@code nested} is true for an array (never the
     * last), the tuples that have the same elements up to its own make a list.
     */
    static Layout cartesian(List<Layout> x, List<String> names, int axis, boolean[] nested, Meta meta, boolean places, Test test) {
        if (x.isEmpty()) {
            throw new IllegalArgumentException("a product of no array");
        }
        int a = axis;
        if (a < 0) {
            int depth = Integer.MAX_VALUE;
            for (Layout y : x) {
                depth = Math.min(depth, y.type().least());
            }
            a += depth;
            if (a < 0) {
                throw Axis.tooDeep(axis, x.get(0).type());
            }
        }
        if (a == 0) {
            final List<Layout.Lists> l = new ArrayList<>();
            for (Layout y : x) {
                l.add(Axis.whole(y));
            }
            return Axis.unwrap(product(l, names, nested, meta, places, test));
        }
        final int at = a;
        return Broadcast.together(x, (y, depth) -> {
            if (depth < at) {
                return null;
            }
            final List<Layout.Lists> l = new ArrayList<>();
            int ones = 0;
            for (Layout z : y) {
                if ((z instanceof Layout.Options || z instanceof Layout.Variants) && z.type().most() > 1) {
                    return null;
                }
                if (z instanceof Layout.Nothing n) {
                    l.add(new Layout.Lists(Spans.offsets(new int[1]), n));
                } else if (z instanceof Layout.Lists k) {
                    l.add(k);
                } else {
                    // one element beside lists goes with every element of theirs
                    l.add(new Layout.Lists(Spans.regular(z.length, 1), z));
                    ones++;
                }
            }
            if (ones == y.length) {
                throw Axis.tooDeep(axis, y[0].type());
            }
            return new Layout[] {product(l, names, nested, meta, places, test)};
        })[0];
    }

    private static Layout product(List<Layout.Lists> x, List<String> names, boolean[] nested, Meta meta, boolean places, Test test) {
        final int k = x.size();
        final int n = x.get(0).length;
        final Spans[] s = new Spans[k];
        final Layout[] contents = new Layout[k];
        boolean regular = test == null;
        long size = 1;
        for (int i = 0; i < k; i++) {
            final Layout.Lists p = x.get(i).packed();
            s[i] = p.spans;
            contents[i] = p.content;
            regular &= p.spans.isRegular();
            size *= Math.max(0, p.spans.size);
        }
        final Tuples t = make(new Product(s), n, contents, names, meta, test);
        final List<Layout> c = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            c.add(places ? inList(t.places[i], t.lists, s[i]) : contents[i].take(Index.of(t.places[i])));
        }
        Layout out = new Layout.Fields(names, c, t.lists.total(), meta);
        Spans lists = regular ? Spans.regular(n, (int) size) : t.lists;
        // from the innermost: a list for each way of choosing the elements up to an array
        if (nested != null) {
            for (int i = k - 2; i >= 0; i--) {
                if (nested[i]) {
                    final Spans inner = groups(t, s, i, n, regular, out.length);
                    out = new Layout.Lists(inner, out);
                    lists = perList(s, i, n, regular);
                    return outer(new Layout.Lists(lists, out, x.get(0).meta), s, nested, i, n, regular);
                }
            }
        }
        return new Layout.Lists(lists, out, x.get(0).meta);
    }

    /** The outer nestings above the one at array i, each grouping the lists of the next. */
    private static Layout outer(Layout.Lists l, Spans[] s, boolean[] nested, int i, int n, boolean regular) {
        for (int j = i - 1; j >= 0; j--) {
            if (nested[j]) {
                final int[] counts = new int[perList(s, j, n, regular).total()];
                for (int list = 0, g = 0; list < n; list++) {
                    int each = 1;
                    for (int q = j + 1; q <= i; q++) {
                        each *= s[q].length(list);
                    }
                    int ways = 1;
                    for (int q = 0; q <= j; q++) {
                        ways *= s[q].length(list);
                    }
                    for (int w = 0; w < ways; w++) {
                        counts[g++] = each;
                    }
                }
                Spans in = Spans.counts(counts);
                if (regular) {
                    in = in.count == 0 ? in : in.toRegular();
                }
                return outer(new Layout.Lists(perList(s, j, n, regular), new Layout.Lists(in, l.content), l.meta), s, nested, j, n, regular);
            }
        }
        return l;
    }

    /** For each list, how many ways to choose the elements of the arrays up to i. */
    private static Spans perList(Spans[] s, int i, int n, boolean regular) {
        final int[] ways = new int[n];
        int size = 1;
        for (int q = 0; q <= i; q++) {
            size *= Math.max(0, s[q].size);
        }
        if (regular) {
            return Spans.regular(n, size);
        }
        for (int list = 0; list < n; list++) {
            int w = 1;
            for (int q = 0; q <= i; q++) {
                w = Math.multiplyExact(w, s[q].length(list));
            }
            ways[list] = w;
        }
        return Spans.counts(ways);
    }

    /** The tuples of each way of choosing the elements of the arrays up to i, those that were kept if not all were. */
    private static Spans groups(Tuples t, Spans[] s, int i, int n, boolean regular, int total) {
        final Spans ways = perList(s, i, n, regular);
        if (regular) {
            return Spans.regular(ways.total(), ways.total() == 0 ? 0 : total / ways.total());
        }
        final int[] counts = new int[ways.total()];
        for (int list = 0; list < n; list++) {
            for (int e = t.lists.lo(list), end = t.lists.hi(list); e < end; e++) {
                int way = 0;
                for (int q = 0; q <= i; q++) {
                    way = way * s[q].length(list) + t.places[q][e] - s[q].lo(list);
                }
                counts[ways.lo(list) + way]++;
            }
        }
        return Spans.counts(counts);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The nearest of another list
    // ------------------------------------------------------------------------------------------------------------------

    /** How far tuples of two elements are apart. */
    interface Distance {
        Layout of(Layout pairs);
    }

    /**
     * For each element of the lists of x, the place in the list of y beside it of the nearest one, and how far it is; missing
     * where there is none, or none within {@code most}. The pairs are tried by pieces, so no more of them exist than fit a cache.
     */
    static Layout[] nearest(Layout x, Layout y, Distance distance, double most) {
        return Broadcast.together(List.of(x, y), (z, depth) -> {
            if (!(z[0] instanceof Layout.Lists) || !(z[1] instanceof Layout.Lists)) {
                if (z[0] instanceof Layout.Options || z[1] instanceof Layout.Options) {
                    return null;
                }
                throw new IllegalArgumentException("the nearest is looked for in lists");
            }
            final Layout.Lists a = ((Layout.Lists) z[0]).packed();
            final Layout.Lists b = ((Layout.Lists) z[1]).packed();
            final int[] best = new int[a.content.length];
            final double[] far = new double[a.content.length];
            Arrays.fill(best, Index.NOWHERE);
            Arrays.fill(far, Double.POSITIVE_INFINITY);
            some(new Product(new Spans[] {a.spans, b.spans}), a.length, places -> {
                final Layout d = distance.of(Layout.tuple(a.content.take(Index.of(places[0])), b.content.take(Index.of(places[1])))).now();
                if (!(d instanceof Layout.Numbers n)) {
                    throw new IllegalArgumentException("a distance is one number for each pair, not " + d.type().text());
                }
                final double[] v = n.column.doubles();
                for (int i = 0; i < v.length; i++) {
                    final int e = places[0][i];
                    if (v[i] < far[e] && v[i] <= most) {
                        far[e] = v[i];
                        best[e] = places[1][i];
                    }
                }
                return new byte[v.length];
            });
            final long[] at = new long[best.length];
            final Index parents = a.spans.parents();
            for (int i = 0; i < at.length; i++) {
                at[i] = best[i] < 0 ? -1 : best[i] - b.spans.lo(parents.at(i));
            }
            final Index found = Index.fill(best.length, i -> best[i] < 0 ? Index.NOWHERE : i);
            return new Layout[] {new Layout.Lists(a.spans, Layout.options(found, new Layout.Numbers(Column.of(at))), a.meta),
                new Layout.Lists(a.spans, Layout.options(found, new Layout.Numbers(Column.of(far))), a.meta)};
        });
    }

    /**
     * Pairs of elements of the lists of x and y taken from the nearest on, each element in one pair at most: for each element
     * of x the place of its partner, missing when there is none within {@code most}.
     */
    static Layout match(Layout x, Layout y, Distance distance, double most) {
        return Broadcast.together(List.of(x, y), (z, depth) -> {
            if (!(z[0] instanceof Layout.Lists) || !(z[1] instanceof Layout.Lists)) {
                if (z[0] instanceof Layout.Options || z[1] instanceof Layout.Options) {
                    return null;
                }
                throw new IllegalArgumentException("partners are looked for in lists");
            }
            final Layout.Lists a = ((Layout.Lists) z[0]).packed();
            final Layout.Lists b = ((Layout.Lists) z[1]).packed();
            final Tuples t = all(new Product(new Spans[] {a.spans, b.spans}), a.length);
            final Layout d = distance.of(Layout.tuple(a.content.take(Index.of(t.places[0])), b.content.take(Index.of(t.places[1])))).now();
            if (!(d instanceof Layout.Numbers n)) {
                throw new IllegalArgumentException("a distance is one number for each pair, not " + d.type().text());
            }
            final double[] far = n.column.doubles();
            final int[] order = Order.sorted(Column.of(far), t.lists, false);
            final long[] partner = new long[a.content.length];
            final boolean[] taken = new boolean[b.content.length];
            Arrays.fill(partner, -1);
            for (int i = 0; i < a.length; i++) {
                for (int k = t.lists.lo(i), end = t.lists.hi(i); k < end; k++) {
                    final int p = order[k];
                    final int e = t.places[0][p];
                    final int f = t.places[1][p];
                    if (far[p] <= most && partner[e] < 0 && !taken[f]) {
                        partner[e] = f - b.spans.lo(i);
                        taken[f] = true;
                    }
                }
            }
            final Index found = Index.fill(partner.length, i -> partner[i] < 0 ? Index.NOWHERE : i);
            return new Layout[] {new Layout.Lists(a.spans, Layout.options(found, new Layout.Numbers(Column.of(partner))), a.meta)};
        })[0];
    }
}
