package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds the lists an axis means and puts something else in their place. An operation along an axis is written for one node of
 * lists only; the outer dimension is made one by seeing the whole array as a single list.
 *
 * <p>An axis counts from the outside (0, 1, 2...) or from the inside (-1, -2...). From the inside it may mean different lists
 * for the fields of a record; a list of records is then taken for what it also is, a record of lists.
 */
final class Axis {

    /** What the lists become; one element for each. */
    interface OnLists {
        Layout apply(Layout.Lists lists);
    }

    private Axis() {
    }

    /** The whole array as one list. */
    static Layout.Lists whole(Layout x) {
        return new Layout.Lists(Spans.regular(1, x.length), x);
    }

    /** What an array of one list holds. */
    static Layout unwrap(Layout one) {
        return one.now() instanceof Layout.Lists l ? l.content.slice(l.spans.lo(0), l.spans.hi(0)) : one;
    }

    /** Whether the axis is the outer dimension. */
    static boolean isOuter(Layout x, int axis) {
        if (axis >= 0) {
            return axis == 0;
        }
        final Type t = x.type();
        return t.least() == t.most() && t.least() + axis == 0;
    }

    /** Applies it at the axis; at the outer dimension the answer is an array of one element. */
    static Layout at(Layout x, int axis, OnLists f) {
        return isOuter(x, axis) ? f.apply(whole(x)) : go(x, axis, f, axis);
    }

    /** The same for an operation that gives lists again. */
    static Layout keep(Layout x, int axis, OnLists f) {
        return isOuter(x, axis) ? unwrap(f.apply(whole(x))) : go(x, axis, f, axis);
    }

    static IllegalArgumentException tooDeep(int axis, Type t) {
        final int d = t.most();
        return new IllegalArgumentException("axis=" + axis + " is beyond the " + d + (d == 1 ? " dimension" : " dimensions") + " of "
            + "array * " + t.text());
    }

    private static Layout go(Layout x, int axis, OnLists f, int asked) {
        final Layout y = x.now();
        if (axis < 0) {
            final Type t = y.type();
            if (t.least() == t.most()) {
                if (axis + t.least() < 1) {
                    throw axis + t.least() == 0 ? new IllegalArgumentException("axis=" + asked + " is the outer dimension of a part of "
                        + "the array and an inner one of another: take the fields apart, or count the axis from the outside")
                        : tooDeep(asked, t);
                }
                return go(y, axis + t.least(), f, asked);
            }
        }
        return switch (y) {
            case Layout.Lists l -> {
                if (axis == 1) {
                    yield f.apply(l);
                }
                if (axis < 0 && l.content.type().least() <= -axis) {
                    final Layout.Fields r = spread(l);
                    yield gather(l, (Layout.Fields) go(r, axis, f, asked));
                }
                final Layout.Lists p = l.packed();
                yield new Layout.Lists(p.spans, go(p.content, axis > 0 ? axis - 1 : axis, f, asked), p.meta);
            }
            case Layout.Options o -> Layout.options(o.index.ranks(), go(o.present(), axis, f, asked), o.meta);
            case Layout.Fields r -> {
                final List<Layout> c = new ArrayList<>();
                for (Layout p : r.contents) {
                    c.add(go(p, axis, f, asked));
                }
                yield r.with(c);
            }
            case Layout.Variants v -> {
                final Layout.Variants p = v.packed();
                final List<Layout> c = new ArrayList<>();
                for (Layout q : p.contents) {
                    c.add(go(q, axis, f, asked));
                }
                yield Layout.variants(p.tags, p.index, c, p.meta);
            }
            case Layout.Coded c -> go(c.decoded(), axis, f, asked);
            case Layout.Nothing n -> f.apply(new Layout.Lists(Spans.offsets(new int[1]), n));
            default -> throw tooDeep(asked, y.type());
        };
    }

    /** A record of lists back as the lists of records it was taken from, as deep as the lists are still the same for all fields. */
    private static Layout gather(Layout from, Layout.Fields r) {
        final Layout y = from.now();
        if (r.contents.isEmpty() || r.length != y.length) {
            return r;
        }
        if (y instanceof Layout.Options o) {
            final Index valid = o.index.valid();
            final List<Layout> c = new ArrayList<>();
            for (Layout p : r.contents) {
                if (!(p.now() instanceof Layout.Options q)) {
                    return r;
                }
                for (int i = 0; i < y.length; i++) {
                    if (o.index.at(i) < 0 && q.index.at(i) >= 0) {
                        return r;
                    }
                }
                final Layout in = q.take(valid).now();
                c.add(in instanceof Layout.Options k && k.index.isTotal() ? k.present() : in);
            }
            return Layout.options(o.index.ranks(), gather(o.present(), new Layout.Fields(r.names, c, valid.length, r.meta)), o.meta);
        }
        if (y instanceof Layout.Lists l) {
            Spans same = null;
            final List<Layout> c = new ArrayList<>();
            for (Layout p : r.contents) {
                if (!(p.now() instanceof Layout.Lists q) || same != null && q.spans.mismatch(same) >= 0) {
                    return r;
                }
                same = same == null ? q.spans : same;
                c.add(q.elements());
            }
            final Layout.Fields in = new Layout.Fields(r.names, c, same.total(), r.meta);
            return new Layout.Lists(same.packed(), same.mismatch(l.spans) < 0 ? gather(l.elements(), in) : in, l.meta);
        }
        return r;
    }

    /** Lists of records as a record of lists. */
    static Layout.Fields spread(Layout x) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Fields r -> r;
            case Layout.Lists l -> {
                final Layout.Fields r = spread(l.content);
                final List<Layout> c = new ArrayList<>();
                for (Layout p : r.contents) {
                    c.add(new Layout.Lists(l.spans, p, l.meta));
                }
                yield new Layout.Fields(r.names, c, l.length, r.meta);
            }
            case Layout.Options o -> {
                final Layout.Fields r = spread(o.content);
                final List<Layout> c = new ArrayList<>();
                for (Layout p : r.contents) {
                    c.add(Layout.options(o.index, p));
                }
                yield new Layout.Fields(r.names, c, o.length, r.meta);
            }
            default -> throw new IllegalArgumentException("a negative axis means different lists for the types of "
                + y.type().text() + ": count it from the outside");
        };
    }
}
