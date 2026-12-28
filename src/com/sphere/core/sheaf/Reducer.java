package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What a list comes to: a sum, a maximum, a mean. The walk that finds which numbers go together, whatever lists, missing
 * values and records are on the way, is one for all ({@link #reduce}); each reduction is what it does of the numbers of a
 * group.
 */
interface Reducer {

    /** One answer for each group of the elements of a leaf. */
    Layout of(Layout leaf, Fibers groups);

    /** Whether it takes such a node whole instead of its parts. */
    default boolean takes(Layout x) {
        return false;
    }

    String name();

    /** The ones known by name. */
    enum Kind {
        COUNT, COUNT_NONZERO, SUM, PROD, ANY, ALL, MIN, MAX, ARGMIN, ARGMAX;

        String label() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Whether an empty list has none unless told otherwise. */
        boolean masks() {
            return ordinal() >= MIN.ordinal();
        }
    }

    /** Along which dimensions: those listed, or all when null. */
    record Along(Set<Integer> axes, boolean keep) {
        boolean has(int axis) {
            return axes == null || axes.contains(axis);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The walk
    // ------------------------------------------------------------------------------------------------------------------

    /** Along one axis: the outer one gives an array of one element. */
    static Layout reduce(Layout x, int axis, boolean keep, Reducer r) {
        final Along here = new Along(Set.of(0), keep);
        return Axis.at(x, axis, l -> {
            final Layout out = go(l.content, Fibers.of(l.spans), 0, here, r);
            return keep ? new Layout.Lists(Spans.regular(l.length, 1), out) : out;
        });
    }

    /** Along several axes together, counted from the outside, or all of them when null. The outermost must be among them or not. */
    static Layout reduce(Layout x, Set<Integer> axes, boolean keep, Reducer r) {
        if (axes != null && !axes.contains(0)) {
            final int first = axes.stream().mapToInt(i -> i).min().orElseThrow();
            final Set<Integer> rest = new java.util.HashSet<>();
            axes.forEach(a -> rest.add(a - first));
            return Axis.at(x, first, l -> {
                final Layout out = go(l.content, Fibers.of(l.spans), 0, new Along(rest, keep), r);
                return keep ? new Layout.Lists(Spans.regular(l.length, 1), out) : out;
            });
        }
        final Layout.Lists l = Axis.whole(x);
        final Layout out = go(x, Fibers.of(l.spans), 0, new Along(axes, keep), r);
        return keep ? new Layout.Lists(Spans.regular(1, 1), out) : out;
    }

    /** One answer for each group of elements of x, which lie along the dimension {@code level}. */
    private static Layout go(Layout x, Fibers f, int level, Along along, Reducer r) {
        final Layout y = x.now();
        if (r.takes(y)) {
            return r.of(y, f);
        }
        return switch (y) {
            case Layout.Lists l -> {
                if (along.has(level + 1)) {
                    final Layout in = go(l.content, f.into(l.spans), level + 1, along, r);
                    yield along.keep ? new Layout.Lists(Spans.regular(in.length, 1), in) : in;
                }
                final Fibers.Across a = f.across(l.spans);
                yield new Layout.Lists(a.lists(), go(l.content, a.fibers(), level + 1, along, r), l.meta);
            }
            case Layout.Options o -> go(o.content, f.through(o.index), level, along, r);
            case Layout.Fields t -> {
                final Layout.Fields known = Behaviors.before(r.name(), t);
                final List<Layout> c = new ArrayList<>();
                for (Layout p : known.contents) {
                    c.add(go(p, f, level, along, r));
                }
                yield new Layout.Fields(known.names, c, f.count(), known.meta);
            }
            case Layout.Variants v -> {
                final Layout one = Merge.simplify(v);
                if (one instanceof Layout.Variants u) {
                    if (r.name().equals("count") && u.type().most() == 1) {
                        yield r.of(y, f);
                    }
                    throw new IllegalArgumentException("no " + r.name() + " of elements of different types: " + y.type().text());
                }
                yield go(one, f, level, along, r);
            }
            case Layout.Coded c -> go(c.decoded(), f, level, along, r);
            case Layout.Nothing _ -> r.of(new Layout.Numbers(Column.of(new double[0])), f);
            default -> r.of(y, f);
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The ones known by name
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * With mask, a group of nothing has no answer; without it, it has the neutral one (0 for a sum), or the initial value given
     * to a minimum or a maximum, which also bounds those of the other groups.
     */
    static Reducer of(Kind kind, boolean mask, Object initial) {
        return new Named(kind, mask, initial);
    }

    static Reducer of(Kind kind) {
        return new Named(kind, kind.masks(), null);
    }

    record Named(Kind kind, boolean mask, Object initial) implements Reducer {

        @Override
        public String name() {
            return kind.label();
        }

        @Override
        public Layout of(Layout leaf, Fibers f) {
            if (kind == Kind.COUNT) {
                return masked(Reduce.count(f.spans), f);
            }
            if (leaf instanceof Layout.Text t) {
                return text(t, f);
            }
            final Column x = ((Layout.Numbers) leaf).column;
            final Column g = f.gather(x);
            return switch (kind) {
                case SUM -> masked(Reduce.sum(g, f.spans), f);
                case PROD -> masked(Reduce.product(g, f.spans), f);
                case COUNT_NONZERO -> masked(Reduce.nonzero(g, f.spans), f);
                case ANY -> masked(Reduce.quantify(g, f.spans, false), f);
                case ALL -> masked(Reduce.quantify(g, f.spans, true), f);
                case MIN, MAX -> extreme(g, Reduce.extreme(g, f.spans, kind == Kind.MAX), f);
                default -> places(Reduce.extreme(g, f.spans, kind == Kind.ARGMAX), f);
            };
        }

        private Layout masked(Column c, Fibers f) {
            if (!mask || f.sure) {
                return new Layout.Numbers(c);
            }
            final long[] some = Bits.of(c.length);
            for (int g = 0; g < c.length; g++) {
                if (f.spans.length(g) > 0) {
                    Bits.set(some, g);
                }
            }
            return Layout.options(Index.masked(some, 0, c.length), new Layout.Numbers(c));
        }

        private Layout extreme(Column g, Index at, Fibers f) {
            final boolean largest = kind == Kind.MAX;
            final Op op = largest ? Op.MAXIMUM : Op.MINIMUM;
            Column v = g.take(at.present());
            if (initial != null) {
                v = Calc.over(op, v, Column.literal(initial));
            }
            if (at.isTotal() && (f.sure || !mask)) {
                return new Layout.Numbers(v);
            }
            if (mask) {
                return Layout.options(at.ranks(), new Layout.Numbers(v));
            }
            final Object neutral = initial != null ? initial : neutral(g.type, largest);
            final Column all = Column.concat(v.type, List.of(v, Column.fill(v.type, neutral, 1)));
            final Index ranks = at.ranks();
            return new Layout.Numbers(all.take(Index.fill(at.length, i -> ranks.at(i) < 0 ? v0(at) : ranks.at(i))));
        }

        private static int v0(Index at) {
            return at.length - at.missing();
        }

        private Layout places(Index at, Fibers f) {
            final long[] p = new long[at.length];
            for (int g = 0; g < p.length; g++) {
                p[g] = at.at(g) < 0 ? -1 : f.along(at.at(g), at.at(g) - f.spans.lo(g));
            }
            final Column c = Column.of(DType.INT64, p);
            if (!mask || f.sure) {
                return new Layout.Numbers(c);
            }
            return Layout.options(at.ranks(), new Layout.Numbers(c.take(at.valid())));
        }

        private Layout text(Layout.Text t, Fibers f) {
            switch (kind) {
                case MIN, MAX, ARGMIN, ARGMAX -> {
                    final Index at = Order.extreme(t, f, kind == Kind.MAX || kind == Kind.ARGMAX);
                    if (kind == Kind.ARGMIN || kind == Kind.ARGMAX) {
                        return places(at, f);
                    }
                    final Index places = f.order.take(at);
                    return f.sure ? t.take(places) : Layout.options(places, t);
                }
                case ANY, ALL, COUNT_NONZERO -> {
                    final byte[] some = new byte[t.length];
                    for (int i = 0; i < some.length; i++) {
                        some[i] = (byte) (t.spans.length(i) > 0 ? 1 : 0);
                    }
                    return of(new Layout.Numbers(Column.of(DType.BOOL, some)), f);
                }
                default -> throw new IllegalArgumentException("strings have no " + kind.label() + (kind == Kind.SUM
                    ? ": str.join puts them together" : ""));
            }
        }
    }

    /** What changes no maximum (or no minimum) of a type: its smallest (or largest) value. */
    static Object neutral(DType t, boolean largest) {
        return switch (t.kind) {
            case BOOL -> !largest;
            case INT8 -> largest ? Byte.MIN_VALUE : Byte.MAX_VALUE;
            case INT16 -> largest ? Short.MIN_VALUE : Short.MAX_VALUE;
            case INT32 -> largest ? Integer.MIN_VALUE : Integer.MAX_VALUE;
            case INT64 -> largest ? Long.MIN_VALUE : Long.MAX_VALUE;
            case UINT8, UINT16, UINT32, UINT64 -> largest ? 0L : (Object) (t.bytes() == 8 ? -1L : (1L << 8 * t.bytes()) - 1);
            case DATETIME, TIMEDELTA -> new Moment(largest ? Long.MIN_VALUE + 1 : Long.MAX_VALUE, t);
            default -> largest ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reductions made of the others
    // ------------------------------------------------------------------------------------------------------------------

    /** What a statistic makes of the numbers of each group, given one after another; several columns for one that takes several. */
    interface Formula {
        Layout of(Column[] x, Spans groups);
    }

    /** A reduction written with columns. A tuple marked as {@link #together} gives it its operands. */
    record Made(String name, boolean mask, Formula formula) implements Reducer {
        @Override
        public boolean takes(Layout x) {
            return x instanceof Layout.Fields r && r.meta.get(TOGETHER) != null;
        }

        @Override
        public Layout of(Layout leaf, Fibers f) {
            final Column[] x;
            if (leaf instanceof Layout.Fields r) {
                x = new Column[r.contents.size()];
                for (int i = 0; i < x.length; i++) {
                    x[i] = f.gather(column(r.contents.get(i)));
                }
            } else {
                x = new Column[] {f.gather(column(leaf))};
            }
            final Layout out = formula.of(x, f.spans);
            if (!mask || f.sure) {
                return out;
            }
            final long[] some = Bits.of(out.length);
            for (int g = 0; g < out.length; g++) {
                if (f.spans.length(g) > 0) {
                    Bits.set(some, g);
                }
            }
            return Layout.options(Index.masked(some, 0, out.length), out);
        }

        private Column column(Layout x) {
            final Layout y = x.now();
            if (y instanceof Layout.Numbers n) {
                return n.column;
            }
            if (y instanceof Layout.Nothing) {
                return Column.of(new double[0]);
            }
            throw new IllegalArgumentException("no " + name + " of " + y.type().text());
        }
    }

    String TOGETHER = "__together__";

    /** The operands of a statistic at the same places, one tuple for each place. */
    static Layout.Fields together(List<Layout> x) {
        return new Layout.Fields(null, x, x.get(0).length, Meta.NONE.with(TOGETHER, true));
    }
}
