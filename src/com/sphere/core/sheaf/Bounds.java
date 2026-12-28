package com.sphere.core.sheaf;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleBinaryOperator;

/**
 * Conditions computed on intervals instead of numbers. Files say between what the values of a column are in each block of
 * rows: from that alone it is found whether any row of a block can meet a condition, however it is written, and a block that
 * cannot have one is not read. The answer errs on one side only: a block that might have such a row is kept.
 */
final class Bounds {

    /** What can be said of values without having them. What is missing and what is not a number is not counted. */
    sealed interface Known {
    }

    /** Numbers between two others, up to a relative error; those of a type that wraps around do at low and high. */
    record Numbers(double least, double most, double low, double high, double error) implements Known {
        Numbers(double least, double most, double error) {
            this(least, most, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, error);
        }

        double nearest() {
            return least <= 0 && most >= 0 ? 0 : Math.min(Math.abs(least), Math.abs(most));
        }

        double farthest() {
            return Math.max(Math.abs(least), Math.abs(most));
        }
    }

    record Words(byte[] least, byte[] most) implements Known {
    }

    /** Conditions: whether one can be true. */
    record Truth(boolean can) implements Known {
    }

    /** Lists, none of which has an element. */
    record Nothing() implements Known {
    }

    /** What is known of a column in a block of rows; null for nothing. */
    interface Says {
        Known of(int block, String path);
    }

    /** Blocks of rows one after another: where each starts and the last ends, and what is known of their columns. */
    record Blocks(int[] starts, Says says) {
        /** The same rows with columns that have one value in all of them. */
        Blocks with(Map<String, Object> values) {
            return new Blocks(starts, (b, path) -> values.containsKey(path) ? literal(values.get(path)) : says.of(b, path));
        }

        static Blocks joined(List<Blocks> all) {
            final int[] first = new int[all.size() + 1];
            final Grow.Ints at = new Grow.Ints().add(0);
            int rows = 0;
            for (int f = 0; f < all.size(); f++) {
                final int[] s = all.get(f).starts;
                for (int b = 1; b < s.length; b++) {
                    at.add(Math.addExact(rows, s[b]));
                }
                rows = Math.addExact(rows, s[s.length - 1]);
                first[f + 1] = first[f] + s.length - 1;
            }
            return new Blocks(at.array(), (b, path) -> {
                int f = Arrays.binarySearch(first, b);
                f = f < 0 ? -f - 2 : f;
                while (first[f + 1] <= b) {
                    f++;
                }
                return all.get(f).says.of(b - first[f], path);
            });
        }
    }

    private final Type type;
    private final Lang.Node condition;
    private Says says;
    private int block;

    private Bounds(Type type, Lang.Node condition) {
        this.type = type;
        this.condition = condition;
    }

    /**
     * The rows of the blocks in which a condition can be met, or null when it can be in all: also when what it says of a row
     * depends on other rows, all of which must be there then.
     */
    static Index rows(Lang.Node condition, Type type, Blocks blocks) {
        final Bounds b = new Bounds(type, condition);
        if (!b.alone(condition)) {
            return null;
        }
        final Grow.Ints out = new Grow.Ints();
        final int[] s = blocks.starts;
        for (int k = 0; k < s.length - 1; k++) {
            if (b.possible(blocks.says, k)) {
                out.run(s[k], 1, s[k + 1] - s[k]);
            }
        }
        return out.size() == s[s.length - 1] ? null : Index.of(out.array());
    }

    private boolean possible(Says known, int k) {
        says = known;
        block = k;
        try {
            return !(of(condition) instanceof Truth t && !t.can);
        } catch (IllegalArgumentException | ArithmeticException e) {
            // what is wrong with it is said when it is computed
            return true;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What a file knows
    // ------------------------------------------------------------------------------------------------------------------

    /** Values between two that a file keeps, of a type. */
    static Known between(Object least, Object most, Type t) {
        if (least instanceof String a && most instanceof String b) {
            return new Words(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
        }
        if (least instanceof Boolean && most instanceof Boolean b) {
            return new Truth(b);
        }
        final DType d = number(t);
        if (d == null || d.isComplex() || d.isBool() || !(literal(least) instanceof Numbers a) || !(literal(most) instanceof Numbers b)
            || !(a.least <= b.most)) {
            return null;
        }
        if (d.isInteger()) {
            final int bits = 8 * d.bytes();
            return d.isUnsigned() ? new Numbers(a.least, b.most, 0, Math.scalb(1.0, bits) - 1, Math.max(a.error, b.error))
                : new Numbers(a.least, b.most, -Math.scalb(1.0, bits - 1), Math.scalb(1.0, bits - 1) - 1, Math.max(a.error, b.error));
        }
        return new Numbers(a.least, b.most, d.isTime() ? 1e-15 : d.bytes() == 2 ? 2e-3 : d.bytes() == 4 ? 1e-6 : 1e-14);
    }

    private static DType number(Type t) {
        return switch (t) {
            case Type.Num n -> n.of();
            case Type.Opt o -> number(o.of());
            case Type.Cat c -> number(c.of());
            case Type.ListOf l -> number(l.of());
            case null, default -> null;
        };
    }

    /** One value, known exactly. */
    static Known literal(Object v) {
        return switch (v) {
            case null -> null;
            case Boolean b -> new Truth(b);
            case BigInteger b -> new Numbers(b.doubleValue(), b.doubleValue(), 1e-15);
            case Long l -> new Numbers(l, l, Math.abs(l) > 1L << 53 ? 1e-15 : 0);
            case Number n -> new Numbers(n.doubleValue(), n.doubleValue(), 0);
            case String s -> new Words(s.getBytes(StandardCharsets.UTF_8), s.getBytes(StandardCharsets.UTF_8));
            case Moment m -> {
                final double s = Sheaf.single(new Layout.Numbers(Column.of(m.type(), new long[] {m.count()}).cast(m.type().kind == DType.Kind.DATETIME
                    ? DType.datetime("ns") : DType.timedelta("ns")).cast(DType.INT64))).number();
                yield new Numbers(s, s, 1e-15);
            }
            case Sheaf s when s.isSingle() -> s.value() instanceof Sheaf ? null : literal(s.value());
            default -> null;
        };
    }

    /** Between what the numbers and strings of an array are, by the names of its columns, for a file to keep. */
    static Map<String, Object> of(Layout x) {
        final Map<String, Object> out = new LinkedHashMap<>();
        gather(x, "", out);
        return out;
    }

    private static void gather(Layout x, String path, Map<String, Object> out) {
        switch (x.now()) {
            case Layout.Fields r -> {
                for (int i = 0; i < r.contents.size(); i++) {
                    gather(r.contents.get(i), path.isEmpty() ? r.name(i) : path + "." + r.name(i), out);
                }
            }
            case Layout.Options o -> gather(o.content, path, out);
            case Layout.Lists l -> gather(l.content, path, out);
            case Layout.Numbers n when !n.column.type.isComplex() && n.length > 0 -> {
                final Column c = n.column;
                int least = -1;
                int most = -1;
                for (int i = 0; i < c.length; i++) {
                    if (c.type.isFloat()) {
                        final double v = c.real(i);
                        least = v == v && (least < 0 || v < c.real(least)) ? i : least;
                        most = v == v && (most < 0 || v > c.real(most)) ? i : most;
                    } else if (c.type.kind == DType.Kind.UINT64) {
                        least = least < 0 || Long.compareUnsigned(c.whole(i), c.whole(least)) < 0 ? i : least;
                        most = most < 0 || Long.compareUnsigned(c.whole(i), c.whole(most)) > 0 ? i : most;
                    } else {
                        least = least < 0 || c.whole(i) < c.whole(least) ? i : least;
                        most = most < 0 || c.whole(i) > c.whole(most) ? i : most;
                    }
                }
                if (least >= 0 && (!c.type.isFloat() || Double.isFinite(c.real(least)) && Double.isFinite(c.real(most)))) {
                    final Column k = c.type.isTime() ? c.cast(DType.INT64) : c.type.isBool() ? c.cast(DType.INT8) : c;
                    out.put(path, new ArrayList<>(List.of(k.get(least), k.get(most))));
                }
            }
            default -> {
                // nothing is said of the rest
            }
        }
    }

    /** What {@link #of} said of a column, for the type it is of. */
    static Known said(Object pair, Type t) {
        final DType d = number(t);
        if (!(pair instanceof List<?> l) || l.size() != 2 || d == null) {
            return null;
        }
        if (d.isBool()) {
            return new Truth(((Number) l.get(1)).intValue() != 0);
        }
        return d.isTime() ? between(new Moment(((Number) l.get(0)).longValue(), d), new Moment(((Number) l.get(1)).longValue(), d), t)
            : between(l.get(0), l.get(1), t);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What an expression is about
    // ------------------------------------------------------------------------------------------------------------------

    /** The names on the way to a column, null when it is none; some elements of a column are of the same one. */
    private static List<String> path(Lang.Node n) {
        return switch (n) {
            case Lang.Word w -> w.name().equals("self") ? List.of() : List.of(w.name());
            case Lang.Part p -> below(path(p.of()), p.name());
            case Lang.Brackets b when b.items().size() == 1 && b.items().get(0) instanceof Lang.Value v && v.of() instanceof String s -> below(path(b.of()), s);
            case Lang.Brackets b -> path(b.of());
            default -> null;
        };
    }

    private static List<String> below(List<String> path, String name) {
        if (path == null) {
            return null;
        }
        final List<String> all = new ArrayList<>(path);
        all.add(name);
        return all;
    }

    /** The type of a column, a list for each it is in; null when there is none of the name. */
    private Type at(List<String> path) {
        Type t = type;
        int lists = 0;
        for (String name : path) {
            while (!(t instanceof Type.Rec)) {
                switch (t) {
                    case Type.Opt o -> t = o.of();
                    case Type.Cat c -> t = c.of();
                    case Type.ListOf l -> {
                        t = l.of();
                        lists++;
                    }
                    default -> {
                        return null;
                    }
                }
            }
            final Type.Rec r = (Type.Rec) t;
            int i = r.names() == null ? -1 : r.names().indexOf(name);
            if (r.names() == null) {
                try {
                    i = Integer.parseInt(name);
                } catch (NumberFormatException e) {
                    i = -1;
                }
            }
            if (i < 0 || i >= r.types().size()) {
                return null;
            }
            t = r.types().get(i);
        }
        for (int i = 0; i < lists; i++) {
            t = Type.list(t);
        }
        return t;
    }

    private boolean isColumn(Lang.Node n) {
        final List<String> p = path(n);
        return p != null && at(p) != null;
    }

    /** How deep the lists of a value are, that of the rows counted. */
    private int depth(Lang.Node n) {
        final List<String> p = path(n);
        if (p != null && at(p) != null && !(n instanceof Lang.Brackets)) {
            return 1 + lists(at(p));
        }
        return switch (n) {
            case Lang.Part q -> depth(q.of());
            case Lang.Apply a -> a.args().stream().mapToInt(this::depth).max().orElse(0);
            case Lang.Chain c -> c.args().stream().mapToInt(this::depth).max().orElse(0);
            case Lang.Choice c -> Math.max(depth(c.when()), Math.max(depth(c.then()), depth(c.other())));
            case Lang.Brackets b -> depth(b.of()) - (int) b.items().stream().filter(i -> i instanceof Lang.Value v && v.of() instanceof Long).count();
            case Lang.Call c -> {
                final String f = name(c);
                final List<Lang.Node> args = args(c);
                yield f == null || args.isEmpty() ? 0 : args.stream().mapToInt(this::depth).max().orElse(0) - (FEWER.contains(f) || f.equals("num") ? 1 : 0);
            }
            default -> 0;
        };
    }

    private static int lists(Type t) {
        return switch (t) {
            case Type.ListOf l -> 1 + lists(l.of());
            case Type.Opt o -> lists(o.of());
            case Type.Cat c -> lists(c.of());
            default -> 0;
        };
    }

    /** Functions that make one value of each list when they are told a dimension that is not the rows. */
    private static final Set<String> FEWER = Set.of("any", "all", "max", "min", "nanmax", "nanmin", "sum", "nansum", "prod", "nanprod", "mean", "nanmean", "median",
        "count", "count_nonzero", "ptp", "std", "var", "argmax", "argmin", "firsts", "lasts");
    /** Functions that see one element at a time. */
    private static final Set<String> EACH = Set.of("is_in", "fill_none", "nan_to_num", "nan_to_none", "clip", "round", "real", "imag", "isclose");

    /** The function a call is of by the name it has in the catalog, or the one of an operation; null for another. */
    private String name(Lang.Call c) {
        final String s = c.function() instanceof Lang.Word w ? w.name() : c.function() instanceof Lang.Part p && !isColumn(p) ? p.name() : null;
        return s == null ? null : Catalog.has(s) ? Catalog.find(s).name : Op.find(s) != null ? s : null;
    }

    /** What a call is given, what it is a method of first. */
    private List<Lang.Node> args(Lang.Call c) {
        if (!(c.function() instanceof Lang.Part p)) {
            return c.args();
        }
        final List<Lang.Node> all = new ArrayList<>(List.of(p.of()));
        all.addAll(c.args());
        return all;
    }

    private static boolean isAll(Lang.Node n) {
        return n instanceof Lang.Range r && r.start() == null && r.stop() == null && r.step() == null;
    }

    /** Whether what is chosen of each list is by a condition on its elements. */
    private boolean isMask(Lang.Brackets b) {
        return b.items().size() == 1 && depth(b.items().get(0)) >= 2 && depth(b.of()) >= 2;
    }

    /** Whether the value for each row is found from that row alone, so that others may be left out. */
    private boolean alone(Lang.Node n) {
        if (constant(n)) {
            return true;
        }
        return switch (n) {
            case Lang.Word _ -> isColumn(n);
            case Lang.Part p -> isColumn(n) && alone(p.of()) || p.of() instanceof Lang.Word w && w.name().equals("self") && isColumn(n);
            case Lang.Apply a -> a.args().stream().allMatch(this::alone);
            case Lang.Chain c -> c.args().stream().allMatch(this::alone);
            case Lang.Choice c -> alone(c.when()) && alone(c.then()) && alone(c.other());
            case Lang.Brackets b when isMask(b) -> alone(b.of()) && alone(b.items().get(0));
            case Lang.Brackets b -> alone(b.of()) && (isAll(b.items().get(0)) || b.items().size() == 1 && b.items().get(0) instanceof Lang.Value v
                && v.of() instanceof String) && b.items().stream().skip(1).allMatch(i -> i instanceof Lang.Value || i instanceof Lang.Range r
                && (r.start() == null || constant(r.start())) && (r.stop() == null || constant(r.stop())) && (r.step() == null || constant(r.step())));
            case Lang.Call c -> {
                final String f = name(c);
                final List<Lang.Node> args = args(c);
                if (f == null || args.isEmpty() || !args.stream().allMatch(this::alone)) {
                    yield false;
                }
                if (Op.find(f) != null && !Catalog.has(f) || EACH.contains(f)) {
                    yield c.named().values().stream().allMatch(this::constant);
                }
                if (!FEWER.contains(f) && !f.equals("num")) {
                    yield false;
                }
                // the usual dimension of these is the one inside; the others go over everything when they are told none
                final int place = Catalog.place(f, "axis");
                final Lang.Node axis = c.named().containsKey("axis") ? c.named().get("axis") : args.size() > place ? args.get(place) : null;
                yield axis == null ? f.equals("num") || f.equals("firsts") || f.equals("lasts") : axis instanceof Lang.Value v && v.of() instanceof Long l && l >= 1;
            }
            default -> false;
        };
    }

    /** Whether nothing in it is of the rows. */
    private boolean constant(Lang.Node n) {
        return switch (n) {
            case Lang.Value _ -> true;
            case Lang.Word w -> !isColumn(n) && Set.of("pi", "e", "inf", "nan").contains(w.name());
            case Lang.Apply a -> a.args().stream().allMatch(this::constant);
            case Lang.ListOf l -> l.of().stream().allMatch(this::constant);
            case Lang.Call c -> c.function() instanceof Lang.Word w && !isColumn(w) && name(c) != null && !c.args().isEmpty() && c.args().stream().allMatch(this::constant)
                && c.named().values().stream().allMatch(this::constant);
            default -> false;
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Computing with intervals
    // ------------------------------------------------------------------------------------------------------------------

    private Known of(Lang.Node n) {
        if (constant(n)) {
            return literal(new Lang(new HashMap<>()).evaluate(n));
        }
        return switch (n) {
            case Lang.Word _ -> column(n);
            case Lang.Part p -> of(p.of()) instanceof Nothing none ? none : column(n);
            case Lang.Brackets b -> {
                final Known k = of(b.of());
                yield k instanceof Nothing || isMask(b) && of(b.items().get(0)) instanceof Truth t && !t.can ? new Nothing() : k != null ? k : column(n);
            }
            case Lang.Apply a -> apply(a.op(), a.args().stream().map(this::of).toArray(Known[]::new));
            case Lang.Chain c -> {
                final Known[] k = c.args().stream().map(this::of).toArray(Known[]::new);
                Known all = new Truth(true);
                for (int i = 0; i < c.ops().size(); i++) {
                    all = apply(Op.LOGICAL_AND, all, apply(c.ops().get(i), k[i], k[i + 1]));
                }
                yield all;
            }
            case Lang.Choice c -> either(of(c.then()), of(c.other()));
            case Lang.Call c -> call(c);
            default -> null;
        };
    }

    private Known column(Lang.Node n) {
        final List<String> p = path(n);
        return p == null || p.isEmpty() || at(p) == null ? null : says.of(block, String.join(".", p));
    }

    /** What holds for the values of two alike. */
    private static Known either(Known a, Known b) {
        if (a instanceof Truth s && b instanceof Truth t) {
            return new Truth(s.can || t.can);
        }
        return a instanceof Numbers x && b instanceof Numbers y ? new Numbers(Math.min(x.least, y.least), Math.max(x.most, y.most), Math.max(x.low, y.low),
            Math.min(x.high, y.high), Math.max(x.error, y.error)) : null;
    }

    private static Known apply(Op op, Known... a) {
        if (op == Op.LOGICAL_AND || op == Op.BITWISE_AND) {
            return a[0] instanceof Truth s && !s.can || a[1] instanceof Truth t && !t.can ? new Truth(false)
                : a[0] instanceof Truth && a[1] instanceof Truth ? new Truth(true) : null;
        }
        if (op == Op.LOGICAL_OR || op == Op.BITWISE_OR || op == Op.LOGICAL_XOR || op == Op.BITWISE_XOR) {
            return a[0] instanceof Truth s && a[1] instanceof Truth t ? new Truth(s.can || t.can) : null;
        }
        if (COMPARE.contains(op)) {
            return compared(op, a[0], a[1]);
        }
        for (Known k : a) {
            if (k instanceof Nothing) {
                return k;
            }
            if (!(k instanceof Numbers)) {
                return null;
            }
        }
        final Numbers x = (Numbers) a[0];
        return a.length == 1 ? unary(op, x) : a.length == 2 ? binary(op, x, (Numbers) a[1]) : null;
    }

    private static final Set<Op> COMPARE = Set.of(Op.EQUAL, Op.NOT_EQUAL, Op.LESS, Op.LESS_EQUAL, Op.GREATER, Op.GREATER_EQUAL);

    private static Known compared(Op op, Known a, Known b) {
        if (a instanceof Nothing || b instanceof Nothing) {
            return op == Op.NOT_EQUAL ? null : new Truth(false);
        }
        if (op == Op.GREATER || op == Op.GREATER_EQUAL) {
            return compared(op == Op.GREATER ? Op.LESS : Op.LESS_EQUAL, b, a);
        }
        if (a instanceof Words s && b instanceof Words t) {
            final int least = Arrays.compareUnsigned(s.least, t.most);
            return new Truth(op == Op.LESS ? least < 0 : op == Op.LESS_EQUAL ? least <= 0 : op != Op.EQUAL || least <= 0 && Arrays.compareUnsigned(t.least, s.most) <= 0);
        }
        if (!(a instanceof Numbers x) || !(b instanceof Numbers y)) {
            return null;
        }
        final double error = Math.max(x.error, y.error);
        double most = 0;
        for (double v : new double[] {x.least, x.most, y.least, y.most}) {
            most = Double.isFinite(v) ? Math.max(most, Math.abs(v)) : most;
        }
        final double s = error == 0 ? 0 : 2 * error * most + 1e-300;
        if (op == Op.LESS) {
            return new Truth(x.least - s < y.most + s);
        }
        if (op == Op.LESS_EQUAL) {
            return new Truth(x.least - s <= y.most + s);
        }
        if (op == Op.EQUAL) {
            return new Truth(x.least - s <= y.most + s && y.least - s <= x.most + s);
        }
        // what is not a number differs from everything: only integers are known to be the same
        final boolean whole = !Double.isInfinite(x.low) || !Double.isInfinite(y.low);
        return new Truth(!(whole && s == 0 && x.least == x.most && y.least == y.most && x.least == y.least));
    }

    /** The result of an operation, unless its type may have wrapped around. */
    private static Known checked(double least, double most, double low, double high, double error) {
        return least >= low && most <= high ? new Numbers(least, most, low, high, Math.max(error, 1e-15)) : null;
    }

    private static final Set<Op> RISING = Set.of(Op.EXP, Op.EXP2, Op.EXPM1, Op.SINH, Op.ARCSINH, Op.ARCTAN, Op.TANH, Op.CBRT, Op.DEGREES, Op.RADIANS, Op.FLOOR,
        Op.CEIL, Op.TRUNC, Op.RINT, Op.ERF);
    /** The same from a number on, below which they are not defined. */
    private static final Map<Op, Double> RISING_FROM = Map.of(Op.SQRT, 0.0, Op.LOG, 0.0, Op.LOG2, 0.0, Op.LOG10, 0.0, Op.LOG1P, -1.0, Op.ARCCOSH, 1.0);

    private static double value(Op op, double x) {
        return ((Number) Lang.plain(Lang.apply(op, List.of(x)))).doubleValue();
    }

    private static Known unary(Op op, Numbers x) {
        if (op == Op.POSITIVE) {
            return x;
        }
        if (op == Op.NEGATIVE) {
            return checked(-x.most, -x.least, x.low, x.high, x.error);
        }
        if (op == Op.ABSOLUTE) {
            return checked(x.nearest(), x.farthest(), x.low, x.high, x.error);
        }
        if (op == Op.SQUARE) {
            return checked(x.nearest() * x.nearest(), x.farthest() * x.farthest(), x.low, x.high, 2 * x.error);
        }
        final double error = Math.max(x.error, 1e-6);
        if (RISING.contains(op)) {
            return new Numbers(value(op, x.least), value(op, x.most), error);
        }
        if (RISING_FROM.containsKey(op)) {
            final double from = RISING_FROM.get(op);
            return new Numbers(x.most < from ? Double.NaN : value(op, Math.max(from, x.least)), x.most < from ? Double.NaN : value(op, x.most), error);
        }
        if (op == Op.COSH) {
            return new Numbers(Math.cosh(x.nearest()), Math.cosh(x.farthest()), error);
        }
        return op == Op.SIN || op == Op.COS ? new Numbers(-1, 1, error) : null;
    }

    private static Known binary(Op op, Numbers x, Numbers y) {
        final double low = Math.max(x.low, y.low);
        final double high = Math.min(x.high, y.high);
        final double error = Math.max(x.error, y.error);
        if (op == Op.ADD || op == Op.SUBTRACT) {
            // terms that nearly cancel keep the error they had
            final double least = op == Op.ADD ? y.least : -y.most;
            final double most = op == Op.ADD ? y.most : -y.least;
            return checked(x.least + least - error * (Math.abs(x.least) + Math.abs(least)), x.most + most + error * (Math.abs(x.most) + Math.abs(most)), low, high,
                error);
        }
        if (op == Op.MULTIPLY) {
            return corners(x, y, (a, b) -> a * b, low, high, 2 * error);
        }
        if (op == Op.DIVIDE) {
            return y.nearest() == 0 ? null : corners(x, y, (a, b) -> a / b, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Math.max(2 * error, 1e-6));
        }
        if (op == Op.POWER && y.least == y.most) {
            final double p = y.least;
            if (p == 2) {
                return unary(Op.SQUARE, x);
            }
            return p > 0 && x.least >= 0 ? checked(Math.pow(x.least, p), Math.pow(x.most, p), low, high, Math.max(1e-6, error * p)) : null;
        }
        if (op == Op.HYPOT) {
            return new Numbers(Math.hypot(x.nearest(), y.nearest()), Math.hypot(x.farthest(), y.farthest()), Math.max(1e-6, error));
        }
        if (op == Op.MAXIMUM || op == Op.MINIMUM) {
            return op == Op.MAXIMUM ? checked(Math.max(x.least, y.least), Math.max(x.most, y.most), low, high, error)
                : checked(Math.min(x.least, y.least), Math.min(x.most, y.most), low, high, error);
        }
        return op == Op.FMAX || op == Op.FMIN ? either(x, y) : null;
    }


    private static Known corners(Numbers x, Numbers y, DoubleBinaryOperator f, double low, double high, double error) {
        double least = Double.POSITIVE_INFINITY;
        double most = Double.NEGATIVE_INFINITY;
        for (double a : new double[] {x.least, x.most}) {
            for (double b : new double[] {y.least, y.most}) {
                final double v = f.applyAsDouble(a, b);
                if (Double.isNaN(v)) {
                    return null;
                }
                least = Math.min(least, v);
                most = Math.max(most, v);
            }
        }
        return checked(least, most, low, high, error);
    }

    private static final Numbers NONE = new Numbers(0, 0, 0);
    private static final Numbers SOME = new Numbers(0, Double.POSITIVE_INFINITY, 0);

    private Known call(Lang.Call c) {
        final String f = name(c);
        final List<Lang.Node> args = args(c);
        if (f == null || args.isEmpty()) {
            return null;
        }
        final Known x = of(args.get(0));
        if (!Catalog.has(f)) {
            return c.named().isEmpty() ? apply(Op.find(f), args.stream().map(this::of).toArray(Known[]::new)) : null;
        }
        final boolean usual = !c.named().containsKey("initial") && !c.named().containsKey("mask_identity") && !c.named().containsKey("weight");
        return switch (f) {
            case "any" -> x instanceof Nothing ? new Truth(false) : x instanceof Truth ? x : x instanceof Numbers n ? new Truth(n.farthest() != 0) : null;
            case "max", "min", "nanmax", "nanmin", "firsts", "lasts" -> usual && args.size() <= 2 && !(x instanceof Truth) ? x : null;
            case "mean", "nanmean", "median" -> usual && args.size() == 1 && x instanceof Numbers n ? new Numbers(n.least, n.most, Math.max(1e-6, n.error))
                : usual && args.size() == 1 && x instanceof Nothing ? x : null;
            case "sum", "nansum" -> x instanceof Nothing || x instanceof Truth t && !t.can ? NONE : x instanceof Truth || x instanceof Numbers n && n.least >= 0 ? SOME
                : x instanceof Numbers m && m.most <= 0 ? new Numbers(Double.NEGATIVE_INFINITY, 0, 0) : null;
            case "count_nonzero" -> x instanceof Nothing || x instanceof Truth t && !t.can ? NONE : SOME;
            case "count", "num" -> x instanceof Nothing ? NONE : SOME;
            case "ptp" -> usual && x instanceof Numbers n ? checked(0, n.most - n.least + 2 * n.error * n.farthest(), n.low, n.high, n.error)
                : x instanceof Nothing ? x : null;
            case "is_in" -> args.size() == 2 && args.get(1) instanceof Lang.ListOf l && constant(l) && x != null ? new Truth(l.of().stream().anyMatch(v ->
                !(compared(Op.EQUAL, x, of(v)) instanceof Truth t) || t.can)) : null;
            case "fill_none" -> args.size() == 2 && c.named().isEmpty() ? either(x, of(args.get(1))) : null;
            default -> null;
        };
    }
}
