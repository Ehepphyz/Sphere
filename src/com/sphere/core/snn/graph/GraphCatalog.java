package com.sphere.core.snn.graph;

import com.sphere.components.rootview.Json;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the window draws its palette from, as the network's cortex gives it ('sphere_snn.py graph catalog'): the kinds
 * of cell (their ports, parameters, shape and the languages each is written in on this machine), the colors of the
 * types and of the arrows, and what is installed in each language -- the C++ modules with their headers, the Python
 * modules by the name they are imported by, the Julia packages. Nothing that is not installed is offered.
 */
public final class GraphCatalog {

    public record PortInfo(String name, String type, boolean optional) {
    }

    public record ParamInfo(String name, String type, Object fallback, String doc, List<String> choices) {
    }

    public record Kind(String kind, String title, String module, String family, String role, String doc, List<PortInfo> inputs,
                       List<PortInfo> outputs, List<ParamInfo> params, Map<String, String> languages, boolean custom) {
        public String reach(String language) {
            return languages.getOrDefault(language, "");
        }
    }

    /** A module installed in one language, and how a cell takes it. */
    public record Module(String language, String neuron, String title, String version, String family, List<String> includes,
                         List<String> headers, String module, String line, String starter) {
        public String label() {
            final String name = "python".equals(language) ? module : "julia".equals(language) && line != null && !line.isEmpty()
                ? line.replaceFirst("^using\\s+", "") : neuron;
            return name + (version == null || version.isBlank() ? "" : "  " + version);
        }
    }

    public final Map<String, Kind> kinds = new LinkedHashMap<>();
    public final Map<String, Color> typeColors = new LinkedHashMap<>();
    public final Map<String, String> typeDocs = new LinkedHashMap<>();
    public final Map<String, List<String>> typeAccepts = new LinkedHashMap<>();
    public final Map<String, Color> functionColors = new LinkedHashMap<>();
    public final Map<String, String> functionTitles = new LinkedHashMap<>();
    public final Map<String, String> roleShapes = new LinkedHashMap<>();
    public final Map<String, String> roleTitles = new LinkedHashMap<>();
    public final Map<String, List<Module>> installed = new LinkedHashMap<>();
    public final List<String> expressionFunctions = new ArrayList<>();
    public String side = "";
    public String error;
    public boolean fromCortex;

    public GraphCatalog() {
        for (String l : GraphModel.LANGUAGES) {
            installed.put(l, new ArrayList<>());
        }
    }

    public Kind kind(String id) {
        return kinds.get(id);
    }

    public Color typeColor(String type) {
        return typeColors.getOrDefault(type, new Color(0x59626E));
    }

    public Color functionColor(String function) {
        return functionColors.getOrDefault(function, new Color(0x59626E));
    }

    public String shapeOf(String role) {
        return roleShapes.getOrDefault(role, "rectangle");
    }

    /** True when an input of this type takes what an output of that type gives (particles and jets alike). */
    public boolean accepts(String wanted, String given) {
        if (wanted.equals(given) || typeAccepts.getOrDefault(wanted, List.of()).contains(given)) {
            return true;
        }
        final boolean rows = (wanted.equals("particles") || wanted.equals("jets")) && (given.equals("particles") || given.equals("jets"));
        final boolean row = (wanted.equals("particle") || wanted.equals("jet")) && (given.equals("particle") || given.equals("jet"));
        return rows || row;
    }

    public String elementOf(String collection) {
        return switch (collection) {
            case "particles" -> "particle";
            case "jets" -> "jet";
            case "numbers" -> "number";
            default -> null;
        };
    }

    @SuppressWarnings("unchecked")
    public static GraphCatalog parse(String json) {
        final GraphCatalog c = new GraphCatalog();
        final Object root = Json.parse(json);
        if (!(root instanceof Map<?, ?> rm)) {
            throw new IllegalArgumentException("the cortex's catalog is not an object");
        }
        final Map<String, Object> m = (Map<String, Object>) rm;
        c.side = Json.text(m, "side", "");
        c.error = m.get("error") == null ? null : String.valueOf(m.get("error"));
        for (Object o : Json.list(m, "kinds")) {
            final Map<String, Object> k = (Map<String, Object>) o;
            final List<ParamInfo> params = new ArrayList<>();
            for (Object p : Json.list(k, "params")) {
                final Map<String, Object> pm = (Map<String, Object>) p;
                final List<String> choices = new ArrayList<>();
                for (Object ch : Json.list(pm, "choices")) {
                    choices.add(String.valueOf(ch));
                }
                params.add(new ParamInfo(Json.text(pm, "name", ""), Json.text(pm, "type", "text"), pm.get("default"),
                    Json.text(pm, "doc", ""), choices));
            }
            final Map<String, String> langs = new LinkedHashMap<>();
            if (k.get("languages") instanceof Map<?, ?> lm) {
                lm.forEach((a, b) -> langs.put(String.valueOf(a), b == null ? "" : String.valueOf(b)));
            }
            final Kind kind = new Kind(Json.text(k, "kind", ""), Json.text(k, "title", ""), Json.text(k, "module", ""),
                Json.text(k, "family", ""), Json.text(k, "role", "process"), Json.text(k, "doc", ""), ports(Json.list(k, "inputs")),
                ports(Json.list(k, "outputs")), params, langs, Boolean.TRUE.equals(k.get("custom")));
            c.kinds.put(kind.kind(), kind);
        }
        if (m.get("types") instanceof Map<?, ?> types) {
            types.forEach((name, v) -> {
                final Map<String, Object> t = (Map<String, Object>) v;
                c.typeColors.put(String.valueOf(name), color(Json.text(t, "color", "#59626E")));
                c.typeDocs.put(String.valueOf(name), Json.text(t, "doc", ""));
                final List<String> acc = new ArrayList<>();
                for (Object a : Json.list(t, "accepts")) {
                    acc.add(String.valueOf(a));
                }
                c.typeAccepts.put(String.valueOf(name), acc);
            });
        }
        if (m.get("functions") instanceof Map<?, ?> fs) {
            fs.forEach((name, v) -> {
                final Map<String, Object> f = (Map<String, Object>) v;
                c.functionColors.put(String.valueOf(name), color(Json.text(f, "color", "#59626E")));
                c.functionTitles.put(String.valueOf(name), Json.text(f, "title", String.valueOf(name)));
            });
        }
        if (m.get("roles") instanceof Map<?, ?> rs) {
            rs.forEach((name, v) -> {
                final Map<String, Object> r = (Map<String, Object>) v;
                c.roleShapes.put(String.valueOf(name), Json.text(r, "shape", "rectangle"));
                c.roleTitles.put(String.valueOf(name), Json.text(r, "title", String.valueOf(name)));
            });
        }
        if (m.get("installed") instanceof Map<?, ?> inst) {
            for (String lang : GraphModel.LANGUAGES) {
                if (inst.get(lang) instanceof List<?> list) {
                    for (Object o : list) {
                        c.installed.get(lang).add(module(lang, (Map<String, Object>) o));
                    }
                }
            }
        }
        for (Object f : Json.list(m, "expression_functions")) {
            c.expressionFunctions.add(String.valueOf(f));
        }
        c.fromCortex = true;
        return c;
    }

    @SuppressWarnings("unchecked")
    private static List<PortInfo> ports(List<Object> list) {
        final List<PortInfo> out = new ArrayList<>();
        for (Object o : list) {
            final Map<String, Object> p = (Map<String, Object>) o;
            out.add(new PortInfo(Json.text(p, "name", ""), Json.text(p, "type", "number"), Boolean.TRUE.equals(p.get("optional"))));
        }
        return out;
    }

    private static Module module(String lang, Map<String, Object> m) {
        final List<String> includes = new ArrayList<>();
        for (Object o : Json.list(m, "includes")) {
            includes.add(String.valueOf(o));
        }
        final List<String> headers = new ArrayList<>();
        for (Object o : Json.list(m, "headers")) {
            headers.add(String.valueOf(o));
        }
        final String line = "python".equals(lang) ? Json.text(m, "import", "") : "julia".equals(lang) ? Json.text(m, "using", "") : "";
        return new Module(lang, Json.text(m, "neuron", ""), Json.text(m, "title", ""), Json.text(m, "version", ""),
            Json.text(m, "family", ""), includes, headers, Json.text(m, "module", ""), line, Json.text(m, "starter", ""));
    }

    static Color color(String hex) {
        try {
            return new Color(Integer.parseInt(hex.replace("#", ""), 16));
        } catch (NumberFormatException e) {
            return new Color(0x59626E);
        }
    }

    /**
     * Julia's packages come from the side Julia is on (Windows), the rest from the side of the C++ modules; so does
     * how Julia reaches each cell (its own package, the gateway into WSL, a C++ library built there).
     */
    public void takeInstalled(GraphCatalog other, String language) {
        if (other == null) {
            return;
        }
        if (!other.installed.getOrDefault(language, List.of()).isEmpty()) {
            installed.put(language, new ArrayList<>(other.installed.get(language)));
        }
        for (Kind k : kinds.values()) {
            final Kind there = other.kinds.get(k.kind());
            if (there != null && there.languages().containsKey(language)) {
                try {
                    k.languages().put(language, there.reach(language));
                } catch (UnsupportedOperationException fixed) {
                    // Sphere's own palette: written in every language already
                }
            }
        }
    }

    /**
     * The cells the window offers before the cortex has answered, or when it cannot: the language's own (code,
     * decisions, expressions...), each written in the three languages.
     */
    public static GraphCatalog fallback() {
        final GraphCatalog c = new GraphCatalog();
        final Map<String, String> all = Map.of("cpp", "native", "python", "native", "julia", "native");
        final List<PortInfo> abcd = List.of(new PortInfo("a", "number", true), new PortInfo("b", "number", true),
            new PortInfo("c", "number", true), new PortInfo("d", "number", true));
        c.kinds.put("code", new Kind("code", "Code", "sphere", "Code", "process", "code of one's own", List.of(), List.of(),
            List.of(), all, true));
        c.kinds.put("param", new Kind("param", "Parameter", "sphere", "Flow", "prepare", "a number chosen once", List.of(),
            List.of(new PortInfo("value", "number", false)), List.of(new ParamInfo("value", "number", 1.0, "", List.of())), all, false));
        c.kinds.put("flow.expr", new Kind("flow.expr", "Expression", "sphere", "Flow", "process", "a number computed from a, b, c and d",
            abcd, List.of(new PortInfo("value", "number", false)), List.of(new ParamInfo("expression", "expression", "a", "", List.of())), all, false));
        c.kinds.put("flow.decision", new Kind("flow.decision", "Decision", "sphere", "Flow", "decision", "if / else if / else", abcd,
            List.of(), List.of(), all, false));
        c.kinds.put("flow.skip", new Kind("flow.skip", "Skip event", "sphere", "Flow", "stop", "the event goes no further", List.of(),
            List.of(), List.of(), all, false));
        c.kinds.put("stats", new Kind("stats", "Statistics", "sphere", "Results", "result", "count, mean, RMS over the events",
            List.of(new PortInfo("value", "values", false)), List.of(), List.of(new ParamInfo("title", "text", "value", "", List.of())), all, false));
        for (String[] t : new String[][]{{"number", "#2F6DB5"}, {"numbers", "#1F4E8C"}, {"particles", "#C8571B"}, {"jets", "#B78A0C"},
            {"particle", "#E08A3C"}, {"jet", "#D9A93A"}, {"pdf", "#7A4BA6"}, {"values", "#2F6DB5"}, {"collection", "#8A6D3B"},
            {"element", "#E08A3C"}}) {
            c.typeColors.put(t[0], color(t[1]));
        }
        c.typeAccepts.put("values", List.of("number", "numbers"));
        c.typeAccepts.put("collection", List.of("particles", "jets", "numbers"));
        c.typeAccepts.put("element", List.of("particle", "jet"));
        for (String[] f : new String[][]{{"data", "#59626E", "data"}, {"if", "#F2C200", "if"}, {"elif", "#F2C200", "else if"},
            {"else", "#F2C200", "else"}, {"foreach", "#F07F1A", "for each"}, {"then", "#2E9E44", "then"},
            {"onerror", "#D93636", "on error"}}) {
            c.functionColors.put(f[0], color(f[1]));
            c.functionTitles.put(f[0], f[2]);
        }
        for (String[] r : new String[][]{{"prepare", "hexagon", "Prepare"}, {"source", "stadium", "Source"},
            {"process", "rectangle", "Process"}, {"module", "doublebar", "Module"}, {"decision", "diamond", "Decision"},
            {"output", "parallelogram", "Output"}, {"store", "cylinder", "Store"}, {"result", "document", "Result"},
            {"stop", "octagon", "Stop"}}) {
            c.roleShapes.put(r[0], r[1]);
            c.roleTitles.put(r[0], r[2]);
        }
        return c;
    }
}
