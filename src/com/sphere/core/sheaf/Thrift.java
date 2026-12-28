package com.sphere.core.sheaf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The compact encoding of Thrift, in which Parquet writes its headers. A structure is a map from the numbers of its fields to
 * their values, the types of Java saying those of Thrift: a header that is read can be written again as it was.
 */
final class Thrift {

    private Thrift() {
    }

    static final class Struct {
        private final TreeMap<Integer, Object> fields = new TreeMap<>();

        Struct set(int id, Object value) {
            if (value != null) {
                fields.put(id, value);
            }
            return this;
        }

        boolean has(int id) {
            return fields.containsKey(id);
        }

        Object get(int id) {
            return fields.get(id);
        }

        long whole(int id, long other) {
            return fields.get(id) instanceof Number n ? n.longValue() : other;
        }

        int i4(int id, int other) {
            return fields.get(id) instanceof Number n ? n.intValue() : other;
        }

        boolean flag(int id, boolean other) {
            return fields.get(id) instanceof Boolean b ? b : other;
        }

        byte[] bytes(int id) {
            return (byte[]) fields.get(id);
        }

        String text(int id) {
            return fields.get(id) instanceof byte[] b ? new String(b, StandardCharsets.UTF_8) : null;
        }

        Struct in(int id) {
            return (Struct) fields.get(id);
        }

        List<?> list(int id) {
            return fields.get(id) instanceof List<?> l ? l : List.of();
        }

        List<Struct> structs(int id) {
            return list(id).stream().map(s -> (Struct) s).toList();
        }

        Map<Integer, Object> fields() {
            return fields;
        }

        Struct copy() {
            final Struct s = new Struct();
            s.fields.putAll(fields);
            return s;
        }
    }

    static Struct struct() {
        return new Struct();
    }

    static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------------------------------------

    static Struct read(Bytes.In in) {
        final Struct s = new Struct();
        int id = 0;
        while (true) {
            final int head = in.u1();
            final int type = head & 15;
            if (type == 0) {
                return s;
            }
            id = head >> 4 == 0 ? (int) in.zigzag() : id + (head >> 4);
            s.fields.put(id, type <= 2 ? type == 1 : value(in, type));
        }
    }

    private static Object value(Bytes.In in, int type) {
        return switch (type) {
            case 1, 2 -> in.u1() == 1;
            case 3 -> (byte) in.u1();
            case 4 -> (short) in.zigzag();
            case 5 -> (int) in.zigzag();
            case 6 -> in.zigzag();
            case 7 -> in.f8();
            case 8 -> in.bytes(count(in.varint(), in));
            case 9, 10 -> {
                final int head = in.u1();
                final int n = head >> 4 == 15 ? count(in.varint(), in) : head >> 4;
                final List<Object> l = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    l.add(value(in, head & 15));
                }
                yield l;
            }
            case 11 -> {
                final int n = count(in.varint(), in);
                final List<Object> l = new ArrayList<>();
                final int types = n == 0 ? 0 : in.u1();
                for (int i = 0; i < n; i++) {
                    l.add(List.of(value(in, types >> 4), value(in, types & 15)));
                }
                yield l;
            }
            case 12 -> read(in);
            default -> throw new IllegalArgumentException("a header is damaged: a value of kind " + type);
        };
    }

    private static int count(long n, Bytes.In in) {
        if (n < 0 || n > in.left()) {
            throw new IllegalArgumentException("a header is damaged: " + n + " values in " + in.left() + " bytes");
        }
        return (int) n;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------------------------------------------------------

    static byte[] write(Struct s) {
        final Bytes.Out out = new Bytes.Out();
        write(out, s);
        return out.done();
    }

    static void write(Bytes.Out out, Struct s) {
        int last = 0;
        for (Map.Entry<Integer, Object> f : s.fields.entrySet()) {
            final int id = f.getKey();
            final Object v = f.getValue();
            final int type = v instanceof Boolean b ? b ? 1 : 2 : type(v);
            if (id > last && id - last < 16) {
                out.u1(id - last << 4 | type);
            } else {
                out.u1(type).zigzag(id);
            }
            if (!(v instanceof Boolean)) {
                put(out, v);
            }
            last = id;
        }
        out.u1(0);
    }

    private static int type(Object v) {
        return switch (v) {
            case Boolean _ -> 1;
            case Byte _ -> 3;
            case Short _ -> 4;
            case Integer _ -> 5;
            case Long _ -> 6;
            case Double _ -> 7;
            case byte[] _ -> 8;
            case List<?> _ -> 9;
            case Struct _ -> 12;
            default -> throw new IllegalArgumentException("no value of a header: " + v.getClass());
        };
    }

    private static void put(Bytes.Out out, Object v) {
        switch (v) {
            case Boolean b -> out.u1(b ? 1 : 2);
            case Byte b -> out.u1(b);
            case Short s -> out.zigzag(s);
            case Integer i -> out.zigzag(i);
            case Long l -> out.zigzag(l);
            case Double d -> out.f8(d);
            case byte[] b -> out.varint(b.length).bytes(b);
            case List<?> l -> {
                final int type = l.isEmpty() ? 12 : type(l.get(0));
                if (l.size() < 15) {
                    out.u1(l.size() << 4 | type);
                } else {
                    out.u1(0xF0 | type).varint(l.size());
                }
                l.forEach(e -> put(out, e));
            }
            case Struct s -> write(out, s);
            default -> throw new IllegalArgumentException();
        }
    }
}
