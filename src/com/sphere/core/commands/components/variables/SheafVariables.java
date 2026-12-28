package com.sphere.core.commands.components.variables;

import com.sphere.core.commands.components.variables.VariableStore.Variable;
import com.sphere.core.sheaf.Session;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the names of Sheaf hold.
 *
 * Sheaf runs inside Sphere, so there is no program to question and no file to
 * wait for: its session says when a name was made, changed or forgotten, and the
 * table follows. Naming an array of a file reads nothing of it, and listing that
 * name must not either, so what is still in a file is said to be there.
 */
public final class SheafVariables implements VariableSources.Source {

    public static final String SOURCE = "sheaf";

    /** The room a type or a value is given: the type of a whole file runs to pages. */
    private static final int ROOM = 150;

    /** A value, and the row that shows it. */
    private record Row(Object of, Variable shown) { }

    private final Session session;

    /** The rows published last, by name. */
    private Map<String, Row> rows = Map.of();

    private SheafVariables(Session session) {
        this.session = session;
    }

    /** Keeps the table in step with a session from now on. */
    public static void follow(Session session) {
        final SheafVariables names = new SheafVariables(session);
        VariableSources.register(names);
        session.listen(names::refresh);
    }

    @Override
    public String name() {
        return SOURCE;
    }

    /**
     * Publishes the names as they are now.
     *
     * A value never changes once it is made, so only the names that were given
     * another one are looked at, and those of which something was still in a file.
     */
    @Override
    public synchronized void refresh() {
        final Map<String, Row> now = new LinkedHashMap<>();
        session.names().forEach((name, value) -> {
            final Row was = rows.get(name);
            now.put(name, was != null && was.of() == value && !was.shown().value().contains(Session.UNREAD)
                          ? was : new Row(value, describe(name, value)));
        });
        rows = now;
        VariableStore.publish(SOURCE, now.values().stream().map(Row::shown).toList());
    }

    private static Variable describe(String name, Object value) {
        String shown;
        try {
            shown = Session.glimpse(value, ROOM);
        } catch (RuntimeException | OutOfMemoryError | StackOverflowError refused) {
            // It has a name all the same, and the console says as much when asked for it.
            shown = refused.getMessage() == null ? refused.toString() : refused.getMessage();
        }
        return new Variable(SOURCE, name, Session.type(value, ROOM), shown);
    }
}
