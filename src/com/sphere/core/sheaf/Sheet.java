package com.sphere.core.sheaf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A value as a table on a screen: columns with names, and rows given as texts a page at a time, so that an array with a billion
 * elements opens as fast as one with ten, and of a file only the pages that are looked at are read.
 */
public final class Sheet {

    /** How many rows are made at once. */
    public static final int PAGE = 128;
    private static final int ROOM = 160;
    /** Pages kept: what a screen shows, and a little around it. */
    private static final int KEPT = 24;

    private final Layout rows;
    private final List<String> names;
    private final List<String> types;
    private final boolean[] numbers;
    private final String[][] fixed;
    private final int digits;
    private final Map<Integer, String[][]> pages = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, String[][]> e) {
            return size() > KEPT;
        }
    };

    private Sheet(Layout rows, List<String> names, List<String> types, boolean[] numbers, String[][] fixed, int digits) {
        this.rows = rows;
        this.names = names;
        this.types = types;
        this.numbers = numbers;
        this.fixed = fixed;
        this.digits = digits;
    }

    /** The table of a value: an array has a row for each element and a column for each field, a record a row for each field. */
    public static Sheet of(Object value, int digits) {
        final Object v = value instanceof List<?> l && !l.isEmpty() && l.stream().noneMatch(e -> e instanceof Sheaf || e instanceof Lang.Function || e == null) ? sheaf(l) : value;
        if (v instanceof Sheaf s && !s.isSingle()) {
            final List<Show.Header> h = Show.headers(s.layout().slice(0, 0));
            final List<String> names = new ArrayList<>();
            final List<String> types = new ArrayList<>();
            final boolean[] numbers = new boolean[h.size()];
            for (int i = 0; i < h.size(); i++) {
                final Type t = h.get(i).column().type();
                names.add(h.get(i).name().isEmpty() ? "value" : h.get(i).name());
                types.add(t.text());
                numbers[i] = (t instanceof Type.Opt o ? o.of() : t) instanceof Type.Num;
            }
            return new Sheet(s.layout(), names, types, numbers, null, digits);
        }
        final List<String[]> lines = new ArrayList<>();
        switch (v) {
            case Sheaf s when Show.isTable(s.layout()) -> {
                for (Show.Header f : Show.headers(s.layout())) {
                    lines.add(new String[] {f.name(), Show.element(f.column(), 0, 4 * ROOM, digits), f.column().type().text()});
                }
            }
            case Map<?, ?> m -> m.forEach((k, x) -> lines.add(new String[] {String.valueOf(k), line(x, digits), Session.kind(x)}));
            case List<?> l -> {
                for (int i = 0; i < l.size(); i++) {
                    lines.add(new String[] {Integer.toString(i), line(l.get(i), digits), Session.kind(l.get(i))});
                }
            }
            case null -> lines.add(new String[] {"", "None", ""});
            default -> {
                final String[] parts = line(v, digits).split("\n", -1);
                for (int i = 0; i < parts.length; i++) {
                    lines.add(new String[] {"", parts[i], i > 0 ? "" : v instanceof Sheaf s ? s.typeText() : v.getClass().getSimpleName()});
                }
            }
        }
        return new Sheet(null, List.of("", "value", "type"), List.of("", "", ""), new boolean[3], lines.toArray(new String[0][]), digits);
    }

    private static Object sheaf(List<?> l) {
        try {
            return Sheaf.of(l);
        } catch (IllegalArgumentException e) {
            return l;
        }
    }

    private static String line(Object v, int digits) {
        return v instanceof Sheaf s ? s.show(1, 4 * ROOM, digits) : v instanceof String s ? s : Lang.text(v);
    }

    public int size() {
        return fixed != null ? fixed.length : rows.length;
    }

    public List<String> names() {
        return names;
    }

    public List<String> types() {
        return types;
    }

    /** Whether a column holds numbers, which are read better from the right. */
    public boolean isNumber(int column) {
        return numbers[column];
    }

    /** The rows of a page if they are there; null when they have to be made. */
    public String[][] ready(int page) {
        if (fixed != null) {
            return page(page);
        }
        synchronized (pages) {
            return pages.get(page);
        }
    }

    /** The rows of a page, read and computed when they are not there: not for the thread that draws. */
    public String[][] page(int page) {
        final int from = page * PAGE;
        final int to = Math.min(size(), from + PAGE);
        final String[][] cell = new String[Math.max(0, to - from)][];
        if (fixed != null) {
            for (int r = from; r < to; r++) {
                cell[r - from] = fixed[r];
            }
            return cell;
        }
        synchronized (pages) {
            final String[][] there = pages.get(page);
            if (there != null) {
                return there;
            }
        }
        final List<Show.Header> h = Show.headers(rows.slice(from, to));
        for (int r = 0; r < cell.length; r++) {
            cell[r] = new String[h.size()];
            for (int c = 0; c < cell[r].length; c++) {
                cell[r][c] = Show.element(h.get(c).column(), r, ROOM, digits);
            }
        }
        synchronized (pages) {
            pages.put(page, cell);
        }
        return cell;
    }
}
