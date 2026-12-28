package com.sphere.core.sheaf;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * A program in a stack language, to take apart bytes whose order is only known when they are read. The words are those of
 * standard Forth for the stack, arithmetic, loops and choices, with others that read numbers of any form from inputs and write
 * them to outputs, which are arrays: {@code 10 0 do data !d-> pt loop} reads ten doubles with their highest byte first.
 *
 * <p>The source is made into steps with jumps between them, once. A {@link Machine} does them one after another, which is good
 * enough for programs that are soon done, that stop on the way or that are looked at step by step. Where one is seen to go
 * round and round, {@link ForthJit} writes it as a class whose stack lies in the registers of the processor, and the machine
 * goes on there, in the middle of the loop. Such code has one way to deal with anything out of the ordinary: it puts everything
 * back where the machine expects it and lets it go on from that very step. So what is said of an error, where a program can be
 * stopped and what it has done until then do not depend on how it was run.
 */
public final class Forth {

    /** Why a program stops before its end. */
    public enum Reason {
        STACK_UNDERFLOW("stack underflow", "it takes more from the stack than there is on it"),
        STACK_OVERFLOW("stack overflow", "the stack may not hold more"),
        RECURSION("recursion depth exceeded", "too many words wait for others to end"),
        READ_BEYOND("read beyond", "the input ends before what is read"),
        SEEK_BEYOND("seek beyond", "the input has no such place"),
        SKIP_BEYOND("skip beyond", "the input has no such place"),
        REWIND_BEYOND("rewind beyond", "the output has not that many numbers"),
        DIVISION_BY_ZERO("division by zero", "there is no number to give"),
        VARINT_TOO_BIG("varint too big", "it has more than 64 bits"),
        TEXT_NUMBER_MISSING("text number missing", "what comes next in the input is not a number"),
        TEXT_NUMBER_TOO_BIG("text number too big", "it has more than 64 bits"),
        QUOTED_STRING_MISSING("quoted string missing", "what comes next in the input is not a text between quotes"),
        ENUMERATION_MISSING("enumeration missing", "none of the words comes next in the input"),
        HALT("user halt", "the program says so");

        final String text;
        final String more;

        Reason(String text, String more) {
            this.text = text;
            this.more = more;
        }

        @Override
        public String toString() {
            return text;
        }

        static Reason of(String text) {
            for (Reason r : values()) {
                if (r.text.equals(text) || r.name().equalsIgnoreCase(text)) {
                    return r;
                }
            }
            throw new IllegalArgumentException("no program stops with '" + text + "': there are " + String.join(", ", Arrays.stream(values()).map(r -> r.text).toList()));
        }
    }

    /** A program that stopped before its end; the machine is as it was before the step that could not be done. */
    public static final class Stopped extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        private final transient Reason reason;

        Stopped(Reason reason, String where) {
            super(reason.text + ", " + where + ": " + reason.more);
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Steps
    // ------------------------------------------------------------------------------------------------------------------

    /** What a machine can do, with how much it takes from the stack and puts there; -1 where that depends on the step. */
    enum Op {
        PUSH(0, 1), SHUFFLE(-1, -1), DEPTH(0, 1),
        ADD(2, 1), SUBTRACT(2, 1), TIMES(2, 1), DIVIDE(2, 1), MODULO(2, 1), DIVMOD(2, 2), LEAST(2, 1), MOST(2, 1),
        INCREASE(1, 1), NEGATE(1, 1), ABSOLUTE(1, 1), INVERT(1, 1), ONES(1, 1),
        AND(2, 1), OR(2, 1), XOR(2, 1), LEFT(2, 1), RIGHT(2, 1),
        EQUAL(2, 1), DIFFERENT(2, 1), LESS(2, 1), LESS_EQUAL(2, 1), GREATER(2, 1), GREATER_EQUAL(2, 1), ZERO(1, 1),
        GET(0, 1), SET(1, 0), RAISE(1, 0),
        JUMP(0, 0), UNLESS(1, 0), OF(1, 0), SELECT(1, 0), DO(2, 0), LOOP(0, 0), PLUS_LOOP(1, 0), INDEX(0, 1),
        CALL(-1, -1), RETURN(0, 0), HALT(0, 0), PAUSE(0, 0),
        SAY(0, 0), PRINT(1, 0), PRINT_ALL(0, 0), NEW_LINE(0, 0),
        READ(-1, -1), WHICH(0, 1), WHICH_ONLY(0, 1), PEEK(0, 1), AHEAD(1, 1), SEEK(1, 0), SKIP(1, 0), BLANKS(0, 0), LENGTH(0, 1),
        POSITION(0, 1), END(0, 1),
        WRITE(1, 0), WRITE_SUM(1, 0), REPEAT(1, 0), COUNT(0, 1), REWIND(1, 0);

        final int in;
        final int out;

        Op(int in, int out) {
            this.in = in;
            this.out = out;
        }
    }

    /**
     * One of them. What {@code a} and {@code b} are depends on it: a step to go to, a variable, an input, an output (-1 for the
     * stack), a word. Around it are {@code loops} loops of its word that count.
     */
    static final class Step {
        Op op;
        int a;
        int b = -1;
        long n;
        /** The numbers a shuffle leaves, the words to look for, the choices, the format of a number, the turns of a loop. */
        Object with;
        final int at;
        final int loops;

        Step(Op op, int at, int loops) {
            this.op = op;
            this.at = at;
            this.loops = loops;
        }

        Tape.Format format() {
            return (Tape.Format) with;
        }

        /** How much it takes from the stack. */
        int in() {
            return switch (op) {
                case SHUFFLE -> a;
                case READ -> format().many() ? 1 : 0;
                default -> op.in;
            };
        }

        /** How much it puts there; -1 when only the numbers say. */
        int out() {
            return switch (op) {
                case SHUFFLE -> ((byte[]) with).length;
                case READ -> b >= 0 && format().form() != Tape.Form.QUOTED ? 0 : format().many() ? -1 : 1;
                default -> op.out;
            };
        }
    }

    /** Values and the steps to go to for them, in rising order. */
    record Choices(long[] values, int[] steps) {
    }

    /** The steps of a word; those of the program itself have no name. */
    static final class Routine {
        final String name;
        final int number;
        final List<Step> list = new ArrayList<>();
        Step[] steps;

        Routine(String name, int number) {
            this.name = name;
            this.number = number;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Words
    // ------------------------------------------------------------------------------------------------------------------

    private static final Map<String, Op> PLAIN = new HashMap<>();
    /** Before and after, a letter for each number, the last one the top. */
    private static final Map<String, String> SHUFFLES = Map.of("dup", "a-aa", "drop", "a-", "swap", "ab-ba", "over", "ab-aba", "rot", "abc-bca",
        "nip", "ab-b", "tuck", "ab-bab");
    /** Words that are often wanted and may be defined otherwise, by others or as shuffles. */
    private static final Map<String, String> EXTRA = new TreeMap<>();
    private static final Set<String> STRUCTURE = Set.of(":", ";", "recurse", "variable", "input", "output", "if", "then", "else", "case", "of", "endof",
        "endcase", "do", "loop", "+loop", "begin", "again", "until", "while", "repeat", "exit", "halt", "pause", "i", "j", "k", "s\"", ".\"", "s\\\"",
        "stack", "enum", "enumonly", "peek", "seek", "skip", "skipws", "end", "pos", "len", "rewind", "<-", "+<-", "!", "+!", "@", "(", ")", "\\",
        "true", "false", "1+", "1-", ".", ".s", "cr");

    static {
        final Object[] plain = {"+", Op.ADD, "-", Op.SUBTRACT, "*", Op.TIMES, "/", Op.DIVIDE, "mod", Op.MODULO, "/mod", Op.DIVMOD, "min", Op.LEAST,
            "max", Op.MOST, "negate", Op.NEGATE, "abs", Op.ABSOLUTE, "invert", Op.INVERT, "and", Op.AND, "or", Op.OR, "xor", Op.XOR,
            "lshift", Op.LEFT, "rshift", Op.RIGHT, "=", Op.EQUAL, "<>", Op.DIFFERENT, "<", Op.LESS, "<=", Op.LESS_EQUAL, ">", Op.GREATER,
            ">=", Op.GREATER_EQUAL, "0=", Op.ZERO};
        for (int i = 0; i < plain.length; i += 2) {
            PLAIN.put((String) plain[i], (Op) plain[i + 1]);
        }
        final String[] extra = {"2dup", "ab-abab", "2drop", "ab-", "2swap", "abcd-cdab", "2over", "abcd-abcdab", "-rot", "abc-cab",
            "0<", "0 <", "0>", "0 >", "0<>", "0= 0=", "2*", "1 lshift", "2/", "1 rshift", "?dup", "dup if dup then",
            "within", "rot dup rot < rot rot <= and", "*/", "rot rot * swap /", "?do", "do", "unloop", "", "space", ".\"  \"", "bl", "32"};
        for (int i = 0; i < extra.length; i += 2) {
            EXTRA.put(extra[i], extra[i + 1]);
        }
    }

    private record Word(String text, int at, byte[] string) {
        boolean is(String s) {
            return string == null && text.equals(s);
        }
    }

    private record Variable(int number) {
    }

    private record Input(int number) {
    }

    private record Output(int number) {
    }

    private final String source;
    final int bits;
    final int room;
    final int deepest;
    final List<Routine> routines = new ArrayList<>();
    final List<String> variables = new ArrayList<>();
    final List<String> inputs = new ArrayList<>();
    final List<String> outputs = new ArrayList<>();
    final List<DType> types = new ArrayList<>();
    final List<byte[]> strings = new ArrayList<>();
    private final List<Word> words;
    private final Map<String, Object> names = new LinkedHashMap<>();

    /** Classes made of it, by the word and the step where they begin. */
    private final Map<Long, ForthJit.Code> made = new HashMap<>();
    private ForthJit.Shapes shapes;
    private boolean plain;

    private Forth(String source, int bits, int room, int deepest) {
        if (bits != 32 && bits != 64) {
            throw new IllegalArgumentException("the numbers on the stack have 32 or 64 bits, not " + bits);
        }
        if (room < 1 || deepest < 1) {
            throw new IllegalArgumentException("a program needs room for one number and one word at least");
        }
        this.source = source;
        this.bits = bits;
        this.room = room;
        this.deepest = deepest;
        this.words = split(source);
        new Parser(words).program();
        for (Routine r : routines) {
            r.steps = r.list.toArray(new Step[0]);
        }
    }

    /** A program whose stack holds integers of 64 bits. */
    public static Forth of(String source) {
        return of(source, 64, 1 << 20, 1 << 14);
    }

    /** A program whose stack holds integers of 32 or 64 bits, so many at most, and whose words call each other so deep at most. */
    public static Forth of(String source, int bits, int stack, int depth) {
        return new Forth(source, bits, stack, depth);
    }

    private static final Map<List<Object>, Forth> CACHED = java.util.Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<List<Object>, Forth> e) {
            return size() > 50;
        }
    });

    /** The same program again, with the classes that were made of it. */
    static Forth cached(String source) {
        return cached(source, 64, 1 << 20, 1 << 14);
    }

    static Forth cached(String source, int bits, int stack, int depth) {
        return CACHED.computeIfAbsent(List.of(source, bits, stack, depth), k -> of(source, bits, stack, depth));
    }

    /** Something to run it with; there can be any number of them. */
    public Machine machine() {
        return new Machine(this);
    }

    public String source() {
        return source;
    }

    /** The words it defines. */
    public List<String> defined() {
        return routines.stream().skip(1).map(r -> r.name).toList();
    }

    public List<String> variables() {
        return List.copyOf(variables);
    }

    public List<String> inputs() {
        return List.copyOf(inputs);
    }

    /** The outputs with the types of their numbers. */
    public Map<String, String> outputs() {
        final Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < outputs.size(); i++) {
            out.put(outputs.get(i), types.get(i).name());
        }
        return out;
    }

    /** The texts in the source, in the order they come: what the first of the numbers says that a text leaves on the stack. */
    public List<String> texts() {
        return strings.stream().map(b -> new String(b, StandardCharsets.UTF_8)).toList();
    }

    Routine routine(String name) {
        if (names.get(name) instanceof Routine r) {
            return r;
        }
        throw new IllegalArgumentException("the program defines no word '" + name + "'" + (routines.size() > 1 ? ": there are " + String.join(", ", defined()) : ""));
    }

    static int numbered(List<String> all, String name, String what) {
        final int k = all.indexOf(name);
        if (k < 0) {
            throw new IllegalArgumentException("the program has no " + what + " '" + name + "'" + (all.isEmpty() ? "" : ": there are " + String.join(", ", all)));
        }
        return k;
    }

    /** Where in the source something is, as line and column. */
    String place(int at) {
        int line = 1;
        int from = 0;
        for (int i = 0; i < at; i++) {
            if (source.charAt(i) == '\n') {
                line++;
                from = i + 1;
            }
        }
        return "line " + line + ", column " + (at - from + 1);
    }

    private IllegalArgumentException wrong(int at, String what) {
        return new IllegalArgumentException(place(Math.min(at, source.length())) + " of the program: " + what);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // From text to steps
    // ------------------------------------------------------------------------------------------------------------------

    private List<Word> split(String s) {
        final List<Word> out = new ArrayList<>();
        final int n = s.length();
        int i = 0;
        while (true) {
            while (i < n && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
            if (i >= n) {
                return out;
            }
            final int from = i;
            i = blank(s, i);
            final String w = s.substring(from, i);
            switch (w) {
                case "\\" -> {
                    final int e = s.indexOf('\n', from);
                    i = e < 0 ? n : e;
                }
                case "(" -> {
                    for (int open = 1; open > 0;) {
                        while (i < n && Character.isWhitespace(s.charAt(i))) {
                            i++;
                        }
                        if (i >= n) {
                            throw wrong(from, "a comment that begins with '(' ends with ')', which is not there (with a blank before it)");
                        }
                        final int b = i;
                        i = blank(s, i);
                        open += i - b != 1 ? 0 : s.charAt(b) == '(' ? 1 : s.charAt(b) == ')' ? -1 : 0;
                    }
                }
                case "s\"", ".\"", "s\\\"" -> {
                    final ByteArrayOutputStream b = new ByteArrayOutputStream();
                    i = string(s, i + 1, w.equals("s\\\""), b);
                    if (i < 0) {
                        throw wrong(from, "a text that begins with " + w + " ends with a quote, which is not there");
                    }
                    out.add(new Word(w.charAt(0) == '.' ? "." : "s", from, b.toByteArray()));
                }
                default -> out.add(new Word(w, from, null));
            }
        }
    }

    private static int blank(String s, int from) {
        int i = from;
        while (i < s.length() && !Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    /** The place after a text, or -1. A quote in it has a backslash before; other characters only where escapes are said to be. */
    private static int string(String s, int from, boolean escapes, ByteArrayOutputStream out) {
        int i = from;
        while (i < s.length()) {
            final int c = s.codePointAt(i);
            i += Character.charCount(c);
            if (c == '"') {
                return i;
            }
            if (c != '\\' || i >= s.length() || !escapes && s.charAt(i) != '"') {
                out.writeBytes(Character.toString(c).getBytes(StandardCharsets.UTF_8));
                continue;
            }
            final char e = s.charAt(i++);
            if (e == 'x' && i + 2 <= s.length() && s.substring(i, i + 2).matches("[0-9a-fA-F]{2}")) {
                out.write(Integer.parseInt(s.substring(i, i + 2), 16));
                i += 2;
            } else {
                out.write(switch (e) {
                    case 'n', 'l' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    case 'z', '0' -> 0;
                    case 'e' -> 27;
                    default -> e;
                });
            }
        }
        return -1;
    }

    /** The number a word is, or null. */
    private Long number(Word w) {
        String s = w.text;
        final boolean minus = s.startsWith("-");
        s = minus || s.startsWith("+") ? s.substring(1) : s;
        int radix = 10;
        if (s.startsWith("0x") || s.startsWith("0X") || s.startsWith("0b") || s.startsWith("0B")) {
            radix = Character.toLowerCase(s.charAt(1)) == 'x' ? 16 : 2;
            s = s.substring(2);
        } else if (s.startsWith("$")) {
            radix = 16;
            s = s.substring(1);
        }
        if (s.isEmpty()) {
            return null;
        }
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= 128 || Character.digit(s.charAt(i), radix) < 0) {
                return null;
            }
        }
        final java.math.BigInteger v = new java.math.BigInteger(minus ? "-" + s : s, radix);
        // the bits of a number that is not decimal may fill the sign
        if (v.bitLength() >= bits + (radix != 10 && !minus ? 1 : 0)) {
            throw wrong(w.at, w.text + " has more than " + bits + " bits");
        }
        return bits == 32 ? v.intValue() : v.longValue();
    }

    private final class Parser {
        private List<Word> in;
        private int next;
        private Routine now;
        private int loops;
        /** The jumps out of the loops around. */
        private final Deque<List<Step>> leaves = new ArrayDeque<>();
        /** The word whose steps are written here instead of itself. */
        private Word instead;

        Parser(List<Word> in) {
            this.in = in;
        }

        void program() {
            now = new Routine("", 0);
            routines.add(now);
            until(null);
            add(Op.RETURN, source.length());
        }

        private Step add(Op op, int at) {
            final Step s = new Step(op, Math.min(instead == null ? at : instead.at, Math.max(0, source.length() - 1)), loops);
            now.list.add(s);
            return s;
        }

        private Step add(Op op, Word w) {
            return add(op, w.at);
        }

        private void push(long n, Word w) {
            add(Op.PUSH, w).n = n;
        }

        /** Reads up to one of some words, which it gives, or to the end. */
        private Word until(Word opened, String... ends) {
            while (next < in.size()) {
                final Word w = in.get(next++);
                for (String e : ends) {
                    if (w.is(e)) {
                        return w;
                    }
                }
                word(w);
            }
            if (opened != null) {
                throw wrong(opened.at, "'" + opened.text + "' is not closed: '" + String.join("' or '", ends) + "' is missing");
            }
            return null;
        }

        private Word take(Word after, String what) {
            if (next >= in.size() || in.get(next).string != null) {
                throw wrong(after.at, "'" + after.text + "' is followed by " + what);
            }
            return in.get(next++);
        }

        private String fresh(Word after, String what) {
            final Word w = take(after, what);
            final String s = w.text;
            if (names.containsKey(s)) {
                throw wrong(w.at, "there is a '" + s + "' already");
            }
            if (STRUCTURE.contains(s) || PLAIN.containsKey(s) || SHUFFLES.containsKey(s) || s.endsWith("->") || number(w) != null) {
                throw wrong(w.at, "'" + s + "' has a meaning of its own and cannot be a name");
            }
            return s;
        }

        private void word(Word w) {
            if (w.string != null) {
                strings.add(w.string);
                if (w.text.equals(".")) {
                    add(Op.SAY, w).a = strings.size() - 1;
                } else {
                    push(strings.size() - 1, w);
                    push(w.string.length, w);
                }
                return;
            }
            switch (names.get(w.text)) {
                case Variable v -> variable(w, v.number);
                case Input x -> input(w, x.number);
                case Output y -> output(w, y.number);
                case Routine r -> add(Op.CALL, w).a = r.number;
                case Long n -> push(n, w);
                case null, default -> known(w);
            }
        }

        private void known(Word w) {
            final Op op = PLAIN.get(w.text);
            final String shuffle = SHUFFLES.get(w.text);
            if (op != null) {
                add(op, w);
            } else if (shuffle != null) {
                shuffle(shuffle, w);
            } else {
                switch (w.text) {
                    case ":" -> define(w);
                    case "variable" -> {
                        names.put(fresh(w, "a name"), new Variable(variables.size()));
                        variables.add(in.get(next - 1).text);
                    }
                    case "input" -> {
                        names.put(fresh(w, "a name"), new Input(inputs.size()));
                        inputs.add(in.get(next - 1).text);
                    }
                    case "output" -> declare(w);
                    case "constant" -> constant(w);
                    case "recurse" -> {
                        if (now.number == 0) {
                            throw wrong(w.at, "'recurse' calls the word it is in: here is none");
                        }
                        add(Op.CALL, w).a = now.number;
                    }
                    case "if" -> choose(w);
                    case "case" -> cases(w);
                    case "do" -> count(w);
                    case "begin" -> again(w);
                    case "leave" -> {
                        if (leaves.isEmpty()) {
                            throw wrong(w.at, "'leave' ends the 'do' loop around it: here is none");
                        }
                        leaves.peek().add(add(Op.JUMP, w));
                    }
                    case "i", "j", "k" -> {
                        final int up = w.text.charAt(0) - 'i';
                        if (up >= loops) {
                            throw wrong(w.at, "'" + w.text + "' is the count of " + (up == 0 ? "the 'do' loop around it" : up == 1 ? "the second 'do' loop around it"
                                : "the third 'do' loop around it") + " in the same word: here is none");
                        }
                        add(Op.INDEX, w).a = up;
                    }
                    case "exit" -> add(Op.RETURN, w);
                    case "halt" -> add(Op.HALT, w);
                    case "pause" -> add(Op.PAUSE, w);
                    case "true" -> push(-1, w);
                    case "false" -> push(0, w);
                    case "1+", "1-" -> add(Op.INCREASE, w).n = w.text.equals("1+") ? 1 : -1;
                    case "." -> add(Op.PRINT, w);
                    case ".s" -> add(Op.PRINT_ALL, w);
                    case "cr" -> add(Op.NEW_LINE, w);
                    case "depth" -> add(Op.DEPTH, w);
                    case "popcount" -> add(Op.ONES, w);
                    case "char", "[char]" -> push(take(w, "a character").text.codePointAt(0), w);
                    default -> other(w);
                }
            }
        }

        private void other(Word w) {
            final String more = EXTRA.get(w.text);
            if (more != null) {
                if (more.matches("[a-z]+-[a-z]*")) {
                    shuffle(more, w);
                    return;
                }
                if (w.text.equals("?do")) {
                    count(w);
                    return;
                }
                final List<Word> all = in;
                final int place = next;
                final boolean outer = instead == null;
                instead = outer ? w : instead;
                in = split(more);
                next = 0;
                until(null);
                in = all;
                next = place;
                instead = outer ? null : instead;
                return;
            }
            final Long n = number(w);
            if (n != null) {
                push(n, w);
                return;
            }
            throw wrong(w.at, "'" + w.text + "' " + (Set.of("then", "else", ";", "of", "endof", "endcase", "loop", "+loop", "again", "until", "while", "repeat").contains(w.text)
                ? "ends something that is not open here" : w.text.endsWith("->") || Set.of("seek", "skip", "skipws", "enum", "enumonly", "peek", "pos", "end").contains(w.text)
                ? "comes after the name of an input" : Set.of("<-", "+<-", "rewind").contains(w.text) ? "comes after the name of an output"
                : Set.of("!", "+!", "@").contains(w.text) ? "comes after the name of a variable" : "is not a word" + (later(w.text) ? " yet: it is defined further down"
                : !w.text.equals(w.text.toLowerCase(java.util.Locale.ROOT)) ? ": those there are have small letters" : "")));
        }

        private boolean later(String name) {
            for (int i = next; i + 1 < words.size(); i++) {
                if (words.get(i).is(":") && words.get(i + 1).is(name)) {
                    return true;
                }
            }
            return false;
        }

        private void shuffle(String s, Word w) {
            final int bar = s.indexOf('-');
            final byte[] out = new byte[s.length() - bar - 1];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) (s.charAt(bar + 1 + i) - 'a');
            }
            final Step t = add(Op.SHUFFLE, w);
            t.a = bar;
            t.with = out;
        }

        private void define(Word w) {
            final String name = fresh(w, "a name");
            final Routine around = now;
            final int outer = loops;
            now = new Routine(name, routines.size());
            routines.add(now);
            names.put(name, now);
            loops = 0;
            final List<List<Step>> open = List.copyOf(leaves);
            leaves.clear();
            add(Op.RETURN, until(w, ";"));
            leaves.addAll(open);
            loops = outer;
            now = around;
        }

        private void declare(Word w) {
            final String name = fresh(w, "a name and a type");
            final Word t = take(w, "a name and a type");
            final DType type = DType.find(t.text);
            if (type == null || type.isComplex() || type.isTime()) {
                throw wrong(t.at, "'" + t.text + "' is not a type of numbers: there are bool, int8, int16, int32, int64, uint8, uint16, uint32, uint64, float16, float32, float64");
            }
            names.put(name, new Output(outputs.size()));
            outputs.add(name);
            types.add(type);
        }

        private void constant(Word w) {
            final Step last = now.list.isEmpty() ? null : now.list.get(now.list.size() - 1);
            if (last == null || last.op != Op.PUSH) {
                throw wrong(w.at, "'constant' names the number written before it: here is none");
            }
            now.list.remove(now.list.size() - 1);
            final String name = fresh(w, "a name");
            names.put(name, last.n);
        }

        private void choose(Word w) {
            final Step no = add(Op.UNLESS, w);
            Word e = until(w, "else", "then");
            if (e.is("else")) {
                final Step past = add(Op.JUMP, e);
                no.a = now.list.size();
                until(w, "then");
                past.a = now.list.size();
            } else {
                no.a = now.list.size();
            }
        }

        private void cases(Word w) {
            final List<Step> past = new ArrayList<>();
            final Map<Long, Integer> table = new TreeMap<>();
            final int first = now.list.size();
            boolean same = true;
            while (true) {
                final int from = now.list.size();
                final Word e = until(w, "of", "endcase");
                if (e.is("endcase")) {
                    shuffle("a-", e);
                    if (same && table.size() > 2) {
                        // all at once: what the first value was put on the stack for, and the others with it, is not done any more
                        final Step s = now.list.get(first);
                        s.op = Op.SELECT;
                        s.a = from;
                        s.with = new Choices(table.keySet().stream().mapToLong(v -> v).toArray(), table.values().stream().mapToInt(v -> v).toArray());
                    }
                    past.forEach(s -> s.a = now.list.size());
                    return;
                }
                same &= now.list.size() == from + 1 && now.list.get(from).op == Op.PUSH;
                final Step no = add(Op.OF, e);
                if (same) {
                    table.putIfAbsent(now.list.get(from).n, now.list.size());
                }
                past.add(add(Op.JUMP, until(e, "endof")));
                no.a = now.list.size();
            }
        }

        private void count(Word w) {
            final Step head = add(Op.DO, w);
            final int top = now.list.size();
            loops++;
            leaves.push(new ArrayList<>());
            final Word e = until(w, "loop", "+loop");
            final Step last = now.list.get(now.list.size() - 1);
            final Step back = add(e.is("loop") ? Op.LOOP : Op.PLUS_LOOP, e);
            loops--;
            back.a = top;
            head.a = now.list.size();
            leaves.pop().forEach(s -> s.a = now.list.size());
            if (e.is("+loop") && last != head && last.op == Op.PUSH && last.n < 0) {
                // it goes down, to the last number and not to the one before
                head.b = 0;
                back.b = 0;
            } else if (e.is("loop")) {
                head.with = turns(top, now.list.size() - 1);
            }
        }

        /** What a loop does whose turns all do the same with bytes that are not looked at, or null. */
        private Tape.Turns turns(int from, int to) {
            final Map<Integer, Long> steps = new LinkedHashMap<>();
            final List<Tape.Take> takes = new ArrayList<>();
            final Set<Integer> to1 = new java.util.HashSet<>();
            for (int p = from; p < to; p++) {
                final Step s = now.list.get(p);
                if (s.op == Op.READ && s.b >= 0 && s.format().form().bytes > 0 && !s.format().many()) {
                    if (!to1.add(s.b)) {
                        return null;
                    }
                    final long after = steps.getOrDefault(s.a, 0L);
                    takes.add(new Tape.Take(s.a, after, s.format(), s.b));
                    steps.put(s.a, after + s.format().form().bytes);
                } else if (s.op == Op.PUSH && s.n >= 0 && s.n < 1 << 30 && p + 1 < to && now.list.get(p + 1).op == Op.SKIP) {
                    steps.merge(now.list.get(++p).a, s.n, Long::sum);
                } else {
                    return null;
                }
            }
            return takes.isEmpty() ? null : new Tape.Turns(takes, steps);
        }

        private void again(Word w) {
            final int top = now.list.size();
            final List<Step> past = new ArrayList<>();
            while (true) {
                final Word e = until(w, "again", "until", "while", "repeat");
                if (e.is("while")) {
                    past.add(add(Op.UNLESS, e));
                    continue;
                }
                if (e.is("repeat") == past.isEmpty()) {
                    throw wrong(e.at, past.isEmpty() ? "'repeat' goes with a 'while' before it: here is none" : "a loop with 'while' ends with 'repeat'");
                }
                add(e.is("until") ? Op.UNLESS : Op.JUMP, e).a = top;
                past.forEach(s -> s.a = now.list.size());
                return;
            }
        }

        private void variable(Word w, int k) {
            final Word t = take(w, "'!', '+!' or '@'");
            add(switch (t.text) {
                case "!" -> Op.SET;
                case "+!" -> Op.RAISE;
                case "@" -> Op.GET;
                default -> throw wrong(t.at, "after the variable '" + w.text + "' comes '!' to set it, '+!' to add to it or '@' to get it");
            }, w).a = k;
        }

        private void input(Word w, int k) {
            final Word t = take(w, "what to do with the input");
            final Op op = switch (t.text) {
                case "enum" -> Op.WHICH;
                case "enumonly" -> Op.WHICH_ONLY;
                case "peek" -> Op.PEEK;
                case "ahead" -> Op.AHEAD;
                case "seek" -> Op.SEEK;
                case "skip" -> Op.SKIP;
                case "skipws" -> Op.BLANKS;
                case "len" -> Op.LENGTH;
                case "pos" -> Op.POSITION;
                case "end" -> Op.END;
                default -> Op.READ;
            };
            if (op != Op.READ) {
                final Step s = add(op, w);
                s.a = k;
                if (op == Op.WHICH || op == Op.WHICH_ONLY) {
                    final List<byte[]> all = new ArrayList<>();
                    for (; next < in.size() && in.get(next).string != null && in.get(next).text.equals("s"); next++) {
                        all.add(in.get(next).string);
                        strings.add(in.get(next).string);
                    }
                    if (all.isEmpty()) {
                        throw wrong(t.at, "'" + t.text + "' is followed by the texts to look for, each s\" like this\"");
                    }
                    s.with = all.toArray(new byte[0][]);
                }
                return;
            }
            final Tape.Format f = format(t);
            if (f == null) {
                throw wrong(t.at, "after the input '" + w.text + "' comes a word that reads, as i-> or #!d->, or one of seek, skip, skipws, enum, enumonly, peek, ahead, pos, len, end");
            }
            final Word to = take(t, "'stack' or an output");
            final Step s = add(Op.READ, w);
            s.a = k;
            s.with = f;
            if (names.get(to.text) instanceof Output y) {
                s.b = y.number;
            } else if (!to.is("stack")) {
                throw wrong(to.at, "'" + t.text + "' reads to 'stack' or to an output, not to '" + to.text + "'");
            }
            if (f.form() == Tape.Form.QUOTED && (s.b < 0 || types.get(s.b).bytes() != 1 || types.get(s.b).isBool())) {
                throw wrong(to.at, "a text goes to an output of uint8; its length goes to the stack");
            }
        }

        private Tape.Format format(Word w) {
            if (!w.text.endsWith("->")) {
                return null;
            }
            String s = w.text.substring(0, w.text.length() - 2);
            final boolean many = s.startsWith("#");
            s = many ? s.substring(1) : s;
            final boolean big = s.startsWith("!");
            s = big ? s.substring(1) : s;
            if (s.matches("[1-9][0-9]?bit")) {
                final int n = Integer.parseInt(s.substring(0, s.length() - 3));
                return n > 64 ? null : new Tape.Format(Tape.Form.BITS, big, many, n);
            }
            final Tape.Form f = switch (s) {
                case "?" -> Tape.Form.BOOL;
                case "b" -> Tape.Form.INT8;
                case "h" -> Tape.Form.INT16;
                case "i" -> Tape.Form.INT32;
                case "q", "n" -> Tape.Form.INT64;
                case "B" -> Tape.Form.UINT8;
                case "H" -> Tape.Form.UINT16;
                case "I" -> Tape.Form.UINT32;
                case "Q", "N" -> Tape.Form.UINT64;
                case "e" -> Tape.Form.FLOAT16;
                case "f" -> Tape.Form.FLOAT32;
                case "d" -> Tape.Form.FLOAT64;
                case "varint" -> Tape.Form.VARINT;
                case "zigzag" -> Tape.Form.ZIGZAG;
                case "textint" -> Tape.Form.TEXTINT;
                case "textfloat" -> Tape.Form.TEXTFLOAT;
                case "quotedstr" -> Tape.Form.QUOTED;
                default -> null;
            };
            return f == null || big && f.bytes == 0 ? null : new Tape.Format(f, big, many, 0);
        }

        private void output(Word w, int k) {
            final Word t = take(w, "what to do with the output");
            final Op op = switch (t.text) {
                case "<-" -> Op.WRITE;
                case "+<-" -> Op.WRITE_SUM;
                case "dup" -> Op.REPEAT;
                case "len" -> Op.COUNT;
                case "rewind" -> Op.REWIND;
                default -> throw wrong(t.at, "after the output '" + w.text + "' comes '<- stack', '+<- stack', 'dup', 'len' or 'rewind'");
            };
            if ((op == Op.WRITE || op == Op.WRITE_SUM) && !take(t, "'stack'").is("stack")) {
                throw wrong(t.at, "'" + t.text + "' is followed by 'stack'");
            }
            add(op, w).a = k;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Back to text
    // ------------------------------------------------------------------------------------------------------------------

    /** The program again, a line for each thing it does, those in loops and choices further to the right. */
    public String tidy() {
        final StringBuilder sb = new StringBuilder();
        final Set<String> opens = Set.of(":", "if", "do", "?do", "case", "begin", "of");
        final Set<String> closes = Set.of(";", "then", "loop", "+loop", "endcase", "again", "until", "repeat", "endof");
        final Set<String> between = Set.of("else", "while");
        int depth = 0;
        int width = 0;
        for (int i = 0; i < words.size(); i++) {
            final Word w = words.get(i);
            final boolean own = w.string == null && names.get(w.text) == null;
            final boolean open = own && opens.contains(w.text);
            final boolean close = own && closes.contains(w.text);
            depth -= close || own && between.contains(w.text) ? 1 : 0;
            final StringBuilder part = new StringBuilder(written(w));
            if (own && Set.of("variable", "input", "constant", ":").contains(w.text) || names.get(w.text) instanceof Variable) {
                part.append(' ').append(written(words.get(++i)));
            } else if (own && w.text.equals("output")) {
                part.append(' ').append(words.get(++i).text).append(' ').append(words.get(++i).text);
            } else if (names.get(w.text) instanceof Input || names.get(w.text) instanceof Output) {
                final Word t = words.get(++i);
                part.append(' ').append(t.text);
                if (t.text.endsWith("->") || t.text.endsWith("<-")) {
                    part.append(' ').append(words.get(++i).text);
                } else if (t.text.startsWith("enum")) {
                    while (i + 1 < words.size() && words.get(i + 1).string != null) {
                        part.append(' ').append(written(words.get(++i)));
                    }
                }
            }
            final boolean line = open && !w.is("of") || close && !w.is("endof") || own && between.contains(w.text) || own
                && Set.of("variable", "input", "output").contains(w.text) || width + part.length() > 100;
            if (line && width > 0) {
                sb.append('\n');
                width = 0;
            }
            if (width == 0) {
                sb.append("  ".repeat(Math.max(0, depth)));
            } else {
                sb.append(' ');
            }
            sb.append(part);
            width += part.length() + 1;
            if (line && width <= 100 || own && w.is("endof")) {
                sb.append('\n');
                width = 0;
            }
            depth += open || own && between.contains(w.text) ? 1 : 0;
        }
        return sb.toString().stripTrailing() + "\n";
    }

    private static String written(Word w) {
        if (w.string == null) {
            return w.text;
        }
        final StringBuilder sb = new StringBuilder();
        boolean plain = true;
        for (byte b : w.string) {
            plain &= b >= 32;
            sb.append(b == '"' ? "\\\"" : b == '\\' && !plain ? "\\\\" : b >= 32 ? String.valueOf((char) b) : String.format("\\x%02x", b & 0xff));
        }
        return (plain ? w.text + "\"" : "s\\\"") + " " + sb + "\"";
    }

    /** What a step is, in the words of the language where it has some. */
    String say(Step s) {
        return switch (s.op) {
            case PUSH -> Long.toString(s.n);
            case SHUFFLE -> {
                final String after = new String((byte[]) s.with, StandardCharsets.ISO_8859_1).chars().mapToObj(c -> String.valueOf((char) ('a' + c)))
                    .reduce("", String::concat);
                final String key = "abcdefgh".substring(0, s.a) + "-" + after;
                yield java.util.stream.Stream.concat(SHUFFLES.entrySet().stream(), EXTRA.entrySet().stream()).filter(e -> e.getValue().equals(key))
                    .map(Map.Entry::getKey).findFirst().orElse(key);
            }
            case GET -> variables.get(s.a) + " @";
            case SET -> variables.get(s.a) + " !";
            case RAISE -> variables.get(s.a) + " +!";
            case INCREASE -> s.n > 0 ? s.n + "+" : -s.n + "-";
            case JUMP -> "go to " + s.a;
            case UNLESS -> "if 0 go to " + s.a;
            case OF -> "of, else go to " + s.a;
            case SELECT -> {
                final Choices c = (Choices) s.with;
                final StringBuilder sb = new StringBuilder("case");
                for (int i = 0; i < Math.min(8, c.values.length); i++) {
                    sb.append(' ').append(c.values[i]).append(": ").append(c.steps[i]).append(',');
                }
                yield sb + (c.values.length > 8 ? " …," : "") + " else go to " + s.a;
            }
            case DO -> (s.b < 0 ? "do" : "do downwards") + (s.with != null ? ", all turns at once" : "") + ", then go to " + s.a;
            case LOOP -> "loop to " + s.a;
            case PLUS_LOOP -> "+loop to " + s.a;
            case INDEX -> String.valueOf((char) ('i' + s.a));
            case CALL -> routines.get(s.a).name;
            case RETURN -> "exit";
            case HALT -> "halt";
            case PAUSE -> "pause";
            case SAY -> ".\" " + new String(strings.get(s.a), StandardCharsets.UTF_8) + "\"";
            case PRINT -> ".";
            case PRINT_ALL -> ".s";
            case NEW_LINE -> "cr";
            case READ -> inputs.get(s.a) + " " + word(s.format()) + " " + (s.b < 0 ? "stack" : outputs.get(s.b));
            case WHICH, WHICH_ONLY -> {
                final StringBuilder sb = new StringBuilder(inputs.get(s.a)).append(s.op == Op.WHICH ? " enum" : " enumonly");
                for (byte[] b : (byte[][]) s.with) {
                    sb.append(' ').append(written(new Word("s", 0, b)));
                }
                yield sb.toString();
            }
            case PEEK, AHEAD, SEEK, SKIP -> inputs.get(s.a) + " " + s.op.name().toLowerCase(java.util.Locale.ROOT);
            case BLANKS -> inputs.get(s.a) + " skipws";
            case LENGTH -> inputs.get(s.a) + " len";
            case POSITION -> inputs.get(s.a) + " pos";
            case END -> inputs.get(s.a) + " end";
            case WRITE -> outputs.get(s.a) + " <- stack";
            case WRITE_SUM -> outputs.get(s.a) + " +<- stack";
            case REPEAT -> outputs.get(s.a) + " dup";
            case COUNT -> outputs.get(s.a) + " len";
            case REWIND -> outputs.get(s.a) + " rewind";
            case DEPTH -> "depth";
            case ONES -> "popcount";
            default -> PLAIN.entrySet().stream().filter(e -> e.getValue() == s.op).map(Map.Entry::getKey).findFirst().orElse(s.op.name());
        };
    }

    private static String word(Tape.Format f) {
        return (f.many() ? "#" : "") + (f.big() ? "!" : "") + switch (f.form()) {
            case BOOL -> "?";
            case INT8 -> "b";
            case INT16 -> "h";
            case INT32 -> "i";
            case INT64 -> "q";
            case UINT8 -> "B";
            case UINT16 -> "H";
            case UINT32 -> "I";
            case UINT64 -> "Q";
            case FLOAT16 -> "e";
            case FLOAT32 -> "f";
            case FLOAT64 -> "d";
            case BITS -> f.bits() + "bit";
            case QUOTED -> "quotedstr";
            default -> f.form().name().toLowerCase(java.util.Locale.ROOT);
        } + "->";
    }

    /** The steps of every word, each with how high the stack is before it where that is known, counted from where the word begins. */
    public String listing() {
        final StringBuilder sb = new StringBuilder();
        for (Routine r : routines) {
            final ForthJit.Shape h = shapes().of(r.number);
            sb.append(r.number == 0 ? "program" : ": " + r.name);
            if (h.constant && r.number > 0) {
                sb.append("  ( ").append(h.in).append(" -- ").append(h.out).append(" )");
            }
            sb.append('\n');
            for (int p = 0; p < r.steps.length; p++) {
                if (h.region[p] < 0) {
                    continue;
                }
                sb.append(String.format("%6d  %s%-4s %s%s%n", p, h.start[p] && h.region[p] > 0 ? "~" : " ", h.region[p] == 0 ? String.valueOf(h.height[p]) : h.start[p] ? "" : "+" + h.height[p],
                    "  ".repeat(r.steps[p].loops), say(r.steps[p])));
            }
        }
        return sb.toString().replace("\r\n", "\n");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Classes made of it
    // ------------------------------------------------------------------------------------------------------------------

    synchronized ForthJit.Shapes shapes() {
        if (shapes == null) {
            shapes = new ForthJit.Shapes(this);
        }
        return shapes;
    }

    /** A class that goes on from a step of a word, made when it is asked for; null when there can be none. */
    synchronized ForthJit.Code compiled(int routine, int step) {
        if (plain) {
            return null;
        }
        // one class has all words from their beginnings
        final long key = step == 0 ? -1 : (long) routine << 32 | step;
        ForthJit.Code c = made.get(key);
        if (c == null) {
            try {
                c = ForthJit.compile(this, step == 0 ? -1 : routine, step);
                made.put(key, c);
            } catch (ReflectiveOperationException | LinkageError | IllegalArgumentException e) {
                // the machine can do without
                assert false : e;
                plain = true;
            }
        }
        return c;
    }

    /** Whether there is a class for the words already, so that they are worth beginning there. */
    synchronized boolean known() {
        return made.containsKey(-1L);
    }

    synchronized boolean warm() {
        return !made.isEmpty();
    }

    /** Never to be compiled, to be compared with. */
    Forth slow() {
        plain = true;
        return this;
    }
}
