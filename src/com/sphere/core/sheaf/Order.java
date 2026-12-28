package com.sphere.core.sheaf;

import java.util.Arrays;

/**
 * Putting groups in order. Whatever the numbers are, they are given keys, longs whose order is theirs, and the keys are
 * sorted with their places: short groups by insertion, longer ones by merging, long ones digit by digit. Two that are equal
 * keep the order they had; NaN comes last whichever way, and what is missing after it.
 */
final class Order {

    private static final int SMALL = 24;
    private static final int RADIX = 1 << 12;
    private static final int SHARED = 1 << 16;

    private Order() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Keys
    // ------------------------------------------------------------------------------------------------------------------

    private static final long LAST = Long.MAX_VALUE;

    /** Longs in the order of the numbers, or in the opposite one. */
    private static long[] keys(Column x, boolean down) {
        final long flip = down ? -1 : 0;
        if (x.type.isDiscrete()) {
            final long[] v = x.type.bytes() == 8 ? x.longs() : x.cast(DType.INT64).longs();
            final long sign = x.type.kind == DType.Kind.UINT64 ? Long.MIN_VALUE : 0;
            final boolean time = x.type.isTime();
            final long[] k = new long[v.length];
            Par.loop(k.length, (a, b) -> {
                for (int i = a; i < b; i++) {
                    k[i] = time && v[i] == Numerals.NAT ? LAST : v[i] ^ sign ^ flip;
                }
            });
            return k;
        }
        final double[] v = x.doubles();
        final long[] k = new long[v.length];
        Par.loop(k.length, (a, b) -> {
            for (int i = a; i < b; i++) {
                final double d = v[i];
                final long bits = Double.doubleToRawLongBits(d + 0.0);
                k[i] = d != d ? LAST : (bits ^ (bits >> 63) >>> 1) ^ flip;
            }
        });
        return k;
    }

    /** The entries of each group in order: entry e of the answer is where the e-th comes from. */
    static int[] sorted(Column x, Spans groups, boolean down) {
        final int[] place = new int[x.length];
        for (int i = 0; i < place.length; i++) {
            place[i] = i;
        }
        if (x.type.isComplex()) {
            // by the imaginary parts, then by the real ones, which keeps the order of the first where they are equal
            sort(keys(Calc.part(Op.IMAG, x), down), place, groups);
            final long[] re = keys(Calc.part(Op.REAL, x), down);
            final long[] k = new long[re.length];
            for (int i = 0; i < k.length; i++) {
                k[i] = re[place[i]];
            }
            sort(k, place, groups);
            return place;
        }
        sort(keys(x, down), place, groups);
        return place;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Sorting keys with their places
    // ------------------------------------------------------------------------------------------------------------------

    private static void sort(long[] key, int[] place, Spans groups) {
        final int longest = groups.longest();
        if (longest < 2) {
            return;
        }
        final long[] k2 = longest > SMALL ? new long[key.length] : null;
        final int[] p2 = longest > SMALL ? new int[key.length] : null;
        if (longest > SHARED && Par.threads() > 1) {
            for (int g = 0; g < groups.count; g++) {
                shared(key, place, groups.lo(g), groups.hi(g), k2, p2);
            }
            return;
        }
        final int mean = Math.max(1, key.length / Math.max(1, groups.count));
        Par.loop(groups.count, Math.max(1, Par.GRAIN / (4 * mean)), (a, b) -> {
            for (int g = a; g < b; g++) {
                sort(key, place, groups.lo(g), groups.hi(g), k2, p2);
            }
        });
    }

    /** A long group: pieces sorted at the same time, then merged two by two. */
    private static void shared(long[] key, int[] place, int lo, int hi, long[] k2, int[] p2) {
        final int n = hi - lo;
        if (n <= SHARED) {
            sort(key, place, lo, hi, k2, p2);
            return;
        }
        int pieces = Math.min(16, Integer.highestOneBit(Par.threads() * 2 - 1));
        final int size = Math.ceilDiv(n, pieces);
        Par.loop(pieces, 1, (a, b) -> {
            for (int p = a; p < b; p++) {
                sort(key, place, lo + Math.min(n, p * size), lo + Math.min(n, (p + 1) * size), k2, p2);
            }
        });
        long[] fromK = key;
        int[] fromP = place;
        long[] toK = k2;
        int[] toP = p2;
        for (int width = size; width < n; width *= 2) {
            final int w = width;
            final long[] ak = fromK;
            final int[] ap = fromP;
            final long[] bk = toK;
            final int[] bp = toP;
            Par.loop(Math.ceilDiv(n, 2 * w), 1, (a, b) -> {
                for (int p = a; p < b; p++) {
                    final int s = lo + p * 2 * w;
                    merge(ak, ap, s, Math.min(hi, s + w), Math.min(hi, s + 2 * w), bk, bp);
                }
            });
            fromK = bk;
            fromP = bp;
            toK = ak;
            toP = ap;
        }
        if (fromK != key) {
            System.arraycopy(fromK, lo, key, lo, n);
            System.arraycopy(fromP, lo, place, lo, n);
        }
    }

    private static void sort(long[] key, int[] place, int lo, int hi, long[] k2, int[] p2) {
        final int n = hi - lo;
        if (n <= SMALL) {
            insertion(key, place, lo, hi);
        } else if (n < RADIX) {
            long[] fromK = key;
            int[] fromP = place;
            long[] toK = k2;
            int[] toP = p2;
            for (int s = lo; s < hi; s += SMALL) {
                insertion(key, place, s, Math.min(hi, s + SMALL));
            }
            for (int w = SMALL; w < n; w *= 2) {
                for (int s = lo; s < hi; s += 2 * w) {
                    merge(fromK, fromP, s, Math.min(hi, s + w), Math.min(hi, s + 2 * w), toK, toP);
                }
                final long[] k = fromK;
                fromK = toK;
                toK = k;
                final int[] p = fromP;
                fromP = toP;
                toP = p;
            }
            if (fromK != key) {
                System.arraycopy(fromK, lo, key, lo, n);
                System.arraycopy(fromP, lo, place, lo, n);
            }
        } else {
            digits(key, place, lo, hi, k2, p2);
        }
    }

    private static void insertion(long[] key, int[] place, int lo, int hi) {
        for (int i = lo + 1; i < hi; i++) {
            final long k = key[i];
            final int p = place[i];
            int j = i - 1;
            while (j >= lo && key[j] > k) {
                key[j + 1] = key[j];
                place[j + 1] = place[j];
                j--;
            }
            key[j + 1] = k;
            place[j + 1] = p;
        }
    }

    private static void merge(long[] fk, int[] fp, int lo, int mid, int hi, long[] tk, int[] tp) {
        int i = lo;
        int j = mid;
        for (int o = lo; o < hi; o++) {
            if (j >= hi || i < mid && fk[i] <= fk[j]) {
                tk[o] = fk[i];
                tp[o] = fp[i++];
            } else {
                tk[o] = fk[j];
                tp[o] = fp[j++];
            }
        }
    }

    /** Eleven bits at a time from the lowest; a digit all the keys share is passed over. */
    private static void digits(long[] key, int[] place, int lo, int hi, long[] k2, int[] p2) {
        final int bits = 11;
        final int size = 1 << bits;
        final int[][] count = new int[6][size];
        for (int i = lo; i < hi; i++) {
            final long k = key[i] ^ Long.MIN_VALUE;
            for (int d = 0; d < 6; d++) {
                count[d][(int) (k >>> d * bits) & size - 1]++;
            }
        }
        long[] fromK = key;
        int[] fromP = place;
        long[] toK = k2;
        int[] toP = p2;
        for (int d = 0; d < 6; d++) {
            final int[] c = count[d];
            final int shift = d * bits;
            if (c[(int) ((fromK[lo] ^ Long.MIN_VALUE) >>> shift) & size - 1] == hi - lo) {
                continue;
            }
            int at = lo;
            for (int i = 0; i < size; i++) {
                final int n = c[i];
                c[i] = at;
                at += n;
            }
            for (int i = lo; i < hi; i++) {
                final long k = fromK[i];
                final int o = c[(int) ((k ^ Long.MIN_VALUE) >>> shift) & size - 1]++;
                toK[o] = k;
                toP[o] = fromP[i];
            }
            final long[] k = fromK;
            fromK = toK;
            toK = k;
            final int[] p = fromP;
            fromP = toP;
            toP = p;
        }
        if (fromK != key) {
            System.arraycopy(fromK, lo, key, lo, hi - lo);
            System.arraycopy(fromP, lo, place, lo, hi - lo);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------------------------------------------------------

    /** As bytes, which is the order of the characters. */
    static int compare(byte[] a, int aLo, int aHi, byte[] b, int bLo, int bHi) {
        return Arrays.compareUnsigned(a, aLo, aHi, b, bLo, bHi);
    }

    /** By the first eight bytes, which settle most of it, then by all of them where those are equal. */
    static int[] sorted(Layout.Text t, Index order, Spans groups, boolean down) {
        final byte[] data = t.data();
        final int n = order.length;
        final long[] key = new long[n];
        final int[] place = new int[n];
        Par.loop(n, (a, b) -> {
            for (int i = a; i < b; i++) {
                final int s = order.at(i);
                final int lo = t.spans.lo(s);
                final int hi = t.spans.hi(s);
                long k = 0;
                for (int c = 0; c < 8; c++) {
                    k = k << 8 | (lo + c < hi ? data[lo + c] & 0xFF : 0);
                }
                key[i] = k ^ Long.MIN_VALUE ^ (down ? -1 : 0);
                place[i] = i;
            }
        });
        sort(key, place, groups);
        for (int g = 0; g < groups.count; g++) {
            final int end = groups.hi(g);
            for (int i = groups.lo(g); i < end;) {
                int j = i + 1;
                boolean same = true;
                final int first = t.spans.length(order.at(place[i]));
                while (j < end && key[j] == key[i]) {
                    same &= t.spans.length(order.at(place[j])) == first;
                    j++;
                }
                if (j - i > 1 && (!same || first > 8)) {
                    final Integer[] run = new Integer[j - i];
                    for (int k = 0; k < run.length; k++) {
                        run[k] = place[i + k];
                    }
                    Arrays.sort(run, (p, q) -> {
                        final int x = order.at(p);
                        final int y = order.at(q);
                        final int c = compare(data, t.spans.lo(x), t.spans.hi(x), data, t.spans.lo(y), t.spans.hi(y));
                        return down ? -c : c;
                    });
                    for (int k = 0; k < run.length; k++) {
                        place[i + k] = run[k];
                    }
                }
                i = j;
            }
        }
        return place;
    }

    /** The first entry of each group that is the last (or the first) in the order of text; nowhere for an empty group. */
    static Index extreme(Layout.Text t, Fibers f, boolean largest) {
        final byte[] data = t.data();
        return Index.fill(f.count(), g -> {
            int best = -1;
            for (int e = f.spans.lo(g), end = f.spans.hi(g); e < end; e++) {
                if (best < 0) {
                    best = e;
                    continue;
                }
                final int x = f.order.at(e);
                final int y = f.order.at(best);
                final int c = compare(data, t.spans.lo(x), t.spans.hi(x), data, t.spans.lo(y), t.spans.hi(y));
                if (largest ? c > 0 : c < 0) {
                    best = e;
                }
            }
            return best;
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Arrays
    // ------------------------------------------------------------------------------------------------------------------

    /** Sorted along an axis, each list keeping its length; or, with {@code places}, where along the axis each comes from. */
    static Layout sort(Layout x, int axis, boolean down, boolean places) {
        return Axis.keep(x, axis, l -> {
            final Layout.Lists p = l.packed();
            return new Layout.Lists(p.spans, go(p.content, Fibers.of(p.spans), down, places), p.meta);
        });
    }

    /** The elements of x, those of each group in order at the places the group has. */
    private static Layout go(Layout x, Fibers f, boolean down, boolean places) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Numbers n -> put(y, f, sorted(f.gather(n.column), f.spans, down), places);
            case Layout.Text t -> put(y, f, sorted(t, f.order, f.spans, down), places);
            case Layout.Coded c -> {
                // the order of the values of the dictionary is found once
                final int[] rank = Index.of(ranked(c.dictionary, down)).inverse().array();
                final long[] k = new long[f.order.length];
                for (int e = 0; e < k.length; e++) {
                    k[e] = rank[c.codes.at(f.order.at(e))];
                }
                yield put(y, f, sorted(Column.of(k), f.spans, false), places);
            }
            case Layout.Lists l -> {
                final Layout.Lists p = l.packed();
                yield new Layout.Lists(p.spans, go(p.content, f.across(p.spans).fibers(), down, places), p.meta);
            }
            case Layout.Options o -> options(o, f, down, places);
            case Layout.Variants v -> {
                final Layout one = Merge.simplify(v);
                if (one instanceof Layout.Variants) {
                    throw new IllegalArgumentException("elements of different types have no order: " + y.type().text());
                }
                yield go(one, f, down, places);
            }
            case Layout.Fields r -> throw new IllegalArgumentException("records are put in the order of something: "
                + "sort_by(x, x." + (r.contents.isEmpty() ? "field" : r.name(0)) + ")");
            default -> places ? new Layout.Numbers(Column.of(new long[0])) : y;
        };
    }

    private static int[] ranked(Layout dictionary, boolean down) {
        final Layout d = dictionary.now();
        final Fibers one = Fibers.of(Spans.regular(1, d.length));
        return switch (d) {
            case Layout.Numbers n -> sorted(n.column, one.spans, down);
            case Layout.Text t -> sorted(t, one.order, one.spans, down);
            default -> throw new IllegalArgumentException("categories of type " + d.type().text() + " have no order");
        };
    }

    private static Layout put(Layout x, Fibers f, int[] from, boolean places) {
        if (places) {
            final long[] to = new long[x.length];
            for (int g = 0; g < f.count(); g++) {
                final int lo = f.spans.lo(g);
                for (int e = lo, end = f.spans.hi(g); e < end; e++) {
                    to[f.order.at(e)] = f.along(from[e], from[e] - lo);
                }
            }
            return new Layout.Numbers(Column.of(DType.INT64, to));
        }
        if (f.order.isIdentity(x.length)) {
            return x.take(Index.of(from));
        }
        final int[] to = new int[x.length];
        for (int e = 0; e < from.length; e++) {
            to[f.order.at(e)] = f.order.at(from[e]);
        }
        return x.take(Index.of(to));
    }

    /** What is missing goes to the end of its group. */
    private static Layout options(Layout.Options o, Fibers f, boolean down, boolean places) {
        final Layout present = o.present();
        final Index ranks = o.index.ranks();
        final Fibers in = f.through(ranks);
        final Layout s = go(present, in, down, places);
        final int[] to = new int[o.length];
        Arrays.fill(to, Index.NOWHERE);
        final boolean numbers = places && s instanceof Layout.Numbers;
        final long[] p = numbers ? new long[o.length] : null;
        for (int g = 0; g < f.count(); g++) {
            final int lo = f.spans.lo(g);
            final int from = in.spans.lo(g);
            final int n = in.spans.length(g);
            int missing = 0;
            for (int e = lo, end = f.spans.hi(g); e < end; e++) {
                final int k = e - lo;
                final int at = f.order.at(e);
                if (k < n) {
                    to[at] = in.order.at(from + k);
                    if (numbers) {
                        p[at] = ((Layout.Numbers) s).column.whole(to[at]);
                    }
                }
                if (numbers && ranks.at(at) < 0) {
                    p[f.order.at(lo + n + missing++)] = f.along(e, k);
                }
            }
        }
        return numbers ? new Layout.Numbers(Column.of(DType.INT64, p)) : Layout.options(Index.of(to), s, o.meta);
    }

    /** One order for the whole of a sequence, whatever its elements: numbers, text, or nothing at all, which comes last. */
    static Index order(Layout x, boolean down) {
        return ((Layout.Numbers) sort(x, 0, down, true)).column.index();
    }

    /**
     * The k largest elements (or smallest) of each list of the innermost axis or another, largest first, as a record of
     * values and of where they were; a list with fewer gives them all. The lists of the answer have one size when those of x do.
     */
    static Layout.Fields top(Layout x, int k, int axis, boolean largest) {
        if (k < 0) {
            throw new IllegalArgumentException("the " + k + " largest elements: a number is not negative");
        }
        final Layout values = first(sort(x, axis, largest, false), k, axis);
        final Layout places = first(sort(x, axis, largest, true), k, axis);
        final Layout where = hide(places, values);
        return new Layout.Fields(java.util.List.of("values", "indices"), java.util.List.of(values, where), values.length, Meta.named("TopK"));
    }

    private static Layout first(Layout x, int k, int axis) {
        return Axis.keep(x, axis, l -> {
            final Layout.Lists p = l.packed();
            if (p.spans.isRegular()) {
                final int size = Math.min(k, p.spans.size);
                final Spans s = Spans.regular(p.length, size);
                return new Layout.Lists(s, p.content.take(Index.fill(s.total(), i -> size == 0 ? 0 : i / size * p.spans.size + i % size)), p.meta);
            }
            final int[] a = new int[p.length];
            final int[] b = new int[p.length];
            for (int i = 0; i < a.length; i++) {
                a[i] = p.spans.lo(i);
                b[i] = Math.min(p.spans.hi(i), a[i] + k);
            }
            return new Layout.Lists(Spans.ranges(a, b), p.content, p.meta);
        });
    }

    /** The places of missing values are missing too. */
    private static Layout hide(Layout places, Layout values) {
        final Layout v = values.now();
        final Layout p = places.now();
        if (v instanceof Layout.Options o && !(p instanceof Layout.Options)) {
            final long[] some = Bits.of(o.length);
            for (int i = 0; i < o.length; i++) {
                if (o.index.at(i) >= 0) {
                    Bits.set(some, i);
                }
            }
            return Layout.options(Index.masked(some, 0, o.length), p);
        }
        if (v instanceof Layout.Lists a && p instanceof Layout.Lists b) {
            final Layout.Lists x = a.packed();
            final Layout.Lists y = b.packed();
            return new Layout.Lists(y.spans, hide(y.content, x.content), y.meta);
        }
        return p;
    }
}
