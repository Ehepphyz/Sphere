package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.g4editor.Icons;
import com.sphere.core.commands.components.g4editor.SphereCreo;
import com.sphere.core.commands.components.g4editor.SphereCreo.Button;
import com.sphere.core.commands.components.g4editor.SphereCreo.Group;
import com.sphere.core.commands.components.g4editor.SphereCreo.Size;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JTextField;

/**
 * Sets how a formula stands in the document: in the line, by itself, over several lines with one number or a number each.
 * It knows where a formula may be broken: at its signs of equality, and where a side is wider than the page at its plus
 * and minus signs; never inside brackets that grow together.
 */
final class SeditEquation extends SeditInsert.Dash {
    private static final long serialVersionUID = 1L;

    enum Kind {
        INLINE("In the line", "$", "Within the text"), ONE("One line", "equation", "By itself, on one line"),
        SPLIT("Several lines", "split", "Over several lines, with one number for all"), ALIGN("Aligned", "align", "Equations under each other, each its number"),
        GATHER("Centered", "gather", "Equations under each other, each centered"), OTHER("", "", "");

        final String label, env, what;

        Kind(String label, String env, String what) {
            this.label = label;
            this.env = env;
            this.what = what;
        }
    }

    /** The width of the text of most documents, in points, when their letters have eleven. */
    private static final double PAGE = 440;

    private Kind kind = Kind.ONE;
    private String env = "", label = "", body;
    private boolean numbered = true, changed;
    private final JTextField labelField;
    private final JComponent shown = new Shown();

    SeditEquation(SeditInsert.Host host, SeditDoc d, int from, int to) {
        super(host, d, from, to);
        body = old;
        read();
        final Group k = new Group("Kind");
        k.stack(choice(Kind.INLINE), choice(Kind.ONE), choice(Kind.SPLIT));
        k.stack(choice(Kind.ALIGN), choice(Kind.GATHER), new Button(Size.SMALL, Icons.check(16), "Numbered", "LaTeX gives it a number", () -> {
            numbered = !numbered;
            set();
        }).on(() -> numbered));
        groups.add(k);
        final Group l = new Group("Lines");
        l.add(new Button(Size.LARGE, SeditIcons.formula(32, "\\begin{aligned}a&=b\\\\&=c\\end{aligned}"), "Break at signs",
            "Begins a line at each sign of equality, and where a side is wider than the page at + and \u2212", () -> {
                final String b = broken(body, host.model() == null ? Map.of() : host.model().macros);
                if (marks(b).stream().noneMatch(m -> m[2] == 0)) {
                    host.say("It fits on one line: there is nothing to break.");
                    return;
                }
                if (kind == Kind.INLINE || kind == Kind.ONE || kind == Kind.OTHER) {
                    kind = split(joined(body), 4).size() > 1 ? Kind.ALIGN : Kind.SPLIT;
                }
                body = b;
                set();
            }));
        l.stack(new Button(Size.SMALL, SeditIcons.formula(16, "a=b"), "Join lines", "Writes it on one line again", () -> {
            body = joined(body);
            if (kind != Kind.INLINE) {
                kind = Kind.ONE;
            }
            set();
        }));
        groups.add(l);
        final Group n = new Group("Label");
        labelField = SeditInsert.field(label, "The name the text refers to it by", v -> {
            label = v.strip();
            numbered |= !label.isEmpty();
            changed = true;
            shown.repaint();
            write();
        });
        n.stack(SphereCreo.labeled("Label", labelField, 170), new Button(Size.SMALL, SeditIcons.of(16, "wand"), "Name it", "A name not taken yet", () -> {
            labelField.setText(host.model() == null ? "eq:new" : TexCheck.freeLabel(host.model(), "eq:", ""));
        }));
        groups.add(n);
        final Group s = new Group("As it is printed");
        s.add(shown);
        stretch(shown, 170, 520);
        groups.add(s);
    }

    private Button choice(Kind k) {
        final String[] small = {"$x$", "x", "\\begin{aligned}a&=b\\\\&=c\\end{aligned}", "\\begin{aligned}a&=b\\\\c&=d\\end{aligned}", "\\begin{gathered}a=b\\\\c\\end{gathered}"};
        return new Button(Size.SMALL, k == Kind.INLINE ? SeditIcons.of(16, "quantity") : k == Kind.ONE ? SeditIcons.of(16, "equation") : SeditIcons.formula(16,
            small[k.ordinal()]), k.label, k.what, () -> {
                if (k == Kind.INLINE || k == Kind.ONE) {
                    body = joined(body);
                } else if (k == Kind.GATHER) {
                    body = without(body);
                }
                kind = k;
                set();
            }).on(() -> kind == k);
    }

    private void set() {
        changed = true;
        shown.repaint();
        groups.repaint();
        write();
    }

    @Override
    String title() {
        return "Equation";
    }

    @Override
    Icon icon() {
        return SeditIcons.of(32, "equation");
    }

    @Override
    String packages() {
        return changed && (kind == Kind.SPLIT || kind == Kind.ALIGN || kind == Kind.GATHER) ? "amsmath" : "";
    }

    private static final Pattern ENV = Pattern.compile("(?s)^\\\\begin\\{([A-Za-z]+)(\\*?)\\}(.*)\\\\end\\{\\1\\2\\}$");
    private static final Pattern LABEL = Pattern.compile("[ \\t]*\\\\label\\{([^{}]*)\\}[ \\t]*\\n?");

    private void read() {
        final Matcher e = ENV.matcher(old.strip());
        if (e.matches()) {
            env = e.group(1);
            numbered = e.group(2).isEmpty();
            body = e.group(3);
            kind = switch (env) {
                case "equation", "displaymath", "math" -> Kind.ONE;
                case "align", "eqnarray" -> Kind.ALIGN;
                case "gather" -> Kind.GATHER;
                default -> Kind.OTHER;
            };
            if (env.equals("eqnarray")) {
                // the older way leaves wide gaps: a & = & b becomes a &= b
                body = body.replaceAll("&\\s*(=|<|>|\\\\[A-Za-z]+)\\s*&", "&$1 ");
            }
            numbered &= !env.equals("displaymath") && !env.equals("math");
            final Matcher s = Pattern.compile("(?s)^\\s*(\\\\label\\{[^{}]*\\}\\s*)?\\\\begin\\{(split|aligned)\\}(.*)\\\\end\\{\\2\\}(\\s*\\\\label\\{[^{}]*\\})?\\s*$").matcher(body);
            if (kind == Kind.ONE && s.matches()) {
                kind = Kind.SPLIT;
                label = name(s.group(1) != null ? s.group(1) : s.group(4));
                body = s.group(3);
            }
        } else if (old.startsWith("\\[") || old.startsWith("$$")) {
            numbered = false;
            body = old.substring(2, Math.max(2, old.length() - 2));
        } else if (old.startsWith("\\(")) {
            kind = Kind.INLINE;
            body = old.substring(2, Math.max(2, old.length() - 2));
        } else if (old.startsWith("$")) {
            kind = Kind.INLINE;
            body = old.substring(1, Math.max(1, old.length() - 1));
        }
        numbered &= kind != Kind.INLINE;
        // one label is the equation's; several stay on their lines
        final Matcher l = LABEL.matcher(body);
        int n = 0;
        while (l.find()) {
            n++;
        }
        if (n == 1) {
            label = name(body);
            body = LABEL.matcher(body).replaceFirst("");
        }
        body = body.strip();
    }

    private static String name(String s) {
        final Matcher m = Pattern.compile("\\\\label\\{([^{}]*)\\}").matcher(s == null ? "" : s);
        return m.find() ? m.group(1) : "";
    }

    @Override
    String text() {
        if (!changed) {
            return old;
        }
        final String t = d.text();
        final int line = t.lastIndexOf('\n', at - 1) + 1;
        final String before = t.substring(line, Math.min(at, t.length()));
        final StringBuilder in = new StringBuilder();
        for (int k = 0; k < before.length() && Character.isWhitespace(before.charAt(k)); k++) {
            in.append(before.charAt(k));
        }
        if (kind == Kind.INLINE) {
            return "$" + body.replaceAll("\\s*\\n\\s*", " ").strip() + "$";
        }
        final String inner = body.strip().replaceAll("\\n[ \\t]*", "\n" + in + "  "), tag = label.isEmpty() || !numbered ? "" : "\\label{" + label + "}";
        final String out = switch (kind) {
            case ONE -> numbered ? "\\begin{equation}" + tag + "\n" + in + "  " + inner + "\n" + in + "\\end{equation}" : "\\[\n" + in + "  " + inner + "\n" + in + "\\]";
            case SPLIT -> {
                final String deep = body.strip().replaceAll("\\n[ \\t]*", "\n" + in + "    ");
                yield (numbered ? "\\begin{equation}" + tag : "\\[") + "\n" + in + "  \\begin{" + (numbered ? "split" : "aligned") + "}\n" + in + "    " + deep + "\n" + in
                    + "  \\end{" + (numbered ? "split" : "aligned") + "}\n" + in + (numbered ? "\\end{equation}" : "\\]");
            }
            default -> {
                final String e = (kind == Kind.OTHER ? env : kind.env) + (numbered ? "" : "*");
                yield "\\begin{" + e + "}" + tag + "\n" + in + "  " + inner + "\n" + in + "\\end{" + e + "}";
            }
        };
        // a formula that stood in a line gets lines of its own
        final boolean inside = old.startsWith("$") && !old.startsWith("$$") || old.startsWith("\\(");
        return !inside ? out : (before.isBlank() ? "" : "\n" + in) + out + "\n" + in;
    }

    // ------------------------------------------------------------------
    // Where a formula may be broken
    // ------------------------------------------------------------------

    private static final Set<String> SIGNS = Set.of("leq", "le", "geq", "ge", "approx", "simeq", "sim", "equiv", "propto", "ll", "gg", "neq", "ne", "lesssim", "gtrsim",
        "coloneqq", "cong", "to", "rightarrow", "Rightarrow", "Leftrightarrow", "iff", "implies", "longrightarrow");

    /**
     * What stands outside all brackets and environments: {from, to, what}, what 0 the end of a line, 1 an &, 2 a sign of
     * equality or order, 3 a plus or a minus between two terms, 4 a wide space that sets two formulas apart.
     */
    static List<int[]> marks(String s) {
        final List<int[]> out = new ArrayList<>();
        int depth = 0;
        boolean term = false;
        for (int k = 0; k < s.length(); k++) {
            final char c = s.charAt(k);
            if (c == '%') {
                final int e = s.indexOf('\n', k);
                k = e < 0 ? s.length() : e;
            } else if (c == '\\') {
                int e = k + 1;
                while (e < s.length() && Character.isLetter(s.charAt(e))) {
                    e++;
                }
                if (e == k + 1) {
                    e = Math.min(s.length(), k + 2);
                    if (s.startsWith("\\\\", k)) {
                        if (depth == 0) {
                            final Matcher o = Pattern.compile("\\*?(?:\\[[^\\]]*\\])?").matcher(s).region(e, s.length());
                            e = o.lookingAt() ? o.end() : e;
                            out.add(new int[] {k, e, 0});
                            term = false;
                        }
                    } else if (s.charAt(k + 1 < s.length() ? k + 1 : k) == '{') {
                        depth++;
                    } else if (s.charAt(k + 1 < s.length() ? k + 1 : k) == '}') {
                        depth--;
                    }
                } else {
                    final String n = s.substring(k + 1, e);
                    switch (n) {
                        case "begin", "left", "langle", "lfloor", "lceil" -> depth++;
                        case "end", "right", "rangle", "rfloor", "rceil" -> depth--;
                        case "quad", "qquad" -> {
                            if (depth == 0) {
                                out.add(new int[] {k, e, 4});
                                term = false;
                            }
                        }
                        case "pm", "mp", "oplus" -> {
                            if (depth == 0 && term) {
                                out.add(new int[] {k, e, 3});
                            }
                        }
                        default -> {
                            if (depth == 0 && SIGNS.contains(n) && !s.startsWith("\\not", Math.max(0, k - 4))) {
                                out.add(new int[] {k, e, 2});
                                term = false;
                            } else {
                                term = true;
                            }
                        }
                    }
                    if (n.equals("left") || n.equals("right") || n.equals("begin") || n.equals("end")) {
                        // the bracket after \left is not one of its own; the name after \begin neither
                        while (e < s.length() && s.charAt(e) == ' ') {
                            e++;
                        }
                        if (n.equals("left") || n.equals("right")) {
                            e = e < s.length() && s.charAt(e) == '\\' ? e + 2 : e + 1;
                        } else if (e < s.length() && s.charAt(e) == '{') {
                            e = Math.max(e, s.indexOf('}', e)) + 1;
                        }
                        term = true;
                    }
                }
                k = e - 1;
            } else if (c == '{' || c == '(' || c == '[') {
                depth++;
            } else if (c == '}' || c == ')' || c == ']') {
                depth = Math.max(0, depth - 1);
                term = true;
            } else if (depth == 0 && c == '&') {
                out.add(new int[] {k, k + 1, 1});
            } else if (depth == 0 && "=<>".indexOf(c) >= 0) {
                out.add(new int[] {k, k + 1, 2});
                term = false;
            } else if (depth == 0 && (c == '+' || c == '-')) {
                if (term) {
                    out.add(new int[] {k, k + 1, 3});
                }
                term = false;
            } else if (!Character.isWhitespace(c)) {
                term = true;
            }
        }
        return out;
    }

    /** The parts of a formula between marks of one kind. */
    private static List<String> split(String s, int what) {
        final List<String> out = new ArrayList<>();
        int from = 0;
        for (int[] m : marks(s)) {
            if (m[2] == what) {
                out.add(s.substring(from, m[0]));
                from = m[1];
            }
        }
        out.add(s.substring(from));
        out.removeIf(String::isBlank);
        return out;
    }

    private static String without(String s) {
        final StringBuilder b = new StringBuilder(s);
        final List<int[]> all = marks(s);
        for (int k = all.size() - 1; k >= 0; k--) {
            if (all.get(k)[2] == 1) {
                b.delete(all.get(k)[0], all.get(k)[1]);
            }
        }
        return b.toString();
    }

    /** On one line: a line that begins with its sign goes on with the one above, another is an equation of its own. */
    static String joined(String s) {
        final StringBuilder b = new StringBuilder();
        for (String line : split(s, 0)) {
            final List<int[]> m = marks(line);
            final int first = m.stream().filter(x -> x[2] == 1).mapToInt(x -> x[0]).findFirst().orElse(-1);
            final String head = first < 0 ? line : line.substring(0, first), one = without(line).replaceAll("\\\\(?:notag|nonumber)\\b", "").replaceAll(
                "^\\s*(?:\\{\\})?\\\\q?quad\\s*", "").replaceAll("[ \\t]*\\n[ \\t]*", " ").replaceAll(" {2,}", " ").strip();
            final boolean goesOn = head.replace("{}", "").replaceAll("\\\\q?quad", "").isBlank() || one.matches("(?s)[=+<>-].*");
            if (!b.isEmpty()) {
                b.append(goesOn ? " " : b.charAt(b.length() - 1) == ',' ? " \\quad " : ", \\quad ");
            }
            b.append(one);
        }
        return b.toString().strip();
    }

    private static double width(String s, Map<String, TexMath.Macro> macros) {
        return TexMath.set(s.replace("&", ""), 11, true, macros).width;
    }

    /** Broken at its signs, one under the other, each line no wider than the page. */
    static String broken(String s, Map<String, TexMath.Macro> macros) {
        final List<String> lines = new ArrayList<>();
        for (String one : split(joined(s), 4)) {
            final String t = one.strip();
            final List<int[]> signs = marks(t).stream().filter(m -> m[2] == 2).toList();
            if (signs.isEmpty()) {
                lines.add("& " + t);
                continue;
            }
            final String left = t.substring(0, signs.get(0)[0]).strip();
            for (int k = 0; k < signs.size(); k++) {
                final int[] m = signs.get(k);
                final String right = t.substring(m[1], k + 1 < signs.size() ? signs.get(k + 1)[0] : t.length()).strip();
                final String sign = t.substring(m[0], m[1]);
                String line = (k == 0 ? left + " " : "") + "&" + sign + " ";
                final double used = width(left + sign, macros);
                // terms are put on a line as long as they fit
                final List<int[]> plus = marks(right).stream().filter(p -> p[2] == 3).toList();
                int from = 0;
                final StringBuilder now = new StringBuilder();
                for (int j = 0; j <= plus.size(); j++) {
                    final int end = j < plus.size() ? plus.get(j)[0] : right.length();
                    final String term = right.substring(from, end);
                    if (!now.isEmpty() && used + width(now + term, macros) > PAGE) {
                        lines.add(line + now.toString().strip());
                        line = "&\\quad ";
                        now.setLength(0);
                    }
                    now.append(term);
                    from = end;
                }
                lines.add(line + now.toString().strip());
            }
        }
        return String.join(" \\\\\n", lines);
    }

    private final class Shown extends JComponent {
        private static final long serialVersionUID = 1L;

        Shown() {
            setToolTipText("The formula as it is printed");
            setPreferredSize(new Dimension(330, 68));
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final SphereCreo.Palette p = SphereCreo.palette();
            final Graphics2D g = SphereCreo.smooth(g0);
            g.setColor(p.field());
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 6, 6);
            g.setColor(p.fieldLine());
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 6, 6);
            final Map<String, TexMath.Macro> macros = host.model() == null ? Map.of() : host.model().macros;
            final String b = body.strip();
            final boolean many = kind == Kind.SPLIT || kind == Kind.ALIGN || kind == Kind.OTHER;
            final TexMath.Formula f = TexMath.set(many ? "\\begin{aligned}" + b + "\\end{aligned}" : kind == Kind.GATHER ? "\\begin{gathered}" + b + "\\end{gathered}" : b, 15,
                kind != Kind.INLINE, macros);
            final double room = getWidth() - (numbered ? 46 : 16), k = Math.min(1, Math.min(room / Math.max(1, f.width), (getHeight() - 20) / Math.max(1, f.height + f.depth)));
            final Graphics2D s = (Graphics2D) g.create();
            s.translate(8 + (room - f.width * k) / 2, (getHeight() - 8) / 2.0 + (f.height - f.depth) * k / 2);
            s.scale(k, k);
            f.paint(s, 0, 0, p.text());
            s.dispose();
            g.setFont(SphereCreo.SMALL);
            g.setColor(p.textDim());
            if (numbered) {
                g.drawString("(1)", getWidth() - 24, getHeight() / 2 + 1);
            }
            final double w = f.width * 11 / 15;
            if (w > PAGE && kind != Kind.INLINE) {
                g.setColor(Icons.ORANGE);
                g.drawString("wider than most pages: break it", 8, getHeight() - 5);
            }
            g.dispose();
        }
    }
}
