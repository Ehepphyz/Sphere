package com.sphere.core.commands.components.rootview;

import com.sphere.core.commands.components.imaging.ImagingTheme;
import com.sphere.core.hepstats.HepstatsSettings;
import com.sphere.core.hepstats.Pointed;
import com.sphere.core.hepstats.Sample;
import com.sphere.core.hepstats.ui.HepstatsLens;
import com.sphere.core.hepstats.ui.HepstatsMenu;

import javax.swing.JComponent;
import javax.swing.JPopupMenu;
import javax.swing.ToolTipManager;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

/** Draws a histogram or a graph, with the axes and the probe under the cursor. */
public final class RootPlot extends JComponent {
    private static final long serialVersionUID = 1L;

    public enum Style { BARS, STEPS, POINTS, LINE }

    private static final int LEFT = 74;
    private static final int RIGHT = 22;
    private static final int TOP = 34;
    private static final int BOTTOM = 52;

    private transient RootHistogram histogram;
    private transient RootGraph graph;
    private transient RootGraph2D scatter;
    private String message = "Select an object";

    private Style style = Style.BARS;
    private boolean logY;
    private boolean logX;
    private boolean showErrors = true;
    private boolean showGrid = true;
    private int rebin = 1;

    private int hoverBin = -1;
    private double hoverX;
    private double hoverY;
    private boolean hovering;

    public RootPlot() {
        setOpaque(true);
        ToolTipManager.sharedInstance().registerComponent(this);
        MouseAdapter probe = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                updateProbe(e.getX(), e.getY());
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hovering = false;
                hoverBin = -1;
                repaint();
            }
        };
        addMouseListener(probe);
        addMouseMotionListener(probe);
        // Hepstats: the statistics and errors of what is drawn, by a right click
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                popup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                popup(e);
            }

            private void popup(MouseEvent e) {
                if (!e.isPopupTrigger()) {
                    return;
                }
                final Sample s = hepstatsSample();
                if (s == null) {
                    return;
                }
                final JPopupMenu menu = new JPopupMenu();
                menu.add(HepstatsMenu.menu(hepstatsContext(), () -> s));
                menu.show(RootPlot.this, e.getX(), e.getY());
            }
        });
    }

    // ---- Hepstats -----------------------------------------------------------

    /** The values a histogram of a branch was binned from; null when the plot shows none. */
    private double[] values;
    private transient Object sampleOf;
    private int sampleRebin;
    private transient Sample sample;

    /** The values the histogram shown was binned from (a branch): Hepstats then reads them too, unbinned. */
    public void setValues(double[] v) {
        this.values = v;
        this.sample = null;
    }

    /** A branch's values are a tree's; the rest is a plot's. */
    public HepstatsSettings.Context hepstatsContext() {
        return values != null ? HepstatsSettings.Context.TREE : HepstatsSettings.Context.PLOT;
    }

    /** What is drawn, as Hepstats reads it, at the mouse's x when it is over the frame; null when it reads none of it. */
    public Sample hepstatsSample() {
        final Object of = histogram != null ? histogram : graph != null ? graph : scatter;
        if (of == null) {
            return null;
        }
        if (sample == null || sampleOf != of || sampleRebin != rebin) {
            sample = buildSample();
            sampleOf = of;
            sampleRebin = rebin;
        }
        if (sample == null) {
            return null;
        }
        return hovering ? sample.at(hoverX) : sample;
    }

    private Sample buildSample() {
        if (histogram != null) {
            final RootHistogram h = effective();
            final int n = h == null ? 0 : h.xAxis.bins;
            if (h == null || h.dimensions != 1 || n <= 0) {
                return null;
            }
            final double[] edges = new double[n + 1];
            for (int i = 0; i <= n; i++) {
                edges[i] = h.xAxis.edge(i);
            }
            final double[] counts = new double[n];
            final double[] errors = h.sumw2.length == h.contents.length ? new double[n] : null;
            for (int b = 1; b <= n; b++) {
                counts[b - 1] = h.content(b);
                if (errors != null) {
                    errors[b - 1] = h.error(b);
                }
            }
            final Sample s = Sample.histogram(h.name.isEmpty() ? h.title : h.name, edges, counts, errors);
            return values == null ? s : s.withValues(values, null);
        }
        if (graph != null && graph.size() > 0) {
            final int n = graph.size();
            double[] ex = null;
            double[] ey = null;
            if (graph.hasWidths()) {
                ex = new double[n];
                for (int i = 0; i < n; i++) {
                    ex[i] = 0.5 * (graph.widthLow(i) + graph.widthHigh(i));
                }
            }
            if (graph.hasErrors()) {
                ey = new double[n];
                for (int i = 0; i < n; i++) {
                    ey[i] = 0.5 * (graph.errorLow(i) + graph.errorHigh(i));
                }
            }
            return Sample.points(graph.name.isEmpty() ? graph.title : graph.name, graph.x, graph.y, ex, ey);
        }
        if (scatter != null && scatter.x.length > 0) {
            return Sample.points(scatter.name.isEmpty() ? scatter.title : scatter.name, scatter.x, scatter.y, null, null);
        }
        return null;
    }

    // ---- what to draw ------------------------------------------------------

    public void showHistogram(RootHistogram h) {
        this.values = null;
        this.histogram = h;
        this.graph = null;
        this.scatter = null;
        this.message = null;
        repaint();
    }

    public void showGraph(RootGraph g) {
        this.values = null;
        this.graph = g;
        this.histogram = null;
        this.scatter = null;
        this.message = null;
        this.style = Style.POINTS;
        repaint();
    }

    /** Points carrying a third value, drawn with that value as their color. */
    public void showGraph2D(RootGraph2D g) {
        this.values = null;
        this.scatter = g;
        this.graph = null;
        this.histogram = null;
        this.message = null;
        this.style = Style.POINTS;
        repaint();
    }

    public RootGraph2D getGraph2D() {
        return scatter;
    }

    public void showMessage(String text) {
        this.values = null;
        this.histogram = null;
        this.graph = null;
        this.scatter = null;
        this.message = text;
        repaint();
    }

    public RootHistogram getHistogram() {
        return histogram;
    }

    public RootGraph getGraph() {
        return graph;
    }

    public boolean hasContent() {
        return histogram != null || graph != null || scatter != null;
    }

    public void setStyle(Style style) {
        this.style = style;
        repaint();
    }

    public Style getStyle() {
        return style;
    }

    public void setLogY(boolean on) {
        this.logY = on;
        repaint();
    }

    public boolean isLogY() {
        return logY;
    }

    public void setLogX(boolean on) {
        this.logX = on;
        repaint();
    }

    public boolean isLogX() {
        return logX;
    }

    public void setShowErrors(boolean on) {
        this.showErrors = on;
        repaint();
    }

    public boolean isShowErrors() {
        return showErrors;
    }

    public void setShowGrid(boolean on) {
        this.showGrid = on;
        repaint();
    }

    public boolean isShowGrid() {
        return showGrid;
    }

    public void setRebin(int factor) {
        this.rebin = Math.max(1, factor);
        repaint();
    }

    public int getRebin() {
        return rebin;
    }

    /** The histogram actually drawn, after any grouping. */
    public RootHistogram effective() {
        return histogram == null ? null : histogram.rebin(rebin);
    }

    // ---- painting ----------------------------------------------------------

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                               RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                               RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(ImagingTheme.canvasGround());
            g.fillRect(0, 0, getWidth(), getHeight());

            if (message != null) {
                g.setColor(ImagingTheme.subduedText());
                g.setFont(ImagingTheme.uiFont(Font.PLAIN, 12f));
                final int width = g.getFontMetrics().stringWidth(message);
                g.drawString(message, (getWidth() - width) / 2, getHeight() / 2);
                return;
            }
            if (histogram != null && histogram.dimensions >= 2) {
                paintHistogram2D(g, histogram);
            } else if (histogram != null) {
                paintHistogram(g, effective());
            } else if (graph != null) {
                paintGraph(g, graph);
            } else if (scatter != null) {
                paintScatter(g, scatter);
            }
        } finally {
            g.dispose();
        }
    }

    private Rectangle frame() {
        return new Rectangle(LEFT, TOP,
                             Math.max(10, getWidth() - LEFT - RIGHT),
                             Math.max(10, getHeight() - TOP - BOTTOM));
    }

    private void paintHistogram(Graphics2D g, RootHistogram h) {
        final Rectangle box = frame();
        final int n = h.xAxis.bins;
        if (n <= 0) {
            return;
        }
        final RootPlotSense sense = RootPlotSense.of(h);
        if (sense.nothingOnAxis()) {
            // The axis the histogram was booked with, and why nothing stands on it:
            // an empty frame read as a viewer that failed.
            paintFrame(g, box, h.xAxis.min, h.xAxis.max, 0, 1, h);
            paintVerdict(g, box, sense.verdict(h), sense.verdictDetail(h));
            final java.util.List<Rectangle2D> taken = new java.util.ArrayList<>();
            paintEdgeShares(g, box, sense, taken);
            paintTitle(g, h.title.isEmpty() ? h.name : h.title, box);
            return;
        }

        double top = h.maxContent();
        double bottom = Math.min(0, h.minContent());
        if (showErrors && style != Style.LINE) {
            // Room for the bars above the tallest bin and below the deepest
            // negative one, otherwise they get cut off.
            for (int bin = 1; bin <= n; bin++) {
                final double v = h.content(bin);
                if (v != 0) {
                    top = Math.max(top, v + h.error(bin));
                    if (v < 0) {
                        bottom = Math.min(bottom, v - h.error(bin));
                    }
                }
            }
        }
        if (logY) {
            bottom = positiveFloor(h);
            top = Math.max(top, bottom * 10);
        }
        if (top <= bottom) {
            top = bottom + 1;
        }
        top += (top - bottom) * 0.08;
        final boolean tags = sense.tagsBars();
        if (tags) {
            // Room for the values (and the particle names) written above the bars.
            if (logY) {
                top *= sense.codes ? 30 : 8;
            } else {
                top += (top - bottom) * (sense.codes ? 0.16 : 0.08);
            }
        }
        if (!logY && bottom < 0) {
            bottom -= (top - bottom) * 0.03;
        }

        paintFrame(g, box, h.xAxis.min, h.xAxis.max, bottom, top, h);

        final Color fill = new Color(0x3B82F6);
        final Color line = new Color(0x93C5FD);
        final Color negative = new Color(0xF59E0B);
        // Bars stand on zero, and hang below it for negative weights; on a log
        // scale they stand on the bottom of the frame.
        final double base = logY ? bottom : Math.max(bottom, Math.min(0, top));
        final int yBase = (int) Math.round(mapY(base, bottom, top, box));
        final java.util.List<Rectangle2D> taken = new java.util.ArrayList<>();
        final java.awt.Shape clip = g.getClip();
        g.clip(new Rectangle(box.x, box.y, box.width + 1, box.height + 1));

        for (int bin = 1; bin <= n; bin++) {
            final double value = h.content(bin);
            if (value == 0) {
                continue;
            }
            final int x0 = (int) Math.round(mapX(h.xAxis.edge(bin - 1), h.xAxis.min, h.xAxis.max, box));
            final int x1 = (int) Math.round(mapX(h.xAxis.edge(bin), h.xAxis.min, h.xAxis.max, box));
            final int y = (int) Math.round(mapY(value, bottom, top, box));
            // A filled bin is never thinner than two pixels: a spike stays in sight.
            final int width = Math.max(2, x1 - x0);
            final int left = x1 - x0 >= 2 ? x0 : (x0 + x1) / 2 - 1;
            final Rectangle bar = new Rectangle(left, Math.min(y, yBase), width, Math.max(1, Math.abs(yBase - y)));
            taken.add(bar);
            if (style == Style.BARS) {
                g.setColor(bin - 1 == hoverBin ? line : value < 0 ? negative : fill);
                g.fill(bar);
            }
        }

        if (style == Style.STEPS || style == Style.LINE) {
            g.setColor(line);
            g.setStroke(new BasicStroke(1.8f));
            Path2D.Double path = new Path2D.Double();
            boolean started = false;
            for (int bin = 1; bin <= n; bin++) {
                final double value = h.content(bin);
                final double xa = mapX(h.xAxis.edge(bin - 1), h.xAxis.min, h.xAxis.max, box);
                final double xb = mapX(h.xAxis.edge(bin), h.xAxis.min, h.xAxis.max, box);
                final double y = mapY(value, bottom, top, box);
                if (!started) {
                    path.moveTo(xa, y);
                    started = true;
                } else if (style == Style.STEPS) {
                    path.lineTo(xa, y);
                }
                if (style == Style.STEPS) {
                    path.lineTo(xb, y);
                } else {
                    path.lineTo((xa + xb) / 2, y);
                }
            }
            g.draw(path);
        }

        if (showErrors && style != Style.LINE) {
            g.setColor(new Color(0xE2E8F0));
            g.setStroke(new BasicStroke(1f));
            for (int bin = 1; bin <= n; bin++) {
                final double value = h.content(bin);
                final double err = h.error(bin);
                if (err <= 0 || value == 0) {
                    continue;
                }
                final double cx = mapX(h.xAxis.center(bin - 1), h.xAxis.min, h.xAxis.max, box);
                final double ya = mapY(value - err, bottom, top, box);
                final double yb = mapY(value + err, bottom, top, box);
                g.draw(new Line2D.Double(cx, ya, cx, yb));
                g.draw(new Line2D.Double(cx - 3, ya, cx + 3, ya));
                g.draw(new Line2D.Double(cx - 3, yb, cx + 3, yb));
                taken.add(new Rectangle2D.Double(cx - 3, Math.min(ya, yb), 6, Math.abs(yb - ya)));
            }
        }

        if (style == Style.POINTS) {
            // Points are drawn as points: the error bars alone left a bin
            // without an error invisible.
            for (int bin = 1; bin <= n; bin++) {
                final double value = h.content(bin);
                if (value == 0) {
                    continue;
                }
                final double cx = mapX(h.xAxis.center(bin - 1), h.xAxis.min, h.xAxis.max, box);
                final double cy = mapY(value, bottom, top, box);
                g.setColor(bin - 1 == hoverBin ? line : value < 0 ? negative : fill);
                g.fill(new java.awt.geom.Ellipse2D.Double(cx - 3, cy - 3, 6, 6));
            }
        }

        if (!logY && bottom < 0 && top > 0) {
            // Where zero is, once bars hang below it.
            g.setColor(ImagingTheme.subduedText());
            g.setStroke(new BasicStroke(1f));
            g.draw(new Line2D.Double(box.x, yBase, box.getMaxX(), yBase));
        }
        g.setClip(clip);

        if (tags) {
            paintTags(g, h, sense, box, bottom, top, taken);
        }
        paintEdgeShares(g, box, sense, taken);
        paintTitle(g, h.title.isEmpty() ? h.name : h.title, box);
        final Rectangle stats = paintStatBox(g, h, sense, box, taken);
        paintHints(g, box, sense.hints(logY), stats, taken);
        paintProbeLine(g, box);
    }

    /**
     * What the plot says in place of bars it does not have: a sentence in the
     * middle of the frame, and what the histogram was booked for under it.
     */
    private void paintVerdict(Graphics2D g, Rectangle box, String verdict, String detail) {
        final Font big = ImagingTheme.uiFont(Font.BOLD, 13f);
        final Font small = ImagingTheme.uiFont(Font.PLAIN, 11f);
        final int wide = Math.max(g.getFontMetrics(big).stringWidth(verdict), g.getFontMetrics(small).stringWidth(detail));
        final int w = Math.min(box.width - 16, wide + 36);
        final int hgt = 54;
        final int x = box.x + (box.width - w) / 2;
        final int y = box.y + (box.height - hgt) / 2;
        g.setColor(new Color(0xE0101418, true));
        g.fillRoundRect(x, y, w, hgt, 10, 10);
        g.setColor(new Color(0xF59E0B));
        g.drawRoundRect(x, y, w, hgt, 10, 10);
        g.setFont(big);
        g.setColor(ImagingTheme.text());
        g.drawString(fit(g, verdict, w - 20), x + (w - Math.min(w - 20, g.getFontMetrics().stringWidth(verdict))) / 2, y + 23);
        g.setFont(small);
        g.setColor(ImagingTheme.subduedText());
        g.drawString(fit(g, detail, w - 20), x + (w - Math.min(w - 20, g.getFontMetrics().stringWidth(detail))) / 2, y + 41);
    }

    /**
     * The value of each filled bin above it (below it when negative): with a
     * dozen bins or fewer, a bar too short or too thin to see still says what
     * it holds. On a particle-code axis each bar first gets its particle's
     * name (or its code when the table does not know it), then its value
     * above the name where there is room; the value always stays in the
     * tooltip. Tags never cover one another: the larger contents are placed
     * first.
     */
    private void paintTags(Graphics2D g, RootHistogram h, RootPlotSense sense, Rectangle box,
                           double bottom, double top, java.util.List<Rectangle2D> taken) {
        final Font font = ImagingTheme.uiFont(Font.PLAIN, 10f);
        final Font bold = ImagingTheme.uiFont(Font.BOLD, 11f);
        final java.util.List<Integer> order = new java.util.ArrayList<>();
        for (int bin = 1; bin <= h.xAxis.bins; bin++) {
            if (h.content(bin) != 0) {
                order.add(bin);
            }
        }
        order.sort((a, b) -> Double.compare(Math.abs(h.content(b)), Math.abs(h.content(a))));
        final java.util.List<Rectangle2D> placed = new java.util.ArrayList<>();
        // Where each bar's tag starts: just past the end of its error bar.
        final java.util.Map<Integer, Double> edge = new java.util.HashMap<>();
        for (int bin : order) {
            final double value = h.content(bin);
            edge.put(bin, mapY(value + (showErrors && style != Style.LINE ? Math.signum(value) * h.error(bin) : 0),
                               bottom, top, box));
        }
        if (sense.codes) {
            for (int bin : order) {
                final int code = RootPdg.codeOf(h, bin);
                final String latex = RootPdg.name(code);
                final java.awt.font.TextLayout name =
                    RootLatex.layout(latex != null ? latex : Integer.toString(code), bold, g.getFontRenderContext());
                if (name == null) {
                    continue;
                }
                final double value = h.content(bin);
                final Rectangle2D tag = tagBox(box, mapX(h.xAxis.center(bin - 1), h.xAxis.min, h.xAxis.max, box),
                                               edge.get(bin), value, name.getAdvance() + 6, 16);
                if (free(tag, placed)) {
                    placed.add(tag);
                    taken.add(tag);
                    g.setColor(latex != null ? new Color(0xFDE68A) : ImagingTheme.subduedText());
                    name.draw(g, (float) (tag.getCenterX() - name.getAdvance() / 2), (float) tag.getY() + 12);
                    // The value goes beyond the name.
                    edge.put(bin, value >= 0 ? tag.getY() : tag.getMaxY());
                }
            }
        }
        g.setFont(font);
        for (int bin : order) {
            final double value = h.content(bin);
            final String number = format(value);
            final int width = g.getFontMetrics().stringWidth(number);
            final double cx = mapX(h.xAxis.center(bin - 1), h.xAxis.min, h.xAxis.max, box);
            final Rectangle2D tag = tagBox(box, cx, edge.get(bin), value, width + 6, 14);
            if (!free(tag, placed)) {
                continue;
            }
            placed.add(tag);
            taken.add(tag);
            g.setColor(value < 0 ? new Color(0xF59E0B) : ImagingTheme.text());
            g.drawString(number, (float) (cx - width / 2.0), (float) tag.getY() + 11);
        }
    }

    /** A tag of that size beside a bar's end: above it for a positive value, below for a negative one, kept in the frame. */
    private static Rectangle2D tagBox(Rectangle box, double cx, double end, double value, double w, double hgt) {
        double y = value >= 0 ? end - hgt - 1 : end + 1;
        y = Math.max(box.y + 2, Math.min(box.getMaxY() - hgt - 2, y));
        return new Rectangle2D.Double(cx - w / 2, y, w, hgt);
    }

    private static boolean free(Rectangle2D tag, java.util.List<Rectangle2D> placed) {
        for (Rectangle2D other : placed) {
            if (other.intersects(tag)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Content outside the axis, counted at the edge it left by: a histogram
     * whose filling ran past its range otherwise looks complete.
     */
    private void paintEdgeShares(Graphics2D g, Rectangle box, RootPlotSense sense, java.util.List<Rectangle2D> taken) {
        g.setFont(ImagingTheme.uiFont(Font.BOLD, 10f));
        if (sense.shareUnder >= 0.01) {
            final String text = "◀ " + RootPlotSense.percent(sense.shareUnder) + " below";
            taken.add(badge(g, text, box.x + 6, (int) box.getMaxY() - 24));
        }
        if (sense.shareOver >= 0.01) {
            final String text = RootPlotSense.percent(sense.shareOver) + " above ▶";
            final int w = g.getFontMetrics().stringWidth(text) + 12;
            taken.add(badge(g, text, (int) box.getMaxX() - 6 - w, (int) box.getMaxY() - 24));
        }
    }

    /** A small amber note on a dark ground, its top left at (x, y); where it went. */
    private static Rectangle badge(Graphics2D g, String text, int x, int y) {
        final int w = g.getFontMetrics().stringWidth(text) + 12;
        final Rectangle r = new Rectangle(x, y, w, 18);
        g.setColor(new Color(0xE0101418, true));
        g.fillRoundRect(r.x, r.y, r.width, r.height, 8, 8);
        g.setColor(new Color(0xF59E0B));
        g.drawRoundRect(r.x, r.y, r.width, r.height, 8, 8);
        g.drawString(text, x + 6, y + 13);
        return r;
    }

    /** The remarks of the reading, in the top corner the statistics left free. */
    private void paintHints(Graphics2D g, Rectangle box, java.util.List<String> hints, Rectangle stats,
                            java.util.List<Rectangle2D> taken) {
        if (hints.isEmpty()) {
            return;
        }
        g.setFont(ImagingTheme.uiFont(Font.PLAIN, 10f));
        final boolean statsLeft = stats != null && stats.x < box.getCenterX();
        int y = box.y + 8;
        for (String hint : hints) {
            final int w = g.getFontMetrics().stringWidth(hint) + 12;
            final int x = statsLeft ? (int) box.getMaxX() - 8 - w : box.x + 8;
            final Rectangle r = new Rectangle(x, y, w, 16);
            if (stats != null && stats.intersects(r)) {
                break;
            }
            g.setColor(new Color(0xC0101418, true));
            g.fillRoundRect(r.x, r.y, r.width, r.height, 8, 8);
            g.setColor(ImagingTheme.subduedText());
            g.drawString(hint, x + 6, y + 12);
            taken.add(r);
            y += 19;
        }
    }

    /** Text cut with an ellipsis to fit a width. */
    private static String fit(Graphics2D g, String text, int width) {
        if (g.getFontMetrics().stringWidth(text) <= width) {
            return text;
        }
        String cut = text;
        while (cut.length() > 1 && g.getFontMetrics().stringWidth(cut + "…") > width) {
            cut = cut.substring(0, cut.length() - 1);
        }
        return cut + "…";
    }

    /** The width the color scale takes on the right of a two dimensional plot. */
    private static final int SCALE = 58;

    /**
     * Draws a two dimensional histogram as a map of colored cells.
     *
     * Drawing it along a single axis would show a sum that nobody asked for, so
     * the second axis gets its own direction and the contents a color.
     */
    private void paintHistogram2D(Graphics2D g, RootHistogram h) {
        final int nx = h.xAxis.bins;
        final int ny = h.yAxis.bins;
        if (nx <= 0 || ny <= 0) {
            return;
        }
        Rectangle box = frame();
        final RootPlotSense sense = RootPlotSense.of(h);
        if (sense.empty || sense.weightless) {
            paintFrame(g, box, h.xAxis.min, h.xAxis.max, h.yAxis.min, h.yAxis.max, h);
            paintVerdict(g, box, sense.verdict(h), String.format(Locale.ROOT, "%d by %d cells, %s entries",
                nx, ny, RootPlotSense.count(h.entries)));
            paintTitle(g, h.title.isEmpty() ? h.name : h.title, box);
            return;
        }
        box.width = Math.max(10, box.width - SCALE);

        double top = Double.NEGATIVE_INFINITY;
        double bottom = Double.POSITIVE_INFINITY;
        for (int j = 1; j <= ny; j++) {
            for (int i = 1; i <= nx; i++) {
                final double v = h.content2D(i, j);
                top = Math.max(top, v);
                bottom = Math.min(bottom, v);
            }
        }
        if (!(top > bottom)) {
            top = bottom + 1;
        }

        paintFrame(g, box, h.xAxis.min, h.xAxis.max, h.yAxis.min, h.yAxis.max, h);

        for (int j = 1; j <= ny; j++) {
            final double y0 = mapY(h.yAxis.edge(j - 1), h.yAxis.min, h.yAxis.max, box);
            final double y1 = mapY(h.yAxis.edge(j), h.yAxis.min, h.yAxis.max, box);
            for (int i = 1; i <= nx; i++) {
                final double v = h.content2D(i, j);
                if (v == 0) {
                    continue;
                }
                final double x0 = mapX(h.xAxis.edge(i - 1), h.xAxis.min, h.xAxis.max, box);
                final double x1 = mapX(h.xAxis.edge(i), h.xAxis.min, h.xAxis.max, box);
                g.setColor(ramp((v - bottom) / (top - bottom)));
                g.fill(new Rectangle2D.Double(Math.min(x0, x1), Math.min(y0, y1),
                                              Math.abs(x1 - x0) + 1,
                                              Math.abs(y1 - y0) + 1));
            }
        }

        g.setColor(ImagingTheme.border());
        g.drawRect(box.x, box.y, box.width, box.height);
        paintColorScale(g, box, bottom, top);
        paintTitle(g, h.title.isEmpty() ? h.name : h.title, box);
    }

    /** The bar on the right that says which color means what. */
    private void paintColorScale(Graphics2D g, Rectangle box,
                                 double bottom, double top) {
        final int x = (int) box.getMaxX() + 16;
        final int width = 14;
        for (int y = box.y; y < box.getMaxY(); y++) {
            final double at = 1.0 - (y - box.y) / (double) box.height;
            g.setColor(ramp(at));
            g.drawLine(x, y, x + width, y);
        }
        g.setColor(ImagingTheme.border());
        g.drawRect(x, box.y, width, box.height);

        g.setFont(ImagingTheme.uiFont(Font.PLAIN, 10f));
        g.setColor(ImagingTheme.subduedText());
        final double[] marks = ticks(bottom, top, false);
        final int decimals = decimalsFor(marks);
        for (double mark : marks) {
            final double at = (mark - bottom) / (top - bottom);
            if (at < 0 || at > 1) {
                continue;
            }
            final int y = (int) (box.getMaxY() - at * box.height);
            g.drawLine(x + width, y, x + width + 3, y);
            g.drawString(formatTick(mark, decimals), x + width + 6, y + 4);
        }
    }

    /** Dark blue through green to yellow, the way a density map usually reads. */
    private static Color ramp(double at) {
        final double t = Math.max(0, Math.min(1, at));
        final int r = (int) Math.round(255 * Math.max(0, Math.min(1, 1.6 * t - 0.45)));
        final int g = (int) Math.round(255 * Math.max(0, Math.min(1, 1.25 * t)));
        final int b = (int) Math.round(255 * Math.max(0, Math.min(1,
                          t < 0.5 ? 0.35 + 0.9 * t : 1.6 - 2.4 * t)));
        return new Color(r, g, b);
    }

    /** A TGraph2D: the points where they belong, the third value as color. */
    private void paintScatter(Graphics2D g, RootGraph2D gr) {
        final int n = gr.size();
        if (n == 0) {
            return;
        }
        Rectangle box = frame();
        box.width = Math.max(10, box.width - SCALE);

        double xa = gr.minX();
        double xb = gr.maxX();
        double ya = gr.minY();
        double yb = gr.maxY();
        final double xPad = (xb - xa) * 0.05 + (xb == xa ? 1 : 0);
        final double yPad = (yb - ya) * 0.05 + (yb == ya ? 1 : 0);
        xa -= xPad;
        xb += xPad;
        ya -= yPad;
        yb += yPad;

        final double za = gr.minZ();
        double zb = gr.maxZ();
        if (zb <= za) {
            zb = za + 1;
        }

        paintFrame(g, box, xa, xb, ya, yb, null);

        for (int i = 0; i < n; i++) {
            final double px = mapX(gr.x[i], xa, xb, box);
            final double py = mapY(gr.y[i], ya, yb, box);
            g.setColor(ramp((gr.z[i] - za) / (zb - za)));
            g.fill(new java.awt.geom.Ellipse2D.Double(px - 3.5, py - 3.5, 7, 7));
        }

        paintColorScale(g, box, za, zb);
        paintTitle(g, gr.title.isEmpty() ? gr.name : gr.title, box);
    }

    private void paintGraph(Graphics2D g, RootGraph gr) {
        final Rectangle box = frame();
        final int n = gr.size();
        if (n == 0) {
            return;
        }
        double xLow = gr.minX();
        double xHigh = gr.maxX();
        double yLow = gr.minY();
        double yHigh = gr.maxY();
        if (showErrors && gr.hasErrors()) {
            // Room for the bars, otherwise the longest ones get cut off.
            for (int i = 0; i < n; i++) {
                yLow = Math.min(yLow, gr.y[i] - gr.errorLow(i));
                yHigh = Math.max(yHigh, gr.y[i] + gr.errorHigh(i));
            }
        }
        if (showErrors && gr.hasWidths()) {
            for (int i = 0; i < n; i++) {
                xLow = Math.min(xLow, gr.x[i] - gr.widthLow(i));
                xHigh = Math.max(xHigh, gr.x[i] + gr.widthHigh(i));
            }
        }
        final double xPad = (xHigh - xLow) * 0.05 + (xHigh == xLow ? 1 : 0);
        final double yPad = (yHigh - yLow) * 0.08 + (yHigh == yLow ? 1 : 0);
        xLow -= xPad;
        xHigh += xPad;
        yLow -= yPad;
        yHigh += yPad;
        if (logY) {
            yLow = Math.max(yLow, smallestPositive(gr.y) / 2);
        }

        paintFrame(g, box, xLow, xHigh, yLow, yHigh, null);

        g.setColor(new Color(0x34D399));
        g.setStroke(new BasicStroke(1.8f));
        Path2D.Double path = new Path2D.Double();
        for (int i = 0; i < n; i++) {
            final double px = mapX(gr.x[i], xLow, xHigh, box);
            final double py = mapY(gr.y[i], yLow, yHigh, box);
            if (i == 0) {
                path.moveTo(px, py);
            } else {
                path.lineTo(px, py);
            }
        }
        if (style == Style.LINE || style == Style.STEPS) {
            g.draw(path);
        }

        for (int i = 0; i < n; i++) {
            final double px = mapX(gr.x[i], xLow, xHigh, box);
            final double py = mapY(gr.y[i], yLow, yHigh, box);
            if (showErrors && gr.hasErrors()) {
                final double ya = mapY(gr.y[i] - gr.errorLow(i), yLow, yHigh, box);
                final double yb = mapY(gr.y[i] + gr.errorHigh(i), yLow, yHigh, box);
                g.setColor(new Color(0xA7F3D0));
                g.draw(new Line2D.Double(px, ya, px, yb));
                g.draw(new Line2D.Double(px - 3, ya, px + 3, ya));
                g.draw(new Line2D.Double(px - 3, yb, px + 3, yb));
            }
            if (showErrors && gr.hasWidths()) {
                final double xa = mapX(gr.x[i] - gr.widthLow(i), xLow, xHigh, box);
                final double xb = mapX(gr.x[i] + gr.widthHigh(i), xLow, xHigh, box);
                g.setColor(new Color(0xA7F3D0));
                g.draw(new Line2D.Double(xa, py, xb, py));
                g.draw(new Line2D.Double(xa, py - 3, xa, py + 3));
                g.draw(new Line2D.Double(xb, py - 3, xb, py + 3));
            }
            g.setColor(new Color(0x34D399));
            g.fill(new java.awt.geom.Ellipse2D.Double(px - 3, py - 3, 6, 6));
        }

        paintTitle(g, gr.title.isEmpty() ? gr.name : gr.title, box);
        paintProbeLine(g, box);
    }

    private void paintFrame(Graphics2D g, Rectangle box,
                            double xLow, double xHigh, double yLow, double yHigh,
                            RootHistogram h) {
        this.xLow = xLow;
        this.xHigh = xHigh;
        this.yLow = yLow;
        this.yHigh = yHigh;

        g.setColor(new Color(0x141618));
        g.fillRect(box.x, box.y, box.width, box.height);

        g.setFont(ImagingTheme.uiFont(Font.PLAIN, 10f));
        final boolean categories = h != null && h.dimensions == 1 && h.xAxis.hasLabels() && !logX;
        final double[] xTicks = categories ? new double[0] : ticks(xLow, xHigh, logX);
        final double[] yTicks = ticks(yLow, yHigh, logY);
        final FontMetrics fm = g.getFontMetrics();
        final String[] xNumbers = numbers(xTicks, xLow, xHigh, logX, box.width, fm::stringWidth);
        final String[] yNumbers = numbers(yTicks, yLow, yHigh, logY, box.height, s -> fm.getAscent());
        if (categories) {
            paintCategories(g, box, h);
        }

        for (int i = 0; i < xTicks.length; i++) {
            final double px = mapX(xTicks[i], xLow, xHigh, box);
            if (px < box.x - 1 || px > box.getMaxX() + 1) {
                continue;
            }
            if (showGrid) {
                g.setColor(new Color(0x22FFFFFF, true));
                g.draw(new Line2D.Double(px, box.y, px, box.getMaxY()));
            }
            g.setColor(ImagingTheme.subduedText());
            g.draw(new Line2D.Double(px, box.getMaxY(), px, box.getMaxY() + 5));
            final String label = xNumbers[i];
            final int width = g.getFontMetrics().stringWidth(label);
            g.drawString(label, (int) (px - width / 2.0), (int) box.getMaxY() + 18);
        }

        for (int i = 0; i < yTicks.length; i++) {
            final double py = mapY(yTicks[i], yLow, yHigh, box);
            if (py < box.y - 1 || py > box.getMaxY() + 1) {
                continue;
            }
            if (showGrid) {
                g.setColor(new Color(0x22FFFFFF, true));
                g.draw(new Line2D.Double(box.x, py, box.getMaxX(), py));
            }
            g.setColor(ImagingTheme.subduedText());
            g.draw(new Line2D.Double(box.x - 5, py, box.x, py));
            final String label = yNumbers[i];
            final int width = g.getFontMetrics().stringWidth(label);
            g.drawString(label, box.x - 9 - width, (int) py + 4);
        }

        g.setColor(ImagingTheme.border());
        g.setStroke(new BasicStroke(1f));
        g.drawRect(box.x, box.y, box.width, box.height);

        if (h != null) {
            final String xTitle = h.xAxis.title.isEmpty() ? "" : h.xAxis.title;
            final java.awt.font.TextLayout layout = xTitle.isEmpty() ? null
                : RootLatex.layout(xTitle, ImagingTheme.uiFont(Font.PLAIN, 11f), g.getFontRenderContext());
            if (layout != null) {
                g.setColor(ImagingTheme.text());
                layout.draw(g, box.x + (box.width - layout.getAdvance()) / 2, (float) box.getMaxY() + 36);
            }
        }
    }

    /**
     * A labeled axis: each bin's name under it, in place of numbers that mean
     * nothing for a list of categories. Names too long for their bin are cut,
     * and when the bins are too narrow for all of them, every few are shown.
     */
    private void paintCategories(Graphics2D g, Rectangle box, RootHistogram h) {
        final int n = h.xAxis.bins;
        final double binWidth = box.width / (double) Math.max(1, n);
        final int step = Math.max(1, (int) Math.ceil(28 / Math.max(1e-9, binWidth)));
        final int room = (int) Math.max(12, binWidth * step - 4);
        for (int bin = 1; bin <= n; bin += step) {
            final String label = h.xAxis.label(bin);
            final double px = mapX(h.xAxis.center(bin - 1), h.xAxis.min, h.xAxis.max, box);
            g.setColor(ImagingTheme.subduedText());
            g.draw(new Line2D.Double(px, box.getMaxY(), px, box.getMaxY() + 4));
            if (label == null || label.isEmpty()) {
                continue;
            }
            final String shown = fit(g, RootLatex.text(label), room);
            final int width = g.getFontMetrics().stringWidth(shown);
            g.setColor(ImagingTheme.text());
            g.drawString(shown, (int) (px - width / 2.0), (int) box.getMaxY() + 18);
        }
    }

    private double xLow;
    private double xHigh;
    private double yLow;
    private double yHigh;

    private void paintTitle(Graphics2D g, String title, Rectangle box) {
        if (title == null || title.isEmpty()) {
            return;
        }
        // p_{T}, #eta, E_{T}^{miss}: the title as TLatex sets it, not as typed.
        final java.awt.font.TextLayout layout =
            RootLatex.layout(title, ImagingTheme.uiFont(Font.BOLD, 12f), g.getFontRenderContext());
        if (layout == null) {
            return;
        }
        g.setColor(ImagingTheme.text());
        layout.draw(g, box.x + (box.width - layout.getAdvance()) / 2, box.y - 12);
    }

    /**
     * The box ROOT puts in the corner: entries, mean, standard deviation, and
     * what else the histogram needs said -- the sum of weights when the bins
     * hold weights, the content outside the axis when there is some. A list
     * of categories or of particle codes has no mean worth giving. The box
     * goes to the corner where it covers the least of what is drawn, so the
     * only bar of a spike at the edge is not hidden under it.
     */
    private Rectangle paintStatBox(Graphics2D g, RootHistogram h, RootPlotSense sense, Rectangle box,
                                   java.util.List<Rectangle2D> taken) {
        final java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add("entries  " + format(h.entries));
        if (!sense.labeled && !sense.codes) {
            lines.add("mean     " + format(h.mean()));
            lines.add("std dev  " + format(h.stdDev()));
        }
        if (sense.weighted) {
            lines.add("sum w    " + format(sense.inside));
        }
        if (!sense.profile && h.underflow() != 0) {
            lines.add("under    " + format(h.underflow()));
        }
        if (!sense.profile && h.overflow() != 0) {
            lines.add("over     " + format(h.overflow()));
        }
        g.setFont(ImagingTheme.uiFont(Font.PLAIN, 10f));
        int width = 0;
        for (String line : lines) {
            width = Math.max(width, g.getFontMetrics().stringWidth(line));
        }
        final int w = width + 16;
        final int hgt = lines.size() * 14 + 10;
        final Rectangle[] corners = {
            new Rectangle((int) box.getMaxX() - w - 8, box.y + 8, w, hgt),
            new Rectangle(box.x + 8, box.y + 8, w, hgt),
            new Rectangle((int) box.getMaxX() - w - 8, box.y + (box.height - hgt) / 2, w, hgt),
            new Rectangle(box.x + 8, box.y + (box.height - hgt) / 2, w, hgt)
        };
        Rectangle best = corners[0];
        double least = Double.POSITIVE_INFINITY;
        for (Rectangle corner : corners) {
            double covered = 0;
            for (Rectangle2D r : taken) {
                final Rectangle2D overlap = corner.createIntersection(r);
                if (!overlap.isEmpty()) {
                    covered += overlap.getWidth() * overlap.getHeight();
                }
            }
            // The usual corner unless another covers clearly less.
            if (covered < least - 1) {
                least = covered;
                best = corner;
            }
        }
        g.setColor(new Color(0xD0000000, true));
        g.fillRect(best.x, best.y, best.width, best.height);
        g.setColor(ImagingTheme.border());
        g.drawRect(best.x, best.y, best.width, best.height);
        g.setColor(ImagingTheme.text());
        for (int i = 0; i < lines.size(); i++) {
            g.drawString(lines.get(i), best.x + 8, best.y + 18 + i * 14);
        }
        return best;
    }

    private void paintProbeLine(Graphics2D g, Rectangle box) {
        if (!hovering) {
            return;
        }
        final double px = mapX(hoverX, xLow, xHigh, box);
        if (px < box.x || px > box.getMaxX()) {
            return;
        }
        g.setColor(new Color(0x66FBBF24, true));
        g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                                    1f, new float[] {3f, 3f}, 0f));
        g.draw(new Line2D.Double(px, box.y, px, box.getMaxY()));
    }

    // ---- geometry ----------------------------------------------------------

    private double mapX(double value, double low, double high, Rectangle box) {
        if (logX && low > 0 && high > 0 && value > 0) {
            final double la = Math.log10(low);
            final double lb = Math.log10(high);
            return box.x + (Math.log10(value) - la) / (lb - la) * box.width;
        }
        if (high == low) {
            return box.x;
        }
        return box.x + (value - low) / (high - low) * box.width;
    }

    private double mapY(double value, double low, double high, Rectangle box) {
        if (logY && low > 0 && high > 0) {
            final double v = Math.max(value, low);
            final double la = Math.log10(low);
            final double lb = Math.log10(high);
            return box.getMaxY() - (Math.log10(v) - la) / (lb - la) * box.height;
        }
        if (high == low) {
            return box.getMaxY();
        }
        return box.getMaxY() - (value - low) / (high - low) * box.height;
    }

    private double unmapX(double px, Rectangle box) {
        if (logX && xLow > 0 && xHigh > 0) {
            final double la = Math.log10(xLow);
            final double lb = Math.log10(xHigh);
            return Math.pow(10, la + (px - box.x) / box.width * (lb - la));
        }
        return xLow + (px - box.x) / box.width * (xHigh - xLow);
    }

    private double unmapY(double py, Rectangle box) {
        if (logY && yLow > 0 && yHigh > 0) {
            final double la = Math.log10(yLow);
            final double lb = Math.log10(yHigh);
            return Math.pow(10, lb - (py - box.y) / box.height * (lb - la));
        }
        return yHigh - (py - box.y) / box.height * (yHigh - yLow);
    }

    private static double positiveFloor(RootHistogram h) {
        double best = Double.POSITIVE_INFINITY;
        for (int i = 1; i <= h.xAxis.bins; i++) {
            final double v = h.content(i);
            if (v > 0) {
                best = Math.min(best, v);
            }
        }
        return best == Double.POSITIVE_INFINITY ? 0.1 : best / 2;
    }

    private static double smallestPositive(double[] values) {
        double best = Double.POSITIVE_INFINITY;
        for (double v : values) {
            if (v > 0) {
                best = Math.min(best, v);
            }
        }
        return best == Double.POSITIVE_INFINITY ? 1 : best;
    }

    /** Tick positions at a round step, or one per decade on a log axis that has at least two of them. */
    private static double[] ticks(double low, double high, boolean log) {
        if (log && low > 0 && high > low) {
            final double[] decades = RootLogAxis.decades(low, high);
            if (decades.length > 1) {
                return decades;
            }
        }
        if (high <= low) {
            return new double[] {low};
        }
        final double raw = (high - low) / 8.0;
        final double magnitude = Math.pow(10, Math.floor(Math.log10(raw)));
        final double normalized = raw / magnitude;
        final double step = magnitude * (normalized < 1.5 ? 1 : normalized < 3 ? 2
                                       : normalized < 7 ? 5 : 10);
        java.util.List<Double> out = new java.util.ArrayList<>();
        // Each tick a whole number of steps: adding the step over and over
        // put the tick at zero at -5.55e-17 on an axis from -1 to 1.
        for (long k = (long) Math.ceil(low / step); k * step <= high + step * 1e-9 && out.size() < 40; k++) {
            out.add(k * step);
        }
        double[] result = new double[out.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = out.get(i);
        }
        return result;
    }

    /** The numbers of an axis: powers of ten at decades, else all with as many decimals; on a log axis none touches another. */
    private static String[] numbers(double[] ticks, double low, double high, boolean log, double length,
                                    ToDoubleFunction<String> size) {
        final int decimals = decimalsFor(ticks);
        final String[] round = Arrays.stream(ticks).mapToObj(t -> formatTick(t, decimals)).toArray(String[]::new);
        if (!log || low <= 0 || high <= low) {
            return round;
        }
        return RootLogAxis.apart(ticks, RootLogAxis.areDecades(ticks) ? RootLogAxis.numbers(ticks, low, high, 10, false) : round,
                                 length / Math.log10(high / low), size);
    }

    /** How many decimals the whole tick row needs, so they all read the same. */
    private static int decimalsFor(double[] values) {
        int needed = 0;
        for (double v : values) {
            for (int d = 0; d <= 6; d++) {
                final double scale = Math.pow(10, d);
                if (Math.abs(Math.rint(v * scale) - v * scale) < 1e-6) {
                    needed = Math.max(needed, d);
                    break;
                }
                if (d == 6) {
                    needed = 6;
                }
            }
        }
        return needed;
    }

    private static String formatTick(double v, int decimals) {
        final double magnitude = Math.abs(v);
        if (magnitude != 0 && (magnitude < 1e-4 || magnitude >= 1e6)) {
            return String.format(Locale.ROOT, "%.3g", v);
        }
        // -0 comes out of the rounding and reads as a mistake.
        final double shown = v == 0 ? 0 : v;
        return String.format(Locale.ROOT, "%." + decimals + "f", shown);
    }

    private static String format(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e7) {
            return String.valueOf((long) v);
        }
        final double magnitude = Math.abs(v);
        if (magnitude != 0 && (magnitude < 1e-3 || magnitude >= 1e6)) {
            return String.format(Locale.ROOT, "%.3g", v);
        }
        return String.format(Locale.ROOT, "%.4g", v);
    }

    // ---- probe -------------------------------------------------------------

    private void updateProbe(int px, int py) {
        final Rectangle box = frame();
        hovering = box.contains(px, py);
        hoverBin = -1;
        if (!hovering) {
            repaint();
            return;
        }
        if (histogram != null && histogram.dimensions >= 2) {
            box.width = Math.max(10, box.width - SCALE);
            hovering = box.contains(px, py);
            hoverX = unmapX(px, box);
            hoverY = unmapY(py, box);
            repaint();
            return;
        }
        hoverX = unmapX(px, box);
        RootHistogram h = effective();
        if (h != null && h.xAxis.bins > 0) {
            for (int bin = 1; bin <= h.xAxis.bins; bin++) {
                if (hoverX >= h.xAxis.edge(bin - 1) && hoverX < h.xAxis.edge(bin)) {
                    hoverBin = bin - 1;
                    hoverY = h.content(bin);
                    break;
                }
            }
        }
        repaint();
    }

    @Override
    public String getToolTipText(MouseEvent event) {
        final String base = baseToolTip(event);
        final Sample s = hovering ? hepstatsSample() : null;
        if (s == null) {
            return base;
        }
        final HepstatsSettings.Context c = hepstatsContext();
        Pointed.set(s, c, values != null ? "a branch's plot" : "a plot");
        final String lens = HepstatsLens.html(c, s, 14, () -> HepstatsLens.refreshTooltip(this));
        if (lens.isEmpty()) {
            return base;
        }
        final String inner = base == null ? "<b>" + escape(s.name) + "</b>"
            : base.startsWith("<html>") ? base.substring(6, base.endsWith("</html>") ? base.length() - 7 : base.length())
            : escape(base);
        return "<html>" + inner + lens + "</html>";
    }

    private String baseToolTip(MouseEvent event) {
        if (histogram != null && histogram.dimensions >= 2 && hovering) {
            final int i = binOf(histogram.xAxis, hoverX);
            final int j = binOf(histogram.yAxis, hoverY);
            if (i > 0 && j > 0) {
                return String.format(Locale.ROOT,
                    "<html>cell %d, %d<br>x %s, y %s<br><b>%s</b></html>",
                    i, j, format(hoverX), format(hoverY),
                    format(histogram.content2D(i, j)));
            }
            return null;
        }
        RootHistogram h = effective();
        if (h != null && hoverBin >= 0) {
            final int bin = hoverBin + 1;
            final String label = h.xAxis.label(bin);
            String what = label == null ? null : RootLatex.text(label);
            if (what == null && RootPdg.isCodeAxis(h)) {
                final int code = RootPdg.codeOf(h, bin);
                final String particle = RootPdg.plainName(code);
                what = "pdgId " + code + (particle == null ? "" : ": " + particle);
            }
            return String.format(Locale.ROOT,
                "<html>%sbin %d<br>%s to %s<br><b>%s</b> &plusmn; %s</html>",
                what == null ? "" : "<b>" + escape(what) + "</b><br>",
                bin, format(h.xAxis.edge(bin - 1)), format(h.xAxis.edge(bin)),
                format(h.content(bin)), format(h.error(bin)));
        }
        if (graph != null && hovering) {
            int nearest = -1;
            double best = Double.MAX_VALUE;
            for (int i = 0; i < graph.size(); i++) {
                final double d = Math.abs(graph.x[i] - hoverX);
                if (d < best) {
                    best = d;
                    nearest = i;
                }
            }
            if (nearest >= 0) {
                return String.format(Locale.ROOT, "point %d: x %s, y %s",
                    nearest, format(graph.x[nearest]), format(graph.y[nearest]));
            }
        }
        return null;
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static int binOf(RootAxis axis, double value) {
        for (int bin = 1; bin <= axis.bins; bin++) {
            if (value >= axis.edge(bin - 1) && value < axis.edge(bin)) {
                return bin;
            }
        }
        return -1;
    }

    /** The plot as an image, for saving it to a file. */
    public BufferedImage snapshot(int width, int height) {
        BufferedImage image = new BufferedImage(Math.max(200, width),
                                                Math.max(150, height),
                                                BufferedImage.TYPE_INT_RGB);
        final int oldWidth = getWidth();
        final int oldHeight = getHeight();
        setSize(image.getWidth(), image.getHeight());
        Graphics2D g = image.createGraphics();
        try {
            paintComponent(g);
        } finally {
            g.dispose();
            setSize(oldWidth, oldHeight);
        }
        return image;
    }

    /** The drawn contents as CSV, for the export button. */
    public String toCsv() {
        StringBuilder sb = new StringBuilder();
        if (scatter != null) {
            sb.append("index,x,y,z\n");
            for (int i = 0; i < scatter.size(); i++) {
                sb.append(i).append(',').append(scatter.x[i]).append(',')
                  .append(scatter.y[i]).append(',').append(scatter.z[i]).append('\n');
            }
            return sb.toString();
        }
        if (histogram != null && histogram.dimensions >= 2) {
            sb.append("xbin,ybin,xlow,ylow,content\n");
            for (int j = 1; j <= histogram.yAxis.bins; j++) {
                for (int i = 1; i <= histogram.xAxis.bins; i++) {
                    sb.append(i).append(',').append(j).append(',')
                      .append(histogram.xAxis.edge(i - 1)).append(',')
                      .append(histogram.yAxis.edge(j - 1)).append(',')
                      .append(histogram.content2D(i, j)).append('\n');
                }
            }
            return sb.toString();
        }
        RootHistogram h = effective();
        if (h != null) {
            sb.append("bin,low,high,content,error\n");
            for (int i = 1; i <= h.xAxis.bins; i++) {
                sb.append(i).append(',')
                  .append(h.xAxis.edge(i - 1)).append(',')
                  .append(h.xAxis.edge(i)).append(',')
                  .append(h.content(i)).append(',')
                  .append(h.error(i)).append('\n');
            }
            return sb.toString();
        }
        if (graph != null) {
            sb.append("index,x,y\n");
            for (int i = 0; i < graph.size(); i++) {
                sb.append(i).append(',').append(graph.x[i]).append(',')
                  .append(graph.y[i]).append('\n');
            }
        }
        return sb.toString();
    }

    /** The drawn contents as Python lists, for the notebook. */
    public String toPython() {
        StringBuilder sb = new StringBuilder();
        RootHistogram h = effective();
        if (h != null) {
            final String name = h.name.isEmpty() ? "hist" : h.name.replaceAll("\\W", "_");
            sb.append(name).append("_edges = [");
            for (int i = 0; i <= h.xAxis.bins; i++) {
                sb.append(i == 0 ? "" : ", ").append(h.xAxis.edge(i));
            }
            sb.append("]\n").append(name).append("_counts = [");
            for (int i = 1; i <= h.xAxis.bins; i++) {
                sb.append(i == 1 ? "" : ", ").append(h.content(i));
            }
            sb.append("]\n");
            return sb.toString();
        }
        if (graph != null) {
            final String name = graph.name.isEmpty() ? "graph"
                : graph.name.replaceAll("\\W", "_");
            sb.append(name).append("_x = [");
            for (int i = 0; i < graph.size(); i++) {
                sb.append(i == 0 ? "" : ", ").append(graph.x[i]);
            }
            sb.append("]\n").append(name).append("_y = [");
            for (int i = 0; i < graph.size(); i++) {
                sb.append(i == 0 ? "" : ", ").append(graph.y[i]);
            }
            sb.append("]\n");
        }
        return sb.toString();
    }
}
