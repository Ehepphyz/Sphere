package com.sphere.core.commands.components.sedit;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sets LaTeX formulas in Java, by TeX's own rules: the classes of atoms and the space between them, the four styles,
 * limits, fractions, roots, delimiters as high as what they hold, matrices and alignments, the commands a document
 * defines for itself. A formula shows while it is typed, in a millisecond or so, with no LaTeX at work; what cannot be
 * read is drawn in red where it stands and said in words.
 */
final class TexMath {

    private TexMath() {
    }

    /** A command a document defines: its number of arguments, the default of the first (or null), what it stands for. */
    record Macro(int args, String option, String body) {
    }

    /** A formula set, ready to be drawn at any place. */
    static final class Formula {
        final double width, height, depth;
        /** What could not be read, in words, or null; and where in the source. */
        final String error;
        final int errorAt;
        private final Box box;

        private Formula(Box box, String error, int errorAt) {
            this.box = box;
            this.width = box.w;
            this.height = box.h;
            this.depth = box.d;
            this.error = error;
            this.errorAt = errorAt;
        }

        void paint(Graphics2D g0, double x, double baseline, Color ink) {
            final Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.setColor(ink);
            box.paint(g, x, baseline);
            g.dispose();
        }
    }

    /** Sets a formula at a size (the em, in pixels), displayed or as in the text. Never throws: see Formula.error. */
    static Formula set(String tex, double size, boolean display, Map<String, Macro> macros) {
        final Problems p = new Problems();
        Box b;
        try {
            final Parser parser = new Parser(tex, macros == null ? Map.of() : macros, 0, p, true);
            final Row row = parser.all();
            b = row.box(new Ctx(size, display ? 0 : 1));
        } catch (RuntimeException | StackOverflowError e) {
            p.say("this formula cannot be drawn", 0);
            b = new Box();
        }
        return new Formula(b, p.text, p.at);
    }

    private static final class Problems {
        String text;
        int at = -1;

        void say(String what, int where) {
            if (text == null) {
                text = what;
                at = where;
            }
        }
    }

    // ------------------------------------------------------------------
    // Letters
    // ------------------------------------------------------------------

    /** The letters a command chooses: \mathbf, \mathcal... */
    enum Letters { MATH, ROMAN, ITALIC, BOLD, BOLDITALIC, SCRIPT, FRAKTUR, DOUBLE, SANS, MONO }

    /** A glyph at one em = 1: its outline (y down, baseline at 0), its advance and its ink. */
    private record Glyph(Shape outline, double advance, double left, double right, double top, double bottom) {
    }

    private static final FontRenderContext FRC = new FontRenderContext(null, true, true);
    private static final Map<Integer, Glyph> GLYPHS = new ConcurrentHashMap<>();
    private static volatile Font face;

    /** The font of formulas: the system's math font, found once. */
    private static Font face() {
        Font f = face;
        if (f == null) {
            for (String name : new String[] {"Cambria Math", "Latin Modern Math", "STIX Two Math", "TeX Gyre Termes Math",
                "Libertinus Math", "DejaVu Math TeX Gyre", "Asana Math", "FreeSerif", "DejaVu Serif"}) {
                f = new Font(name, Font.PLAIN, 1000);
                if (f.getFamily(Locale.ROOT).equalsIgnoreCase(name)) {
                    break;
                }
                f = null;
            }
            f = f == null ? new Font(Font.SERIF, Font.PLAIN, 1000) : f;
            face = f;
        }
        return f;
    }

    private static Glyph glyph(int cp) {
        return GLYPHS.computeIfAbsent(cp, c -> {
            Font f = face();
            if (!f.canDisplay(c)) {
                for (String name : new String[] {"Segoe UI Symbol", "Cambria", "DejaVu Sans", Font.SERIF, Font.SANS_SERIF}) {
                    final Font other = new Font(name, Font.PLAIN, 1000);
                    if (other.canDisplay(c)) {
                        f = other;
                        break;
                    }
                }
            }
            final GlyphVector v = f.createGlyphVector(FRC, Character.toString(c));
            final Shape s = AffineTransform.getScaleInstance(0.001, 0.001).createTransformedShape(v.getOutline());
            final Rectangle2D b = s.getBounds2D();
            return new Glyph(s, v.getGlyphPosition(v.getNumGlyphs()).getX() / 1000, b.getMinX(), b.getMaxX(), -b.getMinY(),
                b.getMaxY());
        });
    }

    /** The middle of a minus sign, where fractions' bars and delimiters are centered; the height of an x. */
    private static double axis() {
        final Glyph m = glyph(0x2212);
        return (m.top - m.bottom) / 2;
    }

    private static double xHeight() {
        return glyph('x').top;
    }

    /** The thickness of bars, in ems. */
    private static final double RULE = 0.052;

    /** The character that shows a letter in the letters asked for (Unicode has an alphabet for each). */
    static int letter(int c, Letters v) {
        if (v == Letters.ROMAN) {
            return c;
        }
        final boolean up = c >= 'A' && c <= 'Z', low = c >= 'a' && c <= 'z';
        if (up || low) {
            final int i = up ? c - 'A' : 26 + c - 'a';
            final int base = switch (v) {
                case MATH, ITALIC -> 0x1D434;
                case BOLD -> 0x1D400;
                case BOLDITALIC -> 0x1D468;
                case SCRIPT -> 0x1D49C;
                case FRAKTUR -> 0x1D504;
                case DOUBLE -> 0x1D538;
                case SANS -> 0x1D5A0;
                case MONO -> 0x1D670;
                default -> 0;
            };
            // letters Unicode had before its alphabets
            final int old = switch (v) {
                case MATH, ITALIC -> c == 'h' ? 0x210E : 0;
                case SCRIPT -> switch (c) {
                    case 'B' -> 0x212C;
                    case 'E' -> 0x2130;
                    case 'F' -> 0x2131;
                    case 'H' -> 0x210B;
                    case 'I' -> 0x2110;
                    case 'L' -> 0x2112;
                    case 'M' -> 0x2133;
                    case 'R' -> 0x211B;
                    case 'e' -> 0x212F;
                    case 'g' -> 0x210A;
                    case 'o' -> 0x2134;
                    default -> 0;
                };
                case FRAKTUR -> switch (c) {
                    case 'C' -> 0x212D;
                    case 'H' -> 0x210C;
                    case 'I' -> 0x2111;
                    case 'R' -> 0x211C;
                    case 'Z' -> 0x2128;
                    default -> 0;
                };
                case DOUBLE -> switch (c) {
                    case 'C' -> 0x2102;
                    case 'H' -> 0x210D;
                    case 'N' -> 0x2115;
                    case 'P' -> 0x2119;
                    case 'Q' -> 0x211A;
                    case 'R' -> 0x211D;
                    case 'Z' -> 0x2124;
                    default -> 0;
                };
                default -> 0;
            };
            return old != 0 ? old : base == 0 ? c : base + i;
        }
        if (c >= '0' && c <= '9') {
            return switch (v) {
                case BOLD, BOLDITALIC -> 0x1D7CE + c - '0';
                case DOUBLE -> 0x1D7D8 + c - '0';
                case SANS -> 0x1D7E2 + c - '0';
                case MONO -> 0x1D7F6 + c - '0';
                default -> c;
            };
        }
        // Greek: small letters slanted, capitals upright, as LaTeX sets them
        final int variant = "∂ϵϑϰϕϱϖ".indexOf(c);
        if (c >= 0x3B1 && c <= 0x3C9 || variant >= 0) {
            final int at = variant >= 0 ? 25 + variant : c - 0x3B1;
            return switch (v) {
                case MATH, ITALIC -> 0x1D6FC + at;
                case BOLD -> 0x1D6C2 + at;
                case BOLDITALIC -> 0x1D736 + at;
                default -> c;
            };
        }
        if (c >= 0x391 && c <= 0x3A9) {
            return switch (v) {
                case ITALIC -> 0x1D6E2 + c - 0x391;
                case BOLD, BOLDITALIC -> 0x1D6A8 + c - 0x391;
                default -> c;
            };
        }
        return c;
    }

    // ------------------------------------------------------------------
    // Boxes: what is drawn
    // ------------------------------------------------------------------

    /** A box: its width, its height above the baseline, its depth below, how much its ink leans over its right. */
    private static class Box {
        double w, h, d, lean;

        void paint(Graphics2D g, double x, double y) {
        }

        Box size(double width, double height, double depth) {
            w = width;
            h = height;
            d = depth;
            return this;
        }
    }

    private static final class GlyphBox extends Box {
        private final Shape s;
        private final double sx, sy, up;

        GlyphBox(Glyph g, double sx, double sy, double up) {
            this.s = g.outline;
            this.sx = sx;
            this.sy = sy;
            this.up = up;
            w = g.advance * sx;
            h = g.top * sy + up;
            d = g.bottom * sy - up;
            lean = Math.max(0, (g.right - g.advance) * sx);
        }

        @Override
        void paint(Graphics2D g, double x, double y) {
            final AffineTransform t = AffineTransform.getTranslateInstance(x, y - up);
            t.scale(sx, sy);
            g.fill(t.createTransformedShape(s));
        }
    }

    /** A shape in pixels, its origin on the baseline. */
    private static final class ShapeBox extends Box {
        private final Shape s;

        ShapeBox(Shape s, double w, double h, double d) {
            this.s = s;
            size(w, h, d);
        }

        @Override
        void paint(Graphics2D g, double x, double y) {
            g.fill(AffineTransform.getTranslateInstance(x, y).createTransformedShape(s));
        }
    }

    /** Boxes at their places. */
    private static final class Group extends Box {
        private final List<Box> kids = new ArrayList<>();
        private final List<double[]> at = new ArrayList<>();

        /** Puts a box at x, raised by up, and grows to hold it. */
        Group put(Box b, double x, double up) {
            kids.add(b);
            at.add(new double[] {x, up});
            w = Math.max(w, x + b.w);
            if (kids.size() == 1) {
                h = b.h + up;
                d = b.d - up;
            } else {
                h = Math.max(h, b.h + up);
                d = Math.max(d, b.d - up);
            }
            return this;
        }

        @Override
        void paint(Graphics2D g, double x, double y) {
            for (int i = 0; i < kids.size(); i++) {
                kids.get(i).paint(g, x + at.get(i)[0], y - at.get(i)[1]);
            }
        }
    }

    private static final class Inked extends Box {
        private final Box b;
        private final Color c;

        Inked(Box b, Color c) {
            this.b = b;
            this.c = c;
            size(b.w, b.h, b.d);
            lean = b.lean;
        }

        @Override
        void paint(Graphics2D g, double x, double y) {
            final Color was = g.getColor();
            g.setColor(c);
            b.paint(g, x, y);
            g.setColor(was);
        }
    }

    private static Box bar(double w, double thick, double up) {
        return new ShapeBox(new Rectangle2D.Double(0, -up - thick / 2, w, thick), w, up + thick / 2, thick / 2 - up);
    }

    private static Shape stroke(Shape s, double w) {
        return new BasicStroke((float) w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(s);
    }

    // ------------------------------------------------------------------
    // Styles
    // ------------------------------------------------------------------

    /** The size in use: the em of the formula, the style (0 displayed, 1 in the text, 2 an exponent, 3 an exponent's). */
    private record Ctx(double base, int level) {
        double em() {
            return base * (level < 2 ? 1 : level == 2 ? 0.71 : 0.55);
        }

        Ctx script() {
            return new Ctx(base, level < 2 ? 2 : 3);
        }

        Ctx part() {
            return new Ctx(base, Math.min(3, level + 1));
        }

        Ctx at(int l) {
            return l == level ? this : new Ctx(base, l);
        }
    }

    // ------------------------------------------------------------------
    // Nodes: what was read
    // ------------------------------------------------------------------

    private abstract static class Node {
        TexWords.Kind kind = TexWords.Kind.ORD;

        abstract Box box(Ctx c);

        /** True when exponents go above and below: sums and limits in a displayed formula. */
        boolean limits(Ctx c) {
            return false;
        }

        /** A single character, whose exponents hang by its own shape. */
        boolean letter() {
            return false;
        }
    }

    private static final class Sign extends Node {
        private final int cp;

        Sign(int cp, TexWords.Kind kind) {
            this.cp = cp;
            this.kind = kind;
        }

        @Override
        Box box(Ctx c) {
            final double em = c.em();
            return new GlyphBox(glyph(cp), em, em, 0);
        }

        @Override
        boolean letter() {
            return true;
        }
    }

    /** Primes, set as an exponent: the font's own stand high already, so they are brought down to its line first. */
    private static final class Primes extends Node {
        private int n = 1;

        @Override
        Box box(Ctx c) {
            final double em = c.em();
            final Glyph g = glyph(0x2032);
            final Group out = new Group();
            for (int i = 0; i < n; i++) {
                out.put(new GlyphBox(g, em, em, g.bottom * em), i * 0.24 * em - g.left * em, 0);
            }
            return out;
        }
    }

    /** A sum, an integral...: larger when the formula is displayed. */
    private static final class BigSign extends Node {
        private final int cp;
        private final boolean integral;
        Boolean forced;

        BigSign(int cp) {
            this.cp = cp;
            this.kind = TexWords.Kind.OP;
            this.integral = cp >= 0x222B && cp <= 0x2233;
        }

        @Override
        boolean limits(Ctx c) {
            return forced != null ? forced : !integral && c.level == 0;
        }

        @Override
        Box box(Ctx c) {
            final double em = c.em();
            final Glyph g = glyph(cp);
            final double tall = (integral ? c.level == 0 ? 2.2 : 1.35 : c.level == 0 ? 1.45 : 1.05) * em;
            final double s = tall / Math.max(0.1, g.top + g.bottom);
            final double middle = (g.top - g.bottom) / 2 * s;
            final double sx = integral ? Math.min(s, em * (0.85 + 0.15 * s / em)) : s;
            final GlyphBox b = new GlyphBox(g, sx, s, axis() * em - middle);
            if (integral) {
                b.lean = 0.12 * em;
            }
            return b;
        }
    }

    /** A function's name, upright: sin, log, lim, or \operatorname's. */
    private static final class Name extends Node {
        private final Node text;
        private final boolean under;
        Boolean forced;

        Name(Node text, boolean under) {
            this.text = text;
            this.under = under;
            this.kind = TexWords.Kind.OP;
        }

        @Override
        boolean limits(Ctx c) {
            return forced != null ? forced : under && c.level == 0;
        }

        @Override
        Box box(Ctx c) {
            return text.box(c);
        }
    }

    private static final class Space extends Node {
        private final double ems;

        Space(double ems) {
            this.ems = ems;
        }

        @Override
        Box box(Ctx c) {
            return new Box().size(ems * c.em(), 0, 0);
        }
    }

    /** \displaystyle and its like: the style of what follows in the row. */
    private static final class Switch extends Node {
        private final int level;

        Switch(int level) {
            this.level = level;
        }

        @Override
        Box box(Ctx c) {
            return new Box();
        }
    }

    /** What could not be read, in red. */
    private static final class Wrong extends Node {
        private final String what;

        Wrong(String what) {
            this.what = what;
        }

        @Override
        Box box(Ctx c) {
            return new Inked(word(what, Letters.MONO, c.em() * 0.9), new Color(0xE0, 0x4F, 0x4F));
        }
    }

    private static Box word(String s, Letters v, double em) {
        final Group g = new Group();
        double x = 0;
        for (int i = 0; i < s.length(); ) {
            final int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                x += 0.28 * em;
                continue;
            }
            final GlyphBox b = new GlyphBox(glyph(TexMath.letter(cp, v)), em, em, 0);
            g.put(b, x, 0);
            x += b.w;
        }
        g.w = Math.max(g.w, x);
        return g;
    }

    /** Words in a formula: \text, \mathrm, a function's name. */
    private static final class Words extends Node {
        private final String text;
        private final Letters letters;

        Words(String text, Letters letters) {
            this.text = text;
            this.letters = letters;
        }

        @Override
        Box box(Ctx c) {
            return word(text, letters, c.em());
        }
    }

    /** The space TeX puts between two atoms, in eighteenths of an em; negative: none in exponents. */
    private static final int[][] SPACES = {
        {0, 3, -4, -5, 0, 0, 0, -3},
        {3, 3, 0, -5, 0, 0, 0, -3},
        {-4, -4, 0, 0, -4, 0, 0, -4},
        {-5, -5, 0, 0, -5, 0, 0, -5},
        {0, 0, 0, 0, 0, 0, 0, 0},
        {0, 3, -4, -5, 0, 0, 0, -3},
        {-3, -3, 0, -3, -3, -3, -3, -3},
        {-3, 3, -4, -5, -3, 0, -3, -3},
    };

    private static final class Row extends Node {
        final List<Node> nodes = new ArrayList<>();

        @Override
        Box box(Ctx c0) {
            final int n = nodes.size();
            if (n == 1 && !(nodes.get(0) instanceof Space)) {
                return nodes.get(0).box(c0);
            }
            // a sign between two things is an operator; alone, or first, it is a plain sign: -1
            final TexWords.Kind[] k = new TexWords.Kind[n];
            TexWords.Kind before = null;
            int last = -1;
            for (int i = 0; i < n; i++) {
                final Node node = nodes.get(i);
                if (node instanceof Space || node instanceof Switch) {
                    continue;
                }
                k[i] = node.kind;
                if (k[i] == TexWords.Kind.BIN && (before == null || before == TexWords.Kind.BIN || before == TexWords.Kind.OP
                    || before == TexWords.Kind.REL || before == TexWords.Kind.OPEN || before == TexWords.Kind.PUNCT)) {
                    k[i] = TexWords.Kind.ORD;
                } else if (before == TexWords.Kind.BIN && (k[i] == TexWords.Kind.REL || k[i] == TexWords.Kind.CLOSE
                    || k[i] == TexWords.Kind.PUNCT)) {
                    k[last] = TexWords.Kind.ORD;
                }
                before = k[i];
                last = i;
            }
            if (before == TexWords.Kind.BIN) {
                k[last] = TexWords.Kind.ORD;
            }
            final Group g = new Group();
            Ctx c = c0;
            double x = 0;
            TexWords.Kind left = null;
            Box prev = null;
            for (int i = 0; i < n; i++) {
                final Node node = nodes.get(i);
                if (node instanceof Switch s) {
                    c = c.at(s.level);
                    continue;
                }
                if (node instanceof Space s) {
                    x += s.ems * c.em();
                    continue;
                }
                final Box b = node.box(c);
                if (left != null) {
                    final int mu = SPACES[left.ordinal()][k[i].ordinal()];
                    x += (mu >= 0 ? mu : c.level < 2 ? -mu : 0) / 18.0 * c.em();
                    if (prev != null && prev.lean > 0 && k[i] != TexWords.Kind.ORD) {
                        x += prev.lean;
                    }
                }
                g.put(b, x, 0);
                x += b.w;
                left = k[i];
                prev = b;
            }
            g.w = Math.max(g.w, x);
            g.lean = prev == null ? 0 : prev.lean;
            return g;
        }

        @Override
        boolean letter() {
            return nodes.size() == 1 && nodes.get(0).letter();
        }
    }

    private static final class Scripts extends Node {
        private final Node base;
        Node up, down;

        Scripts(Node base) {
            this.base = base;
            this.kind = base.kind;
        }

        @Override
        Box box(Ctx c) {
            final double em = c.em(), x = xHeight() * em, rule = RULE * em;
            final Box b = base.box(c);
            final Box s = up == null ? null : up.box(c.script()), t = down == null ? null : down.box(c.script());
            final Group g = new Group();
            if (base.limits(c)) {
                final double w = Math.max(b.w, Math.max(s == null ? 0 : s.w, t == null ? 0 : t.w));
                g.put(b, (w - b.w) / 2, 0);
                if (s != null) {
                    g.put(s, (w - s.w) / 2 + b.lean / 2, b.h + Math.max(0.12 * em, 0.22 * em - s.d) + s.d);
                }
                if (t != null) {
                    g.put(t, (w - t.w) / 2 - b.lean / 2, -(b.d + Math.max(0.16 * em, 0.6 * em - t.h) + t.h));
                }
                g.h += 0.06 * em;
                g.d += 0.06 * em;
                g.w = w;
                return g;
            }
            final double se = c.script().em();
            double u = base.letter() ? 0 : b.h - 0.386 * se, v = base.letter() ? 0 : b.d + 0.05 * se;
            g.put(b, 0, 0);
            double w = b.w;
            if (s != null) {
                u = Math.max(Math.max(u, (c.level == 0 ? 0.413 : 0.363) * em), s.d + x / 4);
            }
            if (t != null) {
                v = Math.max(v, s == null ? Math.max(0.15 * em, t.h - 0.8 * x) : 0.247 * em);
            }
            if (s != null && t != null) {
                final double gap = u - s.d - (t.h - v);
                if (gap < 4 * rule) {
                    v += 4 * rule - gap;
                    final double psi = 0.8 * x - (u - s.d);
                    if (psi > 0) {
                        u += psi;
                        v -= psi;
                    }
                }
            }
            if (s != null) {
                g.put(s, b.w + b.lean, u);
                w = Math.max(w, b.w + b.lean + s.w);
            }
            if (t != null) {
                final double back = base instanceof BigSign big && big.integral ? 0.22 * em : 0;
                g.put(t, b.w - back, -v);
                w = Math.max(w, b.w - back + t.w);
            }
            g.w = w + 0.05 * em;
            return g;
        }
    }

    private static final class Fraction extends Node {
        private final Node num, den;
        private final boolean line;
        private final int style;
        private final String open, close;

        Fraction(Node num, Node den, boolean line, int style, String open, String close) {
            this.num = num;
            this.den = den;
            this.line = line;
            this.style = style;
            this.open = open;
            this.close = close;
            this.kind = TexWords.Kind.INNER;
        }

        @Override
        Box box(Ctx c0) {
            final Ctx c = style < 0 ? c0 : c0.at(style);
            final double em = c.em(), a = axis() * em, rule = RULE * em;
            final Box n = num.box(c.part()), m = den.box(c.part());
            double u = (c.level == 0 ? 0.677 : line ? 0.394 : 0.444) * em, v = (c.level == 0 ? 0.686 : 0.345) * em;
            if (line) {
                final double clear = c.level == 0 ? 3 * rule : 1.2 * rule;
                u = Math.max(u, a + rule / 2 + clear + n.d);
                v = Math.max(v, clear + rule / 2 - a + m.h);
            } else {
                final double clear = (c.level == 0 ? 7 : 3) * rule, gap = u - n.d - (m.h - v);
                if (gap < clear) {
                    u += (clear - gap) / 2;
                    v += (clear - gap) / 2;
                }
            }
            final double side = 0.12 * em, w = Math.max(n.w, m.w) + (line ? 0.1 * em : 0);
            final Group g = new Group();
            if (line) {
                g.put(bar(w, rule, a), side, 0);
            }
            g.put(n, side + (w - n.w) / 2, u);
            g.put(m, side + (w - m.w) / 2, -v);
            g.w = w + 2 * side;
            if (open == null) {
                return g;
            }
            final Box all = fence(open, close, g, c);
            return all;
        }
    }

    private static final class Root extends Node {
        private final Node body, index;

        Root(Node body, Node index) {
            this.body = body;
            this.index = index;
        }

        @Override
        Box box(Ctx c) {
            final double em = c.em(), rule = RULE * em;
            final Box b = body.box(c);
            final double clear = rule + (c.level == 0 ? xHeight() * em / 4 : rule / 2);
            final double top = Math.max(b.h, 0.5 * em) + clear, bottom = Math.max(b.d, 0.05 * em);
            final double tall = top + bottom, sw = (0.55 + 0.06 * Math.min(4, tall / em)) * em;
            // the sign: a tick, the stroke down, the long stroke up to the bar
            final Path2D p = new Path2D.Double();
            final double knee = -top + 0.58 * tall;
            p.moveTo(0.06 * em, knee + 0.05 * em);
            p.lineTo(0.16 * em, knee);
            p.lineTo(0.30 * em, bottom - 0.10 * em);
            p.lineTo(sw - rule / 2, -top);
            final Path2D heavy = new Path2D.Double();
            heavy.moveTo(0.17 * em, knee + 0.02 * em);
            heavy.lineTo(0.31 * em, bottom - 0.12 * em);
            final java.awt.geom.Area sign = new java.awt.geom.Area(new BasicStroke((float) rule, BasicStroke.CAP_BUTT,
                BasicStroke.JOIN_MITER, 12).createStrokedShape(p));
            sign.add(new java.awt.geom.Area(stroke(heavy, rule * 1.9)));
            sign.add(new java.awt.geom.Area(new Rectangle2D.Double(sw - rule, -top - rule / 2, b.w + 0.1 * em + rule, rule)));
            final Group g = new Group();
            double x = 0;
            if (index != null) {
                final Box i = index.box(new Ctx(c.base, 3));
                x = Math.max(0, i.w - 0.26 * em);
                g.put(i, Math.max(0, 0.26 * em - i.w), -knee + 0.10 * em + i.d);
            }
            g.put(new ShapeBox(sign, sw, top + rule / 2, bottom), x, 0);
            g.put(b, x + sw, 0);
            g.w = x + sw + b.w + 0.1 * em;
            g.h = Math.max(g.h, top + 1.5 * rule);
            return g;
        }
    }

    /** A delimiter as high as asked, centered on the axis. */
    private static Box delimiter(String d, double tall, Ctx c) {
        final double em = c.em(), a = axis() * em;
        if (d.isEmpty() || d.equals(".")) {
            return new Box().size(0.12 * em, 0, 0);
        }
        final int cp = d.codePointAt(0);
        final Glyph g = glyph(cp);
        final double own = (g.top + g.bottom) * em;
        if (tall <= own * 1.06) {
            return new GlyphBox(g, em, em, a - (g.top - g.bottom) / 2 * em);
        }
        final double half = tall / 2, w = RULE * 1.25 * em;
        final Path2D p = new Path2D.Double();
        switch (cp) {
            case '[', ']', 0x230A, 0x230B, 0x2308, 0x2309 -> {
                final boolean left = cp == '[' || cp == 0x230A || cp == 0x2308;
                final boolean over = cp == '[' || cp == ']' || cp == 0x2308 || cp == 0x2309,
                    under = cp == '[' || cp == ']' || cp == 0x230A || cp == 0x230B;
                final double in = left ? 0.40 * em : 0.06 * em, out = left ? 0.14 * em : 0.32 * em;
                p.moveTo(over ? in : out, -half - a);
                p.lineTo(out, -half - a);
                p.lineTo(out, half - a);
                p.lineTo(under ? in : out, half - a);
                return new ShapeBox(new BasicStroke((float) w, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
                    .createStrokedShape(p), 0.46 * em, half + a, half - a);
            }
            case '|', 0x2016 -> {
                p.append(new Rectangle2D.Double(0.10 * em, -half - a, w * 0.8, tall), false);
                if (cp == 0x2016) {
                    p.append(new Rectangle2D.Double(0.28 * em, -half - a, w * 0.8, tall), false);
                }
                return new ShapeBox(p, (cp == '|' ? 0.26 : 0.44) * em, half + a, half - a);
            }
            case '{', '}' -> {
                final double m = 0.28 * em, r = Math.min(0.24 * em, tall / 8), s = cp == '{' ? 1 : -1, x = 0.28 * em;
                p.moveTo(x + s * 0.20 * em, -half - a);
                p.curveTo(x, -half - a, x, -half - a + r * 0.3, x, -half - a + r * 1.6);
                p.lineTo(x, -a - r * 1.6);
                p.curveTo(x, -a - r * 0.4, x - s * 0.06 * em, -a, x - s * 0.20 * em, -a);
                p.curveTo(x - s * 0.06 * em, -a, x, -a + r * 0.4, x, -a + r * 1.6);
                p.lineTo(x, half - a - r * 1.6);
                p.curveTo(x, half - a - r * 0.3, x, half - a, x + s * 0.20 * em, half - a);
                return new ShapeBox(stroke(p, w), m + 0.28 * em, half + a, half - a);
            }
            case 0x27E8, 0x27E9 -> {
                final double x0 = cp == 0x27E8 ? 0.36 * em : 0.10 * em, x1 = cp == 0x27E8 ? 0.10 * em : 0.36 * em;
                p.moveTo(x0, -half - a);
                p.lineTo(x1, -a);
                p.lineTo(x0, half - a);
                return new ShapeBox(stroke(p, w * 0.9), 0.46 * em, half + a, half - a);
            }
            case 0x2191, 0x2193, 0x2195, 0x21D1, 0x21D3 -> {
                final double x = 0.28 * em, h = 0.16 * em;
                p.moveTo(x, -half - a);
                p.lineTo(x, half - a);
                if (cp != 0x2193 && cp != 0x21D3) {
                    p.moveTo(x - h, -half - a + h);
                    p.lineTo(x, -half - a);
                    p.lineTo(x + h, -half - a + h);
                }
                if (cp != 0x2191 && cp != 0x21D1) {
                    p.moveTo(x - h, half - a - h);
                    p.lineTo(x, half - a);
                    p.lineTo(x + h, half - a - h);
                }
                return new ShapeBox(stroke(p, w * 0.8), 0.56 * em, half + a, half - a);
            }
            default -> {
                // parentheses: the glyph drawn out, a little wider as it grows
                final double sy = tall / Math.max(0.1, g.top + g.bottom), sx = em * Math.min(1.7, 0.78 + 0.22 * sy / em);
                return new GlyphBox(g, sx, sy, a - (g.top - g.bottom) / 2 * sy);
            }
        }
    }

    /** Something between two delimiters that fit it. */
    private static Box fence(String open, String close, Box in, Ctx c) {
        final double em = c.em(), a = axis() * em, far = Math.max(in.h - a, in.d + a);
        final double tall = Math.max(2 * far * 0.92, 2 * far - 0.45 * em);
        final Group g = new Group();
        final Box l = delimiter(open, tall, c), r = delimiter(close, tall, c);
        g.put(l, 0, 0);
        g.put(in, l.w, 0);
        g.put(r, l.w + in.w, 0);
        g.w = l.w + in.w + r.w;
        return g;
    }

    /** \left ... \middle ... \right. */
    private static final class Fence extends Node {
        private final String open, close;
        private final List<Row> parts;
        private final List<String> between;

        Fence(String open, List<Row> parts, List<String> between, String close) {
            this.open = open;
            this.parts = parts;
            this.between = between;
            this.close = close;
            this.kind = TexWords.Kind.INNER;
        }

        @Override
        Box box(Ctx c) {
            final List<Box> bs = new ArrayList<>();
            double far = 0;
            final double em = c.em(), a = axis() * em;
            for (Row r : parts) {
                final Box b = r.box(c);
                bs.add(b);
                far = Math.max(far, Math.max(b.h - a, b.d + a));
            }
            final double tall = Math.max(2 * far * 0.92, 2 * far - 0.45 * em);
            final Group g = new Group();
            double x = 0;
            final Box l = delimiter(open, tall, c);
            g.put(l, 0, 0);
            x += l.w;
            for (int i = 0; i < bs.size(); i++) {
                g.put(bs.get(i), x, 0);
                x += bs.get(i).w;
                final Box m = delimiter(i < between.size() ? between.get(i) : close, tall, c);
                g.put(m, x, 0);
                x += m.w;
            }
            g.w = x;
            return g;
        }
    }

    /** \big( and its like. */
    private static final class Sized extends Node {
        private final String d;
        private final double ems;

        Sized(String d, double ems, TexWords.Kind kind) {
            this.d = d;
            this.ems = ems;
            this.kind = kind;
        }

        @Override
        Box box(Ctx c) {
            return delimiter(d, ems * c.em(), c);
        }
    }

    /** A sign over (or under) something: hats, bars, arrows, braces. */
    private static final class Accent extends Node {
        private final String name;
        private final Node body;

        Accent(String name, Node body) {
            this.name = name;
            this.body = body;
            this.kind = name.endsWith("brace") ? TexWords.Kind.OP : TexWords.Kind.ORD;
        }

        @Override
        boolean limits(Ctx c) {
            return name.endsWith("brace");
        }

        @Override
        boolean letter() {
            return body.letter() && !name.startsWith("over") && !name.startsWith("wide");
        }

        @Override
        Box box(Ctx c) {
            final double em = c.em(), t = RULE * em;
            final Box b = body.box(c);
            final Group g = new Group();
            g.put(b, 0, 0);
            final boolean wide = name.startsWith("wide") || name.startsWith("over") || name.startsWith("under");
            final double slant = body.letter() && !wide ? 0.06 * em + b.lean / 2 : 0;
            final double mid = b.w / 2 + slant, y = -Math.max(b.h, xHeight() * em) - 0.10 * em;
            final double half = wide ? b.w / 2 : 0.19 * em;
            final Path2D p = new Path2D.Double();
            double top = -y + 0.2 * em;
            Shape s = null;
            switch (name) {
                case "hat", "widehat" -> {
                    final double lift = wide ? Math.min(0.28 * em, 0.12 * em + 0.05 * b.w) : 0.17 * em;
                    p.moveTo(mid - half, y);
                    p.lineTo(mid, y - lift);
                    p.lineTo(mid + half, y);
                    s = stroke(p, t * 0.95);
                    top = -y + lift + t;
                }
                case "check" -> {
                    p.moveTo(mid - half, y - 0.17 * em);
                    p.lineTo(mid, y);
                    p.lineTo(mid + half, y - 0.17 * em);
                    s = stroke(p, t * 0.95);
                }
                case "tilde", "widetilde" -> {
                    final double r = wide ? Math.max(0.2 * em, b.w / 2) : 0.21 * em, u = wide ? 0.11 * em : 0.08 * em;
                    p.moveTo(mid - r, y - 0.02 * em);
                    p.curveTo(mid - r * 0.6, y - 2.4 * u, mid - r * 0.2, y - 1.6 * u, mid, y - 0.9 * u);
                    p.curveTo(mid + r * 0.3, y - 0.1 * u, mid + r * 0.7, y, mid + r, y - 2 * u);
                    s = stroke(p, t * 1.05);
                }
                case "bar" -> s = new Rectangle2D.Double(mid - 0.21 * em, y - t, 0.42 * em, t);
                case "vec", "overrightarrow", "overleftarrow" -> {
                    final double r = wide ? b.w / 2 : 0.24 * em, h = 0.085 * em, d = name.equals("overleftarrow") ? -1 : 1;
                    final double ym = y - 0.07 * em;
                    p.append(new Line2D.Double(mid - r, ym, mid + r, ym), false);
                    p.moveTo(mid + d * (r - h * 1.3), ym - h);
                    p.quadTo(mid + d * (r - h * 0.5), ym - h * 0.25, mid + d * r, ym);
                    p.quadTo(mid + d * (r - h * 0.5), ym + h * 0.25, mid + d * (r - h * 1.3), ym + h);
                    s = stroke(p, t * 0.9);
                }
                case "dot", "ddot", "dddot" -> {
                    final int n = name.length() - 2;
                    final double r = 0.058 * em, step = 0.19 * em;
                    for (int i = 0; i < n; i++) {
                        final double x = mid + (i - (n - 1) / 2.0) * step;
                        p.append(new Ellipse2D.Double(x - r, y - 2 * r, 2 * r, 2 * r), false);
                    }
                    s = p;
                }
                case "acute", "grave" -> {
                    final double d = name.equals("acute") ? 1 : -1;
                    p.moveTo(mid - d * 0.06 * em, y);
                    p.lineTo(mid + d * 0.09 * em, y - 0.18 * em);
                    s = stroke(p, t * 1.1);
                }
                case "breve" -> {
                    p.moveTo(mid - 0.17 * em, y - 0.16 * em);
                    p.curveTo(mid - 0.12 * em, y + 0.03 * em, mid + 0.12 * em, y + 0.03 * em, mid + 0.17 * em, y - 0.16 * em);
                    s = stroke(p, t);
                }
                case "overline" -> {
                    s = new Rectangle2D.Double(0.03 * em, -b.h - 3.2 * t, Math.max(0.1 * em, b.w + b.lean - 0.04 * em), t);
                    top = b.h + 4.4 * t;
                }
                case "underline" -> {
                    s = new Rectangle2D.Double(0, b.d + 2.2 * t, b.w, t);
                    g.d = b.d + 4.2 * t;
                    top = b.h;
                }
                case "overbrace", "underbrace" -> {
                    final double sgn = name.equals("overbrace") ? -1 : 1, y0 = sgn < 0 ? -b.h - 0.10 * em : b.d + 0.10 * em;
                    final double q = 0.13 * em, w = Math.max(b.w, 0.9 * em), x0 = (b.w - w) / 2;
                    p.moveTo(x0, y0);
                    p.curveTo(x0 + q * 0.2, y0 + sgn * q, x0 + q, y0 + sgn * q, x0 + q * 1.6, y0 + sgn * q);
                    p.lineTo(x0 + w / 2 - q * 1.6, y0 + sgn * q);
                    p.curveTo(x0 + w / 2 - q * 0.4, y0 + sgn * q, x0 + w / 2, y0 + sgn * q * 1.4, x0 + w / 2, y0 + sgn * q * 2.1);
                    p.curveTo(x0 + w / 2, y0 + sgn * q * 1.4, x0 + w / 2 + q * 0.4, y0 + sgn * q, x0 + w / 2 + q * 1.6,
                        y0 + sgn * q);
                    p.lineTo(x0 + w - q * 1.6, y0 + sgn * q);
                    p.curveTo(x0 + w - q, y0 + sgn * q, x0 + w - q * 0.2, y0 + sgn * q, x0 + w, y0);
                    s = stroke(p, t * 1.1);
                    if (sgn < 0) {
                        top = b.h + 0.42 * em;
                    } else {
                        top = b.h;
                        g.d = b.d + 0.42 * em;
                    }
                }
                default -> {
                }
            }
            if (s != null) {
                final double depth = g.d;
                g.put(new ShapeBox(s, 0, 0, 0), 0, 0);
                g.h = Math.max(b.h, top);
                g.d = Math.max(b.d, depth);
                g.w = b.w;
            }
            g.lean = b.lean;
            return g;
        }
    }

    /** Something stacked on something: \overset, \\underset, \stackrel, the words over a long arrow. */
    private static final class Stack extends Node {
        private final Node body, over, under;
        private final int arrow;

        Stack(Node body, Node over, Node under, int arrow, TexWords.Kind kind) {
            this.body = body;
            this.over = over;
            this.under = under;
            this.arrow = arrow;
            this.kind = kind;
        }

        @Override
        Box box(Ctx c) {
            final double em = c.em();
            final Box o = over == null ? null : over.box(c.script()), u = under == null ? null : under.box(c.script());
            final double inner = Math.max(o == null ? 0 : o.w, u == null ? 0 : u.w);
            Box b;
            if (arrow != 0) {
                final double w = Math.max(1.3 * em, inner + 0.9 * em), a = axis() * em, h = 0.11 * em;
                final Path2D p = new Path2D.Double();
                final double tip = arrow > 0 ? w - 0.08 * em : 0.08 * em, s = arrow > 0 ? 1 : -1;
                p.append(new Line2D.Double(0.08 * em, -a, w - 0.08 * em, -a), false);
                p.moveTo(tip - s * h * 1.3, -a - h);
                p.quadTo(tip - s * h * 0.5, -a - h * 0.25, tip, -a);
                p.quadTo(tip - s * h * 0.5, -a + h * 0.25, tip - s * h * 1.3, -a + h);
                b = new ShapeBox(stroke(p, RULE * em), w, a + h, h - a);
            } else {
                b = body.box(c);
            }
            final double w = Math.max(b.w, inner);
            final Group g = new Group();
            g.put(b, (w - b.w) / 2, 0);
            if (o != null) {
                g.put(o, (w - o.w) / 2, b.h + 0.12 * em + o.d);
            }
            if (u != null) {
                g.put(u, (w - u.w) / 2, -(b.d + 0.14 * em + u.h));
            }
            g.w = w;
            return g;
        }
    }

    /** Rows and columns: matrices, cases, alignments, the array environment. */
    private static final class Table extends Node {
        private final List<List<Row>> rows;
        /** One letter a column (l, c, r), the last one repeated; and after which columns a line stands. */
        private final String align;
        private final Set<Integer> lines;
        private final Set<Integer> rules;
        private final boolean pairs, display, tight;
        private boolean spaced;

        Table(List<List<Row>> rows, String align, Set<Integer> lines, Set<Integer> rules, boolean pairs, boolean display,
              boolean tight) {
            this.rows = rows;
            this.align = align;
            this.lines = lines;
            this.rules = rules;
            this.pairs = pairs;
            this.display = display;
            this.tight = tight;
            this.kind = TexWords.Kind.ORD;
        }

        @Override
        Box box(Ctx c0) {
            final Ctx c = display ? c0.at(0) : tight ? c0.script() : c0.level == 0 ? c0.at(1) : c0;
            final double em = c.em();
            int cols = 0;
            for (List<Row> r : rows) {
                cols = Math.max(cols, r.size());
            }
            final double[] w = new double[cols];
            final double[] top = new double[rows.size()], bottom = new double[rows.size()];
            final Box[][] b = new Box[rows.size()][cols];
            for (int i = 0; i < rows.size(); i++) {
                top[i] = (tight ? 0.62 : 0.84) * em;
                bottom[i] = (tight ? 0.22 : 0.36) * em;
                for (int j = 0; j < rows.get(i).size(); j++) {
                    final Row cell = rows.get(i).get(j);
                    if (pairs && j % 2 == 1 && !spaced) {
                        // the sign after an alignment mark is spaced as if something stood before it
                        cell.nodes.add(0, new Row());
                    }
                    b[i][j] = cell.box(c);
                    w[j] = Math.max(w[j], b[i][j].w);
                    top[i] = Math.max(top[i], b[i][j].h + (display ? 0.12 : 0.06) * em);
                    bottom[i] = Math.max(bottom[i], b[i][j].d + (display ? 0.12 : 0.06) * em);
                }
            }
            spaced = true;
            final double jot = display ? 0.28 * em : 0;
            double total = 0;
            for (int i = 0; i < rows.size(); i++) {
                total += top[i] + bottom[i] + (i > 0 ? jot : 0);
            }
            final double[] x = new double[cols + 1];
            for (int j = 0; j < cols; j++) {
                final double gap = j == cols - 1 ? 0 : pairs ? j % 2 == 0 ? 0 : 1.6 * em : (tight ? 0.5 : 1.0) * em;
                x[j + 1] = x[j] + w[j] + gap;
            }
            final double a = axis() * em;
            final Group g = new Group();
            double y = total / 2 + a;
            final double full = x[cols];
            for (int i = 0; i < rows.size(); i++) {
                if (rules.contains(i)) {
                    g.put(bar(full, RULE * em * 0.8, 0), 0, y);
                }
                y -= top[i];
                for (int j = 0; j < cols; j++) {
                    if (b[i][j] != null) {
                        final char al = pairs ? j % 2 == 0 ? 'r' : 'l' : align.isEmpty() ? 'c'
                            : align.charAt(Math.min(j, align.length() - 1));
                        final double free = w[j] - b[i][j].w;
                        g.put(b[i][j], x[j] + (al == 'l' ? 0 : al == 'r' ? free : free / 2), y);
                    }
                }
                y -= bottom[i] + jot;
            }
            if (rules.contains(rows.size())) {
                g.put(bar(full, RULE * em * 0.8, 0), 0, y + jot);
            }
            for (int j : lines) {
                if (j >= 0 && j <= cols) {
                    final double at = j == 0 ? -0.2 * em : j == cols ? full + 0.2 * em : x[j] - 0.5 * em;
                    g.put(new ShapeBox(new Rectangle2D.Double(0, -total / 2 - a, RULE * em * 0.8, total), 0, 0, 0), at, 0);
                }
            }
            g.w = full;
            g.h = total / 2 + a;
            g.d = total / 2 - a;
            return g;
        }
    }

    /** Something between delimiters chosen by the environment: a matrix, cases. */
    private static final class Held extends Node {
        private final Node body;
        private final String open, close;

        Held(Node body, String open, String close) {
            this.body = body;
            this.open = open;
            this.close = close;
            this.kind = TexWords.Kind.INNER;
        }

        @Override
        Box box(Ctx c) {
            return fence(open, close, body.box(c), c);
        }
    }

    /** A mark over something: Feynman's slash, \not, \cancel, \boxed; or its room alone. */
    private static final class Marked extends Node {
        private final Node body;
        private final String how;

        Marked(Node body, String how) {
            this.body = body;
            this.how = how;
            this.kind = body.kind;
        }

        @Override
        Box box(Ctx c) {
            final double em = c.em(), t = RULE * em;
            final Box b = body.box(c);
            final Group g = new Group();
            switch (how) {
                case "phantom" -> {
                    return new Box().size(b.w, b.h, b.d);
                }
                case "hphantom" -> {
                    return new Box().size(b.w, 0, 0);
                }
                case "vphantom" -> {
                    return new Box().size(0, b.h, b.d);
                }
                case "boxed" -> {
                    final double m = 0.32 * em;
                    final Path2D p = new Path2D.Double();
                    p.append(new Rectangle2D.Double(t / 2, -b.h - m, b.w + 2 * m, b.h + b.d + 2 * m), false);
                    g.put(b, m, 0);
                    g.put(new ShapeBox(new BasicStroke((float) t).createStrokedShape(p), b.w + 2 * m, b.h + m + t, b.d + m + t),
                        0, 0);
                    return g;
                }
                default -> {
                    final double over = how.equals("cancel") ? 0 : 0.10 * em, mid = b.w / 2 + b.lean / 2,
                        half = how.equals("cancel") ? b.w / 2 : Math.min(0.26 * em, b.w / 2 + 0.05 * em);
                    final double up = how.equals("not") ? Math.min(b.h, axis() * em + 0.42 * em) : b.h,
                        down = how.equals("not") ? Math.max(-axis() * em + 0.42 * em, b.d) : b.d;
                    g.put(b, 0, 0);
                    final Shape s = stroke(new Line2D.Double(mid - half, down + over, mid + half, -up - over), t * 0.95);
                    final double h = Math.max(b.h, up + over), d = Math.max(b.d, down + over);
                    g.put(new ShapeBox(s, 0, 0, 0), 0, 0);
                    g.size(b.w, h, d);
                    g.lean = b.lean;
                    return g;
                }
            }
        }
    }

    private static final class Colored extends Node {
        private final Node body;
        private final Color color;

        Colored(Node body, Color color) {
            this.body = body;
            this.color = color;
            this.kind = body.kind;
        }

        @Override
        Box box(Ctx c) {
            return color == null ? body.box(c) : new Inked(body.box(c), color);
        }
    }

    // ------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------

    /** Commands that stand for others: physics' shorthands, plain TeX's. "#1" an argument. */
    private static final Map<String, Macro> SHORT = new HashMap<>();

    static {
        final String[][] s = {
            {"dv", "2", "\\frac{\\mathrm{d}#1}{\\mathrm{d}#2}"}, {"pdv", "2", "\\frac{\\partial #1}{\\partial #2}"},
            {"dd", "1", "\\,\\mathrm{d}#1"}, {"bra", "1", "\\left\\langle #1\\right|"}, {"ket", "1", "\\left|#1\\right\\rangle "},
            {"abs", "1", "\\left|#1\\right|"}, {"norm", "1", "\\left\\Vert #1\\right\\Vert "},
            {"ev", "1", "\\left\\langle #1\\right\\rangle "}, {"vb", "1", "\\mathbf{#1}"}, {"va", "1", "\\vec{#1}"},
            {"pmod", "1", "\\quad(\\mathrm{mod}\\ #1)"}, {"bmod", "0", "\\;\\mathrm{mod}\\;"}, {"mod", "0", "\\;\\mathrm{mod}\\;"},
            {"tfrac", "2", "{\\textstyle\\frac{#1}{#2}}"}, {"nicefrac", "2", "{}^{#1}\\!/{}_{#2}"},
            {"sfrac", "2", "{}^{#1}\\!/{}_{#2}"}, {"cfrac", "2", "\\dfrac{#1}{#2}"}, {"MeV", "0", "\\mathrm{MeV}"},
            {"GeV", "0", "\\mathrm{GeV}"}, {"TeV", "0", "\\mathrm{TeV}"}, {"keV", "0", "\\mathrm{keV}"}, {"eV", "0", "\\mathrm{eV}"},
            {"ce", "1", "\\mathrm{#1}"}, {"mathring", "1", "\\overset{\\circ}{#1}"},
        };
        for (String[] m : s) {
            SHORT.put(m[0], new Macro(Integer.parseInt(m[1]), null, m[2]));
        }
    }

    private static final Map<String, Double> SPACE = Map.ofEntries(Map.entry(",", 3 / 18.0), Map.entry("thinspace", 3 / 18.0),
        Map.entry(":", 4 / 18.0), Map.entry(">", 4 / 18.0), Map.entry("medspace", 4 / 18.0), Map.entry(";", 5 / 18.0),
        Map.entry("thickspace", 5 / 18.0), Map.entry("!", -3 / 18.0), Map.entry("negthinspace", -3 / 18.0), Map.entry(" ", 0.28),
        Map.entry("quad", 1.0), Map.entry("qquad", 2.0), Map.entry("enspace", 0.5), Map.entry("enskip", 0.5),
        Map.entry("~", 0.28), Map.entry("\n", 0.28), Map.entry("/", 0.0));

    private static final Map<String, Letters> LETTERS = Map.ofEntries(Map.entry("mathrm", Letters.ROMAN),
        Map.entry("rm", Letters.ROMAN), Map.entry("mathbf", Letters.BOLD), Map.entry("bf", Letters.BOLD),
        Map.entry("mathit", Letters.ITALIC), Map.entry("it", Letters.ITALIC), Map.entry("mathsf", Letters.SANS),
        Map.entry("sf", Letters.SANS), Map.entry("mathtt", Letters.MONO), Map.entry("tt", Letters.MONO),
        Map.entry("mathcal", Letters.SCRIPT), Map.entry("cal", Letters.SCRIPT), Map.entry("mathscr", Letters.SCRIPT),
        Map.entry("mathbb", Letters.DOUBLE), Map.entry("mathds", Letters.DOUBLE), Map.entry("mathbbm", Letters.DOUBLE),
        Map.entry("mathfrak", Letters.FRAKTUR), Map.entry("frak", Letters.FRAKTUR), Map.entry("boldsymbol", Letters.BOLDITALIC),
        Map.entry("bm", Letters.BOLDITALIC), Map.entry("pmb", Letters.BOLDITALIC), Map.entry("mathnormal", Letters.MATH),
        Map.entry("symbf", Letters.BOLD), Map.entry("symup", Letters.ROMAN));

    private static final Set<String> TEXT = Set.of("text", "mbox", "hbox", "textrm", "textnormal", "textup", "textbf", "textit",
        "texttt", "textsf", "textsc", "emph", "intertext", "fbox");

    private static final Set<String> ACCENTS = Set.of("hat", "widehat", "check", "tilde", "widetilde", "bar", "vec",
        "overrightarrow", "overleftarrow", "dot", "ddot", "dddot", "acute", "grave", "breve", "overline", "underline",
        "overbrace", "underbrace");

    private static final Set<String> UNDER = Set.of("lim", "max", "min", "sup", "inf", "det", "gcd", "Pr", "limsup", "liminf");

    private static final Map<String, Double> BIG = Map.of("big", 1.2, "Big", 1.8, "bigg", 2.4, "Bigg", 3.0);

    private static final class Parser {
        private final String s;
        private final Map<String, Macro> macros;
        private final int depth;
        private final Problems problems;
        /** True when positions of this text are positions of the formula's source. */
        private final boolean source;
        private int i;
        private Letters letters = Letters.MATH;

        Parser(String s, Map<String, Macro> macros, int depth, Problems problems, boolean source) {
            this.s = s;
            this.macros = macros;
            this.depth = depth;
            this.problems = problems;
            this.source = source;
        }

        private void wrong(String what, int at) {
            problems.say(what, source ? at : 0);
        }

        /** The whole text: lines of an alignment typed without its environment are put one under the other. */
        Row all() {
            final List<List<Row>> rows = cells(null);
            if (i < s.length()) {
                // a brace or an \end too many
                wrong(s.startsWith("\\end", i) ? "an \\end without its \\begin" : s.startsWith("\\right", i)
                    ? "a \\right without its \\left" : "a } too many", i);
                final int at = i;
                i++;
                final Parser rest = new Parser(s.substring(i), macros, depth, problems, false);
                rest.letters = letters;
                final Row r = at + 1 < s.length() ? rest.all() : new Row();
                if (rows.size() == 1 && rows.get(0).size() == 1) {
                    rows.get(0).get(0).nodes.addAll(r.nodes);
                }
            }
            if (rows.size() == 1 && rows.get(0).size() == 1) {
                return rows.get(0).get(0);
            }
            final Row out = new Row();
            int cols = 0;
            for (List<Row> r : rows) {
                cols = Math.max(cols, r.size());
            }
            out.nodes.add(new Table(rows, "c", Set.of(), Set.of(), cols > 1, true, false));
            return out;
        }

        /** Rows of cells, up to \end or the end of the text; the rules found are put in the set given. */
        private List<List<Row>> cells(Set<Integer> rules) {
            final List<List<Row>> rows = new ArrayList<>();
            List<Row> row = new ArrayList<>();
            while (true) {
                final int before = i;
                final Row r = row();
                if (rules != null && hadRule) {
                    rules.add(rows.size());
                }
                hadRule = false;
                row.add(r);
                if (i < s.length() && s.charAt(i) == '&') {
                    i++;
                    continue;
                }
                if (s.startsWith("\\\\", i) || s.startsWith("\\cr", i) && !letterAt(i + 3)) {
                    i += s.startsWith("\\\\", i) ? 2 : 3;
                    if (i < s.length() && s.charAt(i) == '*') {
                        i++;
                    }
                    final int at = skipSpaces(i);
                    if (at < s.length() && s.charAt(at) == '[' && s.indexOf(']', at) > 0
                        && s.substring(at + 1, s.indexOf(']', at)).matches("\\s*-?[\\d.]+\\s*[a-z]{2}\\s*")) {
                        i = s.indexOf(']', at) + 1;
                    }
                    rows.add(row);
                    row = new ArrayList<>();
                    continue;
                }
                if (i == before && i < s.length() && row.size() == 1 && r.nodes.isEmpty() && !rows.isEmpty()) {
                    break;
                }
                break;
            }
            if (rows.isEmpty() || row.size() > 1 || !row.get(0).nodes.isEmpty()) {
                rows.add(row);
            }
            return rows;
        }

        private boolean hadRule;

        private boolean letterAt(int at) {
            return at < s.length() && Character.isLetter(s.charAt(at));
        }

        private int skipSpaces(int at) {
            int k = at;
            while (k < s.length() && (Character.isWhitespace(s.charAt(k)) || s.charAt(k) == '%')) {
                if (s.charAt(k) == '%') {
                    while (k < s.length() && s.charAt(k) != '\n') {
                        k++;
                    }
                } else {
                    k++;
                }
            }
            return k;
        }

        /** Atoms up to what ends a row: } & \\ \right \middle \end, or a ] when one is awaited. */
        private Row row() {
            return row(false);
        }

        private Row row(boolean bracket) {
            final Row row = new Row();
            while (true) {
                i = skipSpaces(i);
                if (i >= s.length()) {
                    return row;
                }
                final char c = s.charAt(i);
                if (c == '}' || c == '&' || bracket && c == ']') {
                    return row;
                }
                if (c == '\\') {
                    if (s.startsWith("\\\\", i)) {
                        return row;
                    }
                    final String name = peekName();
                    if (name.equals("right") || name.equals("middle") || name.equals("end") || name.equals("cr")) {
                        return row;
                    }
                    if (name.equals("over") || name.equals("atop") || name.equals("choose")) {
                        // plain TeX's fraction: all before it over all after it
                        i += name.length() + 1;
                        final Row num = new Row();
                        num.nodes.addAll(row.nodes);
                        final Row den = row(bracket);
                        row.nodes.clear();
                        row.nodes.add(new Fraction(num, den, name.equals("over"), -1, name.equals("choose") ? "(" : null,
                            name.equals("choose") ? ")" : null));
                        return row;
                    }
                }
                if (c == '^' || c == '_' || c == '\'') {
                    scripts(row);
                    continue;
                }
                atom(row);
            }
        }

        /** Exponents and indices, put on the atom before them. */
        private void scripts(Row row) {
            Node base = null;
            int at = row.nodes.size() - 1;
            while (at >= 0 && row.nodes.get(at) instanceof Space) {
                at--;
            }
            if (at >= 0 && at == row.nodes.size() - 1 && !(row.nodes.get(at) instanceof Switch)) {
                base = row.nodes.remove(at);
            }
            final Scripts sc = base instanceof Scripts old && (old.up == null || old.down == null) ? old
                : new Scripts(base == null ? new Row() : base);
            while (true) {
                i = skipSpaces(i);
                if (i >= s.length()) {
                    break;
                }
                final char c = s.charAt(i);
                if (c == '\'') {
                    final Primes primes = new Primes();
                    while (++i < s.length() && s.charAt(i) == '\'') {
                        primes.n++;
                    }
                    if (sc.up != null) {
                        final Row both = new Row();
                        both.nodes.add(sc.up);
                        both.nodes.add(primes);
                        sc.up = both;
                    } else {
                        sc.up = primes;
                    }
                } else if (c == '^' || c == '_') {
                    final int where = i;
                    i++;
                    final Node arg = argument(where, c == '^' ? "nothing after ^" : "nothing after _");
                    if (c == '^') {
                        if (sc.up != null && !(sc.up instanceof Primes)) {
                            wrong("two exponents on one symbol: group them in { }", where);
                        }
                        if (sc.up != null) {
                            final Row both = new Row();
                            both.nodes.add(sc.up);
                            both.nodes.add(arg);
                            sc.up = both;
                        } else {
                            sc.up = arg;
                        }
                    } else {
                        if (sc.down != null) {
                            wrong("two indices on one symbol: group them in { }", where);
                            final Row both = new Row();
                            both.nodes.add(sc.down);
                            both.nodes.add(arg);
                            sc.down = both;
                        } else {
                            sc.down = arg;
                        }
                    }
                } else {
                    break;
                }
            }
            row.nodes.add(sc);
        }

        private String peekName() {
            int k = i + 1;
            while (k < s.length() && Character.isLetter(s.charAt(k))) {
                k++;
            }
            return k > i + 1 ? s.substring(i + 1, k) : k < s.length() ? s.substring(k, k + 1) : "";
        }

        /** One argument: a group in braces, a command, a character. */
        private Node argument(int where, String otherwise) {
            i = skipSpaces(i);
            if (i >= s.length() || s.charAt(i) == '}' || s.charAt(i) == '&') {
                wrong(otherwise, where);
                return new Row();
            }
            if (s.charAt(i) == '{') {
                return group();
            }
            final Row one = new Row();
            atom(one);
            return one.nodes.size() == 1 ? one.nodes.get(0) : one;
        }

        private Row group() {
            final int open = i;
            i++;
            final Letters was = letters;
            final Row r = row();
            while (i < s.length() && s.charAt(i) == '&') {
                wrong("& outside an alignment or a table", i);
                i++;
                r.nodes.addAll(row().nodes);
            }
            letters = was;
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
            } else {
                wrong("a { that is not closed", open);
            }
            return r;
        }

        /** The text of a group, as typed. */
        private String raw(int where, String otherwise) {
            i = skipSpaces(i);
            if (i >= s.length()) {
                wrong(otherwise, where);
                return "";
            }
            if (s.charAt(i) != '{') {
                if (s.charAt(i) == '\\') {
                    final String n = peekName();
                    i += 1 + n.length();
                    return "\\" + n;
                }
                return String.valueOf(s.charAt(i++));
            }
            final int open = i;
            int level = 0;
            for (int k = i; k < s.length(); k++) {
                final char c = s.charAt(k);
                if (c == '\\') {
                    k++;
                } else if (c == '{') {
                    level++;
                } else if (c == '}' && --level == 0) {
                    i = k + 1;
                    return s.substring(open + 1, k);
                }
            }
            wrong("a { that is not closed", open);
            i = s.length();
            return s.substring(open + 1);
        }

        private String option() {
            final int at = skipSpaces(i);
            if (at < s.length() && s.charAt(at) == '[') {
                int level = 0;
                for (int k = at + 1; k < s.length(); k++) {
                    final char c = s.charAt(k);
                    if (c == '{') {
                        level++;
                    } else if (c == '}') {
                        level--;
                    } else if (c == ']' && level <= 0) {
                        i = k + 1;
                        return s.substring(at + 1, k);
                    }
                }
            }
            return null;
        }

        /** What a text stands for, read apart (a macro's body, words with formulas in them). */
        private Row sub(String text) {
            if (depth > 24) {
                wrong("a command that calls itself", i);
                return new Row();
            }
            final Parser p = new Parser(text, macros, depth + 1, problems, false);
            p.letters = letters;
            return p.all();
        }

        private void sign(Row row, int cp, TexWords.Kind kind) {
            row.nodes.add(new Sign(letter(cp, letters), kind));
        }

        private void atom(Row row) {
            final int at = i;
            final int c = s.codePointAt(i);
            if (c == '{') {
                final Row g = group();
                // a group is one ordinary thing, but a switch of letters in it stays in it
                row.nodes.add(g);
                return;
            }
            if (c != '\\') {
                i += Character.charCount(c);
                switch (c) {
                    case '~' -> row.nodes.add(new Space(0.28));
                    case '+' -> sign(row, '+', TexWords.Kind.BIN);
                    case '-' -> row.nodes.add(new Sign(0x2212, TexWords.Kind.BIN));
                    case '*' -> row.nodes.add(new Sign(0x2217, TexWords.Kind.BIN));
                    case '=', '<', '>', ':' -> sign(row, c, TexWords.Kind.REL);
                    case ',', ';' -> sign(row, c, TexWords.Kind.PUNCT);
                    case '(', '[' -> sign(row, c, TexWords.Kind.OPEN);
                    case ')', ']', '!', '?' -> sign(row, c, TexWords.Kind.CLOSE);
                    case '$' -> {
                        // the formula's own marks, when they come with it
                    }
                    case '#' -> {
                        while (i < s.length() && Character.isDigit(s.charAt(i))) {
                            i++;
                        }
                        row.nodes.add(new Wrong(s.substring(at, i)));
                    }
                    default -> sign(row, c, TexWords.Kind.ORD);
                }
                return;
            }
            final String name = peekName();
            i += 1 + name.length();
            command(row, name, at);
        }

        private void command(Row row, String name, int at) {
            final Macro own = macros.get(name);
            if (own != null) {
                row.nodes.add(expand(own, name, at));
                return;
            }
            final Double space = SPACE.get(name);
            if (space != null) {
                if (space != 0) {
                    row.nodes.add(new Space(space));
                }
                return;
            }
            final TexWords.Symbol sym = TexWords.symbols().get(name);
            if (sym != null && !name.equals("backslash")) {
                row.nodes.add(sym.kind() == TexWords.Kind.OP ? new BigSign(sym.code())
                    : new Sign(letter(sym.code(), letters), sym.kind()));
                return;
            }
            final Letters l = LETTERS.get(name);
            if (l != null) {
                if (name.length() == 2 || name.equals("cal") || name.equals("frak") && !argumentNext()) {
                    if (!name.equals("bm")) {
                        letters = l;
                        return;
                    }
                }
                final Letters was = letters;
                letters = l;
                final Node n = argument(at, "\\" + name + " of nothing");
                letters = was;
                row.nodes.add(n);
                return;
            }
            if (TEXT.contains(name)) {
                row.nodes.add(words(raw(at, "\\" + name + " of nothing"), switch (name) {
                    case "textbf" -> Letters.BOLD;
                    case "textit", "emph" -> Letters.ITALIC;
                    case "texttt" -> Letters.MONO;
                    case "textsf" -> Letters.SANS;
                    default -> Letters.ROMAN;
                }));
                return;
            }
            if (ACCENTS.contains(name)) {
                row.nodes.add(new Accent(name, argument(at, "\\" + name + " of nothing")));
                return;
            }
            final Macro shorter = SHORT.get(name);
            if (shorter != null) {
                row.nodes.add(expand(shorter, name, at));
                return;
            }
            switch (name) {
                case "frac", "dfrac" -> {
                    final Node n = argument(at, "\\" + name + " without its numerator"),
                        d = argument(at, "\\" + name + " without its denominator");
                    row.nodes.add(new Fraction(n, d, true, name.equals("dfrac") ? 0 : -1, null, null));
                }
                case "binom", "dbinom", "tbinom" -> {
                    final Node n = argument(at, "\\binom without its first number"),
                        d = argument(at, "\\binom without its second number");
                    row.nodes.add(new Fraction(n, d, false, name.equals("dbinom") ? 0 : name.equals("tbinom") ? 1 : -1, "(", ")"));
                }
                case "sqrt" -> {
                    final String n = option();
                    row.nodes.add(new Root(argument(at, "\\sqrt of nothing"), n == null ? null : sub(n)));
                }
                case "left" -> left(row, at);
                case "overset", "underset", "stackrel" -> {
                    final Node a = argument(at, "\\" + name + " without its first part"),
                        b = argument(at, "\\" + name + " without its second part");
                    row.nodes.add(new Stack(b, name.equals("underset") ? null : a, name.equals("underset") ? a : null, 0,
                        name.equals("stackrel") ? TexWords.Kind.REL : kindOf(b)));
                }
                case "xrightarrow", "xleftarrow" -> {
                    final String u = option();
                    row.nodes.add(new Stack(null, argument(at, "\\" + name + " without its words"), u == null ? null : sub(u),
                        name.equals("xrightarrow") ? 1 : -1, TexWords.Kind.REL));
                }
                case "substack" -> {
                    final Parser p = new Parser(raw(at, "\\substack of nothing"), macros, depth + 1, problems, false);
                    row.nodes.add(new Table(p.cells(null), "c", Set.of(), Set.of(), false, false, true));
                }
                case "limits", "nolimits" -> {
                    final Node last = row.nodes.isEmpty() ? null : row.nodes.get(row.nodes.size() - 1);
                    if (last instanceof BigSign b) {
                        b.forced = name.equals("limits");
                    } else if (last instanceof Name n) {
                        n.forced = name.equals("limits");
                    }
                }
                case "displaystyle" -> row.nodes.add(new Switch(0));
                case "textstyle" -> row.nodes.add(new Switch(1));
                case "scriptstyle" -> row.nodes.add(new Switch(2));
                case "scriptscriptstyle" -> row.nodes.add(new Switch(3));
                case "operatorname", "mathop" -> {
                    boolean star = false;
                    if (i < s.length() && s.charAt(i) == '*') {
                        star = true;
                        i++;
                    }
                    final Letters was = letters;
                    letters = Letters.ROMAN;
                    final Node n = argument(at, "\\" + name + " of nothing");
                    letters = was;
                    row.nodes.add(new Name(n, star || name.equals("mathop")));
                }
                case "mathbin", "mathrel", "mathopen", "mathclose", "mathpunct", "mathord", "mathinner" -> {
                    final Row n = new Row();
                    n.nodes.add(argument(at, "\\" + name + " of nothing"));
                    n.kind = TexWords.Kind.valueOf(switch (name) {
                        case "mathbin" -> "BIN";
                        case "mathrel" -> "REL";
                        case "mathopen" -> "OPEN";
                        case "mathclose" -> "CLOSE";
                        case "mathpunct" -> "PUNCT";
                        case "mathinner" -> "INNER";
                        default -> "ORD";
                    });
                    row.nodes.add(n);
                }
                case "slashed", "cancel", "bcancel", "xcancel", "boxed", "phantom", "hphantom", "vphantom" ->
                    row.nodes.add(new Marked(argument(at, "\\" + name + " of nothing"), switch (name) {
                        case "bcancel", "xcancel" -> "cancel";
                        default -> name;
                    }));
                case "not" -> row.nodes.add(new Marked(argument(at, "\\not before nothing"), "not"));
                case "smash", "mathstrut", "strut" -> {
                    // no mark of their own
                }
                case "{", "}" -> row.nodes.add(new Sign(name.charAt(0), name.equals("{") ? TexWords.Kind.OPEN
                    : TexWords.Kind.CLOSE));
                case "|" -> row.nodes.add(new Sign(0x2016, TexWords.Kind.ORD));
                case "backslash" -> row.nodes.add(new Sign('\\', TexWords.Kind.ORD));
                case "%", "$", "#", "&", "_" -> row.nodes.add(new Sign(name.charAt(0), TexWords.Kind.ORD));
                case "label", "tag", "vspace", "hspace", "ref", "eqref", "cite" -> {
                    final boolean star = i < s.length() && s.charAt(i) == '*';
                    if (star) {
                        i++;
                    }
                    final String t = raw(at, "\\" + name + " of nothing");
                    if (name.equals("ref") || name.equals("eqref")) {
                        row.nodes.add(new Words(name.equals("ref") ? "?" : "(?)", Letters.ROMAN));
                    } else if (name.equals("cite")) {
                        row.nodes.add(new Words("[" + t + "]", Letters.ROMAN));
                    } else if (name.equals("hspace")) {
                        row.nodes.add(new Space(length(t)));
                    }
                }
                case "nonumber", "notag", "noindent", "centering", "allowbreak", "nobreak", "relax", "protect", "ensuremath",
                    "normalfont", "par", "displaylimits", "bigskip", "medskip", "smallskip", "allowdisplaybreaks", "hfill",
                    "small", "footnotesize", "large", "Large", "normalsize" -> {
                    // nothing to draw
                }
                case "hline", "toprule", "midrule", "bottomrule" -> hadRule = true;
                case "color" -> {
                    final Color c = color(raw(at, "\\color of nothing"));
                    final Row rest = row();
                    row.nodes.add(new Colored(rest, c));
                }
                case "textcolor" -> {
                    final Color c = color(raw(at, "\\textcolor without its color"));
                    row.nodes.add(new Colored(argument(at, "\\textcolor of nothing"), c));
                }
                case "num", "SI", "qty", "si", "unit", "ang" -> {
                    option();
                    final StringBuilder b = new StringBuilder();
                    if (name.equals("ang")) {
                        b.append(number(raw(at, "\\ang of nothing"))).append("^{\\circ}");
                    } else {
                        if (!name.equals("si") && !name.equals("unit")) {
                            b.append(number(raw(at, "\\" + name + " of nothing")));
                        }
                        if (!name.equals("num") && (name.equals("si") || name.equals("unit") || argumentNext())) {
                            final String u = unit(raw(at, "\\" + name + " without its unit"));
                            b.append(b.isEmpty() || u.isEmpty() ? "" : "\\,").append(u);
                        }
                    }
                    final Letters was = letters;
                    letters = Letters.MATH;
                    row.nodes.add(sub(b.toString()));
                    letters = was;
                }
                case "braket" -> {
                    final String a = raw(at, "\\braket of nothing");
                    final String b = argumentNext() ? raw(at, "") : null;
                    row.nodes.add(sub(b == null ? "\\left\\langle " + a + "\\right\\rangle " : "\\left\\langle " + a + "\\middle|"
                        + b + "\\right\\rangle "));
                }
                case "begin" -> environment(row, at);
                default -> {
                    if (big(row, name)) {
                        return;
                    }
                    if (TexWords.FUNCTIONS.contains(name) || name.equals("coth") || name.equals("lg") || name.equals("hom")
                        || UNDER.contains(name)) {
                        row.nodes.add(new Name(new Words(name.equals("limsup") ? "lim sup" : name.equals("liminf") ? "lim inf"
                            : name, Letters.ROMAN), UNDER.contains(name)));
                        return;
                    }
                    wrong("\\" + name + " is not a command known here", at);
                    row.nodes.add(new Wrong("\\" + name));
                }
            }
        }

        private static TexWords.Kind kindOf(Node n) {
            return n instanceof Row r && r.nodes.size() == 1 ? r.nodes.get(0).kind : n.kind;
        }

        private boolean argumentNext() {
            final int k = skipSpaces(i);
            return k < s.length() && s.charAt(k) == '{';
        }

        /** \big, \Bigl, \biggr...: a delimiter of a fixed size. */
        private boolean big(Row row, String name) {
            String n = name;
            TexWords.Kind k = TexWords.Kind.ORD;
            if (!BIG.containsKey(n) && n.length() > 3) {
                k = switch (n.charAt(n.length() - 1)) {
                    case 'l' -> TexWords.Kind.OPEN;
                    case 'r' -> TexWords.Kind.CLOSE;
                    case 'm' -> TexWords.Kind.REL;
                    default -> null;
                };
                n = n.substring(0, n.length() - 1);
            }
            final Double ems = BIG.get(n);
            if (ems == null || k == null) {
                return false;
            }
            row.nodes.add(new Sized(delimiterNext(), ems, k));
            return true;
        }

        /** The delimiter that comes: a character, or a command that stands for one. */
        private String delimiterNext() {
            i = skipSpaces(i);
            if (i >= s.length()) {
                return "";
            }
            final char c = s.charAt(i);
            if (c != '\\') {
                i++;
                return switch (c) {
                    case '<' -> "⟨";
                    case '>' -> "⟩";
                    default -> String.valueOf(c);
                };
            }
            final String n = peekName();
            i += 1 + n.length();
            if (n.equals("{") || n.equals("}")) {
                return n;
            }
            if (n.equals("|")) {
                return "‖";
            }
            if (n.equals("backslash")) {
                return "\\";
            }
            final TexWords.Symbol sym = TexWords.symbols().get(n);
            return sym == null ? "" : sym.text();
        }

        private void left(Row row, int at) {
            final String open = delimiterNext();
            final List<Row> parts = new ArrayList<>();
            final List<String> between = new ArrayList<>();
            while (true) {
                final Row r = row();
                while (i < s.length() && (s.charAt(i) == '&' || s.startsWith("\\\\", i))) {
                    // an alignment mark inside \left...\right: LaTeX refuses it
                    wrong("& or \\\\ between \\left and \\right", i);
                    i += s.charAt(i) == '&' ? 1 : 2;
                    r.nodes.addAll(row().nodes);
                }
                parts.add(r);
                if (s.startsWith("\\middle", i)) {
                    i += 7;
                    between.add(delimiterNext());
                    continue;
                }
                break;
            }
            String close = ".";
            if (s.startsWith("\\right", i)) {
                i += 6;
                close = delimiterNext();
            } else {
                wrong("a \\left without its \\right", at);
            }
            row.nodes.add(new Fence(open, parts, between, close));
        }

        private Node expand(Macro m, String name, int at) {
            if (depth > 24) {
                wrong("\\" + name + " calls itself", at);
                return new Wrong("\\" + name);
            }
            String body = m.body();
            final String[] args = new String[m.args()];
            for (int k = 0; k < args.length; k++) {
                if (k == 0 && m.option() != null) {
                    final String o = option();
                    args[0] = o == null ? m.option() : o;
                } else {
                    args[k] = raw(at, "\\" + name + " needs " + m.args() + (m.args() == 1 ? " argument" : " arguments"));
                }
            }
            for (int k = args.length; k >= 1; k--) {
                body = body.replace("#" + k, args[k - 1]);
            }
            return sub(body);
        }

        /** Words, with the formulas in them between dollars. */
        private Node words(String text, Letters v) {
            final Row r = new Row();
            final StringBuilder w = new StringBuilder();
            for (int k = 0; k < text.length(); k++) {
                final char c = text.charAt(k);
                if (c == '$') {
                    final int e = text.indexOf('$', k + 1);
                    if (e > 0) {
                        flush(r, w, v);
                        r.nodes.add(sub(text.substring(k + 1, e)));
                        k = e;
                        continue;
                    }
                } else if (c == '\\') {
                    int e = k + 1;
                    while (e < text.length() && Character.isLetter(text.charAt(e))) {
                        e++;
                    }
                    if (e == k + 1) {
                        // \, \% \& and their like
                        final char n = k + 1 < text.length() ? text.charAt(k + 1) : ' ';
                        w.append(n == ',' || n == ';' || n == ':' ? ' ' : n == '!' ? "" : String.valueOf(n));
                        k++;
                    } else {
                        final String n = text.substring(k + 1, e);
                        if (TexWords.symbols().containsKey(n)) {
                            w.append(TexWords.symbols().get(n).text());
                        }
                        k = e - 1;
                    }
                    continue;
                } else if (c == '{' || c == '}') {
                    continue;
                }
                w.append(c == '~' ? ' ' : c);
            }
            flush(r, w, v);
            return r;
        }

        private static void flush(Row r, StringBuilder w, Letters v) {
            if (!w.isEmpty()) {
                r.nodes.add(new Words(w.toString(), v));
                w.setLength(0);
            }
        }

        private void environment(Row row, int at) {
            final String name = raw(at, "\\begin without its name");
            final String bare = name.endsWith("*") ? name.substring(0, name.length() - 1) : name;
            switch (bare) {
                case "equation", "displaymath", "math", "subequations" -> {
                    final Row r = row();
                    end(name, at);
                    row.nodes.addAll(r.nodes);
                }
                case "align", "aligned", "split", "eqnarray", "flalign", "alignat", "alignedat", "gather", "gathered",
                    "multline", "multlined" -> {
                    if (bare.startsWith("aligned") || bare.equals("gathered")) {
                        option();
                    }
                    if (bare.endsWith("at")) {
                        raw(at, "");
                    }
                    final List<List<Row>> rows = cells(null);
                    end(name, at);
                    if (bare.equals("eqnarray")) {
                        // three columns: the sign in the middle goes with the right side
                        for (List<Row> r : rows) {
                            if (r.size() == 3) {
                                final Row both = new Row();
                                both.nodes.add(new Space(0.28));
                                both.nodes.addAll(r.get(1).nodes);
                                both.nodes.add(new Space(0.28));
                                both.nodes.addAll(r.get(2).nodes);
                                r.set(1, both);
                                r.remove(2);
                            }
                        }
                    }
                    row.nodes.add(new Table(rows, "c", Set.of(), Set.of(), !bare.startsWith("gather") && !bare.startsWith("multl"),
                        true, false));
                }
                case "cases", "dcases", "rcases" -> {
                    final List<List<Row>> rows = cells(null);
                    end(name, at);
                    final Table t = new Table(rows, "l", Set.of(), Set.of(), false, bare.equals("dcases"), false);
                    row.nodes.add(new Held(t, bare.equals("rcases") ? "." : "{", bare.equals("rcases") ? "}" : "."));
                }
                case "matrix", "pmatrix", "bmatrix", "Bmatrix", "vmatrix", "Vmatrix", "smallmatrix" -> {
                    final List<List<Row>> rows = cells(null);
                    end(name, at);
                    final Table t = new Table(rows, "c", Set.of(), Set.of(), false, false, bare.equals("smallmatrix"));
                    final String d = switch (bare) {
                        case "pmatrix" -> "()";
                        case "bmatrix" -> "[]";
                        case "Bmatrix" -> "{}";
                        case "vmatrix" -> "||";
                        case "Vmatrix" -> "‖‖";
                        default -> "";
                    };
                    row.nodes.add(d.isEmpty() ? t : new Held(t, d.substring(0, 1), d.substring(1)));
                }
                case "array", "tabular" -> {
                    option();
                    final String spec = raw(at, "\\begin{array} without its columns");
                    final StringBuilder a = new StringBuilder();
                    final Set<Integer> lines = new java.util.TreeSet<>(), rules = new java.util.TreeSet<>();
                    int level = 0;
                    for (char c : spec.toCharArray()) {
                        if (c == '{') {
                            level++;
                        } else if (c == '}') {
                            level--;
                        } else if (level == 0 && (c == 'l' || c == 'c' || c == 'r')) {
                            a.append(c);
                        } else if (level == 0 && c == '|') {
                            lines.add(a.length());
                        } else if (level == 0 && (c == 'p' || c == 'm' || c == 'b' || c == 'X' || c == 'S')) {
                            a.append(c == 'S' ? 'c' : 'l');
                        }
                    }
                    final List<List<Row>> rows = cells(rules);
                    end(name, at);
                    row.nodes.add(new Table(rows, a.toString(), lines, rules, false, false, false));
                }
                default -> {
                    wrong("\\begin{" + name + "} is not an environment of formulas", at);
                    final List<List<Row>> rows = cells(null);
                    end(name, at);
                    row.nodes.add(new Table(rows, "c", Set.of(), Set.of(), false, true, false));
                }
            }
        }

        private void end(String name, int at) {
            if (s.startsWith("\\end", i)) {
                final int where = i;
                i += 4;
                final String n = raw(where, "\\end without its name");
                if (!n.equals(name)) {
                    wrong("\\begin{" + name + "} is closed by \\end{" + n + "}", where);
                }
            } else {
                wrong("\\begin{" + name + "} without its \\end", at);
            }
        }
    }

    // ------------------------------------------------------------------
    // Lengths, colors, numbers with units
    // ------------------------------------------------------------------

    private static double length(String t) {
        final java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\s*(-?[\\d.]+)\\s*(em|ex|pt|mm|cm|in|mu)?").matcher(t);
        if (!m.lookingAt()) {
            return 0;
        }
        try {
            final double v = Double.parseDouble(m.group(1));
            return switch (m.group(2) == null ? "" : m.group(2)) {
                case "em" -> v;
                case "ex" -> v * 0.43;
                case "mm" -> v * 0.285;
                case "cm" -> v * 2.85;
                case "in" -> v * 7.23;
                case "mu" -> v / 18;
                default -> v / 10;
            };
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static Color color(String name) {
        return switch (name.strip().toLowerCase(Locale.ROOT)) {
            case "red" -> new Color(0xD6, 0x3A, 0x3A);
            case "blue" -> new Color(0x2F, 0x6F, 0xD0);
            case "green" -> new Color(0x2E, 0x9E, 0x4F);
            case "orange" -> new Color(0xE0, 0x86, 0x2B);
            case "purple", "violet" -> new Color(0x86, 0x55, 0xC4);
            case "cyan", "teal" -> new Color(0x2A, 0xA1, 0x98);
            case "magenta" -> new Color(0xC2, 0x3B, 0x9B);
            case "brown" -> new Color(0x9A, 0x62, 0x3A);
            case "gray", "grey" -> Color.GRAY;
            default -> null;
        };
    }

    /** A number as siunitx sets it: 1.2e-3, 125.25(17), 3.1 +- 0.2, 12345 in groups of three. */
    static String number(String t) {
        String n = t.replace(" ", "").replace("\\pm", "+-").replace("±", "+-").replace("\\times10^", "e");
        String power = "";
        final int e = Math.max(n.lastIndexOf('e'), n.lastIndexOf('E'));
        if (e > 0 && n.substring(e + 1).matches("[+\\-]?\\{?-?\\d+\\}?")) {
            power = n.substring(e + 1).replace("{", "").replace("}", "").replaceFirst("^\\+", "");
            n = n.substring(0, e);
        }
        final int pm = n.indexOf("+-");
        String out;
        final java.util.regex.Matcher m = java.util.regex.Pattern.compile("(.*?)\\((\\d+)\\)").matcher(n);
        if (pm > 0) {
            out = digits(n.substring(0, pm)) + "\\pm " + digits(n.substring(pm + 2));
            if (!power.isEmpty()) {
                out = "(" + out + ")";
            }
        } else if (m.matches()) {
            out = digits(m.group(1)) + "(" + m.group(2) + ")";
        } else {
            out = digits(n);
        }
        if (!power.isEmpty()) {
            out = (out.isEmpty() ? "" : out + "\\times ") + "10^{" + power + "}";
        }
        return out;
    }

    private static String digits(String n) {
        final int dot = n.indexOf('.');
        final String whole = dot < 0 ? n : n.substring(0, dot), part = dot < 0 ? "" : n.substring(dot);
        final String w = whole.replaceFirst("^[+\\-]", "");
        if (w.length() < 5 || !w.chars().allMatch(Character::isDigit)) {
            return n;
        }
        final StringBuilder b = new StringBuilder(w);
        for (int k = w.length() - 3; k > 0; k -= 3) {
            b.insert(k, "\\,");
        }
        return (whole.length() > w.length() ? whole.substring(0, 1) : "") + b + part;
    }

    private static final Map<String, String> PREFIX = Map.ofEntries(Map.entry("atto", "a"), Map.entry("femto", "f"),
        Map.entry("pico", "p"), Map.entry("nano", "n"), Map.entry("micro", "\\mu "), Map.entry("milli", "m"),
        Map.entry("centi", "c"), Map.entry("deci", "d"), Map.entry("kilo", "k"), Map.entry("mega", "M"), Map.entry("giga", "G"),
        Map.entry("tera", "T"), Map.entry("peta", "P"), Map.entry("exa", "E"));

    private static final Map<String, String> UNIT = Map.ofEntries(Map.entry("electronvolt", "eV"), Map.entry("eV", "eV"),
        Map.entry("keV", "keV"), Map.entry("MeV", "MeV"), Map.entry("GeV", "GeV"), Map.entry("TeV", "TeV"), Map.entry("barn", "b"),
        Map.entry("meter", "m"), Map.entry("metre", "m"), Map.entry("second", "s"), Map.entry("gram", "g"),
        Map.entry("kilogram", "kg"), Map.entry("kelvin", "K"), Map.entry("ampere", "A"), Map.entry("mole", "mol"),
        Map.entry("candela", "cd"), Map.entry("hertz", "Hz"), Map.entry("newton", "N"), Map.entry("pascal", "Pa"),
        Map.entry("joule", "J"), Map.entry("watt", "W"), Map.entry("coulomb", "C"), Map.entry("volt", "V"),
        Map.entry("farad", "F"), Map.entry("ohm", "\\Omega "), Map.entry("tesla", "T"), Map.entry("henry", "H"),
        Map.entry("becquerel", "Bq"), Map.entry("gray", "Gy"), Map.entry("sievert", "Sv"), Map.entry("radian", "rad"),
        Map.entry("steradian", "sr"), Map.entry("degree", "{}^{\\circ}"), Map.entry("percent", "\\%"), Map.entry("minute", "min"),
        Map.entry("hour", "h"), Map.entry("day", "d"), Map.entry("litre", "L"), Map.entry("liter", "L"), Map.entry("celsius",
            "{}^{\\circ}C"), Map.entry("degreeCelsius", "{}^{\\circ}C"), Map.entry("clight", "c"), Map.entry("bar", "bar"),
        Map.entry("cm", "cm"), Map.entry("mm", "mm"), Map.entry("um", "\\mu m"), Map.entry("nm", "nm"), Map.entry("fb", "fb"),
        Map.entry("pb", "pb"), Map.entry("ns", "ns"), Map.entry("ps", "ps"), Map.entry("fm", "fm"));

    /** A unit as siunitx sets it: \giga\electronvolt\per\clight\squared, or typed: fb^{-1}. */
    static String unit(String t) {
        if (!t.contains("\\")) {
            return t.isBlank() ? "" : "\\mathrm{" + t.strip().replace(".", "\\,").replace("~", "\\,") + "}";
        }
        final StringBuilder out = new StringBuilder();
        boolean per = false;
        String prefix = "", power = null;
        final java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\\\([A-Za-z]+)(?:\\{([^}]*)\\})?").matcher(t);
        final List<String[]> units = new ArrayList<>();
        while (m.find()) {
            final String w = m.group(1);
            if (w.equals("per")) {
                per = true;
            } else if (w.equals("square") || w.equals("cubic")) {
                power = w.equals("square") ? "2" : "3";
            } else if (w.equals("squared") || w.equals("cubed") || w.equals("tothe")) {
                if (!units.isEmpty()) {
                    final String[] u = units.get(units.size() - 1);
                    u[1] = w.equals("squared") ? "2" : w.equals("cubed") ? "3" : m.group(2) == null ? "" : m.group(2);
                }
            } else if (PREFIX.containsKey(w)) {
                prefix = PREFIX.get(w);
            } else {
                units.add(new String[] {prefix + UNIT.getOrDefault(w, w), power, per ? "-" : ""});
                prefix = "";
                power = null;
                per = false;
            }
        }
        for (String[] u : units) {
            out.append(out.isEmpty() ? "" : "\\,").append("\\mathrm{").append(u[0]).append('}');
            if (u[1] != null || !u[2].isEmpty()) {
                out.append("^{").append(u[2]).append(u[1] == null ? "1" : u[1]).append('}');
            }
        }
        return out.toString();
    }
}
