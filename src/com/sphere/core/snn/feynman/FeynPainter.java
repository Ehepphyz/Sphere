package com.sphere.core.snn.feynman;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A diagram's geometry painted with Java2D: in the studio's graphics area (its ink and paper taken from the theme,
 * what is selected glowing), as a thumbnail, and into a PNG.
 */
public final class FeynPainter {

    private FeynPainter() {
    }

    /** Where and how a geometry is painted: one unit is 'scale' pixels; the diagram's (0, 0) at (ox, oy). */
    public record View(double scale, double ox, double oy, Color ink, Color paper, Set<String> selected, Color glow, Set<String> hover) {
        public double sx(double x) {
            return ox + x * scale;
        }

        public double sy(double y) {
            return oy - y * scale;
        }

        public double wx(double px) {
            return (px - ox) / scale;
        }

        public double wy(double py) {
            return (oy - py) / scale;
        }
    }

    /** A view that fits bounds into a w x h box, with a margin in pixels. */
    public static View fit(double[] bounds, double w, double h, double margin, Color ink, Color paper) {
        final double bw = Math.max(1e-3, bounds[2] - bounds[0]);
        final double bh = Math.max(1e-3, bounds[3] - bounds[1]);
        final double scale = Math.max(1e-3, Math.min((w - 2 * margin) / bw, (h - 2 * margin) / bh));
        final double ox = (w - bw * scale) / 2 - bounds[0] * scale;
        final double oy = (h + bh * scale) / 2 + bounds[1] * scale;
        return new View(scale, ox, oy, ink, paper, Set.of(), null, Set.of());
    }

    public static void paint(Graphics2D g0, FeynGeometry geo, View v) {
        final Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        // the glow under what is selected or under the mouse
        for (Object it : geo.items) {
            if (it instanceof FeynGeometry.Stroke s && s.owner() != null) {
                final boolean sel = v.selected() != null && v.selected().contains(s.owner());
                final boolean hov = v.hover() != null && v.hover().contains(s.owner());
                if ((sel || hov) && v.glow() != null) {
                    g.setColor(sel ? new Color(v.glow().getRed(), v.glow().getGreen(), v.glow().getBlue(), 90)
                        : new Color(0x22, 0xA9, 0xE6, 70));
                    g.setStroke(new BasicStroke((float) Math.max(6, (s.width() + 0.09) * v.scale()), BasicStroke.CAP_ROUND,
                        BasicStroke.JOIN_ROUND));
                    g.draw(poly(s.xy(), v, false));
                }
            }
        }
        for (Object it : geo.items) {
            switch (it) {
                case FeynGeometry.Stroke s -> {
                    g.setColor(color(s.rgb(), v, s.owner()));
                    final float w = (float) Math.max(0.6, s.width() * v.scale());
                    float[] dash = null;
                    if (s.dash() != null) {
                        dash = new float[]{(float) Math.max(0.01, s.dash()[0] * v.scale()), (float) Math.max(1, s.dash()[1] * v.scale())};
                    }
                    g.setStroke(new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, dash, 0f));
                    g.draw(poly(s.xy(), v, false));
                }
                case FeynGeometry.Fill f -> {
                    g.setColor(color(f.rgb(), v, f.owner()));
                    g.fill(poly(f.xy(), v, true));
                }
                case FeynGeometry.Text t -> text(g, t, v);
                default -> {
                }
            }
        }
        g.dispose();
    }

    private static Color color(int rgb, View v, String owner) {
        if (v.selected() != null && owner != null && v.selected().contains(owner) && v.glow() != null) {
            return v.glow().darker();
        }
        if (rgb == 0x000000 && v.ink() != null) {
            return v.ink();
        }
        if (rgb == 0xFFFFFF && v.paper() != null) {
            return v.paper();
        }
        if (rgb == 0xD9D9D9 && v.paper() != null && v.paper().getRed() < 100) {
            return new Color(0x55595F);
        }
        if (rgb == 0x555555 && v.ink() != null && v.ink().getRed() > 150) {
            return new Color(0xB8BEC6);
        }
        if (rgb == 0x333333 && v.ink() != null) {
            return v.ink();
        }
        return new Color(rgb);
    }

    private static Path2D poly(double[] xy, View v, boolean close) {
        final Path2D p = new Path2D.Double();
        for (int i = 0; i + 1 < xy.length; i += 2) {
            final double x = v.sx(xy[i]);
            final double y = v.sy(xy[i + 1]);
            if (i == 0) {
                p.moveTo(x, y);
            } else {
                p.lineTo(x, y);
            }
        }
        if (close) {
            p.closePath();
        }
        return p;
    }

    private static final Map<String, Font> FONTS = new ConcurrentHashMap<>();

    static Font font(FeynMarkup.Kind kind, String text, boolean upright) {
        final boolean italic = kind == FeynMarkup.Kind.LETTER && !upright
            || kind == FeynMarkup.Kind.GREEK && !upright && !text.isEmpty() && Character.isLowerCase(text.charAt(0));
        final String key = (italic ? "i" : "r") + (kind == FeynMarkup.Kind.SYMBOL ? "s" : "");
        return FONTS.computeIfAbsent(key, k -> {
            Font f = new Font("Times New Roman", italic ? Font.ITALIC : Font.PLAIN, 100);
            if (kind == FeynMarkup.Kind.SYMBOL && f.canDisplayUpTo("→±∞ℓ⊗") >= 0) {
                f = new Font("Cambria Math", Font.PLAIN, 100);
            }
            return f;
        });
    }

    static void text(Graphics2D g, FeynGeometry.Text t, View v) {
        final FeynMarkup.Layout lay = FeynGeometry.layout(t);
        final double[] base = FeynGeometry.baseline(t, lay);
        g.setColor(color(t.rgb(), v, t.owner()));
        for (FeynMarkup.Piece p : lay.pieces()) {
            final Font f = font(p.kind(), p.text(), p.upright()).deriveFont((float) (p.size() * v.scale()));
            g.setFont(f);
            String s = p.text();
            if (f.canDisplayUpTo(s) >= 0) {
                s = s.replace('−', '-');
            }
            g.drawString(s, (float) v.sx(base[0] + p.x()), (float) v.sy(base[1] + p.y()));
        }
        for (FeynMarkup.Mark m : lay.marks()) {
            final double y = v.sy(base[1] + m.y());
            final double x0 = v.sx(base[0] + m.x0());
            final double x1 = v.sx(base[0] + m.x1());
            g.setStroke(new BasicStroke((float) Math.max(0.8, 0.055 * m.size() * v.scale()), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (m.type()) {
                case "tilde" -> {
                    final Path2D p = new Path2D.Double();
                    final int n = 16;
                    for (int i = 0; i <= n; i++) {
                        final double x = x0 + (x1 - x0) * i / n;
                        final double y2 = y - Math.sin(2 * Math.PI * i / n) * 0.06 * m.size() * v.scale();
                        if (i == 0) {
                            p.moveTo(x, y2);
                        } else {
                            p.lineTo(x, y2);
                        }
                    }
                    g.draw(p);
                }
                case "hat" -> {
                    final double mid = (x0 + x1) / 2;
                    final double h = 0.12 * m.size() * v.scale();
                    g.draw(new Line2D.Double(x0, y + h * 0.2, mid, y - h));
                    g.draw(new Line2D.Double(mid, y - h, x1, y + h * 0.2));
                }
                default -> g.draw(new Line2D.Double(x0, y, x1, y));
            }
        }
    }

    /** The diagram fitted into an image (white, or transparent). */
    public static BufferedImage image(FeynGeometry geo, double pixelsPerUnit, boolean transparent) {
        final double[] b = geo.bounds();
        final double margin = 0.25 * pixelsPerUnit;
        final int w = (int) Math.ceil((b[2] - b[0]) * pixelsPerUnit + 2 * margin);
        final int h = (int) Math.ceil((b[3] - b[1]) * pixelsPerUnit + 2 * margin);
        final BufferedImage img = new BufferedImage(Math.max(1, w), Math.max(1, h), BufferedImage.TYPE_INT_ARGB);
        final Graphics2D g = img.createGraphics();
        if (!transparent) {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, img.getWidth(), img.getHeight());
        }
        final View v = new View(pixelsPerUnit, margin - b[0] * pixelsPerUnit, margin + b[3] * pixelsPerUnit, Color.BLACK, Color.WHITE,
            Set.of(), null, Set.of());
        paint(g, geo, v);
        g.dispose();
        return img;
    }
}
