package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.List;

/**
 * Statistics of the numbers of a group, written as what they are: sums over the group of numbers computed from its own.
 * Every variance is that of the numbers less their mean, never the difference of two large sums, so it keeps its digits
 * however far from zero the numbers lie. The sums are rounded once each, so nothing depends on the order of the numbers.
 */
final class Stats {

    private Stats() {
    }

    private static Column add(Column a, Column b) {
        return Calc.apply(Op.ADD, a, b);
    }

    private static Column sub(Column a, Column b) {
        return Calc.apply(Op.SUBTRACT, a, b);
    }

    private static Column mul(Column a, Column b) {
        return Calc.apply(Op.MULTIPLY, a, b);
    }

    private static Column div(Column a, Column b) {
        return Calc.apply(Op.DIVIDE, a, b);
    }

    private static Column sum(Column x, Spans g) {
        return Reduce.sum(x, g);
    }

    /** Real numbers of 64 bits, unless they are floats already. */
    private static Column real(Column x) {
        return x.type.isDiscrete() && !x.type.isTime() ? x.cast(DType.FLOAT64) : x;
    }

    /** What the groups weigh: how many numbers they have, or the sums of their weights. */
    private static Column weight(Column[] x, int at, Spans g) {
        return x.length > at ? sum(real(x[at]), g) : Reduce.count(g).cast(x[0].type.isFloat() ? x[0].type : DType.FLOAT64);
    }

    private static Column weighted(Column v, Column[] x, int at) {
        return x.length > at ? mul(v, real(x[at])) : v;
    }

    private static Column mean(Column v, Column[] x, int at, Spans g) {
        return div(sum(weighted(v, x, at), g), weight(x, at, g));
    }

    private static Layout.Numbers of(Column c) {
        return new Layout.Numbers(c);
    }

    static Reducer mean(boolean mask) {
        return new Reducer.Made("mean", mask, (x, g) -> {
            if (x[0].type.isTime()) {
                return of(meanTime(x[0], g));
            }
            return of(mean(real(x[0]), x, 1, g));
        });
    }

    private static Column meanTime(Column x, Spans g) {
        final long[] v = x.longs();
        final long[] out = new long[g.count];
        for (int i = 0; i < out.length; i++) {
            java.math.BigInteger s = java.math.BigInteger.ZERO;
            boolean none = g.length(i) == 0;
            for (int e = g.lo(i); e < g.hi(i); e++) {
                none |= v[e] == Numerals.NAT;
                s = s.add(java.math.BigInteger.valueOf(v[e]));
            }
            out[i] = none ? Numerals.NAT : s.divide(java.math.BigInteger.valueOf(g.length(i))).longValue();
        }
        return Column.of(x.type, out);
    }

    /** The mean of x to the power n. */
    static Reducer moment(int n, boolean mask) {
        return new Reducer.Made("moment", mask, (x, g) -> of(mean(power(real(x[0]), n), x, 1, g)));
    }

    private static Column power(Column x, int n) {
        if (n == 0) {
            return Column.fill(x.type, 1, x.length);
        }
        return n == 1 ? x : n == 2 ? mul(x, x) : Calc.over(Op.POWER, x, Column.literal(n));
    }

    /** The sum of w x^n, or of w (x - mean)^2 with {@code central}. */
    static Reducer powers(int n, boolean central, boolean mask) {
        return new Reducer.Made(central ? "centered_sumofsquares" : n == 2 ? "sumofsquares" : "sumofpowers", mask, (x, g) -> {
            if (!central) {
                return of(sum(weighted(x[0].type.isDiscrete() && n >= 0 && x.length == 1 ? power(x[0].cast(x[0].type.summed()), n)
                    : power(real(x[0]), n), x, 1), g));
            }
            return of(scatter(real(x[0]), real(x[0]), x, 1, g, null));
        });
    }

    /** The sum over a group of w (a - mean a) (b - mean b), the second mean correcting what the first lost. */
    private static Column scatter(Column a, Column b, Column[] x, int at, Spans g, Column[] keep) {
        final Index parents = g.parents();
        final Column ma = mean(a, x, at, g);
        final Column mb = a == b ? ma : mean(b, x, at, g);
        final Column da = sub(a, ma.take(parents));
        final Column db = a == b ? da : sub(b, mb.take(parents));
        if (keep != null) {
            keep[0] = ma;
            keep[1] = mb;
        }
        final Column s = sum(weighted(mul(da, db), x, at), g);
        final Column ra = sum(weighted(da, x, at), g);
        final Column rb = a == b ? ra : sum(weighted(db, x, at), g);
        return sub(s, div(mul(ra, rb), weight(x, at, g)));
    }

    static Reducer variance(double ddof, boolean root, boolean mask) {
        return new Reducer.Made(root ? "std" : "var", mask, (x, g) -> {
            final Column v = real(x[0]);
            Column n = weight(x, 1, g);
            if (ddof != 0) {
                n = Calc.over(Op.MAXIMUM, Calc.over(Op.SUBTRACT, n, ddof), 0.0);
            }
            final Column out;
            if (v.type.isComplex()) {
                final Column re = Calc.part(Op.REAL, v);
                final Column im = Calc.part(Op.IMAG, v);
                out = div(add(scatter(re, re, x, 1, g, null), scatter(im, im, x, 1, g, null)), n);
            } else {
                out = div(scatter(v, v, x, 1, g, null), n);
            }
            return of(root ? Calc.apply(Op.SQRT, out) : out);
        });
    }

    static Reducer covariance(double ddof, boolean mask) {
        return new Reducer.Made("covar", mask, (x, g) -> {
            Column n = weight(x, 2, g);
            if (ddof != 0) {
                n = Calc.over(Op.MAXIMUM, Calc.over(Op.SUBTRACT, n, ddof), 0.0);
            }
            return of(div(scatter(real(x[0]), real(x[1]), x, 2, g, null), n));
        });
    }

    static Reducer correlation(boolean mask) {
        return new Reducer.Made("corr", mask, (x, g) -> {
            final Column a = real(x[0]);
            final Column b = real(x[1]);
            final Column ab = scatter(a, b, x, 2, g, null);
            final Column aa = scatter(a, a, x, 2, g, null);
            final Column bb = scatter(b, b, x, 2, g, null);
            return of(div(ab, mul(Calc.apply(Op.SQRT, aa), Calc.apply(Op.SQRT, bb))));
        });
    }

    /** The line y = intercept + slope x nearest to the points, and how well the two are known when the weights are 1 / sigma^2. */
    static Reducer line(boolean mask) {
        return new Reducer.Made("linear_fit", mask, (x, g) -> {
            final Column a = real(x[0]);
            final Column b = real(x[1]);
            final Column[] mean = new Column[2];
            final Column ab = scatter(a, b, x, 2, g, mean);
            final Column aa = scatter(a, a, x, 2, g, null);
            final Column w = weight(x, 2, g);
            final Column slope = div(ab, aa);
            final Column intercept = sub(mean[1], mul(slope, mean[0]));
            final Column one = Column.fill(w.type, 1, w.length);
            final Column slopeError = Calc.apply(Op.SQRT, div(one, aa));
            final Column interceptError = Calc.apply(Op.SQRT, add(div(one, w), div(mul(mean[0], mean[0]), aa)));
            final List<Layout> c = new ArrayList<>();
            for (Column v : List.of(intercept, slope, interceptError, slopeError)) {
                c.add(of(v));
            }
            return new Layout.Fields(List.of("intercept", "slope", "intercept_error", "slope_error"), c, g.count, Meta.named("LinearFit"));
        });
    }

    /** The largest less the smallest. */
    static Reducer spread(boolean mask) {
        return new Reducer.Made("ptp", mask, (x, g) -> {
            final Index hi = Reduce.extreme(x[0], g, true);
            final Index lo = Reduce.extreme(x[0], g, false);
            if (hi.isTotal()) {
                return of(sub(x[0].take(hi), x[0].take(lo)));
            }
            final Column v = sub(x[0].take(hi.present()), x[0].take(lo.present()));
            final Column all = Column.concat(v.type, List.of(v, Column.fill(v.type, 0, 1)));
            final Index ranks = hi.ranks();
            return of(all.take(Index.fill(g.count, i -> ranks.at(i) < 0 ? v.length : ranks.at(i))));
        });
    }

    /** The numbers of each group in order; what quantiles are read from. */
    static Reducer quantile(double[] q, boolean single, boolean mask) {
        return new Reducer.Made(single && q[0] == 0.5 ? "median" : "quantile", mask, (x, g) -> {
            final Column v = real(x[0]);
            final Column s = v.take(Index.of(Order.sorted(v, g, false)));
            final int n = g.count * q.length;
            final int[] lo = new int[n];
            final int[] hi = new int[n];
            final double[] part = new double[n];
            final boolean[] none = new boolean[n];
            for (int i = 0; i < g.count; i++) {
                final int len = g.length(i);
                // a NaN is last when there is one: nothing is known of the order then
                final boolean nan = len > 0 && s.real(g.hi(i) - 1) != s.real(g.hi(i) - 1);
                for (int k = 0; k < q.length; k++) {
                    final int o = i * q.length + k;
                    if (len == 0) {
                        none[o] = true;
                        continue;
                    }
                    final double at = q[k] * (len - 1);
                    final int below = (int) Math.floor(at);
                    lo[o] = nan ? g.hi(i) - 1 : g.lo(i) + below;
                    hi[o] = nan ? g.hi(i) - 1 : g.lo(i) + Math.min(len - 1, below + 1);
                    part[o] = nan ? 0 : at - below;
                }
            }
            final Column out;
            if (s.length == 0) {
                out = Column.fill(v.type, Double.NaN, n);
            } else {
                final Column a = s.take(Index.of(lo));
                final Column b = s.take(Index.of(hi));
                final Column f = Column.of(part).cast(v.type);
                out = Calc.choose(Column.of(none), Column.fill(v.type, Double.NaN, n),
                    Calc.choose(Calc.over(Op.EQUAL, f, 0.0), a, add(a, mul(f, sub(b, a)))));
            }
            return single ? of(out) : new Layout.Lists(Spans.regular(g.count, q.length), of(out));
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // One number for each, not one for all
    // ------------------------------------------------------------------------------------------------------------------

    /** Changes the numbers of the lists of an axis, knowing which are together. */
    interface Within {
        Column of(Column x, Spans groups);
    }

    /** exp(x) over the sum of it in the list, computed from the largest so that nothing overflows. */
    static final Within SOFTMAX = (x, g) -> {
        final Column v = real(x);
        final Index top = Reduce.extreme(v, g, true);
        final Index parents = g.parents();
        final Column e = Calc.apply(Op.EXP, sub(v, v.take(top.isTotal() ? top.take(parents) : Index.fill(parents.length,
            i -> top.at(parents.at(i))))));
        return div(e, sum(e, g).take(parents));
    };

    static Within running(boolean product) {
        return (x, g) -> Reduce.running(x, g, product);
    }

    /** Applies it along an axis, lists below the axis and missing values left where they are. */
    static Layout within(String name, Layout x, int axis, Within f) {
        return Axis.keep(x, axis, l -> {
            final Layout.Lists p = l.packed();
            return new Layout.Lists(p.spans, within(name, p.content, Fibers.of(p.spans), f), p.meta);
        });
    }

    private static Layout within(String name, Layout x, Fibers fibers, Within f) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Numbers n -> {
                final Column out = f.of(fibers.gather(n.column), fibers.spans);
                if (fibers.order.isIdentity(n.length)) {
                    yield new Layout.Numbers(out, n.meta);
                }
                final int[] back = new int[n.length];
                for (int e = 0; e < fibers.order.length; e++) {
                    back[fibers.order.at(e)] = e;
                }
                yield new Layout.Numbers(out.take(Index.of(back)), n.meta);
            }
            case Layout.Lists l -> {
                final Layout.Lists p = l.packed();
                yield new Layout.Lists(p.spans, within(name, p.content, fibers.across(p.spans).fibers(), f), p.meta);
            }
            case Layout.Options o -> Layout.options(o.index.ranks(), within(name, o.present(), fibers.through(o.index.ranks()), f), o.meta);
            case Layout.Fields r -> {
                final List<Layout> c = new ArrayList<>();
                for (Layout p : r.contents) {
                    c.add(within(name, p, fibers, f));
                }
                yield r.with(c);
            }
            case Layout.Nothing n -> n;
            default -> throw new IllegalArgumentException("no " + name + " of " + y.type().text());
        };
    }
}
