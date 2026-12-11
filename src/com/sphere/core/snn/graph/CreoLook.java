package com.sphere.core.snn.graph;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.text.AttributedString;
import java.util.Locale;
import java.util.Map;

/**
 * The look of the graph window, after PTC Creo's: a light gray frame, a ribbon of tabs whose groups are named below
 * their large buttons, a model tree on the left, a graphics area whose background runs from blue-gray to white,
 * preselection in cyan and selection in green; and a dark variant. The nine shapes of the cells, and every icon,
 * are drawn here as vectors.
 */
final class CreoLook {

    private CreoLook() {
    }

    static boolean dark;

    private static Color c(int light, int darkRgb) {
        return new Color(dark ? darkRgb : light);
    }

    static Color window() { return c(0xEEF0F3, 0x26282C); }
    static Color ribbon() { return c(0xF8F9FB, 0x303338); }
    static Color ribbonTabs() { return c(0xE3E7EC, 0x2A2D31); }
    static Color panel() { return c(0xFFFFFF, 0x2E3136); }
    static Color text() { return c(0x1E2329, 0xE4E7EB); }
    static Color dim() { return c(0x66707C, 0x9AA3AD); }
    /** The text of a command that cannot run now: flat and gray, as Creo shows it. */
    static Color disabled() { return c(0xA4ABB4, 0x6B727B); }
    static Color line() { return c(0xC8CED6, 0x464B52); }
    static Color accent() { return new Color(0x2C7BD6); }
    static Color fileTab() { return new Color(0x2F8F3A); }
    static Color selected() { return new Color(0x18B418); }
    static Color preselected() { return new Color(0x22A9E6); }
    static Color error() { return new Color(0xD93636); }
    static Color good() { return new Color(0x2E9E44); }
    static Color top() { return c(0xC6D1DF, 0x2C3038); }
    static Color bottom() { return c(0xFAFBFC, 0x16181B); }
    static Color grid() { return dark ? new Color(255, 255, 255, 22) : new Color(40, 60, 90, 30); }
    static Color cellFill() { return c(0xFFFFFF, 0x3A3E45); }
    static Color chip() { return dark ? new Color(30, 32, 36, 230) : new Color(255, 255, 255, 235); }

    private static final String FAMILY_FONT = pick("Segoe UI", "Inter", "Helvetica Neue", "Arial");

    /**
     * The first of these families the system has. Each is asked for by its name: Java answers with that family when it
     * has it, with Dialog's when not; getAvailableFontFamilyNames() would open every font of the system instead, a second
     * the first time, which the first window of the look (Feynman Studio by :feyn) waited for.
     */
    private static String pick(String... names) {
        for (String n : names) {
            try {
                if (new Font(n, Font.PLAIN, 12).getFamily(Locale.ROOT).equalsIgnoreCase(n)) {
                    return n;
                }
            } catch (RuntimeException headless) {
                // the next one
            }
        }
        return Font.DIALOG;
    }

    /** The window's font, at a whole size: at a fractional one a hinted font is measured and drawn a little apart. */
    static Font ui(float size, boolean bold) {
        return new Font(FAMILY_FONT, bold ? Font.BOLD : Font.PLAIN, Math.round(size));
    }

    /** Where the symbols the window's font lacks are taken from (Segoe UI has neither ✓ nor ✗). */
    private static final String SYMBOL_FONT = pick("Segoe UI Symbol", "Segoe UI Emoji", "DejaVu Sans", "Noto Sans Symbols2", "Dialog");

    /** Text drawn in the graphics' font, each character it lacks in the symbol font. */
    static void drawString(Graphics2D g, String s, float x, float y) {
        if (s.isEmpty() || g.getFont().canDisplayUpTo(s) < 0) {
            g.drawString(s, x, y);
        } else {
            g.drawString(styled(s, g.getFont()).getIterator(), x, y);
        }
    }

    /** The width such text takes. */
    static double width(Graphics2D g, String s) {
        if (s.isEmpty() || g.getFont().canDisplayUpTo(s) < 0) {
            return g.getFontMetrics().stringWidth(s);
        }
        return new TextLayout(styled(s, g.getFont()).getIterator(), g.getFontRenderContext()).getAdvance();
    }

    private static AttributedString styled(String s, Font f) {
        final AttributedString as = new AttributedString(s);
        as.addAttribute(TextAttribute.FONT, f);
        final Font sym = new Font(SYMBOL_FONT, f.getStyle(), 12).deriveFont(f.getSize2D());
        for (int i = 0; i < s.length(); i++) {
            if (!f.canDisplay(s.charAt(i))) {
                as.addAttribute(TextAttribute.FONT, sym, i, i + 1);
            }
        }
        return as;
    }

    /** HTML (or plain text going into HTML) whose characters the font lacks are put in the symbol font. */
    static String symbols(String html, Font f) {
        if (f.canDisplayUpTo(html) < 0) {
            return html;
        }
        final StringBuilder b = new StringBuilder(html.length() + 32);
        for (int i = 0; i < html.length(); i++) {
            final char ch = html.charAt(i);
            if (f.canDisplay(ch)) {
                b.append(ch);
            } else {
                b.append("<font face='").append(SYMBOL_FONT).append("'>").append(ch).append("</font>");
            }
        }
        return b.toString();
    }

    /** A label's text: as it is when the font has every character, else as HTML with its symbols in the symbol font. */
    static String label(String text, Font f) {
        if (text == null || f.canDisplayUpTo(text) < 0) {
            return text;
        }
        return "<html>" + symbols(text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"), f) + "</html>";
    }

    private static final Map<String, Integer> FAMILIES = Map.ofEntries(
        Map.entry("Flow", 0xB8860B), Map.entry("Sources", 0xCC7A00), Map.entry("Analysis", 0x4F6D7A),
        Map.entry("Results", 0x3D4B66), Map.entry("LHAPDF", 0x7A4BA6), Map.entry("Pythia8", 0xC0632B),
        Map.entry("HepMC3", 0x138D90), Map.entry("Geant4", 0x2E8B57), Map.entry("FastJet", 0xB03A2E),
        Map.entry("ROOT", 0x1F6FB5), Map.entry("Code", 0x2C3E50), Map.entry("C++", 0x00599C),
        Map.entry("Python", 0x3776AB), Map.entry("Julia", 0x9558B2));

    static Color family(String family) {
        final Integer rgb = FAMILIES.get(family);
        if (rgb != null) {
            return dark ? new Color(rgb).brighter() : new Color(rgb);
        }
        final int h = family == null ? 0 : family.hashCode();
        return Color.getHSBColor(((h >>> 3) % 360) / 360f, 0.45f, dark ? 0.85f : 0.55f);
    }

    static Color tint(Color c, float alpha) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), Math.round(255 * alpha));
    }

    static void smooth(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The nine shapes, each a function
    // ------------------------------------------------------------------------------------------------------------------

    static Shape shape(String shape, double x, double y, double w, double h) {
        switch (shape) {
            case "stadium":
                return new RoundRectangle2D.Double(x, y, w, h, h, h);
            case "hexagon": {
                final double k = Math.min(18, w / 6);
                return poly(x + k, y, x + w - k, y, x + w, y + h / 2, x + w - k, y + h, x + k, y + h, x, y + h / 2);
            }
            case "diamond":
                return poly(x + w / 2, y, x + w, y + h / 2, x + w / 2, y + h, x, y + h / 2);
            case "parallelogram": {
                final double s = Math.min(18, w / 7);
                return poly(x + s, y, x + w, y, x + w - s, y + h, x, y + h);
            }
            case "cylinder": {
                final double e = Math.min(16, h / 4);
                final Area a = new Area(new Rectangle2D.Double(x, y + e / 2, w, h - e));
                a.add(new Area(new Ellipse2D.Double(x, y, w, e)));
                a.add(new Area(new Ellipse2D.Double(x, y + h - e, w, e)));
                return a;
            }
            case "document": {
                final double d = Math.min(9, h / 7);
                final Path2D p = new Path2D.Double();
                p.moveTo(x, y);
                p.lineTo(x + w, y);
                p.lineTo(x + w, y + h - d);
                p.curveTo(x + w * 0.72, y + h - 2.6 * d, x + w * 0.36, y + h + 1.6 * d, x, y + h - d);
                p.closePath();
                return p;
            }
            case "octagon": {
                final double k = Math.min(16, Math.min(w, h) / 4);
                return poly(x + k, y, x + w - k, y, x + w, y + k, x + w, y + h - k, x + w - k, y + h, x + k, y + h, x, y + h - k, x, y + k);
            }
            case "doublebar":
            case "rectangle":
            default:
                return new RoundRectangle2D.Double(x, y, w, h, 7, 7);
        }
    }

    /** What a shape draws beside its outline: the bars of a module, the lid of a cylinder. */
    static void decorate(Graphics2D g, String shape, double x, double y, double w, double h) {
        if ("doublebar".equals(shape)) {
            g.draw(new Line2D.Double(x + 9, y, x + 9, y + h));
            g.draw(new Line2D.Double(x + w - 9, y, x + w - 9, y + h));
        } else if ("cylinder".equals(shape)) {
            final double e = Math.min(16, h / 4);
            g.draw(new Ellipse2D.Double(x, y, w, e));
        }
    }

    private static Path2D poly(double... xy) {
        final Path2D p = new Path2D.Double();
        p.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) {
            p.lineTo(xy[i], xy[i + 1]);
        }
        p.closePath();
        return p;
    }

    /** The graphics area's background: Creo's gradient. */
    static void background(Graphics2D g, int w, int h) {
        g.setPaint(new GradientPaint(0, 0, top(), 0, h, bottom()));
        g.fillRect(0, 0, w, h);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Icons
    // ------------------------------------------------------------------------------------------------------------------

    interface Painter {
        void paint(Graphics2D g);
    }

    /** An icon drawn on a 32 x 32 grid, at any size. */
    static Icon icon(int size, Painter painter) {
        return new Icon() {
            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }

            @Override
            public void paintIcon(Component comp, Graphics g0, int x, int y) {
                final Graphics2D g = (Graphics2D) g0.create();
                smooth(g);
                g.translate(x, y);
                g.scale(size / 32.0, size / 32.0);
                if (comp != null && !comp.isEnabled()) {
                    g.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.35f));
                }
                painter.paint(g);
                g.dispose();
            }
        };
    }

    static Icon shapeIcon(String shape, Color color, int size) {
        return icon(size, g -> {
            final Shape s = shape(shape, 3, 7, 26, 18);
            g.setPaint(new GradientPaint(0, 7, Color.WHITE, 0, 25, tint(color, 0.35f)));
            g.fill(s);
            g.setColor(color);
            g.setStroke(new BasicStroke(1.8f));
            g.draw(s);
            decorate(g, shape, 3, 7, 26, 18);
        });
    }

    static Icon arrowIcon(Color color, boolean dashed, int size) {
        return icon(size, g -> {
            g.setColor(color);
            g.setStroke(dashed ? new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{4, 4}, 0)
                : new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            final Path2D p = new Path2D.Double();
            p.moveTo(4, 24);
            p.curveTo(12, 24, 14, 9, 23, 9);
            g.draw(p);
            g.setStroke(new BasicStroke(2.4f));
            g.fill(poly(29, 9, 21, 4, 21, 14));
        });
    }

    private static final Color INK = new Color(0x3B4552);
    private static final Color BLUE = new Color(0x2C7BD6);

    static Icon icon(String name, int size) {
        return icon(size, g -> draw(name, g));
    }

    private static void draw(String name, Graphics2D g) {
        final Color ink = dark ? new Color(0xD5DAE0) : INK;
        g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (name) {
            case "new" -> {
                page(g, ink, 7, 4);
                g.setColor(good());
                plus(g, 22, 22, 6);
            }
            case "open" -> {
                g.setColor(new Color(0xE6B54A));
                g.fill(poly(3, 9, 12, 9, 15, 12, 29, 12, 29, 27, 3, 27));
                g.setColor(new Color(0xB8862A));
                g.draw(poly(3, 9, 12, 9, 15, 12, 29, 12, 29, 27, 3, 27));
            }
            case "save", "saveas" -> {
                g.setColor(BLUE);
                g.fill(new RoundRectangle2D.Double(5, 5, 22, 22, 4, 4));
                g.setColor(Color.WHITE);
                g.fill(new Rectangle2D.Double(10, 5, 12, 8));
                g.fill(new Rectangle2D.Double(9, 17, 14, 10));
                if ("saveas".equals(name)) {
                    g.setColor(new Color(0xE67E22));
                    g.setStroke(new BasicStroke(2.6f));
                    g.draw(new Line2D.Double(18, 25, 28, 15));
                }
            }
            case "undo", "redo" -> {
                g.setColor(ink);
                g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                final Path2D p = new Path2D.Double();
                if ("undo".equals(name)) {
                    p.moveTo(10, 13);
                    p.curveTo(20, 6, 30, 14, 24, 25);
                    g.draw(p);
                    g.fill(poly(4, 14, 13, 7, 13, 19));
                } else {
                    p.moveTo(22, 13);
                    p.curveTo(12, 6, 2, 14, 8, 25);
                    g.draw(p);
                    g.fill(poly(28, 14, 19, 7, 19, 19));
                }
            }
            case "delete" -> {
                g.setColor(error());
                g.setStroke(new BasicStroke(3.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(8, 8, 24, 24));
                g.draw(new Line2D.Double(24, 8, 8, 24));
            }
            case "duplicate" -> {
                page(g, ink, 4, 3);
                page(g, BLUE, 11, 9);
            }
            case "jets" -> {
                g.setColor(new Color(0xB03A2E));
                for (double a : new double[]{-0.9, -0.3, 0.4, 1.1}) {
                    final Path2D cone = new Path2D.Double();
                    cone.moveTo(16, 18);
                    cone.lineTo(16 + 13 * Math.cos(a - 0.18), 18 - 13 * Math.sin(a - 0.18) * 1.1);
                    cone.lineTo(16 + 13 * Math.cos(a + 0.18), 18 - 13 * Math.sin(a + 0.18) * 1.1);
                    cone.closePath();
                    g.fill(cone);
                }
                g.setColor(ink);
                g.fill(new Ellipse2D.Double(13, 15, 6, 6));
            }
            case "calorimeter" -> {
                g.setColor(new Color(0x2E8B57));
                g.setStroke(new BasicStroke(4f));
                g.draw(new Ellipse2D.Double(5, 5, 22, 22));
                g.setColor(new Color(0xE67E22));
                g.setStroke(new BasicStroke(2f));
                g.draw(new Line2D.Double(16, 16, 24, 8));
                g.fill(new Ellipse2D.Double(14, 14, 4, 4));
            }
            case "code" -> {
                g.setColor(BLUE);
                g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(poly(11, 9, 4, 16, 11, 23));
                g.draw(new Line2D.Double(19, 6, 13, 26));
                final Path2D r = new Path2D.Double();
                r.moveTo(21, 9);
                r.lineTo(28, 16);
                r.lineTo(21, 23);
                g.draw(r);
            }
            case "run" -> {
                g.setColor(good());
                g.fill(poly(9, 5, 27, 16, 9, 27));
            }
            case "verify" -> {
                for (int k = 0; k < 3; k++) {
                    g.setColor(new Color[]{new Color(0x00599C), new Color(0x3776AB), new Color(0x9558B2)}[k]);
                    g.fill(new RoundRectangle2D.Double(3 + 9 * k, 4, 8, 14, 3, 3));
                }
                g.setColor(good());
                g.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                final Path2D ok = new Path2D.Double();
                ok.moveTo(8, 22);
                ok.lineTo(14, 28);
                ok.lineTo(26, 17);
                g.draw(ok);
            }
            case "stop" -> {
                g.setColor(error());
                g.fill(new RoundRectangle2D.Double(7, 7, 18, 18, 3, 3));
            }
            case "fit" -> {
                g.setColor(ink);
                for (int[] k : new int[][]{{4, 4, 1, 1}, {28, 4, -1, 1}, {4, 28, 1, -1}, {28, 28, -1, -1}}) {
                    g.draw(new Line2D.Double(k[0], k[1], k[0] + 7 * k[2], k[1]));
                    g.draw(new Line2D.Double(k[0], k[1], k[0], k[1] + 7 * k[3]));
                }
                g.setColor(BLUE);
                g.fill(new RoundRectangle2D.Double(11, 11, 10, 10, 3, 3));
            }
            case "zoomin", "zoomout" -> {
                g.setColor(ink);
                g.setStroke(new BasicStroke(2.4f));
                g.draw(new Ellipse2D.Double(5, 5, 16, 16));
                g.setStroke(new BasicStroke(3.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(19, 19, 27, 27));
                g.setStroke(new BasicStroke(2.2f));
                g.draw(new Line2D.Double(9, 13, 17, 13));
                if ("zoomin".equals(name)) {
                    g.draw(new Line2D.Double(13, 9, 13, 17));
                }
            }
            case "grid" -> {
                g.setColor(ink);
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                        g.fill(new Ellipse2D.Double(5 + 7 * i, 5 + 7 * j, 2.6, 2.6));
                    }
                }
            }
            case "labels" -> {
                g.setColor(new Color(0xF2C200));
                g.fill(new RoundRectangle2D.Double(4, 10, 24, 12, 6, 6));
                g.setColor(ink);
                g.setFont(ui(9f, true));
                g.drawString("if", 12, 19);
            }
            case "theme" -> {
                g.setColor(ink);
                g.draw(new Ellipse2D.Double(6, 6, 20, 20));
                g.fill(new Area(new Ellipse2D.Double(6, 6, 20, 20)) {{
                    subtract(new Area(new Rectangle2D.Double(16, 0, 20, 32)));
                }});
            }
            case "folder" -> {
                g.setColor(new Color(0x7F8C8D));
                g.fill(poly(3, 9, 12, 9, 15, 12, 29, 12, 29, 27, 3, 27));
            }
            case "cpp", "python", "julia" -> {
                final Color col = "cpp".equals(name) ? new Color(0x00599C) : "python".equals(name) ? new Color(0x3776AB) : new Color(0x9558B2);
                g.setColor(col);
                g.fill(new RoundRectangle2D.Double(3, 6, 26, 20, 6, 6));
                g.setColor(Color.WHITE);
                g.setFont(ui("cpp".equals(name) ? 11f : 12f, true));
                g.drawString("cpp".equals(name) ? "C++" : "python".equals(name) ? "Py" : "Jl", "cpp".equals(name) ? 5 : 9, 21);
            }
            case "include", "import", "using" -> {
                g.setColor("include".equals(name) ? new Color(0x00599C) : "import".equals(name) ? new Color(0x3776AB) : new Color(0x9558B2));
                g.fill(new RoundRectangle2D.Double(3, 5, 26, 22, 5, 5));
                g.setColor(Color.WHITE);
                g.setFont(ui(10f, true));
                g.drawString("include".equals(name) ? "#inc" : "import".equals(name) ? "imp" : "use", 5, 20);
            }
            case "events" -> {
                g.setColor(ink);
                for (int k = 0; k < 4; k++) {
                    g.draw(new Line2D.Double(5, 7 + 6 * k, 27, 7 + 6 * k));
                }
                g.setColor(BLUE);
                g.fill(new Ellipse2D.Double(20, 20, 9, 9));
            }
            case "tree" -> {
                g.setColor(ink);
                g.draw(new Line2D.Double(8, 6, 8, 26));
                for (int k = 0; k < 3; k++) {
                    g.draw(new Line2D.Double(8, 10 + 7 * k, 14, 10 + 7 * k));
                    g.setColor(BLUE);
                    g.fill(new RoundRectangle2D.Double(15, 7 + 7 * k, 12, 6, 2, 2));
                    g.setColor(ink);
                }
            }
            case "scode" -> {
                // a page of code, and the arrow that takes the graph there and back
                page(g, ink, 3, 3);
                g.setColor(new Color(0x7A4BA6));
                g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(9, 13, 6.5, 16));
                g.draw(new Line2D.Double(6.5, 16, 9, 19));
                g.draw(new Line2D.Double(14, 13, 16.5, 16));
                g.draw(new Line2D.Double(16.5, 16, 14, 19));
                g.setColor(BLUE);
                g.draw(new Line2D.Double(21, 24, 29, 24));
                g.draw(new Line2D.Double(26, 21, 29, 24));
                g.draw(new Line2D.Double(26, 27, 29, 24));
                g.draw(new Line2D.Double(29, 29, 21, 29));
                g.draw(new Line2D.Double(24, 26, 21, 29));
                g.draw(new Line2D.Double(24, 32, 21, 29));
            }
            case "rewrite" -> {
                // a page written again: a circle of arrows over it
                page(g, ink, 4, 4);
                g.setColor(BLUE);
                g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new java.awt.geom.Arc2D.Double(12, 12, 16, 16, 20, 280, java.awt.geom.Arc2D.OPEN));
                g.draw(new Line2D.Double(27.5, 17, 28, 22));
                g.draw(new Line2D.Double(28, 22, 23, 21));
            }
            case "close" -> {
                // a window, and the cross that closes it
                g.setColor(ink);
                g.draw(new RoundRectangle2D.Double(4, 6, 24, 20, 4, 4));
                g.draw(new Line2D.Double(4, 11, 28, 11));
                g.setColor(new Color(0xD93636));
                g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(12.5, 14.5, 19.5, 22.5));
                g.draw(new Line2D.Double(19.5, 14.5, 12.5, 22.5));
            }
            case "ghost" -> {
                // a cell, and the dashed one the network proposes after it
                g.setColor(BLUE);
                g.fill(new RoundRectangle2D.Double(3, 11, 9, 10, 3, 3));
                g.setColor(ink);
                g.draw(new Line2D.Double(12, 16, 17, 16));
                g.setColor(new Color(0x7A4BA6));
                g.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{3, 3}, 0));
                g.draw(new RoundRectangle2D.Double(18, 8, 11, 16, 4, 4));
            }
            case "impact" -> {
                // what feeds a cell, the cell, what depends on it
                g.setColor(ink);
                g.draw(new Line2D.Double(8, 16, 24, 16));
                g.setColor(new Color(0x22A9E6));
                g.fill(new java.awt.geom.Ellipse2D.Double(2, 11, 10, 10));
                g.setColor(new Color(0x18B418));
                g.fill(new java.awt.geom.Ellipse2D.Double(11, 10, 12, 12));
                g.setColor(new Color(0xE08A00));
                g.fill(new java.awt.geom.Ellipse2D.Double(21, 11, 10, 10));
            }
            case "spark" -> {
                // the assistant: a large four-pointed star and two small ones
                star(g, new Color(0x7A4BA6), 14, 17, 11);
                star(g, new Color(0x22A9E6), 26, 7, 5);
                star(g, new Color(0xE0A100), 26, 25, 4);
            }
            case "arrange" -> {
                // columns of cells joined by arrows
                g.setColor(BLUE);
                g.fill(new RoundRectangle2D.Double(3, 12, 8, 8, 2, 2));
                g.fill(new RoundRectangle2D.Double(21, 5, 8, 8, 2, 2));
                g.fill(new RoundRectangle2D.Double(21, 19, 8, 8, 2, 2));
                g.setColor(ink);
                g.draw(new Line2D.Double(11, 16, 21, 9));
                g.draw(new Line2D.Double(11, 16, 21, 23));
            }
            case "doctor" -> {
                // a shield with a cross: what is wrong, made right
                final Path2D s = new Path2D.Double();
                s.moveTo(16, 3);
                s.lineTo(27, 7);
                s.curveTo(27, 18, 22, 25, 16, 29);
                s.curveTo(10, 25, 5, 18, 5, 7);
                s.closePath();
                g.setColor(new Color(0x2E9E44));
                g.fill(s);
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(16, 10, 16, 21));
                g.draw(new Line2D.Double(10.5, 15.5, 21.5, 15.5));
            }
            case "explain" -> {
                // a page and a speech bubble
                page(g, ink, 4, 4);
                g.setColor(BLUE);
                g.fill(new RoundRectangle2D.Double(14, 14, 15, 11, 5, 5));
                final Path2D tail = new Path2D.Double();
                tail.moveTo(18, 24);
                tail.lineTo(16, 29);
                tail.lineTo(22, 24);
                tail.closePath();
                g.fill(tail);
                g.setColor(Color.WHITE);
                g.draw(new Line2D.Double(17.5, 18, 25.5, 18));
                g.draw(new Line2D.Double(17.5, 21.5, 23, 21.5));
            }
            default -> {
                g.setColor(ink);
                g.draw(new Ellipse2D.Double(6, 6, 20, 20));
            }
        }
    }

    private static void star(Graphics2D g, Color color, double cx, double cy, double r) {
        final Path2D p = new Path2D.Double();
        for (int k = 0; k < 8; k++) {
            final double a = Math.PI / 4 * k - Math.PI / 2;
            final double rr = k % 2 == 0 ? r : r * 0.32;
            final double x = cx + rr * Math.cos(a);
            final double y = cy + rr * Math.sin(a);
            if (k == 0) {
                p.moveTo(x, y);
            } else {
                p.lineTo(x, y);
            }
        }
        p.closePath();
        g.setColor(color);
        g.fill(p);
    }

    private static void page(Graphics2D g, Color color, double x, double y) {
        final Path2D p = new Path2D.Double();
        p.moveTo(x, y);
        p.lineTo(x + 12, y);
        p.lineTo(x + 18, y + 6);
        p.lineTo(x + 18, y + 22);
        p.lineTo(x, y + 22);
        p.closePath();
        g.setColor(dark ? new Color(0x3A3E45) : Color.WHITE);
        g.fill(p);
        g.setColor(color);
        g.draw(p);
    }

    private static void plus(Graphics2D g, double x, double y, double r) {
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(x - r, y, x + r, y));
        g.draw(new Line2D.Double(x, y - r, x, y + r));
    }
}
