package com.sphere.core.sheaf;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Derivatives by going back over what computed a number: each column knows its operands and how its adjoint (how much the
 * answer moves when it does) gives theirs. The adjoints are computed with the same operations as the numbers, so they are
 * fused as they are, and are columns whose own derivatives can be taken.
 *
 * <p>Lists bring one rule only: reading a column at the places of a map, whose adjoint is adding back at those places.
 * Slices, masks, joins, the numbers repeated for each element of a list and the largest of a group are all that map; a sum
 * over groups is the other way round.
 */
final class Grad {

    private Grad() {
    }

    static boolean traced(Column... columns) {
        for (Column c : columns) {
            if (c.trace != null) {
                return true;
            }
        }
        return false;
    }

    static boolean traced(List<Column> columns) {
        for (Column c : columns) {
            if (c.trace != null) {
                return true;
            }
        }
        return false;
    }

    /** What is added at the same place added up; what no place receives is 0. */
    static Column scatter(Column adjoint, Index index, int length) {
        if (index.isIdentity(length)) {
            return adjoint;
        }
        final int[] offsets = new int[length + 1];
        for (int i = 0; i < index.length; i++) {
            final int p = index.at(i);
            if (p >= 0) {
                offsets[p + 1]++;
            }
        }
        for (int i = 0; i < length; i++) {
            offsets[i + 1] += offsets[i];
        }
        final int[] order = new int[offsets[length]];
        final int[] next = java.util.Arrays.copyOf(offsets, length);
        for (int i = 0; i < index.length; i++) {
            final int p = index.at(i);
            if (p >= 0) {
                order[next[p]++] = i;
            }
        }
        return Reduce.sum(adjoint.take(Index.of(order)), Spans.offsets(offsets)).cast(adjoint.type);
    }

    static void record(Op op, Column[] args, Column out) {
        if (out.type.isDiscrete()) {
            return;
        }
        if (out.type.isComplex()) {
            throw new IllegalArgumentException("derivatives are taken of real numbers: " + op.name + " is given complex ones");
        }
        final Column.Pull p = pull(op, args, out);
        if (p != null) {
            out.trace = new Column.Trace(List.of(args), p);
        }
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

    private static Column neg(Column a) {
        return Calc.apply(Op.NEGATIVE, a);
    }

    private static Column f(Op op, Column a) {
        return Calc.apply(op, a);
    }

    private static Column by(Column a, double number) {
        return Calc.over(Op.MULTIPLY, a, number);
    }

    private static Column plus(Column a, double number) {
        return Calc.over(Op.ADD, a, number);
    }

    private static Column zero(Column like) {
        return Column.fill(like.type, 0, like.length);
    }

    /** How the adjoint of an answer gives those of the operands; null when it does not depend smoothly on any. */
    private static Column.Pull pull(Op op, Column[] in, Column out) {
        final Column a = in[0];
        final Column b = in.length > 1 ? in[1] : null;
        final double ln2 = Math.log(2);
        return switch (op.name) {
            case "add" -> g -> new Column[] {g, g};
            case "subtract", "delta_phi" -> g -> new Column[] {g, neg(g)};
            case "multiply" -> g -> new Column[] {mul(g, b), mul(g, a)};
            case "divide" -> g -> {
                final Column q = div(g, b);
                return new Column[] {q, b.trace == null ? null : neg(mul(q, out))};
            };
            case "power", "float_power" -> g -> new Column[] {
                a.trace == null ? null : mul(g, Calc.choose(Calc.over(Op.EQUAL, b, 0), zero(a), mul(b, Calc.apply(op, a, plus(b, -1))))),
                b.trace == null ? null : mul(g, mul(out, Calc.choose(Calc.over(Op.EQUAL, a, 0), zero(a), f(Op.LOG, a))))};
            case "negative" -> g -> new Column[] {neg(g)};
            case "positive", "fraction" -> g -> new Column[] {g};
            case "absolute" -> g -> new Column[] {mul(g, f(Op.SIGN, a))};
            case "square" -> g -> new Column[] {mul(g, by(a, 2))};
            case "reciprocal" -> g -> new Column[] {neg(mul(g, mul(out, out)))};
            case "sqrt" -> g -> new Column[] {div(g, by(out, 2))};
            case "cbrt" -> g -> new Column[] {div(g, by(mul(out, out), 3))};
            case "hypot" -> g -> {
                final Column q = div(g, Calc.choose(Calc.over(Op.EQUAL, out, 0), Column.fill(out.type, 1, out.length), out));
                return new Column[] {mul(q, a), mul(q, b)};
            };
            case "exp" -> g -> new Column[] {mul(g, out)};
            case "exp2" -> g -> new Column[] {by(mul(g, out), ln2)};
            case "expm1" -> g -> new Column[] {mul(g, f(Op.EXP, a))};
            case "log" -> g -> new Column[] {div(g, a)};
            case "log2" -> g -> new Column[] {div(g, by(a, ln2))};
            case "log10" -> g -> new Column[] {div(g, by(a, Math.log(10)))};
            case "log1p" -> g -> new Column[] {div(g, plus(a, 1))};
            case "logaddexp" -> g -> new Column[] {mul(g, f(Op.EXP, sub(a, out))), mul(g, f(Op.EXP, sub(b, out)))};
            case "logaddexp2" -> g -> new Column[] {mul(g, f(Op.EXP2, sub(a, out))), mul(g, f(Op.EXP2, sub(b, out)))};
            case "sin" -> g -> new Column[] {mul(g, f(Op.COS, a))};
            case "cos" -> g -> new Column[] {neg(mul(g, f(Op.SIN, a)))};
            case "tan" -> g -> new Column[] {mul(g, plus(mul(out, out), 1))};
            case "arcsin" -> g -> new Column[] {div(g, f(Op.SQRT, plus(neg(mul(a, a)), 1)))};
            case "arccos" -> g -> new Column[] {neg(div(g, f(Op.SQRT, plus(neg(mul(a, a)), 1))))};
            case "arctan" -> g -> new Column[] {div(g, plus(mul(a, a), 1))};
            case "arctan2" -> g -> {
                final Column q = div(g, add(mul(a, a), mul(b, b)));
                return new Column[] {mul(q, b), neg(mul(q, a))};
            };
            case "sinh" -> g -> new Column[] {mul(g, f(Op.COSH, a))};
            case "cosh" -> g -> new Column[] {mul(g, f(Op.SINH, a))};
            case "tanh" -> g -> new Column[] {mul(g, plus(neg(mul(out, out)), 1))};
            case "arcsinh" -> g -> new Column[] {div(g, f(Op.SQRT, plus(mul(a, a), 1)))};
            case "arccosh" -> g -> new Column[] {div(g, f(Op.SQRT, plus(mul(a, a), -1)))};
            case "arctanh" -> g -> new Column[] {div(g, plus(neg(mul(a, a)), 1))};
            case "degrees" -> g -> new Column[] {f(Op.DEGREES, g)};
            case "radians" -> g -> new Column[] {f(Op.RADIANS, g)};
            case "mantissa" -> g -> new Column[] {Calc.apply(Op.LDEXP, g, neg(f(Op.EXPONENT, a)))};
            case "ldexp" -> g -> new Column[] {Calc.apply(Op.LDEXP, g, b), b.trace == null ? null : by(mul(g, out), ln2)};
            case "copysign" -> g -> new Column[] {mul(g, mul(f(Op.SIGN, a), f(Op.SIGN, out))), null};
            case "nextafter" -> g -> new Column[] {g, null};
            case "erf" -> g -> new Column[] {by(mul(g, f(Op.EXP, neg(mul(a, a)))), 2 / Math.sqrt(Math.PI))};
            case "erfc" -> g -> new Column[] {by(mul(g, f(Op.EXP, neg(mul(a, a)))), -2 / Math.sqrt(Math.PI))};
            case "lgamma" -> g -> new Column[] {mul(g, f(Op.DIGAMMA, a))};
            case "gamma" -> g -> new Column[] {mul(g, mul(out, f(Op.DIGAMMA, a)))};
            case "digamma" -> g -> new Column[] {mul(g, f(Op.TRIGAMMA, a))};
            case "trigamma" -> g -> new Column[] {mul(g, Calc.apply(Op.POLYGAMMA, Column.fill(a.type, 2, a.length), a))};
            case "polygamma" -> g -> new Column[] {null, b.trace == null ? null : mul(g, Calc.apply(Op.POLYGAMMA, plus(a, 1), b))};
            case "maximum", "fmax" -> g -> share(g, a, b);
            case "minimum", "fmin" -> g -> share(g, b, a);
            case "remainder" -> g -> new Column[] {g, b.trace == null ? null : neg(mul(g, f(Op.FLOOR, div(a, b))))};
            case "fmod" -> g -> new Column[] {g, b.trace == null ? null : neg(mul(g, f(Op.TRUNC, div(a, b))))};
            case "choose" -> g -> new Column[] {null, Calc.choose(a, g, zero(g)), Calc.choose(a, zero(g), g)};
            case "floor", "ceil", "trunc", "rint", "sign", "floor_divide", "heaviside", "spacing", "exponent" -> null;
            default -> throw new IllegalArgumentException("the derivative of " + op.name + " is not known here");
        };
    }

    /** The adjoint to the first of two where the one is larger than the other, to the second elsewhere; half to each when equal. */
    private static Column[] share(Column g, Column larger, Column other) {
        final Column half = by(g, 0.5);
        final Column tie = Calc.apply(Op.EQUAL, larger, other);
        final Column first = Calc.apply(Op.GREATER, larger, other);
        return new Column[] {Calc.choose(tie, half, Calc.choose(first, g, zero(g))),
            Calc.choose(tie, half, Calc.choose(first, zero(g), g))};
    }

    /**
     * How much an answer moves with each of the variables: the adjoints, given that of the answer, a sum over its numbers
     * weighted by it. A variable the answer does not depend on has zeros.
     */
    static Column[] back(List<Column> answers, List<Column> seeds, List<Column> variables) {
        final Map<Column, Column> adjoints = new IdentityHashMap<>();
        final List<Column> order = new ArrayList<>();
        final Map<Column, Boolean> seen = new IdentityHashMap<>();
        for (int i = 0; i < answers.size(); i++) {
            final Column out = answers.get(i);
            if (out.trace == null) {
                continue;
            }
            final Column seed = seeds.get(i);
            adjoints.merge(out, seed, Grad::add);
            sort(out, seen, order);
        }
        for (int i = order.size() - 1; i >= 0; i--) {
            final Column c = order.get(i);
            final Column g = adjoints.get(c);
            if (g == null || c.trace.pull() == null) {
                continue;
            }
            final Column[] to = c.trace.pull().back(g);
            final List<Column> from = c.trace.from();
            for (int k = 0; k < to.length; k++) {
                final Column x = from.get(k);
                if (to[k] != null && x.trace != null) {
                    adjoints.merge(x, to[k].cast(x.type), Grad::add);
                }
            }
        }
        final Column[] out = new Column[variables.size()];
        for (int i = 0; i < out.length; i++) {
            final Column v = variables.get(i);
            final Column g = adjoints.get(v);
            out[i] = g == null ? zero(v) : g;
        }
        return out;
    }

    /** Operands before what is made of them, without recursion: an expression may be thousands of operations deep. */
    private static void sort(Column root, Map<Column, Boolean> seen, List<Column> order) {
        final Deque<Column> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            final Column c = stack.peek();
            final Boolean done = seen.get(c);
            if (done == null) {
                seen.put(c, Boolean.FALSE);
                for (Column x : c.trace.from()) {
                    if (x.trace != null && seen.get(x) == null) {
                        stack.push(x);
                    }
                }
            } else {
                stack.pop();
                if (!done) {
                    seen.put(c, Boolean.TRUE);
                    order.add(c);
                }
            }
        }
    }
}
