package com.sphere.core.rootio;

import java.lang.reflect.Array;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An object read from a ROOT file: its class, the version it was written
 * with, and its members by name, those of its base classes included (a
 * TBranchElement holds fName, from TNamed, as well as fClassName).
 *
 * <p>Members are boxed numbers (Integer, Long, Double, Float, Short, Byte,
 * Boolean), Strings, arrays of primitives, Lists (STL collections, TObjArray,
 * TList) and RObjects. Unsigned numbers come in the next larger type, for what
 * they are worth: arrays of unsigned characters are short[], of unsigned short
 * integers int[], of unsigned integers long[].
 *
 * <p>The member "@unread" of an object says why it could not be read, or that
 * the members which were read may be wrong.
 */
public final class RObject {

    public final String className;
    public final int version;
    public final Map<String, Object> members = new LinkedHashMap<>();

    public RObject(String className, int version) {
        this.className = className;
        this.version = version;
    }

    public Object get(String name) {
        return members.get(name);
    }

    public boolean has(String name) {
        return members.containsKey(name);
    }

    public String string(String name) {
        final Object v = members.get(name);
        return v == null ? "" : v.toString();
    }

    public long number(String name) {
        final Object v = members.get(name);
        if (v instanceof Number n) return n.longValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        return 0;
    }

    public int integer(String name) {
        return (int) number(name);
    }

    public double real(String name) {
        final Object v = members.get(name);
        return v instanceof Number n ? n.doubleValue() : 0;
    }

    /** A collection, to be read; an empty list when there is none. */
    public List<Object> list(String name) {
        return switch (members.get(name)) {
            case RList l -> l;
            case List<?> l -> Collections.unmodifiableList(l);
            case null, default -> List.of();
        };
    }

    public RObject object(String name) {
        return members.get(name) instanceof RObject o ? o : null;
    }

    /** An array of integers (fBasketSeek), widened from whatever it was stored as. */
    public long[] longs(String name) {
        final Object v = members.get(name);
        if (v instanceof long[] a) return a;
        final int n = v instanceof int[] || v instanceof short[] || v instanceof byte[] ? Array.getLength(v) : 0;
        final long[] out = new long[n];
        for (int i = 0; i < n; i++) out[i] = Array.getLong(v, i);
        return out;
    }

    public int[] ints(String name) {
        final Object v = members.get(name);
        if (v instanceof int[] a) return a;
        final long[] a = longs(name);
        final int[] out = new int[a.length];
        for (int i = 0; i < a.length; i++) out[i] = (int) a[i];
        return out;
    }

    @Override
    public String toString() {
        return className + " v" + version + " " + members.keySet();
    }
}
