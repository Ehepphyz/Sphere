package com.sphere.core.sheaf;

/**
 * Operations on columns of the same length: the types they are computed in and give, dates and durations among them, and
 * the trace the derivatives follow. What is given is not computed yet ({@link Column}).
 */
final class Calc {

    private Calc() {
    }

    static Column apply(Op op, Column... args) {
        for (Column a : args) {
            if (a.type.isTime()) {
                return Times.apply(op, args);
            }
        }
        if (op == Op.CHOOSE) {
            return choose(args[0], args[1], args[2]);
        }
        final DType common = common(args);
        if (common.isComplex()) {
            if (op == Op.ABSOLUTE) {
                return part(Op.MODULUS, args[0]);
            }
            if (!op.complex && op.rule != Op.Rule.ASK && op.rule != Op.Rule.PART && op.rule != Op.Rule.LOGIC) {
                throw new IllegalArgumentException(op.name + " is not defined for complex numbers");
            }
        }
        DType in = op.rule == Op.Rule.FLOAT && args.length == 2 ? floating(args) : op.computesIn(common);
        Op used = op;
        if (in.isBool()) {
            used = op == Op.INVERT ? Op.LOGICAL_NOT : op;
            if (op == Op.NEGATIVE || op == Op.SUBTRACT) {
                throw new IllegalArgumentException(op.name + " is not defined for booleans: use '~' for not, '^' for one or the"
                    + " other, or make them integers");
            }
            if (op == Op.POWER || op == Op.FLOOR_DIVIDE || op == Op.REMAINDER || op == Op.SQUARE) {
                in = DType.INT8;
            }
        }
        if (op == Op.POWER && in.isInteger() && args[1].node() instanceof Column.Node.Fill f
            && (args[1].type.isDiscrete() ? f.whole() : f.re()) < 0) {
            // an integer to a negative power is a real number, and is computed as one
            in = DType.FLOAT64;
        }
        if (op == Op.CONJUGATE && !in.isComplex() || op == Op.ABSOLUTE && in.isUnsigned()
            || in.isDiscrete() && (op == Op.FLOOR || op == Op.CEIL || op == Op.TRUNC || op == Op.RINT)) {
            used = Op.POSITIVE;
        }
        if (in.isDiscrete() && (op == Op.FMAX || op == Op.FMIN)) {
            used = op == Op.FMAX ? Op.MAXIMUM : Op.MINIMUM;
        }
        if (op == Op.SIGN && in.isUnsigned()) {
            return over(Op.NOT_EQUAL, args[0], Column.literal(0)).cast(in);
        }
        final Column[] cast = new Column[args.length];
        for (int i = 0; i < args.length; i++) {
            cast[i] = args[i].cast(in);
        }
        final Column out = Column.apply(used, in, used.gives(in), cast);
        if (Grad.traced(cast)) {
            Grad.record(used, cast, out);
        }
        return out;
    }

    /** The common type of operands, a number written in the program taking the type of the columns beside it. */
    static DType common(Column... args) {
        DType t = null;
        for (Column a : args) {
            if (!a.literal) {
                t = t == null ? a.type : DType.common(t, a.type);
            }
        }
        final boolean columns = t != null;
        for (Column a : args) {
            if (a.literal) {
                t = t == null ? a.type : columns ? DType.commonWithLiteral(t, a.type) : DType.common(t, a.type);
            }
        }
        return t;
    }

    private static DType floating(Column[] args) {
        final DType a = args[0].type;
        final DType b = args[1].type;
        if (args[0].literal == args[1].literal) {
            return DType.common(a.floating(), b.floating());
        }
        final DType column = args[0].literal ? b : a;
        final DType literal = args[0].literal ? a : b;
        return DType.commonWithLiteral(column.isInteger() || column.isBool() ? column.floating() : column, literal).floating();
    }

    static Column choose(Column c, Column a, Column b) {
        final DType t = common(a, b);
        final Column x = a.cast(t);
        final Column y = b.cast(t);
        // its operands do not share one type: the condition stays a boolean
        final Column out = Column.apply(Op.CHOOSE, t, t, c.cast(DType.BOOL), x, y);
        if (Grad.traced(x, y)) {
            Grad.record(Op.CHOOSE, new Column[] {c, x, y}, out);
        }
        return out;
    }

    static Column part(Op part, Column z) {
        if (!z.type.isComplex()) {
            return switch (part.name) {
                case "real" -> z;
                case "imag" -> Column.fill(z.type, 0, z.length);
                case "modulus" -> apply(Op.ABSOLUTE, z);
                // the angle of a real number: 0, or pi for a negative one
                default -> {
                    final Column f = z.cast(z.type.isFloat() ? z.type : DType.FLOAT64);
                    yield apply(Op.ARCTAN2, Column.fill(f.type, 0, f.length), f);
                }
            };
        }
        return Column.apply(part, z.type, z.type.real(), z);
    }

    /** Rounded to a number of decimals, halves to the even neighbor. */
    static Column round(Column x, int decimals) {
        if (x.type.isDiscrete() && decimals >= 0) {
            return x;
        }
        if (x.type.isComplex()) {
            final Column re = round(part(Op.REAL, x), decimals);
            final Column im = round(part(Op.IMAG, x), decimals);
            return complex(re, im);
        }
        if (decimals == 0) {
            return apply(Op.RINT, x);
        }
        final Column ten = Column.literal(Math.pow(10, Math.abs(decimals)));
        final Column r = decimals > 0 ? over(Op.DIVIDE, apply(Op.RINT, over(Op.MULTIPLY, x, ten)), ten)
            : over(Op.MULTIPLY, apply(Op.RINT, over(Op.DIVIDE, x, ten)), ten);
        return r.cast(x.type);
    }

    /** A column and a number written in the program. */
    static Column over(Op op, Column x, Column literal) {
        return apply(op, x, literal.take(Index.constant(0, x.length)));
    }

    static Column over(Op op, Column x, double number) {
        return over(op, x, Column.literal(number));
    }

    static Column complex(Column re, Column im) {
        final DType t = DType.common(re.type, im.type).complex();
        final double[] a = re.doubles();
        final double[] b = im.doubles();
        final Object out = t.store(a.length);
        for (int i = 0; i < a.length; i++) {
            if (out instanceof double[] d) {
                d[2 * i] = a[i];
                d[2 * i + 1] = b[i];
            } else {
                ((float[]) out)[2 * i] = (float) a[i];
                ((float[]) out)[2 * i + 1] = (float) b[i];
            }
        }
        return Column.of(t, out);
    }

    /** NaN, +infinity and -infinity made ordinary numbers; the largest of the type when none is given. */
    static Column nanToNum(Column x, double nan, Double posinf, Double neginf) {
        if (x.type.isDiscrete()) {
            return x;
        }
        if (x.type.isComplex()) {
            return complex(nanToNum(part(Op.REAL, x), nan, posinf, neginf), nanToNum(part(Op.IMAG, x), nan, posinf, neginf));
        }
        final double most = switch (x.type.kind) {
            case FLOAT16 -> 65504;
            case FLOAT32 -> Float.MAX_VALUE;
            default -> Double.MAX_VALUE;
        };
        final int n = x.length;
        final Column a = choose(apply(Op.ISNAN, x), Column.fill(x.type, nan, n), x);
        final Column b = choose(over(Op.EQUAL, x, Double.POSITIVE_INFINITY), Column.fill(x.type, posinf == null ? most : posinf, n), a);
        return choose(over(Op.EQUAL, x, Double.NEGATIVE_INFINITY), Column.fill(x.type, neginf == null ? -most : neginf, n), b);
    }

    /** Whether two numbers are as good as equal: |a - b| &lt;= atol + rtol |b|. */
    static Column isClose(Column a, Column b, double rtol, double atol, boolean equalNan) {
        final DType t = DType.common(a.type, b.type);
        final Column x = a.cast(t.isComplex() ? DType.COMPLEX128 : DType.FLOAT64);
        final Column y = b.cast(t.isComplex() ? DType.COMPLEX128 : DType.FLOAT64);
        final Column d = apply(Op.ABSOLUTE, apply(Op.SUBTRACT, x, y));
        final Column most = over(Op.ADD, over(Op.MULTIPLY, apply(Op.ABSOLUTE, y), rtol), atol);
        Column out = apply(Op.LOGICAL_AND, apply(Op.LESS_EQUAL, d, most), apply(Op.ISFINITE, y));
        out = apply(Op.LOGICAL_OR, out, apply(Op.EQUAL, x, y));
        return equalNan ? apply(Op.LOGICAL_OR, out, apply(Op.LOGICAL_AND, apply(Op.ISNAN, x), apply(Op.ISNAN, y))) : out;
    }
}
