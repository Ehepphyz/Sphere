package com.sphere.core.particles;

import com.sphere.core.particles.SpectrumAtlas.Component;
import com.sphere.core.particles.SpectrumAtlas.Family;
import com.sphere.core.particles.SpectrumAtlas.Kind;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The spectrum atlas and its fits drawn: what the catalog puts where, and how the data agree. Colors by what a
 * structure is (peak, reflection, partly reconstructed, background), names written beside them.
 */
public final class SpectrumPictures {

    private static final int SCALE = 2;
    static final Color PEAK = new Color(0x25, 0x7d, 0xe0);
    static final Color MISID = new Color(0xf4, 0x72, 0x30);
    static final Color PARTIAL = new Color(0x00, 0xb8, 0x94);
    static final Color BACKGROUND = new Color(0xb4, 0xb4, 0xb4);
    static final Color INK = new Color(0x19, 0x19, 0x19);
    static final Color SOFT = new Color(0x66, 0x66, 0x66);
    static final Color GRID = new Color(0xe8, 0xe8, 0xe8);

    private SpectrumPictures() {
    }

    static Color color(Kind k) {
        return switch (k) {
            case PEAK -> PEAK;
            case REFLECTION, PARTIAL_MISID -> MISID;
            case PARTIAL -> PARTIAL;
        };
    }

    /** The first decay of a structure's tree: its products, as "χc1 γ". */
    private static String via(Component c) {
        final StringBuilder b = new StringBuilder();
        for (DecayGenerator.Node k : c.tree.kids) {
            b.append(b.length() > 0 ? " " : "").append(k.particle.display);
        }
        return b.toString();
    }

    /** A short name for a picture: the particle, and what was missed or mistaken. */
    static String shortLabel(Component c) {
        final String x = c.family.particle.display;
        return switch (c.kind) {
            case PEAK -> x;
            case PARTIAL -> x + " (" + c.missed + " missed)";
            case REFLECTION -> x + " (" + c.mistaken + ")";
            case PARTIAL_MISID -> x + " (" + c.mistaken + ", " + c.missed + " missed)";
        };
    }

    /* ---- the axes ---------------------------------------------------------------------------------------------------- */

    /** A mass axis, linear or logarithmic, mapped onto [x0, x0 + w]. */
    private record Axis(double lo, double hi, boolean log, double x0, double w) {
        double x(double m) {
            if (log) {
                return x0 + w * Math.log(Math.max(m, lo * 1e-3) / lo) / Math.log(hi / lo);
            }
            return x0 + w * (m - lo) / (hi - lo);
        }
    }

    private static void massAxis(Graphics2D g, Axis a, double yTop, double yBottom, boolean labels) {
        final boolean gev = a.hi() >= 2000;
        final List<Double> ticks = new ArrayList<>();
        if (a.log()) {
            for (int e = (int) Math.floor(Math.log10(a.lo())); e <= (int) Math.ceil(Math.log10(a.hi())); e++) {
                for (int f : new int[]{1, 2, 5}) {
                    final double m = f * Math.pow(10, e);
                    if (m >= a.lo() && m <= a.hi()) {
                        ticks.add(m);
                    }
                }
            }
        } else {
            final double step = ParticlePictures.niceStep((a.hi() - a.lo()) / 8);
            for (double m = Math.ceil(a.lo() / step) * step; m <= a.hi() + 1e-9; m += step) {
                ticks.add(m);
            }
        }
        g.setFont(font(Font.PLAIN, 11));
        final FontMetrics fm = g.getFontMetrics();
        for (double m : ticks) {
            final double x = a.x(m);
            g.setColor(GRID);
            g.draw(new Line2D.Double(x, yTop, x, yBottom));
            if (labels) {
                g.setColor(SOFT);
                final String t = gev ? trim(m / 1000) : trim(m);
                g.drawString(t, (float) (x - fm.stringWidth(t) / 2.0), (float) (yBottom + 15));
            }
        }
        if (labels) {
            g.setColor(SOFT);
            final String t = "mass (" + (gev ? "GeV" : "MeV") + ")";
            g.drawString(t, (float) (a.x0() + a.w() - fm.stringWidth(t)), (float) (yBottom + 32));
        }
    }

    private static String trim(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9) {
            return String.format(Locale.ROOT, "%.0f", v);
        }
        final String s = String.format(Locale.ROOT, "%.3f", v);
        return s.replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    /* ---- the atlas --------------------------------------------------------------------------------------------------- */

    /**
     * The atlas: a lane per family, lightest first, each on its own logarithmic scale (four decades below its highest
     * bin), its structures colored by kind and the largest of them named; the mass axis is shared.
     */
    public static BufferedImage atlas(SpectrumAtlas a) {
        if (a.components().isEmpty()) {
            return null;
        }
        final List<Family> fams = a.families();
        final int lane = 36;
        final int w = 1100;
        final double left = 150;
        final double right = 24;
        final double top = 96;
        final double bottom = 58;
        final int h = (int) (top + bottom + lane * fams.size());
        final BufferedImage img = new BufferedImage(w * SCALE, h * SCALE, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = paper(img);
        final double pw = w - left - right;
        final double ph = lane * fams.size();
        final Axis ax = new Axis(a.lo(), a.hi(), a.logarithmic(), left, pw);
        final double[] e = a.edges();
        final double eps = a.options().resolution;

        g.setColor(INK);
        g.setFont(font(Font.BOLD, 17));
        g.drawString("Atlas of the " + a.stateText() + " mass spectrum", (float) left, 30f);
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(SOFT);
        g.drawString(String.format(Locale.ROOT, "%sδp/p %.2f %%, K↔π misidentified %.1f %%. One lane per decaying "
                + "particle, each on its own scale: four decades below its highest bin.",
            a.conjugateIncluded() ? "With the charge conjugate; " : "", 100 * eps, 100 * a.options().misid),
            (float) left, 50f);
        legendRow(g, left, 72, new Color[]{PEAK, MISID, PARTIAL},
            new String[]{"peak", "reflection (a particle mistaken)", "partly reconstructed (a particle missed)"});

        // Lanes and the grid.
        for (int i = 0; i < fams.size(); i++) {
            if (i % 2 == 1) {
                g.setColor(new Color(0xf6, 0xf6, 0xf6));
                g.fill(new Rectangle2D.Double(left, top + i * lane, pw, lane));
            }
        }
        massAxis(g, ax, top, top + ph, true);
        g.setFont(font(Font.PLAIN, 12));
        final FontMetrics fm = g.getFontMetrics();
        for (int i = 0; i < fams.size(); i++) {
            final Family f = fams.get(i);
            final double y0 = top + i * lane;
            final double y1 = y0 + lane;
            g.setColor(INK);
            g.drawString(f.label, (float) (left - 10 - fm.stringWidth(f.label)), (float) (y0 + lane / 2.0 + 4));
            final double[] sum = SpectrumAtlas.family(f, e, eps, 0, 1);
            double max = 0;
            for (double v : sum) {
                max = Math.max(max, v);
            }
            if (!(max > 0)) {
                continue;
            }
            final java.util.function.DoubleUnaryOperator y = v -> y1 - 3 - (lane - 7)
                * (Math.log10(Math.max(v, 1e-6)) + 4) / 4;
            final List<Component> parts = new ArrayList<>(f.parts);
            parts.sort((p, q) -> Boolean.compare(p.kind == Kind.PEAK, q.kind == Kind.PEAK));
            final Shape old = g.getClip();
            g.setClip(new Rectangle2D.Double(left, y0, pw, lane));
            final List<double[]> named = new ArrayList<>();
            for (Component c : parts) {
                final double[] t = SpectrumAtlas.template(c, e, eps, 0);
                final Path2D.Double area = new Path2D.Double();
                final Path2D.Double line = new Path2D.Double();
                area.moveTo(ax.x(e[0]), y1);
                double vmax = 0;
                int arg = 0;
                for (int k = 0; k < t.length; k++) {
                    final double v = c.weight * t[k] / max;
                    if (v > vmax) {
                        vmax = v;
                        arg = k;
                    }
                    final double xm = ax.x(0.5 * (e[k] + e[k + 1]));
                    final double yy = Math.min(y1, y.applyAsDouble(v));
                    area.lineTo(xm, yy);
                    if (k == 0) {
                        line.moveTo(xm, yy);
                    } else {
                        line.lineTo(xm, yy);
                    }
                }
                if (vmax < 1e-4) {
                    continue;
                }
                area.lineTo(ax.x(e[e.length - 1]), y1);
                area.closePath();
                final Color col = color(c.kind);
                final Composite comp = g.getComposite();
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.28f));
                g.setColor(col);
                g.fill(area);
                g.setComposite(comp);
                g.setStroke(new BasicStroke(1.2f));
                g.draw(line);
                if (c.kind != Kind.PEAK) {
                    named.add(new double[]{vmax, ax.x(0.5 * (e[arg] + e[arg + 1])), parts.indexOf(c)});
                }
            }
            g.setClip(old);
            // The two largest structures besides the peak, named beside their top where the lane has room.
            named.sort((p, q) -> Double.compare(q[0], p[0]));
            g.setFont(font(Font.PLAIN, 10));
            final FontMetrics sm = g.getFontMetrics();
            final List<double[]> used = new ArrayList<>();
            final List<String> said = new ArrayList<>();
            int written = 0;
            for (double[] n : named) {
                if (written == 2 || n[0] < 0.01) {
                    break;
                }
                final Component c = parts.get((int) n[2]);
                String text = c.kind == Kind.PARTIAL ? c.missed + " missed"
                    : c.kind == Kind.REFLECTION ? c.mistaken : c.mistaken + ", " + c.missed + " missed";
                // Two structures of one particle that read alike are told apart by the first decay of each.
                boolean twin = said.contains(text);
                for (double[] o : named) {
                    final Component d = parts.get((int) o[2]);
                    twin |= d != c && o[0] >= 0.01 && text.equals(d.kind == Kind.PARTIAL ? d.missed + " missed"
                        : d.kind == Kind.REFLECTION ? d.mistaken : d.mistaken + ", " + d.missed + " missed");
                }
                said.add(text);
                if (twin) {
                    text = via(c) + ": " + text;
                }
                final double tw = sm.stringWidth(text);
                double tx = n[1] + 6;
                if (tx + tw > left + pw - 2) {
                    tx = n[1] - 6 - tw;
                }
                tx = Math.max(left + 2, tx);
                boolean clash = false;
                for (double[] u : used) {
                    clash |= tx < u[1] + 4 && tx + tw > u[0] - 4;
                }
                if (clash) {
                    continue;
                }
                used.add(new double[]{tx, tx + tw});
                g.setColor(new Color(255, 255, 255, 200));
                g.fill(new Rectangle2D.Double(tx - 1, y0 + 3, tw + 2, 12));
                g.setColor(SOFT);
                g.drawString(text, (float) tx, (float) (y0 + 13));
                written++;
            }
            g.setFont(font(Font.PLAIN, 12));
        }
        g.setColor(INK);
        g.setStroke(new BasicStroke(1f));
        g.draw(new Rectangle2D.Double(left, top, pw, ph));
        g.dispose();
        return img;
    }

    /** A legend laid out in one row. */
    private static void legendRow(Graphics2D g, double x, double y, Color[] colors, String[] words) {
        g.setFont(font(Font.PLAIN, 11.5f));
        final FontMetrics fm = g.getFontMetrics();
        double at = x;
        for (int i = 0; i < words.length; i++) {
            g.setColor(colors[i]);
            g.fill(new Rectangle2D.Double(at, y - 9, 14, 10));
            g.setColor(INK);
            g.drawString(words[i], (float) (at + 20), (float) y);
            at += 20 + fm.stringWidth(words[i]) + 24;
        }
    }

    /** A name to write near a curve's top, placed where it covers no other name. */
    private record Label(double x, double y, String text, boolean bold, double weight, Color color) {
        Ordered runnable(Graphics2D g, List<Rectangle2D> taken, double left, double top, double pw, double ph) {
            return new Ordered(weight, () -> {
                g.setFont(font(bold ? Font.BOLD : Font.PLAIN, bold ? 12 : 10.5f));
                final FontMetrics fm = g.getFontMetrics();
                final double tw = fm.stringWidth(text);
                final double th = fm.getAscent();
                double bx = Math.max(left + 2, Math.min(left + pw - tw - 2, x - tw / 2));
                double by = y - 6;
                for (int i = 0; i < 40; i++) {
                    final Rectangle2D r = new Rectangle2D.Double(bx - 2, by - th, tw + 4, th + 3);
                    boolean clash = by - th < top + 2;
                    for (Rectangle2D o : taken) {
                        clash |= o.intersects(r);
                    }
                    if (!clash) {
                        taken.add(r);
                        g.setColor(new Color(255, 255, 255, 210));
                        g.fill(r);
                        g.setColor(bold ? INK : SOFT);
                        g.drawString(text, (float) bx, (float) by);
                        return;
                    }
                    by -= th + 2;
                    if (by - th < top + 2) {
                        by = y + th + 10 + i * 2;
                        if (by > top + ph - 4) {
                            return;
                        }
                    }
                }
            });
        }
    }

    /** A drawing step with a rank: the heavier first. */
    private record Ordered(double weight, Runnable step) implements Runnable, Comparable<Ordered> {
        @Override
        public void run() {
            step.run();
        }

        @Override
        public int compareTo(Ordered o) {
            return Double.compare(o.weight, weight);
        }
    }

    /* ---- the fit ----------------------------------------------------------------------------------------------------- */

    /** The data over the fitted atlas, stacked by kind, with the pulls below. */
    public static BufferedImage fit(SpectrumFit.Result r) {
        final int w = 1100;
        final int h = 760;
        final BufferedImage img = new BufferedImage(w * SCALE, h * SCALE, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = paper(img);
        final double left = 76;
        final double right = 24;
        final double top = 78;
        final double ph = 470;
        final double gap = 18;
        final double qh = 120;
        final double pw = w - left - right;
        final double[] e = r.data.edges;
        final double[] n = r.data.counts;
        final int nb = n.length;
        final boolean log = e[nb] / Math.max(e[0], 1) > 12;
        final Axis ax = new Axis(e[0], e[nb], log, left, pw);

        // Stacks: background, partly reconstructed, misidentified, peaks.
        final double[][] stack = new double[4][nb];
        for (int i = 0; i < nb; i++) {
            stack[0][i] = r.backgroundShape[i];
        }
        for (var en : r.parts.entrySet()) {
            final int k = switch (en.getKey().kind) {
                case PARTIAL -> 1;
                case REFLECTION, PARTIAL_MISID -> 2;
                case PEAK -> 3;
            };
            for (int i = 0; i < nb; i++) {
                stack[k][i] += en.getValue()[i];
            }
        }
        double ymax = 0;
        for (int i = 0; i < nb; i++) {
            ymax = Math.max(ymax, Math.max(n[i] + Math.sqrt(n[i]), r.model[i]));
        }
        ymax *= 1.18;
        final double yTop = ymax;
        final java.util.function.DoubleUnaryOperator y = v -> top + ph * (1 - v / yTop);

        g.setColor(INK);
        g.setFont(font(Font.BOLD, 17));
        g.drawString("Fit of " + r.data.name + " with the " + r.atlas.stateText() + " atlas", (float) left, 30f);
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(SOFT);
        g.drawString(String.format(Locale.ROOT, "χ² %.1f / %d (p = %s);  δp/p %s %%;  mass scale 1 %s %.1f×10⁻⁴%s",
                r.chi2, r.ndf, SpectrumFit.pText(r.pValue()), SpectrumFit.plusMinus(100 * r.eps, 100 * r.epsError),
                r.alpha < 0 ? "−" : "+", 1e4 * Math.abs(r.alpha),
                r.kappaFree ? String.format(Locale.ROOT, ";  K↔π misID %s %%",
                    SpectrumFit.plusMinus(100 * r.kappa * r.atlas.options().misid,
                        100 * r.kappaError * r.atlas.options().misid)) : ""),
            (float) left, 50f);

        // Grid and counts axis.
        g.setFont(font(Font.PLAIN, 11));
        final double step = ParticlePictures.niceStep(yTop / 6);
        for (double v = 0; v <= yTop; v += step) {
            final double yy = y.applyAsDouble(v);
            g.setColor(GRID);
            g.draw(new Line2D.Double(left, yy, left + pw, yy));
            g.setColor(SOFT);
            final String t = count(v);
            g.drawString(t, (float) (left - 8 - g.getFontMetrics().stringWidth(t)), (float) (yy + 4));
        }
        massAxis(g, ax, top, top + ph, false);
        g.setColor(SOFT);
        g.drawString("entries / bin", (float) left, (float) (top - 6));

        final Shape clip = new Rectangle2D.Double(left, top, pw, ph);
        final Shape old = g.getClip();
        g.setClip(clip);
        final Color[] colors = {BACKGROUND, PARTIAL, MISID, PEAK};
        final double[] base = new double[nb];
        for (int k = 0; k < 4; k++) {
            final Path2D.Double area = new Path2D.Double();
            for (int i = 0; i < nb; i++) {
                final double x0 = ax.x(e[i]);
                final double x1 = ax.x(e[i + 1]);
                final double v = base[i] + stack[k][i];
                if (i == 0) {
                    area.moveTo(x0, y.applyAsDouble(v));
                } else {
                    area.lineTo(x0, y.applyAsDouble(v));
                }
                area.lineTo(x1, y.applyAsDouble(v));
            }
            for (int i = nb - 1; i >= 0; i--) {
                area.lineTo(ax.x(e[i + 1]), y.applyAsDouble(base[i]));
                area.lineTo(ax.x(e[i]), y.applyAsDouble(base[i]));
            }
            area.closePath();
            final Composite comp = g.getComposite();
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, k == 0 ? 0.45f : 0.55f));
            g.setColor(colors[k]);
            g.fill(area);
            g.setComposite(comp);
            for (int i = 0; i < nb; i++) {
                base[i] += stack[k][i];
            }
        }
        // The model's total and the data.
        final Path2D.Double total = new Path2D.Double();
        for (int i = 0; i < nb; i++) {
            final double xm = ax.x(0.5 * (e[i] + e[i + 1]));
            if (i == 0) {
                total.moveTo(xm, y.applyAsDouble(r.model[i]));
            } else {
                total.lineTo(xm, y.applyAsDouble(r.model[i]));
            }
        }
        g.setColor(new Color(0x17, 0x57, 0xac));
        g.setStroke(new BasicStroke(2f));
        g.draw(total);
        g.setColor(INK);
        g.setStroke(new BasicStroke(1f));
        final double dot = Math.max(1.6, Math.min(3, 0.35 * pw / nb));
        for (int i = 0; i < nb; i++) {
            final double xm = ax.x(0.5 * (e[i] + e[i + 1]));
            final double s = Math.sqrt(n[i]);
            g.draw(new Line2D.Double(xm, y.applyAsDouble(n[i] - s), xm, y.applyAsDouble(n[i] + s)));
            g.fill(new java.awt.geom.Ellipse2D.Double(xm - dot, y.applyAsDouble(n[i]) - dot, 2 * dot, 2 * dot));
        }
        g.setClip(old);

        // The families named at their peaks.
        final List<Rectangle2D> taken = new ArrayList<>();
        final List<Ordered> labels = new ArrayList<>();
        for (var en : r.parts.entrySet()) {
            final Component c = en.getKey();
            final double[] v = en.getValue();
            int arg = 0;
            for (int i = 1; i < nb; i++) {
                if (v[i] > v[arg]) {
                    arg = i;
                }
            }
            if (v[arg] < 0.04 * yTop && c.kind != Kind.PEAK || v[arg] <= 0) {
                continue;
            }
            final double lx = ax.x(0.5 * (e[arg] + e[arg + 1]));
            final double ly = y.applyAsDouble(Math.max(r.model[arg], n[arg] + Math.sqrt(n[arg])));
            labels.add(new Label(lx, ly, shortLabel(c), c.kind == Kind.PEAK,
                (c.kind == Kind.PEAK ? 1e12 : 0) + v[arg], color(c.kind)).runnable(g, taken, left, top, pw, ph));
        }
        labels.sort(null);
        for (Ordered o : labels) {
            o.run();
        }
        legend(g, left + pw - 250, top + 14, new Color[]{PEAK, MISID, PARTIAL, BACKGROUND},
            new String[]{"peaks", "reflections", "partly reconstructed", "combinatorial"});
        g.setColor(INK);
        g.draw(new Rectangle2D.Double(left, top, pw, ph));

        // Pulls.
        final double qTop = top + ph + gap;
        final double qMax = 5;
        final java.util.function.DoubleUnaryOperator q = v -> qTop + qh * (0.5 - Math.max(-qMax, Math.min(qMax, v))
            / (2 * qMax));
        g.setFont(font(Font.PLAIN, 11));
        for (int v : new int[]{-4, -2, 0, 2, 4}) {
            final double yy = q.applyAsDouble(v);
            g.setColor(v == 0 ? SOFT : GRID);
            g.draw(new Line2D.Double(left, yy, left + pw, yy));
            g.setColor(SOFT);
            final String t = String.valueOf(v);
            g.drawString(t, (float) (left - 8 - g.getFontMetrics().stringWidth(t)), (float) (yy + 4));
        }
        massAxis(g, ax, qTop, qTop + qh, true);
        g.setColor(SOFT);
        g.drawString("pull", (float) (left - 56), (float) (qTop + qh / 2 + 4));
        g.setColor(new Color(0x66, 0x66, 0x66));
        for (int i = 0; i < nb; i++) {
            final double mu = Math.max(r.model[i], 1e-9);
            final double p = (n[i] - mu) / Math.sqrt(mu);
            final double x0 = ax.x(e[i]);
            final double x1 = ax.x(e[i + 1]);
            final double y0 = q.applyAsDouble(0);
            final double y1 = q.applyAsDouble(p);
            g.fill(new Rectangle2D.Double(x0 + 0.15 * (x1 - x0), Math.min(y0, y1), Math.max(0.6, 0.7 * (x1 - x0)),
                Math.abs(y1 - y0)));
        }
        g.setColor(INK);
        g.draw(new Rectangle2D.Double(left, qTop, pw, qh));
        g.dispose();
        return img;
    }

    private static String count(double v) {
        if (v >= 1e6) {
            return trim(v / 1e6) + "M";
        }
        if (v >= 1e4) {
            return trim(v / 1e3) + "k";
        }
        return trim(v);
    }

    /* ---- helpers ----------------------------------------------------------------------------------------------------- */

    private static void legend(Graphics2D g, double x, double y, Color[] colors, String[] words) {
        g.setFont(font(Font.PLAIN, 11.5f));
        final FontMetrics fm = g.getFontMetrics();
        double width = 0;
        for (String s : words) {
            width = Math.max(width, fm.stringWidth(s));
        }
        final double bw = width + 34;
        final double bh = 8 + 17 * words.length;
        final double bx = Math.min(x, x + 250 - bw);
        g.setColor(new Color(255, 255, 255, 225));
        g.fill(new Rectangle2D.Double(bx, y, bw, bh));
        for (int i = 0; i < words.length; i++) {
            final double yy = y + 6 + 17 * i;
            g.setColor(colors[i]);
            g.fill(new Rectangle2D.Double(bx + 8, yy + 2, 14, 10));
            g.setColor(INK);
            g.drawString(words[i], (float) (bx + 28), (float) (yy + 11));
        }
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

    /** The platform's sans serif: it finds a face for every sign (ψ, ⁰, ⁻) where a single font file may not. */
    private static Font font(int style, float size) {
        return new Font(Font.SANS_SERIF, style, 12).deriveFont(style, size);
    }

    static double[] copy(double[] v) {
        return Arrays.copyOf(v, v.length);
    }
}
