package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.sedit.TexCheck.Fix;
import com.sphere.core.commands.components.sedit.TexCheck.Level;
import com.sphere.core.commands.components.sedit.TexCheck.Problem;
import com.sphere.core.commands.components.sedit.TexModel.Edit;
import com.sphere.core.commands.components.sedit.TexModel.Source;
import com.sphere.core.hepstats.Hepstats;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out again the numbers a document states: the p-value of each chi-square, the p-value of each significance, the
 * sums and ratios written out, the totals of its tables, the digits of values and errors, a quantity given twice with
 * two values. What does not agree is a problem with its fix; what a reader would work out is offered as a note beside
 * its line.
 */
final class StatCheck {

    private StatCheck() {
    }

    /** What a line's numbers amount to, shown beside it. */
    record Insight(Path file, int line, String text) {
    }

    static void check(TexModel m, List<Problem> out) {
        for (Source s : m.sources.values()) {
            if (text(s)) {
                final Plain p = new Plain(s, 0, s.text.length());
                new Reading(s, p, out, null).all();
            }
        }
        same(m, out);
        for (TexModel.Env e : m.envs) {
            if (Set.of("tabular", "tabular*", "tabularx", "longtable").contains(e.name())) {
                table(m.source(e.file()), e, out);
            }
        }
    }

    /** The notes of one file. */
    static List<Insight> insights(TexModel m, Path file) {
        final List<Insight> out = new ArrayList<>();
        final Source s = m.source(file);
        if (s != null && text(s)) {
            new Reading(s, new Plain(s, 0, s.text.length()), null, out).all();
        }
        return out;
    }

    private static boolean text(Source s) {
        final String n = String.valueOf(s.file.getFileName()).toLowerCase(Locale.ROOT);
        return !n.endsWith(".bib") && !n.endsWith(".sty") && !n.endsWith(".cls") && !n.endsWith(".bbl");
    }

    // ------------------------------------------------------------------
    // The text as it is read aloud
    // ------------------------------------------------------------------

    /** A text without its commands: "\chi^{2}/\mathrm{ndf} = 45.3/38" is "χ^2/ndf = 45.3/38"; each character's place kept. */
    static final class Plain {
        final String text;
        private final int[] at;

        private final StringBuilder b = new StringBuilder();
        private int[] place;
        private final Source s;

        Plain(Source s, int from, int to) {
            this.s = s;
            place = new int[Math.max(64, to - from + 16)];
            walk(from, to);
            text = b.toString();
            at = Arrays.copyOf(place, b.length() + 1);
            at[b.length()] = to;
        }

        private void put(char c, int where) {
            if (b.length() + 2 >= place.length) {
                place = Arrays.copyOf(place, place.length * 2);
            }
            place[b.length()] = where;
            b.append(c);
        }

        /** Where a stretch of the plain text stands in the source. */
        int from(int k) {
            return at[k];
        }

        int to(int k) {
            return k == 0 ? at[0] : at[k - 1] + 1;
        }

        private int[] group(int k, int to) {
            while (k < to && Character.isWhitespace(s.text.charAt(k))) {
                k++;
            }
            if (k >= to || s.text.charAt(k) != '{') {
                return null;
            }
            int depth = 0;
            for (int e = k; e < to; e++) {
                final char c = s.text.charAt(e);
                if (c == '\\') {
                    e++;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}' && --depth == 0) {
                    return new int[] {k + 1, e, e + 1};
                }
            }
            return null;
        }

        private static final Set<String> NUMBERS = Set.of("SI", "qty", "num", "SIrange", "qtyrange");

        private void walk(int from, int to) {
            final String t = s.text;
            int i = from;
            while (i < to) {
                final char c = t.charAt(i);
                final byte mode = s.mode[i];
                if (mode == TexModel.COMMENT || mode == TexModel.VERBATIM || mode == TexModel.SETUP) {
                    i++;
                    continue;
                }
                if (c == '\\') {
                    int k = i + 1;
                    while (k < to && Character.isLetter(t.charAt(k))) {
                        k++;
                    }
                    if (k == i + 1) {
                        final char n = k < to ? t.charAt(k) : ' ';
                        switch (n) {
                            case ',', ';', ':', ' ' -> put(' ', i);
                            case '\\' -> put('\n', i);
                            case '%' -> put('%', i + 1);
                            default -> {
                            }
                        }
                        i = k + 1;
                        continue;
                    }
                    final String name = t.substring(i + 1, k);
                    if (NUMBERS.contains(name)) {
                        final int[] v = group(k, to), u = v == null || name.equals("num") ? null : group(v[2], to);
                        if (v != null) {
                            number(v[0], v[1]);
                            if (u != null) {
                                put(' ', u[0]);
                                for (int q = u[0]; q < u[1]; q++) {
                                    put(t.charAt(q) == '\\' ? ' ' : t.charAt(q), q);
                                }
                            }
                            i = u != null ? u[2] : v[2];
                            continue;
                        }
                    }
                    if (name.endsWith("frac") && name.length() <= 8) {
                        final int[] n = group(k, to), d = n == null ? null : group(n[2], to);
                        if (d != null) {
                            walk(n[0], n[1]);
                            put('/', n[1]);
                            walk(d[0], d[1]);
                            i = d[2];
                            continue;
                        }
                    }
                    if (name.equals("begin") || name.equals("end") || name.equals("label")) {
                        final int[] g = group(k, to);
                        i = g == null ? k : g[2];
                        put(' ', i - 1);
                        continue;
                    }
                    if (name.equals("sqrt")) {
                        put('√', i);
                    } else if (name.equals("quad") || name.equals("qquad") || name.equals("item") || name.equals("par")) {
                        put(' ', i);
                    } else {
                        final TexWords.Symbol y = TexWords.symbols().get(name);
                        if (y != null) {
                            put(y.name().equals("cdot") ? '×' : y.text().charAt(0), i);
                        } else if (mode == TexModel.MATH && !TexWords.commands().containsKey(name)) {
                            // a command of the document's own: something stands here
                            put('§', i);
                        } else if (mode == TexModel.CODE && (name.endsWith("ref") || name.startsWith("cite"))) {
                            put('§', i);
                        }
                    }
                    i = k;
                    // the space that ends a command's name is not printed
                    if (i < to && t.charAt(i) == ' ') {
                        i++;
                    }
                    continue;
                }
                if (mode == TexModel.CODE || c == '$' || c == '{') {
                    i++;
                    continue;
                }
                if (c == '}') {
                    if (i + 1 < to && Character.isLetterOrDigit(t.charAt(i + 1))) {
                        put(' ', i);
                    }
                    i++;
                    continue;
                }
                if (c == '\n') {
                    int k = i + 1;
                    while (k < to && (t.charAt(k) == ' ' || t.charAt(k) == '\t')) {
                        k++;
                    }
                    put(k < to && t.charAt(k) == '\n' ? '\n' : ' ', i);
                } else {
                    put(c == '~' || c == '&' ? ' ' : c, i);
                }
                i++;
            }
        }

        /** A number as siunitx is given it. */
        private void number(int from, int to) {
            final String t = s.text;
            for (int i = from; i < to; i++) {
                if (t.startsWith("+-", i)) {
                    put(' ', i);
                    put('±', i + 1);
                    put(' ', i + 1);
                    i++;
                } else if (t.startsWith("\\pm", i)) {
                    put(' ', i);
                    put('±', i + 2);
                    i += 2;
                } else if (t.charAt(i) != ' ') {
                    put(t.charAt(i), i);
                } else {
                    put(' ', i);
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Numbers
    // ------------------------------------------------------------------

    private static final String N = "[-−]?(?:\\d{1,3}(?:[ ,]\\d{3})+(?![\\d])|\\d+)(?:\\.\\d+)?";
    private static final String NUM = N + "(?:\\s*×\\s*10\\s*\\^\\s*[-−]?\\d+|[eE][-−+]?\\d+)?";

    /** A number as written: its value, half a unit of its last digit (0 for a whole number: it is a count), its decimals. */
    private record Num(double v, double half, int decimals, boolean power) {

        static Num of(String text) {
            String t = text.replace('−', '-');
            int e = 0;
            final Matcher p = Pattern.compile("\\s*×\\s*10\\s*\\^\\s*(-?\\d+)|[eE]([-+]?\\d+)").matcher(t);
            final boolean power = p.find();
            if (power) {
                e = Integer.parseInt((p.group(1) == null ? p.group(2) : p.group(1)).replace("+", ""));
                t = t.substring(0, p.start());
            }
            t = t.replaceAll("[ ,](?=\\d{3})", "").strip();
            final int dot = t.indexOf('.'), d = dot < 0 ? 0 : t.length() - dot - 1;
            return new Num(Double.parseDouble(t) * Math.pow(10, e), d == 0 && !power ? 0 : 0.5 * Math.pow(10, e - d), d, power);
        }

        double low() {
            return v - half;
        }

        double high() {
            return v + half;
        }
    }

    static String fixed(double v, int decimals) {
        return String.format(Locale.ROOT, "%." + Math.max(0, decimals) + "f", v);
    }

    /** A probability in two or three digits: 0.194, 2.9e-7. */
    static String probability(double p) {
        if (!(p > 0)) {
            return "0";
        }
        if (p >= 0.0995) {
            return fixed(p, 3);
        }
        if (p >= 0.001) {
            return fixed(p, p >= 0.00995 ? 3 : 4);
        }
        final int e = (int) Math.floor(Math.log10(p));
        return fixed(p / Math.pow(10, e), 1) + "×10" + raised(e);
    }

    private static String raised(int e) {
        final StringBuilder b = new StringBuilder();
        for (char c : String.valueOf(e).toCharArray()) {
            b.append(c == '-' ? '⁻' : "⁰¹²³⁴⁵⁶⁷⁸⁹".charAt(c - '0'));
        }
        return b.toString();
    }

    /** The same in LaTeX, for a formula or for the text. */
    private static String tex(double p, int digits, boolean math) {
        if (p >= 0.001) {
            final int e = (int) Math.floor(Math.log10(p));
            return fixed(p, Math.max(1, digits - 1 - e));
        }
        final int e = (int) Math.floor(Math.log10(p));
        final String s = fixed(p / Math.pow(10, e), Math.max(0, digits - 1)) + "\\times10^{" + e + "}";
        return math ? s : "$" + s + "$";
    }

    /** What such a number looks like: 2.9×10⁻⁷. */
    private static String said(String tex) {
        final Matcher m = Pattern.compile("\\\\times10\\^\\{(-?\\d+)\\}").matcher(tex.replace("$", ""));
        return m.replaceAll(r -> "×10" + raised(Integer.parseInt(r.group(1))));
    }

    /** The decimals an error is written with: two digits from 100 to 354, one to 949, two above (rounded up). */
    static int decimals(double error) {
        if (!(error > 0) || Double.isInfinite(error)) {
            return 0;
        }
        final int e = (int) Math.floor(Math.log10(error) + 1e-12);
        final double three = Math.round(error / Math.pow(10, e - 2));
        final int keep = three <= 354 ? 2 : three <= 949 ? 1 : 2;
        return Math.max(0, keep - 1 - (three > 949 ? e + 1 : e));
    }

    // ------------------------------------------------------------------
    // One file
    // ------------------------------------------------------------------

    private static final String NDF = "(?:N_?|n_?)?\\s*(?:ndf|n\\. ?d\\. ?f\\.?|dof|d\\. ?o\\. ?f\\.?|NDF|NDoF|ν|df|degrees of freedom)";
    private static final Pattern CHI = Pattern.compile("χ\\s*\\^\\s*2\\s*(?:/|per)\\s*\\(?\\s*" + NDF + "\\s*\\)?\\s*(?:=|≈|≃|∼|is|of|:)?\\s*(" + N
        + ")\\s*/\\s*(\\d+)");
    private static final Pattern CHI_FOR = Pattern.compile("χ\\s*\\^\\s*2\\s*(?:value\\s*)?(?:=|≈|≃|is|of)\\s*(" + N
        + ")\\s*(?:for|with|and|,|\\()\\s*(\\d+)\\s*" + NDF);
    private static final Pattern P = Pattern.compile("(?:(?<![A-Za-z_§])[pP]\\s*_?\\s*0?\\s*(?:[-–]?\\s*values?)?\\s*(?:\\([^()]{0,16}\\))?"
        + "\\s*(?:=|≈|≃|∼|of|is|:)|[Pp]robability\\s*(?:=|of|is))\\s*(?:about |only )?(" + NUM + ")\\s*(%)?");
    private static final Pattern SIGMA = Pattern.compile("(?<![\\w.±×/^-])(" + N + ")\\s*(?:σ(?![_\\w])|standard deviations|sigma\\b)");
    private static final Pattern SUM = Pattern.compile("(?<![\\w.^/×+−*)\\]_§±|%√-])(?<![\\w.^/×+−*)\\]_§±|%√-] )(" + NUM
        + ")\\s*([/×+−-])\\s*(" + NUM + ")\\s*(=|≈|≃)\\s*(" + NUM + ")(?!\\s*(?:[\\d.×^/±*+%−(-]))");
    private static final Pattern SHARE = Pattern.compile("(?<![\\w.])(\\d+(?:[ ,]\\d{3})*)\\s+(?:out of|of)\\s+(?:the |all |these |a total of )*("
        + "\\d+(?:[ ,]\\d{3})*)(?=[\\s(,])([^.%\\n;\\d]{0,40}?)(" + N + ")\\s*%");
    private static final String NOTE = "(?:\\s*(?:_\\s*\\w+|\\(\\s*(?:stat|syst|sys|theo|th|lumi|exp|scale|model)[^()]{0,14}\\)|(?:stat|syst|sys|theo|lumi)"
        + "\\w*\\.?))?";
    private static final Pattern VALUE = Pattern.compile("(?<![\\w.^])(" + N + ")" + NOTE + "\\s*±\\s*(\\d+(?:\\.\\d+)?)(" + NOTE
        + "\\s*±\\s*(\\d+(?:\\.\\d+)?))?(?![\\d.])");
    private static final Pattern STRONG = Pattern.compile("(?i)signific|excess|evidence|observ|discover|deviat|reject|disagree|tension");

    private static final class Reading {
        private final Source s;
        private final Plain p;
        private final String t;
        private final List<Problem> out;
        private final List<Insight> notes;

        Reading(Source s, Plain p, List<Problem> out, List<Insight> notes) {
            this.s = s;
            this.p = p;
            this.t = p.text;
            this.out = out;
            this.notes = notes;
        }

        private void say(String code, Level level, int a, int b, String message, Fix... fixes) {
            if (out != null) {
                out.add(new Problem(code, level, s.file, p.from(a), p.to(b), message, List.of(fixes)));
            }
        }

        private void note(int at, String text) {
            if (notes != null) {
                notes.add(new Insight(s.file, s.line(p.from(at)), text));
            }
        }

        private boolean math(int k) {
            return s.mode[p.from(k)] == TexModel.MATH;
        }

        /** The edit that writes something for a stretch of the plain text. */
        private Edit edit(int a, int b, String text) {
            final int from = p.from(a);
            int to = p.to(b), deep = 0;
            for (int k = from; k < to; k++) {
                deep += s.text.charAt(k) == '{' ? 1 : s.text.charAt(k) == '}' ? -1 : 0;
            }
            // 10^{-7 ends with its brace
            while (deep > 0 && to < s.text.length() && s.text.charAt(to) == '}') {
                to++;
                deep--;
            }
            return new Edit(s.file, from, to, text);
        }

        void all() {
            final List<int[]> used = new ArrayList<>();
            chi(CHI, used);
            chi(CHI_FOR, used);
            sigma(used);
            if (out != null) {
                sums();
                shares();
            }
            values();
        }

        private void chi(Pattern how, List<int[]> used) {
            final Matcher c = how.matcher(t);
            while (c.find()) {
                final Num x = Num.of(c.group(1));
                final int n = Integer.parseInt(c.group(2));
                if (n < 1 || n > 100000 || x.v < 0) {
                    continue;
                }
                final double is = Hepstats.chi2Sf(x.v, n);
                int end = t.indexOf('\n', c.end());
                final int next = t.indexOf('χ', c.end());
                end = Math.min(end < 0 ? t.length() : end, Math.min(next < 0 ? t.length() : next, c.end() + 170));
                final Matcher q = P.matcher(t).region(c.end(), end);
                q.useTransparentBounds(true);
                if (q.find()) {
                    used.add(new int[] {q.start(), q.end()});
                    final Num g = Num.of(q.group(1));
                    final double unit = q.group(2) == null ? 1 : 0.01, half = x.half == 0 ? 0 : x.half;
                    final double low = Hepstats.chi2Sf(x.v + half, n), high = Hepstats.chi2Sf(Math.max(0, x.v - half), n);
                    final double slack = Math.max(g.half * unit, g.decimals == 0 && q.group(2) != null ? 0.005 : 0);
                    if (g.v * unit + slack < low * 0.97 || g.v * unit - slack > high * 1.03 + 1e-12) {
                        final int digits = Math.max(1, Math.min(3, digits(q.group(1))));
                        final String now = unit == 1 ? tex(is, digits, math(q.start(1))) : fixed(is * 100, g.decimals);
                        say("chi2", Level.WARNING, q.start(1), q.end(1), "χ² = " + c.group(1) + " for " + n + (n == 1
                            ? " degree" : " degrees") + " of freedom gives p = " + probability(is) + ", not " + q.group(1).strip()
                            + (q.group(2) == null ? "." : "%."), new Fix("Write " + said(now), edit(q.start(1), q.end(1),
                            now)));
                    }
                } else {
                    note(c.start(), "p = " + probability(is));
                }
            }
        }

        private static int digits(String number) {
            final String d = number.replaceAll("(?:\\s*×.*|[eE].*)$", "").replaceAll("^[^1-9]*", "").replaceAll("\\D", "");
            return d.length();
        }

        private void sigma(List<int[]> used) {
            final Matcher z = SIGMA.matcher(t);
            while (z.find()) {
                final Num g = Num.of(z.group(1));
                if (g.v <= 0 || g.v > 38) {
                    continue;
                }
                // the p-value of the same sentence, after it or before it
                int[] near = null;
                Num q = null;
                boolean percent = false;
                final Matcher c = P.matcher(t);
                int from = Math.max(0, z.start() - 130);
                while (c.find(from) && c.start() < z.end() + 130) {
                    from = c.end();
                    boolean taken = false;
                    for (int[] u : used) {
                        taken |= u[0] == c.start();
                    }
                    final int a = Math.min(c.end(), z.end()), b = Math.max(c.start(), z.start());
                    final String between = a < b ? t.substring(a, b) : "";
                    if (!taken && between.length() < 100 && !between.contains("\n") && !between.matches("(?s).*[.;] +\\p{Lu}.*")
                        && !between.matches("(?s).*\\d.*")) {
                        near = new int[] {c.start(1), c.end(1)};
                        q = Num.of(c.group(1));
                        percent = c.group(2) != null;
                        break;
                    }
                }
                final double one = Hepstats.normSf(g.v);
                if (q != null) {
                    final double p0 = q.v * (percent ? 0.01 : 1), h = q.half * (percent ? 0.01 : 1), w = Math.max(g.half, 0.05) + 1e-9;
                    if (p0 > 0 && p0 < 1) {
                        final double hi1 = Hepstats.normIsf(Math.max(1e-300, p0 - h)), lo1 = Hepstats.normIsf(Math.min(0.999, p0 + h));
                        final double hi2 = Hepstats.normIsf(Math.max(1e-300, (p0 - h) / 2)), lo2 = Hepstats.normIsf(Math.min(0.999,
                            (p0 + h) / 2));
                        final boolean fits = g.v >= lo1 - w && g.v <= hi1 + w || g.v >= lo2 - w && g.v <= hi2 + w;
                        if (!fits) {
                            final double is = Hepstats.normIsf(p0);
                            final int d = Math.max(1, g.decimals);
                            say("sigma", Level.WARNING, z.start(1), z.end(1), "p = " + probability(p0) + " is " + fixed(is, d)
                                + "σ (one-sided), or " + fixed(Hepstats.normIsf(p0 / 2), d) + "σ (two-sided), not "
                                + z.group(1) + "σ.", new Fix("Write " + fixed(is, d), edit(z.start(1), z.end(1), fixed(is, d))),
                                new Fix("Write p = " + said(tex(one, 2, true)), edit(near[0], near[1], tex(one, 2, math(near[0])))));
                        }
                    }
                } else if (g.v >= 1.5 && notes != null) {
                    final int a = Math.max(0, z.start() - 140), b = Math.min(t.length(), z.end() + 100);
                    if (STRONG.matcher(t.substring(a, b)).find()) {
                        note(z.start(), z.group(1) + "σ: p = " + probability(one));
                    }
                }
            }
        }

        private void sums() {
            final Matcher c = SUM.matcher(t);
            while (c.find()) {
                final Num a = Num.of(c.group(1)), b = Num.of(c.group(3)), r = Num.of(c.group(5));
                final char op = c.group(2).charAt(0);
                double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
                for (double x : new double[] {a.low(), a.high()}) {
                    for (double y : new double[] {b.low(), b.high()}) {
                        final double v = of(op, x, y);
                        low = Math.min(low, v);
                        high = Math.max(high, v);
                    }
                }
                final double is = of(op, a.v, b.v);
                double slack = r.half == 0 ? 0.5 : r.half * 1.001;
                if (r.half == 0 && a.half == 0 && b.half == 0 && op != '/') {
                    slack = 1e-9;
                }
                if (!c.group(4).equals("=")) {
                    slack = Math.max(slack * 2, Math.abs(is) * 0.05);
                }
                if (Double.isNaN(is) || Double.isInfinite(is) || r.v >= low - slack && r.v <= high + slack
                    || !math(c.start(1)) && op == '-') {
                    continue;
                }
                final String now = r.power ? null : fixed(is, r.decimals);
                say("sum", Level.WARNING, c.start(), c.end(), c.group(1) + " " + c.group(2) + " " + c.group(3) + " is "
                    + (now == null ? String.format(Locale.ROOT, "%.4g", is) : now) + ", not " + c.group(5) + ".", now == null
                    ? new Fix[0] : new Fix[] {new Fix("Write " + now, edit(c.start(5), c.end(5), now))});
            }
        }

        private static double of(char op, double a, double b) {
            return switch (op) {
                case '/' -> b == 0 ? Double.NaN : a / b;
                case '×' -> a * b;
                case '+' -> a + b;
                default -> a - b;
            };
        }

        private void shares() {
            final Matcher c = SHARE.matcher(t);
            while (c.find()) {
                final double a = Num.of(c.group(1)).v, b = Num.of(c.group(2)).v;
                final Num r = Num.of(c.group(4));
                if (b <= 0 || a > b || c.group(3).matches(".*\\b(?:than|by|at|within|below|above|least|more|under|over)\\b.*")) {
                    continue;
                }
                final double is = 100 * a / b, slack = r.decimals == 0 ? 0.5001 : r.half * 1.001;
                if (Math.abs(is - r.v) > slack) {
                    final String now = fixed(is, r.decimals);
                    say("sum", Level.WARNING, c.start(4), c.end(4), c.group(1) + " of " + c.group(2) + " is " + now + "%, not "
                        + c.group(4) + "%.", new Fix("Write " + now, edit(c.start(4), c.end(4), now)));
                }
            }
        }

        private void values() {
            final Matcher c = VALUE.matcher(t);
            while (c.find()) {
                final Num v = Num.of(c.group(1)), e = Num.of(c.group(2));
                final Num e2 = c.group(4) == null ? null : Num.of(c.group(4));
                if (e2 != null && e2.v > 0 && e.v > 0) {
                    final double all = Math.hypot(e.v, e2.v);
                    note(c.start(), "± " + fixed(all, Math.max(Math.max(e.decimals, e2.decimals), decimals(all))) + " in all");
                }
                if (out == null || !(e.v > 0)) {
                    continue;
                }
                final int most = Math.max(e.decimals, e2 == null ? 0 : e2.decimals);
                final boolean uneven = v.decimals != e.decimals || e2 != null && e2.decimals != e.decimals;
                final int significant = digits(c.group(2));
                if (!uneven && (significant <= 2 || e.decimals == 0)) {
                    continue;
                }
                int keep = decimals(e2 == null ? e.v : Math.min(e.v, e2.v <= 0 ? e.v : e2.v));
                if (significant <= 2) {
                    keep = e.decimals;
                }
                keep = Math.min(keep, most);
                if (keep > v.decimals) {
                    // a digit of the value is missing: the error is brought to the value's, when something is left of it
                    if (Double.parseDouble(fixed(e.v, v.decimals)) > 0 && v.decimals > 0) {
                        keep = v.decimals;
                    } else {
                        say("digits", Level.ADVICE, c.start(), c.end(), "The error has more decimals than the value: give "
                            + c.group(1) + " with " + keep + (keep == 1 ? " decimal." : " decimals."));
                        continue;
                    }
                }
                final String nv = fixed(v.v, keep), ne = fixed(e.v, keep), ne2 = e2 == null ? null : fixed(e2.v, keep);
                if (nv.equals(c.group(1)) && ne.equals(c.group(2)) && (ne2 == null || ne2.equals(c.group(4)))) {
                    continue;
                }
                final List<Edit> edits = new ArrayList<>();
                edits.add(edit(c.start(1), c.end(1), nv));
                edits.add(edit(c.start(2), c.end(2), ne));
                if (ne2 != null) {
                    edits.add(edit(c.start(4), c.end(4), ne2));
                }
                final String now = nv + " ± " + ne + (ne2 == null ? "" : " ± " + ne2);
                say("digits", Level.ADVICE, c.start(), c.end(), uneven && significant <= 2 ? "The value and its error do not have the"
                    + " same decimals: " + now + "." : "An error is known to two digits at most: " + now + ".",
                    new Fix("Write " + now, edits));
            }
        }
    }

    // ------------------------------------------------------------------
    // One quantity, two values
    // ------------------------------------------------------------------

    private static final Pattern GIVEN = Pattern.compile("([\\p{L}√][\\p{L}\\d_^*†′+(){}]{0,24}(?: ?[_^] ?[\\p{L}\\d+*-]+){0,2})\\s*=\\s*(" + N
        + ")\\s*±\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern LUMI = Pattern.compile("(?<![\\w.^])(" + N + ")\\s*(fb|pb|ab)\\s*\\^\\s*[-−]\\s*1");

    private record Said(Source s, int from, int to, String value, double v) {
    }

    private static void same(TexModel m, List<Problem> out) {
        final Map<String, List<Said>> all = new LinkedHashMap<>(), lumi = new LinkedHashMap<>();
        for (Source s : m.sources.values()) {
            if (!text(s)) {
                continue;
            }
            final Plain p = new Plain(s, 0, s.text.length());
            final Matcher g = GIVEN.matcher(p.text);
            while (g.find()) {
                all.computeIfAbsent(g.group(1).replace(" ", ""), k -> new ArrayList<>()).add(new Said(s, p.from(g.start(2)),
                    p.to(g.end(3)), g.group(2) + " ± " + g.group(3), Num.of(g.group(2)).v));
            }
            final Matcher l = LUMI.matcher(p.text);
            while (l.find()) {
                lumi.computeIfAbsent(l.group(2), k -> new ArrayList<>()).add(new Said(s, p.from(l.start(1)), p.to(l.end(1)),
                    l.group(1), Num.of(l.group(1)).v));
            }
        }
        for (Map.Entry<String, List<Said>> e : all.entrySet()) {
            final Said first = e.getValue().get(0);
            for (Said o : e.getValue()) {
                if (!o.value.equals(first.value)) {
                    out.add(new Problem("same", Level.ADVICE, o.s.file, o.from, o.to, e.getKey() + " is " + o.value + " here and "
                        + first.value + " at line " + (first.s.line(first.from) + 1) + (first.s == o.s ? "" : " of "
                        + first.s.file.getFileName()) + ".", List.of()));
                }
            }
        }
        for (Map.Entry<String, List<Said>> e : lumi.entrySet()) {
            final Map<String, Integer> count = new LinkedHashMap<>();
            for (Said o : e.getValue()) {
                count.merge(o.value, 1, Integer::sum);
            }
            for (Said o : e.getValue()) {
                for (Map.Entry<String, Integer> c : count.entrySet()) {
                    final double v = Num.of(c.getKey()).v;
                    if (!c.getKey().equals(o.value) && c.getValue() > count.get(o.value) && Math.abs(v - o.v) <= 0.02 * v) {
                        out.add(new Problem("same", Level.ADVICE, o.s.file, o.from, o.to, o.value + " " + e.getKey() + "⁻¹ here, "
                            + c.getKey() + " " + e.getKey() + "⁻¹ " + (c.getValue() == 1 ? "once" : c.getValue() + " times")
                            + " elsewhere.", List.of(new Fix("Write " + c.getKey(), new Edit(o.s.file, o.from, o.to, c.getKey())))));
                        break;
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Tables
    // ------------------------------------------------------------------

    /** A cell: what it says, the number in it (or null), where that number stands. */
    record Cell(String text, int from, int to) {
    }

    private static final Pattern CELL = Pattern.compile("^\\s*(" + N + ")\\s*(?:±\\s*(\\d+(?:\\.\\d+)?).*|\\(.*\\).*|%?\\s*)$", Pattern.DOTALL);
    private static final Pattern TOTAL = Pattern.compile("(?i)(?:^|\\s)(?:total|sum|subtotal)(?![\\p{L}])");

    /** The rows of a table's body, each with its cells; a rule before a row puts a null cell list before it. */
    static List<List<Cell>> rows(Source s, int from, int to) {
        final List<List<Cell>> out = new ArrayList<>();
        final String t = s.text;
        List<Cell> row = new ArrayList<>();
        int depth = 0, a = from;
        for (int i = from; i < to; i++) {
            final char c = t.charAt(i);
            if (c == '%' && s.mode[i] == TexModel.COMMENT) {
                while (i < to && t.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '\\') {
                if (i + 1 < to && t.charAt(i + 1) == '\\' && depth == 0) {
                    row.add(cell(s, a, i));
                    out.add(row);
                    row = new ArrayList<>();
                    i++;
                    a = i + 1;
                    final Matcher r = RULE.matcher(t).region(a, to);
                    boolean rule = false;
                    while (r.lookingAt()) {
                        rule |= r.group(1) != null;
                        a = r.end();
                        r.region(a, to);
                    }
                    if (rule) {
                        out.add(null);
                    }
                    i = a - 1;
                } else {
                    i++;
                }
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            } else if (c == '&' && depth == 0) {
                row.add(cell(s, a, i));
                a = i + 1;
            }
        }
        final Cell last = cell(s, a, to);
        if (!row.isEmpty() || !last.text.isBlank()) {
            row.add(last);
            out.add(row);
        }
        return out;
    }

    private static final Pattern RULE = Pattern.compile("\\s*(?:\\[[^\\]]*\\]\\s*)?(\\\\(?:hline|midrule|toprule|bottomrule|addlinespace|cline\\{[^}]*\\}"
        + "|cmidrule(?:\\([^)]*\\))?\\{[^}]*\\}))\\s*");

    private static Cell cell(Source s, int from, int to) {
        int a = from;
        final Matcher r = RULE.matcher(s.text).region(a, to);
        while (r.lookingAt()) {
            a = r.end();
            r.region(a, to);
        }
        return new Cell(new Plain(s, a, to).text.strip(), a, to);
    }

    private static void table(Source s, TexModel.Env e, List<Problem> out) {
        final List<List<Cell>> rows = rows(s, e.bodyFrom(), e.bodyTo());
        int begin = 0;
        for (int i = 0; i < rows.size(); i++) {
            final List<Cell> row = rows.get(i);
            if (row == null || row.isEmpty() || !TOTAL.matcher(row.get(0).text).find()) {
                continue;
            }
            // how many rows above it make it up: what one column says holds for the others
            final int cols = row.size();
            final double[][] sums = new double[cols][];
            int agreed = 0;
            for (int j = 1; j < cols; j++) {
                final Num total = number(row.get(j));
                if (total == null) {
                    continue;
                }
                final List<Double> v = new ArrayList<>();
                double half = 0, sum = 0;
                int since = 0;
                for (int k = i - 1; k >= begin; k--) {
                    final List<Cell> r = rows.get(k);
                    if (r == null) {
                        if (since == 0 && !v.isEmpty()) {
                            since = v.size();
                        }
                        continue;
                    }
                    final Num n = j < r.size() ? number(r.get(j)) : null;
                    if (n == null) {
                        if (!v.isEmpty() && j < r.size() && r.get(j).text.matches("[-–—]*|n/?a")) {
                            v.add(0.0);
                            continue;
                        }
                        break;
                    }
                    v.add(n.v);
                    sum += n.v;
                    half += n.half;
                    if (v.size() >= 2 && Math.abs(sum - total.v) <= half + total.half + 1e-9 * Math.abs(sum)) {
                        agreed = Math.max(agreed, v.size());
                    }
                }
                if (v.size() < 2) {
                    continue;
                }
                final double[] run = new double[v.size() + 1];
                for (int k = 0; k < v.size(); k++) {
                    run[k + 1] = run[k] + v.get(k);
                }
                sums[j] = run;
                sums[j][0] = since;
            }
            for (int j = 1; j < cols; j++) {
                if (sums[j] == null) {
                    continue;
                }
                final Num total = number(row.get(j));
                final int since = (int) sums[j][0];
                final int k = agreed > 0 ? agreed : since >= 2 ? since : sums[j].length - 1;
                if (k >= sums[j].length) {
                    continue;
                }
                final double sum = sums[j][k], slack = (total.half == 0 ? 0 : total.half) + k * halfOf(rows, i, j, k);
                if (Math.abs(sum - total.v) <= slack + 1e-9 * Math.abs(sum)
                    || Math.abs(sum - total.v) > (agreed > 0 ? 0.6 : 0.2) * Math.max(Math.abs(total.v), 1e-9)) {
                    continue;
                }
                final Cell c = row.get(j);
                final String now = fixed(sum, total.decimals);
                final Matcher q = Pattern.compile("(?<![\\d.])" + Pattern.quote(firstNumber(c.text)) + "(?![\\d.])").matcher(s.text)
                    .region(c.from, c.to);
                final boolean found = q.find();
                out.add(new Problem("table", Level.WARNING, s.file, found ? q.start() : c.from, found ? q.end() : c.to, "The " + k
                    + " rows above add up to " + now + ", not " + firstNumber(c.text) + ".", found ? List.of(new Fix("Write " + now,
                    new Edit(s.file, q.start(), q.end(), now))) : List.of()));
            }
            begin = i + 1;
        }
    }

    private static double halfOf(List<List<Cell>> rows, int i, int j, int k) {
        double h = 0;
        for (int r = i - 1, n = 0; r >= 0 && n < k; r--) {
            final List<Cell> row = rows.get(r);
            if (row != null && j < row.size()) {
                final Num v = number(row.get(j));
                h = Math.max(h, v == null ? 0 : v.half);
                n++;
            }
        }
        return h;
    }

    private static String firstNumber(String cell) {
        final Matcher m = CELL.matcher(cell);
        return m.matches() ? m.group(1) : cell;
    }

    private static Num number(Cell c) {
        final Matcher m = CELL.matcher(c.text);
        return m.matches() ? Num.of(m.group(1)) : null;
    }
}
