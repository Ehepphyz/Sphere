package com.sphere.core.snn.graph;

import com.sphere.core.snn.feynman.FeynDiagram.Style;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import javax.swing.Icon;

/**
 * The icons of the Feynman studio, drawn as Creo draws its own: on a grid of 32 by 32, in a few clear colors, at any
 * size. Each kind of line has its color, the same everywhere in the studio (its button, its menu, its legend): a fermion
 * blue, a photon orange, a W or a Z red, a gluon green, a scalar violet, a ghost grey.
 */
final class FeynIcons {

    private FeynIcons() {
    }

    static final Color FERMION = new Color(0x2C7BD6);
    static final Color PHOTON = new Color(0xE08A00);
    static final Color BOSON = new Color(0xD0453A);
    static final Color GLUON = new Color(0x2E9E44);
    static final Color SCALAR = new Color(0x7A4BA6);
    static final Color GHOST = new Color(0x7F8C8D);
    static final Color MAJORANA = new Color(0x138D90);
    private static final Color PDF = new Color(0xD93636);

    private static Color ink() {
        return CreoLook.dark ? new Color(0xD5DAE0) : new Color(0x3B4552);
    }

    /** The color a line of this style is shown in (its button, its legend). */
    static Color color(Style s) {
        return switch (s) {
            case FERMION -> FERMION;
            case PHOTON -> PHOTON;
            case BOSON -> BOSON;
            case GLUON -> GLUON;
            case SCALAR, CHARGED_SCALAR -> SCALAR;
            case GHOST -> GHOST;
            case MAJORANA -> MAJORANA;
            case DOUBLE, PLAIN -> ink();
        };
    }

    /** A line of a style, from the lower left to the upper right, as the diagram draws it. */
    static Icon style(Style s, int size) {
        return CreoLook.icon(size, g -> line(g, s, 4, 26, 28, 6, true));
    }

    /** A line of a style, flat: what a menu shows beside a particle's name. */
    static Icon flat(Style s, boolean anti, int size) {
        return CreoLook.icon(size, g -> {
            if (anti) {
                line(g, s, 28, 16, 4, 16, true);
            } else {
                line(g, s, 4, 16, 28, 16, true);
            }
        });
    }

    /** A vertex's mark. */
    static Icon marker(String m, int size) {
        return CreoLook.icon(size, g -> {
            g.setStroke(new BasicStroke(1.6f));
            g.setColor(ink());
            g.draw(new Line2D.Double(2, 16, 9, 16));
            g.draw(new Line2D.Double(23, 16, 30, 16));
            mark(g, m, 16, 16, 7);
        });
    }

    private static void mark(Graphics2D g, String m, double cx, double cy, double r) {
        final Color ink = ink();
        final Ellipse2D c = new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r);
        switch (m) {
            case "dot" -> {
                g.setColor(ink);
                g.fill(new Ellipse2D.Double(cx - r * 0.55, cy - r * 0.55, r * 1.1, r * 1.1));
            }
            case "empty" -> {
                g.setColor(CreoLook.dark ? new Color(0x2E3136) : Color.WHITE);
                g.fill(c);
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.8f));
                g.draw(c);
            }
            case "square" -> {
                g.setColor(ink);
                g.fill(new Rectangle2D.Double(cx - r * 0.75, cy - r * 0.75, r * 1.5, r * 1.5));
            }
            case "cross" -> {
                g.setColor(CreoLook.dark ? new Color(0x2E3136) : Color.WHITE);
                g.fill(c);
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.8f));
                g.draw(c);
                final double k = r * 0.7071;
                g.draw(new Line2D.Double(cx - k, cy - k, cx + k, cy + k));
                g.draw(new Line2D.Double(cx - k, cy + k, cx + k, cy - k));
            }
            case "blob" -> {
                g.setColor(new Color(0xD9D9D9));
                g.fill(c);
                final java.awt.Shape old = g.getClip();
                g.clip(c);
                g.setColor(new Color(0x555555));
                g.setStroke(new BasicStroke(1.2f));
                for (double k = -2 * r; k < 2 * r; k += 3.2) {
                    g.draw(new Line2D.Double(cx + k - r, cy + r, cx + k + r, cy - r));
                }
                g.setClip(old);
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.8f));
                g.draw(c);
            }
            default -> {
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.6f));
                g.draw(new Line2D.Double(cx - r, cy, cx + r, cy));
            }
        }
    }

    /** A line drawn from (x0, y0) to (x1, y1) in its style, its arrow (if it has one) at its middle. */
    static void line(Graphics2D g, Style s, double x0, double y0, double x1, double y1, boolean arrow) {
        line(g, s, x0, y0, x1, y1, arrow, color(s));
    }

    /** The color of a style on white paper, whatever the window's theme: its own, or dark ink for the plain ones. */
    static Color onPaper(Style s) {
        return s == Style.DOUBLE || s == Style.PLAIN ? new Color(0x3B4552) : color(s);
    }

    /** A line of a style in a color of one's own (on the paper, say). */
    static void line(Graphics2D g, Style s, double x0, double y0, double x1, double y1, boolean arrow, Color col) {
        final double dx = x1 - x0;
        final double dy = y1 - y0;
        final double len = Math.hypot(dx, dy);
        final double ux = dx / len;
        final double uy = dy / len;
        final double nx = -uy;
        final double ny = ux;
        g.setColor(col);
        switch (s) {
            case PHOTON, BOSON -> {
                final int half = s == Style.PHOTON ? 8 : 6;
                final double amp = s == Style.PHOTON ? 2.6 : 3.2;
                final Path2D p = new Path2D.Double();
                for (int i = 0; i <= 64; i++) {
                    final double t = i / 64.0;
                    final double a = amp * Math.sin(Math.PI * half * t);
                    final double x = x0 + dx * t + nx * a;
                    final double y = y0 + dy * t + ny * a;
                    if (i == 0) {
                        p.moveTo(x, y);
                    } else {
                        p.lineTo(x, y);
                    }
                }
                g.setStroke(new BasicStroke(s == Style.BOSON ? 2.2f : 1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(p);
            }
            case GLUON -> {
                final int loops = 5;
                final double r = 3.4;
                final double step = (len - 2 * 0.6) / loops;
                final Path2D p = new Path2D.Double();
                for (int i = 0; i <= 160; i++) {
                    final double t = i / 160.0 * loops * 2 * Math.PI;
                    final double along = 0.6 + step * t / (2 * Math.PI) - r * 0.55 * Math.sin(t);
                    final double side = r * (1 - Math.cos(t)) * 0.5 * 1.6;
                    final double x = x0 + ux * along + nx * side;
                    final double y = y0 + uy * along + ny * side;
                    if (i == 0) {
                        p.moveTo(x, y);
                    } else {
                        p.lineTo(x, y);
                    }
                }
                g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(p);
            }
            case SCALAR, CHARGED_SCALAR -> {
                g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1, new float[]{4.2f, 2.8f}, 0));
                g.draw(new Line2D.Double(x0, y0, x1, y1));
            }
            case GHOST -> {
                g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{0.1f, 3.6f}, 0));
                g.draw(new Line2D.Double(x0, y0, x1, y1));
            }
            case DOUBLE -> {
                g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(x0 + nx * 1.8, y0 + ny * 1.8, x1 + nx * 1.8, y1 + ny * 1.8));
                g.draw(new Line2D.Double(x0 - nx * 1.8, y0 - ny * 1.8, x1 - nx * 1.8, y1 - ny * 1.8));
            }
            case MAJORANA -> {
                g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(x0, y0, x1, y1));
                // the Majorana mark: an arrowhead each way, meeting at the middle
                head(g, (x0 + x1) / 2 - ux * 3, (y0 + y1) / 2 - uy * 3, -ux, -uy, 4.5);
                head(g, (x0 + x1) / 2 + ux * 3, (y0 + y1) / 2 + uy * 3, ux, uy, 4.5);
                return;
            }
            default -> {
                g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(x0, y0, x1, y1));
            }
        }
        if (arrow && s.defaultArrow() != 0) {
            head(g, (x0 + x1) / 2 + ux * 3.2, (y0 + y1) / 2 + uy * 3.2, ux, uy, 6);
        }
    }

    /** An arrowhead whose tip is at (x, y), pointing along (ux, uy). */
    private static void head(Graphics2D g, double x, double y, double ux, double uy, double size) {
        final double bx = x - ux * size;
        final double by = y - uy * size;
        final double w = size * 0.42;
        final Path2D p = new Path2D.Double();
        p.moveTo(x, y);
        p.lineTo(bx - uy * w, by + ux * w);
        p.lineTo(bx + uy * w, by - ux * w);
        p.closePath();
        g.fill(p);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The commands
    // ------------------------------------------------------------------------------------------------------------------

    static Icon of(String name, int size) {
        return CreoLook.icon(size, g -> draw(name, g));
    }

    /** The studio's mark: electrons coming in, a photon, muons going out. */
    private static void logo(Graphics2D g, double x, double y, double s) {
        final Graphics2D k = (Graphics2D) g.create();
        k.translate(x, y);
        k.scale(s, s);
        line(k, Style.FERMION, 2, 4, 10, 16, true);
        line(k, Style.FERMION, 10, 16, 2, 28, true);
        line(k, Style.PHOTON, 10, 16, 22, 16, false);
        line(k, Style.FERMION, 30, 4, 22, 16, true);
        line(k, Style.FERMION, 22, 16, 30, 28, true);
        k.setColor(ink());
        k.fill(new Ellipse2D.Double(8.2, 14.2, 3.6, 3.6));
        k.fill(new Ellipse2D.Double(20.2, 14.2, 3.6, 3.6));
        k.dispose();
    }

    /** A sheet of paper with a band of color and its format's name. */
    private static void sheet(Graphics2D g, Color band, String word) {
        final Path2D p = new Path2D.Double();
        p.moveTo(6, 2);
        p.lineTo(20, 2);
        p.lineTo(27, 9);
        p.lineTo(27, 30);
        p.lineTo(6, 30);
        p.closePath();
        g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
        g.fill(p);
        g.setColor(ink());
        g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(p);
        g.draw(new Line2D.Double(20, 2, 20, 9));
        g.draw(new Line2D.Double(20, 9, 27, 9));
        if (band != null) {
            g.setColor(band);
            g.fill(new RoundRectangle2D.Double(2, 17, 24, 11, 3, 3));
            g.setColor(Color.WHITE);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, word.length() > 3 ? 7 : 8));
            final int w = g.getFontMetrics().stringWidth(word);
            g.drawString(word, 14 - w / 2f, 25.5f);
        }
    }

    private static void draw(String name, Graphics2D g) {
        final Color ink = ink();
        g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (name) {
            case "logo" -> logo(g, 0, 0, 1);
            case "studio" -> {
                g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
                g.fill(new RoundRectangle2D.Double(1, 3, 30, 26, 5, 5));
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.4f));
                g.draw(new RoundRectangle2D.Double(1, 3, 30, 26, 5, 5));
                logo(g, 4, 6, 0.75);
            }
            case "select" -> {
                final Path2D p = new Path2D.Double();
                p.moveTo(9, 4);
                p.lineTo(9, 26);
                p.lineTo(14.5, 20.5);
                p.lineTo(18.5, 29);
                p.lineTo(22, 27.4);
                p.lineTo(18, 19);
                p.lineTo(25.5, 19);
                p.closePath();
                g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
                g.fill(p);
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(p);
            }
            case "vertex" -> {
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.6f));
                g.draw(new Line2D.Double(3, 27, 13, 17));
                g.draw(new Line2D.Double(13, 17, 3, 7));
                g.draw(new Line2D.Double(13, 17, 22, 17));
                g.setColor(CreoLook.preselected());
                g.fill(new Ellipse2D.Double(9, 13, 8, 8));
                g.setColor(CreoLook.good());
                g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(25, 3, 25, 13));
                g.draw(new Line2D.Double(20, 8, 30, 8));
            }
            case "generate" -> {
                // a process read, its diagrams found: the mark, and the assistant's sparks
                logo(g, 0, 6, 0.78);
                star(g, new Color(0x7A4BA6), 25, 8, 7);
                star(g, new Color(0x22A9E6), 15, 4, 3.4);
            }
            case "templates" -> {
                for (int k = 0; k < 4; k++) {
                    final double x = 2 + (k % 2) * 15;
                    final double y = 2 + (k / 2) * 15;
                    g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
                    g.fill(new RoundRectangle2D.Double(x, y, 13, 13, 3, 3));
                    g.setColor(CreoLook.line());
                    g.setStroke(new BasicStroke(1f));
                    g.draw(new RoundRectangle2D.Double(x, y, 13, 13, 3, 3));
                    final Graphics2D m = (Graphics2D) g.create();
                    m.translate(x + 0.5, y + 0.5);
                    m.scale(0.38, 0.38);
                    switch (k) {
                        case 0 -> {
                            line(m, Style.FERMION, 3, 5, 12, 16, false);
                            line(m, Style.FERMION, 12, 16, 3, 27, false);
                            line(m, Style.PHOTON, 12, 16, 22, 16, false);
                            line(m, Style.FERMION, 29, 5, 22, 16, false);
                            line(m, Style.FERMION, 22, 16, 29, 27, false);
                        }
                        case 1 -> {
                            line(m, Style.FERMION, 3, 6, 16, 6, false);
                            line(m, Style.FERMION, 16, 6, 29, 6, false);
                            line(m, Style.GLUON, 16, 6, 16, 26, false);
                            line(m, Style.FERMION, 3, 26, 16, 26, false);
                            line(m, Style.FERMION, 16, 26, 29, 26, false);
                        }
                        case 2 -> {
                            line(m, Style.BOSON, 3, 16, 10, 16, false);
                            line(m, Style.BOSON, 22, 16, 29, 16, false);
                            m.setColor(FERMION);
                            m.setStroke(new BasicStroke(2.6f));
                            m.draw(new Ellipse2D.Double(10, 10, 12, 12));
                        }
                        default -> {
                            line(m, Style.GLUON, 3, 5, 13, 16, false);
                            line(m, Style.GLUON, 3, 27, 13, 16, false);
                            line(m, Style.SCALAR, 13, 16, 29, 16, false);
                        }
                    }
                    m.dispose();
                }
            }
            case "check" -> {
                final Path2D p = new Path2D.Double();
                p.moveTo(16, 2);
                p.lineTo(28, 7);
                p.curveTo(28, 19, 23, 26, 16, 30);
                p.curveTo(9, 26, 4, 19, 4, 7);
                p.closePath();
                g.setPaint(new GradientPaint(0, 2, new Color(0x5BC46A), 0, 30, new Color(0x2E9E44)));
                g.fill(p);
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                final Path2D tick = new Path2D.Double();
                tick.moveTo(10, 16);
                tick.lineTo(14.5, 21);
                tick.lineTo(22, 11);
                g.draw(tick);
            }
            case "complete" -> {
                // a vertex two lines meet at, and the third the model offers, dashed
                line(g, Style.FERMION, 3, 28, 14, 17, true);
                line(g, Style.FERMION, 14, 17, 3, 6, true);
                g.setColor(CreoLook.preselected());
                g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{3, 3}, 0));
                g.draw(new Line2D.Double(14, 17, 27, 17));
                g.setColor(ink);
                g.fill(new Ellipse2D.Double(11.5, 14.5, 5, 5));
                star(g, new Color(0x7A4BA6), 26, 7, 6);
            }
            case "momentum" -> {
                line(g, Style.PLAIN, 3, 23, 29, 23, false);
                g.setColor(CreoLook.accent());
                g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(7, 15, 23, 15));
                head(g, 27, 15, 1, 0, 6);
                g.setFont(new Font(Font.SERIF, Font.ITALIC | Font.BOLD, 13));
                g.drawString("p", 12, 11);
            }
            case "labels" -> {
                g.setColor(ink);
                g.setFont(new Font(Font.SERIF, Font.ITALIC, 22));
                g.drawString("γ", 3, 22);
                g.setFont(new Font(Font.SERIF, Font.ITALIC, 15));
                g.drawString("e", 17, 25);
                g.setFont(new Font(Font.SERIF, Font.PLAIN, 11));
                g.drawString("−", 24, 16);
            }
            case "flip" -> {
                line(g, Style.FERMION, 3, 11, 29, 11, true);
                g.setColor(CreoLook.accent());
                g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(5, 23, 27, 23));
                head(g, 3, 23, -1, 0, 6);
            }
            case "bend" -> {
                g.setColor(FERMION);
                g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                final Path2D p = new Path2D.Double();
                p.moveTo(3, 26);
                p.quadTo(16, 0, 29, 26);
                g.draw(p);
                g.setColor(CreoLook.preselected());
                g.fill(new Rectangle2D.Double(13, 10, 6, 6));
                g.setColor(ink);
                g.setStroke(new BasicStroke(1f));
                g.draw(new Rectangle2D.Double(13, 10, 6, 6));
            }
            case "straighten" -> {
                g.setColor(CreoLook.line());
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{2.5f, 2.5f}, 0));
                final Path2D p = new Path2D.Double();
                p.moveTo(3, 22);
                p.quadTo(16, 0, 29, 22);
                g.draw(p);
                g.setColor(FERMION);
                g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(3, 22, 29, 22));
            }
            case "arrange" -> {
                g.setColor(CreoLook.line());
                g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{2, 2}, 0));
                g.draw(new Line2D.Double(16, 2, 16, 30));
                line(g, Style.FERMION, 3, 5, 11, 16, false);
                line(g, Style.FERMION, 11, 16, 3, 27, false);
                line(g, Style.PHOTON, 11, 16, 21, 16, false);
                line(g, Style.FERMION, 29, 5, 21, 16, false);
                line(g, Style.FERMION, 21, 16, 29, 27, false);
                star(g, new Color(0x7A4BA6), 26, 27, 5);
            }
            case "spread" -> {
                g.setColor(GLUON);
                g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                final Path2D a = new Path2D.Double();
                a.moveTo(4, 16);
                a.quadTo(16, 2, 28, 16);
                g.draw(a);
                g.setColor(FERMION);
                final Path2D b = new Path2D.Double();
                b.moveTo(4, 16);
                b.quadTo(16, 30, 28, 16);
                g.draw(b);
                g.setColor(ink);
                g.fill(new Ellipse2D.Double(1.5, 13.5, 5, 5));
                g.fill(new Ellipse2D.Double(25.5, 13.5, 5, 5));
            }
            case "mirrorx", "mirrory" -> {
                final boolean x = "mirrorx".equals(name);
                final Graphics2D m = (Graphics2D) g.create();
                if (!x) {
                    m.rotate(Math.PI / 2, 16, 16);
                }
                m.setColor(CreoLook.line());
                m.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{2, 2}, 0));
                m.draw(new Line2D.Double(16, 2, 16, 30));
                m.setColor(FERMION);
                m.fill(poly(13, 8, 13, 24, 3, 24));
                m.setColor(CreoLook.tint(FERMION, 0.45f));
                m.fill(poly(19, 8, 19, 24, 29, 24));
                m.dispose();
            }
            case "rotate" -> {
                g.setColor(CreoLook.accent());
                g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new java.awt.geom.Arc2D.Double(5, 5, 22, 22, 90, 270, java.awt.geom.Arc2D.OPEN));
                head(g, 16, 5, 1, 0, 7);
                g.setColor(ink);
                g.fill(new Ellipse2D.Double(13, 13, 6, 6));
            }
            case "pdf" -> sheet(g, PDF, "PDF");
            case "svg" -> sheet(g, new Color(0xE67E22), "SVG");
            case "tikz" -> sheet(g, new Color(0x3C8D40), "TikZ");
            case "feyn" -> {
                sheet(g, null, "");
                logo(g, 8, 9, 0.55);
            }
            case "png" -> {
                sheet(g, null, "");
                g.setColor(new Color(0x7FB6E8));
                g.fill(new Rectangle2D.Double(8.5, 13, 16, 13));
                g.setColor(new Color(0x2E9E44));
                g.fill(poly(8.5, 26, 14, 18, 18, 23, 21, 20, 24.5, 26));
                g.setColor(new Color(0xF2C200));
                g.fill(new Ellipse2D.Double(18.5, 14.5, 4, 4));
            }
            case "sheet" -> {
                sheet(g, null, "");
                for (int k = 0; k < 4; k++) {
                    final double x = 9 + (k % 2) * 8;
                    final double y = 12 + (k / 2) * 8;
                    g.setColor(k % 2 == 0 ? FERMION : PDF);
                    g.setStroke(new BasicStroke(1.2f));
                    g.draw(new Rectangle2D.Double(x, y, 6, 6));
                    g.draw(new Line2D.Double(x + 1, y + 5, x + 5, y + 1));
                }
            }
            case "copy" -> {
                for (int k = 1; k >= 0; k--) {
                    final double o = k * 6;
                    g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
                    g.fill(new RoundRectangle2D.Double(4 + o, 4 + o, 17, 20, 3, 3));
                    g.setColor(ink);
                    g.setStroke(new BasicStroke(1.5f));
                    g.draw(new RoundRectangle2D.Double(4 + o, 4 + o, 17, 20, 3, 3));
                }
                logo(g, 11, 12, 0.42);
            }
            case "plots" -> {
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.6f));
                g.draw(new Line2D.Double(4, 3, 4, 28));
                g.draw(new Line2D.Double(4, 28, 30, 28));
                final double[] h = {6, 12, 19, 15, 9, 4};
                for (int k = 0; k < h.length; k++) {
                    g.setColor(new Color(0x2C7BD6));
                    g.fill(new Rectangle2D.Double(6 + k * 4, 27 - h[k], 3.4, h[k]));
                }
                logo(g, 15, 1, 0.45);
            }
            case "root" -> {
                g.setPaint(new GradientPaint(0, 6, new Color(0x3F7CC0), 0, 26, new Color(0x16457E)));
                g.fill(new RoundRectangle2D.Double(1, 6, 30, 20, 6, 6));
                g.setColor(Color.WHITE);
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 9));
                final int w = g.getFontMetrics().stringWidth("ROOT");
                g.drawString("ROOT", 16 - w / 2f, 19.5f);
            }
            case "graph" -> {
                // a cell of the network holding a diagram, and the plus of an insertion
                final Path2D d = new Path2D.Double();
                d.moveTo(2, 5);
                d.lineTo(26, 5);
                d.lineTo(26, 24);
                d.curveTo(20, 21, 9, 28, 2, 24);
                d.closePath();
                g.setPaint(new GradientPaint(0, 5, Color.WHITE, 0, 26, CreoLook.tint(new Color(0x2C7BD6), 0.35f)));
                g.fill(d);
                g.setColor(new Color(0x2C7BD6));
                g.setStroke(new BasicStroke(1.6f));
                g.draw(d);
                logo(g, 4, 6, 0.5);
                g.setColor(CreoLook.good());
                plus(g, 25, 25, 5);
            }
            case "sendto" -> {
                logo(g, 0, 4, 0.7);
                g.setColor(CreoLook.accent());
                g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(19, 24, 27, 16));
                head(g, 30, 13, 0.7071, -0.7071, 7);
            }
            case "gallery" -> {
                for (int k = 0; k < 3; k++) {
                    final double y = 2 + k * 10;
                    g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
                    g.fill(new RoundRectangle2D.Double(3, y, 26, 8, 2, 2));
                    g.setColor(k == 1 ? CreoLook.preselected() : CreoLook.line());
                    g.setStroke(new BasicStroke(k == 1 ? 1.8f : 1f));
                    g.draw(new RoundRectangle2D.Double(3, y, 26, 8, 2, 2));
                    g.setColor(k == 0 ? FERMION : k == 1 ? PHOTON : GLUON);
                    g.setStroke(new BasicStroke(1.4f));
                    g.draw(new Line2D.Double(7, y + 4, 25, y + 4));
                }
            }
            case "paper" -> {
                sheet(g, null, "");
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.2f));
                g.draw(new Line2D.Double(10, 14, 23, 14));
                g.draw(new Line2D.Double(10, 19, 23, 19));
                g.draw(new Line2D.Double(10, 24, 18, 24));
            }
            case "particles" -> {
                final Color[] cs = {FERMION, PHOTON, BOSON, GLUON, SCALAR, GHOST};
                for (int k = 0; k < 6; k++) {
                    final double x = 4 + (k % 3) * 9;
                    final double y = 6 + (k / 3) * 11;
                    g.setColor(cs[k]);
                    g.fill(new Ellipse2D.Double(x, y, 7, 7));
                }
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.2f));
                g.draw(new RoundRectangle2D.Double(1.5, 3, 29, 26, 4, 4));
            }
            case "tadpole" -> {
                line(g, Style.SCALAR, 3, 26, 16, 26, false);
                g.setColor(FERMION);
                g.setStroke(new BasicStroke(2.2f));
                g.draw(new Ellipse2D.Double(10, 5, 12, 12));
                g.draw(new Line2D.Double(16, 17, 16, 26));
            }
            case "duplicate" -> {
                for (int k = 1; k >= 0; k--) {
                    final double o = k * 7;
                    g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
                    g.fill(new RoundRectangle2D.Double(3 + o, 3 + o, 19, 19, 3, 3));
                    g.setColor(ink);
                    g.setStroke(new BasicStroke(1.5f));
                    g.draw(new RoundRectangle2D.Double(3 + o, 3 + o, 19, 19, 3, 3));
                }
                g.setColor(CreoLook.good());
                plus(g, 19.5, 19.5, 4.5);
            }
            case "remove" -> {
                logo(g, 0, 2, 0.7);
                g.setColor(CreoLook.error());
                g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(20, 20, 29, 29));
                g.draw(new Line2D.Double(29, 20, 20, 29));
            }
            case "prev", "next" -> {
                g.setColor(CreoLook.accent());
                final boolean next = "next".equals(name);
                g.fill(next ? poly(10, 5, 25, 16, 10, 27) : poly(22, 5, 7, 16, 22, 27));
            }
            case "snap" -> {
                g.setColor(CreoLook.line());
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                        g.fill(new Ellipse2D.Double(4 + i * 8, 4 + j * 8, 2.4, 2.4));
                    }
                }
                g.setColor(CreoLook.preselected());
                g.fill(new Ellipse2D.Double(10.2, 18.2, 6, 6));
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.4f));
                g.draw(new Line2D.Double(13.2, 21.2, 27, 7));
            }
            case "recent" -> {
                // a clock: the files opened lately
                g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
                g.fill(new Ellipse2D.Double(4, 4, 24, 24));
                g.setColor(CreoLook.accent());
                g.setStroke(new BasicStroke(2.2f));
                g.draw(new Ellipse2D.Double(4, 4, 24, 24));
                g.setColor(ink);
                g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(16, 16, 16, 9));
                g.draw(new Line2D.Double(16, 16, 21.5, 19));
            }
            case "hepmc" -> {
                // an event: the collision at the middle, its particles flying out, a jet of two
                g.setColor(GHOST);
                g.setStroke(new BasicStroke(1.3f));
                g.draw(new Ellipse2D.Double(3, 3, 26, 26));
                g.setStroke(new BasicStroke(2.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(FERMION);
                g.draw(new Line2D.Double(16, 16, 28, 9));
                g.setColor(BOSON);
                g.draw(new Line2D.Double(16, 16, 7, 27));
                g.setColor(GLUON);
                g.draw(new Line2D.Double(16, 16, 24, 27));
                g.draw(new Line2D.Double(16, 16, 28, 21));
                g.setColor(PHOTON);
                g.draw(new Line2D.Double(16, 16, 6, 7));
                g.setColor(ink);
                g.fill(new Ellipse2D.Double(13.2, 13.2, 5.6, 5.6));
            }
            case "runprog" -> {
                // a page of code, run
                g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
                g.fill(new RoundRectangle2D.Double(3, 2, 20, 26, 3, 3));
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.3f));
                g.draw(new RoundRectangle2D.Double(3, 2, 20, 26, 3, 3));
                g.setColor(FERMION);
                g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(7, 8, 18, 8));
                g.draw(new Line2D.Double(9, 12.5, 19, 12.5));
                g.draw(new Line2D.Double(9, 17, 14, 17));
                g.setColor(CreoLook.good());
                g.fill(poly(16, 15, 30.5, 22.5, 16, 30));
            }
            case "program" -> {
                // a page drawing a diagram, and the disk it is saved to
                g.setColor(CreoLook.dark ? new Color(0x3A3E45) : Color.WHITE);
                g.fill(new RoundRectangle2D.Double(3, 2, 21, 26, 3, 3));
                g.setColor(ink);
                g.setStroke(new BasicStroke(1.3f));
                g.draw(new RoundRectangle2D.Double(3, 2, 21, 26, 3, 3));
                logo(g, 4, 4, 0.55);
                g.setColor(new Color(0x2C7BD6));
                g.fill(new RoundRectangle2D.Double(17, 17, 14, 14, 3, 3));
                g.setColor(Color.WHITE);
                g.fill(new Rectangle2D.Double(20, 17, 8, 4.5));
                g.fill(new Rectangle2D.Double(19.5, 24.5, 9, 6.5));
            }
            case "tools" -> {
                // a gear: the tools the programs run with
                final java.awt.geom.AffineTransform at = g.getTransform();
                g.setColor(GHOST);
                for (int k = 0; k < 8; k++) {
                    g.rotate(Math.PI / 4, 16, 16);
                    g.fill(new Rectangle2D.Double(13.5, 2, 5, 6));
                }
                g.setTransform(at);
                g.fill(new Ellipse2D.Double(6, 6, 20, 20));
                g.setColor(CreoLook.dark ? new Color(0x26282C) : Color.WHITE);
                g.fill(new Ellipse2D.Double(11.5, 11.5, 9, 9));
            }
            default -> {
                // the window's own icons (new, open, save, undo, fit, zoom, grid...)
                CreoLook.icon(name, 32).paintIcon(null, g, 0, 0);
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

    private static void plus(Graphics2D g, double x, double y, double r) {
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(x - r, y, x + r, y));
        g.draw(new Line2D.Double(x, y - r, x, y + r));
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
}
