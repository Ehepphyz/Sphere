package com.sphere.core.commands;

import com.sphere.Sphere;
import com.sphere.core.commands.components.rootview.RootPlot;
import com.sphere.core.commands.components.rootview.RootPlotsPanel;
import com.sphere.core.commands.components.variables.SheafVariables;
import com.sphere.core.bridge.Bridge;
import com.sphere.core.selftest.SelfTest;
import com.sphere.core.sheaf.Behaviors;
import com.sphere.core.sheaf.Catalog;
import com.sphere.core.sheaf.Histogram;
import com.sphere.core.sheaf.Programs;
import com.sphere.core.sheaf.Session;
import com.sphere.core.sheaf.Sheaf;
import com.sphere.core.sheaf.SheafCheck;
import com.sphere.utils.AppLogger;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The console of Sheaf: arrays whose elements are lists of any length, records, texts and things that are missing, opened from
 * the files of high-energy physics, computed with in expressions, shown, drawn and written.
 */
final class SheafCommands {

    private static final Session SESSION = Session.shared();

    private SheafCommands() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    private interface Body {
        void run(Args a) throws Exception;
    }

    private static void reg(String sub, String description, Body body) {
        final String name = sub.isEmpty() ? ":sheaf" : ":sheaf " + sub;
        CommandDefinitions.register(name, description, (i, c) -> {
            try {
                body.run(new Args(Handlers.args(i, name)));
            } catch (OutOfMemoryError e) {
                AppLogger.error(name + ": there is not enough memory for this at once: take fewer columns or rows, or scan the array by pieces");
            } catch (StackOverflowError e) {
                AppLogger.error(name + ": the expression is too deep");
            } catch (Exception e) {
                AppLogger.error(name + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        });
    }

    static void register() {
        Session.folder(com.sphere.core.fs.WorkingDirectory::get);
        SheafVariables.follow(SESSION);
        reg("", "Sheaf: arrays whose elements are lists of any length, records, texts, things that are missing, from ROOT, Parquet,"
            + " Arrow, HepMC, LHE, NumPy, JSON or CSV files, computed with in expressions. Alone: the Sheaf window. Usage: :sheaf"
            + " [statements], as :sheaf good = ev.muon[ev.muon.pt > 20]; sum(good.pt, axis=1)", SheafCommands::evaluate);
        reg("help", "What :sheaf does from the console, and how its expressions are written; or what a function does. Usage: :sheaf help [function ...]", a -> {
            if (a.words().isEmpty()) {
                help();
            }
            a.words().forEach(s -> AppLogger.raw(Session.about(s)));
        });
        reg("open", "Gives a name to the array in files: nothing is read before it is used, and then only the columns and rows that are."
            + " Usage: :sheaf open <file | folder | \"pattern*\" | url> [as name] [columns=[\"Muon_*\"]] [where=\"pt > 20\"] [tree=\"Events\"]"
            + " (file.root#tree names a tree of several, file.root#folder/tree one in a folder)", SheafCommands::open);
        reg("describe", "What is in a file, as far as that is known without reading it: type, rows, columns, blocks, compression."
            + " Usage: :sheaf describe <file | folder | url>", a -> AppLogger.raw(Session.shown(Catalog.call("describe", a.file()), 200, 160, 6)));
        reg("show", "The value of an expression, as a table. Usage: :sheaf show <statements> [--rows N] [--cols N] [--digits N]",
            a -> print(run(a.text), a.whole("rows", 40), a.whole("cols", 160), a.whole("digits", 6)));
        reg("type", "The type of an expression, computing nothing. Usage: :sheaf type <statements>", a -> AppLogger.result(Session.kind(run(a.text))));
        reg("names", "The names there are and what they hold", a -> names());
        reg("forget", "Forgets names, and closes what they hold. Usage: :sheaf forget <name ... | all>", SheafCommands::forget);
        reg("write", "Writes an expression to a file of the kind its name says: .parquet .feather .root .npy .npz .json .jsonl .csv .avro"
            + " .safetensors .sheaf. Usage: :sheaf write <expression> to <file> [option=value ...]", SheafCommands::write);
        reg("plot", "Draws the histogram of an expression in the Plots tab, with bins its numbers choose when they are not said. Usage: :sheaf plot"
            + " <expression> [--against <expression>] [--bins N] [--from A] [--to B] [--weight <expression>] [--title words]", a -> histogram(a, true));
        reg("hist", "The histogram of an expression, in the console. Usage: :sheaf hist <expression> [--against <expression>] [--bins N]"
            + " [--from A] [--to B] [--weight <expression>]", a -> histogram(a, false));
        reg("needs", "Which columns of its files an expression would read, found without reading them. Usage: :sheaf needs <statements>",
            SheafCommands::needs);
        reg("explain", "What is left to compute of an expression, and how it will be. Usage: :sheaf explain <expression>",
            a -> AppLogger.raw(Sheaf.of(run(a.text)).explain()));
        reg("time", "Computes an expression and says how long it took and what it read. Usage: :sheaf time <statements>", SheafCommands::time);
        reg("list", "The functions, by groups. Usage: :sheaf list [group | words]", SheafCommands::list);
        reg("doc", "How a function is written and what it does. Usage: :sheaf doc <function | kind of record>", a -> {
            for (String s : a.words()) {
                AppLogger.raw(Session.about(s));
            }
        });
        reg("kinds", "The kinds of records that know more than their fields; a new one is written :sheaf Jet(Momentum4D): tight = pt > 30;"
            + " near(o, r=0.4) = deltaR(o) < r. Usage: :sheaf kinds [name]", SheafCommands::kinds);
        reg("run", "Runs a file of statements. Usage: :sheaf run <file>", a -> print(SESSION.runFile(Handlers.resolve(a.file()).toPath()), 40, 160, 6));
        reg("forth", "Shows a program of Sheaf's stack machine doing its steps, for formats that nothing else reads (forth and unpack in"
            + " expressions run them). Usage: :sheaf forth <program> [--input file] [--steps N]", SheafCommands::forth);
        reg("code", "An expression, with the statements it stands on, as a program in Python, C++, Julia, Java or for a command line."
            + " Usage: :sheaf code [<expression>] [--python|--cpp|--julia|--java|--shell]", SheafCommands::code);
        reg("files", "Where the libraries for C++, Python and Julia are, and how programs find them", a -> libraries());
        reg("validate", "Holds Sheaf to itself: every operation against a plain one on lists, the compiled code against the interpreted,"
            + " files written and read back. Usage: :sheaf validate [words] [--deep]", SheafCommands::validate);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Arguments
    // ------------------------------------------------------------------------------------------------------------------

    /** What follows the command: a text, with the options that end it. */
    private static final class Args {
        private static final Pattern OPTION = Pattern.compile("(?:^|\\s)--(rows|cols|digits|bins|from|to|weight|against|title|input|steps|deep|cpp|python|julia|java|shell)\\b[ =]?");
        final String text;
        final Map<String, String> options = new LinkedHashMap<>();

        Args(String all) {
            final String s = all == null ? "" : all.strip();
            final Matcher m = OPTION.matcher(s);
            int end = s.length();
            String name = null;
            int from = 0;
            while (m.find()) {
                if (name == null) {
                    end = m.start();
                } else {
                    options.put(name, s.substring(from, m.start()).strip());
                }
                name = m.group(1);
                from = m.end();
            }
            if (name != null) {
                options.put(name, s.substring(from).strip());
            }
            text = s.substring(0, end).strip();
        }

        boolean has(String option) {
            return options.containsKey(option);
        }

        int whole(String option, int usual) {
            final String s = options.get(option);
            try {
                return s == null ? usual : Integer.parseInt(s);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--" + option + " takes a number, not '" + s + "'");
            }
        }

        List<String> words() {
            final List<String> w = ClhepCommands.tokens(text);
            if (w.isEmpty()) {
                throw new IllegalArgumentException("something is missing after the command: ':help sheaf' says what");
            }
            return w;
        }

        String file() {
            return String.join(" ", words());
        }
    }

    private static Object run(String text) {
        if (text.isBlank()) {
            throw new IllegalArgumentException("an expression is missing: as sum(x.pt, axis=1)");
        }
        return SESSION.run(text);
    }

    private static void print(Object v, int rows, int cols, int digits) {
        final String s = Session.shown(v, rows, cols, digits);
        if (!s.isEmpty()) {
            AppLogger.raw(s);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Expressions and names
    // ------------------------------------------------------------------------------------------------------------------

    private static void evaluate(Args a) {
        if (a.text.isEmpty()) {
            if (GraphicsEnvironment.isHeadless()) {
                help();
            } else {
                com.sphere.core.sheaf.ui.SheafWindow.open(null);
                AppLogger.info("Sheaf " + Sphere.SHEAF_VERSION + ": " + Catalog.all().size() + " functions. ':sheaf help' says what it does from here.");
            }
            return;
        }
        final Object v = run(a.text);
        final List<String> made = Session.makes(a.text);
        for (String n : made) {
            final Object x = SESSION.names().get(n);
            final String t = x == null ? Session.about(n) : n + ": " + Session.kind(x);
            AppLogger.result(t.length() > 400 ? t.substring(0, 397) + "... (':sheaf type " + n + "' gives it whole)" : t);
        }
        if (made.isEmpty()) {
            print(v, a.whole("rows", 20), a.whole("cols", 140), a.whole("digits", 6));
        }
    }

    private static void names() {
        final Map<String, Object> all = SESSION.names();
        if (all.isEmpty()) {
            AppLogger.result("No names yet: ':sheaf open <file> as x' or ':sheaf x = [[1, 2], [3]]' makes one.");
            return;
        }
        final int wide = all.keySet().stream().mapToInt(String::length).max().orElse(0);
        final StringBuilder sb = new StringBuilder();
        all.forEach((k, v) -> {
            final String t = Session.kind(v);
            sb.append(sb.isEmpty() ? "" : "\n").append(k).append(" ".repeat(wide - k.length() + 2)).append(t.length() > 150 ? t.substring(0, 147) + "..." : t);
        });
        AppLogger.raw(sb.toString());
    }

    private static void forget(Args a) {
        final List<String> some = a.words();
        final Map<String, Object> all = SESSION.names();
        for (String s : some) {
            if (!s.equals("all") && !all.containsKey(s)) {
                throw new IllegalArgumentException("nothing is named '" + s + "'");
            }
        }
        final List<String> gone = some.contains("all") ? new ArrayList<>(all.keySet()) : some;
        SESSION.forget(gone);
        AppLogger.result(gone.isEmpty() ? "There was nothing to forget." : "Forgotten: " + String.join(", ", gone));
    }

    private static void open(Args a) {
        final List<String> files = new ArrayList<>();
        final StringBuilder options = new StringBuilder();
        String name = null;
        // options are written as in expressions: columns=["Muon_*"]
        String text = a.text;
        final Matcher m = Pattern.compile("(?:^|\\s)([a-z_]\\w*)=(?=\\S)").matcher(text);
        if (m.find()) {
            options.append(", ").append(text.substring(m.start()).strip().replaceAll("\\s+(?=[a-z_]\\w*=)", ", "));
            text = text.substring(0, m.start());
        }
        final List<String> w = ClhepCommands.tokens(text);
        for (int i = 0; i < w.size(); i++) {
            if (w.get(i).equals("as") && i == w.size() - 2 && !files.isEmpty()) {
                name = w.get(++i);
            } else {
                files.add(w.get(i));
            }
        }
        if (files.isEmpty()) {
            throw new IllegalArgumentException("a file is missing: ':sheaf open events.root as ev'");
        }
        if (name == null) {
            final String last = files.get(0).replace('\\', '/').replaceFirst("/+$", "").replaceFirst("[#?].*$", "").replaceFirst(".*/", "");
            name = SESSION.free(last.replaceFirst("\\.[A-Za-z0-9]{1,11}$", ""));
        }
        final StringBuilder source = new StringBuilder();
        for (String f : files) {
            source.append(source.isEmpty() ? "" : ", ").append(quoted(f));
        }
        final Object v = SESSION.run(name + " = read(" + (files.size() > 1 ? "[" + source + "]" : source) + options + ")");
        AppLogger.result(name + ": " + cut(Session.kind(v), 1200));
    }

    private static String quoted(String s) {
        return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n - 3) + "..." : s;
    }

    private static void write(Args a) {
        final Matcher m = Pattern.compile("(.*)\\sto\\s+(\"[^\"]+\"|\\S+)((?:\\s+[a-z_]\\w*=.*)?)", Pattern.DOTALL).matcher(a.text);
        if (!m.matches()) {
            throw new IllegalArgumentException("it is written ':sheaf write <expression> to <file>'");
        }
        final String file = m.group(2).startsWith("\"") ? m.group(2).substring(1, m.group(2).length() - 1) : m.group(2);
        final String options = m.group(3).isBlank() ? "" : ", " + m.group(3).strip().replaceAll("\\s+(?=[a-z_]\\w*=)", ", ");
        final long t = System.nanoTime();
        final Object to = run("write(" + m.group(1) + ", " + quoted(file) + options + ")");
        long size = -1;
        try {
            final Path p = Path.of(String.valueOf(to));
            size = Files.isRegularFile(p) ? Files.size(p) : -1;
        } catch (java.io.IOException | RuntimeException e) {
            // its size is not known
        }
        AppLogger.result("Written: " + to + (size < 0 ? "" : ", " + bytes(size)) + String.format(Locale.ROOT, ", in %.0f ms", (System.nanoTime() - t) / 1e6));
    }

    private static String bytes(long n) {
        return n < 1000 ? n + " bytes" : n < 1_000_000 ? String.format(Locale.ROOT, "%.1f kB", n / 1e3) : n < 1_000_000_000 ? String.format(Locale.ROOT, "%.1f MB", n / 1e6)
            : String.format(Locale.ROOT, "%.2f GB", n / 1e9);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What is behind
    // ------------------------------------------------------------------------------------------------------------------

    private static void needs(Args a) {
        final Map<String, List<String>> all = SESSION.needs(a.text);
        if (all.isEmpty()) {
            AppLogger.result("Nothing of a file is needed for this: it stands on what was made in memory, or types are enough.");
            return;
        }
        all.forEach((k, v) -> AppLogger.raw(k + ": " + v.size() + (v.size() == 1 ? " column: " : " columns: ") + String.join(", ", v)));
    }

    private static void time(Args a) {
        final long t = System.nanoTime();
        final var seen = Sheaf.watch(() -> {
            final Object v = run(a.text);
            if (v instanceof Sheaf s) {
                s.force();
            }
            return v;
        });
        final double ms = (System.nanoTime() - t) / 1e6;
        final long read = seen.reads().values().stream().mapToLong(Long::longValue).sum();
        print(seen.value(), 10, 140, 6);
        AppLogger.result(String.format(Locale.ROOT, "%.3g ms", ms) + (seen.reads().isEmpty() ? ", nothing read of a file" : ", " + bytes(read) + " read of " + String.join(", ", seen.reads().keySet())));
    }

    private static void list(Args a) {
        final Map<String, List<Catalog.Entry>> groups = new TreeMap<>();
        for (Catalog.Entry e : Catalog.all()) {
            groups.computeIfAbsent(e.group, k -> new ArrayList<>()).add(e);
        }
        if (a.text.isEmpty()) {
            final StringBuilder sb = new StringBuilder(Catalog.all().size() + " functions; ':sheaf list <group>' says what each of a group does, ':sheaf doc <function>' how it is written");
            groups.forEach((g, l) -> {
                sb.append("\n\n").append(g).append(" (").append(l.size()).append(")\n");
                int col = 0;
                for (Catalog.Entry e : l) {
                    if (col + e.name.length() + 2 > 130) {
                        sb.append('\n');
                        col = 0;
                    }
                    sb.append(col == 0 ? "  " : ", ").append(e.name);
                    col += e.name.length() + 2;
                }
            });
            AppLogger.raw(sb.toString());
            return;
        }
        final String word = a.text.toLowerCase(Locale.ROOT);
        final StringBuilder sb = new StringBuilder();
        for (Catalog.Entry e : groups.getOrDefault(word, new ArrayList<>(Catalog.all()))) {
            if (groups.containsKey(word) || (e.name + " " + e.signature + " " + e.help).toLowerCase(Locale.ROOT).contains(word)) {
                sb.append(sb.isEmpty() ? "" : "\n").append(e.written()).append("\n    ").append(e.help);
            }
        }
        if (sb.isEmpty()) {
            throw new IllegalArgumentException("no function has '" + a.text + "' in its name or in what is said of it; the groups are " + String.join(", ", groups.keySet()));
        }
        AppLogger.raw(sb.toString());
    }

    private static void kinds(Args a) {
        if (!a.text.isEmpty()) {
            a.words().forEach(w -> AppLogger.raw(Session.about(w)));
            return;
        }
        final StringBuilder sb = new StringBuilder("Records of these names know more than their fields (with_name gives a name); :sheaf Name(Parent): formulas makes one");
        Behaviors.all().forEach((k, v) -> sb.append("\n  ").append(v.isEmpty() ? k : v));
        AppLogger.raw(sb.toString());
    }

    private static void forth(Args a) throws Exception {
        if (a.text.isEmpty()) {
            throw new IllegalArgumentException("a program is missing: ':sheaf forth input x output y int32 begin x i-> y again --input data.bin'");
        }
        final Map<String, Object> inputs = new LinkedHashMap<>();
        final Matcher in = Pattern.compile("(?:^|\\s)input\\s+(\\S+)").matcher(a.text);
        if (a.has("input")) {
            if (!in.find()) {
                throw new IllegalArgumentException("the program has no input: it begins with 'input x'");
            }
            inputs.put(in.group(1), Handlers.resolve(a.options.get("input").replace("\"", "")).toString());
        }
        print(Catalog.call("forth_steps", List.of(a.text, inputs), Map.of("limit", (long) a.whole("steps", 60))), 1000, 160, 6);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Histograms
    // ------------------------------------------------------------------------------------------------------------------

    private static void histogram(Args a, boolean draw) throws Exception {
        final Sheaf x = Sheaf.of(run(a.text));
        final Sheaf w = a.has("weight") ? Sheaf.of(run(a.options.get("weight"))) : null;
        final Integer count = a.has("bins") ? (Integer) a.whole("bins", 0) : draw ? null : (Integer) 30;
        final Histogram.Bins bins = new Histogram.Bins(count, number(a, "from"), number(a, "to"));
        final String title = a.has("title") ? a.options.get("title").replaceAll("^\"|\"$", "") : a.text;
        final Histogram h = a.has("against") ? Histogram.of(x, Sheaf.of(run(a.options.get("against"))), w, bins, new Histogram.Bins(count, null, null), title)
            : Histogram.of(x, w, bins, title);
        if (!draw) {
            AppLogger.raw(h.text(100));
        } else if (GraphicsEnvironment.isHeadless()) {
            final RootPlot p = new RootPlot();
            p.showHistogram(h.plot());
            AppLogger.result(h.summary() + "\n" + RootPlotsPanel.showRendered(p.snapshot(960, 600), "sheaf"));
        } else {
            RootPlotsPanel.instance().showHistogram(h.plot(), title);
            AppLogger.result(h.summary());
        }
    }

    private static Double number(Args a, String option) {
        final String s = a.options.get(option);
        if (s == null) {
            return null;
        }
        final Sheaf v = Sheaf.of(Sheaf.eval(s, Map.of()));
        return v.number();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Other languages, checks, help
    // ------------------------------------------------------------------------------------------------------------------

    private static void code(Args a) throws Exception {
        final String x = a.text.isEmpty() ? "ev = read(\"events.parquet\")\nsum(ev.muon.pt[ev.muon.pt > 20], axis=1)" : a.text;
        final List<String> before = SESSION.recipe(x);
        final StringBuilder sb = new StringBuilder();
        for (Programs.Language l : Programs.Language.values()) {
            if (a.has(l.name().toLowerCase(Locale.ROOT)) || a.options.isEmpty()) {
                sb.append(sb.isEmpty() ? "" : "\n").append(a.options.isEmpty() ? "---- " + l.title + "\n" : "").append(Programs.of(l, before, x));
            }
        }
        AppLogger.raw(sb.toString().stripTrailing());
        if (a.options.isEmpty()) {
            libraries();
        }
    }

    private static void libraries() throws Exception {
        AppLogger.raw(String.join("\n",
            "Sheaf is in " + Bridge.libraries() + " (SPHERE_BRIDGE_LIB in what Sphere runs):",
            "  Python  import sphere_sheaf as sf   (on PYTHONPATH when Sphere runs Python; NumPy, and what else is there: PyTorch, TensorFlow, JAX, pandas, Arrow, ROOT)",
            "  C++     #include \"sphere_sheaf.hpp\"   namespace sf = sphere::sheaf;   (one header, C++17, nothing to link)",
            "  Julia   include(joinpath(ENV[\"SPHERE_BRIDGE_LIB\"], \"SphereSheaf.jl\")); import .SphereSheaf as sf",
            "  Java    com.sphere.core.sheaf.Sheaf and Session, in Sphere.jar",
            "  shell   java -cp Sphere.jar com.sphere.core.sheaf.Main --help",
            "They start Sheaf in Sphere.jar and share arrays with it: every function of ':sheaf list' is there under the same name."));
    }

    private static void validate(Args a) {
        AppLogger.info("Sheaf is held to itself" + (a.has("deep") ? ", deeply: a few minutes" : ": about half a minute") + "...");
        final List<SelfTest.Check> all = SheafCheck.run(a.text, a.has("deep"), c -> AppLogger.raw((c.passed() ? "  ok    " : "  WRONG ") + String.format(Locale.ROOT, "%7.0f ms  ", c.millis()) + c.name()
            + (c.detail().isEmpty() ? "" : c.passed() ? "  (" + c.detail() + ")" : "\n        " + c.detail())));
        final long wrong = all.stream().filter(c -> !c.passed()).count();
        if (all.isEmpty()) {
            AppLogger.warn("No check has '" + a.text + "' in its name.");
        } else if (wrong == 0) {
            AppLogger.success("Sheaf " + Sphere.SHEAF_VERSION + ": all " + all.size() + " checks hold.");
        } else {
            AppLogger.error("Sheaf " + Sphere.SHEAF_VERSION + ": " + wrong + " of " + all.size() + " checks do not hold.");
        }
    }

    private static void help() {
        AppLogger.raw(String.join("\n",
            "Sheaf " + Sphere.SHEAF_VERSION + ": arrays whose elements may be anything, " + Catalog.all().size() + " functions on them",
            "  :sheaf open events.root as ev          a name for what is in files; only what is used of it is read, later",
            "  :sheaf ev.muon.pt                      an expression: its value as a table",
            "  :sheaf good = ev.muon[ev.muon.pt > 20] a name for it, computed when it is looked at",
            "  :sheaf sum(good.pt, axis=1)            axis=1: one sum for each event",
            "  :sheaf plot good.pt --bins 80          a histogram in the Plots tab (hist: in the console)",
            "  :sheaf write good to good.parquet      or .feather .root .npy .json .csv .avro .safetensors .sheaf",
            "  :sheaf needs | explain | time <expr>   what it reads, how it is computed, how long it takes",
            "  :sheaf names | type | show | forget    what there is",
            "  :sheaf list [group] | doc <function>   the functions",
            "  :sheaf kinds                           records that know more than their fields",
            "  :sheaf describe <file>                 what a file holds, without reading it",
            "  :sheaf code <expression> [--python]    the same as a program in Python, C++, Julia, Java or for a shell",
            "  :sheaf validate [--deep]               Sheaf held to itself",
            "Expressions",
            "  x[2]  x[-1]  x[1:5]  x[..., 0]  x[x > 3]  x[[2, 0]]  x[x.pt > 20]  x[argmax(x.pt, axis=1, keepdims=True)]",
            "  x.pt  x[\"pt\"]  x[[\"pt\", \"eta\"]]  + - * / // % ** @  & | ~  == != < <= > >=  a if c else b  lambda p: p.pt > 20",
            "  [1, 2]  (1, 2)  {\"pt\": x, \"eta\": y}  None  True  1e3  2+3j  \"text\"  b'\\x00'  f(x, r=0.4) = x.pt < r",
            "  combinations(ev.muon, 2)  cartesian([a, b])  a.deltaR(b)  (a + b).mass  cluster(particles, R=0.4)",
            "  (r = x.pt / 2; r * r + 1)  gives names to parts, which are known between these brackets only",
            "  A list is as long as it is: axis=1 is each event's own, axis=None everything, axis=-1 the innermost lists."));
    }
}
