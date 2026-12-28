package com.sphere.core.sheaf;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Writes the words of a {@link Forth} program as methods. Where it is known how high the stack is, which it is in nearly all
 * programs, each place of it is a variable of the method, and nothing is left of the stack when the machine code is made. Where
 * paths of different heights meet the stack is put in memory and taken from there again.
 *
 * <p>Everything out of the ordinary, too few numbers on the stack, an input that ends, a pause, is dealt with in one way: the
 * method writes back what it holds in variables and returns, leaving word of the step that is next. The machine does that step
 * itself, and says what is wrong with it if there is something wrong.
 */
final class ForthJit {

    private static final ClassDesc SELF = ClassDesc.of("com.sphere.core.sheaf.Words");
    private static final ClassDesc CODE = ClassDesc.ofDescriptor("Lcom/sphere/core/sheaf/ForthJit$Code;");
    private static final ClassDesc MACHINE = ClassDesc.of("com.sphere.core.sheaf.Machine");
    private static final ClassDesc TAPE = ClassDesc.of("com.sphere.core.sheaf.Tape");
    private static final ClassDesc IN = ClassDesc.ofDescriptor("Lcom/sphere/core/sheaf/Tape$In;");
    private static final ClassDesc OUT = ClassDesc.ofDescriptor("Lcom/sphere/core/sheaf/Tape$Out;");
    private static final ClassDesc REASON = ClassDesc.ofDescriptor("Lcom/sphere/core/sheaf/Forth$Reason;");
    private static final ClassDesc LONGS = ClassDesc.ofDescriptor("[J");
    private static final ClassDesc MATH = ClassDesc.of("java.lang.Math");
    private static final MethodTypeDesc RUN = MethodTypeDesc.ofDescriptor("(Lcom/sphere/core/sheaf/Machine;II)I");
    private static final MethodTypeDesc WORD = MethodTypeDesc.ofDescriptor("(Lcom/sphere/core/sheaf/Machine;I)I");

    private ForthJit() {
    }

    /** The words of a program, or the rest of one from some step on; the height of the stack after it, or -1 when it gave up. */
    interface Code {
        int run(Machine m, int sp, int routine);
    }

    /** All words from their beginnings when the routine is -1; else that one from a step on, and those it calls. */
    static Code compile(Forth p, int routine, int step) throws ReflectiveOperationException {
        final Shapes shapes = p.shapes();
        final byte[] b = ClassFile.of().build(SELF, c -> {
            c.withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                .withInterfaceSymbols(CODE)
                .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, k -> k
                    .aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_())
                .withMethodBody("run", RUN, ClassFile.ACC_PUBLIC, k -> {
                    k.aload(1).iload(2);
                    if (routine >= 0) {
                        k.invokestatic(SELF, "rest", WORD).ireturn();
                        return;
                    }
                    final List<SwitchCase> cases = new ArrayList<>();
                    final List<Label> labels = new ArrayList<>();
                    for (Forth.Routine r : p.routines) {
                        labels.add(k.newLabel());
                        cases.add(SwitchCase.of(r.number, labels.getLast()));
                    }
                    k.iload(3).tableswitch(0, labels.size() - 1, labels.get(0), cases);
                    for (int i = 0; i < labels.size(); i++) {
                        k.labelBinding(labels.get(i)).invokestatic(SELF, "word" + i, WORD).ireturn();
                    }
                });
            for (Forth.Routine r : p.routines) {
                c.withMethodBody("word" + r.number, WORD, ClassFile.ACC_STATIC, k -> new Writer(p, r, shapes, k).body(0));
            }
            if (routine >= 0) {
                c.withMethodBody("rest", WORD, ClassFile.ACC_STATIC, k -> new Writer(p, p.routines.get(routine), shapes, k).body(step));
            }
        });
        return (Code) MethodHandles.lookup().defineHiddenClass(b, true).lookupClass().getDeclaredConstructor().newInstance();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // How high the stack is
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * What is known of the stack in a word. Its steps lie in regions in which the height is the same each time a step is come
     * to, counted from where the region begins; the first region begins with the word, others where paths of different heights
     * meet or after a step that only the numbers say the effect of.
     */
    static final class Shape {
        /** The region of each step, -1 for one that is never come to, and the height before it. */
        final int[] region;
        final int[] height;
        /** Steps where a region or a run of steps without jumps begins. */
        final boolean[] start;
        final boolean[] first;
        /** For each region, how much below its beginning it takes and how much above it goes. */
        int[] need;
        int[] most;
        /** The steps that come still in the run a step is in, itself with them, and those among them that read and write. */
        final int[] restSteps;
        final int[] restReads;
        final int[] restWrites;
        /** Whether it always takes and leaves the same; whether it ever comes to its end. */
        boolean constant;
        boolean ends;
        int in;
        int out;

        Shape(int n) {
            region = new int[n];
            height = new int[n];
            start = new boolean[n];
            first = new boolean[n];
            restSteps = new int[n + 1];
            restReads = new int[n + 1];
            restWrites = new int[n + 1];
        }
    }

    /** Where a step leads, how high the stack is there, and whether that is known. */
    private record Edge(int to, int height, boolean known) {
    }

    /** The shapes of all words of a program. What a word does to the stack may depend on itself: it is found by going round. */
    static final class Shapes {
        private final Shape[] all;

        Shapes(Forth p) {
            this.all = new Shape[p.routines.size()];
            // a word whose effect is not the same once is not looked at for a better one, nor one that goes on changing
            final boolean[] loose = new boolean[all.length];
            boolean same = false;
            for (int round = 0; !same; round++) {
                same = true;
                for (Forth.Routine r : p.routines) {
                    final Shape was = all[r.number];
                    final Shape now = look(r);
                    loose[r.number] |= now.ends && !now.constant;
                    if (was != null && was.ends && (now.in != was.in || now.out != was.out)) {
                        loose[r.number] |= round > 8;
                    }
                    now.constant &= !loose[r.number];
                    same &= was != null && was.ends == now.ends && was.constant == now.constant && (was.in == now.in && was.out == now.out || !now.constant);
                    all[r.number] = now;
                }
            }
        }

        Shape of(int routine) {
            return all[routine];
        }

        private List<Edge> after(Forth.Step s, int p, int h) {
            return switch (s.op) {
                case JUMP -> List.of(new Edge(s.a, h, true));
                case UNLESS -> List.of(new Edge(p + 1, h - 1, true), new Edge(s.a, h - 1, true));
                case OF -> List.of(new Edge(p + 1, h - 2, true), new Edge(s.a, h - 1, true));
                case SELECT -> {
                    final List<Edge> out = new ArrayList<>();
                    out.add(new Edge(s.a, h, true));
                    for (int t : ((Forth.Choices) s.with).steps()) {
                        out.add(new Edge(t, h - 1, true));
                    }
                    yield out;
                }
                case DO -> List.of(new Edge(p + 1, h - 2, true), new Edge(s.a, h - 2, true));
                case LOOP -> List.of(new Edge(p + 1, h, true), new Edge(s.a, h, true));
                case PLUS_LOOP -> List.of(new Edge(p + 1, h - 1, true), new Edge(s.a, h - 1, true));
                case CALL -> {
                    final Shape c = all[s.a];
                    yield c == null || !c.ends ? List.of() : List.of(new Edge(p + 1, h - c.in + c.out, c.constant));
                }
                case RETURN, HALT -> List.of();
                default -> List.of(new Edge(p + 1, h - s.in() + Math.max(0, s.out()), s.out() >= 0));
            };
        }

        /** How far below the height before it a step looks. */
        private int takes(Forth.Step s) {
            return s.op == Forth.Op.CALL ? all[s.a] != null && all[s.a].constant ? all[s.a].in : 0 : s.op == Forth.Op.OF ? 2 : s.in();
        }

        private Shape look(Forth.Routine r) {
            final Forth.Step[] code = r.steps;
            final boolean[] fresh = new boolean[code.length];
            while (true) {
                final Shape h = new Shape(code.length);
                Arrays.fill(h.region, -1);
                System.arraycopy(fresh, 0, h.start, 0, code.length);
                h.start[0] = true;
                h.first[0] = true;
                final Deque<Integer> todo = new ArrayDeque<>();
                final Map<Integer, Integer> regions = new TreeMap<>();
                h.region[0] = 0;
                regions.put(0, 0);
                todo.add(0);
                boolean again = false;
                int out = Integer.MIN_VALUE;
                boolean one = true;
                while (!todo.isEmpty() && !again) {
                    final int p = todo.poll();
                    if (code[p].op == Forth.Op.RETURN) {
                        one &= h.region[p] == 0 && (!h.ends || out == h.height[p]);
                        out = h.height[p];
                        h.ends = true;
                    }
                    final List<Edge> edges = after(code[p], p, h.height[p]);
                    for (Edge e : edges) {
                        if (edges.size() > 1 || e.to != p + 1 || !e.known) {
                            h.first[e.to] = true;
                        }
                        final boolean begins = h.start[e.to];
                        final int region = begins ? regions.computeIfAbsent(e.to, k -> regions.size()) : h.region[p];
                        final int height = begins ? 0 : e.height;
                        if (!begins && !e.known || h.region[e.to] >= 0 && (h.region[e.to] != region || h.height[e.to] != height)) {
                            fresh[e.to] = true;
                            again = true;
                            break;
                        }
                        if (h.region[e.to] < 0) {
                            h.region[e.to] = region;
                            h.height[e.to] = height;
                            todo.add(e.to);
                        }
                    }
                }
                if (again) {
                    continue;
                }
                h.need = new int[regions.size()];
                h.most = new int[regions.size()];
                for (int p = 0; p < code.length; p++) {
                    final int g = h.region[p];
                    if (g >= 0) {
                        h.first[p] |= h.start[p];
                        h.need[g] = Math.max(h.need[g], takes(code[p]) - h.height[p]);
                        h.most[g] = Math.max(h.most[g], h.height[p] + 1);
                        for (Edge e : after(code[p], p, h.height[p])) {
                            h.most[g] = Math.max(h.most[g], e.height);
                            // where it goes to numbers that are below what it began with these are needed
                            h.need[g] = Math.max(h.need[g], -e.height);
                        }
                    }
                }
                for (int p = code.length - 1; p >= 0; p--) {
                    if (h.region[p] < 0) {
                        continue;
                    }
                    final boolean last = p + 1 == code.length || h.first[p + 1] || h.region[p + 1] < 0 || code[p].op == Forth.Op.PAUSE;
                    h.restSteps[p] = 1 + (last ? 0 : h.restSteps[p + 1]);
                    h.restReads[p] = Machine.read(code[p]) + (last ? 0 : h.restReads[p + 1]);
                    h.restWrites[p] = Machine.written(code[p]) + (last ? 0 : h.restWrites[p + 1]);
                }
                h.constant = one && h.ends;
                h.in = h.need[0];
                h.out = h.constant ? out + h.in : 0;
                return h;
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // A method
    // ------------------------------------------------------------------------------------------------------------------

    private static final class Writer {
        private final Forth p;
        private final Forth.Routine r;
        private final Forth.Step[] code;
        private final Shapes shapes;
        private final Shape h;
        private final CodeBuilder k;

        /** The variables: the machine, the height of the stack, then these. */
        private static final int M = 0;
        private static final int SP = 1;
        private final int stack;
        private final int base;
        private final int where;
        private final int vars;
        private final int steps;
        private final int reads;
        private final int writes;
        private final int spare;
        private final int[] in;
        private final int[] out;
        private final int[] now;
        private final int[] stop;
        /** The variable of the place where a region begins, those above it and below. */
        private final int slots;

        private final Label[] labels;
        private final Label[] regions;
        /** What is written at the end: how to give up at a step, and what is common to several of those. */
        private final Map<Integer, Label> exits = new TreeMap<>();
        private final Map<Long, Label> spills = new HashMap<>();
        private final Map<Integer, Label> ends = new TreeMap<>();
        private final List<Runnable> later = new ArrayList<>();

        Writer(Forth p, Forth.Routine r, Shapes shapes, CodeBuilder k) {
            this.p = p;
            this.r = r;
            this.code = r.steps;
            this.shapes = shapes;
            this.h = shapes.of(r.number);
            this.k = k;
            stack = k.allocateLocal(TypeKind.REFERENCE);
            base = k.allocateLocal(TypeKind.INT);
            where = k.allocateLocal(TypeKind.INT);
            vars = k.allocateLocal(TypeKind.REFERENCE);
            steps = k.allocateLocal(TypeKind.LONG);
            reads = k.allocateLocal(TypeKind.LONG);
            writes = k.allocateLocal(TypeKind.LONG);
            spare = k.allocateLocal(TypeKind.LONG);
            in = new int[p.inputs.size()];
            out = new int[p.outputs.size()];
            int loops = 0;
            for (Forth.Step s : code) {
                loops = Math.max(loops, s.loops);
                switch (s.op) {
                    case READ -> {
                        in[s.a] = -1;
                        if (s.b >= 0) {
                            out[s.b] = -1;
                        }
                    }
                    case WHICH, WHICH_ONLY, PEEK, AHEAD, SEEK, SKIP, BLANKS, LENGTH, POSITION, END -> in[s.a] = -1;
                    case WRITE, WRITE_SUM, REPEAT, COUNT, REWIND -> out[s.a] = -1;
                    default -> {
                    }
                }
            }
            for (int i = 0; i < in.length; i++) {
                in[i] = in[i] == 0 ? 0 : k.allocateLocal(TypeKind.REFERENCE);
            }
            for (int i = 0; i < out.length; i++) {
                out[i] = out[i] == 0 ? 0 : k.allocateLocal(TypeKind.REFERENCE);
            }
            now = new int[loops];
            stop = new int[loops];
            for (int i = 0; i < loops; i++) {
                now[i] = k.allocateLocal(TypeKind.LONG);
                stop[i] = k.allocateLocal(TypeKind.LONG);
            }
            final int below = Arrays.stream(h.need).max().orElse(0);
            final int above = Arrays.stream(h.most).max().orElse(0);
            int low = 0;
            for (int i = 0; i < below + above + 1; i++) {
                final int v = k.allocateLocal(TypeKind.LONG);
                low = i == 0 ? v : low;
            }
            slots = low + 2 * below;
            labels = new Label[code.length];
            regions = new Label[code.length];
            for (int i = 0; i < code.length; i++) {
                labels[i] = h.first[i] && h.region[i] >= 0 ? k.newLabel() : null;
                regions[i] = h.start[i] && h.region[i] >= 0 ? k.newLabel() : null;
            }
        }

        private int slot(int height) {
            return slots + 2 * height;
        }

        private void load(int height) {
            k.lload(slot(height));
        }

        private void store(int height) {
            k.lstore(slot(height));
        }

        /** The methods of the machine and of the inputs and outputs. */
        private void machine(String name, String type) {
            k.invokevirtual(MACHINE, name, MethodTypeDesc.ofDescriptor(type));
        }

        private void in(String name, String type) {
            k.invokevirtual(IN, name, MethodTypeDesc.ofDescriptor(type));
        }

        private void out(String name, String type) {
            k.invokevirtual(OUT, name, MethodTypeDesc.ofDescriptor(type));
        }

        void body(int entry) {
            k.aload(M).getfield(MACHINE, "stack", LONGS).astore(stack);
            k.aload(M).getfield(MACHINE, "variables", LONGS).astore(vars);
            for (int v : new int[] {steps, reads, writes}) {
                k.lconst_0().lstore(v);
            }
            for (int i = 0; i < in.length; i++) {
                if (in[i] != 0) {
                    k.aload(M).getfield(MACHINE, "inputs", IN.arrayType()).loadConstant(i).aaload().astore(in[i]);
                }
            }
            for (int i = 0; i < out.length; i++) {
                if (out[i] != 0) {
                    k.aload(M).getfield(MACHINE, "outputs", OUT.arrayType()).loadConstant(i).aaload().astore(out[i]);
                }
            }
            if (entry == 0) {
                k.goto_(regions[0]);
            } else {
                for (int i = 0; i < code[entry].loops; i++) {
                    k.aload(M).loadConstant(2 * i);
                    machine("turn", "(I)J");
                    k.lstore(now[i]);
                    k.aload(M).loadConstant(2 * i + 1);
                    machine("turn", "(I)J");
                    k.lstore(stop[i]);
                }
                if (h.start[entry]) {
                    k.goto_(regions[entry]);
                } else {
                    take(entry, h.region[entry], h.height[entry]);
                    k.goto_(labels[entry]);
                }
            }
            boolean open = false;
            for (int i = 0; i < code.length; i++) {
                if (h.region[i] < 0) {
                    open = false;
                    continue;
                }
                if (regions[i] != null) {
                    if (open) {
                        // what comes before goes on here
                        k.goto_(regions[i]);
                    }
                    k.labelBinding(regions[i]);
                    take(i, h.region[i], 0);
                }
                if (labels[i] != null) {
                    k.labelBinding(labels[i]);
                    count(i);
                }
                open = step(i, code[i], h.height[i]);
            }
            for (int i = 0; i < later.size(); i++) {
                later.get(i).run();
            }
            exits.forEach((at, label) -> {
                k.labelBinding(label).loadConstant(at).istore(where).goto_(spill(h.region[at], h.height[at], code[at].loops));
            });
            spills.forEach((key, label) -> {
                final int g = (int) (key >>> 40);
                final int height = (int) (key >>> 20 & 0xfffff) - (1 << 19);
                k.labelBinding(label);
                keep(g, height);
                k.aload(M).iload(base).loadConstant(height).iadd().putfield(MACHINE, "sp", ConstantDescs.CD_int);
                k.goto_(end((int) (key & 0xfffff)));
            });
            ends.forEach((loops, label) -> {
                k.labelBinding(label);
                for (int i = 0; i < loops; i++) {
                    k.aload(M).lload(now[i]).lload(stop[i]);
                    machine("turn", "(JJ)V");
                }
                k.aload(M).loadConstant(r.number).iload(where).loadConstant(loops).lload(steps).lload(reads).lload(writes);
                machine("left", "(IIIJJJ)V");
                k.iconst_m1().ireturn();
            });
        }

        /** Counts the steps of a run that begins. */
        private void count(int at) {
            add(steps, h.restSteps[at]);
            add(reads, h.restReads[at]);
            add(writes, h.restWrites[at]);
        }

        private void add(int variable, int n) {
            if (n > 0) {
                k.lload(variable).loadConstant((long) n).ladd().lstore(variable);
            }
        }

        /** Takes the stack from memory, where a region begins or at some height in it. Gives up at the step when that cannot be. */
        private void take(int at, int region, int height) {
            final int need = h.need[region];
            final Label no = k.newLabel();
            final Label yes = k.newLabel();
            if (height != 0) {
                k.iload(SP).loadConstant(height).isub().istore(base);
            } else {
                k.iload(SP).istore(base);
            }
            if (need > 0 || height > 0) {
                k.iload(base).loadConstant(need).if_icmplt(no);
            }
            final int more = Math.max(1, h.most[region]);
            k.iload(base).loadConstant(more).iadd().aload(stack).arraylength().if_icmple(yes);
            k.aload(M).iload(SP).putfield(MACHINE, "sp", ConstantDescs.CD_int);
            k.aload(M).loadConstant(more - height);
            machine("room", "(I)Z");
            k.ifeq(no);
            k.aload(M).getfield(MACHINE, "stack", LONGS).astore(stack);
            k.labelBinding(yes);
            for (int i = -need; i < height; i++) {
                k.aload(stack).iload(base).loadConstant(i).iadd().laload();
                store(i);
            }
            later.add(() -> {
                k.labelBinding(no);
                k.aload(M).iload(SP).putfield(MACHINE, "sp", ConstantDescs.CD_int);
                // its run of steps has not begun, and what comes still is taken off
                count(at);
                k.loadConstant(at).istore(where).goto_(end(code[at].loops));
            });
        }

        /** Puts the stack in memory, as high as it is. */
        private void keep(int region, int height) {
            for (int i = -h.need[region]; i < height; i++) {
                k.aload(stack).iload(base).loadConstant(i).iadd();
                load(i);
                k.lastore();
            }
        }

        private Label exit(int at) {
            return exits.computeIfAbsent(at, a -> k.newLabel());
        }

        private Label spill(int region, int height, int loops) {
            return spills.computeIfAbsent((long) region << 40 | (long) (height + (1 << 19)) << 20 | loops, a -> k.newLabel());
        }

        private Label end(int loops) {
            return ends.computeIfAbsent(loops, a -> k.newLabel());
        }

        /** Whether a step can be gone to with nothing to be done between. */
        private boolean near(int to, int region, int height) {
            return !h.start[to] && h.region[to] == region && h.height[to] == height;
        }

        /** Where to jump to for a step, when the stack is so high. */
        private Label to(int to, int region, int height) {
            if (near(to, region, height)) {
                return labels[to];
            }
            final Label l = k.newLabel();
            later.add(() -> {
                k.labelBinding(l);
                go(to, region, height);
            });
            return l;
        }

        private void go(int to, int region, int height) {
            if (near(to, region, height)) {
                k.goto_(labels[to]);
                return;
            }
            keep(region, height);
            k.iload(base).loadConstant(height).iadd().istore(SP).goto_(regions[to]);
        }

        /** Goes on with the step after one; whether that is the one written next. */
        private boolean on(int to, int region, int height) {
            if (near(to, region, height)) {
                return true;
            }
            go(to, region, height);
            return false;
        }

        private void wrap() {
            if (p.bits == 32) {
                k.l2i().i2l();
            }
        }

        /** Writes a step; whether it goes on to the next one written. */
        private boolean step(int at, Forth.Step s, int top) {
            final int g = h.region[at];
            switch (s.op) {
                case PUSH -> {
                    k.loadConstant(s.n);
                    store(top);
                }
                case SHUFFLE -> {
                    final byte[] w = (byte[]) s.with;
                    final int from = top - s.a;
                    for (int i = 0; i < w.length; i++) {
                        if (w[i] != i) {
                            load(from + w[i]);
                        }
                    }
                    for (int i = w.length - 1; i >= 0; i--) {
                        if (w[i] != i) {
                            store(from + i);
                        }
                    }
                }
                case DEPTH -> {
                    k.iload(base).loadConstant(top).iadd().i2l();
                    store(top);
                }
                case ADD, SUBTRACT, TIMES, AND, OR, XOR, LEAST, MOST -> {
                    load(top - 2);
                    load(top - 1);
                    switch (s.op) {
                        case ADD -> k.ladd();
                        case SUBTRACT -> k.lsub();
                        case TIMES -> k.lmul();
                        case AND -> k.land();
                        case OR -> k.lor();
                        case XOR -> k.lxor();
                        default -> k.invokestatic(MATH, s.op == Forth.Op.LEAST ? "min" : "max", MethodTypeDesc.ofDescriptor("(JJ)J"));
                    }
                    wrap();
                    store(top - 2);
                }
                case DIVIDE, MODULO, DIVMOD -> {
                    load(top - 1);
                    k.lconst_0().lcmp().ifeq(exit(at));
                    if (s.op != Forth.Op.MODULO) {
                        load(top - 2);
                        load(top - 1);
                        k.invokestatic(MATH, "floorDiv", MethodTypeDesc.ofDescriptor("(JJ)J"));
                        wrap();
                        k.lstore(spare);
                    }
                    if (s.op != Forth.Op.DIVIDE) {
                        load(top - 2);
                        load(top - 1);
                        k.invokestatic(MATH, "floorMod", MethodTypeDesc.ofDescriptor("(JJ)J"));
                        store(top - 2);
                    }
                    if (s.op != Forth.Op.MODULO) {
                        k.lload(spare);
                        store(s.op == Forth.Op.DIVIDE ? top - 2 : top - 1);
                    }
                }
                case INCREASE -> {
                    load(top - 1);
                    k.loadConstant(s.n).ladd();
                    wrap();
                    store(top - 1);
                }
                case NEGATE, ABSOLUTE -> {
                    load(top - 1);
                    if (s.op == Forth.Op.NEGATE) {
                        k.lneg();
                    } else {
                        k.invokestatic(MATH, "abs", MethodTypeDesc.ofDescriptor("(J)J"));
                    }
                    wrap();
                    store(top - 1);
                }
                case INVERT -> {
                    load(top - 1);
                    k.loadConstant(-1L).lxor();
                    store(top - 1);
                }
                case ONES -> {
                    load(top - 1);
                    k.loadConstant(p.bits).invokestatic(MACHINE, "ones", MethodTypeDesc.ofDescriptor("(JI)J"));
                    store(top - 1);
                }
                case LEFT, RIGHT -> {
                    load(top - 2);
                    if (p.bits == 32) {
                        k.l2i();
                    }
                    load(top - 1);
                    k.l2i();
                    if (p.bits == 32) {
                        (s.op == Forth.Op.LEFT ? k.ishl() : k.ishr()).i2l();
                    } else if (s.op == Forth.Op.LEFT) {
                        k.lshl();
                    } else {
                        k.lshr();
                    }
                    store(top - 2);
                }
                case EQUAL, DIFFERENT, LESS, LESS_EQUAL, GREATER, GREATER_EQUAL, ZERO -> {
                    final int x = s.op == Forth.Op.ZERO ? top - 1 : top - 2;
                    final Label no = k.newLabel();
                    final Label end = k.newLabel();
                    load(x);
                    if (s.op == Forth.Op.ZERO) {
                        k.lconst_0();
                    } else {
                        load(top - 1);
                    }
                    k.lcmp();
                    switch (s.op) {
                        case EQUAL, ZERO -> k.ifne(no);
                        case DIFFERENT -> k.ifeq(no);
                        case LESS -> k.ifge(no);
                        case LESS_EQUAL -> k.ifgt(no);
                        case GREATER -> k.ifle(no);
                        default -> k.iflt(no);
                    }
                    k.loadConstant(-1L).goto_(end).labelBinding(no).lconst_0().labelBinding(end);
                    store(x);
                }
                case GET -> {
                    k.aload(vars).loadConstant(s.a).laload();
                    store(top);
                }
                case SET -> {
                    k.aload(vars).loadConstant(s.a);
                    load(top - 1);
                    k.lastore();
                }
                case RAISE -> {
                    k.aload(vars).loadConstant(s.a).dup2().laload();
                    load(top - 1);
                    k.ladd();
                    wrap();
                    k.lastore();
                }
                case JUMP -> {
                    go(s.a, g, top);
                    return false;
                }
                case UNLESS -> {
                    load(top - 1);
                    k.lconst_0().lcmp().ifeq(to(s.a, g, top - 1));
                    return on(at + 1, g, top - 1);
                }
                case OF -> {
                    load(top - 2);
                    load(top - 1);
                    k.lcmp().ifne(to(s.a, g, top - 1));
                    return on(at + 1, g, top - 2);
                }
                case SELECT -> {
                    select((Forth.Choices) s.with, s.a, g, top);
                    return false;
                }
                case DO -> {
                    final int i = now[s.loops];
                    final int n = stop[s.loops];
                    load(top - 1);
                    k.lstore(i);
                    load(top - 2);
                    k.lstore(n);
                    final Label past = to(s.a, g, top - 2);
                    k.lload(i).lload(n).lcmp();
                    if (s.b == 0) {
                        k.iflt(past);
                    } else {
                        k.ifge(past);
                    }
                    if (s.with != null) {
                        final Label few = k.newLabel();
                        k.lload(n).lload(i).lsub().loadConstant((long) Machine.MANY).lcmp().iflt(few);
                        k.aload(M).loadConstant(r.number).loadConstant(at).lload(i).lload(n);
                        machine("all", "(IIJJ)Z");
                        k.ifne(past);
                        k.labelBinding(few);
                    }
                    return on(at + 1, g, top - 2);
                }
                case LOOP, PLUS_LOOP -> {
                    final int i = now[s.loops - 1];
                    final int n = stop[s.loops - 1];
                    final int rest = s.op == Forth.Op.LOOP ? top : top - 1;
                    if (s.op == Forth.Op.LOOP) {
                        k.lload(i).lconst_1().ladd();
                    } else {
                        k.lload(i);
                        load(top - 1);
                        k.invokestatic(MACHINE, "ahead", MethodTypeDesc.ofDescriptor("(JJ)J"));
                    }
                    k.lstore(i).lload(i).lload(n).lcmp();
                    final Label back = to(s.a, g, rest);
                    if (s.b == 0) {
                        k.ifge(back);
                    } else {
                        k.iflt(back);
                    }
                    return on(at + 1, g, rest);
                }
                case INDEX -> {
                    k.lload(now[s.loops - 1 - s.a]);
                    wrap();
                    store(top);
                }
                case CALL -> {
                    return call(at, s, g, top);
                }
                case RETURN -> {
                    keep(g, top);
                    k.aload(M).lload(steps).lload(reads).lload(writes);
                    machine("count", "(JJJ)V");
                    k.iload(base).loadConstant(top).iadd().ireturn();
                    return false;
                }
                case HALT, PAUSE -> {
                    k.goto_(exit(at));
                    return false;
                }
                case SAY, PRINT, NEW_LINE, PRINT_ALL -> {
                    if (s.op == Forth.Op.PRINT_ALL) {
                        keep(g, top);
                    }
                    k.aload(M);
                    switch (s.op) {
                        case SAY -> k.loadConstant(s.a);
                        case PRINT -> load(top - 1);
                        case PRINT_ALL -> k.iload(base).loadConstant(top).iadd();
                        default -> {
                        }
                    }
                    machine(switch (s.op) {
                        case SAY -> "say";
                        case PRINT -> "print";
                        case PRINT_ALL -> "printAll";
                        default -> "newLine";
                    }, s.op == Forth.Op.PRINT ? "(J)V" : s.op == Forth.Op.NEW_LINE ? "()V" : "(I)V");
                }
                case READ -> {
                    return read(at, s, g, top);
                }
                case WHICH, WHICH_ONLY -> {
                    k.aload(M).loadConstant(r.number).loadConstant(at);
                    machine("which", "(II)J");
                    if (s.op == Forth.Op.WHICH_ONLY) {
                        k.lstore(spare).lload(spare).lconst_0().lcmp().iflt(exit(at)).lload(spare);
                    }
                    store(top);
                }
                case PEEK, AHEAD -> {
                    final int x = s.op == Forth.Op.PEEK ? top : top - 1;
                    k.aload(in[s.a]);
                    if (s.op == Forth.Op.PEEK) {
                        k.lconst_0();
                    } else {
                        load(x);
                    }
                    in("peek", "(J)J");
                    k.lstore(spare).lload(spare).lconst_0().lcmp().iflt(exit(at)).lload(spare);
                    store(x);
                }
                case SEEK, SKIP -> {
                    k.aload(in[s.a]);
                    load(top - 1);
                    in(s.op == Forth.Op.SEEK ? "seek" : "skip", "(J)Z");
                    k.ifeq(exit(at));
                }
                case BLANKS -> {
                    k.aload(in[s.a]);
                    in("blanks", "()V");
                }
                case LENGTH, POSITION, END -> {
                    k.aload(in[s.a]);
                    in(s.op == Forth.Op.LENGTH ? "length" : s.op == Forth.Op.POSITION ? "position" : "atEnd", "()J");
                    wrap();
                    store(top);
                }
                case WRITE -> {
                    k.aload(out[s.a]);
                    load(top - 1);
                    k.invokestatic(TAPE, "put" + new Tape.Out("", p.types.get(s.a)).letter(), MethodTypeDesc.ofDescriptor("(Lcom/sphere/core/sheaf/Tape$Out;J)V"));
                }
                case WRITE_SUM -> {
                    k.aload(out[s.a]);
                    load(top - 1);
                    switch (p.types.get(s.a).kind) {
                        case INT64, UINT64 -> k.invokestatic(TAPE, "add8", MethodTypeDesc.ofDescriptor("(Lcom/sphere/core/sheaf/Tape$Out;J)V"));
                        case INT32, UINT32 -> k.invokestatic(TAPE, "add4", MethodTypeDesc.ofDescriptor("(Lcom/sphere/core/sheaf/Tape$Out;J)V"));
                        default -> out("add", "(J)V");
                    }
                }
                case REPEAT, REWIND -> {
                    k.aload(out[s.a]);
                    load(top - 1);
                    out(s.op == Forth.Op.REPEAT ? "repeat" : "rewind", "(J)Z");
                    k.ifeq(exit(at));
                }
                case COUNT -> {
                    k.aload(out[s.a]).getfield(OUT, "n", ConstantDescs.CD_int).i2l();
                    store(top);
                }
            }
            return on(at + 1, g, top - s.in() + s.out());
        }

        private void select(Forth.Choices c, int other, int g, int top) {
            final Label no = to(other, g, top);
            final Map<Integer, Label> known = new HashMap<>();
            final List<SwitchCase> cases = new ArrayList<>();
            for (int i = 0; i < c.values().length; i++) {
                final int step = c.steps()[i];
                if (c.values()[i] == (int) c.values()[i]) {
                    cases.add(SwitchCase.of((int) c.values()[i], known.computeIfAbsent(step, t -> to(t, g, top - 1))));
                } else {
                    // too big for a switch
                    load(top - 1);
                    k.loadConstant(c.values()[i]).lcmp().ifeq(to(step, g, top - 1));
                }
            }
            load(top - 1);
            load(top - 1);
            k.l2i().i2l().lcmp().ifne(no);
            load(top - 1);
            k.l2i().lookupswitch(no, cases);
        }

        private boolean call(int at, Forth.Step s, int g, int top) {
            final Shape c = shapes.of(s.a);
            k.aload(M).getfield(MACHINE, "deep", ConstantDescs.CD_int).aload(M).getfield(MACHINE, "deepest", ConstantDescs.CD_int).if_icmpge(exit(at));
            keep(g, top);
            k.aload(M).dup().getfield(MACHINE, "deep", ConstantDescs.CD_int).iconst_1().iadd().putfield(MACHINE, "deep", ConstantDescs.CD_int);
            k.aload(M).iload(base).loadConstant(top).iadd().invokestatic(SELF, "word" + s.a, WORD).istore(SP);
            final Label gave = k.newLabel();
            k.iload(SP).iflt(gave);
            later.add(() -> {
                k.labelBinding(gave);
                if (h.first[at + 1]) {
                    // the steps that come after it have not been counted yet
                    count(at + 1);
                }
                k.loadConstant(at + 1).istore(where).goto_(end(s.loops));
            });
            if (!c.ends) {
                // it never comes back but by giving up
                k.goto_(gave);
                return false;
            }
            k.aload(M).dup().getfield(MACHINE, "deep", ConstantDescs.CD_int).iconst_1().isub().putfield(MACHINE, "deep", ConstantDescs.CD_int);
            k.aload(M).getfield(MACHINE, "stack", LONGS).astore(stack);
            if (!c.constant) {
                k.goto_(regions[at + 1]);
                return false;
            }
            final int after = top - c.in + c.out;
            for (int i = top - c.in; i < after; i++) {
                k.aload(stack).iload(base).loadConstant(i).iadd().laload();
                store(i);
            }
            return on(at + 1, g, after);
        }

        private boolean read(int at, Forth.Step s, int g, int top) {
            final Tape.Format f = s.format();
            final int x = in[s.a];
            if (f.many() && s.out() < 0) {
                keep(g, top);
                k.aload(M).loadConstant(r.number).loadConstant(at).iload(base).loadConstant(top).iadd();
                machine("toStack", "(III)I");
                k.istore(SP).iload(SP).iflt(exit(at));
                k.aload(M).getfield(MACHINE, "stack", LONGS).astore(stack);
                k.goto_(regions[at + 1]);
                return false;
            }
            if (f.many()) {
                k.aload(M).loadConstant(r.number).loadConstant(at);
                load(top - 1);
                machine("toOutput", "(IIJ)Z");
                k.ifeq(exit(at));
                return on(at + 1, g, top - 1);
            }
            if (f.form() == Tape.Form.QUOTED) {
                k.aload(x).aload(out[s.b]);
                in("quoted", "(Lcom/sphere/core/sheaf/Tape$Out;)J");
                k.lstore(spare).lload(spare).lconst_0().lcmp().iflt(exit(at)).lload(spare);
                store(top);
                return on(at + 1, g, top + 1);
            }
            if (f.bytes() > 0) {
                k.aload(x);
                in("left", "()J");
                k.loadConstant((long) f.bytes()).lcmp().iflt(exit(at));
            }
            final boolean real = f.form().real;
            k.aload(x);
            if (f.form() == Tape.Form.BITS) {
                k.loadConstant(f.bits()).loadConstant(f.big() ? 1 : 0);
                in("bits", "(IZ)J");
            } else {
                in(f.method(), real ? "()D" : "()J");
            }
            if (real) {
                k.dstore(spare);
            } else {
                k.lstore(spare);
            }
            if (f.bytes() == 0) {
                k.aload(x).getfield(IN, "wrong", REASON).ifnonnull(exit(at));
            }
            if (s.b < 0) {
                if (real) {
                    k.dload(spare).d2l();
                } else {
                    k.lload(spare);
                }
                wrap();
                store(top);
                return on(at + 1, g, top + 1);
            }
            final Tape.Out y = new Tape.Out("", p.types.get(s.b));
            k.aload(out[s.b]);
            if (real) {
                k.dload(spare);
            } else {
                k.lload(spare);
            }
            final String type = real ? "(Lcom/sphere/core/sheaf/Tape$Out;D)V" : "(Lcom/sphere/core/sheaf/Tape$Out;J)V";
            k.invokestatic(TAPE, f.form() == Tape.Form.UINT64 && y.real() ? "putUnsigned" : "put" + y.letter(), MethodTypeDesc.ofDescriptor(type));
            return on(at + 1, g, top);
        }
    }
}
