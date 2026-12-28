package com.sphere.core.commands;

import com.sphere.core.bridge.Bridge;
import com.sphere.core.hepstats.Catalog;
import com.sphere.core.hepstats.Catalog.Entry;
import com.sphere.core.hepstats.Derivatives;
import com.sphere.core.hepstats.Expr;
import com.sphere.core.hepstats.Hepstats;
import com.sphere.core.hepstats.HepstatsCheck;
import com.sphere.core.hepstats.HepstatsCode;
import com.sphere.core.hepstats.HepstatsCode.Lang;
import com.sphere.core.hepstats.HepstatsSettings;
import com.sphere.core.hepstats.HepstatsSettings.Context;
import com.sphere.core.hepstats.Pointed;
import com.sphere.core.hepstats.Sample;
import com.sphere.utils.AppLogger;

import java.awt.GraphicsEnvironment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The console of Hepstats: the statistics and error analyses of high-energy physics, listed, shown, run, written as
 * C++, ROOT, Python or Julia, put into SphereCoder, and the lists each place of Sphere shows chosen.
 */
final class HepstatsCommands {

    private HepstatsCommands() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    private interface Body {
        void run(Args a) throws Exception;
    }

    private static void reg(String sub, String description, Body body) {
        final String name = sub.isEmpty() ? ":hepstats" : ":hepstats " + sub;
        CommandDefinitions.register(name, description, (i, c) -> {
            final Args a = new Args(Handlers.args(i, name));
            try {
                body.run(a);
            } catch (Exception e) {
                AppLogger.error(name + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        });
    }

    static void register() {
        reg("", "Hepstats: the statistics and error analyses of high-energy physics (derivatives with their errors, error"
            + " propagation, intervals, limits, significances, efficiencies, fits, tests), for every part of Sphere and for"
            + " C++, ROOT, Python and Julia programs. Alone: the Hepstats window, where what each place shows is chosen",
            a -> open(a));
        reg("help", "What :hepstats does from the console, and what a formula may contain", a -> help());
        reg("list", "The branches of Hepstats and their entries. Usage: :hepstats list [branch | words]", HepstatsCommands::list);
        reg("show", "An entry: what it does, what it reads, its parameters, the places that show it, its code."
            + " Usage: :hepstats show <entry> [--cpp|--root|--python|--julia]", HepstatsCommands::show);
        reg("run", "Computes entries, on their parameters or on what the mouse last pointed at."
            + " Usage: :hepstats run <entries | branch> [name=value ...] [--here]", HepstatsCommands::run);
        reg("derive", "The derivatives of a formula (or of several, parted by ';') and their errors, computed numerically:"
            + " the gradient, or the Hessian, at a point or at K points. Usage: :hepstats derive <f[; g ...]> x=1 [y=2 ...]"
            + " [--hessian] [--rtol 1e-8]; K points: x=1,2,3 y=4,5,6 (y=4: the same at each)", HepstatsCommands::derive);
        reg("propagate", "The value of a formula (or of several, parted by ';') and its error from those of its variables:"
            + " first order, second order and Monte Carlo; at K points, first order. Usage: :hepstats propagate <f[; g ...]>"
            + " x=2±0.1 y=3±0.2 [--corr \"1 0.3; 0.3 1\"] [--rtol 1e-8]; K points: x=1±0.1,2±0.1 or x=1,2,3±0.1",
            HepstatsCommands::propagate);
        reg("code", "The code of entries, a branch or all of them, in C++, a ROOT macro, Python or Julia: printed, or"
            + " written to a file and opened in SphereCoder. Usage: :hepstats code <entries | branch | all>"
            + " [--cpp|--root|--python|--julia] [--here] [--to file]", HepstatsCommands::code);
        reg("places", "What each place of Sphere shows: plot, tree, snn, chart, code", a -> places());
        reg("select", "Chooses what a place shows. Usage: :hepstats select <plot|tree|snn|chart|code> <entries | branches>",
            a -> choose(a, 0));
        reg("add", "Adds entries to what a place shows. Usage: :hepstats add <place> <entries | branches>", a -> choose(a, 1));
        reg("remove", "Removes entries from what a place shows. Usage: :hepstats remove <place> <entries | branches>",
            a -> choose(a, -1));
        reg("reset", "What a place shows back to Sphere's choice. Usage: :hepstats reset <place>", HepstatsCommands::reset);
        reg("set", "Chooses a parameter of an entry, kept for the places and the code. Usage: :hepstats set <entry>"
            + " name=value [name=value ...] (name= alone: back to the default)", HepstatsCommands::set);
        reg("lens", "Turns the card that follows the mouse over plots and arrows on or off. Usage: :hepstats lens on|off",
            HepstatsCommands::lens);
        reg("check", "Holds the four languages of Hepstats to one another: every entry computed by Java and by the program"
            + " Hepstats writes, then compared number by number. Usage: :hepstats check [python|cpp|julia|all]",
            HepstatsCommands::check);
        reg("files", "Where the libraries of Hepstats are, and how a C++, Python or Julia program includes them",
            a -> files());
        CommandDefinitions.register(":scode hepstats", "Puts Hepstats into the program open in SphereCoder at the caret (an"
            + " entry, a branch or all of them, what the file needs included added at its head), or writes a new program"
            + " and opens it. Usage: :scode hepstats [entries | branch | all] [--cpp|--root|--python|--julia] [--new [name]]"
            + " [--here]", (i, c) -> {
                final Args a = new Args(Handlers.args(i, ":scode hepstats"));
                try {
                    scode(a);
                } catch (Exception e) {
                    AppLogger.error(":scode hepstats: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Arguments
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Args {
        final List<String> plain = new ArrayList<>();
        final Map<String, List<String>> ops = new LinkedHashMap<>();
        final Map<String, String> values = new LinkedHashMap<>();
        final String text;

        /** The options followed by a value. */
        private static final java.util.Set<String> VALUED = java.util.Set.of("to", "corr", "rtol", "new");

        Args(String text) {
            this.text = text == null ? "" : text.trim();
            String pending = null;
            for (String w : ClhepCommands.tokens(this.text)) {
                if (w.startsWith("--") && w.length() > 2 && Character.isLetter(w.charAt(2))) {
                    final String k = w.substring(2).toLowerCase(Locale.ROOT);
                    ops.put(k, new ArrayList<>());
                    pending = VALUED.contains(k) ? k : null;
                } else if (pending != null) {
                    ops.get(pending).add(w);
                    pending = null;
                } else if (w.matches("[A-Za-z_][A-Za-z_0-9]*=.*")) {
                    final int k = w.indexOf('=');
                    values.put(w.substring(0, k), w.substring(k + 1));
                } else {
                    plain.add(w);
                }
            }
        }

        boolean has(String o) {
            return ops.containsKey(o);
        }

        String opt(String o, String fallback) {
            final List<String> v = ops.get(o);
            return v == null || v.isEmpty() ? fallback : String.join(" ", v);
        }

        String words() {
            return String.join(" ", plain);
        }

        /** The language asked with --cpp, --root, --python or --julia; null when none. */
        Lang lang() {
            for (String k : ops.keySet()) {
                final Lang l = Lang.of(k);
                if (l != null) {
                    return l;
                }
            }
            return null;
        }
    }

    private static Sample here(Args a) {
        if (!a.has("here")) {
            return null;
        }
        final Sample s = Pointed.sample();
        if (s == null) {
            throw new IllegalArgumentException("the mouse has pointed at nothing yet: hover a plot, a branch or an SNN arrow");
        }
        return s;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The window, the list, an entry
    // ------------------------------------------------------------------------------------------------------------------

    private static void open(Args a) {
        if (!a.plain.isEmpty()) {
            AppLogger.warn("':hepstats " + a.text + "' is not a Hepstats command; ':hepstats list' names the entries, "
                + "':help hepstats' the commands.");
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            help();
            return;
        }
        com.sphere.core.hepstats.ui.HepstatsWindow.open(null, Pointed.sample(), null);
        AppLogger.info("Hepstats: " + Catalog.all().size() + " entries in " + Catalog.Branch.values().length
            + " branches. The window chooses what each place shows; ':hepstats help' says what else :hepstats does here.");
    }

    private static void help() {
        AppLogger.raw(String.join("\n",
            "Hepstats: " + Catalog.all().size() + " statistics and error analyses in " + Catalog.Branch.values().length + " branches",
            "  :hepstats list [branch | words]          the branches and their entries",
            "  :hepstats show <entry>                   what it does, its parameters, its code",
            "  :hepstats run <entries> [k=v] [--here]   computed, on their parameters or on what the mouse pointed at",
            "  :hepstats derive <f> x=1 [y=2]           the gradient with its errors, or the Hessian (--hessian)",
            "  :hepstats propagate <f> x=2±0.1 ...      the error of a formula from its variables'",
            "                                           (several formulas: \"f; g\"; K points at once: x=1,2,3 y=4)",
            "  :hepstats code <entries|branch|all> --python|--cpp|--root|--julia [--to file]",
            "  :scode hepstats <entries|branch|all>     into the program open in SphereCoder, at the caret",
            "  :hepstats places | select | add | remove | reset    what plots, trees, the SNN, charts and code show",
            "  :hepstats set <entry> name=value         a parameter chosen for good",
            "  :hepstats check [python|cpp|julia|all]   the languages held to one another",
            "  :hepstats files                          how C++, Python and Julia programs include Hepstats",
            "  A formula has + - * / ^, < <= > >= == !=, && || !, a choice (x < 2 ? x : 4 - x), pi, and these functions:"));
        StringBuilder line = new StringBuilder("   ");
        for (String f : Expr.functions()) {
            if (line.length() + f.length() > 110) {
                AppLogger.raw(line.toString());
                line = new StringBuilder("   ");
            }
            line.append(' ').append(f);
        }
        AppLogger.raw(line.toString());
    }

    private static void list(Args a) {
        final String w = a.words();
        final Catalog.Branch only = w.isEmpty() ? null : Catalog.branch(w);
        final List<Entry> found = w.isEmpty() || only != null ? null : Catalog.find(w);
        if (found != null && found.isEmpty()) {
            AppLogger.warn("No entry matches '" + w + "'.");
            return;
        }
        final StringBuilder sb = new StringBuilder();
        for (Catalog.Branch b : Catalog.Branch.values()) {
            if (only != null && b != only) {
                continue;
            }
            final List<Entry> es = new ArrayList<>();
            for (Entry e : Catalog.of(b)) {
                if (found == null || found.contains(e)) {
                    es.add(e);
                }
            }
            if (es.isEmpty()) {
                continue;
            }
            sb.append(b.title).append(" (").append(b.key).append("): ").append(b.help).append('\n');
            for (Entry e : es) {
                sb.append(String.format(Locale.ROOT, "  %-28s %s%s%n", e.id, e.title,
                    e.reads().isEmpty() ? "" : "  [" + e.needs() + "]"));
            }
        }
        AppLogger.raw(sb.toString().stripTrailing());
    }

    private static Entry entry(String id) {
        final Entry e = Catalog.get(id);
        if (e == null) {
            final List<Entry> near = Catalog.find(id);
            throw new IllegalArgumentException("no entry '" + id + "'" + (near.isEmpty() ? "" : "; perhaps " + near.get(0).id));
        }
        return e;
    }

    private static void show(Args a) {
        if (a.plain.isEmpty()) {
            throw new IllegalArgumentException("which entry? ':hepstats list' names them");
        }
        final Entry e = entry(a.plain.get(0));
        final StringBuilder sb = new StringBuilder();
        sb.append(e.title).append("  (").append(e.id).append(", ").append(e.branch.title).append(")\n");
        sb.append("  ").append(e.help).append('\n');
        if (!e.reads().isEmpty()) {
            sb.append("  reads ").append(e.needs()).append(e.worksOnNumbers() ? ", or works on its parameters" : "").append('\n');
        }
        final Map<String, String> chosen = HepstatsSettings.params(e);
        for (Catalog.Param p : e.params()) {
            sb.append(String.format(Locale.ROOT, "  %-16s = %-24s %s%s%s%n", p.name,
                chosen.getOrDefault(p.name, p.value.isEmpty() ? "(blank)" : p.value), p.help,
                p.choices.isEmpty() ? "" : " (" + String.join(", ", p.choices) + ")",
                p.bind() == null ? "" : "; on a plot: " + p.bind().help));
        }
        final List<String> places = new ArrayList<>();
        for (Context c : Context.values()) {
            if (HepstatsSettings.isSelected(c, e.id)) {
                places.add(c.key);
            }
        }
        sb.append("  shown in: ").append(places.isEmpty() ? "no place" : String.join(", ", places)).append('\n');
        final Lang lang = a.lang() == null ? Lang.PYTHON : a.lang();
        sb.append("  ").append(lang.title).append(":\n");
        sb.append(HepstatsCode.indent(HepstatsCode.block(lang, List.of(e), e.worksOnNumbers() ? Sample.none() : Sample.example(),
            HepstatsSettings.given(), false).stripTrailing(), "    "));
        AppLogger.raw(sb.toString());
    }

    private static void run(Args a) {
        if (a.plain.isEmpty()) {
            throw new IllegalArgumentException("which entries? ':hepstats run poisson_interval n=7', ':hepstats run descriptive"
                + " --here'");
        }
        final List<Entry> es = Catalog.select(a.words());
        final Sample s = here(a);
        final StringBuilder sb = new StringBuilder();
        if (s != null) {
            sb.append(s.summary()).append('\n');
        }
        for (Entry e : es) {
            final Map<String, String> given = new LinkedHashMap<>(HepstatsSettings.params(e));
            for (Map.Entry<String, String> kv : a.values.entrySet()) {
                if (e.param(kv.getKey()) != null) {
                    given.put(kv.getKey(), kv.getValue());
                }
            }
            if (s == null && !e.worksOnNumbers()) {
                sb.append(String.format(Locale.ROOT, "  %-30s needs %s (--here: what the mouse pointed at)%n", e.title, e.needs()));
                continue;
            }
            final Catalog.Line l = e.line(s == null ? Sample.none() : s, given);
            sb.append(String.format(Locale.ROOT, "  %-30s %s%s%n", l.label(), l.failed() ? "— " : "", l.text()));
        }
        AppLogger.result(sb.toString().stripTrailing());
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Derivatives and propagation from the console
    // ------------------------------------------------------------------------------------------------------------------

    private static void derive(Args a) {
        final String text = a.words();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("which formula? ':hepstats derive sin(x)*exp(-x) x=1'");
        }
        final List<Expr> fs = Catalog.formulas(text, new ArrayList<>(a.values.keySet()), true);
        final List<String> vars = fs.get(0).variables();
        final double[][] rows = new double[vars.size()][];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = Catalog.vector(value(a, vars.get(i), "<value>"));
        }
        final double[][] xs = Catalog.points(rows, vars, "the point");
        final Derivatives.Options o = options(a);
        final List<String> names = new ArrayList<>();
        final List<List<String>> found = new ArrayList<>();
        for (int k = 0; k < xs[0].length; k++) {
            found.add(new ArrayList<>());
        }
        int calls = 0;
        if (a.has("hessian")) {
            for (int m = 0; m < fs.size(); m++) {
                final Expr f = fs.get(m);
                final List<Derivatives.Result> hs = Derivatives.hessian(v -> f.eval(v, null), xs, o);
                calls += hs.get(0).calls();
                for (int i = 0; i < vars.size(); i++) {
                    for (int j = i; j < vars.size(); j++) {
                        names.add("∂²" + output(fs, m) + "/∂" + vars.get(i) + (i == j ? "²" : "∂" + vars.get(j)));
                        for (int k = 0; k < found.size(); k++) {
                            found.get(k).add(Derivatives.said(hs.get(k).value()[i][j], hs.get(k).error()[i][j]));
                        }
                    }
                }
            }
        } else {
            final List<Derivatives.Result> ds = Derivatives.derivative(Catalog.outputs(fs), xs, o);
            calls = ds.get(0).calls();
            for (int m = 0; m < fs.size(); m++) {
                for (int i = 0; i < vars.size(); i++) {
                    names.add("∂" + output(fs, m) + "/∂" + vars.get(i));
                    for (int k = 0; k < found.size(); k++) {
                        found.get(k).add(Derivatives.said(ds.get(k).value()[m][i], ds.get(k).error()[m][i]));
                    }
                }
            }
        }
        AppLogger.result(heading(fs, vars, xs) + table(vars, xs, names, found) + "  (" + calls + " calls)");
    }

    private static void propagate(Args a) {
        final String text = a.words();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("which formula? ':hepstats propagate x*y/z x=2±0.1 y=3±0.2 z=4±0.1'");
        }
        final List<Expr> fs = Catalog.formulas(text, new ArrayList<>(a.values.keySet()), true);
        final List<String> vars = fs.get(0).variables();
        final double[][] rows = new double[vars.size()][];
        final double[][] errs = new double[vars.size()][];
        for (int i = 0; i < rows.length; i++) {
            final double[][] ve = valuesAndErrors(value(a, vars.get(i), "<value>±<error>"));
            rows[i] = ve[0];
            errs[i] = ve[1];
        }
        final double[][] xs = Catalog.points(rows, vars, "the point");
        final double[][] es = Catalog.points(errs, vars, "the errors");
        final double[][] corr = a.has("corr") ? Catalog.matrix(a.opt("corr", "")) : null;
        final java.util.function.Function<double[], double[]> g = Catalog.outputs(fs);
        final List<double[][]> covs = new ArrayList<>();
        for (int k = 0; k < es[0].length; k++) {
            covs.add(covariance(es, k, corr));
        }
        final List<String> names = new ArrayList<>();
        final List<List<String>> found = new ArrayList<>();
        if (xs[0].length > 1 || covs.size() > 1) {
            final List<Derivatives.Propagated> all = Derivatives.propagateEach(g, xs, covs, options(a));
            for (int m = 0; m < fs.size(); m++) {
                names.add(output(fs, m));
            }
            for (Derivatives.Propagated p : all) {
                final List<String> row = new ArrayList<>();
                for (int m = 0; m < fs.size(); m++) {
                    row.add(new Hepstats.Value(p.y()[m], p.errors()[m]).toString());
                }
                found.add(row);
            }
            AppLogger.result(heading(fs, vars, xs) + table(vars, xs, names, found) + "  (first order)");
            return;
        }
        final double[] x = new double[xs.length];
        for (int i = 0; i < x.length; i++) {
            x[i] = xs[i][0];
        }
        final double[][] cov = covs.get(0);
        final Derivatives.Propagated first = Derivatives.propagate(g, x, cov, options(a));
        final Derivatives.Propagated second = Derivatives.propagateSecondOrder(g, x, cov, options(a));
        final Derivatives.MonteCarlo mc = Hepstats.propagateMc(g, x, cov, 100000, 1);
        final StringBuilder sb = new StringBuilder(heading(fs, vars, xs));
        for (int m = 0; m < fs.size(); m++) {
            if (fs.size() > 1) {
                sb.append("  ").append(output(fs, m)).append('\n');
            }
            sb.append(String.format(Locale.ROOT, "  first order   %s%n  second order  %s%n"
                    + "  Monte Carlo   %s, 68%% of draws in [%s, %s]%n", new Hepstats.Value(first.y()[m], first.errors()[m]),
                new Hepstats.Value(second.y()[m], second.errors()[m]),
                new Hepstats.Value(mc.mean()[m], Math.sqrt(mc.cov()[m][m])),
                Hepstats.fmt(mc.quantiles()[m][0]), Hepstats.fmt(mc.quantiles()[m][2])));
        }
        for (int m = 0; m < fs.size(); m++) {
            for (int n = m + 1; n < fs.size(); n++) {
                sb.append("  correlation of ").append(output(fs, m)).append(" and ").append(output(fs, n)).append(": ")
                    .append(Hepstats.fmt(first.cov()[m][n] / (first.errors()[m] * first.errors()[n]))).append(" (first order)\n");
            }
        }
        AppLogger.result(sb.toString().stripTrailing());
    }

    private static Derivatives.Options options(Args a) {
        return new Derivatives.Options().rtol(Catalog.number(a.opt("rtol", "0")));
    }

    private static String value(Args a, String variable, String form) {
        final String v = a.values.get(variable);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("give " + variable + "=" + form + " (several parted by ',': K points)");
        }
        return v;
    }

    /** "2±0.1", "1,2,3±0.1" (one error for all, or one for each) or "1±0.1,2±0.2": the values, and their errors. */
    private static double[][] valuesAndErrors(String text) {
        final String t = text.replace("+/-", "±").replace("+-", "±");
        if (t.indexOf('±') == t.lastIndexOf('±')) {
            final String[] ve = t.split("±", 2);
            return new double[][] {Catalog.vector(ve[0]), ve.length > 1 ? Catalog.vector(ve[1]) : new double[1]};
        }
        final String[] parts = t.trim().split("[,;\\s]+");
        final double[][] out = new double[2][parts.length];
        for (int k = 0; k < parts.length; k++) {
            final String[] ve = parts[k].split("±", 2);
            out[0][k] = Catalog.number(ve[0]);
            out[1][k] = ve.length > 1 ? Catalog.number(ve[1]) : 0;
        }
        return out;
    }

    /** The covariance of the variables at point k, from their errors there and their correlations (null: none). */
    private static double[][] covariance(double[][] errors, int k, double[][] corr) {
        final int n = errors.length;
        final double[][] cov = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                cov[i][j] = (i == j ? 1 : corr == null ? 0 : corr[i][j]) * errors[i][k] * errors[j][k];
            }
        }
        return cov;
    }

    /** What formula m is called: f, or f1, f2... when there are several. */
    private static String output(List<Expr> fs, int m) {
        return fs.size() == 1 ? "f" : "f" + (m + 1);
    }

    /** The formulas, and the point when there is one. */
    private static String heading(List<Expr> fs, List<String> vars, double[][] xs) {
        final StringBuilder sb = new StringBuilder();
        for (int m = 0; m < fs.size(); m++) {
            sb.append(m > 0 ? ", " : "").append(fs.size() > 1 ? output(fs, m) + " = " : "").append(fs.get(m).text());
        }
        if (xs[0].length > 1) {
            return sb.append(" at ").append(xs[0].length).append(" points\n").toString();
        }
        sb.append(" at ");
        for (int i = 0; i < vars.size(); i++) {
            sb.append(i > 0 ? ", " : "").append(vars.get(i)).append(" = ").append(Hepstats.fmt(xs[i][0]));
        }
        return sb.append('\n').toString();
    }

    /** What was found: a line for each number at one point; at several, a line for each point and a column for each number. */
    private static String table(List<String> vars, double[][] xs, List<String> names, List<List<String>> found) {
        final StringBuilder sb = new StringBuilder();
        if (found.size() == 1) {
            int wide = 0;
            for (String n : names) {
                wide = Math.max(wide, n.length());
            }
            for (int i = 0; i < names.size(); i++) {
                sb.append("  ").append(String.format("%-" + wide + "s", names.get(i))).append(" = ").append(found.get(0).get(i))
                    .append('\n');
            }
            return sb.toString();
        }
        final List<List<String>> lines = new ArrayList<>();
        final List<String> head = new ArrayList<>(List.of(vars.size() == 1 ? vars.get(0) : "(" + String.join(", ", vars) + ")"));
        head.addAll(names);
        lines.add(head);
        final int[] wide = new int[head.size()];
        for (int k = 0; k < found.size(); k++) {
            final List<String> line = new ArrayList<>(List.of(Catalog.point(xs, k)));
            line.addAll(found.get(k));
            lines.add(line);
        }
        for (List<String> line : lines) {
            for (int c = 0; c < wide.length; c++) {
                wide[c] = Math.max(wide[c], line.get(c).length());
            }
        }
        for (List<String> line : lines) {
            final StringBuilder one = new StringBuilder(" ");
            for (int c = 0; c < wide.length; c++) {
                one.append(' ').append(String.format("%-" + wide[c] + "s", line.get(c))).append(' ');
            }
            sb.append(one.toString().stripTrailing()).append('\n');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Code
    // ------------------------------------------------------------------------------------------------------------------

    private static List<Entry> chosen(Args a) {
        return a.plain.isEmpty() ? HepstatsSettings.selected(Context.CODE) : Catalog.select(a.words());
    }

    private static void code(Args a) throws java.io.IOException {
        final Lang lang = a.lang() == null ? Lang.PYTHON : a.lang();
        final List<Entry> es = chosen(a);
        final Sample s = here(a);
        final Sample data = s != null ? s : Sample.example();
        final String name = HepstatsCode.identifier("hepstats_" + (a.plain.isEmpty() ? "code" : String.join("_", a.plain)));
        final String program = HepstatsCode.program(lang, name, "Hepstats: " + (a.plain.isEmpty() ? "the code list"
            : a.words()), es, data, HepstatsSettings.given(), false);
        if (!a.has("to")) {
            AppLogger.raw(program);
            return;
        }
        String to = a.opt("to", "");
        if (to.isEmpty()) {
            to = name + "." + lang.extension;
        }
        final Path file = Handlers.resolve(to).toPath().toAbsolutePath().normalize();
        if (Files.exists(file)) {
            throw new IllegalArgumentException(file + " exists; give another name with --to");
        }
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, program, StandardCharsets.UTF_8);
        AppLogger.result("Hepstats: " + es.size() + " entr" + (es.size() == 1 ? "y" : "ies") + " written to " + file);
        if (!GraphicsEnvironment.isHeadless()) {
            com.sphere.core.hepstats.ui.HepstatsMenu.openInCoder(file);
        }
    }

    private static void scode(Args a) throws Exception {
        final List<Entry> es = chosen(a);
        if (es.isEmpty()) {
            throw new IllegalArgumentException("no entry chosen");
        }
        final Sample s = here(a);
        if (GraphicsEnvironment.isHeadless()) {
            throw new IllegalArgumentException("SphereCoder needs a display; ':hepstats code ... --to file' writes the program");
        }
        final String what = a.plain.isEmpty() ? "code" : String.join("_", a.plain);
        if (a.has("new")) {
            final Lang lang = a.lang() == null ? Lang.PYTHON : a.lang();
            String name = a.opt("new", "");
            if (name.isEmpty()) {
                name = "hepstats_" + what;
            }
            com.sphere.core.hepstats.ui.HepstatsMenu.newProgram(es, s, lang, com.sphere.core.fs.WorkingDirectory.get(), name);
            return;
        }
        com.sphere.core.hepstats.ui.HepstatsMenu.insertIntoCoder(es, s, a.lang(), what);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The places' lists and the parameters
    // ------------------------------------------------------------------------------------------------------------------

    private static Context place(String word) {
        final Context c = Context.of(word);
        if (c == null) {
            throw new IllegalArgumentException("no place '" + word + "': plot, tree, snn, chart or code");
        }
        return c;
    }

    private static void places() {
        final StringBuilder sb = new StringBuilder();
        for (Context c : Context.values()) {
            sb.append(String.format(Locale.ROOT, "%-6s %s: %s%n", c.key, c.title, String.join(", ", HepstatsSettings.ids(c))));
        }
        AppLogger.raw(sb.toString().stripTrailing());
    }

    private static void choose(Args a, int how) {
        if (a.plain.size() < 2) {
            throw new IllegalArgumentException("which place and which entries? ':hepstats add plot z_poisson efficiency'");
        }
        final Context c = place(a.plain.get(0));
        final List<Entry> es = Catalog.select(String.join(" ", a.plain.subList(1, a.plain.size())));
        if (how == 0) {
            HepstatsSettings.select(c, es.stream().map(e -> e.id).distinct().toList());
        } else {
            HepstatsSettings.change(c, es, how > 0);
        }
        final List<String> ids = HepstatsSettings.ids(c);
        AppLogger.result(c.title + " shows " + ids.size() + " entr" + (ids.size() == 1 ? "y" : "ies") + ": " + String.join(", ", ids));
    }

    private static void reset(Args a) {
        if (a.plain.isEmpty()) {
            throw new IllegalArgumentException("which place? plot, tree, snn, chart or code");
        }
        final Context c = place(a.plain.get(0));
        HepstatsSettings.reset(c);
        AppLogger.result(c.title + " shows Sphere's choice again: " + String.join(", ", HepstatsSettings.ids(c)));
    }

    private static void set(Args a) {
        if (a.plain.isEmpty() || a.values.isEmpty()) {
            throw new IllegalArgumentException("':hepstats set poisson_interval method=score cl=0.9'");
        }
        final Entry e = entry(a.plain.get(0));
        for (Map.Entry<String, String> kv : a.values.entrySet()) {
            if (e.param(kv.getKey()) == null) {
                throw new IllegalArgumentException(e.id + " has no parameter " + kv.getKey());
            }
        }
        for (Map.Entry<String, String> kv : a.values.entrySet()) {
            HepstatsSettings.setParam(e, kv.getKey(), kv.getValue().isEmpty() ? null : kv.getValue());
        }
        AppLogger.result(e.title + ": " + HepstatsSettings.params(e));
    }

    private static void lens(Args a) {
        final String w = a.words().toLowerCase(Locale.ROOT);
        if (!w.equals("on") && !w.equals("off")) {
            AppLogger.result("The card under the mouse is " + (HepstatsSettings.lens() ? "on" : "off") + " (:hepstats lens on|off)");
            return;
        }
        HepstatsSettings.setLens(w.equals("on"));
        AppLogger.result("The card under the mouse is " + w);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The check and the files
    // ------------------------------------------------------------------------------------------------------------------

    private static void check(Args a) {
        final String w = a.words().toLowerCase(Locale.ROOT);
        final List<Lang> langs = new ArrayList<>();
        if (w.isEmpty() || w.equals("all")) {
            langs.addAll(List.of(Lang.PYTHON, Lang.CPP, Lang.JULIA));
        } else {
            for (String t : a.plain) {
                final Lang l = Lang.of(t);
                if (l == null) {
                    throw new IllegalArgumentException("no language '" + t + "': python, cpp or julia");
                }
                langs.add(l == Lang.ROOT ? Lang.CPP : l);
            }
        }
        AppLogger.info("Hepstats check: " + Catalog.all().size() + " entries in Java and in " + langs.size()
            + " language" + (langs.size() == 1 ? "" : "s") + " (Julia takes a minute)...");
        MlCommands.background("hepstats-check", () -> {
            for (Lang l : langs) {
                final HepstatsCheck.Outcome o = HepstatsCheck.run(l, 1e-9);
                if (o.failure() != null) {
                    AppLogger.error("Hepstats check, " + l.title + ": " + o.failure());
                    continue;
                }
                final String head = String.format(Locale.ROOT, "Hepstats check, %s: %d of %d entries agree with Java%s (%.1f s)",
                    l.title, o.agreed(), o.compared(), o.agreed() == o.compared()
                        ? String.format(Locale.ROOT, ", to %.1g of each result's scale at worst", o.worst()) : "",
                    o.millis() / 1000.0);
                if (o.ok()) {
                    AppLogger.result(head);
                } else {
                    AppLogger.warn(head + "\n  " + String.join("\n  ", o.differences()));
                }
            }
        });
    }

    private static void files() throws Exception {
        final Path lib = Bridge.libraries();
        AppLogger.raw(String.join("\n",
            "Hepstats is in " + lib + " (SPHERE_BRIDGE_LIB in what Sphere runs):",
            "  C++     #include \"sphere_hepstats.hpp\"   namespace hs = sphere::hepstats;   (header only, C++11; on the"
                + " include path of Sphere's builds and of ROOT)",
            "  Python  import sphere_hepstats as hs   (on PYTHONPATH when Sphere runs Python)",
            "  Julia   include(joinpath(ENV[\"SPHERE_BRIDGE_LIB\"], \"SphereHepstats.jl\")); import .SphereHepstats as hs"
                + "   (indices from 1)",
            "  Java    com.sphere.core.hepstats.Hepstats   (the same functions in camelCase)",
            "Elsewhere, copy the file beside the program, or put the folder on the include path or PYTHONPATH."));
    }
}
