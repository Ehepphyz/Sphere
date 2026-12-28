package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.sedit.TexModel.Defined;
import com.sphere.core.commands.components.sedit.TexModel.Edit;
import com.sphere.core.commands.components.sedit.TexModel.Source;
import com.sphere.core.hepstats.Derivatives;
import com.sphere.core.hepstats.Expr;
import com.sphere.core.hepstats.Hepstats;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The numbers of a document that follow from one another, kept as a CAD program keeps the relations of a part. A
 * quantity is a command of the preamble that prints a number; a comment after it says what it follows from:
 *
 * <pre>
 * \newcommand{\Nobs}{\ensuremath{1234}}
 * \newcommand{\Nbkg}{\ensuremath{200 \pm 14}}
 * \newcommand{\xsec}{\ensuremath{16.5 \pm 0.9}}% = (Nobs - Nbkg) / (eff * lumi)
 * </pre>
 *
 * <p>When one changes, those that follow are worked out again. The errors are propagated from the quantities that follow
 * from nothing, so that two numbers made from the same one are known to be correlated, and they are rounded as errors
 * are. A value may come from a file an analysis writes: file("fit.csv", "signal", "events"). LaTeX sees commands and
 * comments only: the document is typeset anywhere.
 */
final class SeditRelations {

    private SeditRelations() {
    }

    /** A number of the document, with a name. */
    static final class Quantity {
        String name = "";
        Path file;
        /** Where what it prints stands, between the braces. */
        int from, to;
        /** Where its relation stands, after the % =, or where it would. */
        int noteFrom, noteTo, defFrom;
        String body = "", relation = "";
        double value = Double.NaN, error;
        int decimals = -1;
        String head = "", tail = "";
        boolean plain = true;
        /** What its relation gives. */
        double now = Double.NaN, nowError;
        String trouble = "";
        int uses;

        boolean follows() {
            return !relation.isEmpty();
        }

        /** What it should print. */
        String due() {
            if (!follows() || !trouble.isEmpty()) {
                return body;
            }
            final String n = number(now, nowError, error > 0 || nowError > 0 ? -1 : decimals);
            // signs of formulas, in a command that may stand in the text
            return head.isEmpty() && tail.isEmpty() && n.contains("\\") ? "\\ensuremath{" + n + "}" : head + n + tail;
        }

        /** True when what it prints is no longer what its relation gives. */
        boolean late() {
            return follows() && trouble.isEmpty() && !due().replaceAll("\\s+", "").equals(body.replaceAll("\\s+", ""));
        }

        /** Its value as it is read: 16.5 ± 0.9 fb. */
        String words() {
            return words(follows() && trouble.isEmpty() ? due() : body);
        }

        static String words(String body) {
            return TexModel.clean("$" + body.replace("\\ensuremath", "").replace("$", "").replace("\\xspace", "") + "$").replace("±", " ± ")
                .replaceAll("\\s+", " ").strip();
        }
    }

    private static final String N = "([-+]?\\s*\\d(?:[\\d]|\\\\,(?=\\d)|\\{,\\}(?=\\d))*(?:\\.\\d+)?)";
    private static final Pattern BODY = Pattern.compile("^(\\s*(?:\\\\ensuremath\\s*\\{|\\$)?\\s*)(\\(\\s*)?" + N
        + "((?:\\s*\\\\,)?\\s*(?:\\\\pm|±)\\s*" + N + ")?(\\s*\\))?(\\s*(?:\\\\times|\\\\cdot)\\s*10\\^\\{?\\s*(-?\\d+)\\s*\\}?)?(.*)$", Pattern.DOTALL);
    private static final Pattern MORE = Pattern.compile("(?:\\\\pm|±)\\s*" + N);

    /** Reads what a command prints: a number, its error, what surrounds them. False when it is no number. */
    private static boolean value(Quantity q, String body) {
        final Matcher m = BODY.matcher(body);
        if (!m.matches()) {
            return false;
        }
        final double ten = m.group(8) == null ? 1 : Math.pow(10, Integer.parseInt(m.group(8)));
        final String number = digits(m.group(3));
        final String rest = m.group(9);
        // 2012-07-04, 3rd: numbers begin them, and that is all
        if (rest.matches("^[\\d\\p{L}:/-].*") && !rest.matches("(?s)^(?:fb|pb|nb|%|[kMGTP]?eV).*")) {
            return false;
        }
        q.value = Double.parseDouble(number) * ten;
        double e = m.group(5) == null ? 0 : Math.pow(Double.parseDouble(digits(m.group(5))) * ten, 2);
        final Matcher more = MORE.matcher(rest);
        q.plain = true;
        while (more.find()) {
            e += Math.pow(Double.parseDouble(digits(more.group(1))) * ten, 2);
            q.plain = false;
        }
        q.error = Math.sqrt(e);
        final int dot = number.indexOf('.');
        q.decimals = ten != 1 ? -1 : dot < 0 ? 0 : number.length() - dot - 1;
        q.head = m.group(1);
        q.tail = rest;
        q.body = body;
        return true;
    }

    private static String digits(String s) {
        return s.replace("\\,", "").replace("{,}", "").replaceAll("\\s+", "");
    }

    private static final Pattern NOTE = Pattern.compile("[ \\t]*%[ \\t]*=[ \\t]*([^\\n]*)");

    /** The quantities of a document, in the order they are defined, each worked out. */
    static List<Quantity> read(TexModel m) {
        final Map<String, Quantity> all = new LinkedHashMap<>();
        for (Defined d : m.defined.values()) {
            if (d.macro() == null || d.macro().args() != 0 || !d.name().matches("[A-Za-z]+")) {
                continue;
            }
            final Source s = m.source(d.file());
            if (s == null) {
                continue;
            }
            final int open = s.text.indexOf('{', s.text.startsWith("}", d.to()) ? d.to() + 1 : d.to());
            final int shut = open < 0 || open > d.to() + 40 ? -1 : SeditDoc.closing(s.text, open);
            if (shut < 0) {
                continue;
            }
            final Quantity q = new Quantity();
            final int end = s.text.indexOf('\n', shut) < 0 ? s.text.length() : s.text.indexOf('\n', shut);
            final Matcher n = NOTE.matcher(s.text).region(shut + 1, end);
            final boolean number = value(q, s.text.substring(open + 1, shut));
            if (n.lookingAt()) {
                q.relation = n.group(1).strip();
                q.noteFrom = shut + 1;
                q.noteTo = end;
            } else {
                q.noteFrom = q.noteTo = shut + 1;
            }
            if (!number && q.relation.isEmpty()) {
                continue;
            }
            q.body = s.text.substring(open + 1, shut);
            if (!number) {
                q.head = "\\ensuremath{";
                q.tail = "}";
            }
            q.name = d.name();
            q.file = d.file();
            q.from = open + 1;
            q.to = shut;
            q.defFrom = s.lineStart(s.line(d.from()));
            all.put(q.name, q);
        }
        if (all.isEmpty()) {
            return List.of();
        }
        for (TexModel.Use u : m.uses) {
            final Quantity q = all.get(u.name());
            if (q != null && !(u.file().equals(q.file) && u.at() >= q.defFrom && u.at() <= q.from)) {
                q.uses++;
            }
        }
        work(all, m.folder());
        return new ArrayList<>(all.values());
    }

    /** The edits that make every number what its relation gives. */
    static List<Edit> regenerate(List<Quantity> all) {
        final List<Edit> out = new ArrayList<>();
        for (Quantity q : all) {
            if (q.late()) {
                out.add(new Edit(q.file, q.from, q.to, q.due()));
            }
        }
        return out;
    }

    /** What a document defines a quantity with. */
    static String definition(String name, String value, String unit, String relation) {
        return "\\newcommand{\\" + name + "}{\\ensuremath{" + value.replace("±", "\\pm").replace("+-", "\\pm") + (unit.isBlank() ? "" : "~"
            + TexMath.unit(unit)) + "}}" + (relation.isBlank() ? "" : "% = " + relation.strip());
    }

    /** Where a new quantity is defined: after the last one, or at the end of the preamble. */
    static Edit define(TexModel m, List<Quantity> all, String definition) {
        Quantity last = null;
        for (Quantity q : all) {
            if (q.file.equals(m.main) && (last == null || q.noteTo > last.noteTo)) {
                last = q;
            }
        }
        if (last != null) {
            return new Edit(m.main, last.noteTo, last.noteTo, "\n" + definition);
        }
        if (m.documentAt < 0) {
            return null;
        }
        return new Edit(m.main, m.documentAt, m.documentAt, "% Quantities\n" + definition + "\n\n");
    }

    // ------------------------------------------------------------------
    // Numbers as they are printed
    // ------------------------------------------------------------------

    /** A value with its error, in LaTeX: two digits of error at most, and the value's as many. */
    static String number(double v, double e, int decimals) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return "?";
        }
        final double size = Math.max(Math.abs(v), e);
        if (size > 0 && (size >= 1e6 || size < 1e-3) && decimals <= 0) {
            final int p = (int) Math.floor(Math.log10(size));
            final double k = Math.pow(10, p);
            final String s = number(v / k, e / k, e > 0 ? -1 : 1);
            return (e > 0 ? "(" + s + ")" : s) + " \\times 10^{" + p + "}";
        }
        if (e > 0) {
            final int d = StatCheck.decimals(e);
            // 1234 ± 120: the digits below the error's are zeros
            return StatCheck.fixed(v, d) + " \\pm " + StatCheck.fixed(e, d);
        }
        final int d = decimals >= 0 ? decimals : v == Math.rint(v) ? 0 : Math.max(0, 2 - (int) Math.floor(Math.log10(Math.max(1e-300, Math.abs(v)))));
        return StatCheck.fixed(v, d);
    }

    // ------------------------------------------------------------------
    // Working them out
    // ------------------------------------------------------------------

    /** Something to work out from the values of the quantities that follow from nothing. */
    private interface Fun {
        double at(double[] x);
    }

    /** What a relation may call, beside the functions of Hepstats' formulas. */
    record Call(String name, String args, String what, int least, int most, ToDoubleFunction<double[]> value) {
    }

    static final List<Call> CALLS = List.of(
        new Call("err", "x", "the error of a quantity", 1, 1, null),
        new Call("file", "\"fit.csv\", \"row\", \"column\"", "a value from a file an analysis writes", 2, 3, null),
        new Call("counts", "n", "√n, the error of a count", 1, 1, a -> Math.sqrt(a[0])),
        new Call("quadrature", "a, b, ...", "errors added in quadrature", 1, 20, Hepstats::quadrature),
        new Call("z_poisson", "n, b", "the significance of n events over b", 2, 2, a -> Hepstats.zPoisson(a[0], a[1]).z()),
        new Call("z_bi", "n, b, err(b)", "the same, the background uncertain", 3, 3, a -> Hepstats.zBiUncertain(a[0], a[1], a[2]).z()),
        new Call("z_asimov", "s, b, err(b)", "the significance expected of s over b", 2, 3, a -> Hepstats.zAsimov(a[0], a[1], a.length > 2 ? a[2] : 0)),
        new Call("upper_limit", "n, b", "the upper limit on the signal at 95%", 2, 3, a -> Hepstats.upperLimit(a[0], a[1], a.length > 2 ? a[2] : 0.95, "cls")),
        new Call("z_to_p", "z", "the p-value of a significance", 1, 1, a -> Hepstats.zToP(a[0])),
        new Call("p_to_z", "p", "the significance of a p-value", 1, 1, a -> Hepstats.pToZ(a[0])),
        new Call("chi2_prob", "chi2, ndf", "the p-value of a χ²", 2, 2, a -> Hepstats.chi2Sf(a[0], a[1])),
        new Call("efficiency_error", "k, n", "the error of k/n", 2, 2, a -> Math.sqrt(Math.max(0, a[0] / a[1] * (1 - a[0] / a[1]) / a[1]))),
        new Call("pull", "a, err(a), b, err(b)", "how far apart two measurements are", 4, 4, a -> (a[0] - a[2]) / Math.hypot(a[1], a[3])),
        new Call("average", "a, err(a), b, err(b), ...", "the weighted average", 2, 40, a -> average(a)[0]),
        new Call("average_error", "a, err(a), b, err(b), ...", "its error", 2, 40, a -> average(a)[1]));

    private static double[] average(double[] a) {
        final double[] x = new double[a.length / 2], e = new double[a.length / 2];
        for (int k = 0; k < x.length; k++) {
            x[k] = a[2 * k];
            e[k] = a[2 * k + 1];
        }
        final Hepstats.Average w = Hepstats.weightedAverage(x, e);
        return new double[] {w.mean(), w.error()};
    }

    private static final class Worker {
        final Map<String, Quantity> all;
        final Path folder;
        final List<Quantity> free = new ArrayList<>();
        final Map<String, Fun> funs = new HashMap<>();
        final Map<String, Integer> state = new HashMap<>();

        Worker(Map<String, Quantity> all, Path folder) {
            this.all = all;
            this.folder = folder;
        }

        private double[] values() {
            return free.stream().mapToDouble(q -> q.now).toArray();
        }

        /** Makes a quantity one that others follow from. */
        private Fun free(Quantity q, double value, double error) {
            q.now = value;
            q.nowError = error;
            final int k = free.size();
            free.add(q);
            return x -> k < x.length ? x[k] : q.now;
        }

        Fun of(String name) {
            final Quantity q = all.get(name);
            if (q == null) {
                throw new IllegalArgumentException("there is no quantity called " + name);
            }
            if (funs.containsKey(name)) {
                if (!q.trouble.isEmpty()) {
                    throw new IllegalArgumentException(name + " is not known");
                }
                return funs.get(name);
            }
            if (!q.follows()) {
                final Fun f = free(q, q.value, q.error);
                funs.put(name, f);
                return f;
            }
            if (state.getOrDefault(name, 0) == 1) {
                throw new IllegalArgumentException(name + " follows from itself");
            }
            state.put(name, 1);
            Fun f = x -> Double.NaN;
            try {
                f = follow(q);
            } catch (IllegalArgumentException | ArithmeticException e) {
                q.trouble = e.getMessage() == null ? "it cannot be worked out" : e.getMessage();
                funs.put(name, f);
                state.put(name, 2);
                throw new IllegalArgumentException(name + " is not known: " + q.trouble);
            }
            funs.put(name, f);
            state.put(name, 2);
            return f;
        }

        private Fun follow(Quantity q) {
            final String r = q.relation;
            final double[] given = fromFile(r);
            if (given != null) {
                return free(q, given[0], given[1]);
            }
            // "value ± error": the error is worked out on its own
            int cut = r.indexOf('±'), width = 1;
            if (cut < 0) {
                cut = r.indexOf("+-");
                width = 2;
            }
            if (cut < 0) {
                cut = r.indexOf("\\pm");
                width = 3;
            }
            final Fun f = compile(cut < 0 ? r : r.substring(0, cut));
            final double v = f.at(values());
            if (Double.isNaN(v) || Double.isInfinite(v)) {
                throw new IllegalArgumentException("its relation gives no number");
            }
            if (cut >= 0) {
                final double e = Math.abs(compile(r.substring(cut + width)).at(values()));
                return free(q, v, e);
            }
            q.now = v;
            final double[] x = values();
            final double[][] cov = new double[x.length][x.length];
            boolean any = false;
            for (int k = 0; k < x.length; k++) {
                cov[k][k] = free.get(k).nowError * free.get(k).nowError;
                any |= cov[k][k] > 0;
            }
            if (any) {
                final Derivatives.Propagated p = Hepstats.propagate(y -> new double[] {f.at(y)}, x, cov);
                q.nowError = p.errors()[0];
                // what does not depend on any of them has the zero of rounding
                if (Double.isNaN(q.nowError) || q.nowError < 1e-9 * Math.abs(v)) {
                    q.nowError = 0;
                }
            }
            return f;
        }

        private double error(String name) {
            of(name);
            return all.get(name).nowError;
        }

        private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*");

        /** Reads a formula: the quantities it names, the functions it calls. */
        private Fun compile(String text) {
            String t = text.strip();
            final List<String> names = new ArrayList<>();
            final List<Fun> funs = new ArrayList<>();
            final Map<String, Integer> index = new HashMap<>();
            final StringBuilder out = new StringBuilder();
            final Set<String> known = new LinkedHashSet<>(Expr.functions());
            int k = 0;
            while (k < t.length()) {
                final char c = t.charAt(k);
                if (c == '\\' && k + 1 < t.length() && Character.isLetter(t.charAt(k + 1))) {
                    k++;
                    continue;
                }
                final Matcher m = NAME.matcher(t).region(k, t.length());
                final boolean digit = k > 0 && Character.isDigit(t.charAt(k - 1)) && (c == 'e' || c == 'E');
                if (digit || !m.lookingAt()) {
                    out.append(c == '×' ? '*' : c == '−' ? '-' : c);
                    k++;
                    continue;
                }
                final String name = m.group();
                int p = m.end();
                while (p < t.length() && t.charAt(p) == ' ') {
                    p++;
                }
                if (p < t.length() && t.charAt(p) == '(' && !all.containsKey(name)) {
                    if (known.contains(name)) {
                        out.append(name);
                        k = m.end();
                        continue;
                    }
                    final int shut = closing(t, p);
                    if (shut < 0) {
                        throw new IllegalArgumentException("a ) is missing after " + name);
                    }
                    final Fun f = call(name, t.substring(p + 1, shut));
                    final String z = "zz" + funs.size() + "q";
                    names.add(z);
                    funs.add(f);
                    out.append(z);
                    k = shut + 1;
                    continue;
                }
                if (name.equals("pi") && !all.containsKey(name)) {
                    out.append(name);
                } else {
                    if (!index.containsKey(name)) {
                        final String z = "zz" + funs.size() + "q";
                        index.put(name, funs.size());
                        names.add(z);
                        funs.add(of(name));
                    }
                    out.append("zz").append(index.get(name)).append('q');
                }
                k = m.end();
            }
            final Expr e = Expr.parse(out.toString(), names, false);
            return x -> {
                final double[] v = new double[funs.size()];
                for (int i = 0; i < v.length; i++) {
                    v[i] = funs.get(i).at(x);
                }
                return e.eval(v, new double[0]);
            };
        }

        private Fun call(String name, String args) {
            final Call c = CALLS.stream().filter(q -> q.name.equals(name)).findFirst().orElseThrow(() -> new IllegalArgumentException(
                "there is no function called " + name));
            if (name.equals("err")) {
                final double e = error(args.strip().replace("\\", ""));
                return x -> e;
            }
            final List<Fun> fs = new ArrayList<>();
            for (String a : split(args)) {
                fs.add(compile(a));
            }
            if (c.value == null || fs.size() < c.least || fs.size() > c.most) {
                throw new IllegalArgumentException(name + " is written " + name + "(" + c.args + ")");
            }
            return x -> c.value.applyAsDouble(fs.stream().mapToDouble(f -> f.at(x)).toArray());
        }

        private static final Pattern FILE = Pattern.compile("\\s*file\\s*\\(\\s*\"([^\"]+)\"\\s*,\\s*\"([^\"]+)\"\\s*(?:,\\s*\"([^\"]+)\"\\s*)?\\)\\s*");

        private double[] fromFile(String r) {
            final Matcher m = FILE.matcher(r);
            if (!m.matches()) {
                return null;
            }
            final Path p = folder == null ? Path.of(m.group(1)) : folder.resolve(m.group(1));
            if (!Files.isRegularFile(p)) {
                throw new IllegalArgumentException("there is no file " + m.group(1));
            }
            final double[] v = cell(p, m.group(2), m.group(3));
            if (v == null) {
                throw new IllegalArgumentException(m.group(1) + " has no number for " + m.group(2) + (m.group(3) == null ? "" : ", "
                    + m.group(3)));
            }
            return v;
        }
    }

    static int closing(String t, int open) {
        int depth = 0;
        for (int k = open; k < t.length(); k++) {
            depth += t.charAt(k) == '(' ? 1 : t.charAt(k) == ')' ? -1 : 0;
            if (depth == 0) {
                return k;
            }
        }
        return -1;
    }

    private static List<String> split(String args) {
        final List<String> out = new ArrayList<>();
        int depth = 0, from = 0;
        for (int k = 0; k < args.length(); k++) {
            final char c = args.charAt(k);
            depth += c == '(' ? 1 : c == ')' ? -1 : 0;
            if (c == ',' && depth == 0) {
                out.add(args.substring(from, k));
                from = k + 1;
            }
        }
        out.add(args.substring(from));
        return out;
    }

    private static void work(Map<String, Quantity> all, Path folder) {
        final Worker w = new Worker(all, folder);
        for (String name : all.keySet()) {
            try {
                w.of(name);
            } catch (IllegalArgumentException e) {
                final Quantity q = all.get(name);
                q.trouble = q.trouble.isEmpty() ? String.valueOf(e.getMessage()) : q.trouble;
            }
        }
    }

    // ------------------------------------------------------------------
    // Files of results
    // ------------------------------------------------------------------

    private record Kept(long stamp, List<String> lines) {
    }

    private static final Map<Path, Kept> FILES = new HashMap<>();
    private static final Pattern PAIR = Pattern.compile("([-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?)(?:\\s*(?:±|\\+/-|\\+-|\\\\pm)\\s*((?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?))?");

    private static synchronized List<String> lines(Path p) throws IOException {
        final long stamp = Files.getLastModifiedTime(p).toMillis();
        final Kept k = FILES.get(p);
        if (k != null && k.stamp == stamp) {
            return k.lines;
        }
        if (Files.size(p) > 4_000_000) {
            throw new IOException("too long");
        }
        final List<String> l = List.of(new String(Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8).split("\\r?\\n"));
        FILES.put(p, new Kept(stamp, l));
        return l;
    }

    /**
     * A value of a file of results: of a table, where a row and a column meet (its error in the column next to it when
     * that is called error, or written after ±); of a list of names and values (name = 1.2 +- 0.1, "name": 1.2), by its
     * name.
     */
    static double[] cell(Path p, String row, String column) {
        final List<String> l;
        try {
            l = lines(p);
        } catch (IOException e) {
            return null;
        }
        if (column == null) {
            final Pattern named = Pattern.compile("^\\s*[\"']?" + Pattern.quote(row) + "[\"']?\\s*[=:,;\\t ]\\s*(.*)$", Pattern.CASE_INSENSITIVE);
            for (String s : l) {
                final Matcher m = named.matcher(s);
                if (m.matches()) {
                    final Matcher v = PAIR.matcher(m.group(1));
                    if (v.find() && m.group(1).substring(0, v.start()).matches("[\\s\"'\\[(=:,;]*")) {
                        double e = v.group(2) == null ? 0 : Double.parseDouble(v.group(2));
                        if (v.group(2) == null && v.end() < m.group(1).length()) {
                            // "name, 1.2, 0.1": a value, then its error
                            final Matcher next = Pattern.compile("^\\s*[,;\\t ]\\s*((?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?)\\s*[)\\]]?\\s*[,;]?\\s*$").matcher(m
                                .group(1).substring(v.end()));
                            e = next.find() ? Double.parseDouble(next.group(1)) : 0;
                        }
                        return new double[] {Double.parseDouble(v.group(1)), e};
                    }
                }
            }
            return null;
        }
        String[] head = null;
        String by = null;
        for (String s : l) {
            if (s.isBlank()) {
                continue;
            }
            final String line = s.startsWith("#") ? s.substring(1).strip() : s;
            if (by == null) {
                by = line.contains("\t") ? "\\t" : line.contains(";") ? ";" : line.contains(",") ? "," : "\\s+";
            }
            final String[] c = Arrays.stream(line.split(by, -1)).map(x -> x.strip().replaceAll("^[\"']|[\"']$", "")).toArray(String[]::new);
            if (head == null) {
                head = c;
                continue;
            }
            if (!c[0].equalsIgnoreCase(row)) {
                continue;
            }
            for (int k = 0; k < Math.min(head.length, c.length); k++) {
                if (head[k].equalsIgnoreCase(column)) {
                    final Matcher v = PAIR.matcher(c[k]);
                    if (!v.find()) {
                        return null;
                    }
                    double e = v.group(2) == null ? 0 : Double.parseDouble(v.group(2));
                    if (v.group(2) == null && k + 1 < Math.min(head.length, c.length) && head[k + 1].toLowerCase(Locale.ROOT).matches(
                        "(?:" + Pattern.quote(column.toLowerCase(Locale.ROOT)) + ")?[ _.-]*(?:err|error|unc|uncertainty|sigma|stat|±).*")) {
                        final Matcher w = PAIR.matcher(c[k + 1]);
                        e = w.find() ? Math.abs(Double.parseDouble(w.group(1))) : 0;
                    }
                    return new double[] {Double.parseDouble(v.group(1)), e};
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // A number of the text made a quantity
    // ------------------------------------------------------------------

    /** Every place of the document where a text stands as a number of its own. */
    static List<Edit> everywhere(TexModel m, String number, Function<Boolean, String> with) {
        final List<Edit> out = new ArrayList<>();
        final Pattern p = Pattern.compile("(?<![\\w.\\\\-])" + Pattern.quote(number) + "(?![\\w]|\\.\\d)");
        for (Source s : m.sources.values()) {
            if (String.valueOf(s.file.getFileName()).endsWith(".bib")) {
                continue;
            }
            final Matcher x = p.matcher(s.text);
            while (x.find()) {
                final byte mode = s.mode[x.start()];
                if (mode != TexModel.TEXT && mode != TexModel.MATH || s.file.equals(m.main) && x.start() < m.documentAt) {
                    continue;
                }
                final boolean math = mode == TexModel.MATH;
                String w = with.apply(math);
                // a letter after a command would be read as its name
                if (math && x.end() < s.text.length() && Character.isLetter(s.text.charAt(x.end()))) {
                    w += " ";
                }
                out.add(new Edit(s.file, x.start(), x.end(), w));
            }
        }
        return out;
    }
}
