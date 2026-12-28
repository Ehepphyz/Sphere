package com.sphere.core.sheaf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongBinaryOperator;

/**
 * Bytes laid out in a way of their own, as detectors and old programs write them, described in a line:
 * {@code > {"EVNT", run: uint32, skip[4], hits: var[uint16] * {channel: uint12, adc: int12, flags: uint8, time: ?[flags & 1]float32}}}.
 *
 * <p>The description is that of a type, with what is needed to find one's way: the order of the bytes, where the length of a list
 * is said, what is left out. From it a program of {@link Forth} is made that goes through the bytes once and writes each column
 * of the array to an output, and which is compiled when there is much to read. The same description says how to write an array.
 */
final class Packed {

    private Packed() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What there is
    // ------------------------------------------------------------------------------------------------------------------

    private sealed interface Item {
    }

    /** What is read into one output; its name, given when the program is written, and the variable that keeps the last one. */
    private abstract static class Kept {
        String out;
        String variable;
    }

    private static final class Num extends Kept implements Item {
        final Tape.Format format;
        final String word;
        final DType type;

        Num(Tape.Form form, boolean big, String word, DType type) {
            this.format = new Tape.Format(form, big, false, 0);
            this.word = (big && form.bytes > 1 ? "!" : "") + word + "->";
            this.type = type;
        }
    }

    /** A number of some bits, that need not begin at a whole byte. */
    private static final class Bits extends Kept implements Item {
        final int width;
        final boolean signed;
        final boolean big;
        final DType type;

        Bits(int width, boolean signed, boolean big) {
            this.width = width;
            this.signed = signed;
            this.big = big;
            this.type = width == 1 && !signed ? DType.BOOL : width <= 8 ? signed ? DType.INT8 : DType.UINT8 : width <= 16 ? signed ? DType.INT16 : DType.UINT16
                : width <= 32 ? signed ? DType.INT32 : DType.UINT32 : signed ? DType.INT64 : DType.UINT64;
        }
    }

    /** So many of an item, or as many as there are when nothing says how many. */
    private static final class Many extends Kept implements Item {
        final Sum count;
        final Item item;

        Many(Sum count, Item item) {
            this.count = count;
            this.item = item;
        }
    }

    /** A text of so many bytes, or up to a byte of 0. */
    private static final class Text extends Kept implements Item {
        final Sum count;
        final boolean raw;
        String chars;

        Text(Sum count, boolean raw) {
            this.count = count;
            this.raw = raw;
        }
    }

    /** What is in it: without a name it gives nothing. */
    private record Field(String name, Item item) {
    }

    private record Rec(String name, List<Field> fields, boolean tuple) implements Item {
        List<Field> kept() {
            return fields.stream().filter(f -> f.name != null).toList();
        }
    }

    private static final class Maybe extends Kept implements Item {
        final Sum given;
        final Item item;

        Maybe(Sum given, Item item) {
            this.given = given;
            this.item = item;
        }
    }

    /** One of several, after a number; the one without a number is for all others. */
    private static final class Either extends Kept implements Item {
        final Sum tag;
        final List<Long> tags;
        final List<Item> items;
        String index;

        Either(Sum tag, List<Long> tags, List<Item> items) {
            this.tag = tag;
            this.tags = tags;
            this.items = items;
        }
    }

    private static final class Block extends Kept implements Item {
        final Sum bytes;
        final Item item;

        Block(Sum bytes, Item item) {
            this.bytes = bytes;
            this.item = item;
        }
    }

    private record Skip(Sum bytes) implements Item {
    }

    private record Align(int to) implements Item {
    }

    private record Magic(byte[] text) implements Item {
    }

    /** A number that is computed from others when it is needed. */
    private sealed interface Sum {
    }

    private record Fixed(long value) implements Sum {
    }

    /** One that is read there and then. */
    private record Now(Num num) implements Sum {
    }

    /** One that was read before. */
    private record Before(String name, int at) implements Sum {
    }

    private record Calc(String op, Sum a, Sum b) implements Sum {
    }

    /** The operations, the weakest first, with what they are for the machine. */
    private static final String[][] LEVELS = {{"|"}, {"^"}, {"&"}, {"==", "!=", "<=", ">=", "<", ">"}, {"<<", ">>"}, {"+", "-"}, {"*", "/", "%"}};
    private static final Map<String, String> WORDS = Map.ofEntries(Map.entry("|", "or"), Map.entry("^", "xor"), Map.entry("&", "and"), Map.entry("==", "="),
        Map.entry("!=", "<>"), Map.entry("<=", "<="), Map.entry(">=", ">="), Map.entry("<", "<"), Map.entry(">", ">"), Map.entry("<<", "lshift"),
        Map.entry(">>", "rshift"), Map.entry("+", "+"), Map.entry("-", "-"), Map.entry("*", "*"), Map.entry("/", "/"), Map.entry("%", "mod"));
    private static final Map<String, LongBinaryOperator> DO = Map.ofEntries(Map.entry("|", (a, b) -> a | b), Map.entry("^", (a, b) -> a ^ b),
        Map.entry("&", (a, b) -> a & b), Map.entry("==", (a, b) -> a == b ? -1 : 0), Map.entry("!=", (a, b) -> a != b ? -1 : 0),
        Map.entry("<=", (a, b) -> a <= b ? -1 : 0), Map.entry(">=", (a, b) -> a >= b ? -1 : 0), Map.entry("<", (a, b) -> a < b ? -1 : 0),
        Map.entry(">", (a, b) -> a > b ? -1 : 0), Map.entry("<<", (a, b) -> a << b), Map.entry(">>", (a, b) -> a >> b), Map.entry("+", Long::sum),
        Map.entry("-", (a, b) -> a - b), Map.entry("*", (a, b) -> a * b), Map.entry("/", Math::floorDiv), Map.entry("%", Math::floorMod));

    // ------------------------------------------------------------------------------------------------------------------
    // From text
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Reader {
        private final String s;
        private int i;
        private boolean big;
        /** Where what is said of a name begins: it is read again each time it is used. */
        private final Map<String, int[]> names = new HashMap<>();
        private final List<String> open = new ArrayList<>();

        Reader(String s) {
            this.s = s;
        }

        private IllegalArgumentException wrong(String what) {
            return wrong(what, i);
        }

        private IllegalArgumentException wrong(String what, int at) {
            final int from = Math.max(0, at - 30);
            return new IllegalArgumentException("in the description, at character " + (at + 1) + " (" + (from > 0 ? "…" : "") + s.substring(from, Math.min(at, s.length())) + "⟨here⟩"
                + s.substring(Math.min(at, s.length()), Math.min(s.length(), at + 20)) + "): " + what);
        }

        private void blanks() {
            while (i < s.length() && (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == '#')) {
                if (s.charAt(i) == '#') {
                    while (i < s.length() && s.charAt(i) != '\n') {
                        i++;
                    }
                } else {
                    i++;
                }
            }
        }

        private boolean next(String t) {
            blanks();
            if (s.startsWith(t, i)) {
                i += t.length();
                return true;
            }
            return false;
        }

        private void must(String t, String after) {
            if (!next(t)) {
                throw wrong("'" + t + "' is expected " + after);
            }
        }

        private String word() {
            blanks();
            final int from = i;
            while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) {
                i++;
            }
            return s.substring(from, i);
        }

        Item all() {
            // what has a name comes first: hit = {channel: uint8}; var[uint16] * hit
            while (true) {
                final int from = i;
                final String w = word();
                blanks();
                if (w.isEmpty() || !Character.isLetter(w.charAt(0)) || !s.startsWith("=", i) || s.startsWith("==", i)) {
                    i = from;
                    break;
                }
                i++;
                names.put(w, new int[] {i, big ? 1 : 0});
                item();
                must(";", "after what '" + w + "' is");
            }
            final Item x = item();
            blanks();
            if (i < s.length()) {
                throw wrong("the description ends here");
            }
            return x;
        }

        private Item item() {
            blanks();
            final boolean outer = big;
            while (i < s.length() && (s.charAt(i) == '>' || s.charAt(i) == '<')) {
                big = s.charAt(i++) == '>';
                blanks();
            }
            final Item x = plain();
            big = outer;
            return x;
        }

        private Item plain() {
            blanks();
            final int from = i;
            if (i >= s.length()) {
                throw wrong("a type is expected");
            }
            final char c = s.charAt(i);
            if (c == '{') {
                i++;
                return record(null);
            }
            if (c == '(') {
                i++;
                return tuple();
            }
            if (c == '"') {
                return new Magic(quoted());
            }
            if (next("?")) {
                must("[", "after '?', and in it what says whether there is a value, as in ?[uint8] int32");
                final Sum given = inside("whether there is a value");
                return new Maybe(given, item());
            }
            final String w = word();
            if (w.isEmpty()) {
                throw wrong("a type is expected");
            }
            if (Character.isDigit(w.charAt(0))) {
                i = from;
                return times(one());
            }
            switch (w) {
                case "var" -> {
                    final Sum count = next("[") ? inside("how many there are") : null;
                    return times(count);
                }
                case "string", "bytes" -> {
                    must("[", "after '" + w + "', and in it the number of bytes, as in " + w + "[uint8], or nothing for one that ends with a byte of 0");
                    return new Text(next("]") ? null : inside("the number of bytes"), w.equals("bytes"));
                }
                case "skip" -> {
                    must("[", "after 'skip', and in it a number of bytes");
                    return new Skip(inside("how many bytes are left out"));
                }
                case "align" -> {
                    must("[", "after 'align', and in it a number of bytes");
                    final Sum to = inside("of how many bytes the place is a multiple");
                    if (!(to instanceof Fixed f) || f.value < 1 || f.value > 1 << 20) {
                        throw wrong("'align' takes a number of bytes, as 4 or 8", from);
                    }
                    return new Align((int) f.value);
                }
                case "block" -> {
                    must("[", "after 'block', and in it a number of bytes");
                    final Sum bytes = inside("how many bytes it has");
                    return new Block(bytes, item());
                }
                case "union" -> {
                    return union();
                }
                default -> {
                    return named(w, from);
                }
            }
        }

        private Item named(String w, int from) {
            blanks();
            final Item number = number(w, big);
            if (number != null) {
                return number;
            }
            if (next("{")) {
                return record(w);
            }
            if (names.containsKey(w)) {
                if (open.contains(w)) {
                    throw wrong("'" + w + "' is in itself", from);
                }
                final int back = i;
                final boolean outer = big;
                final int[] at = names.get(w);
                i = at[0];
                big = big || at[1] == 1;
                open.add(w);
                final Item x = item();
                open.remove(w);
                i = back;
                big = outer;
                return x instanceof Rec r && r.name == null && !r.tuple ? new Rec(w, r.fields, false) : x;
            }
            // so many as a number that was read before
            blanks();
            if (i < s.length() && "*.".indexOf(s.charAt(i)) >= 0) {
                i = from;
                return times(one());
            }
            if (i < s.length() && "/%+-&|^=!<>".indexOf(s.charAt(i)) >= 0) {
                throw wrong("a sum that says how many there are goes between brackets, as in var[" + w + " + 1] * uint8", from);
            }
            throw wrong("'" + w + "' is no type: there are bool, int8 to int64, uint8 to uint64 (any number of bits), float16, float32, float64, varint, zigzag, string[..], bytes[..], "
                + "{..}, (..), 3 * .., var[..] * .., ?[..] .., union[..]{..}, block[..] .., skip[..], align[..] and \"text\"", from);
        }

        /** The rest of a list, once it is known how long it is. */
        private Item times(Sum count) {
            must("*", "between the length of a list and what is in it");
            final Item x = item();
            if (x instanceof Magic || x instanceof Skip || x instanceof Align) {
                throw wrong("a list of what gives nothing");
            }
            return new Many(count, x);
        }

        private static Item number(String w, boolean big) {
            switch (w) {
                case "bool" -> {
                    return new Num(Tape.Form.BOOL, big, "?", DType.BOOL);
                }
                case "float16" -> {
                    return new Num(Tape.Form.FLOAT16, big, "e", DType.FLOAT16);
                }
                case "float32" -> {
                    return new Num(Tape.Form.FLOAT32, big, "f", DType.FLOAT32);
                }
                case "float64" -> {
                    return new Num(Tape.Form.FLOAT64, big, "d", DType.FLOAT64);
                }
                case "varint" -> {
                    return new Num(Tape.Form.VARINT, false, "varint", DType.UINT64);
                }
                case "zigzag" -> {
                    return new Num(Tape.Form.ZIGZAG, false, "zigzag", DType.INT64);
                }
                default -> {
                }
            }
            if (!w.matches("u?int[1-9][0-9]?")) {
                return null;
            }
            final boolean signed = w.charAt(0) == 'i';
            final int bits = Integer.parseInt(w.substring(signed ? 3 : 4));
            return switch (bits) {
                case 8 -> new Num(signed ? Tape.Form.INT8 : Tape.Form.UINT8, big, signed ? "b" : "B", signed ? DType.INT8 : DType.UINT8);
                case 16 -> new Num(signed ? Tape.Form.INT16 : Tape.Form.UINT16, big, signed ? "h" : "H", signed ? DType.INT16 : DType.UINT16);
                case 32 -> new Num(signed ? Tape.Form.INT32 : Tape.Form.UINT32, big, signed ? "i" : "I", signed ? DType.INT32 : DType.UINT32);
                case 64 -> new Num(signed ? Tape.Form.INT64 : Tape.Form.UINT64, big, signed ? "q" : "Q", signed ? DType.INT64 : DType.UINT64);
                default -> bits < 64 ? new Bits(bits, signed, big) : null;
            };
        }

        private Item record(String name) {
            final List<Field> all = new ArrayList<>();
            final Set<String> seen = new HashSet<>();
            while (!next("}")) {
                blanks();
                final int from = i;
                String n = null;
                if (i < s.length() && s.charAt(i) == '"') {
                    n = new String(quoted(), StandardCharsets.UTF_8);
                } else {
                    n = word();
                }
                if (!n.isEmpty() && next(":")) {
                    if (!n.equals("_") && !seen.add(n)) {
                        throw wrong("there is a field '" + n + "' already", from);
                    }
                    final Item x = item();
                    all.add(new Field(n.equals("_") || x instanceof Magic || x instanceof Skip || x instanceof Align ? null : n, x));
                } else {
                    i = from;
                    final Item x = item();
                    if (!(x instanceof Magic || x instanceof Skip || x instanceof Align)) {
                        throw wrong("a field has a name and a type: name: type (only \"text\", skip[..] and align[..] have none)", from);
                    }
                    all.add(new Field(null, x));
                }
                if (!next(",")) {
                    must("}", "at the end of the fields");
                    break;
                }
            }
            return new Rec(name, all, false);
        }

        private Item tuple() {
            final List<Field> all = new ArrayList<>();
            int k = 0;
            while (!next(")")) {
                final Item x = item();
                all.add(new Field(x instanceof Magic || x instanceof Skip || x instanceof Align ? null : String.valueOf(k++), x));
                if (!next(",")) {
                    must(")", "at the end of the fields");
                    break;
                }
            }
            return new Rec(null, all, true);
        }

        private Item union() {
            must("[", "after 'union', and in it what says which one it is");
            final Sum tag = inside("which one it is");
            must("{", "before the numbers and what they stand for, as in union[uint8]{1: int32, 2: float64}");
            final List<Long> tags = new ArrayList<>();
            final List<Item> items = new ArrayList<>();
            while (!next("}")) {
                blanks();
                final int from = i;
                if (next("_")) {
                    tags.add(null);
                } else if (sum(0) instanceof Fixed f) {
                    tags.add(f.value);
                } else {
                    throw wrong("a number is expected, or _ for all others", from);
                }
                if (tags.indexOf(tags.getLast()) < tags.size() - 1) {
                    throw wrong("this one is there already", from);
                }
                must(":", "after a number of a union");
                items.add(item());
                if (!next(",")) {
                    must("}", "at the end of a union");
                    break;
                }
            }
            if (items.isEmpty()) {
                throw wrong("a union has at least one type");
            }
            return new Either(tag, tags, items);
        }

        /** What is between brackets, of which the first was read. */
        private Sum inside(String what) {
            final Sum x = sum(0);
            must("]", "after " + what);
            return x;
        }

        private Sum sum(int level) {
            if (level == LEVELS.length) {
                return one();
            }
            Sum a = sum(level + 1);
            while (true) {
                blanks();
                String op = null;
                for (String o : LEVELS[level]) {
                    if (s.startsWith(o, i) && !(o.length() == 1 && "<>".contains(o) && s.startsWith(o + o, i))) {
                        op = o;
                        break;
                    }
                }
                if (op == null) {
                    return a;
                }
                i += op.length();
                final Sum b = sum(level + 1);
                a = a instanceof Fixed x && b instanceof Fixed y && !((op.equals("/") || op.equals("%")) && y.value == 0) ? new Fixed(DO.get(op).applyAsLong(x.value, y.value)) : new Calc(op, a, b);
            }
        }

        private Sum one() {
            blanks();
            final int from = i;
            if (next("(")) {
                final Sum x = sum(0);
                must(")", "after a sum");
                return x;
            }
            if (next("-")) {
                return one() instanceof Fixed f ? new Fixed(-f.value) : fail("a minus is for a number", from);
            }
            boolean order = big;
            if (i < s.length() && (s.charAt(i) == '>' || s.charAt(i) == '<')) {
                order = s.charAt(i++) == '>';
            }
            if (i < s.length() && s.charAt(i) == '\'' && i + 2 < s.length() && s.charAt(i + 2) == '\'') {
                i += 3;
                return new Fixed(s.charAt(i - 2));
            }
            String w = word();
            if (w.isEmpty()) {
                return fail("a number is expected, or the name of one that comes before", from);
            }
            if (Character.isDigit(w.charAt(0))) {
                try {
                    return new Fixed(w.startsWith("0x") || w.startsWith("0X") ? Long.parseUnsignedLong(w.substring(2), 16) : w.startsWith("0b") ? Long.parseUnsignedLong(w.substring(2), 2)
                        : Long.parseLong(w.replace("_", "")));
                } catch (NumberFormatException e) {
                    return fail("'" + w + "' is not a number", from);
                }
            }
            final Item number = number(w, order);
            if (number instanceof Num n) {
                return n.format.form().real ? fail("a real number does not count", from) : new Now(n);
            }
            if (number != null) {
                return fail("a number that counts has whole bytes", from);
            }
            while (i < s.length() && s.charAt(i) == '.') {
                i++;
                w += "." + word();
            }
            return new Before(w, from);
        }

        private Sum fail(String what, int at) {
            throw wrong(what, at);
        }

        private byte[] quoted() {
            final java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            final int from = i++;
            while (i < s.length() && s.charAt(i) != '"') {
                int c = s.codePointAt(i);
                i += Character.charCount(c);
                if (c == '\\' && i < s.length()) {
                    c = s.charAt(i++);
                    if (c == 'x' && i + 2 <= s.length() && s.substring(i, i + 2).matches("[0-9a-fA-F]{2}")) {
                        b.write(Integer.parseInt(s.substring(i, i + 2), 16));
                        i += 2;
                        continue;
                    }
                    c = switch (c) {
                        case 'n' -> '\n';
                        case 'r' -> '\r';
                        case 't' -> '\t';
                        case '0' -> 0;
                        default -> c;
                    };
                }
                b.writeBytes(Character.toString(c).getBytes(StandardCharsets.UTF_8));
            }
            if (i >= s.length()) {
                throw wrong("a text that begins here has no end", from);
            }
            i++;
            return b.toByteArray();
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // To a program
    // ------------------------------------------------------------------------------------------------------------------

    /** Writes the program that reads what a description says. */
    private static final class Writer {
        private static final String X = "data";
        private final Reader from;
        private final StringBuilder head = new StringBuilder("input " + X + "\n");
        private final StringBuilder words = new StringBuilder();
        private final StringBuilder first = new StringBuilder();
        private final Set<String> names = new HashSet<>();
        /** The fields read so far of the records that are open. */
        private final List<Map<String, Item>> before = new ArrayList<>();
        /** The variables with the ends of the blocks that are open. */
        private final List<String> ends = new ArrayList<>();
        /** Numbers that are needed later: found by a first way through. */
        private final Set<Item> needed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        private final List<byte[]> magic = new ArrayList<>();
        private boolean looking;
        String count;

        Writer(Reader from) {
            this.from = from;
        }

        String program(Item x) {
            looking = true;
            code(x, "", true);
            looking = false;
            names.clear();
            head.setLength(("input " + X + "\n").length());
            words.setLength(0);
            first.setLength(0);
            final String body = code(x, "", true);
            return head + words.toString() + first + body + "\n";
        }

        private String fresh(String path, String after) {
            String s = (path.isEmpty() ? "all" : path).replaceAll("\\s", "_") + after;
            while (!names.add(s)) {
                s += "'";
            }
            return s;
        }

        private String output(String path, String after, DType t) {
            final String s = fresh("&" + path, after);
            head.append("output ").append(s).append(' ').append(t.name()).append('\n');
            return s;
        }

        private String variable(String path, String after) {
            final String s = fresh("%" + path, after);
            head.append("variable ").append(s).append('\n');
            return s;
        }

        private Item found(Before b) {
            final String[] parts = b.name.split("\\.");
            for (int k = before.size() - 1; k >= 0; k--) {
                Item x = before.get(k).get(parts[0]);
                for (int i = 1; i < parts.length && x != null; i++) {
                    final String part = parts[i];
                    x = x instanceof Rec r ? r.fields.stream().filter(f -> part.equals(f.name)).map(Field::item).findFirst().orElse(null) : null;
                }
                if (x != null) {
                    if (!(x instanceof Bits) && !(x instanceof Num n && !n.format.form().real)) {
                        throw from.wrong("'" + b.name + "' is no integer", b.at);
                    }
                    return x;
                }
            }
            throw from.wrong("'" + b.name + "' does not come before", b.at);
        }

        private String sum(Sum s) {
            return switch (s) {
                case Fixed f -> Long.toString(f.value);
                case Now n -> X + " " + n.num.word + " stack";
                case Before b -> {
                    final Item x = found(b);
                    needed.add(x);
                    yield ((Kept) x).variable + " @";
                }
                case Calc c -> sum(c.a) + " " + sum(c.b) + " " + WORDS.get(c.op);
            };
        }

        /** How many there are, not fewer than none. */
        private String count(Sum s) {
            return s instanceof Fixed f ? Long.toString(Math.max(0, f.value)) : s instanceof Now n && n.num.word.matches("!?[?BHI]->") ? sum(s) : sum(s) + " 0 max";
        }

        /** The number of bytes that come still before what is read ends. */
        private String left() {
            return (ends.isEmpty() ? X + " len" : ends.getLast() + " @") + " " + X + " pos -";
        }

        private String code(Item x, String path, boolean top) {
            return switch (x) {
                case Num n -> number(n, path);
                case Bits b -> {
                    if (b.width % 8 != 0) {
                        throw from.wrong("a number of " + b.width + " bits stands between others in a record, or in a list");
                    }
                    b.out = output(path, "", b.type);
                    keep(b, path);
                    yield X + (b.big ? " !" : " ") + b.width + "bit-> stack " + signed(b) + kept(b);
                }
                case Many m -> many(m, path, top);
                case Text t -> text(t, path);
                case Rec r -> record(r, path);
                case Maybe m -> {
                    m.out = output(path, "?", DType.INT64);
                    m.variable = variable(path, "#");
                    yield sum(m.given) + " if " + m.variable + " @ " + m.out + " <- stack 1 " + m.variable + " +! " + code(m.item, path, false) + " else -1 " + m.out + " <- stack then";
                }
                case Either e -> either(e, path);
                case Block b -> {
                    b.variable = variable(path, "]");
                    final String start = X + " pos";
                    final String bytes = count(b.bytes);
                    ends.add(b.variable);
                    final String inside = code(b.item, path, false);
                    ends.removeLast();
                    // the number of bytes is that after the number itself
                    yield bytes + " " + start + " + " + b.variable + " ! " + inside + " " + b.variable + " @ " + X + " pos - dup 0 < if halt then " + X + " skip";
                }
                case Skip k -> count(k.bytes) + " " + X + " skip";
                case Align a -> a.to == 1 ? "" : X + " pos negate " + a.to + " mod " + X + " skip";
                case Magic m -> {
                    magic.add(m.text);
                    yield X + " enumonly " + string(m.text) + " drop";
                }
            };
        }

        private static String string(byte[] b) {
            final StringBuilder sb = new StringBuilder("s\\\" ");
            for (byte c : b) {
                sb.append(c == '"' || c == '\\' ? "\\" + (char) c : c >= 32 && c < 127 ? String.valueOf((char) c) : String.format("\\x%02x", c & 0xff));
            }
            return sb.append('"').toString();
        }

        private void keep(Kept k, String path) {
            k.variable = looking || needed.contains((Item) k) ? variable(path, "") : null;
        }

        /** A number on the stack goes to its output, and to its variable if there is one. */
        private static String kept(Kept k) {
            return (k.variable == null ? "" : "dup " + k.variable + " ! ") + k.out + " <- stack";
        }

        private static String signed(Bits b) {
            return !b.signed || b.width == 64 ? "" : "dup " + (1L << b.width - 1) + " and 1 lshift - ";
        }

        private String number(Num n, String path) {
            n.out = output(path, "", n.type);
            if (n.format.form().real) {
                return X + " " + n.word + " " + n.out;
            }
            keep(n, path);
            return n.variable == null ? X + " " + n.word + " " + n.out : X + " " + n.word + " stack " + kept(n);
        }

        private String record(Rec r, String path) {
            before.add(new HashMap<>());
            final StringBuilder sb = new StringBuilder();
            for (int k = 0; k < r.fields.size(); k++) {
                final Field f = r.fields.get(k);
                if (f.item instanceof Bits) {
                    k = bits(r, k, path, sb);
                    continue;
                }
                sb.append(code(f.item, inside(path, f), false)).append(' ');
                if (f.name != null) {
                    before.getLast().put(f.name, f.item);
                }
            }
            before.removeLast();
            return sb.toString().strip();
        }

        private static String inside(String path, Field f) {
            final String name = f.name == null ? "_" : f.name;
            return path.isEmpty() ? name : path + "." + name;
        }

        /** Numbers that share bytes are read together and taken apart on the stack. The last of them is given. */
        private int bits(Rec r, int first, String path, StringBuilder sb) {
            int last = first;
            int all = 0;
            int sum = 0;
            int k0 = first;
            for (int k = first; k < r.fields.size(); k++) {
                final int w = width(r.fields.get(k).item);
                if (w == 0 || sum > 0 && sum % 8 == 0 && !(r.fields.get(k).item instanceof Bits)) {
                    break;
                }
                sum += w;
                k0 = k;
                if (sum > 64) {
                    break;
                }
                if (sum % 8 == 0) {
                    all = sum;
                    last = k;
                }
            }
            if (all == 0) {
                throw from.wrong("the numbers from '" + inside(path, r.fields.get(first)) + "' to '" + inside(path, r.fields.get(k0)) + "' have " + sum
                    + " bits together: they fill whole bytes, 64 bits at most (_: uint3 stands for three that are left out)");
            }
            final boolean big = ((Bits) r.fields.get(first).item).big;
            sb.append(X).append(big ? " !" : " ").append(all).append("bit-> stack ");
            int at = 0;
            for (int k = first; k <= last; k++) {
                final Field f = r.fields.get(k);
                final int w = width(f.item);
                final int shift = big ? all - at - w : at;
                at += w;
                if (f.name == null) {
                    continue;
                }
                final Kept x = (Kept) f.item;
                final String where = inside(path, f);
                x.out = output(where, "", f.item instanceof Bits b ? b.type : ((Num) f.item).type);
                keep(x, where);
                final boolean rest = r.fields.subList(k + 1, last + 1).stream().anyMatch(g -> g.name != null);
                sb.append(rest ? "dup " : "").append(shift == 0 ? "" : shift + " rshift ").append(w == 64 || shift + w == all && all < 64 ? "" : (1L << w) - 1 + " and ")
                    .append(f.item instanceof Bits b ? signed(b) : ((Num) f.item).format.form().name().startsWith("INT") ? signed(new Bits(w, true, big)) : "").append(kept(x)).append(' ');
                before.getLast().put(f.name, f.item);
                if (!rest) {
                    return last;
                }
            }
            sb.append("drop ");
            return last;
        }

        private static int width(Item x) {
            return x instanceof Bits b ? b.width : x instanceof Num n && !n.format.form().real && n.format.form().bytes > 0 && n.format.form() != Tape.Form.BOOL ? 8 * n.format.form().bytes : 0;
        }

        private String text(Text t, String path) {
            t.out = output(path, "|", DType.INT32);
            t.chars = output(path, "", DType.UINT8);
            first.append("0 ").append(t.out).append(" <- stack\n");
            if (t.count == null) {
                return "begin " + X + " B-> stack dup while " + t.chars + " <- stack repeat drop " + t.chars + " len " + t.out + " <- stack";
            }
            return count(t.count) + " dup " + t.out + " +<- stack " + X + " #B-> " + t.chars;
        }

        private String many(Many m, String path, boolean top) {
            String all = "";
            if (top) {
                // the only one: how many there are is all there is to say
                count = variable(path, "#");
                m.variable = count;
            } else if (!(m.count instanceof Fixed)) {
                m.out = output(path, "|", DType.INT32);
                first.append("0 ").append(m.out).append(" <- stack\n");
                all = "dup " + m.out + " +<- stack ";
            }
            final boolean number = m.item instanceof Num || m.item instanceof Bits;
            if (number) {
                final Kept x = (Kept) m.item;
                x.out = output(path, "", m.item instanceof Num n ? n.type : ((Bits) m.item).type);
                final String word = m.item instanceof Num n ? n.word : (((Bits) m.item).big ? "!" : "") + ((Bits) m.item).width + "bit->";
                final int size = m.item instanceof Num n ? 8 * n.format.form().bytes : ((Bits) m.item).width;
                if (m.count == null && size % 8 != 0) {
                    throw from.wrong("how many numbers of " + size + " bits there are has to be said");
                }
                final String there = size == 0 ? "" : size % 8 == 0 ? left() + (size == 8 ? "" : " " + size / 8 + " /") : left() + " 8 * " + size + " /";
                final String some = X + " #" + word + " " + x.out;
                if (m.count == null && size > 0) {
                    // what is left when they do not fill it is found by reading one more
                    return there + " " + (top ? "dup " + count + " ! " : all) + some + (size == 8 ? "" : " " + left() + " if 1 " + some + " then");
                }
                if (m.count != null && !top) {
                    return count(m.count) + " " + all + some;
                }
                if (m.count != null && size > 0) {
                    return count(m.count) + " dup " + there + " min dup " + count + " ! " + some + " " + count + " @ > if 1 " + some + " then";
                }
            }
            String one = number ? X + " " + (m.item instanceof Num n ? n.word : "") + " " + ((Kept) m.item).out : code(m.item, path, false);
            final long size = number ? 0 : size(m.item);
            if (top && size > 0) {
                // the machine reads such a loop column by column
                final String there = left() + " " + size + " /";
                final String all1 = " dup " + count + " ! 0 do " + one + " loop ";
                return m.count == null ? there + all1 + left() + " if " + one + " then" : count(m.count) + " dup " + there + " min" + all1 + count + " @ > if " + one + " then";
            }
            if (size <= 0 && !number && one.length() > 60) {
                final String word = fresh("read" + (path.isEmpty() ? "" : "-" + path), "");
                words.append(": ").append(word).append(' ').append(one).append(" ;\n");
                one = word;
            }
            if (m.count != null && !top) {
                return count(m.count) + " " + all + "0 do " + one + " loop";
            }
            if (m.count != null) {
                return count(m.count) + " 0 do " + one + " 1 " + count + " +! loop";
            }
            if (top) {
                return "begin " + X + " end 0= while " + one + " 1 " + count + " +! repeat";
            }
            return "0 begin " + left() + " 0 > while " + one + " 1+ repeat " + m.out + " +<- stack";
        }

        /** The bytes of what only takes numbers apart and is as long every time; less than 0 for anything else. */
        private static long size(Item x) {
            return switch (x) {
                case Num n -> n.variable != null || n.format.form().bytes == 0 ? -1 : n.format.form().bytes;
                case Skip k -> k.bytes instanceof Fixed f && f.value >= 0 && f.value < 1 << 20 ? f.value : -1;
                case Align a -> a.to == 1 ? 0 : -1;
                case Rec r -> {
                    long all = 0;
                    for (Field f : r.fields) {
                        final long n = size(f.item);
                        all = n < 0 || all < 0 ? -1 : all + n;
                    }
                    yield all;
                }
                default -> -1;
            };
        }

        private String either(Either e, String path) {
            e.out = output(path, "@", DType.INT8);
            e.index = output(path, "#", DType.INT64);
            final StringBuilder sb = new StringBuilder(sum(e.tag)).append(" case ");
            String other = "halt";
            for (int k = 0; k < e.items.size(); k++) {
                final String n = variable(path + "@" + k, "#");
                final String one = k + " " + e.out + " <- stack " + n + " @ " + e.index + " <- stack 1 " + n + " +! " + code(e.items.get(k), path + "@" + k, false);
                if (e.tags.get(k) == null) {
                    other = one;
                } else {
                    sb.append(e.tags.get(k)).append(" of ").append(one).append(" endof ");
                }
            }
            return sb.append(other).append(" endcase").toString();
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // To an array
    // ------------------------------------------------------------------------------------------------------------------

    /** What a description says, with the program that reads it. */
    private record Plan(Item item, String program, String count, List<byte[]> magic) {
    }

    private static final Map<String, Plan> PLANS = java.util.Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Plan> e) {
            return size() > 50;
        }
    });

    private static Plan plan(String description) {
        final Plan known = PLANS.get(description);
        if (known != null) {
            return known;
        }
        final Reader r = new Reader(description);
        final Item x = r.all();
        if (x instanceof Magic || x instanceof Skip || x instanceof Align) {
            throw new IllegalArgumentException("the description says nothing that makes an array");
        }
        final Writer w = new Writer(r);
        final String program = w.program(x);
        final Plan p = new Plan(x, program, w.count, List.copyOf(w.magic));
        PLANS.put(description, p);
        return p;
    }

    /** The program for a description. */
    static String program(String description) {
        return Forth.cached(plan(description).program).tidy();
    }

    /** An array from bytes, or a file of them, from a place on. With {@code partial} what is there of the last element is left out. */
    static Sheaf read(Object source, String description, long offset, boolean partial) {
        final Plan p = plan(description);
        try (Machine m = Forth.cached(p.program).machine()) {
            m.begin(Map.of(Writer.X, source));
            if (offset != 0 && !m.inputs[0].skip(offset)) {
                throw new IllegalArgumentException("there are only " + m.inputs[0].length() + " bytes, offset is " + offset);
            }
            int count = 1;
            try {
                m.resume();
            } catch (Forth.Stopped e) {
                final long at = m.position(Writer.X);
                final boolean ended = switch (e.reason()) {
                    case READ_BEYOND, SKIP_BEYOND -> true;
                    case ENUMERATION_MISSING -> begun(p.magic, m.inputs[0]);
                    default -> false;
                };
                if (!partial || p.count == null || !ended) {
                    throw new IllegalArgumentException(said(e, m, at) + (p.count == null ? "" : " (in element " + m.variable(p.count) + (partial ? "" : "; partial=True gives those before") + ")"), e);
                }
            }
            if (p.count != null) {
                count = Math.toIntExact(m.variable(p.count));
            }
            final Map<String, Column> out = m.outputs();
            final Layout x = p.count != null ? items((Many) p.item, count, out) : made(p.item, count, out);
            final Sheaf s = p.count != null ? Sheaf.of(x) : Sheaf.of(x).row(0);
            final String wrong = s.invalid();
            if (wrong != null) {
                throw new IllegalArgumentException("what the bytes say is no array: " + wrong + (wrong.contains("UTF-8") ? " (bytes[..] takes texts as they are)" : ""));
            }
            return s;
        }
    }

    /** Whether the last bytes are the beginning of a text that has to be there. */
    private static boolean begun(List<byte[]> magic, Tape.In x) {
        final int n = (int) Math.min(x.left(), 1 << 20);
        return magic.stream().anyMatch(b -> {
            boolean yes = n < b.length;
            for (int i = 0; i < n && yes; i++) {
                yes = x.peek(i) == (b[i] & 0xff);
            }
            return yes;
        });
    }

    private static String said(Forth.Stopped e, Machine m, long at) {
        final String step = m.next();
        final String name = step == null || !step.contains("&") ? "" : step.replaceAll(".*&(\\S*?)[|?#@']*( .*)?$", "$1");
        final String what = name.isEmpty() ? "" : ", at '" + name + "'";
        return switch (e.reason()) {
            case READ_BEYOND, SKIP_BEYOND -> "the bytes end too soon: " + m.inputs[0].left() + " are left from byte " + at + " on, which is less than what comes there" + what;
            case ENUMERATION_MISSING -> "at byte " + at + " there is not what the description says: " + step.replaceFirst(".*enumonly s\\\\?\"", "\"");
            case HALT -> "at byte " + at + " there is a number no type of the union has, or more in a block than it has bytes";
            default -> "at byte " + at + ": " + e.getMessage();
        };
    }

    private static Layout made(Item x, int n, Map<String, Column> out) {
        return switch (x) {
            case Num a -> new Layout.Numbers(out.get(a.out).slice(0, n));
            case Bits b -> new Layout.Numbers(out.get(b.out).slice(0, n));
            case Many m -> {
                if (m.count instanceof Fixed f) {
                    final int each = (int) Math.max(0, f.value);
                    yield new Layout.Lists(Spans.regular(n, each), items(m, Math.multiplyExact(n, each), out));
                }
                final int[] ends = Arrays.copyOf(out.get(m.out).ints(), n + 1);
                yield new Layout.Lists(Spans.offsets(ends), items(m, ends[n], out));
            }
            case Text t -> {
                final int[] ends = Arrays.copyOf(out.get(t.out).ints(), n + 1);
                final Column c = out.get(t.chars).slice(0, ends[n]);
                Spans s = Spans.offsets(ends);
                if (t.count instanceof Fixed && !t.raw) {
                    // a field of fixed length ends with its first 0
                    final byte[] b = Bytes.of(c);
                    final int[] hi = new int[n];
                    for (int i = 0; i < n; i++) {
                        hi[i] = ends[i];
                        while (hi[i] < ends[i + 1] && b[hi[i]] != 0) {
                            hi[i]++;
                        }
                    }
                    s = Spans.ranges(Arrays.copyOf(ends, n), hi);
                }
                yield new Layout.Text(s, c, t.raw, Meta.NONE);
            }
            case Rec r -> {
                final List<Field> kept = r.kept();
                yield new Layout.Fields(r.tuple ? null : kept.stream().map(Field::name).toList(), kept.stream().map(f -> made(f.item, n, out)).toList(), n,
                    r.name == null ? Meta.NONE : Meta.named(r.name));
            }
            case Maybe m -> {
                final Index at = Index.of(out.get(m.out).slice(0, n).ints());
                yield Layout.options(at, made(m.item, (int) Arrays.stream(at.array()).filter(i -> i >= 0).count(), out));
            }
            case Either e -> {
                final byte[] tags = Bytes.of(out.get(e.out).slice(0, n));
                final int[] each = new int[e.items.size()];
                for (byte t : tags) {
                    each[t]++;
                }
                final List<Layout> all = new ArrayList<>();
                for (int k = 0; k < each.length; k++) {
                    all.add(made(e.items.get(k), each[k], out));
                }
                final Index at = Index.of(out.get(e.index).slice(0, n).ints());
                final long types = all.stream().map(Layout::type).distinct().count();
                final Layout u = Layout.variants(tags, at, all, Meta.NONE);
                yield types == all.size() ? u : switch (u) {
                    case Layout.Variants v -> Merge.simplify(v);
                    case Layout.Options o when o.content.now() instanceof Layout.Variants v -> Layout.options(o.index, Merge.simplify(v));
                    default -> u;
                };
            }
            case Block b -> made(b.item, n, out);
            case Skip _ -> new Layout.Nothing().take(Index.constant(Index.NOWHERE, n));
            case Align _ -> new Layout.Nothing().take(Index.constant(Index.NOWHERE, n));
            case Magic _ -> new Layout.Nothing().take(Index.constant(Index.NOWHERE, n));
        };
    }

    private static Layout items(Many m, int n, Map<String, Column> out) {
        if (m.item instanceof Bits b && b.signed && b.width < 64) {
            // several at once are read without their sign
            final long[] v = out.get(b.out).slice(0, n).longs().clone();
            for (int i = 0; i < n; i++) {
                v[i] = v[i] << 64 - b.width >> 64 - b.width;
            }
            return new Layout.Numbers(Column.of(DType.INT64, v).cast(b.type));
        }
        return made(m.item, n, out);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Back to bytes
    // ------------------------------------------------------------------------------------------------------------------

    /** Writes arrays as a description says. */
    private static final class Back {
        private byte[] b = new byte[256];
        private int n;
        /** The records that are open, with what is written of them. */
        private final List<Rec> records = new ArrayList<>();
        private final List<Layout.Fields> values = new ArrayList<>();
        private final List<Integer> places = new ArrayList<>();
        private final Map<Either, Map<Layout, Integer>> ways = new java.util.IdentityHashMap<>();
        /** Bits that do not fill a byte yet. */
        private long some;
        private int filled;

        private void room(int more) {
            if (n + more > b.length) {
                b = Arrays.copyOf(b, Math.max(n + more, b.length * 2));
            }
        }

        private void bytes(byte[] a, int from, int k) {
            room(k);
            System.arraycopy(a, from, b, n, k);
            n += k;
        }

        private void zeros(long k) {
            if (k < 0 || k > Integer.MAX_VALUE - 8 - n) {
                throw new IllegalArgumentException("pack: " + k + " bytes to leave out");
            }
            room((int) k);
            Arrays.fill(b, n, n + (int) k, (byte) 0);
            n += (int) k;
        }

        private void whole(long v, int size, boolean big) {
            room(size);
            for (int i = 0; i < size; i++) {
                b[n++] = (byte) (v >>> 8 * (big ? size - 1 - i : i));
            }
        }

        private void varint(long v) {
            long w = v;
            while ((w & ~0x7fL) != 0) {
                whole(w & 0x7f | 0x80, 1, false);
                w >>>= 7;
            }
            whole(w, 1, false);
        }

        private void number(Num x, long v) {
            final Tape.Form f = x.format.form();
            switch (f) {
                case BOOL -> whole(v != 0 ? 1 : 0, 1, false);
                case VARINT -> varint(v);
                case ZIGZAG -> varint(v << 1 ^ v >> 63);
                default -> {
                    if (f.real) {
                        real(x, v);
                        return;
                    }
                    if (f.bytes < 8 && (f.name().startsWith("U") ? v >>> 8 * f.bytes != 0 : v != v << 64 - 8 * f.bytes >> 64 - 8 * f.bytes)) {
                        throw new IllegalArgumentException("pack: " + v + " has no room in " + x.type.name());
                    }
                    whole(v, f.bytes, x.format.big());
                }
            }
        }

        private void real(Num x, double v) {
            switch (x.format.form()) {
                case FLOAT16 -> whole(Float.floatToFloat16((float) v) & 0xffff, 2, x.format.big());
                case FLOAT32 -> whole(Float.floatToRawIntBits((float) v) & 0xffffffffL, 4, x.format.big());
                default -> whole(Double.doubleToRawLongBits(v), 8, x.format.big());
            }
        }

        private void bits(long v, int width, boolean signed, boolean big) {
            if (width < 64 && (signed ? v != v << 64 - width >> 64 - width : v >>> width != 0)) {
                throw new IllegalArgumentException("pack: " + v + " has no room in " + width + " bits");
            }
            for (int i = 0; i < width; i++) {
                final long one = v >>> (big ? width - 1 - i : i) & 1;
                some |= one << (big ? 7 - filled : filled);
                if (++filled == 8) {
                    fill();
                }
            }
        }

        /** Goes on at a whole byte. */
        private void fill() {
            if (filled > 0) {
                whole(some, 1, false);
                some = 0;
                filled = 0;
            }
        }

        private static Column column(Layout x, Item what) {
            if (x.now() instanceof Layout.Numbers a) {
                return a.column;
            }
            throw new IllegalArgumentException("pack: " + x.type().text() + " where the description says a number");
        }

        void item(Item it, Layout given, int i) {
            final Layout x = given.now();
            if (x instanceof Layout.Options o && !(it instanceof Maybe) && (o.index.at(i) >= 0 || !open(it))) {
                if (o.index.at(i) < 0) {
                    throw new IllegalArgumentException("pack: a value is missing, and the description has no place for that (?[..])");
                }
                item(it, o.content, o.index.at(i));
                return;
            }
            if (x instanceof Layout.Coded c) {
                item(it, c.decoded(), i);
                return;
            }
            switch (it) {
                case Num a -> {
                    final Column c = column(x, it);
                    if (a.format.form().real) {
                        real(a, c.real(i));
                    } else if (c.type.isFloat()) {
                        throw new IllegalArgumentException("pack: real numbers where the description says " + a.type.name());
                    } else {
                        number(a, c.whole(i));
                    }
                }
                case Bits a -> {
                    bits(column(x, it).whole(i), a.width, a.signed, a.big);
                }
                case Many m -> {
                    if (!(x instanceof Layout.Lists l)) {
                        throw new IllegalArgumentException("pack: " + x.type().text() + " where the description says a list");
                    }
                    final int k = l.spans.length(i);
                    said(m.count, k, "elements in a list");
                    all(m.item, l.content, l.spans.lo(i), k);
                }
                case Text t -> {
                    if (!(x instanceof Layout.Text s)) {
                        throw new IllegalArgumentException("pack: " + x.type().text() + " where the description says a text");
                    }
                    final byte[] a = s.bytes(i);
                    if (t.count instanceof Fixed f && !t.raw && a.length <= f.value) {
                        bytes(a, 0, a.length);
                        zeros(f.value - a.length);
                    } else {
                        said(t.count, a.length, "bytes in a text");
                        bytes(a, 0, a.length);
                        zeros(t.count == null ? 1 : 0);
                    }
                }
                case Rec r -> record(r, x, i);
                case Maybe m -> {
                    final int at = x instanceof Layout.Options o ? o.index.at(i) : i;
                    said(m.given, at < 0 ? 0 : 1, null);
                    if (at >= 0) {
                        item(m.item, x instanceof Layout.Options o ? o.content : x, at);
                    }
                }
                case Either e when x instanceof Layout.Options -> {
                    // a missing value: under the first type that has a place for it
                    final int k = java.util.stream.IntStream.range(0, e.items.size()).filter(j -> open(e.items.get(j)) && e.tags.get(j) != null).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("pack: for the type under _ no number is known"));
                    said(e.tag, e.tags.get(k), "for a type of a union");
                    item(e.items.get(k), x, i);
                }
                case Either e -> {
                    final Layout.Variants v = x instanceof Layout.Variants u ? u : null;
                    final Layout y = v == null ? x : v.contents.get(v.tags[i]);
                    final int at = v == null ? i : v.index.at(i);
                    final int k = ways.computeIfAbsent(e, n -> new java.util.IdentityHashMap<>()).computeIfAbsent(y, n -> way(e, y, v == null ? -1 : v.tags[i]));
                    if (e.tags.get(k) != null) {
                        said(e.tag, e.tags.get(k), "for a type of a union");
                    } else if (e.tag instanceof Now) {
                        throw new IllegalArgumentException("pack: for the type under _ no number is known");
                    }
                    item(e.items.get(k), y, at);
                }
                case Block k -> {
                    final Back inside = new Back();
                    inside.records.addAll(records);
                    inside.values.addAll(values);
                    inside.places.addAll(places);
                    inside.ways.putAll(ways);
                    inside.item(k.item, x, i);
                    inside.fill();
                    said(k.bytes, inside.n, "bytes in a block");
                    bytes(inside.b, 0, inside.n);
                }
                default -> throw new IllegalStateException();
            }
        }

        /** Whether there is a place for a missing value. */
        private static boolean open(Item it) {
            return it instanceof Maybe || it instanceof Block b && open(b.item) || it instanceof Either e && e.items.stream().anyMatch(Back::open);
        }

        /** Which type of a union takes such values: the one in the same place if it does, else the first that is just so, else the first that can. */
        private static int way(Either e, Layout x, int place) {
            if (place >= 0 && place < e.items.size() && fits(e.items.get(place), x, false)) {
                return place;
            }
            for (boolean strict : new boolean[] {true, false}) {
                for (int k = 0; k < e.items.size(); k++) {
                    if (fits(e.items.get(k), x, strict)) {
                        return k;
                    }
                }
            }
            throw new IllegalArgumentException("pack: no type of the union in the description takes " + x.type().text());
        }

        private static boolean fits(Item it, Layout given, boolean strict) {
            final Layout x = given.now();
            if (x instanceof Layout.Options o) {
                return (it instanceof Maybe || !strict) && fits(it instanceof Maybe m ? m.item : it, o.content, strict);
            }
            if (x instanceof Layout.Coded c) {
                return fits(it, c.dictionary, strict);
            }
            return switch (it) {
                case Num a -> x instanceof Layout.Numbers n && fits(a.type, n.column.type, strict);
                case Bits a -> x instanceof Layout.Numbers n && fits(a.type, n.column.type, strict);
                case Many m -> x instanceof Layout.Lists l && (!(m.count instanceof Fixed f) || !strict || l.spans.isRegular() && l.spans.size == f.value) && fits(m.item, l.content, strict);
                case Text t -> x instanceof Layout.Text s && (!strict || s.raw == t.raw);
                case Rec r -> {
                    final List<Field> kept = r.kept();
                    boolean yes = x instanceof Layout.Fields f && f.isTuple() == r.tuple && (kept.size() == f.contents.size() || !strict);
                    for (int k = 0; k < kept.size() && yes; k++) {
                        final Layout.Fields f = (Layout.Fields) x;
                        final int at = r.tuple ? k : f.find(kept.get(k).name);
                        yes = at >= 0 && at < f.contents.size() && fits(kept.get(k).item, f.contents.get(at), strict);
                    }
                    yield yes;
                }
                case Maybe m -> !strict && fits(m.item, x, false);
                case Either e -> x instanceof Layout.Variants v ? v.contents.stream().allMatch(c -> e.items.stream().anyMatch(k -> fits(k, c, strict))) : e.items.stream().anyMatch(k -> fits(k, x, strict));
                case Block b -> fits(b.item, x, strict);
                default -> false;
            };
        }

        private static boolean fits(DType said, DType is, boolean strict) {
            return !strict ? said.isFloat() ? is.isFloat() || is.isInteger() : said.isBool() ? is.isBool() : is.isInteger() || is.isBool()
                : said.isFloat() ? is.isFloat() : said.isBool() ? is.isBool() : is.isInteger();
        }

        private void all(Item it, Layout x, int from, int k) {
            for (int j = 0; j < k; j++) {
                item(it, x, from + j);
            }
            fill();
        }

        private void record(Rec r, Layout x, int i) {
            if (!(x instanceof Layout.Fields f)) {
                throw new IllegalArgumentException("pack: " + x.type().text() + " where the description says a record");
            }
            records.add(r);
            values.add(f);
            places.add(i);
            int k = 0;
            for (Field g : r.fields) {
                if (filled > 0 && !(g.item instanceof Bits) && width(g.item) > 0) {
                    // a number of whole bytes between others
                    final long v = g.name == null ? 0 : column(content(f, r, g, k), g.item).whole(i);
                    final Num a = (Num) g.item;
                    bits(v, 8 * a.format.form().bytes, a.format.form().name().startsWith("INT"), a.format.big());
                    k += g.name == null ? 0 : 1;
                    continue;
                }
                if (g.name != null) {
                    item(g.item, content(f, r, g, k++), i);
                    continue;
                }
                switch (g.item) {
                    case Magic m -> bytes(m.text, 0, m.text.length);
                    case Skip s -> zeros(sum(s.bytes));
                    case Align a -> zeros(Math.floorMod(-n, a.to));
                    case Num a -> zeros(Math.max(1, a.format.form().bytes));
                    case Bits a -> bits(0, a.width, false, a.big);
                    case Many m when m.count instanceof Fixed c && m.item instanceof Num a && a.format.form().bytes > 0 -> zeros(c.value * a.format.form().bytes);
                    case Text t when t.count instanceof Fixed c -> zeros(c.value);
                    default -> throw new IllegalArgumentException("pack: what the description leaves out under _ is not known: give it a name");
                }
            }
            records.removeLast();
            values.removeLast();
            places.removeLast();
        }

        private static int width(Item x) {
            return Writer.width(x);
        }

        private static Layout content(Layout.Fields f, Rec r, Field g, int k) {
            if (r.tuple) {
                if (k >= f.contents.size()) {
                    throw new IllegalArgumentException("pack: the description has more fields than the array");
                }
                return f.contents.get(k);
            }
            final int at = f.find(g.name);
            if (at < 0) {
                throw new IllegalArgumentException("pack: the array has no field '" + g.name + "'");
            }
            return f.contents.get(at);
        }

        /** What a sum is, from what is written already; numbers read there and then are 0. */
        private long sum(Sum s) {
            return switch (s) {
                case Fixed f -> f.value;
                case Now a -> {
                    number(a.num, 0);
                    yield 0;
                }
                case Before p -> before(p);
                case Calc c -> DO.get(c.op).applyAsLong(sum(c.a), sum(c.b));
            };
        }

        private long before(Before p) {
            final String[] parts = p.name.split("\\.");
            for (int k = records.size() - 1; k >= 0; k--) {
                Layout x = values.get(k);
                int i = places.get(k);
                for (String part : parts) {
                    while (x != null && x.now() instanceof Layout.Options o) {
                        i = o.index.at(i);
                        x = i < 0 ? null : o.content;
                    }
                    final int at = x != null && x.now() instanceof Layout.Fields f ? f.find(part) : -1;
                    x = at < 0 ? null : ((Layout.Fields) x.now()).contents.get(at);
                }
                if (x != null && x.now() instanceof Layout.Numbers a) {
                    return a.column.whole(i);
                }
            }
            throw new IllegalArgumentException("pack: the array has no number '" + p.name + "'");
        }

        /** Writes the numbers of a sum so that it is what it has to be, or sees whether it is. */
        private void said(Sum s, long v, String what) {
            if (s == null) {
                return;
            }
            final Num now = read(s);
            if (now == null) {
                final long is = sum(s);
                if (what == null ? is != 0 != (v != 0) : is != v) {
                    throw new IllegalArgumentException(what == null ? "pack: a value is " + (v == 0 ? "missing" : "there") + " where the description says it is " + (v == 0 ? "there" : "missing")
                        : "pack: there are " + v + " " + what + " where the description says " + is);
                }
                return;
            }
            number(now, back(s, v));
        }

        private static Num read(Sum s) {
            return switch (s) {
                case Now a -> a.num;
                case Calc c -> read(c.a) != null ? read(c.a) : read(c.b);
                default -> null;
            };
        }

        /** What a number that is read has to be for the sum to be what is wanted. */
        private long back(Sum s, long v) {
            if (s instanceof Now) {
                return v;
            }
            final Calc c = (Calc) s;
            final boolean left = read(c.a) != null;
            if (left && read(c.b) != null) {
                throw new IllegalArgumentException("pack: two numbers at once cannot be found from their sum");
            }
            final long other = sum(left ? c.b : c.a);
            final Sum in = left ? c.a : c.b;
            final long w = switch (c.op) {
                case "+" -> v - other;
                case "-" -> left ? v + other : other - v;
                case "*" -> other == 0 ? 0 : Math.floorDiv(v, other);
                case "/" -> left ? v * other : v == 0 ? 0 : other / v;
                case "<<" -> left ? v >> other : 0;
                case ">>" -> left ? v << other : 0;
                case "&", "|", "^", "!=" -> v;
                default -> throw new IllegalArgumentException("pack: what is read cannot be found from the result of " + c.op);
            };
            final long got = left ? DO.get(c.op).applyAsLong(w, other) : DO.get(c.op).applyAsLong(other, w);
            if (got != v) {
                throw new IllegalArgumentException("pack: no number makes " + v + " with " + c.op + " " + other);
            }
            return back(in, w);
        }
    }

    /** The bytes of an array as a description says them. */
    static byte[] write(Sheaf x, String description) {
        final Item it = plan(description).item;
        final Back w = new Back();
        if (x.isSingle()) {
            w.item(it, x.layout(), 0);
        } else if (it instanceof Many m) {
            w.said(m.count, x.length(), "elements in the array");
            w.all(m.item, x.layout(), 0, x.length());
        } else if (it instanceof Block || it instanceof Maybe) {
            // the one thing is a list
            w.item(it, new Layout.Lists(Spans.offsets(new int[] {0, x.length()}), x.layout()), 0);
        } else {
            throw new IllegalArgumentException("pack: the description says one thing, and there is an array of " + x.length());
        }
        w.fill();
        return Arrays.copyOf(w.b, w.n);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // For everybody
    // ------------------------------------------------------------------------------------------------------------------

    /** Bytes to read from: a text is the path of a file. */
    static Object source(Object v) throws IOException {
        if (v instanceof String s) {
            final Path p = Formats.of(s);
            if (!Files.isRegularFile(p)) {
                throw new IOException("there is no file " + p + " (bytes are written b'..')");
            }
            return p;
        }
        return v;
    }

    static void define() {
        Catalog.file("unpack", "source, layout, offset=0, partial=False", "An array from bytes, or a file, that are laid out in a way of their own, said in a line: "
            + "> {\"EVNT\", run: uint32, skip[4], hits: var[uint16] * {channel: uint12, adc: int12, flags: uint8, time: ?[flags & 1] float32}}. Before a type > stands for the highest byte first; "
            + "lists are 3 * .., var[uint16] * .. with their length before, n * .. with the number in the field n, var * .. up to the end; texts string[uint8], string[16], string[] up to a 0; numbers "
            + "have any number of bits; union[uint8]{1: .., 2: ..}, block[uint32] .., align[8] and names for parts (hit = {..}; var * hit).",
            c -> read(source(c.value("source")), c.text("layout"), c.whole("offset"), c.flag("partial")));
        Catalog.file("pack", "array, layout, path=None", "The bytes of an array as a line says them, the inverse of unpack; to a file when there is a path.",
            c -> Formats.saved(c, write(c.array("array"), c.text("layout"))));
        def("unpack_program", "layout", "The program of the stack machine (forth) that unpack reads with.", c -> program(c.text("layout")));
        Catalog.file("forth", "source, inputs=None, bits=64, until=None, stack=1048576, depth=16384", "Does a program in the stack language Forth, with words that read numbers from inputs (arrays, "
            + "bytes, or paths of files) and write arrays: a record of its variables, its outputs and what is left on the stack. until names reasons to stop that are no error, as \"read beyond\".", c -> {
                try (Machine m = machine(c)) {
                    final Object u = c.value("until");
                    final List<String> ends = u == null ? List.of() : u instanceof String s ? List.of(s) : c.names("until");
                    m.run(inputs(c), ends.stream().map(Forth.Reason::of).toArray(Forth.Reason[]::new));
                    return result(m);
                }
            });
        Catalog.file("forth_steps", "source, inputs=None, bits=64, limit=100, stack=1048576, depth=16384", "The first steps of a program in Forth, one after another: the word that is done, where it is in the source, "
            + "and the stack after it.", c -> {
                try (Machine m = machine(c)) {
                    m.begin(inputs(c));
                    final List<Object> all = new ArrayList<>();
                    String end = null;
                    for (int i = 0; i < c.integer("limit") && m.isReady() && end == null; i++) {
                        final Map<String, Object> row = new LinkedHashMap<>();
                        final String word = m.next();
                        final String place = m.place().replaceFirst(".*', ", "");
                        row.put("depth", (long) m.depth());
                        try {
                            m.step();
                        } catch (Forth.Stopped e) {
                            end = e.reason().toString();
                        }
                        row.put("word", end == null ? word : word + ": " + end);
                        row.put("place", place);
                        row.put("stack", Arrays.stream(m.stack()).boxed().toList());
                        all.add(row);
                    }
                    return Sheaf.of(all, Type.of("{depth: int64, word: string, place: string, stack: var * int64}"));
                }
            });
        def("forth_listing", "source", "The steps a program in Forth is made of, with how high the stack is before each.", c -> Forth.of(c.text("source")).listing());
    }

    private static void def(String name, String signature, String help, Catalog.Disk body) {
        Catalog.file(name, signature, help, body);
    }

    private static Machine machine(Call c) {
        return Forth.cached(c.text("source"), c.integer("bits"), c.integer("stack"), c.integer("depth")).machine();
    }

    private static Map<String, Object> inputs(Call c) throws IOException {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (c.given("inputs")) {
            for (Map.Entry<String, ?> e : c.map("inputs").entrySet()) {
                out.put(e.getKey(), source(e.getValue()));
            }
        }
        return out;
    }

    /** One record of everything that is left. */
    private static Sheaf result(Machine m) {
        final Map<String, Layout> all = new LinkedHashMap<>();
        m.variables().forEach((k, v) -> all.put(k, new Layout.Numbers(Column.of(v.longValue()))));
        m.outputs().forEach((k, v) -> all.put(k, new Layout.Lists(Spans.offsets(new int[] {0, v.length}), new Layout.Numbers(v))));
        final Column stack = Column.of(m.stack());
        all.put("stack", new Layout.Lists(Spans.offsets(new int[] {0, stack.length}), new Layout.Numbers(stack)));
        if (!m.said().isEmpty()) {
            all.put("said", Layout.strings(List.of(m.said())));
        }
        return Sheaf.single(Layout.record(all, null));
    }
}
