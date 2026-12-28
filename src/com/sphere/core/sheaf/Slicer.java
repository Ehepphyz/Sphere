package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What stands between the brackets: a place, a range, a new or an unnamed dimension, a field, an array of places or of
 * booleans, flat or with the shape of the lists it chooses from. Each item is applied to the lists of its dimension, the whole
 * array being one list for the first, and gives only a map: no number is read or moved.
 */
final class Slicer {

    /** One item between the brackets. */
    sealed interface Item {
        /** One element, from the end when negative. */
        record At(long place) implements Item {
        }

        /** From start to before stop, by steps; null for what is not said. */
        record Range(Long start, Long stop, Long step) implements Item {
        }

        /** A new dimension of one element. */
        record Fresh() implements Item {
        }

        /** As many whole dimensions as the other items leave. */
        record Rest() implements Item {
        }

        record Field(String name) implements Item {
        }

        record Some(List<String> names) implements Item {
        }

        /** Places, or booleans, whatever their shape. */
        record Of(Layout where) implements Item {
        }
    }

    private static final Item ALL = new Item.Range(null, null, null);

    private final List<Item> items;
    /** The flat arrays of places, each as long as the others; null for the items that are none. */
    private final int[][] arrays;
    /** How long the dimension of an item must be, that of a mask; -1 for the others. */
    private final int[] expects;
    /** Their number of places, and the dimensions they came with. */
    private int many = -1;
    private int[] shape = new int[0];
    private boolean missing;
    /** Whether their dimension comes before all others, as when they do not follow one another. */
    private boolean front;

    private Slicer(List<Item> items, int[][] arrays, int[] expects) {
        this.items = items;
        this.arrays = arrays;
        this.expects = expects;
    }

    /** What is left, and whether it is one element rather than an array. */
    record Slice(Layout layout, boolean single) {
    }

    static Slice slice(Layout x, List<Item> items) {
        Layout y = x;
        final List<Item> places = new ArrayList<>();
        for (Item i : items) {
            // fields first: the others then read only what is left
            switch (i) {
                case Item.Field f -> y = field(y, f.name);
                case Item.Some s -> y = fields(y, s.names);
                default -> places.add(i);
            }
        }
        if (places.isEmpty()) {
            return new Slice(y, false);
        }
        final Slicer s = prepare(places);
        final Layout whole = Axis.whole(y);
        final Layout out;
        if (s.front) {
            final int[] adv = new int[s.many];
            for (int j = 0; j < adv.length; j++) {
                adv[j] = j;
            }
            out = s.reshape(new Layout.Lists(Spans.regular(1, s.many), s.go(whole.take(Index.constant(0, s.many)), 0, adv)));
        } else {
            out = s.go(whole, 0, null);
        }
        final Layout one = out.now();
        if (one instanceof Layout.Lists l) {
            return new Slice(l.content.slice(l.spans.lo(0), l.spans.hi(0)), false);
        }
        if (one instanceof Layout.Options o && o.index.at(0) >= 0 && o.content.now() instanceof Layout.Lists) {
            return new Slice(Axis.unwrap(o.present()), false);
        }
        return new Slice(one, true);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Fields
    // ------------------------------------------------------------------------------------------------------------------

    /** A field of the records found first on the way down. */
    static Layout field(Layout x, String name) {
        final Layout found = find(x, name);
        if (found == null) {
            throw new IllegalArgumentException("no field '" + name + "' in " + x.type().text()
                + (x.type().fields().isEmpty() ? "" : ": there are " + String.join(", ", x.type().fields()) + Behaviors.hint(x.type(), name)));
        }
        return found;
    }

    /** Null when there is none. */
    static Layout find(Layout x, String name) {
        if (x instanceof Layout.Later l && !l.isRead()) {
            // what other fields hold is not read for this one
            final Type t = inside(l.type, name);
            if (t != null) {
                return l.inside(t, name, c -> find(c, name));
            }
            // what a kind of record finds from its fields: the type of it is known without them
            final Layout none = find(Shapes.empty(l.type), name);
            return none == null ? null : l.changed(none.type(), c -> find(c, name));
        }
        final Layout y = x.now();
        return switch (y) {
            case Layout.Fields r -> {
                final int i = r.find(name);
                yield i >= 0 ? r.contents.get(i) : Behaviors.property(r, name);
            }
            case Layout.Lists l -> {
                final Layout c = find(l.content, name);
                yield c == null ? null : new Layout.Lists(l.spans, c, Meta.NONE);
            }
            case Layout.Options o -> {
                final Layout c = find(o.content, name);
                yield c == null ? null : Layout.options(o.index, c);
            }
            case Layout.Variants v -> {
                final List<Layout> c = new ArrayList<>();
                for (Layout p : v.contents) {
                    final Layout f = find(p, name);
                    if (f == null) {
                        yield null;
                    }
                    c.add(f);
                }
                final Layout w = Layout.variants(v.tags, v.index, c, Meta.NONE);
                yield w instanceof Layout.Variants u ? Merge.simplify(u) : w;
            }
            case Layout.Coded c -> find(c.decoded(), name);
            default -> null;
        };
    }

    private static Type inside(Type t, String name) {
        return switch (t) {
            case Type.Rec r -> {
                final int i = r.names() == null ? place(name, r.types().size()) : r.names().indexOf(name);
                yield i < 0 ? null : r.types().get(i);
            }
            case Type.ListOf l -> {
                final Type f = inside(l.of(), name);
                yield f == null ? null : new Type.ListOf(l.size(), f, Meta.NONE);
            }
            case Type.Opt o -> {
                final Type f = inside(o.of(), name);
                yield f == null ? null : Type.option(f);
            }
            default -> null;
        };
    }

    private static int place(String name, int n) {
        try {
            final int i = Integer.parseInt(name);
            return i >= 0 && i < n ? i : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Records with the columns of these paths only, each path being fields of fields; what a kind of record finds from others is
     * among its fields then.
     */
    static Layout only(Layout x, List<String> paths) {
        final Map<String, List<String>> below = new LinkedHashMap<>();
        for (String p : paths) {
            final int dot = p.indexOf('.');
            final List<String> l = below.computeIfAbsent(dot < 0 ? p : p.substring(0, dot), k -> new ArrayList<>());
            if (dot >= 0) {
                l.add(p.substring(dot + 1));
            }
        }
        return only(x, paths, below);
    }

    private static Layout only(Layout x, List<String> paths, Map<String, List<String>> below) {
        final Layout y = x instanceof Layout.Later l && !l.isRead() ? l.get(paths.get(0)) : x.now();
        if (y instanceof Layout.Fields r) {
            final List<Layout> c = new ArrayList<>();
            below.forEach((name, rest) -> c.add(rest.isEmpty() ? field(r, name) : only(field(r, name), rest)));
            return new Layout.Fields(List.copyOf(below.keySet()), c, r.length, r.meta);
        }
        if (y instanceof Layout.Numbers || y instanceof Layout.Text) {
            throw new IllegalArgumentException("no field '" + paths.get(0) + "' in " + y.type().text());
        }
        return y.map(c -> only(c, paths, below));
    }

    /** Records of these fields only, in this order. */
    static Layout fields(Layout x, List<String> names) {
        // where lists begin is told by a column that is wanted anyway
        final Layout y = x instanceof Layout.Later l && !l.isRead() && !names.isEmpty() ? l.get(names.get(0)) : x.now();
        return switch (y) {
            case Layout.Fields r -> {
                final List<Layout> c = new ArrayList<>();
                for (String n : names) {
                    c.add(field(r, n));
                }
                yield new Layout.Fields(r.isTuple() ? null : names, c, r.length, r.meta);
            }
            case Layout.Numbers n -> throw new IllegalArgumentException("no fields in " + n.type().text());
            case Layout.Text t -> throw new IllegalArgumentException("no fields in " + t.type().text());
            default -> y.map(c -> fields(c, names));
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Getting ready
    // ------------------------------------------------------------------------------------------------------------------

    private static Slicer prepare(List<Item> given) {
        final List<Item> items = new ArrayList<>();
        final List<Object> arrays = new ArrayList<>();
        final List<Integer> expects = new ArrayList<>();
        final List<int[]> shapes = new ArrayList<>();
        boolean missing = false;
        int flats = 0;
        for (Item g : given) {
            // lists of places go alone; several arrays between the same brackets are of places one by one, of any dimensions
            final Item i = g instanceof Item.Of o && !o.where.type().isDense() && given.stream().filter(k -> k instanceof Item.Of).count() > 1
                ? new Item.Of(regular(o.where)) : g;
            while (expects.size() < items.size()) {
                expects.add(-1);
            }
            if (!(i instanceof Item.Of of)) {
                items.add(i);
                arrays.add(null);
                continue;
            }
            Layout w = of.where.now();
            boolean none = false;
            if (w instanceof Layout.Options o && o.content.type() instanceof Type.Num) {
                none = true;
                w = o;
            }
            final Type t = w.type();
            if (!none && !t.isDense() && !(t instanceof Type.Unknown)) {
                items.add(new Item.Of(w));
                arrays.add(null);
                continue;
            }
            flats++;
            if (none) {
                missing = true;
                final int[] p = places((Layout.Options) w);
                items.add(new Item.Of(w));
                arrays.add(p);
                expects.add(((Layout.Numbers) ((Layout.Options) w).content.now()).column.type.isBool() ? w.length : -1);
                shapes.add(new int[] {p.length});
                continue;
            }
            if (t instanceof Type.Unknown) {
                items.add(new Item.Of(w));
                arrays.add(new int[0]);
                shapes.add(new int[] {0});
                continue;
            }
            final int[] dims = dims(w);
            final Column c = flat(w);
            if (c.type.isBool()) {
                // a mask of several dimensions is the places it is true at, one array for each
                final int[] hits = c.where().array();
                for (int d = 0; d < dims.length; d++) {
                    int below = 1;
                    for (int k = d + 1; k < dims.length; k++) {
                        below *= dims[k];
                    }
                    final int[] p = new int[hits.length];
                    for (int k = 0; k < p.length; k++) {
                        p[k] = hits[k] / below % dims[d];
                    }
                    items.add(i);
                    arrays.add(p);
                    expects.add(dims[d]);
                    shapes.add(new int[] {p.length});
                }
                flats += dims.length - 1;
            } else if (c.type.isInteger()) {
                items.add(new Item.Of(w));
                arrays.add(c.ints());
                shapes.add(dims);
            } else {
                throw new IllegalArgumentException("places are integers or booleans, not " + c.type.name());
            }
        }
        while (expects.size() < items.size()) {
            expects.add(-1);
        }
        final Slicer s = new Slicer(items, new int[items.size()][], expects.stream().mapToInt(e -> e).toArray());
        s.missing = missing;
        if (flats == 0) {
            return s;
        }
        if (missing && flats > 1) {
            throw new IllegalArgumentException("an array of places with missing ones goes alone, not with other arrays");
        }
        s.shape = common(shapes);
        s.many = 1;
        for (int d : s.shape) {
            s.many *= d;
        }
        int k = 0;
        int last = -1;
        boolean apart = false;
        for (int i = 0; i < items.size(); i++) {
            final boolean array = arrays.get(i) != null;
            if (array) {
                s.arrays[i] = spread((int[]) arrays.get(i), shapes.get(k++), s.shape);
            }
            if (array || items.get(i) instanceof Item.At) {
                apart |= last >= 0 && last != i - 1;
                last = i;
            }
        }
        // a place before arrays that start at the outer dimension is an array too: one dimension for all of them
        if (apart || items.get(0) instanceof Item.At && !missing) {
            s.front = true;
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i) instanceof Item.At a) {
                    final int[] p = new int[s.many];
                    java.util.Arrays.fill(p, Math.toIntExact(a.place));
                    s.arrays[i] = p;
                }
            }
        }
        return s;
    }

    /** Integers where they are, -1 - (2^31 - 1) for a missing one; booleans as the places of those that are not false. */
    private static final int NONE = Integer.MIN_VALUE;

    private static Layout regular(Layout x) {
        try {
            return Shapes.toRegular(x, null);
        } catch (IllegalArgumentException e) {
            return x;
        }
    }

    private static int[] places(Layout.Options o) {
        final Column c = ((Layout.Numbers) o.content.now()).column;
        final int[] out = new int[o.length];
        int n = 0;
        for (int i = 0; i < out.length; i++) {
            final int p = o.index.at(i);
            if (c.type.isBool()) {
                if (p < 0 || c.truth(p)) {
                    out[n++] = p < 0 ? NONE : i;
                }
            } else if (c.type.isInteger()) {
                out[n++] = p < 0 ? NONE : Math.toIntExact(c.whole(p));
            } else {
                throw new IllegalArgumentException("places are integers or booleans, not " + c.type.name());
            }
        }
        return java.util.Arrays.copyOf(out, n);
    }

    static int[] dims(Layout x) {
        final List<Integer> d = new ArrayList<>();
        d.add(x.length);
        Layout y = x.now();
        while (y instanceof Layout.Lists l) {
            d.add(l.spans.size);
            y = l.content.now();
        }
        return d.stream().mapToInt(i -> i).toArray();
    }

    /** The numbers of a dense array, last dimension fastest. */
    static Column flat(Layout x) {
        Layout y = x.now();
        while (y instanceof Layout.Lists l) {
            y = l.packed().content.now();
        }
        return ((Layout.Numbers) y).column;
    }

    private static int[] common(List<int[]> shapes) {
        int most = 0;
        for (int[] s : shapes) {
            most = Math.max(most, s.length);
        }
        final int[] out = new int[most];
        java.util.Arrays.fill(out, 1);
        for (int[] s : shapes) {
            for (int d = 0; d < s.length; d++) {
                final int o = most - s.length + d;
                if (out[o] == 1) {
                    out[o] = s[d];
                } else if (s[d] != 1 && s[d] != out[o]) {
                    throw new IllegalArgumentException("arrays of places of " + out[o] + " and " + s[d] + " elements do not go together");
                }
            }
        }
        return out;
    }

    private static int[] spread(int[] a, int[] from, int[] to) {
        if (java.util.Arrays.equals(from, to)) {
            return a;
        }
        int n = 1;
        for (int d : to) {
            n *= d;
        }
        final int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int rest = i;
            int at = 0;
            int unit = 1;
            for (int d = to.length - 1; d >= 0; d--) {
                final int k = rest % to[d];
                rest /= to[d];
                final int o = d - (to.length - from.length);
                if (o >= 0) {
                    at += from[o] == 1 ? 0 : k * unit;
                    unit *= from[o];
                }
            }
            out[i] = a[at];
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Going down
    // ------------------------------------------------------------------------------------------------------------------

    /** The lists of the array dimension in the dimensions the arrays of places came with. */
    private Layout reshape(Layout.Lists l) {
        if (shape.length < 2) {
            return l;
        }
        Layout x = l.content;
        int n = x.length;
        for (int d = shape.length - 1; d > 0; d--) {
            n = shape[d] == 0 ? l.length * product(d) : n / shape[d];
            x = new Layout.Lists(Spans.regular(n, shape[d]), x);
        }
        return new Layout.Lists(Spans.regular(l.length, shape[0]), x, l.meta);
    }

    private int product(int upTo) {
        int n = 1;
        for (int d = 0; d < upTo; d++) {
            n *= shape[d];
        }
        return n;
    }

    /** Applies the items from one on to each element of x, a list each; {@code adv} says at which place of the arrays each is. */
    private Layout go(Layout x, int at, int[] adv) {
        if (at == items.size()) {
            return x;
        }
        final Item item = items.get(at);
        if (item instanceof Item.Fresh) {
            return new Layout.Lists(Spans.regular(x.length, 1), go(x, at + 1, adv));
        }
        if (item instanceof Item.Rest && (at + 1 == items.size() || x.type().least() == x.type().most())) {
            return rest(x, at, adv);
        }
        final Layout y = x.now();
        return switch (y) {
            case Layout.Lists l -> lists(l, item, at, adv);
            case Layout.Options o -> {
                final Index valid = o.index.valid();
                yield Layout.options(o.index.ranks(), go(o.present(), at, take(adv, valid)));
            }
            case Layout.Fields r -> {
                final List<Layout> c = new ArrayList<>();
                for (Layout p : r.contents) {
                    c.add(go(p, at, adv));
                }
                yield new Layout.Fields(r.names, c, x.length, r.meta);
            }
            case Layout.Variants v -> {
                final int[] index = new int[v.length];
                final int[] next = new int[v.contents.size()];
                for (int i = 0; i < index.length; i++) {
                    index[i] = next[v.tags[i]]++;
                }
                final List<Layout> c = new ArrayList<>();
                for (int t = 0; t < next.length; t++) {
                    c.add(go(v.project(t), at, take(adv, v.of(t))));
                }
                final Layout w = Layout.variants(v.tags, Index.of(index), c, v.meta);
                yield w instanceof Layout.Variants u ? Merge.simplify(u) : w;
            }
            case Layout.Coded c -> go(c.decoded(), at, adv);
            case Layout.Nothing n -> lists(new Layout.Lists(Spans.offsets(new int[1]), n), item, at, adv);
            case Layout.Text t when at + 1 == items.size() && item instanceof Item.Range r ->
                Strings.slice(t, r.start, r.stop, r.step == null ? 1 : r.step);
            case Layout.Text t when at + 1 == items.size() && item instanceof Item.At a -> {
                final long[] n = ((Layout.Numbers) Strings.length(t).now()).column.longs();
                for (int i = 0; i < n.length; i++) {
                    place(a.place, (int) n[i], i, n.length);
                }
                yield Strings.slice(t, a.place, a.place == -1 ? null : a.place + 1, 1);
            }
            default -> throw new IllegalArgumentException("more items between the brackets than dimensions: " + y.type().text()
                + " has no element " + text(item));
        };
    }

    private static String text(Item i) {
        return switch (i) {
            case Item.At a -> Long.toString(a.place);
            case Item.Range r -> (r.start == null ? "" : r.start) + ":" + (r.stop == null ? "" : r.stop);
            default -> "of an array";
        };
    }

    private static int[] take(int[] adv, Index which) {
        if (adv == null || which.isIdentity(adv.length)) {
            return adv;
        }
        final int[] out = new int[which.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = adv[which.at(i)];
        }
        return out;
    }

    private Layout rest(Layout x, int at, int[] adv) {
        int used = 0;
        for (int i = at + 1; i < items.size(); i++) {
            final Item k = items.get(i);
            if (k instanceof Item.Rest) {
                throw new IllegalArgumentException("one '...' only between the brackets");
            }
            used += k instanceof Item.Fresh ? 0 : k instanceof Item.Of of && arrays[i] == null ? of.where.type().most() : 1;
        }
        final Type t = x.type();
        final int skip = at + 1 == items.size() ? 0 : t.most() - 1 - used;
        if (skip < 0) {
            throw new IllegalArgumentException("more items between the brackets than dimensions of " + t.text());
        }
        final List<Item> more = new ArrayList<>(items.subList(0, at));
        final List<int[]> a = new ArrayList<>(java.util.Arrays.asList(arrays).subList(0, at));
        for (int i = 0; i < skip; i++) {
            more.add(ALL);
            a.add(null);
        }
        more.addAll(items.subList(at + 1, items.size()));
        a.addAll(java.util.Arrays.asList(arrays).subList(at + 1, items.size()));
        final int[] e = new int[more.size()];
        java.util.Arrays.fill(e, -1);
        System.arraycopy(expects, 0, e, 0, at);
        System.arraycopy(expects, at + 1, e, at + skip, expects.length - at - 1);
        final Slicer s = new Slicer(more, a.toArray(new int[0][]), e);
        s.many = many;
        s.shape = shape;
        s.missing = missing;
        s.front = front;
        return s.go(x, at, adv);
    }

    private Layout lists(Layout.Lists l, Item item, int at, int[] adv) {
        final Spans s = l.spans;
        final int n = s.count;
        if (arrays[at] != null) {
            return array(l, arrays[at], at, adv);
        }
        switch (item) {
            case Item.At a -> {
                final int[] p = new int[n];
                Par.loop(n, (from, to) -> {
                    for (int i = from; i < to; i++) {
                        p[i] = s.lo(i) + place(a.place, s.length(i), i, n);
                    }
                });
                final Layout y = l.content.take(n == 1 ? Index.run(p[0], 1, 1) : Index.of(p));
                return go(n == 1 && at == 0 ? own(y) : y, at + 1, adv);
            }
            case Item.Range r -> {
                final long step = r.step == null ? 1 : r.step;
                if (step == 0) {
                    throw new IllegalArgumentException("a range of step 0 goes nowhere");
                }
                final Layout.Lists out = range(l, r, step);
                if (at + 1 == items.size()) {
                    return out;
                }
                final Layout.Lists p = out.packed();
                return new Layout.Lists(p.spans, go(p.content, at + 1, take(adv, adv == null ? null : p.spans.parents())), p.meta);
            }
            case Item.Of of -> {
                // an array with the shape of the lists: the same for each of them
                final Layout w = of.where;
                final Layout out = choose(l, new Layout.Lists(Spans.regular(1, w.length).take(Index.constant(0, n)), w));
                if (at + 1 == items.size()) {
                    return out;
                }
                if (adv != null) {
                    throw new IllegalArgumentException("an array of lists of places does not go with flat arrays of places before it: slice twice");
                }
                return below(out, w.type().most(), y -> go(y, at + 1, null));
            }
            case Item.Rest _ -> {
                // parts of different depths below: each passes over its own dimensions
                final Layout.Lists p = l.packed();
                return new Layout.Lists(p.spans, go(p.content, at, take(adv, adv == null ? null : p.spans.parents())), p.meta);
            }
            default -> throw new IllegalStateException(item.toString());
        }
    }

    /** An array of one element with the type of that element, not of all that it might have been. */
    static Layout own(Layout one) {
        Layout y = one.now();
        while (true) {
            if (y instanceof Layout.Options o && o.index.at(0) >= 0) {
                y = o.present().now();
            } else if (y instanceof Layout.Variants v) {
                y = v.contents.get(v.tags[0]).slice(v.index.at(0), v.index.at(0) + 1).now();
            } else {
                return y;
            }
        }
    }

    /** What is so many lists deep changed, the lists kept. */
    private static Layout below(Layout x, int lists, Layout.Change f) {
        if (lists == 0) {
            return f.of(x);
        }
        final Layout y = x.now();
        return switch (y) {
            case Layout.Lists l -> {
                final Layout.Lists p = l.packed();
                yield new Layout.Lists(p.spans, below(p.content, lists - 1, f), p.meta);
            }
            case Layout.Options o -> Layout.options(o.index.ranks(), below(o.present(), lists, f), o.meta);
            default -> y.map(c -> below(c, lists, f));
        };
    }

    private static int place(long asked, int length, int list, int lists) {
        return place(asked, 0, length, list, lists);
    }

    /** With the number of the first element; those before the first count from the end when it is 0, and are none when it is 1. */
    private static int place(long asked, int first, int length, int list, int lists) {
        final long p = asked < 0 && first == 0 ? asked + length : asked - first;
        if (p < 0 || p >= length) {
            // what counts from 1 in the program that asks is said so
            final int one = Broadcast.FIRST.isBound() ? 1 : 0;
            throw new IndexOutOfBoundsException((lists == 1 ? "the array" : "list " + (list + one)) + " has " + length
                + (length == 1 ? " element" : " elements") + ": none at " + (asked < 0 ? asked : asked + (first == 0 ? one : 0))
                + (lists == 1 ? "" : " (a range such as [:, :1] gives what there is, firsts gives a missing value)"));
        }
        return (int) p;
    }

    private static Layout.Lists range(Layout.Lists l, Item.Range r, long step) {
        final Spans s = l.spans;
        final int n = s.count;
        if (step == 1) {
            if (r.start == null && r.stop == null) {
                return l;
            }
            if (s.isRegular()) {
                final int a = first(r, step, s.size);
                final int m = many(r, step, s.size);
                if (n == 1) {
                    return new Layout.Lists(Spans.regular(1, m), l.content.slice(s.lo(0) + a, s.lo(0) + a + m), l.meta);
                }
            } else {
                final int[] lo = new int[n];
                final int[] hi = new int[n];
                Par.loop(n, (from, to) -> {
                    for (int i = from; i < to; i++) {
                        final int size = s.length(i);
                        lo[i] = s.lo(i) + first(r, step, size);
                        hi[i] = lo[i] + many(r, step, size);
                    }
                });
                return new Layout.Lists(Spans.ranges(lo, hi), l.content, l.meta);
            }
        }
        final Spans out;
        if (s.isRegular()) {
            out = Spans.regular(n, many(r, step, s.size));
        } else {
            final int[] m = new int[n];
            for (int i = 0; i < n; i++) {
                m[i] = many(r, step, s.length(i));
            }
            out = Spans.counts(m);
        }
        if (n == 1) {
            return new Layout.Lists(out, l.content.take(Index.run(s.lo(0) + first(r, step, s.length(0)), (int) step, out.total())), l.meta);
        }
        final int[] p = new int[out.total()];
        Par.loop(n, 1 << 12, (from, to) -> {
            for (int i = from; i < to; i++) {
                int e = s.lo(i) + first(r, step, s.length(i));
                for (int o = out.lo(i), end = out.hi(i); o < end; o++) {
                    p[o] = e;
                    e += (int) step;
                }
            }
        });
        return new Layout.Lists(out, l.content.take(Index.of(p)), l.meta);
    }

    /** Where a range starts in a list of a length, as Python reads it. */
    static int first(Item.Range r, long step, int length) {
        if (r.start == null) {
            return step > 0 ? 0 : length - 1;
        }
        final long a = r.start < 0 ? r.start + length : r.start;
        return step > 0 ? Math.clamp(a, 0, length) : Math.clamp(a, -1, length - 1);
    }

    static int many(Item.Range r, long step, int length) {
        final long a = first(r, step, length);
        long b;
        if (r.stop == null) {
            b = step > 0 ? length : -1;
        } else {
            b = r.stop < 0 ? r.stop + length : r.stop;
            b = step > 0 ? Math.clamp(b, 0, length) : Math.clamp(b, -1, length - 1);
        }
        return (int) Math.max(0, step > 0 ? Math.ceilDiv(b - a, step) : Math.ceilDiv(a - b, -step));
    }

    /** A flat array of places: a dimension of its own the first time, element by element with those before it after that. */
    private Layout array(Layout.Lists l, int[] places, int at, int[] adv) {
        final Spans s = l.spans;
        final int n = s.count;
        for (int i = 0; i < n && expects[at] >= 0; i++) {
            if (s.length(i) != expects[at]) {
                throw new IllegalArgumentException("a mask of " + expects[at] + " booleans for " + (n == 1 ? "an array" : "list " + i)
                    + " of " + s.length(i) + " elements");
            }
        }
        if (adv != null) {
            final int[] p = new int[n];
            for (int i = 0; i < n; i++) {
                p[i] = s.lo(i) + place(places[adv[i]], s.length(i), i, n);
            }
            return go(l.content.take(Index.of(p)), at + 1, adv);
        }
        final int[] p = new int[Math.multiplyExact(n, many)];
        final int[] j = new int[p.length];
        for (int i = 0, o = 0; i < n; i++) {
            for (int k = 0; k < many; k++, o++) {
                j[o] = k;
                p[o] = places[k] == NONE ? Index.NOWHERE : s.lo(i) + place(places[k], s.length(i), i, n);
            }
        }
        final Spans dims = Spans.regular(n, many);
        if (missing) {
            final Index to = Index.of(p);
            final Layout in = go(l.content.take(to.present()), at + 1, take(j, to.valid()));
            return new Layout.Lists(dims, Layout.options(to.ranks(), in));
        }
        return reshape(new Layout.Lists(dims, go(l.content.take(Index.of(p)), at + 1, j)));
    }


    // ------------------------------------------------------------------------------------------------------------------
    // Arrays with the shape of the lists they choose from
    // ------------------------------------------------------------------------------------------------------------------

    /** For each list of x, the elements that the list of w at the same place says: places, booleans, or lists of them. */
    static Layout choose(Layout x, Layout w) {
        return choose(x, w, 0, false);
    }

    private static Layout choose(Layout x, Layout w, int first, boolean array) {
        final Layout a = x.now();
        final Layout b = w.now();
        if (a.length != b.length) {
            throw new IllegalArgumentException(a.length + " lists to choose from and " + b.length + " lists of choices");
        }
        if (a instanceof Layout.Options || b instanceof Layout.Options) {
            final int n = a.length;
            final Index p = a instanceof Layout.Options o ? o.index : Index.identity(n);
            final Index q = b instanceof Layout.Options o ? o.index : Index.identity(n);
            final int[] r = new int[n];
            int k = 0;
            for (int i = 0; i < n; i++) {
                r[i] = p.at(i) >= 0 && q.at(i) >= 0 ? k++ : Index.NOWHERE;
            }
            final Index ranks = Index.of(r);
            final Index valid = ranks.valid();
            final Layout c = (a instanceof Layout.Options o ? o.content : a).take(p.take(valid));
            final Layout d = (b instanceof Layout.Options o ? o.content : b).take(q.take(valid));
            return Layout.options(ranks, choose(c, d, first, array));
        }
        if (a instanceof Layout.Fields r) {
            return r.with(r.contents.stream().map(c -> choose(c, b, first, array)).toList());
        }
        if (a instanceof Layout.Variants v) {
            final Layout.Variants p = v.packed();
            final List<Layout> c = new ArrayList<>();
            for (int t = 0; t < p.contents.size(); t++) {
                c.add(choose(p.contents.get(t), b.take(p.of(t)), first, array));
            }
            return Layout.variants(p.tags, p.index, c, p.meta);
        }
        if (!(a instanceof Layout.Lists l)) {
            throw new IllegalArgumentException("the choices go deeper than the lists of " + a.type().text());
        }
        if (!(b instanceof Layout.Lists c)) {
            throw new IllegalArgumentException("places are integers or booleans in lists, not " + b.type().text());
        }
        final Layout.Lists d = c.packed();
        final Layout in = d.content.now();
        final Layout bare = in instanceof Layout.Options o ? o.content.now() : in;
        if (bare instanceof Layout.Numbers n) {
            return n.column.type.isBool() ? mask(l, d, in) : places(l, d, in, first, array);
        }
        if (bare instanceof Layout.Nothing) {
            return new Layout.Lists(d.spans, in instanceof Layout.Options o ? Layout.options(o.index, l.content.slice(0, 0))
                : l.content.slice(0, 0), l.meta);
        }
        final int bad = l.spans.mismatch(d.spans);
        if (bad >= 0) {
            throw new IllegalArgumentException("list " + bad + " has " + l.spans.length(bad) + " lists, the choices " + d.spans.length(bad)
                + " for them");
        }
        return new Layout.Lists(d.spans, choose(l.elements(), in, first, false), l.meta);
    }

    /**
     * For each list along an axis, the element at the place given for it, or those that a list of places or of booleans says.
     * The lists may have all the same size or not: unlike between brackets, a table of places is never one for all of them.
     * One place, when {@code same}, is that of all lists. The first element of a list is at the place {@code first}, 0 or 1.
     */
    static Layout pick(Layout x, Layout where, boolean same, int axis, int first) {
        if (axis == 0) {
            final Layout one = pick(Axis.whole(x), same ? where : Axis.whole(where), false, 1, first, true);
            return same ? one : Axis.unwrap(one);
        }
        return pick(x, where, same, axis, first, false);
    }

    private static Layout pick(Layout x, Layout where, boolean same, int axis, int first, boolean array) {
        return Broadcast.run(List.of(x, where), new boolean[] {false, same}, Broadcast.Rules.LISTS, (y, depth) -> {
            if (depth < axis || y[0] instanceof Layout.Options || y[0] instanceof Layout.Variants || y[0] instanceof Layout.Fields
                || y[1] instanceof Layout.Options || y[1] instanceof Layout.Variants || y[0] instanceof Layout.Coded) {
                return null;
            }
            if (!(y[0] instanceof Layout.Lists l)) {
                throw y[0] instanceof Layout.Nothing ? new IllegalArgumentException("nothing to choose from") : Axis.tooDeep(axis, x.type());
            }
            if (!(y[1] instanceof Layout.Numbers n) || !n.column.type.isInteger()) {
                return new Layout[] {choose(l, y[1], first, array)};
            }
            final long[] v = n.column.longs();
            final int[] p = new int[l.length];
            Par.loop(p.length, 1 << 13, (from, to) -> {
                for (int i = from; i < to; i++) {
                    p[i] = l.spans.lo(i) + place(v[i], first, l.spans.length(i), i, array ? 1 : 2);
                }
            });
            return new Layout[] {l.content.take(Index.of(p))};
        }).layouts()[0];
    }

    private static Layout mask(Layout.Lists l, Layout.Lists w, Layout in) {
        final int bad = l.spans.mismatch(w.spans);
        if (bad >= 0) {
            throw new IllegalArgumentException("a mask of " + w.spans.length(bad) + " booleans for list " + bad + " of "
                + l.spans.length(bad) + " elements");
        }
        final Index known = in instanceof Layout.Options o ? o.index : null;
        final byte[] flags = ((Layout.Numbers) (in instanceof Layout.Options o ? o.content.now() : in)).column.flags();
        final Spans s = w.spans;
        final int n = s.count;
        final int[] o = new int[n + 1];
        Par.loop(n, 1 << 12, (from, to) -> {
            for (int i = from; i < to; i++) {
                int m = 0;
                for (int e = s.lo(i), end = s.hi(i); e < end; e++) {
                    final int p = known == null ? e : known.at(e);
                    m += p < 0 || flags[p] != 0 ? 1 : 0;
                }
                o[i + 1] = m;
            }
        });
        for (int i = 0; i < n; i++) {
            o[i + 1] += o[i];
        }
        final int[] p = new int[o[n]];
        Par.loop(n, 1 << 12, (from, to) -> {
            for (int i = from; i < to; i++) {
                int k = o[i];
                final int shift = l.spans.lo(i) - s.lo(i);
                for (int e = s.lo(i), end = s.hi(i); e < end; e++) {
                    final int q = known == null ? e : known.at(e);
                    if (q < 0) {
                        p[k++] = Index.NOWHERE;
                    } else if (flags[q] != 0) {
                        p[k++] = e + shift;
                    }
                }
            }
        });
        final Layout out = known == null ? l.content.take(Index.of(p)) : Layout.options(Index.of(p), l.content);
        return new Layout.Lists(Spans.offsets(o), out, l.meta);
    }

    private static Layout places(Layout.Lists l, Layout.Lists w, Layout in, int first, boolean array) {
        final Index known = in instanceof Layout.Options o ? o.index : null;
        final Column c = ((Layout.Numbers) (in instanceof Layout.Options o ? o.content.now() : in)).column;
        if (!c.type.isInteger()) {
            throw new IllegalArgumentException("places are integers or booleans, not " + c.type.name());
        }
        final long[] v = c.longs();
        final int[] p = new int[w.content.length];
        Par.loop(w.length, 1 << 12, (from, to) -> {
            for (int i = from; i < to; i++) {
                final int lo = l.spans.lo(i);
                final int size = l.spans.length(i);
                for (int e = w.spans.lo(i), end = w.spans.hi(i); e < end; e++) {
                    final int q = known == null ? e : known.at(e);
                    p[e] = q < 0 ? Index.NOWHERE : lo + place(v[q], first, size, i, array ? 1 : 2);
                }
            }
        });
        return new Layout.Lists(w.spans, known == null ? l.content.take(Index.of(p)) : Layout.options(Index.of(p), l.content), l.meta);
    }
}
