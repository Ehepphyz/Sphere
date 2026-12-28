package com.sphere.core.hepstats;

import com.sphere.core.hepstats.Sample.Kind;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The catalog of Hepstats: every statistic and error analysis Sphere offers, by branch, each with its parameters,
 * what it reads of a sample, how Java computes it, and how C++, Python and Julia call it.
 *
 * <p>An entry's id is the name of the function it calls in C++, Python and Julia; its parameters are named as that
 * function names them. Where the mouse points, an entry reads the sample's view it needs (values, a histogram, points,
 * a function); some parameters follow the mouse too (the count of the bin under it, its x). Without a sample, an
 * entry that can works on its parameters alone. What each place of Sphere shows, and the parameters chosen, are kept
 * by {@link HepstatsSettings}.
 */
public final class Catalog {

    private Catalog() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    // ==================================================================================================================
    // What an entry is
    // ==================================================================================================================

    /** The branches of the catalog, in the order they are shown. */
    public enum Branch {
        DISTRIBUTIONS("distributions", "Distributions",
            "Densities, cumulative distributions and quantiles; p-values and significances one into the other"),
        DERIVATIVES("derivatives", "Derivatives and error propagation",
            "Derivatives, gradients and Hessians computed numerically with their errors; errors propagated through any function"),
        DESCRIPTIVE("descriptive", "Descriptive statistics",
            "Mean, width, shape, quantiles and robust estimators of a sample, weighted or not, with their errors"),
        HISTOGRAMS("histograms", "Histograms and binning",
            "The statistics of a histogram, the errors of its bins, binning rules, Bayesian blocks and kernel densities"),
        COUNTING("counting", "Counting, intervals and limits",
            "Intervals and upper limits on Poisson counts, signal yields, ratios and asymmetries"),
        SIGNIFICANCE("significance", "Significance",
            "How significant an excess is: Asimov, Poisson, on/off, likelihood ratios, the look-elsewhere effect"),
        EFFICIENCY("efficiency", "Efficiencies",
            "Efficiencies and their intervals: Clopper-Pearson, Wilson, Jeffreys, Feldman-Cousins, weighted events"),
        COMBINATION("combination", "Combination and systematics",
            "Averages of measurements, correlated combinations, systematic errors, covariances and error ellipses"),
        GOODNESS("goodness", "Goodness of fit and tests",
            "χ² tests, Kolmogorov-Smirnov and Anderson-Darling tests, runs, pulls"),
        RESAMPLING("resampling", "Resampling", "Bootstrap and jackknife errors of any statistic"),
        FITS("fits", "Fits and likelihoods",
            "Least squares, unbinned and binned likelihood fits, minimization with Hesse and Minos errors, profiles, bands"),
        LIKELIHOOD("likelihood", "Profile likelihood of counting experiments",
            "Signal strength, discovery significance, CLs limits and intervals of counting channels with uncertain backgrounds"),
        PDF("pdf", "PDF uncertainties and sWeights", "Hessian and replica PDF uncertainties; sWeights to unfold species");

        public final String key;
        public final String title;
        public final String help;

        Branch(String key, String title, String help) {
            this.key = key;
            this.title = title;
            this.help = help;
        }
    }

    /** What a parameter may take its value from, where the mouse is. */
    public enum Bind {
        BIN("the count of the bin under the mouse"),
        REFERENCE_BIN("the count of the compared histogram's bin under the mouse"),
        AT("where the mouse is along x"),
        FUNCTION("the curve under the mouse"),
        SURFACE("the function of x and y under the mouse"),
        VARIABLES("the variables of the function under the mouse"),
        AT_XY("where the mouse is along x and y");

        public final String help;

        Bind(String help) {
            this.help = help;
        }
    }

    /** A parameter of an entry, named as the function names it. */
    public static final class Param {

        public enum Type { NUMBER, INTEGER, CHOICE, VECTOR, MATRIX, FORMULA, NAMES }

        public final String name;
        public final Type type;
        public final String value;
        public final String help;
        public final List<String> choices;
        Bind bind;
        boolean optional;

        Param(String name, Type type, String value, String help, List<String> choices) {
            this.name = name;
            this.type = type;
            this.value = value;
            this.help = help;
            this.choices = choices;
        }

        public Bind bind() {
            return bind;
        }

        /** The value it takes from what the mouse is over; null when it takes none, and its own value stands. */
        public String from(Sample s) {
            return bind == null || s == null ? null : Args.bound(bind, s);
        }
    }

    @FunctionalInterface
    interface Compute {
        Object run(Sample s, Args a) throws Exception;
    }

    @FunctionalInterface
    interface Code {
        void write(HepstatsCode.Writer w, Sample s, Args a);
    }

    @FunctionalInterface
    interface Shown {
        String text(Sample s, Args a, Object result);
    }

    /** One line of what an entry says of a sample. */
    public record Line(String id, String label, String text, boolean failed) {
    }

    /** An entry of the catalog. */
    public static final class Entry {
        public final String id;
        public final Branch branch;
        public final String title;
        public final String help;
        final List<Kind> on = new ArrayList<>();
        final List<Param> params = new ArrayList<>();
        boolean numbers = true;
        boolean reference;
        boolean slow;
        Compute compute;
        Code code;
        Shown shown;

        Entry(String id, Branch branch, String title, String help) {
            this.id = id;
            this.branch = branch;
            this.title = title;
            this.help = help;
        }

        /** The views it reads, in the order it prefers them; empty when it works on numbers only. */
        public List<Kind> reads() {
            return Collections.unmodifiableList(on);
        }

        public List<Param> params() {
            return Collections.unmodifiableList(params);
        }

        public Param param(String name) {
            for (Param p : params) {
                if (p.name.equals(name)) {
                    return p;
                }
            }
            return null;
        }

        /** True when it can work on its parameters alone, with nothing pointed at. */
        public boolean worksOnNumbers() {
            return numbers;
        }

        /** True when it compares the sample with a second one. */
        public boolean needsReference() {
            return reference;
        }

        /** True when it takes long on a large sample (resampling, toys, Monte Carlo). */
        public boolean isSlow() {
            return slow;
        }

        /** True when it reads something the sample holds (it is then shown where the mouse is). */
        public boolean appliesTo(Sample s) {
            if (s == null || s.isEmpty()) {
                return false;
            }
            if (reference && (s.reference == null || s.reference.isEmpty())) {
                return false;
            }
            for (Kind k : on) {
                if (s.has(k)) {
                    return true;
                }
            }
            // through the parameters that follow the mouse: one of them at least, and every one that must
            boolean any = false;
            for (Param p : params) {
                if (p.bind != null) {
                    if (p.from(s) != null) {
                        any = true;
                    } else if (!p.optional) {
                        return false;
                    }
                }
            }
            return any;
        }

        /** Its arguments: the mouse first (bound parameters), then the values given, then the defaults. */
        public Args args(Sample s, Map<String, String> given) {
            return new Args(this, s, given);
        }

        /** What Java computes of the sample (nothing pointed at: Sample.none()). */
        public Object compute(Sample s, Map<String, String> given) throws Exception {
            final Sample in = s == null ? Sample.none() : s;
            if (!numbers && !appliesTo(in)) {
                throw new IllegalArgumentException(title + " needs " + needs());
            }
            return compute.run(in, args(in, given));
        }

        /** What it says of the sample, in one line; an entry that cannot says why. */
        public Line line(Sample s, Map<String, String> given) {
            final Sample in = s == null ? Sample.none() : s;
            try {
                final Args a = args(in, given);
                if (!numbers && !appliesTo(in)) {
                    return new Line(id, title, "needs " + needs(), true);
                }
                final Object r = compute.run(in, a);
                return new Line(id, title, shown != null ? shown.text(in, a, r) : text(r), false);
            } catch (Exception | StackOverflowError e) {
                final String m = e.getMessage();
                return new Line(id, title, m == null || m.isBlank() ? e.getClass().getSimpleName() : m, true);
            }
        }

        /** What it needs to be computed, said in words. */
        public String needs() {
            final List<String> what = new ArrayList<>();
            for (Kind k : on) {
                what.add(switch (k) {
                    case VALUES -> "values";
                    case HISTOGRAM -> "a histogram";
                    case POINTS -> "points";
                    case FUNCTION -> "a function";
                    case SURFACE -> "a function of x and y";
                });
            }
            final String s = what.isEmpty() ? "numbers" : String.join(" or ", what);
            return reference ? s + " and a second one to compare with" : s;
        }

        // ---- building it ---------------------------------------------------------------------------------------------

        Entry on(Kind... kinds) {
            on.addAll(Arrays.asList(kinds));
            numbers = false;
            return this;
        }

        /** It reads the sample's views when there are some, and its parameters otherwise. */
        Entry orNumbers() {
            numbers = true;
            return this;
        }

        Entry against() {
            reference = true;
            return this;
        }

        Entry slow() {
            slow = true;
            return this;
        }

        private Entry param(String name, Param.Type type, String value, String help, String... choices) {
            params.add(new Param(name, type, value, help, List.of(choices)));
            return this;
        }

        Entry num(String name, String value, String help) {
            return param(name, Param.Type.NUMBER, value, help);
        }

        Entry integer(String name, String value, String help) {
            return param(name, Param.Type.INTEGER, value, help);
        }

        Entry choice(String name, String value, String help, String... choices) {
            return param(name, Param.Type.CHOICE, value, help, choices);
        }

        Entry vec(String name, String value, String help) {
            return param(name, Param.Type.VECTOR, value, help);
        }

        Entry mat(String name, String value, String help) {
            return param(name, Param.Type.MATRIX, value, help);
        }

        Entry formula(String name, String value, String help) {
            return param(name, Param.Type.FORMULA, value, help);
        }

        Entry names(String name, String value, String help) {
            return param(name, Param.Type.NAMES, value, help);
        }

        Entry bind(String name, Bind b) {
            param(name).bind = b;
            return this;
        }

        /** The parameter follows the mouse when it can, and keeps its value otherwise. */
        Entry bindIf(String name, Bind b) {
            final Param p = param(name);
            p.bind = b;
            p.optional = true;
            return this;
        }

        Entry run(Compute c) {
            compute = c;
            return this;
        }

        Entry code(Code c) {
            code = c;
            return this;
        }

        /** Its code is one call printed: tokens as {@link HepstatsCode.Writer#call} reads them. */
        Entry call(String fn, String... tokens) {
            code = (w, s, a) -> w.result(w.call(fn, tokens));
            return this;
        }

        Entry shown(Shown f) {
            shown = f;
            return this;
        }
    }

    /** The values of an entry's parameters, read as their types say. */
    public static final class Args {
        private final Entry entry;
        private final Map<String, String> values = new LinkedHashMap<>();
        /** The function under the mouse, and the parameter that takes it; null when none does. */
        private Sample.Curve curve;
        private String follows;

        Args(Entry e, Sample s, Map<String, String> given) {
            this.entry = e;
            for (Param p : e.params) {
                String v = p.from(s);
                if (v != null && (p.bind == Bind.FUNCTION || p.bind == Bind.SURFACE)) {
                    curve = s.function();
                    follows = p.name;
                }
                if (v == null && given != null) {
                    v = given.get(p.name);
                }
                if (v == null) {
                    v = p.value;
                }
                values.put(p.name, v == null ? "" : v.trim());
            }
        }

        private static String bound(Bind b, Sample s) {
            switch (b) {
                case BIN: {
                    final int i = s.bin();
                    return i < 0 ? null : Double.toString(s.counts()[i]);
                }
                case REFERENCE_BIN: {
                    final int i = s.bin();
                    final Sample r = s.reference;
                    return i < 0 || r == null || r.counts() == null || r.counts().length != s.counts().length ? null
                        : Double.toString(r.counts()[i]);
                }
                case AT:
                    return Double.isNaN(s.at) ? null : Double.toString(s.at);
                case FUNCTION:
                    return s.has(Kind.FUNCTION) ? s.function().text() : null;
                case SURFACE:
                    return s.has(Kind.SURFACE) ? s.function().text() : null;
                case VARIABLES:
                    return s.has(Kind.SURFACE) ? String.join(", ", s.function().variables()) : null;
                default:
                    return !s.has(Kind.SURFACE) || Double.isNaN(s.at) || Double.isNaN(s.atY) ? null : s.at + ", " + s.atY;
            }
        }

        public Map<String, String> values() {
            return Collections.unmodifiableMap(values);
        }

        public Entry entry() {
            return entry;
        }

        public String s(String name) {
            final String v = values.get(name);
            if (v == null) {
                throw new IllegalArgumentException(entry.id + " has no parameter " + name);
            }
            return v;
        }

        public boolean blank(String name) {
            return s(name).isEmpty();
        }

        public double d(String name) {
            final String v = s(name);
            if (v.isEmpty()) {
                throw new IllegalArgumentException(name + " needs a value");
            }
            return number(v);
        }

        public int i(String name) {
            return (int) Math.round(d(name));
        }

        /** A vector; null when blank. */
        public double[] v(String name) {
            return blank(name) ? null : vector(s(name));
        }

        /** A matrix; null when blank. */
        public double[][] m(String name) {
            return blank(name) ? null : matrix(s(name));
        }

        public List<String> names(String name) {
            final List<String> out = new ArrayList<>();
            for (String t : s(name).split("[,;\\s]+")) {
                if (!t.isBlank()) {
                    out.add(t.trim());
                }
            }
            return out;
        }

        /** A formula of the variables named. */
        public Expr f(String name, List<String> variables) {
            return Expr.parse(plain(name), variables, false);
        }

        /** Several formulas of the variables named, parted by ';': the outputs of a function. */
        public List<Expr> fs(String name, List<String> variables) {
            return formulas(plain(name), variables, false);
        }

        /** The text of a formula; refused for a function under the mouse that only what draws it evaluates. */
        private String plain(String name) {
            if (name.equals(follows) && curve.formula() == null) {
                throw new IllegalArgumentException(curve.value() instanceof Tabulated
                    ? curve.text() + " is code, known here by its values: in a program, give the function itself"
                    : "no code can be written of " + curve.text() + ", which only Sphere's viewer evaluates");
            }
            return s(name);
        }

        /** What a formula computes of its variables: the function under the mouse when the parameter follows it. */
        public ToDoubleFunction<double[]> value(String name, List<String> variables) {
            if (name.equals(follows)) {
                return curve.value();
            }
            final Expr e = f(name, variables);
            return v -> e.eval(v, null);
        }

        /** The slopes at a place of what a formula computes; of a function known by its values, as these say them. */
        Derivatives.Result gradient(String name, List<String> variables, double[] at) {
            final ToDoubleFunction<double[]> f = value(name, variables);
            return f instanceof Tabulated known ? known.gradient(at) : Derivatives.gradient(f, at, options(this));
        }

        /** Its second derivatives, likewise. */
        Derivatives.Result hessian(String name, List<String> variables, double[] at) {
            final ToDoubleFunction<double[]> f = value(name, variables);
            return f instanceof Tabulated known ? known.hessian(at) : Derivatives.hessian(f, at, options(this));
        }

        /** What several formulas compute of their variables, together. */
        public Function<double[], double[]> outputs(String name, List<String> variables) {
            return Catalog.outputs(fs(name, variables));
        }

        /**
         * K points of N variables, as N rows of K numbers: a row for each variable, parted by ';'. A row of one number
         * is that variable's value at every point.
         */
        public double[][] table(String name, List<String> variables) {
            return points(m(name), variables, name);
        }
    }

    // ==================================================================================================================
    // Reading numbers
    // ==================================================================================================================

    private static final Pattern SIGMAS = Pattern.compile("^([0-9]*\\.?[0-9]+)\\s*(σ|sigma|sig)$", Pattern.CASE_INSENSITIVE);

    /** A number: 0.95, 95%, 1σ (2sigma...: the coverage of so many standard deviations), 1e-3, 2*pi, sqrt(2). */
    public static double number(String text) {
        final String t = text.trim();
        final Matcher m = SIGMAS.matcher(t);
        if (m.matches()) {
            final double z = Double.parseDouble(m.group(1));
            return z == 1 ? Hepstats.ONE_SIGMA : 1 - 2 * Hepstats.normSf(z);
        }
        if (t.endsWith("%")) {
            return number(t.substring(0, t.length() - 1)) / 100;
        }
        switch (t.toLowerCase(Locale.ROOT)) {
            case "inf", "+inf", "infinity" -> {
                return Double.POSITIVE_INFINITY;
            }
            case "-inf", "-infinity" -> {
                return Double.NEGATIVE_INFINITY;
            }
            case "nan" -> {
                return Double.NaN;
            }
            default -> {
            }
        }
        try {
            return Double.parseDouble(t);
        } catch (NumberFormatException notPlain) {
            try {
                return Expr.parse(t, List.of(), false).eval(new double[0], null);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("not a number: " + text);
            }
        }
    }

    /** A vector: "1, 2, 3", "1 2 3" or "[1, 2, 3]". */
    public static double[] vector(String text) {
        final String t = text.replace("[", " ").replace("]", " ").replace("(", " ").replace(")", " ").trim();
        if (t.isEmpty()) {
            return new double[0];
        }
        final String[] parts = t.split("[,;\\s]+");
        final double[] out = new double[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = number(parts[i]);
        }
        return out;
    }

    private static final Pattern ROW = Pattern.compile("\\[([^\\[\\]]*)\\]");

    /** A matrix: rows parted by ';' or new lines ("1 0; 0 1"), or written [[1, 0], [0, 1]]. */
    public static double[][] matrix(String text) {
        final List<double[]> rows = new ArrayList<>();
        if (text.contains("[[")) {
            final Matcher m = ROW.matcher(text);
            while (m.find()) {
                rows.add(vector(m.group(1)));
            }
        } else {
            for (String r : text.split("[;\\n]")) {
                if (!r.isBlank()) {
                    rows.add(vector(r));
                }
            }
        }
        return rows.toArray(new double[0][]);
    }

    /**
     * Formulas parted by ';', of the same variables; when open, the names they use that are not given become variables,
     * in the order they appear, each formula knowing them all.
     */
    public static List<Expr> formulas(String text, List<String> variables, boolean open) {
        final List<String> texts = new ArrayList<>();
        List<String> vars = variables;
        for (String t : text.split(";")) {
            if (!t.isBlank()) {
                texts.add(t);
                vars = Expr.parse(t, vars, open).variables();
            }
        }
        if (texts.isEmpty()) {
            throw new IllegalArgumentException("a formula is missing");
        }
        final List<Expr> out = new ArrayList<>();
        for (String t : texts) {
            out.add(Expr.parse(t, vars, false));
        }
        return out;
    }

    /** What formulas of the same variables compute, together. */
    public static Function<double[], double[]> outputs(List<Expr> fs) {
        return v -> {
            final double[] y = new double[fs.size()];
            for (int i = 0; i < y.length; i++) {
                y[i] = fs.get(i).eval(v, null);
            }
            return y;
        };
    }

    /** The rows of a table, one for each variable, made as long as the longest: one number stands for every point. */
    public static double[][] points(double[][] rows, List<String> variables, String name) {
        if (rows == null || rows.length != variables.size()) {
            throw new IllegalArgumentException(name + " needs a row of numbers for each of " + String.join(", ", variables)
                + ", parted by ';'");
        }
        int k = 1;
        for (double[] r : rows) {
            k = Math.max(k, r.length);
        }
        final double[][] out = new double[rows.length][];
        for (int i = 0; i < rows.length; i++) {
            if (rows[i].length != k && rows[i].length != 1) {
                throw new IllegalArgumentException(name + ": " + rows[i].length + " values of " + variables.get(i) + " for " + k
                    + " points");
            }
            out[i] = new double[k];
            for (int c = 0; c < k; c++) {
                out[i][c] = rows[i][rows[i].length == 1 ? 0 : c];
            }
        }
        return out;
    }

    /** Point k of a table: "(1, 0.5)", or "1" for one variable. */
    public static String point(double[][] table, int k) {
        final StringBuilder sb = new StringBuilder();
        for (double[] row : table) {
            sb.append(sb.length() > 0 ? ", " : "").append(Hepstats.fmt(row[k]));
        }
        return table.length == 1 ? sb.toString() : "(" + sb + ")";
    }

    // ==================================================================================================================
    // Saying a result
    // ==================================================================================================================

    /** A result in a few words: numbers rounded, records as their parts. */
    public static String text(Object r) {
        if (r == null) {
            return "—";
        }
        if (r instanceof String s) {
            return s;
        }
        if (r instanceof Double || r instanceof Float) {
            return Hepstats.fmt(((Number) r).doubleValue());
        }
        if (r instanceof Number n) {
            return String.valueOf(n.longValue());
        }
        if (r instanceof Boolean b) {
            return b ? "yes" : "no";
        }
        if (r instanceof double[] a) {
            return vectorText(a);
        }
        if (r instanceof double[][] m) {
            final StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < m.length && i < 6; i++) {
                sb.append(i > 0 ? ", " : "").append(vectorText(m[i]));
            }
            return sb.append(m.length > 6 ? ", … (" + m.length + " rows)]" : "]").toString();
        }
        if (r instanceof List<?> l) {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < l.size() && i < 6; i++) {
                sb.append(i > 0 ? "; " : "").append(text(l.get(i)));
            }
            return sb.append(l.size() > 6 ? "; … (" + l.size() + ")" : "").toString();
        }
        if (r instanceof Record rec) {
            final String said = rec.toString();
            if (!said.startsWith(rec.getClass().getSimpleName() + "[")) {
                return said;
            }
            // a record that does not say itself: part by part, for an array would print as its address
            final StringBuilder sb = new StringBuilder();
            for (RecordComponent c : rec.getClass().getRecordComponents()) {
                try {
                    final Object v = c.getAccessor().invoke(rec);
                    sb.append(sb.length() > 0 ? ", " : "").append(words(c.getName())).append(' ').append(text(v));
                } catch (ReflectiveOperationException e) {
                    sb.append(c.getName());
                }
            }
            return sb.toString();
        }
        return r.toString();
    }

    private static String words(String camel) {
        return camel.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
    }

    private static String vectorText(double[] a) {
        final StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < a.length && i < 8; i++) {
            sb.append(i > 0 ? ", " : "").append(Hepstats.fmt(a[i]));
        }
        return sb.append(a.length > 8 ? ", … (" + a.length + ")]" : "]").toString();
    }

    // ==================================================================================================================
    // The entries
    // ==================================================================================================================

    private static final List<Entry> ENTRIES = new ArrayList<>();
    private static final Map<String, Entry> BY_ID = new LinkedHashMap<>();

    /** The statistics the resampling entries take, by name (set before the entries are made). */
    static final String[] STATISTICS = {"mean", "median", "std", "rms", "skewness", "kurtosis", "iqr", "mad", "sigma_eff",
        "trimmed_mean"};

    /** Every entry, branch after branch. */
    public static List<Entry> all() {
        return Collections.unmodifiableList(ENTRIES);
    }

    /** The entry of an id (the function's name, snake_case or camelCase); null when there is none. */
    public static Entry get(String id) {
        if (id == null) {
            return null;
        }
        final Entry e = BY_ID.get(id.trim().toLowerCase(Locale.ROOT));
        return e != null ? e : BY_ID.get(id.trim().replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT));
    }

    public static List<Entry> of(Branch b) {
        final List<Entry> out = new ArrayList<>();
        for (Entry e : ENTRIES) {
            if (e.branch == b) {
                out.add(e);
            }
        }
        return out;
    }

    /** A branch by its key ("counting"), its title or the start of either; null when none matches. */
    public static Branch branch(String word) {
        if (word == null || word.isBlank()) {
            return null;
        }
        final String w = word.trim().toLowerCase(Locale.ROOT);
        for (Branch b : Branch.values()) {
            if (b.key.equals(w) || b.name().equalsIgnoreCase(w)) {
                return b;
            }
        }
        for (Branch b : Branch.values()) {
            if (b.key.startsWith(w) || b.title.toLowerCase(Locale.ROOT).startsWith(w)) {
                return b;
            }
        }
        return null;
    }

    /** The entries whose id, title or help hold every word given. */
    public static List<Entry> find(String words) {
        final String[] ws = words == null ? new String[0] : words.toLowerCase(Locale.ROOT).trim().split("\\s+");
        final List<Entry> out = new ArrayList<>();
        for (Entry e : ENTRIES) {
            final String hay = (e.id + " " + e.title + " " + e.help + " " + e.branch.title).toLowerCase(Locale.ROOT);
            boolean all = true;
            for (String w : ws) {
                if (!w.isEmpty() && !hay.contains(w)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                out.add(e);
            }
        }
        return out;
    }

    /**
     * Entries from words: "all", a branch's key, ids, or a mix ("counting mean std"); an unknown word is an error that
     * names it.
     */
    public static List<Entry> select(String words) {
        final List<Entry> out = new ArrayList<>();
        if (words == null || words.isBlank()) {
            return out;
        }
        for (String w : words.trim().split("[,\\s]+")) {
            if (w.isEmpty()) {
                continue;
            }
            if (w.equalsIgnoreCase("all") || w.equals("*")) {
                for (Entry e : ENTRIES) {
                    if (!out.contains(e)) {
                        out.add(e);
                    }
                }
                continue;
            }
            final Entry e = get(w);
            if (e != null) {
                if (!out.contains(e)) {
                    out.add(e);
                }
                continue;
            }
            final Branch b = branch(w);
            if (b == null) {
                throw new IllegalArgumentException("no entry or branch '" + w + "' (':hepstats list' names them)");
            }
            for (Entry x : of(b)) {
                if (!out.contains(x)) {
                    out.add(x);
                }
            }
        }
        return out;
    }

    private static Entry add(String id, Branch b, String title, String help) {
        final Entry e = new Entry(id, b, title, help);
        ENTRIES.add(e);
        BY_ID.put(id, e);
        return e;
    }

    static {
        distributions();
        derivatives();
        descriptive();
        histograms();
        counting();
        significance();
        efficiency();
        combination();
        goodness();
        resampling();
        fits();
        likelihood();
        pdf();
    }

    private static final String ONE = "1σ";

    // ---- distributions -----------------------------------------------------------------------------------------------

    private static void distributions() {
        final Branch B = Branch.DISTRIBUTIONS;
        add("norm_pdf", B, "Normal density", "φ(x), the density of the standard normal distribution")
            .num("x", "1", "the value").run((s, a) -> Hepstats.normPdf(a.d("x"))).call("norm_pdf", "x");
        add("norm_cdf", B, "Normal cumulative", "Φ(x), the probability below x of the standard normal distribution")
            .num("x", "1.96", "the value").run((s, a) -> Hepstats.normCdf(a.d("x"))).call("norm_cdf", "x");
        add("norm_sf", B, "Normal tail", "1 - Φ(x), the probability above x, computed without losing precision far out")
            .num("x", "5", "the value").run((s, a) -> Hepstats.normSf(a.d("x"))).call("norm_sf", "x");
        add("norm_ppf", B, "Normal quantile", "The x below which the probability is p")
            .num("p", "0.975", "the probability").run((s, a) -> Hepstats.normPpf(a.d("p"))).call("norm_ppf", "p");
        add("norm_isf", B, "Normal upper quantile", "The x above which the probability is q")
            .num("q", "2.87e-7", "the probability").run((s, a) -> Hepstats.normIsf(a.d("q"))).call("norm_isf", "q");
        add("chi2_pdf", B, "χ² density", "The density of the χ² distribution of k degrees of freedom")
            .num("x", "3", "the value").num("k", "2", "degrees of freedom")
            .run((s, a) -> Hepstats.chi2Pdf(a.d("x"), a.d("k"))).call("chi2_pdf", "x", "k");
        add("chi2_cdf", B, "χ² cumulative", "The probability below x of the χ² distribution of k degrees of freedom")
            .num("x", "3", "the value").num("k", "2", "degrees of freedom")
            .run((s, a) -> Hepstats.chi2Cdf(a.d("x"), a.d("k"))).call("chi2_cdf", "x", "k");
        add("chi2_sf", B, "χ² p-value", "The probability above x of the χ² distribution of k degrees of freedom: a fit's p-value")
            .num("x", "12.5", "the χ²").num("k", "8", "degrees of freedom")
            .run((s, a) -> Hepstats.chi2Sf(a.d("x"), a.d("k"))).call("chi2_sf", "x", "k");
        add("chi2_ppf", B, "χ² quantile", "The χ² below which the probability is p")
            .num("p", "0.95", "the probability").num("k", "1", "degrees of freedom")
            .run((s, a) -> Hepstats.chi2Ppf(a.d("p"), a.d("k"))).call("chi2_ppf", "p", "k");
        add("chi2_isf", B, "χ² upper quantile", "The χ² above which the probability is q")
            .num("q", "0.05", "the probability").num("k", "1", "degrees of freedom")
            .run((s, a) -> Hepstats.chi2Isf(a.d("q"), a.d("k"))).call("chi2_isf", "q", "k");
        add("t_cdf", B, "Student's t cumulative", "The probability below t of Student's distribution of nu degrees of freedom")
            .num("t", "2", "the value").num("nu", "5", "degrees of freedom")
            .run((s, a) -> Hepstats.tCdf(a.d("t"), a.d("nu"))).call("t_cdf", "t", "nu");
        add("t_ppf", B, "Student's t quantile", "The t below which the probability is p, for nu degrees of freedom")
            .num("p", "0.975", "the probability").num("nu", "5", "degrees of freedom")
            .run((s, a) -> Hepstats.tPpf(a.d("p"), a.d("nu"))).call("t_ppf", "p", "nu");
        add("poisson_pmf", B, "Poisson probability", "The probability of k events when mu are expected")
            .num("k", "3", "events").num("mu", "2.5", "the mean")
            .run((s, a) -> Hepstats.poissonPmf(a.d("k"), a.d("mu"))).call("poisson_pmf", "k", "mu");
        add("poisson_cdf", B, "Poisson cumulative", "The probability of k events or fewer when mu are expected")
            .num("k", "3", "events").num("mu", "2.5", "the mean")
            .run((s, a) -> Hepstats.poissonCdf(a.d("k"), a.d("mu"))).call("poisson_cdf", "k", "mu");
        add("poisson_sf", B, "Poisson tail", "The probability of more than k events when mu are expected")
            .num("k", "3", "events").num("mu", "2.5", "the mean")
            .run((s, a) -> Hepstats.poissonSf(a.d("k"), a.d("mu"))).call("poisson_sf", "k", "mu");
        add("poisson_ppf", B, "Poisson quantile", "The smallest k whose cumulative probability reaches p")
            .num("p", "0.95", "the probability").num("mu", "2.5", "the mean")
            .run((s, a) -> Hepstats.poissonPpf(a.d("p"), a.d("mu"))).call("poisson_ppf", "p", "mu");
        add("binom_pmf", B, "Binomial probability", "The probability of k successes in n trials of probability p")
            .num("k", "3", "successes").num("n", "10", "trials").num("p", "0.3", "the probability of one")
            .run((s, a) -> Hepstats.binomPmf(a.d("k"), a.d("n"), a.d("p"))).call("binom_pmf", "k", "n", "p");
        add("binom_cdf", B, "Binomial cumulative", "The probability of k successes or fewer in n trials")
            .num("k", "3", "successes").num("n", "10", "trials").num("p", "0.3", "the probability of one")
            .run((s, a) -> Hepstats.binomCdf(a.d("k"), a.d("n"), a.d("p"))).call("binom_cdf", "k", "n", "p");
        add("binom_sf", B, "Binomial tail", "The probability of more than k successes in n trials")
            .num("k", "3", "successes").num("n", "10", "trials").num("p", "0.3", "the probability of one")
            .run((s, a) -> Hepstats.binomSf(a.d("k"), a.d("n"), a.d("p"))).call("binom_sf", "k", "n", "p");
        add("p_to_z", B, "p-value to significance", "The one-sided significance Z of a p-value (5σ is 2.87e-7)")
            .num("p", "2.87e-7", "the p-value").run((s, a) -> Hepstats.pToZ(a.d("p"))).call("p_to_z", "p");
        add("z_to_p", B, "Significance to p-value", "The one-sided p-value of a significance Z")
            .num("z", "5", "the significance").run((s, a) -> Hepstats.zToP(a.d("z"))).call("z_to_p", "z");
        add("p_to_z_two_sided", B, "Two-sided p-value to Z", "The significance of a two-sided p-value")
            .num("p", "0.05", "the p-value").run((s, a) -> Hepstats.pToZTwoSided(a.d("p"))).call("p_to_z_two_sided", "p");
        add("z_to_p_two_sided", B, "Z to two-sided p-value", "The two-sided p-value of a significance")
            .num("z", "1.96", "the significance").run((s, a) -> Hepstats.zToPTwoSided(a.d("z"))).call("z_to_p_two_sided", "z");
        add("gamma_p", B, "Regularized lower gamma", "P(a, x), the regularized lower incomplete gamma function")
            .num("a", "2", "the shape").num("x", "1.5", "the value")
            .run((s, a) -> Hepstats.gammaP(a.d("a"), a.d("x"))).call("gamma_p", "a", "x");
        add("gamma_q", B, "Regularized upper gamma", "Q(a, x) = 1 - P(a, x), computed without losing precision")
            .num("a", "2", "the shape").num("x", "1.5", "the value")
            .run((s, a) -> Hepstats.gammaQ(a.d("a"), a.d("x"))).call("gamma_q", "a", "x");
        add("gamma_p_inv", B, "Inverse of P(a, x)", "The x where P(a, x) = p")
            .num("a", "2", "the shape").num("p", "0.5", "the probability")
            .run((s, a) -> Hepstats.gammaPInv(a.d("a"), a.d("p"))).call("gamma_p_inv", "a", "p");
        add("gamma_q_inv", B, "Inverse of Q(a, x)", "The x where Q(a, x) = q")
            .num("a", "2", "the shape").num("q", "0.5", "the probability")
            .run((s, a) -> Hepstats.gammaQInv(a.d("a"), a.d("q"))).call("gamma_q_inv", "a", "q");
        add("beta_i", B, "Regularized incomplete beta", "I_x(a, b), the cumulative of the beta distribution")
            .num("a", "2", "first shape").num("b", "3", "second shape").num("x", "0.4", "the value")
            .run((s, a) -> Hepstats.betaI(a.d("a"), a.d("b"), a.d("x"))).call("beta_i", "a", "b", "x");
        add("beta_i_inv", B, "Inverse incomplete beta", "The x where I_x(a, b) = p")
            .num("a", "2", "first shape").num("b", "3", "second shape").num("p", "0.5", "the probability")
            .run((s, a) -> Hepstats.betaIInv(a.d("a"), a.d("b"), a.d("p"))).call("beta_i_inv", "a", "b", "p");
        add("lgamma", B, "Log-gamma", "ln Γ(x)").num("x", "10.5", "the value")
            .run((s, a) -> Hepstats.lgamma(a.d("x"))).call("lgamma", "x");
        add("erf", B, "Error function", "erf(x)").num("x", "0.5", "the value")
            .run((s, a) -> Hepstats.erf(a.d("x"))).call("erf", "x");
        add("erfc", B, "Complementary error function", "erfc(x) = 1 - erf(x), precise far in the tail")
            .num("x", "3", "the value").run((s, a) -> Hepstats.erfc(a.d("x"))).call("erfc", "x");
        add("kolmogorov_sf", B, "Kolmogorov tail", "The probability that the Kolmogorov statistic √n D exceeds lam")
            .num("lam", "1.36", "√n times the largest distance").run((s, a) -> Hepstats.kolmogorovSf(a.d("lam")))
            .call("kolmogorov_sf", "lam");
        add("breit_wigner_pdf", B, "Breit-Wigner density", "The density of the mass of a resonance, of full width gamma")
            .num("x", "89", "the mass").num("mean", "91.1876", "the mass of the resonance").num("gamma", "2.4952", "its full width")
            .run((s, a) -> Hepstats.breitWignerPdf(a.d("x"), a.d("mean"), a.d("gamma")))
            .call("breit_wigner_pdf", "x", "mean", "gamma");
        add("voigt_pdf", B, "Voigt density", "A Breit-Wigner of full width gamma seen with a Gaussian resolution sigma")
            .num("x", "1.5", "the distance from the centre").num("sigma", "1.2", "the resolution")
            .num("gamma", "2.4952", "the full width")
            .run((s, a) -> Hepstats.voigtPdf(a.d("x"), a.d("sigma"), a.d("gamma"))).call("voigt_pdf", "x", "sigma", "gamma");
        add("landau_pdf", B, "Landau density", "The energy lost in a thin layer: highest at loc - 0.22278 scale, with a long tail")
            .num("x", "5", "the value").num("loc", "4", "the location").num("scale", "0.7", "the scale")
            .run((s, a) -> Hepstats.landauPdf(a.d("x"), a.d("loc"), a.d("scale"))).call("landau_pdf", "x", "loc", "scale");
        add("crystalball_pdf", B, "Crystal Ball density",
            "A Gaussian with a power-law tail beyond alpha sigmas below its mean (above it when alpha is negative)")
            .num("x", "4", "the value").num("mean", "5", "the mean").num("sigma", "0.5", "the resolution")
            .num("alpha", "1.2", "where the tail starts").num("n", "3", "its power, above 1")
            .run((s, a) -> Hepstats.crystalballPdf(a.d("x"), a.d("mean"), a.d("sigma"), a.d("alpha"), a.d("n")))
            .call("crystalball_pdf", "x", "mean", "sigma", "alpha", "n");
    }

    // ---- derivatives and propagation ----------------------------------------------------------------------------------

    private static Derivatives.Options options(Args a) {
        return new Derivatives.Options().rtol(a.d("rtol"));
    }

    /** The covariance of the values from their errors and, when given, their correlation matrix. */
    static double[][] covariance(Args a) {
        final double[] e = a.v("errors");
        if (e == null) {
            throw new IllegalArgumentException("errors needs the error of each value");
        }
        return Hepstats.covFromCorr(e, a.m("corr"));
    }

    /** The covariance at each of the points of a table, or one for all when the errors are the same at each. */
    static List<double[][]> covariances(Args a, List<String> variables) {
        return Hepstats.covFromCorrEach(a.table("errors", variables), a.m("corr"));
    }

    /** What was found at each point of a table: "(1, 0.5): ...; (2, 1): ..." */
    private static String each(double[][] table, List<?> results) {
        final StringBuilder sb = new StringBuilder();
        for (int k = 0; k < results.size() && k < 6; k++) {
            sb.append(k > 0 ? "; " : "").append(point(table, k)).append(": ").append(text(results.get(k)));
        }
        return sb.append(results.size() > 6 ? "; … (" + results.size() + " points)" : "").toString();
    }

    /** The point of a function of several variables: "(x, y) = (1, 2)". */
    private static String where(Args a) {
        final List<String> vars = a.names("vars");
        final StringBuilder sb = new StringBuilder();
        for (double v : a.v("at")) {
            sb.append(sb.length() > 0 ? ", " : "").append(Hepstats.fmt(v));
        }
        return vars.size() == 1 ? vars.get(0) + " = " + sb : "(" + String.join(", ", vars) + ") = (" + sb + ")";
    }

    /** The first derivatives, each one named. */
    private static String gradientText(Args a, Derivatives.Result g) {
        final List<String> vars = a.names("vars");
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < vars.size(); i++) {
            sb.append(i > 0 ? ", " : "").append("∂f/∂").append(vars.get(i)).append(" = ")
                .append(Derivatives.said(g.value()[0][i], g.error()[0][i]));
        }
        return sb.append(" at ").append(where(a)).toString();
    }

    /** The second derivatives, each one named when they are few, and how a surface curves there. */
    private static String hessianText(Args a, Derivatives.Result h) {
        final List<String> vars = a.names("vars");
        final double[][] v = h.value();
        if (v.length > 3) {
            return h + " at " + where(a);
        }
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            for (int j = i; j < v.length; j++) {
                sb.append(sb.length() > 0 ? ", " : "").append("∂²f/∂").append(vars.get(i)).append(i == j ? "²" : "∂" + vars.get(j))
                    .append(" = ").append(Derivatives.said(v[i][j], h.error()[i][j]));
            }
        }
        if (v.length == 2) {
            final double det = v[0][0] * v[1][1] - v[0][1] * v[1][0];
            sb.append(det < 0 ? " (a saddle)" : det > 0 ? v[0][0] > 0 ? " (curved up)" : " (curved down)" : "");
        }
        return sb.append(" at ").append(where(a)).toString();
    }

    private static void derivatives() {
        final Branch B = Branch.DERIVATIVES;
        final String rtol = "the relative accuracy asked; 0: as precise as the function allows";
        final String table = "the points: a row of numbers for each variable, parted by ';' (one number: the same at every point)";
        add("derivative", B, "Derivative",
            "f'(x) and its error, computed numerically, robust to round-off: to the accuracy asked (rtol), or as far as"
                + " the function allows. On a curve, its derivative where the mouse is.")
            .on(Kind.FUNCTION).orNumbers()
            .formula("f", "sin(x)*exp(-x/3)", "the function of x").bind("f", Bind.FUNCTION)
            .num("x", "1", "where").bind("x", Bind.AT)
            .num("rtol", "0", rtol)
            .run((s, a) -> a.gradient("f", List.of("x"), new double[] {a.d("x")}))
            .code((w, s, a) -> w.result(w.raw(w.hs("derivative"), w.f1(a.f("f", List.of("x"))), w.p("x"), w.options(a))))
            .shown((s, a, r) -> "f'(" + Hepstats.fmt(a.d("x")) + ") = " + text(r));
        add("second_derivative", B, "Second derivative",
            "f''(x) and its error, found as the first derivative is: at the function's own scale, and checked. On a curve, its"
                + " curvature where the mouse is.")
            .on(Kind.FUNCTION).orNumbers()
            .formula("f", "sin(x)*exp(-x/3)", "the function of x").bind("f", Bind.FUNCTION)
            .num("x", "1", "where").bind("x", Bind.AT)
            .num("rtol", "0", rtol)
            .run((s, a) -> a.hessian("f", List.of("x"), new double[] {a.d("x")}))
            .code((w, s, a) -> w.result(w.raw(w.hs("second_derivative"), w.f1(a.f("f", List.of("x"))), w.p("x"), w.options(a))))
            .shown((s, a, r) -> "f''(" + Hepstats.fmt(a.d("x")) + ") = " + text(r));
        add("gradient", B, "Gradient",
            "The gradient of a function of several variables and the error of each component. On a function of x and y, where"
                + " the mouse is.")
            .on(Kind.SURFACE).orNumbers()
            .formula("f", "x^2*y + sin(y)", "the function").bind("f", Bind.SURFACE)
            .names("vars", "x, y", "its variables").bind("vars", Bind.VARIABLES)
            .vec("at", "1, 2", "the point").bind("at", Bind.AT_XY).num("rtol", "0", rtol)
            .run((s, a) -> a.gradient("f", a.names("vars"), a.v("at")))
            .code((w, s, a) -> w.result(w.raw(w.hs("gradient"), w.fv(a.f("f", a.names("vars"))), w.p("at"), w.options(a))))
            .shown((s, a, r) -> gradientText(a, (Derivatives.Result) r));
        add("hessian", B, "Hessian",
            "The matrix of second derivatives of a function of several variables, with their errors, found as first derivatives"
                + " are; which variables interact is found first. On a function of x and y, where the mouse is.")
            .on(Kind.SURFACE).orNumbers()
            .formula("f", "x^2*y + sin(y)", "the function").bind("f", Bind.SURFACE)
            .names("vars", "x, y", "its variables").bind("vars", Bind.VARIABLES)
            .vec("at", "1, 2", "the point").bind("at", Bind.AT_XY).num("rtol", "0", rtol)
            .run((s, a) -> a.hessian("f", a.names("vars"), a.v("at")))
            .code((w, s, a) -> w.result(w.raw(w.hs("hessian"), w.fv(a.f("f", a.names("vars"))), w.p("at"), w.options(a))))
            .shown((s, a, r) -> hessianText(a, (Derivatives.Result) r));
        final String xs = "1, 2, 3; 0.5, 1, 1.5";
        add("derivative_each", B, "Derivative matrix at each of K points",
            "The derivatives of one or several functions of N variables at each of K points at once: the points are a table of"
                + " N rows and K columns, the result a matrix per column")
            .formula("f", "x*y; x + sin(y)", "the function, or several parted by ';'").names("vars", "x, y", "their variables")
            .mat("xs", xs, table).num("rtol", "0", rtol)
            .run((s, a) -> Derivatives.derivative(a.outputs("f", a.names("vars")), a.table("xs", a.names("vars")), options(a)))
            .code((w, s, a) -> w.result(w.raw(w.hs("derivative_each"), w.fvv(a.fs("f", a.names("vars"))),
                w.mat(a.table("xs", a.names("vars"))), w.options(a))))
            .shown((s, a, r) -> each(a.table("xs", a.names("vars")), (List<?>) r));
        add("gradient_each", B, "Gradient at each of K points",
            "The gradient of a function of N variables at each of K points at once: the points are a table of N rows and K columns")
            .formula("f", "x^2*y + sin(y)", "the function").names("vars", "x, y", "its variables")
            .mat("xs", xs, table).num("rtol", "0", rtol)
            .run((s, a) -> Derivatives.gradient(a.value("f", a.names("vars")), a.table("xs", a.names("vars")), options(a)))
            .code((w, s, a) -> w.result(w.raw(w.hs("gradient_each"), w.fv(a.f("f", a.names("vars"))),
                w.mat(a.table("xs", a.names("vars"))), w.options(a))))
            .shown((s, a, r) -> each(a.table("xs", a.names("vars")), (List<?>) r));
        add("hessian_each", B, "Hessian at each of K points",
            "The matrix of second derivatives of a function of N variables at each of K points at once: the points are a table"
                + " of N rows and K columns")
            .formula("f", "x^2*y + sin(y)", "the function").names("vars", "x, y", "its variables")
            .mat("xs", xs, table).num("rtol", "0", rtol)
            .run((s, a) -> Derivatives.hessian(a.value("f", a.names("vars")), a.table("xs", a.names("vars")), options(a)))
            .code((w, s, a) -> w.result(w.raw(w.hs("hessian_each"), w.fv(a.f("f", a.names("vars"))),
                w.mat(a.table("xs", a.names("vars"))), w.options(a))))
            .shown((s, a, r) -> each(a.table("xs", a.names("vars")), (List<?>) r));
        add("second_derivatives", B, "Second derivative at several x", "f''(x) and its error at each of several x, in one sweep")
            .formula("f", "sin(x)*exp(-x/3)", "the function of x").vec("x", "0, 0.5, 1, 1.5, 2", "where").num("rtol", "0", rtol)
            .run((s, a) -> {
                final ToDoubleFunction<double[]> f = a.value("f", List.of("x"));
                return Derivatives.secondDerivatives(
                    v -> Arrays.stream(v).map(t -> f.applyAsDouble(new double[] {t})).toArray(), a.v("x"), options(a));
            })
            .code((w, s, a) -> w.result(w.raw(w.hs("second_derivatives"), w.elementwise(a.f("f", List.of("x"))), w.p("x"),
                w.options(a))))
            .shown((s, a, r) -> text(r));
        final String values = "2, 3, 4";
        final String errs = "0.1, 0.2, 0.1";
        add("propagate", B, "Error propagation",
            "The value of f and its error, from the errors (and correlations) of its variables, to first order")
            .formula("f", "x*y/z", "the function").names("vars", "x, y, z", "its variables")
            .vec("x", values, "their values").vec("errors", errs, "their errors")
            .mat("corr", "", "their correlation matrix (blank: none)").num("rtol", "0", rtol)
            .run((s, a) -> Derivatives.propagate(a.outputs("f", a.names("vars")), a.v("x"), covariance(a), options(a)))
            .code((w, s, a) -> w.result(w.raw(w.hs("propagate"), w.fv(a.f("f", a.names("vars"))), w.p("x"),
                w.raw(w.hs("cov_from_corr"), w.p("errors"), w.p("corr")), w.options(a))));
        add("propagate_each", B, "Error propagation at each of K points",
            "The value and error of one or several functions at each of K points (events, bins) at once, from the errors of"
                + " their N variables there: values and errors are tables of N rows and K columns")
            .formula("f", "x*y/z; x + y", "the function, or several parted by ';'").names("vars", "x, y, z", "their variables")
            .mat("xs", "2, 2.5, 3; 3, 3.5, 4; 4", table).mat("errors", "0.1, 0.1, 0.2; 0.2; 0.1", "the errors, as the points are")
            .mat("corr", "", "the correlation matrix of the variables (blank: none)").num("rtol", "0", rtol)
            .run((s, a) -> Derivatives.propagateEach(a.outputs("f", a.names("vars")), a.table("xs", a.names("vars")),
                covariances(a, a.names("vars")), options(a)))
            .code((w, s, a) -> w.result(w.raw(w.hs("propagate_each"), w.fvv(a.fs("f", a.names("vars"))),
                w.mat(a.table("xs", a.names("vars"))), w.raw(w.hs("cov_from_corr_each"),
                w.mat(a.table("errors", a.names("vars"))), w.p("corr")), w.options(a))))
            .shown((s, a, r) -> each(a.table("xs", a.names("vars")), (List<?>) r));
        add("propagate_second_order", B, "Error propagation to second order",
            "The value and error of f with the second-order terms: the bias of a curved function and its larger spread")
            .formula("f", "x*y/z", "the function").names("vars", "x, y, z", "its variables")
            .vec("x", values, "their values").vec("errors", errs, "their errors")
            .mat("corr", "", "their correlation matrix (blank: none)").num("rtol", "0", rtol)
            .run((s, a) -> Derivatives.propagateSecondOrder(a.outputs("f", a.names("vars")), a.v("x"), covariance(a), options(a)))
            .code((w, s, a) -> w.result(w.raw(w.hs("propagate_second_order"), w.fv(a.f("f", a.names("vars"))), w.p("x"),
                w.raw(w.hs("cov_from_corr"), w.p("errors"), w.p("corr")), w.options(a))));
        add("propagate_mc", B, "Monte Carlo propagation",
            "The mean, covariance and 1σ quantiles of f by drawing its variables from their Gaussian errors")
            .formula("f", "x*y/z", "the function").names("vars", "x, y, z", "its variables")
            .vec("x", values, "their values").vec("errors", errs, "their errors")
            .mat("corr", "", "their correlation matrix (blank: none)")
            .integer("n", "100000", "draws").integer("seed", "1", "the seed")
            .slow()
            .run((s, a) -> Hepstats.propagateMc(a.outputs("f", a.names("vars")), a.v("x"), covariance(a), a.i("n"),
                (long) a.d("seed")))
            .code((w, s, a) -> w.result(w.raw(w.hs("propagate_mc"), w.fvv(a.f("f", a.names("vars"))), w.p("x"),
                w.raw(w.hs("cov_from_corr"), w.p("errors"), w.p("corr")), w.kw("n", w.p("n")), w.kw("seed", w.p("seed")))));
    }

    // ---- descriptive ---------------------------------------------------------------------------------------------------

    private static void descriptive() {
        final Branch B = Branch.DESCRIPTIVE;
        add("n_eff", B, "Effective entries", "(Σw)² / Σw²: how many unweighted entries the weighted ones are worth")
            .on(Kind.VALUES)
            .run((s, a) -> {
                if (s.weights() == null) {
                    return (double) s.values().length;
                }
                return Hepstats.nEff(s.weights());
            })
            .code((w, s, a) -> {
                if (s.weights() == null) {
                    w.result(w.len("$v"));
                } else {
                    w.result(w.call("n_eff", "$w"));
                }
            });
        add("mean", B, "Mean", "The mean and its error (weighted when the values carry weights)")
            .on(Kind.VALUES, Kind.POINTS).run((s, a) -> Hepstats.mean(s.values(), s.weights())).call("mean", "$v", "w:$w");
        add("variance", B, "Variance", "The variance and its error").on(Kind.VALUES, Kind.POINTS)
            .run((s, a) -> Hepstats.variance(s.values(), s.weights())).call("variance", "$v", "w:$w");
        add("std", B, "Standard deviation", "The standard deviation and its error").on(Kind.VALUES, Kind.POINTS)
            .run((s, a) -> Hepstats.std(s.values(), s.weights())).call("std", "$v", "w:$w");
        add("rms", B, "RMS", "The root mean square of the values and its error").on(Kind.VALUES, Kind.POINTS)
            .run((s, a) -> Hepstats.rms(s.values(), s.weights())).call("rms", "$v", "w:$w");
        add("skewness", B, "Skewness", "The asymmetry of the distribution and its error").on(Kind.VALUES, Kind.POINTS)
            .run((s, a) -> Hepstats.skewness(s.values(), s.weights())).call("skewness", "$v", "w:$w");
        add("kurtosis", B, "Kurtosis", "The excess kurtosis (0 for a Gaussian) and its error").on(Kind.VALUES, Kind.POINTS)
            .run((s, a) -> Hepstats.kurtosis(s.values(), s.weights())).call("kurtosis", "$v", "w:$w");
        add("median", B, "Median", "The median and its error").on(Kind.VALUES, Kind.POINTS)
            .run((s, a) -> Hepstats.median(s.values(), s.weights())).call("median", "$v", "w:$w");
        add("quantile", B, "Quantile", "The value below which a fraction q of the sample lies").on(Kind.VALUES, Kind.POINTS)
            .num("q", "0.9", "the fraction").run((s, a) -> Hepstats.quantile(s.values(), a.d("q"), s.weights()))
            .call("quantile", "$v", "q", "w:$w");
        add("quantile_interval", B, "Interval of a quantile",
            "A distribution-free confidence interval of the quantile q (q 0.5: of the median)")
            .on(Kind.VALUES, Kind.POINTS).num("q", "0.5", "the fraction").num("cl", ONE, "the confidence level")
            .run((s, a) -> Hepstats.quantileInterval(s.values(), a.d("q"), a.d("cl")))
            .call("quantile_interval", "$v", "q=", "cl=");
        add("iqr", B, "Interquartile range", "The distance between the first and the third quartile")
            .on(Kind.VALUES, Kind.POINTS).run((s, a) -> Hepstats.iqr(s.values())).call("iqr", "$v");
        add("mad", B, "Median absolute deviation", "The median of the distances to the median, scaled to σ for a Gaussian")
            .on(Kind.VALUES, Kind.POINTS).run((s, a) -> Hepstats.mad(s.values())).call("mad", "$v");
        add("trimmed_mean", B, "Trimmed mean", "The mean once a fraction of the values is cut at each end, and its error")
            .on(Kind.VALUES, Kind.POINTS).num("fraction", "0.1", "the fraction cut at each end")
            .run((s, a) -> Hepstats.trimmedMean(s.values(), a.d("fraction"))).call("trimmed_mean", "$v", "fraction=");
        add("sigma_eff", B, "Effective σ", "Half the width of the narrowest interval holding a fraction of the values")
            .on(Kind.VALUES, Kind.POINTS).num("fraction", ONE, "the fraction held")
            .run((s, a) -> Hepstats.sigmaEff(s.values(), a.d("fraction"))).call("sigma_eff", "$v", "fraction=");
        add("rms_central", B, "Central RMS", "The RMS of the central fraction of the values (RMS90 with 0.9)")
            .on(Kind.VALUES, Kind.POINTS).num("fraction", "0.9", "the central fraction")
            .run((s, a) -> Hepstats.rmsCentral(s.values(), a.d("fraction"))).call("rms_central", "$v", "fraction=");
        add("describe", B, "Summary", "Entries, effective entries, mean, σ, RMS, skewness, kurtosis, range, median, quantiles")
            .on(Kind.VALUES, Kind.POINTS).run((s, a) -> Hepstats.describe(s.values(), s.weights()))
            .call("describe", "$v", "w:$w")
            .shown((s, a, r) -> {
                final Hepstats.Description d = (Hepstats.Description) r;
                return d.n() + " entries, mean " + d.mean() + ", σ " + d.std() + ", range [" + Hepstats.fmt(d.min()) + ", "
                    + Hepstats.fmt(d.max()) + "]";
            });
        add("covariance", B, "Covariance", "The covariance of the points' x and y").on(Kind.POINTS)
            .run((s, a) -> Hepstats.covariance(s.pointsX(), s.pointsY())).call("covariance", "$px", "$py");
        add("correlation", B, "Correlation", "Pearson's correlation of x and y, its error, interval and p-value")
            .on(Kind.POINTS).num("cl", ONE, "the confidence level")
            .run((s, a) -> Hepstats.correlation(s.pointsX(), s.pointsY(), a.d("cl"))).call("correlation", "$px", "$py", "cl=");
        add("spearman", B, "Rank correlation", "Spearman's correlation of the ranks of x and y, robust to outliers")
            .on(Kind.POINTS).num("cl", ONE, "the confidence level")
            .run((s, a) -> Hepstats.spearman(s.pointsX(), s.pointsY(), a.d("cl"))).call("spearman", "$px", "$py", "cl=");
    }

    // ---- histograms -----------------------------------------------------------------------------------------------------

    private static double[] quartiles(double[] v) {
        return new double[] {Hepstats.quantile(v, 0.25), Hepstats.quantile(v, 0.5), Hepstats.quantile(v, 0.75)};
    }

    private static double[] kdePoints(Sample s, Args a) {
        return a.blank("points") ? quartiles(s.values()) : a.v("points");
    }

    private static void histograms() {
        final Branch B = Branch.HISTOGRAMS;
        add("hist_mean", B, "Mean of a histogram", "The mean of the bin centers weighted by the counts, and its error")
            .on(Kind.HISTOGRAM).run((s, a) -> Hepstats.histMean(s.edges(), s.counts(), s.errors()))
            .call("hist_mean", "$edges", "$counts", "errors:$errors");
        add("hist_std", B, "σ of a histogram", "The standard deviation of a histogram, and its error")
            .on(Kind.HISTOGRAM).run((s, a) -> Hepstats.histStd(s.edges(), s.counts(), s.errors()))
            .call("hist_std", "$edges", "$counts", "errors:$errors");
        add("hist_integral", B, "Integral", "The sum of the counts and its error")
            .on(Kind.HISTOGRAM).run((s, a) -> Hepstats.histIntegral(s.counts(), s.errors()))
            .call("hist_integral", "$counts", "errors:$errors");
        add("hist_quantile", B, "Quantile of a histogram", "The x below which a fraction q of the counts lies (interpolated)")
            .on(Kind.HISTOGRAM).num("q", "0.9", "the fraction")
            .run((s, a) -> Hepstats.histQuantile(s.edges(), s.counts(), a.d("q"))).call("hist_quantile", "$edges", "$counts", "q");
        add("hist_median", B, "Median of a histogram", "The x halving the counts (interpolated)")
            .on(Kind.HISTOGRAM).run((s, a) -> Hepstats.histMedian(s.edges(), s.counts())).call("hist_median", "$edges", "$counts");
        add("hist_mode", B, "Mode of a histogram", "Where the counts peak (refined between the neighboring bins)")
            .on(Kind.HISTOGRAM).run((s, a) -> Hepstats.histMode(s.edges(), s.counts())).call("hist_mode", "$edges", "$counts");
        add("hist_fwhm", B, "FWHM", "The full width at half maximum of the peak, and where it starts and ends")
            .on(Kind.HISTOGRAM).run((s, a) -> Hepstats.histFwhm(s.edges(), s.counts())).call("hist_fwhm", "$edges", "$counts");
        add("hist_sigma_eff", B, "Effective σ of a histogram", "Half the narrowest width holding a fraction of the counts")
            .on(Kind.HISTOGRAM).num("fraction", ONE, "the fraction held")
            .run((s, a) -> Hepstats.histSigmaEff(s.edges(), s.counts(), a.d("fraction")))
            .call("hist_sigma_eff", "$edges", "$counts", "fraction=");
        add("bin_errors", B, "Errors of the bins",
            "The errors below and above each bin's count: exact Poisson intervals (garwood), √n, or Bayesian. Under the"
                + " mouse, those of its bin.")
            .on(Kind.HISTOGRAM).choice("method", "garwood", "how", "garwood", "sqrt", "bayes")
            .num("cl", ONE, "the confidence level")
            .run((s, a) -> Hepstats.binErrors(s.counts(), a.s("method"), a.d("cl")))
            .call("bin_errors", "$counts", "method=", "cl=")
            .shown((s, a, r) -> {
                final double[][] e = (double[][]) r;
                final int i = s.bin();
                if (i < 0) {
                    return e[0].length + " bins: below " + text(e[0]) + ", above " + text(e[1]);
                }
                return "bin " + (i + 1) + ": " + Hepstats.fmt(s.counts()[i]) + " −" + Hepstats.fmt(e[0][i]) + " +"
                    + Hepstats.fmt(e[1][i]);
            });
        add("bin_width", B, "Bin width by a rule", "The bin width a rule gives: fd (Freedman-Diaconis), scott, sturges, rice, sqrt, doane")
            .on(Kind.VALUES).choice("rule", "fd", "the rule", "fd", "scott", "sturges", "rice", "sqrt", "doane")
            .run((s, a) -> Hepstats.binWidth(s.values(), a.s("rule"))).call("bin_width", "$x", "rule=");
        add("bin_count", B, "Number of bins by a rule", "How many bins a rule gives over the range of the values")
            .on(Kind.VALUES).choice("rule", "fd", "the rule", "fd", "scott", "sturges", "rice", "sqrt", "doane")
            .run((s, a) -> Hepstats.binCount(s.values(), a.s("rule"))).call("bin_count", "$x", "rule=");
        add("bayesian_blocks", B, "Bayesian blocks", "The edges of the optimal blocks of varying width for the values")
            .on(Kind.VALUES).num("p0", "0.05", "the false-alarm probability of a change").slow()
            .run((s, a) -> Hepstats.bayesianBlocks(s.values(), s.weights(), a.d("p0")))
            .call("bayesian_blocks", "$x", "weights:$w", "p0=");
        add("bayesian_blocks_measures", B, "Bayesian blocks of measurements",
            "The edges in x of the piecewise-constant fit of points y ± σ").on(Kind.POINTS).slow()
            .run((s, a) -> {
                if (s.pointsEy() == null) {
                    throw new IllegalArgumentException("the points need errors in y");
                }
                return Hepstats.bayesianBlocksMeasures(s.pointsX(), s.pointsY(), s.pointsEy());
            })
            .call("bayesian_blocks_measures", "$px", "$py", "$pey");
        add("kde_bandwidth", B, "Kernel bandwidth", "The bandwidth of a Gaussian kernel density: scott or silverman")
            .on(Kind.VALUES).choice("rule", "scott", "the rule", "scott", "silverman")
            .run((s, a) -> Hepstats.kdeBandwidth(s.values(), a.s("rule"))).call("kde_bandwidth", "$x", "rule=");
        add("kde", B, "Kernel density", "The density of the values estimated with Gaussian kernels, at the points asked"
                + " (where the mouse is; blank: the quartiles)")
            .on(Kind.VALUES).vec("points", "", "where (blank: the quartiles)").bind("points", Bind.AT)
            .num("bandwidth", "", "the bandwidth (blank: Scott's rule)")
            .run((s, a) -> a.blank("bandwidth") ? Hepstats.kde(s.values(), kdePoints(s, a))
                : Hepstats.kde(s.values(), kdePoints(s, a), a.d("bandwidth")))
            .code((w, s, a) -> w.result(w.call("kde", "$x", "@" + w.vec(kdePoints(s, a)), "bandwidth=")));
    }

    // ---- counting --------------------------------------------------------------------------------------------------------

    private static void counting() {
        final Branch B = Branch.COUNTING;
        add("poisson_interval", B, "Poisson interval",
            "The interval of a Poisson mean from n counted: garwood (exact central), sqrt, score, bayes, bayes_hpd,"
                + " feldman_cousins. Under the mouse, of its bin.")
            
            .num("n", "5", "the count").bind("n", Bind.BIN).num("cl", ONE, "the confidence level")
            .choice("method", "garwood", "how", "garwood", "sqrt", "score", "bayes", "bayes_hpd", "feldman_cousins")
            .run((s, a) -> Hepstats.poissonInterval(a.d("n"), a.d("cl"), a.s("method")))
            .call("poisson_interval", "n", "cl=", "method=");
        add("feldman_cousins", B, "Feldman-Cousins interval",
            "The unified interval of a signal mean from n counted over a known background b")
            
            .num("n", "4", "the count").bind("n", Bind.BIN).num("b", "0", "the background")
            .bindIf("b", Bind.REFERENCE_BIN).num("cl", "0.9", "the confidence level")
            .run((s, a) -> Hepstats.feldmanCousins(a.d("n"), a.d("b"), a.d("cl"))).call("feldman_cousins", "n", "b=", "cl=");
        add("upper_limit", B, "Upper limit",
            "The upper limit on a signal from n counted over a known background b: classical, bayes, cls, feldman_cousins")
            
            .num("n", "3", "the count").bind("n", Bind.BIN).num("b", "0", "the background")
            .bindIf("b", Bind.REFERENCE_BIN).num("cl", "0.95", "the confidence level")
            .choice("method", "cls", "how", "cls", "classical", "bayes", "feldman_cousins")
            .run((s, a) -> Hepstats.upperLimit(a.d("n"), a.d("b"), a.d("cl"), a.s("method")))
            .call("upper_limit", "n", "b=", "cl=", "method=");
        add("cls_counting", B, "CLs of a count", "CLs, CLs+b and CLb of a signal s over a background b when n are counted")
            .num("n", "3", "the count").num("s", "5", "the signal").num("b", "1.2", "the background")
            .run((s, a) -> Hepstats.clsCounting(a.d("n"), a.d("s"), a.d("b"))).call("cls_counting", "n", "s", "b");
        add("expected_upper_limit", B, "Expected upper limit",
            "The upper limit expected with the background alone, and its ±1σ, ±2σ band")
            .num("b", "1.2", "the background").num("cl", "0.95", "the confidence level")
            .choice("method", "cls", "how", "cls", "classical", "bayes", "feldman_cousins")
            .run((s, a) -> Hepstats.expectedUpperLimit(a.d("b"), a.d("cl"), a.s("method")))
            .call("expected_upper_limit", "b", "cl=", "method=");
        add("signal_yield", B, "Signal yield", "n - b and its error, with the background's own error")
            
            .num("n", "120", "the count").bind("n", Bind.BIN).num("b", "85", "the background").bind("b", Bind.REFERENCE_BIN)
            .num("sigma_b", "6", "the background's error")
            .run((s, a) -> Hepstats.signalYield(a.d("n"), a.d("b"), a.d("sigma_b"))).call("signal_yield", "n", "b", "sigma_b=");
        add("sideband_subtraction", B, "Sideband subtraction",
            "The signal under a peak once the background measured in sidebands (scaled by alpha) is subtracted")
            .num("n_on", "150", "counted under the peak").num("n_off", "200", "counted in the sidebands")
            .num("alpha", "0.4", "the ratio of the widths").num("sigma_alpha", "0.02", "the error of alpha")
            .run((s, a) -> Hepstats.sidebandSubtraction(a.d("n_on"), a.d("n_off"), a.d("alpha"), a.d("sigma_alpha")))
            .call("sideband_subtraction", "n_on", "n_off", "alpha", "sigma_alpha=");
        add("ratio", B, "Ratio", "a / b and its error from the errors of a and b")
            .num("a", "40", "the numerator").num("ea", "6", "its error").num("b", "50", "the denominator").num("eb", "7", "its error")
            .run((s, a) -> Hepstats.ratio(a.d("a"), a.d("ea"), a.d("b"), a.d("eb"))).call("ratio", "a", "ea", "b", "eb");
        add("asymmetry", B, "Asymmetry", "(a - b) / (a + b) and its error")
            .num("a", "540", "the first").num("ea", "23", "its error").num("b", "460", "the second").num("eb", "21", "its error")
            .run((s, a) -> Hepstats.asymmetry(a.d("a"), a.d("ea"), a.d("b"), a.d("eb"))).call("asymmetry", "a", "ea", "b", "eb");
        add("asymmetry_counts", B, "Asymmetry of counts", "(a - b) / (a + b) of two counts, Poisson errors")
            .num("a", "540", "the first count").num("b", "460", "the second count")
            .run((s, a) -> Hepstats.asymmetryCounts(a.d("a"), a.d("b"))).call("asymmetry_counts", "a", "b");
        add("ratio_counts", B, "Ratio of counts", "n1 / n2 and its interval from the binomial split of the two counts")
            
            .num("n1", "30", "the first count").bind("n1", Bind.BIN).num("n2", "45", "the second count")
            .bind("n2", Bind.REFERENCE_BIN).num("cl", ONE, "the confidence level")
            .run((s, a) -> Hepstats.ratioCounts(a.d("n1"), a.d("n2"), a.d("cl"))).call("ratio_counts", "n1", "n2", "cl=");
        add("punzi", B, "Punzi figure of merit", "ε / (a/2 + √b): what to maximize when optimizing a search's selection")
            .num("efficiency", "0.3", "the signal efficiency").num("b", "12", "the background").num("a", "5", "the significance aimed at")
            .run((s, a) -> Hepstats.punzi(a.d("efficiency"), a.d("b"), a.d("a"))).call("punzi", "efficiency", "b", "a=");
    }

    // ---- significance ------------------------------------------------------------------------------------------------------

    private static void significance() {
        final Branch B = Branch.SIGNIFICANCE;
        add("z_sqrt_b", B, "s/√b", "The simplest significance, for a large background").num("s", "10", "the signal")
            .num("b", "50", "the background").run((s, a) -> Hepstats.zSqrtB(a.d("s"), a.d("b"))).call("z_sqrt_b", "s", "b");
        add("z_sqrt_sb", B, "s/√(s+b)", "The significance of the signal measured").num("s", "10", "the signal")
            .num("b", "50", "the background").run((s, a) -> Hepstats.zSqrtSb(a.d("s"), a.d("b"))).call("z_sqrt_sb", "s", "b");
        add("z_asimov", B, "Asimov significance", "The median discovery significance of s over b, with b's error when given")
            .num("s", "10", "the signal").num("b", "50", "the background").num("sigma_b", "0", "the background's error")
            .run((s, a) -> Hepstats.zAsimov(a.d("s"), a.d("b"), a.d("sigma_b"))).call("z_asimov", "s", "b", "sigma_b=");
        add("z_poisson", B, "Poisson significance", "The significance of n counted over a known background b. Under the"
                + " mouse, of its bin over the compared histogram's.")
            
            .num("n", "25", "the count").bind("n", Bind.BIN).num("b", "12", "the background").bind("b", Bind.REFERENCE_BIN)
            .run((s, a) -> Hepstats.zPoisson(a.d("n"), a.d("b"))).call("z_poisson", "n", "b");
        add("z_bi", B, "On/off significance", "The significance of n_on over n_off measured tau times longer (Z_Bi)")
            .num("n_on", "30", "counted on").num("n_off", "40", "counted off").num("tau", "2", "the off/on ratio")
            .run((s, a) -> Hepstats.zBi(a.d("n_on"), a.d("n_off"), a.d("tau"))).call("z_bi", "n_on", "n_off", "tau");
        add("z_bi_uncertain", B, "Significance over an uncertain background", "Z_Bi of n_on over b ± sigma_b")
            .num("n_on", "30", "counted").num("b", "18", "the background").num("sigma_b", "3", "its error")
            .run((s, a) -> Hepstats.zBiUncertain(a.d("n_on"), a.d("b"), a.d("sigma_b")))
            .call("z_bi_uncertain", "n_on", "b", "sigma_b");
        add("z_li_ma", B, "Li-Ma significance", "The on/off significance of gamma-ray astronomy")
            .num("n_on", "30", "counted on").num("n_off", "40", "counted off").num("alpha", "0.5", "the on/off exposure ratio")
            .run((s, a) -> Hepstats.zLiMa(a.d("n_on"), a.d("n_off"), a.d("alpha"))).call("z_li_ma", "n_on", "n_off", "alpha");
        add("z_from_llr", B, "Significance of a likelihood ratio", "Z and p of -2 Δln L for dof degrees of freedom")
            .num("delta2nll", "9", "-2 Δln L").num("dof", "1", "degrees of freedom")
            .run((s, a) -> Hepstats.zFromLlr(a.d("delta2nll"), a.d("dof"))).call("z_from_llr", "delta2nll", "dof=");
        add("global_p_trials", B, "Look-elsewhere: trials", "The global p-value of the smallest local one among independent trials")
            .num("p", "1e-4", "the local p-value").num("trials", "50", "the trials")
            .choice("method", "sidak", "how", "sidak", "bonferroni")
            .run((s, a) -> Hepstats.globalPTrials(a.d("p"), a.d("trials"), a.s("method")))
            .call("global_p_trials", "p", "trials", "method=");
        add("global_p_upcrossings", B, "Look-elsewhere: upcrossings",
            "The global significance of a local one from the upcrossings counted at a lower reference level")
            .num("z_local", "4", "the local significance").num("n_ref", "3", "upcrossings counted at z_ref")
            .num("z_ref", "1", "the reference level")
            .run((s, a) -> Hepstats.globalPUpcrossings(a.d("z_local"), a.d("n_ref"), a.d("z_ref")))
            .call("global_p_upcrossings", "z_local", "n_ref", "z_ref");
        add("combine_p_fisher", B, "Fisher's combination", "The combined p-value of independent p-values")
            .vec("ps", "0.01, 0.04, 0.2", "the p-values")
            .run((s, a) -> Hepstats.combinePFisher(a.v("ps"))).call("combine_p_fisher", "ps");
        add("combine_z_stouffer", B, "Stouffer's combination", "The combined significance of independent ones, weighted when asked")
            .vec("zs", "2.1, 1.5, 2.8", "the significances").vec("w", "", "their weights (blank: equal)")
            .run((s, a) -> Hepstats.combineZStouffer(a.v("zs"), a.v("w"))).call("combine_z_stouffer", "zs", "w=");
        add("signal_for_significance", B, "Signal for a significance", "The signal needed over b for a median significance z")
            .num("b", "50", "the background").num("z", "5", "the significance").num("sigma_b", "0", "the background's error")
            .run((s, a) -> Hepstats.signalForSignificance(a.d("b"), a.d("z"), a.d("sigma_b")))
            .call("signal_for_significance", "b", "z=", "sigma_b=");
        add("discovery_from_q0", B, "Discovery from q0", "Z = √q0 and its p-value, from the test statistic q0")
            .num("q0", "16", "the test statistic")
            .run((s, a) -> Hepstats.discoveryFromQ0(a.d("q0"))).call("discovery_from_q0", "q0");
        add("cls_asymptotic", B, "Asymptotic CLs", "CLs from q̃μ and its Asimov value q_A")
            .num("qtilde", "2.5", "the test statistic q̃μ").num("q_a", "4", "its value on the Asimov data")
            .run((s, a) -> Hepstats.clsAsymptotic(a.d("qtilde"), a.d("q_a"))).call("cls_asymptotic", "qtilde", "q_a");
    }

    // ---- efficiency --------------------------------------------------------------------------------------------------------

    private static void efficiency() {
        final Branch B = Branch.EFFICIENCY;
        add("efficiency", B, "Efficiency", "k / n and its interval: clopper_pearson (exact), wilson, jeffreys, agresti_coull,"
                + " wald, bayes, bayes_hpd, feldman_cousins, mid_p. Under the mouse, of the bin over the compared histogram's.")
            
            .num("k", "45", "passed").bind("k", Bind.BIN).num("n", "60", "in all").bind("n", Bind.REFERENCE_BIN)
            .num("cl", ONE, "the confidence level")
            .choice("method", "clopper_pearson", "how", "clopper_pearson", "wilson", "jeffreys", "agresti_coull", "wald",
                "bayes", "bayes_hpd", "feldman_cousins", "mid_p")
            .run((s, a) -> Hepstats.efficiency(a.d("k"), a.d("n"), a.d("cl"), a.s("method")))
            .call("efficiency", "k", "n", "cl=", "method=");
        add("feldman_cousins_binomial", B, "Feldman-Cousins efficiency", "The unified interval of an efficiency")
            .num("k", "45", "passed").num("n", "60", "in all").num("cl", ONE, "the confidence level")
            .run((s, a) -> Hepstats.feldmanCousinsBinomial(a.d("k"), a.d("n"), a.d("cl")))
            .call("feldman_cousins_binomial", "k", "n", "cl=");
        add("efficiency_weighted", B, "Efficiency of weighted events", "The efficiency and its error from sums of weights")
            .num("sw_pass", "41.5", "Σw of those passing").num("sw2_pass", "30.2", "Σw² of those passing")
            .num("sw_total", "58", "Σw of all").num("sw2_total", "44.7", "Σw² of all")
            .run((s, a) -> Hepstats.efficiencyWeighted(a.d("sw_pass"), a.d("sw2_pass"), a.d("sw_total"), a.d("sw2_total")))
            .call("efficiency_weighted", "sw_pass", "sw2_pass", "sw_total", "sw2_total");
    }

    // ---- combination ---------------------------------------------------------------------------------------------------------

    private static double[] ys(Sample s, Args a, String name) {
        return s.has(Kind.POINTS) ? s.pointsY() : a.v(name);
    }

    private static double[] eys(Sample s, Args a, String name) {
        if (s.has(Kind.POINTS)) {
            if (s.pointsEy() == null) {
                throw new IllegalArgumentException("the points need errors in y");
            }
            return s.pointsEy();
        }
        return a.v(name);
    }

    private static void combination() {
        final Branch B = Branch.COMBINATION;
        add("weighted_average", B, "Weighted average",
            "The average of measurements weighted by 1/σ², its error, χ² and p-value; of the points' y ± σ on a plot")
            .on(Kind.POINTS).orNumbers().vec("x", "10.2, 9.8, 10.5", "the measurements").vec("sigma", "0.3, 0.4, 0.5", "their errors")
            .run((s, a) -> Hepstats.weightedAverage(ys(s, a, "x"), eys(s, a, "sigma")))
            .call("weighted_average", "x|$py", "sigma|$pey");
        add("scaled_average", B, "Scaled average", "The weighted average, its error scaled by √(χ²/ndf) when it exceeds 1")
            .on(Kind.POINTS).orNumbers().vec("x", "10.2, 9.8, 10.9", "the measurements").vec("sigma", "0.3, 0.2, 0.3", "their errors")
            .run((s, a) -> Hepstats.scaledAverage(ys(s, a, "x"), eys(s, a, "sigma")))
            .call("scaled_average", "x|$py", "sigma|$pey");
        add("blue", B, "Correlated combination (BLUE)", "The best linear unbiased combination of correlated measurements")
            .vec("x", "10.2, 9.8", "the measurements").mat("cov", "0.09 0.03; 0.03 0.16", "their covariance")
            .run((s, a) -> Hepstats.blue(a.v("x"), a.m("cov"))).call("blue", "x", "cov");
        add("quadrature", B, "Sum in quadrature", "√(Σ σ²) of independent errors").vec("errors", "0.3, 0.4, 1.2", "the errors")
            .run((s, a) -> Hepstats.quadrature(a.v("errors")))
            .code((w, s, a) -> w.result(w.spread("quadrature", a.v("errors"))));
        add("symmetrize", B, "Symmetrize an error", "The shift and the symmetric error of +plus -minus")
            .num("plus", "0.5", "the upper error").num("minus", "0.3", "the lower error")
            .run((s, a) -> Hepstats.symmetrize(a.d("plus"), a.d("minus"))).call("symmetrize", "plus", "minus");
        add("systematic_from_variations", B, "Systematic from variations",
            "The total systematic error of up and down variations: each source's largest shifts in quadrature")
            .num("nominal", "10", "the nominal value").vec("ups", "10.3, 10.1, 9.9", "the up variations")
            .vec("downs", "9.8, 9.95, 10.2", "the down variations")
            .run((s, a) -> Hepstats.systematicFromVariations(a.d("nominal"), a.v("ups"), a.v("downs")))
            .call("systematic_from_variations", "nominal", "ups", "downs");
        add("envelope", B, "Envelope", "The envelope of variations around a nominal value")
            .num("nominal", "10", "the nominal value").vec("variations", "10.3, 9.7, 10.1, 9.9, 10.4", "the variations")
            .run((s, a) -> Hepstats.envelope(a.d("nominal"), a.v("variations"))).call("envelope", "nominal", "variations");
        add("combine_asymmetric", B, "Combine asymmetric errors", "The upper and lower errors summed in quadrature")
            .vec("plus", "0.3, 0.2, 0.5", "the upper errors").vec("minus", "0.2, 0.25, 0.4", "the lower errors")
            .run((s, a) -> Hepstats.combineAsymmetric(a.v("plus"), a.v("minus"))).call("combine_asymmetric", "plus", "minus");
        add("pull", B, "Pull", "(x - x0) / σ").num("x", "10.6", "the value").num("x0", "10", "the expected").num("sigma", "0.3", "the error")
            .run((s, a) -> Hepstats.pull(a.d("x"), a.d("x0"), a.d("sigma"))).call("pull", "x", "x0", "sigma");
        add("cov_from_corr", B, "Covariance from correlations", "The covariance matrix of errors and their correlations")
            .vec("errors", "0.3, 0.4", "the errors").mat("corr", "1 0.25; 0.25 1", "the correlation matrix")
            .run((s, a) -> Hepstats.covFromCorr(a.v("errors"), a.m("corr"))).call("cov_from_corr", "errors", "corr");
        add("corr_from_cov", B, "Correlations from a covariance", "The correlation matrix of a covariance matrix")
            .mat("cov", "0.09 0.03; 0.03 0.16", "the covariance")
            .run((s, a) -> Hepstats.corrFromCov(a.m("cov"))).call("corr_from_cov", "cov");
        add("error_ellipse", B, "Error ellipse", "The half axes and the angle of the ellipse of two parameters at cl"
                + " (0.3935: the 1σ contour in two dimensions)")
            .mat("cov", "0.09 0.03; 0.03 0.16", "the covariance").integer("i", "0", "the first parameter, from 0")
            .integer("j", "1", "the second parameter, from 0").num("cl", "0.3934693402873666", "the coverage")
            .run((s, a) -> Hepstats.errorEllipse(a.m("cov"), a.i("i"), a.i("j"), a.d("cl")))
            .code((w, s, a) -> w.result(w.raw(w.hs("error_ellipse"), w.p("cov"), w.kw("i", w.idx(a.i("i"))),
                w.kw("j", w.idx(a.i("j"))), w.kw("cl", w.p("cl")))));
        add("delta_chi2", B, "Δχ² of a confidence region", "The Δχ² (twice Δln L) bounding a region of cl in dof dimensions")
            .num("cl", ONE, "the confidence level").num("dof", "1", "the dimensions")
            .run((s, a) -> Hepstats.deltaChi2(a.d("cl"), a.d("dof"))).call("delta_chi2", "cl=", "dof=");
    }

    // ---- goodness of fit --------------------------------------------------------------------------------------------------

    private static Expr cdf(Sample s, Args a) {
        return a.blank("cdf") ? null : a.f("cdf", List.of("x"));
    }

    private static double[] residuals(Sample s, int degree) {
        final Hepstats.PolyFit f = Hepstats.polyfit(s.pointsX(), s.pointsY(), s.pointsEy(), degree);
        final double[] r = new double[s.pointsX().length];
        for (int i = 0; i < r.length; i++) {
            double y = 0;
            for (int k = 0; k < f.params().length; k++) {
                y += f.params()[k] * Math.pow(s.pointsX()[i], k);
            }
            r[i] = s.pointsY()[i] - y;
        }
        return r;
    }

    private static void goodness() {
        final Branch B = Branch.GOODNESS;
        add("chi2_test", B, "χ² test", "The χ² of observed counts against expected ones (pearson, neyman, poisson, errors),"
                + " its degrees of freedom and p-value; of a histogram against the compared one")
            .on(Kind.HISTOGRAM).against().orNumbers()
            .vec("observed", "12, 18, 25, 16, 9", "the counts").vec("expected", "10, 20, 22, 18, 10", "the expected counts")
            .choice("method", "pearson", "how", "pearson", "neyman", "poisson", "errors").integer("nfit", "0", "parameters fitted")
            .run((s, a) -> s.has(Kind.HISTOGRAM) && s.reference != null && s.reference.has(Kind.HISTOGRAM)
                ? Hepstats.chi2Test(s.counts(), s.reference.counts(), s.errors(), a.s("method"), a.i("nfit"))
                : Hepstats.chi2Test(a.v("observed"), a.v("expected"), null, a.s("method"), a.i("nfit")))
            .call("chi2_test", "observed|$counts", "expected|$counts2", "errors:$errors", "method=", "nfit=");
        add("chi2_cov", B, "χ² with correlations", "The χ² of data against a prediction with their covariance")
            .vec("data", "1.2, 0.9, 1.1", "the data").vec("prediction", "1, 1, 1", "the prediction")
            .mat("cov", "0.04 0.01 0; 0.01 0.04 0.01; 0 0.01 0.04", "the covariance")
            .run((s, a) -> Hepstats.chi2Cov(a.v("data"), a.v("prediction"), a.m("cov"))).call("chi2_cov", "data", "prediction", "cov");
        add("chi2_two_hist", B, "χ² of two histograms", "Whether two histograms of counts come from the same distribution,"
                + " whatever their normalizations")
            .on(Kind.HISTOGRAM).against()
            .run((s, a) -> Hepstats.chi2TwoHist(s.counts(), s.reference.counts())).call("chi2_two_hist", "$counts", "$counts2");
        add("chi2_two_hist_weighted", B, "χ² of two weighted histograms", "The same for histograms of weighted events")
            .on(Kind.HISTOGRAM).against()
            .run((s, a) -> Hepstats.chi2TwoHistWeighted(s.counts(), errorsOf(s), s.reference.counts(), errorsOf(s.reference)))
            .code((w, s, a) -> w.result(w.call("chi2_two_hist_weighted", "$counts", "@" + w.errorsOf("errors", s),
                "$counts2", "@" + w.errorsOf("errors2", s.reference))));
        add("ks_test", B, "Kolmogorov-Smirnov test", "Whether the values follow a distribution (blank: a Gaussian of their"
                + " mean and σ)")
            .on(Kind.VALUES).formula("cdf", "", "the cumulative distribution of x (blank: Gaussian)")
            .run((s, a) -> Hepstats.ksTest(s.values(), cdfOf(s, a))).code((w, s, a) -> w.result(w.raw(w.hs("ks_test"),
                w.data("x"), cdfCode(w, s, a))));
        add("ks_2samp", B, "Two-sample Kolmogorov-Smirnov", "Whether two sets of values come from the same distribution")
            .on(Kind.VALUES).against().run((s, a) -> Hepstats.ks2samp(s.values(), s.reference.values())).call("ks_2samp", "$x", "$x2");
        add("ad_test", B, "Anderson-Darling test", "Like Kolmogorov-Smirnov, more sensitive in the tails")
            .on(Kind.VALUES).formula("cdf", "", "the cumulative distribution of x (blank: Gaussian)")
            .run((s, a) -> Hepstats.adTest(s.values(), cdfOf(s, a))).code((w, s, a) -> w.result(w.raw(w.hs("ad_test"),
                w.data("x"), cdfCode(w, s, a))));
        add("runs_test", B, "Runs test", "Whether the residuals of a polynomial fit to the points change sign too seldom"
                + " (a wrong shape the χ² misses)")
            .on(Kind.POINTS).orNumbers().integer("degree", "1", "the degree of the fit")
            .vec("residuals", "0.3, 0.5, 0.2, -0.1, -0.4, -0.2, 0.1, 0.4", "residuals (without points)")
            .run((s, a) -> Hepstats.runsTest(s.has(Kind.POINTS) ? residuals(s, a.i("degree")) : a.v("residuals")))
            .code((w, s, a) -> {
                if (s.has(Kind.POINTS)) {
                    w.residuals(a.i("degree"));
                    w.result(w.raw(w.hs("runs_test"), w.name("res")));
                } else {
                    w.result(w.call("runs_test", "residuals"));
                }
            });
        add("pull_summary", B, "Pulls", "The mean and width of the pulls (observed - expected) / σ, which should be 0 and 1;"
                + " of a histogram against the compared one")
            .on(Kind.HISTOGRAM).against().orNumbers()
            .vec("observed", "12, 18, 25, 16, 9", "the values").vec("expected", "10, 20, 22, 18, 10", "the expected values")
            .vec("errors", "", "their errors (blank: √expected)")
            .run((s, a) -> s.has(Kind.HISTOGRAM) && s.reference != null && s.reference.has(Kind.HISTOGRAM)
                ? Hepstats.pullSummary(s.counts(), s.reference.counts(), s.errors())
                : Hepstats.pullSummary(a.v("observed"), a.v("expected"), a.v("errors")))
            .call("pull_summary", "observed|$counts", "expected|$counts2", "errors|$errors");
    }

    private static double[] errorsOf(Sample s) {
        if (s.errors() != null) {
            return s.errors();
        }
        final double[] e = new double[s.counts().length];
        for (int i = 0; i < e.length; i++) {
            e[i] = Math.sqrt(Math.max(0, s.counts()[i]));
        }
        return e;
    }

    /** The cumulative distribution a test compares with: the formula given, or a Gaussian of the values' mean and σ. */
    private static java.util.function.DoubleUnaryOperator cdfOf(Sample s, Args a) {
        final Expr f = cdf(s, a);
        if (f != null) {
            return x -> f.at(x, null);
        }
        final double m = Hepstats.mean(s.values()).value();
        final double sd = Hepstats.std(s.values()).value();
        return t -> Hepstats.normCdf((t - m) / sd);
    }

    private static String cdfCode(HepstatsCode.Writer w, Sample s, Args a) {
        final Expr f = cdf(s, a);
        if (f != null) {
            return w.f1(f);
        }
        return w.normalCdf(Hepstats.mean(s.values()).value(), Hepstats.std(s.values()).value());
    }

    // ---- resampling --------------------------------------------------------------------------------------------------------

    /** A statistic of a sample, by name, as the resampling entries compute it. */
    static ToDoubleFunction<double[]> statistic(String name) {
        return switch (name) {
            case "mean" -> x -> Hepstats.mean(x).value();
            case "median" -> x -> Hepstats.median(x).value();
            case "std" -> x -> Hepstats.std(x).value();
            case "rms" -> x -> Hepstats.rms(x).value();
            case "skewness" -> x -> Hepstats.skewness(x).value();
            case "kurtosis" -> x -> Hepstats.kurtosis(x).value();
            case "iqr" -> Hepstats::iqr;
            case "mad" -> Hepstats::mad;
            case "sigma_eff" -> x -> Hepstats.sigmaEff(x, Hepstats.ONE_SIGMA).width();
            case "trimmed_mean" -> x -> Hepstats.trimmedMean(x, 0.1).value();
            default -> throw new IllegalArgumentException("no statistic " + name + " (" + String.join(", ", STATISTICS) + ")");
        };
    }

    private static void resampling() {
        final Branch B = Branch.RESAMPLING;
        add("bootstrap", B, "Bootstrap", "The error, interval and bias of any statistic from resampling the values")
            .on(Kind.VALUES, Kind.POINTS).choice("statistic", "median", "the statistic", STATISTICS)
            .integer("n", "1000", "resamplings").integer("seed", "1", "the seed").num("cl", ONE, "the confidence level").slow()
            .run((s, a) -> Hepstats.bootstrap(s.values(), statistic(a.s("statistic")), a.i("n"), (long) a.d("seed"), a.d("cl")))
            .code((w, s, a) -> w.result(w.raw(w.hs("bootstrap"), w.data(s.has(Kind.VALUES) ? "x" : "py"),
                w.statistic(a.s("statistic")), w.kw("n", w.p("n")), w.kw("seed", w.p("seed")), w.kw("cl", w.p("cl")))));
        add("jackknife", B, "Jackknife", "The bias and error of any statistic from leaving each value out in turn")
            .on(Kind.VALUES, Kind.POINTS).choice("statistic", "median", "the statistic", STATISTICS).slow()
            .run((s, a) -> Hepstats.jackknife(s.values(), statistic(a.s("statistic"))))
            .code((w, s, a) -> w.result(w.raw(w.hs("jackknife"), w.data(s.has(Kind.VALUES) ? "x" : "py"),
                w.statistic(a.s("statistic")))));
    }

    // ---- fits ----------------------------------------------------------------------------------------------------------------

    private static double[] nllStart(Sample s, Args a) {
        if (!a.blank("p0")) {
            return a.v("p0");
        }
        return new double[] {Hepstats.mean(s.values()).value(), Hepstats.std(s.values()).value()};
    }

    private static double[] poissonStart(Sample s, Args a) {
        if (!a.blank("p0")) {
            return a.v("p0");
        }
        return new double[] {Hepstats.histIntegral(s.counts(), null).value(),
            Hepstats.histMean(s.edges(), s.counts(), null).value(), Hepstats.histStd(s.edges(), s.counts(), null).value()};
    }

    private static double[] bandPoints(Sample s, Args a) {
        if (!a.blank("xs")) {
            return a.v("xs");
        }
        final double[] x = s.has(Kind.POINTS) ? s.pointsX() : a.v("x");
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (double t : x) {
            lo = Math.min(lo, t);
            hi = Math.max(hi, t);
        }
        return new double[] {lo, 0.5 * (lo + hi), hi};
    }

    private static void fits() {
        final Branch B = Branch.FITS;
        add("polyfit", B, "Polynomial fit", "A least-squares polynomial through the points, its parameters' errors and"
                + " covariance, χ² and p-value")
            .on(Kind.POINTS).integer("degree", "1", "the degree")
            .run((s, a) -> Hepstats.polyfit(s.pointsX(), s.pointsY(), s.pointsEy(), a.i("degree")))
            .call("polyfit", "$px", "$py", "ey:$pey", "degree=");
        add("curve_fit", B, "Least-squares fit", "Any model y(x; p0, p1...) fitted to the points: parameters, errors, χ²")
            .on(Kind.POINTS).formula("model", "p0 + p1*x", "the model of x and p0, p1...").vec("p0", "1, 0.5", "the start")
            .run((s, a) -> Hepstats.curveFit(a.f("model", List.of("x"))::at, s.pointsX(), s.pointsY(), s.pointsEy(), a.v("p0")))
            .code((w, s, a) -> w.result(w.raw(w.hs("curve_fit"), w.model(a.f("model", List.of("x"))), w.data("px"),
                w.data("py"), w.dataOrNone("pey"), w.p("p0"))));
        add("nll_fit", B, "Unbinned likelihood fit", "A normalized density pdf(x; p) fitted to the values by maximum"
                + " likelihood (blank start: their mean and σ)")
            .on(Kind.VALUES).formula("pdf", "norm_pdf((x - p0) / p1) / p1", "the density of x and p0, p1...")
            .vec("p0", "", "the start (blank: mean, σ)")
            .run((s, a) -> Hepstats.nllFit(a.f("pdf", List.of("x"))::at, s.values(), nllStart(s, a)))
            .code((w, s, a) -> w.result(w.raw(w.hs("nll_fit"), w.model(a.f("pdf", List.of("x"))), w.data("x"),
                w.vec(nllStart(s, a)))));
        add("poisson_fit", B, "Binned likelihood fit", "A density of events per unit of x fitted to a histogram by Poisson"
                + " likelihood, with its χ² (blank start: integral, mean, σ)")
            .on(Kind.HISTOGRAM).formula("model", "p0 * norm_pdf((x - p1) / p2) / p2", "events per unit of x")
            .vec("p0", "", "the start (blank: integral, mean, σ)").slow()
            .run((s, a) -> Hepstats.poissonFit(a.f("model", List.of("x"))::at, s.edges(), s.counts(), poissonStart(s, a)))
            .code((w, s, a) -> w.result(w.raw(w.hs("poisson_fit"), w.model(a.f("model", List.of("x"))), w.data("edges"),
                w.data("counts"), w.vec(poissonStart(s, a)))));
        add("minimize", B, "Minimize", "The minimum of a function of several variables, with the errors from its curvature"
                + " (errordef 1 for a χ², 0.5 for -ln L)")
            .formula("f", "(1 - x)^2 + 100*(y - x^2)^2", "the function").names("vars", "x, y", "its variables")
            .vec("x0", "-1, 1", "the start").num("errordef", "1", "the rise of f defining 1σ")
            .run((s, a) -> {
                final Expr f = a.f("f", a.names("vars"));
                return Hepstats.minimize(v -> f.eval(v, null), a.v("x0"), a.d("errordef"));
            })
            .code((w, s, a) -> w.result(w.raw(w.hs("minimize"), w.fv(a.f("f", a.names("vars"))), w.p("x0"),
                w.kw("errordef", w.p("errordef")))));
        add("hesse", B, "Hesse errors", "The covariance of the variables from the second derivatives of f at a point")
            .formula("f", "((x - 1)/0.5)^2 + ((y - 2)/0.2)^2 + (x - 1)*(y - 2)", "the function")
            .names("vars", "x, y", "its variables").vec("x", "1, 2", "the point").num("errordef", "1", "the rise of f defining 1σ")
            .run((s, a) -> {
                final Expr f = a.f("f", a.names("vars"));
                return Hepstats.hesse(v -> f.eval(v, null), a.v("x"), a.d("errordef"));
            })
            .code((w, s, a) -> w.result(w.raw(w.hs("hesse"), w.fv(a.f("f", a.names("vars"))), w.p("x"),
                w.kw("errordef", w.p("errordef")))));
        add("minos", B, "Minos errors", "The asymmetric errors of a variable at the minimum, where f rises by errordef")
            .formula("f", "((x - 1)/0.5)^2 + ((y - 2)/0.2)^2 + 0.3*(x - 1)^3", "the function")
            .names("vars", "x, y", "its variables").vec("x0", "0, 0", "the start")
            .integer("i", "0", "the variable, from 0").num("errordef", "1", "the rise of f defining 1σ")
            .run((s, a) -> {
                final Expr f = a.f("f", a.names("vars"));
                final ToDoubleFunction<double[]> g = v -> f.eval(v, null);
                return Hepstats.minos(g, Hepstats.minimize(g, a.v("x0"), a.d("errordef")), a.i("i"), a.d("errordef"));
            })
            .code((w, s, a) -> {
                w.let(w.name("f"), w.fv(a.f("f", a.names("vars"))));
                w.let(w.name("fit"), w.raw(w.hs("minimize"), w.name("f"), w.p("x0"), w.kw("errordef", w.p("errordef"))));
                w.result(w.raw(w.hs("minos"), w.name("f"), w.name("fit"), w.idx(a.i("i")), w.kw("errordef", w.p("errordef"))));
            });
        add("profile", B, "Profile", "f minimized over the other variables at each value of one: the profile likelihood")
            .formula("f", "((x - 1)/0.5)^2 + ((y - 2)/0.2)^2 + (x - 1)*(y - 2)", "the function")
            .names("vars", "x, y", "its variables").vec("x0", "0, 0", "the start").integer("i", "0", "the variable, from 0")
            .vec("values", "0, 0.5, 1, 1.5, 2", "its values").num("errordef", "1", "the rise of f defining 1σ")
            .run((s, a) -> {
                final Expr f = a.f("f", a.names("vars"));
                final ToDoubleFunction<double[]> g = v -> f.eval(v, null);
                return Hepstats.profile(g, Hepstats.minimize(g, a.v("x0"), a.d("errordef")), a.i("i"), a.v("values"),
                    a.d("errordef"));
            })
            .code((w, s, a) -> {
                w.let(w.name("f"), w.fv(a.f("f", a.names("vars"))));
                w.let(w.name("fit"), w.raw(w.hs("minimize"), w.name("f"), w.p("x0"), w.kw("errordef", w.p("errordef"))));
                w.result(w.raw(w.hs("profile"), w.name("f"), w.name("fit"), w.idx(a.i("i")), w.p("values"),
                    w.kw("errordef", w.p("errordef"))));
            });
        add("fit_band", B, "Error band of a fit", "A model fitted to the points, and its value and error at chosen x"
                + " (blank: the ends and the middle)")
            .on(Kind.POINTS).formula("model", "p0 + p1*x", "the model of x and p0, p1...").vec("p0", "1, 0.5", "the start")
            .vec("xs", "", "where (blank: the ends and the middle)")
            .run((s, a) -> {
                final Expr m = a.f("model", List.of("x"));
                final Fitter.Fit fit = Hepstats.curveFit(m::at, s.pointsX(), s.pointsY(), s.pointsEy(), a.v("p0"));
                return Hepstats.fitBand(m::at, bandPoints(s, a), fit.params(), fit.cov());
            })
            .code((w, s, a) -> {
                w.let(w.name("model"), w.model(a.f("model", List.of("x"))));
                w.let(w.name("fit"), w.raw(w.hs("curve_fit"), w.name("model"), w.data("px"), w.data("py"), w.dataOrNone("pey"),
                    w.p("p0")));
                w.result(w.raw(w.hs("fit_band"), w.name("model"), w.vec(bandPoints(s, a)), w.member(w.name("fit"), "params"),
                    w.member(w.name("fit"), "cov")));
            });
        add("calorimeter_resolution", B, "Calorimeter resolution", "σ/E = a/√E ⊕ b/E ⊕ c fitted to measurements")
            .vec("energy", "10, 20, 50, 100, 200", "the energies").vec("rel_sigma", "0.035, 0.026, 0.018, 0.014, 0.011", "σ/E")
            .vec("rel_sigma_error", "0.002, 0.0015, 0.001, 0.0008, 0.0006", "the errors of σ/E")
            .run((s, a) -> Hepstats.calorimeterResolution(a.v("energy"), a.v("rel_sigma"), a.v("rel_sigma_error")))
            .call("calorimeter_resolution", "energy", "rel_sigma", "rel_sigma_error");
    }

    // ---- counting experiments --------------------------------------------------------------------------------------------

    private static Entry channels(Entry e) {
        return e.vec("n", "12, 9", "counted in each channel").vec("s", "4, 3", "the signal expected")
            .vec("b", "6, 5", "the background expected").vec("sigma_b", "1, 0.8", "the backgrounds' errors (blank: exact)");
    }

    private static void likelihood() {
        final Branch B = Branch.LIKELIHOOD;
        final String m = "the signal strength";
        channels(add("profile_nll", B, "Profile -ln L", "-ln L at a signal strength μ, the background terms profiled")
            .num("mu", "1", m))
            .run((s, a) -> Hepstats.profileNll(a.d("mu"), a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b")))
            .call("profile_nll", "mu", "n", "s", "b", "sigma_b=");
        channels(add("fit_mu", B, "Signal strength", "The fitted μ and its error"))
            .run((s, a) -> Hepstats.fitMu(a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b"))).call("fit_mu", "n", "s", "b", "sigma_b=");
        channels(add("q0", B, "Discovery test statistic", "q0 = -2 ln λ(0)"))
            .run((s, a) -> Hepstats.q0(a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b"))).call("q0", "n", "s", "b", "sigma_b=");
        channels(add("qmu", B, "Limit test statistic", "qμ = -2 ln λ(μ), zero above the fitted μ").num("mu", "1", m))
            .run((s, a) -> Hepstats.qmu(a.d("mu"), a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b")))
            .call("qmu", "mu", "n", "s", "b", "sigma_b=");
        channels(add("qmu_tilde", B, "Bounded limit test statistic", "q̃μ, with the fitted μ held at zero or more")
            .num("mu", "1", m))
            .run((s, a) -> Hepstats.qmuTilde(a.d("mu"), a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b")))
            .call("qmu_tilde", "mu", "n", "s", "b", "sigma_b=");
        channels(add("discovery", B, "Discovery significance", "The significance of the observed counts against the background alone"))
            .run((s, a) -> Hepstats.discovery(a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b"))).call("discovery", "n", "s", "b", "sigma_b=");
        add("discovery_expected", B, "Expected discovery significance", "The median significance expected if the signal is there")
            .vec("s", "4, 3", "the signal expected").vec("b", "6, 5", "the background expected")
            .vec("sigma_b", "1, 0.8", "the backgrounds' errors (blank: exact)")
            .run((s, a) -> Hepstats.discoveryExpected(a.v("s"), a.v("b"), a.v("sigma_b")))
            .call("discovery_expected", "s", "b", "sigma_b=");
        channels(add("cls", B, "CLs", "CLs at μ (asymptotic), with the expected band").num("mu", "1", m))
            .run((s, a) -> Hepstats.cls(a.d("mu"), a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b")))
            .call("cls", "mu", "n", "s", "b", "sigma_b=");
        channels(add("upper_limit_cls", B, "CLs upper limit", "The upper limit on μ (asymptotic CLs), observed and expected"))
            .num("cl", "0.95", "the confidence level")
            .run((s, a) -> Hepstats.upperLimitCls(a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b"), a.d("cl")))
            .call("upper_limit_cls", "n", "s", "b", "sigma_b=", "cl=");
        channels(add("mu_interval", B, "Interval of μ", "The profile-likelihood interval of the signal strength"))
            .num("cl", ONE, "the confidence level")
            .run((s, a) -> Hepstats.muInterval(a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b"), a.d("cl")))
            .call("mu_interval", "n", "s", "b", "sigma_b=", "cl=");
        channels(add("cls_toys", B, "CLs from toys", "CLs at μ from pseudo-experiments rather than asymptotic formulas")
            .num("mu", "1", m)).integer("ntoys", "1000", "pseudo-experiments").integer("seed", "1", "the seed").slow()
            .run((s, a) -> Hepstats.clsToys(a.d("mu"), a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b"), a.i("ntoys"), (long) a.d("seed")))
            .call("cls_toys", "mu", "n", "s", "b", "sigma_b=", "ntoys=", "seed=");
        channels(add("discovery_toys", B, "Discovery from toys", "The discovery significance from pseudo-experiments"))
            .integer("ntoys", "1000", "pseudo-experiments").integer("seed", "1", "the seed").slow()
            .run((s, a) -> Hepstats.discoveryToys(a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b"), a.i("ntoys"), (long) a.d("seed")))
            .call("discovery_toys", "n", "s", "b", "sigma_b=", "ntoys=", "seed=");
        channels(add("upper_limit_toys", B, "Upper limit from toys", "The CLs upper limit on μ from pseudo-experiments"))
            .num("cl", "0.95", "the confidence level").integer("ntoys", "200", "pseudo-experiments")
            .integer("seed", "1", "the seed").slow()
            .run((s, a) -> Hepstats.upperLimitToys(a.v("n"), a.v("s"), a.v("b"), a.v("sigma_b"), a.d("cl"), a.i("ntoys"),
                (long) a.d("seed")))
            .call("upper_limit_toys", "n", "s", "b", "sigma_b=", "cl=", "ntoys=", "seed=");
        add("asimov", B, "Asimov data", "The counts expected at μ: μ s + b").vec("s", "4, 3", "the signal")
            .vec("b", "6, 5", "the background").num("mu", "0", m)
            .run((s, a) -> Hepstats.asimov(a.v("s"), a.v("b"), a.d("mu"))).call("asimov", "s", "b", "mu=");
    }

    // ---- PDF uncertainties and sWeights ------------------------------------------------------------------------------------

    private static void pdf() {
        final Branch B = Branch.PDF;
        add("pdf_hessian_symmetric", B, "Hessian PDF error (symmetric)", "The PDF uncertainty of eigenvector pairs X1+, X1-, X2+..."
                + " as ½ √Σ (X+ - X-)²")
            .vec("values", "1.02, 0.98, 1.01, 0.99, 1.03, 0.975", "the members' values, in pairs")
            .run((s, a) -> Hepstats.pdfHessianSymmetric(a.v("values"))).call("pdf_hessian_symmetric", "values");
        add("pdf_hessian_asymmetric", B, "Hessian PDF error (asymmetric)", "The upper and lower PDF uncertainties around the"
                + " central member")
            .num("central", "1", "the central member's value").vec("values", "1.02, 0.98, 1.01, 0.99, 1.03, 0.975", "the pairs")
            .run((s, a) -> Hepstats.pdfHessianAsymmetric(a.d("central"), a.v("values")))
            .call("pdf_hessian_asymmetric", "central", "values");
        add("pdf_replicas", B, "Replica PDF error", "The mean, σ and central interval of Monte Carlo replicas; of the values"
                + " on a plot")
            .on(Kind.VALUES).orNumbers().vec("values", "1.01, 0.97, 1.03, 0.99, 1.02, 0.98, 1.0, 1.04", "the replicas' values")
            .num("cl", ONE, "the confidence level")
            .run((s, a) -> Hepstats.pdfReplicas(s.has(Kind.VALUES) ? s.values() : a.v("values"), a.d("cl")))
            .call("pdf_replicas", "values|$x", "cl=");
        add("sweights", B, "sWeights", "The weights unfolding each species from a fit of their densities: pdf[e][k] the"
                + " normalized density of species k at event e, and the fitted yields")
            .mat("pdf", "0.8 0.1; 0.3 0.6; 0.5 0.4; 0.1 0.9; 0.7 0.2", "the densities, one row per event")
            .vec("yields", "2.6, 2.4", "the fitted yields")
            .run((s, a) -> Hepstats.sweights(a.m("pdf"), a.v("yields"))).call("sweights", "pdf", "yields");
    }
}
