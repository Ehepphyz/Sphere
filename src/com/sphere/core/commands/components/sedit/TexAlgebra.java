package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.sedit.TexCheck.Fix;
import com.sphere.core.commands.components.sedit.TexCheck.Level;
import com.sphere.core.commands.components.sedit.TexCheck.Problem;
import com.sphere.core.commands.components.sedit.TexModel.Edit;
import com.sphere.core.commands.components.sedit.TexModel.Source;
import com.sphere.core.commands.components.sedit.TexModel.Zone;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Checks calculations as a reader with a pencil does. In a = b = c, and in the lines of an align that go on with =,
 * b and c are two writings of one value: both are worked out at a few points of their letters, in complex numbers so
 * that a root of a negative and i are values too, and a step whose two sides do not agree is said, with the values
 * that show it. A step that brings in letters the side before did not have uses a relation stated elsewhere (E² = p² +
 * m², a definition): it is left alone, as is a lone a = b, which may be an equation to solve. Units are values as well:
 * 125 GeV = 0.125 TeV holds, 125 GeV = 1.25 TeV does not, and a number written is allowed the rounding of its last
 * digit. What this reader does not know (a sum, an integral, a derivative, ±, a sign of its own) leaves the formula
 * unchecked: it says nothing rather than something wrong.
 */
final class TexAlgebra {

    private TexAlgebra() {
    }

    // ------------------------------------------------------------------
    // What is said
    // ------------------------------------------------------------------

    /** The faults of a document, and the formulas whose steps all hold, by file and line. */
    private record Result(List<Problem> problems, List<StatCheck.Insight> insights) {
    }

    /** One reading of a document serves the rules and the notes beside the lines. */
    private static final Map<TexModel, Result> READ = Collections.synchronizedMap(new WeakHashMap<>());

    /** The steps that do not hold. Plain arithmetic StatCheck has worked out already is not said twice. */
    static void check(TexModel m, List<Problem> out) {
        for (Problem p : of(m).problems) {
            boolean said = false;
            for (Problem q : out) {
                said |= q.code().equals("sum") && q.file().equals(p.file()) && q.from() < p.to() && p.from() < q.to();
            }
            if (!said) {
                out.add(p);
            }
        }
    }

    /** The formulas of a file whose steps all hold: "✓" at their last line. */
    static List<StatCheck.Insight> insights(TexModel m, Path file) {
        final List<StatCheck.Insight> out = new ArrayList<>();
        for (StatCheck.Insight i : of(m).insights) {
            if (i.file().equals(file)) {
                out.add(i);
            }
        }
        return out;
    }

    private static Result of(TexModel m) {
        Result r = READ.get(m);
        if (r == null) {
            r = read(m);
            READ.put(m, r);
        }
        return r;
    }

    /** The formulas a calculation is written in. */
    private static final Set<String> MATHS = Set.of("$", "$$", "\\[", "\\(", "equation", "displaymath", "math", "align", "flalign", "alignat",
        "eqnarray", "gather", "multline", "dmath");

    private static Result read(TexModel m) {
        final List<Problem> problems = new ArrayList<>();
        final List<StatCheck.Insight> insights = new ArrayList<>();
        int n = 0;
        for (Zone z : m.zones) {
            final Source s = m.source(z.file());
            final String env = z.env().replace("*", "");
            if (++n > 5000 || s == null || !MATHS.contains(env) || z.to() <= z.from() || z.to() > s.text.length() || z.to() - z.from() > 20_000) {
                continue;
            }
            final List<Chain> chains;
            try {
                chains = chains(m, s, z, env);
            } catch (RuntimeException | StackOverflowError e) {
                continue;
            }
            int good = 0, bad = 0;
            for (Chain c : chains) {
                for (int k = 0; k < c.rels.size() && k + 1 < c.members.size(); k++) {
                    final Tok rel = c.rels.get(k);
                    // a lone a = b may be an equation to solve; in a = b = c, a = b starts a calculation
                    if (!rel.s.equals("=") && !rel.s.equals("≈") || k == 0 && c.members.size() < 3 && !rel.s.equals("≈")) {
                        continue;
                    }
                    final Problem p;
                    try {
                        p = step(s, c.members.get(k), rel, c.members.get(k + 1));
                    } catch (RuntimeException | StackOverflowError e) {
                        continue;
                    }
                    if (p == HOLDS) {
                        good++;
                    } else if (p != null) {
                        bad++;
                        problems.add(p);
                    }
                }
            }
            if (z.display() && good > 0 && bad == 0) {
                insights.add(new StatCheck.Insight(z.file(), s.line(Math.max(z.from(), z.end() - 1)), "✓ " + (good == 1 ? "this step holds"
                    : "its " + good + " steps hold")));
            }
        }
        return new Result(problems, insights);
    }

    /** Stands for a step that holds; null is one that cannot be checked. */
    private static final Problem HOLDS = new Problem("algebra", Level.ADVICE, null, 0, 0, "", List.of());

    // ------------------------------------------------------------------
    // A step: two sides worked out at the same points
    // ------------------------------------------------------------------

    private static final int POINTS = 7;

    private static Problem step(Source s, Member a, Tok rel, Member b) {
        final Ex ea = a.read(), eb = b.read();
        if (ea == null || eb == null) {
            return null;
        }
        final Set<String> na = new LinkedHashSet<>(), nb = new LinkedHashSet<>();
        ea.names(na);
        eb.names(nb);
        final Set<String> all = new LinkedHashSet<>(na);
        all.addAll(nb);
        // a letter on one side only: that side must not depend on it, else the step uses what is said elsewhere
        final Map<String, C> base = point(all, 0);
        for (String name : all) {
            if (na.contains(name) != nb.contains(name) && depends(na.contains(name) ? ea : eb, name, base)) {
                return null;
            }
        }
        final boolean numbers = all.stream().allMatch(x -> x.startsWith("⟨"));
        final boolean approx = rel.s.equals("≈");
        if (approx && !numbers) {
            // an approximation holds where its letters are small or large: nothing can be said of it at any point
            return null;
        }
        final double ha = a.literal(), hb = b.literal();
        double tol = approx ? 0.05 : 1e-9;
        tol = Math.max(tol, Math.max(ha, hb) * 1.0001);
        int valid = 0, wrong = 0;
        double worst = 0;
        C first = null, second = null;
        Map<String, C> shown = null;
        for (int p = 0; p < POINTS; p++) {
            final Map<String, C> at = point(all, p);
            final Eval e = new Eval();
            final C x = ea.at(at, e), y = eb.at(at, e);
            if (!x.usable() || !y.usable()) {
                continue;
            }
            valid++;
            final double d = x.minus(y).abs(), scale = Math.max(x.abs(), y.abs());
            if (d > tol * scale && d > 1e-10 * e.scale) {
                wrong++;
                worst = Math.max(worst, scale == 0 ? 1 : d / scale);
                if (first == null) {
                    first = x;
                    second = y;
                    shown = at;
                }
            }
        }
        if (valid < 3 || wrong == 0) {
            return valid < 3 ? null : HOLDS;
        }
        if (wrong < valid) {
            // true at some points only: a root or a logarithm taken on another branch
            return null;
        }
        final int from = rel.from, to = Math.max(b.to, rel.to);
        final List<Fix> fixes = new ArrayList<>();
        // a number written can be written again: the value it should have, as many decimals as it was given
        Member lit = hb >= 0 ? b : ha >= 0 ? a : null;
        String due = null;
        if (numbers && lit != null && first.im() == 0 && second.im() == 0 && s.text.substring(lit.mantissa().from, lit.mantissa().to).matches(
            "[-+]?[0-9.{},\\\\\\s]+")) {
            // a number written where it stands, not one a command of the document gives
            final Tok mantissa = lit.mantissa();
            final double was = mantissa.v, now = was * (lit == b ? first.re() / second.re() : second.re() / first.re());
            if (Double.isFinite(now) && now != 0) {
                // as many significant digits as the number written: 1.25 TeV is 0.125, not 0.13
                final String digits = s.text.substring(mantissa.from, mantissa.to).replace("{,}", ".").replaceAll("[^0-9]", "").replaceFirst("^0+", "");
                int d = Math.max(0, Math.max(1, digits.length()) - 1 - (int) Math.floor(Math.log10(Math.abs(now))));
                String w = StatCheck.fixed(now, d);
                while (d < 9 && Double.parseDouble(w) == was) {
                    w = StatCheck.fixed(now, ++d);
                }
                if (s.text.substring(mantissa.from, mantissa.to).contains("{,}")) {
                    w = w.replace(".", "{,}");
                }
                due = w;
                fixes.add(new Fix("Write " + w, new Edit(s.file, mantissa.from, mantissa.to, w)));
            }
        }
        if (!approx) {
            final boolean letter = rel.to < s.text.length() && Character.isLetter(s.text.charAt(rel.to));
            fixes.add(new Fix("Write \\approx", new Edit(s.file, rel.from, rel.to, letter ? "\\approx " : "\\approx")));
        }
        final String message;
        final Level level;
        if (approx) {
            level = Level.ADVICE;
            message = "These are not close: " + say(lit == a ? second : first) + (due != null ? ", which is about " + due : "") + ", against " + say(lit == a
                ? first : second) + ".";
        } else if (numbers && due != null) {
            level = Level.WARNING;
            message = "This works out to " + due + ", not " + s.text.substring(lit.mantissa().from, lit.mantissa().to).replace("{,}", ",") + ".";
        } else if (worst < 0.03) {
            level = Level.ADVICE;
            message = "The two sides are only close (" + StatCheck.fixed(100 * worst, worst < 0.001 ? 3 : 2) + " % apart): write \\approx if it is "
                + "an approximation.";
        } else {
            level = Level.WARNING;
            final StringBuilder at = new StringBuilder();
            int k = 0;
            for (Map.Entry<String, C> v : shown.entrySet()) {
                if (!v.getKey().startsWith("⟨") && k++ < 3) {
                    at.append(at.isEmpty() ? "" : ", ").append(v.getKey()).append(" = ").append(say(v.getValue()));
                }
            }
            message = "This step does not follow from the one before" + (at.isEmpty() ? "" : ": at " + at) + ", the side before is " + say(first)
                + " and this one " + say(second) + ". A sign, a factor or a power may have slipped; if it is an approximation, write \\approx.";
        }
        return new Problem("algebra", level, s.file, from, to, message, fixes);
    }

    /** True when a side changes as one of its letters does: the letter is not one that cancels out. */
    private static boolean depends(Ex side, String name, Map<String, C> base) {
        final Map<String, C> moved = new HashMap<>(base);
        // a count moves to the next count: (-1)^{2n} does not depend on n
        moved.put(name, INTEGERS.contains(name) ? base.get(name).plus(C.ONE) : base.get(name).times(C.of(1.7)).plus(C.of(0.3)));
        final Eval e = new Eval();
        final C x = side.at(base, e), y = side.at(moved, e);
        if (!x.usable() || !y.usable()) {
            return true;
        }
        final double d = x.minus(y).abs();
        return d > 1e-9 * Math.max(x.abs(), y.abs()) && d > 1e-10 * e.scale;
    }

    /** A point of the letters: the same for every reading, so that what is said does not change from one to the next. */
    private static Map<String, C> point(Set<String> names, int p) {
        final Map<String, C> out = new LinkedHashMap<>();
        for (String n : names) {
            final double u = random(n, p);
            // n, k, l, j count: (-1)^{2n} = 1 is true for them only
            out.put(n, C.of(INTEGERS.contains(n) ? 1 + Math.floor(u * 6) : Math.exp(Math.log(0.4) + u * (Math.log(2.6) - Math.log(0.4)))));
        }
        return out;
    }

    private static final Set<String> INTEGERS = Set.of("n", "k", "l", "j", "N", "n'", "k'");

    private static double random(String name, int p) {
        long h = name.hashCode() * 0x9E3779B97F4A7C15L + (p + 1) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h >>> 11) * 0x1.0p-53;
    }

    /** A value as words: 3.772, 2.4e-7, 1.5 + 0.3i. */
    private static String say(C c) {
        if (Math.abs(c.im()) <= 1e-12 * Math.max(1, Math.abs(c.re()))) {
            return number(c.re());
        }
        return number(c.re()) + (c.im() < 0 ? " − " : " + ") + number(Math.abs(c.im())) + "i";
    }

    private static String number(double v) {
        final double a = Math.abs(v);
        if (a != 0 && (a < 1e-3 || a >= 1e6)) {
            return String.format(Locale.ROOT, "%.3g", v).replace("e+0", "e").replace("e+", "e").replace("e-0", "e-");
        }
        final String s = String.format(Locale.ROOT, "%.4g", v);
        return s.contains(".") && !s.contains("e") ? s.replaceAll("0+$", "").replaceAll("\\.$", "") : s;
    }

    // ------------------------------------------------------------------
    // Complex numbers
    // ------------------------------------------------------------------

    /** A complex number: what every formula is worked out in. */
    record C(double re, double im) {
        static final C ZERO = new C(0, 0), ONE = new C(1, 0), I = new C(0, 1);

        static C of(double x) {
            return new C(x, 0);
        }

        boolean usable() {
            return Double.isFinite(re) && Double.isFinite(im) && abs() < 1e250;
        }

        double abs() {
            return im == 0 ? Math.abs(re) : Math.hypot(re, im);
        }

        C plus(C o) {
            return new C(re + o.re, im + o.im);
        }

        C minus(C o) {
            return new C(re - o.re, im - o.im);
        }

        C times(C o) {
            return o.im == 0 && im == 0 ? of(re * o.re) : new C(re * o.re - im * o.im, re * o.im + im * o.re);
        }

        C div(C o) {
            if (o.im == 0 && im == 0) {
                return of(re / o.re);
            }
            final double d = o.re * o.re + o.im * o.im;
            return new C((re * o.re + im * o.im) / d, (im * o.re - re * o.im) / d);
        }

        C neg() {
            return new C(-re, -im);
        }

        C exp() {
            final double e = Math.exp(re);
            return im == 0 ? of(e) : new C(e * Math.cos(im), e * Math.sin(im));
        }

        C log() {
            return im == 0 && re > 0 ? of(Math.log(re)) : new C(Math.log(abs()), Math.atan2(im, re));
        }

        C pow(C w) {
            if (w.im == 0 && w.re == Math.rint(w.re) && Math.abs(w.re) <= 64) {
                C r = ONE, b = this;
                int n = (int) Math.abs(w.re);
                while (n > 0) {
                    if ((n & 1) == 1) {
                        r = r.times(b);
                    }
                    b = b.times(b);
                    n >>= 1;
                }
                return w.re < 0 ? ONE.div(r) : r;
            }
            if (im == 0 && w.im == 0 && re > 0) {
                return of(Math.pow(re, w.re));
            }
            if (re == 0 && im == 0) {
                return w.re > 0 ? ZERO : new C(Double.NaN, Double.NaN);
            }
            return w.times(log()).exp();
        }

        C sqrt() {
            return im == 0 && re >= 0 ? of(Math.sqrt(re)) : pow(of(0.5));
        }

        C sin() {
            return im == 0 ? of(Math.sin(re)) : new C(Math.sin(re) * Math.cosh(im), Math.cos(re) * Math.sinh(im));
        }

        C cos() {
            return im == 0 ? of(Math.cos(re)) : new C(Math.cos(re) * Math.cosh(im), -Math.sin(re) * Math.sinh(im));
        }

        C sinh() {
            return im == 0 ? of(Math.sinh(re)) : new C(Math.sinh(re) * Math.cos(im), Math.cosh(re) * Math.sin(im));
        }

        C cosh() {
            return im == 0 ? of(Math.cosh(re)) : new C(Math.cosh(re) * Math.cos(im), Math.sinh(re) * Math.sin(im));
        }

        C asin() {
            if (im == 0 && Math.abs(re) <= 1) {
                return of(Math.asin(re));
            }
            // -i ln(iz + sqrt(1 - z²))
            return I.neg().times(I.times(this).plus(ONE.minus(times(this)).sqrt()).log());
        }

        C atan() {
            if (im == 0) {
                return of(Math.atan(re));
            }
            // (i/2)(ln(1 - iz) - ln(1 + iz))
            return I.times(of(0.5)).times(ONE.minus(I.times(this)).log().minus(ONE.plus(I.times(this)).log()));
        }
    }

    // ------------------------------------------------------------------
    // Formulas read
    // ------------------------------------------------------------------

    /** What is learned while a formula is worked out: the size of what was added or taken away, against which zero is judged. */
    private static final class Eval {
        double scale;
    }

    /** A formula read: its value at a point of its letters, and its letters. */
    private interface Ex {
        C at(Map<String, C> v, Eval e);

        void names(Set<String> out);
    }

    private record Lit(C v) implements Ex {
        public C at(Map<String, C> x, Eval e) {
            return v;
        }

        public void names(Set<String> out) {
        }
    }

    private record Var(String name) implements Ex {
        public C at(Map<String, C> x, Eval e) {
            return x.get(name);
        }

        public void names(Set<String> out) {
            out.add(name);
        }
    }

    private record Neg(Ex a) implements Ex {
        public C at(Map<String, C> x, Eval e) {
            return a.at(x, e).neg();
        }

        public void names(Set<String> out) {
            a.names(out);
        }
    }

    private record Op(char op, Ex a, Ex b) implements Ex {
        public C at(Map<String, C> x, Eval e) {
            final C p = a.at(x, e), q = b.at(x, e);
            return switch (op) {
                case '+', '-' -> {
                    // what is added or taken away: a difference far smaller than its terms is a zero
                    e.scale = Math.max(e.scale, Math.max(p.abs(), q.abs()));
                    yield op == '+' ? p.plus(q) : p.minus(q);
                }
                case '*' -> p.times(q);
                case '/' -> p.div(q);
                default -> p.pow(q);
            };
        }

        public void names(Set<String> out) {
            a.names(out);
            b.names(out);
        }
    }

    private record Fn(String f, Ex a, Ex base) implements Ex {
        public C at(Map<String, C> x, Eval e) {
            final C v = a.at(x, e);
            if (f.matches("sin|cos|tan|cot|sec|csc")) {
                // sin π is a zero written as 1e-16
                e.scale = Math.max(e.scale, v.abs());
            }
            return switch (f) {
                case "sin" -> v.sin();
                case "cos" -> v.cos();
                case "tan" -> v.sin().div(v.cos());
                case "cot" -> v.cos().div(v.sin());
                case "sec" -> C.ONE.div(v.cos());
                case "csc" -> C.ONE.div(v.sin());
                case "sinh" -> v.sinh();
                case "cosh" -> v.cosh();
                case "tanh" -> v.sinh().div(v.cosh());
                case "coth" -> v.cosh().div(v.sinh());
                case "arcsin" -> v.asin();
                case "arccos" -> C.of(Math.PI / 2).minus(v.asin());
                case "arctan" -> v.atan();
                case "exp" -> v.exp();
                case "ln" -> v.log();
                case "log" -> base == null ? v.log() : v.log().div(base.at(x, e).log());
                case "lg" -> v.log().div(C.of(Math.log(10)));
                case "sqrt" -> v.sqrt();
                case "abs" -> C.of(v.abs());
                default -> new C(Double.NaN, Double.NaN);
            };
        }

        public void names(Set<String> out) {
            a.names(out);
            if (base != null) {
                base.names(out);
            }
        }
    }

    // ------------------------------------------------------------------
    // Signs: what a formula is made of, each where it stands
    // ------------------------------------------------------------------

    private enum K { NUM, NAME, CONST, UNIT, FUNC, FRAC, SQRT, OPEN, CLOSE, BAR, PLUS, MINUS, TIMES, DIVIDE, CARET, SUB, ARG, END, REL, ROW,
        ALIGN, COMMA, PUNCT, CUT, BAD }

    /** A sign: NUM has its value and half its last digit, NAME its name, UNIT its factor and the unit it counts, REL =, ≈ or other. */
    private record Tok(K k, int from, int to, double v, double half, String s) {
    }

    /** What cannot be read: the formula is left unchecked. */
    private static final class Bad extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Bad() {
            super(null, null, false, false);
        }
    }

    private static final Bad BAD = new Bad();

    private static final Map<String, String> GREEK = new HashMap<>();

    static {
        final String[] g = {"alpha", "α", "beta", "β", "gamma", "γ", "delta", "δ", "epsilon", "ϵ", "varepsilon", "ε", "zeta", "ζ", "eta", "η",
            "theta", "θ", "vartheta", "ϑ", "iota", "ι", "kappa", "κ", "lambda", "λ", "mu", "μ", "nu", "ν", "xi", "ξ", "omicron", "ο", "varpi", "ϖ",
            "rho", "ρ", "varrho", "ϱ", "sigma", "σ", "varsigma", "ς", "tau", "τ", "upsilon", "υ", "phi", "ϕ", "varphi", "φ", "chi", "χ", "psi", "ψ",
            "omega", "ω", "Gamma", "Γ", "Delta", "Δ", "Theta", "Θ", "Lambda", "Λ", "Xi", "Ξ", "Pi", "Π", "Sigma", "Σ", "Upsilon", "Υ", "Phi", "Φ",
            "Psi", "Ψ", "Omega", "Ω", "ell", "ℓ", "hbar", "ℏ", "imath", "ı", "jmath", "ȷ"};
        for (int k = 0; k < g.length; k += 2) {
            GREEK.put(g[k], g[k + 1]);
        }
    }

    private static final Set<String> FUNCTIONS = Set.of("sin", "cos", "tan", "cot", "sec", "csc", "sinh", "cosh", "tanh", "coth", "arcsin",
        "arccos", "arctan", "exp", "ln", "log", "lg");
    private static final Set<String> DECORATIONS = Set.of("vec", "hat", "bar", "tilde", "dot", "ddot", "overline", "widehat", "widetilde",
        "mathbf", "boldsymbol", "bm", "mathcal", "mathbb", "mathscr", "mathfrak", "mathsf", "mathtt", "underline", "check", "breve", "acute",
        "grave", "mathring", "pmb");
    private static final Set<String> QUIET = Set.of("displaystyle", "textstyle", "scriptstyle", "scriptscriptstyle", "nonumber", "notag", "limits",
        "nolimits", "nobreak", "allowbreak", "relax", "mathstrut", "strut", "enspace", "thinspace", "negthinspace", "medspace", "thickspace");
    private static final Set<String> SIZES = Set.of("left", "right", "bigl", "bigr", "Bigl", "Bigr", "biggl", "biggr", "Biggl", "Biggr", "big",
        "Big", "bigg", "Bigg");
    private static final Set<String> SKIPPED = Set.of("label", "tag", "hspace", "vspace", "phantom", "hphantom", "vphantom", "ref", "eqref",
        "color");
    private static final Set<String> TEXTS = Set.of("text", "textrm", "mbox", "textit", "textbf", "textnormal", "textup", "textsf");
    private static final Set<String> CUTS = Set.of("quad", "qquad", "intertext", "shortintertext", "hfill", "forall", "iff", "implies",
        "Longrightarrow", "Rightarrow", "Leftrightarrow", "Leftarrow", "therefore", "because");
    private static final Set<String> INSIDE = Set.of("split", "aligned", "gathered", "alignedat", "multlined");

    /** =, ≈, and the relations that break a calculation. */
    private static final Map<String, String> RELATIONS = new HashMap<>();

    static {
        for (String r : "approx simeq doteq thickapprox".split(" ")) {
            RELATIONS.put(r, "≈");
        }
        RELATIONS.put("equiv", "≡");
        RELATIONS.put("coloneqq", "≡");
        RELATIONS.put("eqqcolon", "≡");
        RELATIONS.put("stackrel", "other");
        for (String r : ("neq ne leq le geq ge ll gg lesssim gtrsim leqslant geqslant sim propto to rightarrow leftarrow mapsto in notin subset "
            + "subseteq supset supseteq cong perp parallel mid nmid prec succ preceq succeq lessapprox gtrapprox ").split(" ")) {
            RELATIONS.put(r, "other");
        }
    }

    /** Units: the factor of each, and the unit it counts in. Energy in eV, length in m, time in s, cross sections in b. */
    private static final Map<String, Object[]> UNITS = new HashMap<>();

    static {
        final Object[][] u = {{"eV", 1.0, "eV"}, {"meV", 1e-3, "eV"}, {"keV", 1e3, "eV"}, {"MeV", 1e6, "eV"}, {"GeV", 1e9, "eV"}, {"TeV", 1e12,
            "eV"}, {"PeV", 1e15, "eV"}, {"EeV", 1e18, "eV"}, {"J", 6.241509074e18, "eV"}, {"m", 1.0, "m"}, {"km", 1e3, "m"}, {"cm", 1e-2, "m"},
            {"mm", 1e-3, "m"}, {"μm", 1e-6, "m"}, {"um", 1e-6, "m"}, {"nm", 1e-9, "m"}, {"pm", 1e-12, "m"}, {"fm", 1e-15, "m"}, {"s", 1.0, "s"},
            {"ms", 1e-3, "s"}, {"μs", 1e-6, "s"}, {"us", 1e-6, "s"}, {"ns", 1e-9, "s"}, {"ps", 1e-12, "s"}, {"fs", 1e-15, "s"}, {"min", 60.0, "s"},
            {"b", 1.0, "b"}, {"mb", 1e-3, "b"}, {"μb", 1e-6, "b"}, {"ub", 1e-6, "b"}, {"nb", 1e-9, "b"}, {"pb", 1e-12, "b"}, {"fb", 1e-15, "b"},
            {"ab", 1e-18, "b"}, {"Hz", 1.0, "Hz"}, {"kHz", 1e3, "Hz"}, {"MHz", 1e6, "Hz"}, {"GHz", 1e9, "Hz"}, {"THz", 1e12, "Hz"}, {"T", 1.0, "T"},
            {"mT", 1e-3, "T"}, {"K", 1.0, "K"}, {"mK", 1e-3, "K"}, {"kg", 1.0, "kg"}, {"g", 1e-3, "kg"}, {"mg", 1e-6, "kg"}, {"rad", 1.0, "rad"},
            {"mrad", 1e-3, "rad"}, {"deg", Math.PI / 180, "rad"}};
        for (Object[] x : u) {
            UNITS.put((String) x[0], new Object[] {x[1], "⟨" + x[2] + "⟩"});
        }
    }

    /** siunitx's names. */
    private static final Map<String, Double> PREFIXES = Map.ofEntries(Map.entry("atto", 1e-18), Map.entry("femto", 1e-15), Map.entry("pico", 1e-12),
        Map.entry("nano", 1e-9), Map.entry("micro", 1e-6), Map.entry("milli", 1e-3), Map.entry("centi", 1e-2), Map.entry("deci", 1e-1),
        Map.entry("kilo", 1e3), Map.entry("mega", 1e6), Map.entry("giga", 1e9), Map.entry("tera", 1e12), Map.entry("peta", 1e15),
        Map.entry("exa", 1e18));
    private static final Map<String, String> SI = Map.ofEntries(Map.entry("electronvolt", "eV"), Map.entry("eV", "eV"), Map.entry("metre", "m"),
        Map.entry("meter", "m"), Map.entry("second", "s"), Map.entry("barn", "b"), Map.entry("hertz", "Hz"), Map.entry("tesla", "T"),
        Map.entry("kelvin", "K"), Map.entry("kilogram", "kg"), Map.entry("gram", "g"), Map.entry("radian", "rad"), Map.entry("degree", "deg"),
        Map.entry("joule", "J"));

    /** Reads the signs of a formula's text; a command the document defines is read as what it stands for. */
    private static final class Lexer {
        private final String t;
        private final Map<String, TexMath.Macro> macros;
        private final int depth, callFrom, callTo;
        final List<Tok> out;

        Lexer(String t, Map<String, TexMath.Macro> macros, int depth, int callFrom, int callTo, List<Tok> out) {
            this.t = t;
            this.macros = macros;
            this.depth = depth;
            this.callFrom = callFrom;
            this.callTo = callTo;
            this.out = out;
        }

        private void add(K k, int from, int to) {
            add(k, from, to, 0, 0, "");
        }

        private void add(K k, int from, int to, double v, double half, String s) {
            out.add(callFrom >= 0 ? new Tok(k, callFrom, callTo, v, half, s) : new Tok(k, from, to, v, half, s));
        }

        void lex(int from, int to) {
            int i = from;
            while (i < to) {
                final char c = t.charAt(i);
                if (Character.isWhitespace(c) || c == '~') {
                    i++;
                } else if (c == '%') {
                    final int e = t.indexOf('\n', i);
                    i = e < 0 || e >= to ? to : e + 1;
                } else if (Character.isDigit(c) || c == '.' && i + 1 < to && Character.isDigit(t.charAt(i + 1))) {
                    i = number(i, to);
                } else if (c == 'i' && (i + 1 >= to || "_'".indexOf(t.charAt(i + 1)) < 0)) {
                    // i alone is √-1: in a formula of physics an index stands under a letter, i_1 is a name
                    add(K.CONST, i, i + 1, 0, 0, "i");
                    i++;
                } else if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') {
                    i = name(String.valueOf(c), i, i + 1, to);
                } else if (c == '\\') {
                    i = command(i, to);
                } else if (c == '^') {
                    i = script(i, to);
                } else if (c == '_') {
                    add(K.BAD, i, i + 1);
                    i = arg(i + 1, to)[2];
                } else if (c == '{') {
                    final int e = close(i, to);
                    lex(i + 1, e);
                    i = e + 1;
                } else {
                    switch (c) {
                        case '+' -> add(K.PLUS, i, i + 1);
                        case '-' -> add(K.MINUS, i, i + 1);
                        case '*' -> add(K.TIMES, i, i + 1);
                        case '/' -> add(K.DIVIDE, i, i + 1);
                        case '=' -> add(K.REL, i, i + 1, 0, 0, "=");
                        case '<', '>' -> add(K.REL, i, i + 1, 0, 0, "other");
                        case '(', '[' -> add(K.OPEN, i, i + 1);
                        case ')', ']' -> add(K.CLOSE, i, i + 1);
                        case '|' -> add(K.BAR, i, i + 1);
                        case ',' -> add(K.COMMA, i, i + 1);
                        case '.', ';', ':' -> add(K.PUNCT, i, i + 1);
                        case '&' -> add(K.ALIGN, i, i + 1);
                        case '}' -> {
                        }
                        default -> add(K.BAD, i, i + 1);
                    }
                    i++;
                }
            }
        }

        /** 3.14, 1{,}5 with a decimal comma, 10\,000 with a thin space between thousands. */
        private int number(int i, int to) {
            final int start = i;
            final StringBuilder b = new StringBuilder();
            int decimals = -1;
            while (i < to) {
                final char c = t.charAt(i);
                if (Character.isDigit(c)) {
                    b.append(c);
                    decimals += decimals >= 0 ? 1 : 0;
                    i++;
                } else if (c == '.' && decimals < 0 && i + 1 < to && Character.isDigit(t.charAt(i + 1))) {
                    b.append('.');
                    decimals = 0;
                    i++;
                } else if (t.startsWith("{,}", i) && decimals < 0 && i + 3 < to && Character.isDigit(t.charAt(i + 3))) {
                    b.append('.');
                    decimals = 0;
                    i += 3;
                } else if (t.startsWith("\\,", i) && decimals < 0 && i + 5 <= to && t.substring(i + 2, i + 5).chars().allMatch(Character::isDigit)
                    && (i + 5 == to || !Character.isDigit(t.charAt(i + 5)))) {
                    i += 2;
                } else {
                    break;
                }
            }
            add(K.NUM, start, i, Double.parseDouble(b.toString()), 0.5 * Math.pow(10, -Math.max(0, decimals)), "");
            return i;
        }

        /** A letter, or a symbol that names something, with what is written under and over it. */
        private int name(String base, int from, int i, int to) {
            final StringBuilder n = new StringBuilder(base);
            int[] power = null;
            boolean sub = false, sup = false;
            int end = i;
            while (true) {
                final int j = spaces(i, to);
                if (j >= to) {
                    break;
                }
                final char c = t.charAt(j);
                if (c == '\'') {
                    n.append('\'');
                    i = end = j + 1;
                } else if (c == '_' && !sub) {
                    final int[] a = arg(j + 1, to);
                    n.append('_').append(norm(t.substring(a[0], a[1])));
                    i = end = a[2];
                    sub = true;
                } else if (c == '^' && !sup) {
                    final int[] a = arg(j + 1, to);
                    final String raw = t.substring(a[0], a[1]).strip();
                    if (label(raw)) {
                        // a mark over the letter, not a power: x^*, p^\mu, \psi^\dagger, E^{\mathrm{miss}}
                        n.append('^').append(norm(raw));
                        end = a[2];
                    } else {
                        power = new int[] {j, a[0], a[1], a[2]};
                    }
                    i = a[2];
                    sup = true;
                } else {
                    break;
                }
            }
            add(K.NAME, from, end, 0, 0, n.toString());
            if (power != null) {
                caret(power[0], new int[] {power[1], power[2], power[3]});
            }
            return i;
        }

        private void caret(int at, int[] a) {
            add(K.CARET, at, at + 1);
            group(a);
        }

        /** ^ after a number, a bracket, a constant. */
        private int script(int i, int to) {
            final int[] a = arg(i + 1, to);
            final String raw = t.substring(a[0], a[1]).strip();
            if (raw.equals("\\circ")) {
                add(K.UNIT, i, a[2], Math.PI / 180, 0, "⟨rad⟩");
            } else if (label(raw)) {
                add(K.BAD, i, a[2]);
            } else {
                caret(i, a);
            }
            return a[2];
        }

        /** What stands over a letter as a mark rather than a power. */
        private static boolean label(String raw) {
            final String r = raw.replace(" ", "");
            return r.matches("(\\\\prime|')+|\\*|\\\\ast|\\\\star|\\\\dagger|\\\\ddagger|T|\\\\top|\\\\intercal|\\\\(mathrm|text|textrm|rm|mathit)"
                + "\\b.*|\\{?\\\\rm.*|\\(.*\\)|\\[.*\\]|[+\\-]|\\\\pm|\\\\mp|\\\\(mu|nu|rho|sigma|lambda|kappa|alpha|beta|gamma|delta|tau)|\\{\\\\"
                + "(mu|nu|rho|sigma|lambda|kappa|alpha|beta|gamma|delta|tau)\\}");
        }

        private int command(int i, int to) {
            if (i + 1 >= to) {
                add(K.BAD, i, to);
                return to;
            }
            final char c = t.charAt(i + 1);
            if (!Character.isLetter(c)) {
                switch (c) {
                    case '\\' -> {
                        add(K.ROW, i, i + 2);
                        // \\[2pt]
                        final int j = spaces(i + 2, to);
                        return j < to && t.charAt(j) == '[' && t.indexOf(']', j) > 0 && t.indexOf(']', j) < to ? t.indexOf(']', j) + 1 : i + 2;
                    }
                    case ',', ';', ':', '!', ' ', '>' -> {
                        return i + 2;
                    }
                    case '{' -> add(K.OPEN, i, i + 2);
                    case '}' -> add(K.CLOSE, i, i + 2);
                    case '%' -> add(K.UNIT, i, i + 2, 0.01, 0, "");
                    default -> add(K.BAD, i, i + 2);
                }
                return i + 2;
            }
            int e = i + 1;
            while (e < to && Character.isLetter(t.charAt(e))) {
                e++;
            }
            final String n = t.substring(i + 1, e);
            final TexMath.Macro mac = macros.get(n);
            if (mac != null) {
                return macro(mac, i, e, to);
            }
            if (QUIET.contains(n)) {
                return e;
            }
            if (SIZES.contains(n)) {
                final int j = spaces(e, to);
                if (j < to && t.charAt(j) == '.') {
                    // \left. and \right. are brackets one does not see
                    add(n.equals("left") || n.endsWith("l") ? K.OPEN : K.CLOSE, i, j + 1);
                    return j + 1;
                }
                return e;
            }
            if (n.matches("lvert|rvert|vert|lVert")) {
                add(n.equals("lVert") ? K.BAD : K.BAR, i, e);
                return e;
            }
            if (n.equals("lbrace") || n.equals("rbrace")) {
                add(n.equals("lbrace") ? K.OPEN : K.CLOSE, i, e);
                return e;
            }
            if (SKIPPED.contains(n)) {
                int j = spaces(e, to);
                if (j < to && t.charAt(j) == '*') {
                    j++;
                }
                return arg(j, to)[2];
            }
            if (CUTS.contains(n)) {
                add(K.CUT, i, e, 0, 0, n.matches("quad|qquad|hfill") ? "space" : "words");
                return n.contains("intertext") ? arg(e, to)[2] : e;
            }
            if (TEXTS.contains(n) || n.matches("mathrm|rm|mathit|operatorname|mathup|textup")) {
                final boolean old = n.equals("rm");
                final int[] a = old ? new int[] {e, to, to} : arg(e, to);
                final String in = t.substring(a[0], a[1]).replace("\\,", " ").replace("~", " ").strip();
                if (in.equals("e") && !TEXTS.contains(n)) {
                    add(K.CONST, i, a[2], 0, 0, "e");
                    return a[2];
                }
                if (in.equals("i") && !TEXTS.contains(n)) {
                    add(K.CONST, i, a[2], 0, 0, "i");
                    return a[2];
                }
                if (units(in, i, a[2])) {
                    return a[2];
                }
                if (TEXTS.contains(n)) {
                    // words: what follows them is a condition, not the calculation
                    add(K.CUT, i, a[2]);
                    return a[2];
                }
                if (n.equals("operatorname")) {
                    if (FUNCTIONS.contains(in)) {
                        return function(in, i, a[2], to);
                    }
                    add(K.BAD, i, a[2]);
                    return a[2];
                }
                if (in.isEmpty() || in.equals("d") || in.contains("\\")) {
                    add(K.BAD, i, a[2]);
                    return a[2];
                }
                return name(in.replace(" ", ""), i, a[2], to);
            }
            if (n.equals("pi")) {
                final int j = spaces(e, to);
                if (j < to && t.charAt(j) == '_') {
                    // \pi_0: a name, a pion
                    return name("π", i, e, to);
                }
                add(K.CONST, i, e, 0, 0, "π");
                return e;
            }
            if (n.equals("Delta") || n.equals("delta")) {
                // \Delta\eta, \delta m: a difference, a variation, is one quantity
                final int j = spaces(e, to);
                if (j < to && Character.isLetter(t.charAt(j))) {
                    return name(GREEK.get(n) + t.charAt(j), i, j + 1, to);
                }
                if (j + 1 < to && t.charAt(j) == '\\') {
                    int k = j + 1;
                    while (k < to && Character.isLetter(t.charAt(k))) {
                        k++;
                    }
                    final String next = GREEK.get(t.substring(j + 1, k));
                    if (next != null) {
                        return name(GREEK.get(n) + next, i, k, to);
                    }
                }
            }
            final String g = GREEK.get(n);
            if (g != null) {
                return name(g, i, e, to);
            }
            if (FUNCTIONS.contains(n)) {
                return function(n, i, e, to);
            }
            if (n.matches("frac|dfrac|tfrac|cfrac")) {
                final int[] a = arg(e, to), b = arg(a[2], to);
                add(K.FRAC, i, e);
                group(a);
                group(b);
                return b[2];
            }
            if (n.equals("sqrt")) {
                int j = spaces(e, to);
                int[] index = null;
                if (j < to && t.charAt(j) == '[') {
                    final int shut = t.indexOf(']', j);
                    if (shut < 0 || shut >= to) {
                        add(K.BAD, i, to);
                        return to;
                    }
                    index = new int[] {j + 1, shut, shut + 1};
                    j = shut + 1;
                }
                final int[] a = arg(j, to);
                add(K.SQRT, i, e, 0, 0, index == null ? "" : "n");
                if (index != null) {
                    group(index);
                }
                group(a);
                return a[2];
            }
            if (n.matches("cdot|times|ast")) {
                add(K.TIMES, i, e);
                return e;
            }
            if (n.equals("div")) {
                add(K.DIVIDE, i, e);
                return e;
            }
            final String r = RELATIONS.get(n);
            if (r != null) {
                add(K.REL, i, e, 0, 0, r);
                return e;
            }
            if (DECORATIONS.contains(n)) {
                final int[] a = arg(e, to);
                final String in = t.substring(a[0], a[1]).strip();
                if (in.isEmpty()) {
                    add(K.BAD, i, a[2]);
                    return a[2];
                }
                return name(n + "(" + norm(in) + ")", i, a[2], to);
            }
            if (n.equals("SI") || n.equals("qty")) {
                final int[] a = arg(e, to), b = arg(a[2], to);
                final String v = t.substring(a[0], a[1]).strip();
                final int before = out.size();
                if (!v.matches("[-+]?\\d+(\\.\\d+)?([eE][-+]?\\d+)?") || !si(t.substring(b[0], b[1]), i, b[2])) {
                    add(K.BAD, i, b[2]);
                    return b[2];
                }
                final int dot = v.indexOf('.'), ex = Math.max(v.indexOf('e'), v.indexOf('E'));
                final int decimals = dot < 0 ? 0 : (ex < 0 ? v.length() : ex) - dot - 1;
                final double half = 0.5 * Math.pow(10, -decimals) * Math.pow(10, ex < 0 ? 0 : Integer.parseInt(v.substring(ex + 1).replace("+", "")));
                // the number goes before its units: it is the sign a fix writes again
                out.add(before, callFrom >= 0 ? new Tok(K.NUM, callFrom, callTo, Double.parseDouble(v), half, "") : new Tok(K.NUM, a[0], a[1],
                    Double.parseDouble(v), half, ""));
                return b[2];
            }
            if (n.equals("si") || n.equals("unit")) {
                final int[] a = arg(e, to);
                if (!si(t.substring(a[0], a[1]), i, a[2])) {
                    add(K.BAD, i, a[2]);
                }
                return a[2];
            }
            if (n.equals("num")) {
                final int[] a = arg(e, to);
                final String v = t.substring(a[0], a[1]).strip();
                if (v.matches("[-+]?\\d+(\\.\\d+)?([eE][-+]?\\d+)?")) {
                    final int dot = v.indexOf('.'), ex = Math.max(v.indexOf('e'), v.indexOf('E'));
                    add(K.NUM, a[0], a[1], Double.parseDouble(v), 0.5 * Math.pow(10, -(dot < 0 ? 0 : (ex < 0 ? v.length() : ex) - dot - 1)), "");
                } else {
                    add(K.BAD, i, a[2]);
                }
                return a[2];
            }
            if (n.equals("begin") || n.equals("end")) {
                final int[] a = arg(e, to);
                final String env = t.substring(a[0], a[1]).strip().replace("*", "");
                if (!INSIDE.contains(env)) {
                    add(K.BAD, i, a[2]);
                    return a[2];
                }
                int j = a[2];
                if (n.equals("begin")) {
                    // aligned[t], alignedat{2}
                    final int s = spaces(j, to);
                    if (s < to && t.charAt(s) == '[' && t.indexOf(']', s) > 0 && t.indexOf(']', s) < to) {
                        j = t.indexOf(']', s) + 1;
                    }
                    if (env.equals("alignedat")) {
                        j = arg(j, to)[2];
                    }
                }
                return j;
            }
            add(K.BAD, i, e);
            return e;
        }

        private int function(String f, int i, int e, int to) {
            add(K.FUNC, i, e, 0, 0, f);
            int j = spaces(e, to);
            if (j < to && t.charAt(j) == '_') {
                final int[] a = arg(j + 1, to);
                add(K.SUB, j, j + 1);
                group(a);
                j = spaces(a[2], to);
            }
            if (j < to && t.charAt(j) == '^') {
                final int[] a = arg(j + 1, to);
                if (t.substring(a[0], a[1]).replace(" ", "").equals("-1")) {
                    // \sin^{-1}: the inverse, or one over the sine?
                    add(K.BAD, j, a[2]);
                    return a[2];
                }
                caret(j, a);
                j = a[2];
            }
            return j;
        }

        /** An argument, between ARG and END; END stands on the brace that closes it, so that what is marked takes it. */
        private void group(int[] a) {
            add(K.ARG, a[0], a[0]);
            lex(a[0], a[1]);
            add(K.END, a[1], Math.max(a[1], a[2]));
        }

        private int macro(TexMath.Macro mac, int i, int e, int to) {
            if (depth > 8) {
                add(K.BAD, i, e);
                return e;
            }
            int j = e;
            final List<String> args = new ArrayList<>();
            int k = 0;
            if (mac.args() > 0 && mac.option() != null) {
                final int s = spaces(j, to);
                final int shut = s < to && t.charAt(s) == '[' ? t.indexOf(']', s) : -1;
                if (shut > 0 && shut < to) {
                    args.add(t.substring(s + 1, shut));
                    j = shut + 1;
                } else {
                    args.add(mac.option());
                }
                k = 1;
            }
            for (; k < mac.args(); k++) {
                final int[] a = arg(j, to);
                args.add(t.substring(a[0], a[1]));
                j = a[2];
            }
            String body = mac.body();
            for (int q = args.size(); q >= 1; q--) {
                body = body.replace("#" + q, args.get(q - 1));
            }
            new Lexer(body, macros, depth + 1, callFrom >= 0 ? callFrom : i, callFrom >= 0 ? callTo : j, out).lex(0, body.length());
            return j;
        }

        /** GeV, fb^{-1}, GeV/c^2 written in letters: true when all of it is units. */
        private boolean units(String in, int from, int to) {
            if (in.isEmpty()) {
                return false;
            }
            final String s = in.replace("\\mu ", "μ").replace("\\mu", "μ").replace("\\cdot", " ").replace("{", "").replace("}", "");
            final List<Tok> made = new ArrayList<>();
            int i = 0;
            while (i < s.length()) {
                final char c = s.charAt(i);
                if (c == ' ') {
                    i++;
                } else if (c == '/') {
                    made.add(tok(K.DIVIDE, from, to, 0, ""));
                    i++;
                } else if (c == '^') {
                    int j = i + 1;
                    while (j < s.length() && (s.charAt(j) == '-' || Character.isDigit(s.charAt(j)))) {
                        j++;
                    }
                    if (j == i + 1 || s.substring(i + 1, j).equals("-")) {
                        return false;
                    }
                    made.add(tok(K.CARET, from, to, 0, ""));
                    made.add(tok(K.ARG, from, to, 0, ""));
                    final String p = s.substring(i + 1, j);
                    if (p.startsWith("-")) {
                        made.add(tok(K.MINUS, from, to, 0, ""));
                    }
                    made.add(new Tok(K.NUM, callFrom >= 0 ? callFrom : from, callFrom >= 0 ? callTo : to, Double.parseDouble(p.replace("-", "")), 0.5, ""));
                    made.add(tok(K.END, from, to, 0, ""));
                    i = j;
                } else if (Character.isLetter(c)) {
                    int j = i;
                    while (j < s.length() && Character.isLetter(s.charAt(j))) {
                        j++;
                    }
                    final Object[] u = UNITS.get(s.substring(i, j));
                    if (u == null) {
                        return false;
                    }
                    made.add(tok(K.UNIT, from, to, (Double) u[0], (String) u[1]));
                    i = j;
                } else {
                    return false;
                }
            }
            if (made.isEmpty() || made.get(0).k != K.UNIT) {
                return false;
            }
            out.addAll(made);
            return true;
        }

        /** \giga\electronvolt, \per\second, \femto\barn^{-1}, or units written as letters. */
        private boolean si(String in, int from, int to) {
            final String s = in.strip();
            if (!s.contains("\\")) {
                return units(s, from, to);
            }
            final List<Tok> made = new ArrayList<>();
            double prefix = 1;
            boolean per = false;
            int i = 0;
            while (i < s.length()) {
                final char c = s.charAt(i);
                if (Character.isWhitespace(c) || c == '.' || c == '~') {
                    i++;
                    continue;
                }
                if (c != '\\') {
                    return false;
                }
                int j = i + 1;
                while (j < s.length() && Character.isLetter(s.charAt(j))) {
                    j++;
                }
                final String w = s.substring(i + 1, j);
                i = j;
                if (PREFIXES.containsKey(w)) {
                    prefix *= PREFIXES.get(w);
                } else if (w.equals("per")) {
                    per = true;
                } else if (w.equals("percent")) {
                    made.add(tok(K.UNIT, from, to, 0.01, ""));
                } else if (w.equals("squared") || w.equals("cubed")) {
                    if (made.isEmpty()) {
                        return false;
                    }
                    made.add(tok(K.CARET, from, to, 0, ""));
                    made.add(tok(K.ARG, from, to, 0, ""));
                    made.add(new Tok(K.NUM, callFrom >= 0 ? callFrom : from, callFrom >= 0 ? callTo : to, w.equals("squared") ? 2 : 3, 0.5, ""));
                    made.add(tok(K.END, from, to, 0, ""));
                } else if (SI.containsKey(w)) {
                    final Object[] u = UNITS.get(SI.get(w));
                    if (per) {
                        made.add(tok(K.DIVIDE, from, to, 0, ""));
                        per = false;
                    }
                    made.add(tok(K.UNIT, from, to, (Double) u[0] * prefix, (String) u[1]));
                    prefix = 1;
                } else {
                    return false;
                }
            }
            if (made.isEmpty() || prefix != 1 || per) {
                return false;
            }
            out.addAll(made);
            return true;
        }

        private Tok tok(K k, int from, int to, double v, String s) {
            return callFrom >= 0 ? new Tok(k, callFrom, callTo, v, 0, s) : new Tok(k, from, to, v, 0, s);
        }

        private int spaces(int i, int to) {
            while (i < to && Character.isWhitespace(t.charAt(i))) {
                i++;
            }
            return i;
        }

        /** The argument of a command or a script: {what is in braces} or one sign. Its text from..to, and where it ends. */
        private int[] arg(int i, int to) {
            final int j = spaces(i, to);
            if (j >= to) {
                throw BAD;
            }
            final char c = t.charAt(j);
            if (c == '{') {
                final int e = close(j, to);
                return new int[] {j + 1, e, e + 1};
            }
            if (c == '\\') {
                int e = j + 1;
                if (e < to && Character.isLetter(t.charAt(e))) {
                    while (e < to && Character.isLetter(t.charAt(e))) {
                        e++;
                    }
                    final String n = t.substring(j + 1, e);
                    if (n.matches("frac|dfrac|tfrac|sqrt|mathrm|text|mathbf|vec|hat|bar|tilde|operatorname|left|right")) {
                        // ^\frac12: a command that takes its own arguments
                        throw BAD;
                    }
                } else {
                    e = Math.min(to, e + 1);
                }
                return new int[] {j, e, e};
            }
            return new int[] {j, j + 1, j + 1};
        }

        /** The brace that closes the one at i. */
        private int close(int i, int to) {
            int depth2 = 0;
            for (int k = i; k < to; k++) {
                final char c = t.charAt(k);
                if (c == '\\') {
                    k++;
                } else if (c == '{') {
                    depth2++;
                } else if (c == '}' && --depth2 == 0) {
                    return k;
                }
            }
            throw BAD;
        }
    }

    /** A symbol of a formula: its name as read (p_T), where it is written; macro when a command of the document wrote it. */
    record Named(String name, int from, int to, boolean macro) {
    }

    /** The symbols a stretch of formula holds, in their order; what comes after a sign that cannot be read is not. */
    static List<Named> names(TexModel m, Source s, int from, int to) {
        final List<Tok> all = new ArrayList<>();
        try {
            new Lexer(s.text, m.macros, 0, -1, -1, all).lex(from, to);
        } catch (RuntimeException | StackOverflowError e) {
            // what was read before the fault is kept
        }
        final List<Named> out = new ArrayList<>();
        for (Tok t : all) {
            if (t.k == K.NAME && t.from < t.to && t.to <= s.text.length()) {
                boolean macro = false;
                if (s.text.charAt(t.from) == '\\') {
                    int e = t.from + 1;
                    while (e < t.to && Character.isLetter(s.text.charAt(e))) {
                        e++;
                    }
                    macro = m.macros.containsKey(s.text.substring(t.from + 1, e));
                }
                out.add(new Named(t.s, t.from, t.to, macro));
            }
        }
        return out;
    }

    /** A name as written under or over a letter: p_{\mathrm{T}}, p_\text{T} and p_T are one name. */
    static String norm(String raw) {
        String s = raw.strip();
        s = s.replaceAll("\\\\(mathrm|text|textrm|rm|mathit|mathup|textup|mathsf|operatorname)\\b\\s*", "");
        s = s.replaceAll("\\\\[,;:! ]", "");
        final StringBuilder b = new StringBuilder();
        for (int k = 0; k < s.length(); k++) {
            final char c = s.charAt(k);
            if (c == '\\' && k + 1 < s.length() && Character.isLetter(s.charAt(k + 1))) {
                int e = k + 1;
                while (e < s.length() && Character.isLetter(s.charAt(e))) {
                    e++;
                }
                final String n = s.substring(k + 1, e);
                b.append(GREEK.getOrDefault(n, n.equals("pi") ? "π" : n.equals("prime") ? "'" : "\\" + n));
                k = e - 1;
            } else if (c != '{' && c != '}' && !Character.isWhitespace(c)) {
                b.append(c);
            }
        }
        return b.toString();
    }

    // ------------------------------------------------------------------
    // Calculations: the members and the relations between them
    // ------------------------------------------------------------------

    /** One side of a relation, as its signs. */
    private static final class Member {
        final List<Tok> toks = new ArrayList<>();
        int from = Integer.MAX_VALUE, to = -1;
        private Ex read;
        private boolean tried;

        void add(Tok t) {
            toks.add(t);
            from = Math.min(from, t.from);
            to = Math.max(to, t.to);
        }

        /** The formula, or null when it cannot be read. */
        Ex read() {
            if (!tried) {
                tried = true;
                try {
                    read = toks.isEmpty() ? null : new Parser(toks).all();
                } catch (Bad | IndexOutOfBoundsException e) {
                    read = null;
                }
            }
            return read;
        }

        /** A number written alone, with its units: half its last digit, as a share of it; -1 for anything else. */
        double literal() {
            final Tok m = mantissa();
            return m == null || m.v == 0 ? -1 : m.half / Math.abs(m.v);
        }

        /** The number of a member that is a number alone: 18.85, -3.2, 1.2 \times 10^{-3}, 125\,\mathrm{GeV}, \SI{125}{GeV}; else null. */
        Tok mantissa() {
            int k = 0;
            if (k < toks.size() && toks.get(k).k == K.MINUS) {
                k++;
            }
            if (k >= toks.size() || toks.get(k).k != K.NUM) {
                return null;
            }
            final Tok m = toks.get(k++);
            if (k < toks.size() && toks.get(k).k == K.TIMES && k + 2 < toks.size() && toks.get(k + 1).k == K.NUM && toks.get(k + 1).v == 10
                && toks.get(k + 2).k == K.CARET) {
                k = skipGroup(k + 3);
                if (k < 0) {
                    return null;
                }
            }
            while (k < toks.size()) {
                if (toks.get(k).k == K.UNIT || toks.get(k).k == K.DIVIDE && k + 1 < toks.size() && toks.get(k + 1).k == K.UNIT) {
                    k += toks.get(k).k == K.DIVIDE ? 2 : 1;
                    if (k < toks.size() && toks.get(k).k == K.CARET) {
                        k = skipGroup(k + 1);
                        if (k < 0) {
                            return null;
                        }
                    }
                } else {
                    return null;
                }
            }
            return m;
        }

        private int skipGroup(int k) {
            if (k >= toks.size() || toks.get(k).k != K.ARG) {
                return -1;
            }
            int depth = 0;
            for (int j = k; j < toks.size(); j++) {
                depth += toks.get(j).k == K.ARG ? 1 : toks.get(j).k == K.END ? -1 : 0;
                if (depth == 0) {
                    return j + 1;
                }
            }
            return -1;
        }
    }

    /** a = b = c: its members, and the relation before each but the first. */
    private static final class Chain {
        final List<Member> members = new ArrayList<>();
        final List<Tok> rels = new ArrayList<>();
    }

    private static List<Chain> chains(TexModel m, Source s, Zone z, String env) {
        final List<Tok> all = new ArrayList<>();
        int from = z.from();
        if (env.equals("alignat")) {
            int j = from;
            while (j < z.to() && Character.isWhitespace(s.text.charAt(j))) {
                j++;
            }
            if (j < z.to() && s.text.charAt(j) == '{') {
                from = s.text.indexOf('}', j) + 1;
            }
        }
        new Lexer(s.text, m.macros, 0, -1, -1, all).lex(from, z.to());
        final List<List<Tok>> rows = new ArrayList<>();
        List<Tok> row = new ArrayList<>();
        for (Tok t : all) {
            if (t.k == K.ROW) {
                if (!env.equals("multline")) {
                    rows.add(row);
                    row = new ArrayList<>();
                }
            } else {
                row.add(t);
            }
        }
        rows.add(row);
        final List<Chain> out = new ArrayList<>();
        Chain last = null;
        for (List<Tok> r0 : rows) {
            final List<Tok> r = new ArrayList<>();
            int aligns = 0;
            for (Tok t : r0) {
                if (t.k == K.CUT) {
                    if (r.isEmpty() && t.s.equals("space")) {
                        // &\quad at the head of a line only moves what follows
                        continue;
                    }
                    break;
                }
                if (t.k == K.ALIGN) {
                    aligns++;
                } else {
                    r.add(t);
                }
            }
            if (aligns > 1 && !env.equals("eqnarray")) {
                // equations side by side, in columns: which goes on which is not written
                return List.of();
            }
            while (!r.isEmpty() && (r.get(r.size() - 1).k == K.PUNCT || r.get(r.size() - 1).k == K.COMMA)) {
                r.remove(r.size() - 1);
            }
            if (r.isEmpty()) {
                continue;
            }
            // a, b: two statements; a comma inside brackets stays and makes its member unread
            final List<List<Tok>> parts = new ArrayList<>();
            List<Tok> part = new ArrayList<>();
            int depth = 0;
            for (Tok t : r) {
                depth += t.k == K.OPEN || t.k == K.ARG ? 1 : t.k == K.CLOSE || t.k == K.END ? -1 : 0;
                if (t.k == K.COMMA && depth == 0) {
                    parts.add(part);
                    part = new ArrayList<>();
                } else {
                    part.add(t);
                }
            }
            parts.add(part);
            for (int p = 0; p < parts.size(); p++) {
                final List<Tok> q = parts.get(p);
                if (q.isEmpty()) {
                    continue;
                }
                final K first = q.get(0).k;
                if (p == 0 && last != null && first == K.REL) {
                    // &= : the line goes on from the value of the line before
                    append(last, q);
                } else if (p == 0 && last != null && !last.members.isEmpty() && last.members.size() > last.rels.size() && (first == K.PLUS
                    || first == K.MINUS || first == K.TIMES)) {
                    // a long side broken across lines
                    int k = 0;
                    final Member side = last.members.get(last.members.size() - 1);
                    int d = 0;
                    for (; k < q.size(); k++) {
                        final Tok t = q.get(k);
                        d += t.k == K.OPEN || t.k == K.ARG ? 1 : t.k == K.CLOSE || t.k == K.END ? -1 : 0;
                        if (t.k == K.REL && d == 0) {
                            break;
                        }
                        side.add(t);
                    }
                    if (k < q.size()) {
                        append(last, q.subList(k, q.size()));
                    }
                } else {
                    last = new Chain();
                    out.add(last);
                    append(last, q);
                }
            }
        }
        return out;
    }

    /** Adds signs to a calculation: a relation, then the member after it. */
    private static void append(Chain c, List<Tok> q) {
        Member side = new Member();
        int depth = 0;
        for (Tok t : q) {
            depth += t.k == K.OPEN || t.k == K.ARG ? 1 : t.k == K.CLOSE || t.k == K.END ? -1 : 0;
            if (t.k == K.REL && depth == 0) {
                if (!side.toks.isEmpty()) {
                    c.members.add(side);
                } else if (c.members.size() <= c.rels.size()) {
                    // two relations in a row, or one that begins: a member that cannot be read stands between
                    c.members.add(new Member());
                }
                c.rels.add(t);
                side = new Member();
            } else {
                side.add(t.k == K.REL || t.k == K.PUNCT || t.k == K.COMMA ? new Tok(K.BAD, t.from, t.to, 0, 0, "") : t);
            }
        }
        if (!side.toks.isEmpty()) {
            c.members.add(side);
        }
    }

    /** Reads the signs of one member into a formula, by the rules of school algebra; what is ambiguous is not read. */
    private static final class Parser {
        private final List<Tok> k;
        private int at, abs;

        Parser(List<Tok> k) {
            this.k = k;
        }

        Ex all() {
            final Ex e = sum();
            if (at != k.size()) {
                throw BAD;
            }
            return e;
        }

        private boolean is(K kind) {
            return at < k.size() && k.get(at).k == kind;
        }

        private void expect(K kind) {
            if (!is(kind)) {
                throw BAD;
            }
            at++;
        }

        private Ex sum() {
            Ex e;
            if (is(K.MINUS)) {
                at++;
                e = new Neg(product());
            } else {
                if (is(K.PLUS)) {
                    at++;
                }
                e = product();
            }
            while (is(K.PLUS) || is(K.MINUS)) {
                final char op = is(K.PLUS) ? '+' : '-';
                at++;
                e = new Op(op, e, product());
            }
            return e;
        }

        private Ex product() {
            Ex e = power();
            while (true) {
                if (is(K.TIMES)) {
                    at++;
                    e = new Op('*', e, unary());
                } else if (is(K.DIVIDE)) {
                    at++;
                    final Ex d = unary();
                    if (starts()) {
                        // a/bc: (a/b)c, or a/(bc)?
                        throw BAD;
                    }
                    e = new Op('/', e, d);
                } else if (starts()) {
                    if (k.get(at).k == K.NUM && k.get(at - 1).k == K.NUM) {
                        throw BAD;
                    }
                    e = new Op('*', e, power());
                } else {
                    return e;
                }
            }
        }

        private Ex unary() {
            if (is(K.MINUS)) {
                at++;
                return new Neg(unary());
            }
            if (is(K.PLUS)) {
                at++;
                return unary();
            }
            return power();
        }

        /** True when what follows begins a factor written next to the one before: 2x, ab, x\sin y. */
        private boolean starts() {
            if (at >= k.size()) {
                return false;
            }
            return switch (k.get(at).k) {
                case NUM, NAME, CONST, UNIT, FUNC, FRAC, SQRT, OPEN -> true;
                case BAR -> abs == 0;
                default -> false;
            };
        }

        private Ex power() {
            Ex e = primary();
            while (is(K.CARET)) {
                at++;
                e = new Op('^', e, group());
            }
            return e;
        }

        private Ex group() {
            expect(K.ARG);
            final Ex e = sum();
            expect(K.END);
            return e;
        }

        private Ex primary() {
            if (at >= k.size()) {
                throw BAD;
            }
            final Tok t = k.get(at++);
            switch (t.k) {
                case NUM:
                    return new Lit(C.of(t.v));
                case NAME:
                    return new Var(t.s);
                case CONST:
                    return new Lit(t.s.equals("π") ? C.of(Math.PI) : t.s.equals("e") ? C.of(Math.E) : C.I);
                case UNIT:
                    return t.s.isEmpty() ? new Lit(C.of(t.v)) : new Op('*', new Lit(C.of(t.v)), new Var(t.s));
                case OPEN: {
                    final int was = abs;
                    abs = 0;
                    final Ex e = sum();
                    abs = was;
                    expect(K.CLOSE);
                    return e;
                }
                case BAR: {
                    abs++;
                    final Ex e = sum();
                    expect(K.BAR);
                    abs--;
                    return new Fn("abs", e, null);
                }
                case FRAC: {
                    final Ex a = group(), b = group();
                    return new Op('/', a, b);
                }
                case SQRT: {
                    final Ex n = t.s.equals("n") ? group() : null;
                    final Ex x = group();
                    return n == null ? new Fn("sqrt", x, null) : new Op('^', x, new Op('/', new Lit(C.ONE), n));
                }
                case FUNC:
                    return function(t.s);
                default:
                    throw BAD;
            }
        }

        private Ex function(String f) {
            Ex base = null, power = null;
            if (is(K.SUB)) {
                at++;
                base = group();
            }
            if (is(K.CARET)) {
                at++;
                power = group();
            }
            final Ex arg;
            if (is(K.OPEN)) {
                at++;
                final int was = abs;
                abs = 0;
                arg = sum();
                abs = was;
                expect(K.CLOSE);
            } else {
                // \sin x, \cos 2\theta: the factor after it, a number and a letter together, and nothing more written next to them
                Ex a = power();
                if (k.get(at - 1).k == K.NUM && at < k.size() && (k.get(at).k == K.NAME || k.get(at).k == K.CONST)) {
                    a = new Op('*', a, power());
                }
                if (starts() && k.get(at).k != K.FUNC) {
                    throw BAD;
                }
                arg = a;
            }
            final Ex e = new Fn(f, arg, base);
            return power == null ? e : new Op('^', e, power);
        }
    }
}
