package com.sphere.core.sheaf;

/**
 * The places of something put into groups, in an order: what is added up together, sorted together, counted together.
 *
 * <p>Every operation along an axis is one on groups. Along the innermost axis they are the lists themselves; along an outer
 * one, the elements that have the same place in the lists of one group, which {@link #across} finds. Below the axis the
 * operation knows nothing of lists any more: only groups remain, and one loop does it.
 */
final class Fibers {

    /** Group g is the entries lo(g) to hi(g) - 1 of the order, end to end from 0. */
    final Spans spans;
    /** The place of each entry. */
    final Index order;
    /** The place each entry had along the axis when that is not its place in its group (some were missing); null when it is. */
    final int[] along;
    /** Whether no group can be empty, by the way they were made: what is asked of one always has an answer. */
    final boolean sure;

    Fibers(Spans spans, Index order, int[] along, boolean sure) {
        this.spans = spans;
        this.order = order;
        this.along = along;
        this.sure = sure;
    }

    /** Each list a group. */
    static Fibers of(Spans lists) {
        return new Fibers(lists.packed(), lists.elements(), null, lists.size > 0);
    }

    int count() {
        return spans.count;
    }

    /** The place along the axis of entry e, the k-th of its group. */
    int along(int e, int k) {
        return along == null ? k : along[e];
    }

    /** The same groups without the places a map sends nowhere, the others where it sends them. */
    Fibers through(Index map) {
        if (map.isTotal()) {
            return new Fibers(spans, map.take(order), along, false);
        }
        final Index to = map.take(order);
        final int[] o = new int[spans.count + 1];
        final int[] places = new int[to.length - to.missing()];
        final int[] a = new int[places.length];
        int k = 0;
        for (int g = 0; g < spans.count; g++) {
            final int s = spans.lo(g);
            for (int e = s, end = spans.hi(g); e < end; e++) {
                final int p = to.at(e);
                if (p >= 0) {
                    a[k] = along(e, e - s);
                    places[k++] = p;
                }
            }
            o[g + 1] = k;
        }
        return new Fibers(Spans.offsets(o), Index.of(places), a, false);
    }

    /** The elements of all the lists of a group together: one level of lists forgotten. */
    Fibers into(Spans lists) {
        final boolean full = sure && lists.size > 0;
        if (order.isRun() && order.step == 1 && lists.isEndToEnd() && along == null) {
            final Spans mine = lists.slice(order.start, order.start + order.length);
            return new Fibers(mine.under(spans).packed(), mine.elements(), null, full);
        }
        final int[] o = new int[spans.count + 1];
        long total = 0;
        for (int g = 0; g < spans.count; g++) {
            for (int e = spans.lo(g), end = spans.hi(g); e < end; e++) {
                total += lists.length(order.at(e));
            }
            if (total > Integer.MAX_VALUE) {
                throw Spans.tooMany();
            }
            o[g + 1] = (int) total;
        }
        final int[] places = new int[(int) total];
        for (int e = 0, k = 0; e < order.length; e++) {
            final int j = order.at(e);
            for (int p = lists.lo(j), end = lists.hi(j); p < end; p++) {
                places[k++] = p;
            }
        }
        return new Fibers(Spans.offsets(o), Index.of(places), null, full);
    }

    /** What the lists of the groups make together, and the groups of their elements. */
    record Across(Spans lists, Fibers fibers) {
    }

    /**
     * The groups of the elements of grouped lists: the first elements of a group's lists together, then the second ones... A
     * group gives as many groups as its longest list has elements, and those are the lists of the answer.
     */
    Across across(Spans lists) {
        final int groups = spans.count;
        final int[] width = new int[groups];
        long total = 0;
        for (int g = 0; g < groups; g++) {
            int w = 0;
            for (int e = spans.lo(g), end = spans.hi(g); e < end; e++) {
                final int n = lists.length(order.at(e));
                w = Math.max(w, n);
                total += n;
            }
            width[g] = w;
        }
        if (total > Integer.MAX_VALUE) {
            throw Spans.tooMany();
        }
        final Spans out = lists.isRegular() ? Spans.regular(groups, lists.size) : Spans.counts(width);
        final int[] o = new int[out.total() + 1];
        for (int g = 0; g < groups; g++) {
            final int b = out.lo(g) + 1;
            for (int e = spans.lo(g), end = spans.hi(g); e < end; e++) {
                for (int m = 0, n = lists.length(order.at(e)); m < n; m++) {
                    o[b + m]++;
                }
            }
        }
        for (int i = 1; i < o.length; i++) {
            o[i] += o[i - 1];
        }
        final int[] next = java.util.Arrays.copyOf(o, o.length - 1);
        final int[] places = new int[(int) total];
        final int[] a = new int[(int) total];
        for (int g = 0; g < groups; g++) {
            final int b = out.lo(g);
            final int s = spans.lo(g);
            for (int e = s, end = spans.hi(g); e < end; e++) {
                final int j = order.at(e);
                final int from = lists.lo(j);
                final int at = along(e, e - s);
                for (int m = 0, n = lists.length(j); m < n; m++) {
                    final int k = next[b + m]++;
                    places[k] = from + m;
                    a[k] = at;
                }
            }
        }
        return new Across(out, new Fibers(Spans.offsets(o), Index.of(places), a, sure || !lists.isRegular()));
    }

    /** The numbers of a column in the order of the groups, one after another. */
    Column gather(Column x) {
        return x.take(order);
    }
}
