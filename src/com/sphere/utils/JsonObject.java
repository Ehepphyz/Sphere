package com.sphere.utils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An object of a JSON document, as every reader of Sphere makes it: its entries in the order they were read, by their names.
 * Where a value read is only known to be an Object, this class says that its keys are texts; that of a LinkedHashMap does not.
 */
public final class JsonObject extends LinkedHashMap<String, Object> {

    private static final long serialVersionUID = 1L;

    public JsonObject() {
    }

    /** A copy of another map, whose entries go under the text of their keys. */
    public JsonObject(Map<?, ?> entries) {
        entries.forEach((key, value) -> put(String.valueOf(key), value));
    }

    /** The value itself when a reader made it, a copy when it is another map, null when it is no map at all. */
    public static JsonObject of(Object value) {
        return value instanceof JsonObject object ? object : value instanceof Map<?, ?> entries ? new JsonObject(entries) : null;
    }

    /** The same, but an empty one when the value is no map at all. */
    public static JsonObject orNew(Object value) {
        final JsonObject object = of(value);
        return object == null ? new JsonObject() : object;
    }
}
