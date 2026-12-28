package com.sphere.core.commands.components.rootview;

import com.sphere.core.hepstats.Hepstats;
import com.sphere.utils.AppLogger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A formula as TFormula reads it: the variables x, y, z and t (or x[0] to
 * x[3]), parameters [0] or [name], the operators + - * / ^ ** and the
 * comparisons, logic and choices (x < 2 ? a : b) TFormula allows, the
 * functions of the C library, of TMath and of ROOT::Math, the constants ROOT
 * names, and its predefined shapes:
 *
 *   gaus, gausn, expo, landau, landaun, polN, chebyshevN, breitwigner,
 *   crystalball, xygaus, bigaus (as xygaus)
 *
 * written alone, added together ("gaus+pol1"), or with the first parameter
 * they take ("gaus(0)+expo(3)"). A sum of them numbers its parameters one
 * after the other, as ROOT does. Whole numbers are divided as C++ divides
 * them: 1/2*x is 0.
 */
public final class RootFormula {

    private final String text;
    private final Node root;
    private final List<String> names = new ArrayList<>();
    /** The predefined pieces of the formula, with their first parameter, for the first guess of a fit. */
    public final List<Piece> pieces = new ArrayList<>();
    /** What one may not expect of the formula: "1/2 is 0, as C++ divides whole numbers: 1/2. is 0.5". */
    private final List<String> notes;

    /** A predefined shape used in the formula: its name ("gaus", "pol2") and its first parameter. */
    public record Piece(String name, int first, int count) {
    }

    private RootFormula(String text) {
        this.text = text;
        final String expanded = expand(text.strip());
        final Parser p = new Parser(expanded);
        this.root = p.expression();
        p.skip();
        if (p.pos < p.s.length()) throw new IllegalArgumentException("unexpected '" + p.s.substring(p.pos) + "' in " + text);
        this.notes = p.notes;
    }

    public static RootFormula parse(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("an empty formula");
        return new RootFormula(text);
    }

    /** A formula typed by hand: the same, and the console says what one may not expect of it. */
    public static RootFormula typed(String text) {
        final RootFormula f = parse(text);
        f.notes.forEach(AppLogger::warn);
        return f;
    }

    public String text() {
        return text;
    }

    /** How many parameters the formula takes. */
    public int parameters() {
        return names.size();
    }

    public String parameterName(int i) {
        return i < names.size() ? names.get(i) : "p" + i;
    }

    public List<String> parameterNames() {
        return List.copyOf(names);
    }

    /**
     * The values of the parameters in the order this formula numbers them. ROOT numbers those that have names in an order
     * of its own (crystalball's mean comes second, though its formula cites it last), so its values come with the names:
     * null when they were not sent, the values as they are. Null when a parameter has no value.
     */
    public double[] arranged(double[] values, String[] named) {
        if (names.isEmpty()) return new double[0];
        if (values == null) return null;
        if (named == null || named.length != values.length) return values.length < names.size() ? null : values;
        final List<String> all = java.util.Arrays.asList(named);
        final double[] p = new double[names.size()];
        for (int i = 0; i < p.length; i++) {
            final int k = all.indexOf(names.get(i));
            if (k < 0) return values.length < names.size() ? null : values;
            p[i] = values[k];
        }
        return p;
    }

    public double eval(double x, double[] p) {
        return root.eval(new double[]{x, 0, 0, 0}, p);
    }

    public double eval(double x, double y, double[] p) {
        return root.eval(new double[]{x, y, 0, 0}, p);
    }

    public double eval(double[] vars, double[] p) {
        return root.eval(vars, p);
    }

    /**
     * The value at vars and its gradient with respect to the parameters into
     * grad, by forward-mode automatic differentiation of the formula's tree:
     * the derivative of each operation and C-library function exactly, a
     * central difference only for the functions given by approximations or
     * by integrals (landau, voigt...), so that a fit can hand Minuit2 a true
     * gradient instead of finite differences of the whole function.
     */
    public double evalGradient(double[] vars, double[] p, double[] grad) {
        final Dual d = root.dual(vars, p, grad.length);
        java.util.Arrays.fill(grad, 0);
        if (d.d != null) System.arraycopy(d.d, 0, grad, 0, Math.min(grad.length, d.d.length));
        return d.v;
    }

    /** A value with its derivatives with respect to the parameters (null: all zero). */
    private record Dual(double v, double[] d) {
        static Dual of(double v) {
            return new Dual(v, null);
        }
    }

    private static double[] lin(double a, double[] da, double b, double[] db, int np) {
        if (da == null && db == null) return null;
        final double[] r = new double[np];
        if (da != null && a != 0) for (int i = 0; i < np; i++) r[i] += a * da[i];
        if (db != null && b != 0) for (int i = 0; i < np; i++) r[i] += b * db[i];
        return r;
    }

    /** The derivative of a call with respect to its argument k: exact where known, else a central difference. */
    private static double partial(String name, double[] a, int k, double value) {
        final double x = a.length > 0 ? a[0] : 0;
        if (k == 0) {
            switch (name) {
                case "sin": return Math.cos(x);
                case "cos": return -Math.sin(x);
                case "tan": {
                    final double c = Math.cos(x);
                    return 1 / (c * c);
                }
                case "asin": return 1 / Math.sqrt(1 - x * x);
                case "acos": return -1 / Math.sqrt(1 - x * x);
                case "atan": return 1 / (1 + x * x);
                case "sinh": return Math.cosh(x);
                case "cosh": return Math.sinh(x);
                case "tanh": return 1 - value * value;
                case "asinh": return 1 / Math.sqrt(x * x + 1);
                case "acosh": return 1 / Math.sqrt(x * x - 1);
                case "atanh": return 1 / (1 - x * x);
                case "exp": return value;
                case "log": case "ln": return 1 / x;
                case "log10": return 1 / (x * Math.log(10));
                case "log2": return 1 / (x * Math.log(2));
                case "sqrt": return 0.5 / value;
                case "cbrt": return 1 / (3 * value * value);
                case "abs": return x > 0 ? 1 : x < 0 ? -1 : 0;
                case "sign": case "floor": case "ceil": case "nint": case "round": return 0;
                case "sq": return 2 * x;
                case "erf": return 2 / Math.sqrt(Math.PI) * Math.exp(-x * x);
                case "erfc": return -2 / Math.sqrt(Math.PI) * Math.exp(-x * x);
                case "norm_cdf": return Math.exp(-0.5 * x * x) / Math.sqrt(2 * Math.PI);
                case "pow": return a[1] * Math.pow(x, a[1] - 1);
                case "min": return x <= a[1] ? 1 : 0;
                case "max": return x >= a[1] ? 1 : 0;
                case "atan2": return a[1] / (x * x + a[1] * a[1]);
                default: break;
            }
        } else if (k == 1) {
            switch (name) {
                case "pow": return value * Math.log(x);
                case "min": return x <= a[1] ? 0 : 1;
                case "max": return x >= a[1] ? 0 : 1;
                case "atan2": return -x / (x * x + a[1] * a[1]);
                default: break;
            }
        }
        // a central difference on the argument, for the functions given by approximations or by integrals
        final double h = 1e-6 * Math.max(Math.abs(a[k]), 1e-3);
        final double[] up = a.clone();
        final double[] dn = a.clone();
        up[k] += h;
        dn[k] -= h;
        return (call(name, up) - call(name, dn)) / (2 * h);
    }

    /** Whether the formula uses y: a TF2. */
    public boolean usesY() {
        return root.uses(1);
    }

    /* ------------------------------------------------------------------ */
    /* Written out                                                         */
    /* ------------------------------------------------------------------ */

    /**
     * The formula with the values of its parameters in place and its predefined shapes written out, in the operators and
     * the functions any program has: what Hepstats reads, differentiates, and writes in C++, Python and Julia. Throws an
     * IllegalArgumentException naming what has no such form (a Bessel function, a rounding...).
     */
    public String written(double[] p) {
        return root.written(p).text;
    }

    /** The formula as it was given, with the values of its parameters in place of their names. */
    public String filled(double[] p) {
        final StringBuilder sb = new StringBuilder();
        int at = 0;
        for (int open = text.indexOf('['); open >= 0; open = text.indexOf('[', at)) {
            final int close = text.indexOf(']', open);
            if (close < 0) break;
            if (open > 0 && text.charAt(open - 1) == 'x') {
                // x[0]: a variable
                sb.append(text, at, close + 1);
                at = close + 1;
                continue;
            }
            final String inside = text.substring(open + 1, close).strip();
            final int k = inside.matches("\\d+") ? Integer.parseInt(inside) : names.indexOf(inside);
            sb.append(text, at, open).append(k >= 0 && k < p.length ? Written.of(p[k]).above(3) : text.substring(open, close + 1));
            at = close + 1;
        }
        return sb.append(text.substring(at)).toString();
    }

    /**
     * A piece of a formula, and how tightly what it ends with binds: -3 a choice, -2 an or, -1 an and, 0 a comparison, 1 a
     * sum, 2 a product, 3 a sign, 4 a power, 5 a word.
     */
    private record Written(String text, int binds) {

        /** The piece where only what binds more tightly than a level may stand bare. */
        String above(int level) {
            return binds > level ? text : "(" + text + ")";
        }

        boolean negative() {
            return binds > 1 && text.charAt(0) == '-';
        }

        /** Minus the piece: a product is the opposite of another when its first factor is. */
        Written opposite() {
            if (negative()) return new Written(text.substring(1), binds == 3 ? 4 : binds);
            return new Written("-" + above(1), binds == 2 ? 2 : 3);
        }

        static Written of(double v) {
            final String s = v == Math.rint(v) && Math.abs(v) < 1e15 ? Long.toString((long) v) : Double.toString(v).replace('E', 'e');
            return new Written(s, v < 0 ? 3 : 5);
        }

        static Written of(Written a, char op, Written b) {
            // what changes nothing is not written: x - 0, 1*x, x/1
            if (b.text.equals(op == '+' || op == '-' ? "0" : op == '*' || op == '/' ? "1" : null)) return a;
            if (a.text.equals(op == '+' ? "0" : op == '*' ? "1" : null)) return b;
            if (op == '-' && a.text.equals("0")) return b.opposite();
            return switch (op) {
                case '+' -> b.negative() ? of(a, '-', b.opposite()) : new Written(a.above(0) + " + " + b.above(1), 1);
                case '-' -> b.negative() ? of(a, '+', b.opposite()) : new Written(a.above(0) + " - " + b.above(1), 1);
                case '*' -> new Written(a.above(1) + "*" + b.above(3), 2);
                case '/' -> new Written(a.above(1) + "/" + b.above(3), 2);
                case '^' -> new Written(a.above(4) + "^" + b.above(4), 4);
                case '&' -> new Written(a.above(-2) + " && " + b.above(-2), -1);
                case '|' -> new Written(a.above(-3) + " || " + b.above(-3), -2);
                case '<' -> compared(a, "<", b);
                case '>' -> compared(a, ">", b);
                case 'l' -> compared(a, "<=", b);
                case 'g' -> compared(a, ">=", b);
                case '=' -> compared(a, "==", b);
                case '!' -> compared(a, "!=", b);
                case 'i' -> whole(of(a, '/', b));
                case '%' -> of(a, '-', of(b, '*', whole(of(a, '/', b))));
                default -> throw new IllegalArgumentException("unknown operator " + op);
            };
        }

        /** A number without what follows its point, as C++ drops it. */
        private static Written whole(Written a) {
            return choice(compared(a, "<", of(0)), call("ceil", List.of(a)), call("floor", List.of(a)));
        }

        static Written choice(Written c, Written a, Written b) {
            return new Written(c.above(-3) + " ? " + a.text + " : " + b.text, -3);
        }

        private static Written compared(Written a, String sign, Written b) {
            return new Written(a.above(0) + " " + sign + " " + b.above(0), 0);
        }

        static Written call(String name, List<Written> a) {
            final StringBuilder sb = new StringBuilder(name).append('(');
            for (int i = 0; i < a.size(); i++) sb.append(i > 0 ? ", " : "").append(a.get(i).text);
            return new Written(sb.append(')').toString(), 5);
        }
    }

    /** A call written: the functions every language has by their names, the others by what they compute. */
    private static Written written(String name, List<Written> a, List<Node> args) {
        final Written x = a.isEmpty() ? null : a.get(0);
        final Written half = Written.of(0.5);
        final Written two = Written.of(2);
        switch (name) {
            case "sin", "cos", "tan", "asin", "acos", "atan", "atan2", "sinh", "cosh", "tanh", "exp", "log", "log10", "sqrt",
                "abs", "floor", "ceil", "min", "max", "erf", "erfc" -> {
                return Written.call(name, a);
            }
            case "pow" -> {
                return Written.of(x, '^', a.get(1));
            }
            case "ln" -> {
                return Written.call("log", a);
            }
            case "fabs" -> {
                return Written.call("abs", a);
            }
            case "log2" -> {
                return Written.of(Written.call("log", a), '/', new Written("log(2)", 5));
            }
            case "sq" -> {
                return Written.of(x, '^', two);
            }
            case "asinh", "acosh" -> {
                final Written root = Written.of(Written.of(x, '^', two), name.equals("asinh") ? '+' : '-', Written.of(1));
                return Written.call("log", List.of(Written.of(x, '+', Written.call("sqrt", List.of(root)))));
            }
            case "atanh" -> {
                final Written r = Written.of(Written.of(Written.of(1), '+', x), '/', Written.of(Written.of(1), '-', x));
                return Written.of(half, '*', Written.call("log", List.of(r)));
            }
            case "cbrt" -> {
                final Written third = Written.of(Written.of(1), '/', Written.of(3));
                return Written.choice(Written.of(x, '<', Written.of(0)), Written.of(x.opposite(), '^', third).opposite(),
                    Written.of(x, '^', third));
            }
            case "gaus" -> {
                final Written pull = a.size() < 3 ? x : Written.of(Written.of(x, '-', a.get(1)), '/', a.get(2));
                final Written g = Written.call("exp", List.of(Written.of(half.opposite(), '*', Written.of(pull, '^', two))));
                if (args.size() < 4) return g;
                if (!(args.get(3) instanceof Num norm)) break;
                return norm.value() == 0 ? g : Written.of(g, '/', Written.of(new Written("sqrt(2*pi)", 5), '*', a.get(2)));
            }
            case "landau" -> {
                final Written scale = a.size() > 2 ? a.get(2) : Written.of(1);
                final Written density = Written.call("landau_pdf", List.of(x, a.size() > 1 ? a.get(1) : Written.of(0), scale));
                if (args.size() > 3 && !(args.get(3) instanceof Num)) break;
                return args.size() > 3 && ((Num) args.get(3)).value() != 0 ? density : Written.of(scale, '*', density);
            }
            case "breitwigner" -> {
                final Written m = a.size() > 1 ? a.get(1) : Written.of(0);
                final Written g = a.size() > 2 ? a.get(2) : Written.of(1);
                final Written below = Written.of(Written.of(Written.of(x, '-', m), '^', two), '+',
                    Written.of(Written.of(0.25), '*', Written.of(g, '^', two)));
                return Written.of(Written.of(Written.of(half, '*', g), '/', new Written("pi", 5)), '/', below);
            }
            case "cheb" -> {
                if (args.get(0) instanceof Num n) return chebyshev((int) Math.rint(n.value()), a.get(1));
            }
            default -> {
                if (RootFunctions.HEPSTATS.contains(name)) return Written.call(name, a);
            }
        }
        throw new IllegalArgumentException(name + "() has no plain formula");
    }

    /** The Chebyshev polynomial T_n of x, by the powers of x. */
    private static Written chebyshev(int n, Written x) {
        double[] before = {0};
        double[] t = {1};
        for (int k = 1; k <= n; k++) {
            final double[] next = new double[k + 1];
            for (int i = 0; i < t.length; i++) next[i + 1] = (k == 1 ? 1 : 2) * t[i];
            for (int i = 0; i < before.length && k > 1; i++) next[i] -= before[i];
            before = t;
            t = next;
        }
        Written sum = null;
        for (int i = 0; i < t.length; i++) {
            if (t[i] == 0) continue;
            final Written power = i == 0 ? null : i == 1 ? x : Written.of(x, '^', Written.of(i));
            final Written c = Written.of(t[i]);
            final Written term = power == null ? c : t[i] == 1 ? power : Written.of(c, '*', power);
            sum = sum == null ? term : Written.of(sum, '+', term);
        }
        return sum;
    }

    /* ------------------------------------------------------------------ */
    /* Predefined shapes                                                   */
    /* ------------------------------------------------------------------ */

    private int next;

    /** The predefined names replaced by their expressions, numbered from the parameter they start at. */
    private String expand(String f) {
        final StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < f.length()) {
            final char c = f.charAt(i);
            if (Character.isLetter(c) && (i == 0 || !Character.isLetterOrDigit(f.charAt(i - 1)) && f.charAt(i - 1) != '_'
                && !f.startsWith("::", i - 2) && f.charAt(i - 1) != '[')) {
                int j = i;
                while (j < f.length() && (Character.isLetterOrDigit(f.charAt(j)) || f.charAt(j) == '_')) j++;
                final String word = f.substring(i, j);
                Integer offset = null;
                int end = j;
                if (j < f.length() && f.charAt(j) == '(') {
                    final int close = f.indexOf(')', j);
                    if (close > j && f.substring(j + 1, close).strip().matches("\\d+")) {
                        offset = Integer.parseInt(f.substring(j + 1, close).strip());
                        end = close + 1;
                    }
                }
                if (word.equals("x") && f.startsWith("[", j)) {
                    final int close = f.indexOf(']', j);
                    final String index = close < 0 ? "" : f.substring(j + 1, close).strip();
                    if (!index.matches("[0-3]")) throw new IllegalArgumentException("x[" + index + "] is not a variable");
                    out.append("xyzt".charAt(index.charAt(0) - '0'));
                    i = close + 1;
                    continue;
                }
                final String shape = shape(word, offset);
                if (shape != null && (offset != null || j >= f.length() || f.charAt(j) != '(')) {
                    out.append('(').append(shape).append(')');
                    i = end;
                    continue;
                }
                out.append(word);
                i = j;
                continue;
            }
            if (c == '[') {
                final int close = f.indexOf(']', i);
                if (close > i) {
                    final String inside = f.substring(i + 1, close).strip();
                    final int index;
                    if (inside.matches("\\d+")) {
                        index = Integer.parseInt(inside);
                        while (names.size() <= index) names.add("p" + names.size());
                    } else {
                        final int at = names.indexOf(inside);
                        if (at >= 0) {
                            index = at;
                        } else {
                            index = names.size();
                            names.add(inside);
                        }
                    }
                    next = Math.max(next, index + 1);
                    out.append("[").append(index).append("]");
                    i = close + 1;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private String p(int k, String name) {
        while (names.size() <= k) names.add("p" + names.size());
        if (names.get(k).startsWith("p") && names.get(k).substring(1).matches("\\d+")) names.set(k, name);
        next = Math.max(next, k + 1);
        return "[" + k + "]";
    }

    /** The expression of a predefined shape, or null when the word is not one. */
    private String shape(String word, Integer offset) {
        final String w = word.toLowerCase(Locale.ROOT);
        final int o = offset == null ? next : offset;
        final String x = "x";
        switch (w) {
            case "gaus", "gausn", "xgaus" -> {
                pieces.add(new Piece(w, o, 3));
                final String a = p(o, "Constant");
                final String m = p(o + 1, "Mean");
                final String s = p(o + 2, "Sigma");
                return w.equals("gausn")
                    ? a + "*exp(-0.5*((" + x + "-" + m + ")/" + s + ")^2)/(sqrt(2*pi)*" + s + ")"
                    : a + "*exp(-0.5*((" + x + "-" + m + ")/" + s + ")^2)";
            }
            case "ygaus" -> {
                pieces.add(new Piece(w, o, 3));
                return p(o, "Constant") + "*exp(-0.5*((y-" + p(o + 1, "MeanY") + ")/" + p(o + 2, "SigmaY") + ")^2)";
            }
            case "xygaus", "bigaus" -> {
                pieces.add(new Piece(w, o, 5));
                return p(o, "Constant") + "*exp(-0.5*((x-" + p(o + 1, "MeanX") + ")/" + p(o + 2, "SigmaX")
                    + ")^2-0.5*((y-" + p(o + 3, "MeanY") + ")/" + p(o + 4, "SigmaY") + ")^2)";
            }
            case "expo", "xexpo" -> {
                pieces.add(new Piece("expo", o, 2));
                return "exp(" + p(o, "Constant") + "+" + p(o + 1, "Slope") + "*" + x + ")";
            }
            case "landau", "landaun" -> {
                pieces.add(new Piece(w, o, 3));
                return p(o, "Constant") + "*landau(" + x + "," + p(o + 1, "MPV") + "," + p(o + 2, "Sigma")
                    + (w.equals("landaun") ? ",1" : ",0") + ")";
            }
            case "breitwigner" -> {
                pieces.add(new Piece(w, o, 3));
                return p(o, "Constant") + "*breitwigner(" + x + "," + p(o + 1, "Mean") + "," + p(o + 2, "Gamma") + ")";
            }
            case "crystalball" -> {
                pieces.add(new Piece(w, o, 5));
                return p(o, "Constant") + "*crystalball(" + x + "," + p(o + 1, "Mean") + "," + p(o + 2, "Sigma") + ","
                    + p(o + 3, "Alpha") + "," + p(o + 4, "N") + ")";
            }
            default -> {
            }
        }
        if (w.matches("pol\\d+")) {
            final int n = Integer.parseInt(w.substring(3));
            pieces.add(new Piece("pol" + n, o, n + 1));
            final StringBuilder b = new StringBuilder();
            for (int k = 0; k <= n; k++) {
                if (k > 0) b.append('+');
                b.append(p(o + k, "p" + k));
                if (k == 1) b.append("*x");
                if (k > 1) b.append("*x^").append(k);
            }
            return b.toString();
        }
        if (w.matches("chebyshev\\d+") || w.matches("cheb\\d+")) {
            final int n = Integer.parseInt(w.replaceAll("\\D", ""));
            pieces.add(new Piece("cheb" + n, o, n + 1));
            final StringBuilder b = new StringBuilder();
            for (int k = 0; k <= n; k++) {
                if (k > 0) b.append('+');
                b.append(p(o + k, "c" + k)).append("*cheb(").append(k).append(",x)");
            }
            return b.toString();
        }
        return null;
    }

    /* ------------------------------------------------------------------ */
    /* The tree                                                            */
    /* ------------------------------------------------------------------ */

    private interface Node {
        double eval(double[] v, double[] p);

        /** The value and its derivatives with respect to the np parameters. */
        Dual dual(double[] v, double[] p, int np);

        default boolean uses(int var) {
            return false;
        }

        /** Whether C++ computes the piece with whole numbers, whose division drops what is left over. */
        default boolean whole() {
            return false;
        }

        /** The piece in plain operators and functions, the parameters by their values. */
        Written written(double[] p);
    }

    /** Whether a piece is worth the same everywhere. */
    private static boolean fixed(Node n) {
        return !(n.uses(0) || n.uses(1) || n.uses(2) || n.uses(3));
    }

    /** Where a piece that is the same everywhere is evaluated. */
    private static final double[] NOWHERE = new double[4];

    /** Whether a condition holds everywhere, or nowhere; null when that depends on the place. */
    private static Boolean settled(Node c, double[] p) {
        if (fixed(c)) return c.eval(NOWHERE, p) != 0;
        if (!(c instanceof Bin b) || b.op() != '&' && b.op() != '|') return null;
        // one side is enough to make an "and" false, an "or" true
        final Boolean enough = b.op() == '|';
        return enough.equals(settled(b.a(), p)) || enough.equals(settled(b.b(), p)) ? enough : null;
    }

    private record Num(double value, boolean whole) implements Node {
        Num(double value) {
            this(value, false);
        }

        public double eval(double[] v, double[] p) {
            return value;
        }

        public Written written(double[] p) {
            return value == Math.PI ? new Written("pi", 5) : Written.of(value);
        }

        public Dual dual(double[] v, double[] p, int np) {
            return Dual.of(value);
        }
    }

    private record Var(int index) implements Node {
        public double eval(double[] v, double[] p) {
            return index < v.length ? v[index] : 0;
        }

        public Dual dual(double[] v, double[] p, int np) {
            return Dual.of(eval(v, p));
        }

        public boolean uses(int var) {
            return var == index;
        }

        public Written written(double[] p) {
            return new Written(String.valueOf("xyzt".charAt(index)), 5);
        }
    }

    private record Par(int index) implements Node {
        public double eval(double[] v, double[] p) {
            return p != null && index < p.length ? p[index] : 0;
        }

        public Dual dual(double[] v, double[] p, int np) {
            if (index >= np) return Dual.of(eval(v, p));
            final double[] d = new double[np];
            d[index] = 1;
            return new Dual(eval(v, p), d);
        }

        public Written written(double[] p) {
            if (p == null || index >= p.length) throw new IllegalArgumentException("parameter " + index + " has no value");
            return Written.of(p[index]);
        }
    }

    private record Bin(char op, Node a, Node b) implements Node {
        public double eval(double[] v, double[] p) {
            final double x = a.eval(v, p);
            final double y = b.eval(v, p);
            return switch (op) {
                case '+' -> x + y;
                case '-' -> x - y;
                case '*' -> x * y;
                case '/' -> x / y;
                case 'i' -> y == 0 ? Double.NaN : (double) (long) (x / y);
                case '^' -> com.sphere.core.minuit2.Cxx.pow(x, y);
                case '<' -> x < y ? 1 : 0;
                case '>' -> x > y ? 1 : 0;
                case 'l' -> x <= y ? 1 : 0;
                case 'g' -> x >= y ? 1 : 0;
                case '=' -> x == y ? 1 : 0;
                case '!' -> x != y ? 1 : 0;
                case '&' -> x != 0 && y != 0 ? 1 : 0;
                case '|' -> x != 0 || y != 0 ? 1 : 0;
                case '%' -> x % y;
                default -> Double.NaN;
            };
        }

        public Dual dual(double[] v, double[] p, int np) {
            final Dual x = a.dual(v, p, np);
            final Dual y = b.dual(v, p, np);
            final double xv = x.v();
            final double yv = y.v();
            switch (op) {
                case '+':
                    return new Dual(xv + yv, lin(1, x.d(), 1, y.d(), np));
                case '-':
                    return new Dual(xv - yv, lin(1, x.d(), -1, y.d(), np));
                case '*':
                    return new Dual(xv * yv, lin(yv, x.d(), xv, y.d(), np));
                case '/': {
                    final double q = xv / yv;
                    return new Dual(q, lin(1 / yv, x.d(), -q / yv, y.d(), np));
                }
                case '^': {
                    final double w = Math.pow(xv, yv);
                    final double dx = x.d() == null ? 0 : yv * Math.pow(xv, yv - 1);
                    final double dy = y.d() == null ? 0 : w * Math.log(xv);
                    return new Dual(w, lin(dx, x.d(), dy, y.d(), np));
                }
                case '%':
                    return new Dual(xv % yv, lin(1, x.d(), -(double) (long) (xv / yv), y.d(), np));
                default:
                    return Dual.of(eval(v, p));
            }
        }

        public boolean uses(int var) {
            return a.uses(var) || b.uses(var);
        }

        public boolean whole() {
            return switch (op) {
                case '/', '^' -> false;
                case '+', '-', '*', '%' -> a.whole() && b.whole();
                default -> true;
            };
        }

        public Written written(double[] p) {
            if ((op == 'i' || op == '%') && fixed(this)) return Written.of(eval(NOWHERE, p));
            return Written.of(a.written(p), op, b.written(p));
        }
    }

    /** A choice: c ? a : b. */
    private record If(Node c, Node a, Node b) implements Node {
        public double eval(double[] v, double[] p) {
            return c.eval(v, p) != 0 ? a.eval(v, p) : b.eval(v, p);
        }

        public Dual dual(double[] v, double[] p, int np) {
            return c.eval(v, p) != 0 ? a.dual(v, p, np) : b.dual(v, p, np);
        }

        public boolean uses(int var) {
            return c.uses(var) || a.uses(var) || b.uses(var);
        }

        public boolean whole() {
            return a.whole() && b.whole();
        }

        public Written written(double[] p) {
            final Boolean settled = settled(c, p);
            return settled == null ? Written.choice(c.written(p), a.written(p), b.written(p)) : (settled ? a : b).written(p);
        }
    }

    /** A piece that C++ takes for a whole number, as int() gives, or no longer does, as a function is given. */
    private record Taken(Node a, boolean whole) implements Node {
        public double eval(double[] v, double[] p) {
            return a.eval(v, p);
        }

        public Dual dual(double[] v, double[] p, int np) {
            return a.dual(v, p, np);
        }

        public boolean uses(int var) {
            return a.uses(var);
        }

        public Written written(double[] p) {
            return a.written(p);
        }
    }

    private record Neg(Node a, boolean not) implements Node {
        public double eval(double[] v, double[] p) {
            final double x = a.eval(v, p);
            return not ? (x == 0 ? 1 : 0) : -x;
        }

        public Dual dual(double[] v, double[] p, int np) {
            if (not) return Dual.of(eval(v, p));
            final Dual x = a.dual(v, p, np);
            return new Dual(-x.v(), lin(-1, x.d(), 0, null, np));
        }

        public boolean uses(int var) {
            return a.uses(var);
        }

        public boolean whole() {
            return not || a.whole();
        }

        public Written written(double[] p) {
            return not ? new Written("!" + a.written(p).above(4), 3) : a.written(p).opposite();
        }
    }

    private record Call(String name, List<Node> args) implements Node {
        public double eval(double[] v, double[] p) {
            final double[] a = new double[args.size()];
            for (int i = 0; i < a.length; i++) a[i] = args.get(i).eval(v, p);
            return call(name, a);
        }

        public Dual dual(double[] v, double[] p, int np) {
            final double[] a = new double[args.size()];
            final double[][] da = new double[a.length][];
            boolean any = false;
            for (int i = 0; i < a.length; i++) {
                final Dual d = args.get(i).dual(v, p, np);
                a[i] = d.v();
                da[i] = d.d();
                any |= d.d() != null;
            }
            final double value = call(name, a);
            if (!any) return Dual.of(value);
            final double[] g = new double[np];
            for (int k = 0; k < a.length; k++) {
                if (da[k] == null) continue;
                final double dk = partial(name, a, k, value);
                if (dk == 0) continue;
                for (int i = 0; i < np; i++) g[i] += dk * da[k][i];
            }
            return new Dual(value, g);
        }

        public boolean uses(int var) {
            for (Node n : args) if (n.uses(var)) return true;
            return false;
        }

        public boolean whole() {
            return name.equals("nint");
        }

        public Written written(double[] p) {
            if (fixed(this) && List.of("abs", "floor", "ceil").contains(name)) return Written.of(eval(NOWHERE, p));
            final List<Written> a = new ArrayList<>();
            for (Node n : args) a.add(n.written(p));
            return RootFormula.written(name, a, args);
        }
    }

    static double call(String name, double[] a) {
        final double x = a.length > 0 ? a[0] : 0;
        return switch (name) {
            case "sin" -> com.sphere.core.minuit2.Cxx.sin(x);
            case "cos" -> com.sphere.core.minuit2.Cxx.cos(x);
            case "tan" -> Math.tan(x);
            case "asin" -> Math.asin(x);
            case "acos" -> Math.acos(x);
            case "atan" -> com.sphere.core.minuit2.Cxx.atan(x);
            case "atan2" -> Math.atan2(x, a[1]);
            case "sinh" -> Math.sinh(x);
            case "cosh" -> Math.cosh(x);
            case "tanh" -> Math.tanh(x);
            case "asinh" -> Math.log(x + Math.sqrt(x * x + 1));
            case "acosh" -> Math.log(x + Math.sqrt(x * x - 1));
            case "atanh" -> 0.5 * Math.log((1 + x) / (1 - x));
            case "exp" -> com.sphere.core.minuit2.Cxx.exp(x);
            case "log", "ln" -> com.sphere.core.minuit2.Cxx.log(x);
            case "log10" -> com.sphere.core.minuit2.Cxx.log10(x);
            case "log2" -> Math.log(x) / Math.log(2);
            case "sqrt" -> Math.sqrt(x);
            case "cbrt" -> Math.cbrt(x);
            case "abs", "fabs" -> Math.abs(x);
            case "sign" -> Math.signum(x);
            case "floor" -> Math.floor(x);
            case "ceil" -> Math.ceil(x);
            case "nint", "round" -> Math.rint(x);
            case "pow", "power" -> com.sphere.core.minuit2.Cxx.pow(x, a[1]);
            case "sq" -> x * x;
            case "min" -> Math.min(x, a[1]);
            case "max" -> Math.max(x, a[1]);
            case "erf" -> Hepstats.erf(x);
            case "erfc" -> Hepstats.erfc(x);
            case "gaus" -> a.length >= 3 ? com.sphere.core.minuit2.Cxx.exp(-0.5 * Math.pow((x - a[1]) / a[2], 2))
                * (a.length >= 4 && a[3] != 0 ? 1 / (Math.sqrt(2 * Math.PI) * a[2]) : 1) : Math.exp(-0.5 * x * x);
            case "landau" -> landau(x, a.length > 1 ? a[1] : 0, a.length > 2 ? a[2] : 1, a.length > 3 && a[3] != 0);
            case "breitwigner" -> {
                final double g = a.length > 2 ? a[2] : 1;
                final double m = a.length > 1 ? a[1] : 0;
                yield 0.5 * g / Math.PI / ((x - m) * (x - m) + 0.25 * g * g);
            }
            case "cheb" -> chebyshev((int) Math.rint(x), a[1]);
            default -> RootFunctions.call(name, a);
        };
    }

    /** TMath::Landau, by CERNLIB's DENLAN rational approximations; normalized when asked. */
    static double landau(double x, double mpv, double sigma, boolean norm) {
        if (sigma <= 0) return 0;
        final double v = (x - mpv) / sigma;
        final double[] p1 = {0.4259894875, -0.1249762550, 0.03984243700, -0.006298287635, 0.001511162253};
        final double[] q1 = {1.0, -0.3388260629, 0.09594393323, -0.01608042283, 0.003778942063};
        final double[] p2 = {0.1788541609, 0.1173957403, 0.01488850518, -0.001394989411, 0.0001283617211};
        final double[] q2 = {1.0, 0.7428795082, 0.3153932961, 0.06694219548, 0.008790609714};
        final double[] p3 = {0.1788544503, 0.09359161662, 0.006325387654, 0.00006611667319, -0.000002031049101};
        final double[] q3 = {1.0, 0.6097809921, 0.2560616665, 0.04746722384, 0.006957301675};
        final double[] p4 = {0.9874054407, 118.6723273, 849.2794360, -743.7792444, 427.0262186};
        final double[] q4 = {1.0, 106.8615961, 337.6496214, 2016.712389, 1597.063511};
        final double[] p5 = {1.003675074, 167.5702434, 4789.711289, 21217.86767, -22324.94910};
        final double[] q5 = {1.0, 156.9424537, 3745.310488, 9834.698876, 66924.28357};
        final double[] p6 = {1.000827619, 664.9143136, 62972.92665, 475554.6998, -5743609.109};
        final double[] q6 = {1.0, 651.4101098, 56974.73333, 165917.4725, -2815759.939};
        final double[] a1 = {0.04166666667, -0.01996527778, 0.02709538966};
        final double[] a2 = {-1.845568670, -4.284640743};
        double den;
        if (v < -5.5) {
            final double u = Math.exp(v + 1.0);
            if (u < 1e-10) return 0.0;
            final double ue = Math.exp(-1 / u);
            final double us = Math.sqrt(u);
            den = 0.3989422803 * (ue / us) * (1 + (a1[0] + (a1[1] + a1[2] * u) * u) * u);
        } else if (v < -1) {
            final double u = Math.exp(-v - 1);
            den = Math.exp(-u) * Math.sqrt(u) * (p1[0] + (p1[1] + (p1[2] + (p1[3] + p1[4] * v) * v) * v) * v)
                / (q1[0] + (q1[1] + (q1[2] + (q1[3] + q1[4] * v) * v) * v) * v);
        } else if (v < 1) {
            den = (p2[0] + (p2[1] + (p2[2] + (p2[3] + p2[4] * v) * v) * v) * v)
                / (q2[0] + (q2[1] + (q2[2] + (q2[3] + q2[4] * v) * v) * v) * v);
        } else if (v < 5) {
            den = (p3[0] + (p3[1] + (p3[2] + (p3[3] + p3[4] * v) * v) * v) * v)
                / (q3[0] + (q3[1] + (q3[2] + (q3[3] + q3[4] * v) * v) * v) * v);
        } else if (v < 12) {
            final double u = 1 / v;
            den = u * u * (p4[0] + (p4[1] + (p4[2] + (p4[3] + p4[4] * u) * u) * u) * u)
                / (q4[0] + (q4[1] + (q4[2] + (q4[3] + q4[4] * u) * u) * u) * u);
        } else if (v < 50) {
            final double u = 1 / v;
            den = u * u * (p5[0] + (p5[1] + (p5[2] + (p5[3] + p5[4] * u) * u) * u) * u)
                / (q5[0] + (q5[1] + (q5[2] + (q5[3] + q5[4] * u) * u) * u) * u);
        } else if (v < 300) {
            final double u = 1 / v;
            den = u * u * (p6[0] + (p6[1] + (p6[2] + (p6[3] + p6[4] * u) * u) * u) * u)
                / (q6[0] + (q6[1] + (q6[2] + (q6[3] + q6[4] * u) * u) * u) * u);
        } else {
            final double u = 1 / (v - v * Math.log(v) / (v + 1));
            den = u * u * (1 + (a2[0] + a2[1] * u) * u);
        }
        return norm ? den / sigma : den;
    }

    static double chebyshev(int n, double x) {
        if (n == 0) return 1;
        if (n == 1) return x;
        double t0 = 1;
        double t1 = x;
        for (int k = 2; k <= n; k++) {
            final double t2 = 2 * x * t1 - t0;
            t0 = t1;
            t1 = t2;
        }
        return t1;
    }

    /* ------------------------------------------------------------------ */
    /* Parsing: precedence ?: || && == != < > + - * / % unary ^            */
    /* ------------------------------------------------------------------ */

    private static final Map<String, Integer> VARS = new LinkedHashMap<>();

    static {
        VARS.put("x", 0);
        VARS.put("y", 1);
        VARS.put("z", 2);
        VARS.put("t", 3);
    }

    /** The tree of a call: the formula that defines the function, its arguments in place. */
    private static Node defined(RootFunctions.Definition d, List<Node> given) {
        final Map<String, Node> known = new LinkedHashMap<>();
        for (int i = 0; i < d.arguments().size(); i++) {
            final Node n = i < given.size() ? given.get(i) : new Num(d.otherwise().get(i));
            known.put(d.arguments().get(i), n instanceof Num c ? new Num(c.value()) : new Taken(n, false));
        }
        Node last = null;
        for (String piece : d.body().split(";")) {
            final int named = piece.indexOf(":=");
            last = new Parser(named < 0 ? piece : piece.substring(named + 2), known).expression();
            if (named >= 0) known.put(piece.substring(0, named).strip(), last);
        }
        return d.name().equals("int") ? new Taken(last, true) : last;
    }

    private static final class Parser {
        final String s;
        /** The arguments of a definition being read, by their names; null for a formula of one's own. */
        final Map<String, Node> known;
        final List<String> notes = new ArrayList<>();
        int pos;

        Parser(String s) {
            this(s, null);
        }

        Parser(String s, Map<String, Node> known) {
            this.s = s;
            this.known = known;
        }

        void skip() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        boolean eat(String token) {
            skip();
            if (s.startsWith(token, pos)) {
                pos += token.length();
                return true;
            }
            return false;
        }

        Node expression() {
            final Node c = or();
            if (!eat("?")) return c;
            final Node a = expression();
            if (!eat(":")) throw new IllegalArgumentException("a ':' is missing after the '?'");
            return new If(c, a, expression());
        }

        Node or() {
            Node a = and();
            while (eat("||")) a = new Bin('|', a, and());
            return a;
        }

        Node and() {
            Node a = equality();
            while (eat("&&")) a = new Bin('&', a, equality());
            return a;
        }

        Node equality() {
            Node a = comparison();
            while (true) {
                if (eat("==")) a = new Bin('=', a, comparison());
                else if (eat("!=")) a = new Bin('!', a, comparison());
                else return a;
            }
        }

        Node comparison() {
            Node a = sum();
            while (true) {
                if (eat("<=")) a = new Bin('l', a, sum());
                else if (eat(">=")) a = new Bin('g', a, sum());
                else if (eat("<")) a = new Bin('<', a, sum());
                else if (eat(">")) a = new Bin('>', a, sum());
                else return a;
            }
        }

        Node sum() {
            Node a = product();
            while (true) {
                if (eat("+")) a = new Bin('+', a, product());
                else if (eat("-")) a = new Bin('-', a, product());
                else return a;
            }
        }

        Node product() {
            Node a = unary();
            while (true) {
                skip();
                if (s.startsWith("**", pos)) return a;
                if (eat("*")) a = new Bin('*', a, unary());
                else if (eat("/")) a = divided(a, unary());
                else if (eat("%")) a = new Bin('%', a, unary());
                else return a;
            }
        }

        private Node divided(Node a, Node b) {
            if (!a.whole() || !b.whole()) return new Bin('/', a, b);
            final Node q = new Bin('i', a, b);
            if (fixed(a) && b instanceof Num n) {
                final double left = a.eval(NOWHERE, null) / n.value();
                final String said = a.written(null).above(1) + "/" + n.written(null).text();
                if (left != q.eval(NOWHERE, null)) {
                    notes.add(said + " is " + q.written(null).text() + ", as C++ divides whole numbers: " + said + ". is "
                        + Hepstats.fmt(left));
                }
            }
            return q;
        }

        Node unary() {
            if (eat("-")) return new Neg(unary(), false);
            if (eat("+")) return unary();
            if (eat("!")) return new Neg(unary(), true);
            return power();
        }

        Node power() {
            final Node base = atom();
            if (eat("^") || eat("**")) return new Bin('^', base, unary());
            return base;
        }

        Node atom() {
            skip();
            if (pos >= s.length()) throw new IllegalArgumentException("the formula ends too soon");
            final char c = s.charAt(pos);
            if (c == '(') {
                pos++;
                final Node n = expression();
                if (!eat(")")) throw new IllegalArgumentException("a ')' is missing");
                return n;
            }
            if (c == '[') {
                final int close = s.indexOf(']', pos);
                final int index = Integer.parseInt(s.substring(pos + 1, close).strip());
                pos = close + 1;
                return new Par(index);
            }
            if (Character.isDigit(c) || c == '.') {
                int j = pos;
                while (j < s.length() && (Character.isDigit(s.charAt(j)) || s.charAt(j) == '.')) j++;
                if (j < s.length() && (s.charAt(j) == 'e' || s.charAt(j) == 'E')) {
                    int k = j + 1;
                    if (k < s.length() && (s.charAt(k) == '+' || s.charAt(k) == '-')) k++;
                    if (k < s.length() && Character.isDigit(s.charAt(k))) {
                        j = k;
                        while (j < s.length() && Character.isDigit(s.charAt(j))) j++;
                    }
                }
                final String number = s.substring(pos, j);
                pos = j;
                return new Num(Double.parseDouble(number), number.matches("\\d+"));
            }
            if (Character.isLetter(c) || c == '_') {
                int j = pos;
                while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_' || s.startsWith("::", j))) {
                    j += s.startsWith("::", j) ? 2 : 1;
                }
                String word = s.substring(pos, j);
                pos = j;
                if (word.startsWith("TMath::")) word = word.substring(7);
                if (word.startsWith("std::")) word = word.substring(5);
                final boolean rootMath = word.startsWith("ROOT::Math::");
                if (rootMath) word = word.substring(12);
                final String lower = word.toLowerCase(Locale.ROOT);
                if (eat("(")) {
                    final List<Node> args = new ArrayList<>();
                    if (!eat(")")) {
                        do {
                            args.add(expression());
                        } while (eat(","));
                        if (!eat(")")) throw new IllegalArgumentException("a ')' is missing after " + word);
                    }
                    final Double constant = args.isEmpty() ? RootFunctions.constant(lower, true) : null;
                    if (constant != null) return new Num(constant);
                    final Node shape = rootMath ? rootMath(lower, args) : null;
                    if (shape != null) return shape;
                    if (known != null && RootFunctions.HEPSTATS.contains(lower)) return new Call(lower, args);
                    final RootFunctions.Definition d = RootFunctions.of(lower, args.size());
                    if (d != null) return defined(d, args);
                    final String fn = switch (lower) {
                        case "power" -> "pow";
                        case "abs", "fabs" -> "abs";
                        case "exp", "log", "log10", "sqrt", "sin", "cos", "tan", "asin", "acos", "atan", "atan2", "sinh",
                            "cosh", "tanh", "erf", "erfc", "floor", "ceil", "min", "max", "pow", "sign", "nint", "gaus",
                            "landau", "breitwigner", "cheb", "cbrt", "sq", "log2", "asinh", "acosh", "atanh",
                            "ln", "round" -> lower;
                        case "asinh2" -> "asinh";
                        default -> {
                            if (RootFunctions.HEPSTATS.contains(lower)) throw new IllegalArgumentException("unknown function " + word);
                            try {
                                call(lower, new double[]{0, 1, 1, 1, 1});
                            } catch (IllegalArgumentException unknown) {
                                throw new IllegalArgumentException("unknown function " + word);
                            } catch (RuntimeException fine) {
                                // known, merely out of its domain at the probe
                            }
                            yield lower;
                        }
                    };
                    return new Call(fn, args);
                }
                if (known != null && known.containsKey(word)) return known.get(word);
                if (VARS.containsKey(word)) return new Var(VARS.get(word));
                final Double constant = RootFunctions.constant(word, false);
                if (constant != null) return new Num(constant);
                if (lower.equals("pi") || lower.equals("e")) return new Num(lower.equals("pi") ? Math.PI : Math.E);
                if (lower.equals("true") || word.equals("kTRUE")) return new Num(1, true);
                if (lower.equals("false") || word.equals("kFALSE")) return new Num(0, true);
                throw new IllegalArgumentException("unknown name " + word);
            }
            throw new IllegalArgumentException("unexpected '" + c + "'");
        }
    }

    /**
     * The functions of ROOT::Math that TFormula writes its predefined shapes with, whose arguments come in another order
     * than the shapes'; null for the others.
     */
    private static Node rootMath(String name, List<Node> a) {
        final java.util.function.BiFunction<Integer, Double, Node> arg = (k, or) -> k < a.size() ? a.get(k) : new Num(or);
        switch (name) {
            // (x, gamma, mean)
            case "breitwigner_pdf" -> {
                return new Call("breitwigner", List.of(a.get(0), arg.apply(2, 0.0), a.get(1)));
            }
            // (x, sigma, mean)
            case "gaussian_pdf", "normal_pdf" -> {
                return new Call("gaus", List.of(a.get(0), arg.apply(2, 0.0), arg.apply(1, 1.0), new Num(1)));
            }
            // (x, y, sigmax, sigmay, rho, meanx, meany)
            case "bigaussian_pdf" -> {
                final Node sx = arg.apply(2, 1.0);
                final Node sy = arg.apply(3, 1.0);
                final Node rho = arg.apply(4, 0.0);
                final Node u = new Bin('/', new Bin('-', a.get(0), arg.apply(5, 0.0)), sx);
                final Node v = new Bin('/', new Bin('-', a.get(1), arg.apply(6, 0.0)), sy);
                final Node two = new Num(2);
                final Node c = new Bin('-', new Num(1), new Bin('^', rho, two));
                final Node z = new Bin('+', new Bin('-', new Bin('^', u, two), new Bin('*', new Bin('*', new Bin('*', two, rho), u), v)),
                    new Bin('^', v, two));
                return new Bin('/', new Call("exp", List.of(new Neg(new Bin('/', z, new Bin('*', two, c)), false))),
                    new Bin('*', new Bin('*', new Bin('*', new Bin('*', two, new Num(Math.PI)), sx), sy), new Call("sqrt", List.of(c))));
            }
            default -> {
            }
        }
        if (!name.matches("chebyshev\\d+") || a.size() < 2) return null;
        Node sum = a.get(1);
        for (int k = 2; k < a.size(); k++) {
            sum = new Bin('+', sum, new Bin('*', a.get(k), new Call("cheb", List.of(new Num(k - 1), a.get(0)))));
        }
        return sum;
    }
}
