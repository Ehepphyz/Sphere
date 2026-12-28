package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.g4editor.Icons;
import com.sphere.core.commands.components.g4editor.SphereCreo;
import com.sphere.fonts.FontLoader;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.Map;
import javax.swing.Icon;

/**
 * The icons of :sedit, drawn by code in the style of those of the detector editor: pages, figures, tables, and for all
 * that is a formula the formula itself, set small.
 */
final class SeditIcons {

    private SeditIcons() {
    }

    private static Color ink() {
        return SphereCreo.palette().text();
    }

    private static Color dim() {
        return SphereCreo.palette().textDim();
    }

    private static Color paper() {
        return SphereCreo.palette().dark() ? new Color(0xE9ECEF) : Color.WHITE;
    }

    /** Letters that fill the icon. */
    static Icon text(int s, String t, int style, Color c) {
        return Icons.of(s, g -> {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Font f = new Font(Font.SERIF, style, 17);
            FontMetrics m = g.getFontMetrics(f);
            final double k = Math.min(1, 18.0 / m.stringWidth(t));
            f = f.deriveFont((float) (17 * k));
            m = g.getFontMetrics(f);
            g.setFont(f);
            g.setColor(c == null ? ink() : c);
            g.drawString(t, (float) (10 - m.stringWidth(t) / 2.0), (float) (10 + (m.getAscent() - m.getDescent()) / 2.0));
        });
    }

    /** A formula, drawn as large as it can be. */
    static Icon formula(int s, String tex) {
        // laid out once: the ribbon and the menus paint their icons again and again
        final TexMath.Formula[] set = {null};
        return Icons.of(s, g -> {
            if (set[0] == null) {
                set[0] = TexMath.set(tex, 14, true, Map.of());
            }
            final TexMath.Formula f = set[0];
            final double k = Math.min(1.5, Math.min(18.5 / Math.max(1, f.width), 18.5 / Math.max(1, f.height + f.depth)));
            g.translate(10 - f.width * k / 2, 10 + (f.height - f.depth) * k / 2);
            g.scale(k, k);
            f.paint(g, 0, 0, ink());
        });
    }

    private static void page(Graphics2D g, double x, double y, double w, double h, int lines) {
        final Path2D.Double p = new Path2D.Double();
        p.moveTo(x, y);
        p.lineTo(x + w - 4, y);
        p.lineTo(x + w, y + 4);
        p.lineTo(x + w, y + h);
        p.lineTo(x, y + h);
        p.closePath();
        g.setColor(paper());
        g.fill(p);
        g.setColor(Icons.GRAY);
        g.setStroke(new BasicStroke(1f));
        g.draw(p);
        g.draw(new Line2D.Double(x + w - 4, y, x + w - 4, y + 4));
        g.draw(new Line2D.Double(x + w - 4, y + 4, x + w, y + 4));
        g.setColor(new Color(0x9AA4B0));
        for (int k = 0; k < lines; k++) {
            g.draw(new Line2D.Double(x + 2.5, y + 6.5 + 2.8 * k, x + w - (k == lines - 1 ? 6 : 2.5), y + 6.5 + 2.8 * k));
        }
    }

    private static void arrow(Graphics2D g, Color c, double x0, double y0, double x1, double y1, double size) {
        final double a = Math.atan2(y1 - y0, x1 - x0);
        g.setColor(c);
        g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(x0, y0, x1 - size * 0.6 * Math.cos(a), y1 - size * 0.6 * Math.sin(a)));
        final Path2D.Double p = new Path2D.Double();
        p.moveTo(x1, y1);
        p.lineTo(x1 - size * Math.cos(a - 0.5), y1 - size * Math.sin(a - 0.5));
        p.lineTo(x1 - size * Math.cos(a + 0.5), y1 - size * Math.sin(a + 0.5));
        p.closePath();
        g.fill(p);
    }

    private static void letters(Graphics2D g, String t, int style, double size, double cx, double cy, Color c) {
        final Font f = new Font(Font.SANS_SERIF, style, 10).deriveFont((float) size);
        final FontMetrics m = g.getFontMetrics(f);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(f);
        g.setColor(c);
        g.drawString(t, (float) (cx - m.stringWidth(t) / 2.0), (float) (cy + (m.getAscent() - m.getDescent()) / 2.0));
    }

    private static void picture(Graphics2D g, double x, double y, double w, double h) {
        g.setColor(paper());
        g.fill(new Rectangle2D.Double(x, y, w, h));
        g.setColor(Icons.BLUE);
        // a histogram with its points, rather than a landscape
        final double[] v = {0.25, 0.4, 0.6, 0.95, 0.55, 0.35, 0.2};
        for (int k = 0; k < v.length; k++) {
            final double b = (w - 2) / v.length;
            g.setColor(SphereCreo.alpha(Icons.BLUE, 150));
            g.fill(new Rectangle2D.Double(x + 1 + k * b, y + h - v[k] * (h - 2), b, v[k] * (h - 2)));
            g.setColor(Icons.RED);
            g.fill(new Ellipse2D.Double(x + 1 + (k + 0.5) * b - 0.9, y + h - v[k] * (h - 2) - 0.9, 1.8, 1.8));
        }
        g.setColor(Icons.GRAY);
        g.setStroke(new BasicStroke(1f));
        g.draw(new Rectangle2D.Double(x, y, w, h));
    }

    private static void grid(Graphics2D g, double x, double y, double w, double h, int rows, int columns) {
        g.setColor(paper());
        g.fill(new Rectangle2D.Double(x, y, w, h));
        g.setColor(SphereCreo.alpha(Icons.BLUE, 120));
        g.fill(new Rectangle2D.Double(x, y, w, h / rows));
        g.setColor(Icons.GRAY);
        g.setStroke(new BasicStroke(0.9f));
        for (int k = 0; k <= rows; k++) {
            g.draw(new Line2D.Double(x, y + k * h / rows, x + w, y + k * h / rows));
        }
        for (int k = 0; k <= columns; k++) {
            g.draw(new Line2D.Double(x + k * w / columns, y, x + k * w / columns, y + h));
        }
    }

    private static void lines(Graphics2D g, double x, double y, double w, int n, double gap) {
        g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int k = 0; k < n; k++) {
            g.draw(new Line2D.Double(x, y + k * gap, x + w, y + k * gap));
        }
    }

    /** An icon by its name. */
    static Icon of(int s, String name) {
        return switch (name) {
            case "bold" -> text(s, "B", Font.BOLD, null);
            case "italic" -> text(s, "I", Font.ITALIC, null);
            case "emph" -> text(s, "e", Font.ITALIC | Font.BOLD, Icons.BLUE);
            case "mono" -> Icons.of(s, g -> {
                g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 13));
                g.setColor(ink());
                g.drawString("Tt", 2, 15);
            });
            case "small" -> Icons.of(s, g -> {
                letters(g, "A", Font.PLAIN, 15, 7, 10, ink());
                letters(g, "A", Font.PLAIN, 9, 15.5, 12.5, Icons.BLUE);
            });
            case "section" -> text(s, "§", Font.BOLD, Icons.BLUE);
            case "bullets" -> Icons.of(s, g -> {
                g.setColor(Icons.BLUE);
                for (int k = 0; k < 3; k++) {
                    g.fill(new Ellipse2D.Double(2, 3 + 5.5 * k, 3, 3));
                }
                g.setColor(ink());
                lines(g, 8, 4.5, 10, 3, 5.5);
            });
            case "numbers" -> Icons.of(s, g -> {
                for (int k = 0; k < 3; k++) {
                    letters(g, String.valueOf(k + 1), Font.BOLD, 6.5, 3.5, 4.5 + 5.5 * k, Icons.BLUE);
                }
                g.setColor(ink());
                lines(g, 8, 4.5, 10, 3, 5.5);
            });
            case "terms" -> Icons.of(s, g -> {
                g.setColor(Icons.BLUE);
                g.setStroke(new BasicStroke(2.2f));
                g.draw(new Line2D.Double(2, 4.5, 8, 4.5));
                g.draw(new Line2D.Double(2, 12.5, 8, 12.5));
                g.setColor(ink());
                lines(g, 5, 8, 13, 1, 1);
                lines(g, 5, 16, 13, 1, 1);
            });
            case "quote" -> text(s, "”", Font.BOLD, Icons.BLUE);
            case "center" -> Icons.of(s, g -> {
                g.setColor(ink());
                lines(g, 3, 4, 14, 1, 1);
                lines(g, 6, 8, 8, 1, 1);
                lines(g, 3, 12, 14, 1, 1);
                lines(g, 6, 16, 8, 1, 1);
            });
            case "footnote" -> Icons.of(s, g -> {
                g.setColor(ink());
                lines(g, 2, 4, 12, 2, 4);
                letters(g, "1", Font.BOLD, 7, 16.5, 4, Icons.RED);
                g.setColor(dim());
                lines(g, 2, 13, 7, 1, 1);
                letters(g, "1", Font.BOLD, 6, 3, 17, Icons.RED);
                lines(g, 6, 17, 11, 1, 1);
            });
            case "figure" -> Icons.of(s, g -> {
                picture(g, 2, 2, 16, 12);
                g.setColor(dim());
                lines(g, 4, 17, 12, 1, 1);
            });
            case "table" -> Icons.of(s, g -> {
                g.setColor(dim());
                lines(g, 4, 2.5, 12, 1, 1);
                grid(g, 2, 5.5, 16, 12.5, 4, 3);
            });
            case "equation" -> s < 24 ? formula(s, "\\sum") : formula(s, "\\sum_i x_i");
            case "quantity" -> formula(s, "x\\pm\\sigma");
            case "listing" -> Icons.of(s, g -> {
                page(g, 2, 1.5, 16, 17, 0);
                letters(g, "{ }", Font.BOLD, 9, 10, 11, Icons.PURPLE);
            });
            case "algorithm" -> Icons.of(s, g -> {
                page(g, 2, 1.5, 16, 17, 0);
                g.setColor(Icons.PURPLE);
                lines(g, 5, 7, 8, 1, 1);
                lines(g, 8, 10.5, 7, 1, 1);
                lines(g, 8, 14, 5, 1, 1);
            });
            case "theorem" -> Icons.of(s, g -> {
                g.setColor(SphereCreo.alpha(Icons.TEAL, 70));
                g.fill(new Rectangle2D.Double(2, 3, 16, 14));
                g.setColor(Icons.TEAL);
                g.fill(new Rectangle2D.Double(2, 3, 2.4, 14));
                letters(g, "Th", Font.BOLD, 9, 11.5, 9.5, ink());
            });
            case "reference" -> Icons.of(s, g -> {
                letters(g, "(1)", Font.BOLD, 10, 8, 6, ink());
                arrow(g, Icons.BLUE, 4, 16, 17, 14, 5);
            });
            case "cite" -> Icons.of(s, g -> letters(g, "[1]", Font.BOLD, 13, 10, 10, Icons.BLUE));
            case "label" -> Icons.of(s, g -> {
                final Path2D.Double p = new Path2D.Double();
                p.moveTo(2, 10);
                p.lineTo(8, 4);
                p.lineTo(18, 4);
                p.lineTo(18, 16);
                p.lineTo(8, 16);
                p.closePath();
                g.setColor(SphereCreo.alpha(Icons.ORANGE, 210));
                g.fill(p);
                g.setColor(Icons.shade(Icons.ORANGE, 0.6));
                g.draw(p);
                g.setColor(paper());
                g.fill(new Ellipse2D.Double(6, 8.6, 2.8, 2.8));
            });
            case "link" -> Icons.of(s, g -> {
                g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(Icons.BLUE);
                g.rotate(-0.7, 10, 10);
                g.draw(new RoundRectangle2D.Double(1, 7, 9.5, 6, 6, 6));
                g.draw(new RoundRectangle2D.Double(9, 7, 9.5, 6, 6, 6));
            });
            case "input" -> Icons.of(s, g -> {
                page(g, 6, 1.5, 12, 15, 3);
                arrow(g, Icons.GREEN, 1, 14, 10, 14, 5);
            });
            case "feynman" -> Icons.of(s, g -> {
                g.setColor(ink());
                g.setStroke(new BasicStroke(1.4f));
                g.draw(new Line2D.Double(2, 3, 6, 10));
                g.draw(new Line2D.Double(2, 17, 6, 10));
                g.draw(new Line2D.Double(14, 10, 18, 3));
                g.draw(new Line2D.Double(14, 10, 18, 17));
                g.setColor(Icons.RED);
                final Path2D.Double w = new Path2D.Double();
                w.moveTo(6, 10);
                for (int k = 0; k < 4; k++) {
                    w.quadTo(7 + 2 * k, k % 2 == 0 ? 6.5 : 13.5, 8 + 2 * k, 10);
                }
                g.draw(w);
                g.setColor(ink());
                g.fill(new Ellipse2D.Double(5, 9, 2, 2));
                g.fill(new Ellipse2D.Double(13, 9, 2, 2));
            });
            case "columns" -> Icons.of(s, g -> {
                g.setColor(ink());
                lines(g, 2, 4, 6.5, 4, 4);
                lines(g, 11.5, 4, 6.5, 4, 4);
            });
            case "slide" -> Icons.of(s, g -> {
                g.setColor(paper());
                g.fill(new Rectangle2D.Double(2, 4, 16, 12));
                g.setColor(Icons.BLUE);
                g.fill(new Rectangle2D.Double(2, 4, 16, 3));
                g.setColor(Icons.GRAY);
                g.setStroke(new BasicStroke(1f));
                g.draw(new Rectangle2D.Double(2, 4, 16, 12));
                lines(g, 5, 10, 8, 2, 3);
            });
            case "letter" -> Icons.of(s, g -> {
                g.setColor(paper());
                g.fill(new Rectangle2D.Double(2, 5, 16, 11));
                g.setColor(Icons.GRAY);
                g.draw(new Rectangle2D.Double(2, 5, 16, 11));
                g.draw(new Line2D.Double(2, 5, 10, 11.5));
                g.draw(new Line2D.Double(18, 5, 10, 11.5));
            });
            case "paper" -> Icons.of(s, g -> page(g, 3, 1.5, 14, 17, 4));
            case "book" -> Icons.of(s, g -> {
                g.setColor(Icons.shade(Icons.RED, 0.85));
                g.fill(new RoundRectangle2D.Double(3, 2, 14, 16, 2, 2));
                g.setColor(paper());
                g.fill(new Rectangle2D.Double(5.5, 3.5, 10, 13));
                g.setColor(new Color(0x9AA4B0));
                lines(g, 7.5, 7, 6, 3, 3);
            });
            case "markdown" -> Icons.of(s, g -> {
                g.setColor(ink());
                g.setStroke(new BasicStroke(1.2f));
                g.draw(new RoundRectangle2D.Double(1.5, 4.5, 17, 11, 3, 3));
                letters(g, "M↓", Font.BOLD, 8.5, 10, 10, ink());
            });
            case "gear" -> Icons.of(s, g -> {
                g.setColor(Icons.GRAY);
                g.setStroke(new BasicStroke(2.6f));
                for (int k = 0; k < 4; k++) {
                    final double a = k * Math.PI / 4;
                    g.draw(new Line2D.Double(10 - 7.5 * Math.cos(a), 10 - 7.5 * Math.sin(a), 10 + 7.5 * Math.cos(a), 10 + 7.5 * Math.sin(a)));
                }
                g.fill(new Ellipse2D.Double(4.5, 4.5, 11, 11));
                g.setColor(SphereCreo.palette().ribbonTop());
                g.fill(new Ellipse2D.Double(7.6, 7.6, 4.8, 4.8));
            });
            case "references" -> Icons.of(s, g -> {
                final Color[] c = {Icons.BLUE, Icons.GREEN, Icons.ORANGE};
                for (int k = 0; k < 3; k++) {
                    g.setColor(c[k]);
                    g.fill(new Rectangle2D.Double(3 + 4.8 * k, 3 + k, 4, 14 - k));
                    g.setColor(Icons.shade(c[k], 0.6));
                    g.setStroke(new BasicStroke(0.9f));
                    g.draw(new Rectangle2D.Double(3 + 4.8 * k, 3 + k, 4, 14 - k));
                }
            });
            case "suppressed" -> Icons.of(s, g -> {
                g.setColor(dim());
                g.fill(new Rectangle2D.Double(6, 6, 8, 8));
            });
            case "typeset" -> Icons.of(s, g -> {
                page(g, 1.5, 1.5, 13, 16, 4);
                final Path2D.Double p = new Path2D.Double();
                p.moveTo(9.5, 8);
                p.lineTo(19, 13.2);
                p.lineTo(9.5, 18.5);
                p.closePath();
                g.setColor(Icons.GREEN);
                g.fill(p);
                g.setColor(Icons.shade(Icons.GREEN, 0.6));
                g.setStroke(new BasicStroke(1f));
                g.draw(p);
            });
            case "stop" -> Icons.of(s, g -> {
                g.setColor(Icons.RED);
                g.fill(new RoundRectangle2D.Double(4, 4, 12, 12, 2, 2));
            });
            case "live" -> Icons.of(s, g -> {
                page(g, 1.5, 1.5, 13, 16, 4);
                g.setColor(Icons.GREEN);
                g.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                final Path2D.Double p = new Path2D.Double();
                p.moveTo(6, 13);
                p.lineTo(9, 13);
                p.lineTo(11, 8);
                p.lineTo(13.5, 17);
                p.lineTo(15.5, 13);
                p.lineTo(18.5, 13);
                g.draw(p);
            });
            case "only" -> Icons.of(s, g -> {
                page(g, 3, 1.5, 14, 17, 0);
                g.setColor(SphereCreo.alpha(Icons.GREEN, 120));
                g.fill(new Rectangle2D.Double(4, 7.5, 12, 5.5));
                g.setColor(new Color(0x9AA4B0));
                lines(g, 5.5, 5.5, 7, 1, 1);
                lines(g, 5.5, 15.8, 8, 1, 1);
                g.setColor(Icons.shade(Icons.GREEN, 0.6));
                lines(g, 5.5, 9, 9, 2, 2.6);
            });
            case "topdf" -> Icons.of(s, g -> {
                g.setColor(ink());
                lines(g, 1.5, 5, 6, 4, 3.4);
                page(g, 11, 3, 8, 14, 0);
                arrow(g, Icons.BLUE, 7, 10, 15.5, 10, 5);
            });
            case "pdf" -> Icons.of(s, g -> {
                page(g, 3, 1.5, 14, 17, 0);
                g.setColor(Icons.RED);
                g.fill(new Rectangle2D.Double(1, 9, 14.5, 6.5));
                letters(g, "PDF", Font.BOLD, 6, 8.2, 12.3, Color.WHITE);
            });
            case "log" -> Icons.of(s, g -> {
                page(g, 3, 1.5, 14, 17, 4);
                g.setColor(Icons.ORANGE);
                g.fill(new Ellipse2D.Double(11, 11, 7.5, 7.5));
                letters(g, "!", Font.BOLD, 7, 14.8, 14.8, Color.WHITE);
            });
            case "wand" -> Icons.of(s, g -> {
                g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(Icons.PURPLE);
                g.draw(new Line2D.Double(3, 17, 11.5, 8.5));
                g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(Icons.ORANGE);
                for (int k = 0; k < 4; k++) {
                    final double a = k * Math.PI / 4;
                    g.draw(new Line2D.Double(14 - 3.8 * Math.cos(a), 6 - 3.8 * Math.sin(a), 14 + 3.8 * Math.cos(a), 6 + 3.8 * Math.sin(a)));
                }
            });
            case "todo" -> Icons.of(s, g -> {
                g.setColor(new Color(0xF6D862));
                g.fill(new Rectangle2D.Double(3, 3, 14, 14));
                g.setColor(new Color(0x9A8126));
                g.setStroke(new BasicStroke(1f));
                g.draw(new Rectangle2D.Double(3, 3, 14, 14));
                lines(g, 5.5, 7, 9, 3, 3);
            });
            case "words" -> Icons.of(s, g -> letters(g, "123", Font.BOLD, 10, 10, 10, ink()));
            case "wrap" -> Icons.of(s, g -> {
                g.setColor(ink());
                lines(g, 2, 4, 16, 1, 1);
                g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(2, 10, 14, 10));
                g.draw(new Arc2D.Double(11, 10, 6, 5, -90, 180, Arc2D.OPEN));
                arrow(g, Icons.BLUE, 14, 15, 8, 15, 4.5);
                g.setColor(ink());
                lines(g, 2, 15, 3, 1, 1);
            });
            case "focus" -> Icons.of(s, g -> {
                g.setColor(SphereCreo.alpha(ink(), 70));
                lines(g, 3, 3, 14, 1, 1);
                lines(g, 3, 17, 14, 1, 1);
                g.setColor(ink());
                lines(g, 3, 7.5, 14, 3, 2.6);
            });
            case "preview" -> Icons.of(s, g -> {
                g.setColor(ink());
                lines(g, 2, 3.5, 16, 1, 1);
                g.setColor(paper());
                g.fill(new RoundRectangle2D.Double(2, 7, 16, 11, 3, 3));
                g.setColor(Icons.BLUE);
                g.setStroke(new BasicStroke(1.2f));
                g.draw(new RoundRectangle2D.Double(2, 7, 16, 11, 3, 3));
                letters(g, "∫", Font.PLAIN, 10, 10, 12.5, new Color(0x2B3542));
            });
            case "find" -> Icons.of(s, g -> {
                g.setColor(ink());
                g.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Ellipse2D.Double(3, 3, 9.5, 9.5));
                g.draw(new Line2D.Double(11.5, 11.5, 17, 17));
            });
            case "comment" -> Icons.of(s, g -> letters(g, "%", Font.BOLD, 15, 10, 10, Icons.GREEN));
            case "cut" -> Icons.of(s, g -> {
                g.setColor(ink());
                g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(5, 2, 12.5, 13));
                g.draw(new Line2D.Double(15, 2, 7.5, 13));
                g.setColor(Icons.BLUE);
                g.draw(new Ellipse2D.Double(3.5, 12.5, 5, 5));
                g.draw(new Ellipse2D.Double(11.5, 12.5, 5, 5));
            });
            case "package" -> Icons.box(s, Icons.ORANGE);
            case "library" -> Icons.of(s, g -> {
                g.setColor(paper());
                g.fill(new RoundRectangle2D.Double(1.5, 2, 17, 16, 3, 3));
                g.setColor(Icons.BLUE);
                g.setStroke(new BasicStroke(1.2f));
                g.draw(new RoundRectangle2D.Double(1.5, 2, 17, 16, 3, 3));
                letters(g, "μ", Font.ITALIC, 10, 6.5, 9, new Color(0x2B3542));
                letters(g, "σ", Font.ITALIC, 10, 13.5, 9, new Color(0x2B3542));
            });
            case "up", "down" -> Icons.of(s, g -> {
                final boolean up = name.equals("up");
                arrow(g, Icons.BLUE, 10, up ? 17 : 3, 10, up ? 3 : 17, 6);
            });
            case "promote", "demote" -> Icons.of(s, g -> {
                final boolean left = name.equals("promote");
                g.setColor(ink());
                lines(g, left ? 2 : 8, 4, 10, 1, 1);
                lines(g, left ? 8 : 12, 16, left ? 10 : 6, 1, 1);
                arrow(g, Icons.BLUE, left ? 16 : 4, 10, left ? 4 : 16, 10, 5);
            });
            default -> Icons.dot(s, Icons.GRAY);
        };
    }

    /** The icon of a thing of the document. */
    static Icon sort(int s, TexModel.Sort sort) {
        return of(s, switch (sort) {
            case ROOT -> "paper";
            case PREAMBLE -> "gear";
            case ABSTRACT -> "quote";
            case SECTION -> "section";
            case FIGURE -> "figure";
            case TABLE -> "table";
            case EQUATION -> "equation";
            case THEOREM -> "theorem";
            case LISTING -> "listing";
            case ALGORITHM -> "algorithm";
            case SLIDE -> "slide";
            case INPUT -> "input";
            case REFERENCES -> "references";
            case SUPPRESSED -> "suppressed";
        });
    }

    static Font font(int style, int size) {
        return FontLoader.getGlobalFont(style, size);
    }
}
