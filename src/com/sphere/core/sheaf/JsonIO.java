package com.sphere.core.sheaf;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * JSON straight into columns and back: no object is made for a value on the way in or out. The bytes come by pieces, so a
 * file may be larger than the memory its text would take. Records mostly have the fields of the one before in the same order:
 * the name of the next is compared with the expected one and nothing is looked up. Documents one to a line are read by all
 * processors at once.
 */
final class JsonIO {

    private JsonIO() {
    }

    /**
     * How it is written.
     *
     * @param lines   several documents one after another, each an element
     * @param nan     the string that stands for NaN, null when none does
     * @param inf     the one for infinity
     * @param minus   the one for minus infinity
     * @param real    the field of the real part of complex numbers, written as records of two fields
     * @param imag    that of the imaginary part
     * @param type    the type of the elements: other fields are skipped unread; null to find it
     * @param indent  how many spaces inner lines are moved by; 0 writes all in one line
     */
    record Style(boolean lines, String nan, String inf, String minus, String real, String imag, Type type, int indent) {
        static final Style PLAIN = new Style(false, null, null, null, null, null, null, 0);

        Style ofLines() {
            return new Style(true, nan, inf, minus, real, imag, type, indent);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    /** What was read: an array, or one value when the text is not a list. */
    static Slicer.Slice read(byte[] text, Style style) {
        return read(new ByteArrayInputStream(text), style);
    }

    static Slicer.Slice read(InputStream in, Style style) {
        final Reader r = new Reader(in, style);
        final Builder b = new Builder(style.type);
        boolean single = false;
        if (style.lines) {
            while (r.token() >= 0) {
                r.value(b.root());
            }
        } else {
            final int c = r.token();
            if (c == '[') {
                r.at++;
                r.elements(b.root());
            } else {
                r.value(b.root());
                single = true;
            }
            if (r.token() >= 0) {
                throw r.wrong("the end");
            }
        }
        return new Slicer.Slice(finish(b.layout(), style), single);
    }

    /** A file of documents one to a line, by pieces that end where a line does. */
    static Layout readLines(Bytes.Source file, Style style) {
        final long size = file.size;
        final long piece = Math.max(1 << 20, Math.min(16 << 20, size / (4L * Par.threads()) + 1));
        final List<Long> cuts = new ArrayList<>();
        cuts.add(0L);
        for (long at = piece; at < size; at += piece) {
            // the next line that begins after
            long p = Math.max(at, cuts.get(cuts.size() - 1));
            boolean found = false;
            while (!found && p < size) {
                final byte[] b = file.read(p, Math.min(1 << 12, size - p));
                for (int i = 0; i < b.length && !found; i++) {
                    if (b[i] == '\n') {
                        cuts.add(p + i + 1);
                        found = true;
                    }
                }
                p += b.length;
            }
            at = Math.max(at, cuts.get(cuts.size() - 1));
        }
        if (cuts.get(cuts.size() - 1) < size || size == 0) {
            cuts.add(size);
        }
        final Layout[] parts = new Layout[cuts.size() - 1];
        final Style lines = style.ofLines();
        Par.loop(parts.length, 1, (from, to) -> {
            for (int i = from; i < to; i++) {
                parts[i] = read(file.read(cuts.get(i), cuts.get(i + 1) - cuts.get(i)), lines).layout();
            }
        });
        if (java.util.Arrays.stream(parts).map(Layout::type).distinct().count() > 1 && java.util.Arrays.stream(parts).anyMatch(p -> hasBig(p.type()))) {
            // whether integers beyond 2^63 are among negative ones is known from all together
            return read(file.all(), lines).layout();
        }
        return Merge.concat(List.of(parts), false);
    }

    private static boolean hasBig(Type t) {
        return switch (t) {
            case Type.Num n -> n.of().kind == DType.Kind.UINT64;
            case Type.Opt o -> hasBig(o.of());
            case Type.ListOf l -> hasBig(l.of());
            case Type.Rec r -> r.types().stream().anyMatch(JsonIO::hasBig);
            case Type.Uni u -> u.types().stream().anyMatch(JsonIO::hasBig);
            default -> false;
        };
    }

    /** Records of a real and an imaginary part as complex numbers, and bytes from the characters that stand for them. */
    private static Layout finish(Layout x, Style style) {
        if (style.real == null && style.type == null) {
            return x;
        }
        final Layout y = x.now();
        if (style.type != null && y instanceof Layout.Text t && t.raw) {
            return bytes(t);
        }
        if (style.real == null) {
            return y.map(c -> finish(c, style));
        }
        if (y instanceof Layout.Fields r && r.contents.size() == 2 && r.find(style.real) >= 0 && r.find(style.imag) >= 0
            && r.contents.get(0).now() instanceof Layout.Numbers a && r.contents.get(1).now() instanceof Layout.Numbers b) {
            return new Layout.Numbers(r.find(style.real) == 0 ? Calc.complex(a.column, b.column) : Calc.complex(b.column, a.column));
        }
        return y.map(c -> finish(c, style));
    }

    /** The bytes that text in base 64 stands for. */
    static Layout bytes(Layout x) {
        final Layout y = x.now();
        if (!(y instanceof Layout.Text t)) {
            return y.map(JsonIO::bytes);
        }
        final int[] o = new int[t.length + 1];
        final Grow.Bytes all = new Grow.Bytes();
        for (int i = 0; i < t.length; i++) {
            final byte[] b;
            try {
                b = Base64.getDecoder().decode(t.bytes(i));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("bytes are written in base 64, which '" + new String(t.bytes(i), StandardCharsets.UTF_8) + "' is not");
            }
            all.add(b, 0, b.length);
            o[i + 1] = all.size();
        }
        return new Layout.Text(Spans.offsets(o), Column.of(DType.UINT8, all.array()), true, t.meta);
    }

    private static final class Reader {
        private final InputStream in;
        private final Style style;
        private byte[] buf = new byte[1 << 16];
        private int at;
        private int end;
        private long before;
        private boolean over;
        private final Strings.Out word = new Strings.Out(0, 64);

        Reader(InputStream in, Style style) {
            this.in = in;
            this.style = style;
        }

        /** Moves what is left to the front and reads more; false when there is no more. */
        private boolean more() {
            if (over) {
                return false;
            }
            if (at > 0) {
                System.arraycopy(buf, at, buf, 0, end - at);
                before += at;
                end -= at;
                at = 0;
            } else if (end == buf.length) {
                buf = java.util.Arrays.copyOf(buf, buf.length * 2);
            }
            try {
                final int n = in.read(buf, end, buf.length - end);
                if (n <= 0) {
                    over = true;
                    return false;
                }
                end += n;
                return true;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        IllegalArgumentException wrong(String expected) {
            while (end - at < 16 && more()) {
                // enough to show
            }
            return new IllegalArgumentException("in the JSON text at byte " + (before + at) + ": " + expected + " expected, not "
                + (at < end ? "'" + new String(buf, at, Math.min(16, end - at), StandardCharsets.UTF_8) + "'" : "the end"));
        }

        /** The next byte that is no space, not taken; -1 at the end. */
        int token() {
            while (true) {
                while (at < end) {
                    final int c = buf[at];
                    if (c > ' ' || c < 0) {
                        return c & 0xFF;
                    }
                    at++;
                }
                if (!more()) {
                    return -1;
                }
            }
        }

        void value(Builder.Node n) {
            final int c = token();
            switch (c) {
                case '{' -> {
                    at++;
                    record(n);
                }
                case '[' -> {
                    at++;
                    final Type.Rec t = n.mayBeList() ? null : n.tuple();
                    if (t != null) {
                        tuple(n.tuple(t.types().size()), t);
                        return;
                    }
                    final Builder.Lists l = n.list();
                    elements(l.content);
                    l.end();
                }
                case '"' -> {
                    at++;
                    text(n);
                }
                case 't' -> {
                    literal("true");
                    n.bool(true);
                }
                case 'f' -> {
                    literal("false");
                    n.bool(false);
                }
                case 'n' -> {
                    literal("null");
                    n.missing(1);
                }
                case 'N' -> {
                    literal("NaN");
                    n.real(Double.NaN);
                }
                case 'I' -> {
                    literal("Infinity");
                    n.real(Double.POSITIVE_INFINITY);
                }
                case '-', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9' -> number(n);
                default -> throw wrong("a value");
            }
        }

        private void literal(String s) {
            while (end - at < s.length() && more()) {
                // until it is all there
            }
            for (int i = 0; i < s.length(); i++) {
                if (at + i >= end || buf[at + i] != s.charAt(i)) {
                    throw wrong(s);
                }
            }
            at += s.length();
        }

        /** The elements of a list whose bracket was read, up to the other one. */
        void elements(Builder.Node n) {
            if (token() == ']') {
                at++;
                return;
            }
            while (true) {
                value(n);
                final int c = token();
                if (c == ',') {
                    at++;
                } else if (c == ']') {
                    at++;
                    return;
                } else {
                    throw wrong("',' or ']'");
                }
            }
        }

        /** A tuple written as a list, whose bracket was read. */
        private void tuple(Builder.Records r, Type.Rec t) {
            final int n = t.types().size();
            for (int i = 0; i < n; i++) {
                if (token() == ']') {
                    throw wrong("element " + i + " of " + t.text());
                }
                value(r.field(i));
                if (i < n - 1 && token() == ',') {
                    at++;
                }
            }
            if (token() != ']') {
                throw wrong("']' after the " + n + " elements of " + t.text());
            }
            at++;
            r.end();
        }

        private void record(Builder.Node n) {
            // the fields of a tuple are written by their places
            final Type.Rec t = n.tuple();
            final Builder.Records r = t == null ? n.record(null) : n.tuple(t.types().size());
            if (token() == '}') {
                at++;
                r.end();
                return;
            }
            while (true) {
                if (token() != '"') {
                    throw wrong("the name of a field");
                }
                at++;
                final Builder.Node f = field(r);
                if (token() != ':') {
                    throw wrong("':'");
                }
                at++;
                if (f == null) {
                    skip();
                } else {
                    value(f);
                }
                final int c = token();
                if (c == ',') {
                    at++;
                } else if (c == '}') {
                    at++;
                    r.end();
                    return;
                } else {
                    throw wrong("',' or '}'");
                }
            }
        }

        private Builder.Node field(Builder.Records r) {
            if (r.next < r.keys.size()) {
                final byte[] key = r.keys.get(r.next);
                while (end - at <= key.length && more()) {
                    // room for it and the quote
                }
                if (end - at > key.length && buf[at + key.length] == '"'
                    && java.util.Arrays.equals(buf, at, at + key.length, key, 0, key.length)) {
                    at += key.length + 1;
                    return r.field(r.next);
                }
            }
            return r.field(string());
        }

        /** The string whose quote was read. */
        private String string() {
            word.size = 0;
            characters(null);
            return new String(word.data, 0, word.size, StandardCharsets.UTF_8);
        }

        private void text(Builder.Node n) {
            if (style.nan == null && style.inf == null && style.minus == null) {
                final Builder.Strings s = n.text(false);
                characters(s);
                s.end();
                return;
            }
            final String s = string();
            if (s.equals(style.nan)) {
                n.real(Double.NaN);
            } else if (s.equals(style.inf)) {
                n.real(Double.POSITIVE_INFINITY);
            } else if (s.equals(style.minus)) {
                n.real(Double.NEGATIVE_INFINITY);
            } else {
                n.text(s.getBytes(StandardCharsets.UTF_8), false);
            }
        }

        private void give(Builder.Strings to, int from, int until) {
            if (to == null) {
                word.add(buf, from, until);
            } else {
                to.data.add(buf, from, until);
            }
        }

        /** The characters up to the quote, to a slot of strings or to the word. */
        private void characters(Builder.Strings to) {
            while (true) {
                int i = at;
                while (i < end && buf[i] != '"' && buf[i] != '\\') {
                    i++;
                }
                give(to, at, i);
                at = i;
                if (i == end) {
                    if (!more()) {
                        throw wrong("the end of a string");
                    }
                    continue;
                }
                at++;
                if (buf[i] == '"') {
                    return;
                }
                escape(to);
            }
        }

        private void escape(Builder.Strings to) {
            if (at == end && !more()) {
                throw wrong("the end of a string");
            }
            int c = buf[at++];
            switch (c) {
                case 'n' -> c = '\n';
                case 't' -> c = '\t';
                case 'r' -> c = '\r';
                case 'b' -> c = '\b';
                case 'f' -> c = '\f';
                case 'u' -> {
                    c = hexadecimal();
                    if (c >= 0xD800 && c < 0xDC00) {
                        // the first half of a character
                        while (end - at < 6 && more()) {
                            // until the other half is there
                        }
                        if (end - at >= 6 && buf[at] == '\\' && buf[at + 1] == 'u') {
                            at += 2;
                            final int d = hexadecimal();
                            c = d >= 0xDC00 && d < 0xE000 ? 0x10000 + (c - 0xD800 << 10) + d - 0xDC00 : 0xFFFD;
                        } else {
                            c = 0xFFFD;
                        }
                    } else if (c >= 0xDC00 && c < 0xE000) {
                        c = 0xFFFD;
                    }
                }
                case '"', '\\', '/' -> {
                }
                default -> {
                    at--;
                    throw wrong("an escaped character");
                }
            }
            if (to == null) {
                word.character(c);
            } else {
                final byte[] b = new String(Character.toChars(c)).getBytes(StandardCharsets.UTF_8);
                to.data.add(b, 0, b.length);
            }
        }

        private int hexadecimal() {
            while (end - at < 4 && more()) {
                // until all four are there
            }
            int v = 0;
            for (int i = 0; i < 4; i++) {
                final int d = at < end ? Character.digit(buf[at], 16) : -1;
                if (d < 0) {
                    throw wrong("four hexadecimal digits");
                }
                v = v << 4 | d;
                at++;
            }
            return v;
        }

        private void number(Builder.Node n) {
            int need = 64;
            while (true) {
                while (end - at < need && more()) {
                    // a number is rarely longer
                }
                int i = at;
                final boolean minus = buf[i] == '-';
                if (minus) {
                    i++;
                }
                if (i < end && buf[i] == 'I') {
                    at = i;
                    literal("Infinity");
                    n.real(Double.NEGATIVE_INFINITY);
                    return;
                }
                long w = 0;
                int digits = 0;
                int seen = 0;
                int power = 0;
                boolean whole = true;
                for (; i < end && buf[i] >= '0' && buf[i] <= '9'; i++) {
                    seen++;
                    if (digits < 19) {
                        w = w * 10 + buf[i] - '0';
                        digits += w != 0 ? 1 : 0;
                    } else {
                        digits++;
                        power++;
                    }
                }
                if (seen == 0) {
                    throw wrong("a number");
                }
                if (i < end && buf[i] == '.') {
                    whole = false;
                    final int point = ++i;
                    for (; i < end && buf[i] >= '0' && buf[i] <= '9'; i++) {
                        if (digits < 19) {
                            w = w * 10 + buf[i] - '0';
                            digits += w != 0 ? 1 : 0;
                            power--;
                        } else {
                            digits++;
                        }
                    }
                    if (i == point && i < end) {
                        throw wrong("a digit after the point");
                    }
                }
                if (i < end && (buf[i] == 'e' || buf[i] == 'E')) {
                    whole = false;
                    i++;
                    boolean down = false;
                    if (i < end && (buf[i] == '+' || buf[i] == '-')) {
                        down = buf[i++] == '-';
                    }
                    int p = 0;
                    final int from = i;
                    for (; i < end && buf[i] >= '0' && buf[i] <= '9'; i++) {
                        p = Math.min(100000, p * 10 + buf[i] - '0');
                    }
                    if (i == from && i < end) {
                        throw wrong("an exponent");
                    }
                    power += down ? -p : p;
                }
                if (i == end && !over) {
                    // it may go on
                    need = Math.max(need, end - at) * 2;
                    continue;
                }
                if (whole && digits <= 18) {
                    n.integer(minus ? -w : w);
                } else if (whole) {
                    final BigInteger b = new BigInteger(new String(buf, at, i - at, StandardCharsets.ISO_8859_1));
                    if (b.bitLength() < 64) {
                        n.integer(b.longValue());
                    } else if (b.bitLength() == 64 && b.signum() > 0) {
                        n.unsigned(b.longValue());
                    } else {
                        n.real(b.doubleValue());
                    }
                } else {
                    double v = digits > 19 ? Double.NaN : Decimal.of(w, power);
                    if (v != v) {
                        v = Math.abs(Double.parseDouble(new String(buf, at, i - at, StandardCharsets.ISO_8859_1)));
                    }
                    n.real(minus ? -v : v);
                }
                at = i;
                return;
            }
        }

        /** Goes past a value without looking at what it is. */
        private void skip() {
            int depth = 0;
            do {
                final int c = token();
                if (c < 0) {
                    throw wrong("a value");
                }
                at++;
                switch (c) {
                    case '"' -> {
                        while (true) {
                            if (at == end && !more()) {
                                throw wrong("the end of a string");
                            }
                            final byte b = buf[at++];
                            if (b == '"') {
                                break;
                            }
                            if (b == '\\') {
                                if (at == end && !more()) {
                                    throw wrong("the end of a string");
                                }
                                at++;
                            }
                        }
                    }
                    case '{', '[' -> depth++;
                    case '}', ']' -> depth--;
                    case ',', ':' -> {
                        if (depth == 0) {
                            throw wrong("a value");
                        }
                        continue;
                    }
                    default -> {
                        while (at < end || more()) {
                            final byte b = buf[at];
                            if (b == ',' || b == '}' || b == ']' || b >= 0 && b <= ' ') {
                                break;
                            }
                            at++;
                        }
                    }
                }
            } while (depth > 0);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The type from a JSON schema
    // ------------------------------------------------------------------------------------------------------------------

    /** The type a JSON schema describes, of the elements when it is one of an array and {@code inside}. */
    static Type schema(Map<?, ?> s, boolean inside) {
        final Type t = schema(s);
        return inside && t instanceof Type.ListOf l ? l.of() : t;
    }

    private static Type schema(Map<?, ?> s) {
        final Object kind = s.get("type");
        if (kind instanceof List<?> l) {
            final List<Type> all = new ArrayList<>();
            boolean missing = false;
            for (Object k : l) {
                if ("null".equals(k)) {
                    missing = true;
                } else {
                    all.add(one(String.valueOf(k), s));
                }
            }
            final Type t = Type.union(all, Meta.NONE);
            return missing ? Type.option(t) : t;
        }
        if (kind == null && s.get("enum") instanceof List<?>) {
            return one("string", s);
        }
        if (kind == null) {
            throw new IllegalArgumentException("a JSON schema says the \"type\" of everything: " + Json.text(s));
        }
        return one(kind.toString(), s);
    }

    private static Type one(String kind, Map<?, ?> s) {
        return switch (kind) {
            case "boolean" -> Type.num(DType.BOOL);
            case "integer" -> Type.num(DType.INT64);
            case "number" -> Type.num(DType.FLOAT64);
            case "string" -> s.get("enum") instanceof List<?> ? new Type.Cat(Type.string(), Meta.NONE)
                : "date-time".equals(s.get("format")) ? Type.num(DType.datetime("us")) : Type.string();
            case "array" -> {
                if (!(s.get("items") instanceof Map<?, ?> items)) {
                    throw new IllegalArgumentException("a JSON schema of an array says what its \"items\" are");
                }
                final Object n = s.get("minItems");
                yield new Type.ListOf(n instanceof Number k && n.equals(s.get("maxItems")) ? k.intValue() : Type.VAR, schema(items), Meta.NONE);
            }
            case "object" -> {
                if (!(s.get("properties") instanceof Map<?, ?> p)) {
                    throw new IllegalArgumentException("a JSON schema of an object says what its \"properties\" are");
                }
                final List<?> required = s.get("required") instanceof List<?> l ? l : null;
                final List<String> names = new ArrayList<>();
                final List<Type> types = new ArrayList<>();
                p.forEach((k, v) -> {
                    names.add(k.toString());
                    final Type t = schema((Map<?, ?>) v);
                    types.add(required == null || required.contains(k) ? t : Type.option(t));
                });
                yield new Type.Rec(names, types, Meta.NONE);
            }
            default -> throw new IllegalArgumentException("no type '" + kind + "' in a JSON schema");
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    static String text(Layout x, boolean single, Style style) {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        write(x, single, style, b);
        return b.toString(StandardCharsets.UTF_8);
    }

    static void write(Layout x, boolean single, Style style, OutputStream to) {
        final Sink s = new Sink(to);
        final Put p = put(x, style, 1);
        if (style.lines) {
            final Put q = put(x, new Style(true, style.nan, style.inf, style.minus, style.real, style.imag, style.type, 0), 1);
            for (int i = 0; i < x.length; i++) {
                q.at(i, s);
                s.add('\n');
            }
        } else if (single) {
            p.at(0, s);
        } else {
            list(0, x.length, p, s, style, 0, isFlat(x));
        }
        s.flush();
    }

    /** Writes one element of a node; each node is turned into this once. */
    private interface Put {
        void at(int i, Sink s);
    }

    private static final class Sink {
        private final OutputStream to;
        private final byte[] buf = new byte[1 << 16];
        private int n;

        Sink(OutputStream to) {
            this.to = to;
        }

        void flush() {
            try {
                to.write(buf, 0, n);
                n = 0;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        Sink add(int c) {
            if (n == buf.length) {
                flush();
            }
            buf[n++] = (byte) c;
            return this;
        }

        Sink ascii(String s) {
            final int k = s.length();
            if (n + k > buf.length) {
                flush();
            }
            for (int i = 0; i < k; i++) {
                buf[n++] = (byte) s.charAt(i);
            }
            return this;
        }

        Sink add(byte[] b, int lo, int hi) {
            for (int i = lo; i < hi; i++) {
                add(b[i]);
            }
            return this;
        }

        Sink whole(long v) {
            if (n + 20 > buf.length) {
                flush();
            }
            if (v < 0) {
                if (v == Long.MIN_VALUE) {
                    return ascii("-9223372036854775808");
                }
                buf[n++] = '-';
                return whole(-v);
            }
            int digits = 1;
            for (long p = v / 10; p > 0; p /= 10) {
                digits++;
            }
            long left = v;
            for (int i = n + digits - 1; i >= n; i--) {
                buf[i] = (byte) ('0' + left % 10);
                left /= 10;
            }
            n += digits;
            return this;
        }

        void quoted(byte[] b, int lo, int hi) {
            add('"');
            int from = lo;
            for (int i = lo; i < hi; i++) {
                final byte c = b[i];
                if (c >= 0 && c < ' ' || c == '"' || c == '\\') {
                    add(b, from, i).add('\\');
                    from = i + 1;
                    switch (c) {
                        case '\n' -> add('n');
                        case '\r' -> add('r');
                        case '\t' -> add('t');
                        case '\b' -> add('b');
                        case '\f' -> add('f');
                        case '"', '\\' -> add(c);
                        default -> ascii(String.format("u%04x", c));
                    }
                }
            }
            add(b, from, hi).add('"');
        }

        void line(int spaces) {
            add('\n');
            for (int i = 0; i < spaces; i++) {
                add(' ');
            }
        }
    }

    private static boolean isFlat(Layout x) {
        return Broadcast.isLeaf(x) && !(x.type() instanceof Type.Rec) && !(x.type() instanceof Type.Opt o && o.of() instanceof Type.Rec);
    }

    private static void list(int lo, int hi, Put p, Sink s, Style style, int depth, boolean flat) {
        s.add('[');
        for (int e = lo; e < hi; e++) {
            if (style.indent > 0 && !flat) {
                s.line(style.indent * (depth + 1));
            }
            p.at(e, s);
            if (e < hi - 1) {
                s.add(',');
                if (flat && style.indent > 0) {
                    s.add(' ');
                }
            }
        }
        if (style.indent > 0 && !flat && hi > lo) {
            s.line(style.indent * depth);
        }
        s.add(']');
    }

    private static void real(double v, String plain, Style style, Sink s) {
        final String as = v != v ? style.nan : v == Double.POSITIVE_INFINITY ? style.inf : v == Double.NEGATIVE_INFINITY ? style.minus : null;
        if (as != null) {
            final byte[] b = as.getBytes(StandardCharsets.UTF_8);
            s.quoted(b, 0, b.length);
        } else {
            s.ascii(plain);
        }
    }

    private static Put put(Layout x, Style style, int depth) {
        final Layout y = x.now();
        return switch (y) {
            case Layout.Nothing _ -> (i, s) -> s.ascii("null");
            case Layout.Numbers n -> numbers(n.column.force(), style);
            case Layout.Text t -> {
                final byte[] d = t.data();
                yield t.raw ? (i, s) -> s.add('"').ascii(Base64.getEncoder().encodeToString(t.bytes(i))).add('"')
                    : (i, s) -> s.quoted(d, t.spans.lo(i), t.spans.hi(i));
            }
            case Layout.Lists l -> {
                final Put p = put(l.content, style, depth + 1);
                final boolean flat = isFlat(l.content);
                yield (i, s) -> list(l.spans.lo(i), l.spans.hi(i), p, s, style, depth, flat);
            }
            case Layout.Options o -> {
                final Put p = put(o.content, style, depth);
                yield (i, s) -> {
                    final int k = o.index.at(i);
                    if (k < 0) {
                        s.ascii("null");
                    } else {
                        p.at(k, s);
                    }
                };
            }
            case Layout.Fields r -> {
                final int k = r.contents.size();
                final Put[] p = new Put[k];
                final byte[][] names = new byte[k][];
                for (int f = 0; f < k; f++) {
                    p[f] = put(r.contents.get(f), style, depth + 1);
                    names[f] = Json.text(r.name(f)).getBytes(StandardCharsets.UTF_8);
                }
                yield (i, s) -> {
                    s.add('{');
                    for (int f = 0; f < k; f++) {
                        if (f > 0) {
                            s.add(',');
                        }
                        if (style.indent > 0) {
                            s.line(style.indent * (depth + 1));
                        }
                        s.add(names[f], 0, names[f].length).add(':');
                        if (style.indent > 0) {
                            s.add(' ');
                        }
                        p[f].at(i, s);
                    }
                    if (style.indent > 0 && k > 0) {
                        s.line(style.indent * depth);
                    }
                    s.add('}');
                };
            }
            case Layout.Variants v -> {
                final Put[] p = new Put[v.contents.size()];
                for (int t = 0; t < p.length; t++) {
                    p[t] = put(v.contents.get(t), style, depth);
                }
                yield (i, s) -> p[v.tags[i]].at(v.index.at(i), s);
            }
            case Layout.Coded c -> {
                final Put p = put(c.dictionary, style, depth);
                yield (i, s) -> p.at(c.codes.at(i), s);
            }
            case Layout.Later _ -> throw new IllegalStateException();
        };
    }

    private static Put numbers(Column c, Style style) {
        final DType t = c.type;
        if (t.isBool()) {
            return (i, s) -> s.ascii(c.truth(i) ? "true" : "false");
        }
        if (t.kind == DType.Kind.DATETIME) {
            return (i, s) -> s.ascii(c.whole(i) == Numerals.NAT ? "null" : "\"" + Numerals.date(c.whole(i), t.unit) + "\"");
        }
        if (t.kind == DType.Kind.UINT64) {
            return (i, s) -> s.ascii(Long.toUnsignedString(c.whole(i)));
        }
        if (t.isDiscrete()) {
            return (i, s) -> s.whole(c.whole(i));
        }
        if (t.isComplex()) {
            final String re = "{" + Json.text(style.real == null ? "real" : style.real) + ":";
            final String im = "," + Json.text(style.imag == null ? "imag" : style.imag) + ":";
            return (i, s) -> {
                s.ascii(re);
                real(c.real(i), Json.number(c.real(i)), style, s);
                s.ascii(im);
                real(c.imaginary(i), Json.number(c.imaginary(i)), style, s);
                s.add('}');
            };
        }
        if (t.kind == DType.Kind.FLOAT32) {
            return (i, s) -> real(c.real(i), Json.number((float) c.real(i)), style, s);
        }
        return (i, s) -> real(c.real(i), Json.number(c.real(i)), style, s);
    }
}
