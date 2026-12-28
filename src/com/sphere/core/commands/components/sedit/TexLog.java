package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.sedit.TexCheck.Level;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads LaTeX's log and says it in plain words: what is wrong, where, and what is usually done about it. The line LaTeX
 * names is often the one where it gave up, not the one to mend: where the two differ, it is said.
 */
final class TexLog {

    private TexLog() {
    }

    /** Something LaTeX said: where (line 0 when it did not say), in its words and in plain ones; the word it stopped on. */
    record Message(Level level, Path file, int line, String code, String raw, String plain, String word) {
    }

    private static final Pattern ERROR = Pattern.compile("^((?:[A-Za-z]:)?[^:(){}\"]+\\.[A-Za-z]{2,4}):(\\d+): (.+)$");
    private static final Pattern BANG = Pattern.compile("^! (.+)$");
    private static final Pattern AT = Pattern.compile("^l\\.(\\d+) ?(.*)$");
    private static final Pattern INPUT_LINE = Pattern.compile("on input line (\\d+)");
    private static final Pattern BOX = Pattern.compile("^(Over|Under)full \\\\(h|v)box \\((?:([\\d.]+)pt too (?:wide|high)|badness (\\d+))\\)"
        + "(?: (?:in paragraph|in alignment|detected)? ?at lines? (\\d+)(?:--(\\d+))?)?.*$");
    private static final Pattern COMMAND = Pattern.compile("\\\\[A-Za-z@]+\\*?|\\\\[^A-Za-z@]");
    private static final Pattern CHARACTER = Pattern.compile("^Missing character: There is no (.+?) (?:\\(U\\+?[0-9A-F]+\\) )?in font (\\S+?)!?$");

    /** What an error says, what it means. $1... are the words of the first; "word" the command LaTeX stopped on. */
    private static final String[][] PLAIN = {
        {"Undefined control sequence\\.?", "undefined", "LaTeX does not know %w."},
        {"LaTeX Error: Environment (\\S+) undefined\\.?", "environment", "There is no environment called $1."},
        {"LaTeX Error: File `([^']+)' not found\\.?", "file", "The file $1 was not found."},
        {"LaTeX Error: \\\\begin\\{([^}]*)\\} on input line (\\d+) ended by \\\\end\\{([^}]*)\\}\\.?", "env",
            "The \\begin{$1} of line $2 is closed by \\end{$3}."},
        {"LaTeX Error: \\\\begin\\{([^}]*)\\} ended by \\\\end\\{([^}]*)\\}\\.?", "env", "\\end{$2} closes nothing: the open one is $1."},
        {"LaTeX Error: \\\\verb illegal in (?:command )?argument\\.?", "verb",
            "\\verb cannot stand in the argument of another command: use \\texttt."},
        {"LaTeX Error: Command (\\\\\\S+) already defined.*", "defined",
            "$1 exists already: choose another name, or use \\renewcommand to change it."},
        {"LaTeX Error: Missing \\\\begin\\{document\\}\\.?", "preamble",
            "Something is printed before \\begin{document}: the preamble may only hold settings."},
        {"LaTeX Error: Can be used only in preamble\\.?", "preamble", "%w belongs in the preamble, before \\begin{document}."},
        {"LaTeX Error: Something's wrong--perhaps a missing \\\\item\\.?", "item",
            "A list must begin with \\item, and an empty list is refused."},
        {"LaTeX Error: Lonely \\\\item--perhaps a missing list environment\\.?", "item",
            "\\item stands outside a list: \\begin{itemize} is missing."},
        {"LaTeX Error: There's no line here to end\\.?", "line", "\\\\ with nothing before it: leave an empty line, or use \\vspace."},
        {"LaTeX Error: Option clash for package ([^.]+)\\.?", "option",
            "The package $1 is loaded twice with different options: give them all the first time."},
        {"LaTeX Error: Not in outer par mode\\.?", "float", "A figure or a table stands where it cannot float: in a box, a minipage or"
            + " another float."},
        {"LaTeX Error: Too many unprocessed floats\\.?", "float",
            "Too many figures wait for a place: a \\clearpage lets them go, or fewer [h]."},
        {"LaTeX Error: No \\\\title given\\.?", "title", "\\maketitle needs a \\title."},
        {"(?:LaTeX|Package amsmath) Error: (\\\\\\S+) allowed only in math mode.*", "math",
            "$1 belongs in a formula: put it between $ signs."},
        {"Package \\S+ Error: File `([^']+)' not found.*", "file", "The picture $1 was not found: an empty frame stands for it."},
        {"LaTeX Error: Bad math environment delimiter\\.?", "math", "A \\[ or \\( opens a formula inside one, or closes none."},
        {"LaTeX Error: Unknown option `([^']+)' for package `([^']+)'\\.?", "option", "The package $2 has no option $1."},
        {"(?:LaTeX|Package x?color) Error: Undefined color `([^'!]*![^']*)'\\.?", "color", "The mix of colors $1 needs the package xcolor."},
        {"(?:LaTeX|Package x?color) Error: Undefined color `([^']*)'\\.?", "color", "No color is called $1: \\definecolor makes it."},
        {"LaTeX Error: Unicode character (\\S+) \\(U\\+([0-9A-F]+)\\).*", "character",
            "The character $1 cannot be typed as it is: use its command, or LuaLaTeX."},
        {"LaTeX Error: Counter too large\\.?", "counter", "A counter written in letters went past z."},
        {"LaTeX Error: (\\\\\\S+) undefined\\.?", "undefined", "$1 does not exist yet: \\newcommand makes it."},
        {"LaTeX Error: Extra \\}, or forgotten \\\\endgroup\\.?", "brace", "A } too many, or an environment not closed before it."},
        {"LaTeX Error: Unknown float option `([^']*)'\\.?", "float", "$1 is not a place for a float: use h, t, b or p; H needs the"
            + " package float."},
        {"LaTeX Error: Cannot determine size of graphic in (.+) \\(no BoundingBox\\)\\.?", "file",
            "pdfLaTeX cannot read $1: it takes PDF, PNG and JPG."},
        {"LaTeX Error: Unknown graphics extension: ([^.]*\\.\\w+)\\.?", "file", "pdfLaTeX does not read $1 files: PDF, PNG and JPG only."},
        {"Missing \\$ inserted\\.?", "dollar",
            "Something of a formula stands outside one (_ ^ or a symbol), or a $ is missing before this line."},
        {"Missing (\\}|\\{) inserted\\.?", "brace", "A $1 is missing, here or a little before."},
        {"Extra \\}, or forgotten (\\S+?)\\.?", "brace", "A } too many, or a formula not closed by $1 before it."},
        {"Extra \\\\right\\.?", "left", "A \\right without its \\left."},
        {"Missing \\\\right\\. inserted\\.?", "left", "A \\left without its \\right: write \\right. when nothing is to show."},
        {"Too many \\}'s\\.?", "brace", "A } too many: no { is open here."},
        {"Argument of (\\\\\\S+) has an extra \\}\\.?", "brace", "The argument of $1 ends too early: a } too many in it, or a command"
            + " that cannot stand there without \\protect."},
        {"Runaway argument\\?", "brace", "An argument has no end: its } is missing."},
        {"Paragraph ended before (\\\\\\S+?) ?was complete\\.?", "brace", "The argument of $1 is not closed before the empty line."},
        {"File ended while scanning (?:use|definition|text) of (\\\\\\S+?)\\s*\\.?", "brace",
            "The end of the file came before the argument of $1 was closed: a } is missing above."},
        {"Misplaced \\\\cr\\.?", "table", "A \\\\ of a table or an alignment stands outside one."},
        {"Misplaced alignment tab character &\\.?", "special", "& outside a table or an alignment: a plain & is \\&."},
        {"Extra alignment tab has been changed to \\\\cr\\.?", "table", "This row has more cells than the table has columns."},
        {"Misplaced \\\\noalign\\.?", "table", "\\hline or a rule must follow a \\\\ directly."},
        {"Misplaced \\\\omit\\.?", "table", "\\multicolumn must be the first thing of its cell."},
        {"Missing number, treated as zero\\.?", "number", "A number is expected here."},
        {"Illegal unit of measure \\(pt inserted\\)\\.?", "number", "A length needs its unit: 2cm, 12pt, 0.5\\textwidth."},
        {"Double superscript\\.?", "script", "Two exponents on one symbol: x^{a^b} or {x^a}^b."},
        {"Double subscript\\.?", "script", "Two indices on one symbol: x_{a_b} or x_{ab}."},
        {"Display math should end with \\$\\$\\.?", "dollar", "A formula opened by $$ is closed by a single $."},
        {"You can't use `(.+?)' (?:in (.+?) mode|here.*)\\.?", "mode", "$1 cannot stand here."},
        {"Dimension too large\\.?", "number", "A length is larger than TeX can hold: a picture or a plot out of its frame."},
        {"Arithmetic overflow\\.?", "number", "A number is larger than TeX can hold."},
        {"TeX capacity exceeded.*", "capacity", "A command calls itself without end, or the drawing is too large for TeX."},
        {"Package (\\S+) Error: (.+)", "package", "$1: $2"},
        {"Emergency stop\\.?", "stop", "LaTeX gave up here; the errors above say why."},
        {"(?:I can't write on file|Permission denied).*", "file", "The PDF is open in another program."},
        {"Interruption\\.?", "stop", "Stopped."},
        {"Undefined font.*|Font (\\S+?)=.* not loadable.*", "font", "A font is missing in this LaTeX."},
        {"LaTeX Error: (.+)", "latex", "$1"},
    };

    private static final Pattern[] SAYS = new Pattern[PLAIN.length];

    static {
        for (int k = 0; k < PLAIN.length; k++) {
            SAYS[k] = Pattern.compile(PLAIN[k][0]);
        }
    }

    /** What a log says. files gives the document's file a name of LaTeX's stands for, or null for one of LaTeX's own. */
    static List<Message> read(String log, Function<String, Path> files, TexModel m) {
        final List<Message> out = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        final String[] l = log.split("\\R");
        final Deque<String> open = new ArrayDeque<>();
        for (int i = 0; i < l.length && out.size() < 300; i++) {
            final String s = l[i];
            final Matcher e = ERROR.matcher(s), b = BANG.matcher(s);
            final boolean placed = e.matches();
            if (placed || b.matches()) {
                final String what = (placed ? e.group(3) : b.group(1)).strip();
                if (what.startsWith("==> Fatal error")) {
                    continue;
                }
                String first = null, inside = null;
                int line = placed ? Integer.parseInt(e.group(2)) : 0;
                String said = what;
                for (int k = i + 1; k < l.length && k < i + 40; k++) {
                    final Matcher at = AT.matcher(l[k]);
                    if (at.matches()) {
                        first = at.group(2);
                        line = line == 0 ? Integer.parseInt(at.group(1)) : line;
                        i = k;
                        break;
                    }
                    if (ERROR.matcher(l[k]).matches() || BANG.matcher(l[k]).matches()) {
                        break;
                    }
                    if (k == i + 1 && !l[k].isBlank() && !l[k].startsWith("<") && !l[k].contains("->") && what.startsWith("Package")) {
                        said += " " + l[k].replaceFirst("^\\([^)]*\\)\\s*", "").strip();
                    }
                    if (inside == null && (l[k].startsWith("<") || l[k].contains("->"))) {
                        // the command was met inside another one, or in its argument
                        inside = l[k].replaceFirst("^.*?->", "");
                    }
                }
                final Path f = files.apply(placed ? e.group(1) : open.isEmpty() ? "" : open.peek());
                if (placed && f == null) {
                    // a file LaTeX wrote itself, or one of its own: its lines are not those of the text
                    line = 0;
                }
                final Message q = error(said, f, line, what.startsWith("Undefined control") && inside != null ? inside : first == null ? ""
                    : first, m);
                if (q != null && seen.add(q.plain + q.line + q.file)) {
                    out.add(q);
                }
                continue;
            }
            final Matcher x = BOX.matcher(s);
            if (x.matches()) {
                box(x, files.apply(open.isEmpty() ? "" : open.peek()), out);
                // the text of the line follows, up to an empty one
                while (i + 1 < l.length && !l[i + 1].isBlank()) {
                    i++;
                }
                continue;
            }
            final Matcher c = CHARACTER.matcher(s);
            if (c.matches()) {
                if (seen.add("character" + c.group(1))) {
                    out.add(new Message(Level.WARNING, files.apply(open.isEmpty() ? "" : open.peek()), 0, "character", s, "The character "
                        + c.group(1) + " is not in the font " + c.group(2) + ": it is not printed.", c.group(1)));
                }
                continue;
            }
            if (s.startsWith("BIB: ") || s.startsWith("SEDIT: ")) {
                references(s, out, m);
                continue;
            }
            if (s.contains("Warning: ")) {
                final StringBuilder w = new StringBuilder(s);
                while (i + 1 < l.length && !l[i + 1].isBlank() && (l[i + 1].matches("\\([A-Za-z0-9.-]+\\)\\s.*") || l[i + 1].startsWith(
                    "               "))) {
                    w.append(' ').append(l[++i].replaceFirst("^\\([^)]*\\)\\s*", "").strip());
                }
                warning(w.toString(), files.apply(open.isEmpty() ? "" : open.peek()), out, seen, m);
                continue;
            }
            parentheses(s, open);
        }
        return causes(out);
    }

    /** What is said first or most precisely at a line explains it; the rest there comes from it. */
    private static final List<String> CLEAR = List.of("env", "verb", "undefined", "environment", "file", "character", "defined", "option",
        "package", "preamble", "float", "item", "math");

    /** Leaves the causes: one mistake makes LaTeX complain several times. */
    private static List<Message> causes(List<Message> all) {
        final List<Message> out = new ArrayList<>();
        final boolean some = all.stream().anyMatch(m -> m.level == Level.ERROR && !m.code.equals("stop"));
        Message last = null;
        for (Message m : all) {
            if (m.level != Level.ERROR) {
                final String raw = m.raw.replaceFirst("' not found.*", "' not found");
                if (!raw.startsWith("File `") || all.stream().noneMatch(o -> o.level == Level.ERROR && o.raw.contains(raw))) {
                    out.add(m);
                }
                continue;
            }
            if (m.code.equals("stop") && some) {
                continue;
            }
            final boolean clear = CLEAR.contains(m.code);
            if (last != null && m.line > 0 && last.line > 0 && java.util.Objects.equals(m.file, last.file)) {
                if (m.line == last.line && !clear) {
                    continue;
                }
                if (m.line == last.line && !CLEAR.contains(last.code)) {
                    out.remove(last);
                } else if (m.code.equals("dollar") && last.code.equals("dollar") && m.line - last.line <= 3) {
                    // LaTeX opens a formula there, and closes it at the end of the paragraph
                    last = m;
                    continue;
                } else if (m.code.equals("env") && last.code.equals("environment")) {
                    continue;
                }
            }
            out.add(m);
            last = m;
        }
        return out;
    }

    private static final Pattern FILE = Pattern.compile("\\G\\(\"?((?:[A-Za-z]:)?[./\\w][^()\"{}<>\\[\\]]*?\\.[A-Za-z]{2,4})\"?(?=[\\s()\\[<{]|$)");

    /** The files LaTeX is reading: "(file" opens one, ")" closes the last. */
    private static void parentheses(String s, Deque<String> open) {
        final Matcher f = FILE.matcher(s);
        for (int k = 0; k < s.length(); k++) {
            final char c = s.charAt(k);
            if (c == '(') {
                if (f.find(k)) {
                    open.push(f.group(1));
                    k = f.end() - 1;
                } else {
                    open.push(open.isEmpty() ? "" : open.peek());
                }
            } else if (c == ')' && !open.isEmpty()) {
                open.pop();
            }
        }
    }

    private static Message error(String what, Path file, int line, String context, TexModel m) {
        String word = "";
        final Matcher c = COMMAND.matcher(context);
        while (c.find()) {
            word = c.group();
        }
        for (int k = 0; k < SAYS.length; k++) {
            final Matcher s = SAYS[k].matcher(what);
            if (!s.matches()) {
                continue;
            }
            String plain = PLAIN[k][2];
            for (int g = s.groupCount(); g >= 1; g--) {
                plain = plain.replace("$" + g, s.group(g) == null ? "" : s.group(g).strip());
            }
            plain = plain.replace("%w", word.isEmpty() ? "this command" : word).replaceAll("the argument of \\\\\\S*@\\S*", "an argument");
            final String code = PLAIN[k][1];
            if (code.equals("stop") && line == 0) {
                return null;
            }
            if (m != null && (line == 0 || file == null)) {
                if (code.equals("file") && s.groupCount() > 0 && s.group(1) != null) {
                    // LaTeX does not say where it was asked for the file
                    final String name = s.group(1).replaceFirst("\\.[A-Za-z]+$", "");
                    for (TexModel.Source o : m.sources.values()) {
                        final Matcher at = Pattern.compile("[{,/ ]" + Pattern.quote(name) + "[.,} ]").matcher(o.text);
                        if (at.find()) {
                            return new Message(Level.ERROR, o.file, o.line(at.start()) + 1, code, what, plain, s.group(1));
                        }
                    }
                }
                final Matcher quoted = Pattern.compile("[`\"]([^'\"`\\s]{3,})['\"]").matcher(what);
                final String title = heading(context);
                // the text holds what LaTeX quotes; or the line it wrote in the contents comes from a title
                for (String sought : file != null ? new String[0] : new String[] {quoted.find() ? quoted.group(1) : null, title == null ? null : "{" + title
                    + "}"}) {
                    for (TexModel.Source o : sought == null ? List.<TexModel.Source>of() : m.sources.values()) {
                        final int at = o.text.indexOf(sought);
                        if (at >= 0) {
                            return new Message(Level.ERROR, o.file, o.line(at) + 1, code, what, capital(plain), sought.replaceAll("^\\{|\\}$", ""));
                        }
                    }
                }
                file = file == null ? m.main : file;
            }
            if (code.equals("undefined") && word.length() > 1) {
                final String name = word.substring(1), need = TexWords.packageOf(name);
                if (need != null && !need.isEmpty() && (m == null || TexCheck.none(m.loaded(), need))) {
                    plain = word + " needs the package " + need.split(",")[0] + ".";
                } else {
                    final List<String> names = new ArrayList<>(TexWords.commands().keySet());
                    names.addAll(TexWords.symbols().keySet());
                    if (m != null) {
                        names.addAll(m.defined.keySet());
                    }
                    final String near = TexModel.Near.of(name, names);
                    plain = "LaTeX does not know " + word + (near == null ? ": is its package loaded?" : ". Is it \\" + near + "?");
                }
            }
            if (code.equals("package")) {
                word = s.group(1);
            }
            return new Message(Level.ERROR, file, line, code, what, capital(plain), word);
        }
        return new Message(Level.ERROR, file, line, "latex", what, what, word);
    }

    private static final Pattern CONTENTS = Pattern.compile("\\\\contentsline \\{\\w+\\}\\{(?:\\\\numberline \\{[^}]*\\})?(?:\\\\ignorespaces )?(.+?)\\}\\{\\d*\\}.*");

    /** The title a line of the contents was made of, or null. */
    private static String heading(String context) {
        final Matcher c = CONTENTS.matcher(context.strip());
        return c.matches() ? c.group(1).strip() : null;
    }

    private static String capital(String s) {
        return s.isEmpty() || s.startsWith("\\") ? s : s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }

    private static void box(Matcher x, Path file, List<Message> out) {
        final int line = x.group(5) == null ? 0 : Integer.parseInt(x.group(5));
        if (x.group(1).equals("Over")) {
            final double pt = Double.parseDouble(x.group(3));
            if (pt < 1) {
                return;
            }
            final String mm = String.format(Locale.ROOT, pt < 10 ? "%.1f" : "%.0f", pt * 0.3515);
            out.add(new Message(Level.ADVICE, file, line, "box", x.group(), x.group(2).equals("h") ? "A line goes " + mm
                + " mm into the margin: LaTeX found no place to cut it." : "A page is " + mm + " mm too high.", ""));
        } else if ("10000".equals(x.group(4)) && x.group(2).equals("h") && line > 0) {
            out.add(new Message(Level.ADVICE, file, line, "underfull", x.group(), "A line is left almost empty: is there a \\\\ at the end"
                + " of a paragraph?", ""));
        }
    }

    private static void warning(String s, Path file, List<Message> out, Set<String> seen, TexModel m) {
        final String what = s.replaceFirst("^.*?Warning: ", "").strip();
        final Matcher n = INPUT_LINE.matcher(what);
        final int line = n.find() ? Integer.parseInt(n.group(1)) : 0;
        if (what.startsWith("There were ") || what.contains("Rerun") || what.contains("may have changed") || what.contains(
            "float specifier changed") || what.contains("Size substitutions") || what.contains("Font shape") && what.contains("size <")
            || what.startsWith("Token not allowed in a PDF string") && seen.contains("pdfstring")) {
            return;
        }
        if (m != null && m.isLatex() && (what.startsWith("Reference `") || what.startsWith("Citation `") || what.startsWith("Label `"))) {
            // the editor has said it already, with what to write instead
            return;
        }
        String plain = what.replaceAll("\\s*on input line \\d+\\.?", ".").replaceAll("\\s+", " ").replace("..", ".");
        Level level = Level.WARNING;
        String code = "latex";
        if (what.startsWith("Token not allowed in a PDF string")) {
            seen.add("pdfstring");
            plain = "A title holds a formula the PDF's outline cannot show: \\texorpdfstring{formula}{words} gives both.";
            level = Level.ADVICE;
        } else if (what.startsWith("Float too large for page")) {
            plain = "This figure or table is higher than the page.";
        } else if (what.startsWith("Font shape")) {
            plain = "A font is replaced by another: " + plain.replaceFirst("^Font shape ", "");
            level = Level.ADVICE;
        } else if (what.startsWith("Reference `") || what.startsWith("Citation `")) {
            code = "ref";
        }
        if (seen.add(plain + line)) {
            out.add(new Message(level, file, line, code, what, plain, ""));
        }
    }

    private static void references(String s, List<Message> out, TexModel m) {
        final String what = s.substring(s.indexOf(' ') + 1).replaceFirst("^Warning--", "").strip();
        final Matcher k = Pattern.compile("(?:in|entry for) \"?([^\\s\"]+)\"?$|database entry for \"([^\"]+)\"").matcher(what);
        Path file = null;
        int line = 0;
        String plain = what;
        if (k.find()) {
            final String key = k.group(1) == null ? k.group(2) : k.group(1);
            final TexModel.Entry e = m == null ? null : m.entries.get(key);
            if (e != null) {
                file = e.file();
                line = m.source(file).line(e.at()) + 1;
            } else if (what.startsWith("I didn't find")) {
                // a citation that is not there: said where it stands
                return;
            }
        }
        if (what.startsWith("empty ")) {
            plain = "This reference has no " + what.substring(6).replaceFirst(" in .*$", "") + ".";
        }
        out.add(new Message(s.startsWith("SEDIT: ") ? Level.ERROR : Level.ADVICE, file, line, "bib", what, capital(plain), ""));
    }
}
