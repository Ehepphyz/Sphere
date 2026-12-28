package com.sphere.core.geant4;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The generative design drawn: σ/E against depth and against mass, on one resolution axis. Gray, the designs that meet
 * the asks; in color, those of the Pareto front, by structure; numbered, the designs picked along it, with the error
 * the showers leave on what they measured.
 */
public final class DesignPictures {

    private static final int SCALE = 2;
    static final Color CRYSTAL = new Color(0x25, 0x7d, 0xe0);
    static final Color UNIFORM = new Color(0xf4, 0x72, 0x30);
    static final Color GRADED = new Color(0x00, 0xb8, 0x94);
    static final Color CLOUD = new Color(0xb4, 0xb4, 0xb4);
    static final Color INK = new Color(0x19, 0x19, 0x19);
    static final Color SOFT = new Color(0x66, 0x66, 0x66);
    static final Color GRID = new Color(0xe8, 0xe8, 0xe8);

    private DesignPictures() {
    }

    static Color color(CaloDesigner.Design d) {
        return switch (d.s.kind) {
            case CaloDesigner.CRYSTAL -> CRYSTAL;
            case CaloDesigner.UNIFORM -> UNIFORM;
            default -> GRADED;
        };
    }

    /** An axis, linear or logarithmic, mapped onto [p0, p0 + len], upward when flipped. */
    private record Axis(double lo, double hi, boolean log, double p0, double len, boolean flip) {
        double at(double v) {
            final double u = log ? Math.log(Math.max(v, lo * 1e-3) / lo) / Math.log(hi / lo) : (v - lo) / (hi - lo);
            return flip ? p0 + len - len * u : p0 + len * u;
        }

        /** Tick values: 1, 2, 5 of each decade on a logarithmic axis, round steps on a linear one. */
        List<Double> ticks() {
            final List<Double> out = new ArrayList<>();
            if (log) {
                // 1, 2, 5 of each decade, or more of them on a short axis
                for (double[] marks : new double[][] {{1, 2, 5}, {1, 1.5, 2, 3, 5, 7}, {1, 1.2, 1.5, 2, 2.5, 3, 4, 5, 6, 7, 8, 9}}) {
                    out.clear();
                    for (int k = (int) Math.floor(Math.log10(lo)) - 1; k <= (int) Math.ceil(Math.log10(hi)); k++) {
                        for (double m : marks) {
                            final double v = m * Math.pow(10, k);
                            if (v >= lo * 0.999 && v <= hi * 1.001) {
                                out.add(v);
                            }
                        }
                    }
                    if (out.size() >= 4) {
                        break;
                    }
                }
                return out;
            }
            final double raw = (hi - lo) / 6;
            final double mag = Math.pow(10, Math.floor(Math.log10(raw)));
            final double step = raw / mag < 1.5 ? mag : raw / mag < 3.5 ? 2 * mag : raw / mag < 7.5 ? 5 * mag : 10 * mag;
            for (double v = Math.ceil(lo / step) * step; v <= hi * 1.0001; v += step) {
                out.add(Math.abs(v) < 1e-12 ? 0 : v);
            }
            return out;
        }
    }

    /** The front and the designs picked along it. */
    public static BufferedImage front(CaloDesigner.Result r) {
        if (!r.found()) {
            return null;
        }
        final CaloDesigner.Request q = r.request;
        final List<CaloDesigner.Design> picks = r.picks;
        final int w = 1180, plotTop = 92, plotH = 420, h = plotTop + plotH + 70 + 18 * picks.size() + 30;
        final BufferedImage img = new BufferedImage(w * SCALE, h * SCALE, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = paper(img);

        // the ranges
        double rLo = Double.MAX_VALUE, rHi = 0, dHi = 0, mLo = Double.MAX_VALUE, mHi = 0;
        for (double[] c : r.cloud) {
            rLo = Math.min(rLo, c[1]);
            rHi = Math.max(rHi, c[1]);
            dHi = Math.max(dHi, c[0]);
            mLo = Math.min(mLo, c[2]);
            mHi = Math.max(mHi, c[2]);
        }
        for (CaloDesigner.Design d : r.front) {
            rLo = Math.min(rLo, d.model.resolution);
            rHi = Math.max(rHi, d.model.resolution);
            dHi = Math.max(dHi, d.model.depth);
            mLo = Math.min(mLo, d.model.mass);
            mHi = Math.max(mHi, d.model.mass);
        }
        for (CaloDesigner.Design d : picks) {
            final double e = d.resolutionError(q);
            if (e > 0) {
                rLo = Math.min(rLo, d.model.resolution - e);
                rHi = Math.max(rHi, d.model.resolution + e);
            }
        }
        if (!Double.isNaN(q.depth)) {
            dHi = Math.max(dHi, q.depth);
        }
        if (!Double.isNaN(q.mass)) {
            mHi = Math.max(mHi, q.mass);
        }
        rHi = Math.max(rHi, q.resolutionLimit());
        final double left = 74, gapX = 70, pw = (w - left - gapX - 40) / 2;
        final Axis y = new Axis(100 * rLo / 1.15, 100 * rHi * 1.15, true, plotTop, plotH, true);
        final Axis xd = new Axis(0, dHi / 10 * 1.06, false, left, pw, false);
        final Axis xm = new Axis(mLo / 1.3, mHi * 1.3, true, left + pw + gapX, pw, false);

        // the title
        final double eg = q.energy / 1000;
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 17));
        g.drawString("Generative design: " + CaloDesigner.gev(eg) + " " + CaloDesigner.particleName(q.particle)
            + ", σ/E against depth and mass", (float) left, 30f);
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(SOFT);
        g.drawString(String.format(Locale.ROOT, "%,d designs weighed, %,d meet the asks (gray), %,d on the Pareto front "
            + "(colored); %d picked along it%s", r.weighed, r.feasible, r.front.size(), picks.size(),
            q.simulate ? String.format(Locale.ROOT, ", %d simulated shower by shower (error bars)", r.simulated) : ""),
            (float) left, 50f);
        legend(g, left, 64);

        // the two panels
        panel(g, r, y, xd, true, "depth (cm)", !Double.isNaN(q.depth) ? q.depth / 10 : Double.NaN);
        panel(g, r, y, xm, false, "mass (kg)", q.mass);

        // the y axis, once, on the left
        g.setFont(font(Font.PLAIN, 11));
        g.setColor(SOFT);
        final FontMetrics fm = g.getFontMetrics();
        for (double t : y.ticks()) {
            final String s = percent(t);
            g.drawString(s, (float) (left - 8 - fm.stringWidth(s)), (float) (y.at(t) + 4));
        }
        final Graphics2D v = (Graphics2D) g.create();
        v.rotate(-Math.PI / 2);
        v.setFont(font(Font.PLAIN, 12));
        v.setColor(SOFT);
        final String yl = "σ/E at " + CaloDesigner.gev(eg);
        v.drawString(yl, (float) (-(plotTop + plotH / 2) - v.getFontMetrics().stringWidth(yl) / 2.0), 18f);
        v.dispose();

        // the picks, as a table
        double ty = plotTop + plotH + 58;
        g.setFont(font(Font.BOLD, 11.5f));
        g.setColor(INK);
        final double[] col = {left, left + 26, left + 640, left + 720, left + 800, left + 930};
        final String[] head = {"#", "structure", "depth", "mass", "σ/E", "kept"};
        for (int i = 0; i < head.length; i++) {
            g.drawString(head[i], (float) col[i], (float) ty);
        }
        g.setFont(font(Font.PLAIN, 11.5f));
        for (CaloDesigner.Design d : picks) {
            ty += 18;
            g.setColor(color(d));
            g.fill(new Ellipse2D.Double(col[0], ty - 9, 9, 9));
            g.setColor(INK);
            g.drawString(Integer.toString(d.number), (float) (col[0] + 13), (float) ty);
            g.drawString(d.structure() + ", face " + CaloDesigner.cm(2 * d.half), (float) col[1], (float) ty);
            g.drawString(CaloDesigner.cm(d.model.depth), (float) col[2], (float) ty);
            g.drawString(CaloDesigner.kg(d.model.mass), (float) col[3], (float) ty);
            final double e = d.resolutionError(q);
            g.drawString(e > 0 ? String.format(Locale.ROOT, "%.2f ± %.2f %%", 100 * d.model.resolution, 100 * e)
                : String.format(Locale.ROOT, "%.2f %%%s", 100 * d.model.resolution, d.simulated() ? "" : " (model)"),
                (float) col[4], (float) ty);
            g.drawString(String.format(Locale.ROOT, "%.1f %%", 100 * d.containment(q)), (float) col[5], (float) ty);
        }
        g.dispose();
        return img;
    }

    /** One panel: the cloud, the front, the picks, the asks. */
    private static void panel(Graphics2D g, CaloDesigner.Result r, Axis y, Axis x, boolean depth, String label,
                              double ask) {
        final CaloDesigner.Request q = r.request;
        final Shape clip = g.getClip();
        // grid
        g.setStroke(new BasicStroke(1f));
        g.setColor(GRID);
        for (double t : y.ticks()) {
            g.draw(new Line2D.Double(x.p0, y.at(t), x.p0 + x.len, y.at(t)));
        }
        g.setFont(font(Font.PLAIN, 11));
        final FontMetrics fm = g.getFontMetrics();
        for (double t : x.ticks()) {
            final double px = x.at(t);
            g.setColor(GRID);
            g.draw(new Line2D.Double(px, y.p0, px, y.p0 + y.len));
            g.setColor(SOFT);
            final String s = number(t);
            g.drawString(s, (float) (px - fm.stringWidth(s) / 2.0), (float) (y.p0 + y.len + 16));
        }
        g.setColor(SOFT);
        g.setFont(font(Font.PLAIN, 12));
        g.drawString(label, (float) (x.p0 + x.len / 2 - g.getFontMetrics().stringWidth(label) / 2.0),
            (float) (y.p0 + y.len + 36));
        g.setColor(new Color(0xc8, 0xc8, 0xc8));
        g.draw(new Rectangle2D.Double(x.p0, y.p0, x.len, y.len));
        g.clip(new Rectangle2D.Double(x.p0, y.p0, x.len, y.len));

        // the asks, dashed
        final BasicStroke dash = new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10,
            new float[] {5, 4}, 0);
        g.setStroke(dash);
        g.setColor(SOFT);
        final double ry = y.at(100 * q.resolutionLimit());
        g.draw(new Line2D.Double(x.p0, ry, x.p0 + x.len, ry));
        if (!Double.isNaN(ask)) {
            final double ax = x.at(ask);
            g.draw(new Line2D.Double(ax, y.p0, ax, y.p0 + y.len));
        }
        g.setStroke(new BasicStroke(1f));

        // the cloud
        g.setColor(new Color(CLOUD.getRed(), CLOUD.getGreen(), CLOUD.getBlue(), 110));
        for (double[] c : r.cloud) {
            final double px = x.at(depth ? c[0] / 10 : c[2]), py = y.at(100 * c[1]);
            g.fill(new Ellipse2D.Double(px - 1.6, py - 1.6, 3.2, 3.2));
        }
        // the front
        for (CaloDesigner.Design d : r.front) {
            final double px = x.at(depth ? d.model.depth / 10 : d.model.mass), py = y.at(100 * d.model.resolution);
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(px - 4, py - 4, 8, 8));
            g.setColor(color(d));
            g.fill(new Ellipse2D.Double(px - 3, py - 3, 6, 6));
        }
        // the picks, with their errors and numbers
        final List<Rectangle2D> taken = new ArrayList<>();
        g.setFont(font(Font.BOLD, 11.5f));
        final FontMetrics bm = g.getFontMetrics();
        for (CaloDesigner.Design d : r.picks) {
            final double px = x.at(depth ? d.model.depth / 10 : d.model.mass), py = y.at(100 * d.model.resolution);
            final double e = d.resolutionError(q);
            if (e > 0) {
                g.setColor(INK);
                g.setStroke(new BasicStroke(1.4f));
                final double y1 = y.at(100 * (d.model.resolution + e)), y2 = y.at(100 * Math.max(1e-6,
                    d.model.resolution - e));
                g.draw(new Line2D.Double(px, y1, px, y2));
                g.draw(new Line2D.Double(px - 3, y1, px + 3, y1));
                g.draw(new Line2D.Double(px - 3, y2, px + 3, y2));
                g.setStroke(new BasicStroke(1f));
            }
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Double(px - 7, py - 7, 14, 14));
            g.setColor(color(d));
            g.fill(new Ellipse2D.Double(px - 5, py - 5, 10, 10));
            taken.add(new Rectangle2D.Double(px - 6, py - 6, 12, 12));
        }
        for (CaloDesigner.Design d : r.picks) {
            final double px = x.at(depth ? d.model.depth / 10 : d.model.mass), py = y.at(100 * d.model.resolution);
            final String s = Integer.toString(d.number);
            final double tw = bm.stringWidth(s) + 4, th = 14;
            final double[][] spots = {{px + 8, py - 8 - th}, {px - 8 - tw, py - 8 - th}, {px + 8, py + 8},
                {px - 8 - tw, py + 8}, {px + 10, py - th / 2}, {px - 10 - tw, py - th / 2}};
            Rectangle2D at = null;
            for (double[] sp : spots) {
                final Rectangle2D cand = new Rectangle2D.Double(sp[0], sp[1], tw, th);
                boolean free = cand.getMinX() >= x.p0 && cand.getMaxX() <= x.p0 + x.len && cand.getMinY() >= y.p0
                    && cand.getMaxY() <= y.p0 + y.len;
                for (Rectangle2D t : taken) {
                    free &= !t.intersects(cand);
                }
                if (free) {
                    at = cand;
                    break;
                }
            }
            if (at == null) {
                at = new Rectangle2D.Double(spots[0][0], spots[0][1], tw, th);
            }
            taken.add(at);
            g.setColor(new Color(255, 255, 255, 215));
            g.fill(at);
            g.setColor(INK);
            g.drawString(s, (float) (at.getX() + 2), (float) (at.getY() + th - 3));
        }
        g.setClip(clip);
    }

    private static void legend(Graphics2D g, double x, double y) {
        g.setFont(font(Font.PLAIN, 11.5f));
        final FontMetrics fm = g.getFontMetrics();
        final Color[] colors = {CRYSTAL, UNIFORM, GRADED, CLOUD};
        final String[] words = {"crystals", "sampling, uniform", "sampling, graded (finer front)", "meets the asks"};
        double at = x;
        for (int i = 0; i < colors.length; i++) {
            g.setColor(colors[i]);
            g.fill(new Ellipse2D.Double(at, y + 2, 9, 9));
            g.setColor(SOFT);
            g.drawString(words[i], (float) (at + 14), (float) (y + 11));
            at += 14 + fm.stringWidth(words[i]) + 22;
        }
        final BasicStroke dash = new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10,
            new float[] {5, 4}, 0);
        g.setStroke(dash);
        g.draw(new Line2D.Double(at, y + 7, at + 22, y + 7));
        g.setStroke(new BasicStroke(1f));
        g.drawString("the asks", (float) (at + 28), (float) (y + 11));
    }

    private static String percent(double v) {
        return Units.num(Double.parseDouble(String.format(Locale.ROOT, "%.3g", v))) + " %";
    }

    private static String number(double v) {
        return v >= 1 && Math.abs(v - Math.rint(v)) < 1e-9 ? String.format(Locale.ROOT, "%.0f", v) : Units.num(v);
    }

    private static Graphics2D paper(BufferedImage img) {
        final Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.scale(SCALE, SCALE);
        return g;
    }

    /** The platform's sans serif: it finds a face for every sign (σ, ±, ×) where a single font file may not. */
    private static Font font(int style, float size) {
        return new Font(Font.SANS_SERIF, style, 12).deriveFont(style, size);
    }
}
