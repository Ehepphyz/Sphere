package com.sphere.core.sheaf;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * What is said of a part of an array besides its numbers: the name of its records, a description, a unit, anything a
 * program wants to find again. A name decides what the records can do ({@link Behaviors}); the rest is carried along.
 */
public final class Meta {

    /** The key of the name of a record. */
    public static final String RECORD = "__record__";
    /** The key of a description. */
    public static final String DOC = "__doc__";

    public static final Meta NONE = new Meta(Map.of());

    private final Map<String, Object> values;

    private Meta(Map<String, Object> values) {
        this.values = values;
    }

    /** Of JSON-like values: text, numbers, booleans, lists and maps of them. */
    public static Meta of(Map<String, ?> values) {
        final Map<String, Object> m = new LinkedHashMap<>();
        values.forEach((k, v) -> {
            if (v != null) {
                m.put(k, v);
            }
        });
        return m.isEmpty() ? NONE : new Meta(Collections.unmodifiableMap(m));
    }

    public static Meta named(String record) {
        return record == null ? NONE : NONE.with(RECORD, record);
    }

    public Object get(String key) {
        return values.get(key);
    }

    /** The name of the records, null when they have none. */
    public String record() {
        return values.get(RECORD) instanceof String s ? s : null;
    }

    /** With one more, or without it when the value is null. */
    public Meta with(String key, Object value) {
        if (Objects.equals(values.get(key), value)) {
            return this;
        }
        final Map<String, Object> m = new LinkedHashMap<>(values);
        if (value == null) {
            m.remove(key);
        } else {
            m.put(key, value);
        }
        return of(m);
    }

    /** What two agree on: what is kept when two arrays become one. */
    public static Meta common(Meta a, Meta b) {
        if (a.equals(b)) {
            return a;
        }
        final Map<String, Object> m = new LinkedHashMap<>();
        a.values.forEach((k, v) -> {
            if (v.equals(b.values.get(k))) {
                m.put(k, v);
            }
        });
        return of(m);
    }

    public boolean isEmpty() {
        return values.isEmpty();
    }

    public Map<String, Object> map() {
        return values;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Meta m && m.values.equals(values);
    }

    @Override
    public int hashCode() {
        return values.hashCode();
    }

    /** As JSON. */
    @Override
    public String toString() {
        return Json.text(values);
    }
}
