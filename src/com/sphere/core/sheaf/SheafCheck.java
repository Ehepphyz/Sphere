package com.sphere.core.sheaf;

import com.sphere.core.selftest.SelfTest;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Sheaf held to itself. The operations are done a second time on plain lists of Java, one element after another, in the way
 * nobody can get wrong; what is compiled is compared with what is interpreted; what one function does another undoes; files of
 * every kind are written and read back.
 */
public final class SheafCheck {

    /** What does not hold. */
    private static final class Wrong extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Wrong(String s) {
            super(s);
        }
    }

    /** One check: done so many times with numbers by chance, it says in a few words what it looked at. */
    private interface Body {
        String run(Random r, int times) throws Exception;
    }

    private static final Shapes.Tolerance SAME = new Shapes.Tolerance(0, 0, true, true, true, true);

    private SheafCheck() {
    }

    /** The checks with some words in their names (all of them for none), each told when it is done. */
    public static List<SelfTest.Check> run(String words, boolean deep, Consumer<SelfTest.Check> told) {
        final Map<String, Body> all = new LinkedHashMap<>();
        all.put("reductions along every axis, against plain loops", SheafCheck::reductions);
        all.put("sums rounded once, the same in any order", SheafCheck::sums);
        all.put("elements, ranges, places and masks, against plain loops", SheafCheck::slices);
        all.put("arithmetic between lists of different depths, against plain loops", SheafCheck::broadcasts);
        all.put("compiled and interpreted code, bit by bit", SheafCheck::compiled);
        all.put("combinations and products of lists, against plain loops", SheafCheck::combinations);
        all.put("sorting, the largest, medians, against plain loops", SheafCheck::sorting);
        all.put("groups, runs, sets and counts, against plain maps", SheafCheck::groups);
        all.put("what one function does and another undoes", SheafCheck::inverses);
        all.put("derivatives, against differences", SheafCheck::derivatives);
        all.put("texts, against those of Java", SheafCheck::texts);
        all.put("four-vectors: boosts, angles, masses", SheafCheck::vectors);
        all.put("jets, against a plain clustering", SheafCheck::jets);
        all.put("the stack machine, step by step and compiled", SheafCheck::forth);
        all.put("bytes said in a line, written and read back", SheafCheck::packed);
        all.put("views of Java on arrays", SheafCheck::views);
        all.put("files of every kind, written and read back", SheafCheck::files);
        all.put("only what is needed is read", SheafCheck::reads);
        all.put("tables of nested arrays and back", SheafCheck::tables);
        all.put("expressions, statements, errors", SheafCheck::expressions);
        all.put("the server of other languages", SheafCheck::server);
        all.put("the functions that the libraries of C++ and Julia name", SheafCheck::names);
        final List<SelfTest.Check> out = new ArrayList<>();
        final String[] some = words == null || words.isBlank() ? new String[0] : words.toLowerCase(java.util.Locale.ROOT).strip().split("\\s+");
        all.forEach((name, body) -> {
            if (!Arrays.stream(some).allMatch(name::contains)) {
                return;
            }
            final long t = System.nanoTime();
            String wrong = null;
            String said = "";
            final Plan.Mode mode = Plan.mode;
            try {
                said = body.run(new Random(name.hashCode()), deep ? 12 : 1);
            } catch (Wrong e) {
                wrong = e.getMessage();
            } catch (Exception | Error e) {
                final StackTraceElement at = Arrays.stream(e.getStackTrace()).filter(s -> s.getClassName().startsWith("com.sphere")).findFirst().orElse(null);
                wrong = e + (at == null ? "" : "  (" + at + ")");
            } finally {
                Plan.mode = mode;
            }
            final SelfTest.Check c = new SelfTest.Check(name, wrong == null, wrong == null ? said : wrong, (System.nanoTime() - t) / 1e6);
            out.add(c);
            told.accept(c);
        });
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Plain lists
    // ------------------------------------------------------------------------------------------------------------------

    /** Lists in lists down to numbers, some of them missing. */
    private static Object nested(Random r, int depth, double missing, int most, Supplier<Object> leaf) {
        if (r.nextDouble() < missing) {
            return null;
        }
        if (depth == 0) {
            return leaf.get();
        }
        final List<Object> l = new ArrayList<>();
        for (int i = r.nextInt(5) == 0 ? 0 : r.nextInt(most + 1); i > 0; i--) {
            l.add(nested(r, depth - 1, missing, most, leaf));
        }
        return l;
    }

    /** An array of plain lists so deep, the outermost never missing; with the type that empty ones do not say. */
    private static List<Object> plain(Random r, int depth, double missing, int most, Supplier<Object> leaf) {
        final List<Object> l = new ArrayList<>();
        for (int i = r.nextInt(most + 3); i > 0; i--) {
            l.add(nested(r, depth - 1, missing, most, leaf));
        }
        return l;
    }

    private static Sheaf sheaf(List<Object> l, int depth, boolean missing, String leaf) {
        String t = (missing ? "?" : "") + leaf;
        for (int i = 1; i < depth; i++) {
            t = missing ? "option[var * " + t + "]" : "var * " + t;
        }
        return Sheaf.of(l, Type.of(t));
    }

    private static Object at(Object x, int level, Function<Object, Object> f) {
        if (x == null) {
            return null;
        }
        if (level == 0) {
            return f.apply(x);
        }
        final List<Object> out = new ArrayList<>();
        for (Object e : (List<?>) x) {
            out.add(at(e, level - 1, f));
        }
        return out;
    }

    /** A value with the place it has along the axis. */
    private record Placed(int at, Object value) {
    }

    /** Lists laid over one another, and what is at each place of them given to a function. */
    private static Object over(List<Placed> lists, int below, Function<List<Placed>, Object> f) {
        if (below == 0) {
            return f.apply(lists.stream().filter(p -> p.value != null).toList());
        }
        int most = 0;
        for (Placed p : lists) {
            most = Math.max(most, p.value == null ? 0 : ((List<?>) p.value).size());
        }
        final List<Object> out = new ArrayList<>();
        for (int j = 0; j < most; j++) {
            final List<Placed> some = new ArrayList<>();
            for (Placed p : lists) {
                if (p.value instanceof List<?> l && j < l.size()) {
                    some.add(new Placed(p.at, l.get(j)));
                }
            }
            out.add(over(some, below - 1, f));
        }
        return out;
    }

    private static Object reduced(Object x, int depth, int axis, Function<List<Placed>, Object> f) {
        return at(x, axis, l -> {
            final List<Placed> all = new ArrayList<>();
            for (Object e : (List<?>) l) {
                all.add(new Placed(all.size(), e));
            }
            return over(all, depth - 1 - axis, f);
        });
    }

    private static List<Object> leaves(Object x) {
        if (x instanceof List<?> l) {
            final List<Object> out = new ArrayList<>();
            l.forEach(e -> out.addAll(leaves(e)));
            return out;
        }
        return x == null ? List.of() : List.of(x);
    }

    private static boolean close(Object a, Object b, double tolerance) {
        if (a instanceof List<?> x && b instanceof List<?> y) {
            if (x.size() != y.size()) {
                return false;
            }
            for (int i = 0; i < x.size(); i++) {
                if (!close(x.get(i), y.get(i), tolerance)) {
                    return false;
                }
            }
            return true;
        }
        if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
            return x.keySet().equals(y.keySet()) && x.keySet().stream().allMatch(k -> close(x.get(k), y.get(k), tolerance));
        }
        if (a instanceof Number x && b instanceof Number y) {
            if (a instanceof Long && b instanceof Long) {
                return a.equals(b);
            }
            final double p = x.doubleValue();
            final double q = y.doubleValue();
            return p == q || p != p && q != q || Math.abs(p - q) <= tolerance * Math.max(1e-300, Math.max(Math.abs(p), Math.abs(q))) || tolerance > 0 && Math.abs(p - q) < tolerance * 1e-3;
        }
        return Objects.equals(a, b);
    }

    private static Object value(Object v) {
        return switch (v) {
            case Sheaf s when s.isSingle() -> value(s.value());
            case Sheaf s -> s.list();
            case Integer i -> i.longValue();
            case List<?> l -> l.stream().map(SheafCheck::value).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            case Map<?, ?> m -> {
                final Map<Object, Object> out = new LinkedHashMap<>();
                m.forEach((k, x) -> out.put(k, value(x)));
                yield out;
            }
            case null, default -> v;
        };
    }

    /** What an expression gives, which has to be what was expected. */
    private static Object same(String expression, Map<String, Object> names, Object want, double tolerance) {
        final Object got;
        try {
            got = value(Sheaf.eval(expression, names));
        } catch (RuntimeException e) {
            throw new Wrong(expression + " with " + shown(names) + ": " + e.getMessage() + ", expected " + cut(want));
        }
        if (!close(got, want, tolerance)) {
            throw new Wrong(expression + " with " + shown(names) + " gives " + cut(got) + ", expected " + cut(want));
        }
        return got;
    }

    private static String shown(Map<String, Object> names) {
        final StringBuilder sb = new StringBuilder();
        names.forEach((k, v) -> sb.append(sb.isEmpty() ? "" : ", ").append(k).append(" = ").append(cut(value(v))));
        return sb.toString();
    }

    private static String cut(Object v) {
        final String s = String.valueOf(v);
        return s.length() > 260 ? s.substring(0, 257) + "..." : s;
    }

    private static void hold(boolean ok, Supplier<String> what) {
        if (!ok) {
            throw new Wrong(what.get());
        }
    }

    private static double number(Random r) {
        return switch (r.nextInt(12)) {
            case 0 -> 0;
            case 1 -> -r.nextInt(5);
            case 2 -> 1e6 * r.nextGaussian();
            default -> r.nextInt(4000) / 16.0 - 100;
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Operations
    // ------------------------------------------------------------------------------------------------------------------

    private static double sum(List<Placed> l, Function<Double, Double> of) {
        BigDecimal s = BigDecimal.ZERO;
        for (Placed p : l) {
            s = s.add(new BigDecimal(of.apply(((Number) p.value).doubleValue())));
        }
        return s.doubleValue();
    }

    private static String reductions(Random r, int times) {
        int n = 0;
        for (int t = 0; t < 180 * times; t++) {
            final int depth = 1 + r.nextInt(3);
            final boolean whole = r.nextInt(3) == 0;
            final double missing = r.nextBoolean() ? 0 : 0.15;
            final List<Object> x = plain(r, depth, missing, 5, () -> whole ? (Object) (long) (r.nextInt(9) - 4) : (Object) number(r));
            final Map<String, Object> in = Map.of("x", sheaf(x, depth, missing > 0, whole ? "int64" : "float64"));
            final int axis = r.nextInt(depth + 1);
            final String how = axis == depth ? "None" : Integer.toString(r.nextBoolean() ? axis : axis - depth);
            final Map<String, Function<List<Placed>, Object>> all = new LinkedHashMap<>();
            all.put("sum", l -> whole ? (Object) l.stream().mapToLong(p -> (Long) p.value).sum() : (Object) sum(l, d -> d));
            all.put("count", l -> (long) l.size());
            all.put("count_nonzero", l -> l.stream().filter(p -> ((Number) p.value).doubleValue() != 0).count());
            all.put("any", l -> l.stream().anyMatch(p -> ((Number) p.value).doubleValue() != 0));
            all.put("all", l -> l.stream().allMatch(p -> ((Number) p.value).doubleValue() != 0));
            all.put("max", l -> l.stream().map(p -> p.value).max(Comparator.comparingDouble(o -> ((Number) o).doubleValue())).orElse(null));
            all.put("min", l -> l.stream().map(p -> p.value).min(Comparator.comparingDouble(o -> ((Number) o).doubleValue())).orElse(null));
            all.put("ptp", l -> l.isEmpty() ? null : whole ? (Object) (l.stream().mapToLong(p -> (Long) p.value).max().getAsLong() - l.stream().mapToLong(p -> (Long) p.value).min().getAsLong())
                : (Object) (l.stream().mapToDouble(p -> (Double) p.value).max().getAsDouble() - l.stream().mapToDouble(p -> (Double) p.value).min().getAsDouble()));
            all.put("mean", l -> l.isEmpty() ? Double.NaN : sum(l, d -> d) / l.size());
            all.put("var", l -> l.isEmpty() ? Double.NaN : variance(l));
            if (axis < depth) {
                all.put("argmax", l -> best(l, 1));
                all.put("argmin", l -> best(l, -1));
            }
            for (Map.Entry<String, Function<List<Placed>, Object>> e : all.entrySet()) {
                final Object want = axis < depth ? reduced(x, depth, axis, e.getValue()) : e.getValue().apply(leaves(x).stream().map(v -> new Placed(0, v)).toList());
                same(e.getKey() + "(x, axis=" + how + ")", in, want, e.getKey().equals("mean") || e.getKey().equals("var") ? 1e-12 : 0);
                n++;
            }
        }
        return n + " reductions";
    }

    private static double variance(List<Placed> l) {
        final double m = sum(l, d -> d) / l.size();
        return sum(l, d -> (d - m) * (d - m)) / l.size();
    }

    private static Object best(List<Placed> l, int sign) {
        Placed b = null;
        for (Placed p : l) {
            if (b == null || sign * Double.compare(((Number) p.value).doubleValue() + 0.0, ((Number) b.value).doubleValue() + 0.0) > 0) {
                b = p;
            }
        }
        return b == null ? null : (Object) (long) b.at;
    }

    private static String sums(Random r, int times) {
        int n = 0;
        for (int t = 0; t < 60 * times; t++) {
            final int size = r.nextInt(3000);
            final double[] v = new double[size];
            BigDecimal exact = BigDecimal.ZERO;
            for (int i = 0; i < size; i++) {
                v[i] = Math.scalb(r.nextGaussian(), r.nextInt(200) - 100);
                if (i > 0 && r.nextInt(3) == 0) {
                    v[i] = -v[r.nextInt(i)];
                }
                exact = exact.add(new BigDecimal(v[i]));
            }
            final double want = exact.doubleValue();
            final double got = Sheaf.of(v).sum().number();
            hold(got == want, () -> "the sum of " + size + " numbers is " + got + ", rounded once it is " + want);
            for (int i = size - 1; i > 0; i--) {
                final int k = r.nextInt(i + 1);
                final double d = v[i];
                v[i] = v[k];
                v[k] = d;
            }
            hold(Sheaf.of(v).sum().number() == want, () -> "the sum changes with the order");
            // the sums of parts, by lists
            final int[] cut = new int[1 + r.nextInt(20)];
            for (int i = 1; i < cut.length; i++) {
                cut[i] = r.nextInt(size + 1);
            }
            Arrays.sort(cut);
            final double[] parts = Sheaf.jagged(v, cut).sum(1).doubles();
            for (int i = 0; i < parts.length; i++) {
                final double w = Arrays.stream(v, cut[i], cut[i + 1]).mapToObj(BigDecimal::new).reduce(BigDecimal.ZERO, BigDecimal::add).doubleValue();
                final double g = parts[i];
                hold(g == w, () -> "the sum of a list is " + g + ", rounded once it is " + w);
            }
            n += size;
        }
        return n + " numbers";
    }

    private static String slices(Random r, int times) {
        int n = 0;
        for (int t = 0; t < 1500 * times; t++) {
            final double missing = r.nextBoolean() ? 0 : 0.15;
            final List<Object> x = plain(r, 2, missing, 6, () -> (long) r.nextInt(100));
            final Map<String, Object> in = new LinkedHashMap<>(Map.of("x", sheaf(x, 2, missing > 0, "int64")));
            switch (r.nextInt(6)) {
                case 0 -> {
                    final Integer[] s = part(r);
                    same("x[" + range(s) + "]", in, cut(x, s), 0);
                }
                case 1 -> {
                    final Integer[] s = part(r);
                    same("x[:, " + range(s) + "]", in, at(x, 1, l -> cut((List<?>) l, s)), 0);
                }
                case 2 -> {
                    if (!x.isEmpty()) {
                        final int i = r.nextInt(2 * x.size()) - x.size();
                        same("x[" + i + "]", in, x.get(Math.floorMod(i, x.size())), 0);
                        final List<Object> places = new ArrayList<>();
                        final List<Object> want = new ArrayList<>();
                        for (int k = r.nextInt(6); k > 0; k--) {
                            final int p = r.nextInt(2 * x.size()) - x.size();
                            places.add((long) p);
                            want.add(x.get(Math.floorMod(p, x.size())));
                        }
                        in.put("i", Sheaf.of(places, Type.of("int64")));
                        same("x[i]", in, want, 0);
                    }
                }
                case 3 -> {
                    final List<Object> mask = new ArrayList<>();
                    final List<Object> want = new ArrayList<>();
                    for (Object e : x) {
                        mask.add(r.nextBoolean());
                        if ((Boolean) mask.get(mask.size() - 1)) {
                            want.add(e);
                        }
                    }
                    in.put("m", Sheaf.of(mask, Type.of("bool")));
                    same("x[m]", in, want, 0);
                }
                case 4 -> {
                    final long c = r.nextInt(100);
                    same("x[x > " + c + "]", in, at(x, 1, l -> {
                        final List<Object> o = new ArrayList<>();
                        for (Object e : (List<?>) l) {
                            if (e == null || (Long) e > c) {
                                o.add(e);
                            }
                        }
                        return o;
                    }), 0);
                }
                default -> {
                    final int k = 1 + r.nextInt(4);
                    same("pad_none(x, " + k + ", clip=True)[:, " + (k - 1) + "]", in, at(x, 1, l -> ((List<?>) l).size() >= k ? ((List<?>) l).get(k - 1) : null), 0);
                }
            }
            n++;
        }
        return n + " slices";
    }

    private static Integer[] part(Random r) {
        return new Integer[] {r.nextBoolean() ? null : r.nextInt(13) - 6, r.nextBoolean() ? null : r.nextInt(13) - 6, r.nextBoolean() ? null : r.nextBoolean() ? 1 + r.nextInt(3) : -1 - r.nextInt(3)};
    }

    private static String range(Integer[] s) {
        return (s[0] == null ? "" : s[0]) + ":" + (s[1] == null ? "" : s[1]) + (s[2] == null ? "" : ":" + s[2]);
    }

    private static List<Object> cut(List<?> l, Integer[] s) {
        final int n = l.size();
        final int step = s[2] == null ? 1 : s[2];
        int a = s[0] == null ? step > 0 ? 0 : n - 1 : s[0] < 0 ? s[0] + n : s[0];
        int b = s[1] == null ? step > 0 ? n : -1 : s[1] < 0 ? Math.max(-1, s[1] + n) : s[1];
        a = step > 0 ? Math.max(0, a) : Math.min(n - 1, a);
        b = step > 0 ? Math.min(n, b) : b;
        final List<Object> out = new ArrayList<>();
        for (int i = a; step > 0 ? i < b : i > b && i >= 0; i += step) {
            out.add(l.get(i));
        }
        return out;
    }

    private static Object both(Object a, Object b, java.util.function.BinaryOperator<Object> f) {
        if (a == null || b == null) {
            return null;
        }
        if (a instanceof List<?> x) {
            final List<Object> out = new ArrayList<>();
            for (int i = 0; i < x.size(); i++) {
                out.add(both(x.get(i), b instanceof List<?> y ? y.get(i) : b, f));
            }
            return out;
        }
        if (b instanceof List<?> y) {
            final List<Object> out = new ArrayList<>();
            y.forEach(e -> out.add(both(a, e, f)));
            return out;
        }
        return f.apply(a, b);
    }

    private static Object like(Random r, Object x, int depth, double missing) {
        if (r.nextDouble() < missing) {
            return null;
        }
        if (depth == 0 || !(x instanceof List<?> l)) {
            return depth == 0 ? (Object) number(r) : nested(r, depth, missing, 0, () -> number(r));
        }
        final List<Object> out = new ArrayList<>();
        l.forEach(e -> out.add(like(r, e, depth - 1, missing)));
        return out;
    }

    private static String broadcasts(Random r, int times) {
        final Map<String, java.util.function.DoubleBinaryOperator> ops = new LinkedHashMap<>();
        ops.put("+", (a, b) -> a + b);
        ops.put("-", (a, b) -> a - b);
        ops.put("*", (a, b) -> a * b);
        ops.put("/", (a, b) -> a / b);
        int n = 0;
        for (int t = 0; t < 700 * times; t++) {
            final int depth = 1 + r.nextInt(3);
            final int other = 1 + r.nextInt(depth);
            final double missing = r.nextBoolean() ? 0 : 0.12;
            final List<Object> x = plain(r, depth, missing, 4, () -> number(r));
            final List<Object> y = new ArrayList<>();
            x.forEach(e -> y.add(like(r, e, other - 1, missing)));
            if (x.size() < 2) {
                continue;
            }
            final Map<String, Object> in = Map.of("x", sheaf(x, depth, missing > 0, "float64"), "y", sheaf(y, other, missing > 0, "float64"));
            final String o = List.copyOf(ops.keySet()).get(r.nextInt(ops.size()));
            final var f = ops.get(o);
            same("x " + o + " y", in, both(x, y, (a, b) -> f.applyAsDouble((Double) a, (Double) b)), 0);
            same("y " + o + " x", in, both(y, x, (a, b) -> f.applyAsDouble((Double) a, (Double) b)), 0);
            same("where(x > y, x, y)", in, both(x, y, (a, b) -> (Double) a > (Double) b ? a : b), 0);
            n += 3;
        }
        return n + " operations";
    }

    private static String compiled(Random r, int times) {
        int n = 0;
        final DType[] types = {DType.BOOL, DType.INT8, DType.INT32, DType.INT64, DType.UINT8, DType.UINT64, DType.FLOAT32, DType.FLOAT64, DType.COMPLEX128};
        final Chance c = new Chance(r.nextLong());
        for (int k = 0; k < times; k++) {
            for (Op op : Op.all()) {
                final DType a = types[r.nextInt(types.length)];
                final Column[] x = new Column[op.arity];
                for (int i = 0; i < x.length; i++) {
                    x[i] = c.numbers(i == 0 ? a : types[r.nextInt(types.length)], 300);
                }
                final Column p;
                try {
                    Plan.mode = Plan.Mode.INTERPRET;
                    p = Calc.apply(op, x);
                    p.force();
                } catch (IllegalArgumentException | ArithmeticException e) {
                    // not for these types
                    continue;
                }
                Plan.mode = Plan.Mode.COMPILE;
                final Column q = Calc.apply(op, x);
                q.force();
                bits(op.name + " on " + Arrays.stream(x).map(z -> z.type.name()).toList(), p, q);
                n++;
            }
            for (int t = 0; t < 40; t++) {
                // expressions of several steps in one pass
                final String e = "a - a + " + expression(r, 4);
                final Map<String, Object> in = new LinkedHashMap<>();
                for (String name : List.of("a", "b", "c")) {
                    in.put(name, Sheaf.of(new Layout.Numbers(c.numbers(types[1 + r.nextInt(7)], 400))));
                }
                Plan.mode = Plan.Mode.INTERPRET;
                final Column p;
                try {
                    p = ((Sheaf) Sheaf.eval(e, in)).numbers();
                    p.force();
                } catch (IllegalArgumentException | ArithmeticException x) {
                    continue;
                }
                Plan.mode = Plan.Mode.COMPILE;
                final Column q = ((Sheaf) Sheaf.eval(e, in)).numbers();
                q.force();
                bits(e, p, q);
                n++;
            }
        }
        return n + " expressions";
    }

    private static String expression(Random r, int depth) {
        if (depth == 0 || r.nextInt(6) == 0) {
            return List.of("a", "b", "c", "2", "0.5", "7").get(r.nextInt(6));
        }
        return switch (r.nextInt(9)) {
            case 0 -> "sqrt(abs(" + expression(r, depth - 1) + "))";
            case 1 -> "sin(" + expression(r, depth - 1) + ")";
            case 2 -> "where(" + expression(r, depth - 1) + " > " + expression(r, depth - 1) + ", " + expression(r, depth - 1) + ", " + expression(r, depth - 1) + ")";
            case 3 -> "maximum(" + expression(r, depth - 1) + ", " + expression(r, depth - 1) + ")";
            default -> "(" + expression(r, depth - 1) + List.of(" + ", " - ", " * ", " / ", " + ").get(r.nextInt(5)) + expression(r, depth - 1) + ")";
        };
    }

    private static void bits(String what, Column p, Column q) {
        hold(p.type.equals(q.type), () -> what + ": " + p.type.name() + " interpreted, " + q.type.name() + " compiled");
        final String d = Shapes.difference(new Layout.Numbers(p), new Layout.Numbers(q), SAME);
        hold(d == null, () -> what + " is not the same interpreted and compiled: " + d);
    }

    private static String combinations(Random r, int times) {
        int n = 0;
        for (int t = 0; t < 400 * times; t++) {
            final List<Object> x = plain(r, 2, 0, 6, () -> (long) r.nextInt(100));
            final List<Object> y = new ArrayList<>();
            x.forEach(e -> y.add(nested(r, 1, 0, 4, () -> (long) r.nextInt(100))));
            final Map<String, Object> in = Map.of("x", sheaf(x, 2, false, "int64"), "y", sheaf(y, 2, false, "int64"));
            final int k = 1 + r.nextInt(3);
            final boolean again = r.nextBoolean();
            same("combinations(x, " + k + ", replacement=" + (again ? "True" : "False") + ")", in, at(x, 1, l -> {
                final List<Object> out = new ArrayList<>();
                pick((List<?>) l, k, 0, again, new ArrayList<>(), out);
                return out;
            }), 0);
            final List<Object> pairs = new ArrayList<>();
            for (int i = 0; i < x.size(); i++) {
                final List<Object> some = new ArrayList<>();
                for (Object a : (List<?>) x.get(i)) {
                    for (Object b : (List<?>) y.get(i)) {
                        some.add(List.of(a, b));
                    }
                }
                pairs.add(some);
            }
            same("cartesian([x, y])", in, pairs, 0);
            same("cartesian({'a': x, 'b': y}).a", in, at(pairs, 2, p -> ((List<?>) p).get(0)), 0);
            same("flatten(cartesian([x, y], nested=True), axis=2)", in, pairs, 0);
            n += 4;
        }
        return n + " products";
    }

    private static void pick(List<?> from, int k, int start, boolean again, List<Object> now, List<Object> out) {
        if (k == 0) {
            out.add(new ArrayList<>(now));
            return;
        }
        for (int i = start; i < from.size(); i++) {
            now.add(from.get(i));
            pick(from, k - 1, again ? i : i + 1, again, now, out);
            now.remove(now.size() - 1);
        }
    }

    private static String sorting(Random r, int times) {
        int n = 0;
        for (int t = 0; t < 700 * times; t++) {
            final double missing = r.nextBoolean() ? 0 : 0.15;
            final boolean nan = r.nextInt(3) == 0;
            final List<Object> x = plain(r, 2, missing, 9, () -> nan && r.nextInt(6) == 0 ? (Object) Double.NaN : (Object) (double) (r.nextInt(12) - 4));
            final Map<String, Object> in = Map.of("x", sheaf(x, 2, missing > 0, "float64"));
            for (boolean up : new boolean[] {true, false}) {
                // the numbers, what is no number, what is missing; equal ones stay in their order
                final Function<Object, Object> order = l -> {
                    final List<Placed> p = new ArrayList<>();
                    ((List<?>) l).forEach(e -> p.add(new Placed(p.size(), e)));
                    p.sort((a, b) -> {
                        final int i = a.value == null ? 2 : ((Double) a.value).isNaN() ? 1 : 0;
                        final int j = b.value == null ? 2 : ((Double) b.value).isNaN() ? 1 : 0;
                        return i != j ? i - j : i > 0 ? 0 : up ? Double.compare((Double) a.value, (Double) b.value) : Double.compare((Double) b.value, (Double) a.value);
                    });
                    return p;
                };
                same("sort(x, ascending=" + (up ? "True" : "False") + ")", in, at(x, 1, l -> ((List<?>) order.apply(l)).stream().map(p -> ((Placed) p).value).collect(java.util.stream.Collectors.toCollection(ArrayList::new))), 0);
                if (missing == 0) {
                    same("argsort(x, ascending=" + (up ? "True" : "False") + ")", in, at(x, 1, l -> ((List<?>) order.apply(l)).stream().map(p -> (Object) (long) ((Placed) p).at).toList()), 0);
                }
                n += 2;
            }
            if (!nan) {
                same("median(x, axis=1)", in, at(x, 1, l -> {
                    final double[] v = leaves(l).stream().mapToDouble(e -> (Double) e).sorted().toArray();
                    return v.length == 0 ? null : (Object) ((v[(v.length - 1) / 2] + v[v.length / 2]) / 2);
                }), 1e-15);
                if (missing == 0) {
                    same("top_k_values(x, 3)", in, at(x, 1, l -> ((List<?>) l).stream().sorted(Comparator.comparingDouble(e -> -(Double) e)).limit(3).toList()), 0);
                }
                n += 2;
            }
        }
        return n + " orders";
    }

    private static String groups(Random r, int times) {
        int n = 0;
        for (int t = 0; t < 500 * times; t++) {
            final List<Object> x = plain(r, 2, 0, 12, () -> (long) r.nextInt(6));
            final Map<String, Object> in = Map.of("x", sheaf(x, 2, false, "int64"));
            same("run_lengths(x)", in, at(x, 1, l -> {
                final List<Object> out = new ArrayList<>();
                Object last = null;
                for (Object e : (List<?>) l) {
                    if (e.equals(last)) {
                        out.set(out.size() - 1, (Long) out.get(out.size() - 1) + 1);
                    } else {
                        out.add(1L);
                    }
                    last = e;
                }
                return out;
            }), 0);
            same("unique(x)", in, at(x, 1, l -> ((List<?>) l).stream().distinct().toList()), 0);
            same("is_in(x, [1, 4])", in, at(x, 2, e -> e.equals(1L) || e.equals(4L)), 0);
            final List<Object> all = leaves(x);
            final Map<Object, List<Object>> by = new LinkedHashMap<>();
            for (int i = 0; i < all.size(); i++) {
                by.computeIfAbsent(all.get(i), k -> new ArrayList<>()).add((long) i);
            }
            if (!all.isEmpty()) {
                same("[[g.key, g.group] for g in group_by(arange(count(x)), flatten(x))]", in, by.entrySet().stream().map(e -> List.of(e.getKey(), e.getValue())).toList(), 0);
            }
            n += 4;
        }
        return n + " groupings";
    }

    private static String inverses(Random r, int times) {
        int n = 0;
        for (int t = 0; t < 220 * times; t++) {
            final Chance c = new Chance(r.nextLong());
            final Type type = c.type(3, false);
            final Sheaf x = Sheaf.of(c.array(type, c.less(12)));
            final Map<String, Object> in = new LinkedHashMap<>(Map.of("x", x, "k", (long) c.less(x.length() + 1)));
            law("concatenate([x[:k], x[k:]])", in, x);
            law("reverse(reverse(x, axis=0), axis=0)", in, x);
            law("x[argsort(arange(len(x)) * -1)][argsort(arange(len(x)) * -1)]", in, x);
            law("singletons(firsts(singletons(x)))", in, (Sheaf) Sheaf.eval("singletons(x)", in));
            law("unflatten(flatten(y, axis=1), num(y, axis=1))", with(in, "y", Sheaf.of(c.array(new Type.ListOf(Type.VAR, type, Meta.NONE), c.less(9)))), null);
            law("unzip(zip([x, x], depth_limit=1))[1]", in, x);
            law("from_json(to_json(y), schema=type(y))", with(in, "y", Sheaf.of(c.array(Type.of("var * {a: int64, b: ?float64, c: string}"), c.less(9)))), null);
            law("enforce_type(x, type(x))", in, x);
            n += 8;
        }
        return n + " laws";
    }

    private static Map<String, Object> with(Map<String, Object> m, String name, Object v) {
        m.put(name, v);
        return m;
    }

    /** An expression that has to give an array again; y when none is given. */
    private static void law(String expression, Map<String, Object> in, Sheaf want) {
        final Sheaf w = want == null ? (Sheaf) in.get("y") : want;
        final Object got;
        try {
            got = Sheaf.eval(expression, in);
        } catch (RuntimeException e) {
            throw new Wrong(expression + " with " + shown(in) + ": " + e.getMessage());
        }
        final Sheaf g = Sheaf.of(got);
        final String d = w.length() == 0 ? null : difference(w, g);
        hold(d == null, () -> expression + " of " + w.typeText() + " is not what it was: " + d + "\n        " + cut(w.list()));
    }

    static String difference(Sheaf x, Sheaf y) {
        if (x.isSingle() != y.isSingle()) {
            return "one is an element";
        }
        if (!x.type().equals(y.type())) {
            return "it is of type " + y.typeText() + " rather than " + x.typeText();
        }
        final String wrong = y.invalid();
        return wrong != null ? wrong : Shapes.difference(x.layout(), y.layout(), SAME);
    }

    private static String derivatives(Random r, int times) {
        final String[] f = {"sum(x * x * y)", "sum(sqrt(x * x + 1) * sin(y))", "sum(exp(x / 50) / (1 + y * y))", "sum(sum(x, axis=1) ** 2)", "sum(arctan2(x, y + 200))", "sum(log(x * x + 3) * y)",
            "sum(tanh(x / 40) * cos(y / 9))", "max(sum(x, axis=1)) * 2", "sum(where(x > y, x * 3, y * x))", "sum(flatten(combinations(x, 2))['0'] * 2) + sum(x)", "sum(sort(x)[:, :1] * 5)", "var(x) + mean(y) * mean(x)"};
        int n = 0;
        for (int t = 0; t < 8 * times; t++) {
            final List<Object> x = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                x.add(nested(r, 1, 0, 4, () -> r.nextDouble() * 20 - 10));
            }
            if (leaves(x).isEmpty()) {
                continue;
            }
            final List<Object> y = new ArrayList<>();
            x.forEach(e -> y.add(like(r, e, 1, 0)));
            for (String s : f) {
                final Object g = value(Sheaf.eval("grad(lambda x, y: " + s + ", x, y)[0]", Map.of("x", sheaf(x, 2, false, "float64"), "y", sheaf(y, 2, false, "float64"))));
                for (int i = 0; i < x.size(); i++) {
                    final List<Object> l = new ArrayList<>((List<?>) x.get(i));
                    x.set(i, l);
                    for (int j = 0; j < l.size(); j++) {
                        final double was = (Double) l.get(j);
                        final double h = 1e-5 * (1 + Math.abs(was));
                        l.set(j, was + h);
                        final double up = number(s, x, y);
                        l.set(j, was - h);
                        final double down = number(s, x, y);
                        l.set(j, was);
                        final double want = (up - down) / (2 * h);
                        final double got = ((Number) ((List<?>) ((List<?>) g).get(i)).get(j)).doubleValue();
                        final double size = Math.max(1, Math.max(Math.abs(want), Math.max(Math.abs(up), Math.abs(down)) * 1e-4));
                        hold(Math.abs(got - want) < 2e-4 * size, () -> "the derivative of " + s + " is " + got + ", differences give " + want + " with x = " + x + ", y = " + y);
                        n++;
                    }
                }
            }
        }
        for (int t = 0; t < times; t++) {
            n += derived(r);
        }
        return n + " derivatives";
    }

    /** Every operation on real numbers: its derivative and the derivative of that, by each operand. */
    private static int derived(Random r) {
        int n = 0;
        for (Op op : Op.all()) {
            if (op.arity > 2 || !java.util.EnumSet.of(Op.Rule.SAME, Op.Rule.FLOAT, Op.Rule.QUOTIENT).contains(op.rule) || op == Op.GCD || op == Op.LCM || op == Op.CONJUGATE) {
                continue;
            }
            for (int by = op == Op.POLYGAMMA ? 1 : 0; by < op.arity; by++) {
                if (op == Op.LDEXP && by == 1) {
                    continue;
                }
                final double x = op == Op.ARCCOSH ? 1.2 + r.nextDouble() : 0.15 + 0.7 * r.nextDouble();
                final double o = op == Op.POLYGAMMA || op == Op.LDEXP ? r.nextInt(5) : 1.1 + r.nextDouble();
                final String f = op.name + (op.arity == 1 ? "(x)" : by == 0 ? "(x, " + o + ")" : "(" + o + ", x)");
                String done = "sum(" + f + ")";
                for (int order = 1; order < 3; order++) {
                    final String last = done;
                    final double h = 1e-5;
                    final double up = one(last, x + h);
                    final double down = one(last, x - h);
                    final String g = "grad(lambda x: " + last + ", x)";
                    final double got = one("sum(" + g + ")", x);
                    final double want = (up - down) / (2 * h);
                    final double size = Math.max(1, Math.max(Math.abs(want), Math.max(Math.abs(up), Math.abs(down))));
                    hold(Math.abs(got - want) < 1e-5 * size, () -> g + " is " + got + " at " + x + ", differences give " + want);
                    done = "sum(" + g + ")";
                    n++;
                }
            }
        }
        return n;
    }

    private static double one(String s, double x) {
        return ((Number) value(Sheaf.eval(s, Map.of("x", Sheaf.of(new double[] {x}))))).doubleValue();
    }

    private static double number(String s, List<Object> x, List<Object> y) {
        return ((Number) value(Sheaf.eval(s, Map.of("x", sheaf(x, 2, false, "float64"), "y", sheaf(y, 2, false, "float64"))))).doubleValue();
    }

    private static String texts(Random r, int times) {
        final String[] words = {"", "a", "Muon", "électron", "ß", "日本語", "🙂🙂", "  two words ", "aXbXc", "ABC", "12", "x1", "\t", "naïve"};
        final Map<String, Function<String, Object>> f = new LinkedHashMap<>();
        f.put("str.upper(x)", s -> s.toUpperCase(java.util.Locale.ROOT));
        f.put("str.lower(x)", s -> s.toLowerCase(java.util.Locale.ROOT));
        f.put("str.length(x)", s -> (long) s.codePointCount(0, s.length()));
        f.put("str.reverse(x)", s -> new StringBuilder(s).reverse().toString());
        f.put("str.trim_whitespace(x)", String::strip);
        f.put("str.starts_with(x, 'a')", s -> s.startsWith("a"));
        f.put("str.match_substring(x, 'X')", s -> s.contains("X"));
        f.put("str.replace_substring(x, 'X', 'yy')", s -> s.replace("X", "yy"));
        f.put("str.split_pattern(x, 'X')", s -> List.of(s.split("X", -1)));
        f.put("str.repeat(x, 3)", s -> s.repeat(3));
        f.put("str.count_substring_regex(x, '[a-z]')", s -> s.chars().filter(c -> c >= 'a' && c <= 'z').count());
        f.put("x == 'a'", s -> s.equals("a"));
        f.put("str.slice(x, 1, 3)", s -> {
            final int[] c = s.codePoints().skip(1).limit(2).toArray();
            return new String(c, 0, c.length);
        });
        int n = 0;
        for (int t = 0; t < 60 * times; t++) {
            final List<Object> x = plain(r, 2, 0.1, 6, () -> words[r.nextInt(words.length)]);
            final Map<String, Object> in = Map.of("x", sheaf(x, 2, true, "string"));
            f.forEach((e, g) -> same(e, in, at(x, 2, s -> g.apply((String) s)), 0));
            n += f.size();
        }
        return n + " functions";
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Physics
    // ------------------------------------------------------------------------------------------------------------------

    private static Sheaf particles(Random r, int events, int most) {
        final List<Object> all = new ArrayList<>();
        for (int i = 0; i < events; i++) {
            all.add(nested(r, 1, 0, most, () -> {
                final Map<String, Object> p = new LinkedHashMap<>();
                p.put("pt", 1 - 20 * Math.log(1 - r.nextDouble()));
                p.put("eta", r.nextDouble() * 6 - 3);
                p.put("phi", (r.nextDouble() * 2 - 1) * Math.PI);
                p.put("mass", r.nextInt(3) == 0 ? 0 : r.nextDouble() * 5);
                return p;
            }));
        }
        return (Sheaf) Sheaf.eval("with_name(x, 'Momentum4D')", Map.of("x", Sheaf.of(all, Type.of("var * {pt: float64, eta: float64, phi: float64, mass: float64}"))));
    }

    private static String vectors(Random r, int times) {
        final Sheaf p = particles(r, 300 * times, 5);
        final Map<String, Object> in = new LinkedHashMap<>(Map.of("p", p));
        // a speed so near that of light that a double has no digits left for the difference says no more what it was made of
        in.put("h", Sheaf.eval("p[p.E < 300 * p.mass]", in));
        final String[][] laws = {
            {"p.px ** 2 + p.py ** 2", "p.pt ** 2"}, {"p.E ** 2 - p.p ** 2", "p.mass ** 2"}, {"arctan2(p.py, p.px)", "p.phi"}, {"arcsinh(p.pz / p.pt)", "p.eta"},
            {"(p[:, :1] + p[:, :1]).pt", "2 * p[:, :1].pt"}, {"cos(p.theta)", "p.pz / p.p"}, {"h.boost(h.to_beta3()).boost(-h.to_beta3()).pt", "h.pt"},
            {"0.5 * log((p.E + p.pz) / (p.E - p.pz))", "p.rapidity"}};
        int n = 0;
        for (String[] l : laws) {
            final Object a = value(Sheaf.eval(l[0], in));
            final Object b = value(Sheaf.eval(l[1], in));
            // the difference of large numbers has lost digits
            hold(near(a, b, 1e-6), () -> l[0] + " is not " + l[1] + ": " + cut(a) + " and " + cut(b));
            n += leaves(a).size();
        }
        final Sheaf q = (Sheaf) Sheaf.eval("combinations(p, 2, fields=['a', 'b'])", in);
        in.put("q", q);
        final Object m = value(Sheaf.eval("(q.a + q.b).mass", in));
        final Object w = value(Sheaf.eval("sqrt(maximum((q.a.E + q.b.E) ** 2 - (q.a.px + q.b.px) ** 2 - (q.a.py + q.b.py) ** 2 - (q.a.pz + q.b.pz) ** 2, 0))", in));
        hold(near(m, w, 1e-5), () -> "masses of pairs: " + cut(m) + " and " + cut(w));
        in.put("u", Sheaf.eval("combinations(without_parameters(p), 2, fields=['a', 'b'])", in));
        final Object s = value(Sheaf.eval("(u.a + u.b).mass", in));
        hold(near(s, m, 1e-12), () -> "records with a pt and a phi are not added as momenta: masses of pairs are " + cut(s) + " and " + cut(m));
        final Object d = value(Sheaf.eval("q.a.deltaR(q.b)", in));
        final Object e = value(Sheaf.eval("sqrt((q.a.eta - q.b.eta) ** 2 + ((q.a.phi - q.b.phi + 3 * 3.141592653589793) % (2 * 3.141592653589793) - 3.141592653589793) ** 2)", in));
        hold(near(d, e, 1e-9), () -> "distances of pairs: " + cut(d) + " and " + cut(e));
        return n + leaves(m).size() * 2 + " quantities";
    }

    private static boolean near(Object a, Object b, double tolerance) {
        final List<Object> x = leaves(a);
        final List<Object> y = leaves(b);
        if (x.size() != y.size()) {
            return false;
        }
        for (int i = 0; i < x.size(); i++) {
            final double p = ((Number) x.get(i)).doubleValue();
            final double q = ((Number) y.get(i)).doubleValue();
            if (!(Math.abs(p - q) <= tolerance * Math.max(1, Math.abs(q)))) {
                return false;
            }
        }
        return true;
    }

    private static String jets(Random r, int times) {
        final int events = 60 * times;
        final Sheaf p = particles(r, events, 25);
        int n = 0;
        for (String[] how : new String[][] {{"antikt", "-1"}, {"kt", "1"}, {"cambridge", "0"}}) {
            final Map<String, Object> in = Map.of("p", p);
            final List<?> got = (List<?>) value(Sheaf.eval("cluster(p, algorithm='" + how[0] + "', R=0.6, ptmin=5).pt", in));
            final Sheaf rap = (Sheaf) Sheaf.eval("zip([p.px, p.py, p.pz, p.E])", in);
            for (int e = 0; e < events; e++) {
                final List<Double> want = plainJets((List<?>) rap.get(e) instanceof List<?> l ? l : List.of(), Integer.parseInt(how[1]), 0.6, 5);
                final List<Object> have = new ArrayList<>((List<?>) got.get(e));
                final int at = e;
                hold(near(have, want, 1e-9), () -> how[0] + " finds jets of " + have + " in event " + at + ", plain loops " + want);
                n += want.size();
            }
        }
        return n + " jets";
    }

    /** The two nearest are put together until none is near, each time looked for among all. */
    private static List<Double> plainJets(List<?> particles, int p, double radius, double least) {
        final List<double[]> v = new ArrayList<>();
        for (Object o : particles) {
            final List<?> l = o instanceof Map<?, ?> m ? new ArrayList<>(m.values()) : (List<?>) o;
            v.add(l.stream().mapToDouble(x -> ((Number) x).doubleValue()).toArray());
        }
        final List<Double> out = new ArrayList<>();
        while (!v.isEmpty()) {
            double best = Double.POSITIVE_INFINITY;
            int a = -1;
            int b = -1;
            for (int i = 0; i < v.size(); i++) {
                final double di = Math.pow(Math.hypot(v.get(i)[0], v.get(i)[1]), 2 * p);
                if (di < best) {
                    best = di;
                    a = i;
                    b = -1;
                }
                for (int j = 0; j < i; j++) {
                    final double dj = Math.pow(Math.hypot(v.get(j)[0], v.get(j)[1]), 2 * p);
                    final double dy = rapidity(v.get(i)) - rapidity(v.get(j));
                    double f = Math.abs(Math.atan2(v.get(i)[1], v.get(i)[0]) - Math.atan2(v.get(j)[1], v.get(j)[0]));
                    f = f > Math.PI ? 2 * Math.PI - f : f;
                    final double d = Math.min(di, dj) * (dy * dy + f * f) / (radius * radius);
                    if (d < best) {
                        best = d;
                        a = i;
                        b = j;
                    }
                }
            }
            final double[] x = v.remove(a);
            if (b < 0) {
                if (Math.hypot(x[0], x[1]) >= least) {
                    out.add(Math.hypot(x[0], x[1]));
                }
            } else {
                final double[] y = v.get(b);
                for (int k = 0; k < 4; k++) {
                    y[k] += x[k];
                }
            }
        }
        out.sort(Collections.reverseOrder());
        return out;
    }

    private static double rapidity(double[] v) {
        return 0.5 * Math.log((v[3] + v[2]) / (v[3] - v[2]));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Bytes, files, other languages
    // ------------------------------------------------------------------------------------------------------------------

    private static String forth(Random r, int times) {
        final String[] programs = {
            "input x output y float64 output n int32 : go begin x i-> stack dup 0> while dup n <- stack 0 do x d-> y loop repeat drop ; go",
            "input x output y int64 variable s 1000 0 do i i * 7 mod s +! i 3 mod 0 = if s @ y <- stack then loop s @",
            "input x output y int32 : fib dup 2 < if drop 1 else dup 1 - recurse swap 2 - recurse + then ; 15 0 do i fib y <- stack loop",
            "input x output y int64 output z uint8 200 0 do x B-> stack dup 128 > if y <- stack else z <- stack then loop",
            "input x output y int64 : gcd begin dup while swap over mod repeat drop ; 60 1 do 60 1 do i j gcd y <- stack loop loop"};
        int n = 0;
        for (int t = 0; t < 6 * times; t++) {
            final java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            for (int k = 1 + r.nextInt(300); k >= 0; k--) {
                final int many = k == 0 ? 0 : 1 + r.nextInt(5);
                int4(b, many);
                for (int i = 0; i < many; i++) {
                    final long d = Double.doubleToRawLongBits(r.nextGaussian());
                    int4(b, (int) d);
                    int4(b, (int) (d >>> 32));
                }
            }
            while (b.size() < 256) {
                b.write(r.nextInt(256));
            }
            for (String p : programs) {
                final List<String> seen = new ArrayList<>();
                for (int how = 0; how < 3; how++) {
                    try (Machine m = Forth.cached(p).machine()) {
                        if (how == 1) {
                            m.slow();
                        } else if (how == 2) {
                            m.quick();
                        }
                        m.run(Map.of("x", b.toByteArray()));
                        final StringBuilder sb = new StringBuilder(Arrays.toString(m.stack())).append(m.variables());
                        m.outputs().forEach((k, v) -> sb.append(k).append(Arrays.toString(v.doubles())));
                        seen.add(sb.toString());
                    }
                }
                hold(seen.get(0).equals(seen.get(1)) && seen.get(0).equals(seen.get(2)), () -> "step by step and compiled do not give the same: " + p);
                n++;
            }
        }
        return n + " programs";
    }

    private static void int4(java.io.ByteArrayOutputStream b, int v) {
        for (int i = 0; i < 4; i++) {
            b.write(v >>> 8 * i);
        }
    }

    /** A line for a type, and the type. */
    private static String layout(Random r, int depth) {
        return switch (r.nextInt(depth == 0 ? 6 : 11)) {
            case 0 -> "int32";
            case 1 -> "> float64";
            case 2 -> "uint8";
            case 3 -> "string[uint16]";
            case 4 -> "varint";
            case 5 -> "float32";
            case 6 -> "var[uint8] * " + layout(r, depth - 1);
            case 7 -> "?[uint8] " + layout(r, 0);
            case 8 -> 1 + r.nextInt(3) + " * " + layout(r, depth - 1);
            default -> {
                final StringBuilder sb = new StringBuilder("{\"M\"");
                for (int i = 0, n = 1 + r.nextInt(4); i < n; i++) {
                    sb.append(", f").append(i).append(": ").append(r.nextInt(5) == 0 ? "uint3, g" + i + ": uint13" : layout(r, depth - 1));
                }
                yield sb.append(", skip[2]}").toString();
            }
        };
    }

    private static String packed(Random r, int times) {
        int n = 0;
        final byte[] known = {'E', 'V', 0, 2, 0x3f, (byte) 0x80, 0, 0, 0x40, 0, 0, 0, 1, 'a'};
        same("unpack(b, '> {\"EV\", x: var[uint16] * float32, name: string[uint8]}')", Map.of("b", known), Map.of("x", List.of(1.0, 2.0), "name", "a"), 0);
        for (int t = 0; t < 250 * times; t++) {
            final String d = "var * " + layout(r, 3);
            // chance makes the bytes, by the types of what it describes
            final Type type;
            try {
                type = Packed.read(new byte[0], d, 0, false).type();
            } catch (IllegalArgumentException e) {
                throw new Wrong("'" + d + "': " + e.getMessage());
            }
            final Sheaf x = Sheaf.of(small(new Chance(r.nextLong()), type, 1 + r.nextInt(12)));
            final byte[] b;
            try {
                b = Packed.write(x, d);
            } catch (IllegalArgumentException e) {
                // numbers of chance that do not fit the bits there are
                if (e.getMessage().contains("fit") || e.getMessage().contains("holds") || e.getMessage().contains("from 0")) {
                    continue;
                }
                throw new Wrong("'" + d + "' of " + cut(x.list()) + ": " + e.getMessage());
            }
            final Sheaf y = Packed.read(b, d, 0, false);
            final String w = difference(x, y);
            hold(w == null, () -> "'" + d + "' written and read back: " + w + ", from " + cut(x.list()));
            n++;
        }
        return n + " descriptions";
    }

    /** Numbers of chance, small where few bits hold them. */
    private static Layout small(Chance c, Type t, int n) {
        return switch (t) {
            case Type.Num k when k.of().isInteger() -> new Layout.Numbers(Column.of(DType.INT64, java.util.stream.LongStream.range(0, n).map(i -> c.less(8)).toArray()).cast(k.of()));
            case Type.ListOf l when l.size() >= 0 -> new Layout.Lists(Spans.regular(n, l.size()), small(c, l.of(), n * l.size()));
            case Type.ListOf l -> {
                final int[] counts = new int[n];
                int all = 0;
                for (int i = 0; i < n; i++) {
                    all += counts[i] = c.less(4);
                }
                yield new Layout.Lists(Spans.counts(counts), small(c, l.of(), all));
            }
            case Type.Rec r -> new Layout.Fields(r.names(), r.types().stream().map(f -> small(c, f, n)).toList(), n, r.meta());
            case Type.Opt o -> {
                final boolean[] in = new boolean[n];
                int k = 0;
                for (int i = 0; i < n; i++) {
                    in[i] = c.less(3) > 0;
                    k += in[i] ? 1 : 0;
                }
                final int[] at = new int[n];
                for (int i = 0, j = 0; i < n; i++) {
                    at[i] = in[i] ? j++ : Index.NOWHERE;
                }
                yield Layout.options(Index.of(at), small(c, o.of(), k));
            }
            default -> c.array(t, n);
        };
    }

    /** What a view of an event is, for the check. */
    public interface Seen {
        /** What a view of a hit is. */
        interface Hit {
            double x();

            int n();

            default double twice() {
                return 2 * x();
            }
        }

        long run();

        List<Hit> hits();

        String name();
    }

    /** The same, held by a record. */
    public record Kept(long run, List<Point> hits, String name) {
        /** A hit. */
        public record Point(double x, int n) {
        }
    }

    private static String views(Random r, int times) {
        final int events = 20_000 * times;
        final List<Object> rows = new ArrayList<>();
        double want = 0;
        for (int i = 0; i < events; i++) {
            final List<Object> hits = new ArrayList<>();
            for (int k = r.nextInt(5); k > 0; k--) {
                final double x = r.nextInt(1000) / 8.0;
                final int n = r.nextInt(9);
                want += 2 * x + n;
                final Map<String, Object> h = new LinkedHashMap<>();
                h.put("x", x);
                h.put("n", (long) n);
                hits.add(h);
            }
            final Map<String, Object> e = new LinkedHashMap<>();
            e.put("run", (long) i);
            e.put("hits", hits);
            e.put("name", "e" + i % 7);
            rows.add(e);
        }
        final Sheaf x = Sheaf.of(rows, Type.of("{run: int64, hits: var * {x: float64, n: int32}, name: string}"));
        double got = 0;
        double kept = 0;
        long runs = 0;
        for (Seen e : x.as(Seen.class)) {
            for (Seen.Hit h : e.hits()) {
                got += h.twice() + h.n();
            }
            runs += e.run() + e.name().length();
        }
        for (Kept e : x.as(Kept.class)) {
            for (Kept.Point h : e.hits()) {
                kept += 2 * h.x() + h.n();
            }
        }
        final double a = got;
        final double b = kept;
        final double c = want;
        final long s = runs;
        hold(a == c && b == c, () -> "views give " + a + " and " + b + ", plain loops " + c);
        hold(s == (long) events * (events - 1) / 2 + 2L * events, () -> "the runs add up to " + s);
        final String d = difference(x, Sheaf.of(x.as(Seen.class)));
        hold(d == null, () -> "views made into an array again: " + d);
        return events + " events";
    }

    private static String files(Random r, int times) throws IOException {
        final Path in = Files.createTempDirectory("sheaf-check");
        int n = 0;
        try {
            for (int t = 0; t < 4 * times; t++) {
                final Chance c = new Chance(r.nextLong());
                final Sheaf x = Sheaf.of(c.array(c.type(3, true), 1 + c.less(60)));
                for (String kind : List.of("sheaf", "parquet", "feather", "avro", "safetensors")) {
                    final String p = in.resolve("a" + t + "." + kind).toString();
                    x.write(p);
                    final Sheaf y = Sheaf.open(p);
                    final String d = difference(x, y);
                    hold(d == null, () -> x.typeText() + " written to a ." + kind + " file and read back: " + d);
                    final int from = c.less(x.length());
                    final String e = difference(x.slice(Sheaf.range((long) from, null, null)), Sheaf.open(p).slice(Sheaf.range((long) from, null, null)));
                    hold(e == null, () -> "a part of " + x.typeText() + " read from a ." + kind + " file: " + e);
                    n += 2;
                }
                // what other kinds of files have words for
                final Sheaf z = Sheaf.of(c.array(Type.of("{run: int64, met: float32, ok: bool, muon: var * {pt: float64, charge: int32}, w: var * float32}"), 1 + c.less(200)));
                for (String[] k : new String[][] {{"root", ""}, {"root", ", kind='rntuple'"}, {"json", ""}, {"jsonl", ""}}) {
                    final String p = in.resolve("b" + t + (k[1].isEmpty() ? "" : "n") + "." + k[0]).toString();
                    Sheaf.eval("write(z, p" + k[1] + ")", Map.of("z", z, "p", p));
                    // the columns of a tree say which are of the same records by their names
                    final Object y = Sheaf.eval(k[0].startsWith("json") ? "from_json(p, schema=type(z))" : k[1].isEmpty() ? "nest(read(p))" : "read(p)", Map.of("z", z, "p", p));
                    final String d = difference(z, (Sheaf) y);
                    hold(d == null, () -> z.typeText() + " written to a ." + k[0] + " file" + k[1] + " and read back: " + d);
                    n++;
                }
                final Sheaf q = Sheaf.dense(java.util.stream.DoubleStream.generate(r::nextGaussian).limit(12).toArray(), 3, 4);
                final String p = in.resolve("c" + t + ".npy").toString();
                q.write(p);
                final String d = difference(q, Sheaf.open(p));
                hold(d == null, () -> "a .npy file: " + d);
                n++;
            }
        } finally {
            try (Stream<Path> s = Files.walk(in)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException e) {
                        // one that is still mapped goes with the temporary folder
                    }
                });
            }
        }
        return n + " files";
    }

    /** What an expression stands on is found through the statements before it, and finding it writes nothing. */
    private static int tried(Path in, Path events) {
        final Session s = new Session();
        s.run("ev = read(" + Json.text(events.toString()) + "); cut = 0.5\ngood = ev.muon[ev.muon.pt > cut]; a, b = unzip(combinations(good, 2)); w = ones(len(ev)); s = sum(a.eta * b.eta, axis=1) * w");
        final Map<String, List<String>> all = s.needs("s[ev.met > 0]");
        hold(all.keySet().equals(Set.of("ev")) && new java.util.TreeSet<>(all.get("ev")).equals(new java.util.TreeSet<>(List.of("met", "muon.eta", "muon.pt"))), () -> "an expression after others is said to need " + all);
        int n = 1;
        final Path no = in.resolve("nothing.parquet");
        for (Catalog.Entry e : Catalog.all()) {
            if (e.signature.matches(".*\\bpath\\b.*")) {
                final String x = e.signature.startsWith("arrays") ? "[ev]" : "ev";
                final String call = e.name + "(" + x + (e.name.equals("pack") ? ", '{met: float64}'" : "") + ", path=" + Json.text(no.toString()) + ")";
                final List<String> needs = s.needs(call).getOrDefault("ev", List.of());
                hold(!Files.exists(no), () -> "finding what " + call + " needs has written the file");
                hold(needs.size() == 8, () -> call + " is said to need " + needs + " only");
                n++;
            }
        }
        return n;
    }

    private static String reads(Random r, int times) throws IOException {
        final Path in = Files.createTempDirectory("sheaf-check");
        final List<Path> made = new ArrayList<>();
        int n = 0;
        try {
            final Sheaf x = Sheaf.of(new Chance(r.nextLong()).array(Type.of("{run: int64, met: float64, muon: var * {pt: float64, eta: float64, charge: int32}, jet: var * {pt: float64, btag: float32}, name: string}"), 3000));
            for (String kind : List.of("parquet", "root", "tree.root", "sheaf")) {
                final Path p = in.resolve("events." + kind);
                made.add(p);
                Sheaf.eval("write(x, p" + (kind.equals("root") ? ", kind='rntuple')" : ")"), Map.of("x", x, "p", p.toString()));
                for (String e : List.of("sum(x.met)", "x.muon.pt[x.muon.pt > 0.5]", "sum(x.muon.pt[x.muon.charge > 0], axis=1) + x.met", "num(x.jet, axis=1)", "max(x[x.met > 0].jet.pt, axis=1)", "x[3].run", "x.name[:4]")) {
                    final Sheaf y = (Sheaf) Sheaf.eval(kind.startsWith("tree") ? "nest(read(p))" : "read(p)", Map.of("p", p.toString()));
                    final List<String> needs = y.needs(z -> Sheaf.eval(e, Map.of("x", z)));
                    final var seen = Sheaf.watch(() -> {
                        final Object v = Sheaf.eval(e, Map.of("x", y));
                        if (v instanceof Sheaf s) {
                            s.force();
                        }
                        return value(v);
                    });
                    final String d = close(seen.value(), value(Sheaf.eval(e, Map.of("x", x))), 0) ? null : "it is not the same as in memory";
                    hold(d == null, () -> e + " of a ." + kind + " file: " + d);
                    for (String s : seen.reads().keySet()) {
                        hold(needs.stream().anyMatch(k -> s.replace('_', '.').contains(k.replace('_', '.')) || k.replace('_', '.').contains(s.replace('_', '.')) || s.startsWith("n")),
                            () -> e + " of a ." + kind + " file needs " + needs + " and read " + seen.reads().keySet());
                    }
                    n++;
                }
            }
            n += tried(in, made.get(0));
        } finally {
            for (Path p : made) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    // one that is still mapped goes with the temporary folder
                }
            }
            try {
                Files.deleteIfExists(in);
            } catch (IOException e) {
                // as well
            }
        }
        return n + " computations";
    }

    private static String tables(Random r, int times) {
        int n = 0;
        for (int t = 0; t < 120 * times; t++) {
            final Chance c = new Chance(r.nextLong());
            final Sheaf x = Sheaf.of(c.array(Type.of("{run: int64, muon: var * {pt: float64, hits: var * int32}, w: float64}"), c.less(12)));
            final Map<String, Object> in = Map.of("x", x);
            final Object y = value(Sheaf.eval("from_dataframe(to_dataframe(x, how='outer'))", in));
            hold(close(y, x.list(), 0), () -> "a table made of " + cut(x.list()) + " and back gives " + cut(y));
            final long rows = ((List<?>) value(Sheaf.eval("to_dataframe(x.muon)", in))).size();
            final long want = (Long) value(Sheaf.eval("sum(num(x.muon.hits, axis=2))", in));
            hold(rows == want, () -> "a table has " + rows + " rows, there are " + want + " innermost elements");
            final Object back = value(Sheaf.eval("from_csv(to_csv(x), types=type(x))", in));
            hold(close(back, x.list(), 0), () -> "CSV of " + cut(x.list()) + " and back gives " + cut(back));
            n += 3;
        }
        return n + " tables";
    }

    private static String expressions(Random r, int times) {
        final Map<String, Object> in = Map.of("x", Sheaf.of(List.of(List.of(1.0, 2.0, 3.0), List.of(), List.of(4.0, 5.0)), Type.of("var * float64")));
        final Object[][] known = {
            {"1 + 2 * 3 ** 2", 19L}, {"-2 ** 2", -4L}, {"7 // 2 + 7 % 3", 4L}, {"-7 // 2", -4L}, {"1 < 2 < 3", true}, {"not True or True", true}, {"3 if 1 > 2 else 4", 4L},
            {"[i * i for i in range(5) if i % 2 == 0]", List.of(0L, 4L, 16L)}, {"(lambda a, b=2: a * b)(5)", 10L}, {"f(a) = a + 1; f(f(1))", 3L}, {"a, b = (1, 2); b - a", 1L},
            {"sum(x)", 15.0}, {"x[0, 1]", 2.0}, {"x[-1][::-1]", List.of(5.0, 4.0)}, {"sum(x[x > 1], axis=1)", List.of(5.0, 0.0, 9.0)}, {"num(x)", List.of(3L, 0L, 2L)},
            {"take(x, argmax(x, axis=1))", Arrays.asList(3.0, null, 5.0)}, {"take(x, [[0, 2], [], [1]])", List.of(List.of(1.0, 3.0), List.of(), List.of(5.0))}, {"take(x[[0, 2]], 1, first=1)", List.of(1.0, 4.0)},
            {"sum(array([[[1, 2], [3]], [[4]]]), axis=(1, ...))", List.of(6L, 4L)}, {"sort_by(x, lambda v: -v)[0]", List.of(3.0, 2.0, 1.0)}, {"(r = x[0]; s = sum(r); r / s * 6)", List.of(1.0, 2.0, 3.0)},
            {"{'a': 1, 'b': [1, 2]}['b'][1]", 2L}, {"'mu' + 'on'", "muon"}, {"0x1f + 1_000", 1031L}, {"x.sum(axis=1).max()", 9.0}, {"mean(x, axis=1)[0]", 2.0}, {"len(x)", 3L},
            {"# a remark\n5  # another", 5L}, {"firsts(x)", Arrays.asList(1.0, null, 4.0)}, {"flatten(x)[[0, -1]]", List.of(1.0, 5.0)}, {"any(x > 4, axis=1)", List.of(false, false, true)}};
        for (Object[] k : known) {
            same((String) k[0], in, k[1], 0);
        }
        final String[][] wrong = {{"foo(1)", "nothing is named 'foo'"}, {"x.pt", "no field 'pt'"}, {"x[5]", "5"}, {"x + [1, 2]", "do not go together"}, {"sum(x, axis=4)", "axis"}, {"1 +", "expected"}, {"summ(x)", "sum"}};
        for (String[] w : wrong) {
            try {
                final Object v = Sheaf.eval(w[0], in);
                throw new Wrong(w[0] + " gives " + cut(value(v)) + " rather than an error");
            } catch (Wrong e) {
                throw e;
            } catch (RuntimeException e) {
                hold(String.valueOf(e.getMessage()).contains(w[1]), () -> w[0] + " says '" + e.getMessage() + "', without '" + w[1] + "'");
            }
        }
        final Session s = new Session();
        s.run("Muon9(Momentum4D):\n    tight = pt > 20\n    near(o, r=0.4) = deltaR(o) < r\nm = with_name(zip({'pt': [10., 40.], 'eta': [0., 1.], 'phi': [0., 1.], 'mass': [1., 2.]}), 'Muon9')");
        hold(close(value(s.run("m.tight")), List.of(false, true), 0), () -> "a kind of record made from text does not know what it was told");
        hold(s.recipe("m.tight").size() == 2, () -> "what an expression stands on is not found");
        Behaviors.forget("Muon9");
        return known.length + wrong.length + 2 + " texts";
    }

    /** Libraries that are compiled hold a list of the functions there are: it is the catalog's. */
    private static String names(Random r, int times) throws IOException {
        final Set<String> all = new java.util.TreeSet<>();
        Catalog.all().forEach(e -> all.add(e.name));
        Op.all().stream().filter(o -> o.name.matches("[A-Za-z_]\\w*")).forEach(o -> all.add(o.name));
        final Set<String> cpp = new java.util.TreeSet<>();
        java.util.regex.Pattern.compile("SHEAF_(FUNCTION|TEXT)\\((\\w+)\\)").matcher(library("sphere_sheaf.hpp")).results()
            .forEach(m -> cpp.add((m.group(1).equals("TEXT") ? "str." : "") + m.group(2)));
        final String core = library("SphereSheafCore.jl");
        final int from = core.indexOf("const TABLE = \"\"\"") + 17;
        final Set<String> julia = new java.util.TreeSet<>();
        for (String w : core.substring(from, core.indexOf("\"\"\"", from)).strip().split("\\s+")) {
            julia.add(w.replaceFirst("[:+].*", ""));
        }
        for (Map.Entry<String, Set<String>> e : Map.of("C++", cpp, "Julia", julia).entrySet()) {
            final Set<String> less = new java.util.TreeSet<>(all);
            less.removeAll(e.getValue());
            // a type of the header has this name
            less.remove("slice");
            final Set<String> more = new java.util.TreeSet<>(e.getValue());
            more.removeAll(all);
            more.removeAll(List.of("name", "str.name"));
            if (e.getKey().equals("Julia")) {
                // those it has functions of its own for
                final int at = core.indexOf("function published()");
                java.util.regex.Pattern.compile(":(\\w+) => ").matcher(core.substring(at, core.indexOf("\nend\n", at))).results().forEach(m -> less.remove(m.group(1)));
            }
            hold(less.isEmpty() && more.isEmpty(), () -> "the library of " + e.getKey() + (less.isEmpty() ? "" : " lacks " + less) + (more.isEmpty() ? "" : " names " + more + ", which there is not"));
        }
        return all.size() + " names";
    }

    private static String library(String name) throws IOException {
        try (java.io.InputStream in = com.sphere.core.bridge.Bridge.class.getResourceAsStream("lib/" + name)) {
            return in != null ? new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                : Files.readString(Path.of("src", "com", "sphere", "core", "bridge", "lib", name));
        }
    }

    private static String server(Random r, int times) throws IOException {
        final String all = Main.of("{\"id\":1,\"do\":\"run\",\"text\":\"x = array([[1, 2], [3]]); x\",\"name\":\"y\"}", "{\"id\":2,\"do\":\"run\",\"text\":\"sum(x)\"}", "{\"id\":3,\"do\":\"get\",\"name\":\"y\"}",
            "{\"id\":4,\"do\":\"run\",\"text\":\"x.no\"}", "{\"id\":5,\"do\":\"drop\",\"drop\":[\"y\"]}", "{\"id\":6,\"do\":\"quit\"}");
        final String[] line = all.split("\n");
        hold(line.length == 6, () -> "6 answers were expected: " + all);
        final Map<?, ?> a = (Map<?, ?>) Json.parse(line[1]);
        hold("y".equals(a.get("name")) && "2 * var * int64".equals(a.get("type")), () -> line[1]);
        hold(line[2].contains("\"value\":6"), () -> line[2]);
        final Map<?, ?> g = (Map<?, ?>) Json.parse(line[3]);
        final Sheaf x = Pack.readTensors(Bytes.Source.of(java.util.Base64.getDecoder().decode((String) g.get("data"))));
        hold(close(x.list(), List.of(List.of(1L, 2L), List.of(3L)), 0), () -> "the array came as " + x.list());
        hold(line[4].contains("\"ok\":false") && line[4].contains("no field 'no'"), () -> line[4]);
        return "6 requests";
    }
}
