package com.sphere.core.snn.graph;

import com.sphere.core.snn.graph.GraphCatalog.Kind;
import com.sphere.core.snn.graph.GraphCatalog.PortInfo;
import com.sphere.core.snn.graph.GraphModel.Cell;
import com.sphere.core.snn.graph.GraphModel.Wire;

import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.ToolTipManager;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Composite;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Shape;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The graphics area: cells drawn in the shape of what they do, arrows in the color of what they carry, on Creo's
 * gradient. A gray arrow is pulled from an output to an input (orange when the arrow function is "for each", from a
 * collection); an arrow of control (yellow if / else if / else from a decision, green then, red on error) is pulled
 * from the handle at a cell's top right. Each cell says, in the language chosen, how it is reached: natively, through
 * Cling, through Sphere's gateway, through a C++ library built from it -- or that it is not.
 */
final class GraphCanvas extends JComponent {
    private static final long serialVersionUID = 1L;

    interface Listener {
        void selectionChanged();

        void modelChanged();

        void say(String message, boolean problem);

        void openProperties();

        /** Asks the network what to put here: a cell, a route, a module, a command, a sentence (from an output, or not). */
        void quickAdd(Point screen, Point2D world, Cell from, String port, String initial);

        /** The diagrams of a Feynman cell opened in the Feynman studio, to be edited and given back. */
        default void editFeynman(Cell c) {
        }
    }

    /** The cells the doctor marks: "error" or "warning", by id. */
    transient Map<String, String> marks = Map.of();
    private Timer animation;

    transient GraphModel model = new GraphModel();
    transient GraphCatalog catalog = GraphCatalog.fallback();
    private final transient Listener listener;
    double zoom = 1;
    double panX = 60;
    double panY = 70;
    final LinkedHashSet<Cell> selection = new LinkedHashSet<>();
    transient Wire selectedWire;
    String function = "data";
    String language = "cpp";
    boolean grid = true;
    boolean labels = true;

    private transient Cell hover;
    private transient Wire hoverWire;
    private String hoverPort;
    private boolean hoverPortOut;
    private boolean hoverHandle;
    private int hoverTool = -1;
    private transient Point2D pressWorld;
    private transient Map<Cell, Point2D> moving;
    private boolean moved;
    private transient Point2D rubberStart;
    private transient Rectangle2D rubber;
    private Point panStart;
    private double panX0;
    private double panY0;
    private transient Cell linkFrom;
    private String linkPort;
    private String linkFunction;
    private transient Point2D linkTo;
    private float phase;
    private final Timer pulse;
    private final transient List<Tool> tools = new ArrayList<>();

    private record Tool(String icon, String tip, Runnable action, BooleanSupplier on) {
        Tool(String icon, String tip, Runnable action) {
            this(icon, tip, action, null);
        }
    }

    // ---- What comes next (GraphSense): ghosts of the cells and arrows the network proposes ----------------------------
    /** Ghosts shown: the network's proposals for the cell selected (or to start an empty graph). */
    boolean suggest = true;
    /** The impact of the cell selected: what feeds it (blue) and what depends on it (orange), the rest dimmed. */
    boolean impact = true;
    private transient List<GraphSense.Ghost> ghosts = List.of();
    private final transient List<Cell> ghostCells = new ArrayList<>();         // the cell each ghost would add (null: an arrow)
    private final transient List<Rectangle2D> ghostBoxes = new ArrayList<>();  // where each ghost is drawn and clicked
    private int ghostFocus;
    private int hoverGhost = -1;
    private transient Set<Cell> upstream = Set.of();
    private transient Set<Cell> downstream = Set.of();
    /** The cells a change read from the code (:scode) touched, lit until the time given. */
    private final transient Map<String, Long> flashUntil = new LinkedHashMap<>();
    private Timer flashTimer;
    private static final Color FROM_CODE = new Color(0x7A4BA6);
    private static final long FLASH = 2800;

    /** Lights the cells a change from the code touched, for a few seconds, fading. */
    void flash(java.util.Collection<String> ids) {
        final long until = System.currentTimeMillis() + FLASH;
        for (String id : ids) {
            flashUntil.put(id, until);
        }
        if (flashTimer == null) {
            flashTimer = new Timer(40, e -> {
                flashUntil.values().removeIf(t -> t < System.currentTimeMillis());
                if (flashUntil.isEmpty()) {
                    flashTimer.stop();
                }
                repaint();
            });
        }
        flashTimer.start();
        repaint();
    }

    GraphCanvas(Listener listener) {
        this.listener = listener;
        GraphSense.learned = this::sense;      // what the network learned in the background shows at once
        setOpaque(true);
        setFocusable(true);
        ToolTipManager.sharedInstance().registerComponent(this);
        tools.add(new Tool("fit", "Fit the graph in the view (Home)", this::fit));
        tools.add(new Tool("zoomin", "Zoom in (+)", () -> zoomAt(1.2, getWidth() / 2.0, getHeight() / 2.0)));
        tools.add(new Tool("zoomout", "Zoom out (-)", () -> zoomAt(1 / 1.2, getWidth() / 2.0, getHeight() / 2.0)));
        tools.add(new Tool("grid", "Grid", () -> {
            grid = !grid;
            repaint();
        }, () -> grid));
        tools.add(new Tool("labels", "Conditions written on the arrows", () -> {
            labels = !labels;
            repaint();
        }, () -> labels));
        tools.add(new Tool("ghost", "What comes next: the network proposes the cells and arrows to add (Tab adds the first, a click any)",
            () -> {
                suggest = !suggest;
                sense();
                listener.say(suggest ? "The network proposes what comes next: select a cell, Tab adds the first ghost"
                    : "No more proposals (the same button brings them back)", false);
            }, () -> suggest));
        tools.add(new Tool("impact", "Impact: what feeds the cell selected (blue) and what depends on it (orange)", () -> {
            impact = !impact;
            sense();
        }, () -> impact));
        pulse = new Timer(60, e -> {
            phase = (phase + 1.5f) % 1000;
            repaint();
        });
        final Mouse m = new Mouse();
        addMouseListener(m);
        addMouseMotionListener(m);
        addMouseWheelListener(m);
        key("DELETE", "delete", this::deleteSelection);
        key("BACK_SPACE", "delete2", this::deleteSelection);
        key("control D", "duplicate", this::duplicateSelection);
        key("control A", "all", () -> {
            selection.clear();
            selection.addAll(model.cells);
            selectedWire = null;
            listener.selectionChanged();
            repaint();
        });
        key("HOME", "fit", this::fit);
        setFocusTraversalKeysEnabled(false);          // Tab is the network's: it takes the ghost proposed
        key("TAB", "takeGhost", () -> takeGhost(ghostFocus));
        key("shift TAB", "nextGhost", () -> {
            if (!ghosts.isEmpty()) {
                ghostFocus = (ghostFocus + 1) % ghosts.size();
                repaint();
            }
        });
        key("control SPACE", "ask", () -> ask(""));
        addKeyListener(new java.awt.event.KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                final char ch = e.getKeyChar();
                final int mods = InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.META_DOWN_MASK;
                if (Character.isLetterOrDigit(ch) && (e.getModifiersEx() & mods) == 0) {
                    e.consume();
                    ask(String.valueOf(ch));
                }
            }
        });
        key("PLUS", "zoomin", () -> zoomAt(1.2, getWidth() / 2.0, getHeight() / 2.0));
        key("ADD", "zoomin2", () -> zoomAt(1.2, getWidth() / 2.0, getHeight() / 2.0));
        key("EQUALS", "zoomin3", () -> zoomAt(1.2, getWidth() / 2.0, getHeight() / 2.0));
        key("MINUS", "zoomout", () -> zoomAt(1 / 1.2, getWidth() / 2.0, getHeight() / 2.0));
        key("SUBTRACT", "zoomout2", () -> zoomAt(1 / 1.2, getWidth() / 2.0, getHeight() / 2.0));
        key("ESCAPE", "escape", () -> {
            linkFrom = null;
            rubber = null;
            selection.clear();
            selectedWire = null;
            listener.selectionChanged();
            repaint();
        });
    }

    private void key(String stroke, String name, Runnable r) {
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(stroke), name);
        getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        });
    }

    void running(boolean on) {
        if (on) {
            pulse.start();
        } else {
            pulse.stop();
        }
        repaint();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What a cell is: its kind, its ports, its shape, its size
    // ------------------------------------------------------------------------------------------------------------------

    Kind kindOf(Cell c) {
        return catalog.kind(c.kind);
    }

    String roleOf(Cell c) {
        final Kind k = kindOf(c);
        if (k != null && k.custom() && c.role != null && !c.role.isEmpty()) {
            return c.role;
        }
        return k == null ? (c.role == null || c.role.isEmpty() ? "process" : c.role) : k.role();
    }

    String familyOf(Cell c) {
        final Kind k = kindOf(c);
        if (k != null && k.custom() && !c.libraryNeurons.isEmpty()) {
            if (c.libraryLines.containsKey("imports")) {
                return "Python";
            }
            if (c.libraryLines.containsKey("using")) {
                return "Julia";
            }
            return "C++";
        }
        return k == null ? "Code" : k.family();
    }

    List<PortInfo> inputs(Cell c) {
        final Kind k = kindOf(c);
        if (k == null || k.custom()) {
            final List<PortInfo> out = new ArrayList<>();
            for (GraphModel.Port p : c.inputs) {
                out.add(new PortInfo(p.name(), p.type(), p.optional()));
            }
            return out;
        }
        return k.inputs();
    }

    List<PortInfo> outputs(Cell c) {
        final Kind k = kindOf(c);
        if (k == null || k.custom()) {
            final List<PortInfo> out = new ArrayList<>();
            for (GraphModel.Port p : c.outputs) {
                out.add(new PortInfo(p.name(), p.type(), p.optional()));
            }
            return out;
        }
        return k.outputs();
    }

    String shapeOf(Cell c) {
        return catalog.shapeOf(roleOf(c));
    }

    Rectangle2D bounds(Cell c) {
        final String shape = shapeOf(c);
        final int ports = Math.max(inputs(c).size(), outputs(c).size());
        double w;
        double h = Math.max(78, 26 + 17 * ports);
        if ("diamond".equals(shape)) {
            w = 160;
            h = Math.max(104, h + 10);
        } else if ("octagon".equals(shape)) {
            w = 140;
            h = 84;
        } else {
            final FontMetrics fm = getFontMetrics(CreoLook.ui(12.5f, true));
            w = Math.max(176, Math.min(280, fm.stringWidth(c.title == null ? "" : c.title) + 56));
        }
        if (FeynCell.is(c)) {
            // a cell of Feynman diagrams: its picture above its title
            w = FeynCell.width(w);
            h = FeynCell.height(h);
        }
        return new Rectangle2D.Double(c.x, c.y, w, h);
    }

    Point2D port(Cell c, String name, boolean out) {
        final List<PortInfo> list = out ? outputs(c) : inputs(c);
        int i = 0;
        for (int k = 0; k < list.size(); k++) {
            if (list.get(k).name().equals(name)) {
                i = k;
            }
        }
        final Rectangle2D b = bounds(c);
        return new Point2D.Double(out ? b.getMaxX() : b.getMinX(), b.getY() + b.getHeight() * (i + 1) / (list.size() + 1));
    }

    private Point2D handle(Cell c) {
        final Rectangle2D b = bounds(c);
        return "diamond".equals(shapeOf(c)) ? new Point2D.Double(b.getCenterX() + 26, b.getY() + 16)
            : new Point2D.Double(b.getMaxX() - 13, b.getY() + 1);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // View
    // ------------------------------------------------------------------------------------------------------------------

    Point2D toWorld(double sx, double sy) {
        return new Point2D.Double((sx - panX) / zoom, (sy - panY) / zoom);
    }

    void zoomAt(double factor, double sx, double sy) {
        final double z = Math.max(0.2, Math.min(3.0, zoom * factor));
        final Point2D w = toWorld(sx, sy);
        zoom = z;
        panX = sx - w.getX() * zoom;
        panY = sy - w.getY() * zoom;
        listener.selectionChanged();
        repaint();
    }

    void fit() {
        if (model.cells.isEmpty() || getWidth() == 0) {
            zoom = 1;
            panX = 60;
            panY = 70;
            repaint();
            return;
        }
        Rectangle2D all = null;
        for (Cell c : model.cells) {
            all = all == null ? bounds(c) : all.createUnion(bounds(c));
        }
        final double margin = 60;
        zoom = Math.max(0.25, Math.min(1.35, Math.min((getWidth() - 2 * margin) / all.getWidth(), (getHeight() - 2 * margin - 40) / all.getHeight())));
        panX = (getWidth() - all.getWidth() * zoom) / 2 - all.getX() * zoom;
        panY = (getHeight() - all.getHeight() * zoom) / 2 - all.getY() * zoom + 18;
        listener.selectionChanged();
        repaint();
    }

    void center(Cell c) {
        final Rectangle2D b = bounds(c);
        panX = getWidth() / 2.0 - b.getCenterX() * zoom;
        panY = getHeight() / 2.0 - b.getCenterY() * zoom;
        repaint();
    }

    void select(Cell c) {
        selection.clear();
        selectedWire = null;
        if (c != null) {
            selection.add(c);
        }
        listener.selectionChanged();
        repaint();
    }

    void select(Wire w) {
        selection.clear();
        selectedWire = w;
        listener.selectionChanged();
        repaint();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Editing
    // ------------------------------------------------------------------------------------------------------------------

    Cell make(String kind, double x, double y) {
        final Kind k = catalog.kind(kind);
        final Cell c = new Cell();
        c.id = model.newId(kind);
        c.kind = kind;
        c.title = k == null ? kind : k.title();
        c.x = Math.round(x / 10) * 10.0;
        c.y = Math.round(y / 10) * 10.0;
        if (k != null) {
            for (GraphCatalog.ParamInfo p : k.params()) {
                if (p.fallback() != null) {
                    c.params.put(p.name(), p.fallback());
                }
            }
            if (k.custom()) {
                c.role = "process";
                c.inputs.add(new GraphModel.Port("x", "numbers", false));
                c.outputs.add(new GraphModel.Port("y", "number", false));
                c.code("cpp", "event", "y = double(x.size());");
                c.code("python", "event", "y = float(len(x))");
                c.code("julia", "event", "y = Float64(length(x))");
            }
        }
        return c;
    }

    Point2D freeSpot() {
        final Point2D center = toWorld(getWidth() / 2.0 - 90 * zoom, getHeight() / 2.0 - 40 * zoom);
        double x = center.getX();
        double y = center.getY();
        if (!selection.isEmpty()) {
            final Rectangle2D b = bounds(selection.iterator().next());
            x = b.getMaxX() + 60;
            y = b.getY();
        }
        for (int tries = 0; tries < 40; tries++) {
            final Rectangle2D want = new Rectangle2D.Double(x, y, 180, 90);
            boolean free = true;
            for (Cell other : model.cells) {
                if (bounds(other).intersects(want)) {
                    free = false;
                    break;
                }
            }
            if (free) {
                break;
            }
            y += 100;
        }
        return new Point2D.Double(x, y);
    }

    Cell add(Cell c) {
        model.remember();
        model.cells.add(c);
        select(c);
        listener.modelChanged();
        return c;
    }

    void addKind(String kind) {
        insert(kind, null, selection.size() == 1 ? selection.iterator().next() : null, null, null);
    }

    /** Asks the network where the mouse is (or in the middle), after the cell selected if there is one. */
    void ask(String initial) {
        final Point p = getMousePosition();
        final Point at = p != null ? p : new Point(Math.max(20, getWidth() / 2 - 260), getHeight() / 3);
        listener.quickAdd(at, toWorld(at.x, at.y), selection.size() == 1 ? selection.iterator().next() : null, null, initial);
    }

    GraphPlanner planner() {
        return new GraphPlanner(catalog);
    }

    /**
     * A cell of a kind put in the graph and wired where it belongs: after `from` (the cell selected, or the one an
     * arrow was pulled from, at its output `port`), directly when an output fits an input, else through `route` or
     * the cheapest chain of cells the planner finds, placed between; its other inputs fed when one output alone fits.
     */
    Cell insert(String kind, Point2D at, Cell from, String port, GraphPlanner.Route route) {
        final GraphPlanner planner = planner();
        model.remember();
        final Point2D spot = at != null ? at : freeSpot();
        final Cell c = make(kind, spot.getX(), spot.getY());
        model.cells.add(c);
        String says = null;
        if (from != null) {
            final List<Cell> chain = new ArrayList<>();
            final List<Wire> wires = new ArrayList<>();
            GraphPlanner.Route r = route;
            if (r == null) {
                final GraphPlanner.Link best = planner.links(model, from, c).stream()
                    .filter(l -> port == null || port.equals(l.out())).findFirst().orElse(null);
                if (best != null && best.score() > 0) {
                    wires.add(GraphPlanner.wire(from.id + "." + best.out(), c.id + "." + best.in(), best.function()));
                    says = from.title + "." + best.out() + " → " + c.title + "." + best.in()
                        + ("foreach".equals(best.function()) ? " (for each element)" : "");
                } else {
                    final List<GraphPlanner.Route> rs = planner.routes(from, port, planner.inputs(c), 1);
                    r = rs.isEmpty() ? null : rs.get(0);
                }
            }
            if (r != null) {
                String prev = from.id + "." + r.out();
                final StringBuilder names = new StringBuilder(from.title);
                for (GraphPlanner.Step st : r.steps()) {
                    final Cell mid = planner.cell(model, st.kind(), null, chain);
                    chain.add(mid);
                    wires.add(GraphPlanner.wire(prev, mid.id + "." + st.in(), st.function()));
                    prev = mid.id + "." + st.out();
                    names.append(" → ").append(mid.title);
                }
                wires.add(GraphPlanner.wire(prev, c.id + "." + r.in(), r.function()));
                says = r.says() + " (" + names + " → " + c.title + ")";
                // the cells between, on the way from `from` to the new cell, on the first row where nothing is
                final Rectangle2D fb = bounds(from);
                final List<Cell> row = new ArrayList<>(chain);
                if (at == null) {
                    row.add(c);
                }
                double y = fb.getY();
                for (int tries = 0; tries < 60; tries++) {
                    double x = fb.getMaxX() + 70;
                    boolean free = true;
                    for (Cell mid : row) {
                        final Rectangle2D want = new Rectangle2D.Double(x - 10, y - 10, bounds(mid).getWidth() + 20, bounds(mid).getHeight() + 20);
                        for (Cell other : model.cells) {
                            if (other != c && bounds(other).intersects(want)) {
                                free = false;
                            }
                        }
                        x += bounds(mid).getWidth() + 70;
                    }
                    if (free) {
                        break;
                    }
                    y += 100;
                }
                double x = fb.getMaxX() + 70;
                for (Cell mid : row) {
                    mid.x = Math.round(x / 10) * 10.0;
                    mid.y = Math.round(y / 10) * 10.0;
                    x += bounds(mid).getWidth() + 70;
                }
                model.cells.addAll(chain);
            }
            model.wires.addAll(wires);
        }
        // the inputs that one output of the graph alone can feed (the PDF set of a generator)
        final GraphPlanner.Wiring more = planner.wire(model, null, c);
        if (more != null) {
            model.wires.addAll(more.wires());
            says = (says == null ? "" : says + "; ") + more.says();
        }
        select(c);
        listener.modelChanged();
        listener.say("Cell " + c.title + " added (" + catalog.roleTitles.getOrDefault(roleOf(c), "") + ", " + shapeOf(c) + ")"
            + (says == null ? "" : ", wired: " + says), false);
        return c;
    }

    /** The cells moved to where they are given, smoothly (a third of a second), then `done`. */
    void animate(Map<Cell, Point2D> to, Runnable done) {
        if (animation != null) {
            animation.stop();
        }
        final Map<Cell, Point2D> from = new LinkedHashMap<>();
        for (Cell c : to.keySet()) {
            from.put(c, new Point2D.Double(c.x, c.y));
        }
        final long start = System.nanoTime();
        animation = new Timer(15, null);
        animation.addActionListener(e -> {
            final double t = Math.min(1, (System.nanoTime() - start) / 330e6);
            final double ease = t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
            for (Map.Entry<Cell, Point2D> m : to.entrySet()) {
                final Point2D a = from.get(m.getKey());
                m.getKey().x = a.getX() + (m.getValue().getX() - a.getX()) * ease;
                m.getKey().y = a.getY() + (m.getValue().getY() - a.getY()) * ease;
            }
            repaint();
            if (t >= 1) {
                animation.stop();
                if (done != null) {
                    done.run();
                }
            }
        });
        animation.start();
    }

    /** A code cell that takes an installed module: its include, import or using already written. */
    void addModule(GraphCatalog.Module m) {
        final Point2D at = freeSpot();
        final Cell c = make("code", at.getX(), at.getY());
        c.title = ("python".equals(m.language()) ? m.module() : m.title()) + switch (m.language()) {
            case "cpp" -> " (C++)";
            case "python" -> " (Python)";
            default -> " (Julia)";
        };
        c.code.clear();
        c.code(m.language(), "event", m.starter().isEmpty() ? "y = 0" : m.starter());
        c.libraryMode = "mixed";
        c.libraryNeurons.add(m.neuron());
        switch (m.language()) {
            case "cpp" -> c.libraryLines.put("includes", new ArrayList<>(m.includes().subList(0, Math.min(3, m.includes().size()))));
            case "python" -> c.libraryLines.put("imports", new ArrayList<>(List.of(m.line())));
            default -> {
                if (m.line() != null && !m.line().isEmpty()) {
                    c.libraryLines.put("using", new ArrayList<>(List.of(m.line())));
                }
            }
        }
        add(c);
        listener.say(m.label() + ": a code cell that takes it (" + String.join(", ", c.libraryLines.values().stream()
            .flatMap(List::stream).toList()) + "), in mixed mode (the libraries its code names are added to them)", false);
    }

    void deleteSelection() {
        if (selection.isEmpty() && selectedWire == null) {
            return;
        }
        model.remember();
        for (Cell c : new ArrayList<>(selection)) {
            model.remove(c);
        }
        if (selectedWire != null) {
            model.wires.remove(selectedWire);
        }
        selection.clear();
        selectedWire = null;
        listener.selectionChanged();
        listener.modelChanged();
        repaint();
    }

    void duplicateSelection() {
        if (selection.isEmpty()) {
            return;
        }
        model.remember();
        final GraphModel copy = new GraphModel();
        copy.load(model.toJson());
        final Map<String, String> ids = new LinkedHashMap<>();
        final List<Cell> made = new ArrayList<>();
        for (Cell c : selection) {
            final Cell twin = copy.cell(c.id);
            twin.id = model.newId(c.kind);
            ids.put(c.id, twin.id);
            twin.x += 40;
            twin.y += 40;
            twin.title = c.title;
            model.cells.add(twin);
            made.add(twin);
        }
        for (Wire w : new ArrayList<>(model.wires)) {
            if (ids.containsKey(w.fromCell()) && ids.containsKey(w.toCell())) {
                final Wire t = new Wire();
                t.from = ids.get(w.fromCell()) + (w.fromPort().isEmpty() ? "" : "." + w.fromPort());
                t.to = ids.get(w.toCell()) + (w.toPort().isEmpty() ? "" : "." + w.toPort());
                t.function = w.function;
                t.condition = w.condition;
                model.wires.add(t);
            }
        }
        selection.clear();
        selection.addAll(made);
        listener.selectionChanged();
        listener.modelChanged();
        repaint();
    }

    /** An arrow, if it makes sense: types that fit for data, a decision for the yellow ones; else why not. */
    private String connect(Cell from, String fromPort, String fn, Cell to, String toPort) {
        if (from == to) {
            return "an arrow does not come back onto its own cell";
        }
        final Wire w = new Wire();
        w.function = fn;
        if ("data".equals(fn) || "foreach".equals(fn)) {
            if (toPort == null) {
                return "drop the arrow on an input (a dot on the left of a cell)";
            }
            final String given = outputs(from).stream().filter(p -> p.name().equals(fromPort)).map(PortInfo::type).findFirst().orElse("?");
            final String wanted = inputs(to).stream().filter(p -> p.name().equals(toPort)).map(PortInfo::type).findFirst().orElse("?");
            if ("foreach".equals(fn)) {
                final String element = catalog.elementOf(given);
                if (element == null) {
                    return from.id + "." + fromPort + " gives " + given + ", which is not a collection: an orange arrow leaves particles, jets or numbers";
                }
                if (!catalog.accepts(wanted, element)) {
                    return "each element of " + from.id + "." + fromPort + " is a " + element + ", " + to.id + "." + toPort + " takes " + wanted;
                }
            } else if (!catalog.accepts(wanted, given)) {
                return from.id + "." + fromPort + " gives " + given + ", " + to.id + "." + toPort + " takes " + wanted;
            }
            w.from = from.id + "." + fromPort;
            w.to = to.id + "." + toPort;
            model.remember();
            model.wires.removeIf(x -> x.isData() && x.to.equals(w.to) && !isBranchMerge(x, from));
        } else {
            if (List.of("if", "elif", "else").contains(fn) && !"decision".equals(roleOf(from))) {
                return "a yellow arrow (if, else if, else) leaves a decision, the diamond cell";
            }
            w.from = from.id;
            w.to = to.id;
            if ("if".equals(fn) || "elif".equals(fn)) {
                final boolean hasIf = model.wires.stream().anyMatch(x -> x.fromCell().equals(from.id) && "if".equals(x.function));
                if ("if".equals(fn) && hasIf) {
                    w.function = "elif";
                }
                w.condition = "a > 0";
            }
            model.remember();
        }
        model.wires.add(w);
        select(w);
        listener.modelChanged();
        listener.say("Arrow " + catalog.functionTitles.getOrDefault(w.function, w.function) + " : " + w.from + " -> " + w.to
            + ("if".equals(w.function) || "elif".equals(w.function) ? "  (its condition is written in the panel on the right)" : ""), false);
        return null;
    }

    private boolean isBranchMerge(Wire existing, Cell newFrom) {
        return false;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Hit testing
    // ------------------------------------------------------------------------------------------------------------------

    private Cell cellAt(Point2D w) {
        for (int i = model.cells.size() - 1; i >= 0; i--) {
            final Cell c = model.cells.get(i);
            final Rectangle2D b = bounds(c);
            final Shape s = CreoLook.shape(shapeOf(c), b.getX(), b.getY(), b.getWidth(), b.getHeight());
            if (s.contains(w) || b.contains(w) && !"diamond".equals(shapeOf(c))) {
                return c;
            }
        }
        return null;
    }

    private Object[] portAt(Point2D w) {
        final double r = 8 / Math.min(1, zoom);
        for (int i = model.cells.size() - 1; i >= 0; i--) {
            final Cell c = model.cells.get(i);
            for (PortInfo p : outputs(c)) {
                if (port(c, p.name(), true).distance(w) <= r) {
                    return new Object[]{c, p.name(), Boolean.TRUE};
                }
            }
            for (PortInfo p : inputs(c)) {
                if (port(c, p.name(), false).distance(w) <= r) {
                    return new Object[]{c, p.name(), Boolean.FALSE};
                }
            }
        }
        return null;
    }

    private Cell handleAt(Point2D w) {
        for (Cell c : model.cells) {
            if ((c == hover || selection.contains(c)) && handle(c).distance(w) <= 9) {
                return c;
            }
        }
        return null;
    }

    private Wire wireAt(Point2D w) {
        for (Wire x : model.wires) {
            final Path2D p = curve(x);
            if (p == null) {
                continue;
            }
            final double[] last = new double[2];
            final java.awt.geom.PathIterator it = p.getPathIterator(null, 1.5);
            final double[] pt = new double[6];
            boolean first = true;
            while (!it.isDone()) {
                it.currentSegment(pt);
                if (!first && Line2D.ptSegDist(last[0], last[1], pt[0], pt[1], w.getX(), w.getY()) < 6 / zoom) {
                    return x;
                }
                last[0] = pt[0];
                last[1] = pt[1];
                first = false;
                it.next();
            }
        }
        return null;
    }

    private int toolAt(Point p) {
        final int n = tools.size();
        final int x0 = getWidth() / 2 - (n * 30) / 2;
        if (p.y < 8 || p.y > 38) {
            return -1;
        }
        final int k = (p.x - x0) / 30;
        return p.x >= x0 && k < n ? k : -1;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Arrows
    // ------------------------------------------------------------------------------------------------------------------

    private Point2D[] ends(Wire w) {
        final Cell a = model.cell(w.fromCell());
        final Cell b = model.cell(w.toCell());
        if (a == null || b == null) {
            return null;
        }
        if (w.isData() && !w.fromPort().isEmpty() && !w.toPort().isEmpty()) {
            return new Point2D[]{port(a, w.fromPort(), true), port(b, w.toPort(), false), new Point2D.Double(1, 0)};
        }
        final Rectangle2D ra = bounds(a);
        final Rectangle2D rb = bounds(b);
        if (rb.getMinX() >= ra.getMaxX() - 10) {
            return new Point2D[]{new Point2D.Double(ra.getMaxX(), ra.getCenterY() - 8), new Point2D.Double(rb.getMinX(), rb.getCenterY() - 8),
                new Point2D.Double(1, 0)};
        }
        if (rb.getMinY() > ra.getMaxY()) {
            return new Point2D[]{new Point2D.Double(ra.getCenterX(), ra.getMaxY()), new Point2D.Double(rb.getCenterX(), rb.getMinY()),
                new Point2D.Double(0, 1)};
        }
        if (rb.getMaxY() < ra.getMinY()) {
            return new Point2D[]{new Point2D.Double(ra.getCenterX(), ra.getMinY()), new Point2D.Double(rb.getCenterX(), rb.getMaxY()),
                new Point2D.Double(0, -1)};
        }
        return new Point2D[]{new Point2D.Double(ra.getMinX(), ra.getCenterY() + 8), new Point2D.Double(rb.getMaxX(), rb.getCenterY() + 8),
            new Point2D.Double(-1, 0)};
    }

    private Path2D curve(Wire w) {
        final Point2D[] e = ends(w);
        return e == null ? null : curve(e[0], e[1], e[2]);
    }

    private static Path2D curve(Point2D a, Point2D b, Point2D dir) {
        final Path2D p = new Path2D.Double();
        p.moveTo(a.getX(), a.getY());
        if (dir.getX() != 0) {
            final double d = Math.max(50, Math.abs(b.getX() - a.getX()) / 2) * Math.signum(dir.getX());
            p.curveTo(a.getX() + d, a.getY(), b.getX() - d, b.getY(), b.getX(), b.getY());
        } else {
            final double d = Math.max(40, Math.abs(b.getY() - a.getY()) / 2) * Math.signum(dir.getY());
            p.curveTo(a.getX(), a.getY() + d, b.getX(), b.getY() - d, b.getX(), b.getY());
        }
        return p;
    }

    private void arrowHead(Graphics2D g, Point2D tip, Point2D from, Color color) {
        final double ang = Math.atan2(tip.getY() - from.getY(), tip.getX() - from.getX());
        final double s = 9;
        final Path2D h = new Path2D.Double();
        h.moveTo(tip.getX(), tip.getY());
        h.lineTo(tip.getX() - s * Math.cos(ang - 0.42), tip.getY() - s * Math.sin(ang - 0.42));
        h.lineTo(tip.getX() - s * Math.cos(ang + 0.42), tip.getY() - s * Math.sin(ang + 0.42));
        h.closePath();
        g.setColor(color);
        g.fill(h);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What comes next: the network's proposals, drawn as ghosts, taken with Tab or a click
    // ------------------------------------------------------------------------------------------------------------------

    private static final Color IMPACT_DOWN = new Color(0xE08A00);

    /** The proposals and the impact worked out again for the selection (cheap: a few dozen kinds scored). */
    void sense() {
        ghosts = List.of();
        ghostCells.clear();
        ghostBoxes.clear();
        hoverGhost = -1;
        ghostFocus = 0;
        upstream = Set.of();
        downstream = Set.of();
        final Cell sel = selection.size() == 1 && selectedWire == null ? selection.iterator().next() : null;
        if (sel != null && impact) {
            upstream = walk(sel, true);
            downstream = walk(sel, false);
        }
        if (suggest && linkFrom == null && catalog != null) {
            try {
                if (model.cells.isEmpty()) {
                    ghosts = GraphSense.starters(model, catalog, language, 3);
                } else if (sel != null) {
                    ghosts = GraphSense.suggest(model, catalog, sel, language, 3);
                }
            } catch (RuntimeException e) {
                ghosts = List.of();      // a proposal that cannot be made is not shown
            }
            layoutGhosts(sel);
        }
        repaint();
    }

    private Set<Cell> walk(Cell start, boolean up) {
        final Set<Cell> out = new LinkedHashSet<>();
        final ArrayDeque<Cell> todo = new ArrayDeque<>(List.of(start));
        while (!todo.isEmpty()) {
            final Cell c = todo.pop();
            for (Wire w : model.wires) {
                final String next = up ? (c.id.equals(w.toCell()) ? w.fromCell() : null) : (c.id.equals(w.fromCell()) ? w.toCell() : null);
                final Cell n = next == null ? null : model.cell(next);
                if (n != null && n != start && out.add(n)) {
                    todo.push(n);
                }
            }
        }
        return out;
    }

    private boolean inChain(Cell c, Cell focus) {
        return c != null && (c == focus || upstream.contains(c) || downstream.contains(c));
    }

    /** Where each ghost goes: after the cell to its right, before it to its left, an arrow where it is; never on a cell. */
    private void layoutGhosts(Cell sel) {
        final List<Rectangle2D> taken = new ArrayList<>();
        for (Cell c : model.cells) {
            taken.add(bounds(c));
        }
        int right = 0;
        int left = 0;
        for (int i = 0; i < ghosts.size(); i++) {
            final GraphSense.Ghost x = ghosts.get(i);
            if (x.existing() != null) {
                ghostCells.add(null);
                final Point2D a = port(x.existing(), x.port(), true);
                final Point2D b = port(x.anchor(), x.anchorPort(), false);
                final Point2D mid = midpoint(curve(a, b, new Point2D.Double(1, 0)));
                ghostBoxes.add(new Rectangle2D.Double(mid.getX() - 52, mid.getY() - 10, 104, 20));
                continue;
            }
            final Cell t = make(x.kind(), 0, 0);
            final Rectangle2D size = bounds(t);
            double gx;
            double gy;
            if (sel == null) {                   // an empty graph: in the middle of the view, side by side
                final Point2D center = toWorld(getWidth() / 2.0, getHeight() / 2.0);
                gx = center.getX() - (ghosts.size() * (size.getWidth() + 40)) / 2 + i * (size.getWidth() + 40);
                gy = center.getY() - size.getHeight() / 2;
            } else {
                final Rectangle2D b = bounds(sel);
                final Point2D at = port(sel, x.anchorPort(), x.after());
                final int k = x.after() ? right++ : left++;
                gx = x.after() ? b.getMaxX() + 90 : b.getMinX() - 90 - size.getWidth();
                final double step = size.getHeight() + 26;
                gy = at.getY() - size.getHeight() / 2 + (k == 0 ? 0 : k % 2 == 1 ? step * ((k + 1) / 2) : -step * (k / 2));
            }
            Rectangle2D box = new Rectangle2D.Double(gx, gy, size.getWidth(), size.getHeight());
            search:
            for (int column = 0; column < 4; column++) {
                final double cx = gx + (x.after() || sel == null ? 1 : -1) * column * (size.getWidth() + 50);
                for (int k = 0; k < 30; k++) {
                    final double dy = (k % 2 == 1 ? 1 : -1) * ((k + 1) / 2) * 22.0;
                    final Rectangle2D tryBox = new Rectangle2D.Double(cx, gy + dy, size.getWidth(), size.getHeight());
                    if (!overlaps(tryBox, taken)) {
                        box = tryBox;
                        break search;
                    }
                }
            }
            t.x = box.getX();
            t.y = box.getY();
            taken.add(box);
            ghostCells.add(t);
            ghostBoxes.add(box);
        }
    }

    private static boolean overlaps(Rectangle2D box, List<Rectangle2D> taken) {
        final Rectangle2D grown = new Rectangle2D.Double(box.getX() - 12, box.getY() - 12, box.getWidth() + 24, box.getHeight() + 24);
        for (Rectangle2D r : taken) {
            if (r.intersects(grown)) {
                return true;
            }
        }
        return false;
    }

    private int ghostAt(Point2D w) {
        if (linkFrom != null) {
            return -1;
        }
        for (int i = ghostBoxes.size() - 1; i >= 0; i--) {
            if (ghostBoxes.get(i).contains(w)) {
                return i;
            }
        }
        return -1;
    }

    private String ghostTitle(int i) {
        final GraphSense.Ghost x = ghosts.get(i);
        if (x.existing() != null) {
            return "Arrow " + x.existing().title + " · " + x.port() + " → " + x.anchor().title + " · " + x.anchorPort();
        }
        final Kind k = catalog.kind(x.kind());
        return (k == null ? x.kind() : k.title()) + (x.anchor() == null ? "" : x.after() ? " after " + x.anchor().title
            : " before " + x.anchor().title);
    }

    /** A ghost made real: the cell added and wired (or the arrow drawn), one step of the history; the next proposals follow. */
    void takeGhost(int i) {
        if (i < 0 || i >= ghosts.size()) {
            return;
        }
        final GraphSense.Ghost x = ghosts.get(i);
        final String said = ghostTitle(i);
        if (x.existing() != null) {
            model.remember();
            model.wires.add(GraphPlanner.wire(x.existing().id + "." + x.port(), x.anchor().id + "." + x.anchorPort(), x.function()));
            listener.modelChanged();
            listener.say("✓ " + said + " (" + Math.round(100 * x.p()) + " % likely)", false);
            select(x.anchor());
            return;
        }
        final Rectangle2D box = ghostBoxes.get(i);
        model.remember();
        final Cell c = make(x.kind(), box.getX(), box.getY());
        model.cells.add(c);
        if (x.anchor() != null) {
            model.wires.add(x.after() ? GraphPlanner.wire(x.anchor().id + "." + x.anchorPort(), c.id + "." + x.port(), x.function())
                : GraphPlanner.wire(c.id + "." + x.port(), x.anchor().id + "." + x.anchorPort(), x.function()));
        }
        final GraphPlanner.Wiring more = planner().wire(model, null, c);     // what one output of the graph alone feeds
        if (more != null) {
            model.wires.addAll(more.wires());
        }
        select(c);
        listener.modelChanged();
        listener.say("✓ " + said + " (" + Math.round(100 * x.p()) + " % likely): " + String.join("; ", x.why()), false);
    }

    private void paintGhosts(Graphics2D g) {
        if (linkFrom != null) {
            return;                              // an arrow being pulled: the ghosts step aside
        }
        final Composite plain = g.getComposite();
        for (int i = 0; i < ghosts.size(); i++) {
            final GraphSense.Ghost x = ghosts.get(i);
            final boolean lit = i == ghostFocus || i == hoverGhost;
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, lit ? 0.92f : 0.58f));
            final Color fc = catalog.functionColor(x.function());
            final float[] dash = {6, 5};
            final Cell t = ghostCells.get(i);
            final Rectangle2D box = ghostBoxes.get(i);
            // the arrow it would draw
            final Point2D a;
            final Point2D b;
            if (x.existing() != null) {
                a = port(x.existing(), x.port(), true);
                b = port(x.anchor(), x.anchorPort(), false);
            } else if (x.anchor() == null) {
                a = null;
                b = null;
            } else if (x.after()) {
                a = port(x.anchor(), x.anchorPort(), true);
                b = port(t, x.port(), false);
            } else {
                a = port(t, x.port(), true);
                b = port(x.anchor(), x.anchorPort(), false);
            }
            if (a != null) {
                final Path2D p = curve(a, b, new Point2D.Double(1, 0));
                g.setColor(fc);
                g.setStroke(new BasicStroke(lit ? 2.2f : 1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, dash, phase));
                g.draw(p);
                arrowHead(g, b, new Point2D.Double(b.getX() - 10, b.getY()), fc);
            }
            final String pct = Math.round(100 * x.p()) + " %";
            if (t == null) {                     // an arrow alone: a chip in its middle
                final String label = "+ connect  " + pct;
                g.setFont(CreoLook.ui(10f, true));
                final double w = CreoLook.width(g, label) + 14;
                final RoundRectangle2D chip = new RoundRectangle2D.Double(box.getCenterX() - w / 2, box.getY(), w, box.getHeight(), 10, 10);
                ghostBoxes.set(i, chip.getBounds2D());
                g.setColor(CreoLook.chip());
                g.fill(chip);
                g.setColor(fc);
                g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, dash, 0));
                g.draw(chip);
                g.setColor(CreoLook.text());
                CreoLook.drawString(g, label, (float) (chip.getX() + 7), (float) (chip.getCenterY() + 4));
            } else {                             // a cell: its shape, dashed, half there
                final String shapeName = shapeOf(t);
                final Shape s = CreoLook.shape(shapeName, box.getX(), box.getY(), box.getWidth(), box.getHeight());
                final Color fam = CreoLook.family(familyOf(t));
                g.setColor(CreoLook.tint(fam, CreoLook.dark ? 0.22f : 0.12f));
                g.fill(s);
                g.setColor(lit ? CreoLook.preselected() : fam);
                g.setStroke(new BasicStroke(lit ? 2.4f : 1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, dash, 0));
                g.draw(s);
                g.setFont(CreoLook.ui(12.5f, true));
                g.setColor(CreoLook.text());
                final String title = clip(g, t.title, box.getWidth() - 40);
                CreoLook.drawString(g, title, (float) (box.getCenterX() - CreoLook.width(g, title) / 2), (float) (box.getCenterY() - 3));
                g.setFont(CreoLook.ui(10f, false));
                g.setColor(CreoLook.dim());
                final String sub = x.anchor() == null ? "to start the graph" : x.after() ? "takes " + x.anchorPort() : "gives " + x.anchorPort();
                g.drawString(sub, (float) (box.getCenterX() - g.getFontMetrics().stringWidth(sub) / 2.0), (float) (box.getCenterY() + 13));
                chip(g, (i == ghostFocus ? "Tab  ·  " : "") + pct, box.getX() + 8, box.getY() - 2, lit ? CreoLook.preselected() : CreoLook.dim());
            }
        }
        g.setComposite(plain);
    }

    /** In words, at the bottom of the view: what Tab does now. */
    private void paintGhostHint(Graphics2D g) {
        if (ghosts.isEmpty() || linkFrom != null) {
            return;
        }
        final String text = "Tab adds " + ghostTitle(Math.min(ghostFocus, ghosts.size() - 1)) + "   ·   Shift+Tab: the next proposal   ·   "
            + "a click adds any   ·   hover one: why";
        g.setFont(CreoLook.ui(11.5f, false));
        final double w = CreoLook.width(g, text) + 24;
        final RoundRectangle2D bar = new RoundRectangle2D.Double(12, getHeight() - 36, w, 24, 12, 12);
        g.setColor(CreoLook.chip());
        g.fill(bar);
        g.setColor(CreoLook.line());
        g.setStroke(new BasicStroke(1f));
        g.draw(bar);
        g.setColor(CreoLook.text());
        CreoLook.drawString(g, text, 24f, getHeight() - 19.5f);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Painting
    // ------------------------------------------------------------------------------------------------------------------

    @Override
    protected void paintComponent(Graphics g0) {
        final Graphics2D g = (Graphics2D) g0.create();
        CreoLook.smooth(g);
        CreoLook.background(g, getWidth(), getHeight());
        final AffineTransform screen = g.getTransform();
        g.translate(panX, panY);
        g.scale(zoom, zoom);
        if (grid) {
            paintGrid(g);
        }
        final Cell focus = impact && selection.size() == 1 && selectedWire == null ? selection.iterator().next() : null;
        final boolean dimming = focus != null && (!upstream.isEmpty() || !downstream.isEmpty());
        final Composite plain = g.getComposite();
        for (Wire w : model.wires) {
            if (dimming && !inChain(model.cell(w.fromCell()), focus) | !inChain(model.cell(w.toCell()), focus)) {
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.22f));
            }
            paintWire(g, w);
            g.setComposite(plain);
        }
        if (linkFrom != null && linkTo != null) {
            final Point2D a = linkPort != null ? port(linkFrom, linkPort, true) : handle(linkFrom);
            g.setColor(catalog.functionColor(linkFunction));
            g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{7, 5}, phase));
            g.draw(curve(a, linkTo, new Point2D.Double(linkTo.getX() >= a.getX() ? 1 : -1, 0)));
        }
        for (Cell c : model.cells) {
            if (dimming && c != focus && (upstream.contains(c) || downstream.contains(c))) {
                final Rectangle2D b = bounds(c);
                g.setColor(CreoLook.tint(upstream.contains(c) ? CreoLook.preselected() : IMPACT_DOWN, 0.55f));
                g.setStroke(new BasicStroke((float) Math.max(10, 7 / zoom), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(CreoLook.shape(shapeOf(c), b.getX(), b.getY(), b.getWidth(), b.getHeight()));
            }
            if (dimming && !inChain(c, focus)) {
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.32f));
            }
            paintCell(g, c);
            g.setComposite(plain);
        }
        if (dimming) {
            final Rectangle2D b = bounds(focus);
            chip(g, "▲ " + upstream.size() + " before  ·  ▼ " + downstream.size() + " after", b.getX() + 6, b.getMaxY() + 14, CreoLook.preselected());
        }
        paintGhosts(g);
        if (rubber != null) {
            g.setColor(CreoLook.tint(CreoLook.preselected(), 0.12f));
            g.fill(rubber);
            g.setColor(CreoLook.preselected());
            g.setStroke(new BasicStroke(1.2f / (float) zoom, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, new float[]{5, 4}, 0));
            g.draw(rubber);
        }
        g.setTransform(screen);
        paintProbes(g);
        paintTools(g);
        paintGhostHint(g);
        if (model.cells.isEmpty() && ghosts.isEmpty()) {
            g.setFont(CreoLook.ui(15f, false));
            g.setColor(CreoLook.dim());
            final String a = "The graph is empty: the Cells and Modules tabs of the ribbon add ROOT, Geant4, LHAPDF, HepMC3, Pythia8, FastJet...";
            final String b = "A shape says what a cell does, a color what an arrow does; the program is written in C++, Python or Julia.";
            g.drawString(a, Math.max(20, (getWidth() - g.getFontMetrics().stringWidth(a)) / 2), getHeight() / 2 - 10);
            g.drawString(b, Math.max(20, (getWidth() - g.getFontMetrics().stringWidth(b)) / 2), getHeight() / 2 + 16);
        }
        g.dispose();
    }

    private void paintGrid(Graphics2D g) {
        final Point2D a = toWorld(0, 0);
        final Point2D b = toWorld(getWidth(), getHeight());
        final double step = zoom < 0.5 ? 40 : 20;
        g.setColor(CreoLook.grid());
        final double r = 1.3 / zoom;
        for (double x = Math.floor(a.getX() / step) * step; x < b.getX(); x += step) {
            for (double y = Math.floor(a.getY() / step) * step; y < b.getY(); y += step) {
                g.fill(new Rectangle2D.Double(x - r / 2, y - r / 2, r, r));
            }
        }
    }

    private void paintWire(Graphics2D g, Wire w) {
        final Point2D[] e = ends(w);
        if (e == null) {
            return;
        }
        final Path2D p = curve(e[0], e[1], e[2]);
        final Color col = w.error != null ? CreoLook.error() : catalog.functionColor(w.function);
        final boolean sel = w == selectedWire;
        final boolean hov = w == hoverWire;
        if (sel || hov) {
            g.setColor(CreoLook.tint(sel ? CreoLook.selected() : CreoLook.preselected(), 0.35f));
            g.setStroke(new BasicStroke(8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(p);
        }
        g.setColor(col);
        final float width = "data".equals(w.function) ? 1.9f : 2.6f;
        g.setStroke("then".equals(w.function) ? new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{8, 6}, 0)
            : new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(p);
        // the arrow's head, along the last part of the curve
        final java.awt.geom.PathIterator it = p.getPathIterator(null, 1);
        final double[] pt = new double[6];
        double px = e[0].getX();
        double py = e[0].getY();
        double qx = px;
        double qy = py;
        while (!it.isDone()) {
            it.currentSegment(pt);
            px = qx;
            py = qy;
            qx = pt[0];
            qy = pt[1];
            it.next();
        }
        arrowHead(g, e[1], new Point2D.Double(px, py), col);
        if (!"data".equals(w.function) && labels) {
            final String label = labelOf(w);
            final Point2D mid = midpoint(p);
            g.setFont(CreoLook.ui(10.5f, true));
            final double lw = CreoLook.width(g, label) + 12;
            final RoundRectangle2D chip = new RoundRectangle2D.Double(mid.getX() - lw / 2, mid.getY() - 9, lw, 18, 9, 9);
            g.setColor(CreoLook.chip());
            g.fill(chip);
            g.setColor(col);
            g.setStroke(new BasicStroke(1.4f));
            g.draw(chip);
            g.setColor(List.of("if", "elif", "else").contains(w.function) ? new Color(0x7A5F00) : col.darker());
            if (CreoLook.dark) {
                g.setColor(col.brighter());
            }
            CreoLook.drawString(g, label, (float) (mid.getX() - lw / 2 + 6), (float) (mid.getY() + 4));
        }
    }

    /** The words on an arrow of control: its function, and its condition for if and else if. */
    private String labelOf(Wire w) {
        final String title = catalog.functionTitles.getOrDefault(w.function, w.function);
        final String label = "if".equals(w.function) || "elif".equals(w.function) ? title + " " + w.condition : title;
        return label.length() > 34 ? label.substring(0, 33) + "…" : label;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // What flowed on the arrows in the last run: a small histogram on each, a card under the mouse
    // ------------------------------------------------------------------------------------------------------------------

    private Point mouse;

    /** The probe of an arrow: what it carried into its cell in the last run (an arrow of data from a number or numbers). */
    Map<String, Object> probeOf(Wire w) {
        return model.probe(w);
    }

    /**
     * A chip on each arrow that carried numbers, on it or just beside it, where it covers no cell, no result, no
     * arrow's words and no other chip (an arrow with no such room shows none: its card still opens under the mouse).
     * A chip shows the shape of what flowed, or the value itself when it never changed; it is smaller below 80 %.
     */
    private void paintProbes(Graphics2D g) {
        if (model.probes.isEmpty()) {
            return;
        }
        if (zoom >= 0.35) {
            final boolean small = zoom < 0.8;
            final double h = small ? 14 : 18;
            final List<Rectangle2D> taken = occupied(g);
            for (Wire w : model.wires) {
                final Map<String, Object> p = probeOf(w);
                final Path2D path = p == null ? null : curve(w);
                if (path == null) {
                    continue;
                }
                final String value = constant(p);
                g.setFont(CreoLook.ui(small ? 9f : 10f, true));
                final double cw = value != null ? Math.ceil(CreoLook.width(g, value)) + (small ? 10 : 14) : small ? 38 : 50;
                final Point2D at = place(path, cw, h, taken);
                if (at == null) {
                    continue;
                }
                final Rectangle2D r = new Rectangle2D.Double(Math.round(at.getX() - cw / 2), Math.round(at.getY() - h / 2), cw, h);
                taken.add(r);
                if (value != null) {
                    valueChip(g, value, r, w == hoverWire);
                } else {
                    sparkline(g, p, r.getX(), r.getY(), r.getWidth(), r.getHeight(), w == hoverWire);
                }
            }
        }
        final Map<String, Object> under = probeOf(hoverWire);
        if (under != null && mouse != null) {
            card(g, hoverWire, under, mouse.x + 16, mouse.y + 18);
        }
    }

    /** The value an arrow always carried, as its chip shows it ("none" when nothing went through), or null when it changed. */
    private static String constant(Map<String, Object> p) {
        final double count = GraphPlanner.num(p.get("count"));
        if (count == 0) {
            return GraphPlanner.num(p.get("missing")) > 0 ? "NaN" : "none";
        }
        final double min = GraphPlanner.num(p.get("min"));
        return min == GraphPlanner.num(p.get("max")) ? fmt(min) : null;
    }

    /** What the chips must leave uncovered, on the screen: the cells with the results above them, the arrows' words. */
    private List<Rectangle2D> occupied(Graphics2D g) {
        final List<Rectangle2D> out = new ArrayList<>();
        g.setFont(CreoLook.ui(9.5f, true));
        for (Cell c : model.cells) {
            final Rectangle2D b = bounds(c);
            Rectangle2D r = new Rectangle2D.Double(b.getX() - 2, b.getY() - 2, b.getWidth() + 4, b.getHeight() + 4);
            if (c.error == null && c.summary != null && !c.summary.isEmpty()) {
                final String t = c.summary.length() > 48 ? c.summary.substring(0, 47) + "…" : c.summary;
                r = r.createUnion(new Rectangle2D.Double(b.getX() + 6, b.getY() - 18, CreoLook.width(g, t) + 10, 16));
            }
            out.add(onScreen(r));
        }
        if (labels) {
            g.setFont(CreoLook.ui(10.5f, true));
            for (Wire w : model.wires) {
                final Path2D p = "data".equals(w.function) ? null : curve(w);
                if (p != null) {
                    final Point2D m = midpoint(p);
                    final double lw = CreoLook.width(g, labelOf(w)) + 12;
                    out.add(onScreen(new Rectangle2D.Double(m.getX() - lw / 2, m.getY() - 9, lw, 18)));
                }
            }
        }
        return out;
    }

    private Rectangle2D onScreen(Rectangle2D r) {
        return new Rectangle2D.Double(r.getX() * zoom + panX, r.getY() * zoom + panY, r.getWidth() * zoom, r.getHeight() * zoom);
    }

    /**
     * The first place for a chip of this size (on the screen) that covers nothing taken: along the arrow from its middle
     * outward, on the arrow, else just beside it, touching it on one side or the other.
     */
    private Point2D place(Path2D path, double w, double h, List<Rectangle2D> taken) {
        final List<double[]> pts = new ArrayList<>();
        final java.awt.geom.PathIterator it = path.getPathIterator(null, 1);
        final double[] pt = new double[6];
        while (!it.isDone()) {
            it.currentSegment(pt);
            pts.add(new double[]{pt[0] * zoom + panX, pt[1] * zoom + panY});
            it.next();
        }
        if (pts.size() < 2) {
            return null;
        }
        final double[] along = new double[pts.size()];
        for (int i = 1; i < pts.size(); i++) {
            along[i] = along[i - 1] + Math.hypot(pts.get(i)[0] - pts.get(i - 1)[0], pts.get(i)[1] - pts.get(i - 1)[1]);
        }
        final double total = along[along.length - 1];
        for (double t : new double[]{0.5, 0.42, 0.58, 0.34, 0.66, 0.26, 0.74, 0.18, 0.82}) {
            final double at = t * total;
            int i = 1;
            while (i < along.length - 1 && along[i] < at) {
                i++;
            }
            final double seg = along[i] - along[i - 1];
            final double f = seg > 0 ? (at - along[i - 1]) / seg : 0;
            final double dx = pts.get(i)[0] - pts.get(i - 1)[0];
            final double dy = pts.get(i)[1] - pts.get(i - 1)[1];
            final double x = pts.get(i - 1)[0] + f * dx;
            final double y = pts.get(i - 1)[1] + f * dy;
            // the normal to the arrow there, and how far the chip's middle goes along it to touch the arrow by its edge
            final double nx = seg > 0 ? -dy / seg : 0;
            final double ny = seg > 0 ? dx / seg : 1;
            final double beside = Math.abs(nx) * w / 2 + Math.abs(ny) * h / 2 + 2;
            for (double off : new double[]{0, beside, -beside}) {
                final double cx = x + off * nx;
                final double cy = y + off * ny;
                final Rectangle2D r = new Rectangle2D.Double(cx - w / 2, cy - h / 2, w, h);
                if (taken.stream().noneMatch(r::intersects)) {
                    return new Point2D.Double(cx, cy);
                }
            }
        }
        return null;
    }

    /** The value an arrow always carried, on a chip. */
    private void valueChip(Graphics2D g, String value, Rectangle2D r, boolean lit) {
        final RoundRectangle2D chip = new RoundRectangle2D.Double(r.getX(), r.getY(), r.getWidth(), r.getHeight(), 6, 6);
        g.setColor(CreoLook.chip());
        g.fill(chip);
        g.setColor(lit ? CreoLook.preselected() : CreoLook.tint(CreoLook.dim(), 0.6f));
        g.setStroke(new BasicStroke(1f));
        g.draw(chip);
        g.setFont(CreoLook.ui(r.getHeight() < 16 ? 9f : 10f, true));
        g.setColor(lit ? CreoLook.preselected() : CreoLook.dark ? new Color(0x7FB2EC) : new Color(0x2F6DB5));
        final FontMetrics fm = g.getFontMetrics();
        CreoLook.drawString(g, value, (float) (r.getX() + (r.getWidth() - CreoLook.width(g, value)) / 2),
            (float) (r.getY() + (r.getHeight() + fm.getAscent() - fm.getDescent()) / 2));
    }

    /** Twenty bars on a chip: the shape of what flowed. */
    private void sparkline(Graphics2D g, Map<String, Object> p, double x, double y, double w, double h, boolean lit) {
        final List<?> bins = p.get("bins") instanceof List<?> b ? b : List.of();
        double top = 0;
        for (Object o : bins) {
            top = Math.max(top, GraphPlanner.num(o));
        }
        final RoundRectangle2D chip = new RoundRectangle2D.Double(x, y, w, h, 6, 6);
        g.setColor(CreoLook.chip());
        g.fill(chip);
        g.setColor(lit ? CreoLook.preselected() : CreoLook.tint(CreoLook.dim(), 0.6f));
        g.setStroke(new BasicStroke(1f));
        g.draw(chip);
        if (top <= 0 || bins.isEmpty()) {
            return;
        }
        final double bw = (w - 6) / bins.size();
        g.setColor(lit ? CreoLook.preselected() : new Color(0x2F6DB5));
        for (int i = 0; i < bins.size(); i++) {
            final double v = GraphPlanner.num(bins.get(i)) / top;
            if (v > 0) {
                final double bh = Math.max(1, v * (h - 5));
                g.fill(new Rectangle2D.Double(x + 3 + i * bw, y + h - 2.5 - bh, Math.max(1, bw - 0.6), bh));
            }
        }
    }

    /** What an arrow carried, read: its histogram, its statistics, its quantiles, where it comes from. */
    private void card(Graphics2D g, Wire wire, Map<String, Object> p, int x, int y) {
        final Cell from = model.cell(wire.fromCell());
        final String title = (from == null ? wire.fromCell() : from.title) + " · " + wire.fromPort() + "  →  "
            + (model.cell(wire.toCell()) == null ? wire.toCell() : model.cell(wire.toCell()).title);
        final List<String> lines = new ArrayList<>();
        final double count = GraphPlanner.num(p.get("count"));
        final double calls = GraphPlanner.num(p.get("calls"));
        lines.add(fmt(count) + " values" + (calls != count ? " in " + fmt(calls) + " passes" : "") + (GraphPlanner.num(p.get("missing")) > 0
            ? ", " + fmt(GraphPlanner.num(p.get("missing"))) + " missing (NaN)" : ""));
        lines.add("mean " + fmt(value(p, "mean")) + "   rms " + fmt(value(p, "rms")));
        lines.add("min " + fmt(value(p, "min")) + "   median " + fmt(value(p, "q50")) + "   max " + fmt(value(p, "max")));
        lines.add("99 % within [" + fmt(value(p, "q005")) + ", " + fmt(value(p, "q995")) + "]"
            + (Boolean.TRUE.equals(p.get("integers")) ? ", whole numbers" : ""));
        // Hepstats: what the SNN shows of the values that went through (their histogram)
        final com.sphere.core.hepstats.Sample hs = probeSample(title, p);
        if (hs != null) {
            com.sphere.core.hepstats.Pointed.set(hs, com.sphere.core.hepstats.HepstatsSettings.Context.SNN, "an SNN arrow");
            if (com.sphere.core.hepstats.HepstatsSettings.lens()) {
                final List<com.sphere.core.hepstats.Catalog.Line> more = com.sphere.core.hepstats.ui.HepstatsLens.lines(
                    com.sphere.core.hepstats.HepstatsSettings.Context.SNN, hs, this::repaint);
                if (!more.isEmpty()) {
                    lines.add("Hepstats (right click: more, code, what to show)");
                    int k = 0;
                    for (com.sphere.core.hepstats.Catalog.Line l : more) {
                        if (k++ >= 10) {
                            lines.add("  … " + (more.size() - 10) + " more");
                            break;
                        }
                        final String t = l.label() + ": " + l.text();
                        lines.add("  " + (t.length() > 80 ? t.substring(0, 79) + "…" : t));
                    }
                }
            }
        }
        g.setFont(CreoLook.ui(11f, false));
        final FontMetrics fm = g.getFontMetrics();
        int width = 260;
        for (String l : lines) {
            width = Math.max(width, fm.stringWidth(l) + 24);
        }
        g.setFont(CreoLook.ui(11.5f, true));
        width = Math.max(width, g.getFontMetrics().stringWidth(title) + 24);
        final int chartH = 64;
        final int height = 30 + chartH + 22 + lines.size() * 16 + 8;
        x = Math.max(4, Math.min(x, getWidth() - width - 4));
        y = Math.max(4, Math.min(y, getHeight() - height - 4));
        final RoundRectangle2D box = new RoundRectangle2D.Double(x, y, width, height, 10, 10);
        g.setColor(new Color(0, 0, 0, 60));
        g.fill(new RoundRectangle2D.Double(x + 3, y + 4, width, height, 10, 10));
        g.setColor(CreoLook.panel());
        g.fill(box);
        g.setColor(CreoLook.preselected());
        g.setStroke(new BasicStroke(1.2f));
        g.draw(box);
        g.setColor(CreoLook.text());
        CreoLook.drawString(g, title, x + 12, y + 20);
        // the histogram, between the 0.5 % and 99.5 % quantiles
        final List<?> bins = p.get("bins") instanceof List<?> b ? b : List.of();
        double top = 0;
        for (Object o : bins) {
            top = Math.max(top, GraphPlanner.num(o));
        }
        final int cx = x + 12;
        final int cy = y + 30;
        final int cw = width - 24;
        g.setColor(CreoLook.tint(CreoLook.line(), 0.5f));
        g.fill(new Rectangle2D.Double(cx, cy, cw, chartH));
        if (top > 0) {
            final double bw = (double) cw / bins.size();
            for (int i = 0; i < bins.size(); i++) {
                final double v = GraphPlanner.num(bins.get(i)) / top;
                g.setColor(new Color(0x2F6DB5));
                g.fill(new Rectangle2D.Double(cx + i * bw + 0.5, cy + chartH - v * (chartH - 4), Math.max(1, bw - 1), v * (chartH - 4)));
            }
        }
        g.setFont(CreoLook.ui(10f, false));
        g.setColor(CreoLook.dim());
        final String lo = fmt(value(p, "lo"));
        final String hi = fmt(value(p, "hi"));
        g.drawString(lo, cx, cy + chartH + 13);
        g.drawString(hi, cx + cw - g.getFontMetrics().stringWidth(hi), cy + chartH + 13);
        final double under = GraphPlanner.num(p.get("under"));
        final double over = GraphPlanner.num(p.get("over"));
        if (under + over > 0) {
            final String out = fmt(under) + " below · " + fmt(over) + " above";
            g.drawString(out, cx + (cw - g.getFontMetrics().stringWidth(out)) / 2, cy + chartH + 13);
        }
        g.setFont(CreoLook.ui(11f, false));
        g.setColor(CreoLook.text());
        int ly = cy + chartH + 30;
        for (String l : lines) {
            g.drawString(l, x + 12, ly);
            ly += 16;
        }
    }

    private transient Map<String, Object> keptProbe;
    private transient com.sphere.core.hepstats.Sample keptSample;

    /** The histogram of what went through an arrow, as Hepstats reads it; null when the probe holds none. */
    private com.sphere.core.hepstats.Sample probeSample(String name, Map<String, Object> p) {
        if (p == keptProbe) {
            return keptSample;
        }
        final List<?> bins = p.get("bins") instanceof List<?> b ? b : List.of();
        final double lo = value(p, "lo");
        final double hi = value(p, "hi");
        com.sphere.core.hepstats.Sample s = null;
        if (!bins.isEmpty() && Double.isFinite(lo) && Double.isFinite(hi) && hi > lo) {
            final int n = bins.size();
            final double[] edges = new double[n + 1];
            final double[] counts = new double[n];
            for (int i = 0; i <= n; i++) {
                edges[i] = lo + (hi - lo) * i / n;
            }
            for (int i = 0; i < n; i++) {
                counts[i] = GraphPlanner.num(bins.get(i));
            }
            s = com.sphere.core.hepstats.Sample.histogram(name, edges, counts, null);
        }
        keptProbe = p;
        keptSample = s;
        return s;
    }

    /** A number of a probe, NaN where the cortex wrote none (no value went through). */
    private static double value(Map<String, Object> p, String key) {
        return p.get(key) == null ? Double.NaN : GraphPlanner.num(p.get(key));
    }

    private static String fmt(double v) {
        if (Double.isNaN(v)) {
            return "-";
        }
        if (v == Math.rint(v) && Math.abs(v) < 1e9) {
            return String.valueOf((long) v);
        }
        final double a = Math.abs(v);
        return a >= 1e5 || a < 1e-3 ? String.format(java.util.Locale.ROOT, "%.3e", v) : String.format(java.util.Locale.ROOT, "%.4g", v);
    }

    private static Point2D midpoint(Path2D p) {
        final List<double[]> pts = new ArrayList<>();
        final java.awt.geom.PathIterator it = p.getPathIterator(null, 1);
        final double[] pt = new double[6];
        while (!it.isDone()) {
            it.currentSegment(pt);
            pts.add(new double[]{pt[0], pt[1]});
            it.next();
        }
        final double[] m = pts.get(pts.size() / 2);
        return new Point2D.Double(m[0], m[1]);
    }

    private void paintCell(Graphics2D g, Cell c) {
        final Rectangle2D b = bounds(c);
        final String shapeName = shapeOf(c);
        final Shape s = CreoLook.shape(shapeName, b.getX(), b.getY(), b.getWidth(), b.getHeight());
        final Long lit = flashUntil.get(c.id);
        if (lit != null) {            // changed from the code: a glow that fades
            final float a = (float) Math.max(0, Math.min(1, (lit - System.currentTimeMillis()) / (double) FLASH));
            g.setColor(CreoLook.tint(FROM_CODE, 0.65f * a));
            g.setStroke(new BasicStroke((float) Math.max(12, 9 / zoom), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(s);
        }
        final Color fam = CreoLook.family(familyOf(c));
        final boolean sel = selection.contains(c);
        final boolean hov = c == hover;
        g.setColor(new Color(0, 0, 0, CreoLook.dark ? 80 : 30));
        g.fill(AffineTransform.getTranslateInstance(2.5, 3.5).createTransformedShape(s));
        g.setPaint(new GradientPaint(0, (float) b.getY(), CreoLook.cellFill(), 0, (float) b.getMaxY(), CreoLook.tint(fam, CreoLook.dark ? 0.35f : 0.20f)));
        g.fill(s);
        if (sel) {
            g.setColor(CreoLook.tint(CreoLook.selected(), 0.30f));
            g.setStroke(new BasicStroke(7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(s);
        }
        final Color edge = c.error != null ? CreoLook.error() : sel ? CreoLook.selected() : hov ? CreoLook.preselected() : fam;
        g.setColor(edge);
        g.setStroke(new BasicStroke(sel || hov || c.error != null ? 2.6f : 1.7f));
        if (c.running) {
            g.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{9, 6}, phase));
            g.setColor(CreoLook.preselected());
        }
        g.draw(s);
        g.setStroke(new BasicStroke(1.4f));
        CreoLook.decorate(g, shapeName, b.getX(), b.getY(), b.getWidth(), b.getHeight());
        final boolean feynman = FeynCell.is(c);
        if (feynman) {
            FeynCell.paint(g, c, b);
        }
        // its words
        final boolean narrow = "diamond".equals(shapeName) || "octagon".equals(shapeName);
        double room = 0;
        if (zoom >= 1.15 && !narrow) {
            g.setFont(CreoLook.ui(9.5f, false));
            for (boolean out : new boolean[]{false, true}) {
                final List<PortInfo> side = out ? outputs(c) : inputs(c);
                if (side.size() > 1) {
                    for (PortInfo p : side) {
                        room = Math.max(room, g.getFontMetrics().stringWidth(p.name()) + 8);
                    }
                }
            }
        }
        final double inset = (narrow ? 30 : 22) + room;
        g.setFont(CreoLook.ui(12.5f, true));
        g.setColor(CreoLook.text());
        final String title = clip(g, c.title == null ? c.id : c.title, b.getWidth() - 2 * inset);
        final double ty = feynman ? b.getMaxY() - 33 : b.getCenterY() - (narrow ? 2 : 4);
        CreoLook.drawString(g, title, (float) (b.getCenterX() - CreoLook.width(g, title) / 2.0), (float) ty);
        g.setFont(CreoLook.ui(10.5f, false));
        g.setColor(CreoLook.dim());
        final Kind k = kindOf(c);
        final String sub = clip(g, (k == null ? c.kind : k.title()) + " · " + catalog.roleTitles.getOrDefault(roleOf(c), roleOf(c)), b.getWidth() - 2 * inset);
        g.drawString(sub, (float) (b.getCenterX() - g.getFontMetrics().stringWidth(sub) / 2.0), (float) (ty + 15));
        // how the language reaches it
        final String reach = reach(c);
        if (!"native".equals(reach)) {
            final String word = reach.isEmpty() ? "not in " + languageName() : "via " + reach;
            chip(g, word, b.getX() + (narrow ? b.getWidth() / 2 - 40 : 10), b.getMaxY() - 9, reach.isEmpty() ? CreoLook.error() : new Color(0x6B5BA8));
        }
        // ports
        for (boolean out : new boolean[]{false, true}) {
            for (PortInfo p : out ? outputs(c) : inputs(c)) {
                final Point2D at = port(c, p.name(), out);
                final Color tc = catalog.typeColor(p.type());
                final boolean hp = c == hover && p.name().equals(hoverPort) && out == hoverPortOut;
                final double r = hp ? 6.5 : 5;
                final Ellipse2D dot = new Ellipse2D.Double(at.getX() - r, at.getY() - r, 2 * r, 2 * r);
                g.setColor(p.optional() ? CreoLook.cellFill() : tc);
                g.fill(dot);
                g.setColor(tc.darker());
                g.setStroke(new BasicStroke(1.6f));
                g.draw(dot);
                if ((zoom >= 1.15 && (out ? outputs(c) : inputs(c)).size() > 1) || hp) {
                    g.setFont(CreoLook.ui(9.5f, false));
                    g.setColor(CreoLook.dim());
                    final String name = p.name();
                    final double tx = out ? at.getX() - 9 - g.getFontMetrics().stringWidth(name) : at.getX() + 9;
                    if (!narrow) {
                        g.drawString(name, (float) tx, (float) (at.getY() + 3.5));
                    }
                }
            }
        }
        // the handle of the arrows of control
        if (hov || sel) {
            final Point2D h = handle(c);
            final Color fc = catalog.functionColor("data".equals(function) || "foreach".equals(function) ? "then" : function);
            g.setColor(CreoLook.cellFill());
            g.fill(new Ellipse2D.Double(h.getX() - 7, h.getY() - 7, 14, 14));
            g.setColor(fc);
            g.setStroke(new BasicStroke(hoverHandle && c == hover ? 3f : 2f));
            g.draw(new Ellipse2D.Double(h.getX() - 7, h.getY() - 7, 14, 14));
            g.draw(new Line2D.Double(h.getX() - 3, h.getY(), h.getX() + 3, h.getY()));
            g.draw(new Line2D.Double(h.getX(), h.getY() - 3, h.getX(), h.getY() + 3));
        }
        // what the doctor sees: a triangle at the bottom left, red for an error, amber for a warning
        final String mark = marks.get(c.id);
        if (mark != null) {
            final double mx = b.getX() - 4;
            final double my = b.getMaxY() + 4;
            final Path2D tri = new Path2D.Double();
            tri.moveTo(mx, my);
            tri.lineTo(mx + 16, my);
            tri.lineTo(mx + 8, my - 14);
            tri.closePath();
            g.setColor("error".equals(mark) ? CreoLook.error() : new Color(0xE0A100));
            g.fill(tri);
            g.setColor(Color.WHITE);
            g.setFont(CreoLook.ui(10f, true));
            g.drawString("!", (float) (mx + 6.5), (float) (my - 2.5));
        }
        // what the last run said
        if (c.error != null) {
            g.setColor(CreoLook.error());
            g.fill(new Ellipse2D.Double(b.getX() - 6, b.getY() - 6, 16, 16));
            g.setColor(Color.WHITE);
            g.setFont(CreoLook.ui(11f, true));
            g.drawString("!", (float) (b.getX() - 0.5), (float) (b.getY() + 6));
        } else if (c.summary != null && !c.summary.isEmpty()) {
            chip(g, c.summary, b.getX() + 6, b.getY() - 10, CreoLook.good());
        }
        if (lit != null) {
            chip(g, "✎ from :scode", b.getMaxX() - 86, b.getMaxY() + 10, FROM_CODE);
        }
    }

    private void chip(Graphics2D g, String text, double x, double y, Color color) {
        g.setFont(CreoLook.ui(9.5f, true));
        final String t = text.length() > 48 ? text.substring(0, 47) + "…" : text;
        final double w = CreoLook.width(g, t) + 10;
        final RoundRectangle2D r = new RoundRectangle2D.Double(x, y - 7, w, 15, 8, 8);
        g.setColor(CreoLook.chip());
        g.fill(r);
        g.setColor(color);
        g.setStroke(new BasicStroke(1.1f));
        g.draw(r);
        CreoLook.drawString(g, t, (float) (x + 5), (float) (y + 4));
    }

    String reach(Cell c) {
        final Kind k = kindOf(c);
        if (k == null) {
            return "";
        }
        if (k.custom()) {
            final boolean has = !c.code(language, "event").isBlank() || !c.code(language, "setup").isBlank() || !c.code(language, "end").isBlank();
            if (has) {
                return "native";
            }
            final boolean py = !c.code("python", "event").isBlank() || !c.code("python", "setup").isBlank();
            return "julia".equals(language) && py ? "gateway" : "";
        }
        final String r = k.reach(language);
        return switch (r) {
            case "native" -> "native";
            case "gateway" -> "gateway";
            case "gateway, C++ library" -> "gateway and C++ library";
            case "C++ library" -> "C++ library";
            default -> r;
        };
    }

    String languageName() {
        return switch (language) {
            case "cpp" -> "C++";
            case "python" -> "Python";
            default -> "Julia";
        };
    }

    private static String clip(Graphics2D g, String s, double width) {
        final FontMetrics fm = g.getFontMetrics();
        if (fm.stringWidth(s) <= width) {
            return s;
        }
        String t = s;
        while (t.length() > 1 && fm.stringWidth(t + "…") > width) {
            t = t.substring(0, t.length() - 1);
        }
        return t + "…";
    }

    private void paintTools(Graphics2D g) {
        final int n = tools.size();
        final int x0 = getWidth() / 2 - (n * 30) / 2;
        final RoundRectangle2D bar = new RoundRectangle2D.Double(x0 - 6, 8, n * 30 + 12, 32, 12, 12);
        g.setColor(CreoLook.dark ? new Color(40, 43, 48, 220) : new Color(255, 255, 255, 215));
        g.fill(bar);
        g.setColor(CreoLook.line());
        g.setStroke(new BasicStroke(1f));
        g.draw(bar);
        for (int i = 0; i < n; i++) {
            final BooleanSupplier on = tools.get(i).on();
            if (on != null && on.getAsBoolean()) {
                g.setColor(CreoLook.tint(CreoLook.accent(), 0.16f));
                g.fill(new RoundRectangle2D.Double(x0 + 30 * i + 1, 11, 28, 26, 7, 7));
            }
            if (i == hoverTool) {
                g.setColor(CreoLook.tint(CreoLook.preselected(), 0.22f));
                g.fill(new RoundRectangle2D.Double(x0 + 30 * i + 1, 11, 28, 26, 7, 7));
            }
            final Icon icon = CreoLook.icon(tools.get(i).icon(), 20);
            icon.paintIcon(this, g, x0 + 30 * i + 5, 14);
        }
    }

    @Override
    public String getToolTipText(MouseEvent e) {
        final int t = toolAt(e.getPoint());
        if (t >= 0) {
            return tools.get(t).tip();
        }
        final Point2D w = toWorld(e.getX(), e.getY());
        final int gi = ghostAt(w);
        if (gi >= 0) {
            final GraphSense.Ghost x = ghosts.get(gi);
            final StringBuilder s = new StringBuilder("<html><b>").append(esc(ghostTitle(gi))).append("</b> &nbsp; <i>")
                .append(Math.round(100 * x.p())).append(" % likely</i><br>");
            for (String why : x.why()) {
                s.append("· ").append(esc(why)).append("<br>");
            }
            return s.append("<i>a click adds it").append(gi == ghostFocus ? ", or Tab" : "").append("</i></html>").toString();
        }
        final Object[] p = portAt(w);
        if (p != null) {
            final Cell c = (Cell) p[0];
            final String name = (String) p[1];
            final boolean out = (Boolean) p[2];
            final PortInfo info = (out ? outputs(c) : inputs(c)).stream().filter(x -> x.name().equals(name)).findFirst().orElse(null);
            if (info != null) {
                return "<html><b>" + (out ? "output " : "input ") + name + "</b> : " + info.type() + (info.optional() ? " (optional)" : "")
                    + "<br>" + catalog.typeDocs.getOrDefault(info.type(), "") + "<br><i>" + (out ? "pull an arrow from it to an input" : "") + "</i></html>";
            }
        }
        final Cell c = cellAt(w);
        if (c != null) {
            final Kind k = kindOf(c);
            final StringBuilder s = new StringBuilder("<html><b>").append(esc(c.title)).append("</b> &nbsp;<i>")
                .append(k == null ? c.kind : esc(k.title())).append(" · ").append(catalog.roleTitles.getOrDefault(roleOf(c), roleOf(c)))
                .append(" (").append(catalog.shapeOf(roleOf(c))).append(")</i><br>");
            if (k != null) {
                s.append(esc(k.doc())).append("<br>");
                for (String l : GraphModel.LANGUAGES) {
                    final String r = k.custom() ? "written by you" : k.reach(l);
                    s.append(l.equals("cpp") ? "C++" : l.equals("python") ? "Python" : "Julia").append(" : ")
                        .append(r.isEmpty() ? "<font color='#D93636'>not reached here</font>" : esc(r)).append(" &nbsp; ");
                }
            }
            if (c.error != null) {
                s.append("<br><font color='#D93636'><b>").append(esc(c.error)).append("</b></font>");
            } else if (c.summary != null) {
                s.append("<br><font color='#2E9E44'>").append(esc(c.summary)).append("</font>");
            }
            final java.awt.Font tip = javax.swing.UIManager.getFont("ToolTip.font");
            return CreoLook.symbols(s.append("</html>").toString(), tip == null ? CreoLook.ui(12f, false) : tip);
        }
        final Wire x = wireAt(w);
        if (x != null) {
            return "<html><b>" + esc(catalog.functionTitles.getOrDefault(x.function, x.function)) + "</b> : " + esc(x.from) + " → " + esc(x.to)
                + (x.condition == null || x.condition.isBlank() ? "" : "<br>condition: <code>" + esc(x.condition) + "</code>") + "</html>";
        }
        return null;
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The mouse
    // ------------------------------------------------------------------------------------------------------------------

    private final class Mouse extends MouseAdapter {
        @Override
        public void mousePressed(MouseEvent e) {
            requestFocusInWindow();
            final Point2D w = toWorld(e.getX(), e.getY());
            pressWorld = w;
            if (SwingUtilities.isMiddleMouseButton(e) || (SwingUtilities.isLeftMouseButton(e) && e.isAltDown())) {
                panStart = e.getPoint();
                panX0 = panX;
                panY0 = panY;
                setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                return;
            }
            if (SwingUtilities.isRightMouseButton(e)) {
                popup(e, w);
                return;
            }
            final int t = toolAt(e.getPoint());
            if (t >= 0) {
                tools.get(t).action().run();
                return;
            }
            final int gi = ghostAt(w);
            if (gi >= 0 && SwingUtilities.isLeftMouseButton(e)) {
                takeGhost(gi);
                return;
            }
            final Cell h = handleAt(w);
            if (h != null) {
                linkFrom = h;
                linkPort = null;
                linkFunction = "data".equals(function) || "foreach".equals(function) ? "then" : function;
                linkTo = w;
                return;
            }
            final Object[] p = portAt(w);
            if (p != null && (Boolean) p[2]) {
                linkFrom = (Cell) p[0];
                linkPort = (String) p[1];
                linkFunction = "foreach".equals(function) ? "foreach" : "data";
                linkTo = w;
                return;
            }
            final Cell c = cellAt(w);
            if (c != null) {
                if (e.isShiftDown() || (e.getModifiersEx() & InputEvent.CTRL_DOWN_MASK) != 0) {
                    if (!selection.remove(c)) {
                        selection.add(c);
                    }
                } else if (!selection.contains(c)) {
                    selection.clear();
                    selection.add(c);
                }
                selectedWire = null;
                moving = new LinkedHashMap<>();
                for (Cell s : selection) {
                    moving.put(s, new Point2D.Double(s.x, s.y));
                }
                moved = false;
                listener.selectionChanged();
                if (e.getClickCount() == 2) {
                    if (FeynCell.is(c)) {
                        moving = null;              // a cell of diagrams opens in the Feynman studio
                        listener.editFeynman(c);
                    } else {
                        listener.openProperties();
                    }
                }
                repaint();
                return;
            }
            final Wire x = wireAt(w);
            if (x != null) {
                select(x);
                return;
            }
            if (e.getClickCount() == 2) {
                rubber = null;
                rubberStart = null;
                listener.quickAdd(e.getPoint(), w, null, null, "");
                return;
            }
            if (!e.isShiftDown()) {
                selection.clear();
                selectedWire = null;
                listener.selectionChanged();
            }
            rubberStart = w;
            rubber = new Rectangle2D.Double(w.getX(), w.getY(), 0, 0);
            repaint();
        }

        @Override
        public void mouseDragged(MouseEvent e) {
            final Point2D w = toWorld(e.getX(), e.getY());
            if (panStart != null) {
                panX = panX0 + e.getX() - panStart.x;
                panY = panY0 + e.getY() - panStart.y;
                repaint();
                return;
            }
            if (linkFrom != null) {
                linkTo = w;
                hoverAt(e);
                repaint();
                return;
            }
            if (moving != null && pressWorld != null) {
                if (!moved) {
                    model.remember();
                    moved = true;
                }
                final double dx = w.getX() - pressWorld.getX();
                final double dy = w.getY() - pressWorld.getY();
                for (Map.Entry<Cell, Point2D> m : moving.entrySet()) {
                    m.getKey().x = Math.round((m.getValue().getX() + dx) / 10) * 10.0;
                    m.getKey().y = Math.round((m.getValue().getY() + dy) / 10) * 10.0;
                }
                repaint();
                return;
            }
            if (rubberStart != null) {
                rubber = new Rectangle2D.Double(Math.min(rubberStart.getX(), w.getX()), Math.min(rubberStart.getY(), w.getY()),
                    Math.abs(w.getX() - rubberStart.getX()), Math.abs(w.getY() - rubberStart.getY()));
                repaint();
            }
        }

        @Override
        public void mouseReleased(MouseEvent e) {
            final Point2D w = toWorld(e.getX(), e.getY());
            if (panStart != null) {
                panStart = null;
                setCursor(Cursor.getDefaultCursor());
                return;
            }
            if (linkFrom != null) {
                final Object[] p = portAt(w);
                final Cell target = p != null ? (Cell) p[0] : cellAt(w);
                String why = null;
                if (target != null) {
                    if (linkPort != null) {
                        why = connect(linkFrom, linkPort, linkFunction, target, p != null && !(Boolean) p[2] ? (String) p[1] : null);
                    } else {
                        why = connect(linkFrom, null, linkFunction, target, null);
                    }
                }
                if (why != null) {
                    listener.say("No arrow: " + why, true);
                }
                final Cell from = linkFrom;
                final String port = linkPort;
                linkFrom = null;
                linkTo = null;
                repaint();
                if (target == null && port != null) {
                    listener.quickAdd(e.getPoint(), w, from, port, "");
                }
                return;
            }
            if (moving != null) {
                if (moved) {
                    listener.modelChanged();
                }
                moving = null;
            }
            if (rubber != null) {
                for (Cell c : model.cells) {
                    if (rubber.intersects(bounds(c))) {
                        selection.add(c);
                    }
                }
                rubber = null;
                rubberStart = null;
                listener.selectionChanged();
                repaint();
            }
        }

        @Override
        public void mouseMoved(MouseEvent e) {
            hoverAt(e);
        }

        @Override
        public void mouseExited(MouseEvent e) {
            hover = null;
            hoverWire = null;
            hoverTool = -1;
            repaint();
        }

        @Override
        public void mouseWheelMoved(MouseWheelEvent e) {
            zoomAt(Math.pow(1.12, -e.getPreciseWheelRotation()), e.getX(), e.getY());
        }

        private void hoverAt(MouseEvent e) {
            mouse = e.getPoint();
            final Point2D w = toWorld(e.getX(), e.getY());
            hoverTool = toolAt(e.getPoint());
            final Object[] p = portAt(w);
            hoverPort = p == null ? null : (String) p[1];
            hoverPortOut = p != null && (Boolean) p[2];
            final Cell h = handleAt(w);
            hoverHandle = h != null;
            hover = p != null ? (Cell) p[0] : h != null ? h : cellAt(w);
            hoverWire = hover == null ? wireAt(w) : null;
            final int was = hoverGhost;
            hoverGhost = hover == null ? ghostAt(w) : -1;
            if (hoverGhost >= 0) {
                ghostFocus = hoverGhost;
            }
            final int cursor = p != null || hoverHandle ? Cursor.CROSSHAIR_CURSOR
                : hover != null || hoverGhost >= 0 ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR;
            if (getCursor().getType() != cursor) {          // set only when it changes: no flicker
                setCursor(Cursor.getPredefinedCursor(cursor));
            }
            if (was != hoverGhost) {
                repaint();
            }
            repaint();
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The menu of the right button
    // ------------------------------------------------------------------------------------------------------------------

    transient Consumer<String> onKindRequest = k -> addKind(k);

    private void popup(MouseEvent e, Point2D w) {
        final JPopupMenu menu = new JPopupMenu();
        final Cell c = cellAt(w);
        final Wire x = c == null ? wireAt(w) : null;
        if (c != null) {
            if (!selection.contains(c)) {
                select(c);
            }
            item(menu, "Properties", listener::openProperties);
            if (FeynCell.is(c)) {
                item(menu, "Feynman diagrams... (the studio)", () -> listener.editFeynman(c));
            }
            item(menu, "Duplicate", this::duplicateSelection);
            item(menu, "Delete", this::deleteSelection);
        } else if (x != null) {
            select(x);
            final JMenu fn = new JMenu("Arrow function");
            for (String f : List.of("data", "if", "elif", "else", "foreach", "then", "onerror")) {
                final JMenuItem it = new JMenuItem(catalog.functionTitles.getOrDefault(f, f), CreoLook.arrowIcon(catalog.functionColor(f), "then".equals(f), 16));
                it.addActionListener(a -> {
                    model.remember();
                    x.function = f;
                    if (("if".equals(f) || "elif".equals(f)) && (x.condition == null || x.condition.isBlank())) {
                        x.condition = "a > 0";
                    }
                    listener.modelChanged();
                    listener.selectionChanged();
                    repaint();
                });
                fn.add(it);
            }
            menu.add(fn);
            item(menu, "Delete the arrow", this::deleteSelection);
            final Map<String, Object> probe = probeOf(x);
            if (probe != null) {
                final Cell from = model.cell(x.fromCell());
                final com.sphere.core.hepstats.Sample s = probeSample((from == null ? x.fromCell() : from.title) + " · "
                    + x.fromPort(), probe);
                if (s != null) {
                    menu.addSeparator();
                    menu.add(com.sphere.core.hepstats.ui.HepstatsMenu.menu(com.sphere.core.hepstats.HepstatsSettings.Context.SNN,
                        () -> s));
                }
            }
        } else {
            final JMenu add = new JMenu("Add a cell");
            final Map<String, JMenu> families = new LinkedHashMap<>();
            for (Kind k : catalog.kinds.values()) {
                final JMenu fam = families.computeIfAbsent(k.family(), f -> {
                    final JMenu m = new JMenu(f);
                    add.add(m);
                    return m;
                });
                final JMenuItem it = new JMenuItem(k.title(), CreoLook.shapeIcon(catalog.shapeOf(k.role()), CreoLook.family(k.family()), 18));
                it.addActionListener(a -> add(make(k.kind(), w.getX(), w.getY())));
                fam.add(it);
            }
            menu.add(add);
            item(menu, "Fit the view", this::fit);
        }
        menu.show(this, e.getX(), e.getY());
    }

    private static void item(JPopupMenu menu, String text, Runnable r) {
        final JMenuItem it = new JMenuItem(text);
        it.addActionListener(a -> r.run());
        menu.add(it);
    }

    static Font font() {
        return CreoLook.ui(12f, false);
    }
}
