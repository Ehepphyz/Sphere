package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Everything about a vector from whatever is known of it. The relations between coordinates (px = pt cos phi, m² = (E-p)(E+p),
 * ...) are written once each with what they cost; what is asked for is found by the cheapest way through them from the fields
 * there are, whichever these are. A record of pt, eta, phi and mass, one of px, py, pz and E, or one of any mixture has the
 * same properties, and nothing on the way is computed twice or without need.
 */
final class Kinematics {

    private Kinematics() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The relations
    // ------------------------------------------------------------------------------------------------------------------

    private interface Formula {
        Column of(Column[] x);
    }

    private record Rule(String gives, String[] from, int cost, Formula formula) {
    }

    private static final List<Rule> RULES = new ArrayList<>();
    private static final Map<String, String> SAME = new HashMap<>();

    private static void same(String name, String... others) {
        for (String o : others) {
            SAME.put(o, name);
        }
    }

    private static void rule(String gives, String from, int cost, Formula f) {
        RULES.add(new Rule(gives, from.split(" "), cost, f));
    }

    private static Column mul(Column a, Column b) {
        return Calc.apply(Op.MULTIPLY, a, b);
    }

    private static Column add(Column a, Column b) {
        return Calc.apply(Op.ADD, a, b);
    }

    private static Column sub(Column a, Column b) {
        return Calc.apply(Op.SUBTRACT, a, b);
    }

    private static Column div(Column a, Column b) {
        return Calc.apply(Op.DIVIDE, a, b);
    }

    private static Column f(Op op, Column... x) {
        return Calc.apply(op, x);
    }

    private static Column half(Column a) {
        return Calc.over(Op.MULTIPLY, a, 0.5);
    }

    /** x|x|: a square that keeps the sign, and its inverse. */
    private static Column signedSquare(Column a) {
        return mul(a, f(Op.ABSOLUTE, a));
    }

    private static Column signedRoot(Column a) {
        return f(Op.COPYSIGN, f(Op.SQRT, f(Op.ABSOLUTE, a)), a);
    }

    /** 0/0 as 0: the direction of nothing. */
    private static Column ratio(Column a, Column b) {
        final Column q = div(a, b);
        return Calc.choose(f(Op.ISNAN, q), Calc.over(Op.MULTIPLY, b, 0.0), q);
    }

    static {
        same("x", "px");
        same("y", "py");
        same("z", "pz");
        same("rho", "pt", "r");
        same("rho2", "pt2");
        same("eta", "pseudorapidity");
        same("mag", "p");
        same("mag2", "p2");
        same("t", "E", "e", "energy");
        same("t2", "E2", "e2", "energy2");
        same("tau", "M", "m", "mass");
        same("tau2", "M2", "m2", "mass2");
        same("Et", "et", "transverse_energy");
        same("Et2", "et2", "transverse_energy2");
        same("mt", "Mt", "transverse_mass");
        same("mt2", "Mt2", "transverse_mass2");

        rule("x", "rho phi", 12, x -> mul(x[0], f(Op.COS, x[1])));
        rule("y", "rho phi", 12, x -> mul(x[0], f(Op.SIN, x[1])));
        rule("rho", "x y", 6, x -> f(Op.HYPOT, x[0], x[1]));
        rule("rho", "rho2", 4, x -> f(Op.SQRT, x[0]));
        rule("rho", "mag theta", 12, x -> mul(x[0], f(Op.SIN, x[1])));
        rule("rho", "mag eta", 13, x -> div(x[0], f(Op.COSH, x[1])));
        rule("rho2", "x y", 3, x -> add(f(Op.SQUARE, x[0]), f(Op.SQUARE, x[1])));
        rule("rho2", "rho", 1, x -> f(Op.SQUARE, x[0]));
        rule("phi", "x y", 20, x -> f(Op.ARCTAN2, x[1], x[0]));

        rule("z", "rho eta", 12, x -> mul(x[0], f(Op.SINH, x[1])));
        rule("z", "rho theta", 16, x -> div(x[0], f(Op.TAN, x[1])));
        rule("z", "mt rapidity", 12, x -> mul(x[0], f(Op.SINH, x[1])));
        rule("theta", "rho z", 20, x -> f(Op.ARCTAN2, x[0], x[1]));
        rule("theta", "eta", 30, x -> Calc.over(Op.MULTIPLY, f(Op.ARCTAN, f(Op.EXP, f(Op.NEGATIVE, x[0]))), 2.0));
        rule("eta", "rho z", 20, x -> f(Op.ARCSINH, ratio(x[1], x[0])));
        rule("eta", "theta", 30, x -> f(Op.NEGATIVE, f(Op.LOG, f(Op.TAN, half(x[0])))));
        rule("costheta", "z mag", 4, x -> ratio(x[0], x[1]));
        rule("costheta", "eta", 12, x -> f(Op.TANH, x[0]));
        rule("costheta", "theta", 12, x -> f(Op.COS, x[0]));
        rule("cottheta", "z rho", 4, x -> ratio(x[0], x[1]));
        rule("cottheta", "eta", 12, x -> f(Op.SINH, x[0]));
        rule("mag", "rho z", 6, x -> f(Op.HYPOT, x[0], x[1]));
        rule("mag", "rho eta", 12, x -> mul(x[0], f(Op.COSH, x[1])));
        rule("mag", "rho theta", 16, x -> div(x[0], f(Op.SIN, x[1])));
        rule("mag", "mag2", 4, x -> f(Op.SQRT, x[0]));
        rule("mag2", "rho2 z", 3, x -> add(x[0], f(Op.SQUARE, x[1])));
        rule("mag2", "mag", 1, x -> f(Op.SQUARE, x[0]));

        rule("t", "mag tau", 8, x -> f(Op.SQRT, f(Op.MAXIMUM, add(f(Op.SQUARE, x[0]), signedSquare(x[1])), Calc.over(Op.MULTIPLY,
            f(Op.ABSOLUTE, x[1]), 0.0))));
        rule("t", "mt rapidity", 12, x -> mul(x[0], f(Op.COSH, x[1])));
        rule("t2", "t", 1, x -> f(Op.SQUARE, x[0]));
        // (E-p)(E+p) keeps the digits that E² - p² loses
        rule("tau2", "t mag", 3, x -> mul(sub(x[0], x[1]), add(x[0], x[1])));
        rule("tau2", "tau", 2, x -> signedSquare(x[0]));
        rule("tau", "tau2", 5, x -> signedRoot(x[0]));
        rule("beta", "mag t", 3, x -> ratio(x[0], x[1]));
        rule("gamma", "t tau", 3, x -> div(x[0], x[1]));
        rule("mt2", "rho tau", 4, x -> add(f(Op.SQUARE, x[0]), signedSquare(x[1])));
        rule("mt2", "t z", 5, x -> mul(sub(x[0], x[1]), add(x[0], x[1])));
        rule("mt", "mt2", 5, x -> f(Op.SQRT, x[0]));
        rule("mt2", "mt", 2, x -> f(Op.SQUARE, x[0]));
        // none when there is more momentum along the axis than energy
        rule("rapidity", "z mt2", 20, x -> f(Op.ARCSINH, ratio(x[0], f(Op.SQRT, x[1]))));
        rule("Et", "t eta", 13, x -> div(x[0], f(Op.COSH, x[1])));
        rule("Et", "t rho mag", 5, x -> mul(x[0], ratio(x[1], x[2])));
        rule("Et2", "Et", 1, x -> f(Op.SQUARE, x[0]));
    }

    static String canonical(String name) {
        return SAME.getOrDefault(name, name);
    }

    static boolean isQuantity(String name) {
        final String n = canonical(name);
        return RULES.stream().anyMatch(r -> r.gives.equals(n)) || "phi".equals(n);
    }

    /** How many dimensions there are to some coordinates: 4 with an energy or a mass, 3 with a longitudinal one, else 2. */
    static int dimensions(java.util.Collection<String> names) {
        final Set<String> known = new HashSet<>();
        names.stream().map(Kinematics::canonical).filter(Kinematics::isQuantity).forEach(known::add);
        final Map<String, Rule> ways = ways(Set.copyOf(known));
        return known.contains("t") || ways.containsKey("t") ? 4 : known.contains("z") || ways.containsKey("z") ? 3 : 2;
    }

    /** The names of all there is to ask, synonyms aside. */
    static List<String> quantities() {
        final Set<String> all = new java.util.LinkedHashSet<>();
        RULES.forEach(r -> all.add(r.gives));
        return List.copyOf(all);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The cheapest way
    // ------------------------------------------------------------------------------------------------------------------

    private static final Map<Set<String>, Map<String, Rule>> WAYS = new ConcurrentHashMap<>();

    /** For what can be known from some coordinates, the last step of the cheapest way to it. */
    private static Map<String, Rule> ways(Set<String> known) {
        return WAYS.computeIfAbsent(known, k -> {
            final Map<String, Integer> cost = new HashMap<>();
            final Map<String, Rule> best = new HashMap<>();
            k.forEach(n -> cost.put(n, 0));
            boolean better = true;
            while (better) {
                better = false;
                for (Rule r : RULES) {
                    int c = r.cost;
                    boolean all = !k.contains(r.gives);
                    for (String n : r.from) {
                        all &= cost.containsKey(n);
                        c += cost.getOrDefault(n, 0);
                    }
                    if (all && c < cost.getOrDefault(r.gives, Integer.MAX_VALUE)) {
                        cost.put(r.gives, c);
                        best.put(r.gives, r);
                        better = true;
                    }
                }
            }
            return best;
        });
    }

    /** A vector: the fields that are coordinates, and what was computed of it. */
    static final class Vector {
        final Layout.Fields record;
        /** Coordinates by their one name, and the fields that hold them. */
        private final Map<String, Layout> known = new LinkedHashMap<>();
        private final Map<String, Rule> ways;
        private Map<String, Column> done = new HashMap<>();

        Vector(Layout.Fields r) {
            record = r;
            for (int i = 0; i < r.contents.size(); i++) {
                final String n = canonical(r.name(i));
                if (isQuantity(n)) {
                    known.putIfAbsent(n, r.contents.get(i));
                }
            }
            ways = ways(Set.copyOf(known.keySet()));
        }

        boolean has(String quantity) {
            final String q = canonical(quantity);
            return known.containsKey(q) || ways.containsKey(q);
        }

        /** 4 with an energy or a mass, 3 with a longitudinal coordinate, else 2; as its name says when it has one. */
        int dimensions() {
            final String name = record.meta.record();
            if (name != null && name.endsWith("D") && name.length() > 1 && Character.isDigit(name.charAt(name.length() - 2))) {
                return name.charAt(name.length() - 2) - '0';
            }
            return has("t") ? 4 : has("z") ? 3 : 2;
        }

        boolean isMomentum() {
            final String name = record.meta.record();
            if (name != null && (name.startsWith("Vector") || name.startsWith("Momentum"))) {
                return name.startsWith("Momentum");
            }
            return record.names != null && record.names.stream().anyMatch(n -> SAME.containsKey(n) && !n.equals("r"));
        }

        private void needs(String quantity, Set<String> fields) {
            final String q = canonical(quantity);
            if (known.containsKey(q)) {
                fields.add(q);
                return;
            }
            final Rule r = ways.get(q);
            if (r == null) {
                throw new IllegalArgumentException("no " + quantity + " can be found from " + String.join(", ", known.keySet().isEmpty()
                    ? List.of("no coordinate") : known.keySet()));
            }
            for (String n : r.from) {
                needs(n, fields);
            }
        }

        private Column get(String quantity) {
            final String q = canonical(quantity);
            final Column c = done.get(q);
            if (c != null) {
                return c;
            }
            final Rule r = ways.get(q);
            final Column[] x = new Column[r.from.length];
            for (int i = 0; i < x.length; i++) {
                x[i] = get(r.from[i]);
            }
            final Column v = r.formula.of(x);
            done.put(q, v);
            return v;
        }
    }

    /** One quantity of one vector. */
    record Want(Vector of, String quantity) {
    }

    /** What is made of quantities at the same places. */
    interface Make {
        Column[] of(Column[] x);
    }

    /** Some quantities of vectors at the same places, and what is made of them: one array for each column given back. */
    static Layout[] compute(String name, Want[] wants, Make make) {
        final List<Layout> fields = new ArrayList<>();
        final List<Want> which = new ArrayList<>();
        final Map<Vector, Set<String>> need = new LinkedHashMap<>();
        for (Want w : wants) {
            w.of.needs(w.quantity, need.computeIfAbsent(w.of, k -> new HashSet<>()));
        }
        need.forEach((v, names) -> v.known.forEach((n, field) -> {
            if (names.contains(n)) {
                fields.add(field);
                which.add(new Want(v, n));
            }
        }));
        return Broadcast.together(fields, (x, depth) -> {
            for (Layout y : x) {
                if (!(y instanceof Layout.Numbers)) {
                    if (y instanceof Layout.Text) {
                        throw new IllegalArgumentException("a coordinate of a vector is a number, not text");
                    }
                    return null;
                }
            }
            for (Vector v : need.keySet()) {
                v.done = new HashMap<>();
            }
            for (int i = 0; i < x.length; i++) {
                final Column c = ((Layout.Numbers) x[i]).column;
                which.get(i).of.done.put(which.get(i).quantity, c);
            }
            final Column[] c = new Column[wants.length];
            for (int i = 0; i < c.length; i++) {
                c[i] = wants[i].of.get(wants[i].quantity);
            }
            final Column[] out = make.of(c);
            final Layout[] l = new Layout[out.length];
            for (int i = 0; i < l.length; i++) {
                l[i] = new Layout.Numbers(out[i]);
            }
            return l;
        });
    }

    static Layout quantity(Vector v, String name) {
        final String q = canonical(name);
        if (v.known.containsKey(q)) {
            return v.known.get(q);
        }
        return compute(name, new Want[] {new Want(v, q)}, x -> x)[0];
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What records named as vectors do
    // ------------------------------------------------------------------------------------------------------------------

    private static final String[][] CARTESIAN = {{"x", "y", "z", "t"}, {"px", "py", "pz", "E"}};

    private static Layout.Fields cartesian(boolean momentum, int dims, Layout[] c, int length) {
        final List<String> names = new ArrayList<>();
        final List<Layout> contents = new ArrayList<>();
        for (int i = 0; i < dims; i++) {
            names.add(CARTESIAN[momentum ? 1 : 0][i]);
            contents.add(c[i]);
        }
        return new Layout.Fields(names, contents, length, Meta.named(name(momentum, dims)));
    }

    static String name(boolean momentum, int dims) {
        return (momentum ? "Momentum" : "Vector") + dims + "D";
    }

    private static Want[] wants(int dims, Vector... v) {
        final Want[] w = new Want[dims * v.length];
        for (int k = 0; k < v.length; k++) {
            for (int i = 0; i < dims; i++) {
                w[k * dims + i] = new Want(v[k], CARTESIAN[0][i]);
            }
        }
        return w;
    }

    /** The components a sum of vectors adds up. */
    static Layout.Fields summed(Layout.Fields r) {
        final Vector v = new Vector(r);
        final int d = v.dimensions();
        return cartesian(v.isMomentum(), d, compute("sum", wants(d, v), x -> x), r.length);
    }

    /** An operation between vectors, or of one with a number; null when it has no meaning for them. */
    static Layout operator(Op op, Layout[] x) {
        final Vector a = x[0] instanceof Layout.Fields r ? new Vector(r) : null;
        final Vector b = x.length > 1 && x[1] instanceof Layout.Fields r ? new Vector(r) : null;
        if (x.length == 1) {
            if (op == Op.NEGATIVE || op == Op.POSITIVE) {
                final int d = a.dimensions();
                return cartesian(a.isMomentum(), d, compute(op.name, wants(d, a), c -> each(c, k -> f(op, k))), x[0].length);
            }
            if (op == Op.ABSOLUTE || op == Op.SQUARE) {
                final String[] q = op == Op.ABSOLUTE ? new String[] {"rho", "mag", "tau"} : new String[] {"rho2", "mag2", "tau2"};
                return quantity(a, q[a.dimensions() - 2]);
            }
            return null;
        }
        if (a != null && b != null) {
            final int d = Math.min(a.dimensions(), b.dimensions());
            if (op == Op.ADD || op == Op.SUBTRACT) {
                if (a.dimensions() != b.dimensions()) {
                    throw new IllegalArgumentException("a vector of " + a.dimensions() + " dimensions and one of " + b.dimensions()
                        + " have no " + (op == Op.ADD ? "sum" : "difference") + ": take the same part of both");
                }
                return cartesian(a.isMomentum() && b.isMomentum(), d, compute(op.name, wants(d, a, b), c -> {
                    final Column[] o = new Column[d];
                    for (int i = 0; i < d; i++) {
                        o[i] = f(op, c[i], c[d + i]);
                    }
                    return o;
                }), x[0].length);
            }
            if (op == Op.EQUAL || op == Op.NOT_EQUAL) {
                return compute(op.name, wants(d, a, b), c -> {
                    Column all = f(op, c[0], c[d]);
                    for (int i = 1; i < d; i++) {
                        all = f(op == Op.EQUAL ? Op.LOGICAL_AND : Op.LOGICAL_OR, all, f(op, c[i], c[d + i]));
                    }
                    return new Column[] {all};
                })[0];
            }
            throw new IllegalArgumentException("'" + op.name + "' has no meaning between two vectors: there are a @ b, a.dot(b), a.cross(b)");
        }
        final Vector v = a != null ? a : b;
        final Layout other = a != null ? x[1] : x[0];
        if (!(other instanceof Layout.Numbers n) || !(op == Op.MULTIPLY || op == Op.DIVIDE && a != null)) {
            if (op == Op.POWER && other instanceof Layout.Numbers n && n.column.literal && n.length > 0 && n.column.real(0) == 2) {
                return operator(Op.SQUARE, new Layout[] {x[0]});
            }
            return null;
        }
        final int d = v.dimensions();
        return cartesian(v.isMomentum(), d, compute(op.name, wants(d, v), c -> each(c, k -> f(op, k, n.column))), x[0].length);
    }

    private static Column[] each(Column[] c, java.util.function.UnaryOperator<Column> f) {
        final Column[] o = new Column[c.length];
        for (int i = 0; i < o.length; i++) {
            o[i] = f.apply(c[i]);
        }
        return o;
    }

    private static Column minus(Column a, Column b) {
        return sub(a, b);
    }

    /** What two vectors give together, by name; null when there is no such. */
    static Layout between(String name, Layout.Fields r, Layout.Fields s) {
        final Vector a = new Vector(r);
        final Vector b = new Vector(s);
        return switch (name) {
            case "dot" -> {
                final int d = Math.min(a.dimensions(), b.dimensions());
                yield compute(name, wants(d, a, b), c -> {
                    if (d == 4) {
                        final Column space = add(add(mul(c[0], c[4]), mul(c[1], c[5])), mul(c[2], c[6]));
                        return new Column[] {sub(mul(c[3], c[7]), space)};
                    }
                    Column sum = mul(c[0], c[d]);
                    for (int i = 1; i < d; i++) {
                        sum = add(sum, mul(c[i], c[d + i]));
                    }
                    return new Column[] {sum};
                })[0];
            }
            case "cross" -> cartesian(a.isMomentum() && b.isMomentum(), 3, compute(name, wants(3, a, b), c -> new Column[] {
                sub(mul(c[1], c[5]), mul(c[2], c[4])), sub(mul(c[2], c[3]), mul(c[0], c[5])), sub(mul(c[0], c[4]), mul(c[1], c[3]))}),
                r.length);
            case "deltaphi" -> compute(name, new Want[] {new Want(a, "phi"), new Want(b, "phi")}, c -> new Column[] {
                f(Op.DELTA_PHI, c[0], c[1])})[0];
            case "deltaeta" -> compute(name, new Want[] {new Want(a, "eta"), new Want(b, "eta")}, c -> new Column[] {minus(c[0], c[1])})[0];
            case "deltaR", "deltaR2" -> distance(name, "eta", a, b);
            case "deltaRapidityPhi", "deltaRapidityPhi2" -> distance(name.replace("RapidityPhi", "R"), "rapidity", a, b);
            case "deltaangle" -> compute(name, wants(3, a, b), c -> {
                // from the cross product too: near 0 the cosine alone says nothing
                final Column dot = add(add(mul(c[0], c[3]), mul(c[1], c[4])), mul(c[2], c[5]));
                final Column x = sub(mul(c[1], c[5]), mul(c[2], c[4]));
                final Column y = sub(mul(c[2], c[3]), mul(c[0], c[5]));
                final Column z = sub(mul(c[0], c[4]), mul(c[1], c[3]));
                return new Column[] {f(Op.ARCTAN2, f(Op.HYPOT, f(Op.HYPOT, x, y), z), dot)};
            })[0];
            case "boost", "boost_p4", "boost_beta3", "boostCM_of", "boostCM_of_p4", "boostCM_of_beta3" -> boost(a, b, name.startsWith("boostCM"));
            case "isclose" -> {
                final int d = Math.min(a.dimensions(), b.dimensions());
                yield compute(name, wants(d, a, b), c -> {
                    Column all = Calc.isClose(c[0], c[d], 1e-5, 1e-8, false);
                    for (int i = 1; i < d; i++) {
                        all = f(Op.LOGICAL_AND, all, Calc.isClose(c[i], c[d + i], 1e-5, 1e-8, false));
                    }
                    return new Column[] {all};
                })[0];
            }
            default -> null;
        };
    }

    private static Layout distance(String name, String along, Vector a, Vector b) {
        return compute(name, new Want[] {new Want(a, along), new Want(a, "phi"), new Want(b, along), new Want(b, "phi")}, c -> {
            final Column d = minus(c[0], c[2]);
            final Column p = f(Op.DELTA_PHI, c[1], c[3]);
            return new Column[] {name.endsWith("2") ? add(f(Op.SQUARE, d), f(Op.SQUARE, p)) : f(Op.HYPOT, d, p)};
        })[0];
    }

    /** a seen from where something of momentum b, or of speed b when it has three dimensions, is at rest; or the other way. */
    private static Layout boost(Vector a, Vector b, boolean toRest) {
        final boolean speed = b.dimensions() == 3;
        final Want[] w = speed ? join(wants(4, a), wants(3, b)) : join(wants(4, a), wants(4, b));
        return cartesian(a.isMomentum(), 4, compute("boost", w, c -> {
            Column bx = speed ? c[4] : div(c[4], c[7]);
            Column by = speed ? c[5] : div(c[5], c[7]);
            Column bz = speed ? c[6] : div(c[6], c[7]);
            if (toRest) {
                bx = f(Op.NEGATIVE, bx);
                by = f(Op.NEGATIVE, by);
                bz = f(Op.NEGATIVE, bz);
            }
            final Column b2 = add(add(f(Op.SQUARE, bx), f(Op.SQUARE, by)), f(Op.SQUARE, bz));
            final Column g = f(Op.RECIPROCAL, f(Op.SQRT, Calc.over(Op.ADD, f(Op.NEGATIVE, b2), 1.0)));
            final Column bp = add(add(mul(bx, c[0]), mul(by, c[1])), mul(bz, c[2]));
            // (g - 1)/b² = g²/(g + 1), which has a value at rest too
            final Column k = add(mul(div(f(Op.SQUARE, g), Calc.over(Op.ADD, g, 1.0)), bp), mul(g, c[3]));
            return new Column[] {add(c[0], mul(k, bx)), add(c[1], mul(k, by)), add(c[2], mul(k, bz)), mul(g, add(c[3], bp))};
        }), a.record.length);
    }

    private static Want[] join(Want[] a, Want[] b) {
        final Want[] w = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, w, a.length, b.length);
        return w;
    }

    /** What a vector gives with numbers beside it (angles, factors) or alone, by name; null when there is no such. */
    static Layout alone(String name, Layout.Fields r, Column[] with) {
        final Vector v = new Vector(r);
        final int d = v.dimensions();
        final boolean m = v.isMomentum();
        return switch (name) {
            case "unit" -> {
                final String size = d == 2 ? "rho" : d == 3 ? "mag" : "tau";
                final Want[] w = join(wants(d, v), new Want[] {new Want(v, size)});
                yield cartesian(m, d, compute(name, w, c -> {
                    final Column[] o = new Column[d];
                    for (int i = 0; i < d; i++) {
                        o[i] = div(c[i], f(Op.ABSOLUTE, c[d]));
                    }
                    return o;
                }), r.length);
            }
            case "scale" -> cartesian(m, d, compute(name, wants(d, v), c -> each(c, k -> mul(k, with[0]))), r.length);
            case "rotateZ", "rotateX", "rotateY" -> {
                final int i = name.endsWith("Z") ? 0 : name.endsWith("X") ? 1 : 2;
                final int j = (i + 1) % 3;
                yield cartesian(m, d, compute(name, wants(d, v), c -> {
                    final Column cos = f(Op.COS, with[0]);
                    final Column sin = f(Op.SIN, with[0]);
                    final Column[] o = c.clone();
                    o[i] = sub(mul(c[i], cos), mul(c[j], sin));
                    o[j] = add(mul(c[i], sin), mul(c[j], cos));
                    return o;
                }), r.length);
            }
            case "boostX", "boostY", "boostZ" -> {
                final int i = name.charAt(5) - 'X';
                yield cartesian(m, 4, compute(name, wants(4, v), c -> {
                    final Column g = f(Op.RECIPROCAL, f(Op.SQRT, Calc.over(Op.ADD, f(Op.NEGATIVE, f(Op.SQUARE, with[0])), 1.0)));
                    final Column[] o = c.clone();
                    o[i] = mul(g, add(c[i], mul(with[0], c[3])));
                    o[3] = mul(g, add(c[3], mul(with[0], c[i])));
                    return o;
                }), r.length);
            }
            case "to_beta3" -> cartesian(false, 3, compute(name, wants(4, v), c -> new Column[] {div(c[0], c[3]), div(c[1], c[3]),
                div(c[2], c[3])}), r.length);
            default -> {
                final List<String> names = coordinates(name);
                if (names == null) {
                    yield null;
                }
                final Want[] w = new Want[names.size()];
                for (int i = 0; i < w.length; i++) {
                    w[i] = new Want(v, names.get(i));
                }
                final Layout[] c = compute(name, w, x -> x);
                final boolean p = name.contains("pt") || name.contains("px") || m;
                yield new Layout.Fields(names, List.of(c), r.length, Meta.named(name(p, w.length)));
            }
        };
    }

    /** The coordinates a conversion such as to_ptphietamass is into. */
    private static List<String> coordinates(String name) {
        if (!name.startsWith("to_")) {
            return null;
        }
        String s = name.substring(3);
        final List<String> all = new ArrayList<>();
        final List<String> known = List.of("theta", "energy", "mass", "rho", "phi", "eta", "tau", "px", "py", "pz", "pt", "E", "x", "y",
            "z", "t");
        while (!s.isEmpty()) {
            String found = null;
            for (String k : known) {
                if (s.startsWith(k)) {
                    found = k;
                    break;
                }
            }
            if (found == null) {
                return null;
            }
            all.add(found);
            s = s.substring(found.length());
        }
        return all.size() >= 2 && all.size() <= 4 ? all : null;
    }
}
