package com.sphere.core.sheaf;

import com.sphere.utils.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Expressions over arrays, written as physicists write them: {@code sum(jet.pt[abs(jet.eta) < 2.5], axis=1)}. The words of
 * Python's array world mean what they mean there; {@code &&}, {@code ||} and {@code !} of C++ do too. Several statements are
 * separated by semicolons or lines, {@code name = value} keeps a value, {@code f(x, y=1) = ...} makes a function.
 */
final class Lang {

    // ------------------------------------------------------------------------------------------------------------------
    // What an expression is made of
    // ------------------------------------------------------------------------------------------------------------------

    sealed interface Node {
    }

    record Value(Object of) implements Node {
    }

    record Word(String name) implements Node {
    }

    record Part(Node of, String name) implements Node {
    }

    record Call(Node function, List<Node> args, Map<String, Node> named, String source) implements Node {
    }

    record Brackets(Node of, List<Node> items, String source) implements Node {
    }

    /** The elements of a list as arguments one by one, or with {@code named} the fields of a record by their names. */
    private record Spread(Node of, boolean named) implements Node {
    }

    record Range(Node start, Node stop, Node step) implements Node {
    }

    record Apply(Op op, List<Node> args, String source) implements Node {
    }

    /** Comparisons one after another: a < b < c. */
    record Chain(List<Op> ops, List<Node> args, String source) implements Node {
    }

    record Choice(Node when, Node then, Node other) implements Node {
    }

    record ListOf(List<Node> of, boolean tuple) implements Node {
    }

    private record RecordOf(List<Node> keys, List<Node> values) implements Node {
    }

    /** Values with names that are known between these brackets only, then what is made of them: (r = pt / 2; r * r + 1). */
    private record Scope(List<Node> of) implements Node {
    }

    private record Lambda(List<String> params, List<Node> defaults, Node body) implements Node {
    }

    /** [body for name in over if when] */
    private record Each(Node body, List<String> names, Node over, Node when) implements Node {
    }

    private record Set(List<String> names, Node value) implements Node {
    }

    private record Many(List<Node> of) implements Node {
    }

    /** A function written in the language, or one of the catalog under its name. */
    interface Function {
        Object call(List<Object> args, Map<String, Object> named);

        /** How many arguments it says it has; -1 when it does not say. */
        default int takes() {
            return -1;
        }
    }

    private record Written(Lambda of, Lang in) implements Function {
        @Override
        public Object call(List<Object> args, Map<String, Object> named) {
            return in.bind(of.params, of.defaults, args, named, "the function").evaluate(of.body);
        }

        @Override
        public int takes() {
            return of.params.size();
        }

        @Override
        public String toString() {
            return "lambda " + String.join(", ", of.params) + ": ...";
        }
    }

    /** A statement as it is written, the names it makes, the words that may be names it uses, and what it does. */
    record Statement(String source, List<String> makes, java.util.Set<String> uses, Node node) {
        /** Whether all it does is to give a name to what is in files. */
        boolean opens() {
            return node instanceof Set s && s.names.size() == 1 && s.value instanceof Call c && c.function instanceof Word w && Catalog.reads(w.name);
        }
    }

    /** What a text of definitions holds. */
    sealed interface Definition {
        record Value(String name, Node body) implements Definition {
        }

        record Function(String name, List<String> params, List<Node> defaults, Node body) implements Definition {
            Object call(Lang in, List<Object> args, Map<String, Object> named) {
                return in.bind(params, defaults, args, named, name).evaluate(body);
            }
        }

        record Operation(Op op, String left, String right, Node body) implements Definition {
        }

        record Reduction(String reducer, Node body) implements Definition {
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    private enum Kind { NUMBER, STRING, WORD, SIGN, LINE, END }

    private record Token(Kind kind, String text, Object value, int from, int to) {
    }

    private static final String[] SIGNS = {"**=", "...", "**", "//", "<<", ">>", "<=", ">=", "==", "!=", "&&", "||", "->", "+", "-", "*",
        "/", "%", "@", "&", "|", "^", "~", "!", "<", ">", "=", "(", ")", "[", "]", "{", "}", ",", ":", ".", ";", "?"};

    private static List<Token> tokens(String s) {
        final List<Token> out = new ArrayList<>();
        int i = 0;
        int depth = 0;
        while (i < s.length()) {
            final char c = s.charAt(i);
            if (c == '\n' || c == '\r') {
                if (depth == 0) {
                    out.add(new Token(Kind.LINE, "end of line", null, i, i + 1));
                }
                i++;
                continue;
            }
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '#') {
                while (i < s.length() && s.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            final int from = i;
            if (Character.isDigit(c) || c == '.' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1))) {
                i = number(s, i, out);
                continue;
            }
            if (c == '"' || c == '\'' || (c == 'b' || c == 'r') && i + 1 < s.length() && (s.charAt(i + 1) == '"' || s.charAt(i + 1) == '\'')) {
                i = string(s, i, out);
                continue;
            }
            if (Character.isLetter(c) || c == '_' || c == '$') {
                while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_' || s.charAt(i) == '$')) {
                    i++;
                }
                out.add(new Token(Kind.WORD, s.substring(from, i), null, from, i));
                continue;
            }
            String sign = null;
            for (String k : SIGNS) {
                if (s.startsWith(k, i)) {
                    sign = k;
                    break;
                }
            }
            if (sign == null) {
                throw new IllegalArgumentException("'" + c + "' has no meaning at place " + i + " of: " + s.strip());
            }
            depth += "([{".contains(sign) ? 1 : ")]}".contains(sign) ? -1 : 0;
            i += sign.length();
            out.add(new Token(Kind.SIGN, sign, null, from, i));
        }
        out.add(new Token(Kind.END, "the end", null, s.length(), s.length()));
        return out;
    }

    private static int number(String s, int at, List<Token> out) {
        int i = at;
        if (s.startsWith("0x", i) || s.startsWith("0X", i) || s.startsWith("0b", i) || s.startsWith("0o", i)) {
            final int base = s.charAt(i + 1) == 'b' ? 2 : s.charAt(i + 1) == 'o' ? 8 : 16;
            i += 2;
            while (i < s.length() && (Character.digit(s.charAt(i), base) >= 0 || s.charAt(i) == '_')) {
                i++;
            }
            out.add(new Token(Kind.NUMBER, s.substring(at, i), Long.parseUnsignedLong(s.substring(at + 2, i).replace("_", ""), base), at, i));
            return i;
        }
        boolean real = false;
        while (i < s.length()) {
            final char c = s.charAt(i);
            if (Character.isDigit(c) || c == '_' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1))) {
                i++;
            } else if (c == '.' && !real && !(i + 1 < s.length() && s.charAt(i + 1) == '.')) {
                real = true;
                i++;
            } else if ((c == 'e' || c == 'E') && i + 1 < s.length() && (Character.isDigit(s.charAt(i + 1))
                || "+-".indexOf(s.charAt(i + 1)) >= 0 && i + 2 < s.length() && Character.isDigit(s.charAt(i + 2)))) {
                real = true;
                i += 2;
                while (i < s.length() && Character.isDigit(s.charAt(i))) {
                    i++;
                }
                break;
            } else {
                break;
            }
        }
        final String t = s.substring(at, i).replace("_", "");
        Object v;
        if (real) {
            v = Double.valueOf(t);
        } else {
            final java.math.BigInteger b = new java.math.BigInteger(t);
            v = b.bitLength() < 64 ? (Object) b.longValue() : b;
        }
        if (i < s.length() && (s.charAt(i) == 'j' || s.charAt(i) == 'J')) {
            v = new Complex(0, Double.parseDouble(t));
            i++;
        }
        out.add(new Token(Kind.NUMBER, s.substring(at, i), v, at, i));
        return i;
    }

    private static int string(String s, int at, List<Token> out) {
        int i = at;
        final boolean bytes = s.charAt(i) == 'b';
        final boolean raw = s.charAt(i) == 'r';
        if (bytes || raw) {
            i++;
        }
        final char q = s.charAt(i++);
        final StringBuilder sb = new StringBuilder();
        while (true) {
            if (i >= s.length()) {
                throw new IllegalArgumentException("a string is not closed: " + s.substring(at));
            }
            final char c = s.charAt(i++);
            if (c == q) {
                break;
            }
            if (c != '\\' || raw) {
                sb.append(c);
                continue;
            }
            if (i >= s.length()) {
                continue;
            }
            final char e = s.charAt(i++);
            switch (e) {
                case 'n' -> sb.append('\n');
                case 't' -> sb.append('\t');
                case 'r' -> sb.append('\r');
                case '0' -> sb.append('\0');
                case 'x' -> {
                    sb.append((char) Integer.parseInt(s.substring(i, i + 2), 16));
                    i += 2;
                }
                case 'u' -> {
                    sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    i += 4;
                }
                case '\\', '\'', '"' -> sb.append(e);
                default -> sb.append('\\').append(e);
            }
        }
        out.add(new Token(Kind.STRING, s.substring(at, i), bytes ? sb.toString().getBytes(StandardCharsets.ISO_8859_1) : sb.toString(), at, i));
        return i;
    }

    private static final class Parser {
        private final String s;
        private final List<Token> t;
        private int at;

        Parser(String s) {
            this.s = s;
            this.t = tokens(s);
        }

        private Token now() {
            return t.get(at);
        }

        private boolean is(String sign) {
            final Token k = now();
            return (k.kind == Kind.SIGN || k.kind == Kind.WORD) && k.text.equals(sign);
        }

        private boolean next(String sign) {
            if (is(sign)) {
                at++;
                return true;
            }
            return false;
        }

        IllegalArgumentException wrong(String expected) {
            final Token k = now();
            return new IllegalArgumentException(expected + " expected, not " + (k.kind == Kind.END || k.kind == Kind.LINE ? k.text : "'"
                + k.text + "'") + ", at place " + k.from + " of: " + s.strip());
        }

        private void need(String sign) {
            if (!next(sign)) {
                throw wrong("'" + sign + "'");
            }
        }

        private String word() {
            if (now().kind != Kind.WORD) {
                throw wrong("a name");
            }
            return t.get(at++).text;
        }

        private String since(int from) {
            return s.substring(t.get(from).from, t.get(Math.max(from, at - 1)).to);
        }

        private boolean ends() {
            final Token k = now();
            return k.kind == Kind.END || k.kind == Kind.LINE || is(";");
        }

        /** The statements one by one. */
        List<Statement> statements() {
            final List<Statement> all = new ArrayList<>();
            while (now().kind != Kind.END) {
                if (now().kind == Kind.LINE || is(";")) {
                    at++;
                    continue;
                }
                final int from = at;
                final Node n = statement();
                if (!ends()) {
                    throw wrong("an operator or the end");
                }
                final java.util.Set<String> words = new java.util.LinkedHashSet<>();
                for (int i = from; i < at; i++) {
                    if (t.get(i).kind == Kind.WORD && (i == from || !t.get(i - 1).text.equals("."))) {
                        words.add(t.get(i).text);
                    }
                }
                all.add(new Statement(since(from), n instanceof Set s ? s.names : List.of(), words, n));
            }
            return all;
        }

        Node program() {
            final List<Node> all = new ArrayList<>();
            while (now().kind != Kind.END) {
                if (now().kind == Kind.LINE || is(";")) {
                    at++;
                    continue;
                }
                all.add(statement());
                if (!ends()) {
                    throw wrong("an operator or the end");
                }
            }
            return all.size() == 1 ? all.get(0) : new Many(all);
        }

        private Node statement() {
            final int from = at;
            // name = ..., a, b = ..., f(x) = ...
            if (now().kind == Kind.WORD) {
                final List<String> names = new ArrayList<>();
                names.add(word());
                while (is(",") && t.get(at + 1).kind == Kind.WORD) {
                    at++;
                    names.add(word());
                }
                if (next("=")) {
                    return new Set(names, expression());
                }
                if (names.size() == 1 && is("(")) {
                    final int close = closing(at);
                    if (close > 0 && t.get(close + 1).kind == Kind.SIGN && t.get(close + 1).text.equals("=")) {
                        at++;
                        final Lambda l = parameters(")");
                        need("=");
                        return new Set(names, new Lambda(l.params, l.defaults, expression()));
                    }
                }
                at = from;
            }
            final Node n = expression();
            if (is(",")) {
                final List<Node> all = new ArrayList<>(List.of(n));
                while (next(",") && !ends()) {
                    all.add(expression());
                }
                return new ListOf(all, true);
            }
            return n;
        }

        /** Whether a value gets a name here: a = ..., a, b = ..., f(x) = ... */
        private boolean names() {
            int i = at;
            while (t.get(i).kind == Kind.WORD && sign(i + 1, ",")) {
                i += 2;
            }
            if (t.get(i).kind != Kind.WORD) {
                return false;
            }
            if (i == at && sign(i + 1, "(")) {
                i = closing(i + 1);
            }
            return i >= 0 && sign(i + 1, "=");
        }

        private boolean sign(int i, String text) {
            return t.get(i).kind == Kind.SIGN && t.get(i).text.equals(text);
        }

        /** Where the bracket at a place closes; -1 when it does not. */
        private int closing(int open) {
            int depth = 0;
            for (int i = open; i < t.size(); i++) {
                if (t.get(i).kind == Kind.SIGN) {
                    depth += "([{".contains(t.get(i).text) ? 1 : ")]}".contains(t.get(i).text) ? -1 : 0;
                    if (depth == 0) {
                        return i;
                    }
                }
            }
            return -1;
        }

        private Lambda parameters(String end) {
            final List<String> names = new ArrayList<>();
            final List<Node> defaults = new ArrayList<>();
            while (!next(end)) {
                names.add(word());
                defaults.add(next("=") ? choice() : null);
                if (!is(end)) {
                    need(",");
                }
            }
            return new Lambda(names, defaults, null);
        }

        List<Definition> definitions() {
            final List<Definition> out = new ArrayList<>();
            while (now().kind != Kind.END) {
                if (now().kind == Kind.LINE || is(";")) {
                    at++;
                    continue;
                }
                out.add(definition());
                if (!ends()) {
                    throw wrong("an operator or the end of the formula");
                }
            }
            return out;
        }

        private Definition definition() {
            if (now().kind == Kind.SIGN) {
                final Op op = Op.symbol(now().text.equals("!") ? "~" : now().text, 1);
                final Op minus = is("-") ? Op.NEGATIVE : is("+") ? Op.POSITIVE : is("~") || is("!") ? Op.INVERT : op;
                if (minus == null) {
                    throw wrong("a name");
                }
                at++;
                final String a = word();
                need("=");
                return new Definition.Operation(minus, a, null, expression());
            }
            final String name = word();
            if (next("=")) {
                return new Definition.Value(name, expression());
            }
            if (next(":")) {
                return new Definition.Reduction(name, expression());
            }
            if (next("(")) {
                final Lambda l = parameters(")");
                need("=");
                return new Definition.Function(name, l.params, l.defaults, expression());
            }
            final Op op = now().kind == Kind.SIGN ? Op.symbol(now().text, 2) : null;
            if (op == null) {
                throw wrong("'=', '(' or an operator");
            }
            at++;
            final String right = word();
            need("=");
            return new Definition.Operation(op, name, right, expression());
        }

        Node expression() {
            if (now().kind == Kind.WORD && is("lambda")) {
                at++;
                final List<String> names = new ArrayList<>();
                final List<Node> defaults = new ArrayList<>();
                while (!next(":")) {
                    names.add(word());
                    defaults.add(next("=") ? choice() : null);
                    if (!is(":")) {
                        need(",");
                    }
                }
                return new Lambda(names, defaults, expression());
            }
            return choice();
        }

        private Node choice() {
            final Node n = or();
            if (next("if")) {
                final Node when = or();
                need("else");
                return new Choice(when, n, expression());
            }
            if (next("?")) {
                final Node then = expression();
                need(":");
                return new Choice(n, then, expression());
            }
            return n;
        }

        private Node or() {
            final int from = at;
            Node n = and();
            while (next("or") || next("||")) {
                n = new Apply(Op.LOGICAL_OR, List.of(n, and()), since(from));
            }
            return n;
        }

        private Node and() {
            final int from = at;
            Node n = not();
            while (next("and") || next("&&")) {
                n = new Apply(Op.LOGICAL_AND, List.of(n, not()), since(from));
            }
            return n;
        }

        private Node not() {
            final int from = at;
            if (next("not")) {
                return new Apply(Op.LOGICAL_NOT, List.of(not()), since(from));
            }
            return compare();
        }

        private static final List<String> COMPARE = List.of("==", "!=", "<", "<=", ">", ">=");

        private Node compare() {
            final int from = at;
            final Node first = binary(0);
            if (now().kind != Kind.SIGN || !COMPARE.contains(now().text)) {
                return first;
            }
            final List<Op> ops = new ArrayList<>();
            final List<Node> args = new ArrayList<>(List.of(first));
            while (now().kind == Kind.SIGN && COMPARE.contains(now().text)) {
                ops.add(Op.symbol(t.get(at++).text, 2));
                args.add(binary(0));
            }
            return ops.size() == 1 ? new Apply(ops.get(0), args, since(from)) : new Chain(ops, args, since(from));
        }

        private static final List<List<String>> LEVELS = List.of(List.of("|"), List.of("^"), List.of("&"), List.of("<<", ">>"),
            List.of("+", "-"), List.of("*", "/", "//", "%", "@"));

        private Node binary(int level) {
            if (level == LEVELS.size()) {
                return unary();
            }
            final int from = at;
            Node n = binary(level + 1);
            while (now().kind == Kind.SIGN && LEVELS.get(level).contains(now().text)) {
                final String sign = t.get(at++).text;
                final Node m = binary(level + 1);
                n = sign.equals("@") ? new Call(new Word("matmul"), List.of(n, m), Map.of(), since(from))
                    : new Apply(Op.symbol(sign, 2), List.of(n, m), since(from));
            }
            return n;
        }

        private Node unary() {
            final int from = at;
            if (next("-")) {
                final Node n = unary();
                if (n instanceof Value v && v.of instanceof Long l) {
                    return new Value(-l);
                }
                if (n instanceof Value v && v.of instanceof Double d) {
                    return new Value(-d);
                }
                return new Apply(Op.NEGATIVE, List.of(n), since(from));
            }
            if (next("+")) {
                return new Apply(Op.POSITIVE, List.of(unary()), since(from));
            }
            if (next("~")) {
                return new Apply(Op.INVERT, List.of(unary()), since(from));
            }
            if (next("!")) {
                return new Apply(Op.LOGICAL_NOT, List.of(unary()), since(from));
            }
            final Node n = postfix();
            if (next("**")) {
                return new Apply(Op.POWER, List.of(n, unary()), since(from));
            }
            return n;
        }

        private Node postfix() {
            final int from = at;
            Node n = atom();
            while (true) {
                if (next(".")) {
                    n = new Part(n, now().kind == Kind.NUMBER ? t.get(at++).text : word());
                } else if (next("(")) {
                    n = call(n, from);
                } else if (is("[")) {
                    at++;
                    final List<Node> items = new ArrayList<>();
                    while (!next("]")) {
                        items.add(item());
                        if (!is("]")) {
                            need(",");
                        }
                    }
                    n = new Brackets(n, items, since(from));
                } else {
                    return n;
                }
            }
        }

        private Node call(Node f, int from) {
            final List<Node> args = new ArrayList<>();
            final Map<String, Node> named = new LinkedHashMap<>();
            while (!next(")")) {
                if (now().kind == Kind.WORD && t.get(at + 1).kind == Kind.SIGN && t.get(at + 1).text.equals("=")) {
                    final String name = word();
                    at++;
                    named.put(name, expression());
                } else if (is("*") || is("**")) {
                    final boolean fields = is("**");
                    at++;
                    args.add(new Spread(expression(), fields));
                } else {
                    final Node a = expression();
                    args.add(next("for") ? each(a, null) : a);
                }
                if (!is(")")) {
                    need(",");
                }
            }
            return new Call(f, args, named, since(from));
        }

        private Node item() {
            Node start = null;
            if (!is(":")) {
                start = expression();
                if (!is(":")) {
                    return start;
                }
            }
            need(":");
            Node stop = null;
            Node step = null;
            if (!is(":") && !is("]") && !is(",")) {
                stop = expression();
            }
            if (next(":") && !is("]") && !is(",")) {
                step = expression();
            }
            return new Range(start, stop, step);
        }

        private Node each(Node body, String end) {
            final List<String> names = new ArrayList<>(List.of(word()));
            while (next(",")) {
                names.add(word());
            }
            need("in");
            final Node over = or();
            final Node when = next("if") ? or() : null;
            if (end != null) {
                need(end);
            }
            return new Each(body, names, over, when);
        }

        private Node atom() {
            final Token k = now();
            switch (k.kind) {
                case NUMBER -> {
                    at++;
                    return new Value(k.value);
                }
                case STRING -> {
                    at++;
                    Object v = k.value;
                    while (now().kind == Kind.STRING && v instanceof String a && now().value instanceof String b) {
                        v = a + b;
                        at++;
                    }
                    return new Value(v);
                }
                case WORD -> {
                    at++;
                    return switch (k.text) {
                        case "None", "null" -> new Value(null);
                        case "True", "true" -> new Value(true);
                        case "False", "false" -> new Value(false);
                        default -> new Word(k.text);
                    };
                }
                default -> {
                    if (next("...")) {
                        return new Value(Sheaf.REST);
                    }
                    if (next("(")) {
                        return parenthesis();
                    }
                    if (next("[")) {
                        if (next("]")) {
                            return new ListOf(List.of(), false);
                        }
                        final Node first = expression();
                        if (next("for")) {
                            return each(first, "]");
                        }
                        final List<Node> all = new ArrayList<>(List.of(first));
                        while (!next("]")) {
                            need(",");
                            if (!is("]")) {
                                all.add(expression());
                            }
                        }
                        return new ListOf(all, false);
                    }
                    if (next("{")) {
                        final List<Node> keys = new ArrayList<>();
                        final List<Node> values = new ArrayList<>();
                        while (!next("}")) {
                            // a name stands for itself as in {pt: x}
                            keys.add(now().kind == Kind.WORD && t.get(at + 1).text.equals(":") ? new Value(word()) : expression());
                            need(":");
                            values.add(expression());
                            if (!is("}")) {
                                need(",");
                            }
                        }
                        return new RecordOf(keys, values);
                    }
                    throw wrong("a value");
                }
            }
        }

        private Node parenthesis() {
            if (next(")")) {
                return new ListOf(List.of(), true);
            }
            if (names()) {
                final List<Node> all = new ArrayList<>();
                while (true) {
                    all.add(names() ? statement() : expression());
                    if (is(")") && all.get(all.size() - 1) instanceof Set) {
                        throw wrong("; and what is made of the names");
                    }
                    if (next(")")) {
                        return new Scope(all);
                    }
                    need(";");
                }
            }
            final Node first = expression();
            if (next(")")) {
                return first;
            }
            if (next("for")) {
                return each(first, ")");
            }
            final List<Node> all = new ArrayList<>(List.of(first));
            while (!next(")")) {
                need(",");
                if (!is(")")) {
                    all.add(expression());
                }
            }
            return new ListOf(all, true);
        }
    }

    static List<Definition> definitions(String text) {
        return new Parser(text).definitions();
    }

    static Node parse(String text) {
        return new Parser(text).program();
    }

    static List<Statement> statements(String text) {
        return new Parser(text).statements();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Computing
    // ------------------------------------------------------------------------------------------------------------------

    /** An error in what was asked, with the part of the expression it comes from. */
    static final class Wrong extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        Wrong(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final Map<String, Object> names;
    private final Lang outer;
    /** The records whose fields are known by their names alone. */
    private final Sheaf self;

    Lang(Map<String, Object> names) {
        this(names, null, null);
    }

    private Lang(Map<String, Object> names, Lang outer, Sheaf self) {
        this.names = names;
        this.outer = outer;
        this.self = self;
    }

    /** Where the fields of records are known by their names, and the records as self. */
    static Lang inside(Sheaf self) {
        final Map<String, Object> m = new LinkedHashMap<>();
        m.put("self", self);
        return new Lang(m, null, self);
    }

    void set(String name, Object value) {
        names.put(name, value);
    }

    /** Runs statements and gives the value of the last one. */
    Object run(String text) {
        return evaluate(parse(text));
    }

    private Lang bind(List<String> params, List<Node> defaults, List<Object> args, Map<String, Object> named, String what) {
        if (args.size() > params.size()) {
            throw new IllegalArgumentException(what + " takes " + params.size() + " arguments, not " + args.size());
        }
        final Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < params.size(); i++) {
            final String p = params.get(i);
            if (i < args.size()) {
                m.put(p, args.get(i));
            } else if (named.containsKey(p)) {
                m.put(p, named.get(p));
            } else if (defaults.get(i) != null) {
                m.put(p, evaluate(defaults.get(i)));
            } else {
                throw new IllegalArgumentException(what + " needs " + p);
            }
        }
        for (String n : named.keySet()) {
            if (!params.contains(n)) {
                throw new IllegalArgumentException(what + " has no argument " + n);
            }
        }
        return new Lang(m, this, null);
    }

    private static final Object NONE = new Object();

    private Object find(String name) {
        for (Lang l = this; l != null; l = l.outer) {
            if (l.names.containsKey(name)) {
                return l.names.get(name);
            }
            if (l.self != null) {
                final Layout f = Slicer.find(l.self.layout(), name);
                if (f != null) {
                    return l.self.part(f);
                }
                final Behaviors.Method m = Behaviors.method(l.self, name);
                if (m != null) {
                    final Sheaf s = l.self;
                    return (Function) (args, named) -> m.call(s, args, named);
                }
            }
        }
        return NONE;
    }

    private Object word(String name) {
        final Object v = find(name);
        if (v != NONE) {
            return v;
        }
        switch (name) {
            case "pi" -> {
                return Math.PI;
            }
            case "nan" -> {
                return Double.NaN;
            }
            case "inf" -> {
                return Double.POSITIVE_INFINITY;
            }
            case "newaxis" -> {
                return null;
            }
            default -> {
                final Function f = function(name);
                if (f != null) {
                    return f;
                }
                if (Behaviors.has(name)) {
                    // the name of a kind makes records of it
                    return (Function) (args, named) -> {
                        final Object fields = args.isEmpty() ? named : args.get(0);
                        return Catalog.call("with_name", List.of(fields instanceof Sheaf ? fields : Catalog.call("zip", fields), name), Map.of());
                    };
                }
                if (name.equals("e")) {
                    return Math.E;
                }
                final DType t = DType.find(name);
                if (t != null) {
                    return name;
                }
                throw new IllegalArgumentException("nothing is named '" + name + "'" + Catalog.near(name));
            }
        }
    }

    /** A function of the catalog or an operation on numbers. */
    private static Function function(String name) {
        if (Catalog.has(name)) {
            return (args, named) -> Catalog.call(name, args, named);
        }
        final Op op = Op.find(name);
        return op == null ? null : (args, named) -> {
            if (!named.isEmpty()) {
                throw new IllegalArgumentException(name + " has no argument " + named.keySet().iterator().next());
            }
            return apply(op, args);
        };
    }

    Object evaluate(Node n) {
        return switch (n) {
            case Value v -> v.of;
            case Word w -> word(w.name);
            case Part p -> part(p);
            case Call c -> at(c.source, () -> call(c));
            case Brackets b -> {
                final Object x = evaluate(b.of);
                final List<Object> items = new ArrayList<>();
                for (Node i : b.items) {
                    items.add(i instanceof Range r ? Sheaf.range(end(r.start), end(r.stop), end(r.step)) : evaluate(i));
                }
                yield at(b.source, () -> brackets(x, items));
            }
            case Range _ -> throw new IllegalArgumentException("a range stands between brackets only");
            case Spread _ -> throw new IllegalArgumentException("* stands before an argument only");
            case Apply a -> {
                final List<Object> args = new ArrayList<>();
                for (Node k : a.args) {
                    args.add(evaluate(k));
                }
                yield at(a.source, () -> {
                    try {
                        return apply(a.op, args);
                    } catch (IllegalArgumentException e) {
                        throw BITS.contains(a.op) && e.getMessage() != null && e.getMessage().contains("integers and booleans")
                            ? new IllegalArgumentException(e.getMessage() + ": " + sign(a.op) + " is done before comparisons, so write (a > 1) " + sign(a.op) + " (b < 2)", e) : e;
                    }
                });
            }
            case Chain c -> {
                final List<Object> args = c.args.stream().map(this::evaluate).toList();
                yield at(c.source, () -> {
                    Object all = apply(c.ops.get(0), Arrays.asList(args.get(0), args.get(1)));
                    for (int i = 1; i < c.ops.size(); i++) {
                        all = apply(Op.LOGICAL_AND, Arrays.asList(all, apply(c.ops.get(i), Arrays.asList(args.get(i), args.get(i + 1)))));
                    }
                    return all;
                });
            }
            case Choice c -> {
                final Object when = evaluate(c.when);
                if (when instanceof Sheaf s && !s.isSingle()) {
                    yield Catalog.call("where", Arrays.asList(when, evaluate(c.then), evaluate(c.other)), Map.of());
                }
                yield truth(when) ? evaluate(c.then) : evaluate(c.other);
            }
            case ListOf l -> {
                final List<Object> all = new ArrayList<>();
                for (Node k : l.of) {
                    all.add(evaluate(k));
                }
                yield l.tuple ? new Layout.Tuple(all) : all;
            }
            case RecordOf r -> {
                final JsonObject m = new JsonObject();
                for (int i = 0; i < r.keys.size(); i++) {
                    m.put(String.valueOf(evaluate(r.keys.get(i))), evaluate(r.values.get(i)));
                }
                yield m;
            }
            case Lambda l -> new Written(l, this);
            case Scope s -> {
                final Lang in = new Lang(new HashMap<>(), this, null);
                Object last = null;
                for (Node k : s.of) {
                    last = in.evaluate(k);
                }
                yield last;
            }
            case Each e -> each(e);
            case Set s -> {
                final Object v = evaluate(s.value);
                if (s.names.size() == 1) {
                    names.put(s.names.get(0), v);
                } else {
                    final List<?> parts = v instanceof List<?> l ? l : v instanceof Sheaf x ? rows(x) : List.of(v);
                    if (parts.size() != s.names.size()) {
                        throw new IllegalArgumentException(parts.size() + " values for " + s.names.size() + " names");
                    }
                    for (int i = 0; i < parts.size(); i++) {
                        names.put(s.names.get(i), parts.get(i));
                    }
                }
                yield v;
            }
            case Many m -> {
                Object last = null;
                for (Node k : m.of) {
                    last = evaluate(k);
                }
                yield last;
            }
        };
    }

    private static final java.util.Set<Op> BITS = java.util.Set.of(Op.BITWISE_AND, Op.BITWISE_OR, Op.BITWISE_XOR);

    private static String sign(Op op) {
        return op == Op.BITWISE_AND ? "&" : op == Op.BITWISE_OR ? "|" : "^";
    }

    private interface Work {
        Object run();
    }

    private static Object at(String source, Work w) {
        try {
            return w.run();
        } catch (Wrong e) {
            throw e;
        } catch (IllegalArgumentException | IllegalStateException | IndexOutOfBoundsException | ArithmeticException e) {
            throw new Wrong(e.getMessage() + "\n  in " + (source.length() > 160 ? source.substring(0, 157) + "..." : source), e);
        }
    }

    private Object each(Each e) {
        final Object over = evaluate(e.over);
        final List<Object> out = new ArrayList<>();
        for (Object v : over instanceof Sheaf s ? rows(s) : over instanceof Iterable<?> l ? l : List.of(over)) {
            final Map<String, Object> m = new LinkedHashMap<>();
            if (e.names.size() == 1) {
                m.put(e.names.get(0), v);
            } else {
                final List<?> parts = v instanceof List<?> l ? l : v instanceof Sheaf s ? rows(s) : List.of(v);
                for (int i = 0; i < e.names.size(); i++) {
                    m.put(e.names.get(i), parts.get(i));
                }
            }
            final Lang in = new Lang(m, this, null);
            if (e.when == null || truth(in.evaluate(e.when))) {
                out.add(in.evaluate(e.body));
            }
        }
        return out;
    }

    private static List<Object> rows(Sheaf s) {
        if (s.isSingle() && s.layout().now() instanceof Layout.Fields r) {
            final List<Object> out = new ArrayList<>();
            for (Layout c : r.contents) {
                out.add(plain(Sheaf.single(c)));
            }
            return out;
        }
        final List<Object> out = new ArrayList<>();
        for (int i = 0; i < s.length(); i++) {
            out.add(plain(s.row(i)));
        }
        return out;
    }

    private Long end(Node n) {
        final Object v = n == null ? null : evaluate(n);
        return switch (v) {
            case null -> null;
            case Long l -> l;
            case Sheaf s when s.isSingle() && s.value() instanceof Number k && !(k instanceof Double) -> k.longValue();
            default -> throw new IllegalArgumentException("the ends of a range are integers, not " + text(v));
        };
    }

    private static boolean truth(Object v) {
        return switch (v) {
            case null -> false;
            case Boolean b -> b;
            case Number n -> n.doubleValue() != 0;
            case String s -> !s.isEmpty();
            case List<?> l -> !l.isEmpty();
            case Map<?, ?> m -> !m.isEmpty();
            case Sheaf s when s.isSingle() -> truth(s.value());
            case Sheaf _ -> throw new IllegalArgumentException("an array is neither true nor false: ask any(...) or all(...) of it");
            default -> true;
        };
    }

    private Object part(Part p) {
        if (p.of instanceof Word w && find(w.name) == NONE) {
            // a family of functions: str.upper
            final Function f = function(w.name + "." + p.name);
            if (f != null) {
                return f;
            }
        }
        final Object x = evaluate(p.of);
        if (x instanceof Map<?, ?> m) {
            if (!m.containsKey(p.name)) {
                throw new IllegalArgumentException("no '" + p.name + "' among " + m.keySet());
            }
            return m.get(p.name);
        }
        if (!(x instanceof Sheaf) && !(x instanceof List<?>)) {
            throw new IllegalArgumentException("no '" + p.name + "' in " + text(x));
        }
        final Sheaf s = Sheaf.of(x);
        final Layout f = Slicer.find(s.layout(), p.name);
        if (f != null) {
            return plain(s.part(f));
        }
        switch (p.name) {
            case "type" -> {
                return s.shaped();
            }
            case "fields" -> {
                return s.fields();
            }
            case "ndim" -> {
                return (long) s.type().most();
            }
            case "nbytes" -> {
                return s.bytes();
            }
            case "attrs" -> {
                return s.notes();
            }
            case "mask" -> {
                return new Masked(s);
            }
            case "str" -> {
                return new Texts(s);
            }
            default -> {
                final Function called = method(s, p.name);
                if (called == null) {
                    throw new IllegalArgumentException("no field '" + p.name + "' in " + s.type().text() + Behaviors.hint(s.type(), p.name));
                }
                return called;
            }
        }
    }

    /** What can be called on a value: something its records know, or any function, whose first argument the value is; null for no name of one. */
    private Function method(Sheaf s, String name) {
        final Behaviors.Method m = Behaviors.method(s, name);
        if (m != null) {
            return (args, named) -> plain(m.call(s, args, named));
        }
        final Function f = function(name);
        return f == null ? null : (args, named) -> {
            final List<Object> all = new ArrayList<>(args);
            all.add(0, s);
            return f.call(all, named);
        };
    }

    /** x.mask, whose brackets hide elements instead of leaving them out. */
    private record Masked(Sheaf of) {
    }

    /** x.str, whose names are those of the operations on text. */
    private record Texts(Sheaf of) {
    }

    private Object call(Call c) {
        final List<Object> args = new ArrayList<>();
        final Map<String, Object> named = new LinkedHashMap<>();
        for (Node a : c.args) {
            if (a instanceof Spread s) {
                final Object v = evaluate(s.of);
                if (s.named && v instanceof Map<?, ?> m) {
                    m.forEach((k, x) -> named.put(k.toString(), x));
                } else if (!s.named && v instanceof Iterable<?> l) {
                    l.forEach(args::add);
                } else {
                    throw new IllegalArgumentException((s.named ? "** needs a record, not " : "* needs a list, not ") + text(v));
                }
            } else {
                args.add(evaluate(a));
            }
        }
        c.named.forEach((k, v) -> named.put(k, evaluate(v)));
        if (c.function instanceof Part p && !(p.of instanceof Word w && find(w.name) == NONE && function(w.name + "." + p.name) != null)) {
            final Object x = evaluate(p.of);
            if (x instanceof Texts t) {
                args.add(0, t.of);
                return Catalog.call("str." + p.name, args, named);
            }
            if (x instanceof Map<?, ?> m && m.get(p.name) instanceof Function f) {
                return f.call(args, named);
            }
            final Function f = method(Sheaf.of(x), p.name);
            if (f == null) {
                throw new IllegalArgumentException("no function '" + p.name + "'" + Catalog.near(p.name));
            }
            return f.call(args, named);
        }
        final Object f = evaluate(c.function);
        if (!(f instanceof Function k)) {
            throw new IllegalArgumentException(text(f) + " is not a function");
        }
        return k.call(args, named);
    }

    private static Object brackets(Object x, List<Object> given) {
        if (x instanceof Masked m) {
            return Catalog.call("mask", List.of(m.of, given.get(0)), Map.of());
        }
        // items in a tuple are items one by one
        final List<Object> items = given.size() == 1 && given.get(0) instanceof Layout.Tuple t ? new ArrayList<>(t) : given;
        if (items.isEmpty()) {
            return x;
        }
        if (items.size() == 1 && x instanceof Map<?, ?> m) {
            if (!m.containsKey(items.get(0))) {
                throw new IllegalArgumentException("no '" + items.get(0) + "' among " + m.keySet());
            }
            return m.get(items.get(0));
        }
        if (items.size() == 1 && items.get(0) instanceof Long i && x instanceof List<?> l) {
            final int p = (int) (i < 0 ? i + l.size() : i);
            if (p < 0 || p >= l.size()) {
                throw new IndexOutOfBoundsException("element " + i + " of a list of " + l.size());
            }
            return l.get(p);
        }
        return plain(Sheaf.of(x).slice(items.toArray()));
    }

    /** One element that is a plain value as Java holds it; a record or an array as it is. */
    static Object plain(Object v) {
        if (v instanceof Sheaf s && s.isSingle()) {
            final Layout x = s.layout().now();
            if (x instanceof Layout.Text || x instanceof Layout.Options || x instanceof Layout.Coded) {
                final Object one = x.get(0);
                return one instanceof Map<?, ?> || one instanceof List<?> ? v : one;
            }
        }
        return v;
    }

    private static boolean isPlain(Object v) {
        return v instanceof Number || v instanceof Boolean || v instanceof Complex || v instanceof Moment;
    }

    /** An operation: on Java's numbers it gives one of them, on anything else an array. */
    static Object apply(Op op, List<Object> args) {
        if (args.size() != op.arity) {
            throw new IllegalArgumentException(op.name + " is of " + op.arity + (op.arity == 1 ? " value" : " values") + ", not " + args.size());
        }
        boolean numbers = true;
        boolean strings = false;
        for (Object a : args) {
            numbers &= isPlain(a);
            strings |= a instanceof String;
        }
        if (numbers) {
            final Column[] c = new Column[args.size()];
            for (int i = 0; i < c.length; i++) {
                c[i] = Column.literal(args.get(i));
            }
            return Calc.apply(op, c).get(0);
        }
        if (strings && args.size() == 2) {
            if (args.get(0) instanceof String a && args.get(1) instanceof String b) {
                return switch (op.name) {
                    case "add" -> a + b;
                    case "equal" -> a.equals(b);
                    case "not_equal" -> !a.equals(b);
                    default -> Sheaf.each(op, Sheaf.of(a), Sheaf.of(b)).value();
                };
            }
            if (op == Op.MULTIPLY && args.get(0) instanceof String a && args.get(1) instanceof Long n) {
                return a.repeat((int) Math.max(0, n));
            }
        }
        final Sheaf[] x = new Sheaf[args.size()];
        for (int i = 0; i < x.length; i++) {
            x[i] = Sheaf.of(args.get(i));
        }
        return Sheaf.each(op, x);
    }

    /** A value written in a few words. */
    static String text(Object v) {
        return switch (v) {
            case null -> "None";
            case String s -> Json.text(s);
            case Sheaf s -> s.toString();
            case Written w -> "lambda " + String.join(", ", w.of.params) + ": ...";
            case Function _ -> "a function";
            case Double d -> Numerals.text(d);
            case Float f -> Numerals.text(f);
            case byte[] b -> b.length <= 32 ? "bytes " + java.util.HexFormat.of().formatHex(b)
                : b.length + " bytes " + java.util.HexFormat.of().formatHex(b, 0, 24) + "...";
            case Layout.Tuple t -> {
                final List<String> all = new ArrayList<>();
                t.forEach(x -> all.add(text(x)));
                yield "(" + String.join(", ", all) + (all.size() == 1 ? ",)" : ")");
            }
            case List<?> l -> {
                final List<String> all = new ArrayList<>();
                l.forEach(x -> all.add(text(x)));
                yield "[" + String.join(", ", all) + "]";
            }
            case Map<?, ?> m -> {
                final List<String> all = new ArrayList<>();
                m.forEach((k, x) -> all.add(k + ": " + text(x)));
                yield "{" + String.join(", ", all) + "}";
            }
            default -> v.toString();
        };
    }
}
