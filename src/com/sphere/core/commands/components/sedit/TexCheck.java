package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.sedit.TexModel.Edit;
import com.sphere.core.commands.components.sedit.TexModel.Near;
import com.sphere.core.commands.components.sedit.TexModel.Source;
import com.sphere.core.commands.components.sedit.TexModel.Zone;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a document the way a careful colleague does, and says what is wrong, why, and what to write instead: faults that
 * stop LaTeX, references that lead nowhere, packages that are missing, words and signs LaTeX sets differently from what
 * was meant, and (StatCheck) numbers that do not agree with one another. Every rule can be put off by its name.
 */
final class TexCheck {

    private TexCheck() {
    }

    /** ERROR stops LaTeX or prints nonsense, WARNING prints something wrong, ADVICE would read better. */
    enum Level { ERROR, WARNING, ADVICE }

    record Fix(String label, List<Edit> edits) {
        Fix(String label, Edit... edits) {
            this(label, List.of(edits));
        }
    }

    record Problem(String code, Level level, Path file, int from, int to, String message, List<Fix> fixes) {
    }

    /** A rule: its group in the window, its name there, what it looks for. */
    record Rule(String code, String group, String name, String what) {
    }

    static final List<Rule> RULES = List.of(
        new Rule("brace", "Structure", "Braces", "a { or } without its other"),
        new Rule("env", "Structure", "Environments", "a \\begin or \\end without its other"),
        new Rule("dollar", "Structure", "Formulas left open", "a $ without its other"),
        new Rule("math", "Structure", "\\[ \\] and \\( \\)", "one without its other, or a formula inside a formula"),
        new Rule("blank", "Structure", "Empty lines in formulas", "LaTeX stops on them"),
        new Rule("left", "Structure", "\\left and \\right", "one without its other"),
        new Rule("row", "Structure", "Empty last lines", "a last \\\\ that adds a numbered line"),
        new Rule("percent", "Structure", "Percent signs", "50% that hides the rest of its line"),
        new Rule("special", "Structure", "Signs of formulas in the text", "_ ^ & < > outside a formula"),
        new Rule("ref", "References", "Unknown labels", "a \\ref that prints ??"),
        new Rule("twice", "References", "Labels given twice", "the number would be that of the last"),
        new Rule("cite", "References", "Unknown citations", "a \\cite that prints [?]"),
        new Rule("early", "References", "Labels before captions", "they get the section's number"),
        new Rule("caption", "References", "Figures without caption or label", ""),
        new Rule("unused", "References", "Figures the text never mentions", ""),
        new Rule("tie", "References", "Spaces before references", "Figure and its number cut by the end of a line"),
        new Rule("bibtwice", "References", "One paper under two keys", "listed twice in the bibliography"),
        new Rule("bibfields", "References", "References missing a field", "no title, author, year or journal"),
        new Rule("bibcaps", "References", "Capitals a style lowers", "LHC printed lhc in the titles"),
        new Rule("bibdoi", "References", "Articles without a DOI", "where the others have one"),
        new Rule("bibold", "References", "Papers cited from arXiv long ago", "they may have been published since"),
        new Rule("bibpublished", "References", "What INSPIRE knows", "where a paper was published, its DOI"),
        new Rule("file", "Files", "Missing files", "files and pictures that are not there"),
        new Rule("package", "Files", "Missing packages", "a command whose package is not loaded"),
        new Rule("command", "Files", "Unknown commands", "a command one letter away from one that exists"),
        new Rule("quotes", "Writing", "Quotation marks", "\"straight\" ones"),
        new Rule("repeated", "Writing", "Words written twice", "the the"),
        new Rule("typo", "Writing", "Words spelled in two ways", "a word close to one the document uses often"),
        new Rule("variants", "Writing", "British and American spelling", "both in one document"),
        new Rule("range", "Writing", "Ranges and dots", "100-200 for 100--200, ... for \\ldots"),
        new Rule("old", "Writing", "Old commands", "\\bf, $$, eqnarray"),
        new Rule("acronym", "Writing", "Abbreviations", "used and never written out"),
        new Rule("function", "Formulas", "Functions in italics", "sin for \\sin"),
        new Rule("upright", "Formulas", "Units and words in italics", "GeV set as G times e times V"),
        new Rule("script", "Formulas", "Exponents of one character", "10^12 prints 10 to the 1, then 2"),
        new Rule("signs", "Formulas", "Signs of programs", "<= for \\leq, * for \\times"),
        new Rule("delimiters", "Formulas", "Small parentheses", "lower than the fraction they hold"),
        new Rule("algebra", "Formulas", "Steps of calculations", "in a = b = c, b and c worked out at a few points: a step that does not hold"),
        new Rule("spelling", "Notation", "A symbol written two ways", "p_T here, p_{\\mathrm{T}} there"),
        new Rule("meaning", "Notation", "A symbol for two things", "σ the cross section, then σ the width"),
        new Rule("unsaid", "Notation", "Symbols never explained", "used in formulas, never said what they are"),
        new Rule("letters", "Notation", "Two shapes of a letter", "ε beside ϵ, φ beside ϕ"),
        new Rule("digits", "Numbers", "Digits of values and errors", "125.2534 \u00b1 0.17"),
        new Rule("chi2", "Numbers", "\u03c7\u00b2 and its p-value", "worked out again from \u03c7\u00b2 and ndf"),
        new Rule("sigma", "Numbers", "Significance and p-value", "worked out again"),
        new Rule("sum", "Numbers", "Arithmetic", "a/b = c worked out again"),
        new Rule("table", "Numbers", "Totals of tables", "added up again"),
        new Rule("same", "Numbers", "One quantity, two values", "the same symbol with two values"),
        new Rule("relation", "Numbers", "Relations", "a number that no longer is what its relation gives"));

    /** The faults of a document, in the order of its files and lines; rules put off are left out. */
    static List<Problem> check(TexModel m, Set<String> off) {
        final List<Problem> out = new ArrayList<>();
        for (TexModel.Fault f : m.faults) {
            out.add(new Problem(f.code(), f.error() ? Level.ERROR : Level.WARNING, f.file(), f.from(), f.to(), f.message(),
                f.fix() == null ? List.of() : List.of(new Fix(f.fix(), f.edits()))));
        }
        references(m, out);
        files(m, out);
        packages(m, out);
        for (Source s : m.sources.values()) {
            final String name = String.valueOf(s.file.getFileName()).toLowerCase(Locale.ROOT);
            if (name.endsWith(".bib") || name.endsWith(".sty") || name.endsWith(".bbl")) {
                continue;
            }
            text(m, s, out);
            formulas(m, s, out);
        }
        old(m, out);
        writing(m, out);
        StatCheck.check(m, out);
        if (!off.contains("algebra")) {
            TexAlgebra.check(m, out);
        }
        if (!off.containsAll(List.of("spelling", "meaning", "unsaid", "letters"))) {
            TexNotation.check(m, out);
        }
        BibDoctor.check(m, out);
        for (SeditRelations.Quantity q : off.contains("relation") ? List.<SeditRelations.Quantity>of() : SeditRelations.read(m)) {
            if (q.follows() && !q.trouble.isEmpty()) {
                out.add(new Problem("relation", Level.WARNING, q.file, q.noteFrom, q.noteTo, "\\" + q.name + " cannot be worked out: "
                    + q.trouble + ".", List.of()));
            } else if (q.late()) {
                out.add(new Problem("relation", Level.WARNING, q.file, q.from, q.to, "\\" + q.name + " prints "
                    + SeditRelations.Quantity.words(q.body) + ": its relation gives " + q.words() + ".", List.of(new Fix("Write "
                    + q.words(), new Edit(q.file, q.from, q.to, q.due())))));
            }
        }
        final Map<Path, Integer> order = new HashMap<>();
        for (Path p : m.sources.keySet()) {
            order.put(p, order.size());
        }
        final Map<String, Integer> count = new HashMap<>();
        final Set<String> places = new HashSet<>();
        final List<Problem> kept = new ArrayList<>();
        out.sort(Comparator.comparingInt((Problem p) -> order.getOrDefault(p.file, 999)).thenComparingInt(p -> p.from));
        for (Problem p : out) {
            if (!off.contains(p.code) && places.add(p.code + p.file + p.from) && count.merge(p.code, 1, Integer::sum) <= 60) {
                kept.add(p);
            }
        }
        return kept;
    }

    // ------------------------------------------------------------------
    // References
    // ------------------------------------------------------------------

    private static void references(TexModel m, List<Problem> out) {
        for (TexModel.Ref r : m.refs) {
            if (m.byName.containsKey(r.name())) {
                continue;
            }
            final String near = Near.of(r.name(), m.byName.keySet());
            out.add(new Problem("ref", Level.WARNING, r.file(), r.from(), r.to(), "No label is called " + r.name()
                + (near == null ? ": it prints ??." : ". Is it " + near + "?"), near == null ? List.of()
                : List.of(new Fix("Write " + near, new Edit(r.file(), r.from(), r.to(), near)))));
        }
        final boolean unread = !m.bibFiles.isEmpty() && m.entries.isEmpty();
        if (!unread) {
            for (TexModel.Ref r : m.cites) {
                if (m.entries.containsKey(r.name())) {
                    continue;
                }
                final String near = Near.of(r.name(), m.entries.keySet());
                out.add(new Problem("cite", Level.WARNING, r.file(), r.from(), r.to(), m.entries.isEmpty() && m.bibFiles.isEmpty()
                    ? "The document has no references yet: " + r.name() + " prints [?]." : "No reference is called " + r.name()
                    + (near == null ? ": it prints [?]." : ". Is it " + near + "?"), near == null ? List.of()
                    : List.of(new Fix("Write " + near, new Edit(r.file(), r.from(), r.to(), near)))));
            }
        }
        int last = -1;
        final List<TexModel.Ref> all = new ArrayList<>(m.refs);
        all.addAll(m.cites);
        for (TexModel.Ref r : all) {
            // a space that can be cut before a number: Figure / 3
            if (r.start() == last || !Set.of("ref", "eqref", "cite", "citep", "pageref", "parencite").contains(r.command())) {
                continue;
            }
            last = r.start();
            final String t = m.source(r.file()).text;
            final int at = r.start() - 1;
            if (at > 0 && (t.charAt(at) == ' ' || t.charAt(at) == '\n') && (Character.isLetterOrDigit(t.charAt(at - 1))
                || t.charAt(at - 1) == '.' && at > 2 && Character.isLetter(t.charAt(at - 2)))) {
                final boolean cite = r.command().contains("cite");
                out.add(new Problem("tie", Level.ADVICE, r.file(), at, r.start(), cite
                    ? "The citation can fall alone at the start of a line: write ~ before it."
                    : "The number can fall alone at the start of a line: write ~ before it.",
                    List.of(new Fix("Write ~", new Edit(r.file(), at, at + 1, "~")))));
            }
        }
        for (TexModel.Float f : m.floats) {
            final TexModel.Node n = f.node();
            final String what = n.sort == TexModel.Sort.FIGURE ? "figure" : "table";
            final String t = m.source(n.file).text;
            final int head = Math.min(t.length(), n.start + 7 + n.env.length() + 1);
            for (TexModel.Label l : f.labels()) {
                if (l.early() && f.captioned() && l.owner() == n) {
                    final int a = t.lastIndexOf('\\', l.from());
                    int b = l.to() + 1;
                    int cut = a;
                    // a line of its own goes as a whole
                    final int line = t.lastIndexOf('\n', a - 1) + 1;
                    if (t.substring(line, a).isBlank() && b < t.length() && t.charAt(b) == '\n') {
                        cut = line;
                        b++;
                    }
                    final int after = Math.min(t.length(), n.titleTo + 1);
                    out.add(new Problem("early", Level.WARNING, n.file, a, l.to() + 1, "\\label stands before \\caption: "
                        + l.name() + " gets the section's number, not the " + what + "'s.", List.of(new Fix(
                        "Move it after the caption", new Edit(n.file, cut, b, ""), new Edit(n.file, after, after, "\\label{"
                        + l.name() + "}")))));
                }
            }
            if (!f.captioned() && !n.env.startsWith("wrap") && !n.files.isEmpty()) {
                out.add(new Problem("caption", Level.ADVICE, n.file, n.start, head, "This " + what
                    + " has no caption: it gets no number.", List.of()));
            } else if (f.captioned() && f.labels().isEmpty()) {
                final String name = freeLabel(m, n.sort == TexModel.Sort.FIGURE ? "fig:" : "tab:", n.title);
                final int after = Math.min(t.length(), n.titleTo + 1);
                out.add(new Problem("caption", Level.ADVICE, n.file, n.start, head, "This " + what
                    + " has no label: the text cannot refer to it.", List.of(new Fix("Add \\label{" + name + "}",
                    new Edit(n.file, after, after, "\\label{" + name + "}")))));
            } else if (f.captioned() && m.refs.size() > 0) {
                boolean used = false;
                for (TexModel.Label l : f.labels()) {
                    used |= m.usesOf(l.name()) > 0;
                }
                if (!used) {
                    out.add(new Problem("unused", Level.ADVICE, n.file, n.start, head, "The text never mentions this " + what
                        + " (" + f.labels().get(0).name() + ").", List.of()));
                }
            }
        }
        for (TexModel.Node n : m.root.kids) {
            if (n.sort == TexModel.Sort.REFERENCES && m.cites.isEmpty() && m.bodyAt >= 0 && !m.bibFiles.isEmpty()) {
                out.add(new Problem("cite", Level.ADVICE, n.file, n.start, n.end, "Nothing is cited: the list of references stays"
                    + " empty.", List.of()));
            }
        }
    }

    /** A label not in use yet, from the words of a title: fig:diphoton-mass. */
    static String freeLabel(TexModel m, String prefix, String title) {
        final StringBuilder b = new StringBuilder();
        int words = 0;
        for (String w : title.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (w.length() > 2 && !STOP.contains(w)) {
                b.append(b.isEmpty() ? "" : "-").append(w);
                if (++words == 3) {
                    break;
                }
            }
        }
        final String base = prefix + (b.isEmpty() ? "new" : b);
        String name = base;
        for (int k = 2; m != null && m.byName.containsKey(name); k++) {
            name = base + "-" + k;
        }
        return name;
    }

    private static final Set<String> STOP = Set.of("the", "and", "for", "with", "from", "that", "this", "are", "was", "its", "into",
        "our", "has", "have", "been", "all", "one", "two", "les", "des", "une", "pour", "dans", "sur", "avec", "par");

    // ------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------

    private static void files(TexModel m, List<Problem> out) {
        for (TexModel.Ref r : m.inputs) {
            if (TexModel.find(m.folder(), r.name(), ".tex", "") == null) {
                final String near = nearFile(m, r.name(), Set.of("tex"));
                out.add(new Problem("file", r.command().equals("include") ? Level.WARNING : Level.ERROR, r.file(), r.from(), r.to(),
                    r.name() + (r.name().endsWith(".tex") ? "" : ".tex") + " is not there." + (near == null ? "" : " Is it " + near
                    + "?"), near == null ? List.of() : List.of(new Fix("Write " + near, new Edit(r.file(), r.from(), r.to(),
                    near)))));
            }
        }
        for (TexModel.Ref r : m.graphics) {
            if (r.name().contains("#") || r.name().contains("\\") || r.name().startsWith("example-image")) {
                continue;
            }
            if (m.picture(r.name()) == null) {
                final String near = nearFile(m, r.name(), Set.of("pdf", "png", "jpg", "jpeg", "eps"));
                out.add(new Problem("file", Level.ERROR, r.file(), r.from(), r.to(), "The picture " + r.name() + " is not there."
                    + (near == null ? "" : " Is it " + near + "?"), near == null ? List.of() : List.of(new Fix("Write " + near,
                    new Edit(r.file(), r.from(), r.to(), near)))));
            }
        }
        for (TexModel.Ref r : m.bibFiles) {
            if (TexModel.find(m.folder(), r.name(), "", ".bib") == null) {
                final String near = nearFile(m, r.name(), Set.of("bib"));
                final String n = near == null ? null : r.command().equals("addbibresource") ? near : near.replaceFirst("\\.bib$", "");
                out.add(new Problem("file", Level.WARNING, r.file(), r.from(), r.to(), r.name() + (r.name().endsWith(".bib") ? ""
                    : ".bib") + " is not there." + (n == null ? "" : " Is it " + n + "?"), n == null ? List.of()
                    : List.of(new Fix("Write " + n, new Edit(r.file(), r.from(), r.to(), n)))));
            }
        }
    }

    /** The file of the folder whose name is nearest, as LaTeX would be given it; null when none is near. */
    private static String nearFile(TexModel m, String name, Set<String> endings) {
        final Path folder = m.folder();
        final String want = bareName(name);
        String best = null;
        int least = Math.max(2, want.length() / 3) + 1;
        try (var s = Files.walk(folder, 3)) {
            final List<Path> all = s.limit(3000).filter(Files::isRegularFile).toList();
            for (Path p : all) {
                final String f = String.valueOf(p.getFileName());
                final int dot = f.lastIndexOf('.');
                if (dot < 0 || !endings.contains(f.substring(dot + 1).toLowerCase(Locale.ROOT)) || p.equals(m.main)) {
                    continue;
                }
                final String rel = folder.relativize(p).toString().replace('\\', '/');
                final int d = Near.distance(want, bareName(rel)) + (rel.equalsIgnoreCase(name) ? -1 : 0);
                if (d < least) {
                    least = d;
                    best = endings.contains("tex") ? rel.replaceFirst("\\.tex$", "") : rel;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            return best;
        }
        return best;
    }

    private static String bareName(String path) {
        final String f = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        final int dot = f.lastIndexOf('.');
        return (dot > 0 ? f.substring(0, dot) : f).toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------
    // Packages and commands
    // ------------------------------------------------------------------

    /** A mix of colors: blue!60!black. */
    private static final Pattern MIX = Pattern.compile("(?:colors?|box)\\s*(?:=|\\{)\\s*\\{?([A-Za-z]+(?:![\\d.]+(?:![A-Za-z]+)?)+)");

    private static void packages(TexModel m, List<Problem> out) {
        if (m.docClass.isEmpty()) {
            return;
        }
        boolean sure = TexWords.knownClass(m.docClass);
        for (String p : m.packages.keySet()) {
            sure &= TexWords.packages().containsKey(p);
        }
        final Set<String> loaded = m.loaded(), said = new HashSet<>(), defined = m.defined.keySet();
        final boolean known = sure;
        for (TexModel.Use u : m.uses) {
            if (defined.contains(u.name())) {
                continue;
            }
            final String need = TexWords.packageOf(u.name());
            if (need == null) {
                if (known && u.name().length() > 3 && !TexWords.known(u.name())) {
                    final String near = Near.of(u.name(), names(m));
                    if (near != null && Near.distance(near, u.name()) <= (u.name().length() > 6 ? 2 : 1)) {
                        out.add(new Problem("command", Level.WARNING, u.file(), u.at(), u.at() + 1 + u.name().length(), "\\" + u.name()
                            + " is not a command known here. Is it \\" + near + "?", List.of(new Fix("Write \\" + near,
                            new Edit(u.file(), u.at(), u.at() + 1 + u.name().length(), "\\" + near)))));
                    }
                }
                continue;
            }
            if (!need.isEmpty() && none(loaded, need) && said.add(need)) {
                missing(m, "\\" + u.name(), need, u.file(), u.at(), u.at() + 1 + u.name().length(), known, out);
            }
        }
        for (TexModel.Env e : m.envs) {
            if (m.ownEnvs.contains(e.name())) {
                continue;
            }
            final TexWords.Environment d = TexWords.environments().get(e.name());
            if (d == null) {
                final List<String> all = new ArrayList<>(TexWords.environments().keySet());
                all.addAll(m.ownEnvs);
                final String near = Near.of(e.name(), all);
                if (known && near != null && Near.distance(near, e.name()) <= 2) {
                    final int a = e.start() + 7, b = a + e.name().length();
                    final int c = e.end() - e.name().length() - 1;
                    out.add(new Problem("env", Level.ERROR, e.file(), e.start(), b, "There is no environment " + e.name() + ". Is it "
                        + near + "?", List.of(new Fix("Write " + near, new Edit(e.file(), a, b, near), new Edit(e.file(), c,
                        c + e.name().length(), near)))));
                }
            } else if (!d.pkg().isEmpty() && none(loaded, d.pkg()) && said.add(d.pkg())) {
                missing(m, "The environment " + e.name(), d.pkg(), e.file(), e.start(), e.start() + 8 + e.name().length(), known, out);
            }
        }
        if (none(loaded, "xcolor")) {
            // a mix is met only where the color is used: LaTeX complains far from the line that asks for it
            for (Source s : m.sources.values()) {
                final Matcher x = MIX.matcher(s.text);
                while (x.find()) {
                    if (!s.text.substring(s.lineStart(s.line(x.start())), x.start()).matches("(?:[^\\\\%]|\\\\.)*%.*") && said.add("xcolor")) {
                        missing(m, "The mix of colors " + x.group(1), "xcolor", s.file, x.start(1), x.end(1), known, out);
                    }
                }
            }
        }
        final TexModel.Loaded h = m.packages.get("hyperref"), c = m.packages.get("cleveref");
        if (h != null && c != null && c.from() < h.from() && c.file().equals(h.file())) {
            out.add(new Problem("package", Level.WARNING, c.file(), c.from(), c.to(), "cleveref must be loaded after hyperref.",
                List.of()));
        }
    }

    private static List<String> names(TexModel m) {
        final List<String> all = new ArrayList<>(m.defined.keySet());
        all.addAll(TexWords.commands().keySet());
        all.addAll(TexWords.symbols().keySet());
        return all;
    }

    static boolean none(Set<String> loaded, String any) {
        for (String p : any.split(",")) {
            if (loaded.contains(p)) {
                return false;
            }
        }
        return true;
    }

    private static void missing(TexModel m, String what, String need, Path file, int from, int to, boolean sure, List<Problem> out) {
        final String first = need.split(",")[0];
        final Edit e = addPackage(m, first);
        out.add(new Problem("package", sure ? Level.ERROR : Level.WARNING, file, from, to, what + " needs the package " + first
            + (sure ? "." : ", unless one of yours gives it."), e == null ? List.of() : List.of(new Fix("Add \\usepackage{" + first
            + "}", e))));
    }

    /** The edit that loads a package, at its place: before hyperref, cleveref after it. Null when it cannot be. */
    static Edit addPackage(TexModel m, String name) {
        final Source s = m.source(m.main);
        if (s == null || m.classEnd < 0) {
            return null;
        }
        int at = m.classEnd;
        final TexModel.Loaded h = m.packages.get("hyperref");
        for (TexModel.Loaded p : m.packages.values()) {
            if (p.file().equals(m.main) && (m.documentAt < 0 || p.from() < m.documentAt)
                && (h == null || name.equals("cleveref") || p.from() < h.from())) {
                at = Math.max(at, s.lineEnd(s.line(p.from())));
            }
        }
        if (h != null && !name.equals("cleveref") && h.file().equals(m.main)) {
            at = Math.min(at, Math.max(m.classEnd, s.lineStart(s.line(h.from())) - 1));
        }
        at = Math.max(0, Math.min(at, s.text.length()));
        return new Edit(m.main, at, at, "\n\\usepackage{" + name + "}");
    }

    // ------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------

    private static final String UNIT = "(?:eV|keV|MeV|GeV|TeV|PeV|fb|pb|nb|mb|mm|cm|km|nm|ns|ps|ms|kHz|MHz|GHz|Hz|mrad|kV|mA|kg|Gy)";
    private static final Pattern QUOTES = Pattern.compile("\"([^\"\\n]{1,160})\"");
    private static final Pattern REPEATED = Pattern.compile("(?<![\\p{L}\\\\-])(\\p{L}{2,})([ \\t]*\\n?[ \\t]+|\\n)\\1(?![\\p{L}-])",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern STUCK = Pattern.compile("(?<![\\p{L}\\d.])(\\d+(?:\\.\\d+)?)( ?)(" + UNIT + ")(?![\\p{L}\\d])");
    private static final Pattern DOTS = Pattern.compile("(?<!\\.)\\.\\.\\.(?!\\.)");
    private static final Pattern RANGE = Pattern.compile("(?<![\\p{L}\\d.,/-])(\\d+(?:\\.\\d+)?)-(\\d+(?:\\.\\d+)?)(?![\\p{L}\\d-]|\\.\\d|/)");
    private static final Pattern SPECIAL = Pattern.compile("(?<!\\\\)[_^&<>]");
    private static final Set<String> PROSE = Set.of("textbf", "textit", "emph", "textrm", "textsf", "textup", "textsc", "textsl",
        "underline", "section", "subsection", "subsubsection", "paragraph", "chapter", "part", "caption", "footnote", "title",
        "author", "thanks", "date", "item", "centerline", "mbox", "text", "textcolor", "textnormal", "subparagraph", "abstract");
    private static final Set<String> TABLES = Set.of("tabular", "tabular*", "tabularx", "tabulary", "longtable", "array", "matrix",
        "tabu", "supertabular", "xtabular", "tblr", "tikzpicture", "axis", "halign", "eqnarray", "align");

    private static boolean all(Source s, int from, int to, byte mode) {
        for (int k = from; k < to; k++) {
            if (s.mode[k] != mode) {
                return false;
            }
        }
        return true;
    }

    private static void text(TexModel m, Source s, List<Problem> out) {
        final String t = s.text;
        final TexModel.Loaded babel = m.packages.get("babel");
        final String language = (babel == null ? "" : babel.options()) + " " + m.classOptions;
        if (!language.contains("german")) {
            final Matcher q = QUOTES.matcher(t);
            while (q.find()) {
                if (s.mode[q.start()] == TexModel.TEXT && s.mode[q.end() - 1] == TexModel.TEXT) {
                    final boolean own = m.packages.containsKey("csquotes");
                    final String a = own ? "\\enquote{" : language.contains("french") ? "\\og " : "``",
                        b = own ? "}" : language.contains("french") ? "\\fg{}" : "''";
                    out.add(new Problem("quotes", Level.ADVICE, s.file, q.start(), q.end(), "Straight quotes both print as closing"
                        + " ones.", List.of(new Fix("Write " + a + "..." + b, new Edit(s.file, q.start(), q.start() + 1, a),
                        new Edit(s.file, q.end() - 1, q.end(), b)))));
                }
            }
        }
        Matcher r = REPEATED.matcher(t);
        while (r.find()) {
            final String w = r.group(1).toLowerCase(Locale.ROOT);
            if (all(s, r.start(), r.end(), TexModel.TEXT) && !w.equals("that") && !w.equals("had") && !w.equals("nous")
                && !w.equals("vous")) {
                out.add(new Problem("repeated", Level.WARNING, s.file, r.start(), r.end(), "\"" + r.group(1) + "\" is written twice.",
                    List.of(new Fix("Take one out", new Edit(s.file, r.start(2), r.end(), "")))));
            }
        }
        r = STUCK.matcher(t);
        while (r.find()) {
            if (!all(s, r.start(), r.end(), TexModel.TEXT)) {
                continue;
            }
            final boolean stuck = r.group(2).isEmpty();
            final List<Fix> f = new ArrayList<>();
            f.add(new Fix("Write " + r.group(1) + "~" + r.group(3), new Edit(s.file, r.start(2), r.end(2), "~")));
            if (m.packages.containsKey("siunitx") && !t.startsWith("^", r.end()) && !t.startsWith("$^", r.end())) {
                f.add(new Fix("Write \\qty{" + r.group(1) + "}{" + r.group(3) + "}", new Edit(s.file, r.start(), r.end(), "\\qty{"
                    + r.group(1) + "}{" + r.group(3) + "}")));
            }
            out.add(new Problem("upright", stuck ? Level.WARNING : Level.ADVICE, s.file, r.start(), r.end(), stuck
                ? "A space is missing between the number and its unit." : "The number and its unit can be cut apart at the end of a"
                + " line.", f));
        }
        r = DOTS.matcher(t);
        while (r.find()) {
            if (s.mode[r.start()] == TexModel.TEXT || s.mode[r.start()] == TexModel.MATH) {
                final boolean math = s.mode[r.start()] == TexModel.MATH;
                out.add(new Problem("range", Level.ADVICE, s.file, r.start(), r.end(), "Three points are set too close: \\ldots spaces"
                    + " them.", List.of(new Fix("Write \\ldots", new Edit(s.file, r.start(), r.end(), math ? "\\ldots " : "\\ldots{}")))));
            }
        }
        r = RANGE.matcher(t);
        while (r.find()) {
            if (all(s, r.start(), r.end(), TexModel.TEXT)) {
                out.add(new Problem("range", Level.ADVICE, s.file, r.start(), r.end(), "From " + r.group(1) + " to " + r.group(2)
                    + " is written with two hyphens.", List.of(new Fix("Write " + r.group(1) + "--" + r.group(2), new Edit(s.file,
                    r.end(1), r.start(2), "--")))));
            }
        }
        r = SPECIAL.matcher(t);
        while (r.find()) {
            final int k = r.start();
            if (s.mode[k] != TexModel.TEXT) {
                continue;
            }
            final char c = t.charAt(k);
            final String over = commandOver(t, k);
            if (!over.isEmpty() && !PROSE.contains(over)) {
                continue;
            }
            final TexModel.Env e = m.envAt(s.file, k);
            final String env = e == null ? "" : e.name();
            if (c == '&') {
                if (!TABLES.contains(env) && !env.endsWith("matrix") && !m.ownEnvs.contains(env) && inTable(m, s.file, k)) {
                    continue;
                }
                if (!TABLES.contains(env) && !env.endsWith("matrix") && !m.ownEnvs.contains(env)) {
                    out.add(new Problem("special", Level.ERROR, s.file, k, k + 1, "& outside a table: LaTeX stops here. A plain & is"
                        + " \\&.", List.of(new Fix("Write \\&", new Edit(s.file, k, k + 1, "\\&")))));
                }
            } else if (c == '_' || c == '^') {
                if (env.equals("tikzpicture") || env.equals("axis") || env.equals("feynman") || env.equals("algorithmic")) {
                    continue;
                }
                // the whole word becomes a formula, or the sign is written as such
                int a = k, b = k + 1;
                while (a > 0 && Character.isLetterOrDigit(t.charAt(a - 1))) {
                    a--;
                }
                if (b < t.length() && t.charAt(b) == '{') {
                    final int g = t.indexOf('}', b);
                    b = g < 0 ? b : g + 1;
                } else {
                    while (b < t.length() && Character.isLetterOrDigit(t.charAt(b))) {
                        b++;
                    }
                }
                final List<Fix> f = new ArrayList<>();
                f.add(new Fix("Write $" + t.substring(a, b) + "$", new Edit(s.file, a, a, "$"), new Edit(s.file, b, b, "$")));
                if (c == '_') {
                    f.add(new Fix("Write \\_", new Edit(s.file, k, k + 1, "\\_")));
                }
                out.add(new Problem("special", Level.ERROR, s.file, a, b, "A " + (c == '_' ? "subscript" : "superscript")
                    + " outside a formula: LaTeX stops here.", f));
            } else if (!m.packages.containsKey("fontenc") && !m.packages.containsKey("fontspec")
                && !Set.of("lualatex", "xelatex").contains(m.program)) {
                out.add(new Problem("special", Level.WARNING, s.file, k, k + 1, "Outside a formula, " + c + " prints as "
                    + (c == '<' ? "\u00a1" : "\u00bf") + ".", List.of(new Fix("Write $" + c + "$", new Edit(s.file, k, k + 1, "$" + c
                    + "$")))));
            }
        }
    }

    private static boolean inTable(TexModel m, Path file, int at) {
        for (TexModel.Env e : m.envs) {
            if (e.file().equals(file) && e.start() <= at && at < e.end() && (TABLES.contains(e.name()) || m.ownEnvs.contains(e.name()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean escaped(String t, int k) {
        int n = 0;
        while (k - 1 - n >= 0 && t.charAt(k - 1 - n) == '\\') {
            n++;
        }
        return n % 2 == 1;
    }

    /** The command whose argument holds a place: mathrm in \mathrm{ma|x}, rm in {\rm ma|x}; "" for none. */
    static String commandOver(String t, int at) {
        int depth = 0;
        for (int k = at - 1; k >= 0 && k > at - 600; k--) {
            final char c = t.charAt(k);
            if (c == '\n' && k > 0 && t.charAt(k - 1) == '\n') {
                return "";
            }
            if (c != '{' && c != '}' || escaped(t, k)) {
                continue;
            }
            if (c == '}') {
                depth++;
                continue;
            }
            if (depth > 0) {
                depth--;
                continue;
            }
            final String in = t.substring(k + 1, at).stripLeading();
            if (in.startsWith("\\rm") || in.startsWith("\\mathrm ") || in.startsWith("\\sf") || in.startsWith("\\tt")) {
                return "rm";
            }
            int e = k;
            // back over the arguments before this one
            while (e > 0 && (t.charAt(e - 1) == '}' || t.charAt(e - 1) == ']')) {
                final char close = t.charAt(e - 1), open = close == '}' ? '{' : '[';
                int d = 0, j = e - 1;
                for (; j >= 0; j--) {
                    if (t.charAt(j) == close) {
                        d++;
                    } else if (t.charAt(j) == open && --d == 0) {
                        break;
                    }
                }
                if (j < 0) {
                    return "";
                }
                e = j;
            }
            if (e > 0 && t.charAt(e - 1) == '*') {
                e--;
            }
            int w = e;
            while (w > 0 && Character.isLetter(t.charAt(w - 1))) {
                w--;
            }
            if (w < e && w > 0 && t.charAt(w - 1) == '\\') {
                return t.substring(w, e);
            }
        }
        return "";
    }

    // ------------------------------------------------------------------
    // Formulas
    // ------------------------------------------------------------------

    private static final Pattern FUNCTION = Pattern.compile("(?<![\\\\A-Za-z])(arcsin|arccos|arctan|sinh|cosh|tanh|sin|cos|tan|log|ln|exp"
        + "|lim|max|min|det)(?![A-Za-z])");
    private static final Pattern UNIT_IN = Pattern.compile("(?<![\\\\A-Za-z])(" + UNIT + ")(?![A-Za-z])");
    private static final Pattern WORD_SCRIPT = Pattern.compile("([_^])\\{([A-Za-z]{3,})\\}");
    private static final Pattern LONG_SCRIPT = Pattern.compile("(?<!\\\\)([_^])(-?)(\\d+)");
    private static final Pattern SIGNS = Pattern.compile("<<|>>|<=|>=|!=|\\+-|(?<![-<])->|==|(?<=[\\d)} ])\\*(?=[\\d\\\\({ ])");
    private static final Set<String> UPRIGHT = Set.of("mathrm", "rm", "text", "textrm", "mbox", "operatorname", "mathsf", "mathtt",
        "mathit", "si", "SI", "qty", "unit", "SIrange", "qtyrange", "textit", "textbf", "mathbf", "label", "tag", "ref", "eqref",
        "hspace", "vspace", "color", "textcolor", "begin", "end", "cite", "textup", "textnormal", "symup", "ce", "hbox", "kern");
    private static final Set<String> SHORT = Set.of("obs", "jet", "bkg", "sig", "vis", "eff", "min", "max", "tot", "had", "lep", "inv",
        "rec", "gen", "sim", "fit", "exp", "det", "sys", "sta", "tag", "low", "avg", "ref", "cut", "raw", "top", "bot", "out", "sel",
        "new", "old", "dof", "ndf", "int", "ext", "rms", "lab", "cms", "kin", "pot", "lum", "acc", "reg", "def", "off", "pho",
        "ISR", "FSR", "SUSY", "QCD", "QED", "EW", "SM", "BSM", "NLO", "NNLO", "LO", "Higgs");

    private static void formulas(TexModel m, Source s, List<Problem> out) {
        final String t = s.text;
        Matcher r = FUNCTION.matcher(t);
        while (r.find()) {
            if (s.mode[r.start()] != TexModel.MATH || UPRIGHT.contains(commandOver(t, r.start()))) {
                continue;
            }
            final int a = r.start();
            final boolean script = a > 1 && t.charAt(a - 1) == '{' && (t.charAt(a - 2) == '_' || t.charAt(a - 2) == '^')
                && r.end() < t.length() && t.charAt(r.end()) == '}';
            if (script) {
                continue;
            }
            final boolean gap = r.end() < t.length() && (Character.isLetterOrDigit(t.charAt(r.end())));
            out.add(new Problem("function", Level.WARNING, s.file, a, r.end(), r.group(1) + " is set in italics, as "
                + String.join(" times ", r.group(1).split("")) + ".", List.of(new Fix("Write \\" + r.group(1), new Edit(s.file, a,
                r.end(), "\\" + r.group(1) + (gap ? " " : ""))))));
        }
        r = UNIT_IN.matcher(t);
        while (r.find()) {
            if (s.mode[r.start()] != TexModel.MATH || UPRIGHT.contains(commandOver(t, r.start()))
                || m.defined.containsKey(commandOver(t, r.start()))) {
                continue;
            }
            int a = r.start();
            while (a > 0 && t.charAt(a - 1) == ' ') {
                a--;
            }
            final boolean digit = a > 0 && Character.isDigit(t.charAt(a - 1));
            if (!digit && a > 0 && "~,; ".indexOf(t.charAt(a - 1)) < 0 && r.group(1).length() < 3) {
                continue;
            }
            final String unit = "\\mathrm{" + r.group(1) + "}";
            out.add(new Problem("upright", Level.WARNING, s.file, r.start(), r.end(), "The unit " + r.group(1)
                + " is set in italics, as a product of letters.", List.of(new Fix("Write " + (digit ? "\\," : "") + unit, new Edit(
                s.file, digit ? a : r.start(), r.end(), (digit ? "\\," : "") + unit)))));
        }
        r = WORD_SCRIPT.matcher(t);
        while (r.find()) {
            final String w = r.group(2);
            if (s.mode[r.start()] != TexModel.MATH || indices(w)) {
                continue;
            }
            final boolean function = Set.of("max", "min", "lim").contains(w);
            out.add(new Problem("upright", Level.ADVICE, s.file, r.start(), r.end(), "The word " + w + " is set in italics, as "
                + "separate letters.", List.of(new Fix("Write " + (function ? "\\" + w : "\\mathrm{" + w + "}"), new Edit(s.file,
                r.start(2), r.end(2), function ? "\\" + w : "\\mathrm{" + w + "}")))));
        }
        r = LONG_SCRIPT.matcher(t);
        while (r.find()) {
            final String n = r.group(2) + r.group(3);
            if (s.mode[r.start()] != TexModel.MATH || n.length() < 2) {
                continue;
            }
            if (r.group(2).isEmpty() && r.group(1).equals("_") && r.group(3).length() == 2 && t.startsWith("^", r.end() - 1)) {
                continue;
            }
            final String prints = r.group(1).equals("^") ? "exponent" : "index";
            out.add(new Problem("script", Level.WARNING, s.file, r.start(), r.end(), "Only the first character is an " + prints
                + ": " + n + " needs braces.", List.of(new Fix("Write " + r.group(1) + "{" + n + "}", new Edit(s.file, r.start(2),
                r.end(), "{" + n + "}")))));
        }
        r = SIGNS.matcher(t);
        while (r.find()) {
            if (!all(s, r.start(), r.end(), TexModel.MATH) || UPRIGHT.contains(commandOver(t, r.start()))) {
                continue;
            }
            final String w = switch (r.group()) {
                case "<<" -> "\\ll";
                case ">>" -> "\\gg";
                case "<=" -> "\\leq";
                case ">=" -> "\\geq";
                case "!=" -> "\\neq";
                case "+-" -> "\\pm";
                case "->" -> "\\to";
                case "==" -> "=";
                default -> "\\times";
            };
            final boolean gap = w.length() > 1 && r.end() < t.length() && Character.isLetter(t.charAt(r.end()));
            out.add(new Problem("signs", Level.ADVICE, s.file, r.start(), r.end(), r.group() + " is how programs write it: formulas"
                + " have a sign for it.", List.of(new Fix("Write " + w, new Edit(s.file, r.start(), r.end(), w + (gap ? " " : ""))))));
        }
        for (Zone z : m.zones) {
            if (z.file().equals(s.file) && z.display()) {
                delimiters(s, z, out);
            }
        }
    }

    /** True for a run of indices (ijk, mnp), false for a word (obs, miss). */
    private static boolean indices(String w) {
        if (SHORT.contains(w)) {
            return false;
        }
        if (w.length() == 3) {
            return true;
        }
        for (int k = 1; k < w.length(); k++) {
            if (w.charAt(k) != w.charAt(k - 1) + 1 && w.charAt(k) != w.charAt(k - 1)) {
                return false;
            }
        }
        return true;
    }

    private static final Pattern TALL = Pattern.compile("\\\\(?:d?frac|sum|prod|int|binom)(?![A-Za-z])");

    /** Parentheses that hold a fraction and stay small. */
    private static void delimiters(Source s, Zone z, List<Problem> out) {
        final String t = s.text;
        for (int a = z.from(); a < z.to(); a++) {
            final char c = t.charAt(a);
            if (c != '(' && c != '[' || s.mode[a] != TexModel.MATH) {
                continue;
            }
            int w = a;
            while (w > z.from() && Character.isLetter(t.charAt(w - 1))) {
                w--;
            }
            if (w > 0 && t.charAt(w - 1) == '\\' && (w < a || c == '[' || c == '(')) {
                // \left( \big( \[ : its size is chosen
                continue;
            }
            final char close = c == '(' ? ')' : ']';
            int depth = 0, b = a, braces = 0;
            boolean cut = false;
            for (; b < z.to(); b++) {
                final char d = t.charAt(b);
                if (d == '\\' && b + 1 < z.to()) {
                    cut |= t.charAt(b + 1) == '\\';
                    b++;
                    continue;
                }
                cut |= d == '&';
                if (d == '{') {
                    braces++;
                } else if (d == '}') {
                    if (--braces < 0) {
                        break;
                    }
                } else if (d == c) {
                    depth++;
                } else if (d == close && --depth == 0) {
                    break;
                }
            }
            if (b >= z.to() || braces != 0 || cut || t.charAt(b) != close) {
                continue;
            }
            final Matcher m = TALL.matcher(t).region(a + 1, b);
            if (!m.find() || scripted(t, a, m.start()) || t.startsWith("\\right", b - 6) || t.startsWith("\\big", b - 5)
                || c == '[' && a > 0 && Character.isLetter(t.charAt(a - 1))) {
                continue;
            }
            out.add(new Problem("delimiters", Level.ADVICE, s.file, a, a + 1, "These " + (c == '(' ? "parentheses" : "brackets")
                + " are lower than what they hold.", List.of(new Fix("Write \\left" + c + " ... \\right" + close, new Edit(s.file, a,
                a, "\\left"), new Edit(s.file, b, b, "\\right")))));
            a = b;
        }
    }

    /** True when a place stands in an exponent or an index opened after a. */
    private static boolean scripted(String t, int a, int at) {
        int depth = 0;
        for (int k = at - 1; k > a; k--) {
            final char c = t.charAt(k);
            if (c == '}') {
                depth++;
            } else if (c == '{') {
                if (depth == 0) {
                    return k > 0 && (t.charAt(k - 1) == '^' || t.charAt(k - 1) == '_');
                }
                depth--;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Old ways
    // ------------------------------------------------------------------

    private static final Map<String, String[]> OLD = Map.of("bf", new String[] {"textbf", "mathbf"}, "it", new String[] {"textit",
        "mathit"}, "rm", new String[] {"textrm", "mathrm"}, "tt", new String[] {"texttt", "mathtt"}, "sf", new String[] {"textsf",
        "mathsf"}, "sc", new String[] {"textsc", null}, "sl", new String[] {"textsl", null}, "em", new String[] {"emph", null});

    private static void old(TexModel m, List<Problem> out) {
        for (Zone z : m.zones) {
            if (z.env().equals("$$")) {
                out.add(new Problem("old", Level.ADVICE, z.file(), z.start(), z.from(), "$$ is plain TeX's: LaTeX spaces \\[ ... \\]"
                    + " better.", List.of(new Fix("Write \\[ ... \\]", new Edit(z.file(), z.start(), z.from(), "\\["), new Edit(
                    z.file(), z.to(), z.end(), "\\]")))));
            } else if (z.env().startsWith("eqnarray")) {
                final String star = z.env().endsWith("*") ? "*" : "";
                final String in = m.source(z.file()).text.substring(z.from(), z.to()).replaceAll("&\\s*([^&\\\\]*?)\\s*&\\s*", "&$1 ");
                out.add(new Problem("old", Level.ADVICE, z.file(), z.start(), z.from(), "eqnarray spaces its signs badly: align does"
                    + " it well.", List.of(new Fix("Write align", new Edit(z.file(), z.start(), z.end(), "\\begin{align" + star + "}"
                    + in + "\\end{align" + star + "}")))));
            }
        }
        for (TexModel.Use u : m.uses) {
            final String[] now = OLD.get(u.name());
            if (now == null || m.defined.containsKey(u.name())) {
                continue;
            }
            final Source s = m.source(u.file());
            final byte mode = s.mode[Math.min(s.mode.length - 1, u.at())];
            if (mode == TexModel.SETUP || mode == TexModel.COMMENT) {
                continue;
            }
            final String to = u.math() ? now[1] : now[0], t = s.text;
            final List<Fix> f = new ArrayList<>();
            if (to != null && u.at() > 0 && t.charAt(u.at() - 1) == '{') {
                int depth = 1, e = u.at();
                while (e < t.length() && depth > 0) {
                    final char c = t.charAt(e);
                    if (c == '\\') {
                        e++;
                    } else {
                        depth += c == '{' ? 1 : c == '}' ? -1 : 0;
                    }
                    e++;
                }
                int in = u.at() + 1 + u.name().length();
                while (in < t.length() && t.charAt(in) == ' ') {
                    in++;
                }
                if (depth == 0) {
                    f.add(new Fix("Write \\" + to + "{...}", new Edit(u.file(), u.at() - 1, in, "\\" + to + "{")));
                }
            }
            out.add(new Problem("old", Level.ADVICE, u.file(), u.at(), u.at() + 1 + u.name().length(), "\\" + u.name()
                + " dates from before LaTeX: several classes refuse it.", f));
        }
    }

    // ------------------------------------------------------------------
    // Words of the whole document
    // ------------------------------------------------------------------

    private static final String[][] VARIANTS = {{"colour", "color"}, {"behaviour", "behavior"}, {"favour", "favor"}, {"centre", "center"},
        {"analyse", "analyze"}, {"analysed", "analyzed"}, {"modelling", "modeling"}, {"modelled", "modeled"}, {"labelled", "labeled"},
        {"normalised", "normalized"}, {"normalisation", "normalization"}, {"optimise", "optimize"}, {"optimised", "optimized"},
        {"optimisation", "optimization"}, {"parametrised", "parametrized"}, {"parametrisation", "parametrization"},
        {"minimise", "minimize"}, {"minimised", "minimized"}, {"maximise", "maximize"}, {"maximised", "maximized"},
        {"neighbour", "neighbor"}, {"neighbouring", "neighboring"}, {"fibre", "fiber"}, {"metre", "meter"}, {"grey", "gray"},
        {"hadronisation", "hadronization"}, {"polarisation", "polarization"}, {"polarised", "polarized"}, {"ionisation", "ionization"},
        {"renormalisation", "renormalization"}, {"factorisation", "factorization"}, {"discretisation", "discretization"},
        {"summarise", "summarize"}, {"summarised", "summarized"}, {"recognise", "recognize"}, {"utilise", "utilize"},
        {"catalogue", "catalog"}, {"programme", "program"}, {"signalling", "signaling"}, {"organisation", "organization"}};

    /** Names that look alike and are all right. */
    private static final Set<String> FINE = Set.of("protons", "photons", "thorough", "through", "protonic", "photonic", "hadronic",
        "leptonic", "neutrino", "neutralino", "neutrons", "electronic", "electroweak", "negative", "relative", "positron", "electron",
        "different", "difference", "detector", "detected", "selected", "selection", "section", "sections", "estimator", "estimated",
        "horizontal", "vertical", "increase", "decrease", "internal", "external", "interval", "statistic", "statistics", "systematic",
        "processes", "processed", "corrected", "connected", "collected", "expected", "excepted", "inclusive", "exclusive", "consist",
        "content", "context", "contest", "weighted", "weighed", "affected", "effected", "gaugino", "gluino", "squarks", "quarks");

    private static final Pattern WORD = Pattern.compile("(?<![\\p{L}\\\\'-])\\p{L}[\\p{L}]+(?![\\p{L}'-])");

    private static void writing(TexModel m, List<Problem> out) {
        final Map<String, int[]> count = new HashMap<>();
        final Map<String, TexModel.Place> first = new LinkedHashMap<>();
        final Map<String, TexModel.Place> acronyms = new LinkedHashMap<>();
        final Map<String, Integer> times = new HashMap<>();
        final Set<String> explained = new HashSet<>();
        for (Source s : m.sources.values()) {
            final String name = String.valueOf(s.file.getFileName()).toLowerCase(Locale.ROOT);
            if (!name.endsWith(".tex") && !s.file.equals(m.main)) {
                continue;
            }
            final Matcher w = WORD.matcher(s.text);
            while (w.find()) {
                if (s.mode[w.start()] != TexModel.TEXT) {
                    continue;
                }
                final String word = w.group();
                if (word.length() <= 6 && word.length() >= 2 && word.equals(word.toUpperCase(Locale.ROOT))
                    && word.chars().allMatch(c -> c >= 'A' && c <= 'Z')) {
                    times.merge(word, 1, Integer::sum);
                    acronyms.putIfAbsent(word, new TexModel.Place(s.file, w.start()));
                    final int a = w.start(), b = w.end();
                    if (a > 0 && b < s.text.length() && s.text.charAt(a - 1) == '(' && (s.text.charAt(b) == ')'
                        || s.text.startsWith("s)", b)) || s.text.startsWith(" (", b) || s.text.startsWith(", for ", b)) {
                        explained.add(word);
                    }
                    continue;
                }
                final String low = word.toLowerCase(Locale.ROOT);
                count.computeIfAbsent(low, k -> new int[1])[0]++;
                first.putIfAbsent(low, new TexModel.Place(s.file, w.start()));
            }
        }
        // a word seen once, one letter away from one seen often
        final Map<String, Integer> often = new TreeMap<>();
        for (Map.Entry<String, int[]> e : count.entrySet()) {
            if (e.getValue()[0] >= 4 && e.getKey().length() >= 6) {
                often.put(e.getKey(), e.getValue()[0]);
            }
        }
        if (often.size() < 4000) {
            for (Map.Entry<String, int[]> e : count.entrySet()) {
                final String w = e.getKey();
                if (e.getValue()[0] != 1 || w.length() < 7 || FINE.contains(w)) {
                    continue;
                }
                for (Map.Entry<String, Integer> o : often.entrySet()) {
                    final String f = o.getKey();
                    if (Math.abs(f.length() - w.length()) > 1 || f.charAt(0) != w.charAt(0) || inflected(w, f)
                        || Near.distance(w, f) != 1) {
                        continue;
                    }
                    final TexModel.Place p = first.get(w);
                    final String as = m.source(p.file()).text.substring(p.offset(), p.offset() + w.length());
                    final String fix = Character.isUpperCase(as.charAt(0)) ? Character.toUpperCase(f.charAt(0)) + f.substring(1) : f;
                    out.add(new Problem("typo", Level.ADVICE, p.file(), p.offset(), p.offset() + w.length(), "Is this " + fix
                        + ", as " + o.getValue() + " times in the document?", List.of(new Fix("Write " + fix, new Edit(p.file(),
                        p.offset(), p.offset() + w.length(), fix)))));
                    break;
                }
            }
        }
        // British and American spelling in one document: the rarer way is pointed at
        int british = 0, american = 0;
        for (String[] v : VARIANTS) {
            british += times(count, v[0]);
            american += times(count, v[1]);
        }
        if (british > 0 && american > 0) {
            final boolean keepBritish = british >= american;
            for (String[] v : VARIANTS) {
                final String wrong = keepBritish ? v[1] : v[0], right = keepBritish ? v[0] : v[1];
                final TexModel.Place p = first.get(wrong);
                if (p != null) {
                    final String as = m.source(p.file()).text.substring(p.offset(), p.offset() + wrong.length());
                    final String fix = Character.isUpperCase(as.charAt(0)) ? Character.toUpperCase(right.charAt(0)) + right.substring(1)
                        : right;
                    out.add(new Problem("variants", Level.ADVICE, p.file(), p.offset(), p.offset() + wrong.length(), (keepBritish
                        ? "American" : "British") + " spelling, in a document that is mostly " + (keepBritish ? "British" : "American")
                        + ".", List.of(new Fix("Write " + fix, new Edit(p.file(), p.offset(), p.offset() + wrong.length(), fix)))));
                }
            }
        }
        if (m.words() > 300) {
            for (Map.Entry<String, TexModel.Place> a : acronyms.entrySet()) {
                final String w = a.getKey();
                if (times.get(w) >= 3 && !explained.contains(w) && !NAMES.contains(w)) {
                    final TexModel.Place p = a.getValue();
                    out.add(new Problem("acronym", Level.ADVICE, p.file(), p.offset(), p.offset() + w.length(), w + " is used "
                        + times.get(w) + " times and never written out: \"... (" + w + ")\".", List.of()));
                }
            }
        }
    }

    private static final Set<String> NAMES = Set.of("CERN", "LHC", "ATLAS", "CMS", "ALICE", "ROOT", "GEANT", "PYTHIA", "HERWIG", "SHERPA",
        "CDF", "LEP", "PDG", "DESY", "HERA", "SLAC", "KEK", "USA", "UK", "EU", "II", "III", "IV", "VI", "VII", "VIII", "IX", "XI",
        "XII", "FNAL", "BNL", "RHIC", "BESIII", "OPAL", "DELPHI", "ID", "OK", "PDF", "CPU", "GPU", "RAM", "BR", "CL", "CP", "SU", "TODO",
        "MINUIT", "FASTJET", "POWHEG", "MADGRAPH", "DELPHES", "IEEE", "DOI", "URL");

    private static int times(Map<String, int[]> count, String w) {
        final int[] c = count.get(w);
        return c == null ? 0 : c[0];
    }

    /** True when two words differ by their ending only: measured, measures. */
    private static boolean inflected(String a, String b) {
        int k = 0;
        while (k < a.length() && k < b.length() && a.charAt(k) == b.charAt(k)) {
            k++;
        }
        return k >= Math.max(a.length(), b.length()) - 2;
    }

    // ------------------------------------------------------------------
    // Mending
    // ------------------------------------------------------------------

    /** Edits put in the order they can be made in: from the last place of a file to the first, those that overlap left out. */
    static Map<Path, List<Edit>> ordered(Collection<Edit> edits) {
        final Map<Path, List<Edit>> out = new LinkedHashMap<>();
        for (Edit e : edits) {
            out.computeIfAbsent(e.file(), k -> new ArrayList<>()).add(e);
        }
        for (List<Edit> l : out.values()) {
            l.sort(Comparator.comparingInt(Edit::from).thenComparingInt(Edit::to).reversed());
            int limit = Integer.MAX_VALUE;
            final List<Edit> kept = new ArrayList<>();
            for (Edit e : l) {
                if (e.to() <= limit) {
                    kept.add(e);
                    limit = e.from();
                }
            }
            l.clear();
            l.addAll(kept);
        }
        return out;
    }
}
