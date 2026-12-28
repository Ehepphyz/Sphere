package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * What records of a name know and can do: properties computed from their fields, methods, a meaning for the operators, what is
 * added up in a sum. A kind of record is a page of formulas ({@link #define}), and may be a special case of another.
 *
 * <pre>
 * Jet(Momentum4D): tight = (pt > 30) &amp; (abs(eta) &lt; 2.5); near(o, r=0.4) = deltaR(o) &lt; r; a + b = Jet(px=a.px+b.px, ...)
 * </pre>
 *
 * <p>The momenta of particles are kinds that are always there: Vector2D, 3D, 4D and Momentum2D, 3D, 4D, whatever coordinates
 * the records hold ({@link Kinematics}). Records with a pt and a phi, or a px and a py, are momenta by themselves, whatever
 * their name: adding their angles up field by field would give numbers that look right and mean nothing.
 */
public final class Behaviors {

    /** A property: an element for each record. */
    public interface Property {
        Layout of(Layout.Fields records);
    }

    /** The meaning of an operator when an operand at least is a record of the kind; null when it has none. */
    public interface Operator {
        Layout of(Layout[] operands);
    }

    public interface Method {
        Object call(Sheaf self, List<Object> args, Map<String, Object> named);
    }

    private static final class Kind {
        final String name;
        final String parent;
        final Map<String, Property> properties = new LinkedHashMap<>();
        final Map<String, Method> methods = new LinkedHashMap<>();
        final Map<String, Operator> operators = new LinkedHashMap<>();
        final Map<String, UnaryOperator<Layout.Fields>> reductions = new LinkedHashMap<>();
        String text;

        Kind(String name, String parent) {
            this.name = name;
            this.parent = parent;
        }
    }

    private static final Map<String, Kind> KINDS = new ConcurrentHashMap<>();

    static {
        for (String family : List.of("Vector", "Momentum")) {
            for (int d = 2; d <= 4; d++) {
                final Kind k = new Kind(family + d + "D", null);
                k.reductions.put("sum", Kinematics::summed);
                for (String m : List.of("dot", "cross", "deltaphi", "deltaeta", "deltaR", "deltaR2", "deltaRapidityPhi", "deltaRapidityPhi2",
                    "deltaangle", "boost", "boost_p4", "boost_beta3", "boostCM_of", "boostCM_of_p4", "boostCM_of_beta3", "isclose")) {
                    k.methods.put(m, (self, args, named) -> pair(m, self, args));
                }
                for (String m : List.of("unit", "scale", "rotateX", "rotateY", "rotateZ", "boostX", "boostY", "boostZ", "to_beta3")) {
                    k.methods.put(m, (self, args, named) -> alone(m, self, args));
                }
                KINDS.put(k.name, k);
            }
        }
        // what events are made of
        for (String kind : List.of("Particle", "Jet")) {
            KINDS.put(kind, new Kind(kind, "Momentum4D"));
        }
    }

    private Behaviors() {
    }

    private static Object pair(String name, Sheaf self, List<Object> args) {
        if (args.size() != 1) {
            throw new IllegalArgumentException(name + " takes one other vector");
        }
        return Sheaf.together(Broadcast.Rules.ALL, (x, depth) -> {
            if (!(x[0] instanceof Layout.Fields a) || !(x[1] instanceof Layout.Fields b)) {
                if (Broadcast.isLeaf(x[0]) && Broadcast.isLeaf(x[1]) && x[1] instanceof Layout.Numbers) {
                    throw new IllegalArgumentException(name + " takes another vector, not a number");
                }
                return null;
            }
            return new Layout[] {Kinematics.between(name, a, b)};
        }, self, Sheaf.of(args.get(0)))[0];
    }

    private static Object alone(String name, Sheaf self, List<Object> args) {
        final Sheaf[] x = new Sheaf[args.size() + 1];
        x[0] = self;
        for (int i = 0; i < args.size(); i++) {
            x[i + 1] = Sheaf.of(args.get(i));
        }
        if (args.isEmpty() && (name.startsWith("rotate") || name.startsWith("boost") || name.equals("scale"))) {
            throw new IllegalArgumentException(name + " takes a number");
        }
        return Sheaf.together(Broadcast.Rules.ALL, (y, depth) -> {
            if (!(y[0] instanceof Layout.Fields r)) {
                return null;
            }
            final Column[] with = new Column[y.length - 1];
            for (int i = 0; i < with.length; i++) {
                if (!(y[i + 1] instanceof Layout.Numbers n)) {
                    return null;
                }
                with[i] = n.column;
            }
            return new Layout[] {Kinematics.alone(name, r, with)};
        }, x)[0];
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What the rest asks
    // ------------------------------------------------------------------------------------------------------------------

    private static Kind parent(Kind k) {
        return k.parent == null ? null : KINDS.get(k.parent);
    }

    /** Whether it is one of the vectors that are always there. */
    private static boolean isVector(Kind k) {
        return k.parent == null && k.name.matches("(Vector|Momentum)[234]D");
    }

    /** What some records are, the most particular first: the kind of their name and its parents, then what their fields say. */
    private static List<Kind> line(String record, List<String> fields) {
        final List<Kind> out = new ArrayList<>();
        boolean vector = false;
        for (Kind k = record == null ? null : KINDS.get(record); k != null; k = parent(k)) {
            out.add(k);
            vector |= isVector(k);
        }
        if (!vector && fields != null && (fields.contains("pt") && fields.contains("phi") || fields.contains("px") && fields.contains("py"))) {
            out.add(KINDS.get(Kinematics.name(true, Kinematics.dimensions(fields))));
        }
        return out;
    }

    private static List<Kind> line(Layout.Fields r) {
        return line(r.meta.record(), r.names);
    }

    private static boolean isVector(List<Kind> line) {
        return !line.isEmpty() && isVector(line.get(line.size() - 1));
    }

    /** What stands for records in a reduction of a name: their components for a sum of vectors, themselves for most. */
    static Layout.Fields before(String reducer, Layout.Fields r) {
        for (Kind k : line(r)) {
            final UnaryOperator<Layout.Fields> f = k.reductions.get(reducer);
            if (f != null) {
                return f.apply(r);
            }
        }
        return r;
    }

    static Layout operator(Op op, Layout[] x) {
        final List<List<Kind>> all = new ArrayList<>();
        for (Layout y : x) {
            if (y instanceof Layout.Fields r) {
                all.add(line(r));
            } else if (!(y instanceof Layout.Numbers) && !(y instanceof Layout.Text)) {
                return null;
            }
        }
        for (List<Kind> line : all) {
            for (Kind k : line) {
                final Operator o = k.operators.get(op.name);
                final Layout done = o == null ? null : o.of(x);
                if (done != null) {
                    return done;
                }
            }
        }
        return all.stream().anyMatch(Behaviors::isVector) ? Kinematics.operator(op, x) : null;
    }

    static Layout property(Layout.Fields r, String name) {
        final List<Kind> line = line(r);
        for (Kind k : line) {
            final Property p = k.properties.get(name);
            if (p != null) {
                return p.of(r);
            }
        }
        if (isVector(line)) {
            if (Kinematics.isQuantity(name)) {
                final Kinematics.Vector v = new Kinematics.Vector(r);
                return v.has(name) ? Kinematics.quantity(v, name) : null;
            }
            return name.startsWith("to_") ? Kinematics.alone(name, r, new Column[0]) : null;
        }
        return null;
    }

    /** A method of the records found first on the way down; null when their kind has none of the name. */
    static Method method(Sheaf x, String name) {
        final List<Kind> line = line(x.type());
        for (Kind k : line) {
            final Method m = k.methods.get(name);
            if (m != null) {
                return m;
            }
        }
        return name.startsWith("to_") && isVector(line) ? (self, args, named) -> alone(name, self, args) : null;
    }

    /** The kinds of the records that are found first on the way down. */
    private static List<Kind> line(Type t) {
        return switch (t) {
            case Type.ListOf l -> line(l.of());
            case Type.Opt o -> line(o.of());
            case Type.Rec r -> line(r.meta().record(), r.names());
            default -> List.of();
        };
    }

    /** What to do for a quantity that records without a kind have the coordinates of; empty when they do not. */
    static String hint(Type t, String quantity) {
        Type r = t;
        while (r instanceof Type.ListOf || r instanceof Type.Opt) {
            r = r instanceof Type.ListOf l ? l.of() : ((Type.Opt) r).of();
        }
        if (!(r instanceof Type.Rec rec) || rec.names() == null || !Kinematics.isQuantity(quantity)) {
            return "";
        }
        if (isVector(line(rec))) {
            return ": it cannot be found from " + String.join(", ", rec.names().stream().filter(Kinematics::isQuantity).toList()) + "; with_field(array, values, \"" + quantity + "\") gives them one";
        }
        final Kinematics.Vector v = new Kinematics.Vector((Layout.Fields) Shapes.empty(rec));
        return v.has(quantity) ? "; with_name(array, \"" + Kinematics.name(v.isMomentum(), v.dimensions()) + "\") makes them vectors that have it" : "";
    }

    static boolean has(String kind) {
        return KINDS.containsKey(kind);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Defining kinds
    // ------------------------------------------------------------------------------------------------------------------

    /** A kind, new or replaced; a parent gives it all it does not say itself. */
    public static void define(String name, String parent) {
        if (parent != null && !KINDS.containsKey(parent)) {
            throw new IllegalArgumentException("no kind of record '" + parent + "'");
        }
        for (Kind k = parent == null ? null : KINDS.get(parent); k != null; k = parent(k)) {
            if (k.name.equals(name)) {
                throw new IllegalArgumentException(name + " would be its own parent");
            }
        }
        KINDS.put(name, new Kind(name, parent));
    }

    private static Kind known(String name) {
        final Kind k = KINDS.get(name);
        if (k == null) {
            throw new IllegalArgumentException("no kind of record '" + name + "'");
        }
        return k;
    }

    public static void property(String kind, String name, Property p) {
        known(kind).properties.put(name, p);
    }

    public static void method(String kind, String name, Method m) {
        known(kind).methods.put(name, m);
    }

    /** The meaning of an operation of {@link Op}, by its name. */
    public static void operator(String kind, String op, Operator o) {
        final Op known = Op.find(op);
        if (known == null) {
            throw new IllegalArgumentException("no operation '" + op + "'");
        }
        known(kind).operators.put(known.name, o);
    }

    /** What is reduced in place of the records by sum, max... */
    public static void reduction(String kind, String reducer, UnaryOperator<Layout.Fields> f) {
        known(kind).reductions.put(reducer, f);
    }

    public static void forget(String kind) {
        KINDS.remove(kind);
    }

    /** The kinds there are, with the text they were defined by. */
    public static Map<String, String> all() {
        final Map<String, String> m = new TreeMap<>();
        KINDS.forEach((n, k) -> m.put(n, k.text != null ? k.text : k.parent == null ? "" : "(" + k.parent + ")"));
        return m;
    }

    /**
     * A kind from text: a name, a parent in parentheses, a colon, and formulas on lines or between semicolons. {@code a = ...}
     * is a property, {@code f(x, y=1) = ...} a method, {@code a + b = ...} the meaning of an operator, {@code sum: ...} what is
     * added up in a sum. The fields of the record, its other properties and {@code self} are known in them.
     */
    public static String define(String text) {
        final java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\s*(\\w+)\\s*(?:\\(\\s*(\\w*)\\s*\\))?\\s*:(.*)",
            java.util.regex.Pattern.DOTALL).matcher(text);
        if (!m.matches()) {
            throw new IllegalArgumentException("a kind of record is written Name(Parent): formula; formula...");
        }
        final String name = m.group(1);
        final String parent = m.group(2) == null || m.group(2).isEmpty() ? null : m.group(2);
        final Kind was = KINDS.get(name);
        define(name, parent);
        final Kind k = KINDS.get(name);
        k.text = text.strip();
        try {
            for (Lang.Definition d : Lang.definitions(m.group(3))) {
                switch (d) {
                    case Lang.Definition.Value v -> k.properties.put(v.name(), r -> filled(Lang.inside(Sheaf.of(r)).evaluate(v.body()), r.length));
                    case Lang.Definition.Function f -> k.methods.put(f.name(), (self, args, named) -> f.call(Lang.inside(self), args, named));
                    case Lang.Definition.Operation o -> k.operators.merge(o.op().name, x -> {
                        if (x.length != (o.right() == null ? 1 : 2)) {
                            return null;
                        }
                        final Lang in = new Lang(new LinkedHashMap<>());
                        in.set(o.left(), Sheaf.of(x[0]));
                        if (o.right() != null) {
                            in.set(o.right(), Sheaf.of(x[1]));
                        }
                        return filled(in.evaluate(o.body()), x[0].length);
                    }, (a, b) -> b);
                    case Lang.Definition.Reduction r -> k.reductions.put(r.reducer(), x -> {
                        final Layout y = filled(Lang.inside(Sheaf.of(x)).evaluate(r.body()), x.length).now();
                        return y instanceof Layout.Fields f ? f : Layout.tuple(y);
                    });
                }
            }
        } catch (RuntimeException e) {
            if (was == null) {
                KINDS.remove(name);
            } else {
                KINDS.put(name, was);
            }
            throw e;
        }
        return name;
    }

    /** The value of a formula for each record; one value goes with all. */
    private static Layout filled(Object v, int length) {
        final Sheaf s = Sheaf.of(v);
        return s.isSingle() ? s.layout().take(Index.constant(0, length)) : s.layout();
    }

    /** The names a kind adds to those of the fields. */
    static List<String> names(String kind) {
        return names(line(kind, null));
    }

    /** The names some records know besides those of their fields, and what they are; empty when they are nothing in particular. */
    static Map<String, String> names(Type.Rec r) {
        final List<Kind> line = line(r);
        final Map<String, String> out = new LinkedHashMap<>();
        names(line).forEach(n -> out.put(n, "of a " + line.get(0).name));
        return out;
    }

    private static List<String> names(List<Kind> line) {
        final List<String> out = new ArrayList<>();
        for (Kind k : line) {
            out.addAll(k.properties.keySet());
            k.methods.keySet().forEach(n -> out.add(n + "()"));
            if (isVector(k)) {
                out.addAll(Kinematics.quantities());
            }
        }
        return out;
    }
}
