package com.sphere.core.sheaf;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An array made one element after another, its type found on the way. A place first given integers may later get a real
 * number, nothing, or a string: it becomes what holds all of them, and what was already there is not moved. With a type given
 * at the start nothing else is accepted, and the answer is of that type exactly.
 *
 * <pre>{@code
 * Builder b = new Builder();
 * b.beginRecord().field("pt").add(12.5).field("hits").beginList().add(1).add(4).endList().endRecord();
 * Sheaf events = b.snapshot();
 * }</pre>
 */
public final class Builder {

    // ------------------------------------------------------------------------------------------------------------------
    // One place
    // ------------------------------------------------------------------------------------------------------------------

    /** The elements given at one place of the structure: of one kind, or of several, or missing. */
    static final class Node {
        /** The type they must be of; null when any will do. */
        private final Type expected;
        int length;
        /** Where each is among those of its kind; null while all are of one and none is missing. */
        private Grow.Ints at;
        /** Which kind each is of; null while there is one. */
        private Grow.Bytes tags;
        private final List<Slot> slots = new ArrayList<>(1);
        private Slot last;

        Node(Type expected) {
            this.expected = expected instanceof Type.Unknown ? null : expected;
        }

        private void put(Slot s) {
            if (at != null) {
                at.add(s.size());
                if (tags != null) {
                    tags.add(s.number);
                }
            }
            length++;
        }

        private void places() {
            if (at == null) {
                at = new Grow.Ints();
                at.run(0, 1, length);
            }
        }

        void missing(int n) {
            if (n > 0) {
                places();
                at.run(Index.NOWHERE, 0, n);
                if (tags != null) {
                    tags.run(0, n);
                }
                length += n;
            }
        }

        private <S extends Slot> S add(S s) {
            if (expected != null && !allows(expected, s)) {
                throw new IllegalArgumentException("element " + length + " is " + s.what() + ", where " + expected.text() + " is expected");
            }
            s.number = (byte) slots.size();
            slots.add(s);
            if (slots.size() > 127) {
                throw new IllegalArgumentException("more than 127 types at one place");
            }
            if (slots.size() == 2) {
                places();
                tags = new Grow.Bytes();
                tags.run(0, length);
            }
            last = s;
            return s;
        }

        private static boolean allows(Type t, Slot s) {
            return switch (t) {
                case Type.Opt o -> allows(o.of(), s);
                case Type.Cat c -> allows(c.of(), s);
                case Type.Uni u -> u.types().stream().anyMatch(k -> allows(k, s));
                case Type.Num n -> n.of().isTime() ? s instanceof Times || s instanceof Numbers || s instanceof Strings
                    : n.of().isBool() ? s instanceof Bools || s instanceof Numbers : s instanceof Numbers || s instanceof Bools
                    || n.of().isComplex() && s instanceof Records k && !k.tuple;
                case Type.Str _ -> s instanceof Strings;
                case Type.ListOf _ -> s instanceof Lists;
                case Type.Rec r -> s instanceof Records k && (r.names() == null) == k.tuple;
                case Type.Unknown _ -> true;
            };
        }

        /** The tuple that is expected here; null when that may be something else. */
        Type.Rec tuple() {
            final Type.Rec r = part(expected, Type.Rec.class);
            return r != null && r.names() == null ? r : null;
        }

        /** Whether a list may be here, as far as is known. */
        boolean mayBeList() {
            return expected == null || part(expected, Type.ListOf.class) != null;
        }

        /** The part of the expected type that is of a kind. */
        private static <T extends Type> T part(Type t, Class<T> kind) {
            return switch (t) {
                case null -> null;
                case Type.Opt o -> part(o.of(), kind);
                case Type.Cat c -> part(c.of(), kind);
                case Type.Uni u -> {
                    // when several are of the kind, which one is known at the end only
                    final List<T> all = u.types().stream().map(k -> part(k, kind)).filter(k -> k != null).toList();
                    yield all.size() == 1 ? all.get(0) : null;
                }
                default -> kind.isInstance(t) ? kind.cast(t) : null;
            };
        }

        private Numbers numbers() {
            if (last instanceof Numbers n) {
                return n;
            }
            for (Slot s : slots) {
                if (s instanceof Numbers n) {
                    last = n;
                    return n;
                }
            }
            return add(new Numbers());
        }

        void integer(long v) {
            final Numbers n = numbers();
            put(n);
            n.add(v);
        }

        /** An integer from 2^63 to 2^64 - 1, given by its bits. */
        void unsigned(long bits) {
            final Numbers n = numbers();
            put(n);
            n.addUnsigned(bits);
        }

        void real(double v) {
            final Numbers n = numbers();
            put(n);
            n.add(v);
        }

        void complex(double re, double im) {
            final Numbers n = numbers();
            put(n);
            n.add(re, im);
        }

        void bool(boolean v) {
            Bools b = null;
            if (last instanceof Bools k) {
                b = k;
            } else {
                for (Slot s : slots) {
                    b = s instanceof Bools k ? k : b;
                }
                if (b == null) {
                    b = add(new Bools());
                }
                last = b;
            }
            put(b);
            b.values.add(v ? 1 : 0);
        }

        void time(long count, DType type) {
            Times t = null;
            for (Slot s : slots) {
                t = s instanceof Times k && k.type.equals(type) ? k : t;
            }
            if (t == null) {
                t = add(new Times(type));
            }
            put(t);
            t.values.add(count);
        }

        /** The slot of strings, whose bytes are then given to it, and {@link Strings#end} said. */
        Strings text(boolean raw) {
            Strings t = null;
            if (last instanceof Strings k && k.raw == raw) {
                t = k;
            } else {
                for (Slot s : slots) {
                    t = s instanceof Strings k && k.raw == raw ? k : t;
                }
                if (t == null) {
                    t = add(new Strings(raw));
                }
                last = t;
            }
            put(t);
            return t;
        }

        void text(byte[] b, boolean raw) {
            final Strings s = text(raw);
            s.data.add(b, 0, b.length);
            s.end();
        }

        /** A list begins: its elements go to {@link Lists#content} until {@link Lists#end}. */
        Lists list() {
            Lists l = null;
            if (last instanceof Lists k) {
                l = k;
            } else {
                for (Slot s : slots) {
                    l = s instanceof Lists k ? k : l;
                }
                if (l == null) {
                    final Type.ListOf t = part(expected, Type.ListOf.class);
                    l = add(new Lists(new Node(t == null ? null : t.of())));
                }
                last = l;
            }
            put(l);
            return l;
        }

        /** A record begins, of a name or none. */
        Records record(String name) {
            Records r = null;
            if (last instanceof Records k && !k.tuple && java.util.Objects.equals(k.given, name)) {
                r = k;
            } else {
                for (Slot s : slots) {
                    r = s instanceof Records k && !k.tuple && java.util.Objects.equals(k.given, name) ? k : r;
                }
                if (r == null) {
                    r = add(new Records(name, false, part(expected, Type.Rec.class)));
                }
                last = r;
            }
            put(r);
            r.begin();
            return r;
        }

        Records tuple(int size) {
            Records r = null;
            for (Slot s : slots) {
                r = s instanceof Records k && k.tuple && k.nodes.size() == size ? k : r;
            }
            if (r == null) {
                r = new Records(null, true, part(expected, Type.Rec.class));
                while (r.nodes.size() < size) {
                    r.nodes.add(new Node(null));
                    r.names.add(Integer.toString(r.nodes.size() - 1));
                }
                r = add(r);
            }
            last = r;
            put(r);
            r.begin();
            return r;
        }

        Layout layout() {
            if (slots.isEmpty()) {
                return length == 0 ? new Layout.Nothing() : Layout.options(Index.constant(Index.NOWHERE, length), new Layout.Nothing());
            }
            if (slots.size() == 1) {
                final Layout x = slots.get(0).layout();
                return at == null ? x : Layout.options(Index.of(at.array()), x);
            }
            final Index where = Index.of(at.array());
            final byte[] all = tags.array();
            final List<Layout> kinds = slots.stream().map(Slot::layout).toList();
            if (where.isTotal()) {
                return simple(Layout.variants(all, where, kinds, Meta.NONE));
            }
            final Index valid = where.valid();
            final byte[] some = new byte[valid.length];
            for (int i = 0; i < some.length; i++) {
                some[i] = all[valid.at(i)];
            }
            return Layout.options(where.ranks(), simple(Layout.variants(some, where.present(), kinds, Meta.NONE)));
        }

        private static Layout simple(Layout x) {
            return x instanceof Layout.Variants v ? Merge.simplify(v) : x;
        }
    }

    /** The elements of one kind at one place. */
    private abstract static class Slot {
        byte number;

        abstract int size();

        abstract Layout layout();

        abstract String what();
    }

    private static final class Bools extends Slot {
        final Grow.Bytes values = new Grow.Bytes();

        @Override
        int size() {
            return values.size();
        }

        @Override
        Layout layout() {
            return new Layout.Numbers(Column.of(DType.BOOL, values.array()));
        }

        @Override
        String what() {
            return "a boolean";
        }
    }

    /** Integers until a real number comes, real numbers until a complex one does. */
    private static final class Numbers extends Slot {
        private final Grow.Longs re = new Grow.Longs();
        private Grow.Longs im;
        private boolean real;
        /** Among the integers, one was less than 0; one was beyond 2^63, and they are unsigned. */
        private boolean negative;
        private boolean big;

        @Override
        int size() {
            return re.size();
        }

        void add(long v) {
            if (v < 0 && !real) {
                if (big) {
                    add((double) v);
                    return;
                }
                negative = true;
            }
            re.add(real ? Double.doubleToRawLongBits(v) : v);
            if (im != null) {
                im.add(0);
            }
        }

        void addUnsigned(long bits) {
            if (real || negative) {
                add(Arith.unsignedToDouble(bits));
                return;
            }
            big = true;
            re.add(bits);
        }

        private void toReal() {
            if (!real) {
                real = true;
                final boolean unsigned = big;
                re.each(k -> Double.doubleToRawLongBits(unsigned ? Arith.unsignedToDouble(k) : (double) k));
            }
        }

        void add(double v) {
            toReal();
            re.add(Double.doubleToRawLongBits(v));
            if (im != null) {
                im.add(0);
            }
        }

        void add(double v, double w) {
            if (im == null) {
                im = new Grow.Longs();
                for (int i = 0, n = re.size(); i < n; i++) {
                    im.add(0);
                }
            }
            toReal();
            re.add(Double.doubleToRawLongBits(v));
            im.add(Double.doubleToRawLongBits(w));
        }

        @Override
        Layout layout() {
            if (!real) {
                return new Layout.Numbers(Column.of(big ? DType.UINT64 : DType.INT64, re.array()));
            }
            final double[] d = new double[im == null ? re.size() : 2 * re.size()];
            re.doubles(d, 0, im == null ? 1 : 2);
            if (im != null) {
                im.doubles(d, 1, 2);
            }
            return new Layout.Numbers(Column.of(im == null ? DType.FLOAT64 : DType.COMPLEX128, d));
        }

        @Override
        String what() {
            return "a number";
        }
    }

    private static final class Times extends Slot {
        final DType type;
        final Grow.Longs values = new Grow.Longs();

        Times(DType type) {
            this.type = type;
        }

        @Override
        int size() {
            return values.size();
        }

        @Override
        Layout layout() {
            return new Layout.Numbers(Column.of(type, values.array()));
        }

        @Override
        String what() {
            return "a time";
        }
    }

    static final class Strings extends Slot {
        final boolean raw;
        final Grow.Bytes data = new Grow.Bytes();
        private final Grow.Ints offsets = new Grow.Ints().add(0);

        Strings(boolean raw) {
            this.raw = raw;
        }

        void end() {
            offsets.add(data.size());
        }

        @Override
        int size() {
            return offsets.size() - 1;
        }

        @Override
        Layout layout() {
            return new Layout.Text(Spans.offsets(offsets.array()), Column.of(DType.UINT8, data.array()), raw, Meta.NONE);
        }

        @Override
        String what() {
            return raw ? "bytes" : "a string";
        }
    }

    static final class Lists extends Slot {
        final Node content;
        private final Grow.Ints offsets = new Grow.Ints().add(0);

        Lists(Node content) {
            this.content = content;
        }

        void end() {
            offsets.add(content.length);
        }

        @Override
        int size() {
            return offsets.size() - 1;
        }

        @Override
        Layout layout() {
            return new Layout.Lists(Spans.offsets(offsets.array()), content.layout());
        }

        @Override
        String what() {
            return "a list";
        }
    }

    static final class Records extends Slot {
        /** What the records are called: as they are given, and as the type that is expected calls those that are given without a name. */
        private final String given;
        private final String name;
        private final boolean tuple;
        /** Whether only the fields of the type given are taken. */
        final boolean closed;
        final List<String> names = new ArrayList<>();
        final List<Node> nodes = new ArrayList<>();
        /** The names as they are written in JSON, without their quotes. */
        final List<byte[]> keys = new ArrayList<>();
        private int count;
        private int filled;
        /** The field that comes next when they are given in the order of the record before. */
        int next;

        Records(String name, boolean tuple, Type.Rec expected) {
            this.given = name;
            this.name = name != null || expected == null ? name : expected.meta().record();
            this.tuple = tuple;
            this.closed = expected != null;
            if (expected != null) {
                for (int i = 0; i < expected.types().size(); i++) {
                    names.add(expected.names() == null ? Integer.toString(i) : expected.names().get(i));
                    nodes.add(new Node(expected.types().get(i)));
                    keys.add(names.get(i).getBytes(StandardCharsets.UTF_8));
                }
            }
        }

        void begin() {
            next = 0;
            filled = 0;
        }

        /** Where the value of a field goes; null when the type given has no such field. */
        Node field(String field) {
            int i = next < names.size() && names.get(next).equals(field) ? next : names.indexOf(field);
            if (i < 0) {
                if (closed || tuple) {
                    return null;
                }
                i = names.size();
                names.add(field);
                keys.add(field.getBytes(StandardCharsets.UTF_8));
                final Node n = new Node(null);
                n.missing(count);
                nodes.add(n);
            }
            return field(i);
        }

        Node field(int i) {
            final Node n = nodes.get(i);
            if (n.length != count) {
                throw new IllegalArgumentException("field '" + names.get(i) + "' is given twice in record " + count);
            }
            next = i + 1;
            filled++;
            return n;
        }

        void end() {
            count++;
            if (filled != nodes.size() || tuple) {
                for (Node n : nodes) {
                    n.missing(count - n.length);
                }
            }
        }

        @Override
        int size() {
            return count;
        }

        @Override
        Layout layout() {
            final List<Layout> c = new ArrayList<>();
            for (Node n : nodes) {
                final Layout x = n.layout();
                c.add(x.length > count ? x.slice(0, count) : x);
            }
            return new Layout.Fields(tuple ? null : names, c, count, Meta.named(name));
        }

        @Override
        String what() {
            return tuple ? "a tuple" : "a record";
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Giving elements one by one
    // ------------------------------------------------------------------------------------------------------------------

    private final Type type;
    private Node root;
    private Node here;
    private final List<Object> open = new ArrayList<>();

    public Builder() {
        this(null);
    }

    /** For elements of one type, such as {@code Type.of("var * {pt: float32, charge: int8}")}. */
    public Builder(Type type) {
        this.type = type;
        clear();
    }

    /** Forgets all that was given. */
    public Builder clear() {
        root = new Node(type);
        here = root;
        open.clear();
        return this;
    }

    Node root() {
        return root;
    }

    /** How many elements there are; one that is not finished does not count. */
    public int length() {
        return open.isEmpty() ? root.length : root.length - 1;
    }

    private Node next() {
        if (here == null) {
            throw new IllegalStateException("say which field comes next before its value");
        }
        final Node n = here;
        if (!open.isEmpty() && open.get(open.size() - 1) instanceof Records r) {
            if (r.tuple && r.next < r.nodes.size()) {
                here = r.field(r.next);
            } else {
                here = null;
            }
        }
        return n;
    }

    public Builder missing() {
        next().missing(1);
        return this;
    }

    public Builder add(boolean v) {
        next().bool(v);
        return this;
    }

    public Builder add(int v) {
        next().integer(v);
        return this;
    }

    public Builder add(long v) {
        next().integer(v);
        return this;
    }

    public Builder add(double v) {
        next().real(v);
        return this;
    }

    public Builder add(double re, double im) {
        next().complex(re, im);
        return this;
    }

    public Builder add(String s) {
        if (s == null) {
            return missing();
        }
        next().text(s.getBytes(StandardCharsets.UTF_8), false);
        return this;
    }

    public Builder add(byte[] raw) {
        next().text(raw, true);
        return this;
    }

    /** Any value: lists, maps, records of Java and arrays go in with all they hold. */
    public Builder add(Object v) {
        value(next(), v);
        return this;
    }

    /** A copy of an element of an array. */
    public Builder add(Sheaf from, int i) {
        copy(next(), from.layout(), i);
        return this;
    }

    public Builder beginList() {
        final Lists l = next().list();
        open.add(l);
        here = l.content;
        return this;
    }

    public Builder endList() {
        if (open.isEmpty() || !(open.get(open.size() - 1) instanceof Lists l)) {
            throw new IllegalStateException("no list is open");
        }
        l.end();
        close();
        return this;
    }

    public Builder beginRecord() {
        return beginRecord(null);
    }

    public Builder beginRecord(String name) {
        open.add(next().record(name));
        here = null;
        return this;
    }

    /** The field the next value is for. */
    public Builder field(String name) {
        if (open.isEmpty() || !(open.get(open.size() - 1) instanceof Records r) || r.tuple) {
            throw new IllegalStateException("no record is open");
        }
        here = r.field(name);
        if (here == null) {
            throw new IllegalArgumentException("no field '" + name + "' in " + type.text());
        }
        return this;
    }

    public Builder endRecord() {
        if (open.isEmpty() || !(open.get(open.size() - 1) instanceof Records r) || r.tuple) {
            throw new IllegalStateException("no record is open");
        }
        r.end();
        close();
        return this;
    }

    /** A tuple begins; its values follow in order. */
    public Builder beginTuple(int size) {
        final Records r = next().tuple(size);
        open.add(r);
        here = size == 0 ? null : r.field(0);
        return this;
    }

    public Builder endTuple() {
        if (open.isEmpty() || !(open.get(open.size() - 1) instanceof Records r) || !r.tuple) {
            throw new IllegalStateException("no tuple is open");
        }
        r.end();
        close();
        return this;
    }

    private void close() {
        open.remove(open.size() - 1);
        if (open.isEmpty()) {
            here = root;
            return;
        }
        final Object o = open.get(open.size() - 1);
        if (o instanceof Lists l) {
            here = l.content;
        } else {
            final Records r = (Records) o;
            // where next() had put it before the inner one began
            here = r.tuple && r.next <= r.nodes.size() && r.next > 0 && r.nodes.get(r.next - 1).length == r.count ? r.nodes.get(r.next - 1) : null;
        }
    }

    /** What was given so far; more may be given after. */
    public Sheaf snapshot() {
        return Sheaf.of(layout());
    }

    Layout layout() {
        final Layout x = root.layout();
        final Layout y = open.isEmpty() ? x : x.slice(0, root.length - 1);
        return type == null ? y : Shapes.enforce(y, type);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Values of Java
    // ------------------------------------------------------------------------------------------------------------------

    /** The elements of a list, an array... as an array. */
    static Layout of(Iterable<?> values, Type type) {
        final Builder b = new Builder(type);
        for (Object v : values) {
            value(b.root, v);
        }
        return b.layout();
    }

    private static final BigInteger LEAST = BigInteger.valueOf(Long.MIN_VALUE);
    private static final BigInteger MOST = BigInteger.valueOf(Long.MAX_VALUE);

    static void value(Node n, Object v) {
        switch (v) {
            case null -> n.missing(1);
            case Boolean b -> n.bool(b);
            case Double d -> n.real(d);
            case Float f -> n.real(f);
            case BigInteger b -> {
                if (b.compareTo(LEAST) >= 0 && b.compareTo(MOST) <= 0) {
                    n.integer(b.longValue());
                } else if (b.signum() > 0 && b.bitLength() == 64) {
                    n.unsigned(b.longValue());
                } else {
                    n.real(b.doubleValue());
                }
            }
            case BigDecimal b -> n.real(b.doubleValue());
            case Number k -> n.integer(k.longValue());
            case Complex c -> n.complex(c.re(), c.im());
            case Moment m -> n.time(m.count(), m.type());
            case Type.Shaped s -> n.text(s.toString().getBytes(StandardCharsets.UTF_8), false);
            case CharSequence s -> n.text(s.toString().getBytes(StandardCharsets.UTF_8), false);
            case Character c -> n.text(c.toString().getBytes(StandardCharsets.UTF_8), false);
            case byte[] b -> n.text(b, true);
            case Enum<?> e -> n.text(e.name().getBytes(StandardCharsets.UTF_8), false);
            case Optional<?> o -> value(n, o.orElse(null));
            case Layout.Tuple t -> {
                final Records r = n.tuple(t.size());
                for (int i = 0; i < t.size(); i++) {
                    value(r.field(i), t.get(i));
                }
                r.end();
            }
            case Map<?, ?> m -> {
                final Records r = n.record(null);
                m.forEach((k, x) -> put(r, String.valueOf(k), x));
                r.end();
            }
            case Sheaf s when s.isSingle() -> copy(n, s.layout(), 0);
            case Sheaf s -> {
                final Lists l = n.list();
                for (int i = 0; i < s.length(); i++) {
                    copy(l.content, s.layout(), i);
                }
                l.end();
            }
            case Iterable<?> it -> {
                final Lists l = n.list();
                for (Object x : it) {
                    value(l.content, x);
                }
                l.end();
            }
            case Object[] a -> value(n, Arrays.asList(a));
            case double[] a -> {
                final Lists l = n.list();
                for (double x : a) {
                    l.content.real(x);
                }
                l.end();
            }
            case float[] a -> {
                final Lists l = n.list();
                for (float x : a) {
                    l.content.real(x);
                }
                l.end();
            }
            case long[] a -> {
                final Lists l = n.list();
                for (long x : a) {
                    l.content.integer(x);
                }
                l.end();
            }
            case int[] a -> {
                final Lists l = n.list();
                for (int x : a) {
                    l.content.integer(x);
                }
                l.end();
            }
            case short[] a -> {
                final Lists l = n.list();
                for (short x : a) {
                    l.content.integer(x);
                }
                l.end();
            }
            case boolean[] a -> {
                final Lists l = n.list();
                for (boolean x : a) {
                    l.content.bool(x);
                }
                l.end();
            }
            case Instant t -> n.time(Numerals.count(t, "ns"), DType.datetime("ns"));
            case ZonedDateTime t -> n.time(Numerals.count(t.toInstant(), "ns"), DType.datetime("ns"));
            case LocalDateTime t -> n.time(Numerals.count(t, "ns"), DType.datetime("ns"));
            case LocalDate t -> n.time(Numerals.count(t, "D"), DType.datetime("D"));
            case java.util.Date t -> n.time(t.getTime(), DType.datetime("ms"));
            case Duration t -> n.time(Numerals.count(t, "ns"), DType.timedelta("ns"));
            case ZoneId z -> n.text(z.getId().getBytes(StandardCharsets.UTF_8), false);
            case Record r -> record(n, r);
            case java.util.OptionalDouble o -> value(n, o.isPresent() ? (Object) o.getAsDouble() : null);
            case java.util.OptionalLong o -> value(n, o.isPresent() ? (Object) o.getAsLong() : null);
            case java.util.OptionalInt o -> value(n, o.isPresent() ? (Object) (long) o.getAsInt() : null);
            case java.util.stream.BaseStream<?, ?> s -> {
                final Lists l = n.list();
                for (var i = s.iterator(); i.hasNext();) {
                    value(l.content, i.next());
                }
                l.end();
            }
            case Views.Seen m -> copy(n, Views.element(m), 0);
            default -> throw new IllegalArgumentException("no array holds a " + v.getClass().getName());
        }
    }

    private static void put(Records r, String name, Object v) {
        final Node f = r.field(name);
        if (f != null) {
            value(f, v);
        }
    }

    /** A record of Java: its components are the fields, and its class the name. */
    private static void record(Node n, Record r) {
        final Records out = n.record(r.getClass().getSimpleName());
        for (RecordComponent c : r.getClass().getRecordComponents()) {
            try {
                c.getAccessor().setAccessible(true);
                put(out, c.getName(), c.getAccessor().invoke(r));
            } catch (IllegalAccessException | InvocationTargetException e) {
                throw new IllegalArgumentException("cannot read " + c.getName() + " of " + r.getClass().getName(), e);
            }
        }
        out.end();
    }

    /** A copy of an element of an array, whatever it is. */
    static void copy(Node n, Layout x, int i) {
        switch (x.now()) {
            case Layout.Nothing _ -> throw new IndexOutOfBoundsException(i);
            case Layout.Numbers y -> {
                final Column c = y.column;
                if (c.type.isBool()) {
                    n.bool(c.truth(i));
                } else if (c.type.isTime()) {
                    n.time(c.whole(i), c.type);
                } else if (c.type.kind == DType.Kind.UINT64 && c.whole(i) < 0) {
                    n.unsigned(c.whole(i));
                } else if (c.type.isInteger()) {
                    n.integer(c.whole(i));
                } else if (c.type.isComplex()) {
                    n.complex(c.real(i), c.imaginary(i));
                } else {
                    n.real(c.real(i));
                }
            }
            case Layout.Text y -> {
                final Strings s = n.text(y.raw);
                s.data.add(y.data(), y.spans.lo(i), y.spans.hi(i));
                s.end();
            }
            case Layout.Lists y -> {
                final Lists l = n.list();
                for (int e = y.spans.lo(i), end = y.spans.hi(i); e < end; e++) {
                    copy(l.content, y.content, e);
                }
                l.end();
            }
            case Layout.Options y -> {
                if (y.index.at(i) < 0) {
                    n.missing(1);
                } else {
                    copy(n, y.content, y.index.at(i));
                }
            }
            case Layout.Fields y -> {
                final Records r = y.isTuple() ? n.tuple(y.contents.size()) : n.record(y.meta.record());
                for (int k = 0; k < y.contents.size(); k++) {
                    final Node f = y.isTuple() ? r.field(k) : r.field(y.name(k));
                    if (f != null) {
                        copy(f, y.contents.get(k), i);
                    }
                }
                r.end();
            }
            case Layout.Variants y -> copy(n, y.contents.get(y.tags[i]), y.index.at(i));
            case Layout.Coded y -> copy(n, y.dictionary, y.codes.at(i));
            case Layout.Later _ -> throw new IllegalStateException();
        }
    }
}
