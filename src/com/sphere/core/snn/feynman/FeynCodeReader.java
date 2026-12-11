package com.sphere.core.snn.feynman;

import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Style;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The diagrams of a block of a program read back -- as {@link FeynCode} writes them, and as a hand changes them: C++
 * (the aggregates of sphere_feynman.hpp), Python (sphere_feynman.py's feyn_diagram calls, the vertices in a dict) and
 * Julia (SphereFeynman.jl's feyn_diagram calls, tuples). Each language's strings are read as that language reads them
 * (raw strings, escapes, literals side by side), its comments skipped. What a program does not hold -- the process, the
 * notes, the particle of each line, a label side the studio chose by itself -- is kept from the diagrams the studio held,
 * matched line by line; a line whose label names a particle of the Standard Model carries that particle.
 */
public final class FeynCodeReader {

    private FeynCodeReader() {
    }

    /** Why a block could not be read, and on which line of the text read. */
    public static final class ReadException extends Exception {
        private static final long serialVersionUID = 1L;
        /** The line of the text read, from 1. */
        public final int line;

        public ReadException(String message, int line) {
            super(message);
            this.line = line;
        }
    }

    /**
     * The diagrams of a block (its text, its markers with it or not) read back; 'name' is the block's (its variable in
     * Python and Julia), 'before' the diagrams the studio held, whose own knowledge is kept (empty: none).
     */
    public static List<FeynDiagram> read(FeynCode.Language lang, String text, String name, List<FeynDiagram> before)
        throws ReadException {
        return locate(lang, text, name, before).diagrams();
    }

    /** Where a diagram (id null), a vertex or a line is written in the text read: from 'start' to 'end', offsets. */
    public record Place(int diagram, String id, int start, int end) {
        public boolean holds(int offset) {
            return offset >= start && offset <= end;
        }
    }

    /** The diagrams read, and where each of them, of their vertices and of their lines is written. */
    public record Located(List<FeynDiagram> diagrams, List<Place> places) {
        /** The innermost place holding an offset of the text (null: none). */
        public Place at(int offset) {
            Place best = null;
            for (Place q : places) {
                if (q.holds(offset) && (best == null || q.end() - q.start() < best.end() - best.start())) {
                    best = q;
                }
            }
            return best;
        }

        /** The place of a vertex or a line of a diagram (id null: the diagram's own), or null. */
        public Place of(int diagram, String id) {
            for (Place q : places) {
                if (q.diagram() == diagram && Objects.equals(q.id(), id)) {
                    return q;
                }
            }
            return null;
        }
    }

    /** {@link #read}, and where each diagram, vertex and line was found in the text. */
    public static Located locate(FeynCode.Language lang, String text, String name, List<FeynDiagram> before)
        throws ReadException {
        if (lang == FeynCode.Language.ROOT) {
            throw new ReadException("ROOT draws these diagrams with its own primitives: they are changed in the studio, and the"
                + " macro follows", 1);
        }
        final List<Tok> toks = new Lexer(text, lang).run();
        final Parser p = new Parser(text, toks, lang != FeynCode.Language.JULIA);
        p.p = start(toks, lang, name, text);
        final Object top = p.value();
        if (!(top instanceof Group g)) {
            throw new ReadException("the diagrams should be a list of them", line(text, at(top)));
        }
        final List<FeynDiagram> out = new ArrayList<>();
        final List<Place> places = new ArrayList<>();
        int k = 0;
        for (Object item : g.items()) {
            final FeynDiagram old = before != null && k < before.size() ? before.get(k) : null;
            final Map<Line, int[]> lineAt = new IdentityHashMap<>();
            final FeynDiagram d = merge(diagram(item, k + 1, text, p, places, lineAt), old);
            for (Line l : d.lines) {                 // the lines are named once merged: their places then
                final int[] se = lineAt.get(l);
                if (se != null) {
                    places.add(new Place(k, l.id, se[0], se[1]));
                }
            }
            out.add(d);
            k++;
        }
        if (out.isEmpty()) {
            throw new ReadException("no diagram: the list is empty", line(text, g.at()));
        }
        return new Located(out, places);
    }

    /** Where the data begins: after 'return' in C++, after 'name =' in Python and Julia. */
    private static int start(List<Tok> toks, FeynCode.Language lang, String name, String text) throws ReadException {
        if (lang == FeynCode.Language.CPP) {
            // the block's function, when the text is a whole program ('name() {' -- not a call of it): its return
            int from = 0;
            for (int i = 0; name != null && i + 3 < toks.size(); i++) {
                if (toks.get(i).type() == T.ID && name.equals(toks.get(i).text()) && toks.get(i + 1).type() == T.SYM
                    && "(".equals(toks.get(i + 1).text())
                    && ")".equals(toks.get(i + 2).text()) && "{".equals(toks.get(i + 3).text())) {
                    from = i + 4;
                    break;
                }
            }
            for (int i = from; i < toks.size(); i++) {
                if (toks.get(i).type() == T.ID && "return".equals(toks.get(i).text())) {
                    return i + 1;
                }
            }
            throw new ReadException("no 'return {...};' giving the diagrams", 1);
        }
        int first = -1;
        for (int i = 0; i + 1 < toks.size(); i++) {
            if (toks.get(i).type() == T.ID && toks.get(i + 1).type() == T.SYM && "=".equals(toks.get(i + 1).text())) {
                if (toks.get(i).text().equals(name)) {
                    return i + 2;
                }
                if (first < 0) {
                    first = i + 2;
                }
            }
        }
        if (first >= 0) {
            return first;
        }
        throw new ReadException("no '" + (name == null ? "diagrams" : name) + " = [...]' giving the diagrams", line(text, 0));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The values read
    // ------------------------------------------------------------------------------------------------------------------

    private record Str(String s, int at) {
    }

    private record Num(double v, int at) {
    }

    private record Id(String name, int at) {
    }

    private record Group(List<Object> items, char open, int at) {
    }

    private record Call(String name, List<Object> args, int at) {
    }

    private record Pair(Object key, Object value, int at) {
    }

    private static int at(Object o) {
        return switch (o) {
            case Str s -> s.at();
            case Num n -> n.at();
            case Id i -> i.at();
            case Group g -> g.at();
            case Call c -> c.at();
            case Pair p -> p.at();
            default -> 0;
        };
    }

    private static int line(String text, int offset) {
        int n = 1;
        for (int i = 0; i < Math.min(offset, text.length()); i++) {
            if (text.charAt(i) == '\n') {
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The words of the code
    // ------------------------------------------------------------------------------------------------------------------

    private enum T { STR, NUM, ID, SYM, EOF }

    private record Tok(T type, String text, double num, int at) {
    }

    private static final class Lexer {
        private final String s;
        private final FeynCode.Language lang;
        private int i;
        private final List<Tok> out = new ArrayList<>();

        Lexer(String s, FeynCode.Language lang) {
            this.s = s == null ? "" : s;
            this.lang = lang;
        }

        private ReadException fail(String why, int at) {
            return new ReadException(why, line(s, at));
        }

        List<Tok> run() throws ReadException {
            while (true) {
                skip();
                if (i >= s.length()) {
                    out.add(new Tok(T.EOF, "", 0, s.length()));
                    return out;
                }
                final int at = i;
                final String str = string();
                if (str != null) {
                    out.add(new Tok(T.STR, str, 0, at));
                    continue;
                }
                final char c = s.charAt(i);
                if (Character.isDigit(c) || c == '.' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1))) {
                    out.add(number());
                    continue;
                }
                if (Character.isLetter(c) || c == '_') {
                    int j = i + 1;
                    while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_' || s.charAt(j) == '!')) {
                        j++;
                    }
                    out.add(new Tok(T.ID, s.substring(i, j), 0, at));
                    i = j;
                    continue;
                }
                for (String two : new String[]{"::", "=>", "==", "->"}) {
                    if (s.startsWith(two, i)) {
                        out.add(new Tok(T.SYM, two, 0, at));
                        i += 2;
                        break;
                    }
                }
                if (i == at) {
                    out.add(new Tok(T.SYM, String.valueOf(c), 0, at));
                    i++;
                }
            }
        }

        /** Spaces and comments: // and /* *&#47; in C++, # in Python, # and #= =# in Julia. */
        private void skip() throws ReadException {
            while (i < s.length()) {
                final char c = s.charAt(i);
                if (Character.isWhitespace(c)) {
                    i++;
                } else if (lang == FeynCode.Language.CPP && s.startsWith("//", i)) {
                    toLineEnd();
                } else if (lang == FeynCode.Language.CPP && s.startsWith("/*", i)) {
                    final int end = s.indexOf("*/", i + 2);
                    if (end < 0) {
                        throw fail("a /* comment is never closed", i);
                    }
                    i = end + 2;
                } else if (lang == FeynCode.Language.JULIA && s.startsWith("#=", i)) {
                    int depth = 0;
                    final int from = i;
                    while (i < s.length()) {
                        if (s.startsWith("#=", i)) {
                            depth++;
                            i += 2;
                        } else if (s.startsWith("=#", i)) {
                            depth--;
                            i += 2;
                            if (depth == 0) {
                                break;
                            }
                        } else {
                            i++;
                        }
                    }
                    if (depth != 0) {
                        throw fail("a #= comment is never closed", from);
                    }
                } else if (lang != FeynCode.Language.CPP && c == '#') {
                    toLineEnd();
                } else {
                    return;
                }
            }
        }

        private void toLineEnd() {
            while (i < s.length() && s.charAt(i) != '\n') {
                i++;
            }
        }

        /** A string literal starting here, read as the language reads it (null: none starts here). */
        private String string() throws ReadException {
            final int at = i;
            int j = i;
            while (j < s.length() && Character.isLetterOrDigit(s.charAt(j)) && j - i < 4) {
                j++;
            }
            final String prefix = s.substring(i, j);
            if (j >= s.length()) {
                return null;
            }
            final char q = s.charAt(j);
            switch (lang) {
                case CPP -> {
                    if (q != '"' || !prefix.matches("|u8|u|U|L|R|u8R|uR|UR|LR")) {
                        return null;
                    }
                    i = j + 1;
                    return prefix.endsWith("R") ? cppRaw(at) : escaped('"', at, false);
                }
                case PYTHON -> {
                    if (q != '"' && q != '\'' || !prefix.toLowerCase(Locale.ROOT).matches("|r|u|b|f|br|rb|fr|rf")) {
                        return null;
                    }
                    final boolean raw = prefix.toLowerCase(Locale.ROOT).contains("r");
                    if (s.startsWith(String.valueOf(q).repeat(3), j)) {
                        i = j + 3;
                        return pythonLong(q, at, raw);
                    }
                    i = j + 1;
                    return raw ? pythonRaw(q, at) : escaped(q, at, true);
                }
                default -> {
                    if (q != '"' || !prefix.isEmpty() && !prefix.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                        return null;
                    }
                    if (prefix.isEmpty() && s.startsWith("\"\"\"", j)) {
                        i = j + 3;
                        final int end = s.indexOf("\"\"\"", i);
                        if (end < 0) {
                            throw fail("a \"\"\" string is never closed", at);
                        }
                        final String body = s.substring(i, end);
                        i = end + 3;
                        return body;
                    }
                    i = j + 1;
                    return prefix.isEmpty() ? escaped('"', at, false) : juliaRaw(at);       // raw"..", L".." (LaTeXStrings)
                }
            }
        }

        /** R"delim( ... )delim" */
        private String cppRaw(int at) throws ReadException {
            final int open = s.indexOf('(', i);
            if (open < 0) {
                throw fail("a raw string R\"( is not opened", at);
            }
            final String delim = s.substring(i, open);
            final String close = ")" + delim + "\"";
            final int end = s.indexOf(close, open + 1);
            if (end < 0) {
                throw fail("a raw string R\"" + delim + "( is never closed", at);
            }
            final String body = s.substring(open + 1, end);
            i = end + close.length();
            return body;
        }

        /** A string with escapes, up to its quote: found first (a backslash keeps the quote after it), then decoded. */
        private String escaped(char q, int at, boolean python) throws ReadException {
            final int from = i;
            while (true) {
                // a "..." of Julia may go over lines, as Julia reads it; not one of C++ or Python
                if (i >= s.length() || s.charAt(i) == '\n' && lang != FeynCode.Language.JULIA) {
                    throw fail("a string is never closed", at);
                }
                final char c = s.charAt(i);
                if (c == '\\') {
                    i += 2;
                    continue;
                }
                if (c == q) {
                    final String raw = s.substring(from, i);
                    i++;
                    return decode(raw, at);
                }
                i++;
            }
        }

        /**
         * The escapes of a string read as its language reads them: C's in C++ and Julia (and \$ in Julia, \e escape), and
         * in Python those it knows, the backslash of one it does not know kept ("\m" is \m).
         */
        private String decode(String raw, int at) throws ReadException {
            final boolean python = lang == FeynCode.Language.PYTHON;
            final StringBuilder b = new StringBuilder();
            int k = 0;
            while (k < raw.length()) {
                final char c = raw.charAt(k++);
                if (c != '\\' || k >= raw.length()) {
                    b.append(c);
                    continue;
                }
                final char e = raw.charAt(k++);
                switch (e) {
                    case 'n' -> b.append('\n');
                    case 't' -> b.append('\t');
                    case 'r' -> b.append('\r');
                    case 'a' -> b.append('\u0007');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'v' -> b.append('\u000B');
                    case '\\', '"', '\'' -> b.append(e);
                    case '\n' -> {
                        // a line continued
                    }
                    case 'e' -> b.append(lang == FeynCode.Language.JULIA ? "\u001B" : "\\e");
                    case '$' -> b.append(lang == FeynCode.Language.JULIA ? "$" : "\\$");
                    case '?' -> b.append(lang == FeynCode.Language.CPP ? "?" : "\\?");
                    case 'x', 'u', 'U' -> {
                        final int max = e == 'x' ? (python ? 2 : 8) : e == 'u' ? 4 : 8;
                        int v = 0;
                        int n = 0;
                        while (n < max && k < raw.length() && Character.digit(raw.charAt(k), 16) >= 0) {
                            v = v * 16 + Character.digit(raw.charAt(k++), 16);
                            n++;
                        }
                        if (n == 0 || python && n < (e == 'x' ? 2 : max)) {
                            throw fail("a \\" + e + " escape without its digits", at);
                        }
                        b.appendCodePoint(v);
                    }
                    default -> {
                        if (e >= '0' && e <= '7') {
                            int v = e - '0';
                            int n = 1;
                            while (n < 3 && k < raw.length() && raw.charAt(k) >= '0' && raw.charAt(k) <= '7') {
                                v = v * 8 + (raw.charAt(k++) - '0');
                                n++;
                            }
                            b.append((char) v);
                        } else {
                            b.append('\\').append(e);         // an escape the language does not know: as it was
                        }
                    }
                }
            }
            return b.toString();
        }

        /** r"..." in Python: the backslash stays, and keeps the quote after it from ending the string. */
        private String pythonRaw(char q, int at) throws ReadException {
            final StringBuilder b = new StringBuilder();
            while (true) {
                if (i >= s.length() || s.charAt(i) == '\n') {
                    throw fail("a string is never closed", at);
                }
                final char c = s.charAt(i++);
                if (c == q) {
                    return b.toString();
                }
                b.append(c);
                if (c == '\\' && i < s.length()) {
                    b.append(s.charAt(i++));
                }
            }
        }

        /** '''...''' and """...""": up to the three quotes that close it (a backslash keeps the quote after it). */
        private String pythonLong(char q, int at, boolean raw) throws ReadException {
            final String close = String.valueOf(q).repeat(3);
            final int from = i;
            while (i < s.length() && !s.startsWith(close, i)) {
                i += s.charAt(i) == '\\' ? 2 : 1;
            }
            if (i >= s.length()) {
                throw fail("a " + close + " string is never closed", at);
            }
            final String body = s.substring(from, i);
            i += 3;
            return raw ? body : decode(body, at);
        }

        /** raw"..." in Julia: the backslashes stay, but those before a quote are halved (an odd one escapes the quote). */
        private String juliaRaw(int at) throws ReadException {
            final StringBuilder b = new StringBuilder();
            while (true) {
                if (i >= s.length()) {
                    throw fail("a string is never closed", at);
                }
                final char c = s.charAt(i);
                if (c == '\\') {
                    int n = 0;
                    while (i < s.length() && s.charAt(i) == '\\') {
                        n++;
                        i++;
                    }
                    if (i < s.length() && s.charAt(i) == '"') {
                        b.append("\\".repeat(n / 2));
                        if (n % 2 == 1) {
                            b.append('"');
                            i++;
                        }
                    } else {
                        b.append("\\".repeat(n));
                    }
                    continue;
                }
                i++;
                if (c == '"') {
                    return b.toString();
                }
                b.append(c);
            }
        }

        private Tok number() throws ReadException {
            final int at = i;
            if (s.startsWith("0x", i) || s.startsWith("0X", i)) {
                int j = i + 2;
                final StringBuilder d = new StringBuilder();
                while (j < s.length() && (Character.digit(s.charAt(j), 16) >= 0 || s.charAt(j) == '_' || s.charAt(j) == '\'')) {
                    if (s.charAt(j) != '_' && s.charAt(j) != '\'') {
                        d.append(s.charAt(j));
                    }
                    j++;
                }
                while (j < s.length() && "uUlL".indexOf(s.charAt(j)) >= 0) {
                    j++;
                }
                i = j;
                if (d.isEmpty()) {
                    throw fail("0x without its digits", at);
                }
                return new Tok(T.NUM, s.substring(at, j), Long.parseLong(d.toString(), 16), at);
            }
            int j = i;
            final StringBuilder d = new StringBuilder();
            while (j < s.length()) {
                final char c = s.charAt(j);
                if (Character.isDigit(c) || c == '.') {
                    d.append(c);
                } else if (c == '_' || c == '\'') {
                    // a digit separator
                } else if ((c == 'e' || c == 'E' || lang == FeynCode.Language.JULIA && c == 'f')
                    && j + 1 < s.length() && (Character.isDigit(s.charAt(j + 1)) || (s.charAt(j + 1) == '-' || s.charAt(j + 1) == '+')
                    && j + 2 < s.length() && Character.isDigit(s.charAt(j + 2)))) {
                    d.append('e').append(s.charAt(j + 1));
                    j += 2;
                    continue;
                } else {
                    break;
                }
                j++;
            }
            while (j < s.length() && "fFlLuU".indexOf(s.charAt(j)) >= 0) {
                j++;
            }
            i = j;
            try {
                return new Tok(T.NUM, s.substring(at, j), Double.parseDouble(d.toString()), at);
            } catch (NumberFormatException e) {
                throw fail("'" + s.substring(at, j) + "' is no number", at);
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The values: strings, numbers, lists, tuples, dicts, calls
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Parser {
        private final String text;
        private final List<Tok> t;
        private final boolean joinStrings;          // "a" "b" is "ab" in C++ and Python
        /** Where a list, a call or a pair ends (after its closing bracket). */
        final Map<Object, Integer> ends = new IdentityHashMap<>();
        int p;

        Parser(String text, List<Tok> t, boolean joinStrings) {
            this.text = text;
            this.t = t;
            this.joinStrings = joinStrings;
        }

        private ReadException fail(String why, Tok at) {
            return new ReadException(why, line(text, at.at()));
        }

        private boolean sym(String s) {
            final Tok k = t.get(p);
            if (k.type() == T.SYM && k.text().equals(s)) {
                p++;
                return true;
            }
            return false;
        }

        Object value() throws ReadException {
            final Tok k = t.get(p);
            switch (k.type()) {
                case STR -> {
                    p++;
                    final StringBuilder b = new StringBuilder(k.text());
                    while (joinStrings && t.get(p).type() == T.STR) {
                        b.append(t.get(p++).text());
                    }
                    return new Str(b.toString(), k.at());
                }
                case NUM -> {
                    p++;
                    return new Num(k.num(), k.at());
                }
                case SYM -> {
                    if (("-".equals(k.text()) || "+".equals(k.text())) && t.get(p + 1).type() == T.NUM) {
                        p += 2;
                        return new Num("-".equals(k.text()) ? -t.get(p - 1).num() : t.get(p - 1).num(), k.at());
                    }
                    if ("{".equals(k.text()) || "[".equals(k.text()) || "(".equals(k.text())) {
                        p++;
                        return group(k);
                    }
                    throw fail("'" + k.text() + "' where a value was expected", k);
                }
                case ID -> {
                    p++;
                    final StringBuilder name = new StringBuilder(k.text());
                    while (t.get(p).type() == T.SYM && "::".equals(t.get(p).text()) && t.get(p + 1).type() == T.ID) {
                        name.append("::").append(t.get(p + 1).text());
                        p += 2;
                    }
                    if (t.get(p).type() == T.SYM && "<".equals(t.get(p).text())) {          // std::vector<sphere_feynman::Diagram>{...}
                        int depth = 0;
                        do {
                            final Tok x = t.get(p++);
                            if (x.type() == T.EOF) {
                                throw fail("a '<' is never closed", k);
                            }
                            if (x.type() == T.SYM && "<".equals(x.text())) {
                                depth++;
                            } else if (x.type() == T.SYM && ">".equals(x.text())) {
                                depth--;
                            }
                        } while (depth > 0);
                    }
                    if (sym("(")) {
                        final Group args = group(t.get(p - 1));
                        final Call c = new Call(name.toString(), args.items(), k.at());
                        ends.put(c, end(args));
                        return c;
                    }
                    if (t.get(p).type() == T.SYM && "{".equals(t.get(p).text())) {          // sphere_feynman::Vertex{...}
                        p++;
                        return group(t.get(p - 1));
                    }
                    return switch (name.toString()) {
                        case "true", "True" -> new Num(1, k.at());
                        case "false", "False" -> new Num(0, k.at());
                        default -> new Id(name.toString(), k.at());
                    };
                }
                default -> throw fail("the block ends where a value was expected", k);
            }
        }

        /** The items of a list, a tuple or a dict up to the bracket closing it; 'key: value' and 'key => value' make pairs. */
        private Group group(Tok open) throws ReadException {
            final String close = switch (open.text()) {
                case "{" -> "}";
                case "[" -> "]";
                default -> ")";
            };
            final List<Object> items = new ArrayList<>();
            while (true) {
                if (sym(close)) {
                    break;
                }
                final Object v = value();
                if (sym(":") || sym("=>")) {
                    final Object w = value();
                    final Pair pr = new Pair(v, w, at(v));
                    ends.put(pr, end(w));
                    items.add(pr);
                } else {
                    items.add(v);
                }
                if (sym(",")) {
                    continue;
                }
                if (sym(close)) {
                    break;
                }
                final Tok k = t.get(p);
                throw fail(k.type() == T.EOF ? "'" + open.text() + "' is never closed (a '" + close + "' is missing)"
                    : "',' or '" + close + "' expected, not '" + k.text() + "'", k);
            }
            final Group g = new Group(items, open.text().charAt(0), open.at());
            ends.put(g, t.get(p - 1).at() + 1);
            return g;
        }

        /** The end of a value: after its closing bracket, else after its first character at least. */
        int end(Object o) {
            final Integer e = ends.get(o);
            return e != null ? e : at(o) + 1;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The diagrams
    // ------------------------------------------------------------------------------------------------------------------

    /** A diagram: feyn_diagram(title, vertices, lines) in Python and Julia, {title, {vertices}, {lines}} in C++. */
    private static FeynDiagram diagram(Object o, int n, String text, Parser ps, List<Place> places, Map<Line, int[]> lineAt)
        throws ReadException {
        final List<Object> a = switch (o) {
            case Call c -> c.args();
            case Group g -> g.items();
            default -> throw new ReadException("diagram " + n + " should be feyn_diagram(title, vertices, lines)", line(text, at(o)));
        };
        if (a.size() < 3) {
            throw new ReadException("diagram " + n + ": a title, its vertices and its lines are wanted", line(text, at(o)));
        }
        final FeynDiagram d = new FeynDiagram(str(a.get(0), "the title of diagram " + n, text));
        places.add(new Place(n - 1, null, at(o), ps.end(o)));
        final List<Object> vs = items(a.get(1), "the vertices of diagram " + n, text);
        for (Object v : vs) {
            final String id;
            final List<Object> f;
            if (v instanceof Pair pr) {                               // Python: "v1": (x, y, marker, label)
                id = str(pr.key(), "a vertex's name in diagram " + n, text);
                f = new ArrayList<>(items(pr.value(), "vertex " + id + " of diagram " + n, text));
                f.add(0, pr.key());
            } else {                                                  // C++ and Julia: (id, x, y, marker, label)
                f = items(v, "a vertex of diagram " + n, text);
                if (f.isEmpty()) {
                    throw new ReadException("diagram " + n + ": an empty vertex", line(text, at(v)));
                }
                id = str(f.get(0), "a vertex's name in diagram " + n, text);
            }
            final String what = "vertex '" + id + "' of diagram " + n;
            if (f.size() < 3) {
                throw new ReadException(what + ": its x and its y are wanted", line(text, at(v)));
            }
            if (d.vertex(id) != null) {
                throw new ReadException("diagram " + n + ": two vertices are named '" + id + "'", line(text, at(v)));
            }
            final Vertex x = new Vertex(id, num(f.get(1), "the x of " + what, text), num(f.get(2), "the y of " + what, text));
            x.marker = f.size() > 3 ? marker(str(f.get(3), "the marker of " + what, text)) : "none";
            x.label = f.size() > 4 ? FeynMarkup.fromTex(str(f.get(4), "the label of " + what, text)) : "";
            d.vertices.add(x);
            places.add(new Place(n - 1, id, at(v), ps.end(v)));
        }
        int k = 0;
        for (Object l : items(a.get(2), "the lines of diagram " + n, text)) {
            k++;
            final String what = "line " + k + " of diagram " + n;
            final List<Object> f = items(l, what, text);
            if (f.size() < 2) {
                throw new ReadException(what + ": where it starts and where it ends are wanted", line(text, at(l)));
            }
            final String from = str(f.get(0), "the start of " + what, text);
            final String to = str(f.get(1), "the end of " + what, text);
            for (String end : new String[]{from, to}) {
                if (d.vertex(end) == null) {
                    throw new ReadException(what + ": no vertex '" + end + "' in the diagram", line(text, at(l)));
                }
            }
            final Line x = new Line("l" + k, from, to, f.size() > 2 ? Style.of(str(f.get(2), "the style of " + what, text)) : Style.PLAIN);
            x.arrow = f.size() > 3 ? (int) Math.signum(num(f.get(3), "the arrow of " + what, text)) : 0;
            x.bend = f.size() > 4 ? num(f.get(4), "the bend of " + what, text) : 0;
            x.label = f.size() > 5 ? FeynMarkup.fromTex(str(f.get(5), "the label of " + what, text)) : "";
            x.labelSide = f.size() > 6 ? (num(f.get(6), "the label side of " + what, text) < 0 ? -1 : 1) : 1;
            x.momentum = f.size() > 7 ? FeynMarkup.fromTex(str(f.get(7), "the momentum of " + what, text)) : "";
            x.momentumDir = f.size() > 8 ? (num(f.get(8), "the momentum's direction of " + what, text) < 0 ? -1 : 1) : 1;
            x.loopAngle = f.size() > 9 ? num(f.get(9), "the loop angle of " + what, text) : 90;
            x.color = f.size() > 10 ? (int) num(f.get(10), "the color of " + what, text) & 0xFFFFFF : 0;
            d.lines.add(x);
            lineAt.put(x, new int[]{at(l), ps.end(l)});
        }
        return d;
    }

    private static final Set<String> MARKERS = Set.of("none", "dot", "blob", "cross", "empty", "square");

    private static String marker(String m) {
        final String k = m == null ? "none" : m.trim().toLowerCase(Locale.ROOT);
        return MARKERS.contains(k) ? k : "none";
    }

    private static List<Object> items(Object o, String what, String text) throws ReadException {
        return switch (o) {
            case Group g -> g.items();
            case Call c -> c.args();
            default -> throw new ReadException(what + " should be a list", line(text, at(o)));
        };
    }

    private static String str(Object o, String what, String text) throws ReadException {
        if (o instanceof Str s) {
            return s.s();
        }
        throw new ReadException(what + " should be a string", line(text, at(o)));
    }

    private static double num(Object o, String what, String text) throws ReadException {
        if (o instanceof Num n) {
            return n.v();
        }
        throw new ReadException(what + " should be a number", line(text, at(o)));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What the code does not hold, kept from the studio's diagram
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * The same vertices (by their names) joined by the same lines (by their ends, either way), the same particles coming
     * in and going out: one diagram, moved or relabelled inside; not another process of the same shape put in its place
     * (e+ e- > mu+ mu- pasted over e+ e- > e+ e-: both an s-channel, i1 i2 o1 o2 v1 v2).
     */
    private static boolean sameShape(FeynDiagram a, FeynDiagram b) {
        if (a.vertices.size() != b.vertices.size() || a.lines.size() != b.lines.size()) {
            return false;
        }
        for (Vertex v : a.vertices) {
            if (b.vertex(v.id) == null) {
                return false;
            }
        }
        return ends(a).equals(ends(b));
    }

    /** Each line by its two ends; an external one (a free end) with what it is labelled. */
    private static List<String> ends(FeynDiagram d) {
        final Map<String, Integer> degree = new HashMap<>();
        for (Line l : d.lines) {
            degree.merge(String.valueOf(l.from), 1, Integer::sum);
            degree.merge(String.valueOf(l.to), 1, Integer::sum);
        }
        final List<String> out = new ArrayList<>();
        for (Line l : d.lines) {
            final String f = String.valueOf(l.from);
            final String t = String.valueOf(l.to);
            String key = f.compareTo(t) <= 0 ? f + "\u0000" + t : t + "\u0000" + f;
            if (degree.get(f) == 1 || degree.get(t) == 1) {
                // its label, as the code holds it (the particle is not in the code: it is found from the label)
                key += "\u0000" + (l.label == null || l.label.isBlank() ? "" : FeynMarkup.toTex(l.label));
            }
            out.add(key);
        }
        out.sort(null);
        return out;
    }

    private static FeynDiagram merge(FeynDiagram read, FeynDiagram old) {
        final Set<String> taken = new HashSet<>();
        FeynGeometry geo = null;
        if (old != null) {
            final String shown = old.title == null || old.title.isBlank()
                ? (old.process == null || old.process.isBlank() ? "Feynman diagram" : old.process) : old.title;
            // what the code does not hold (its process, its note, what was found of it) is the old diagram's only while
            // the code still holds that diagram: its title, or its shape (moved, relabelled); not another one put there
            if (read.title.equals(shown) || read.title.equals(old.title) || sameShape(read, old)) {
                read.process = old.process == null ? "" : old.process;
                read.note = old.note == null ? "" : old.note;
                read.info.putAll(old.info);
            }
            if (read.title.equals(shown)) {
                read.title = old.title;               // a title the studio made up for the program: still none
            }
            try {
                geo = FeynGeometry.of(old);
            } catch (RuntimeException e) {
                geo = null;
            }
            for (FeynDiagram.Vertex v : read.vertices) {
                final FeynDiagram.Vertex w = old.vertex(v.id);
                if (w != null && sameText(w.label, v.label)) {
                    v.label = w.label;                // the studio's own spelling of the same TeX
                }
            }
        }
        final Set<Line> used = new HashSet<>();
        final List<Line> fresh = new ArrayList<>();
        for (int i = 0; i < read.lines.size(); i++) {
            final Line l = read.lines.get(i);
            Line m = null;
            if (old != null) {
                if (i < old.lines.size() && sameEnds(old.lines.get(i), l)) {
                    m = old.lines.get(i);
                } else {
                    for (Line c : old.lines) {
                        if (!used.contains(c) && sameEnds(c, l)) {
                            m = c;
                            break;
                        }
                    }
                }
            }
            if (m == null || used.contains(m)) {
                l.particle = particleOf(l);
                fresh.add(l);
                continue;
            }
            used.add(m);
            l.id = m.id;
            taken.add(m.id);
            if (sameText(m.label, l.label)) {
                l.label = m.label;                    // "e^-", not "e^{-}": the same TeX, as the studio wrote it
            }
            if (sameText(m.momentum, l.momentum)) {
                l.momentum = m.momentum;
            }
            l.particle = sameText(m.label, l.label) && m.style == l.style ? m.particle : particleOf(l);
            final int was = geo == null ? (m.labelSide < 0 ? -1 : 1) : (geo.sides.getOrDefault(m.id, m.labelSide < 0 ? -1 : 1) < 0 ? -1 : 1);
            if (was == l.labelSide) {
                l.labelSide = m.labelSide;          // the side the studio chose by itself: still its own to choose
            }
        }
        for (Line l : fresh) {                      // the lines the code added: names of their own
            int n = 1;
            while (taken.contains("l" + n) || read.vertex("l" + n) != null) {
                n++;
            }
            l.id = "l" + n;
            taken.add(l.id);
        }
        return read;
    }

    private static boolean sameEnds(Line a, Line b) {
        return a.from.equals(b.from) && a.to.equals(b.to);
    }

    private static boolean sameText(String a, String b) {
        final String x = a == null ? "" : FeynMarkup.toTex(a);
        final String y = b == null ? "" : FeynMarkup.toTex(b);
        return x.equals(y);
    }

    /**
     * The particle of the Standard Model a line's label names ("": none). The line's style first, then any style (a
     * neutrino drawn as a Majorana line); an off-shell star dropped ("Z^*", "\gamma^*"). Along a fermion line the label
     * names what flows with the arrow: "t" on a line whose arrow runs from 'to' back to 'from' carries a t~ from 'from'
     * to 'to', as the generator writes it.
     */
    static String particleOf(Line l) {
        if (l.label == null || FeynMarkup.blank(l.label)) {
            return "";
        }
        final String plain = FeynMarkup.toPlain(l.label).trim();
        final String unstarred = plain.endsWith("*") ? plain.substring(0, plain.length() - 1).trim() : plain;
        FeynSM.Particle p = named(plain, l.style);
        if (p == null) {
            p = named(unstarred, l.style);
        }
        if (p == null) {
            p = named(unstarred, null);
        }
        if (p == null && l.style == FeynDiagram.Style.FERMION) {
            for (FeynSM.Particle q : FeynSM.particles()) {     // "e", "\mu" on a propagator: the lepton, its charge left out
                final String t = FeynMarkup.toPlain(q.tex()).trim();
                if (q.fermion() && !q.isAnti() && (t.endsWith("⁻") || t.endsWith("⁺"))
                    && t.substring(0, t.length() - 1).trim().equals(unstarred)) {
                    p = q;
                    break;
                }
            }
        }
        if (p == null) {
            return "";
        }
        if (l.style == FeynDiagram.Style.FERMION && p.fermion() && !p.selfConjugate() && l.arrow != 0
            && l.arrow != (p.isAnti() ? -1 : 1)) {
            return p.anti();
        }
        return p.name();
    }

    private static FeynSM.Particle named(String plain, FeynDiagram.Style style) {
        if (plain.isEmpty()) {
            return null;
        }
        for (FeynSM.Particle p : FeynSM.particles()) {
            if ((style == null || p.style() == style) && FeynMarkup.toPlain(p.tex()).trim().equals(plain)) {
                return p;
            }
        }
        return null;
    }
}
