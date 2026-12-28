package com.sphere.core.snn.graph;

import com.sphere.core.snn.feynman.FeynCheck;
import com.sphere.core.snn.feynman.FeynDiagram;
import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Style;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;
import com.sphere.core.snn.feynman.FeynGeometry;
import com.sphere.core.snn.feynman.FeynPainter;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.JComponent;
import javax.swing.ToolTipManager;

/**
 * The graphics area of the Feynman studio: the diagram drawn as it will be printed (on its sheet of paper, or straight on
 * Creo's gradient), and edited with the mouse.
 *
 * <ul>
 * <li>Select: a click picks a vertex or a line (Shift adds), a drag moves what is picked (snapped to the grid), a drag in
 * the empty picks what the frame holds. The small square at the middle of a picked line bends it: drag it aside.</li>
 * <li>Vertex: a click in the empty puts a vertex there; a click on a line splits it with a new vertex (where a gluon will
 * be radiated from).</li>
 * <li>Line: a drag from a vertex (or a line, or the empty) to another draws a line of the style or the particle chosen;
 * the ends missing are made, a line under either end is split. Out and back to the same vertex draws a loop.</li>
 * <li>Mark: a click on a vertex gives it the mark chosen (a second click takes it away).</li>
 * </ul>
 * The wheel zooms where the mouse is, the middle button (or the right one, dragged) moves the view. What the physics
 * check found wrong is shown where it is: a red or amber badge on the vertex or the line, its words in its tooltip.
 * <p>
 * The white paper is the whole drawing area: the window less a narrow frame of Creo's gradient, and the rows of chips above
 * and below it. Its size is set by the window alone, never by what is dragged on it; fitting a diagram leaves room around
 * it. A drag (a move, a bend) goes up to its edge however fast the mouse goes past it, then slides along it, and stops
 * there: nothing is ever drawn off the paper, cut by the window's edge, or moved but what the mouse holds. The wheel,
 * turned in the middle of a drag, zooms out to take things farther (about the mouse, or about the paper's middle when the
 * mouse is off it); the arrow keys stop at the edge too; a vertex put in the frame or the rows lands just inside the paper.
 * A resized window keeps the drawing in the middle of the paper, fitted again only when the paper no longer holds it.
 * Four corners marked on the paper frame what is printed. The words over it (the diagram's name, the tool, the mouse's
 * place) are on chips, readable on the paper as on the gradient, light or dark.
 */
final class FeynCanvas extends JComponent {

    private static final long serialVersionUID = 1L;

    enum Tool { SELECT, VERTEX, LINE, MARK }

    /** What the studio is told of, and asked. */
    interface Listener {
        /** The selection changed (the properties follow it). */
        void selectionChanged();

        /** A change is about to be made: the state before it is kept to undo it. */
        void editing();

        /** A change was made. */
        void edited();

        /** Words for the status bar. */
        void hint(String text);

        /** The menu of what is under the mouse (an id, or null for the empty), at (x, y). */
        void popup(String id, int x, int y);

        /** What a vertex or a line is, for its tooltip. */
        String describe(String id);

        /** A double click on a vertex or a line: its label to be written. */
        void focusLabel(String id);

        /** The tool was changed from the canvas (Escape). */
        void toolChanged();
    }

    private final transient Listener listener;
    private transient FeynDiagram diagram = new FeynDiagram();
    private transient FeynGeometry geo = FeynGeometry.of(diagram);
    transient FeynGeometry.Options options = new FeynGeometry.Options(true, false, false, 1.0, null);

    Tool tool = Tool.SELECT;
    Style lineStyle = Style.FERMION;
    /** The particle new lines carry (its style and label taken from it), or empty for a line of {@link #lineStyle} alone. */
    String particle = "";
    String mark = "dot";

    boolean grid = true;
    boolean snap = true;
    boolean paper = true;
    boolean badges = true;

    final transient Set<String> selected = new LinkedHashSet<>();
    private String hover;
    private final transient Map<String, FeynCheck.Item> problems = new LinkedHashMap<>();

    // the view: one unit of the diagram is 'scale' pixels; its (0, 0) at (ox, oy)
    private double scale = 120;
    private double ox = 300;
    private double oy = 300;
    private boolean fitPending = true;

    // what a drag is doing
    private enum Drag { NONE, MOVE, BEND, BAND, PAN, LINE }

    private Drag drag = Drag.NONE;
    private Point press;
    private Point mouse;
    private boolean changed;
    private final transient Map<String, double[]> startXY = new LinkedHashMap<>();
    private String bendLine;
    private String lead;              // the vertex a move is led by (it lands on the grid), or null
    private String lineFrom;          // the vertex a line being drawn leaves (null: a point in the empty or on a line)
    private double[] lineStart;       // where it starts, in the diagram's units
    private String lineStartOn;       // the line it starts on, to be split
    private double farthest;
    private double[] farPoint;
    private double panX;
    private double panY;

    /** The frame of Creo's gradient left at the paper's sides, in pixels. */
    private static final int FRAME = 14;
    /** The rows above and below the paper, where the chips are (the diagram's name; the tool, the mouse's place). */
    private static final int ROW = 40;
    /** How near the paper's edge a drag may take the drawing, its labels included, in pixels. */
    private static final int ROOM = 6;

    // a move or a bend kept in sight: what it may not take the drawing past, and the last place that stayed inside it
    private double[] limit;
    private double okDx;
    private double okDy;
    private double okBend;
    private double okLoopAngle;
    // where the mouse was pressed, in the diagram's units: a move zoomed by the wheel half way goes on from there, no jump
    private double pressWx;
    private double pressWy;
    // the canvas's size when last seen: a resize keeps the drawing in the middle of the paper
    private int seenW;
    private int seenH;

    FeynCanvas(Listener listener) {
        this.listener = listener;
        setFocusable(true);
        setOpaque(true);
        putClientProperty("creo.keep", Boolean.TRUE);
        ToolTipManager.sharedInstance().registerComponent(this);
        final MouseAdapter m = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                pressed(e);
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                dragged(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                released(e);
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                moved(e);
            }

            @Override
            public void mouseExited(MouseEvent e) {
                mouse = null;
                setHover(null);
                repaint();
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && e.getButton() == MouseEvent.BUTTON1 && tool == Tool.SELECT) {
                    final String id = hit(e.getX(), e.getY());
                    if (id != null) {
                        listener.focusLabel(id);
                    }
                }
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                zoomAt(Math.pow(1.15, -e.getPreciseWheelRotation()), e.getX(), e.getY());
            }
        };
        addMouseListener(m);
        addMouseMotionListener(m);
        addMouseWheelListener(m);
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                resized();
            }
        });
        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                key(e);
            }
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The diagram
    // ------------------------------------------------------------------------------------------------------------------

    FeynDiagram diagram() {
        return diagram;
    }

    FeynGeometry geometry() {
        return geo;
    }

    /** Another diagram to show and edit (the view fitted to it when 'fit'). */
    void setDiagram(FeynDiagram d, boolean fit) {
        diagram = d == null ? new FeynDiagram() : d;
        selected.removeIf(id -> diagram.vertex(id) == null && diagram.line(id) == null);
        hover = null;
        rebuild();
        if (fit) {
            fitPending = true;
        }
        repaint();
    }

    /** The drawing made again from the diagram (after any change to it or to the options). */
    void rebuild() {
        geo = FeynGeometry.of(diagram, options);
        repaint();
    }

    /** What the physics check found, shown where it is. */
    void setProblems(List<FeynCheck.Item> items) {
        problems.clear();
        if (items != null) {
            for (FeynCheck.Item it : items) {
                if (it.about() == null || "ok".equals(it.level())) {
                    continue;
                }
                final FeynCheck.Item have = problems.get(it.about());
                if (have == null || rank(it.level()) > rank(have.level())) {
                    problems.put(it.about(), it);
                }
            }
        }
        repaint();
    }

    private static int rank(String level) {
        return switch (level) {
            case "error" -> 3;
            case "warn" -> 2;
            case "info" -> 1;
            default -> 0;
        };
    }

    void select(String id, boolean add) {
        if (!add) {
            selected.clear();
        }
        if (id != null) {
            selected.add(id);
        }
        listener.selectionChanged();
        repaint();
    }

    void selectAll() {
        selected.clear();
        for (Vertex v : diagram.vertices) {
            selected.add(v.id);
        }
        for (Line l : diagram.lines) {
            selected.add(l.id);
        }
        listener.selectionChanged();
        repaint();
    }

    List<Vertex> selectedVertices() {
        final List<Vertex> out = new ArrayList<>();
        for (String id : selected) {
            final Vertex v = diagram.vertex(id);
            if (v != null) {
                out.add(v);
            }
        }
        return out;
    }

    List<Line> selectedLines() {
        final List<Line> out = new ArrayList<>();
        for (String id : selected) {
            final Line l = diagram.line(id);
            if (l != null) {
                out.add(l);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The view
    // ------------------------------------------------------------------------------------------------------------------

    double sx(double x) {
        return ox + x * scale;
    }

    double sy(double y) {
        return oy - y * scale;
    }

    double wx(double px) {
        return (px - ox) / scale;
    }

    double wy(double py) {
        return (oy - py) / scale;
    }

    /**
     * The whole diagram in view, at no more than three times its printed size, in the middle of the paper with room around
     * it (an eighth of the paper on each side) for its vertices to be dragged out before the paper's edge stops them.
     */
    void fit() {
        if (getWidth() <= 0 || getHeight() <= 0) {
            fitPending = true;
            return;
        }
        fitPending = false;
        double[] b = geo.bounds();
        if (diagram.vertices.isEmpty()) {
            b = new double[]{0, 0, 4, 3};
        }
        final double bw = Math.max(0.5, b[2] - b[0]);
        final double bh = Math.max(0.5, b[3] - b[1]);
        final double pw = getWidth() - 2.0 * FRAME;
        final double ph = getHeight() - 2.0 * ROW;
        final double mx = Math.max(36, pw / 8);
        final double my = Math.max(30, ph / 8);
        scale = Math.max(20, Math.min(Math.min((pw - 2 * mx) / bw, (ph - 2 * my) / bh), 260));
        ox = FRAME + pw / 2 - (b[0] + b[2]) / 2 * scale;
        oy = ROW + ph / 2 + (b[1] + b[3]) / 2 * scale;
        if (limit != null) {
            limit = limitNow();
        }
        repaint();
    }

    void zoomAt(double factor, double px, double py) {
        final double ns = Math.max(12, Math.min(1500, scale * factor));
        // about the mouse when it is on the paper, else (off it: on the frame, the rows of chips, or past the window's edge in
        // a drag) about the paper's middle: zoomed out, what is on the paper stays on it, and room is made on every side
        final boolean onPaper = px >= FRAME + ROOM && px <= getWidth() - FRAME - ROOM && py >= ROW + ROOM
            && py <= getHeight() - ROW - ROOM;
        final double ax = onPaper ? px : getWidth() / 2.0;
        final double ay = onPaper ? py : getHeight() / 2.0;
        final double wx = wx(ax);
        final double wy = wy(ay);
        scale = ns;
        ox = ax - wx * scale;
        oy = ay + wy * scale;
        // the wheel turned in the middle of a drag: the drag goes on from here, the paper's edge where it now falls (a
        // vertex held at the edge goes on towards the mouse, as far as the paper now lets it)
        if (drag == Drag.PAN && press != null && mouse != null) {
            panX = ox - (mouse.x - press.x);
            panY = oy - (mouse.y - press.y);
        }
        if (limit != null) {
            limit = limitNow();
            if (mouse != null && (drag == Drag.MOVE && changed || drag == Drag.BEND)) {
                dragTo(mouse.x, mouse.y);
            }
        }
        repaint();
    }

    void zoom(double factor) {
        zoomAt(factor, getWidth() / 2.0, getHeight() / 2.0);
    }

    /**
     * The window made bigger or smaller (or a panel beside it opened, closed): the drawing kept in the middle of the paper,
     * at its size; fitted again only if the paper held it before and no longer does, so that nothing of it is cut.
     */
    private void resized() {
        final int w = getWidth();
        final int h = getHeight();
        if (seenW > 0 && seenH > 0 && w > 0 && h > 0 && !fitPending) {
            final boolean held = holds(seenW, seenH);
            ox += (w - seenW) / 2.0;
            oy += (h - seenH) / 2.0;
            if (held && !holds(w, h)) {
                fit();
            } else if (limit != null) {
                limit = limitNow();
            }
        }
        seenW = w;
        seenH = h;
        repaint();
    }

    /** Whether the paper of a canvas of this size holds the whole drawing (its labels included), clear of its edge. */
    private boolean holds(int w, int h) {
        if (diagram.vertices.isEmpty()) {
            return true;
        }
        final double[] b = geo.bounds();
        return sx(b[0]) >= FRAME + ROOM - 0.5 && sx(b[2]) <= w - FRAME - ROOM + 0.5 && sy(b[3]) >= ROW + ROOM - 0.5
            && sy(b[1]) <= h - ROW - ROOM + 0.5;
    }

    /**
     * What a drag may not take the drawing past, in the diagram's units: the paper less a little room (clear of the chips at
     * its top and bottom), or as far as the drawing already reaches past that (zoomed in): a drag never takes anything
     * farther out of sight. Null when the window is too small to hold anything.
     */
    private double[] limitNow() {
        if (getWidth() <= 2 * (FRAME + ROOM) + 20 || getHeight() <= 2 * (ROW + ROOM) + 20) {
            return null;
        }
        final double x0 = wx(FRAME + ROOM);
        final double x1 = wx(getWidth() - FRAME - ROOM);
        final double y0 = wy(getHeight() - ROW - ROOM);
        final double y1 = wy(ROW + ROOM);
        if (diagram.vertices.isEmpty()) {
            return new double[]{x0, y0, x1, y1};
        }
        final double[] b = geo.bounds();
        return new double[]{Math.min(x0, b[0]), Math.min(y0, b[1]), Math.max(x1, b[2]), Math.max(y1, b[3])};
    }

    /** Whether a drawing of these bounds stays inside a limit (no limit: anywhere). */
    private static boolean within(double[] b, double[] lim) {
        final double e = 1e-9;
        return lim == null || (b[0] >= lim[0] - e && b[1] >= lim[1] - e && b[2] <= lim[2] + e && b[3] <= lim[3] + e);
    }

    /** Whether a drawing of these bounds stays where a drag may take it. */
    private boolean inside(double[] b) {
        return within(b, limit);
    }

    /**
     * A new vertex's place, on the grid and on the paper: a click in the frame or the rows around the paper puts it just
     * inside the paper's edge, so that the paper never has to grow to hold it.
     */
    private double[] onPaper(double x, double y) {
        if (getWidth() <= 2 * (FRAME + ROOM) + 60 || getHeight() <= 2 * (ROW + ROOM) + 60) {
            return new double[]{snap(x), snap(y)};
        }
        final int in = ROOM + 24;
        return new double[]{snapIn(x, wx(FRAME + in), wx(getWidth() - FRAME - in)),
            snapIn(y, wy(getHeight() - ROW - in), wy(ROW + in))};
    }

    /** A value on the grid between two bounds: the nearest step of the grid inside them, or the bound itself off the grid. */
    private double snapIn(double v, double lo, double hi) {
        final double s = snap(v);
        if (s >= lo && s <= hi) {
            return s;
        }
        if (s < lo) {
            final double up = snap ? Math.ceil(lo * 4) / 4.0 : Math.ceil(lo * 100) / 100.0;
            return up <= hi ? up : lo;
        }
        final double down = snap ? Math.floor(hi * 4) / 4.0 : Math.floor(hi * 100) / 100.0;
        return down >= lo ? down : hi;
    }

    /** A move's step on the grid: the vertex under the mouse lands on it, the others keep their places relative to it. */
    private double snapMove(double d, int axis) {
        if (lead != null && startXY.containsKey(lead)) {
            final double s = startXY.get(lead)[axis];
            return snap(s + d) - s;
        }
        return snap ? Math.round(d * 4) / 4.0 : d;
    }

    /**
     * A move taken as far as the paper lets it from (ax, ay), where the drawing is in sight, towards (bx, by): the way
     * halved nine times, the farthest place that stays in sight kept (in okDx, okDy). However fast the mouse went past the
     * edge, the drawing comes up to it.
     */
    private void reach(double ax, double ay, double bx, double by) {
        if (ax == bx && ay == by) {
            return;
        }
        double lo = 0;
        double hi = 1;
        // on the grid, halving soon comes back to places already tried: what they gave is known, no drawing made again
        double failX = Double.NaN;
        double failY = Double.NaN;
        for (int i = 0; i < 9; i++) {
            final double t = (lo + hi) / 2;
            final double cx = snapMove(ax + t * (bx - ax), 0);
            final double cy = snapMove(ay + t * (by - ay), 1);
            if (cx == okDx && cy == okDy) {
                lo = t;
            } else if (cx == failX && cy == failY) {
                hi = t;
            } else if (place(cx, cy)) {
                lo = t;
            } else {
                hi = t;
                failX = cx;
                failY = cy;
            }
        }
    }

    /** The geometry made again, and whether it stays where a drag may take it. */
    private boolean fits() {
        geo = FeynGeometry.of(diagram, options);
        return inside(geo.bounds());
    }

    /** The vertices a move holds put (dx, dy) from where they were picked up: kept if the drawing then stays in sight. */
    private boolean place(double dx, double dy) {
        for (Map.Entry<String, double[]> en : startXY.entrySet()) {
            final Vertex v = diagram.vertex(en.getKey());
            if (v != null) {
                v.x = en.getValue()[0] + dx;
                v.y = en.getValue()[1] + dy;
            }
        }
        geo = FeynGeometry.of(diagram, options);
        if (!inside(geo.bounds())) {
            return false;
        }
        okDx = dx;
        okDy = dy;
        return true;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Picking
    // ------------------------------------------------------------------------------------------------------------------

    private String vertexAt(double px, double py) {
        String best = null;
        double bd = 9;
        for (Vertex v : diagram.vertices) {
            final double d = Math.hypot(sx(v.x) - px, sy(v.y) - py);
            if (d < bd) {
                bd = d;
                best = v.id;
            }
        }
        return best;
    }

    private String lineAt(double px, double py) {
        String best = null;
        double bd = 7;
        final double x = wx(px);
        final double y = wy(py);
        for (Line l : diagram.lines) {
            if (diagram.vertex(l.from) == null || diagram.vertex(l.to) == null) {
                continue;
            }
            final double d = FeynGeometry.path(diagram, l).distance(x, y) * scale;
            if (d < bd) {
                bd = d;
                best = l.id;
            }
        }
        if (best == null) {
            // its label picks it too
            for (Map.Entry<String, double[]> e : geo.labelPoints.entrySet()) {
                final double d = Math.hypot(sx(e.getValue()[0]) - px, sy(e.getValue()[1]) - py);
                if (d < 11 && diagram.line(e.getKey()) != null) {
                    return e.getKey();
                }
            }
        }
        return best;
    }

    String hit(double px, double py) {
        final String v = vertexAt(px, py);
        return v != null ? v : lineAt(px, py);
    }

    /** The middle of a line's path, where its handle for bending is. */
    private double[] middle(Line l) {
        final FeynGeometry.Path p = FeynGeometry.path(diagram, l);
        return p.at(p.length() / 2);
    }

    private boolean onBendHandle(double px, double py) {
        if (selected.size() != 1) {
            return false;
        }
        final Line l = diagram.line(selected.iterator().next());
        if (l == null || diagram.vertex(l.from) == null || diagram.vertex(l.to) == null) {
            return false;
        }
        final double[] m = middle(l);
        return Math.abs(sx(m[0]) - px) <= 6 && Math.abs(sy(m[1]) - py) <= 6;
    }

    private double snap(double v) {
        return snap ? Math.round(v * 4) / 4.0 : Math.round(v * 100) / 100.0;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The mouse
    // ------------------------------------------------------------------------------------------------------------------

    private void pressed(MouseEvent e) {
        requestFocusInWindow();
        press = e.getPoint();
        mouse = e.getPoint();
        pressWx = wx(press.x);
        pressWy = wy(press.y);
        changed = false;
        if (e.getButton() == MouseEvent.BUTTON2 || e.getButton() == MouseEvent.BUTTON3) {
            drag = Drag.PAN;
            panX = ox;
            panY = oy;
            return;
        }
        if (e.getButton() != MouseEvent.BUTTON1) {
            return;
        }
        final boolean shift = (e.getModifiersEx() & InputEvent.SHIFT_DOWN_MASK) != 0;
        switch (tool) {
            case SELECT -> {
                if (onBendHandle(e.getX(), e.getY())) {
                    drag = Drag.BEND;
                    bendLine = selected.iterator().next();
                    limit = limitNow();
                    final Line bent = diagram.line(bendLine);
                    if (bent != null) {
                        okBend = bent.bend;
                        okLoopAngle = bent.loopAngle;
                    }
                    return;
                }
                final String id = hit(e.getX(), e.getY());
                if (id == null) {
                    if (!shift) {
                        selected.clear();
                        listener.selectionChanged();
                    }
                    drag = Drag.BAND;
                    repaint();
                    return;
                }
                if (shift) {
                    if (!selected.remove(id)) {
                        selected.add(id);
                    }
                } else if (!selected.contains(id)) {
                    selected.clear();
                    selected.add(id);
                }
                listener.selectionChanged();
                drag = Drag.MOVE;
                lead = diagram.vertex(id) != null ? id : null;
                startXY.clear();
                for (String s : selected) {
                    final Vertex v = diagram.vertex(s);
                    if (v != null) {
                        startXY.put(v.id, new double[]{v.x, v.y});
                    }
                    final Line l = diagram.line(s);
                    if (l != null) {
                        for (String end : new String[]{l.from, l.to}) {
                            final Vertex w = diagram.vertex(end);
                            if (w != null) {
                                startXY.put(w.id, new double[]{w.x, w.y});
                            }
                        }
                    }
                }
                limit = limitNow();
                okDx = 0;
                okDy = 0;
                repaint();
            }
            case VERTEX -> {
                final String v = vertexAt(e.getX(), e.getY());
                if (v != null) {
                    select(v, shift);
                    return;
                }
                final String l = lineAt(e.getX(), e.getY());
                listener.editing();
                final Vertex nv;
                if (l != null) {
                    nv = split(diagram.line(l), wx(e.getX()), wy(e.getY()));
                    listener.hint("Line " + l + " split by the vertex " + nv.id);
                } else {
                    final double[] p = onPaper(wx(e.getX()), wy(e.getY()));
                    nv = diagram.addVertex(p[0], p[1], "none");
                    listener.hint("Vertex " + nv.id + " added");
                }
                selected.clear();
                selected.add(nv.id);
                rebuild();
                listener.selectionChanged();
                listener.edited();
            }
            case LINE -> {
                drag = Drag.LINE;
                lineFrom = vertexAt(e.getX(), e.getY());
                lineStartOn = lineFrom == null ? lineAt(e.getX(), e.getY()) : null;
                if (lineFrom != null) {
                    final Vertex v = diagram.vertex(lineFrom);
                    lineStart = new double[]{v.x, v.y};
                } else if (lineStartOn != null) {
                    lineStart = new double[]{wx(e.getX()), wy(e.getY())};
                } else {
                    lineStart = onPaper(wx(e.getX()), wy(e.getY()));
                }
                farthest = 0;
                farPoint = null;
                repaint();
            }
            case MARK -> {
                final String v = vertexAt(e.getX(), e.getY());
                if (v == null) {
                    listener.hint("Click a vertex to mark it (" + mark + ")");
                    return;
                }
                listener.editing();
                final Vertex x = diagram.vertex(v);
                x.marker = mark.equals(x.marker) ? "none" : mark;
                selected.clear();
                selected.add(v);
                rebuild();
                listener.selectionChanged();
                listener.edited();
            }
        }
    }

    private void dragged(MouseEvent e) {
        mouse = e.getPoint();
        if (press == null) {
            return;
        }
        dragTo(e.getX(), e.getY());
    }

    /** The drag under way taken to the mouse at (x, y). */
    private void dragTo(int x, int y) {
        switch (drag) {
            case PAN -> {
                ox = panX + x - press.x;
                oy = panY + y - press.y;
                repaint();
            }
            case MOVE -> {
                if (!changed && press.distance(x, y) < 3) {
                    return;
                }
                if (!changed) {
                    listener.editing();
                    changed = true;
                }
                // the vertex under the mouse lands on the grid; the others keep their places relative to it
                final double dx = snapMove(wx(x) - pressWx, 0);
                final double dy = snapMove(wy(y) - pressWy, 1);
                // kept in sight: the whole move, or as far as the paper lets it towards the mouse, then along the edge met
                final boolean whole = place(dx, dy);
                if (!whole) {
                    reach(okDx, okDy, dx, dy);
                    reach(okDx, okDy, dx, okDy);
                    reach(okDx, okDy, okDx, dy);
                    place(okDx, okDy);
                }
                repaint();
                listener.hint(whole ? String.format(java.util.Locale.ROOT, "Moved by (%.2f, %.2f)", dx, dy)
                    : String.format(java.util.Locale.ROOT, "Moved by (%.2f, %.2f): at the edge of the view (the wheel zooms out"
                        + " to take it farther)", okDx, okDy));
            }
            case BEND -> {
                final Line l = diagram.line(bendLine);
                if (l == null) {
                    return;
                }
                if (!changed) {
                    listener.editing();
                    changed = true;
                }
                final Vertex a = diagram.vertex(l.from);
                final Vertex b = diagram.vertex(l.to);
                final double mx = wx(x);
                final double my = wy(y);
                if (l.loop()) {
                    l.bend = Math.max(0.1, Math.round(Math.hypot(mx - a.x, my - a.y) / 2 * 20) / 20.0);
                    l.loopAngle = Math.round(Math.toDegrees(Math.atan2(my - a.y, mx - a.x)) / 5) * 5.0;
                } else {
                    // the sagitta: how far the mouse is from the chord, to its left (from -> to) when positive
                    final double cx = b.x - a.x;
                    final double cy = b.y - a.y;
                    final double len = Math.hypot(cx, cy);
                    if (len < 1e-9) {
                        return;
                    }
                    final double side = ((mx - a.x) * -cy + (my - a.y) * cx) / len;
                    double bend = side / len;
                    bend = Math.round(bend * 20) / 20.0;          // steps of 0.05
                    l.bend = Math.max(-1.5, Math.min(1.5, bend));
                }
                // kept in sight, as a move is: past the edge, the line bends as far as the paper lets it (its new turn kept
                // if it can be)
                if (!fits()) {
                    final double want = l.bend;
                    l.bend = okBend;
                    if (!fits()) {
                        l.loopAngle = okLoopAngle;
                    }
                    double best = okBend;
                    double lo = 0;
                    double hi = 1;
                    for (int i = 0; i < 9; i++) {
                        final double t = (lo + hi) / 2;
                        l.bend = Math.round((okBend + t * (want - okBend)) * 20) / 20.0;
                        if (fits()) {
                            lo = t;
                            best = l.bend;
                        } else {
                            hi = t;
                        }
                    }
                    l.bend = best;
                    fits();
                }
                okBend = l.bend;
                okLoopAngle = l.loopAngle;
                repaint();
                listener.hint(l.loop() ? String.format(java.util.Locale.ROOT, "Loop: radius %.2f at %.0f°", l.bend, l.loopAngle)
                    : String.format(java.util.Locale.ROOT, "Bend %.2f (a half circle is 0.5)", l.bend));
            }
            case LINE -> {
                final double d = Math.hypot(wx(x) - lineStart[0], wy(y) - lineStart[1]);
                if (d > farthest) {
                    farthest = d;
                    farPoint = new double[]{wx(x), wy(y)};
                }
                setHover(hit(x, y));
                repaint();
            }
            case BAND -> repaint();
            default -> {
            }
        }
    }

    private void released(MouseEvent e) {
        final Drag was = drag;
        drag = Drag.NONE;
        limit = null;
        if (press == null) {
            return;
        }
        final Point p0 = press;
        press = null;
        switch (was) {
            case PAN -> {
                if (p0.distance(e.getPoint()) < 3 && e.getButton() == MouseEvent.BUTTON3) {
                    final String id = hit(e.getX(), e.getY());
                    if (id != null && !selected.contains(id)) {
                        select(id, false);
                    }
                    listener.popup(id, e.getX(), e.getY());
                }
            }
            case MOVE, BEND -> {
                if (changed) {
                    listener.edited();
                }
            }
            case BAND -> {
                final Rectangle r = band(p0, e.getPoint());
                if (r.width > 3 || r.height > 3) {
                    for (Vertex v : diagram.vertices) {
                        if (r.contains(sx(v.x), sy(v.y))) {
                            selected.add(v.id);
                        }
                    }
                    for (Line l : diagram.lines) {
                        if (selected.contains(l.from) && selected.contains(l.to)) {
                            selected.add(l.id);
                        }
                    }
                    listener.selectionChanged();
                }
                repaint();
            }
            case LINE -> finishLine(e);
            default -> {
            }
        }
    }

    private void finishLine(MouseEvent e) {
        final double ex = wx(e.getX());
        final double ey = wy(e.getY());
        String to = vertexAt(e.getX(), e.getY());
        final boolean moved = Math.hypot(ex - lineStart[0], ey - lineStart[1]) * scale > 6;
        // out and back to the vertex it left: a loop
        final boolean loop = lineFrom != null && lineFrom.equals(to) && farthest > 0.25;
        if (!moved && !loop) {
            repaint();
            return;
        }
        if (lineFrom != null && lineFrom.equals(to) && !loop) {
            repaint();
            return;
        }
        listener.editing();
        String from = lineFrom;
        if (from == null) {
            if (lineStartOn != null && diagram.line(lineStartOn) != null) {
                from = split(diagram.line(lineStartOn), lineStart[0], lineStart[1]).id;
            } else {
                from = diagram.addVertex(lineStart[0], lineStart[1], "none").id;
            }
        }
        if (to == null) {
            to = vertexAt(e.getX(), e.getY());
            if (from.equals(to)) {
                to = null;
            }
        }
        final String toOn = to == null ? lineAt(e.getX(), e.getY()) : null;
        if (to == null) {
            if (toOn != null && diagram.line(toOn) != null) {
                to = split(diagram.line(toOn), ex, ey).id;
            } else {
                final double[] p = onPaper(ex, ey);
                to = diagram.addVertex(p[0], p[1], "none").id;
            }
        }
        final Line l = particle == null || particle.isBlank() ? diagram.addLine(from, to, lineStyle, "", "")
            : diagram.addParticle(from, to, particle);
        if (particle == null || particle.isBlank()) {
            l.arrow = lineStyle.defaultArrow();
        }
        if (loop) {
            final Vertex a = diagram.vertex(from);
            l.bend = Math.max(0.15, Math.round(farthest / 2 * 20) / 20.0);
            l.loopAngle = Math.round(Math.toDegrees(Math.atan2(farPoint[1] - a.y, farPoint[0] - a.x)) / 5) * 5.0;
        }
        selected.clear();
        selected.add(l.id);
        rebuild();
        listener.selectionChanged();
        listener.edited();
        listener.hint("Line " + l.id + " drawn (" + (l.particle.isEmpty() ? l.style.title : l.particle) + ")"
            + (loop ? ", a loop" : ""));
    }

    /**
     * A line cut in two at the point of it nearest (x, y): a vertex put there, the line's first half kept, its second a
     * copy of it (the same style, particle and arrow), the label on the longer half.
     */
    Vertex split(Line l, double x, double y) {
        final Vertex a = diagram.vertex(l.from);
        final Vertex b = diagram.vertex(l.to);
        double px = x;
        double py = y;
        if (a != null && b != null && !l.loop()) {
            // the point of the chord nearest the mouse (a bent line keeps its chord's place for the new vertex)
            final double cx = b.x - a.x;
            final double cy = b.y - a.y;
            final double len2 = cx * cx + cy * cy;
            final double t = len2 < 1e-12 ? 0.5 : Math.max(0.1, Math.min(0.9, ((x - a.x) * cx + (y - a.y) * cy) / len2));
            px = a.x + cx * t;
            py = a.y + cy * t;
            if (Math.abs(l.bend) > 1e-9) {
                // on the arc itself: the chord's point pushed out by the arc's height there
                final double len = Math.sqrt(len2);
                final double h = l.bend * len * 4 * t * (1 - t);
                px += -cy / len * h;
                py += cx / len * h;
            }
        }
        final Vertex v = diagram.addVertex(snap ? Math.round(px * 20) / 20.0 : px, snap ? Math.round(py * 20) / 20.0 : py, "none");
        final Line second = l.copy();
        second.id = diagram.newId("l");
        second.from = v.id;
        second.to = l.to;
        l.to = v.id;
        l.bend = 0;
        second.bend = 0;
        second.momentum = "";
        if (a != null && b != null) {
            final double first = Math.hypot(v.x - a.x, v.y - a.y);
            final double rest = Math.hypot(b.x - v.x, b.y - v.y);
            if (rest > first) {
                l.label = "";
            } else {
                second.label = "";
            }
        }
        diagram.lines.add(diagram.lines.indexOf(l) + 1, second);
        return v;
    }

    private void moved(MouseEvent e) {
        mouse = e.getPoint();
        if (tool == Tool.SELECT && onBendHandle(e.getX(), e.getY())) {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setHover(selected.iterator().next());
            return;
        }
        final String id = hit(e.getX(), e.getY());
        setHover(id);
        setCursor(Cursor.getPredefinedCursor(tool == Tool.SELECT ? (id != null ? Cursor.MOVE_CURSOR : Cursor.DEFAULT_CURSOR)
            : Cursor.CROSSHAIR_CURSOR));
        if (tool != Tool.SELECT || grid) {
            repaint();
        }
    }

    private void setHover(String id) {
        if (id == null ? hover != null : !id.equals(hover)) {
            hover = id;
            repaint();
        }
    }

    private static Rectangle band(Point a, Point b) {
        return new Rectangle(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.abs(a.x - b.x), Math.abs(a.y - b.y));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The keys
    // ------------------------------------------------------------------------------------------------------------------

    private void key(KeyEvent e) {
        final boolean ctrl = (e.getModifiersEx() & InputEvent.CTRL_DOWN_MASK) != 0;
        final boolean shift = (e.getModifiersEx() & InputEvent.SHIFT_DOWN_MASK) != 0;
        switch (e.getKeyCode()) {
            case KeyEvent.VK_DELETE, KeyEvent.VK_BACK_SPACE -> deleteSelected();
            case KeyEvent.VK_ESCAPE -> {
                drag = Drag.NONE;
                press = null;
                tool = Tool.SELECT;
                selected.clear();
                listener.selectionChanged();
                listener.toolChanged();
                repaint();
            }
            case KeyEvent.VK_A -> {
                if (ctrl) {
                    selectAll();
                }
            }
            case KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN -> {
                if (e.isAltDown() || selectedVertices().isEmpty() && selectedLines().isEmpty()) {
                    return;                     // Alt and an arrow go from an event to the next (the studio's)
                }
                final double step = shift ? 0.05 : 0.25;
                final double dx = e.getKeyCode() == KeyEvent.VK_LEFT ? -step : e.getKeyCode() == KeyEvent.VK_RIGHT ? step : 0;
                final double dy = e.getKeyCode() == KeyEvent.VK_DOWN ? -step : e.getKeyCode() == KeyEvent.VK_UP ? step : 0;
                e.consume();
                // kept in sight, as a drag is: a step that would take the drawing past the paper's edge is not made
                final List<Vertex> vs = movable();
                final double[] room = limitNow();
                final double[][] was = new double[vs.size()][];
                for (int i = 0; i < vs.size(); i++) {
                    final Vertex v = vs.get(i);
                    was[i] = new double[]{v.x, v.y};
                    v.x = Math.round((v.x + dx) * 100) / 100.0;
                    v.y = Math.round((v.y + dy) * 100) / 100.0;
                }
                final boolean fits = within(FeynGeometry.of(diagram, options).bounds(), room);
                for (int i = 0; i < vs.size(); i++) {
                    vs.get(i).x = was[i][0];
                    vs.get(i).y = was[i][1];
                }
                if (!fits) {
                    listener.hint("At the edge of the view: the wheel zooms out to take it farther");
                    return;
                }
                listener.editing();
                for (Vertex v : vs) {
                    v.x = Math.round((v.x + dx) * 100) / 100.0;
                    v.y = Math.round((v.y + dy) * 100) / 100.0;
                }
                rebuild();
                listener.edited();
            }
            case KeyEvent.VK_F -> {
                if (!ctrl && !e.isAltDown()) {          // Alt+F opens the studio's File menu
                    fit();
                }
            }
            case KeyEvent.VK_S, KeyEvent.VK_V, KeyEvent.VK_L, KeyEvent.VK_M -> {
                if (ctrl || e.isAltDown()) {
                    return;
                }
                tool = switch (e.getKeyCode()) {
                    case KeyEvent.VK_V -> Tool.VERTEX;
                    case KeyEvent.VK_L -> Tool.LINE;
                    case KeyEvent.VK_M -> Tool.MARK;
                    default -> Tool.SELECT;
                };
                listener.toolChanged();
                repaint();
            }
            default -> {
            }
        }
    }

    /** The vertices a move takes: those picked, and the ends of the lines picked. */
    List<Vertex> movable() {
        final Set<Vertex> out = new LinkedHashSet<>(selectedVertices());
        for (Line l : selectedLines()) {
            final Vertex a = diagram.vertex(l.from);
            final Vertex b = diagram.vertex(l.to);
            if (a != null) {
                out.add(a);
            }
            if (b != null) {
                out.add(b);
            }
        }
        return new ArrayList<>(out);
    }

    void deleteSelected() {
        if (selected.isEmpty()) {
            return;
        }
        listener.editing();
        final Set<String> ends = new LinkedHashSet<>();
        for (Line l : selectedLines()) {
            diagram.lines.remove(l);
            ends.add(l.from);
            ends.add(l.to);
        }
        for (Vertex v : selectedVertices()) {
            for (Line l : diagram.lines) {
                if (l.from.equals(v.id) || l.to.equals(v.id)) {
                    ends.add(l.from);
                    ends.add(l.to);
                }
            }
            diagram.removeVertex(v);
        }
        // the free ends a deletion left holding nothing (bare, unlabelled) go with it
        diagram.vertices.removeIf(v -> ends.contains(v.id) && diagram.degree(v.id) == 0 && "none".equals(v.marker)
            && v.label.isBlank());
        selected.clear();
        rebuild();
        listener.selectionChanged();
        listener.edited();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Painting
    // ------------------------------------------------------------------------------------------------------------------

    @Override
    protected void paintComponent(Graphics g0) {
        if (fitPending && getWidth() > 0) {
            fit();
        }
        final Graphics2D g = (Graphics2D) g0.create();
        CreoLook.smooth(g);
        CreoLook.background(g, getWidth(), getHeight());
        final double[] b = geo.bounds();
        final boolean empty = diagram.vertices.isEmpty();
        // the paper: the whole drawing area, its size set by the window alone (never by what is dragged on it), the frame of
        // what is printed marked on it
        Color ink = CreoLook.text();
        Color paperColor = CreoLook.panel();
        if (paper) {
            final Rectangle2D s = sheet(b, empty);
            for (int k = 6; k >= 1; k--) {
                g.setColor(new Color(0, 0, 0, 10));
                g.fill(new RoundRectangle2D.Double(s.getX() - k + 3, s.getY() - k + 4, s.getWidth() + 2 * k, s.getHeight() + 2 * k,
                    10 + k, 10 + k));
            }
            g.setColor(Color.WHITE);
            g.fill(s);
            g.setColor(new Color(0xC8CED6));
            g.setStroke(new BasicStroke(1f));
            g.draw(s);
            if (!empty) {
                paintPrinted(g, b, s);
            }
            ink = Color.BLACK;
            paperColor = Color.WHITE;
        }
        if (grid) {
            paintGrid(g);
        }
        if (empty) {
            paintEmpty(g);
        }
        final Set<String> hov = hover == null ? Set.of() : Set.of(hover);
        final FeynPainter.View view = new FeynPainter.View(scale, ox, oy, ink, paperColor, Set.copyOf(selected),
            CreoLook.selected(), hov);
        FeynPainter.paint(g, geo, view);
        paintFlash(g);
        paintHandles(g);
        if (badges) {
            paintBadges(g);
        }
        paintDrag(g);
        paintLegend(g);
        g.dispose();
    }

    /**
     * The paper on screen: the window but a narrow frame, or as far as the drawing reaches past that (zoomed in, the window
     * made smaller), so that nothing is drawn off it. A drag never makes it grow: it stops short of its edge.
     */
    private Rectangle2D sheet(double[] b, boolean empty) {
        double x0 = FRAME;
        double y0 = ROW;
        double x1 = getWidth() - FRAME;
        double y1 = getHeight() - ROW;
        if (!empty) {
            x0 = Math.min(x0, sx(b[0]) - 8);
            x1 = Math.max(x1, sx(b[2]) + 8);
            y0 = Math.min(y0, sy(b[3]) - 8);
            y1 = Math.max(y1, sy(b[1]) + 8);
        }
        x0 = Math.max(0, x0);
        y0 = Math.max(0, y0);
        x1 = Math.min(getWidth(), x1);
        y1 = Math.min(getHeight(), y1);
        return new Rectangle2D.Double(x0, y0, Math.max(0, x1 - x0), Math.max(0, y1 - y0));
    }

    /**
     * What is printed (the diagram and its margin, as File › Export writes it): its four corners marked on the paper, and
     * never off it (a drawing dragged to the paper's edge has its margin there). None when the drawing itself runs past the
     * window (zoomed in): no corner of it is to be seen.
     */
    private void paintPrinted(Graphics2D g, double[] b, Rectangle2D s) {
        final double in = 3;
        final double left = s.getMinX() + in;
        final double top = s.getMinY() + in;
        final double right = s.getMaxX() - in;
        final double bottom = s.getMaxY() - in;
        if (sx(b[0]) < left || sx(b[2]) > right || sy(b[3]) < top || sy(b[1]) > bottom) {
            return;
        }
        final double m = 0.25;
        final double x0 = Math.max(left, sx(b[0] - m));
        final double y0 = Math.max(top, sy(b[3] + m));
        final double x1 = Math.min(right, sx(b[2] + m));
        final double y1 = Math.min(bottom, sy(b[1] - m));
        final double k = Math.max(4, Math.min(14, Math.min(x1 - x0, y1 - y0) / 5));
        g.setColor(new Color(0xB4BCC6));
        g.setStroke(new BasicStroke(1.2f));
        for (double[] c : new double[][]{{x0, y0, 1, 1}, {x1, y0, -1, 1}, {x0, y1, 1, -1}, {x1, y1, -1, -1}}) {
            g.draw(new Line2D.Double(c[0], c[1], c[0] + c[2] * k, c[1]));
            g.draw(new Line2D.Double(c[0], c[1], c[0], c[1] + c[3] * k));
        }
    }

    /** A chip of the window's colors: what is written on it reads as well on the paper as on the gradient. */
    private static void chip(Graphics2D g, double x, double y, double w, double h) {
        final RoundRectangle2D r = new RoundRectangle2D.Double(x, y, w, h, 10, 10);
        g.setColor(CreoLook.chip());
        g.fill(r);
        g.setColor(CreoLook.line());
        g.setStroke(new BasicStroke(1f));
        g.draw(r);
    }

    /** The text cut to a width, an ellipsis at its end. */
    private static String elide(Graphics2D g, String s, double width) {
        if (CreoLook.width(g, s) <= width) {
            return s;
        }
        String t = s;
        while (t.length() > 1 && CreoLook.width(g, t + "…") > width) {
            t = t.substring(0, t.length() - 1);
        }
        return t + "…";
    }

    private void paintGrid(Graphics2D g) {
        final double step = scale * 0.25 >= 9 ? 0.25 : scale >= 9 ? 1 : 5;
        final double x0 = Math.floor(wx(0) / step) * step;
        final double x1 = wx(getWidth());
        final double y0 = Math.floor(wy(getHeight()) / step) * step;
        final double y1 = wy(0);
        final Color minor = CreoLook.grid();
        final Color major = paper ? new Color(40, 60, 90, 55) : CreoLook.tint(CreoLook.dim(), 0.45f);
        for (double x = x0; x <= x1; x += step) {
            final boolean big = Math.abs(x - Math.rint(x)) < 1e-6;
            for (double y = y0; y <= y1; y += step) {
                final boolean bigY = Math.abs(y - Math.rint(y)) < 1e-6;
                final boolean whole = big && bigY;
                g.setColor(whole ? major : minor);
                final double r = whole ? 1.6 : 1.0;
                g.fill(new Ellipse2D.Double(sx(x) - r, sy(y) - r, 2 * r, 2 * r));
            }
        }
        // the origin
        g.setColor(CreoLook.tint(CreoLook.accent(), 0.35f));
        g.setStroke(new BasicStroke(1f));
        g.draw(new Line2D.Double(sx(0) - 6, sy(0), sx(0) + 6, sy(0)));
        g.draw(new Line2D.Double(sx(0), sy(0) - 6, sx(0), sy(0) + 6));
    }

    private void paintEmpty(Graphics2D g) {
        final String[] lines = {
            "An empty diagram",
            "Type a process at the top right (e+ e- > mu+ mu-, g g > t t~, u u~ > z > e+ e-) and press Enter,",
            "or take a template (File › Templates), or draw: Draw › a line (or a particle), then drag from a point to another."};
        // dark on the paper, the window's own colors on the gradient
        g.setFont(CreoLook.ui(15f, true));
        g.setColor(paper ? new Color(0x1E2329) : CreoLook.text());
        int y = getHeight() / 2 - 30;
        CreoLook.drawString(g, lines[0], (float) (getWidth() / 2.0 - CreoLook.width(g, lines[0]) / 2), y);
        g.setFont(CreoLook.ui(12f, false));
        g.setColor(paper ? new Color(0x66707C) : CreoLook.dim());
        for (int i = 1; i < lines.length; i++) {
            y += 24;
            CreoLook.drawString(g, lines[i], (float) (getWidth() / 2.0 - CreoLook.width(g, lines[i]) / 2), y);
        }
    }

    // ---- what a program changed, lit a moment
    private static final int FLASH_MS = 1700;
    private final transient Set<String> flashed = new LinkedHashSet<>();
    private long flashStart;
    private final javax.swing.Timer flashTimer = new javax.swing.Timer(40, e -> {
        if (System.currentTimeMillis() - flashStart > FLASH_MS) {
            flashed.clear();
            ((javax.swing.Timer) e.getSource()).stop();
        }
        repaint();
    });

    /** Vertices and lines lit a moment, a ring opening out on a vertex and a glow along a line (what the code changed). */
    void flash(java.util.Collection<String> ids) {
        flashed.clear();
        flashed.addAll(ids);
        if (flashed.isEmpty()) {
            return;
        }
        flashStart = System.currentTimeMillis();
        flashTimer.restart();
        repaint();
    }

    private void paintFlash(Graphics2D g) {
        if (flashed.isEmpty()) {
            return;
        }
        final double t = Math.min(1, (System.currentTimeMillis() - flashStart) / (double) FLASH_MS);
        final double a = 1 - t * t;
        final Color c = CreoLook.preselected();
        for (String id : flashed) {
            final double[] xy = geo.paths.get(id);
            if (xy != null && xy.length >= 4) {
                final java.awt.geom.Path2D p = new java.awt.geom.Path2D.Double();
                p.moveTo(sx(xy[0]), sy(xy[1]));
                for (int i = 2; i + 1 < xy.length; i += 2) {
                    p.lineTo(sx(xy[i]), sy(xy[i + 1]));
                }
                g.setStroke(new BasicStroke(12f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) (90 * a)));
                g.draw(p);
                g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) (120 * a)));
                g.draw(p);
            }
            final Vertex v = diagram.vertex(id);
            if (v != null) {
                final double r = 8 + 10 * t;
                g.setStroke(new BasicStroke(2.4f));
                g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) (230 * a)));
                g.draw(new Ellipse2D.Double(sx(v.x) - r, sy(v.y) - r, 2 * r, 2 * r));
            }
        }
    }

    private void paintHandles(Graphics2D g) {
        // the vertices, as handles to take them by: free ends hollow, the others full
        for (Vertex v : diagram.vertices) {
            final boolean sel = selected.contains(v.id);
            final boolean hov = v.id.equals(hover);
            if (!sel && !hov && tool == Tool.SELECT && !"none".equals(v.marker)) {
                continue;
            }
            final double x = sx(v.x);
            final double y = sy(v.y);
            final double r = sel || hov ? 4.5 : 3;
            final Color c = sel ? CreoLook.selected() : hov ? CreoLook.preselected() : CreoLook.tint(CreoLook.accent(), 0.55f);
            g.setColor(c);
            if (diagram.degree(v.id) <= 1) {
                g.setStroke(new BasicStroke(1.6f));
                g.draw(new Ellipse2D.Double(x - r, y - r, 2 * r, 2 * r));
            } else {
                g.fill(new Ellipse2D.Double(x - r, y - r, 2 * r, 2 * r));
            }
        }
        // the handle bending the line picked
        if (selected.size() == 1 && tool == Tool.SELECT) {
            final Line l = diagram.line(selected.iterator().next());
            if (l != null && diagram.vertex(l.from) != null && diagram.vertex(l.to) != null) {
                final double[] m = middle(l);
                final double x = sx(m[0]);
                final double y = sy(m[1]);
                g.setColor(Color.WHITE);
                g.fill(new Rectangle2D.Double(x - 4.5, y - 4.5, 9, 9));
                g.setColor(CreoLook.selected().darker());
                g.setStroke(new BasicStroke(1.4f));
                g.draw(new Rectangle2D.Double(x - 4.5, y - 4.5, 9, 9));
            }
        }
    }

    /** Where a badge of the check goes: on its vertex, or at the middle of its line. */
    private double[] badgePlace(String id) {
        final Vertex v = diagram.vertex(id);
        if (v != null) {
            return new double[]{sx(v.x) + 9, sy(v.y) - 9};
        }
        final Line l = diagram.line(id);
        if (l != null && diagram.vertex(l.from) != null && diagram.vertex(l.to) != null) {
            final double[] m = middle(l);
            return new double[]{sx(m[0]) + 8, sy(m[1]) - 12};
        }
        return null;
    }

    private void paintBadges(Graphics2D g) {
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
        for (Map.Entry<String, FeynCheck.Item> e : problems.entrySet()) {
            final double[] p = badgePlace(e.getKey());
            if (p == null) {
                continue;
            }
            final String level = e.getValue().level();
            final Color c = "error".equals(level) ? CreoLook.error() : "warn".equals(level) ? new Color(0xE0A100) : CreoLook.accent();
            g.setColor(new Color(0, 0, 0, 40));
            g.fill(new Ellipse2D.Double(p[0] - 7, p[1] - 6, 15, 15));
            g.setColor(c);
            g.fill(new Ellipse2D.Double(p[0] - 7.5, p[1] - 7.5, 15, 15));
            g.setColor(Color.WHITE);
            final String s = "info".equals(level) ? "i" : "!";
            final int w = g.getFontMetrics().stringWidth(s);
            g.drawString(s, (float) (p[0] - w / 2.0), (float) (p[1] + 4.5));
        }
    }

    private void paintDrag(Graphics2D g) {
        if (press == null || mouse == null) {
            return;
        }
        if (drag == Drag.BAND) {
            final Rectangle r = band(press, mouse);
            g.setColor(CreoLook.tint(CreoLook.preselected(), 0.12f));
            g.fill(r);
            g.setColor(CreoLook.preselected());
            g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, new float[]{4, 3}, 0));
            g.draw(r);
        } else if (drag == Drag.LINE && lineStart != null) {
            final String over = vertexAt(mouse.x, mouse.y);
            double ex = wx(mouse.x);
            double ey = wy(mouse.y);
            if (over != null) {
                ex = diagram.vertex(over).x;
                ey = diagram.vertex(over).y;
            } else if (lineAt(mouse.x, mouse.y) == null) {
                // where the new vertex will be: on the grid, and on the paper
                final double[] p = onPaper(ex, ey);
                ex = p[0];
                ey = p[1];
            }
            final Style s = particle == null || particle.isBlank() ? lineStyle
                : com.sphere.core.snn.feynman.FeynSM.particle(particle) == null ? Style.PLAIN
                : com.sphere.core.snn.feynman.FeynSM.particle(particle).style();
            final Graphics2D k = (Graphics2D) g.create();
            k.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.8f));
            // the line drawn in its style at the scale of the icons: a preview, not the printed line
            final double x0 = sx(lineStart[0]);
            final double y0 = sy(lineStart[1]);
            final double x1 = sx(ex);
            final double y1 = sy(ey);
            final double len = Math.hypot(x1 - x0, y1 - y0);
            if (len > 2) {
                final double f = Math.max(1, scale / 40);
                k.translate(x0, y0);
                k.rotate(Math.atan2(y1 - y0, x1 - x0));
                k.scale(f, f);
                FeynIcons.line(k, s, 0, 0, len / f, 0, true, paper ? FeynIcons.onPaper(s) : FeynIcons.color(s));
            }
            k.dispose();
            g.setColor(CreoLook.preselected());
            g.fill(new Ellipse2D.Double(x0 - 4, y0 - 4, 8, 8));
            g.fill(new Ellipse2D.Double(x1 - 4, y1 - 4, 8, 8));
            if (lineFrom != null && lineFrom.equals(over) && farthest > 0.25) {
                g.setFont(CreoLook.ui(11f, false));
                g.drawString("a loop", (float) x1 + 8, (float) y1 - 8);
            }
        }
    }

    /** At the lower left: the tool in hand, and what it does. */
    private void paintLegend(Graphics2D g) {
        final String what = switch (tool) {
            case SELECT -> "Select · drag to move, the square of a line to bend it, the empty to frame";
            case VERTEX -> "Vertex · click in the empty, or on a line to split it";
            case LINE -> "Line · " + (particle == null || particle.isBlank() ? lineStyle.title : particle)
                + " · drag from a point to another (out and back: a loop)";
            case MARK -> "Mark · " + mark + " · click a vertex";
        };
        final int h = 24;
        final int y = getHeight() - h - 8;
        // the mouse's place at the lower right, the tool at the lower left (cut short, a narrow window, to leave the place
        // its room), the diagram's name at the upper left: all on chips, never white on white
        double aw = 0;
        if (mouse != null) {
            final String at = String.format(java.util.Locale.ROOT, "x %.2f   y %.2f", wx(mouse.x), wy(mouse.y));
            g.setFont(CreoLook.ui(11f, false));
            aw = CreoLook.width(g, at) + 18;
            chip(g, getWidth() - aw - 8, y, aw, h);
            g.setColor(CreoLook.dim());
            CreoLook.drawString(g, at, (float) (getWidth() - aw + 1), y + 16);
        }
        g.setFont(CreoLook.ui(11.5f, false));
        final double room = getWidth() - 36 - (aw > 0 ? aw + 8 : 0);
        if (room > 40) {
            final String shown = elide(g, what, room);
            chip(g, 8, y, CreoLook.width(g, shown) + 20, h);
            g.setColor(CreoLook.text());
            CreoLook.drawString(g, shown, 18, y + 16);
        }
        if (!diagram.title.isBlank() || !diagram.process.isBlank()) {
            g.setFont(CreoLook.ui(12f, true));
            final String t = elide(g, diagram.title.isBlank() ? diagram.process : diagram.title, getWidth() - 48);
            chip(g, 8, 8, CreoLook.width(g, t) + 20, h);
            g.setColor(CreoLook.text());
            CreoLook.drawString(g, t, 18, 8 + 17);
        }
    }

    @Override
    public String getToolTipText(MouseEvent e) {
        if (badges) {
            for (Map.Entry<String, FeynCheck.Item> en : problems.entrySet()) {
                final double[] p = badgePlace(en.getKey());
                if (p != null && Math.hypot(p[0] - e.getX(), p[1] - e.getY()) <= 8) {
                    return en.getValue().text();
                }
            }
        }
        final String id = hit(e.getX(), e.getY());
        return id == null ? null : listener.describe(id);
    }
}
