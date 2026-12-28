package com.sphere.core.sheaf;

import java.math.BigInteger;
import java.util.List;
import java.util.TreeMap;

/**
 * One number from the numbers of each group, the groups lying end to end over a column that is read as it is computed.
 * Many short groups are shared between the processors, a long one is cut between them; both give the same bits.
 */
final class Reduce {

    /** A group longer than this is itself cut into pieces. */
    private static final int LONG = 1 << 17;

    private Reduce() {
    }

    /** What the kernels do with groups [from, to) read by one thread. */
    private interface Groups {
        void run(Feed.Reader r, int from, int to);
    }

    private static void overGroups(Feed feed, Spans groups, Groups body) {
        final int total = groups.total();
        final int mean = Math.max(1, total / Math.max(1, groups.count));
        Par.loop(groups.count, Math.max(1, Par.GRAIN / mean), (a, b) -> body.run(feed.reader(), a, b));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Sums
    // ------------------------------------------------------------------------------------------------------------------

    /** The sum of each group, rounded once; an integer sum that does not fit 64 bits is an error, not another number. */
    static Column sum(Column x, Spans groups) {
        final DType t = x.type.summed();
        if (t.kind == DType.Kind.DATETIME) {
            throw new IllegalArgumentException("dates do not add up: subtract one to get durations");
        }
        if (t.isComplex()) {
            return Calc.complex(sum(Calc.part(Op.REAL, x), groups), sum(Calc.part(Op.IMAG, x), groups));
        }
        final Column out = t.isDiscrete() ? sumLongs(x, groups, t) : sumDoubles(x, groups, t);
        if (x.trace != null) {
            out.trace = new Column.Trace(List.of(x), g -> new Column[] {g.take(groups.parents())});
        }
        return out;
    }

    private static Column sumDoubles(Column x, Spans groups, DType t) {
        final Feed feed = Feed.of(x);
        final double[] out = new double[groups.count];
        final boolean odd = t.kind != DType.Kind.FLOAT64;
        final int longest = groups.longest();
        if (longest > LONG) {
            for (int g = 0; g < out.length; g++) {
                out[g] = sumLong(feed, groups.lo(g), groups.hi(g), odd);
            }
        } else {
            overGroups(feed, groups, (r, a, b) -> {
                final Exact.Running run = new Exact.Running();
                final Exact slow = new Exact();
                final int end = groups.hi(b - 1);
                for (int g = a; g < b; g++) {
                    int from = groups.lo(g);
                    int n = groups.length(g);
                    if (n == 0) {
                        continue;
                    }
                    int m = r.seek(from, n, end);
                    final double[] d = r.d;
                    if (n < 3 && m == n) {
                        out[g] = n == 1 ? 0.0 + d[r.at] : d[r.at] + d[r.at + 1];
                        continue;
                    }
                    run.clear();
                    while (true) {
                        run.add(r.d, r.at, m);
                        n -= m;
                        from += m;
                        if (n == 0) {
                            break;
                        }
                        m = r.seek(from, n, end);
                    }
                    double v = run.value(odd);
                    if (v != v) {
                        v = slowly(r, slow.clear(), groups.lo(g), groups.hi(g), odd);
                    }
                    out[g] = v;
                }
            });
        }
        if (!odd) {
            return Column.of(t, out);
        }
        for (int g = 0; g < out.length; g++) {
            out[g] = Exact.narrow(out[g], t.kind);
        }
        return Column.of(DType.FLOAT64, out).cast(t).force();
    }

    private static double slowly(Feed.Reader r, Exact x, int from, int to, boolean odd) {
        for (int e = from; e < to;) {
            final int m = r.seek(e, to - e, to);
            x.add(r.d, r.at, m);
            e += m;
        }
        return x.value(odd);
    }

    private static double sumLong(Feed feed, int from, int to, boolean odd) {
        final Exact.Running all = new Exact.Running();
        Par.loop(to - from, (a, b) -> {
            final Feed.Reader r = feed.reader();
            final Exact.Running run = new Exact.Running();
            for (int e = from + a; e < from + b;) {
                final int m = r.seek(e, from + b - e, from + b);
                run.add(r.d, r.at, m);
                e += m;
            }
            synchronized (all) {
                all.add(run);
            }
        });
        final double v = all.value(odd);
        return v == v ? v : slowly(feed.reader(), new Exact(), from, to, odd);
    }

    private static Column sumLongs(Column x, Spans groups, DType t) {
        final Feed feed = Feed.of(x);
        final long[] out = new long[groups.count];
        final boolean wide = x.type.bytes() == 8;
        final boolean time = x.type.isTime();
        overGroups(feed, groups, (r, a, b) -> {
            final int end = groups.hi(b - 1);
            for (int g = a; g < b; g++) {
                long low = 0;
                long high = 0;
                boolean none = false;
                for (int e = groups.lo(g), to = groups.hi(g); e < to;) {
                    final int m = r.seek(e, to - e, end);
                    final long[] v = r.l;
                    if (wide) {
                        for (int i = r.at, stop = i + m; i < stop; i++) {
                            low += v[i] & 0xFFFFFFFFL;
                            high += t.isUnsigned() ? v[i] >>> 32 : v[i] >> 32;
                            none |= time && v[i] == Numerals.NAT;
                        }
                    } else {
                        for (int i = r.at, stop = i + m; i < stop; i++) {
                            low += v[i];
                        }
                    }
                    e += m;
                }
                if (wide) {
                    high += low >>> 32;
                    if (!none && (t.isUnsigned() ? high >>> 32 != 0 : high != (int) high)) {
                        throw overflow("sum", g, t);
                    }
                    out[g] = none ? Numerals.NAT : high << 32 | low & 0xFFFFFFFFL;
                } else {
                    out[g] = low;
                }
            }
        });
        return Column.of(t, out);
    }

    private static ArithmeticException overflow(String what, int g, DType t) {
        return new ArithmeticException("the " + what + " of group " + g + " does not fit " + t.name()
            + ": values_astype(array, \"float64\") makes the numbers real first");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Products
    // ------------------------------------------------------------------------------------------------------------------

    static Column product(Column x, Spans groups) {
        final DType t = x.type.summed();
        if (t.isTime()) {
            throw new IllegalArgumentException("dates and durations have no product");
        }
        if (t.isComplex()) {
            return productComplex(x, groups);
        }
        final Column out = t.isDiscrete() ? productLongs(x, groups, t) : productDoubles(x, groups).cast(t);
        if (x.trace != null) {
            out.trace = new Column.Trace(List.of(x), g -> new Column[] {Calc.apply(Op.MULTIPLY, g.take(groups.parents()),
                others(x, groups))});
        }
        return out;
    }

    /** The product of the others of its group, for each number: a zero among them changes nothing but the number's own share. */
    private static Column others(Column x, Spans groups) {
        final Index parents = groups.parents();
        final Column zero = Calc.over(Op.EQUAL, x, 0);
        final Column one = Column.fill(x.type, 1, x.length);
        final Column none = Column.fill(x.type, 0, x.length);
        final Column zeros = sum(zero, groups).take(parents);
        final Column kept = Calc.choose(zero, one, x);
        final Column rest = product(kept, groups).take(parents);
        final Column plain = Calc.apply(Op.DIVIDE, rest, kept);
        return Calc.choose(Calc.over(Op.EQUAL, zeros, 0), plain,
            Calc.choose(Calc.apply(Op.LOGICAL_AND, zero, Calc.over(Op.EQUAL, zeros, 1)), rest, none));
    }

    private static Column productDoubles(Column x, Spans groups) {
        final Feed feed = Feed.of(x);
        final double[] out = new double[groups.count];
        overGroups(feed, groups, (r, a, b) -> {
            final int end = groups.hi(b - 1);
            for (int g = a; g < b; g++) {
                double p = 1;
                double e = 0;
                boolean sure = true;
                for (int k = groups.lo(g), to = groups.hi(g); k < to && sure;) {
                    final int m = r.seek(k, to - k, end);
                    final double[] v = r.d;
                    for (int i = r.at, stop = i + m; i < stop; i++) {
                        // the product and what its rounding lost
                        final double y = v[i];
                        final double h = p * y;
                        final double cp = 134217729 * p;
                        final double ph = cp - (cp - p);
                        final double pl = p - ph;
                        final double cy = 134217729 * y;
                        final double yh = cy - (cy - y);
                        final double yl = y - yh;
                        e = e * y + (pl * yl - (h - ph * yh - pl * yh - ph * yl));
                        p = h;
                        final double size = Math.abs(h);
                        if (!(size > 0x1p-900 && size < 0x1p900)) {
                            sure = false;
                            break;
                        }
                    }
                    k += m;
                }
                out[g] = sure ? p + e : productScaled(r, groups.lo(g), groups.hi(g));
            }
        });
        return Column.of(DType.FLOAT64, out);
    }

    /** With the exponents apart, so that no part of the product leaves the range of a double unless the whole does. */
    private static double productScaled(Feed.Reader r, int from, int to) {
        double p = 1;
        double e = 0;
        long exponent = 0;
        boolean zero = false;
        boolean infinite = false;
        boolean nan = false;
        boolean minus = false;
        for (int k = from; k < to;) {
            final int m = r.seek(k, to - k, to);
            for (int i = r.at, stop = i + m; i < stop; i++) {
                double y = r.d[i];
                nan |= y != y;
                minus ^= Double.doubleToRawLongBits(y) < 0;
                if (y == 0) {
                    zero = true;
                } else if (Double.isInfinite(y)) {
                    infinite = true;
                } else if (y == y) {
                    if (Math.abs(y) < Double.MIN_NORMAL) {
                        y *= 0x1p54;
                        exponent -= 54;
                    }
                    final int s = Math.getExponent(y);
                    y = Math.scalb(Math.abs(y), -s);
                    final double h = p * y;
                    final double cp = 134217729 * p;
                    final double ph = cp - (cp - p);
                    final double pl = p - ph;
                    final double cy = 134217729 * y;
                    final double yh = cy - (cy - y);
                    final double yl = y - yh;
                    e = e * y + (pl * yl - (h - ph * yh - pl * yh - ph * yl));
                    final int t = Math.getExponent(h);
                    p = Math.scalb(h, -t);
                    e = Math.scalb(e, -t);
                    exponent += s + (long) t;
                }
            }
            k += m;
        }
        if (nan || zero && infinite) {
            return Double.NaN;
        }
        final double v = infinite ? Double.POSITIVE_INFINITY : zero ? 0
            : Math.scalb(p + e, (int) Math.clamp(exponent, -4000L, 4000L));
        return minus ? -v : v;
    }

    private static Column productLongs(Column x, Spans groups, DType t) {
        final Feed feed = Feed.of(x);
        final long[] out = new long[groups.count];
        final boolean unsigned = t.isUnsigned();
        overGroups(feed, groups, (r, a, b) -> {
            final int end = groups.hi(b - 1);
            for (int g = a; g < b; g++) {
                long p = 1;
                boolean fits = true;
                for (int k = groups.lo(g), to = groups.hi(g); k < to;) {
                    final int m = r.seek(k, to - k, end);
                    for (int i = r.at, stop = i + m; i < stop; i++) {
                        final long v = r.l[i];
                        final long low = p * v;
                        fits &= unsigned ? Math.unsignedMultiplyHigh(p, v) == 0 : Math.multiplyHigh(p, v) == low >> 63;
                        p = low;
                    }
                    k += m;
                }
                if (!fits) {
                    BigInteger all = BigInteger.ONE;
                    for (int k = groups.lo(g), to = groups.hi(g); k < to;) {
                        final int m = r.seek(k, to - k, end);
                        for (int i = r.at, stop = i + m; i < stop; i++) {
                            all = all.multiply(unsigned ? new BigInteger(Long.toUnsignedString(r.l[i])) : BigInteger.valueOf(r.l[i]));
                        }
                        k += m;
                    }
                    if (all.signum() != 0 && (unsigned ? all.bitLength() > 64 : all.bitLength() > 63)) {
                        throw overflow("product", g, t);
                    }
                    p = all.longValue();
                }
                out[g] = p;
            }
        });
        return Column.of(t, out);
    }

    private static Column productComplex(Column x, Spans groups) {
        final double[] v = (double[]) x.cast(DType.COMPLEX128).cells();
        final double[] out = new double[groups.count * 2];
        for (int g = 0; g < groups.count; g++) {
            double re = 1;
            double im = 0;
            for (int k = groups.lo(g); k < groups.hi(g); k++) {
                final double t = re * v[2 * k] - im * v[2 * k + 1];
                im = re * v[2 * k + 1] + im * v[2 * k];
                re = t;
            }
            out[2 * g] = re;
            out[2 * g + 1] = im;
        }
        return Column.of(DType.COMPLEX128, out).cast(x.type);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The largest and the smallest
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * The place of the first largest (or smallest) number of each group, nowhere for an empty one. A NaN is unordered, so the
     * answer about a group that has one is that one.
     */
    static Index extreme(Column x, Spans groups, boolean largest) {
        if (x.type.isComplex()) {
            return extremeComplex(x, groups, largest);
        }
        final Column c = x;
        final Feed feed = Feed.of(c);
        final int[] out = new int[groups.count];
        final boolean flip = c.type.kind == DType.Kind.UINT64;
        final boolean time = c.type.isTime();
        if (groups.longest() > LONG) {
            for (int g = 0; g < out.length; g++) {
                final TreeMap<Integer, Integer> found = new TreeMap<>();
                final int from = groups.lo(g);
                Par.loop(groups.length(g), (a, b) -> {
                    final int p = extreme(feed.reader(), from + a, from + b, from + b, largest, flip, time);
                    synchronized (found) {
                        found.put(a, p);
                    }
                });
                final int[] candidates = found.values().stream().mapToInt(i -> i).toArray();
                final Column few = c.take(Index.of(candidates));
                final int best = candidates.length == 0 ? -1 : extreme(Feed.of(few).reader(), 0, few.length, few.length, largest, flip, time);
                out[g] = best < 0 ? -1 : candidates[best];
            }
        } else {
            overGroups(feed, groups, (r, a, b) -> {
                final int end = groups.hi(b - 1);
                for (int g = a; g < b; g++) {
                    out[g] = extreme(r, groups.lo(g), groups.hi(g), end, largest, flip, time);
                }
            });
        }
        return Index.of(out);
    }

    /** In the order they are sorted in: by the real part, then the imaginary one; the first with a NaN in it if there is one. */
    private static Index extremeComplex(Column x, Spans groups, boolean largest) {
        final double[] re = Calc.part(Op.REAL, x).doubles();
        final double[] im = Calc.part(Op.IMAG, x).doubles();
        final int[] out = new int[groups.count];
        Par.loop(out.length, 256, (a, b) -> {
            for (int g = a; g < b; g++) {
                int at = -1;
                for (int k = groups.lo(g), end = groups.hi(g); k < end; k++) {
                    if (re[k] != re[k] || im[k] != im[k]) {
                        at = k;
                        break;
                    }
                    final double d = at < 0 ? 0 : re[k] == re[at] ? im[k] - im[at] : re[k] < re[at] ? -1 : 1;
                    if (at < 0 || (largest ? d > 0 : d < 0)) {
                        at = k;
                    }
                }
                out[g] = at;
            }
        });
        return Index.of(out);
    }

    private static int extreme(Feed.Reader r, int from, int to, int end, boolean largest, boolean flip, boolean time) {
        int at = -1;
        double d = 0;
        long l = 0;
        for (int k = from; k < to;) {
            final int m = r.seek(k, to - k, end);
            int i = r.at;
            final int stop = i + m;
            if (r.d != null) {
                final double[] v = r.d;
                if (at < 0) {
                    at = k;
                    d = v[i];
                    if (d != d) {
                        return at;
                    }
                    i++;
                }
                final int shift = k - r.at;
                for (; i < stop; i++) {
                    final double x = v[i];
                    if (largest ? x > d : x < d) {
                        d = x;
                        at = i + shift;
                    } else if (x != x) {
                        return i + shift;
                    }
                }
            } else {
                final long[] v = r.l;
                final long sign = flip ? Long.MIN_VALUE : 0;
                if (at < 0) {
                    at = k;
                    l = v[i] ^ sign;
                    if (time && l == Numerals.NAT) {
                        return at;
                    }
                    i++;
                }
                final int shift = k - r.at;
                for (; i < stop; i++) {
                    final long x = v[i] ^ sign;
                    if (time && x == Numerals.NAT) {
                        return i + shift;
                    }
                    if (largest ? x > l : x < l) {
                        l = x;
                        at = i + shift;
                    }
                }
            }
            k += m;
        }
        return at;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Counting
    // ------------------------------------------------------------------------------------------------------------------

    static Column count(Spans groups) {
        if (groups.isRegular()) {
            return Column.fill(DType.INT64, (long) groups.size, groups.count);
        }
        final long[] n = new long[groups.count];
        Par.loop(n.length, (a, b) -> {
            for (int g = a; g < b; g++) {
                n[g] = groups.length(g);
            }
        });
        return Column.of(DType.INT64, n);
    }

    static Column nonzero(Column x, Spans groups) {
        final Column t = x.type.isBool() ? x : x.type.isComplex()
            ? Calc.apply(Op.NOT_EQUAL, x, Column.fill(x.type, 0, x.length)) : x.cast(DType.BOOL);
        return sum(t, groups);
    }

    /** Whether one at least (or, with {@code all}, each) of a group is true. */
    static Column quantify(Column x, Spans groups, boolean all) {
        final byte[] v = x.flags();
        final byte[] out = new byte[groups.count];
        Par.loop(groups.count, (a, b) -> {
            for (int g = a; g < b; g++) {
                boolean found = false;
                for (int k = groups.lo(g), to = groups.hi(g); k < to && !found; k++) {
                    found = v[k] != 0 != all;
                }
                out[g] = (byte) (found != all ? 1 : 0);
            }
        });
        return Column.of(DType.BOOL, out);
    }

    /** The sums of the numbers of a group up to each of them, each rounded once (or their products). */
    static Column running(Column x, Spans groups, boolean product) {
        final DType t = x.type.summed();
        if (t.isDiscrete()) {
            final long[] v = x.cast(t).longs();
            final long[] out = new long[v.length];
            Par.loop(groups.count, (a, b) -> {
                for (int g = a; g < b; g++) {
                    long s = product ? 1 : 0;
                    for (int k = groups.lo(g), to = groups.hi(g); k < to; k++) {
                        s = product ? s * v[k] : s + v[k];
                        out[k] = s;
                    }
                }
            });
            return Column.of(t, out);
        }
        final double[] v = x.doubles();
        final double[] out = new double[v.length];
        Par.loop(groups.count, (a, b) -> {
            final Exact.Running run = new Exact.Running();
            for (int g = a; g < b; g++) {
                run.clear();
                double p = 1;
                final int from = groups.lo(g);
                for (int k = from, to = groups.hi(g); k < to; k++) {
                    if (product) {
                        p *= v[k];
                        out[k] = p;
                    } else {
                        run.add(v, k, 1);
                        final double s = run.value(false);
                        out[k] = s == s ? s : exactly(v, from, k + 1);
                    }
                }
            }
        });
        final Column c = Column.of(DType.FLOAT64, out).cast(x.type).force();
        if (x.trace != null && !product) {
            // a number is in the sums from its own on: all of the group's, less those before
            c.trace = new Column.Trace(List.of(x), g -> new Column[] {Calc.apply(Op.ADD, g, Calc.apply(Op.SUBTRACT,
                sum(g, groups).take(groups.parents()), running(g, groups, false)))});
        } else if (x.trace != null) {
            throw new IllegalArgumentException("the derivatives of running products are not followed: take the exponential of"
                + " the running sum of logarithms");
        }
        return c;
    }

    private static double exactly(double[] v, int from, int to) {
        final Exact x = new Exact();
        x.add(v, from, to - from);
        return x.value(false);
    }
}
