package com.sphere.core.sheaf;

import com.sphere.utils.JsonObject;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** JSON held as Java values: what is said of arrays, settings, small documents. Arrays themselves are read by {@link JsonIO}. */
final class Json {

    private Json() {
    }

    /** Text of maps, lists, strings, numbers, booleans and null. */
    static String text(Object v) {
        final StringBuilder sb = new StringBuilder();
        write(v, sb);
        return sb.toString();
    }

    private static void write(Object v, StringBuilder sb) {
        switch (v) {
            case null -> sb.append("null");
            case Boolean b -> sb.append(b);
            case Double d -> sb.append(number(d));
            case Float f -> sb.append(number(f));
            case Number n -> sb.append(n);
            case Complex c -> sb.append('[').append(number(c.re())).append(", ").append(number(c.im())).append(']');
            case Map<?, ?> m -> {
                sb.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    sb.append(first ? "" : ", ");
                    quote(String.valueOf(e.getKey()), sb);
                    sb.append(": ");
                    write(e.getValue(), sb);
                    first = false;
                }
                sb.append('}');
            }
            case Iterable<?> l -> {
                sb.append('[');
                boolean first = true;
                for (Object x : l) {
                    sb.append(first ? "" : ", ");
                    write(x, sb);
                    first = false;
                }
                sb.append(']');
            }
            case long[] a -> write(java.util.Arrays.stream(a).boxed().toList(), sb);
            case int[] a -> write(java.util.Arrays.stream(a).boxed().toList(), sb);
            case double[] a -> write(java.util.Arrays.stream(a).boxed().toList(), sb);
            case Object[] a -> write(java.util.Arrays.asList(a), sb);
            default -> quote(v.toString(), sb);
        }
    }

    /** A real number, seen to be one: 1.0, not 1. */
    static String number(double d) {
        if (d != d || Double.isInfinite(d)) {
            return d != d ? "NaN" : d > 0 ? "Infinity" : "-Infinity";
        }
        return real(Numerals.text(d));
    }

    static String number(float d) {
        if (d != d || Float.isInfinite(d)) {
            return number((double) d);
        }
        return real(Numerals.text(d));
    }

    private static String real(String s) {
        return s.indexOf('.') < 0 && s.indexOf('e') < 0 ? s + ".0" : s;
    }

    static void quote(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    /** A value read from text, and where it ends. */
    record Read(Object value, int end) {
    }

    /** The whole text as one value: LinkedHashMap, ArrayList, String, Long, BigInteger, Double, Boolean or null. */
    static Object parse(String text) {
        final Reader r = new Reader(text, 0);
        final Object v = r.value();
        r.space();
        if (r.at < text.length()) {
            throw r.wrong("the end");
        }
        return v;
    }

    /** One value from a place in a text on. */
    static Read read(String text, int from) {
        final Reader r = new Reader(text, from);
        final Object v = r.value();
        return new Read(v, r.at);
    }

    private static final class Reader {
        private final String s;
        private int at;

        Reader(String s, int at) {
            this.s = s;
            this.at = at;
        }

        IllegalArgumentException wrong(String expected) {
            return new IllegalArgumentException("in the JSON text at place " + at + ": " + expected + " expected, not "
                + (at < s.length() ? "'" + s.substring(at, Math.min(s.length(), at + 12)) + "'" : "the end"));
        }

        void space() {
            while (at < s.length() && s.charAt(at) <= ' ') {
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

        Object value() {
            space();
            if (at >= s.length()) {
                throw wrong("a value");
            }
            final char c = s.charAt(at);
            if (c == '{') {
                at++;
                final JsonObject m = new JsonObject();
                if (next('}')) {
                    return m;
                }
                do {
                    space();
                    final String k = string();
                    if (!next(':')) {
                        throw wrong("':'");
                    }
                    m.put(k, value());
                } while (next(','));
                if (!next('}')) {
                    throw wrong("',' or '}'");
                }
                return m;
            }
            if (c == '[') {
                at++;
                final List<Object> l = new ArrayList<>();
                if (next(']')) {
                    return l;
                }
                do {
                    l.add(value());
                } while (next(','));
                if (!next(']')) {
                    throw wrong("',' or ']'");
                }
                return l;
            }
            if (c == '"' || c == '\'') {
                return string();
            }
            final int from = at;
            while (at < s.length() && (Character.isLetterOrDigit(s.charAt(at)) || "+-._".indexOf(s.charAt(at)) >= 0)) {
                at++;
            }
            final String w = s.substring(from, at);
            switch (w) {
                case "null", "None" -> {
                    return null;
                }
                case "true", "True" -> {
                    return true;
                }
                case "false", "False" -> {
                    return false;
                }
                case "NaN", "nan" -> {
                    return Double.NaN;
                }
                case "Infinity", "inf" -> {
                    return Double.POSITIVE_INFINITY;
                }
                case "-Infinity", "-inf" -> {
                    return Double.NEGATIVE_INFINITY;
                }
                default -> {
                    try {
                        if (w.matches("-?\\d+")) {
                            final BigInteger b = new BigInteger(w);
                            return b.bitLength() < 64 ? (Object) b.longValue() : b;
                        }
                        return Double.valueOf(w);
                    } catch (NumberFormatException e) {
                        at = from;
                        throw wrong("a value");
                    }
                }
            }
        }

        private String string() {
            if (at >= s.length() || s.charAt(at) != '"' && s.charAt(at) != '\'') {
                throw wrong("a string");
            }
            final char q = s.charAt(at++);
            final StringBuilder sb = new StringBuilder();
            while (true) {
                if (at >= s.length()) {
                    throw wrong("the end of a string");
                }
                final char c = s.charAt(at++);
                if (c == q) {
                    return sb.toString();
                }
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                if (at >= s.length()) {
                    throw wrong("the end of a string");
                }
                final char e = s.charAt(at++);
                switch (e) {
                    case 'n' -> sb.append('\n');
                    case 't' -> sb.append('\t');
                    case 'r' -> sb.append('\r');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> {
                        if (at + 4 > s.length()) {
                            throw wrong("four hexadecimal digits");
                        }
                        sb.append((char) Integer.parseInt(s.substring(at, at + 4), 16));
                        at += 4;
                    }
                    default -> sb.append(e);
                }
            }
        }
    }
}
