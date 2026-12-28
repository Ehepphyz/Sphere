package com.sphere.core.sheaf;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Something that does what a program of {@link Forth} says: its stack, its variables, the places in its inputs, what it has
 * written so far and where in the program it is. It can stop after any step and go on later. A step that cannot be done has
 * changed nothing, so that a program that came to the end of its input can be given more ({@link #more}) and go on from there.
 */
public final class Machine implements AutoCloseable {

    /** After so many turns or calls it is worth to have the program written as a class. */
    private static final int HOT = 3000;
    /** Compiled words call each other as deep as this, others deeper wait here instead of on the stack of the thread. */
    static final int DEEP = 400;
    private static final int TALK = 1 << 20;
    /** Fewer turns than this are done one after another. */
    static final int MANY = 24;

    final Forth program;
    /** The numbers, and how many there are. */
    long[] stack = new long[64];
    int sp;
    /** For each loop that counts where it is and where it ends. */
    long[] turns = new long[16];
    int tp;
    /** For each word that is being done its number, its next step and how many numbers the loops had when it began. */
    private int[] frames = new int[48];
    private int fp;
    /** How many frames there were before each call from outside. */
    private int[] floors = new int[4];
    private int calls;
    final long[] variables;
    final Tape.In[] inputs;
    final Tape.Out[] outputs;
    long steps;
    long reads;
    long writes;
    private long nanos;
    private boolean ready;
    private int heat;
    private int hot = HOT;
    private boolean compiling = true;
    private Arena arena;
    private final StringBuilder said = new StringBuilder();
    private Consumer<String> listener;

    /** How many words wait for others, those that are compiled too, how many may, and the frames these leave when they give up. */
    int deep;
    int deepest;
    private long[] left = new long[32];
    private int leaves;

    Machine(Forth program) {
        this.program = program;
        this.variables = new long[program.variables.size()];
        this.inputs = program.inputs.stream().map(Tape.In::new).toArray(Tape.In[]::new);
        this.outputs = new Tape.Out[program.outputs.size()];
        for (int i = 0; i < outputs.length; i++) {
            outputs[i] = new Tape.Out(program.outputs.get(i), program.types.get(i));
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What others do with it
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * Makes everything ready for the program to be done from its beginning: an empty stack, variables of 0, empty outputs.
     * An input is an array, bytes, or the path of a file, which is looked at where it is and not read into memory.
     */
    public Machine begin(Map<String, ?> given) {
        reset();
        for (String name : given.keySet()) {
            Forth.numbered(program.inputs, name, "input");
        }
        for (Tape.In x : inputs) {
            final Object v = given.get(x.name);
            if (v == null) {
                throw new IllegalArgumentException("the program reads from '" + x.name + "', which is not given");
            }
            x.open(bytes(v));
        }
        call(0);
        return this;
    }

    /**
     * Does the program from its beginning to its end or to a pause.
     *
     * @param quiet reasons to stop that are no error, as {@link Forth.Reason#READ_BEYOND} for one that reads as long as it can
     * @return that reason, or null
     */
    public Forth.Reason run(Map<String, ?> given, Forth.Reason... quiet) {
        begin(given);
        return resume(quiet);
    }

    /** Goes on where it stopped: after a pause, or with the step that could not be done. */
    public Forth.Reason resume(Forth.Reason... quiet) {
        if (!ready) {
            throw new IllegalStateException(calls == 0 && steps == 0 ? "the program has not begun" : "the program has come to its end: it can begin again");
        }
        return go(-1, quiet);
    }

    /** Does one step; whether there is another one. */
    public boolean step() {
        if (!ready) {
            throw new IllegalStateException("there is no step to do: begin the program");
        }
        go(1);
        return ready;
    }

    /** Does a word of the program with what is on the stack now. When it pauses, resuming goes on to its end. */
    public Forth.Reason call(String word, Forth.Reason... quiet) {
        call(program.routine(word).number);
        return go(-1, quiet);
    }

    private void call(int routine) {
        if (calls == floors.length) {
            floors = Arrays.copyOf(floors, calls * 2);
        }
        floors[calls++] = fp;
        frame(routine, 0);
        ready = true;
    }

    /** Forgets everything but the program, the times and what it has said. */
    public void reset() {
        sp = 0;
        tp = 0;
        fp = 0;
        calls = 0;
        ready = false;
        Arrays.fill(variables, 0);
        for (Tape.In x : inputs) {
            x.open(MemorySegment.ofArray(new byte[0]));
        }
        for (Tape.Out y : outputs) {
            y.clear();
        }
        close();
    }

    /** Lets go of the files it reads. */
    @Override
    public void close() {
        if (arena != null) {
            arena.close();
            arena = null;
        }
    }

    /** More of an input, behind what there is of it: the program can go on. */
    public Machine more(String input, Object bytes) {
        inputs[Forth.numbered(program.inputs, input, "input")].more(bytes(bytes));
        return this;
    }

    public boolean isReady() {
        return ready;
    }

    public long[] stack() {
        return Arrays.copyOf(stack, sp);
    }

    public void push(long v) {
        if (!room(1)) {
            throw new Forth.Stopped(Forth.Reason.STACK_OVERFLOW, "from outside");
        }
        stack[sp++] = wrap(v);
    }

    public long pop() {
        if (sp == 0) {
            throw new Forth.Stopped(Forth.Reason.STACK_UNDERFLOW, "from outside");
        }
        return stack[--sp];
    }

    public void clear() {
        sp = 0;
    }

    public long variable(String name) {
        return variables[Forth.numbered(program.variables, name, "variable")];
    }

    public void variable(String name, long value) {
        variables[Forth.numbered(program.variables, name, "variable")] = wrap(value);
    }

    public Map<String, Long> variables() {
        final Map<String, Long> out = new LinkedHashMap<>();
        for (int i = 0; i < variables.length; i++) {
            out.put(program.variables.get(i), variables[i]);
        }
        return out;
    }

    /** The place in an input: how many bytes of it were read or skipped. */
    public long position(String input) {
        return inputs[Forth.numbered(program.inputs, input, "input")].position();
    }

    /** What was written to an output so far. */
    public Column output(String name) {
        return outputs[Forth.numbered(program.outputs, name, "output")].column();
    }

    public Map<String, Column> outputs() {
        final Map<String, Column> out = new LinkedHashMap<>();
        for (Tape.Out y : outputs) {
            out.put(y.name, y.column());
        }
        return out;
    }

    /** Where it is: the next step and the place in the source it comes from; "the end" when there is none. */
    public String place() {
        if (fp == 0) {
            return "the end";
        }
        final Forth.Step s = program.routines.get(frames[fp - 3]).steps[frames[fp - 2]];
        return "'" + program.say(s) + "', " + program.place(s.at);
    }

    /** The next step in words, or null. */
    String next() {
        return fp == 0 ? null : program.say(program.routines.get(frames[fp - 3]).steps[frames[fp - 2]]);
    }

    /** How many words wait for others to end, the program itself with them. */
    public int depth() {
        return fp / 3;
    }

    /** How many steps were done, numbers or runs of numbers read and written, and how long that took. */
    public long steps() {
        return steps;
    }

    public long reads() {
        return reads;
    }

    public long writes() {
        return writes;
    }

    public long nanoseconds() {
        return nanos;
    }

    /** Counts from 0 again. */
    public void forget() {
        steps = 0;
        reads = 0;
        writes = 0;
        nanos = 0;
        said.setLength(0);
    }

    /** What it has printed. */
    public String said() {
        return said.toString();
    }

    /** Who is told at once what it prints. */
    public Machine telling(Consumer<String> who) {
        listener = who;
        return this;
    }

    private MemorySegment bytes(Object v) {
        return switch (v) {
            case byte[] b -> MemorySegment.ofArray(b);
            case MemorySegment s -> s;
            case Column c -> MemorySegment.ofArray(Bytes.of(c));
            case Sheaf s -> MemorySegment.ofArray(Buffers.bytes(s));
            case String s -> MemorySegment.ofArray(s.getBytes(StandardCharsets.UTF_8));
            case Path p -> {
                try (FileChannel c = FileChannel.open(p, StandardOpenOption.READ)) {
                    arena = arena == null ? Arena.ofShared() : arena;
                    yield c.size() == 0 ? MemorySegment.ofArray(new byte[0]) : c.map(FileChannel.MapMode.READ_ONLY, 0, c.size(), arena);
                } catch (IOException e) {
                    throw new UncheckedIOException(p + " cannot be read", e);
                }
            }
            default -> MemorySegment.ofArray(Buffers.bytes(Sheaf.of(v)));
        };
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Step by step
    // ------------------------------------------------------------------------------------------------------------------

    private Forth.Reason go(long most, Forth.Reason... quiet) {
        final Set<Forth.Reason> ends = quiet.length == 0 ? EnumSet.noneOf(Forth.Reason.class) : EnumSet.copyOf(Arrays.asList(quiet));
        final long start = System.nanoTime();
        try {
            if (most < 0 && compiling && frames[fp - 2] == 0 && (program.warm() || hot < 0)) {
                enter(frames[fp - 3], 0);
            }
            if (ready) {
                interpret(most);
            }
            return null;
        } catch (Forth.Stopped e) {
            if (e.reason() == Forth.Reason.HALT) {
                fp = 0;
                tp = 0;
                calls = 0;
                ready = false;
            }
            if (ends.contains(e.reason())) {
                return e.reason();
            }
            throw e;
        } finally {
            nanos += System.nanoTime() - start;
        }
    }

    private void frame(int routine, int step) {
        if (fp + 3 > frames.length) {
            frames = Arrays.copyOf(frames, frames.length * 2);
        }
        frames[fp] = routine;
        frames[fp + 1] = step;
        frames[fp + 2] = tp;
        fp += 3;
    }

    /** The word at the top is done. Whether that was all there was to do. */
    private boolean leave() {
        fp -= 3;
        tp = frames[fp + 2];
        if (fp == floors[calls - 1]) {
            calls--;
            ready = calls > 0;
            return true;
        }
        return false;
    }

    /** What the numbers on the stack are after arithmetic. */
    private long wrap(long v) {
        return program.bits == 32 ? (int) v : v;
    }

    /** Whether some more numbers have room on the stack, which is made. */
    boolean room(int more) {
        if (more <= stack.length - sp) {
            return true;
        }
        if (more > program.room - sp) {
            return false;
        }
        stack = Arrays.copyOf(stack, (int) Math.min(program.room, Math.max(sp + (long) more, stack.length * 2L)));
        return true;
    }

    private Forth.Stopped stop(Forth.Reason why, int step) {
        frames[fp - 2] = step;
        final Forth.Step s = program.routines.get(frames[fp - 3]).steps[step];
        return new Forth.Stopped(why, "at '" + program.say(s) + "' in " + program.place(s.at) + " of the program");
    }

    private Forth.Stopped stop(Tape.In x, int step) {
        final Forth.Reason why = x.wrong;
        x.wrong = null;
        return stop(why, step);
    }

    /** Does steps until all that was begun since the last call from outside is done, or a pause, or some number of them. */
    private void interpret(long most) {
        long left = most;
        while (true) {
            final Forth.Step[] code = program.routines.get(frames[fp - 3]).steps;
            int p = frames[fp - 2];
            final int mark = frames[fp - 1];
            while (true) {
                if (left-- == 0) {
                    frames[fp - 2] = p;
                    return;
                }
                final Forth.Step s = code[p];
                final int in = s.in();
                if (sp < in) {
                    throw stop(Forth.Reason.STACK_UNDERFLOW, p);
                }
                final int out = s.out();
                if (out > in && !room(out - in)) {
                    throw stop(Forth.Reason.STACK_OVERFLOW, p);
                }
                final long[] a = stack;
                final int top = sp - 1;
                int next = p + 1;
                switch (s.op) {
                    case PUSH -> a[sp++] = s.n;
                    case SHUFFLE -> {
                        final byte[] w = (byte[]) s.with;
                        final long[] was = Arrays.copyOfRange(a, sp - in, sp);
                        sp -= in;
                        for (byte k : w) {
                            a[sp++] = was[k];
                        }
                    }
                    case DEPTH -> a[sp++] = top + 1;
                    case ADD -> a[--sp - 1] = wrap(a[top - 1] + a[top]);
                    case SUBTRACT -> a[--sp - 1] = wrap(a[top - 1] - a[top]);
                    case TIMES -> a[--sp - 1] = wrap(a[top - 1] * a[top]);
                    case DIVIDE, MODULO, DIVMOD -> {
                        if (a[top] == 0) {
                            throw stop(Forth.Reason.DIVISION_BY_ZERO, p);
                        }
                        final long q = Math.floorDiv(a[top - 1], a[top]);
                        final long r = Math.floorMod(a[top - 1], a[top]);
                        a[top - 1] = s.op == Forth.Op.DIVIDE ? wrap(q) : r;
                        a[top] = wrap(q);
                        sp -= s.op == Forth.Op.DIVMOD ? 0 : 1;
                    }
                    case LEAST -> a[--sp - 1] = Math.min(a[top - 1], a[top]);
                    case MOST -> a[--sp - 1] = Math.max(a[top - 1], a[top]);
                    case INCREASE -> a[top] = wrap(a[top] + s.n);
                    case NEGATE -> a[top] = wrap(-a[top]);
                    case ABSOLUTE -> a[top] = wrap(Math.abs(a[top]));
                    case INVERT -> a[top] = ~a[top];
                    case ONES -> a[top] = ones(a[top], program.bits);
                    case AND -> a[--sp - 1] = a[top - 1] & a[top];
                    case OR -> a[--sp - 1] = a[top - 1] | a[top];
                    case XOR -> a[--sp - 1] = a[top - 1] ^ a[top];
                    case LEFT -> a[--sp - 1] = program.bits == 32 ? (int) a[top - 1] << a[top] : a[top - 1] << a[top];
                    case RIGHT -> a[--sp - 1] = program.bits == 32 ? (int) a[top - 1] >> a[top] : a[top - 1] >> a[top];
                    case EQUAL -> a[--sp - 1] = a[top - 1] == a[top] ? -1 : 0;
                    case DIFFERENT -> a[--sp - 1] = a[top - 1] != a[top] ? -1 : 0;
                    case LESS -> a[--sp - 1] = a[top - 1] < a[top] ? -1 : 0;
                    case LESS_EQUAL -> a[--sp - 1] = a[top - 1] <= a[top] ? -1 : 0;
                    case GREATER -> a[--sp - 1] = a[top - 1] > a[top] ? -1 : 0;
                    case GREATER_EQUAL -> a[--sp - 1] = a[top - 1] >= a[top] ? -1 : 0;
                    case ZERO -> a[top] = a[top] == 0 ? -1 : 0;
                    case GET -> a[sp++] = variables[s.a];
                    case SET -> variables[s.a] = a[--sp];
                    case RAISE -> variables[s.a] = wrap(variables[s.a] + a[--sp]);
                    case JUMP -> next = s.a;
                    case UNLESS -> next = a[--sp] == 0 ? s.a : next;
                    case OF -> {
                        // what is compared stays for the next one
                        sp -= 1;
                        if (a[top - 1] == a[top]) {
                            sp -= 1;
                        } else {
                            next = s.a;
                        }
                    }
                    case SELECT -> {
                        final Forth.Choices c = (Forth.Choices) s.with;
                        final int k = Arrays.binarySearch(c.values(), a[top]);
                        next = k < 0 ? s.a : c.steps()[k];
                        sp -= k < 0 ? 0 : 1;
                    }
                    case DO -> {
                        final long stop = a[top - 1];
                        final long start = a[top];
                        sp -= 2;
                        if (s.b == 0 ? start < stop : start >= stop || all(frames[fp - 3], p, start, stop)) {
                            next = s.a;
                        } else {
                            if (tp + 2 > turns.length) {
                                turns = Arrays.copyOf(turns, turns.length * 2);
                            }
                            turns[tp++] = start;
                            turns[tp++] = stop;
                        }
                    }
                    case LOOP, PLUS_LOOP -> {
                        final long now = ahead(turns[tp - 2], s.op == Forth.Op.LOOP ? 1 : a[--sp]);
                        if (s.b == 0 ? now >= turns[tp - 1] : now < turns[tp - 1]) {
                            turns[tp - 2] = now;
                            next = s.a;
                        }
                    }
                    case INDEX -> a[sp++] = wrap(turns[tp - 2 - 2 * s.a]);
                    case CALL -> {
                        if (fp / 3 >= program.deepest) {
                            throw stop(Forth.Reason.RECURSION, p);
                        }
                        count(s);
                        frames[fp - 2] = next;
                        if (most >= 0 || !compiling || !program.known() && ++heat <= hot) {
                            frame(s.a, 0);
                        } else {
                            heat = 0;
                            if (word(s.a)) {
                                p = next;
                                continue;
                            }
                        }
                    }
                    case RETURN -> {
                        count(s);
                        if (leave()) {
                            return;
                        }
                    }
                    case HALT -> throw stop(Forth.Reason.HALT, p);
                    case PAUSE -> {
                        count(s);
                        frames[fp - 2] = next;
                        return;
                    }
                    case SAY -> say(s.a);
                    case PRINT -> print(a[--sp]);
                    case PRINT_ALL -> printAll(sp);
                    case NEW_LINE -> newLine();
                    case READ -> read(s, p);
                    case WHICH, WHICH_ONLY -> {
                        final long k = inputs[s.a].which((byte[][]) s.with);
                        if (k < 0 && s.op == Forth.Op.WHICH_ONLY) {
                            throw stop(Forth.Reason.ENUMERATION_MISSING, p);
                        }
                        a[sp++] = k;
                    }
                    case PEEK, AHEAD -> {
                        final long v = inputs[s.a].peek(s.op == Forth.Op.PEEK ? 0 : a[top]);
                        if (v < 0) {
                            throw stop(Forth.Reason.READ_BEYOND, p);
                        }
                        sp += s.op == Forth.Op.PEEK ? 1 : 0;
                        a[sp - 1] = v;
                    }
                    case SEEK -> {
                        if (!inputs[s.a].seek(a[top])) {
                            throw stop(Forth.Reason.SEEK_BEYOND, p);
                        }
                        sp--;
                    }
                    case SKIP -> {
                        if (!inputs[s.a].skip(a[top])) {
                            throw stop(Forth.Reason.SKIP_BEYOND, p);
                        }
                        sp--;
                    }
                    case BLANKS -> inputs[s.a].blanks();
                    case LENGTH -> a[sp++] = wrap(inputs[s.a].length());
                    case POSITION -> a[sp++] = wrap(inputs[s.a].position());
                    case END -> a[sp++] = inputs[s.a].atEnd();
                    case WRITE -> outputs[s.a].put(a[--sp]);
                    case WRITE_SUM -> outputs[s.a].add(a[--sp]);
                    case REPEAT -> {
                        if (!outputs[s.a].repeat(a[top])) {
                            throw stop(Forth.Reason.REWIND_BEYOND, p);
                        }
                        sp--;
                    }
                    case COUNT -> a[sp++] = outputs[s.a].n;
                    case REWIND -> {
                        if (!outputs[s.a].rewind(a[top])) {
                            throw stop(Forth.Reason.REWIND_BEYOND, p);
                        }
                        sp--;
                    }
                }
                if (s.op == Forth.Op.CALL || s.op == Forth.Op.RETURN) {
                    // in another word now, or back in the one before
                    if (!ready || fp == 0) {
                        return;
                    }
                    break;
                }
                count(s);
                if (next != p + 1) {
                    // loops that were jumped out of are over
                    tp = mark + 2 * code[next].loops;
                    if (next <= p && most < 0 && ++heat > hot && compiling) {
                        heat = 0;
                        if (enter(frames[fp - 3], next)) {
                            if (!ready) {
                                return;
                            }
                            break;
                        }
                    }
                } else if (s.op == Forth.Op.LOOP || s.op == Forth.Op.PLUS_LOOP) {
                    tp -= 2;
                }
                p = next;
            }
        }
    }

    private void count(Forth.Step s) {
        steps++;
        reads += read(s);
        writes += written(s);
    }

    /** What a step counts for among those that read. */
    static int read(Forth.Step s) {
        return s.op == Forth.Op.READ || s.op == Forth.Op.WHICH || s.op == Forth.Op.WHICH_ONLY ? 1 : 0;
    }

    static int written(Forth.Step s) {
        return s.op == Forth.Op.READ && s.b >= 0 || s.op == Forth.Op.WRITE || s.op == Forth.Op.WRITE_SUM || s.op == Forth.Op.REPEAT ? 1 : 0;
    }

    private void read(Forth.Step s, int p) {
        final Tape.In x = inputs[s.a];
        final Tape.Format f = s.format();
        final Tape.Out y = s.b < 0 ? null : outputs[s.b];
        if (f.many()) {
            if (s.out() == 0) {
                if (!Tape.many(x, f, y, stack[sp - 1])) {
                    throw stop(x, p);
                }
                sp--;
                return;
            }
            final int k = toStack(s, x, sp);
            if (k < 0) {
                throw x.wrong == null ? stop(Forth.Reason.STACK_OVERFLOW, p) : stop(x, p);
            }
            sp = k;
            return;
        }
        x.wrong = null;
        if (f.form() == Tape.Form.QUOTED) {
            final long n = x.quoted(y);
            if (n < 0) {
                throw stop(x, p);
            }
            stack[sp++] = n;
        } else if (y == null) {
            final long v = f.form().real ? (long) x.real(f) : x.whole(f);
            if (x.wrong != null) {
                throw stop(x, p);
            }
            stack[sp++] = wrap(v);
        } else if (!Tape.many(x, f, y, 1)) {
            throw stop(x, p);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What compiled words call
    // ------------------------------------------------------------------------------------------------------------------

    /** Where a loop is after some more, at the last number there is when that is beyond. */
    static long ahead(long now, long more) {
        final long v = now + more;
        return ((now ^ v) & (more ^ v)) < 0 ? more < 0 ? Long.MIN_VALUE : Long.MAX_VALUE : v;
    }

    static long ones(long v, int bits) {
        return Long.bitCount(bits == 32 ? v & 0xffffffffL : v);
    }

    /** Reads as many numbers as the top of a stack so high says to the stack; its height then, or -1. */
    int toStack(Forth.Step s, Tape.In x, int height) {
        final long count = Math.max(0, stack[height - 1]);
        sp = height - 1;
        x.wrong = null;
        // before there is made room for them: there may be far fewer
        final long least = s.format().form() == Tape.Form.BITS ? s.format().bits() : Math.max(1, s.format().form().bytes) * 8L;
        if (count > x.left() * 8 / least) {
            x.wrong = Forth.Reason.READ_BEYOND;
        } else if (count > program.room - sp || !room((int) count)) {
            sp = height;
            return -1;
        }
        final long before = stack[height - 1];
        if (x.wrong != null || !Tape.many(x, s.format(), s.b < 0 ? null : outputs[s.b], stack, sp, (int) count)) {
            stack[height - 1] = before;
            sp = height;
            return -1;
        }
        if (program.bits == 32) {
            for (int i = 0; i < count; i++) {
                stack[sp + i] = (int) stack[sp + i];
            }
        }
        return sp + (int) count;
    }

    int toStack(int routine, int step, int height) {
        final Forth.Step s = step(routine, step);
        return toStack(s, inputs[s.a], height);
    }

    /** Reads as many numbers as are asked for to an output. */
    boolean toOutput(int routine, int step, long count) {
        final Forth.Step s = step(routine, step);
        return Tape.many(inputs[s.a], s.format(), outputs[s.b], count);
    }

    long which(int routine, int step) {
        final Forth.Step s = step(routine, step);
        return inputs[s.a].which((byte[][]) s.with);
    }

    private Forth.Step step(int routine, int step) {
        return program.routines.get(routine).steps[step];
    }

    /** All turns of a loop that only takes numbers apart, if they are many and there is enough to read for them. */
    boolean all(int routine, int step, long start, long stop) {
        final long n = stop - start;
        if (n < MANY) {
            return false;
        }
        final Forth.Step s = step(routine, step);
        if (!(s.with instanceof Tape.Turns t) || !t.all(inputs, outputs, n)) {
            return false;
        }
        // as many as one turn after another
        steps += n * (s.a - step - 1);
        reads += n * t.takes().size();
        writes += n * t.takes().size();
        return true;
    }

    void say(int text) {
        tell(new String(program.strings.get(text), StandardCharsets.UTF_8));
    }

    void print(long v) {
        tell(v + " ");
    }

    void newLine() {
        tell("\n");
    }

    void printAll(int height) {
        final StringBuilder sb = new StringBuilder("<").append(height).append("> ");
        for (int i = 0; i < height; i++) {
            sb.append(stack[i]).append(' ');
        }
        tell(sb + "<- top ");
    }

    private void tell(String s) {
        if (listener != null) {
            listener.accept(s);
        }
        if (said.length() < TALK) {
            said.append(s);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Between here and there
    // ------------------------------------------------------------------------------------------------------------------

    /** Goes on in a class of its own from a step of the word that is being done. False when there is none. */
    private boolean enter(int routine, int step) {
        final ForthJit.Code c = program.compiled(routine, step);
        if (c == null) {
            compiling = false;
            return false;
        }
        frames[fp - 2] = step;
        deep = fp / 3;
        deepest = Math.min(program.deepest, deep + DEEP);
        leaves = 0;
        final int h = c.run(this, sp, routine);
        if (h >= 0) {
            sp = h;
            leave();
        } else {
            fp -= 3;
            tp = frames[fp + 2];
            back();
        }
        return true;
    }

    /** Does a word there. Whether it is done; otherwise it goes on here. */
    private boolean word(int routine) {
        final ForthJit.Code c = program.compiled(routine, 0);
        if (c == null) {
            compiling = false;
            frame(routine, 0);
            return false;
        }
        deep = fp / 3 + 1;
        deepest = Math.min(program.deepest, deep + DEEP);
        leaves = 0;
        final int h = c.run(this, sp, routine);
        if (h >= 0) {
            sp = h;
            return true;
        }
        back();
        return false;
    }

    /** What a compiled word leaves that gives up: where its loops are, then its number and the step to go on with. */
    void turn(long now, long stop) {
        if (leaves + 2 > left.length) {
            left = Arrays.copyOf(left, left.length * 2);
        }
        left[leaves++] = now;
        left[leaves++] = stop;
    }

    void left(int routine, int step, int loops, long steps, long reads, long writes) {
        turn(loops, routine);
        turn(step, 0);
        // the steps of a block count when it begins: those that come still are done here
        final ForthJit.Shape h = program.shapes().of(routine);
        this.steps += steps - h.restSteps[step];
        this.reads += reads - h.restReads[step];
        this.writes += writes - h.restWrites[step];
    }

    void count(long steps, long reads, long writes) {
        this.steps += steps;
        this.reads += reads;
        this.writes += writes;
    }

    /** The frames that compiled words left, the innermost first, put where they are here. */
    private void back() {
        int at = leaves;
        while (at > 0) {
            final int step = (int) left[at - 2];
            final int routine = (int) left[at - 3];
            final int loops = (int) left[at - 4];
            at -= 4 + 2 * loops;
            frame(routine, step);
            while (tp + 2 * loops > turns.length) {
                turns = Arrays.copyOf(turns, turns.length * 2);
            }
            System.arraycopy(left, at, turns, tp, 2 * loops);
            tp += 2 * loops;
        }
        leaves = 0;
    }

    /** The loops of the word at the top, for a class that goes on in it. */
    long turn(int k) {
        return turns[frames[fp - 1] + k];
    }

    /** Never to go to a class, to be compared with. */
    Machine slow() {
        compiling = false;
        return this;
    }

    /** To go there as soon as it can. */
    Machine quick() {
        hot = -1;
        return this;
    }
}
