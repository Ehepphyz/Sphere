package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Derivatives of functions of whole arrays, whatever lists and records are in them. A derivative is computed with the same
 * operations as anything else, so it has derivatives in turn; how an answer moves along a direction is the derivative of the
 * derivative with respect to its weights, and needs nothing of its own.
 */
final class Derive {

    private Derive() {
    }

    /** The same elements in lists end to end, each number in reach once; nothing is computed. */
    private static Layout tight(Layout x) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Lists l -> {
                final Layout.Lists p = l.packed();
                yield new Layout.Lists(p.spans, tight(p.content), p.meta);
            }
            case Layout.Options o -> Layout.options(o.index.ranks(), tight(o.present()), o.meta);
            case Layout.Variants v -> v.packed().map(Derive::tight);
            case Layout.Coded c -> tight(c.decoded());
            default -> y.map(Derive::tight);
        };
    }

    /** Another column in place of each one, in an order that is always the same. */
    private static Layout columns(Layout x, UnaryOperator<Column> f) {
        final Layout y = x.now();
        return y instanceof Layout.Numbers n ? new Layout.Numbers(f.apply(n.column), n.meta) : y.map(c -> columns(c, f));
    }

    /** Whether something can be derived with respect to it. */
    private static boolean moves(Column c) {
        return !c.type.isBool() && !c.type.isTime() && !c.type.isComplex();
    }

    /** An array whose numbers are variables, which still know the ones they are copies of. */
    private static Sheaf vary(Sheaf x, List<Column> variables) {
        return x.with(columns(tight(x.layout()), c -> {
            if (!moves(c)) {
                return c;
            }
            final Column from = c.cast(c.type.floating());
            final Column v = from.variable();
            if (from.trace != null) {
                v.trace = new Column.Trace(List.of(from), g -> new Column[] {g});
            }
            variables.add(v);
            return v;
        }), x.isSingle(), x.axes());
    }

    private static List<Column> answers(Sheaf out) {
        final List<Column> all = new ArrayList<>();
        columns(tight(out.layout()), c -> {
            if (!c.type.isDiscrete()) {
                all.add(c);
            }
            return c;
        });
        if (all.isEmpty()) {
            throw new IllegalArgumentException("the function gives no real number to derive: " + out.typeText());
        }
        return all;
    }

    private static List<Column> ones(List<Column> x) {
        return x.stream().map(c -> Column.fill(c.type, 1.0, c.length)).toList();
    }

    /** The arrays with other numbers where the variables were, zeros where nothing can move. */
    private static List<Object> filled(List<Sheaf> like, Column[] by) {
        final int[] at = {0};
        final List<Object> out = new ArrayList<>();
        for (Sheaf x : like) {
            out.add(x.with(columns(x.layout(), c -> moves(c) ? by[at[0]++] : Column.fill(DType.FLOAT64, 0.0, c.length)), x.isSingle(), x.axes()));
        }
        return out;
    }

    static Object grad(Lang.Function f, List<Sheaf> arrays, boolean value) {
        final List<Column> variables = new ArrayList<>();
        final List<Sheaf> in = new ArrayList<>();
        for (Sheaf a : arrays) {
            in.add(vary(a, variables));
        }
        final Sheaf out = Sheaf.of(f.call(List.copyOf(in), Map.of()));
        final List<Column> y = answers(out);
        final List<Object> g = filled(in, Grad.back(y, ones(y), variables));
        final Object all = g.size() == 1 ? g.get(0) : new Layout.Tuple(g);
        return value ? new Layout.Tuple(List.of(out, all)) : all;
    }

    /** The answer's own shape, holding how much each of its numbers moves when the arrays move along the directions. */
    static Object along(Lang.Function f, List<Sheaf> arrays, List<Sheaf> directions) {
        if (arrays.size() != directions.size()) {
            throw new IllegalArgumentException(arrays.size() + " arrays and " + directions.size() + " directions");
        }
        final List<Column> variables = new ArrayList<>();
        final List<Sheaf> in = new ArrayList<>();
        final List<Column> moves = new ArrayList<>();
        for (int i = 0; i < arrays.size(); i++) {
            in.add(vary(arrays.get(i), variables));
            columns(tight(directions.get(i).layout()), c -> {
                if (moves(c)) {
                    moves.add(c);
                }
                return c;
            });
        }
        if (moves.size() != variables.size()) {
            throw new IllegalArgumentException("a direction has the shape of its array");
        }
        final Sheaf out = Sheaf.of(f.call(List.copyOf(in), Map.of()));
        final Layout tight = tight(out.layout());
        final List<Column> y = answers(out);
        // the derivatives as a function of the weights of the answers: how they change with them is what is asked for
        final List<Column> weights = new ArrayList<>();
        for (Column c : y) {
            weights.add(Column.fill(c.type, 0.0, c.length).variable());
        }
        final Column[] g = Grad.back(y, weights, variables);
        final List<Column> dots = new ArrayList<>();
        for (int i = 0; i < g.length; i++) {
            if (g[i].length != moves.get(i).length) {
                throw new IllegalArgumentException("a direction has the shape of its array");
            }
            dots.add(Calc.apply(Op.MULTIPLY, g[i], moves.get(i).cast(g[i].type)));
        }
        final Column[] d = Grad.back(dots, ones(dots), weights);
        final int[] at = {0};
        return out.with(columns(tight, c -> c.type.isDiscrete() ? c : d[at[0]++]), out.isSingle(), out.axes());
    }
}
