package com.sphere.core.snn.feynman;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A block of diagrams put into a program of one's own, at the caret -- where a definition can stand there: the caret
 * inside a function (C++, ROOT), or inside a def, an if or a loop (Python, Julia), the block goes before the definition
 * the caret is in (with the comments and decorators above it), and the line that draws the diagrams goes at the caret
 * itself; the library the block needs is included at the head of the program when it is not ({@code #include
 * "sphere_feynman.hpp"}, {@code from sphere_feynman import ...}, {@code include(... "SphereFeynman.jl")}, ROOT's
 * headers). Nothing of the program is changed but what is put in.
 */
public final class FeynCodeInsert {

    private FeynCodeInsert() {
    }

    /** A change of the text: 'length' characters at 'offset' replaced by 'text' (0: put in). */
    public record Edit(int offset, int length, String text) {
    }

    /**
     * What putting the block in does: the edits, from the last place to the first (each offset holds as they are made
     * in that order), the block, its name, and what is done, in words.
     */
    public record Plan(List<Edit> edits, String block, String name, String call, List<String> said) {
        public String apply(String text) {
            String t = text;
            for (Edit e : edits) {
                t = t.substring(0, e.offset()) + e.text() + t.substring(e.offset() + e.length());
            }
            return t;
        }
    }

    /** The language a file is written in, by its extension (null: none the studio writes). */
    public static FeynCode.Language languageOf(String fileName) {
        final String n = fileName == null ? "" : fileName;
        if (n.endsWith(".C")) {
            return FeynCode.Language.ROOT;
        }
        final String l = n.toLowerCase(java.util.Locale.ROOT);
        if (l.endsWith(".cpp") || l.endsWith(".cxx") || l.endsWith(".cc") || l.endsWith(".hpp") || l.endsWith(".hh") || l.endsWith(".h")
            || l.endsWith(".c++") || l.endsWith(".ipp")) {
            return FeynCode.Language.CPP;
        }
        if (l.endsWith(".py") || l.endsWith(".pyw")) {
            return FeynCode.Language.PYTHON;
        }
        if (l.endsWith(".jl")) {
            return FeynCode.Language.JULIA;
        }
        return null;
    }

    /** The line that draws the diagrams of a block, into a file named after it: feyn_save_all(FEYN_EE, "ee.pdf"). */
    public static String call(FeynCode.Language lang, String name) {
        final String file = FeynCode.fileName(name);
        return switch (lang) {
            case CPP -> "sphere_feynman::save_all(" + name + "(), \"" + file + ".pdf\");";
            case ROOT -> name + "(\"" + file + "\");";
            case PYTHON, JULIA -> "feyn_save_all(" + name + ", \"" + file + ".pdf\")";
        };
    }

    /** A block name free in the text: 'name', else name_2, name_3... */
    public static String unique(String text, String name) {
        final String base = FeynCode.identifier(name);
        String n = base;
        int k = 2;
        while (Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(n) + "(?![A-Za-z0-9_])").matcher(text).find()) {
            n = base + "_" + k++;
        }
        return n;
    }

    /** Where a block goes when no caret says: before the program's main (the comments above it with it), else at its end. */
    public static int defaultPlace(FeynCode.Language lang, String text) {
        final String s = text == null ? "" : text;
        final Pattern main = switch (lang) {
            case CPP, ROOT -> Pattern.compile("(?m)^[\\w:<>*& \\t]*\\bmain\\s*\\(");
            case PYTHON -> Pattern.compile("(?m)^(def\\s+main\\b|if\\s+__name__\\s*==)");
            case JULIA -> Pattern.compile("(?m)^(function\\s+main\\b|main\\s*\\()");
        };
        final java.util.regex.Matcher m = main.matcher(s);
        if (!m.find()) {
            return s.length();
        }
        int at = lineStart(s, m.start());
        final String c = lang == FeynCode.Language.PYTHON || lang == FeynCode.Language.JULIA ? "#" : "//";
        while (at > 0) {
            final int ps = lineStart(s, at - 1);
            final String prev = s.substring(ps, at - 1).strip();
            if (prev.isEmpty() || prev.contains(FeynCode.MARK) || prev.contains(FeynCode.MARK_END)
                || !(prev.startsWith(c) || prev.startsWith("@") || c.equals("//") && (prev.startsWith("/*") || prev.startsWith("*")))) {
                break;
            }
            at = ps;
        }
        return at;
    }

    /** How the block of these diagrams goes into a program, at a caret. */
    public static Plan plan(FeynCode.Language lang, String text, int caret, List<FeynDiagram> ds, String name, boolean momenta) {
        final String s = text == null ? "" : text;
        final int at0 = Math.max(0, Math.min(caret, s.length()));
        final String n = unique(s, name);
        final String block = FeynCode.block(lang, ds, n, momenta, true);
        final List<String> said = new ArrayList<>();
        // where the block can stand, and whether the caret is where the drawing line can go
        int at = lineStart(s, at0);
        boolean draw = false;
        String indent = "";
        String before = null;
        FeynCode.Block in = null;
        for (FeynCode.Block b : FeynCode.blocks(s)) {
            if (at0 > b.start() && at0 < b.end()) {
                in = b;
            }
        }
        if (in != null) {
            at = in.start();                         // never into another block: before it
            said.add("put before the block \"" + in.name() + "\" the caret was in");
        } else if (lang == FeynCode.Language.CPP || lang == FeynCode.Language.ROOT) {
            final Scan c = cScan(s, at0);
            if (c.outer >= 0) {
                at = declarationStart(s, c.outer, "//");
                draw = c.statement;
                before = firstWords(s, at);
                indent = c.statement ? indentAt(s, at0) : "";
            }
        } else {
            final int[] top = topLevel(s, at0, lang == FeynCode.Language.JULIA);
            if (top[0] >= 0) {
                at = top[0];
                draw = top[1] == 1;
                before = firstWords(s, at);
                indent = indentAt(s, at0);
                if (indent.isEmpty()) {
                    indent = "    ";
                }
            }
        }
        if (before != null) {
            said.add("the block \"" + n + "\" put before " + before + ", where a definition stands");
        } else if (in == null) {
            said.add("the block \"" + n + "\" put at the caret");
        }
        final List<Edit> edits = new ArrayList<>();
        // the drawing line, at the caret: on its line when the line is empty, else after it (before it at its start)
        String call = null;
        if (draw) {
            call = call(lang, n);
            final int ls = lineStart(s, at0);
            final int le = lineEnd(s, at0);
            final String line = s.substring(ls, le);
            if (line.isBlank()) {
                edits.add(new Edit(ls, line.length(), indent + call));
            } else if (at0 <= ls + leading(line)) {
                edits.add(new Edit(ls, 0, indentOf(line) + call + "\n"));
            } else {
                edits.add(new Edit(le, 0, "\n" + indentOf(line) + (opensBlock(line) ? "    " : "") + call));
            }
            said.add("the line drawing them (" + call + ") put at the caret");
        }
        // the block, a blank line around it
        if (at0 == s.length() && in == null && before == null) {
            at = s.length();                          // at the very end: after the last line, ended first when it is not
        }
        final boolean unended = at == s.length() && !s.isEmpty() && s.charAt(s.length() - 1) != '\n';
        final boolean blankBefore = at == 0 || !unended && lineBlankBefore(s, at);
        final boolean blankAfter = at >= s.length() || s.substring(at, lineEnd(s, at)).isBlank();
        edits.add(new Edit(at, 0, (unended ? "\n\n" : blankBefore ? "" : "\n") + block + (blankAfter ? "" : "\n")));
        // the library, at the head of the program
        final List<String> heads = heads(lang, s, ds);
        if (!heads.isEmpty()) {
            final int h = headPlace(lang, s, at);
            edits.add(new Edit(h, 0, String.join("\n", heads) + "\n"));
            said.add(heads.size() == 1 ? heads.get(0) + " added at the head" : heads.size() + " lines of headers added at the head");
        }
        // from the last place to the first; at one place, the one listed first ends last in the text
        final List<Edit> ordered = new ArrayList<>(edits);
        ordered.sort(Comparator.comparingInt(Edit::offset).reversed());
        return new Plan(ordered, block, n, call, said);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // C++ and ROOT: the braces
    // ------------------------------------------------------------------------------------------------------------------

    /** The braces open at a place: the outermost one not a namespace's (its offset, -1: none), and whether a statement can stand there. */
    private record Scan(int outer, boolean statement) {
    }

    private static Scan cScan(String s, int upTo) {
        final List<int[]> open = new ArrayList<>();      // {offset, kind, parens outside}: kind 0 namespace, 1 type, 2 code, 3 initializer
        int parens = 0;
        int i = 0;
        while (i < upTo) {
            final char c = s.charAt(i);
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                i = lineEnd(s, i);
                continue;
            }
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                final int e = s.indexOf("*/", i + 2);
                i = e < 0 ? s.length() : e + 2;
                continue;
            }
            if (c == '#' && s.substring(lineStart(s, i), i).isBlank()) {
                int e = lineEnd(s, i);                   // a preprocessor line, its continuations with it
                while (e > 0 && e < s.length() && s.charAt(e - 1) == '\\') {
                    e = lineEnd(s, e + 1);
                }
                i = e;
                continue;
            }
            if (c == '"' && i > 0 && s.charAt(i - 1) == 'R') {
                final int lp = s.indexOf('(', i + 1);
                if (lp > 0 && lp - i - 1 <= 16) {
                    final String close = ")" + s.substring(i + 1, lp) + "\"";
                    final int e = s.indexOf(close, lp + 1);
                    i = e < 0 ? s.length() : e + close.length();
                    continue;
                }
            }
            if (c == '"' || c == '\'' && !(i > 0 && Character.isLetterOrDigit(s.charAt(i - 1)))) {
                i = skipQuoted(s, i, c);
                continue;
            }
            if (c == '{') {
                open.add(new int[]{i, kind(s, i, open.isEmpty() ? -1 : open.get(open.size() - 1)[1]), parens});
                parens = 0;
            } else if (c == '}') {
                if (!open.isEmpty()) {
                    parens = open.remove(open.size() - 1)[2];
                }
            } else if (c == '(') {
                parens++;
            } else if (c == ')') {
                parens = Math.max(0, parens - 1);
            }
            i++;
        }
        int outer = -1;
        for (int[] o : open) {
            if (o[1] != 0) {                             // the first not a namespace's: a definition's
                outer = o[0];
                break;
            }
        }
        final boolean statement = outer >= 0 && open.get(open.size() - 1)[1] == 2 && parens == 0;
        return new Scan(outer, statement);
    }

    /**
     * What a brace opens: 0 a namespace (or extern "C"), 1 the body of a class, a struct, an enum, a union, 2 code (a
     * function's body, an if, a loop, a lambda, a block), 3 an initializer ("= {", "return {", "f({", "Type{").
     */
    private static int kind(String s, int brace, int enclosing) {
        if (enclosing == 3) {
            return 3;
        }
        int k = brace - 1;
        while (k >= 0 && ";{}".indexOf(s.charAt(k)) < 0) {
            k--;
        }
        final String head = s.substring(k + 1, brace).replaceAll("//[^\\n]*", " ").replaceAll("(?s)/\\*.*?\\*/", " ")
            .replaceAll("(?m)^\\s*#.*$", " ").strip().replaceAll("^((public|private|protected)\\s*:\\s*)+", "");
        if (head.matches("(?s)(inline\\s+)?namespace\\b.*") || head.matches("(?s)extern\\s*\"C(\\+\\+)?\".*")) {
            return 0;
        }
        if (Pattern.compile("\\b(class|struct|union|enum)\\b").matcher(head).find() && !head.contains("(") && !head.contains("=")) {
            return 1;
        }
        if (head.isEmpty()) {
            return 2;                                    // a block of its own
        }
        final char p = head.charAt(head.length() - 1);
        if (p == ')' || p == ']') {
            return 2;                                    // a function, an if, a loop, a lambda
        }
        if (head.matches("(?s).*\\b(else|do|try|const|override|final|noexcept|mutable)") || head.matches("(?s).*->\\s*[\\w:<>,*& ]+")) {
            return 2;
        }
        return 3;                                        // after =, return, (, a comma, a type: an initializer
    }

    private static int skipQuoted(String s, int i, char q) {
        int k = i + 1;
        while (k < s.length()) {
            final char c = s.charAt(k);
            if (c == '\\') {
                k += 2;
                continue;
            }
            if (c == q || c == '\n') {
                return k + 1;
            }
            k++;
        }
        return s.length();
    }

    /**
     * The start of the declaration owning a brace: its line, and the lines above it that belong to it (its signature
     * on several lines, a template line, its comments) -- never a line of a Feynman block.
     */
    private static int declarationStart(String s, int brace, String comment) {
        int ls = lineStart(s, brace);
        while (ls > 0) {
            final int ps = lineStart(s, ls - 1);
            final String prev = s.substring(ps, ls - 1).strip();
            if (prev.isEmpty() || prev.contains(FeynCode.MARK) || prev.contains(FeynCode.MARK_END) || prev.startsWith("#")
                || prev.endsWith(";") || prev.endsWith("}") || prev.endsWith("{")) {
                break;
            }
            if (prev.startsWith(comment) || prev.startsWith("/*") || prev.startsWith("*") || prev.endsWith("*/")
                || !prev.isEmpty()) {
                ls = ps;
                continue;
            }
            break;
        }
        return ls;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Python and Julia: the indentation
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * The start of the statement at the top of the module the caret is in, when the caret is inside one ({-1, 0}: it
     * is at the top itself), and 1 when a statement can stand at the caret (not inside brackets).
     */
    private static int[] topLevel(String s, int caret, boolean julia) {
        final List<int[]> lines = lines(s);
        int l0 = 0;
        for (int k = 0; k < lines.size(); k++) {
            if (lines.get(k)[0] <= caret) {
                l0 = k;
            }
        }
        final String here = text(s, lines.get(l0));
        boolean inside;
        if (!here.isBlank()) {
            inside = Character.isWhitespace(here.charAt(0));
        } else {
            // an empty line: inside when the line above is in (or opens) a block and the editor indented this one, or
            // the line below is in the block too (or, in Julia, ends it)
            final String prev = near(s, lines, l0, -1);
            final String next = near(s, lines, l0, 1);
            final boolean prevIn = prev != null && (Character.isWhitespace(prev.charAt(0)) || prev.strip().endsWith(":")
                || julia && opens(prev));
            final boolean nextIn = next != null && (Character.isWhitespace(next.charAt(0)) || julia && next.matches("end\\b.*"));
            inside = prevIn && (nextIn || !here.isEmpty());
        }
        if (!inside) {
            return new int[]{-1, 0};
        }
        int k = l0;
        while (k > 0 && !top(text(s, lines.get(k)), julia)) {
            k--;
        }
        // decorators and comments just above it go with it (never a line of a Feynman block)
        while (k > 0) {
            final String up = text(s, lines.get(k - 1));
            if (up.contains(FeynCode.MARK) || up.contains(FeynCode.MARK_END) || up.startsWith("#!")) {
                break;
            }
            if (up.startsWith("@") || up.startsWith("#")) {
                k--;
                continue;
            }
            break;
        }
        // brackets open at the caret, from that statement on: a continuation line, no statement there
        final int depth = brackets(s, lines.get(k)[0], caret, julia);
        return new int[]{lines.get(k)[0], depth == 0 ? 1 : 0};
    }

    private static boolean top(String line, boolean julia) {
        if (line.isBlank() || Character.isWhitespace(line.charAt(0)) || line.startsWith("#") || line.startsWith(")")
            || line.startsWith("]") || line.startsWith("}")) {
            return false;
        }
        return !(julia && line.matches("end\\b.*"));
    }

    private static boolean opens(String line) {
        return line.strip().matches("(?s)(function|macro|module|struct|mutable struct|if|for|while|let|begin|quote|try|do)\\b.*")
            || line.strip().endsWith(" do") || line.contains(" do ");
    }

    private static int brackets(String s, int from, int to, boolean julia) {
        int depth = 0;
        int i = from;
        while (i < to && i < s.length()) {
            final char c = s.charAt(i);
            if (c == '#') {
                if (julia && i + 1 < s.length() && s.charAt(i + 1) == '=') {
                    final int e = s.indexOf("=#", i + 2);
                    i = e < 0 ? s.length() : e + 2;
                } else {
                    i = lineEnd(s, i);
                }
                continue;
            }
            if (c == '"' || c == '\'' && !julia) {
                final boolean triple = s.startsWith(String.valueOf(c).repeat(3), i);
                if (triple) {
                    final int e = s.indexOf(String.valueOf(c).repeat(3), i + 3);
                    i = e < 0 ? s.length() : e + 3;
                } else {
                    i = skipQuoted(s, i, c);
                }
                continue;
            }
            if ("([{".indexOf(c) >= 0) {
                depth++;
            } else if (")]}".indexOf(c) >= 0) {
                depth = Math.max(0, depth - 1);
            }
            i++;
        }
        return depth;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The head of the program: what the block needs included
    // ------------------------------------------------------------------------------------------------------------------

    private static final String PY_IMPORT = "from sphere_feynman import feyn_diagram, feyn_save, feyn_save_all";
    private static final String JL_INCLUDE = "include(joinpath(get(ENV, \"SPHERE_BRIDGE_LIB\", @__DIR__), \"SphereFeynman.jl\"))";

    /** The lines of the head the block needs and the program has not. */
    private static List<String> heads(FeynCode.Language lang, String s, List<FeynDiagram> ds) {
        final List<String> out = new ArrayList<>();
        switch (lang) {
            case CPP -> {
                if (!s.contains("sphere_feynman.hpp")) {
                    out.add("#include \"sphere_feynman.hpp\"");
                }
            }
            case ROOT -> {
                for (String l : FeynCode.program(FeynCode.Language.ROOT, ds, FeynCode.Options.of("x")).split("\n")) {
                    if (l.startsWith("#include") && !s.contains(l.substring(8).strip())) {
                        out.add(l.strip());
                    }
                }
            }
            case PYTHON -> {
                if (!Pattern.compile("(?m)^\\s*(from\\s+sphere_feynman\\s+import|import\\s+sphere_feynman)").matcher(s).find()) {
                    out.add(PY_IMPORT);
                }
            }
            case JULIA -> {
                if (!s.contains("SphereFeynman.jl") && !s.contains("SphereFeynman")) {
                    out.add(JL_INCLUDE);
                }
            }
        }
        return out;
    }

    /** Where the head's lines go: after the last include (import, using) before the block, else after the opening comments. */
    private static int headPlace(FeynCode.Language lang, String s, int limit) {
        final List<int[]> lines = lines(s);
        int after = -1;
        for (int k = 0; k < lines.size() && lines.get(k)[0] < limit; k++) {
            final String l = text(s, lines.get(k));
            final boolean head = switch (lang) {
                case CPP, ROOT -> l.startsWith("#include") || l.startsWith("#import");
                case PYTHON -> l.startsWith("import ") || l.startsWith("from ") && l.contains(" import");
                case JULIA -> l.startsWith("using ") || l.startsWith("import ") || l.startsWith("include(");
            };
            if (head) {
                int end = k;
                if (lang == FeynCode.Language.PYTHON && l.contains("(") && !l.contains(")")) {
                    while (end + 1 < lines.size() && !text(s, lines.get(end)).contains(")")) {
                        end++;
                    }
                }
                after = end;
                k = end;
            }
        }
        if (after >= 0) {
            return after + 1 < lines.size() ? lines.get(after + 1)[0] : s.length();
        }
        // no include yet: after the opening comments (a shebang, a licence, a docstring), never inside a block
        int k = 0;
        boolean inComment = false;
        while (k < lines.size()) {
            final String l = text(s, lines.get(k)).strip();
            if (l.contains(FeynCode.MARK)) {
                break;
            }
            if (inComment) {
                inComment = !l.contains(lang == FeynCode.Language.JULIA ? "=#" : "*/");
                k++;
                continue;
            }
            if (l.isEmpty() || l.startsWith("//") || l.startsWith("#!") || l.startsWith("#pragma")
                || (lang == FeynCode.Language.PYTHON || lang == FeynCode.Language.JULIA) && l.startsWith("#") && !l.startsWith("#=")
                || l.startsWith("from __future__")) {
                k++;
                continue;
            }
            if (l.startsWith("/*") && lang != FeynCode.Language.PYTHON && lang != FeynCode.Language.JULIA
                || lang == FeynCode.Language.JULIA && l.startsWith("#=")) {
                inComment = !l.contains(lang == FeynCode.Language.JULIA ? "=#" : "*/") || l.endsWith(lang == FeynCode.Language.JULIA ? "#=" : "/*");
                k++;
                continue;
            }
            if (lang == FeynCode.Language.PYTHON && (l.startsWith("\"\"\"") || l.startsWith("'''") || l.matches("[rRuU]?(\"\"\"|''').*"))) {
                final String q = l.contains("\"\"\"") ? "\"\"\"" : "'''";
                final int first = l.indexOf(q);
                if (l.indexOf(q, first + 3) < 0) {               // a docstring on several lines
                    k++;
                    while (k < lines.size() && !text(s, lines.get(k)).contains(q)) {
                        k++;
                    }
                }
                k++;
                continue;
            }
            break;
        }
        return k < lines.size() ? lines.get(k)[0] : s.length();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Lines
    // ------------------------------------------------------------------------------------------------------------------

    private static List<int[]> lines(String s) {
        final List<int[]> out = new ArrayList<>();
        int at = 0;
        while (true) {
            final int e = lineEnd(s, at);
            out.add(new int[]{at, e});
            if (e >= s.length()) {
                break;
            }
            at = e + 1;
        }
        return out;
    }

    private static String text(String s, int[] line) {
        return s.substring(line[0], line[1]);
    }

    /** The nearest line above (-1) or below (1) that holds code (not blank, not a comment); null: none. */
    private static String near(String s, List<int[]> lines, int from, int step) {
        for (int k = from + step; k >= 0 && k < lines.size(); k += step) {
            final String l = text(s, lines.get(k));
            if (!l.isBlank() && !l.strip().startsWith("#")) {
                return l;
            }
        }
        return null;
    }

    private static int lineStart(String s, int at) {
        final int k = s.lastIndexOf('\n', Math.max(0, at - 1));
        return at == 0 ? 0 : k < 0 ? 0 : k + 1;
    }

    private static int lineEnd(String s, int at) {
        final int k = s.indexOf('\n', at);
        return k < 0 ? s.length() : k;
    }

    private static boolean lineBlankBefore(String s, int at) {
        if (at <= 0) {
            return true;
        }
        final int ps = lineStart(s, at - 1);
        return s.substring(ps, at - 1).isBlank();
    }

    private static int leading(String line) {
        int k = 0;
        while (k < line.length() && (line.charAt(k) == ' ' || line.charAt(k) == '\t')) {
            k++;
        }
        return k;
    }

    private static String indentOf(String line) {
        return line.substring(0, leading(line));
    }

    /**
     * The indentation at the caret: its line's; an empty line's own (the editor's), else the line above's, a step more
     * after a line opening a block.
     */
    private static String indentAt(String s, int caret) {
        final String line = s.substring(lineStart(s, caret), lineEnd(s, caret));
        if (!line.isBlank()) {
            return indentOf(line);
        }
        if (!line.isEmpty()) {
            return line;
        }
        int at = lineStart(s, caret);
        while (at > 0) {
            final int ps = lineStart(s, at - 1);
            final String l = s.substring(ps, at - 1);
            if (!l.isBlank()) {
                return indentOf(l) + (opensBlock(l) ? "    " : "");
            }
            at = ps;
        }
        return "";
    }

    /** A line after which the next is a step further in: "{", ":", a Julia block's first line. */
    private static boolean opensBlock(String line) {
        final String t = line.replaceAll("//.*$", "").replaceAll("#.*$", "").strip();
        return t.endsWith("{") || t.endsWith(":") || opens(t);
    }

    /** The first words of the line at an offset, to say where the block went ("int main(int argc, char **argv)"). */
    private static String firstWords(String s, int at) {
        int k = at;
        String l = "";
        while (k < s.length()) {
            l = s.substring(k, lineEnd(s, k)).strip();
            if (!l.isEmpty() && !l.startsWith("//") && !l.startsWith("/*") && !l.startsWith("*") && !l.startsWith("#") && !l.startsWith("@")) {
                break;
            }
            k = lineEnd(s, k) + 1;
        }
        l = l.replaceAll("\\s*\\{\\s*$", "").replaceAll(":\\s*$", "");
        return l.length() > 60 ? l.substring(0, 57) + "..." : l;
    }
}
