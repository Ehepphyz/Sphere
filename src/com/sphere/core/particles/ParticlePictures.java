package com.sphere.core.particles;

import com.sphere.core.particles.DecayOracle.Reading;
import com.sphere.core.particles.DecayOracle.Step;
import com.sphere.core.particles.InvisibleContent.EventReading;
import com.sphere.core.particles.InvisibleContent.EventsReport;
import com.sphere.core.particles.Retrosynthesis.Chain;
import com.sphere.core.particles.Retrosynthesis.Plan;
import com.sphere.core.particles.Retrosynthesis.Route;
import com.sphere.core.particles.SelectionRules.Interaction;
import com.sphere.core.particles.SelectionRules.Verdict;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The pictures of :particle, for the Plots tab. They are drawn for white paper, in grays and in saturated colors, so
 * that the tab can re-ink the grays for a dark theme while the colors keep their meaning: green open, amber closed
 * for want of energy, red forbidden by a conservation law, blue the particle itself.
 */
public final class ParticlePictures {

    static final Color PAPER = Color.WHITE;
    static final Color INK = new Color(0x20, 0x20, 0x20);
    static final Color SOFT = new Color(0x6E, 0x6E, 0x6E);
    static final Color RULE = new Color(0xDA, 0xDA, 0xDA);
    static final Color OPEN = new Color(0x2E, 0x9E, 0x44);
    static final Color CLOSED = new Color(0xE0, 0x8A, 0x00);
    static final Color FORBIDDEN = new Color(0xD3, 0x2F, 0x2F);
    static final Color MASS = new Color(0x1F, 0x6F, 0xD6);
    static final Color CHAIN = new Color(0x8E, 0x44, 0xAD);
    static final Color COLLIDER = new Color(0x00, 0x96, 0x88);

    /** Drawn at twice the size it is laid out at, so it stays sharp on a scaled display. */
    private static final int SCALE = 2;

    private ParticlePictures() {
    }

    /* ------------------------------------------------------------------ */
    /* Why it lives as long as it does                                     */
    /* ------------------------------------------------------------------ */

    /** One bar of the ladder: a channel at the sum of its masses. */
    private record Mark(double mass, Color color, String label, boolean lightest) {
    }

    /**
     * The threshold ladder: for each interaction, its lightest channel and the open ones, at the sum of their masses,
     * against the mass of the particle. A channel above the line is closed; the gap is the energy it lacks.
     */
    public static BufferedImage ladder(Reading r) {
        final Particle x = r.particle();
        final List<Step> steps = r.steps();
        if (steps.isEmpty()) {
            return null;
        }
        final int w = 980;
        final int h = 620;
        final BufferedImage img = new BufferedImage(w * SCALE, h * SCALE, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = paper(img);
        final int left = 92;
        final int right = 24;
        final int top = 86;
        final int bottom = 84;
        final double pw = w - left - right;
        final double ph = h - top - bottom;

        final List<List<Mark>> columns = new ArrayList<>();
        double lo = x.mass;
        double hi = x.mass;
        for (Step s : steps) {
            final List<Mark> marks = marks(s, x);
            columns.add(marks);
            for (Mark m : marks) {
                lo = Math.min(lo, m.mass());
                hi = Math.max(hi, m.mass());
            }
        }
        if (hi - lo < 1e-6) {
            hi = lo + Math.max(1, lo * 0.1);
        }
        final double span = hi - lo;
        lo = Math.max(0, lo - 0.10 * span);
        hi = hi + 0.10 * span;
        final double y0 = lo;
        final double y1 = hi;
        final java.util.function.DoubleUnaryOperator yOf = m -> top + ph * (1 - (m - y0) / (y1 - y0));

        // Mass axis, with its grid.
        g.setFont(font(Font.PLAIN, 11));
        final double step = niceStep((y1 - y0) / 7);
        for (double t = Math.ceil(y0 / step) * step; t <= y1 + 1e-9; t += step) {
            final double y = yOf.applyAsDouble(t);
            g.setColor(RULE);
            g.setStroke(new BasicStroke(1f));
            g.draw(new Line2D.Double(left, y, left + pw, y));
            g.setColor(SOFT);
            final String label = number(t, step);
            final FontMetrics fm = g.getFontMetrics();
            g.drawString(label, (float) (left - 8 - fm.stringWidth(label)), (float) (y + 4));
        }
        g.setColor(SOFT);
        g.setFont(font(Font.PLAIN, 12));
        final java.awt.geom.AffineTransform keep = g.getTransform();
        g.rotate(-Math.PI / 2);
        g.drawString("sum of the masses of the channel (MeV)", (float) -(top + ph / 2 + 110), 18f);
        g.setTransform(keep);

        // Columns, one per interaction.
        final int n = steps.size();
        final double cw = pw / n;
        for (int c = 0; c < n; c++) {
            final double cx = left + c * cw;
            if (c > 0) {
                g.setColor(RULE);
                g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {3f, 3f}, 0f));
                g.draw(new Line2D.Double(cx, top, cx, top + ph));
            }
            column(g, steps.get(c), columns.get(c), x, cx, cw, yOf, top, ph);
            header(g, steps.get(c), r.decaysBy(), cx, cw, top + ph);
        }

        // The particle.
        final double ym = yOf.applyAsDouble(x.mass);
        g.setColor(MASS);
        g.setStroke(new BasicStroke(2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {8f, 5f}, 0f));
        g.draw(new Line2D.Double(left, ym, left + pw, ym));
        g.setFont(font(Font.BOLD, 12));
        final String mass = x.display + "  " + SelectionRules.mev(x.mass) + " MeV";
        final FontMetrics fm = g.getFontMetrics();
        g.setColor(PAPER);
        g.fill(new Rectangle2D.Double(left + 4, ym - 17, fm.stringWidth(mass) + 8, 15));
        g.setColor(MASS);
        g.drawString(mass, (float) (left + 8), (float) (ym - 5));

        // Title and legend.
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 18));
        g.drawString(title(x), (float) left, 34f);
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(SOFT);
        g.drawString("The channels of each interaction against the mass of " + x.display
            + ": a channel above the line lacks the energy.", (float) left, 56f);
        legend(g, left, h - 22, new Color[] {OPEN, CLOSED, FORBIDDEN, MASS},
            new String[] {"open", "closed: needs more energy", "forbidden by a conservation law", "the particle"});
        g.dispose();
        return img;
    }

    private static List<Mark> marks(Step s, Particle x) {
        final List<Mark> out = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        final Verdict c = s.channel();
        if (c != null) {
            final boolean open = c.open();
            out.add(new Mark(c.sumMasses(), open ? OPEN : CLOSED, SelectionRules.text(c.products)
                + (open ? "" : "  +" + SelectionRules.mev(c.sumMasses() - x.mass) + " MeV"), true));
            seen.add(key(c));
        }
        int shown = 0;
        for (Verdict v : s.open()) {
            if (shown >= 4) {
                break;
            }
            if (seen.add(key(v))) {
                out.add(new Mark(v.sumMasses(), OPEN, SelectionRules.text(v.products)
                    + (v.strength().word().equals(s.interaction().word()) ? "" : "  (" + v.strength().word() + ")"), false));
                shown++;
            }
        }
        int forbidden = 0;
        for (Verdict v : s.cheaper()) {
            if (forbidden >= 3) {
                break;
            }
            if (!v.possible() && seen.add(key(v))) {
                out.add(new Mark(v.sumMasses(), FORBIDDEN, SelectionRules.text(v.products), false));
                forbidden++;
            }
        }
        return out;
    }

    private static String key(Verdict v) {
        final List<String> names = new ArrayList<>();
        for (Particle p : v.products) {
            names.add(p.name);
        }
        names.sort(null);
        return String.join(" ", names);
    }

    private static void column(Graphics2D g, Step s, List<Mark> marks, Particle x, double cx, double cw,
                               java.util.function.DoubleUnaryOperator yOf, double top, double ph) {
        if (marks.isEmpty()) {
            g.setColor(SOFT);
            g.setFont(font(Font.ITALIC, 12));
            final String t = "no lighter channel";
            g.drawString(t, (float) (cx + cw / 2 - g.getFontMetrics().stringWidth(t) / 2.0), (float) (top + ph / 2));
            return;
        }
        final double barX = cx + 14;
        final double barW = 44;
        final double labelX = barX + barW + 10;
        final double labelW = cw - (labelX - cx) - 6;
        final List<Mark> sorted = new ArrayList<>(marks);
        sorted.sort(Comparator.comparingDouble(Mark::mass).reversed());
        final double[] at = new double[sorted.size()];
        for (int i = 0; i < sorted.size(); i++) {
            at[i] = yOf.applyAsDouble(sorted.get(i).mass()) + 4;
            if (i > 0 && at[i] < at[i - 1] + 14) {
                at[i] = at[i - 1] + 14;
            }
        }
        // Labels pushed below the plot go back up, and push up only those they would cover.
        final int last = at.length - 1;
        if (last >= 0 && at[last] > top + ph + 4) {
            at[last] = top + ph + 4;
            for (int i = last - 1; i >= 0; i--) {
                if (at[i] > at[i + 1] - 14) {
                    at[i] = at[i + 1] - 14;
                }
            }
        }
        final double ym = yOf.applyAsDouble(x.mass);
        for (int i = 0; i < sorted.size(); i++) {
            final Mark m = sorted.get(i);
            final double y = yOf.applyAsDouble(m.mass());
            if (m.lightest() && m.color() == CLOSED) {
                g.setColor(CLOSED);
                g.setStroke(new BasicStroke(1.4f));
                final double ax = barX + barW / 2;
                g.draw(new Line2D.Double(ax, ym, ax, y));
                arrowHead(g, ax, y, y < ym ? -1 : 1);
            }
            g.setColor(m.color());
            g.setStroke(new BasicStroke(m.lightest() ? 4f : 2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new Line2D.Double(barX, y, barX + barW, y));
            if (Math.abs(at[i] - 4 - y) > 1) {
                g.setStroke(new BasicStroke(0.8f));
                g.draw(new Line2D.Double(barX + barW + 1, y, labelX - 2, at[i] - 4));
            }
            g.setFont(font(m.lightest() ? Font.BOLD : Font.PLAIN, 11));
            g.setColor(m.color() == OPEN || m.color() == FORBIDDEN || m.color() == CLOSED ? darker(m.color()) : INK);
            g.drawString(fit(g, m.label(), labelW), (float) labelX, (float) at[i]);
        }
    }

    private static void header(Graphics2D g, Step s, Interaction by, double cx, double cw, double base) {
        final boolean decides = s.interaction() == by;
        g.setFont(font(decides ? Font.BOLD : Font.PLAIN, 13));
        g.setColor(INK);
        final String name = s.interaction().word() + (decides ? "  — decays by it" : "");
        final FontMetrics fm = g.getFontMetrics();
        g.drawString(name, (float) (cx + cw / 2 - fm.stringWidth(name) / 2.0), (float) (base + 22));
        final String state;
        final Color color;
        if (s.takes()) {
            state = "open";
            color = OPEN;
        } else if (s.channel() != null && !s.channel().open()) {
            state = "closed";
            color = CLOSED;
        } else {
            state = "nothing it may take";
            color = SOFT;
        }
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(color == SOFT ? SOFT : darker(color));
        g.drawString(state, (float) (cx + cw / 2 - g.getFontMetrics().stringWidth(state) / 2.0), (float) (base + 40));
    }

    private static String title(Particle x) {
        if (x.stable() || Double.isNaN(x.lifetime) && Double.isNaN(x.width)) {
            return "Why " + x.display + " is stable";
        }
        if (!Double.isNaN(x.lifetime) && x.lifetime >= 1e-20) {
            return "Why " + x.display + " lives " + DecayOracle.sci(x.lifetime) + " s";
        }
        return "Why " + x.display + " is " + DecayOracle.width(x.width) + " wide";
    }

    /* ------------------------------------------------------------------ */
    /* How to make it                                                      */
    /* ------------------------------------------------------------------ */

    /** One bar of the routes chart. */
    private record Bar(String text, double momentum, Color color, String value) {
    }

    /**
     * The routes to a particle, as the momentum each needs: of the beam on a fixed target, of each beam in a collider,
     * of the primary protons when a secondary beam is made first.
     */
    public static BufferedImage routes(Plan plan) {
        final List<Bar> bars = new ArrayList<>();
        for (Route r : plan.direct()) {
            if (r.collider()) {
                bars.add(new Bar(r.text(), r.sqrtS() / 2, COLLIDER, "√s " + Retrosynthesis.gev(r.sqrtS()) + " GeV"));
            } else {
                final double p = r.beamMomentum() > 0 ? r.beamMomentum() : 0;
                bars.add(new Bar(r.text(), p, r.products().size() == 1 ? OPEN : MASS,
                    p == 0 ? "at rest" : Retrosynthesis.gev(p) + " GeV/c"));
            }
        }
        for (Chain c : plan.chains()) {
            bars.add(new Bar(SelectionRules.text(c.production().initial()) + " → " + c.use().initial().get(0).display
                + ", then " + c.use().text(), c.primaryMomentum(), CHAIN,
                Retrosynthesis.gev(c.primaryMomentum()) + " GeV/c"));
        }
        if (bars.isEmpty()) {
            return null;
        }
        bars.sort(Comparator.comparingDouble(Bar::momentum));
        while (bars.size() > 18) {
            bars.remove(bars.size() - 1);
        }
        final int w = 1000;
        final int row = 26;
        final int top = 92;
        final int bottom = 70;
        final int h = top + bottom + row * bars.size();
        final BufferedImage img = new BufferedImage(w * SCALE, h * SCALE, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = paper(img);
        // The labels take what the longest needs, at most 400 points: the bars get the rest.
        g.setFont(font(Font.PLAIN, 12));
        double longest = 0;
        for (Bar b : bars) {
            longest = Math.max(longest, g.getFontMetrics().stringWidth(b.text()));
        }
        final double labelW = Math.min(400, Math.max(160, longest));
        final double left = 24 + labelW + 12;
        final double right = 110;
        final double pw = w - left - right;
        double max = 0;
        for (Bar b : bars) {
            max = Math.max(max, b.momentum());
        }
        max = max <= 0 ? 1 : max * 1.05;
        final double tick = niceStep(max / 6);
        final double xMax = Math.ceil(max / tick) * tick;
        final double plotH = row * bars.size();
        g.setFont(font(Font.PLAIN, 11));
        for (double t = 0; t <= xMax + 1e-9; t += tick) {
            final double xx = left + pw * t / xMax;
            g.setColor(RULE);
            g.setStroke(new BasicStroke(1f));
            g.draw(new Line2D.Double(xx, top - 6, xx, top + plotH));
            g.setColor(SOFT);
            final String label = number(t / 1000, tick / 1000);
            g.drawString(label, (float) (xx - g.getFontMetrics().stringWidth(label) / 2.0), (float) (top + plotH + 16));
        }
        g.setColor(SOFT);
        g.setFont(font(Font.PLAIN, 12));
        final String axis = "momentum needed (GeV/c): of the beam on a fixed target, of each beam in a collider";
        g.drawString(axis, (float) (left + pw / 2 - g.getFontMetrics().stringWidth(axis) / 2.0), (float) (top + plotH + 36));
        for (int i = 0; i < bars.size(); i++) {
            final Bar b = bars.get(i);
            final double y = top + i * row;
            g.setFont(font(Font.PLAIN, 12));
            g.setColor(INK);
            final String t = fit(g, b.text(), labelW);
            g.drawString(t, (float) (left - 12 - g.getFontMetrics().stringWidth(t)), (float) (y + row / 2.0 + 4));
            final double bw = Math.max(2, pw * b.momentum() / xMax);
            g.setColor(b.color());
            g.fill(new Rectangle2D.Double(left, y + 5, bw, row - 10));
            g.setColor(darker(b.color()));
            g.setFont(font(Font.PLAIN, 11));
            g.drawString(b.value(), (float) (left + bw + 6), (float) (y + row / 2.0 + 4));
        }
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 18));
        g.drawString("How to make " + plan.wanted().display + ": the momentum each route needs", 24f, 34f);
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(SOFT);
        g.drawString("At threshold, the cheapest co-products of each beam; a secondary beam is made by protons first.",
            24f, 56f);
        // Only the kinds of route the chart shows.
        final Color[] kinds = {MASS, OPEN, COLLIDER, CHAIN};
        final String[] names = {"fixed target", "formation (the energy tuned to it)", "collider", "through a secondary beam"};
        final List<Color> colors = new ArrayList<>();
        final List<String> words = new ArrayList<>();
        for (int k = 0; k < kinds.length; k++) {
            for (Bar b : bars) {
                if (b.color().equals(kinds[k])) {
                    colors.add(kinds[k]);
                    words.add(names[k]);
                    break;
                }
            }
        }
        legend(g, 24, 76, colors.toArray(new Color[0]), words.toArray(new String[0]));
        g.dispose();
        return img;
    }

    /* ------------------------------------------------------------------ */
    /* What an event did not show                                          */
    /* ------------------------------------------------------------------ */

    /**
     * The missing transverse momentum of the seen particles against that of the neutrinos in the record, one point an
     * event: on the diagonal when the neutrinos account for all of it.
     */
    public static BufferedImage events(EventsReport report) {
        final List<EventReading> points = new ArrayList<>();
        double max = 0;
        for (EventReading e : report.events()) {
            if (!e.recorded().isEmpty() || !e.implied().isEmpty() || e.missingPt() > 1e-3) {
                points.add(e);
                max = Math.max(max, Math.max(e.missingPt(), e.recordedPt()) / 1000);
            }
        }
        if (points.isEmpty()) {
            return null;
        }
        max = max <= 0 ? 1 : max * 1.1;
        final double tick = niceStep(max / 5);
        final double axisMax = Math.ceil(max / tick) * tick;
        final int w = 860;
        final int h = 640;
        final BufferedImage img = new BufferedImage(w * SCALE, h * SCALE, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = paper(img);
        final double left = 84;
        final double top = 86;
        final double side = 470;
        g.setFont(font(Font.PLAIN, 11));
        for (double t = 0; t <= axisMax + 1e-12; t += tick) {
            final double xx = left + side * t / axisMax;
            final double yy = top + side - side * t / axisMax;
            g.setColor(RULE);
            g.setStroke(new BasicStroke(1f));
            g.draw(new Line2D.Double(xx, top, xx, top + side));
            g.draw(new Line2D.Double(left, yy, left + side, yy));
            g.setColor(SOFT);
            final String label = number(t, tick);
            g.drawString(label, (float) (xx - g.getFontMetrics().stringWidth(label) / 2.0), (float) (top + side + 16));
            g.drawString(label, (float) (left - 8 - g.getFontMetrics().stringWidth(label)), (float) (yy + 4));
        }
        g.setColor(SOFT);
        g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {6f, 4f}, 0f));
        g.draw(new Line2D.Double(left, top + side, left + side, top));
        g.setFont(font(Font.PLAIN, 12));
        final String xLabel = "missing pT of the seen particles (GeV)";
        g.drawString(xLabel, (float) (left + side / 2 - g.getFontMetrics().stringWidth(xLabel) / 2.0),
            (float) (top + side + 38));
        final java.awt.geom.AffineTransform keep = g.getTransform();
        g.rotate(-Math.PI / 2);
        final String yLabel = "pT of the neutrinos in the record (GeV)";
        g.drawString(yLabel, (float) -(top + side / 2 + g.getFontMetrics().stringWidth(yLabel) / 2.0), 24f);
        g.setTransform(keep);
        int agree = 0;
        for (EventReading e : points) {
            final double px = left + side * (e.missingPt() / 1000) / axisMax;
            final double py = top + side - side * (e.recordedPt() / 1000) / axisMax;
            g.setColor(e.agrees() ? OPEN : FORBIDDEN);
            g.fill(new Ellipse2D.Double(px - 4.5, py - 4.5, 9, 9));
            if (e.agrees()) {
                agree++;
            }
        }
        final double bx = left + side + 40;
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 13));
        g.drawString(report.events().size() + " events", (float) bx, (float) (top + 14));
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(SOFT);
        final String[] lines = {
            "beams " + report.beams(),
            "√s = " + Retrosynthesis.gev(report.sqrtS()) + " GeV",
            points.size() + " with something unseen",
            agree + " where the lepton numbers",
            "   name the neutrinos (green)",
            (points.size() - agree) + " where they do not (red)",
        };
        for (int i = 0; i < lines.length; i++) {
            g.drawString(lines[i], (float) bx, (float) (top + 40 + 20 * i));
        }
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 18));
        g.drawString("What the events of " + report.source() + " did not show", (float) left, 34f);
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(SOFT);
        g.drawString("One point an event: on the diagonal when the neutrinos carry all the momentum the seen particles lack.",
            (float) left, 56f);
        g.dispose();
        return img;
    }

    /* ------------------------------------------------------------------ */
    /* Drawing                                                             */
    /* ------------------------------------------------------------------ */

    private static Graphics2D paper(BufferedImage img) {
        final Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(PAPER);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.scale(SCALE, SCALE);
        return g;
    }

    /** The platform's sans serif: it finds a face for every sign (ν̄, ⁻, ₑ) where a single font file may not. */
    private static Font font(int style, float size) {
        return new Font(Font.SANS_SERIF, style, 12).deriveFont(style, size);
    }

    private static void legend(Graphics2D g, double x, double y, Color[] colors, String[] words) {
        g.setFont(font(Font.PLAIN, 12));
        double at = x;
        for (int i = 0; i < colors.length; i++) {
            g.setColor(colors[i]);
            g.fill(new Rectangle2D.Double(at, y - 9, 14, 10));
            g.setColor(SOFT);
            g.drawString(words[i], (float) (at + 20), (float) y);
            at += 20 + g.getFontMetrics().stringWidth(words[i]) + 26;
        }
    }

    private static void arrowHead(Graphics2D g, double x, double y, int dir) {
        final Path2D.Double p = new Path2D.Double();
        p.moveTo(x, y);
        p.lineTo(x - 4.5, y - dir * 8);
        p.lineTo(x + 4.5, y - dir * 8);
        p.closePath();
        g.fill(p);
    }

    private static Color darker(Color c) {
        return new Color((int) (c.getRed() * 0.78), (int) (c.getGreen() * 0.78), (int) (c.getBlue() * 0.78));
    }

    /** The text, cut with an ellipsis to the width. */
    private static String fit(Graphics2D g, String s, double width) {
        final FontMetrics fm = g.getFontMetrics();
        if (fm.stringWidth(s) <= width) {
            return s;
        }
        String t = s;
        while (!t.isEmpty() && fm.stringWidth(t + "…") > width) {
            t = t.substring(0, t.length() - 1);
        }
        return t + "…";
    }

    /** A step of 1, 2 or 5 times a power of ten near the one asked for. */
    static double niceStep(double raw) {
        if (!(raw > 0)) {
            return 1;
        }
        final double p = Math.pow(10, Math.floor(Math.log10(raw)));
        final double f = raw / p;
        return (f < 1.5 ? 1 : f < 3.5 ? 2 : f < 7.5 ? 5 : 10) * p;
    }

    /** A tick label with as many decimals as the step needs. */
    static String number(double v, double step) {
        final int decimals = step >= 1 ? 0 : (int) Math.ceil(-Math.log10(step) - 1e-9);
        return String.format(Locale.ROOT, "%." + Math.max(0, decimals) + "f", Math.abs(v) < step * 1e-6 ? 0 : v);
    }
}
