package com.sphere.core.snn.feynman;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A Feynman diagram as Sphere holds it: vertices placed on a plane (y upwards, one unit is about 1.6 cm on paper) and
 * the lines joining them, each drawn in the style of the particle it carries (a fermion's arrow, a photon's wave, a
 * gluon's curls, a scalar's dashes...). A line may bend into an arc, or come back to its own vertex as a loop.
 *
 * <p>It is written and read as text, the {@code .feyn} format, one statement per line:
 * <pre>
 * diagram "e+ e- → μ+ μ- (s-channel γ)"
 * process e+ e- > mu+ mu-
 * note "QED, O(α²)"
 * vertex i1 0 1                      (an external end: no marker)
 * vertex v1 1.2 0 dot
 * line l1 i1 v1 fermion particle=e- label="e^-" mom="p_1"
 * line l3 v1 v2 photon particle=a label="\gamma" bend=0.3
 * </pre>
 * A file may hold several diagrams, one after the other.
 */
public final class FeynDiagram {

    /** How a line is drawn. */
    public enum Style {
        FERMION("fermion", "Fermion"),
        PHOTON("photon", "Photon"),
        BOSON("boson", "W / Z boson"),
        GLUON("gluon", "Gluon"),
        SCALAR("scalar", "Scalar"),
        CHARGED_SCALAR("charged-scalar", "Charged scalar"),
        GHOST("ghost", "Ghost"),
        MAJORANA("majorana", "Majorana fermion"),
        DOUBLE("double", "Double line"),
        PLAIN("plain", "Plain line");

        public final String key;
        public final String title;

        Style(String key, String title) {
            this.key = key;
            this.title = title;
        }

        /** The arrow a line of this style is given at first. */
        public int defaultArrow() {
            return this == FERMION || this == CHARGED_SCALAR || this == GHOST ? 1 : 0;
        }

        public boolean wavy() {
            return this == PHOTON || this == BOSON;
        }

        public static Style of(String s) {
            if (s == null) {
                return PLAIN;
            }
            final String k = s.trim().toLowerCase(Locale.ROOT).replace('_', '-').replace(' ', '-');
            for (Style st : values()) {
                if (st.key.equals(k) || st.name().equalsIgnoreCase(k.replace('-', '_'))) {
                    return st;
                }
            }
            return switch (k) {
                case "anti-fermion", "antifermion", "quark", "lepton", "electron" -> FERMION;
                case "wavy", "w", "z", "weak", "vector" -> BOSON;
                case "gamma", "a" -> PHOTON;
                case "curly", "g", "glu" -> GLUON;
                case "dashed", "higgs", "h" -> SCALAR;
                case "dotted" -> GHOST;
                case "line", "straight", "none" -> PLAIN;
                default -> PLAIN;
            };
        }
    }

    /** A vertex: an interaction point, or the free end of an external line. */
    public static final class Vertex {
        public String id;
        public double x;
        public double y;
        /** none (a free end, or a bare vertex), dot, blob, cross (a counterterm), empty (an open circle), square. */
        public String marker = "none";
        public String label = "";

        public Vertex(String id, double x, double y) {
            this.id = id;
            this.x = x;
            this.y = y;
        }

        public Vertex copy() {
            final Vertex v = new Vertex(id, x, y);
            v.marker = marker;
            v.label = label;
            return v;
        }
    }

    /** A line: a particle going from one vertex to another (or round to the same one, a loop). */
    public static final class Line {
        public String id;
        public String from;
        public String to;
        public Style style = Style.PLAIN;
        /** 1: the arrow points from 'from' to 'to'; -1: the other way; 0: none. */
        public int arrow;
        /** The particle it carries, as the Standard Model table names it (e-, u~, a, g, w+, h...), or empty. */
        public String particle = "";
        /** Its label, in a small LaTeX: e^-, \bar{u}, \gamma, W^+, \nu_e, Z/\gamma^*. */
        public String label = "";
        /** How far it bows: its sagitta over its chord, to the left of from -> to when positive. A loop's radius. */
        public double bend;
        /** Where its label goes: 1 left of from -> to, -1 right, 0 the side away from the rest of the diagram. */
        public int labelSide;
        /** A momentum written beside it with a small arrow, or empty. */
        public String momentum = "";
        /** 1: the momentum flows from 'from' to 'to'; -1: the other way. */
        public int momentumDir = 1;
        /** A loop's direction from its vertex, in degrees. */
        public double loopAngle = 90;
        /** Its color, 0xRRGGBB; black by default. */
        public int color;

        public Line(String id, String from, String to, Style style) {
            this.id = id;
            this.from = from;
            this.to = to;
            this.style = style;
            this.arrow = style.defaultArrow();
        }

        public boolean loop() {
            return from != null && from.equals(to);
        }

        public Line copy() {
            final Line l = new Line(id, from, to, style);
            l.arrow = arrow;
            l.particle = particle;
            l.label = label;
            l.bend = bend;
            l.labelSide = labelSide;
            l.momentum = momentum;
            l.momentumDir = momentumDir;
            l.loopAngle = loopAngle;
            l.color = color;
            return l;
        }
    }

    public String title = "";
    public String process = "";
    public String note = "";
    /** What the generator or the analysis knows of it: order, channel, subprocess... (written as 'info key value'). */
    public final Map<String, String> info = new LinkedHashMap<>();
    public final List<Vertex> vertices = new ArrayList<>();
    public final List<Line> lines = new ArrayList<>();

    public FeynDiagram() {
    }

    public FeynDiagram(String title) {
        this.title = title == null ? "" : title;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Building
    // ------------------------------------------------------------------------------------------------------------------

    public Vertex vertex(String id) {
        for (Vertex v : vertices) {
            if (v.id.equals(id)) {
                return v;
            }
        }
        return null;
    }

    public Line line(String id) {
        for (Line l : lines) {
            if (l.id.equals(id)) {
                return l;
            }
        }
        return null;
    }

    public Vertex addVertex(double x, double y, String marker) {
        final Vertex v = new Vertex(newId("v"), x, y);
        v.marker = marker == null ? "none" : marker;
        vertices.add(v);
        return v;
    }

    public Vertex addVertex(String id, double x, double y, String marker) {
        final Vertex v = new Vertex(id == null || vertex(id) != null ? newId("v") : id, x, y);
        v.marker = marker == null ? "none" : marker;
        vertices.add(v);
        return v;
    }

    public Line addLine(String from, String to, Style style, String particle, String label) {
        final Line l = new Line(newId("l"), from, to, style);
        l.particle = particle == null ? "" : particle;
        l.label = label == null ? "" : label;
        lines.add(l);
        return l;
    }

    /**
     * A line carrying a particle of the Standard Model from one vertex to the other: its style, arrow and label taken
     * from the particle. An antifermion going from -> to is drawn with its arrow backwards (the arrow is the flow of
     * fermion number), labelled as the antiparticle it is.
     */
    public Line addParticle(String from, String to, String particle) {
        final FeynSM.Particle p = FeynSM.particle(particle);
        if (p == null) {
            return addLine(from, to, Style.PLAIN, particle, particle);
        }
        final Line l = addLine(from, to, p.style(), p.name(), p.tex());
        l.arrow = l.style.defaultArrow() * (p.isAnti() ? -1 : 1);
        return l;
    }

    public String newId(String prefix) {
        int n = 1;
        while (vertex(prefix + n) != null || line(prefix + n) != null) {
            n++;
        }
        return prefix + n;
    }

    public void removeVertex(Vertex v) {
        vertices.remove(v);
        lines.removeIf(l -> l.from.equals(v.id) || l.to.equals(v.id));
    }

    /** The lines that end at a vertex (a loop counted twice). */
    public int degree(String vertexId) {
        int d = 0;
        for (Line l : lines) {
            if (l.from.equals(vertexId)) {
                d++;
            }
            if (l.to.equals(vertexId)) {
                d++;
            }
        }
        return d;
    }

    /** A free end: one line only, and nothing drawn on it. */
    public boolean external(Vertex v) {
        return degree(v.id) == 1 && ("none".equals(v.marker) || v.marker.isEmpty());
    }

    /** The lines with a free end. */
    public List<Line> externalLines() {
        final List<Line> out = new ArrayList<>();
        for (Line l : lines) {
            final Vertex a = vertex(l.from);
            final Vertex b = vertex(l.to);
            if (!l.loop() && (a != null && external(a) || b != null && external(b))) {
                out.add(l);
            }
        }
        return out;
    }

    public FeynDiagram copy() {
        final FeynDiagram d = new FeynDiagram(title);
        d.process = process;
        d.note = note;
        d.info.putAll(info);
        for (Vertex v : vertices) {
            d.vertices.add(v.copy());
        }
        for (Line l : lines) {
            d.lines.add(l.copy());
        }
        return d;
    }

    /** The smallest box holding every vertex: {minX, minY, maxX, maxY}. */
    public double[] vertexBounds() {
        double x0 = Double.MAX_VALUE;
        double y0 = Double.MAX_VALUE;
        double x1 = -Double.MAX_VALUE;
        double y1 = -Double.MAX_VALUE;
        for (Vertex v : vertices) {
            x0 = Math.min(x0, v.x);
            y0 = Math.min(y0, v.y);
            x1 = Math.max(x1, v.x);
            y1 = Math.max(y1, v.y);
        }
        return vertices.isEmpty() ? new double[]{0, 0, 1, 1} : new double[]{x0, y0, x1, y1};
    }

    /** Moves the diagram so that its vertices start at the origin, and scales it. */
    public void normalize(double scale) {
        final double[] b = vertexBounds();
        for (Vertex v : vertices) {
            v.x = (v.x - b[0]) * scale;
            v.y = (v.y - b[1]) * scale;
        }
    }

    /**
     * A name fit for a file or an identifier: the process's (e+ e- > mu+ mu- gives ep_em_to_mup_mum), else the title's,
     * read the same way, so that a diagram that has only its title left keeps its name.
     */
    public String slug() {
        String s = !process.isBlank() ? process : processOf(title);
        s = s.replace("~", "bar").replace("+", "p").replace("-", "m").replace(">", "to");
        s = FeynMarkup.toPlain(s).replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (s.isEmpty()) {
            s = "feynman";
        }
        if (Character.isDigit(s.charAt(0))) {
            s = "d" + s;
        }
        return s.length() > 48 ? s.substring(0, 48) : s;
    }

    /**
     * A title read as a process is written: its part with an arrow ("Diagram 3 · e⁺ e⁻ → μ⁺ μ⁻ · s-channel γ" gives
     * "e+ e- > mu+ mu-"), its Greek letters as the Standard Model table names them (γ a, μ mu, ν v, τ ta, the others by
     * their names), a bar a tilde after what it bars (ū u~, ν̄ₑ ve~), in small letters as the table has them (Z H: z h).
     * The title as it is when it has no arrow.
     */
    static String processOf(String title) {
        if (title == null || title.isBlank()) {
            return "";
        }
        // ⁺ ₊ +, ⁻ ₋ −, ₑ e, ² 2, ℓ l, ū u and a macron
        final String plain = Normalizer.normalize(FeynMarkup.toPlain(title), Normalizer.Form.NFKD);
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < plain.length(); i++) {
            final char c = plain.charAt(i);
            switch (c) {
                case '−', '–', '—' -> b.append('-');
                case '→', '⟶', '⇒', '↦' -> b.append('>');
                case '̄', '̅' -> b.append('~');
                case '^', '_', '{', '}', '\\', '$' -> {
                    // what Unicode had no small letter for: ν_μ is νμ
                }
                default -> {
                    final String g = GREEK.get(c);
                    if (g != null) {
                        b.append(g);
                    } else if (Character.getType(c) != Character.NON_SPACING_MARK) {
                        b.append(c);
                    }
                }
            }
        }
        String s = b.toString().replaceAll("\\s-+>", " >").replace("->", ">");
        for (String part : s.split("·")) {
            if (part.indexOf('>') >= 0) {
                s = part.toLowerCase(Locale.ROOT);                  // W⁺ Z H as the table writes them: w+ z h
                break;
            }
        }
        s = s.replaceAll("~([A-Za-z0-9]+)", "$1~");                 // ν̄ₑ: v~e, written ve~
        s = s.replaceAll("\\bvmu\\b", "vm").replaceAll("\\bvta\\b", "vt");
        return s.trim();
    }

    private static final Map<Character, String> GREEK = greek();

    private static Map<Character, String> greek() {
        final Map<Character, String> m = new HashMap<>();
        final String lower = "αβγδεζηθικλμνξοπρσςτυφχψω";
        final String[] lowerNames = {"alpha", "beta", "a", "delta", "epsilon", "zeta", "eta", "theta", "iota", "kappa",
            "lambda", "mu", "v", "xi", "o", "pi", "rho", "sigma", "sigma", "ta", "upsilon", "phi", "chi", "psi", "omega"};
        final String upper = "ΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡΣΤΥΦΧΨΩ";
        final String[] upperNames = {"Alpha", "Beta", "Gamma", "Delta", "Epsilon", "Zeta", "Eta", "Theta", "Iota", "Kappa",
            "Lambda", "Mu", "Nu", "Xi", "Omicron", "Pi", "Rho", "Sigma", "Tau", "Upsilon", "Phi", "Chi", "Psi", "Omega"};
        for (int i = 0; i < lower.length(); i++) {
            m.put(lower.charAt(i), lowerNames[i]);
        }
        for (int i = 0; i < upper.length(); i++) {
            m.put(upper.charAt(i), upperNames[i]);
        }
        return Map.copyOf(m);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The .feyn text
    // ------------------------------------------------------------------------------------------------------------------

    /** The diagram as .feyn text. */
    public String toText() {
        final StringBuilder b = new StringBuilder();
        b.append("diagram ").append(quote(title)).append('\n');
        if (!process.isBlank()) {
            b.append("process ").append(process.trim()).append('\n');
        }
        if (!note.isBlank()) {
            b.append("note ").append(quote(note)).append('\n');
        }
        for (Map.Entry<String, String> e : info.entrySet()) {
            b.append("info ").append(e.getKey()).append(' ').append(quote(e.getValue())).append('\n');
        }
        for (Vertex v : vertices) {
            b.append("vertex ").append(v.id).append(' ').append(num(v.x)).append(' ').append(num(v.y));
            if (!"none".equals(v.marker)) {
                b.append(' ').append(v.marker);
            }
            if (!v.label.isEmpty()) {
                b.append(" label=").append(quote(v.label));
            }
            b.append('\n');
        }
        for (Line l : lines) {
            b.append("line ").append(l.id).append(' ').append(l.from).append(' ').append(l.to).append(' ').append(l.style.key);
            if (!l.particle.isEmpty()) {
                b.append(" particle=").append(l.particle);
            }
            if (!l.label.isEmpty()) {
                b.append(" label=").append(quote(l.label));
            }
            if (l.arrow != l.style.defaultArrow()) {
                b.append(" arrow=").append(l.arrow);
            }
            if (l.bend != 0) {
                b.append(" bend=").append(num(l.bend));
            }
            if (l.labelSide != 0) {
                b.append(" side=").append(l.labelSide > 0 ? "left" : "right");
            }
            if (!l.momentum.isEmpty()) {
                b.append(" mom=").append(quote(l.momentum));
                if (l.momentumDir < 0) {
                    b.append(" momdir=-1");
                }
            }
            if (l.loop() && l.loopAngle != 90) {
                b.append(" angle=").append(num(l.loopAngle));
            }
            if (l.color != 0) {
                b.append(" color=#").append(String.format(Locale.ROOT, "%06X", l.color & 0xFFFFFF));
            }
            b.append('\n');
        }
        return b.toString();
    }

    /** Several diagrams as one .feyn text, a blank line between each two. */
    public static String toText(List<FeynDiagram> diagrams) {
        final StringBuilder b = new StringBuilder("# Sphere Feynman Studio (.feyn): diagram, process, note, info, vertex, line\n");
        for (FeynDiagram d : diagrams) {
            b.append('\n').append(d.toText());
        }
        return b.toString();
    }

    /** Thrown with the number of the line that cannot be read. */
    public static final class ParseException extends Exception {
        private static final long serialVersionUID = 1L;
        public final int line;

        public ParseException(int line, String message) {
            super("line " + line + ": " + message);
            this.line = line;
        }
    }

    /** Reads one diagram or more from .feyn text. */
    public static List<FeynDiagram> parse(String text) throws ParseException {
        final List<FeynDiagram> out = new ArrayList<>();
        FeynDiagram d = null;
        final String[] rows = text == null ? new String[0] : text.split("\r?\n", -1);
        for (int i = 0; i < rows.length; i++) {
            final String row = rows[i].strip();
            if (row.isEmpty() || row.startsWith("#") || row.startsWith("//") || row.startsWith("%")) {
                continue;
            }
            final List<String> t = tokens(row, i + 1);
            final String word = t.get(0).toLowerCase(Locale.ROOT);
            if (d == null && !"diagram".equals(word)) {
                d = new FeynDiagram("");
                out.add(d);
            }
            switch (word) {
                case "diagram" -> {
                    d = new FeynDiagram(t.size() > 1 ? String.join(" ", t.subList(1, t.size())) : "");
                    out.add(d);
                }
                case "process" -> d.process = row.substring(row.indexOf(' ') + 1).trim();
                case "note" -> d.note = t.size() > 1 ? String.join(" ", t.subList(1, t.size())) : "";
                case "info" -> {
                    if (t.size() >= 3) {
                        d.info.put(t.get(1), String.join(" ", t.subList(2, t.size())));
                    }
                }
                case "vertex" -> {
                    if (t.size() < 4) {
                        throw new ParseException(i + 1, "vertex <id> <x> <y> [marker] [label=...]");
                    }
                    final Vertex v = new Vertex(t.get(1), number(t.get(2), i + 1), number(t.get(3), i + 1));
                    for (int k = 4; k < t.size(); k++) {
                        final String a = t.get(k);
                        final int eq = a.indexOf('=');
                        if (eq < 0) {
                            v.marker = marker(a, i + 1);
                        } else {
                            final String key = a.substring(0, eq).toLowerCase(Locale.ROOT);
                            final String val = unquote(a.substring(eq + 1));
                            switch (key) {
                                case "label" -> v.label = val;
                                case "marker" -> v.marker = marker(val, i + 1);
                                default -> throw new ParseException(i + 1, "a vertex has no '" + key + "'");
                            }
                        }
                    }
                    if (d.vertex(v.id) != null) {
                        throw new ParseException(i + 1, "vertex " + v.id + " is defined twice");
                    }
                    d.vertices.add(v);
                }
                case "line", "edge", "propagator" -> {
                    if (t.size() < 4) {
                        throw new ParseException(i + 1, "line <id> <from> <to> [style] [particle=..] [label=..] [bend=..] [arrow=..]");
                    }
                    String style = t.size() > 4 && t.get(4).indexOf('=') < 0 ? t.get(4) : null;
                    final Line l = new Line(t.get(1), t.get(2), t.get(3), Style.of(style == null ? "plain" : style));
                    boolean arrowGiven = false;
                    for (int k = style == null ? 4 : 5; k < t.size(); k++) {
                        final String a = t.get(k);
                        final int eq = a.indexOf('=');
                        if (eq < 0) {
                            throw new ParseException(i + 1, "'" + a + "': key=value expected");
                        }
                        final String key = a.substring(0, eq).toLowerCase(Locale.ROOT);
                        final String val = unquote(a.substring(eq + 1));
                        switch (key) {
                            case "particle", "p" -> l.particle = val;
                            case "label" -> l.label = val;
                            case "arrow" -> {
                                l.arrow = switch (val) {
                                    case "-1", "back", "backward", "reversed" -> -1;
                                    case "0", "none", "no" -> 0;
                                    default -> 1;
                                };
                                arrowGiven = true;
                            }
                            case "bend" -> l.bend = number(val, i + 1);
                            case "side" -> l.labelSide = switch (val.toLowerCase(Locale.ROOT)) {
                                case "left", "1", "+1" -> 1;
                                case "right", "-1" -> -1;
                                default -> 0;
                            };
                            case "mom", "momentum" -> l.momentum = val;
                            case "momdir" -> l.momentumDir = val.startsWith("-") ? -1 : 1;
                            case "angle" -> l.loopAngle = number(val, i + 1);
                            case "color", "colour" -> l.color = color(val, i + 1);
                            case "style" -> {
                                l.style = Style.of(val);
                                if (!arrowGiven) {
                                    l.arrow = l.style.defaultArrow();
                                }
                            }
                            default -> throw new ParseException(i + 1, "a line has no '" + key + "'");
                        }
                    }
                    if (style == null && !l.particle.isEmpty()) {
                        final FeynSM.Particle p = FeynSM.particle(l.particle);
                        if (p != null) {
                            l.style = p.style();
                            if (!arrowGiven) {
                                l.arrow = l.style.defaultArrow() * (p.isAnti() ? -1 : 1);
                            }
                        }
                    }
                    if (d.line(l.id) != null) {
                        throw new ParseException(i + 1, "line " + l.id + " is defined twice");
                    }
                    d.lines.add(l);
                }
                default -> throw new ParseException(i + 1, "'" + t.get(0) + "': diagram, process, note, info, vertex or line expected");
            }
        }
        for (FeynDiagram x : out) {
            for (Line l : x.lines) {
                for (String end : new String[]{l.from, l.to}) {
                    if (x.vertex(end) == null) {
                        // a line may name a vertex not declared: it is made where the line needs it
                        x.vertices.add(new Vertex(end, x.vertices.size(), 0));
                    }
                }
            }
        }
        return out;
    }

    public static FeynDiagram parseOne(String text) throws ParseException {
        final List<FeynDiagram> all = parse(text);
        if (all.isEmpty()) {
            throw new ParseException(1, "no diagram");
        }
        return all.get(0);
    }

    private static String marker(String s, int line) throws ParseException {
        final String m = s.toLowerCase(Locale.ROOT);
        return switch (m) {
            case "none", "dot", "blob", "cross", "empty", "square" -> m;
            case "crossed", "counterterm", "crossed-dot" -> "cross";
            case "circle", "open" -> "empty";
            default -> throw new ParseException(line, "'" + s + "': a marker is none, dot, blob, cross, empty or square");
        };
    }

    private static int color(String s, int line) throws ParseException {
        String c = s.trim();
        if (c.startsWith("#")) {
            c = c.substring(1);
        } else if (c.startsWith("0x")) {
            c = c.substring(2);
        }
        final Integer named = switch (c.toLowerCase(Locale.ROOT)) {
            case "black" -> 0x000000;
            case "red" -> 0xC62828;
            case "blue" -> 0x1565C0;
            case "green" -> 0x2E7D32;
            case "orange" -> 0xEF6C00;
            case "purple", "violet" -> 0x6A1B9A;
            case "gray", "grey" -> 0x757575;
            default -> null;
        };
        if (named != null) {
            return named;
        }
        try {
            return Integer.parseInt(c, 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            throw new ParseException(line, "'" + s + "' is no color (#RRGGBB or a name)");
        }
    }

    private static double number(String s, int line) throws ParseException {
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            throw new ParseException(line, "'" + s + "' is no number");
        }
    }

    /** The words of a statement: quoted strings ("..." with \" inside) kept whole, key="value" too. */
    static List<String> tokens(String row, int line) throws ParseException {
        final List<String> out = new ArrayList<>();
        final StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        boolean any = false;
        for (int i = 0; i < row.length(); i++) {
            final char c = row.charAt(i);
            if (inQuote) {
                if (c == '\\' && i + 1 < row.length() && (row.charAt(i + 1) == '"')) {
                    cur.append("\\\"");
                    i++;
                } else if (c == '"') {
                    cur.append('"');
                    inQuote = false;
                } else {
                    cur.append(c);
                }
            } else if (Character.isWhitespace(c)) {
                if (any) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    any = false;
                }
            } else {
                if (c == '"') {
                    inQuote = true;
                }
                cur.append(c);
                any = true;
            }
        }
        if (inQuote) {
            throw new ParseException(line, "a quote is not closed");
        }
        if (any) {
            out.add(cur.toString());
        }
        for (int i = 0; i < out.size(); i++) {
            final String w = out.get(i);
            if (w.startsWith("\"")) {
                out.set(i, unquote(w));
            }
        }
        return out;
    }

    static String unquote(String s) {
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1).replace("\\\"", "\"");
        }
        return s;
    }

    static String quote(String s) {
        return "\"" + (s == null ? "" : s.replace("\"", "\\\"")) + "\"";
    }

    static String num(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9) {
            return Long.toString(Math.round(v));
        }
        String s = String.format(Locale.ROOT, "%.4f", v);
        s = s.replaceAll("0+$", "");
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }
}
