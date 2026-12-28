package com.sphere.core.commands.components.spdf;

import com.sphere.core.commands.components.editor.EditorWidgets.Anchor;
import com.sphere.core.commands.components.editor.EditorWidgets.FlatButton;
import com.sphere.core.commands.components.editor.EditorWidgets.OverlayPane;
import com.sphere.core.commands.components.spdf.cos.PdfPage;
import com.sphere.core.commands.components.spdf.text.PageText;
import com.sphere.core.commands.components.spdf.text.TextBlock;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Reads a PDF beside what makes it. A new version takes the place of the one shown only when the pages in sight are
 * drawn, so nothing blinks while one types, and what changed in them is washed with color for a moment. A double click
 * says which word was meant, so that its source can be found; a resting mouse shows where a link leads, the equation or
 * the reference itself, without going there.
 */
public final class SpdfReader extends JPanel {
    private static final long serialVersionUID = 1L;

    /** What the reader tells the window it stands in. */
    public interface Host {
        /** A word of a page was double-clicked: the text of its line before it, and after it. */
        default void picked(int page, double x, double y, String word, String before, String after) {
        }

        /** The page, the zoom or the document changed. */
        default void moved() {
        }

        /** The menu of a page is about to open. */
        default void menu(JPopupMenu menu, int page, double x, double y) {
        }

        /** A link to the outside was clicked. */
        default void open(String address) {
        }
    }

    /** A part of a page to point at. */
    public record Mark(int page, Rectangle2D area) {
    }

    /** How the zoom follows the width of the view. */
    public enum Fit { FREE, WIDTH, TEXT, PAGE }

    private static final int GAP = 12;

    private final transient Host host;
    private final Canvas canvas = new Canvas();
    private final JScrollPane scroll = new JScrollPane(canvas);
    private final OverlayPane layers = new OverlayPane(scroll);
    private final Bar bar = new Bar();
    private final FindBar find = new FindBar();
    private final Chip chip = new Chip();

    private transient SpdfDoc doc, next;
    private transient RenderService render, nextRender;
    private Timer swap;
    private double zoom = 1;
    private Fit fit = Fit.WIDTH;
    private boolean night;
    private double[] px = {}, py = {};
    private int totalW, totalH;
    /** The left and right ends of the text in the pages, in points. */
    private double textLeft, textRight;
    private transient Map<Integer, Integer> pageOf = Map.of();
    private final transient Map<Integer, List<SpdfDoc.Link>> links = new HashMap<>();
    private String title = "", words = "";

    private int fromPage = -1, fromIndex, toPage = -1, toIndex;

    private transient List<Mark> marks = List.of(), changes = List.of();
    /** What was written since the text was saved: kept in the margin until it is saved again. */
    private transient List<Mark> edited = List.of();
    private long marksAt, changesAt;
    private transient Mark place;
    private final Timer fade = new Timer(40, e -> canvas.repaint());
    private Timer glide;

    private final transient List<int[]> hits = new ArrayList<>();
    private int hit = -1;
    private int search;

    public SpdfReader(Host host) {
        super(new BorderLayout());
        this.host = host;
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(48);
        scroll.getHorizontalScrollBar().setUnitIncrement(48);
        free(Fit.WIDTH);
        scroll.getViewport().addChangeListener(e -> {
            bar.refresh();
            peekOff();
        });
        scroll.getViewport().addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                refit();
            }
        });
        layers.addOverlay(bar, Anchor.TOP_CENTER, 10, 8);
        layers.addOverlay(find, Anchor.TOP_RIGHT, 18, 44);
        layers.addOverlay(chip, Anchor.BOTTOM_CENTER, 12, 10);
        find.setVisible(false);
        chip.setVisible(false);
        bar.setVisible(false);
        add(layers, BorderLayout.CENTER);
        applyTheme();
    }

    /** Takes the colors of the theme again. */
    public void applyTheme() {
        scroll.getViewport().setBackground(SpdfTheme.canvas());
        setBackground(SpdfTheme.canvas());
        repaint();
    }

    // ------------------------------------------------------------------
    // The document
    // ------------------------------------------------------------------

    /** What stands where no PDF does: a title and a few words. */
    public void message(String title, String words) {
        this.title = title;
        this.words = words;
        canvas.repaint();
    }

    /**
     * Shows a document, or none. A new version of the one shown comes in once its pages in sight are ready, where the
     * reading stands.
     */
    public void show(SpdfDoc d, boolean newVersion) {
        if (swap != null) {
            swap.stop();
        }
        if (nextRender != null) {
            nextRender.shutdown();
            nextRender = null;
            next = null;
        }
        if (d == null || doc == null || !newVersion || !canvas.isShowing() && render != null && canvas.getVisibleRect().isEmpty()) {
            put(d, d == null ? null : new RenderService(d), newVersion);
            return;
        }
        next = d;
        nextRender = new RenderService(d);
        swap = new Timer(1800, e -> swapIn());
        swap.setRepeats(false);
        swap.start();
        ready();
    }

    /** Asks for the pages in sight of the version to come, and shows it when they are all there. */
    private void ready() {
        if (next == null) {
            return;
        }
        final double scale = zoom * device();
        boolean all = true;
        for (int p : inSight()) {
            if (p < next.pageCount()) {
                final PdfPage page = next.page(p);
                final double s = RenderService.tiled(page, scale) ? RenderService.backdropScale(page, scale) : scale;
                all &= nextRender.get(p, s, null, 0, night, this::ready) != null;
            }
        }
        if (all) {
            swapIn();
        }
    }

    private void swapIn() {
        if (next == null) {
            return;
        }
        swap.stop();
        final SpdfDoc d = next, old = doc;
        final RenderService r = nextRender;
        next = null;
        nextRender = null;
        final List<Integer> seen = inSight();
        put(d, r, true);
        final Thread t = new Thread(() -> {
            final List<Mark> c = new ArrayList<>();
            for (int p : seen) {
                if (p < d.pageCount() && p < old.pageCount()) {
                    try {
                        for (int[] w : changed(old.text(p).text, d.text(p).text)) {
                            for (Rectangle2D a : d.text(p).rects(w[0], w[1])) {
                                c.add(new Mark(p, a));
                            }
                        }
                    } catch (RuntimeException e) {
                        // a page whose text cannot be read shows no change
                        continue;
                    }
                }
            }
            SwingUtilities.invokeLater(() -> {
                if (doc == d && !c.isEmpty()) {
                    changes = c;
                    changesAt = System.currentTimeMillis();
                    fade.start();
                }
            });
        }, "spdf-changes");
        t.setDaemon(true);
        t.start();
    }

    private void put(SpdfDoc d, RenderService r, boolean keep) {
        final Point at = scroll.getViewport().getViewPosition();
        if (render != null) {
            render.shutdown();
        }
        doc = d;
        render = r;
        links.clear();
        pageOf = d == null ? Map.of() : d.pageIndexByObject();
        fromPage = toPage = -1;
        changes = List.of();
        if (!keep) {
            marks = List.of();
            edited = List.of();
            place = null;
            textLeft = textRight = 0;
        }
        bar.setVisible(d != null);
        layout(keep ? zoom : fitted(fit, zoom));
        if (keep) {
            scrollTo(at.x, at.y);
        } else {
            scrollTo((totalW - scroll.getViewport().getWidth()) / 2, 0);
        }
        if (d != null && textRight == 0) {
            measure(d);
        }
        if (find.isVisible()) {
            find.run();
        }
        bar.refresh();
        host.moved();
    }

    /** Finds between which margins the text stands, so that the view can be filled with it. */
    private void measure(SpdfDoc d) {
        final Thread t = new Thread(() -> {
            double a = Double.MAX_VALUE, b = 0;
            for (int p = 0; p < Math.min(6, d.pageCount()); p++) {
                try {
                    for (TextBlock k : d.text(p).blocks) {
                        final Rectangle2D r = k.bounds();
                        if (k.isUpright() && r.getWidth() > 60) {
                            a = Math.min(a, r.getMinX());
                            b = Math.max(b, r.getMaxX());
                        }
                    }
                } catch (RuntimeException e) {
                    continue;
                }
            }
            final double left = a, right = b;
            SwingUtilities.invokeLater(() -> {
                if (doc == d && right > left) {
                    textLeft = left;
                    textRight = right;
                    if (fit == Fit.TEXT) {
                        fit(Fit.TEXT);
                    }
                }
            });
        }, "spdf-margins");
        t.setDaemon(true);
        t.start();
    }

    /** The stretches of a text that are not in its older version, line breaks and hyphens apart. */
    static List<int[]> changed(String old, String now) {
        final int[] ia = new int[old.length()], ib = new int[now.length()];
        final String a = letters(old, ia), b = letters(now, ib);
        final List<int[]> out = new ArrayList<>();
        int i = 0, j = 0;
        while (j < b.length() && out.size() < 12) {
            while (i < a.length() && j < b.length() && a.charAt(i) == b.charAt(j)) {
                i++;
                j++;
            }
            if (j >= b.length()) {
                break;
            }
            // the next place where both say the same for a while
            int back = -1, skip = 0;
            for (; skip < 400 && i + skip + 14 <= a.length(); skip++) {
                final int k = b.indexOf(a.substring(i + skip, i + skip + 14), j);
                if (k >= 0 && k - j < 4000) {
                    back = k;
                    break;
                }
            }
            if (back < 0) {
                // what follows went to another page: a change only if the old page did not end here
                if (a.length() - i > 14 || b.length() - j < 200) {
                    out.add(new int[] {ib[j], ib[Math.min(b.length(), j + 400) - 1] + 1});
                }
                break;
            }
            if (back > j) {
                out.add(new int[] {ib[j], ib[back - 1] + 1});
            }
            i += skip;
            j = back;
        }
        return out;
    }

    private static String letters(String s, int[] at) {
        final StringBuilder b = new StringBuilder(s.length());
        for (int k = 0; k < s.length(); k++) {
            final char c = s.charAt(k);
            if (!Character.isWhitespace(c) && c != '-') {
                at[b.length()] = k;
                b.append(c);
            }
        }
        return b.toString();
    }

    public SpdfDoc document() {
        return doc;
    }

    public int pageCount() {
        return doc == null ? 0 : doc.pageCount();
    }

    /** Frees the threads that draw. */
    public void close() {
        fade.stop();
        show(null, false);
    }

    // ------------------------------------------------------------------
    // Where things are
    // ------------------------------------------------------------------

    private double device() {
        final var c = getGraphicsConfiguration();
        return c == null ? 1 : c.getDefaultTransform().getScaleX();
    }

    private void layout(double z) {
        zoom = z;
        final int n = pageCount();
        px = new double[n];
        py = new double[n];
        double wide = 0;
        for (int i = 0; i < n; i++) {
            wide = Math.max(wide, doc.page(i).displayWidth() * zoom);
        }
        final double w = Math.max(scroll.getViewport().getWidth(), wide + 2 * GAP);
        double y = GAP;
        for (int i = 0; i < n; i++) {
            px[i] = Math.round((w - doc.page(i).displayWidth() * zoom) / 2);
            py[i] = Math.round(y);
            y += doc.page(i).displayHeight() * zoom + GAP;
        }
        totalW = n == 0 ? 0 : (int) Math.ceil(w);
        totalH = n == 0 ? 0 : (int) Math.ceil(y);
        canvas.revalidate();
        canvas.repaint();
    }

    private Rectangle2D area(int i) {
        return new Rectangle2D.Double(px[i], py[i], doc.page(i).displayWidth() * zoom, doc.page(i).displayHeight() * zoom);
    }

    private int pageAt(double y) {
        int a = 0, b = py.length - 1;
        while (a < b) {
            final int m = (a + b + 1) / 2;
            if (py[m] - GAP / 2.0 <= y) {
                a = m;
            } else {
                b = m - 1;
            }
        }
        return b < 0 ? -1 : a;
    }

    private Point2D point(int page, Point p) {
        return new Point2D.Double((p.x - px[page]) / zoom, (p.y - py[page]) / zoom);
    }

    private List<Integer> inSight() {
        final List<Integer> out = new ArrayList<>();
        if (doc != null && py.length > 0) {
            final Rectangle v = scroll.getViewport().getViewRect();
            for (int i = pageAt(v.y); i < py.length && py[i] < v.y + v.height; i++) {
                out.add(i);
            }
        }
        return out;
    }

    /** The page being read, from 0. */
    public int page() {
        final Rectangle v = scroll.getViewport().getViewRect();
        return Math.max(0, pageAt(v.y + v.height / 3.0));
    }

    private void scrollTo(int x, int y) {
        // the canvas must have its size before it is moved in
        canvas.setSize(Math.max(totalW, scroll.getViewport().getWidth()), Math.max(totalH, scroll.getViewport().getHeight()));
        final int w = scroll.getViewport().getWidth(), h = scroll.getViewport().getHeight();
        scroll.getViewport().setViewPosition(new Point(Math.max(0, Math.min(x, canvas.getWidth() - w)), Math.max(0, Math.min(y, canvas
            .getHeight() - h))));
    }

    /** Goes to a height of a page, in points from its top. */
    public void go(int page, double y) {
        if (page >= 0 && page < pageCount()) {
            glide(scroll.getViewport().getViewPosition().x, (int) (py[page] + Math.max(0, y) * zoom - (y > 0 ? 60 : GAP / 2.0)));
        }
    }

    /** Moves the view, gently when it is not far. */
    private void glide(int x, int y) {
        if (glide != null) {
            glide.stop();
        }
        final Point from = scroll.getViewport().getViewPosition();
        final int to = Math.max(0, Math.min(y, Math.max(0, totalH - scroll.getViewport().getHeight())));
        if (Math.abs(to - from.y) > 3 * scroll.getViewport().getHeight() || !canvas.isShowing()) {
            scrollTo(x, to);
            host.moved();
            return;
        }
        final long t0 = System.currentTimeMillis();
        glide = new Timer(15, null);
        glide.addActionListener(e -> {
            final double t = Math.min(1, (System.currentTimeMillis() - t0) / 180.0), s = t * t * (3 - 2 * t);
            scrollTo((int) Math.round(from.x + (x - from.x) * s), (int) Math.round(from.y + (to - from.y) * s));
            if (t >= 1) {
                glide.stop();
                host.moved();
            }
        });
        glide.start();
    }

    /** Points at parts of pages for a moment, and brings the first into sight when it is not. */
    public void point(List<Mark> m) {
        marks = m;
        marksAt = System.currentTimeMillis();
        fade.start();
        if (!m.isEmpty() && m.get(0).page() < pageCount()) {
            final Mark k = m.get(0);
            final Rectangle v = scroll.getViewport().getViewRect();
            final double top = py[k.page()] + k.area().getMinY() * zoom, bottom = py[k.page()] + k.area().getMaxY() * zoom;
            if (top < v.y + 40 || bottom > v.y + v.height - 24) {
                glide(v.x, (int) (top - v.height / 3.0));
            }
        }
        canvas.repaint();
    }

    /**
     * The parts of the pages whose text was written since it was last saved: a bar in the margin beside each, as a
     * reviewer's pencil marks a proof, and a light tint over it. An empty list takes them away.
     */
    public void edited(List<Mark> m) {
        edited = m == null ? List.of() : List.copyOf(m);
        canvas.repaint();
    }

    /** Where the text being written stands: a small arrow in the margin, that moves nothing. Null takes it away. */
    public void place(Mark m) {
        place = m;
        canvas.repaint();
    }

    /** Where the text being written stands, brought in sight when it is not. */
    public void follow(Mark m) {
        place(m);
        if (m != null && m.page() < pageCount() && py.length > m.page()) {
            final Rectangle v = scroll.getViewport().getViewRect();
            final double top = py[m.page()] + m.area().getMinY() * zoom, bottom = py[m.page()] + m.area().getMaxY() * zoom;
            if (top < v.y + 10 || bottom > v.y + v.height - 20) {
                glide(v.x, (int) (top - v.height / 2.5));
            }
        }
    }

    // ------------------------------------------------------------------
    // Zoom
    // ------------------------------------------------------------------

    public double zoom() {
        return zoom;
    }

    public Fit fit() {
        return fit;
    }

    private double fitted(Fit f, double otherwise) {
        final int w = scroll.getViewport().getWidth(), h = scroll.getViewport().getHeight();
        if (doc == null || f == Fit.FREE || w < 80 || pageCount() == 0) {
            return otherwise;
        }
        final PdfPage p = doc.page(Math.min(page(), pageCount() - 1));
        final double z = switch (f) {
            case PAGE -> Math.min((w - 2.0 * GAP) / p.displayWidth(), (h - 2.0 * GAP) / p.displayHeight());
            case TEXT -> textRight > textLeft ? (w - 16) / (textRight - textLeft + 16) : (w - 2.0 * GAP - 14) / p.displayWidth();
            default -> (w - 2.0 * GAP - 14) / p.displayWidth();
        };
        return Math.max(0.1, Math.min(8, z));
    }

    /** Fits the width of the pages, that of their text, or a page. */
    public void fit(Fit f) {
        free(f);
        rezoom(fitted(f, zoom), null);
        if (f == Fit.PAGE && doc != null) {
            scrollTo(0, (int) py[page()] - GAP / 2);
        }
        center();
    }

    private void center() {
        if (fit == Fit.TEXT && textRight > textLeft && px.length > 0) {
            scrollTo((int) (px[page()] + textLeft * zoom - 8), scroll.getViewport().getViewPosition().y);
        }
    }

    private void refit() {
        if (doc != null) {
            if (fit == Fit.FREE) {
                layout(zoom);
            } else {
                rezoom(fitted(fit, zoom), null);
                center();
            }
        }
        bar.refresh();
    }

    public void zoom(double z) {
        free(Fit.FREE);
        rezoom(z, null);
    }

    /** Changes the way of fitting: a zoom of one's own is the only one to need a bar to go sideways. */
    private void free(Fit f) {
        fit = f;
        scroll.setHorizontalScrollBarPolicy(f == Fit.FREE ? JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
            : JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    }

    /** Zooms around a place of the view that stays still: the mouse, or the middle of what is read. */
    private void rezoom(double z, Point around) {
        final double to = Math.max(0.1, Math.min(8, z));
        final Rectangle v = scroll.getViewport().getViewRect();
        final Point a = around != null ? around : new Point(v.x + v.width / 2, v.y + Math.min(v.height / 3, 200));
        final int page = doc == null ? -1 : pageAt(a.y);
        if (page < 0) {
            zoom = to;
            return;
        }
        final Point2D d = point(page, a);
        layout(to);
        scrollTo((int) Math.round(px[page] + d.getX() * zoom - (a.x - v.x)), (int) Math.round(py[page] + d.getY() * zoom - (a.y - v.y)));
        bar.refresh();
        host.moved();
    }

    public boolean night() {
        return night;
    }

    /** Light letters on dark paper. */
    public void night(boolean on) {
        night = on;
        canvas.repaint();
        bar.repaint();
    }

    /** Says something at the foot of the view: that a run is under way, that the PDF is an older one. Null ends it. */
    public void note(String text, Color color) {
        chip.set(text, color);
        layers.revalidate();
        layers.repaint();
    }

    // ------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------

    private int[][] selection() {
        if (fromPage < 0 || toPage < 0 || fromPage == toPage && fromIndex == toIndex) {
            return null;
        }
        final boolean forward = fromPage < toPage || fromPage == toPage && fromIndex <= toIndex;
        return forward ? new int[][] {{fromPage, fromIndex}, {toPage, toIndex}} : new int[][] {{toPage, toIndex}, {fromPage, fromIndex}};
    }

    /** The text selected, or "". */
    public String selected() {
        final int[][] s = selection();
        if (s == null) {
            return "";
        }
        final StringBuilder b = new StringBuilder();
        for (int p = s[0][0]; p <= s[1][0]; p++) {
            final String t = doc.text(p).text;
            b.append(t, p == s[0][0] ? Math.min(s[0][1], t.length()) : 0, p == s[1][0] ? Math.min(s[1][1], t.length()) : t.length());
            if (p < s[1][0]) {
                b.append('\n');
            }
        }
        // a word cut at the end of a line is one word
        return b.toString().replaceAll("(\\p{Ll})-\\n(\\p{Ll})", "$1$2").replaceAll("(?<!\\n)\\n(?!\\n)", " ");
    }

    public void copy() {
        final String s = selected();
        if (!s.isEmpty()) {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null);
        }
    }

    /** Opens the search, on what is selected. */
    public void openSearch() {
        find.open(selected());
    }

    private void showHit() {
        if (hit >= 0 && hit < hits.size()) {
            final int[] h = hits.get(hit);
            final List<Rectangle2D> r = doc.text(h[0]).rects(h[1], h[2]);
            if (!r.isEmpty()) {
                final Rectangle v = scroll.getViewport().getViewRect();
                final double y = py[h[0]] + r.get(0).getMinY() * zoom;
                if (y < v.y + 60 || y > v.y + v.height - 40) {
                    glide(v.x, (int) (y - v.height / 3.0));
                }
            }
        }
        find.count.setText(hits.isEmpty() ? find.field.getText().isEmpty() ? "" : "None" : hit + 1 + " of " + hits.size());
        canvas.repaint();
    }

    // ------------------------------------------------------------------
    // What a link leads to
    // ------------------------------------------------------------------

    private transient SpdfDoc.Link over;
    private Timer rest;
    private Peek peek;

    private SpdfDoc.Link link(Point p) {
        final int i = doc == null ? -1 : pageAt(p.y);
        if (i < 0) {
            return null;
        }
        final Point2D d = point(i, p);
        for (SpdfDoc.Link l : links.computeIfAbsent(i, k -> doc.links(k, pageOf))) {
            if (l.area().contains(d)) {
                return l;
            }
        }
        return null;
    }

    private void peekOff() {
        if (rest != null) {
            rest.stop();
        }
        if (peek != null) {
            layers.remove(peek);
            layers.repaint();
            peek = null;
        }
    }

    private void peekAt(SpdfDoc.Link l, Point mouse) {
        peekOff();
        if (l == null || l.page() < 0 || l.page() >= pageCount()) {
            return;
        }
        rest = new Timer(320, e -> {
            final Point at = SwingUtilities.convertPoint(canvas, mouse, layers);
            peek = new Peek(l, Math.min(layers.getWidth() - 24, 460));
            final int h = peek.getPreferredSize().height, w = peek.getPreferredSize().width;
            final int x = Math.max(8, Math.min(at.x - w / 3, layers.getWidth() - w - 8));
            final int y = at.y + 22 + h < layers.getHeight() ? at.y + 22 : Math.max(8, at.y - h - 16);
            peek.setBounds(x, y, w, h);
            layers.add(peek, Integer.valueOf(150));
            layers.repaint();
        });
        rest.setRepeats(false);
        rest.start();
    }

    /** A small view of the place a link leads to. */
    private final class Peek extends JComponent {
        private static final long serialVersionUID = 1L;

        private final int page;
        private final double top, left, scale;
        private final int w, h;

        Peek(SpdfDoc.Link l, int width) {
            page = l.page();
            final PdfPage p = doc.page(page);
            final double a = textRight > textLeft ? textLeft - 6 : p.displayWidth() * 0.1, b = textRight > textLeft ? textRight + 6
                : p.displayWidth() * 0.9;
            // a paper in two columns: the one the link leads to
            left = Math.max(0, a);
            scale = (width - 2) / (b - a);
            top = Math.max(0, Math.min(p.displayHeight() - 60, l.y() < 0 ? 0 : l.y() - 8));
            w = width;
            h = (int) Math.min(190, (p.displayHeight() - top) * scale);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(w, h);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setColor(night ? new Color(26, 27, 31) : Color.WHITE);
            g.fillRect(0, 0, w, h);
            if (doc != null && page < pageCount()) {
                final double s = scale * g.getTransform().getScaleX();
                BufferedImage img = render.get(page, s, null, 0, night, this::repaint);
                if (img == null) {
                    img = render.any(page, s, night);
                }
                if (img != null) {
                    final PdfPage p = doc.page(page);
                    g.drawImage(img, (int) Math.round(-left * scale) + 1, (int) Math.round(-top * scale), (int) Math.round(p.displayWidth()
                        * scale), (int) Math.round(p.displayHeight() * scale), null);
                }
            }
            g.setColor(SpdfTheme.accent());
            g.drawRect(0, 0, w - 1, h - 1);
            g.setFont(SpdfTheme.ui(Font.PLAIN, 10));
            final String s = "page " + doc.pageName(page);
            final int sw = g.getFontMetrics().stringWidth(s);
            g.setColor(SpdfTheme.alpha(SpdfTheme.popup(), 225));
            g.fillRect(w - sw - 12, h - 17, sw + 11, 16);
            g.setColor(SpdfTheme.muted());
            g.drawString(s, w - sw - 7, h - 5);
            g.dispose();
        }
    }

    // ------------------------------------------------------------------
    // The pages
    // ------------------------------------------------------------------

    private final class Canvas extends JComponent implements Scrollable {
        private static final long serialVersionUID = 1L;

        private Point pan, panFrom;

        Canvas() {
            setFocusable(true);
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();
                    peekOff();
                    if (doc == null) {
                        return;
                    }
                    if (e.isPopupTrigger()) {
                        popup(e);
                        return;
                    }
                    if (SwingUtilities.isMiddleMouseButton(e)) {
                        pan = e.getLocationOnScreen();
                        panFrom = scroll.getViewport().getViewPosition();
                        setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                        return;
                    }
                    if (!SwingUtilities.isLeftMouseButton(e)) {
                        return;
                    }
                    final int p = pageAt(e.getY());
                    if (e.getClickCount() == 2 || e.getClickCount() == 1 && e.isControlDown()) {
                        pick(p, point(p, e.getPoint()), e.getClickCount() == 2);
                        return;
                    }
                    fromPage = toPage = p;
                    fromIndex = toIndex = Math.max(0, doc.text(p).indexAt(point(p, e.getPoint()).getX(), point(p, e.getPoint()).getY()));
                    repaint();
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    if (pan != null) {
                        final Point s = e.getLocationOnScreen();
                        scrollTo(panFrom.x - s.x + pan.x, panFrom.y - s.y + pan.y);
                    } else if (doc != null && fromPage >= 0 && SwingUtilities.isLeftMouseButton(e)) {
                        toPage = pageAt(e.getY());
                        final Point2D d = point(toPage, e.getPoint());
                        toIndex = Math.max(0, doc.text(toPage).indexAt(d.getX(), d.getY()));
                        scrollRectToVisible(new Rectangle(e.getX(), e.getY(), 1, 1));
                        repaint();
                    }
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    if (pan != null) {
                        pan = null;
                        setCursor(Cursor.getDefaultCursor());
                        host.moved();
                    } else if (e.isPopupTrigger() && doc != null) {
                        popup(e);
                    } else if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 1 && !e.isControlDown() && selection() == null) {
                        final SpdfDoc.Link l = link(e.getPoint());
                        if (l != null && l.page() >= 0) {
                            go(l.page(), l.y());
                        } else if (l != null && l.uri() != null) {
                            host.open(l.uri());
                        }
                    }
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    final SpdfDoc.Link l = link(e.getPoint());
                    if (l != over) {
                        over = l;
                        setCursor(Cursor.getPredefinedCursor(l == null ? Cursor.TEXT_CURSOR : Cursor.HAND_CURSOR));
                        setToolTipText(l == null || l.uri() == null ? null : l.uri());
                        peekAt(l, e.getPoint());
                    }
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    over = null;
                    peekOff();
                }

                @Override
                public void mouseWheelMoved(MouseWheelEvent e) {
                    if (e.isControlDown()) {
                        free(Fit.FREE);
                        rezoom(zoom * Math.pow(1.12, -e.getPreciseWheelRotation()), e.getPoint());
                        e.consume();
                    } else {
                        peekOff();
                        getParent().dispatchEvent(SwingUtilities.convertMouseEvent(Canvas.this, e, getParent()));
                    }
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
            addMouseWheelListener(m);
            key("control C", SpdfReader.this::copy);
            key("control F", SpdfReader.this::openSearch);
            key("control A", () -> {
                if (doc != null) {
                    fromPage = 0;
                    fromIndex = 0;
                    toPage = pageCount() - 1;
                    toIndex = doc.text(toPage).text.length();
                    repaint();
                }
            });
            key("PAGE_DOWN", () -> step(0.9));
            key("SPACE", () -> step(0.9));
            key("PAGE_UP", () -> step(-0.9));
            key("shift SPACE", () -> step(-0.9));
            key("DOWN", () -> step(0.12));
            key("UP", () -> step(-0.12));
            key("HOME", () -> go(0, 0));
            key("END", () -> go(pageCount() - 1, 1e6));
            key("control PLUS", () -> zoom(zoom * 1.2));
            key("control EQUALS", () -> zoom(zoom * 1.2));
            key("control ADD", () -> zoom(zoom * 1.2));
            key("control MINUS", () -> zoom(zoom / 1.2));
            key("control SUBTRACT", () -> zoom(zoom / 1.2));
            key("control 0", () -> SpdfReader.this.fit(Fit.WIDTH));
            key("F3", () -> find.step(1));
            key("shift F3", () -> find.step(-1));
        }

        private void key(String k, Runnable r) {
            getInputMap().put(KeyStroke.getKeyStroke(k), k);
            getActionMap().put(k, new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    r.run();
                }
            });
        }

        private void step(double views) {
            final Rectangle v = scroll.getViewport().getViewRect();
            glide(v.x, (int) (v.y + views * v.height));
        }

        private void pick(int page, Point2D d, boolean select) {
            final PageText t = doc.text(page);
            final int at = t.indexAt(d.getX(), d.getY());
            String word = "", before = "", after = "";
            if (at >= 0 && at < t.text.length()) {
                final int[] w = t.wordAt(at);
                if (select) {
                    fromPage = toPage = page;
                    fromIndex = w[0];
                    toIndex = w[1];
                }
                word = t.text.substring(w[0], w[1]);
                before = t.text.substring(Math.max(0, w[0] - 60), w[0]).replaceAll("\\s+", " ");
                after = t.text.substring(w[1], Math.min(t.text.length(), w[1] + 60)).replaceAll("\\s+", " ");
            }
            repaint();
            host.picked(page, d.getX(), d.getY(), word, before, after);
        }

        private void popup(MouseEvent e) {
            final int p = pageAt(e.getY());
            final Point2D d = point(p, e.getPoint());
            final JPopupMenu m = new JPopupMenu();
            item(m, "Copy", !selected().isEmpty(), SpdfReader.this::copy);
            item(m, "Find…", true, SpdfReader.this::openSearch);
            m.addSeparator();
            item(m, "Fit the width", true, () -> SpdfReader.this.fit(Fit.WIDTH));
            item(m, "Fit the text", textRight > textLeft, () -> SpdfReader.this.fit(Fit.TEXT));
            item(m, "Fit the page", true, () -> SpdfReader.this.fit(Fit.PAGE));
            item(m, night ? "White paper" : "Dark paper", true, () -> night(!night));
            host.menu(m, p, d.getX(), d.getY());
            m.show(this, e.getX(), e.getY());
        }

        private void item(JPopupMenu m, String label, boolean on, Runnable r) {
            final JMenuItem i = new JMenuItem(label);
            i.setEnabled(on);
            i.addActionListener(e -> r.run());
            m.add(i);
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(totalW, totalH);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            final Rectangle clip = g.getClipBounds();
            g.setColor(SpdfTheme.canvas());
            g.fill(clip);
            if (doc == null) {
                nothing(g);
                g.dispose();
                return;
            }
            final double scale = zoom * g.getTransform().getScaleX();
            for (int i = Math.max(0, pageAt(clip.y)); i < py.length && py[i] < clip.y + clip.height; i++) {
                page(g, i, area(i), scale);
            }
            // the pages around are got ready
            final List<Integer> seen = inSight();
            if (!seen.isEmpty() && next == null) {
                for (int i : new int[] {seen.get(seen.size() - 1) + 1, seen.get(0) - 1}) {
                    if (i >= 0 && i < pageCount() && !RenderService.tiled(doc.page(i), scale)) {
                        render.get(i, scale, null, 0, night, null);
                    }
                }
            }
            final long now = System.currentTimeMillis();
            if (now - marksAt > 2600 && now - changesAt > 2400) {
                fade.stop();
            }
            g.dispose();
        }

        private void nothing(Graphics2D g) {
            final Rectangle v = getVisibleRect();
            g.setFont(SpdfTheme.ui(Font.BOLD, 15));
            g.setColor(SpdfTheme.mix(SpdfTheme.muted(), SpdfTheme.fg(), 0.3f));
            final int cx = v.x + v.width / 2;
            int y = v.y + v.height / 2 - 20;
            g.drawString(title, cx - g.getFontMetrics().stringWidth(title) / 2, y);
            g.setFont(SpdfTheme.ui(Font.PLAIN, 12));
            g.setColor(SpdfTheme.muted());
            final FontMetrics f = g.getFontMetrics();
            y += 24;
            for (String part : words.split("\n")) {
                StringBuilder line = new StringBuilder();
                for (String w : part.split(" ")) {
                    if (f.stringWidth(line + " " + w) > Math.min(420, v.width - 40) && line.length() > 0) {
                        g.drawString(line.toString(), cx - f.stringWidth(line.toString()) / 2, y);
                        y += f.getHeight() + 2;
                        line = new StringBuilder();
                    }
                    line.append(line.length() == 0 ? "" : " ").append(w);
                }
                g.drawString(line.toString(), cx - f.stringWidth(line.toString()) / 2, y);
                y += f.getHeight() + 2;
            }
        }

        private void page(Graphics2D g, int i, Rectangle2D r, double scale) {
            for (int k = 1; k <= 4; k++) {
                g.setColor(new Color(0, 0, 0, 14));
                g.fill(new RoundRectangle2D.Double(r.getX() - k + 2, r.getY() - k + 3, r.getWidth() + 2 * k - 2, r.getHeight() + 2 * k - 2,
                    2 * k, 2 * k));
            }
            g.setColor(night ? new Color(26, 27, 31) : Color.WHITE);
            g.fill(r);
            final PdfPage p = doc.page(i);
            final boolean tiled = RenderService.tiled(p, scale);
            final double whole = tiled ? RenderService.backdropScale(p, scale) : scale;
            BufferedImage img = render.get(i, whole, null, 0, night, this::repaint);
            if (img == null) {
                img = render.any(i, whole, night);
            }
            if (img != null) {
                g.drawImage(img, (int) r.getX(), (int) r.getY(), (int) Math.round(r.getWidth()), (int) Math.round(r.getHeight()), null);
            }
            if (tiled) {
                tiles(g, i, p, r, scale);
            }
            final Graphics2D d = (Graphics2D) g.create();
            d.translate(r.getX(), r.getY());
            d.scale(zoom, zoom);
            over(d, i);
            d.dispose();
        }

        private void tiles(Graphics2D g, int i, PdfPage p, Rectangle2D r, double scale) {
            final AffineTransform t = g.getTransform();
            final double k = t.getScaleX(), ox = Math.round(t.getTranslateX() + r.getX() * k), oy = Math.round(t.getTranslateY() + r.getY()
                * k);
            final int w = (int) Math.ceil(p.displayWidth() * scale), h = (int) Math.ceil(p.displayHeight() * scale), s = RenderService.TILE;
            final Rectangle c = g.getClipBounds();
            final double x0 = t.getTranslateX() + c.x * k - ox, y0 = t.getTranslateY() + c.y * k - oy;
            final Graphics2D d = (Graphics2D) g.create();
            d.setTransform(AffineTransform.getTranslateInstance(ox, oy));
            for (int ty = Math.max(0, (int) Math.floor(y0 / s)); ty <= Math.min((h - 1) / s, (int) Math.floor((y0 + c.height * k) / s)); ty++) {
                for (int tx = Math.max(0, (int) Math.floor(x0 / s)); tx <= Math.min((w - 1) / s, (int) Math.floor((x0 + c.width * k)
                    / s)); tx++) {
                    final BufferedImage tile = render.tile(i, scale, tx, ty, null, 0, night, this::repaint);
                    if (tile != null) {
                        d.drawImage(tile, tx * s, ty * s, null);
                    }
                }
            }
            d.dispose();
        }

        /** What is laid over a page: the search, the selection, what is pointed at, what changed. */
        private void over(Graphics2D g, int i) {
            final long now = System.currentTimeMillis();
            final Color accent = SpdfTheme.accent();
            for (int k = 0; k < hits.size(); k++) {
                final int[] h = hits.get(k);
                if (h[0] == i) {
                    g.setColor(k == hit ? new Color(255, 140, 0, 130) : new Color(255, 214, 0, 95));
                    for (Rectangle2D a : doc.text(i).rects(h[1], h[2])) {
                        g.fill(a);
                    }
                }
            }
            final int[][] s = selection();
            if (s != null && i >= s[0][0] && i <= s[1][0]) {
                g.setColor(SpdfTheme.alpha(accent, 80));
                final PageText t = doc.text(i);
                for (Rectangle2D a : t.rects(i == s[0][0] ? s[0][1] : 0, i == s[1][0] ? s[1][1] : t.text.length())) {
                    g.fill(a);
                }
            }
            if (!edited.isEmpty()) {
                // written since the last save: the blue of the editor's own margin
                final double left = textRight > textLeft ? textLeft : 30;
                for (Mark m : edited) {
                    if (m.page() == i) {
                        g.setColor(new Color(32, 128, 214, night ? 40 : 26));
                        g.fill(grown(m.area(), 0.8));
                        g.setColor(new Color(32, 128, 214, 210));
                        g.fill(new Rectangle2D.Double(Math.max(2, Math.min(left, m.area().getMinX()) - 8), m.area().getMinY() - 0.5, 2.4, m.area()
                            .getHeight() + 1));
                    }
                }
            }
            final double c = 1 - (now - changesAt) / 2400.0;
            if (c > 0) {
                g.setColor(new Color(60, 180, 90, (int) (85 * Math.min(1, c * 1.6))));
                for (Mark m : changes) {
                    if (m.page() == i) {
                        g.fill(grown(m.area(), 1));
                    }
                }
            }
            final double f = 1 - (now - marksAt) / 2600.0;
            if (f > 0) {
                for (Mark m : marks) {
                    if (m.page() == i) {
                        g.setColor(SpdfTheme.alpha(accent, (int) (70 * Math.min(1, f * 1.8))));
                        g.fill(grown(m.area(), 1.5));
                        g.setColor(SpdfTheme.alpha(accent, (int) (220 * Math.min(1, f * 1.8))));
                        g.setStroke(new BasicStroke((float) (1 / zoom)));
                        g.draw(grown(m.area(), 1.5));
                    }
                }
            }
            if (place != null && place.page() == i) {
                // in the margin, beside the line
                final double y = place.area().getCenterY(), x = Math.max(3, (textRight > textLeft ? Math.min(textLeft, place.area().getMinX())
                    : place.area().getMinX()) - 12 / Math.max(0.7, zoom)), u = 5 / Math.max(0.6, zoom);
                final Path2D.Double a = new Path2D.Double();
                a.moveTo(x, y - u);
                a.lineTo(x + 1.5 * u, y);
                a.lineTo(x, y + u);
                a.closePath();
                g.setColor(SpdfTheme.alpha(accent, 210));
                g.fill(a);
            }
        }

        private Rectangle2D grown(Rectangle2D r, double by) {
            return new Rectangle2D.Double(r.getX() - by, r.getY() - by, r.getWidth() + 2 * by, r.getHeight() + 2 * by);
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return new Dimension(480, 640);
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle v, int orientation, int direction) {
            return 48;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle v, int orientation, int direction) {
            return orientation == SwingConstants.VERTICAL ? (int) (v.height * 0.9) : (int) (v.width * 0.9);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return totalW <= getParent().getWidth();
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return totalH <= getParent().getHeight();
        }
    }

    // ------------------------------------------------------------------
    // What floats over the pages
    // ------------------------------------------------------------------

    /** A rounded strip over the pages. */
    private static class Strip extends JPanel {
        private static final long serialVersionUID = 1L;

        Strip() {
            super(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 1, 0));
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 5));
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(SpdfTheme.alpha(SpdfTheme.widget(), 238));
            g.fill(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1, getHeight() - 1, 10, 10));
            g.setColor(SpdfTheme.border());
            g.draw(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1, getHeight() - 1, 10, 10));
            g.dispose();
        }
    }

    private static JTextField field(int columns) {
        final JTextField f = new JTextField(columns);
        f.setFont(SpdfTheme.ui(Font.PLAIN, 12));
        f.setBackground(SpdfTheme.input());
        f.setForeground(SpdfTheme.fg());
        f.setCaretColor(SpdfTheme.fg());
        f.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(SpdfTheme.border()), BorderFactory.createEmptyBorder(
            1, 4, 1, 4)));
        return f;
    }

    private final class Bar extends Strip {
        private static final long serialVersionUID = 1L;

        private final JTextField page = field(3);
        private final JLabel of = new JLabel(), percent = new JLabel("", SwingConstants.CENTER);

        Bar() {
            page.setHorizontalAlignment(SwingConstants.RIGHT);
            page.setToolTipText("Page: type a number");
            page.addActionListener(e -> {
                try {
                    go(Integer.parseInt(page.getText().strip()) - 1, 0);
                } catch (NumberFormatException x) {
                    refresh();
                }
                canvas.requestFocusInWindow();
            });
            for (JLabel l : new JLabel[] {of, percent}) {
                l.setFont(SpdfTheme.ui(Font.PLAIN, 12));
                l.setForeground(SpdfTheme.muted());
            }
            percent.setToolTipText("Zoom: Ctrl and the wheel");
            button("up", "Page before", () -> go(page() - 1, 0));
            add(page);
            add(of);
            button("down", "Next page", () -> go(page() + 1, 0));
            button("zoomout", "Smaller (Ctrl -)", () -> zoom(zoom / 1.2));
            add(percent);
            button("zoomin", "Larger (Ctrl +)", () -> zoom(zoom * 1.2));
            button("fitwidth", "Fit the width of the pages", () -> SpdfReader.this.fit(Fit.WIDTH));
            button("text", "Fit the text: the margins go", () -> SpdfReader.this.fit(Fit.TEXT));
            button("fitpage", "Fit a page", () -> SpdfReader.this.fit(Fit.PAGE));
            button("moon", "Dark paper", () -> night(!night));
            button("search", "Find in the pages (Ctrl F)", SpdfReader.this::openSearch);
        }

        private void button(String icon, String tip, Runnable r) {
            final Icon i = SpdfTheme.icon(icon, 15);
            final FlatButton b = new FlatButton(i, tip);
            b.setBorder(BorderFactory.createEmptyBorder(3, 4, 3, 4));
            b.addActionListener(e -> {
                r.run();
                canvas.requestFocusInWindow();
            });
            add(b);
        }

        void refresh() {
            if (doc != null && py.length > 0) {
                if (!page.isFocusOwner()) {
                    page.setText(String.valueOf(page() + 1));
                }
                of.setText("/ " + pageCount() + " ");
                percent.setText(Math.round(zoom * 100) + "%");
                percent.setPreferredSize(new Dimension(percent.getFontMetrics(percent.getFont()).stringWidth("8888%"), percent
                    .getPreferredSize().height));
            }
        }
    }

    private final class FindBar extends Strip {
        private static final long serialVersionUID = 1L;

        final JTextField field = field(16);
        final JLabel count = new JLabel();

        FindBar() {
            count.setFont(SpdfTheme.ui(Font.PLAIN, 11));
            count.setForeground(SpdfTheme.muted());
            count.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 2));
            add(field);
            add(count);
            for (Object[] b : new Object[][] {{"up", "Before (Shift F3)", -1}, {"down", "Next (F3)", 1}}) {
                final FlatButton f = new FlatButton(SpdfTheme.icon((String) b[0], 14), (String) b[1]);
                f.addActionListener(e -> step((int) b[2]));
                add(f);
            }
            final FlatButton x = new FlatButton(SpdfTheme.icon("close", 13), "Close (Esc)");
            x.addActionListener(e -> close());
            add(x);
            field.getDocument().addDocumentListener(new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                    run();
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                    run();
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                    run();
                }
            });
            field.addActionListener(e -> step((e.getModifiers() & ActionEvent.SHIFT_MASK) != 0 ? -1 : 1));
            field.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
            field.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK), "before");
            field.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_F3, 0), "next");
            field.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_F3, InputEvent.SHIFT_DOWN_MASK), "before");
            field.getActionMap().put("close", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    close();
                }
            });
            field.getActionMap().put("before", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    step(-1);
                }
            });
            field.getActionMap().put("next", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    step(1);
                }
            });
        }

        void open(String text) {
            if (doc == null) {
                return;
            }
            setVisible(true);
            if (!text.isBlank() && text.length() < 80) {
                field.setText(text);
            }
            layers.revalidate();
            field.requestFocusInWindow();
            field.selectAll();
            run();
        }

        void close() {
            setVisible(false);
            hits.clear();
            hit = -1;
            search++;
            canvas.repaint();
            canvas.requestFocusInWindow();
        }

        void step(int by) {
            if (!hits.isEmpty()) {
                hit = Math.floorMod(hit + by, hits.size());
                showHit();
            }
        }

        /** Looks for the words in all the pages, spaces and line breaks alike, away from the event thread. */
        void run() {
            final int id = ++search;
            hits.clear();
            hit = -1;
            final String q = field.getText().strip();
            final SpdfDoc d = doc;
            if (q.length() < 2 || d == null) {
                showHit();
                return;
            }
            final StringBuilder b = new StringBuilder();
            for (String w : q.split("\\s+")) {
                b.append(b.length() == 0 ? "" : "\\s+").append(Pattern.quote(w));
            }
            final Pattern p = Pattern.compile(b.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            final int from = page();
            final Thread t = new Thread(() -> {
                final List<int[]> all = new ArrayList<>();
                for (int i = 0; i < d.pageCount() && id == search && all.size() < 5000; i++) {
                    try {
                        final Matcher m = p.matcher(d.text(i).text);
                        while (m.find()) {
                            all.add(new int[] {i, m.start(), m.end()});
                        }
                    } catch (RuntimeException e) {
                        continue;
                    }
                }
                SwingUtilities.invokeLater(() -> {
                    if (id == search && doc == d) {
                        hits.addAll(all);
                        for (int k = 0; k < hits.size() && hit < 0; k++) {
                            hit = hits.get(k)[0] >= from ? k : -1;
                        }
                        hit = hit < 0 && !hits.isEmpty() ? 0 : hit;
                        showHit();
                        layers.revalidate();
                    }
                });
            }, "spdf-find");
            t.setDaemon(true);
            t.start();
        }
    }

    /** A line of words at the foot of the view. */
    private static final class Chip extends Strip {
        private static final long serialVersionUID = 1L;

        private final JLabel text = new JLabel();
        private Color color = Color.GRAY;

        Chip() {
            text.setFont(SpdfTheme.ui(Font.PLAIN, 12));
            text.setBorder(BorderFactory.createEmptyBorder(1, 14, 1, 4));
            add(text);
        }

        void set(String s, Color c) {
            setVisible(s != null);
            text.setText(s == null ? "" : s);
            text.setForeground(SpdfTheme.fg());
            color = c == null ? SpdfTheme.accent() : c;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            final Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(color);
            g.fillOval(9, getHeight() / 2 - 4, 8, 8);
            g.dispose();
        }
    }

    /** The first page of a PDF as a picture of a width in pixels: what a figure looks like. */
    public static BufferedImage picture(java.nio.file.Path file, int width) throws java.io.IOException {
        final SpdfDoc d = SpdfDoc.open(file, null);
        final RenderService r = new RenderService(d);
        try {
            final PdfPage p = d.page(0);
            return r.render(0, Math.min(width / p.displayWidth(), width * 0.8 / p.displayHeight()), null, false);
        } finally {
            r.shutdown();
        }
    }

    /** The zoom in words, for a status line. */
    public String zoomText() {
        return String.format(Locale.ROOT, "%.0f%%", zoom * 100);
    }

    /** What a click of a toolbar of the window should give the keys to. */
    public Component view() {
        return canvas;
    }
}
