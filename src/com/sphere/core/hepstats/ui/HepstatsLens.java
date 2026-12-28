package com.sphere.core.hepstats.ui;

import com.sphere.core.hepstats.Catalog;
import com.sphere.core.hepstats.Catalog.Entry;
import com.sphere.core.hepstats.HepstatsSettings;
import com.sphere.core.hepstats.HepstatsSettings.Context;
import com.sphere.core.hepstats.Pointed;
import com.sphere.core.hepstats.Sample;

import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;

/**
 * What the mouse shows: the entries a place of Sphere shows, computed on what the mouse is over, as lines a tooltip
 * or a card carries. What does not depend on where the mouse is (a mean, a fit) is computed once per sample, away
 * from the screen's thread, and kept; what does (the errors of the bin under the mouse) is computed at once.
 */
public final class HepstatsLens {

    private HepstatsLens() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /** Beyond this many numbers, the slow entries (resampling, toys) wait for a click in the Hepstats window. */
    static final int SLOW_LIMIT = 5000;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "hepstats-lens");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    /** The lines of the entries that do not follow the mouse, per sample's data (weakly, as the data come and go). */
    private static final Map<Object, Map<String, Catalog.Line>> KEPT = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Boolean> RUNNING = Collections.synchronizedMap(new WeakHashMap<>());

    /** What identifies a sample's data: its main array (the same object as long as the data are the same). */
    private static Object key(Sample s) {
        if (s.counts() != null) {
            return s.counts();
        }
        if (s.values() != null) {
            return s.values();
        }
        if (s.pointsX() != null) {
            return s.pointsX();
        }
        return s.function() != null ? s.function() : s;
    }

    private static boolean followsMouse(Entry e, Sample s) {
        for (Catalog.Param p : e.params()) {
            final boolean place = p.bind() != null && p.bind() != Catalog.Bind.FUNCTION && p.bind() != Catalog.Bind.SURFACE
                && p.bind() != Catalog.Bind.VARIABLES;
            if (place && p.from(s) != null) {
                return true;
            }
        }
        return false;
    }

    /** True when an entry has something to say of a sample: of a function, only where the mouse is on it. */
    static boolean speaks(Entry e, Sample s) {
        boolean function = false;
        for (Catalog.Param p : e.params()) {
            function |= p.bind() == Catalog.Bind.FUNCTION || p.bind() == Catalog.Bind.SURFACE;
        }
        return e.appliesTo(s) && (!function || followsMouse(e, s));
    }

    /**
     * The lines a place shows for a sample, in the order chosen: those that follow the mouse computed now, the others
     * from what was kept (computing them in the background when they are not there yet, then calling done).
     */
    public static List<Catalog.Line> lines(Context c, Sample s, Runnable done) {
        final List<Catalog.Line> out = new ArrayList<>();
        if (s == null || s.isEmpty()) {
            return out;
        }
        final Object key = key(s);
        final Map<String, Catalog.Line> kept = KEPT.get(key);
        final List<Entry> pending = new ArrayList<>();
        for (Entry e : HepstatsSettings.selected(c)) {
            if (!speaks(e, s)) {
                continue;
            }
            if (followsMouse(e, s)) {
                out.add(e.line(s, HepstatsSettings.params(e)));
            } else if (kept != null && kept.containsKey(e.id)) {
                out.add(kept.get(e.id));
            } else if (e.isSlow() && s.size() > SLOW_LIMIT) {
                out.add(new Catalog.Line(e.id, e.title, "(a large sample: the Hepstats window computes it)", true));
            } else {
                pending.add(e);
            }
        }
        if (!pending.isEmpty() && RUNNING.putIfAbsent(key, Boolean.TRUE) == null) {
            final Sample still = s.at(Double.NaN);
            WORKER.submit(() -> {
                try {
                    final Map<String, Catalog.Line> m = new LinkedHashMap<>();
                    final Map<String, Catalog.Line> before = KEPT.get(key);
                    if (before != null) {
                        m.putAll(before);
                    }
                    for (Entry e : pending) {
                        m.put(e.id, e.line(still, HepstatsSettings.params(e)));
                    }
                    KEPT.put(key, m);
                } finally {
                    RUNNING.remove(key);
                }
                if (done != null) {
                    SwingUtilities.invokeLater(done);
                }
            });
        }
        if (!pending.isEmpty()) {
            out.add(new Catalog.Line("", "…", "computing " + pending.size() + " more", false));
        }
        return out;
    }

    /** Forgets what was kept (the parameters or the lists changed). */
    public static void forget() {
        KEPT.clear();
    }

    static {
        HepstatsSettings.addListener(HepstatsLens::forget);
    }

    static String escape(String t) {
        return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * The lines as rows of a tooltip's HTML, under a rule and a title (without the html tags, to be put after what the
     * tooltip says already); "" when the lens is off or nothing applies.
     */
    public static String html(Context c, Sample s, int max, Runnable done) {
        if (!HepstatsSettings.lens() || s == null || s.isEmpty()) {
            return "";
        }
        final List<Catalog.Line> lines = lines(c, s, done);
        if (lines.isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder("<hr><b>Hepstats</b> <span style='color:gray'>(" + escape(c.title)
            + ")</span><table cellspacing=0 cellpadding=1>");
        int n = 0;
        for (Catalog.Line l : lines) {
            if (n++ >= max) {
                sb.append("<tr><td colspan=2 style='color:gray'>… ").append(lines.size() - max)
                    .append(" more in the Hepstats menu</td></tr>");
                break;
            }
            sb.append("<tr><td style='color:gray'>").append(escape(l.label())).append("</td><td>")
                .append(l.failed() ? "<i>" : "<b>").append(folded(l.text(), 90, 2)).append(l.failed() ? "</i>" : "</b>")
                .append("</td></tr>");
        }
        return sb.append("</table>").toString();
    }

    /** Asks the tooltip of a component under the mouse again, once what it shows has been computed. */
    public static void refreshTooltip(JComponent c) {
        final Point p = c.getMousePosition();
        if (p == null || !c.isShowing()) {
            return;
        }
        ToolTipManager.sharedInstance().mouseMoved(new MouseEvent(c, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0,
            p.x, p.y, 0, false));
    }

    /** A text in rows of at most so many characters, parted where a reader would; what is beyond the last row is left out. */
    private static String folded(String t, int width, int rows) {
        final StringBuilder sb = new StringBuilder();
        String rest = t;
        for (int row = 1; rest.length() > width && row < rows; row++) {
            final int cut = fold(rest, width);
            sb.append(escape(rest.substring(0, cut))).append("<br>");
            rest = rest.substring(cut).stripLeading();
        }
        return sb.append(escape(shorten(rest, width))).toString();
    }

    /** Where a row of a text ends: after its last part (·), else its last comma outside brackets, inside them, or a space. */
    private static int fold(String t, int width) {
        int part = 0;
        int outside = 0;
        int inside = 0;
        int space = 0;
        int depth = 0;
        for (int i = 0; i < width; i++) {
            final char c = t.charAt(i);
            depth += c == '(' || c == '[' ? 1 : c == ')' || c == ']' ? -1 : 0;
            if (c == ' ') {
                space = i;
            } else if (c == '·') {
                part = i + 1;
            } else if (c == ',' && depth == 0) {
                outside = i + 1;
            } else if (c == ',') {
                inside = i + 1;
            }
        }
        for (int cut : new int[]{part, outside, inside}) {
            if (cut > width / 4) {
                return cut;
            }
        }
        return space > 0 ? space : width;
    }

    static String shorten(String t, int max) {
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    /**
     * Makes the tooltip of a component that has none of its own carry the lines of a place for what the mouse is over,
     * the mouse's sample remembered for ':hepstats run --here'.
     */
    public static void follow(JComponent component, Context c, String where, Function<Point, Sample> sampleAt) {
        ToolTipManager.sharedInstance().registerComponent(component);
        final MouseAdapter m = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                final Sample s;
                try {
                    s = sampleAt.apply(e.getPoint());
                } catch (RuntimeException unreadable) {
                    component.setToolTipText(null);
                    return;
                }
                if (s == null || s.isEmpty()) {
                    component.setToolTipText(null);
                    return;
                }
                Pointed.set(s, c, where);
                final String body = html(c, s, 14, () -> {
                    final Sample again = sampleAt.apply(component.getMousePosition() == null ? e.getPoint()
                        : component.getMousePosition());
                    if (again != null) {
                        component.setToolTipText("<html><b>" + folded(again.summary(), 90, 2) + "</b>"
                            + html(c, again, 14, null) + "</html>");
                    }
                });
                component.setToolTipText(body.isEmpty() ? null : "<html><b>" + folded(s.summary(), 90, 2) + "</b>" + body
                    + "</html>");
            }
        };
        component.addMouseMotionListener(m);
    }
}
