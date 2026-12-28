package com.sphere.core.sheaf;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Writes a plan as a class: one loop over the places, every step of the plan in its body, in the numbers of the processor
 * nearest to their types (an int for a small integer or a boolean, a float for a float), so that the machine can compute
 * several places at once. An operation is a call of its method in {@link Arith}, which the machine writes in place.
 */
final class Jit {

    private static final ClassDesc SELF = ClassDesc.of("com.sphere.core.sheaf.Fused");
    private static final ClassDesc ARITH = ClassDesc.of("com.sphere.core.sheaf.Arith");
    private static final ClassDesc KERNEL = ClassDesc.ofDescriptor("Lcom/sphere/core/sheaf/Plan$Kernel;");
    private static final ClassDesc FLOAT = ConstantDescs.CD_Float;
    private static final MethodTypeDesc RUN = MethodTypeDesc.ofDescriptor("([Ljava/lang/Object;[I[J[DLjava/lang/Object;III)V");

    /** Where the arguments of run lie. */
    private static final int ARRAYS = 1;
    private static final int FROMS = 2;
    private static final int LONGS = 3;
    private static final int DOUBLES = 4;
    private static final int OUT = 5;
    private static final int AT = 6;
    private static final int FROM = 7;
    private static final int TO = 8;

    /** The methods of Arith, as "name(descriptor)". */
    private static final Set<String> METHODS = new HashSet<>();

    static {
        for (Method m : Arith.class.getDeclaredMethods()) {
            final StringBuilder sb = new StringBuilder(m.getName()).append('(');
            for (Class<?> p : m.getParameterTypes()) {
                sb.append(p.descriptorString());
            }
            METHODS.add(sb.append(')').toString());
        }
    }

    private Jit() {
    }

    static Plan.Kernel compile(Plan p) throws ReflectiveOperationException {
        final byte[] b = ClassFile.of().build(SELF, c -> c
            .withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
            .withInterfaceSymbols(KERNEL)
            .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, k -> k
                .aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void).return_())
            .withMethodBody("run", RUN, ClassFile.ACC_PUBLIC, k -> new Writer(p, k).body()));
        final Class<?> made = MethodHandles.lookup().defineHiddenClass(b, true).lookupClass();
        return (Plan.Kernel) made.getDeclaredConstructor().newInstance();
    }

    /** The register a type is computed in. */
    private static TypeKind reg(DType t) {
        return switch (t.kind) {
            case BOOL, INT8, INT16, INT32, UINT8, UINT16 -> TypeKind.INT;
            case UINT32, INT64, UINT64, DATETIME, TIMEDELTA -> TypeKind.LONG;
            case FLOAT16, FLOAT32 -> TypeKind.FLOAT;
            default -> TypeKind.DOUBLE;
        };
    }

    private static String letter(TypeKind k) {
        return switch (k) {
            case INT -> "I";
            case LONG -> "J";
            case FLOAT -> "F";
            default -> "D";
        };
    }

    private static String cell(DType t) {
        return switch (t.kind) {
            case BOOL, INT8, UINT8 -> "[B";
            case INT16, UINT16, FLOAT16 -> "[S";
            case INT32, UINT32 -> "[I";
            case FLOAT32 -> "[F";
            case FLOAT64 -> "[D";
            default -> "[J";
        };
    }

    private static final class Writer {
        private final Plan p;
        private final CodeBuilder k;
        private final List<Plan.Step> steps;
        /** For each step the variable holding its number or its place; for each array of the plan, its variable and its first place. */
        private final int[] value;
        private final int[] array;
        private final int[] base;
        private int i;

        Writer(Plan p, CodeBuilder k) {
            this.p = p;
            this.k = k;
            this.steps = p.steps;
            this.value = new int[steps.size()];
            this.array = new int[p.arrayCount()];
            this.base = new int[p.arrayCount()];
        }

        void body() {
            final int[] slotUsed = new int[p.arrayCount()];
            for (int s = 0; s < steps.size(); s++) {
                before(s, slotUsed);
            }
            // the array to write to, and what turns a place into a place of it
            final int out = k.allocateLocal(TypeKind.REFERENCE);
            k.aload(OUT).checkcast(ClassDesc.ofDescriptor(cell(p.type))).astore(out);
            final int shift = k.allocateLocal(TypeKind.INT);
            k.iload(AT).iload(FROM).isub().istore(shift);
            i = k.allocateLocal(TypeKind.INT);
            for (int s = 0; s < steps.size(); s++) {
                if (value[s] == 0) {
                    value[s] = k.allocateLocal(steps.get(s).type() == null ? TypeKind.INT : reg(steps.get(s).type()));
                }
            }
            final Label top = k.newLabel();
            final Label end = k.newLabel();
            k.iload(FROM).istore(i);
            k.labelBinding(top);
            k.iload(i).iload(TO).if_icmpge(end);
            for (int s = 0; s < steps.size(); s++) {
                step(s);
            }
            k.aload(out).iload(shift).iload(i).iadd();
            k.loadLocal(reg(p.type), value[p.root]);
            store(p.type);
            k.iinc(i, 1).goto_(top);
            k.labelBinding(end);
            k.return_();
        }

        /** What does not change along the loop: arrays, constants, the numbers of runs. */
        private void before(int s, int[] seen) {
            final Plan.Step t = steps.get(s);
            switch (t.what()) {
                case LOOK, READ -> {
                    if (seen[t.slot()] == 0) {
                        seen[t.slot()] = 1;
                        array[t.slot()] = k.allocateLocal(TypeKind.REFERENCE);
                        base[t.slot()] = k.allocateLocal(TypeKind.INT);
                        k.aload(ARRAYS).loadConstant(t.slot()).aaload()
                            .checkcast(ClassDesc.ofDescriptor(t.type() == null ? "[I" : cell(t.type()))).astore(array[t.slot()]);
                        k.aload(FROMS).loadConstant(t.slot()).iaload().istore(base[t.slot()]);
                    }
                }
                case CONSTANT -> {
                    value[s] = k.allocateLocal(reg(t.type()));
                    if (t.type().isDiscrete()) {
                        k.aload(LONGS).loadConstant(t.slot()).laload();
                        convert(TypeKind.LONG, reg(t.type()));
                    } else {
                        k.aload(DOUBLES).loadConstant(t.slot()).daload();
                        convert(TypeKind.DOUBLE, reg(t.type()));
                    }
                    k.storeLocal(reg(t.type()), value[s]);
                }
                default -> {
                }
            }
        }

        private void place(int address) {
            k.iload(address == Plan.DIRECT ? i : value[address]);
        }

        private void step(int s) {
            final Plan.Step t = steps.get(s);
            switch (t.what()) {
                case CONSTANT -> {
                    return;
                }
                case LOOK -> {
                    k.aload(array[t.slot()]).iload(base[t.slot()]);
                    place(t.a());
                    k.iadd().iaload().istore(value[s]);
                    return;
                }
                case RUN -> {
                    k.aload(LONGS).loadConstant(t.slot()).laload().l2i();
                    k.aload(LONGS).loadConstant(t.slot() + 1).laload().l2i();
                    place(t.a());
                    k.imul().iadd().istore(value[s]);
                    return;
                }
                case COUNT -> {
                    k.aload(LONGS).loadConstant(t.slot()).laload();
                    k.aload(LONGS).loadConstant(t.slot() + 1).laload();
                    place(t.a());
                    k.i2l().lmul().ladd();
                }
                case READ -> {
                    k.aload(array[t.slot()]).iload(base[t.slot()]);
                    place(t.a());
                    k.iadd();
                    load(t.type());
                }
                case APPLY -> apply(t);
            }
            k.storeLocal(reg(t.type()), value[s]);
        }

        private void get(int s) {
            k.loadLocal(reg(steps.get(s).type()), value[s]);
        }

        private void apply(Plan.Step t) {
            final Op op = t.op();
            final DType in = t.in();
            if (op == Op.CAST) {
                get(t.a());
                cast(in, t.type());
                return;
            }
            final TypeKind have = reg(in);
            if (op == Op.CHOOSE) {
                get(t.a());
                get(t.b());
                get(t.c());
                call("where", "I" + letter(have) + letter(have), letter(have));
                return;
            }
            final boolean unsigned = in.kind == DType.Kind.UINT64 && METHODS.contains(op.method + "U" + sign(op.arity, TypeKind.LONG));
            final String name = unsigned ? op.method + "U" : op.method;
            // in the register the operands are in, when Arith does it there; else in the wider one
            final TypeKind use = METHODS.contains(name + sign(op.arity, have)) ? have
                : have == TypeKind.INT ? TypeKind.LONG : TypeKind.DOUBLE;
            if (!METHODS.contains(name + sign(op.arity, use))) {
                throw new IllegalStateException("no " + name + " of " + in.name());
            }
            get(t.a());
            convert(have, use);
            if (op.arity > 1) {
                get(t.b());
                convert(have, use);
            }
            final String args = letter(use).repeat(op.arity);
            if (t.type().isBool() && op.rule != Op.Rule.LOGIC && op.rule != Op.Rule.SAME && op.rule != Op.Rule.BITS) {
                call(name, args, "Z");
                return;
            }
            call(name, args, letter(use));
            if (in.isDiscrete()) {
                convert(use, TypeKind.LONG.equals(use) && have == TypeKind.INT ? TypeKind.INT : use);
                wrap(t.type(), have);
            } else {
                convert(use, have);
                if (in.kind == DType.Kind.FLOAT16) {
                    call("roundHalf", "F", "F");
                }
            }
        }

        private static String sign(int arity, TypeKind k) {
            return "(" + letter(k).repeat(arity) + ")";
        }

        private void call(String name, String args, String gives) {
            k.invokestatic(ARITH, name, MethodTypeDesc.ofDescriptor("(" + args + ")" + gives));
        }

        /** Between registers, no type being changed: what widens or narrows without a rule of its own. */
        private void convert(TypeKind from, TypeKind to) {
            if (from == to) {
                return;
            }
            switch (letter(from) + letter(to)) {
                case "IJ" -> k.i2l();
                case "IF" -> k.i2f();
                case "ID" -> k.i2d();
                case "JI" -> k.l2i();
                case "JF" -> k.l2f();
                case "JD" -> k.l2d();
                case "FI" -> k.f2l().l2i();
                case "FJ" -> k.f2l();
                case "FD" -> k.f2d();
                case "DI" -> k.d2l().l2i();
                case "DJ" -> k.d2l();
                case "DF" -> k.d2f();
                default -> throw new IllegalStateException();
            }
        }

        /** Keeps the bits a discrete type has. */
        private void wrap(DType t, TypeKind have) {
            switch (t.kind) {
                case BOOL -> {
                    if (have == TypeKind.LONG) {
                        k.loadConstant(0L);
                        call("notEqual", "JJ", "Z");
                    } else {
                        k.loadConstant(0);
                        call("notEqual", "II", "Z");
                    }
                }
                case INT8 -> k.i2b();
                case INT16 -> k.i2s();
                case UINT8 -> k.loadConstant(0xFF).iand();
                case UINT16 -> k.loadConstant(0xFFFF).iand();
                case UINT32 -> k.loadConstant(0xFFFFFFFFL).land();
                default -> {
                }
            }
        }

        private void cast(DType from, DType to) {
            final TypeKind a = reg(from);
            final TypeKind b = reg(to);
            if (to.isBool()) {
                switch (a) {
                    case INT -> {
                        k.loadConstant(0);
                        call("notEqual", "II", "Z");
                    }
                    case LONG -> {
                        k.loadConstant(0L);
                        call("notEqual", "JJ", "Z");
                    }
                    case FLOAT -> {
                        k.loadConstant(0f);
                        call("notEqual", "FF", "Z");
                    }
                    default -> {
                        k.loadConstant(0.0);
                        call("notEqual", "DD", "Z");
                    }
                }
                return;
            }
            if (to.isDiscrete()) {
                if (to.kind == DType.Kind.UINT64 && !from.isDiscrete()) {
                    convert(a, TypeKind.DOUBLE);
                    call("doubleToUnsigned", "D", "J");
                    return;
                }
                convert(a, b);
                wrap(to, b);
                return;
            }
            if (from.kind == DType.Kind.UINT64) {
                call("unsignedToDouble", "J", "D");
                convert(TypeKind.DOUBLE, b);
            } else {
                convert(a, b);
            }
            if (to.kind == DType.Kind.FLOAT16) {
                call("roundHalf", "F", "F");
            }
        }

        private void load(DType t) {
            switch (t.kind) {
                case BOOL, INT8 -> k.baload();
                case UINT8 -> k.baload().loadConstant(0xFF).iand();
                case INT16 -> k.saload();
                case UINT16 -> k.saload().loadConstant(0xFFFF).iand();
                case INT32 -> k.iaload();
                case UINT32 -> k.iaload().i2l().loadConstant(0xFFFFFFFFL).land();
                case FLOAT16 -> {
                    k.saload();
                    k.invokestatic(FLOAT, "float16ToFloat", MethodTypeDesc.ofDescriptor("(S)F"));
                }
                case FLOAT32 -> k.faload();
                case FLOAT64 -> k.daload();
                default -> k.laload();
            }
        }

        private void store(DType t) {
            switch (t.kind) {
                case BOOL, INT8, UINT8 -> k.i2b().bastore();
                case INT16, UINT16 -> k.i2s().sastore();
                case INT32 -> k.iastore();
                case UINT32 -> k.l2i().iastore();
                case FLOAT16 -> {
                    k.invokestatic(FLOAT, "floatToFloat16", MethodTypeDesc.ofDescriptor("(F)S"));
                    k.sastore();
                }
                case FLOAT32 -> k.fastore();
                case FLOAT64 -> k.dastore();
                default -> k.lastore();
            }
        }
    }
}
