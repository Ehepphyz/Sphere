package com.sphere.core.sheaf;

import java.lang.ref.SoftReference;

/**
 * Where lists lie in what holds their elements: list i is the places lo(i) to hi(i) - 1.
 *
 * <p>Several ways of writing it, one object: lists of one size (nothing written, or their starts when they are not end to
 * end), lists end to end (one array of offsets, which is the starts and, one place further, the stops), and lists anywhere,
 * overlapping or not (starts and stops). They read the same way, so no operation tells them apart, and selecting lists never
 * moves an element nor forgets that they have one size.
 */
public final class Spans {

    /** How many lists. */
    public final int count;
    /** The size of every list; -1 when they are not known to have one. */
    public final int size;
    private final int base;
    private final int[] lo;
    private final int loAt;
    private final int[] hi;
    private final int hiAt;
    private Boolean endToEnd;
    private SoftReference<Index> parents;

    private Spans(int count, int size, int base, int[] lo, int loAt, int[] hi, int hiAt) {
        this.count = count;
        this.size = size;
        this.base = base;
        this.lo = lo;
        this.loAt = loAt;
        this.hi = hi;
        this.hiAt = hiAt;
    }

    public static Spans regular(int count, int size) {
        if ((long) count * size > Integer.MAX_VALUE) {
            throw tooMany();
        }
        return new Spans(count, size, 0, null, 0, null, 0);
    }

    private static Spans regular(int count, int size, int base) {
        return new Spans(count, size, base, null, 0, null, 0);
    }

    /** Lists end to end: list i goes from offsets[i] to offsets[i + 1]. */
    public static Spans offsets(int[] offsets) {
        return offsets(offsets, 0, offsets.length - 1);
    }

    /** Lists of one size that start at these places. */
    private static Spans regular(int[] starts, int from, int count, int size) {
        return new Spans(count, size, 0, starts, from, null, 0);
    }

    static Spans offsets(int[] offsets, int from, int count) {
        final Spans s = new Spans(count, -1, 0, offsets, from, offsets, from + 1);
        s.endToEnd = Boolean.TRUE;
        return s;
    }

    public static Spans ranges(int[] starts, int[] stops) {
        return new Spans(starts.length, -1, 0, starts, 0, stops, 0);
    }

    /** Lists of these lengths, end to end. */
    public static Spans counts(int[] lengths) {
        final int[] o = new int[lengths.length + 1];
        long at = 0;
        for (int i = 0; i < lengths.length; i++) {
            at += lengths[i];
            o[i + 1] = (int) at;
        }
        if (at > Integer.MAX_VALUE) {
            throw tooMany();
        }
        return offsets(o);
    }

    static IllegalStateException tooMany() {
        return new IllegalStateException("more than 2147483647 elements at one level: work on the data by pieces (scan)");
    }

    public int lo(int i) {
        return lo == null ? base + i * size : lo[loAt + i];
    }

    public int hi(int i) {
        return size >= 0 ? lo(i) + size : hi[hiAt + i];
    }

    public int length(int i) {
        return size >= 0 ? size : hi[hiAt + i] - lo[loAt + i];
    }

    /** Whether the lists have one size by construction (a dimension of an array, not a coincidence). */
    public boolean isRegular() {
        return size >= 0;
    }

    /** Whether each list starts where the one before ends. */
    boolean isEndToEnd() {
        if (lo == null) {
            return true;
        }
        if (endToEnd == null) {
            boolean e = true;
            for (int i = 1; i < count && e; i++) {
                e = lo(i) == hi(i - 1);
            }
            endToEnd = e;
        }
        return endToEnd;
    }

    int[] lengths() {
        final int[] n = new int[count];
        Par.loop(count, (a, b) -> {
            for (int i = a; i < b; i++) {
                n[i] = length(i);
            }
        });
        return n;
    }

    /** The number of elements, those of overlapping lists counted for each. */
    public int total() {
        if (count == 0) {
            return 0;
        }
        if (size < 0 && isEndToEnd()) {
            return hi(count - 1) - lo(0);
        }
        long n = size >= 0 ? (long) count * size : 0;
        for (int i = 0; i < count && size < 0; i++) {
            n += length(i);
        }
        if (n > Integer.MAX_VALUE) {
            throw tooMany();
        }
        return (int) n;
    }

    /** The longest list; 0 when there is none. */
    int longest() {
        if (size >= 0) {
            return count == 0 ? 0 : size;
        }
        int m = 0;
        for (int i = 0; i < count; i++) {
            m = Math.max(m, length(i));
        }
        return m;
    }

    int shortest() {
        if (size >= 0) {
            return count == 0 ? 0 : size;
        }
        int m = count == 0 ? 0 : Integer.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            m = Math.min(m, length(i));
        }
        return m;
    }

    /** The places of the elements, list after list. */
    public Index elements() {
        if (isEndToEnd()) {
            return Index.run(count == 0 ? 0 : lo(0), 1, total());
        }
        final int[] a = new int[total()];
        for (int i = 0, k = 0; i < count; i++) {
            for (int e = lo(i), end = hi(i); e < end; e++) {
                a[k++] = e;
            }
        }
        return Index.of(a);
    }

    /** The same lists end to end from 0, over their {@link #elements()}. */
    public Spans packed() {
        if (isEndToEnd() && (count == 0 || lo(0) == 0)) {
            return this;
        }
        return size >= 0 ? regular(count, size) : counts(lengths());
    }

    /** The list of each element, in the order of {@link #elements()}. */
    public Index parents() {
        final Index known = parents == null ? null : parents.get();
        if (known != null) {
            return known;
        }
        final int[] a = new int[total()];
        final Spans p = packed();
        Par.loop(count, 1 << 12, (from, to) -> {
            for (int i = from; i < to; i++) {
                for (int e = p.lo(i), end = p.hi(i); e < end; e++) {
                    a[e] = i;
                }
            }
        });
        final Index r = Index.of(a);
        parents = new SoftReference<>(r);
        return r;
    }

    /** The place of each element in its list, in the order of {@link #elements()}. */
    public Index locals() {
        final int[] a = new int[total()];
        final Spans p = packed();
        Par.loop(count, 1 << 12, (from, to) -> {
            for (int i = from; i < to; i++) {
                final int s = p.lo(i);
                for (int e = s, end = p.hi(i); e < end; e++) {
                    a[e] = e - s;
                }
            }
        });
        return Index.of(a);
    }

    public Spans slice(int from, int to) {
        if (from == 0 && to == count) {
            return this;
        }
        if (lo == null) {
            return regular(to - from, size, base + from * size);
        }
        final Spans s = new Spans(to - from, size, 0, lo, loAt + from, hi, hiAt + from);
        s.endToEnd = Boolean.TRUE.equals(endToEnd) ? Boolean.TRUE : null;
        return s;
    }

    /** The lists at these places: the elements stay where they are. */
    public Spans take(Index which) {
        if (which.isRun() && which.step == 1) {
            return slice(which.start, which.start + which.length);
        }
        final int n = which.length;
        final int[] a = new int[n];
        if (size >= 0) {
            Par.loop(n, (from, to) -> {
                for (int i = from; i < to; i++) {
                    a[i] = lo(which.at(i));
                }
            });
            return regular(a, 0, n, size);
        }
        final int[] b = new int[n];
        Par.loop(n, (from, to) -> {
            for (int i = from; i < to; i++) {
                final int w = which.at(i);
                a[i] = lo(w);
                b[i] = hi(w);
            }
        });
        return ranges(a, b);
    }

    /** Whether two sets of lists have the same lengths, one by one. */
    public boolean matches(Spans o) {
        return mismatch(o) < 0;
    }

    /** The first list whose length is not the other's; -1 when all agree. */
    int mismatch(Spans o) {
        if (o == this || (lo != null && lo == o.lo && loAt == o.loAt && hi == o.hi && hiAt == o.hiAt && count == o.count)
            || (size >= 0 && size == o.size && count == o.count)) {
            return -1;
        }
        for (int i = 0; i < Math.min(count, o.count); i++) {
            if (length(i) != o.length(i)) {
                return i;
            }
        }
        return count == o.count ? -1 : Math.min(count, o.count);
    }

    /** The same lists, one size by construction; an error naming the first that differs when they have not. */
    Spans toRegular() {
        if (size >= 0) {
            return this;
        }
        final int n = count == 0 ? 0 : length(0);
        for (int i = 1; i < count; i++) {
            if (length(i) != n) {
                throw new IllegalArgumentException("the lists have not one size: " + n + " for the first, " + length(i)
                    + " for list " + i);
            }
        }
        return isEndToEnd() ? regular(count, n, count == 0 ? 0 : lo(0)) : regular(lo, loAt, count, n);
    }

    /** The same lists, their size forgotten. */
    Spans toRagged() {
        if (size < 0) {
            return this;
        }
        if (lo == null) {
            return offsets(fillOffsets());
        }
        final int[] a = new int[count];
        final int[] b = new int[count];
        for (int i = 0; i < count; i++) {
            a[i] = lo(i);
            b[i] = hi(i);
        }
        return ranges(a, b);
    }

    /** Of lists of one size end to end. */
    private int[] fillOffsets() {
        final int[] o = new int[count + 1];
        for (int i = 0; i <= count; i++) {
            o[i] = base + i * size;
        }
        return o;
    }

    /** Offsets from 0 of the packed lists. */
    int[] packedOffsets() {
        if (count == 0) {
            // wherever none of them begin
            return new int[1];
        }
        final Spans p = packed();
        if (p.size >= 0) {
            return p.fillOffsets();
        }
        if (p.lo == p.hi && p.hiAt == p.loAt + 1) {
            return p.loAt == 0 && p.lo.length == count + 1 ? p.lo : java.util.Arrays.copyOfRange(p.lo, p.loAt, p.loAt + count + 1);
        }
        // starts and stops that happen to be end to end
        final int[] o = new int[count + 1];
        for (int i = 0; i < count; i++) {
            o[i + 1] = p.hi(i);
        }
        return o;
    }

    /** The lists of lists that gather these ones: group g holds the elements of all the lists of outer list g. */
    Spans under(Spans outer) {
        if (lo == null && outer.lo == null && outer.base == 0 && base == 0) {
            return regular(outer.count, size * outer.size);
        }
        final int[] a = new int[outer.count];
        final int[] b = new int[outer.count];
        for (int g = 0; g < outer.count; g++) {
            final int s = outer.lo(g);
            final int e = outer.hi(g);
            a[g] = s < e ? lo(s) : 0;
            b[g] = s < e ? hi(e - 1) : 0;
        }
        return ranges(a, b);
    }

    long bytes() {
        return lo == null ? 0 : lo == hi ? 4L * (count + 1) : hi == null ? 4L * count : 8L * count;
    }

    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder(size >= 0 ? "Spans(" + count + " of " + size + ")[" : "Spans[");
        for (int i = 0; i < Math.min(count, 8); i++) {
            sb.append(i == 0 ? "" : ", ").append(lo(i)).append(':').append(hi(i));
        }
        return sb.append(count > 8 ? ", ... " + count + "]" : "]").toString();
    }
}
