package com.sphere.core.snn.feynman;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The labels of a diagram, in a small LaTeX: {@code e^-}, {@code \mu^+}, {@code \bar{u}}, {@code \nu_e},
 * {@code \gamma}, {@code W^\pm}, {@code Z/\gamma^*}, {@code \tilde{\chi}^0_1}, {@code \mathrm{GeV}}. Greek letters may
 * also be typed as they are (γ, μ). A label is read into a tree once, then written out for each place it goes: laid
 * out in runs of text for Java2D, the PDF and the SVG; as ROOT's TLatex ({@code #bar{#nu}_{e}}); as LaTeX for
 * TikZ-Feynman and matplotlib's mathtext; as plain Unicode text.
 */
public final class FeynMarkup {

    private FeynMarkup() {
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The tree
    // ------------------------------------------------------------------------------------------------------------------

    /** What a character is set as: a Latin letter (italic), roman text, a Greek letter, a symbol. */
    public enum Kind { LETTER, ROMAN, GREEK, SYMBOL }

    sealed interface Node permits Txt, Seq, Sup, Sub, Accent, Upright {
    }

    record Txt(String s, Kind kind) implements Node {
    }

    record Seq(List<Node> items) implements Node {
    }

    record Sup(Node body) implements Node {
    }

    record Sub(Node body) implements Node {
    }

    record Accent(String type, Node body) implements Node {     // bar, tilde, hat
    }

    record Upright(Node body) implements Node {                 // \mathrm, \text
    }

    static final Map<String, String> GREEK = new LinkedHashMap<>();
    static final Map<String, String> GREEK_NAME = new HashMap<>();
    static final Map<String, String> SYMBOLS = new LinkedHashMap<>();
    static final Map<String, String> SYMBOL_NAME = new HashMap<>();

    static {
        final String[][] g = {
            {"alpha", "α"}, {"beta", "β"}, {"gamma", "γ"}, {"delta", "δ"}, {"epsilon", "ε"}, {"varepsilon", "ε"}, {"zeta", "ζ"},
            {"eta", "η"}, {"theta", "θ"}, {"vartheta", "ϑ"}, {"iota", "ι"}, {"kappa", "κ"}, {"lambda", "λ"}, {"mu", "μ"},
            {"nu", "ν"}, {"xi", "ξ"}, {"pi", "π"}, {"rho", "ρ"}, {"sigma", "σ"}, {"tau", "τ"}, {"upsilon", "υ"}, {"phi", "φ"},
            {"varphi", "φ"}, {"chi", "χ"}, {"psi", "ψ"}, {"omega", "ω"},
            {"Gamma", "Γ"}, {"Delta", "Δ"}, {"Theta", "Θ"}, {"Lambda", "Λ"}, {"Xi", "Ξ"}, {"Pi", "Π"}, {"Sigma", "Σ"},
            {"Upsilon", "Υ"}, {"Phi", "Φ"}, {"Psi", "Ψ"}, {"Omega", "Ω"}};
        for (String[] e : g) {
            GREEK.put(e[0], e[1]);
            GREEK_NAME.putIfAbsent(e[1], e[0]);
        }
        final String[][] s = {
            {"to", "→"}, {"rightarrow", "→"}, {"leftarrow", "←"}, {"pm", "±"}, {"mp", "∓"}, {"prime", "′"}, {"ast", "∗"},
            {"star", "⋆"}, {"infty", "∞"}, {"cdot", "·"}, {"times", "×"}, {"ell", "ℓ"}, {"partial", "∂"}, {"hbar", "ℏ"},
            {"leq", "≤"}, {"geq", "≥"}, {"neq", "≠"}, {"approx", "≈"}, {"sim", "∼"}, {"otimes", "⊗"}, {"oplus", "⊕"}};
        for (String[] e : s) {
            SYMBOLS.put(e[0], e[1]);
            SYMBOL_NAME.putIfAbsent(e[1], e[0]);
        }
    }

    /** Reads a label into its tree. Never fails: what it cannot read is kept as text. */
    static Node parse(String markup) {
        final Parser p = new Parser(markup == null ? "" : markup);
        return p.sequence(false);
    }

    private static final class Parser {
        final String s;
        int i;

        Parser(String s) {
            this.s = s;
        }

        Seq sequence(boolean inGroup) {
            final List<Node> out = new ArrayList<>();
            while (i < s.length()) {
                final char c = s.charAt(i);
                if (c == '}') {
                    i++;
                    if (inGroup) {
                        break;
                    }
                    continue;              // a brace left open the other way: dropped
                }
                if (c == '^' || c == '_') {
                    i++;
                    final Node arg = atom();
                    out.add(c == '^' ? new Sup(arg) : new Sub(arg));
                    continue;
                }
                final Node a = atom();
                if (a != null) {
                    out.add(a);
                }
            }
            return new Seq(out);
        }

        /** One thing: a group, a command with its argument, a character. */
        Node atom() {
            if (i >= s.length()) {
                return new Seq(List.of());
            }
            final char c = s.charAt(i);
            if (c == '{') {
                i++;
                return sequence(true);
            }
            if (c == '$') {
                i++;
                return null;
            }
            if (c == '\\') {
                i++;
                if (i >= s.length()) {
                    return new Txt("\\", Kind.ROMAN);
                }
                final int start = i;
                if (Character.isLetter(s.charAt(i))) {
                    while (i < s.length() && Character.isLetter(s.charAt(i))) {
                        i++;
                    }
                } else {
                    i++;
                }
                final String name = s.substring(start, i);
                switch (name) {
                    case "bar", "overline", "widebar" -> {
                        return new Accent("bar", atom());
                    }
                    case "tilde", "widetilde" -> {
                        return new Accent("tilde", atom());
                    }
                    case "hat", "widehat" -> {
                        return new Accent("hat", atom());
                    }
                    case "mathrm", "text", "rm", "textrm", "mathsf", "operatorname" -> {
                        return new Upright(atom());
                    }
                    case "mathit", "textit", "mathbf", "boldsymbol", "mathcal" -> {
                        return atom();
                    }
                    case ",", ";", ":", " ", "quad" -> {
                        return new Txt(" ", Kind.ROMAN);
                    }
                    case "!" -> {
                        return null;
                    }
                    case "{", "}", "$", "%", "&", "#", "_" -> {
                        return new Txt(name, Kind.ROMAN);
                    }
                    case "\\" -> {
                        return new Txt(" ", Kind.ROMAN);
                    }
                    default -> {
                        if (GREEK.containsKey(name)) {
                            return new Txt(GREEK.get(name), Kind.GREEK);
                        }
                        if (SYMBOLS.containsKey(name)) {
                            return new Txt(SYMBOLS.get(name), Kind.SYMBOL);
                        }
                        return new Txt(name, Kind.ROMAN);         // a command not known: its name
                    }
                }
            }
            i++;
            return new Txt(String.valueOf(c), kindOf(c));
        }
    }

    static Kind kindOf(char c) {
        if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') {
            return Kind.LETTER;
        }
        if (c >= 0x0370 && c <= 0x03FF) {
            return Kind.GREEK;
        }
        if (c == '-' || c == '−' || c == '→' || c == '±' || c == '∓' || c == '′' || c == '∞' || c == '×' || c == '·' || c == 'ℓ'
            || c == '∗' || c == '⊗' || c == '⊕' || c == '≤' || c == '≥' || c == '≈' || c == '∼' || c == '∂' || c == 'ℏ') {
            return Kind.SYMBOL;
        }
        return Kind.ROMAN;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Written out
    // ------------------------------------------------------------------------------------------------------------------

    /** The label as plain Unicode text: νₑ, μ⁺, ū, W⁺. */
    public static String toPlain(String markup) {
        final StringBuilder b = new StringBuilder();
        plain(parse(markup), b, 0, false);
        return b.toString().trim();
    }

    private static final String SUP_FROM = "+-−0123456789=()n*";
    private static final String SUP_TO = "⁺⁻⁻⁰¹²³⁴⁵⁶⁷⁸⁹⁼⁽⁾ⁿ*";
    private static final String SUB_FROM = "+-−0123456789=()aehijklmnoprstuvx";
    private static final String SUB_TO = "₊₋₋₀₁₂₃₄₅₆₇₈₉₌₍₎ₐₑₕᵢⱼₖₗₘₙₒₚᵣₛₜᵤᵥₓ";

    private static void plain(Node n, StringBuilder b, int level, boolean bar) {
        switch (n) {
            case Txt t -> {
                for (char c : t.s().toCharArray()) {
                    char out = c == '-' ? '−' : c;
                    String w = String.valueOf(out);
                    if (level > 0 && SUP_FROM.indexOf(c) >= 0) {
                        w = String.valueOf(SUP_TO.charAt(SUP_FROM.indexOf(c)));
                    } else if (level < 0 && SUB_FROM.indexOf(c) >= 0) {
                        w = String.valueOf(SUB_TO.charAt(SUB_FROM.indexOf(c)));
                    } else if (level != 0) {
                        w = (level > 0 ? "^" : "_") + w;
                    }
                    b.append(w);
                    if (bar) {
                        b.append('̄');
                    }
                }
            }
            case Seq q -> {
                for (Node x : q.items()) {
                    plain(x, b, level, bar);
                }
            }
            case Sup s -> plain(s.body(), b, level + 1, bar);
            case Sub s -> plain(s.body(), b, level - 1, bar);
            case Accent a -> plain(a.body(), b, level, bar || "bar".equals(a.type()));
            case Upright u -> plain(u.body(), b, level, bar);
        }
    }

    /**
     * A label written in LaTeX math -- by {@link #toTex}, or by a hand in a program -- read as a label: in math the
     * spaces are not text ("\nu _{e}" is ν_e), "\ " is one.
     */
    public static String fromTex(String tex) {
        if (tex == null) {
            return "";
        }
        final StringBuilder b = new StringBuilder();
        int i = 0;
        while (i < tex.length()) {
            final char c = tex.charAt(i);
            if (c == '\\' && i + 1 < tex.length() && Character.isLetter(tex.charAt(i + 1))) {
                int j = i + 1;
                while (j < tex.length() && Character.isLetter(tex.charAt(j))) {
                    j++;
                }
                b.append(tex, i, j);
                while (j < tex.length() && Character.isWhitespace(tex.charAt(j))) {
                    j++;                                  // the space ending a command's name
                }
                if (j < tex.length() && Character.isLetter(tex.charAt(j))) {
                    b.append("{}");                       // "\gamma Z": the command kept apart from the letter after it
                }
                i = j;
            } else if (c == '\\' && i + 1 < tex.length()) {
                final char n = tex.charAt(i + 1);
                if (n == ' ') {
                    b.append(' ');
                } else {
                    b.append(c).append(n);
                }
                i += 2;
            } else {
                if (!Character.isWhitespace(c)) {
                    b.append(c);
                }
                i++;
            }
        }
        return b.toString();
    }

    /** The label as LaTeX math (no dollars), the same for TikZ-Feynman and matplotlib: \bar{\nu}_{e}. */
    public static String toTex(String markup) {
        final StringBuilder b = new StringBuilder();
        tex(parse(markup), b);
        return b.toString().trim();
    }

    private static void tex(Node n, StringBuilder b) {
        switch (n) {
            case Txt t -> {
                for (char c : t.s().toCharArray()) {
                    final String g = GREEK_NAME.get(String.valueOf(c));
                    final String sy = SYMBOL_NAME.get(String.valueOf(c));
                    if (g != null) {
                        b.append('\\').append(g).append(' ');
                    } else if (c == '−') {
                        b.append('-');
                    } else if (c == '′') {
                        b.append('\'');
                    } else if (c == '∗') {
                        b.append('*');
                    } else if (sy != null) {
                        b.append('\\').append(sy).append(' ');
                    } else if (c == ' ') {
                        b.append("\\ ");
                    } else if ("{}$%&#_".indexOf(c) >= 0) {
                        b.append('\\').append(c);
                    } else if (c == '\\') {
                        b.append("\\backslash ");
                    } else {
                        b.append(c);
                    }
                }
            }
            case Seq q -> {
                for (Node x : q.items()) {
                    tex(x, b);
                }
            }
            case Sup s -> {
                b.append("^{");
                tex(s.body(), b);
                trimSpace(b);
                b.append('}');
            }
            case Sub s -> {
                b.append("_{");
                tex(s.body(), b);
                trimSpace(b);
                b.append('}');
            }
            case Accent a -> {
                b.append('\\').append(a.type()).append('{');
                tex(a.body(), b);
                trimSpace(b);
                b.append('}');
            }
            case Upright u -> {
                b.append("\\mathrm{");
                tex(u.body(), b);
                trimSpace(b);
                b.append('}');
            }
        }
    }

    private static void trimSpace(StringBuilder b) {
        while (!b.isEmpty() && b.charAt(b.length() - 1) == ' ' && (b.length() < 2 || b.charAt(b.length() - 2) != '\\')) {
            b.setLength(b.length() - 1);
        }
    }

    /** The label as ROOT's TLatex: #bar{#nu}_{e}, #it{e}^{-}. */
    public static String toTLatex(String markup) {
        final StringBuilder b = new StringBuilder();
        tlatex(parse(markup), b, false);
        return b.toString();
    }

    private static void tlatex(Node n, StringBuilder b, boolean upright) {
        switch (n) {
            case Txt t -> {
                final StringBuilder letters = new StringBuilder();
                for (char c : t.s().toCharArray()) {
                    if (t.kind() == Kind.LETTER && !upright) {
                        letters.append(c);
                        continue;
                    }
                    flushItalic(letters, b);
                    final String g = GREEK_NAME.get(String.valueOf(c));
                    if (g != null) {
                        b.append('#').append(g);
                    } else {
                        b.append(switch (c) {
                            case '−', '-' -> "-";
                            case '→' -> "#rightarrow";
                            case '←' -> "#leftarrow";
                            case '±' -> "#pm";
                            case '∓' -> "#mp";
                            case '′' -> "'";
                            case '∞' -> "#infty";
                            case '×' -> "#times";
                            case '·' -> "#upoint";
                            case 'ℓ' -> "#it{l}";
                            case '∗', '⋆' -> "*";
                            case '∂' -> "#partial";
                            case '≤' -> "#leq";
                            case '≥' -> "#geq";
                            case '≈' -> "#approx";
                            case '∼' -> "#sim";
                            case '⊗' -> "#otimes";
                            case '⊕' -> "#oplus";
                            case '#' -> "#";
                            case '{' -> "#{";
                            case '}' -> "#}";
                            default -> String.valueOf(c);
                        });
                    }
                }
                flushItalic(letters, b);
            }
            case Seq q -> {
                for (Node x : q.items()) {
                    tlatex(x, b, upright);
                }
            }
            case Sup s -> {
                b.append("^{");
                tlatex(s.body(), b, upright);
                b.append('}');
            }
            case Sub s -> {
                b.append("_{");
                tlatex(s.body(), b, upright);
                b.append('}');
            }
            case Accent a -> {
                b.append('#').append("bar".equals(a.type()) ? "bar" : "tilde".equals(a.type()) ? "tilde" : "hat").append('{');
                tlatex(a.body(), b, upright);
                b.append('}');
            }
            case Upright u -> tlatex(u.body(), b, true);
        }
    }

    private static void flushItalic(StringBuilder letters, StringBuilder b) {
        if (!letters.isEmpty()) {
            b.append("#it{").append(letters).append('}');
            letters.setLength(0);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Laid out
    // ------------------------------------------------------------------------------------------------------------------

    /** A piece of text placed: its characters, how they are set, where its baseline starts, its size. */
    public record Piece(String text, Kind kind, boolean upright, double x, double y, double size) {
    }

    /** A bar, a tilde or a hat over some text, from x0 to x1 at height y. */
    public record Mark(String type, double x0, double x1, double y, double size) {
    }

    /** A label laid out: its pieces and marks, measured from its baseline's start (y upwards). */
    public record Layout(List<Piece> pieces, List<Mark> marks, double width, double ascent, double descent) {
    }

    /** How wide a piece of text is set in a given kind and size. */
    public interface Metrics {
        double width(String text, Kind kind, boolean upright, double size);
    }

    /** Times New Roman's widths, measured by Java (Times, as PDF names it, has the same). */
    public static final Metrics TIMES = new Metrics() {
        private final FontRenderContext frc = new FontRenderContext(null, true, true);
        private final Font italic = new Font("Times New Roman", Font.ITALIC, 100);
        private final Font roman = new Font("Times New Roman", Font.PLAIN, 100);

        @Override
        public double width(String text, Kind kind, boolean upright, double size) {
            final Font f = kind == Kind.LETTER && !upright ? italic : roman;
            String t = text;
            if (f.canDisplayUpTo(t) >= 0) {
                t = t.replaceAll("[^\\x20-\\x7E]", "m");
            }
            return f.getStringBounds(t, frc).getWidth() * size / 100.0;
        }
    };

    private static final String LOW = "acegmnopqrsuvwxyzıαγεηικμνοπρστυχω";

    /** A label laid out at a size (the height of its em), its pieces placed. */
    public static Layout layout(String markup, double size, Metrics m) {
        final List<Piece> pieces = new ArrayList<>();
        final List<Mark> marks = new ArrayList<>();
        final double[] state = {0, 0.7 * size, 0.22 * size};          // x, ascent, descent
        place(parse(markup), 0, 0, size, false, m, pieces, marks, state);
        return new Layout(pieces, marks, state[0], state[1], state[2]);
    }

    /** Plain text (a caption) laid out as it is: upright, nothing read as a command or a script. */
    public static Layout layoutPlain(String text, double size, Metrics m) {
        final List<Piece> pieces = new ArrayList<>();
        final List<Mark> marks = new ArrayList<>();
        final double[] state = {0, 0.7 * size, 0.22 * size};
        place(new Txt(text == null ? "" : text.replace('−', '-'), Kind.ROMAN), 0, 0, size, true, m, pieces, marks, state);
        return new Layout(pieces, marks, state[0], state[1], state[2]);
    }

    private static void place(Node n, int level, double y, double size, boolean upright, Metrics m, List<Piece> pieces,
                              List<Mark> marks, double[] st) {
        switch (n) {
            case Txt t -> {
                // runs of one kind each: a command's name and \mathrm are upright, a minus sign is a symbol
                final String s = upright ? t.s() : t.s().replace('-', '−');
                final Kind[] kinds = new Kind[s.length()];
                for (int k = 0; k < s.length(); k++) {
                    final Kind kc = upright && s.charAt(k) == '-' ? Kind.ROMAN : kindOf(s.charAt(k));
                    Kind use = t.kind() == Kind.GREEK || t.kind() == Kind.SYMBOL ? t.kind() : kc;
                    if (use == Kind.LETTER && (upright || t.kind() == Kind.ROMAN)) {
                        use = Kind.ROMAN;
                    }
                    kinds[k] = use;
                }
                int k = 0;
                while (k < s.length()) {
                    int e = k + 1;
                    while (e < s.length() && kinds[e] == kinds[k]) {
                        e++;
                    }
                    final String part = s.substring(k, e);
                    pieces.add(new Piece(part, kinds[k], upright, st[0], y, size));
                    st[0] += m.width(part, kinds[k], upright, size);
                    st[1] = Math.max(st[1], y + 0.72 * size);
                    st[2] = Math.max(st[2], -y + 0.22 * size);
                    k = e;
                }
            }
            case Seq q -> {
                for (Node x : q.items()) {
                    place(x, level, y, size, upright, m, pieces, marks, st);
                }
            }
            case Sup s -> {
                final double sz = size * (level >= 1 ? 0.8 : 0.7);
                place(s.body(), level + 1, y + 0.42 * size, sz, upright, m, pieces, marks, st);
            }
            case Sub s -> {
                final double sz = size * (level <= -1 ? 0.8 : 0.7);
                place(s.body(), level - 1, y - 0.2 * size, sz, upright, m, pieces, marks, st);
            }
            case Accent a -> {
                final double x0 = st[0];
                final int before = pieces.size();
                place(a.body(), level, y, size, upright, m, pieces, marks, st);
                boolean low = true;
                for (int k = before; k < pieces.size(); k++) {
                    for (char c : pieces.get(k).text().toCharArray()) {
                        if (LOW.indexOf(c) < 0) {
                            low = false;
                        }
                    }
                }
                final double slant = 0.07 * size;
                final double my = y + (low ? 0.6 : 0.8) * size;
                marks.add(new Mark(a.type(), x0 + 0.06 * size + slant, st[0] - 0.02 * size + slant, my, size));
                st[1] = Math.max(st[1], my + 0.12 * size);
            }
            case Upright u -> place(u.body(), level, y, size, true, m, pieces, marks, st);
        }
    }

    /** True when the label has nothing to show. */
    public static boolean blank(String markup) {
        return markup == null || toPlain(markup).isBlank();
    }
}
