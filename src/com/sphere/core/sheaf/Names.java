package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Names given to dimensions, so that an axis can be called "track" rather than 1. They follow the dimensions: one that is
 * summed over takes its name with it, and two arrays that meet must agree.
 */
final class Names {

    private Names() {
    }

    /** From a name for each dimension, or a map from names to places. */
    static List<String> of(Object names, Sheaf x) {
        final Type t = x.type();
        final int depth = t.most();
        final List<String> out = new ArrayList<>();
        if (names instanceof Map<?, ?> m) {
            for (int i = 0; i < depth; i++) {
                out.add(null);
            }
            m.forEach((k, v) -> {
                final int at = ((Number) v).intValue();
                if (at < 0 && t.least() != t.most()) {
                    throw new IllegalArgumentException("the parts of the array have different depths: name dimensions from the outside");
                }
                final int p = at < 0 ? at + depth : at;
                if (p < 0 || p >= depth) {
                    throw Axis.tooDeep(at, t);
                }
                out.set(p, k.toString());
            });
        } else {
            for (Object n : names instanceof Iterable<?> l ? l : List.of(names)) {
                out.add(n == null ? null : n.toString());
            }
            if (out.size() > depth) {
                throw new IllegalArgumentException(out.size() + " names for " + depth + " dimensions");
            }
        }
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i) != null && out.lastIndexOf(out.get(i)) != i) {
                throw new IllegalArgumentException("two dimensions named " + out.get(i));
            }
        }
        return out;
    }

    /** The place of a dimension given by name, or itself. */
    static int place(Sheaf x, Object axis) {
        if (axis instanceof Number n) {
            return n.intValue();
        }
        final int at = x.axes() == null ? -1 : x.axes().indexOf(String.valueOf(axis));
        if (at < 0) {
            throw new IllegalArgumentException("no dimension named '" + axis + "'" + (x.axes() == null ? ": none has a name"
                : " among " + x.axes()));
        }
        return at;
    }

    /** Those of arrays brought together: each from the outside, equal where two have one. */
    static List<String> together(Sheaf... x) {
        List<String> out = null;
        for (Sheaf s : x) {
            if (s.axes() == null) {
                continue;
            }
            if (out == null) {
                out = new ArrayList<>(s.axes());
                continue;
            }
            for (int i = 0; i < s.axes().size(); i++) {
                final String n = s.axes().get(i);
                if (i == out.size()) {
                    out.add(n);
                } else if (out.get(i) == null) {
                    out.set(i, n);
                } else if (n != null && !n.equals(out.get(i))) {
                    throw new IllegalArgumentException("dimension " + i + " is '" + out.get(i) + "' in one array and '" + n + "' in another");
                }
            }
        }
        return out;
    }

    /** Without one dimension; null forgets all. */
    static List<String> without(Sheaf x, Integer axis) {
        if (x.axes() == null || axis == null) {
            return null;
        }
        final List<String> out = new ArrayList<>(x.axes());
        final int at = axis < 0 ? axis + x.type().most() : axis;
        if (at >= 0 && at < out.size()) {
            out.remove(at);
        }
        return out;
    }

    static List<String> sliced(List<String> axes, List<Slicer.Item> items, boolean single) {
        if (axes == null) {
            return null;
        }
        final List<String> out = new ArrayList<>();
        int at = single ? -1 : 0;
        boolean array = false;
        for (Slicer.Item i : items) {
            switch (i) {
                case Slicer.Item.At _ -> at++;
                case Slicer.Item.Range _ -> out.add(at < axes.size() ? axes.get(at++) : null);
                case Slicer.Item.Fresh _ -> out.add(null);
                case Slicer.Item.Rest _ -> {
                    int left = axes.size() - at;
                    boolean after = false;
                    for (Slicer.Item j : items) {
                        left -= after && !(j instanceof Slicer.Item.Fresh) && !(j instanceof Slicer.Item.Field)
                            && !(j instanceof Slicer.Item.Some) ? 1 : 0;
                        after |= j == i;
                    }
                    for (int k = 0; k < left; k++) {
                        out.add(axes.get(at++));
                    }
                }
                case Slicer.Item.Of o -> {
                    // a list-by-list choice covers as many dimensions as it has
                    final int depth = o.where().type().isDense() ? 1 : o.where().type().most();
                    for (int k = 0; k < depth; k++) {
                        if (!array || k > 0) {
                            out.add(at < axes.size() ? axes.get(at) : null);
                        }
                        at++;
                    }
                    array = true;
                }
                default -> {
                }
            }
        }
        while (at < axes.size()) {
            out.add(at < 0 ? null : axes.get(at));
            at++;
        }
        return out;
    }
}
