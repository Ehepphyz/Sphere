package com.sphere.core.sheaf;

import java.util.Arrays;
import java.util.function.IntUnaryOperator;

/**
 * A map from the places 0..n-1 to the places of something else, or to nowhere (-1).
 *
 * <p>Selecting, reordering, repeating, masking and padding are all this one object, and composing two of them is taking one
 * at the places of the other. The maps met most often are not written out: a run of places ({@code start + step * i}, a
 * constant when the step is 0) and a mask over places left where they are take no memory for each place, or one bit.
 */
public final class Index {

    /** The place that is nowhere: a missing value. */
    public static final int NOWHERE = -1;

    public final int length;
    /** Written out: at(i) = data[from + i]. */
    final int[] data;
    final int from;
    /** A mask: at(i) = start + i where bit from + i is set, nowhere elsewhere. */
    final long[] bits;
    /** A run: at(i) = start + step * i. */
    final int start;
    final int step;
    private int missing = -1;

    private Index(int length, int[] data, int from, long[] bits, int start, int step) {
        this.length = length;
        this.data = data;
        this.from = from;
        this.bits = bits;
        this.start = start;
        this.step = step;
    }

    public static Index identity(int n) {
        return new Index(n, null, 0, null, 0, 1);
    }

    public static Index run(int start, int step, int n) {
        return new Index(n, null, 0, null, start, step);
    }

    /** Every place to the same one: a value repeated. */
    public static Index constant(int place, int n) {
        return new Index(n, null, 0, null, place, 0);
    }

    public static Index of(int... places) {
        return new Index(places.length, places, 0, null, 0, 1);
    }

    static Index of(int[] places, int from, int n) {
        return new Index(n, places, from, null, 0, 1);
    }

    /** Places left where they are, except those whose bit is 0, which go nowhere. */
    static Index masked(long[] bits, int from, int n) {
        return new Index(n, null, from, bits, 0, 1);
    }

    static Index fill(int n, IntUnaryOperator f) {
        final int[] a = new int[n];
        Par.loop(n, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                a[i] = f.applyAsInt(i);
            }
        });
        return of(a);
    }

    public int at(int i) {
        if (data != null) {
            return data[from + i];
        }
        if (bits != null) {
            final int b = from + i;
            return (bits[b >> 6] >>> b & 1) != 0 ? start + i : NOWHERE;
        }
        return start + step * i;
    }

    /** Whether it is a run: no array, no mask. */
    boolean isRun() {
        return data == null && bits == null;
    }

    boolean isMask() {
        return bits != null;
    }

    /** Whether it sends each of the places of something of length m to itself. */
    public boolean isIdentity(int m) {
        return length == m && isRun() && start == 0 && (step == 1 || length <= 1 && (length == 0 || start == 0));
    }

    /** The same map, written out. */
    Index explicit() {
        if (data != null) {
            return this;
        }
        final Index w = of(array());
        w.missing = missing;
        return w;
    }

    /** Its places in an array of its own length, which must not be written to. */
    public int[] array() {
        if (data != null && from == 0 && data.length == length) {
            return data;
        }
        final int[] a = new int[length];
        if (data != null) {
            System.arraycopy(data, from, a, 0, length);
        } else {
            Par.loop(length, (lo, hi) -> {
                if (bits == null) {
                    for (int i = lo; i < hi; i++) {
                        a[i] = start + step * i;
                    }
                } else {
                    for (int i = lo; i < hi; i++) {
                        final int b = from + i;
                        a[i] = (int) (bits[b >> 6] >>> b & 1) * (start + i + 1) - 1;
                    }
                }
            });
        }
        return a;
    }

    public Index slice(int lo, int hi) {
        if (lo == 0 && hi == length) {
            return this;
        }
        if (data != null) {
            return new Index(hi - lo, data, from + lo, null, 0, 1);
        }
        return bits != null ? new Index(hi - lo, null, from + lo, bits, start + lo, 1)
            : new Index(hi - lo, null, 0, null, start + step * lo, step);
    }

    /** This map at the places another one gives: nowhere stays nowhere. */
    public Index take(Index which) {
        if (which.isRun()) {
            if (which.step == 1) {
                return slice(which.start, which.start + which.length);
            }
            if (isRun()) {
                return run(start + step * which.start, step * which.step, which.length);
            }
        }
        if (isRun() && start == 0 && step == 1) {
            return which;
        }
        final int[] a = new int[which.length];
        Par.loop(a.length, (lo, hi) -> {
            if (data != null && which.data != null) {
                for (int i = lo; i < hi; i++) {
                    final int w = which.data[which.from + i];
                    a[i] = w < 0 ? NOWHERE : data[from + w];
                }
            } else {
                for (int i = lo; i < hi; i++) {
                    final int w = which.at(i);
                    a[i] = w < 0 ? NOWHERE : at(w);
                }
            }
        });
        return of(a);
    }

    /** How many places go nowhere. */
    public int missing() {
        if (missing < 0) {
            int m = 0;
            if (bits != null) {
                m = length - Bits.count(bits, from, length);
            } else if (data != null) {
                for (int i = from, end = from + length; i < end; i++) {
                    m += data[i] >>> 31;
                }
            } else if (length > 0 && (start < 0 || start + step * (length - 1) < 0)) {
                for (int i = 0; i < length; i++) {
                    m += at(i) >>> 31;
                }
            }
            missing = m;
        }
        return missing;
    }

    public boolean isTotal() {
        return missing() == 0;
    }

    /** The places that go somewhere. */
    public Index valid() {
        if (isTotal()) {
            return identity(length);
        }
        final int[] a = new int[length - missing()];
        for (int i = 0, k = 0; i < length; i++) {
            if (at(i) >= 0) {
                a[k++] = i;
            }
        }
        return of(a);
    }

    /** Where they go, the missing ones left out. */
    public Index present() {
        if (isTotal()) {
            return this;
        }
        final int[] a = new int[length - missing()];
        for (int i = 0, k = 0; i < length; i++) {
            final int p = at(i);
            if (p >= 0) {
                a[k++] = p;
            }
        }
        return of(a);
    }

    /** The map onto {@link #present()} that keeps what is missing where it is: 0, 1, 2... past the missing ones. */
    public Index ranks() {
        if (isTotal()) {
            return identity(length);
        }
        final int[] a = new int[length];
        int k = 0;
        for (int i = 0; i < length; i++) {
            a[i] = at(i) < 0 ? NOWHERE : k++;
        }
        final Index r = of(a);
        r.missing = missing;
        return r;
    }

    /** Whether each place goes further than the one before (a selection, not a reordering). */
    boolean isIncreasing() {
        if (isRun()) {
            return step > 0 || length < 2;
        }
        int last = Integer.MIN_VALUE;
        for (int i = 0; i < length; i++) {
            final int p = at(i);
            if (p <= last) {
                return false;
            }
            last = p;
        }
        return true;
    }

    /** Of a permutation, the one that undoes it. */
    Index inverse() {
        final int[] a = new int[length];
        for (int i = 0; i < length; i++) {
            a[at(i)] = i;
        }
        return of(a);
    }

    Index shifted(int by) {
        if (by == 0) {
            return this;
        }
        if (isRun() && isTotal()) {
            return run(start + by, step, length);
        }
        final int[] a = array().clone();
        for (int i = 0; i < a.length; i++) {
            if (a[i] >= 0) {
                a[i] += by;
            }
        }
        return of(a);
    }

    /** One map after another; the second starts where the first one ends. */
    static Index concat(Index... parts) {
        int n = 0;
        for (Index p : parts) {
            n = Math.addExact(n, p.length);
        }
        final int[] a = new int[n];
        int at = 0;
        for (Index p : parts) {
            if (p.data != null) {
                System.arraycopy(p.data, p.from, a, at, p.length);
            } else {
                for (int i = 0; i < p.length; i++) {
                    a[at + i] = p.at(i);
                }
            }
            at += p.length;
        }
        return of(a);
    }

    /** The largest place it goes to; -1 when it goes nowhere. */
    int max() {
        if (length == 0) {
            return NOWHERE;
        }
        if (isRun()) {
            return Math.max(start, start + step * (length - 1));
        }
        int m = NOWHERE;
        for (int i = 0; i < length; i++) {
            m = Math.max(m, at(i));
        }
        return m;
    }

    Column column() {
        if (isRun()) {
            return Column.steps(start, step, length);
        }
        final int[] a = array();
        final long[] v = new long[a.length];
        for (int i = 0; i < a.length; i++) {
            v[i] = a[i];
        }
        return Column.of(DType.INT64, v);
    }

    long bytes() {
        return data != null ? 4L * length : bits != null ? (length + 7) / 8 : 0;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof Index x) || x.length != length) {
            return false;
        }
        for (int i = 0; i < length; i++) {
            if (at(i) != x.at(i)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(array());
    }

    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder("Index[");
        for (int i = 0; i < Math.min(length, 12); i++) {
            sb.append(i == 0 ? "" : ", ").append(at(i));
        }
        return sb.append(length > 12 ? ", ... " + length + "]" : "]").toString();
    }
}
