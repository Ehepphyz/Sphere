package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Arrays of different shapes brought to the same places: a number beside a list goes with each of its elements, a list of
 * one size 1 beside another repeats its element, what is missing on one side is missing in the answer. The walk goes down
 * all of them at once until what is to be done can be, and puts the answers back in the lists it went through.
 */
final class Broadcast {

    /** What is to be done with parts of the same length, {@code depth} dimensions down (1 at the top); null to go further. */
    interface Action {
        Layout[] of(Layout[] x, int depth);
    }

    /**
     * Whether arrays without lists of different lengths go together from their first dimensions too, as those of Julia do and
     * arrays with such lists always; NumPy begins with the last. It holds for what is computed for a program that asks for it.
     */
    static final ScopedValue<Boolean> FIRST = ScopedValue.newInstance();

    /** Which operands may be repeated: numbers beside lists, and dimensions of one element. */
    record Rules(boolean repeatOuter, boolean repeatOnes) {
        static final Rules ALL = new Rules(true, true);
        /** The lists of one beside those of the other, or one number beside a list. */
        static final Rules LISTS = new Rules(true, false);
    }

    private final Rules rules;
    private final Action action;

    private Broadcast(Rules rules, Action action) {
        this.rules = rules;
        this.action = action;
    }

    /** Of arrays as they are: the first dimension of each is that of an array. */
    static Layout[] together(List<Layout> x, Action action) {
        return run(x, null, Rules.ALL, action).layouts;
    }

    /** The answers, and whether they are one element each rather than arrays. */
    record Answer(Layout[] layouts, boolean single) {
    }

    /** With some operands that are one element each (arrays of one, marked so), which go with everything. */
    static Answer run(List<Layout> operands, boolean[] single, Rules rules, Action action) {
        final int k = operands.size();
        final Layout[] x = new Layout[k];
        boolean dense = true;
        int deepest = 0;
        boolean all = true;
        for (int i = 0; i < k; i++) {
            x[i] = operands.get(i).now();
            if (single != null && single[i]) {
                continue;
            }
            all = false;
            final Type t = x[i].type();
            dense &= t.isDense();
            deepest = Math.max(deepest, t.most());
        }
        final Broadcast b = new Broadcast(rules, action);
        if (all) {
            return new Answer(b.go(x, 0), true);
        }
        if (dense && rules.repeatOnes && !FIRST.isBound()) {
            // arrays of numbers without a list among them go together from their last dimensions, as NumPy's do
            for (int i = 0; i < k; i++) {
                if (single == null || !single[i]) {
                    for (int d = x[i].type().most(); d < deepest; d++) {
                        x[i] = new Layout.Lists(Spans.regular(1, x[i].length), x[i]);
                    }
                }
            }
        }
        int n = -1;
        int first = 0;
        for (int i = 0; i < k; i++) {
            if ((single == null || !single[i]) && (n < 0 || n == 1 && rules.repeatOnes)) {
                n = x[i].length;
                first = i;
            }
        }
        for (int i = 0; i < k; i++) {
            if (single != null && single[i] || x[i].length != n && x[i].length == 1 && rules.repeatOnes) {
                x[i] = x[i].take(Index.constant(0, n));
            } else if (x[i].length != n) {
                throw new IllegalArgumentException("arrays of " + n + " and " + x[i].length + " elements do not go together (operands "
                    + (first + 1) + " and " + (i + 1) + ")");
            }
        }
        return new Answer(b.go(x, 1), false);
    }

    /** From arrays that go together already, for an action that brings them into another form first. */
    static Layout[] goOn(Layout[] x, int depth, Action action) {
        return new Broadcast(Rules.ALL, action).go(x, depth);
    }

    private Layout[] go(Layout[] in, int depth) {
        final Layout[] x = new Layout[in.length];
        boolean variants = false;
        boolean options = false;
        boolean lists = false;
        boolean records = false;
        boolean coded = false;
        for (int i = 0; i < x.length; i++) {
            x[i] = in[i].now();
            variants |= x[i] instanceof Layout.Variants;
            options |= x[i] instanceof Layout.Options;
            lists |= x[i] instanceof Layout.Lists;
            records |= x[i] instanceof Layout.Fields;
            coded |= x[i] instanceof Layout.Coded;
        }
        final Layout[] done = action.of(x, depth);
        if (done != null) {
            return done;
        }
        if (variants) {
            return variants(x, depth);
        }
        if (options) {
            return options(x, depth);
        }
        if (lists) {
            return lists(x, depth);
        }
        if (coded) {
            for (int i = 0; i < x.length; i++) {
                x[i] = x[i] instanceof Layout.Coded c ? c.decoded() : x[i];
            }
            return go(x, depth);
        }
        if (records) {
            return records(x, depth);
        }
        final List<String> t = new ArrayList<>();
        for (Layout y : x) {
            t.add(y.type().text());
        }
        throw new IllegalArgumentException("nothing to do with " + String.join(" and ", t));
    }

    /** The elements of each combination of types together. */
    private Layout[] variants(Layout[] in, int depth) {
        final Layout[] x = in.clone();
        for (int i = 0; i < x.length; i++) {
            if (x[i] instanceof Layout.Variants v) {
                x[i] = Merge.simplify(v);
                if (!(x[i] instanceof Layout.Variants)) {
                    return go(x, depth);
                }
            }
        }
        final int n = x[0].length;
        final int[] code = new int[n];
        int many = 1;
        for (Layout y : x) {
            if (y instanceof Layout.Variants v) {
                for (int i = 0; i < n; i++) {
                    code[i] += many * v.tags[i];
                }
                many = Math.multiplyExact(many, v.contents.size());
            }
        }
        final int[] tag = new int[many];
        Arrays.fill(tag, -1);
        int kinds = 0;
        for (int c : code) {
            if (tag[c] < 0) {
                tag[c] = kinds++;
            }
        }
        if (n == 0) {
            // no element says which combination: the first will do for a type
            tag[0] = kinds++;
        }
        final byte[] tags = new byte[n];
        final int[] index = new int[n];
        final int[] next = new int[kinds];
        for (int i = 0; i < n; i++) {
            tags[i] = (byte) tag[code[i]];
            index[i] = next[tags[i]]++;
        }
        Layout[][] out = null;
        for (int c = 0; c < many; c++) {
            if (tag[c] < 0) {
                continue;
            }
            final int[] places = new int[next[tag[c]]];
            for (int i = 0, k = 0; i < n; i++) {
                if (code[i] == c) {
                    places[k++] = i;
                }
            }
            final Index at = Index.of(places);
            final Layout[] y = new Layout[x.length];
            int rest = c;
            for (int i = 0; i < y.length; i++) {
                if (x[i] instanceof Layout.Variants v) {
                    y[i] = v.contents.get(rest % v.contents.size()).take(v.index.take(at));
                    rest /= v.contents.size();
                } else {
                    y[i] = x[i].take(at);
                }
            }
            final Layout[] r = go(y, depth);
            if (out == null) {
                out = new Layout[r.length][kinds];
            }
            for (int o = 0; o < r.length; o++) {
                out[o][tag[c]] = r[o];
            }
        }
        final Layout[] all = new Layout[out.length];
        for (int o = 0; o < all.length; o++) {
            final Layout v = Layout.variants(tags, Index.of(index), List.of(out[o]), Meta.NONE);
            all[o] = v instanceof Layout.Variants u ? Merge.simplify(u) : v;
        }
        return all;
    }

    /** Only the places where nothing is missing. */
    private Layout[] options(Layout[] x, int depth) {
        final int n = x[0].length;
        Index only = null;
        int many = 0;
        for (Layout y : x) {
            if (y instanceof Layout.Options o) {
                only = o.index;
                many++;
            }
        }
        final Index valid;
        final Index ranks;
        if (many == 1) {
            valid = only.valid();
            ranks = only.ranks();
        } else {
            final int[] r = new int[n];
            int k = 0;
            for (int i = 0; i < n; i++) {
                boolean here = true;
                for (Layout y : x) {
                    here &= !(y instanceof Layout.Options o) || o.index.at(i) >= 0;
                }
                r[i] = here ? k++ : Index.NOWHERE;
            }
            ranks = Index.of(r);
            valid = ranks.valid();
        }
        final Layout[] y = new Layout[x.length];
        for (int i = 0; i < y.length; i++) {
            y[i] = x[i] instanceof Layout.Options o ? o.content.take(o.index.take(valid)) : x[i].take(valid);
        }
        final Layout[] r = go(y, depth);
        for (int o = 0; o < r.length; o++) {
            r[o] = Layout.options(ranks, r[o]);
        }
        return r;
    }

    private Layout[] lists(Layout[] x, int depth) {
        Spans shape = null;
        int from = -1;
        for (int i = 0; i < x.length; i++) {
            if (x[i] instanceof Layout.Lists l) {
                final boolean better = shape == null || rules.repeatOnes && shape.size == 1 && l.spans.size != 1
                    || shape.isRegular() && !l.spans.isRegular() && shape.size != 1;
                if (better) {
                    shape = l.spans;
                    from = i;
                }
            }
        }
        final Spans to = shape.packed();
        final Layout[] y = new Layout[x.length];
        Meta m = null;
        for (int i = 0; i < y.length; i++) {
            if (x[i] instanceof Layout.Lists l) {
                m = m == null ? l.meta : Meta.common(m, l.meta);
                if (rules.repeatOnes && l.spans.size == 1 && shape.size != 1) {
                    final Index p = to.parents();
                    final Index e = l.spans.elements();
                    y[i] = l.content.take(e.isIdentity(l.content.length) ? p : e.take(p));
                    continue;
                }
                final int bad = l.spans.mismatch(shape);
                if (bad >= 0) {
                    throw new IllegalArgumentException("the lists do not line up: list " + bad + " has " + shape.length(bad)
                        + " elements in operand " + (from + 1) + " and " + l.spans.length(bad) + " in operand " + (i + 1));
                }
                y[i] = l.content.take(l.spans.elements());
            } else {
                if (!rules.repeatOuter) {
                    throw new IllegalArgumentException("operand " + (i + 1) + " has no lists there, and may not be repeated");
                }
                y[i] = x[i].take(to.parents());
            }
        }
        final Layout[] r = go(y, depth + 1);
        for (int o = 0; o < r.length; o++) {
            r[o] = new Layout.Lists(to, r[o], m);
        }
        return r;
    }

    /** Field by field, records of the same fields together and anything else with each. */
    private Layout[] records(Layout[] x, int depth) {
        Layout.Fields shape = null;
        for (Layout y : x) {
            if (y instanceof Layout.Fields f) {
                if (shape == null) {
                    shape = f;
                } else if (f.contents.size() != shape.contents.size() || f.isTuple() != shape.isTuple()
                    || !f.isTuple() && !f.names.containsAll(shape.names)) {
                    throw new IllegalArgumentException("records of different fields do not go together: " + shape.type().text() + " and "
                        + f.type().text());
                }
            }
        }
        final int fields = shape.contents.size();
        Layout[][] out = null;
        for (int k = 0; k < fields; k++) {
            final Layout[] y = new Layout[x.length];
            for (int i = 0; i < y.length; i++) {
                y[i] = x[i] instanceof Layout.Fields f ? f.contents.get(f.find(shape.name(k))) : x[i];
            }
            final Layout[] r = go(y, depth);
            if (out == null) {
                out = new Layout[r.length][fields];
            }
            for (int o = 0; o < r.length; o++) {
                out[o][k] = r[o];
            }
        }
        if (out == null) {
            return new Layout[] {shape};
        }
        final Layout[] all = new Layout[out.length];
        for (int o = 0; o < all.length; o++) {
            all[o] = shape.with(List.of(out[o]));
        }
        return all;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What is done
    // ------------------------------------------------------------------------------------------------------------------

    /** Whether there is no list in it before a record. */
    static boolean isLeaf(Layout x) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Lists _ -> false;
            case Layout.Options o -> isLeaf(o.content);
            case Layout.Variants v -> v.contents.stream().allMatch(Broadcast::isLeaf);
            default -> true;
        };
    }

    /** The operands as they are, repeated as needed. */
    static Action same(int limit) {
        return (x, depth) -> {
            if (limit > 0 && depth == limit || limit <= 0 && Arrays.stream(x).allMatch(Broadcast::isLeaf)) {
                return x.clone();
            }
            return null;
        };
    }

    /** An operation on numbers, and on what else it has a meaning for. */
    static Action numbers(Op op) {
        return (x, depth) -> {
            final Layout known = Behaviors.operator(op, x);
            if (known != null) {
                return new Layout[] {known};
            }
            boolean text = false;
            boolean numbers = true;
            for (int i = 0; i < x.length; i++) {
                if (x[i] instanceof Layout.Coded c && c.dictionary.now() instanceof Layout.Numbers) {
                    // codes of numbers are the numbers
                    final Layout[] y = x.clone();
                    y[i] = c.decoded();
                    return goOn(y, depth, numbers(op));
                }
            }
            for (Layout y : x) {
                text |= y instanceof Layout.Text || y instanceof Layout.Coded;
                numbers &= y instanceof Layout.Numbers || y instanceof Layout.Nothing;
            }
            if (numbers) {
                final Column[] c = new Column[x.length];
                for (int i = 0; i < c.length; i++) {
                    c[i] = x[i] instanceof Layout.Numbers n ? n.column : Column.of(new double[0]);
                }
                Meta m = x[0].meta;
                for (Layout y : x) {
                    m = Meta.common(m, y.meta);
                }
                return new Layout[] {new Layout.Numbers(Calc.apply(op, c), m)};
            }
            if (text && x.length == 2) {
                final Layout r = Strings.operator(op, x[0], x[1]);
                return r == null ? null : new Layout[] {r};
            }
            return null;
        };
    }

    /** Any function of columns, for operations that are not one of {@link Op}. */
    static Action columns(String name, java.util.function.Function<Column[], Column> f) {
        return (x, depth) -> {
            final Column[] c = new Column[x.length];
            for (int i = 0; i < c.length; i++) {
                if (x[i] instanceof Layout.Text) {
                    throw new IllegalArgumentException("no " + name + " of text");
                }
                if (!(x[i] instanceof Layout.Numbers) && !(x[i] instanceof Layout.Nothing)) {
                    return null;
                }
                c[i] = x[i] instanceof Layout.Numbers n ? n.column : Column.of(new double[0]);
            }
            return new Layout[] {new Layout.Numbers(f.apply(c), x[0].meta)};
        };
    }
}
