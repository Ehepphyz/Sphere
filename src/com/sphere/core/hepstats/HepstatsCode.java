package com.sphere.core.hepstats;

import com.sphere.core.hepstats.Catalog.Entry;
import com.sphere.core.hepstats.Sample.Kind;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Hepstats in a program: the entries of the catalog chosen, with the parameters chosen, on the data pointed at (or on
 * an example), written in C++, as a ROOT macro, in Python or in Julia. What the program prints is what Sphere showed.
 *
 * <p>A whole program, a block to put in one, or a file with the block put at the caret and what it needs included at
 * its head. The data are written in the program when they are few; many are written to a file beside Sphere's
 * configuration that the program reads with read_rows; a ROOT macro reads the object again from its ROOT file.
 */
public final class HepstatsCode {

    private HepstatsCode() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /** The languages a program is written in. */
    public enum Lang {
        CPP("C++", "cpp"), ROOT("ROOT macro", "C"), PYTHON("Python", "py"), JULIA("Julia", "jl");

        public final String title;
        public final String extension;

        Lang(String title, String extension) {
            this.title = title;
            this.extension = extension;
        }

        /** True for C++ and ROOT macros, which write the same code. */
        public boolean cxx() {
            return this == CPP || this == ROOT;
        }

        /** The language of a word: cpp, c++, root, macro, python, py, julia, jl; null when none. */
        public static Lang of(String word) {
            if (word == null) {
                return null;
            }
            return switch (word.trim().toLowerCase(Locale.ROOT).replaceFirst("^--?", "")) {
                case "cpp", "c++", "cxx", "cc", "c" -> CPP;
                case "root", "macro", "cling" -> ROOT;
                case "python", "py", "python3" -> PYTHON;
                case "julia", "jl" -> JULIA;
                default -> null;
            };
        }

        /** The language of a file by its extension; null when Hepstats does not write it. */
        public static Lang ofFile(String name) {
            final String n = name.toLowerCase(Locale.ROOT);
            if (name.endsWith(".C")) {
                return ROOT;
            }
            if (n.endsWith(".cpp") || n.endsWith(".cc") || n.endsWith(".cxx") || n.endsWith(".h") || n.endsWith(".hpp")) {
                return CPP;
            }
            if (n.endsWith(".py")) {
                return PYTHON;
            }
            return n.endsWith(".jl") ? JULIA : null;
        }
    }

    /** Beyond this many numbers, the data go to a file the program reads. */
    static final int INLINE = 5000;

    // ==================================================================================================================
    // Literals
    // ==================================================================================================================

    /** A number as the language writes it, exactly: what is read back is the same double. */
    public static String literal(Lang lang, double v) {
        if (Double.isNaN(v)) {
            return lang.cxx() ? "std::numeric_limits<double>::quiet_NaN()" : lang == Lang.PYTHON ? "float(\"nan\")" : "NaN";
        }
        if (Double.isInfinite(v)) {
            final String inf = lang.cxx() ? "std::numeric_limits<double>::infinity()" : lang == Lang.PYTHON ? "float(\"inf\")" : "Inf";
            return v > 0 ? inf : "-" + inf;
        }
        return Double.toString(v).replace('E', 'e');
    }

    static String string(Lang lang, String s) {
        final StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '$' -> sb.append(lang == Lang.JULIA ? "\\$" : "$");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    /** A label a program prints: plain ASCII, so that any console can show it. */
    static String ascii(String s) {
        final String[][] map = {{"χ²", "chi2"}, {"χ", "chi"}, {"²", "2"}, {"σ", "sigma"}, {"μ", "mu"}, {"√", "sqrt"},
            {"Δ", "Delta"}, {"±", "+-"}, {"ε", "eps"}, {"φ", "phi"}, {"Φ", "Phi"}, {"Γ", "Gamma"}, {"λ", "lambda"},
            {"≥", ">="}, {"≤", "<="}, {"—", "-"}, {"–", "-"}, {"·", "*"}, {"⊕", "(+)"}, {"q̃", "q~"}, {"é", "e"}};
        String t = s;
        for (String[] m : map) {
            t = t.replace(m[0], m[1]);
        }
        final StringBuilder sb = new StringBuilder();
        for (char c : t.toCharArray()) {
            if (c >= 32 && c < 127) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static String vector(Lang lang, double[] v) {
        if (v.length == 0) {
            return lang.cxx() ? "hs::Vector()" : lang == Lang.PYTHON ? "[]" : "Float64[]";
        }
        final StringBuilder sb = new StringBuilder(lang.cxx() ? "hs::Vector{" : "[");
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                sb.append(i % 10 == 0 ? ",\n    " : ", ");
            }
            sb.append(literal(lang, v[i]));
        }
        return sb.append(lang.cxx() ? "}" : "]").toString();
    }

    static String matrix(Lang lang, double[][] m) {
        if (lang == Lang.JULIA) {
            if (m.length == 0) {
                return "zeros(0, 0)";
            }
            final int cols = m[0].length;
            if (cols < 2) {
                final double[] column = new double[m.length];
                for (int i = 0; i < m.length; i++) {
                    column[i] = m[i].length > 0 ? m[i][0] : Double.NaN;
                }
                return "reshape(" + vector(lang, column) + ", " + m.length + ", 1)";
            }
            final StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < m.length; i++) {
                if (i > 0) {
                    sb.append(m.length > 4 ? ";\n    " : "; ");
                }
                for (int j = 0; j < m[i].length; j++) {
                    sb.append(j > 0 ? " " : "").append(literal(lang, m[i][j]));
                }
            }
            return sb.append("]").toString();
        }
        final StringBuilder sb = new StringBuilder(lang.cxx() ? "hs::Matrix{" : "[");
        for (int i = 0; i < m.length; i++) {
            if (i > 0) {
                sb.append(m.length > 4 ? ",\n    " : ", ");
            }
            sb.append(lang.cxx() ? "{" : "[");
            for (int j = 0; j < m[i].length; j++) {
                sb.append(j > 0 ? ", " : "").append(literal(lang, m[i][j]));
            }
            sb.append(lang.cxx() ? "}" : "]");
        }
        return sb.append(lang.cxx() ? "}" : "]").toString();
    }

    // ==================================================================================================================
    // What an entry writes
    // ==================================================================================================================

    /**
     * How an entry of the catalog writes its code: names, literals, calls and functions in the language at hand.
     * Tokens of {@link #call}: "name" a parameter, "name=" a parameter Python names (left out when blank), "$slot" the
     * data (x w edges counts errors px py pex pey x2 counts2 errors2, v the values), "key:$slot" data Python names,
     * "name|$slot" the data when the entry reads the sample and the parameter otherwise, "@text" text as it is.
     */
    public static final class Writer {
        public final Lang lang;
        private final Entry entry;
        private final Catalog.Args args;
        private final Sample sample;
        private final boolean reads;
        private final boolean check;
        final List<String> lines = new ArrayList<>();
        final Set<String> slots;
        final String prefix;
        boolean locals;
        boolean math;

        Writer(Lang lang, Entry entry, Catalog.Args args, Sample sample, boolean check, Set<String> slots, String prefix) {
            this.prefix = prefix;
            this.lang = lang;
            this.entry = entry;
            this.args = args;
            this.sample = sample;
            this.reads = entry.appliesTo(sample);
            this.check = check;
            this.slots = slots;
        }

        // ---- names and literals --------------------------------------------------------------------------------------

        public String hs(String fn) {
            return (lang.cxx() ? "hs::" : "hs.") + fn;
        }

        public String num(double v) {
            if (v == Hepstats.ONE_SIGMA) {
                return hs("ONE_SIGMA");
            }
            return literal(lang, v);
        }

        public String str(String s) {
            return string(lang, s);
        }

        /** The values of the entry's parameters. */
        public Catalog.Args args() {
            return args;
        }

        public String vec(double[] v) {
            return vector(lang, v);
        }

        public String mat(double[][] m) {
            return matrix(lang, m);
        }

        /** Nothing, where an argument may be left out. */
        public String none() {
            return lang.cxx() ? "hs::Vector()" : lang == Lang.PYTHON ? "None" : "nothing";
        }

        /** An index counted from 0, as the language counts (Julia from 1). */
        public String idx(int i) {
            return String.valueOf(lang == Lang.JULIA ? i + 1 : i);
        }

        /** A keyword argument: name=value in Python, the value in its place elsewhere; null stays null. */
        public String kw(String name, String value) {
            return value == null ? null : lang == Lang.PYTHON ? name + "=" + value : value;
        }

        public String member(String object, String field) {
            return object + "." + field;
        }

        /** The value of a parameter as a literal; null when it is blank. */
        public String p(String name) {
            final Catalog.Param p = entry.param(name);
            if (p == null) {
                throw new IllegalArgumentException(entry.id + " has no parameter " + name);
            }
            if (args.blank(name)) {
                return null;
            }
            return switch (p.type) {
                case NUMBER -> num(args.d(name));
                case INTEGER -> String.valueOf(Math.round(args.d(name)));
                case VECTOR -> vec(args.v(name));
                case MATRIX -> mat(args.m(name));
                default -> str(args.s(name));
            };
        }

        // ---- the data ------------------------------------------------------------------------------------------------

        boolean has(String slot) {
            final Sample r = sample.reference;
            return switch (slot) {
                case "v" -> sample.has(Kind.VALUES) || sample.has(Kind.POINTS);
                case "x" -> sample.has(Kind.VALUES);
                case "w" -> sample.has(Kind.VALUES) && sample.weights() != null;
                case "edges", "counts" -> sample.has(Kind.HISTOGRAM);
                case "errors" -> sample.has(Kind.HISTOGRAM) && sample.errors() != null;
                case "px", "py" -> sample.has(Kind.POINTS);
                case "pex" -> sample.has(Kind.POINTS) && sample.pointsEx() != null;
                case "pey" -> sample.has(Kind.POINTS) && sample.pointsEy() != null;
                case "x2" -> r != null && r.has(Kind.VALUES);
                case "counts2" -> r != null && r.has(Kind.HISTOGRAM);
                case "errors2" -> r != null && r.has(Kind.HISTOGRAM) && r.errors() != null;
                default -> throw new IllegalArgumentException("no data " + slot);
            };
        }

        /** The variable holding a view of the data; "v" is the values, else the points' y. */
        public String data(String slot) {
            String s = slot.startsWith("$") ? slot.substring(1) : slot;
            if (s.equals("v")) {
                s = sample.has(Kind.VALUES) ? "x" : "py";
            }
            if (!has(s)) {
                throw new IllegalArgumentException(entry.title + " needs " + entry.needs());
            }
            slots.add(s);
            return prefix + s;
        }

        /** The name of a value the entry declares (f, fit, model...): prefixed when put into a program of one's own. */
        public String name(String n) {
            return prefix + n;
        }

        public String dataOrNone(String slot) {
            return has(slot) ? data(slot) : none();
        }

        /** The errors of a histogram's counts: its own, else √n written out. */
        public String errorsOf(String slot, Sample s) {
            if (s != null && s.errors() != null) {
                return data(slot);
            }
            final double[] c = s == null ? new double[0] : s.counts();
            final double[] e = new double[c.length];
            for (int i = 0; i < e.length; i++) {
                e[i] = Math.sqrt(Math.max(0, c[i]));
            }
            return vec(e);
        }

        /** The length of the data, as a number. */
        public String len(String slot) {
            final String v = data(slot);
            return lang.cxx() ? "(double) " + v + ".size()" : lang == Lang.PYTHON ? "float(len(" + v + "))" : "Float64(length(" + v + "))";
        }

        // ---- calls ---------------------------------------------------------------------------------------------------

        /** fn(arguments) of Hepstats, from tokens (see the class). */
        public String call(String fn, String... tokens) {
            final List<String[]> items = new ArrayList<>();
            for (String t : tokens) {
                if (t.startsWith("@")) {
                    items.add(new String[] {null, t.substring(1)});
                } else if (t.contains("|$")) {
                    final String[] pq = t.split("\\|\\$", 2);
                    items.add(new String[] {null, reads && has(pq[1]) ? data(pq[1]) : p(pq[0])});
                } else if (t.startsWith("$")) {
                    items.add(new String[] {null, has(t.substring(1)) ? data(t) : null});
                } else if (t.contains(":$")) {
                    final String[] kv = t.split(":\\$", 2);
                    items.add(new String[] {kv[0], has(kv[1]) ? data(kv[1]) : null});
                } else if (t.endsWith("=")) {
                    final String n = t.substring(0, t.length() - 1);
                    items.add(new String[] {n, p(n)});
                } else {
                    items.add(new String[] {null, p(t)});
                }
            }
            final List<String> out = new ArrayList<>();
            if (lang == Lang.PYTHON) {
                for (String[] it : items) {
                    if (it[0] == null) {
                        out.add(it[1] == null ? "None" : it[1]);
                    } else if (it[1] != null) {
                        out.add(it[0] + "=" + it[1]);
                    }
                }
            } else {
                int last = -1;
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i)[1] != null) {
                        last = i;
                    }
                }
                for (int i = 0; i <= last; i++) {
                    out.add(items.get(i)[1] == null ? none() : items.get(i)[1]);
                }
            }
            return hs(fn) + "(" + String.join(", ", out) + ")";
        }

        /** fn(arguments) as given; nulls at the end are left out, those before written as nothing. */
        public String raw(String fn, String... arguments) {
            int last = -1;
            for (int i = 0; i < arguments.length; i++) {
                if (arguments[i] != null) {
                    last = i;
                }
            }
            final List<String> out = new ArrayList<>();
            for (int i = 0; i <= last; i++) {
                out.add(arguments[i] == null ? none() : arguments[i]);
            }
            return fn + "(" + String.join(", ", out) + ")";
        }

        /** The options of the derivatives: null when they are the defaults. */
        public String options(Catalog.Args a) {
            final double r = a.d("rtol");
            if (r == 0) {
                return null;
            }
            if (lang.cxx()) {
                return "[] { hs::Options o; o.rtol = " + literal(lang, r) + "; return o; }()";
            }
            return "rtol=" + literal(lang, r);
        }

        /** f(...) of Hepstats with each number as an argument (Python), or with a vector of them. */
        public String spread(String fn, double[] values) {
            if (lang == Lang.PYTHON) {
                final List<String> out = new ArrayList<>();
                for (double v : values) {
                    out.add(literal(lang, v));
                }
                return hs(fn) + "(" + String.join(", ", out) + ")";
            }
            return hs(fn) + "(" + vec(values) + ")";
        }

        // ---- functions -----------------------------------------------------------------------------------------------

        private String body(Expr e, Function<Integer, String> var) {
            math |= lang == Lang.PYTHON && e.usesMath();
            return e.write(lang, var::apply, i -> "p[" + idx(i) + "]");
        }

        private String lambda(String params, String cxxParams, String body) {
            return switch (lang) {
                case PYTHON -> "lambda " + params + ": " + body;
                case JULIA -> (params.contains(",") ? "(" + params + ")" : params) + " -> " + body;
                default -> "[](" + cxxParams + ") { return " + body + "; }";
            };
        }

        /** A function of x. */
        public String f1(Expr e) {
            if (e.variables().size() > 1) {
                throw new IllegalArgumentException(e.text() + ": a function of x alone");
            }
            return lambda("x", "double x", body(e, i -> "x"));
        }

        /** A function of a vector v of the variables, whose value is a number. */
        public String fv(Expr e) {
            return lambda("v", "const hs::Vector& v", body(e, i -> "v[" + idx(i) + "]"));
        }

        /** A function of a vector v, whose value is a vector of one number. */
        public String fvv(Expr e) {
            return fvv(List.of(e));
        }

        /** A function of a vector v, whose value is the vector of what the formulas give. */
        public String fvv(List<Expr> es) {
            final List<String> out = new ArrayList<>();
            for (Expr e : es) {
                out.add(body(e, i -> "v[" + idx(i) + "]"));
            }
            final String all = String.join(", ", out);
            return lambda("v", "const hs::Vector& v", lang.cxx() ? "hs::Vector{" + all + "}" : "[" + all + "]");
        }

        /** A function of x applied to every element of a vector v. */
        public String elementwise(Expr e) {
            final String b = body(e, i -> "x");
            return switch (lang) {
                case PYTHON -> "lambda v: [" + b + " for x in v]";
                case JULIA -> "v -> [" + b + " for x in v]";
                default -> "[](const hs::Vector& v) { hs::Vector y; for (double x : v) y.push_back(" + b + "); return y; }";
            };
        }

        /** A model m(x, p). */
        public String model(Expr e) {
            return lambda("x, p", "double x, const hs::Vector& p", body(e, i -> "x"));
        }

        /** A statistic of a sample s, by its name. */
        public String statistic(String name) {
            final String s = switch (name) {
                case "iqr", "mad" -> hs(name) + "(s)";
                case "sigma_eff" -> hs("sigma_eff") + "(s, " + hs("ONE_SIGMA") + ").width";
                case "trimmed_mean" -> hs("trimmed_mean") + "(s, 0.1).value";
                default -> hs(name) + "(s).value";
            };
            Catalog.statistic(name);
            return lambda("s", "const hs::Vector& s", s);
        }

        /** The cumulative distribution of a Gaussian of a mean and a σ. */
        public String normalCdf(double mean, double sigma) {
            return lambda("t", "double t", hs("norm_cdf") + "((t - " + literal(lang, mean) + ") / " + literal(lang, sigma) + ")");
        }

        // ---- statements ----------------------------------------------------------------------------------------------

        public void let(String name, String value) {
            locals = true;
            lines.add(switch (lang) {
                case PYTHON, JULIA -> name + " = " + value;
                default -> "const auto " + name + " = " + value + ";";
            });
        }

        /** The entry's result, printed (when checking, every number of it). */
        public void result(String expr) {
            if (check) {
                lines.add(lang == Lang.PYTHON ? "_check(" + str(entry.id) + ", " + expr + ")"
                    : lang == Lang.JULIA ? "_check(" + str(entry.id) + ", " + expr + ")"
                    : "check_(" + str(entry.id) + ", " + expr + ");");
                return;
            }
            show(entry.title, expr);
        }

        /** Something printed with a label. */
        public void show(String label, String expr) {
            if (check) {
                return;
            }
            final String l = ascii(label);
            lines.add(switch (lang) {
                case PYTHON -> "print(" + str(l + ":") + ", " + expr + ")";
                case JULIA -> "println(" + str(l + ": ") + ", " + expr + ")";
                default -> "hs::print(" + str(l) + ", " + expr + ");";
            });
        }

        public void comment(String text) {
            lines.add((lang.cxx() ? "// " : "# ") + text);
        }

        /** The residuals res of a polynomial fit of the points, written out. */
        public void residuals(int degree) {
            final String pey = dataOrNone("pey");
            final String px = data("px");
            final String py = data("py");
            final String fit = name("fit");
            final String res = name("res");
            locals = true;
            switch (lang) {
                case PYTHON -> {
                    lines.add(fit + " = hs.polyfit(" + px + ", " + py + ", " + pey + ", degree=" + degree + ")");
                    lines.add(res + " = [" + py + "[i] - sum(" + fit + ".params[k] * " + px + "[i] ** k for k in range(len(" + fit + ".params)))"
                        + " for i in range(len(" + px + "))]");
                }
                case JULIA -> {
                    lines.add(fit + " = hs.polyfit(" + px + ", " + py + ", " + pey + ", " + degree + ")");
                    lines.add(res + " = [" + py + "[i] - sum(" + fit + ".params[k] * " + px + "[i] ^ (k - 1) for k in eachindex(" + fit + ".params))"
                        + " for i in eachindex(" + px + ")]");
                }
                default -> {
                    lines.add("const hs::PolyFit " + fit + " = hs::polyfit(" + px + ", " + py + ", " + pey + ", " + degree + ");");
                    lines.add("hs::Vector " + res + ";");
                    lines.add("for (std::size_t i = 0; i < " + px + ".size(); i++) {");
                    lines.add("    double y = 0;");
                    lines.add("    for (std::size_t k = 0; k < " + fit + ".params.size(); k++) y += " + fit + ".params[k] * std::pow(" + px
                        + "[i], (double) k);");
                    lines.add("    " + res + ".push_back(" + py + "[i] - y);");
                    lines.add("}");
                }
            }
        }
    }

    // ==================================================================================================================
    // Blocks and programs
    // ==================================================================================================================

    /** The values chosen for an entry's parameters: none by default. */
    public static final Function<Entry, Map<String, String>> DEFAULTS = e -> Map.of();

    /**
     * The statements of the entries on a sample: the data first, then each entry printing its result. An entry that
     * reads nothing of the sample works on its parameters; one that needs what the sample lacks is a comment. When
     * checking, each entry prints every number of its result on a line "@id n1 n2...", or "@id ! why".
     */
    public static String block(Lang lang, List<Entry> entries, Sample sample, Function<Entry, Map<String, String>> given,
                               boolean check) {
        return block(lang, entries, sample, given, check, "");
    }

    /** The same, the names it declares prefixed (hs_x, hs_fit...) so as not to take those of the program around it. */
    static String block(Lang lang, List<Entry> entries, Sample sample, Function<Entry, Map<String, String>> given,
                        boolean check, String prefix) {
        final Sample s = sample == null ? Sample.none() : sample;
        final Set<String> slots = new LinkedHashSet<>();
        final StringBuilder body = new StringBuilder();
        Catalog.Branch branch = null;
        boolean math = false;
        for (Entry e : entries) {
            if (e.branch != branch && !check) {
                branch = e.branch;
                body.append(lang.cxx() ? "// ---- " : "# ---- ").append(branch.title).append('\n');
            }
            if (!e.worksOnNumbers() && !e.appliesTo(s)) {
                body.append(lang.cxx() ? "// " : "# ").append(e.title).append(": needs ").append(e.needs()).append('\n');
                continue;
            }
            if (!check && followsMouse(e, s)) {
                // what the mouse gives may not suit the entry (k > n): the program says so rather than stopping there
                try {
                    e.compute(s, given.apply(e));
                } catch (Exception | StackOverflowError failed) {
                    body.append(lang.cxx() ? "// " : "# ").append(e.title).append(": ").append(failed.getMessage()).append('\n');
                    continue;
                }
            }
            final Writer w = new Writer(lang, e, e.args(s, given.apply(e)), s, check, slots, prefix);
            final Set<String> before = new LinkedHashSet<>(slots);
            try {
                e.code.write(w, s, w.args());
            } catch (RuntimeException failed) {
                slots.retainAll(before);
                body.append(lang.cxx() ? "// " : "# ").append(e.title).append(": ").append(failed.getMessage()).append('\n');
                continue;
            }
            math |= w.math;
            if (!check && !w.lines.isEmpty() && w.lines.size() > 1) {
                body.append(lang.cxx() ? "// " : "# ").append(e.title).append('\n');
            }
            appendEntry(body, lang, e, w, check);
        }
        final StringBuilder out = new StringBuilder();
        if (math && lang == Lang.PYTHON) {
            out.append("import math\n");
        }
        out.append(data(lang, s, slots, prefix));
        if (out.length() > 0) {
            out.append('\n');
        }
        return out.append(body).toString();
    }

    /** True when some parameter of the entry takes its value from where the mouse is. */
    private static boolean followsMouse(Entry e, Sample s) {
        for (Catalog.Param p : e.params()) {
            if (p.from(s) != null) {
                return true;
            }
        }
        return false;
    }

    private static void appendEntry(StringBuilder body, Lang lang, Entry e, Writer w, boolean check) {
        final List<String> lines = w.lines;
        if (check) {
            switch (lang) {
                case PYTHON -> {
                    body.append("try:\n");
                    for (String l : lines) {
                        body.append(indent(l, "    ")).append('\n');
                    }
                    body.append("except Exception as e:\n    print(\"@").append(e.id).append(" !\", e)\n");
                }
                case JULIA -> {
                    body.append("try\n");
                    for (String l : lines) {
                        body.append(indent(l, "    ")).append('\n');
                    }
                    body.append("catch e\n    println(\"@").append(e.id).append(" ! \", e)\nend\n");
                }
                default -> {
                    body.append("try {\n");
                    for (String l : lines) {
                        body.append(indent(l, "    ")).append('\n');
                    }
                    body.append("} catch (const std::exception& e) {\n    std::printf(\"@").append(e.id)
                        .append(" ! %s\\n\", e.what());\n}\n");
                }
            }
            return;
        }
        if (lang.cxx() && w.locals) {
            body.append("{\n");
            for (String l : lines) {
                body.append(indent(l, "    ")).append('\n');
            }
            body.append("}\n");
            return;
        }
        for (String l : lines) {
            body.append(l).append('\n');
        }
    }

    /** Every line of a text but the empty ones moved right by the indentation given. */
    public static String indent(String text, String by) {
        final StringBuilder sb = new StringBuilder();
        final String[] ls = text.split("\n", -1);
        for (int i = 0; i < ls.length; i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(ls[i].isEmpty() ? "" : by + ls[i]);
        }
        return sb.toString();
    }

    /** The arrays of a slot, from the sample. */
    static double[] array(Sample s, String slot) {
        final Sample r = s.reference;
        return switch (slot) {
            case "x" -> s.values();
            case "w" -> s.weights();
            case "edges" -> s.edges();
            case "counts" -> s.counts();
            case "errors" -> s.errors();
            case "px" -> s.pointsX();
            case "py" -> s.pointsY();
            case "pex" -> s.pointsEx();
            case "pey" -> s.pointsEy();
            case "x2" -> r.values();
            case "counts2" -> r.counts();
            default -> r.errors();
        };
    }

    private static final String[] ORDER = {"x", "w", "edges", "counts", "errors", "px", "py", "pex", "pey", "x2", "counts2",
        "errors2"};

    /** The data the entries read, declared: written out, read from a file, or (ROOT) read from the ROOT file. */
    static String data(Lang lang, Sample s, Set<String> used, String prefix) {
        final List<String> slots = new ArrayList<>();
        int numbers = 0;
        for (String o : ORDER) {
            if (used.contains(o)) {
                slots.add(o);
                numbers += array(s, o).length;
            }
        }
        if (slots.isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        final String what = s == Sample.example() ? "the example data (replace them with yours)" : "the data of " + s.name;
        sb.append(lang.cxx() ? "// " : "# ").append(ascii(what)).append('\n');
        if (lang == Lang.ROOT && prefix.isEmpty() && s.origin != null && s.origin.file() != null && s.origin.file().toLowerCase(Locale.ROOT).endsWith(".root")) {
            final String root = fromRoot(s, slots);
            if (root != null) {
                return sb.append(root).toString();
            }
        }
        if (numbers > INLINE) {
            try {
                final Path file = dataFile(s, slots);
                final String path = file.toString().replace('\\', '/');
                switch (lang) {
                    case PYTHON, JULIA -> sb.append(prefix).append("rows = hs.read_rows(").append(string(lang, path)).append(")\n");
                    default -> sb.append("const hs::Matrix ").append(prefix).append("rows = hs::read_rows(").append(string(lang, path))
                        .append(");\n");
                }
                for (int i = 0; i < slots.size(); i++) {
                    final String n = prefix + slots.get(i);
                    sb.append(switch (lang) {
                        case PYTHON -> n + " = " + prefix + "rows[" + i + "]\n";
                        case JULIA -> n + " = " + prefix + "rows[" + (i + 1) + "]\n";
                        default -> "const hs::Vector& " + n + " = " + prefix + "rows[" + i + "];\n";
                    });
                }
                return sb.toString();
            } catch (IOException e) {
                sb.append(lang.cxx() ? "// " : "# ").append("(the data could not be written to a file: ").append(e.getMessage())
                    .append(")\n");
            }
        }
        for (String n : slots) {
            final String v = vector(lang, array(s, n));
            sb.append(lang.cxx() ? "const hs::Vector " + prefix + n + " = " + v + ";\n" : prefix + n + " = " + v + "\n");
        }
        return sb.toString();
    }

    /** The data in a file of Sphere's configuration, one row per view, for a program to read with read_rows. */
    static Path dataFile(Sample s, List<String> slots) throws IOException {
        final StringBuilder sb = new StringBuilder("# Hepstats data of " + s.name + ": " + String.join(" ", slots) + "\n");
        for (String n : slots) {
            final double[] a = array(s, n);
            for (int i = 0; i < a.length; i++) {
                if (i > 0) {
                    sb.append(' ');
                }
                final double v = a[i];
                sb.append(Double.isNaN(v) ? "nan" : Double.isInfinite(v) ? (v > 0 ? "inf" : "-inf") : Double.toString(v));
            }
            sb.append('\n');
        }
        final String text = sb.toString();
        final String safe = s.name.replaceAll("[^A-Za-z0-9_.-]+", "_");
        final Path dir = Path.of("config", "hepstats", "data").toAbsolutePath().normalize();
        Files.createDirectories(dir);
        final Path file = dir.resolve(safe + "-" + Integer.toHexString(text.hashCode()) + ".txt");
        if (!Files.exists(file)) {
            Files.writeString(file, text, StandardCharsets.UTF_8);
        }
        return file;
    }

    /** A ROOT macro reading the views from the ROOT file they came from; null when they cannot be read that way. */
    private static String fromRoot(Sample s, List<String> slots) {
        final Sample.Origin o = s.origin;
        if (o.object() == null || slots.contains("x2") || slots.contains("counts2") || slots.contains("errors2")
            || slots.contains("w")) {
            return null;
        }
        final StringBuilder sb = new StringBuilder();
        sb.append("TFile file_(").append(string(Lang.ROOT, o.file().replace('\\', '/'))).append(");\n");
        final boolean values = slots.contains("x");
        final boolean hist = slots.contains("counts") || slots.contains("edges") || slots.contains("errors");
        final boolean points = slots.contains("px") || slots.contains("py") || slots.contains("pex") || slots.contains("pey");
        if (values) {
            if (o.branch() == null || hist || points) {
                return null;
            }
            sb.append("TTree* tree_ = file_.Get<TTree>(").append(string(Lang.ROOT, o.object())).append(");\n");
            sb.append("tree_->SetEstimate(-1);\n");
            sb.append("const Long64_t n_ = tree_->Draw(").append(string(Lang.ROOT, o.branch())).append(", \"\", \"goff\");\n");
            sb.append("const hs::Vector x(tree_->GetV1(), tree_->GetV1() + n_);\n");
            return sb.toString();
        }
        if (hist && !points && o.branch() == null) {
            sb.append("TH1* h_ = file_.Get<TH1>(").append(string(Lang.ROOT, o.object())).append(");\n");
            sb.append("hs::Vector edges, counts, errors;\n");
            sb.append("for (int i = 1; i <= h_->GetNbinsX() + 1; i++) edges.push_back(h_->GetXaxis()->GetBinLowEdge(i));\n");
            sb.append("for (int i = 1; i <= h_->GetNbinsX(); i++) {\n");
            sb.append("    counts.push_back(h_->GetBinContent(i));\n    errors.push_back(h_->GetBinError(i));\n}\n");
            return sb.toString();
        }
        if (points && !hist && o.branch() == null) {
            sb.append("TGraph* g_ = file_.Get<TGraph>(").append(string(Lang.ROOT, o.object())).append(");\n");
            sb.append("const hs::Vector px(g_->GetX(), g_->GetX() + g_->GetN()), py(g_->GetY(), g_->GetY() + g_->GetN());\n");
            if (slots.contains("pex")) {
                sb.append("const hs::Vector pex = g_->GetEX() ? hs::Vector(g_->GetEX(), g_->GetEX() + g_->GetN()) : hs::Vector();\n");
            }
            if (slots.contains("pey")) {
                sb.append("const hs::Vector pey = g_->GetEY() ? hs::Vector(g_->GetEY(), g_->GetEY() + g_->GetN()) : hs::Vector();\n");
            }
            return sb.toString();
        }
        return null;
    }

    /** A name a program may take: letters, digits and _, not starting with a digit. */
    public static String identifier(String name) {
        String n = name == null ? "" : name.replaceAll("[^A-Za-z0-9_]+", "_").replaceAll("^_+|_+$", "");
        if (n.isEmpty()) {
            n = "hepstats";
        }
        return Character.isDigit(n.charAt(0)) ? "h_" + n : n;
    }

    /** A whole program: what it includes, the data, the entries; name is the ROOT macro's function. */
    public static String program(Lang lang, String name, String title, List<Entry> entries, Sample sample,
                                 Function<Entry, Map<String, String>> given, boolean check) {
        final String block = block(lang, entries, sample, given, check);
        final StringBuilder sb = new StringBuilder();
        final String headline = title == null ? "Hepstats" : title;
        switch (lang) {
            case PYTHON -> {
                sb.append("#!/usr/bin/env python3\n# ").append(headline).append('\n');
                sb.append("# Hepstats: sphere_hepstats.py, found through SPHERE_BRIDGE_LIB when Sphere runs it, or on PYTHONPATH.\n");
                sb.append("import os\nimport sys\n\n");
                sb.append("if os.environ.get(\"SPHERE_BRIDGE_LIB\"):\n    sys.path.insert(0, os.environ[\"SPHERE_BRIDGE_LIB\"])\n");
                sb.append("import sphere_hepstats as hs  # noqa: E402\n\n");
                if (check) {
                    sb.append("\ndef _check(k, v):\n    print(\"@\" + k, \" \".join(repr(float(t)) for t in hs.flat(v)))\n\n\n");
                }
                sb.append(block);
            }
            case JULIA -> {
                sb.append("# ").append(headline).append('\n');
                sb.append("# Hepstats: SphereHepstats.jl, found through SPHERE_BRIDGE_LIB when Sphere runs it, or beside this file.\n");
                sb.append("include(joinpath(get(ENV, \"SPHERE_BRIDGE_LIB\", @__DIR__), \"SphereHepstats.jl\"))\n");
                sb.append("import .SphereHepstats as hs\n\n");
                if (check) {
                    sb.append("_check(k, v) = println(\"@\", k, \" \", join([repr(Float64(t)) for t in hs.flat(v)], \" \"))\n\n");
                }
                sb.append(block);
            }
            default -> {
                sb.append("// ").append(headline).append('\n');
                sb.append("// Hepstats: sphere_hepstats.hpp, found on the include path Sphere gives its builds and ROOT.\n");
                sb.append("#include <cmath>\n");
                if (check) {
                    sb.append("#include <cstdio>\n");
                }
                sb.append("#include \"sphere_hepstats.hpp\"\n\nnamespace hs = sphere::hepstats;\n\n");
                if (check) {
                    sb.append("template <class T> void check_(const char* k, const T& v) {\n");
                    sb.append("    const hs::Vector f = hs::flat(v);\n    std::printf(\"@%s\", k);\n");
                    sb.append("    for (std::size_t i = 0; i < f.size(); i++) std::printf(\" %.17g\", f[i]);\n");
                    sb.append("    std::printf(\"\\n\");\n}\n\n");
                }
                if (lang == Lang.ROOT) {
                    sb.append("void ").append(identifier(name)).append("() {\n");
                } else {
                    sb.append("int main() {\n");
                }
                sb.append(indent(block.stripTrailing(), "    ")).append('\n');
                if (lang == Lang.CPP) {
                    sb.append("    return 0;\n");
                }
                sb.append("}\n");
            }
        }
        return sb.toString();
    }

    // ==================================================================================================================
    // Into a file
    // ==================================================================================================================

    /** A file with the block put in at the caret, what it needs included at its head; and where the caret goes. */
    public record Insertion(String text, int caret) {
    }

    /**
     * The block of the entries put into a program at the caret, the inclusion of Hepstats added at its head when it
     * is missing. In C++, between functions the block becomes a function of its own; inside one, a scope.
     */
    public static Insertion insert(Lang lang, String file, int caret, String name, List<Entry> entries, Sample sample,
                                   Function<Entry, Map<String, String>> given) {
        final String text = file == null ? "" : file;
        int at = Math.max(0, Math.min(caret, text.length()));
        final String block = block(lang, entries, sample, given, false, "hs_").stripTrailing();
        // the indentation of the caret's line; on a blank line the block goes there, else after the line
        final int lineStart = text.lastIndexOf('\n', at - 1) + 1;
        final int lineEnd = text.indexOf('\n', lineStart) < 0 ? text.length() : text.indexOf('\n', lineStart);
        int k = lineStart;
        while (k < lineEnd && (text.charAt(k) == ' ' || text.charAt(k) == '\t')) {
            k++;
        }
        final String lead = text.substring(lineStart, k);
        final boolean blankLine = text.substring(lineStart, lineEnd).isBlank();
        String piece;
        if (lang.cxx()) {
            piece = depth(text, at) == 0 ? "// Hepstats: call hepstats_" + identifier(name) + "() where these results are wanted\n"
                + "void hepstats_" + identifier(name) + "() {\n" + indent(block, "    ") + "\n}"
                : "{\n" + indent(block, "    ") + "\n}";
        } else {
            piece = block;
        }
        piece = indent(piece, lead) + "\n";
        if (blankLine) {
            at = lineStart;
        } else if (lineEnd >= text.length()) {
            at = text.length();
            piece = "\n" + piece;
        } else {
            at = lineEnd + 1;
        }
        String out = text.substring(0, at) + piece + text.substring(at);
        int caretAfter = at + piece.length();
        final String head = head(lang, out);
        if (head != null) {
            final int h = headAt(lang, out);
            out = out.substring(0, h) + head + out.substring(h);
            caretAfter += head.length();
        }
        return new Insertion(out, caretAfter);
    }

    /** What including Hepstats takes, when the file does not have it yet; null when it does. */
    private static String head(Lang lang, String text) {
        switch (lang) {
            case PYTHON:
                if (text.contains("import sphere_hepstats")) {
                    return null;
                }
                return (imports(text, "os") ? "" : "import os\n") + (imports(text, "sys") ? "" : "import sys\n")
                    + "if os.environ.get(\"SPHERE_BRIDGE_LIB\"):\n"
                    + "    sys.path.insert(0, os.environ[\"SPHERE_BRIDGE_LIB\"])\nimport sphere_hepstats as hs  # noqa: E402\n"
                    + (imports(text, "math") ? "" : "import math\n");
            case JULIA:
                if (text.contains("SphereHepstats")) {
                    return null;
                }
                return "include(joinpath(get(ENV, \"SPHERE_BRIDGE_LIB\", @__DIR__), \"SphereHepstats.jl\"))\n"
                    + "import .SphereHepstats as hs\n";
            default:
                if (text.contains("sphere_hepstats.hpp")) {
                    return text.contains("namespace hs") ? null : "namespace hs = sphere::hepstats;\n";
                }
                return "#include <cmath>\n#include \"sphere_hepstats.hpp\"\nnamespace hs = sphere::hepstats;\n";
        }
    }

    /** True when a Python file imports the module at its top level. */
    private static boolean imports(String text, String module) {
        return java.util.regex.Pattern.compile("(?m)^import\\s+(\\w+\\s*,\\s*)*" + module + "\\b").matcher(text).find();
    }

    /** Where the inclusion goes: after the file's last include or import near its head, else after its first comments. */
    private static int headAt(Lang lang, String text) {
        final String[] lines = text.split("\n", -1);
        int offset = 0;
        int after = -1;
        int comments = 0;
        boolean leading = true;
        for (int i = 0; i < lines.length && i < 200; i++) {
            final String l = lines[i].trim();
            final int next = offset + lines[i].length() + 1;
            final boolean include = lang.cxx() ? l.startsWith("#include") || l.startsWith("namespace hs")
                : lang == Lang.PYTHON ? l.startsWith("import ") || l.startsWith("from ") : l.startsWith("using ") || l.startsWith("import ")
                || l.startsWith("include(");
            if (include) {
                after = Math.min(next, text.length());
            }
            final boolean comment = l.isEmpty() || l.startsWith("#!") || (lang.cxx() ? l.startsWith("//") : l.startsWith("#"));
            if (leading && comment) {
                comments = Math.min(next, text.length());
            } else {
                leading = false;
            }
            offset = next;
        }
        if (after >= 0) {
            return after;
        }
        return comments;
    }

    /** How deep in braces the offset is, strings and comments aside. */
    static int depth(String text, int at) {
        int d = 0;
        for (int i = 0; i < at && i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                while (i < at && i < text.length() && text.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                final int end = text.indexOf("*/", i + 2);
                i = end < 0 ? text.length() : end + 1;
            } else if (c == '"' || c == '\'') {
                i++;
                while (i < text.length() && text.charAt(i) != c) {
                    if (text.charAt(i) == '\\') {
                        i++;
                    }
                    i++;
                }
            } else if (c == '{') {
                d++;
            } else if (c == '}') {
                d = Math.max(0, d - 1);
            }
        }
        return d;
    }
}
