package com.sphere.core.hepstats;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.ToDoubleFunction;

/**
 * A formula of Hepstats: read once, evaluated here, and written out in C++, Python and Julia with the same order of
 * operations, so that a program made from it computes what Sphere showed.
 *
 * <p>It knows numbers, + - * / and ^ (or **, right-associative, binding tighter than a sign), parentheses, comparisons
 * (&lt; &lt;= &gt; &gt;= == !=) with &amp;&amp; || and !, worth 1 or 0, a choice (x &lt; 2 ? a : b), the variables it is
 * given (or finds, in the order they appear), the parameters p0, p1... (or [0], [1]... as ROOT writes them), pi, the
 * functions sin cos tan asin acos atan atan2 sinh cosh tanh exp log log10 sqrt abs floor ceil pow min max, gaus(x, mean,
 * sigma), which is exp(-0.5 ((x - mean)/sigma)^2), and these of Hepstats: erf erfc lgamma gamma_p gamma_q gamma_p_inv
 * beta_i norm_pdf norm_cdf norm_sf norm_ppf chi2_pdf chi2_cdf chi2_sf t_cdf kolmogorov_sf breit_wigner_pdf voigt_pdf
 * landau_pdf crystalball_pdf.
 */
public final class Expr {

    private static final int NUM = 0, VAR = 1, PAR = 2, NEG = 3, ADD = 4, SUB = 5, MUL = 6, DIV = 7, POW = 8, CALL = 9;
    /** What is worth 1 or 0, from LT to NOT, and the choice between two values. */
    private static final int LT = 10, LE = 11, GT = 12, GE = 13, EQ = 14, NE = 15, AND = 16, OR = 17, NOT = 18, IF = 19;
    private static final String[] SIGNS = {"<", "<=", ">", ">=", "==", "!="};

    /** A function a formula may call, its name in each language, and what it computes here. */
    private record Fn(String name, int arity, String cpp, String py, String jl, ToDoubleFunction<double[]> value) {
    }

    private static final Map<String, Fn> FUNCTIONS = Map.ofEntries(
        fn("sin", 1, "std::sin", "math.sin", "sin", a -> Math.sin(a[0])),
        fn("cos", 1, "std::cos", "math.cos", "cos", a -> Math.cos(a[0])),
        fn("tan", 1, "std::tan", "math.tan", "tan", a -> Math.tan(a[0])),
        fn("asin", 1, "std::asin", "math.asin", "asin", a -> Math.asin(a[0])),
        fn("acos", 1, "std::acos", "math.acos", "acos", a -> Math.acos(a[0])),
        fn("atan", 1, "std::atan", "math.atan", "atan", a -> Math.atan(a[0])),
        fn("atan2", 2, "std::atan2", "math.atan2", "atan", a -> Math.atan2(a[0], a[1])),
        fn("sinh", 1, "std::sinh", "math.sinh", "sinh", a -> Math.sinh(a[0])),
        fn("cosh", 1, "std::cosh", "math.cosh", "cosh", a -> Math.cosh(a[0])),
        fn("tanh", 1, "std::tanh", "math.tanh", "tanh", a -> Math.tanh(a[0])),
        fn("exp", 1, "std::exp", "math.exp", "exp", a -> Math.exp(a[0])),
        fn("log", 1, "std::log", "math.log", "log", a -> Math.log(a[0])),
        fn("log10", 1, "std::log10", "math.log10", "log10", a -> Math.log10(a[0])),
        fn("sqrt", 1, "std::sqrt", "math.sqrt", "sqrt", a -> Math.sqrt(a[0])),
        fn("abs", 1, "std::fabs", "abs", "abs", a -> Math.abs(a[0])),
        fn("fabs", 1, "std::fabs", "abs", "abs", a -> Math.abs(a[0])),
        fn("floor", 1, "std::floor", "math.floor", "floor", a -> Math.floor(a[0])),
        fn("ceil", 1, "std::ceil", "math.ceil", "ceil", a -> Math.ceil(a[0])),
        fn("min", 2, "std::min", "min", "min", a -> Math.min(a[0], a[1])),
        fn("max", 2, "std::max", "max", "max", a -> Math.max(a[0], a[1])),
        hs("erf", 1, a -> Hepstats.erf(a[0])),
        hs("erfc", 1, a -> Hepstats.erfc(a[0])),
        hs("lgamma", 1, a -> Hepstats.lgamma(a[0])),
        hs("gamma_p", 2, a -> Hepstats.gammaP(a[0], a[1])),
        hs("gamma_q", 2, a -> Hepstats.gammaQ(a[0], a[1])),
        hs("gamma_p_inv", 2, a -> Hepstats.gammaPInv(a[0], a[1])),
        hs("beta_i", 3, a -> Hepstats.betaI(a[0], a[1], a[2])),
        hs("norm_pdf", 1, a -> Hepstats.normPdf(a[0])),
        hs("norm_cdf", 1, a -> Hepstats.normCdf(a[0])),
        hs("norm_sf", 1, a -> Hepstats.normSf(a[0])),
        hs("norm_ppf", 1, a -> Hepstats.normPpf(a[0])),
        hs("chi2_pdf", 2, a -> Hepstats.chi2Pdf(a[0], a[1])),
        hs("chi2_cdf", 2, a -> Hepstats.chi2Cdf(a[0], a[1])),
        hs("chi2_sf", 2, a -> Hepstats.chi2Sf(a[0], a[1])),
        hs("t_cdf", 2, a -> Hepstats.tCdf(a[0], a[1])),
        hs("kolmogorov_sf", 1, a -> Hepstats.kolmogorovSf(a[0])),
        hs("breit_wigner_pdf", 3, a -> Hepstats.breitWignerPdf(a[0], a[1], a[2])),
        hs("voigt_pdf", 3, a -> Hepstats.voigtPdf(a[0], a[1], a[2])),
        hs("landau_pdf", 3, a -> Hepstats.landauPdf(a[0], a[1], a[2])),
        hs("crystalball_pdf", 5, a -> Hepstats.crystalballPdf(a[0], a[1], a[2], a[3], a[4])));

    private static Map.Entry<String, Fn> fn(String name, int arity, String cpp, String py, String jl, ToDoubleFunction<double[]> value) {
        return Map.entry(name, new Fn(name, arity, cpp, py, jl, value));
    }

    /** The names of the functions a formula may call. */
    public static List<String> functions() {
        final List<String> names = new ArrayList<>(FUNCTIONS.keySet());
        names.add("gaus");
        names.sort(null);
        return names;
    }

    /** A function of Hepstats, which has the same name in the three libraries. */
    private static Map.Entry<String, Fn> hs(String name, int arity, ToDoubleFunction<double[]> value) {
        return fn(name, arity, "hs::" + name, "hs." + name, "hs." + name, value);
    }

    private final int op;
    private final double number;
    private final int index;
    private final Fn function;
    private final Expr[] args;
    private final String text;
    private final List<String> variables;

    private Expr(int op, double number, int index, Fn function, Expr[] args, String text, List<String> variables) {
        this.op = op;
        this.number = number;
        this.index = index;
        this.function = function;
        this.args = args;
        this.text = text;
        this.variables = variables;
    }

    /** The formula as it was written. */
    public String text() {
        return text;
    }

    /** Its variables, in the order the evaluation takes them. */
    public List<String> variables() {
        return variables;
    }

    /** How many parameters it reads: one more than the highest pN. */
    public int parameters() {
        int n = op == PAR ? index + 1 : 0;
        if (args != null) {
            for (Expr a : args) {
                n = Math.max(n, a.parameters());
            }
        }
        return n;
    }

    @Override
    public String toString() {
        return text;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    /** A formula of the variable x and the parameters p0, p1... */
    public static Expr parse(String text) {
        return parse(text, List.of("x"), false);
    }

    /**
     * A formula of the variables named. When open, a name that is neither a function, a parameter nor pi becomes a
     * variable too, appended in the order it appears; otherwise it is an error.
     */
    public static Expr parse(String text, List<String> variables, boolean open) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("an empty formula");
        }
        final Reader r = new Reader(text, new ArrayList<>(variables), open);
        final Expr e = r.choice();
        r.skip();
        if (r.at < r.s.length()) {
            throw new IllegalArgumentException("unexpected '" + r.s.charAt(r.at) + "' at " + (r.at + 1) + " in " + text);
        }
        final List<String> vars = List.copyOf(r.vars);
        return e.with(text.trim(), vars);
    }

    /** The variables a formula names, in the order they appear (functions, pN and pi aside). */
    public static List<String> variablesOf(String text) {
        return parse(text, List.of(), true).variables();
    }

    private Expr with(String t, List<String> vars) {
        final Expr[] a = args == null ? null : new Expr[args.length];
        if (a != null) {
            for (int i = 0; i < a.length; i++) {
                a[i] = args[i].with(t, vars);
            }
        }
        return new Expr(op, number, index, function, a, t, vars);
    }

    private static Expr node(int op, Expr... a) {
        return new Expr(op, 0, 0, null, a, null, null);
    }

    private static Expr num(double v) {
        return new Expr(NUM, v, 0, null, null, null, null);
    }

    private static final class Reader {
        final String s;
        final List<String> vars;
        final boolean open;
        int at;

        Reader(String s, List<String> vars, boolean open) {
            this.s = s;
            this.vars = vars;
            this.open = open;
        }

        void skip() {
            while (at < s.length() && Character.isWhitespace(s.charAt(at))) {
                at++;
            }
        }

        boolean eat(String t) {
            skip();
            if (s.startsWith(t, at)) {
                at += t.length();
                return true;
            }
            return false;
        }

        /** c ? a : b, which binds least. */
        Expr choice() {
            final Expr c = or();
            if (!eat("?")) {
                return c;
            }
            final Expr a = choice();
            if (!eat(":")) {
                throw new IllegalArgumentException("a ':' is missing after the '?' in " + s);
            }
            return node(IF, c, a, choice());
        }

        Expr or() {
            Expr e = and();
            while (eat("||")) {
                e = node(OR, e, and());
            }
            return e;
        }

        Expr and() {
            Expr e = equality();
            while (eat("&&")) {
                e = node(AND, e, equality());
            }
            return e;
        }

        Expr equality() {
            Expr e = comparison();
            while (true) {
                final int sign = eat("==") ? EQ : eat("!=") ? NE : -1;
                if (sign < 0) {
                    return e;
                }
                e = node(sign, e, comparison());
            }
        }

        Expr comparison() {
            Expr e = sum();
            while (true) {
                final int sign = eat("<=") ? LE : eat(">=") ? GE : eat("<") ? LT : eat(">") ? GT : -1;
                if (sign < 0) {
                    return e;
                }
                e = node(sign, e, sum());
            }
        }

        Expr sum() {
            Expr e = product();
            while (true) {
                skip();
                if (eat("+")) {
                    e = node(ADD, e, product());
                } else if (at < s.length() && s.charAt(at) == '-') {
                    at++;
                    e = node(SUB, e, product());
                } else {
                    return e;
                }
            }
        }

        Expr product() {
            Expr e = unary();
            while (true) {
                skip();
                if (at < s.length() && s.charAt(at) == '*' && !s.startsWith("**", at)) {
                    at++;
                    e = node(MUL, e, unary());
                } else if (eat("/")) {
                    e = node(DIV, e, unary());
                } else {
                    return e;
                }
            }
        }

        Expr unary() {
            skip();
            if (eat("-")) {
                return node(NEG, unary());
            }
            if (eat("+")) {
                return unary();
            }
            if (eat("!")) {
                return node(NOT, unary());
            }
            return power();
        }

        Expr power() {
            final Expr base = atom();
            if (eat("^") || eat("**")) {
                return node(POW, base, unary());
            }
            return base;
        }

        Expr atom() {
            skip();
            if (at >= s.length()) {
                throw new IllegalArgumentException("the formula ends too soon: " + s);
            }
            final char c = s.charAt(at);
            if (c == '(') {
                at++;
                final Expr e = choice();
                if (!eat(")")) {
                    throw new IllegalArgumentException("a ')' is missing in " + s);
                }
                return e;
            }
            if (c == '[') {
                at++;
                final int start = at;
                while (at < s.length() && Character.isDigit(s.charAt(at))) {
                    at++;
                }
                if (start == at || !eat("]")) {
                    throw new IllegalArgumentException("a parameter is written [0], [1]... in " + s);
                }
                return new Expr(PAR, 0, Integer.parseInt(s.substring(start, at - 1).trim()), null, null, null, null);
            }
            if (Character.isDigit(c) || c == '.') {
                final int start = at;
                while (at < s.length() && (Character.isDigit(s.charAt(at)) || s.charAt(at) == '.')) {
                    at++;
                }
                if (at < s.length() && (s.charAt(at) == 'e' || s.charAt(at) == 'E')) {
                    int k = at + 1;
                    if (k < s.length() && (s.charAt(k) == '+' || s.charAt(k) == '-')) {
                        k++;
                    }
                    if (k < s.length() && Character.isDigit(s.charAt(k))) {
                        at = k;
                        while (at < s.length() && Character.isDigit(s.charAt(at))) {
                            at++;
                        }
                    }
                }
                try {
                    return num(Double.parseDouble(s.substring(start, at)));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("not a number: " + s.substring(start, at));
                }
            }
            if (Character.isLetter(c) || c == '_') {
                final int start = at;
                while (at < s.length() && (Character.isLetterOrDigit(s.charAt(at)) || s.charAt(at) == '_')) {
                    at++;
                }
                final String name = s.substring(start, at);
                skip();
                if (at < s.length() && s.charAt(at) == '(') {
                    at++;
                    final List<Expr> a = new ArrayList<>();
                    if (!eat(")")) {
                        do {
                            a.add(choice());
                        } while (eat(","));
                        if (!eat(")")) {
                            throw new IllegalArgumentException("a ')' is missing after the arguments of " + name);
                        }
                    }
                    return call(name, a);
                }
                if (name.equals("pi")) {
                    return num(Math.PI);
                }
                if (name.matches("p\\d+") && !vars.contains(name)) {
                    return new Expr(PAR, 0, Integer.parseInt(name.substring(1)), null, null, null, null);
                }
                int i = vars.indexOf(name);
                if (i < 0) {
                    if (!open) {
                        throw new IllegalArgumentException("unknown name '" + name + "' in " + s
                            + (vars.isEmpty() ? "" : " (variables: " + String.join(", ", vars) + ")"));
                    }
                    vars.add(name);
                    i = vars.size() - 1;
                }
                return new Expr(VAR, 0, i, null, null, null, null);
            }
            throw new IllegalArgumentException("unexpected '" + c + "' at " + (at + 1) + " in " + s);
        }

        Expr call(String name, List<Expr> a) {
            final String key = name.toLowerCase(Locale.ROOT);
            if (key.equals("gaus") || key.equals("gauss")) {
                if (a.size() != 3) {
                    throw new IllegalArgumentException("gaus(x, mean, sigma) takes three arguments");
                }
                // exp(-0.5 * ((x - mean) / sigma)^2)
                final Expr z = node(DIV, node(SUB, a.get(0), a.get(1)), a.get(2));
                return new Expr(CALL, 0, 0, FUNCTIONS.get("exp"),
                    new Expr[] {node(MUL, node(NEG, num(0.5)), node(POW, z, num(2)))}, null, null);
            }
            if (key.equals("pow")) {
                if (a.size() != 2) {
                    throw new IllegalArgumentException("pow(a, b) takes two arguments");
                }
                return node(POW, a.get(0), a.get(1));
            }
            final Fn f = FUNCTIONS.get(key);
            if (f == null) {
                throw new IllegalArgumentException("unknown function " + name + "() in " + s);
            }
            if (f.arity() != a.size()) {
                throw new IllegalArgumentException(name + "() takes " + f.arity() + " argument" + (f.arity() == 1 ? "" : "s"));
            }
            return new Expr(CALL, 0, 0, f, a.toArray(new Expr[0]), null, null);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Evaluating
    // ------------------------------------------------------------------------------------------------------------------

    /** The value at one variable x. */
    public double at(double x, double[] p) {
        return eval(new double[] {x}, p);
    }

    /** The value at the variables v (in the order of {@link #variables()}) and the parameters p. */
    public double eval(double[] v, double[] p) {
        switch (op) {
            case NUM:
                return number;
            case VAR:
                return v[index];
            case PAR:
                if (p == null || index >= p.length) {
                    throw new IllegalArgumentException("parameter p" + index + " has no value");
                }
                return p[index];
            case NEG:
                return -args[0].eval(v, p);
            case ADD:
                return args[0].eval(v, p) + args[1].eval(v, p);
            case SUB:
                return args[0].eval(v, p) - args[1].eval(v, p);
            case MUL:
                return args[0].eval(v, p) * args[1].eval(v, p);
            case DIV:
                return args[0].eval(v, p) / args[1].eval(v, p);
            case POW:
                return Math.pow(args[0].eval(v, p), args[1].eval(v, p));
            case LT:
                return args[0].eval(v, p) < args[1].eval(v, p) ? 1 : 0;
            case LE:
                return args[0].eval(v, p) <= args[1].eval(v, p) ? 1 : 0;
            case GT:
                return args[0].eval(v, p) > args[1].eval(v, p) ? 1 : 0;
            case GE:
                return args[0].eval(v, p) >= args[1].eval(v, p) ? 1 : 0;
            case EQ:
                return args[0].eval(v, p) == args[1].eval(v, p) ? 1 : 0;
            case NE:
                return args[0].eval(v, p) != args[1].eval(v, p) ? 1 : 0;
            case AND:
                return args[0].eval(v, p) != 0 && args[1].eval(v, p) != 0 ? 1 : 0;
            case OR:
                return args[0].eval(v, p) != 0 || args[1].eval(v, p) != 0 ? 1 : 0;
            case NOT:
                return args[0].eval(v, p) == 0 ? 1 : 0;
            case IF:
                return args[0].eval(v, p) != 0 ? args[1].eval(v, p) : args[2].eval(v, p);
            default:
                final double[] a = new double[args.length];
                for (int i = 0; i < a.length; i++) {
                    a[i] = args[i].eval(v, p);
                }
                return function.value().applyAsDouble(a);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * The formula in a language: var(i) and par(i) say how its variables and parameters are written there (v[0],
     * p[1]...). Parentheses are put where the order of operations needs them, and only there.
     */
    public String write(HepstatsCode.Lang lang, IntFunction<String> var, IntFunction<String> par) {
        return out(lang, var, par);
    }

    private int precedence(HepstatsCode.Lang lang) {
        return switch (op) {
            case ADD, SUB -> 1;
            case MUL, DIV -> 2;
            case NEG -> 3;
            case POW -> lang.cxx() ? 10 : 4;
            default -> 10;
        };
    }

    /** A condition, as an if takes it: a comparison, or a number when it is not 0. */
    private String condition(HepstatsCode.Lang lang, IntFunction<String> var, IntFunction<String> par) {
        final boolean python = lang == HepstatsCode.Lang.PYTHON;
        if (op >= LT && op <= NE) {
            return args[0].out(lang, var, par) + " " + SIGNS[op - LT] + " " + args[1].out(lang, var, par);
        }
        if (op == NOT) {
            return (python ? "not " : "!") + "(" + args[0].condition(lang, var, par) + ")";
        }
        if (op == AND || op == OR) {
            final StringBuilder sb = new StringBuilder();
            for (Expr a : args) {
                final String s = a.condition(lang, var, par);
                sb.append(sb.length() == 0 ? "" : op == AND ? python ? " and " : " && " : python ? " or " : " || ")
                    .append(a.op == AND && op == OR || a.op == OR && op == AND ? "(" + s + ")" : s);
            }
            return sb.toString();
        }
        return out(lang, var, par) + " != 0.0";
    }

    private String out(HepstatsCode.Lang lang, IntFunction<String> var, IntFunction<String> par) {
        if (op >= LT) {
            // the choice between two values, or between 1 and 0
            final String c = (op == IF ? args[0] : this).condition(lang, var, par);
            final String a = op == IF ? args[1].out(lang, var, par) : "1.0";
            final String b = op == IF ? args[2].out(lang, var, par) : "0.0";
            return lang == HepstatsCode.Lang.PYTHON ? "(" + a + " if " + c + " else " + b + ")" : "(" + c + " ? " + a + " : " + b + ")";
        }
        switch (op) {
            case NUM:
                return HepstatsCode.literal(lang, number);
            case VAR:
                return var.apply(index);
            case PAR:
                return par.apply(index);
            case NEG: {
                final Expr a = args[0];
                final String s = a.out(lang, var, par);
                return "-" + (a.op == NEG || a.precedence(lang) < 3 ? "(" + s + ")" : s);
            }
            case ADD:
            case SUB:
            case MUL:
            case DIV: {
                final int p = precedence(lang);
                final Expr a = args[0];
                final Expr b = args[1];
                String l = a.out(lang, var, par);
                String r = b.out(lang, var, par);
                if (a.precedence(lang) < p) {
                    l = "(" + l + ")";
                }
                if (b.precedence(lang) <= p || b.op == NEG) {
                    r = "(" + r + ")";
                }
                final String o = op == ADD ? " + " : op == SUB ? " - " : op == MUL ? " * " : " / ";
                return l + o + r;
            }
            case POW: {
                final String l = args[0].out(lang, var, par);
                final String r = args[1].out(lang, var, par);
                if (lang.cxx()) {
                    return "std::pow(" + l + ", " + r + ")";
                }
                final String base = args[0].precedence(lang) <= 4 || args[0].op == NUM && args[0].number < 0 ? "(" + l + ")" : l;
                final String exponent = args[1].precedence(lang) < 4 ? "(" + r + ")" : r;
                return base + (lang == HepstatsCode.Lang.PYTHON ? " ** " : " ^ ") + exponent;
            }
            default: {
                final StringBuilder sb = new StringBuilder();
                sb.append(lang.cxx() ? function.cpp() : lang == HepstatsCode.Lang.PYTHON ? function.py() : function.jl())
                    .append('(');
                for (int i = 0; i < args.length; i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(args[i].out(lang, var, par));
                }
                return sb.append(')').toString();
            }
        }
    }

    /** True when its Python form calls the math module (math.exp...), which the program then imports. */
    public boolean usesMath() {
        if (op == CALL && function.py().startsWith("math.")) {
            return true;
        }
        if (args != null) {
            for (Expr a : args) {
                if (a.usesMath()) {
                    return true;
                }
            }
        }
        return false;
    }
}
