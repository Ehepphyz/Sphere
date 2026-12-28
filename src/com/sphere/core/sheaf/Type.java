package com.sphere.core.sheaf;

import com.sphere.utils.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What the elements of an array are, whatever holds them: numbers, text, lists of something, records... Written and read as
 * in {@code var * {pt: float64, charge: int32}}; an array of n of them is {@code n * } the type.
 */
public sealed interface Type {

    /** Of a list with no size of its own. */
    int VAR = -1;

    Meta meta();

    Type with(Meta meta);

    /** Nothing is known: no element was ever seen. */
    record Unknown(Meta meta) implements Type {
        @Override
        public Type with(Meta m) {
            return new Unknown(m);
        }
    }

    record Num(DType of, Meta meta) implements Type {
        @Override
        public Type with(Meta m) {
            return new Num(of, m);
        }
    }

    /** Text, or raw bytes. */
    record Str(boolean raw, Meta meta) implements Type {
        @Override
        public Type with(Meta m) {
            return new Str(raw, m);
        }
    }

    /** Lists, all of one size when it is not {@link #VAR}. */
    record ListOf(int size, Type of, Meta meta) implements Type {
        @Override
        public Type with(Meta m) {
            return new ListOf(size, of, m);
        }
    }

    /** Something that may be missing. */
    record Opt(Type of, Meta meta) implements Type {
        @Override
        public Type with(Meta m) {
            return new Opt(of, m);
        }
    }

    /** Fields by name, or by place when the names are null. */
    record Rec(List<String> names, List<Type> types, Meta meta) implements Type {
        @Override
        public Type with(Meta m) {
            return new Rec(names, types, m);
        }
    }

    /** One of several types. */
    record Uni(List<Type> types, Meta meta) implements Type {
        @Override
        public Type with(Meta m) {
            return new Uni(types, m);
        }
    }

    /** Values of a small set, kept once each. */
    record Cat(Type of, Meta meta) implements Type {
        @Override
        public Type with(Meta m) {
            return new Cat(of, m);
        }
    }

    static Type num(DType t) {
        return new Num(t, Meta.NONE);
    }

    static Type list(Type of) {
        return new ListOf(VAR, of, Meta.NONE);
    }

    static Type option(Type of) {
        return option(of, Meta.NONE);
    }

    static Type option(Type of, Meta meta) {
        return of instanceof Opt o ? new Opt(o.of, Meta.common(o.meta, meta).isEmpty() && !meta.isEmpty() ? meta : o.meta) : new Opt(of, meta);
    }

    /** One of several; what may be missing in one of them may be in the whole, and several in one of them are among all. */
    static Type union(List<Type> of, Meta meta) {
        final List<Type> all = new ArrayList<>();
        boolean missing = false;
        Meta outer = null;
        for (Type t : of) {
            final Meta m = t instanceof Opt o ? o.meta : Meta.NONE;
            outer = outer == null ? m : Meta.common(outer, m);
            missing |= t instanceof Opt;
            final Type k = t instanceof Opt o ? o.of : t;
            if (k instanceof Uni u) {
                all.addAll(u.types);
            } else {
                all.add(k);
            }
        }
        final Type u = all.size() == 1 ? all.get(0) : new Uni(List.copyOf(all), meta);
        return missing ? new Opt(u, outer) : u;
    }

    static Type string() {
        return new Str(false, Meta.NONE);
    }

    static Type record(Map<String, Type> fields) {
        return new Rec(List.copyOf(fields.keySet()), List.copyOf(fields.values()), Meta.NONE);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // How deep it goes
    // ------------------------------------------------------------------------------------------------------------------

    /** The dimensions of an array of this, along its shallowest branch: 1 for numbers. */
    default int least() {
        return switch (this) {
            case ListOf l -> 1 + l.of.least();
            case Opt o -> o.of.least();
            case Cat c -> c.of.least();
            case Rec r -> r.types.stream().mapToInt(Type::least).min().orElse(1);
            case Uni u -> u.types.stream().mapToInt(Type::least).min().orElse(1);
            default -> 1;
        };
    }

    /** Along its deepest branch. */
    default int most() {
        return switch (this) {
            case ListOf l -> 1 + l.of.most();
            case Opt o -> o.of.most();
            case Cat c -> c.of.most();
            case Rec r -> r.types.stream().mapToInt(Type::most).max().orElse(1);
            case Uni u -> u.types.stream().mapToInt(Type::most).max().orElse(1);
            default -> 1;
        };
    }

    /** Whether it is numbers in lists of fixed sizes: what a dense array holds. */
    default boolean isDense() {
        return switch (this) {
            case Num _ -> true;
            case ListOf l -> l.size != VAR && l.of.isDense();
            default -> false;
        };
    }

    /** The names of the fields of the records at the first level that has some. */
    default List<String> fields() {
        return switch (this) {
            case ListOf l -> l.of.fields();
            case Opt o -> o.of.fields();
            case Rec r -> {
                if (r.names != null) {
                    yield r.names;
                }
                final List<String> n = new ArrayList<>();
                for (int i = 0; i < r.types.size(); i++) {
                    n.add(Integer.toString(i));
                }
                yield n;
            }
            case Uni u -> {
                List<String> common = null;
                for (Type t : u.types) {
                    final List<String> f = t.fields();
                    if (common == null) {
                        common = new ArrayList<>(f);
                    } else {
                        common.retainAll(f);
                    }
                }
                yield common == null ? List.of() : common;
            }
            default -> List.of();
        };
    }

    /** The same type without what is said of its parts. */
    default Type plain() {
        return switch (this) {
            case Unknown _ -> new Unknown(Meta.NONE);
            case Num n -> new Num(n.of, Meta.NONE);
            case Str s -> new Str(s.raw, Meta.NONE);
            case ListOf l -> new ListOf(l.size, l.of.plain(), Meta.NONE);
            case Opt o -> new Opt(o.of.plain(), Meta.NONE);
            case Rec r -> new Rec(r.names, r.types.stream().map(Type::plain).toList(), Meta.named(r.meta.record()));
            case Uni u -> new Uni(u.types.stream().map(Type::plain).toList(), Meta.NONE);
            case Cat c -> new Cat(c.of.plain(), Meta.NONE);
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing it
    // ------------------------------------------------------------------------------------------------------------------

    default String text() {
        final StringBuilder sb = new StringBuilder();
        Writer.write(this, sb);
        return sb.toString();
    }

    /** Text of types; an interface has no private static state to keep it in. */
    final class Writer {

        private Writer() {
        }

        static void write(Type t, StringBuilder sb) {
            final Meta m = t.meta();
            switch (t) {
                case Unknown _ -> simple("unknown", m, sb);
                case Num n -> simple(n.of.name(), m, sb);
                case Str s -> simple(s.raw ? "bytes" : "string", m, sb);
                case ListOf l -> {
                    if (!m.isEmpty()) {
                        sb.append('[');
                    }
                    sb.append(l.size == VAR ? "var" : Integer.toString(l.size)).append(" * ");
                    write(l.of, sb);
                    close(m, "]", sb);
                }
                case Opt o -> {
                    if (m.isEmpty() && !(o.of instanceof ListOf)) {
                        sb.append('?');
                        write(o.of, sb);
                    } else {
                        sb.append("option[");
                        write(o.of, sb);
                        parameters(m, sb);
                        sb.append(']');
                    }
                }
                case Rec r -> record(r, sb);
                case Uni u -> {
                    sb.append("union[");
                    for (int i = 0; i < u.types.size(); i++) {
                        sb.append(i == 0 ? "" : ", ");
                        write(u.types.get(i), sb);
                    }
                    parameters(m, !u.types.isEmpty(), sb);
                    sb.append(']');
                }
                case Cat c -> {
                    sb.append("categorical[type=");
                    write(c.of, sb);
                    parameters(m, sb);
                    sb.append(']');
                }
            }
        }

        private static void simple(String name, Meta m, StringBuilder sb) {
            sb.append(name);
            if (!m.isEmpty()) {
                sb.append("[parameters=").append(m).append(']');
            }
        }

        private static void parameters(Meta m, StringBuilder sb) {
            parameters(m, true, sb);
        }

        private static void parameters(Meta m, boolean after, StringBuilder sb) {
            if (!m.isEmpty()) {
                sb.append(after ? ", parameters=" : "parameters=").append(m);
            }
        }

        private static void close(Meta m, String end, StringBuilder sb) {
            if (!m.isEmpty()) {
                parameters(m, sb);
                sb.append(end);
            }
        }

        private static void record(Rec r, StringBuilder sb) {
            final String name = r.meta.record();
            final Meta rest = r.meta.with(Meta.RECORD, null);
            // a name and nothing else is a record of no fields; a tuple of none says that it is one
            final boolean word = name != null && isWord(name) && !RESERVED.contains(name) && !(r.names == null && r.types.isEmpty());
            if (word) {
                sb.append(name).append('[');
                members(r, sb);
                parameters(rest, !r.types.isEmpty(), sb);
                sb.append(']');
                return;
            }
            final Meta m = name == null ? rest : r.meta;
            if (!m.isEmpty()) {
                sb.append(r.names == null ? "tuple[" : "struct[");
            }
            sb.append(r.names == null ? '(' : '{');
            members(r, sb);
            sb.append(r.names == null ? ')' : '}');
            close(m, "]", sb);
        }

        private static void members(Rec r, StringBuilder sb) {
            for (int i = 0; i < r.types.size(); i++) {
                sb.append(i == 0 ? "" : ", ");
                if (r.names != null) {
                    sb.append(quoted(r.names.get(i))).append(": ");
                }
                write(r.types.get(i), sb);
            }
        }

        static String quoted(String name) {
            return isWord(name) ? name : Json.text(name);
        }
    }

    List<String> RESERVED = List.of("var", "option", "union", "struct", "tuple", "string", "bytes", "char", "byte", "unknown",
        "categorical", "parameters", "type");

    static boolean isWord(String s) {
        if (s.isEmpty() || !(Character.isLetter(s.charAt(0)) || s.charAt(0) == '_')) {
            return false;
        }
        for (int i = 1; i < s.length(); i++) {
            if (!Character.isLetterOrDigit(s.charAt(i)) && s.charAt(i) != '_') {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading it
    // ------------------------------------------------------------------------------------------------------------------

    /** The type of an array and how many elements it has; -1 for that of one element. Where the type of elements is asked for, it is theirs. */
    record Shaped(long length, Type of) {
        @Override
        public String toString() {
            return (length < 0 ? "" : length + " * ") + of.text();
        }
    }

    /** From text such as {@code "var * ?float32"}. */
    static Type of(String text) {
        final Parser p = new Parser(text);
        final Type t = p.type();
        p.end();
        return t;
    }

    /** From text such as {@code "3 * var * int64"}, whose first number is the length of the array. */
    static Shaped shaped(String text) {
        final Parser p = new Parser(text);
        final Type t = p.type();
        p.end();
        if (t instanceof ListOf l && l.size != VAR && l.meta.isEmpty()) {
            return new Shaped(l.size, l.of);
        }
        throw new IllegalArgumentException("the type of an array starts with its length: '3 * " + text + "'");
    }

    /** Reads the text of a type. */
    final class Parser {
        private final String s;
        private int at;

        Parser(String s) {
            this.s = s;
        }

        private IllegalArgumentException wrong(String expected) {
            return new IllegalArgumentException("in the type '" + s + "' at place " + at + ": " + expected + " expected, not "
                + (at < s.length() ? "'" + s.substring(at, Math.min(s.length(), at + 12)) + "'" : "the end"));
        }

        private void space() {
            while (at < s.length() && Character.isWhitespace(s.charAt(at))) {
                at++;
            }
        }

        private boolean next(char c) {
            space();
            if (at < s.length() && s.charAt(at) == c) {
                at++;
                return true;
            }
            return false;
        }

        private void need(char c) {
            if (!next(c)) {
                throw wrong("'" + c + "'");
            }
        }

        void end() {
            space();
            if (at < s.length()) {
                throw wrong("the end");
            }
        }

        private String word() {
            space();
            final int from = at;
            while (at < s.length() && (Character.isLetterOrDigit(s.charAt(at)) || s.charAt(at) == '_')) {
                at++;
            }
            return s.substring(from, at);
        }

        private boolean peek(String w) {
            space();
            return s.startsWith(w, at);
        }

        private Object json() {
            space();
            final Json.Read r = Json.read(s, at);
            at = r.end();
            return r.value();
        }

        private Meta parameters() {
            // after a comma, or alone in the brackets
            final String w = word();
            if (!"parameters".equals(w)) {
                throw wrong("parameters=");
            }
            need('=');
            space();
            final int from = at;
            if (json() instanceof JsonObject said) {
                return Meta.of(said);
            }
            at = from;
            throw wrong("a record");
        }

        private Meta optional() {
            return next(',') ? parameters() : Meta.NONE;
        }

        Type type() {
            space();
            if (at >= s.length()) {
                throw wrong("a type");
            }
            final char c = s.charAt(at);
            if (c == '?') {
                at++;
                return option(type());
            }
            if (c == '(') {
                at++;
                return tuple(')');
            }
            if (c == '{') {
                at++;
                return record('}', Meta.NONE);
            }
            if (c == '[') {
                at++;
                final Type t = type();
                final Meta m = optional();
                need(']');
                return t.with(m);
            }
            if (Character.isDigit(c)) {
                final int n = Integer.parseInt(word());
                need('*');
                return new ListOf(n, type(), Meta.NONE);
            }
            final String w = word();
            if (w.isEmpty()) {
                throw wrong("a type");
            }
            return named(w);
        }

        private Type named(String w) {
            switch (w) {
                case "var" -> {
                    need('*');
                    return new ListOf(VAR, type(), Meta.NONE);
                }
                case "option" -> {
                    need('[');
                    final Type t = type();
                    final Meta m = optional();
                    need(']');
                    return option(t, m);
                }
                case "union" -> {
                    need('[');
                    final List<Type> of = new ArrayList<>();
                    Meta m = Meta.NONE;
                    if (!next(']')) {
                        do {
                            if (peek("parameters")) {
                                m = parameters();
                                break;
                            }
                            of.add(type());
                        } while (next(','));
                        need(']');
                    }
                    return union(of, m);
                }
                case "struct", "tuple" -> {
                    need('[');
                    final Type t = type();
                    final Meta m = optional();
                    need(']');
                    return t.with(m);
                }
                case "categorical" -> {
                    need('[');
                    if (!"type".equals(word())) {
                        throw wrong("type=");
                    }
                    need('=');
                    final Type t = type();
                    final Meta m = optional();
                    need(']');
                    return new Cat(t, m);
                }
                case "string", "bytes", "unknown", "char", "byte" -> {
                    final Meta m = bracketed();
                    return switch (w) {
                        case "string" -> new Str(false, m);
                        case "bytes" -> new Str(true, m);
                        case "unknown" -> new Unknown(m);
                        default -> new Num(DType.UINT8, m);
                    };
                }
                default -> {
                    return number(w);
                }
            }
        }

        private Meta bracketed() {
            final int was = at;
            if (next('[')) {
                if (peek("parameters")) {
                    final Meta m = parameters();
                    need(']');
                    return m;
                }
                at = was;
            }
            return Meta.NONE;
        }

        private Type number(String w) {
            if ("datetime64".equals(w) || "timedelta64".equals(w)) {
                String unit = "";
                final int was = at;
                if (next('[')) {
                    if (peek("parameters")) {
                        at = was;
                    } else {
                        unit = word();
                        need(']');
                    }
                }
                return new Num("datetime64".equals(w) ? DType.datetime(unit) : DType.timedelta(unit), bracketed());
            }
            final DType t = DType.find(w);
            if (t != null) {
                return new Num(t, bracketed());
            }
            // the name of a record
            need('[');
            final int was = at;
            space();
            boolean names = at < s.length() && s.charAt(at) == '"';
            if (!names) {
                word();
                names = next(':');
            }
            at = was;
            if (names) {
                return record(']', Meta.named(w));
            }
            final Rec r = (Rec) tuple(']');
            Meta m = Meta.named(w);
            for (Map.Entry<String, Object> e : r.meta.map().entrySet()) {
                m = m.with(e.getKey(), e.getValue());
            }
            return new Rec(r.types.isEmpty() ? List.of() : null, r.types, m);
        }

        private Type tuple(char end) {
            final List<Type> of = new ArrayList<>();
            Meta m = Meta.NONE;
            if (!next(end)) {
                do {
                    if (peek("parameters")) {
                        m = parameters();
                        break;
                    }
                    if (peek(String.valueOf(end))) {
                        break;
                    }
                    of.add(type());
                } while (next(','));
                need(end);
            }
            return new Rec(null, List.copyOf(of), m);
        }

        private Type record(char end, Meta named) {
            final List<String> names = new ArrayList<>();
            final List<Type> of = new ArrayList<>();
            Meta m = named;
            if (!next(end)) {
                do {
                    if (peek("parameters=")) {
                        for (Map.Entry<String, Object> e : parameters().map().entrySet()) {
                            m = m.with(e.getKey(), e.getValue());
                        }
                        break;
                    }
                    space();
                    final String name = at < s.length() && s.charAt(at) == '"' ? Objects.toString(json()) : word();
                    need(':');
                    names.add(name);
                    of.add(type());
                } while (next(','));
                need(end);
            }
            return new Rec(List.copyOf(names), List.copyOf(of), m);
        }
    }
}
