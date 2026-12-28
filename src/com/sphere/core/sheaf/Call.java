package com.sphere.core.sheaf;

import com.sphere.utils.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** What a function of the catalog was given, read by the names of its arguments as what they should be. */
final class Call {

    final String function;
    private final Map<String, Object> values;
    /** Those that were said rather than left to their usual value. */
    private final java.util.Set<String> said;
    /** Whether texts are for strings of bytes. */
    private boolean bytes;

    Call(String function, Map<String, Object> values, java.util.Set<String> said) {
        this.function = function;
        this.values = values;
        this.said = said;
    }

    /** The same, its texts as the characters that stand for their bytes. */
    Call ofBytes() {
        final Call c = new Call(function, values, said);
        c.bytes = true;
        return c;
    }

    private IllegalArgumentException wrong(String name, String expected) {
        return new IllegalArgumentException(function + ": " + name + " is " + expected + ", not " + Lang.text(values.get(name)));
    }

    Object value(String name) {
        if (!values.containsKey(name)) {
            throw new IllegalStateException(function + " has no argument " + name);
        }
        return values.get(name);
    }

    boolean given(String name) {
        return value(name) != null;
    }

    /** Whether the function has an argument of the name at all. */
    boolean has(String name) {
        return values.containsKey(name);
    }

    boolean said(String name) {
        return said.contains(name);
    }

    /** An array, or one element that goes with every other. */
    Sheaf array(String name) {
        return Sheaf.of(value(name));
    }

    Layout layout(String name) {
        return array(name).layout();
    }

    List<Sheaf> arrays(String name) {
        final Object v = value(name);
        final List<Sheaf> out = new ArrayList<>();
        if (v instanceof Map<?, ?> m) {
            m.values().forEach(x -> out.add(Sheaf.of(x)));
        } else if (v instanceof Sheaf s) {
            for (int i = 0; i < s.length(); i++) {
                out.add(s.row(i));
            }
        } else if (v instanceof Iterable<?> l) {
            l.forEach(x -> out.add(Sheaf.of(x)));
        } else {
            throw wrong(name, "a list of arrays");
        }
        return out;
    }

    boolean flag(String name) {
        return switch (value(name)) {
            case Boolean b -> b;
            case Number n -> n.doubleValue() != 0;
            case Sheaf s when s.isSingle() -> s.number() != 0;
            case null, default -> throw wrong(name, "true or false");
        };
    }

    /** Null when it was not said. */
    Long whole(String name) {
        return switch (value(name)) {
            case null -> null;
            case Boolean b -> b ? 1L : 0L;
            case Double d when d == Math.rint(d) -> d.longValue();
            case Number n when !(n instanceof Double) && !(n instanceof Float) -> n.longValue();
            case Sheaf s when s.isSingle() && s.value() instanceof Number n && !(n instanceof Double) -> n.longValue();
            default -> throw wrong(name, "an integer");
        };
    }

    /** Sizes of dimensions: a number or several. */
    int[] shape(String name) {
        final Object v = value(name);
        if (v instanceof Number n) {
            return new int[] {n.intValue()};
        }
        if (v instanceof List<?> l) {
            return l.stream().mapToInt(o -> ((Number) o).intValue()).toArray();
        }
        return java.util.stream.LongStream.of(array(name).longs()).mapToInt(Math::toIntExact).toArray();
    }

    int integer(String name) {
        final Long v = whole(name);
        if (v == null) {
            throw wrong(name, "an integer");
        }
        return Math.toIntExact(v);
    }

    /** Null when it was not said. */
    Double real(String name) {
        return switch (value(name)) {
            case null -> null;
            case Number n -> n.doubleValue();
            case Sheaf s when s.isSingle() -> s.number();
            default -> throw wrong(name, "a number");
        };
    }

    String text(String name) {
        final java.nio.charset.Charset utf8 = java.nio.charset.StandardCharsets.UTF_8;
        final Object v = value(name) instanceof Sheaf s && s.isSingle() ? s.value() : value(name);
        return switch (v) {
            case null -> null;
            case String s -> bytes ? Strings.characters(s.getBytes(utf8)) : s;
            case byte[] b -> bytes ? Strings.characters(b) : new String(b, utf8);
            default -> throw wrong(name, "a string");
        };
    }

    /** A list of names, one name standing for a list of itself; null when it was not said. */
    List<String> names(String name) {
        return switch (value(name)) {
            case null -> null;
            case String s -> List.of(s);
            case Iterable<?> l -> {
                final List<String> out = new ArrayList<>();
                l.forEach(x -> out.add(x == null ? null : x.toString()));
                yield out;
            }
            default -> throw wrong(name, "a list of names");
        };
    }

    /** A record by the names of its fields, to be read: what the caller gave is not written to through it. */
    Map<String, Object> map(String name) {
        return JsonObject.orNew(entries(name));
    }

    /** The map itself that was given for a record; an empty one when it was not said. */
    Map<?, ?> entries(String name) {
        return switch (value(name)) {
            case null -> Map.of();
            case Map<?, ?> m -> m;
            default -> throw wrong(name, "a record");
        };
    }

    Lang.Function function(String name) {
        return switch (value(name)) {
            case null -> null;
            case Lang.Function f -> f;
            case String s when Catalog.has(s) -> (args, named) -> Catalog.call(s, args, named);
            default -> throw wrong(name, "a function");
        };
    }

    /** The place of a dimension given by number or by name; null when it is None. */
    Integer axis(String array) {
        final Object v = value("axis");
        if (v == null) {
            return null;
        }
        if (v instanceof String) {
            return Names.place(array(array), v);
        }
        return integer("axis");
    }

    DType dtype(String name) {
        final Object v = value(name);
        if (v == null) {
            return null;
        }
        if (v instanceof DType t) {
            return t;
        }
        return DType.of(v.toString());
    }

    Type type(String name) {
        final Object v = value(name);
        return v == null ? null : v instanceof Type t ? t : v instanceof Type.Shaped s ? s.of() : Type.of(v.toString());
    }

    /** What is said of the parts of an array: a name for records, and other things. */
    Meta meta() {
        Meta m = given("parameters") ? Meta.of(map("parameters")) : Meta.NONE;
        if (given("with_name")) {
            m = m.with(Meta.RECORD, text("with_name"));
        }
        return m;
    }
}
