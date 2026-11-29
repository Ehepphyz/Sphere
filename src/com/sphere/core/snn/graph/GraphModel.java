package com.sphere.core.snn.graph;

import com.sphere.components.rootview.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A graph of the Sphere Neural Network as the window holds it: its cells (a kind of the catalog, a place, parameters,
 * the libraries each one takes, the code of a code cell) and its arrows (data, or a function of control that their
 * color shows). It is read from and written to the .snng files sphere_snn_graph.py turns into programs, and keeps
 * its own history for undo and redo.
 */
public final class GraphModel {

    public static final String FORMAT = "sphere-snn-graph";
    public static final List<String> LANGUAGES = List.of("cpp", "python", "julia");
    public static final List<String> SECTIONS = List.of("setup", "event", "end", "global");

    /** A port of a code cell, which its user names and types. */
    public record Port(String name, String type, boolean optional) {
    }

    /** A cell: a module at work, or code of one's own. */
    public static final class Cell {
        public String id;
        public String kind;
        public String title;
        public String role = "";               // a code cell's role, which gives its shape
        public double x;
        public double y;
        public final Map<String, Object> params = new LinkedHashMap<>();
        public String libraryMode = "auto";    // auto, manual, mixed
        public final Map<String, List<String>> libraryLines = new LinkedHashMap<>(); // includes, imports, using
        public final List<String> libraryNeurons = new ArrayList<>();
        public final Map<String, Map<String, String>> code = new LinkedHashMap<>(); // language -> section -> text
        public final List<Port> inputs = new ArrayList<>();   // a code cell's own
        public final List<Port> outputs = new ArrayList<>();
        // what the last run said of it: not saved
        public transient String error;
        public transient String summary;
        public transient boolean running;
        public transient Map<String, Object> result;     // what the last run left in out.json for this cell

        public String code(String language, String section) {
            final Map<String, String> l = code.get(language);
            return l == null ? "" : l.getOrDefault(section, "");
        }

        public void code(String language, String section, String text) {
            code.computeIfAbsent(language, k -> new LinkedHashMap<>()).put(section, text);
        }
    }

    /** An arrow: data from an output to an input, or control (if, elif, else, foreach, then, onerror). */
    public static final class Wire {
        public String from;        // "cell.port", or "cell" for an arrow of control
        public String to;
        public String function = "data";
        public String condition = "";
        public transient String error;

        public String fromCell() {
            return cellOf(from);
        }

        public String toCell() {
            return cellOf(to);
        }

        public String fromPort() {
            return portOf(from);
        }

        public String toPort() {
            return portOf(to);
        }

        public boolean isData() {
            return "data".equals(function) || "foreach".equals(function);
        }
    }

    public String name = "graph";
    public int events = 100;
    public long seed = 12345;
    public final List<Cell> cells = new ArrayList<>();
    public final List<Wire> wires = new ArrayList<>();
    public Path file;
    public boolean modified;
    /** What flowed on the arrows in the last run, by arrow ("lead.pt>hi.value"): its statistics, quantiles, bins. */
    public transient Map<String, Map<String, Object>> probes = new LinkedHashMap<>();

    /**
     * What an arrow of data carried into its cell in the last run, or null. The cortex records it where the cell reads
     * it, so an arrow into a branch holds only the events that took the branch.
     */
    public Map<String, Object> probe(Wire w) {
        return w != null && "data".equals(w.function) ? probes.get(w.from + ">" + w.to) : null;
    }

    private final Deque<String> undo = new ArrayDeque<>();
    private final Deque<String> redo = new ArrayDeque<>();

    public static String cellOf(String end) {
        final int dot = end == null ? -1 : end.indexOf('.');
        return end == null ? "" : dot < 0 ? end : end.substring(0, dot);
    }

    public static String portOf(String end) {
        final int dot = end == null ? -1 : end.indexOf('.');
        return dot < 0 ? "" : end.substring(dot + 1);
    }

    public Cell cell(String id) {
        for (Cell c : cells) {
            if (c.id.equals(id)) {
                return c;
            }
        }
        return null;
    }

    /** A new id for a cell, from its kind: pythia8.generator -> gen, gen2, ... */
    public String newId(String kind) {
        String base = kind.contains(".") ? kind.substring(kind.indexOf('.') + 1) : kind;
        base = base.replaceAll("[^A-Za-z0-9_]", "");
        if (base.length() > 6) {
            base = base.substring(0, 6);
        }
        if (base.isEmpty() || !Character.isLetter(base.charAt(0))) {
            base = "c" + base;
        }
        if (cell(base) == null) {
            return base;
        }
        for (int k = 2; ; k++) {
            if (cell(base + k) == null) {
                return base + k;
            }
        }
    }

    public void remove(Cell c) {
        cells.remove(c);
        wires.removeIf(w -> w.fromCell().equals(c.id) || w.toCell().equals(c.id));
    }

    public List<Wire> wiresOf(Cell c) {
        final List<Wire> out = new ArrayList<>();
        for (Wire w : wires) {
            if (w.fromCell().equals(c.id) || w.toCell().equals(c.id)) {
                out.add(w);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // History
    // ------------------------------------------------------------------------------------------------------------------

    /** Remembers the graph as it is, before a change. */
    public void remember() {
        final String now = toJson();
        if (!undo.isEmpty() && undo.peek().equals(now)) {
            return;
        }
        undo.push(now);
        while (undo.size() > 200) {
            undo.removeLast();
        }
        redo.clear();
        modified = true;
    }

    public boolean undo() {
        if (undo.isEmpty()) {
            return false;
        }
        redo.push(toJson());
        load(undo.pop());
        modified = true;
        return true;
    }

    public boolean redo() {
        if (redo.isEmpty()) {
            return false;
        }
        undo.push(toJson());
        load(redo.pop());
        modified = true;
        return true;
    }

    public boolean canUndo() {
        return !undo.isEmpty();
    }

    public boolean canRedo() {
        return !redo.isEmpty();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------------------------------------------------------

    public static GraphModel read(Path path) throws IOException {
        final GraphModel g = new GraphModel();
        g.load(Files.readString(path, StandardCharsets.UTF_8));
        g.file = path;
        g.modified = false;
        return g;
    }

    public void write(Path path) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        final Path part = path.resolveSibling(path.getFileName() + ".part");
        Files.writeString(part, toJson(), StandardCharsets.UTF_8);
        Files.move(part, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        file = path;
        modified = false;
    }

    @SuppressWarnings("unchecked")
    public void load(String json) {
        final Object root = Json.parse(json);
        if (!(root instanceof Map<?, ?> m) || !FORMAT.equals(m.get("format"))) {
            throw new IllegalArgumentException("not a Sphere graph (format " + (root instanceof Map<?, ?> x ? x.get("format") : "?") + ")");
        }
        final Map<String, Object> g = (Map<String, Object>) root;
        name = Json.text(g, "name", "graph");
        events = (int) number(g.get("events"), 100);
        seed = (long) number(g.get("seed"), 12345);
        cells.clear();
        wires.clear();
        for (Object o : Json.list(g, "cells")) {
            if (!(o instanceof Map<?, ?> cm)) {
                continue;
            }
            final Map<String, Object> m2 = (Map<String, Object>) cm;
            final Cell c = new Cell();
            c.id = Json.text(m2, "id", "c" + cells.size());
            c.kind = Json.text(m2, "kind", "code");
            c.title = Json.text(m2, "title", c.kind);
            c.role = Json.text(m2, "role", "");
            c.x = number(m2.get("x"), 40);
            c.y = number(m2.get("y"), 40);
            if (m2.get("params") instanceof Map<?, ?> p) {
                c.params.putAll((Map<String, Object>) p);
            }
            if (m2.get("libraries") instanceof Map<?, ?> l) {
                final Map<String, Object> lib = (Map<String, Object>) l;
                c.libraryMode = Json.text(lib, "mode", "auto");
                for (String key : List.of("includes", "imports", "using")) {
                    final List<String> lines = new ArrayList<>();
                    for (Object line : Json.list(lib, key)) {
                        lines.add(String.valueOf(line));
                    }
                    if (!lines.isEmpty()) {
                        c.libraryLines.put(key, lines);
                    }
                }
                for (Object n : Json.list(lib, "neurons")) {
                    c.libraryNeurons.add(String.valueOf(n));
                }
            }
            if (m2.get("code") instanceof Map<?, ?> code) {
                for (Map.Entry<?, ?> e : code.entrySet()) {
                    if (e.getValue() instanceof Map<?, ?> sections) {
                        for (Map.Entry<?, ?> s : sections.entrySet()) {
                            c.code(String.valueOf(e.getKey()), String.valueOf(s.getKey()), String.valueOf(s.getValue()));
                        }
                    }
                }
            }
            if (m2.get("ports") instanceof Map<?, ?> ports) {
                readPorts(ports.get("inputs"), c.inputs);
                readPorts(ports.get("outputs"), c.outputs);
            }
            cells.add(c);
        }
        for (Object o : Json.list(g, "wires")) {
            if (o instanceof Map<?, ?> wm) {
                final Wire w = new Wire();
                w.from = String.valueOf(wm.get("from"));
                w.to = String.valueOf(wm.get("to"));
                w.function = wm.get("function") == null ? "data" : String.valueOf(wm.get("function"));
                w.condition = wm.get("condition") == null ? "" : String.valueOf(wm.get("condition"));
                wires.add(w);
            }
        }
    }

    private static void readPorts(Object list, List<Port> into) {
        if (list instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> p) {
                    into.add(new Port(String.valueOf(p.get("name")), p.get("type") == null ? "number" : String.valueOf(p.get("type")),
                        Boolean.TRUE.equals(p.get("optional"))));
                }
            }
        }
    }

    private static double number(Object o, double fallback) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return o == null ? fallback : Double.parseDouble(String.valueOf(o));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public String toJson() {
        final Map<String, Object> g = new LinkedHashMap<>();
        g.put("format", FORMAT);
        g.put("version", 1);
        g.put("name", name);
        g.put("events", events);
        g.put("seed", seed);
        final List<Object> cs = new ArrayList<>();
        for (Cell c : cells) {
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id);
            m.put("kind", c.kind);
            m.put("title", c.title);
            if (c.role != null && !c.role.isEmpty()) {
                m.put("role", c.role);
            }
            m.put("x", Math.round(c.x));
            m.put("y", Math.round(c.y));
            m.put("params", c.params);
            final Map<String, Object> lib = new LinkedHashMap<>();
            lib.put("mode", c.libraryMode);
            lib.putAll(c.libraryLines);
            if (!c.libraryNeurons.isEmpty()) {
                lib.put("neurons", c.libraryNeurons);
            }
            m.put("libraries", lib);
            if (!c.code.isEmpty()) {
                m.put("code", c.code);
            }
            if (!c.inputs.isEmpty() || !c.outputs.isEmpty()) {
                final Map<String, Object> ports = new LinkedHashMap<>();
                ports.put("inputs", portList(c.inputs));
                ports.put("outputs", portList(c.outputs));
                m.put("ports", ports);
            }
            cs.add(m);
        }
        g.put("cells", cs);
        final List<Object> ws = new ArrayList<>();
        for (Wire w : wires) {
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", w.from);
            m.put("to", w.to);
            m.put("function", w.function);
            if (w.condition != null && !w.condition.isBlank()) {
                m.put("condition", w.condition);
            }
            ws.add(m);
        }
        g.put("wires", ws);
        final StringBuilder out = new StringBuilder();
        writeJson(g, out, 0);
        return out.append('\n').toString();
    }

    private static List<Object> portList(List<Port> ports) {
        final List<Object> out = new ArrayList<>();
        for (Port p : ports) {
            final Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", p.name());
            m.put("type", p.type());
            if (p.optional()) {
                m.put("optional", true);
            }
            out.add(m);
        }
        return out;
    }

    /** JSON, one cell or arrow a line, so that a graph's file reads and diffs well. */
    static void writeJson(Object o, StringBuilder out, int depth) {
        if (o == null) {
            out.append("null");
        } else if (o instanceof String s) {
            out.append('"');
            for (char ch : s.toCharArray()) {
                switch (ch) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    default -> {
                        if (ch < 0x20) {
                            out.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                        } else {
                            out.append(ch);
                        }
                    }
                }
            }
            out.append('"');
        } else if (o instanceof Double d) {
            out.append(d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf(d.longValue()) + (d.isInfinite() ? "" : ".0") : String.valueOf(d));
        } else if (o instanceof Number || o instanceof Boolean) {
            out.append(o);
        } else if (o instanceof Map<?, ?> m) {
            out.append('{');
            boolean first = true;
            final boolean flat = depth >= 2;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.append(first ? "" : ",");
                if (!flat) {
                    out.append('\n').append(" ".repeat(depth + 1));
                } else if (!first) {
                    out.append(' ');
                }
                writeJson(String.valueOf(e.getKey()), out, depth + 1);
                out.append(": ");
                writeJson(e.getValue(), out, depth + 1);
                first = false;
            }
            if (!flat && !m.isEmpty()) {
                out.append('\n').append(" ".repeat(depth));
            }
            out.append('}');
        } else if (o instanceof List<?> l) {
            out.append('[');
            boolean first = true;
            for (Object x : l) {
                out.append(first ? "" : ",");
                if (depth < 2 && (x instanceof Map || x instanceof List)) {
                    out.append('\n').append(" ".repeat(depth + 1));
                } else if (!first) {
                    out.append(' ');
                }
                writeJson(x, out, depth + 1);
                first = false;
            }
            out.append(']');
        } else {
            writeJson(String.valueOf(o), out, depth);
        }
    }
}
