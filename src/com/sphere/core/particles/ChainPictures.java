package com.sphere.core.particles;

import com.sphere.core.particles.ChainGenerator.Result;
import com.sphere.core.particles.ChainGenerator.Tally;
import com.sphere.core.particles.ChainGenerator.Way;
import com.sphere.core.particles.DecayGenerator.Node;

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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The events of the chain generator drawn, in up to four panels chosen by what the chain holds: the chain most events
 * follow; the line shape a wide state was made along; the proper times found again from the vertices against the
 * exponential of the catalog's lifetime; the Dalitz plot of a three-body decay; how far the particles flew; the
 * momenta of what leaves.
 */
public final class ChainPictures {

    private static final int SCALE = 2;
    static final Color BLUE = new Color(0x25, 0x7d, 0xe0);
    static final Color ORANGE = new Color(0xf4, 0x72, 0x30);
    static final Color GREEN = new Color(0x00, 0xb8, 0x94);
    static final Color[] SERIES = {BLUE, ORANGE, GREEN};
    static final Color FILL = new Color(0xc9, 0xdd, 0xf6);
    static final Color INK = new Color(0x19, 0x19, 0x19);
    static final Color SOFT = new Color(0x66, 0x66, 0x66);
    static final Color FAINT = new Color(0x9a, 0x9a, 0x9a);
    static final Color GRID = new Color(0xe8, 0xe8, 0xe8);

    private enum Kind { CHAIN, SHAPE, PROPER, DALITZ, FLIGHT, MOMENTA }

    private ChainPictures() {
    }

    /** An axis, linear or logarithmic, mapped onto [p0, p0 + len], upward when flipped. */
    private record Axis(double lo, double hi, boolean log, double p0, double len, boolean flip) {
        double at(double v) {
            final double u = log ? Math.log(Math.max(v, lo * 1e-6) / lo) / Math.log(hi / lo) : (v - lo) / (hi - lo);
            return flip ? p0 + len - len * u : p0 + len * u;
        }

        List<Double> ticks() {
            final List<Double> out = new ArrayList<>();
            if (log) {
                for (double[] marks : new double[][] {{1}, {1, 3}, {1, 2, 5}}) {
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
            final double raw = (hi - lo) / 5;
            final double mag = Math.pow(10, Math.floor(Math.log10(raw)));
            final double step = raw / mag < 1.5 ? mag : raw / mag < 3.5 ? 2 * mag : raw / mag < 7.5 ? 5 * mag : 10 * mag;
            for (double v = Math.ceil(lo / step - 1e-9) * step; v <= hi * (1 + 1e-9) + 1e-12; v += step) {
                out.add(Math.abs(v) < step * 1e-9 ? 0 : v);
            }
            return out;
        }
    }

    /** The picture of a generation. */
    public static BufferedImage picture(Result r) {
        final List<Kind> kinds = kinds(r);
        final int w = 1180;
        final int top = 84;
        final int ph = 300;
        final int rows = (kinds.size() + 1) / 2;
        final int h = top + rows * (ph + 92) + 8;
        final BufferedImage img = new BufferedImage(w * SCALE, h * SCALE, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = paper(img);
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 17));
        g.drawString("Chain generator: " + r.title(), 70f, 30f);
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(SOFT);
        g.drawString(String.format(Locale.ROOT, "%,d events, %s; written as HepMC3 (text and ROOT tree), decays by their "
            + "measured fractions, line shapes, phase space and flight", r.tally.events, r.setting), 70f, 50f);
        final double pw = (w - 70 - 90 - 40) / 2.0;
        for (int i = 0; i < kinds.size(); i++) {
            final double x = 70 + (i % 2) * (pw + 90);
            final double y = top + (i / 2) * (ph + 92) + 22;
            switch (kinds.get(i)) {
                case CHAIN -> chain(g, r, x, y, pw, ph);
                case SHAPE -> shape(g, r, x, y, pw, ph);
                case PROPER -> proper(g, r, x, y, pw, ph);
                case DALITZ -> dalitz(g, r, x, y, pw, ph);
                case FLIGHT -> flight(g, r, x, y, pw, ph);
                case MOMENTA -> momenta(g, r, x, y, pw, ph);
            }
        }
        g.dispose();
        return img;
    }

    /** The panels a generation has something to show in, four at most. */
    private static List<Kind> kinds(Result r) {
        final List<Kind> out = new ArrayList<>();
        out.add(Kind.CHAIN);
        if (r.shapeOf != null) {
            out.add(Kind.SHAPE);
        }
        if (!lifetimes(r).isEmpty()) {
            out.add(Kind.PROPER);
        }
        if (r.tally.dalitz != null && r.tally.m12.n >= 200) {
            out.add(Kind.DALITZ);
        }
        if (out.size() < 4 && !flights(r).isEmpty()) {
            out.add(Kind.FLIGHT);
        }
        if (out.size() < 4) {
            out.add(Kind.MOMENTA);
        }
        return out.subList(0, Math.min(4, out.size()));
    }

    // ------------------------------------------------------------------
    // The chain
    // ------------------------------------------------------------------

    private static final class Box {
        final Node node;
        final List<Box> kids = new ArrayList<>();
        boolean hidden;
        double x;
        double y;

        Box(Node node) {
            this.node = node;
        }
    }

    private static void chain(Graphics2D g, Result r, double x, double y, double w, double h) {
        final Tally t = r.tally;
        String best = null;
        long most = -1;
        for (Map.Entry<String, long[]> e : t.trees.entrySet()) {
            if (e.getValue()[0] > most) {
                most = e.getValue()[0];
                best = e.getKey();
            }
        }
        final Node[] roots = t.treeNodes.get(best);
        caption(g, x, y, most == t.events ? "The chain, the same in every event"
            : String.format(Locale.ROOT, "The chain most events follow: %.1f %% of them, %,d chains in all", 100.0 * most
            / t.events, t.trees.size()));
        // the beams of a reaction over its products; a decay's particle on top
        final List<Box> top = new ArrayList<>();
        for (Node n : roots) {
            top.add(box(n, 0));
        }
        int depth = 5;
        while (depth > 1 && leaves(top, depth) > 14) {
            depth--;
        }
        for (Box b : top) {
            cut(b, 0, depth);
        }
        final boolean reaction = !r.process.decay();
        final int levels = Math.min(depth, height(top)) + (reaction ? 1 : 0);
        final double rowH = Math.min(64, (h - 30) / Math.max(1, levels));
        final double y0 = y + 34;
        final int n = leaves(top, depth);
        final double slot = w / Math.max(1, n);
        final double[] next = {x + slot / 2};
        for (Box b : top) {
            place(b, next, slot, y0 + (reaction ? rowH : 0), rowH);
        }
        g.setStroke(new BasicStroke(1.1f));
        if (reaction) {
            final double cx = x + w / 2;
            final String beams = SelectionRules.text(r.process.initial) + "   √s = " + ChainGenerator.gev(r.sqrts);
            g.setFont(font(Font.BOLD, 13));
            g.setColor(INK);
            final FontMetrics fm = g.getFontMetrics();
            g.drawString(beams, (float) (cx - fm.stringWidth(beams) / 2.0), (float) (y0 + 4));
            for (Box b : top) {
                g.setColor(FAINT);
                g.draw(new Line2D.Double(cx, y0 + 10, b.x, b.y - 14));
            }
        }
        for (Box b : top) {
            draw(g, r, b);
        }
        // the key to the colors
        g.setFont(font(Font.PLAIN, 11));
        double lx = x;
        final double ly = y + h + 6;
        lx = key(g, lx, ly, INK, "decayed here");
        lx = key(g, lx, ly, BLUE, "left whole for Geant4 (cτ > " + ChainGenerator.length(r.request.stable) + ")");
        key(g, lx, ly, FAINT, "stable");
        if (renormalized(r, top)) {
            g.setColor(SOFT);
            g.drawString("a share marked * is among the measured exclusive decays only, the inclusive ones left out",
                (float) x, (float) (ly + 17));
        }
    }

    /** Whether a share drawn in the tree is a fraction renormalized over a partial list of decays. */
    private static boolean renormalized(Result r, List<Box> bs) {
        for (Box b : bs) {
            if (!b.kids.isEmpty() && !b.hidden && (partial(r, b.node) || renormalized(r, b.kids))) {
                return true;
            }
        }
        return false;
    }

    private static boolean partial(Result r, Node n) {
        final ChainGenerator.Forced f = r.process.forced.get(n.particle);
        if (f != null && n.mode == f.mode) {
            return false;
        }
        final Double cov = r.coverage.get(n.particle);
        return cov != null && cov < 0.985;
    }

    private static double key(Graphics2D g, double x, double y, Color c, String text) {
        g.setColor(c);
        g.fill(new Ellipse2D.Double(x, y - 8, 8, 8));
        g.setColor(SOFT);
        g.drawString(text, (float) (x + 12), (float) y);
        return x + 24 + g.getFontMetrics().stringWidth(text);
    }

    private static Box box(Node n, int depth) {
        final Box b = new Box(n);
        if (n.mode == DecayGenerator.FLAVOR) {
            // a K⁰ seen as a K⁰S or K⁰L: drawn as the one it became
            return box(n.kids[0], depth);
        }
        for (Node k : n.kids) {
            b.kids.add(box(k, depth + 1));
        }
        return b;
    }

    private static void cut(Box b, int depth, int max) {
        if (depth >= max - 1 && !b.kids.isEmpty()) {
            b.hidden = true;
            return;
        }
        for (Box k : b.kids) {
            cut(k, depth + 1, max);
        }
    }

    private static int leaves(List<Box> bs, int max) {
        int n = 0;
        for (Box b : bs) {
            n += leaves(b, 0, max);
        }
        return n;
    }

    private static int leaves(Box b, int depth, int max) {
        if (b.kids.isEmpty() || b.hidden || depth >= max - 1) {
            return 1;
        }
        int n = 0;
        for (Box k : b.kids) {
            n += leaves(k, depth + 1, max);
        }
        return n;
    }

    private static int height(List<Box> bs) {
        int h = 0;
        for (Box b : bs) {
            h = Math.max(h, height(b));
        }
        return h;
    }

    private static int height(Box b) {
        if (b.kids.isEmpty() || b.hidden) {
            return 1;
        }
        int h = 0;
        for (Box k : b.kids) {
            h = Math.max(h, height(k));
        }
        return 1 + h;
    }

    private static void place(Box b, double[] next, double slot, double y, double rowH) {
        b.y = y;
        if (b.kids.isEmpty() || b.hidden) {
            b.x = next[0];
            next[0] += slot;
            return;
        }
        for (Box k : b.kids) {
            place(k, next, slot, y + rowH, rowH);
        }
        b.x = (b.kids.get(0).x + b.kids.get(b.kids.size() - 1).x) / 2;
    }

    private static void draw(Graphics2D g, Result r, Box b) {
        final Node n = b.node;
        final boolean decayed = !b.kids.isEmpty();
        if (decayed && !b.hidden) {
            for (Box k : b.kids) {
                g.setColor(FAINT);
                g.draw(new Line2D.Double(b.x, b.y + 16, k.x, k.y - 14));
                draw(g, r, k);
            }
        }
        final Color c = decayed ? INK : !n.particle.modes.isEmpty() && Double.isFinite(ChainGenerator.cTau(n.particle))
            ? BLUE : FAINT;
        g.setFont(font(decayed ? Font.BOLD : Font.PLAIN, 13));
        g.setColor(c);
        final String name = n.particle.display + (b.hidden ? " …" : "");
        final FontMetrics fm = g.getFontMetrics();
        g.drawString(name, (float) (b.x - fm.stringWidth(name) / 2.0), (float) b.y);
        if (decayed) {
            final String share = share(r, n) + (partial(r, n) ? "*" : "");
            if (!share.isEmpty()) {
                g.setFont(font(Font.PLAIN, 10.5f));
                g.setColor(SOFT);
                final FontMetrics f2 = g.getFontMetrics();
                g.drawString(share, (float) (b.x - f2.stringWidth(share) / 2.0), (float) (b.y + 13));
            }
        }
    }

    /** The share of the node's decay among its particle's: its fraction asked, or its renormalized measured one. */
    private static String share(Result r, Node n) {
        final ChainGenerator.Forced f = r.process.forced.get(n.particle);
        if (f != null && n.mode == f.mode) {
            return Double.isNaN(f.fraction) ? "asked" : ChainGenerator.fraction(f.fraction);
        }
        final Map<String, Way> ways = r.tally.ways.get(n.particle);
        if (ways == null) {
            return "";
        }
        for (Way w : ways.values()) {
            if (w.key.startsWith(n.particle.name + "#" + n.mode + ":") && !Double.isNaN(w.expected)) {
                return ChainGenerator.fraction(w.expected);
            }
        }
        return "";
    }

    // ------------------------------------------------------------------
    // The line shape
    // ------------------------------------------------------------------

    private static void shape(Graphics2D g, Result r, double x, double y, double w, double h) {
        final Particle p = r.shapeOf;
        final double lo = r.shapeX[0];
        final double hi = r.shapeX[r.shapeX.length - 1];
        final double[] m = r.tally.masses.get(p).values();
        final int bins = 60;
        final double[] hist = new double[bins];
        int in = 0;
        for (double v : m) {
            final int i = (int) Math.floor((v - lo) / (hi - lo) * bins);
            if (i >= 0 && i < bins) {
                hist[i]++;
                in++;
            }
        }
        final double bw = (hi - lo) / bins;
        double area = 0;
        for (int i = 1; i < r.shapeX.length; i++) {
            area += 0.5 * (r.shapeY[i] + r.shapeY[i - 1]) * (r.shapeX[i] - r.shapeX[i - 1]);
        }
        final double scale = area > 0 ? in * bw / area : 0;
        double top = 0;
        for (double v : hist) {
            top = Math.max(top, v);
        }
        for (double v : r.shapeY) {
            top = Math.max(top, v * scale);
        }
        caption(g, x, y, String.format(Locale.ROOT, "%s made along its line shape: %,d masses, Γ = %s", p.display,
            r.tally.masses.get(p).seen, ChainGenerator.mev(p.width)));
        final double py = y + 22;
        final double ph = h - 50;
        final Axis ax = new Axis(lo, hi, false, x, w, false);
        final Axis ay = new Axis(0, top * headroom(2, ph), false, py, ph, true);
        frame(g, ax, ay, "mass (MeV)", "states per " + ChainGenerator.mev(bw));
        g.setColor(FILL);
        for (int i = 0; i < bins; i++) {
            final double x0 = ax.at(lo + i * bw);
            final double x1 = ax.at(lo + (i + 1) * bw);
            g.fill(new Rectangle2D.Double(x0 + 0.5, ay.at(hist[i]), Math.max(0.5, x1 - x0 - 1), ay.at(0) - ay.at(hist[i])));
        }
        final Path2D curve = new Path2D.Double();
        for (int i = 0; i < r.shapeX.length; i++) {
            final double cx = ax.at(r.shapeX[i]);
            final double cy = ay.at(r.shapeY[i] * scale);
            if (i == 0) {
                curve.moveTo(cx, cy);
            } else {
                curve.lineTo(cx, cy);
            }
        }
        g.setColor(BLUE);
        g.setStroke(new BasicStroke(2f));
        g.draw(curve);
        // the catalog's mass, and where the decay's phase space opens
        g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[] {4, 3}, 0));
        g.setColor(SOFT);
        if (p.mass >= lo && p.mass <= hi) {
            g.draw(new Line2D.Double(ax.at(p.mass), py, ax.at(p.mass), py + ph));
        }
        final double th = ChainGenerator.immediate(r.shapeNode);
        if (th >= lo && th <= hi) {
            g.draw(new Line2D.Double(ax.at(th), py, ax.at(th), py + ph));
            g.setFont(font(Font.PLAIN, 10.5f));
            g.drawString("threshold", (float) (ax.at(th) + 3), (float) (py + 12));
        }
        g.setStroke(new BasicStroke(1f));
        legend(g, emptierLeft(hist) ? x + 12 : x + w - 270, py + 14, new Color[] {FILL, BLUE}, new String[] {"masses made",
            "Breit–Wigner, Γ(m), before phase space"}, "bl");
    }

    // ------------------------------------------------------------------
    // Proper times
    // ------------------------------------------------------------------

    /** The species whose lifetimes the vertices tell, most decays first, three at most. */
    private static List<Particle> lifetimes(Result r) {
        final List<Particle> out = new ArrayList<>();
        final List<Map.Entry<Particle, double[]>> es = new ArrayList<>(r.tally.life.entrySet());
        es.sort((a, b) -> Double.compare(b.getValue()[0], a.getValue()[0]));
        for (Map.Entry<Particle, double[]> e : es) {
            if (e.getValue()[0] >= 100 && out.size() < 3) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    private static void proper(Graphics2D g, Result r, double x, double y, double w, double h) {
        final List<Particle> ps = lifetimes(r);
        caption(g, x, y, "Lifetimes found again from the decay vertices");
        final double py = y + 22;
        final double ph = h - 50;
        final double xmax = 6;
        final int bins = 24;
        final Axis ax = new Axis(0, xmax, false, x, w, false);
        final Axis ay = new Axis(1e-3, 1.5, true, py, ph, true);
        frame(g, ax, ay, "proper time / the catalog's lifetime", "density");
        // the exponential the catalog's lifetime predicts
        g.setColor(INK);
        g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[] {5, 4}, 0));
        g.draw(new Line2D.Double(ax.at(0), ay.at(1), ax.at(xmax), ay.at(Math.exp(-xmax))));
        g.setStroke(new BasicStroke(1f));
        final List<String> labels = new ArrayList<>();
        for (int s = 0; s < ps.size(); s++) {
            final Particle p = ps.get(s);
            final double[] v = r.tally.lifeSample.get(p).values();
            final double[] hist = new double[bins];
            for (double t : v) {
                final int i = (int) (t / xmax * bins);
                if (i >= 0 && i < bins) {
                    hist[i]++;
                }
            }
            final double bw = xmax / bins;
            g.setColor(SERIES[s]);
            for (int i = 0; i < bins; i++) {
                if (hist[i] <= 0) {
                    continue;
                }
                final double d = hist[i] / (v.length * bw);
                final double cx = ax.at((i + 0.5) * bw) + (s - (ps.size() - 1) / 2.0) * 3;
                final double err = Math.sqrt(hist[i]) / (v.length * bw);
                g.draw(new Line2D.Double(cx, ay.at(Math.max(1e-3, d - err)), cx, ay.at(Math.min(1.5, d + err))));
                g.fill(new Ellipse2D.Double(cx - 3.5, ay.at(d) - 3.5, 7, 7));
            }
            final double[] l = r.tally.life.get(p);
            final double mean = l[1] / l[0];
            labels.add(String.format(Locale.ROOT, "%s  %s  (catalog %s)", p.display,
                ChainGenerator.time(mean, mean / Math.sqrt(l[0])), ChainGenerator.time(ChainGenerator.cTau(p), Double.NaN)));
        }
        final String[] all = new String[labels.size() + 1];
        final Color[] cs = new Color[labels.size() + 1];
        for (int i = 0; i < labels.size(); i++) {
            all[i] = labels.get(i);
            cs[i] = SERIES[i];
        }
        all[labels.size()] = "e^(−t/τ), τ from the catalog";
        cs[labels.size()] = INK;
        legend(g, x + w - 330, py + 14, cs, all, "o".repeat(labels.size()) + "d");
    }

    // ------------------------------------------------------------------
    // The Dalitz plot
    // ------------------------------------------------------------------

    private static void dalitz(Graphics2D g, Result r, double x, double y, double w, double h) {
        final Way d = r.tally.dalitz;
        final double big = d.parent.mass / 1000;
        final double m1 = d.products.get(0).mass / 1000;
        final double m2 = d.products.get(1).mass / 1000;
        final double m3 = d.products.get(2).mass / 1000;
        // the tally keeps MeV²
        final double[] a = r.tally.m12.values();
        final double[] b = r.tally.m13.values();
        caption(g, x, y, "Dalitz plot of " + d.text() + ": phase space fills it evenly");
        final double py = y + 22;
        final double ph = h - 50;
        final double aLo = (m1 + m2) * (m1 + m2);
        final double aHi = (big - m3) * (big - m3);
        final double bLo = (m1 + m3) * (m1 + m3);
        final double bHi = (big - m2) * (big - m2);
        final Axis ax = new Axis(aLo - 0.04 * (aHi - aLo), aHi + 0.04 * (aHi - aLo), false, x, w, false);
        final Axis ay = new Axis(bLo - 0.04 * (bHi - bLo), bHi + 0.04 * (bHi - bLo), false, py, ph, true);
        final String n1 = d.products.get(0).display;
        frame(g, ax, ay, "m²(" + n1 + " " + d.products.get(1).display + ") in GeV²", "m²(" + n1 + " "
            + d.products.get(2).display + ") in GeV²");
        g.setColor(new Color(0x25, 0x7d, 0xe0, 80));
        final int n = Math.min(a.length, 15_000);
        for (int i = 0; i < n; i++) {
            g.fill(new Rectangle2D.Double(ax.at(a[i] / 1e6) - 1, ay.at(b[i] / 1e6) - 1, 2, 2));
        }
        // the kinematic boundary, at the catalog's masses
        final Path2D upper = new Path2D.Double();
        final Path2D lower = new Path2D.Double();
        final int steps = 400;
        for (int i = 0; i <= steps; i++) {
            final double s12 = aLo + (aHi - aLo) * i / steps;
            final double m12 = Math.sqrt(s12);
            final double e1 = (s12 - m2 * m2 + m1 * m1) / (2 * m12);
            final double e3 = (big * big - s12 - m3 * m3) / (2 * m12);
            final double p1 = Math.sqrt(Math.max(0, e1 * e1 - m1 * m1));
            final double p3 = Math.sqrt(Math.max(0, e3 * e3 - m3 * m3));
            final double hiV = (e1 + e3) * (e1 + e3) - (p1 - p3) * (p1 - p3);
            final double loV = (e1 + e3) * (e1 + e3) - (p1 + p3) * (p1 + p3);
            if (i == 0) {
                upper.moveTo(ax.at(s12), ay.at(hiV));
                lower.moveTo(ax.at(s12), ay.at(loV));
            } else {
                upper.lineTo(ax.at(s12), ay.at(hiV));
                lower.lineTo(ax.at(s12), ay.at(loV));
            }
        }
        g.setColor(INK);
        g.setStroke(new BasicStroke(1.4f));
        g.draw(upper);
        g.draw(lower);
        g.setStroke(new BasicStroke(1f));
        // the corner away from the region: at high m² on both axes
        legend(g, x + w - 260, py + 14, new Color[] {new Color(0x25, 0x7d, 0xe0), INK}, new String[] {
            String.format(Locale.ROOT, "%,d decays", r.tally.m12.seen), "the edge energy and momentum allow"}, "ol");
    }

    // ------------------------------------------------------------------
    // Flight and momenta
    // ------------------------------------------------------------------

    private static List<Particle> flights(Result r) {
        final List<Particle> out = new ArrayList<>();
        final List<Map.Entry<Particle, double[]>> es = new ArrayList<>(r.tally.flight.entrySet());
        es.sort((a, b) -> Double.compare(b.getValue()[0], a.getValue()[0]));
        for (Map.Entry<Particle, double[]> e : es) {
            if (e.getValue()[0] >= 100 && e.getValue()[1] > 0 && out.size() < 3) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    private static void flight(Graphics2D g, Result r, double x, double y, double w, double h) {
        final List<Particle> ps = flights(r);
        caption(g, x, y, "How far they fly before they decay: displaced vertices");
        final double py = y + 22;
        final double ph = h - 50;
        double lo = Double.MAX_VALUE;
        double hi = 0;
        final List<double[]> lengths = new ArrayList<>();
        for (Particle p : ps) {
            final double[] l = r.tally.flightSample.get(p).values();
            for (double v : l) {
                if (v > 0) {
                    lo = Math.min(lo, v);
                    hi = Math.max(hi, v);
                }
            }
            lengths.add(l);
        }
        lo = Math.pow(10, Math.floor(Math.log10(Math.max(lo, hi * 1e-7))));
        hi = Math.pow(10, Math.ceil(Math.log10(hi)));
        final int bins = (int) Math.round(Math.log10(hi / lo) * 6);
        final Axis ax = new Axis(lo, hi, true, x, w, false);
        double top = 0;
        final List<double[]> hists = new ArrayList<>();
        for (double[] l : lengths) {
            final double[] hist = new double[bins];
            for (double v : l) {
                final int i = v > 0 ? (int) Math.floor(Math.log10(v / lo) * 6) : -1;
                if (i >= 0 && i < bins) {
                    hist[i]++;
                }
            }
            for (int i = 0; i < bins; i++) {
                hist[i] /= l.length;
                top = Math.max(top, hist[i]);
            }
            hists.add(hist);
        }
        final Axis ay = new Axis(0, top * headroom(ps.size(), ph), false, py, ph, true);
        frame(g, ax, ay, "flight in the laboratory (mm)", "share per sixth of a decade");
        final List<String> labels = new ArrayList<>();
        for (int s = 0; s < ps.size(); s++) {
            final double[] hist = hists.get(s);
            final Path2D step = new Path2D.Double();
            for (int i = 0; i < bins; i++) {
                final double x0 = ax.at(lo * Math.pow(10, i / 6.0));
                final double x1 = ax.at(lo * Math.pow(10, (i + 1) / 6.0));
                if (i == 0) {
                    step.moveTo(x0, ay.at(0));
                }
                step.lineTo(x0, ay.at(hist[i]));
                step.lineTo(x1, ay.at(hist[i]));
            }
            step.lineTo(ax.at(hi), ay.at(0));
            g.setColor(SERIES[s]);
            g.setStroke(new BasicStroke(2f));
            g.draw(step);
            final double[] fl = r.tally.flight.get(ps.get(s));
            labels.add(ps.get(s).display + "  " + ChainGenerator.length(fl[1] / fl[0]) + " on average");
        }
        g.setStroke(new BasicStroke(1f));
        legend(g, emptierLeft(sum(hists)) ? x + 12 : x + w - 230, py + 14, Arrays.copyOf(SERIES, ps.size()),
            labels.toArray(new String[0]), "l".repeat(ps.size()));
    }

    private static void momenta(Graphics2D g, Result r, double x, double y, double w, double h) {
        final List<Map.Entry<Particle, long[]>> es = new ArrayList<>(r.tally.finalCount.entrySet());
        es.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        final List<Particle> ps = new ArrayList<>();
        for (Map.Entry<Particle, long[]> e : es) {
            if (ps.size() < 3) {
                ps.add(e.getKey());
            }
        }
        caption(g, x, y, "Momenta of what leaves, in the laboratory");
        final double py = y + 22;
        final double ph = h - 50;
        double hi = 0;
        for (Particle p : ps) {
            final double[] v = r.tally.finalMomentum.get(p).values();
            final double[] s = v.clone();
            Arrays.sort(s);
            hi = Math.max(hi, s[Math.min(s.length - 1, (int) (0.995 * s.length))]);
        }
        hi = Math.max(hi, 1e-3) / 1000 * 1.05;
        final int bins = 40;
        final Axis ax = new Axis(0, hi, false, x, w, false);
        double top = 0;
        final List<double[]> hists = new ArrayList<>();
        for (Particle p : ps) {
            final double[] v = r.tally.finalMomentum.get(p).values();
            final double[] hist = new double[bins];
            for (double m : v) {
                final int i = (int) Math.floor(m / 1000 / hi * bins);
                if (i >= 0 && i < bins) {
                    hist[i]++;
                }
            }
            for (int i = 0; i < bins; i++) {
                hist[i] /= Math.max(1, r.tally.events);
                top = Math.max(top, hist[i]);
            }
            hists.add(hist);
        }
        final Axis ay = new Axis(0, top * headroom(ps.size(), ph), false, py, ph, true);
        frame(g, ax, ay, "momentum (GeV/c)", "per event and bin");
        final List<String> labels = new ArrayList<>();
        for (int s = 0; s < ps.size(); s++) {
            final double[] hist = hists.get(s);
            final Path2D step = new Path2D.Double();
            for (int i = 0; i < bins; i++) {
                final double x0 = ax.at(hi * i / bins);
                final double x1 = ax.at(hi * (i + 1) / bins);
                if (i == 0) {
                    step.moveTo(x0, ay.at(0));
                }
                step.lineTo(x0, ay.at(hist[i]));
                step.lineTo(x1, ay.at(hist[i]));
            }
            step.lineTo(ax.at(hi), ay.at(0));
            g.setColor(SERIES[s]);
            g.setStroke(new BasicStroke(2f));
            g.draw(step);
            labels.add(String.format(Locale.ROOT, "%s  %.2f per event", ps.get(s).display,
                (double) r.tally.finalCount.get(ps.get(s))[0] / r.tally.events));
        }
        g.setStroke(new BasicStroke(1f));
        legend(g, emptierLeft(sum(hists)) ? x + 12 : x + w - 200, py + 14, Arrays.copyOf(SERIES, ps.size()),
            labels.toArray(new String[0]), "l".repeat(ps.size()));
    }

    /** How far above the highest bin a linear axis reaches so that a legend of so many rows sits above the data. */
    private static double headroom(int rows, double ph) {
        return 1 / Math.max(0.5, 1 - (18.0 * rows + 12) / ph);
    }

    /** Bins summed over series. */
    private static double[] sum(List<double[]> hists) {
        final double[] out = new double[hists.isEmpty() ? 0 : hists.get(0).length];
        for (double[] h : hists) {
            for (int i = 0; i < out.length && i < h.length; i++) {
                out[i] = Math.max(out[i], h[i]);
            }
        }
        return out;
    }

    /** Whether the left of a plot holds less than its right, for a legend to sit there. */
    private static boolean emptierLeft(double[] bins) {
        double left = 0;
        double right = 0;
        final int third = Math.max(1, (int) (bins.length * 0.4));
        for (int i = 0; i < third && i < bins.length; i++) {
            left = Math.max(left, bins[i]);
            right = Math.max(right, bins[bins.length - 1 - i]);
        }
        return left < right;
    }

    // ------------------------------------------------------------------
    // Frames, legends, text
    // ------------------------------------------------------------------

    private static void caption(Graphics2D g, double x, double y, String text) {
        g.setFont(font(Font.BOLD, 13));
        g.setColor(INK);
        g.drawString(text, (float) x, (float) y);
    }

    private static void frame(Graphics2D g, Axis ax, Axis ay, String xLabel, String yLabel) {
        final double x0 = Math.min(ax.p0(), ax.p0() + ax.len());
        final double y0 = Math.min(ay.p0(), ay.p0() + ay.len());
        g.setFont(font(Font.PLAIN, 11));
        final FontMetrics fm = g.getFontMetrics();
        final List<Double> xt = ax.ticks();
        for (double v : xt) {
            final double px = ax.at(v);
            g.setColor(GRID);
            g.draw(new Line2D.Double(px, y0, px, y0 + ay.len()));
            g.setColor(SOFT);
            final String s = label(v, xt, ax.log());
            g.drawString(s, (float) (px - fm.stringWidth(s) / 2.0), (float) (y0 + ay.len() + 15));
        }
        final List<Double> yt = ay.ticks();
        for (double v : yt) {
            final double py = ay.at(v);
            g.setColor(GRID);
            g.draw(new Line2D.Double(x0, py, x0 + ax.len(), py));
            g.setColor(SOFT);
            final String s = label(v, yt, ay.log());
            g.drawString(s, (float) (x0 - 6 - fm.stringWidth(s)), (float) (py + 4));
        }
        g.setColor(new Color(0xc8, 0xc8, 0xc8));
        g.draw(new Rectangle2D.Double(x0, y0, ax.len(), ay.len()));
        g.setColor(SOFT);
        g.drawString(xLabel, (float) (x0 + ax.len() / 2 - fm.stringWidth(xLabel) / 2.0), (float) (y0 + ay.len() + 31));
        final Graphics2D r = (Graphics2D) g.create();
        r.translate(x0 - 44, y0 + ay.len() / 2 + fm.stringWidth(yLabel) / 2.0);
        r.rotate(-Math.PI / 2);
        r.drawString(yLabel, 0f, 0f);
        r.dispose();
    }

    /** A legend: per entry its color and a mark, b a box, l a line, d a dashed line, o a dot. */
    private static void legend(Graphics2D g, double x, double y, Color[] colors, String[] labels, String marks) {
        g.setFont(font(Font.PLAIN, 11));
        final FontMetrics fm = g.getFontMetrics();
        double wide = 0;
        for (String l : labels) {
            wide = Math.max(wide, fm.stringWidth(l));
        }
        g.setColor(new Color(255, 255, 255, 215));
        g.fill(new Rectangle2D.Double(x - 4, y - 13, wide + 30, 18 * labels.length + 4));
        for (int i = 0; i < labels.length; i++) {
            final double my = y + 18 * i - 4;
            g.setColor(colors[i]);
            switch (i < marks.length() ? marks.charAt(i) : 'b') {
                case 'l' -> {
                    g.setStroke(new BasicStroke(2f));
                    g.draw(new Line2D.Double(x, my, x + 14, my));
                }
                case 'd' -> {
                    g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10, new float[] {4, 3},
                        0));
                    g.draw(new Line2D.Double(x, my, x + 14, my));
                }
                case 'o' -> g.fill(new Ellipse2D.Double(x + 3.5, my - 3.5, 7, 7));
                default -> g.fill(new Rectangle2D.Double(x, my - 4, 14, 8));
            }
            g.setStroke(new BasicStroke(1f));
            g.setColor(INK);
            g.drawString(labels[i], (float) (x + 20), (float) (y + 18 * i));
        }
    }

    /** A tick's label: as many decimals as the step needs on a linear axis, powers of ten far from 1 on a log one. */
    private static String label(double v, List<Double> ticks, boolean log) {
        if (v == 0) {
            return "0";
        }
        final double a = Math.abs(v);
        if (log || a >= 1e5) {
            if (a >= 1e-3 && a < 1e5) {
                return plain(v);
            }
            final int e = (int) Math.floor(Math.log10(a) + 1e-9);
            final double m = v / Math.pow(10, e);
            return (Math.abs(m - 1) < 1e-6 ? "" : plain(m) + "×") + "10" + superscript(e);
        }
        final double step = ticks.size() > 1 ? Math.abs(ticks.get(1) - ticks.get(0)) : a;
        int decimals = Math.max(0, (int) Math.ceil(-Math.log10(step) - 1e-9));
        if (Math.abs(step * Math.pow(10, decimals) - Math.rint(step * Math.pow(10, decimals))) > 1e-6) {
            decimals++;
        }
        return String.format(Locale.ROOT, "%." + Math.min(decimals, 6) + "f", v);
    }

    private static String plain(double v) {
        String s = String.format(Locale.ROOT, "%.6f", v);
        s = s.replaceAll("0+$", "").replaceAll("\\.$", "");
        return s;
    }

    static String superscript(int e) {
        final String digits = "⁰¹²³⁴⁵⁶⁷⁸⁹";
        final StringBuilder b = new StringBuilder(e < 0 ? "⁻" : "");
        for (char c : Integer.toString(Math.abs(e)).toCharArray()) {
            b.append(digits.charAt(c - '0'));
        }
        return b.toString();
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

    /** The platform's sans serif: it finds a face for every sign (τ, ⁰, →) where a single font file may not. */
    private static Font font(int style, float size) {
        return new Font(Font.SANS_SERIF, style, 12).deriveFont(style, size);
    }
}
