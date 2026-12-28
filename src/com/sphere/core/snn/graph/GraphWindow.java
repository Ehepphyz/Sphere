package com.sphere.core.snn.graph;

import com.sphere.core.commands.components.editor.CodeTextPane;
import com.sphere.core.commands.components.editor.LanguageSpec;
import com.sphere.core.commands.components.editor.SyntaxHighlighter;
import com.sphere.core.commands.components.rootview.Json;
import com.sphere.core.ml.MlLink;
import com.sphere.core.snn.Snn;
import com.sphere.core.snn.graph.GraphCatalog.Kind;
import com.sphere.core.snn.graph.GraphCatalog.Module;
import com.sphere.core.snn.graph.GraphCatalog.ParamInfo;
import com.sphere.core.snn.graph.GraphCatalog.PortInfo;
import com.sphere.core.snn.graph.GraphModel.Cell;
import com.sphere.core.snn.graph.GraphModel.Wire;
import com.sphere.utils.JsonObject;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.ButtonModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButton;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.JTree;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.border.Border;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.geom.Point2D;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The Sphere Neural Network drawn, in a window after PTC Creo's: a ribbon (File, Cells, Modules, Arrows, Program,
 * View), the model tree on the left, the graphics area in the middle, the properties of what is selected on the right
 * and the message area below. A graph is written as a C++, Python or Julia program by the network's cortex
 * (sphere_snn_graph.py) and run where its modules are; its errors come back to their cells, its results onto them,
 * and the three languages can be held to each other bin for bin. ':snn' opens it. It takes Sphere's theme, dark or
 * light, and keeps its own look when Sphere's theme changes.
 */
public final class GraphWindow extends JFrame implements GraphCanvas.Listener {
    private static final long serialVersionUID = 1L;

    private static GraphWindow current;

    /** Opens the window, on a graph or on the last one (an example the first time). */
    public static void open(Path file) {
        SwingUtilities.invokeLater(() -> {
            if (current != null && current.isDisplayable()) {
                current.toFront();
                current.setState(JFrame.NORMAL);
                if (file != null) {
                    current.load(file);
                }
                return;
            }
            current = new GraphWindow(file);
            current.setVisible(true);
        });
    }

    private static final String LOG_KIND = "sphere.kind";
    private static final String[][] FUNCTIONS = {
        {"data", "Data", "A value from an output to an input"},
        {"if", "If", "From a decision: the branch taken when its condition holds"},
        {"elif", "Else if", "From a decision: taken when the branches before fail and its own condition holds"},
        {"else", "Else", "From a decision: taken when no branch before held"},
        {"foreach", "For each", "From a collection: the cell runs once per element"},
        {"then", "Then", "Order alone: the cell runs after the one the arrow leaves"},
        {"onerror", "On error", "The cell runs when the one the arrow leaves fails, and the events go on"}};
    private static final String[][] SHAPES = {
        {"hexagon", "prepare", "Prepare: once, before the events (a PDF set, a parameter, a geometry)"},
        {"stadium", "source", "Source: starts each event (Pythia8, a particle gun)"},
        {"rectangle", "process", "Process: computed at each event (jets, a selection, your code)"},
        {"doublebar", "module", "Module: a library's own process (a Geant4 simulation)"},
        {"diamond", "decision", "Decision: if / else if / else"},
        {"parallelogram", "output", "Output: shown as the events go"},
        {"cylinder", "store", "Store: written as the events go (HepMC3, a ROOT tree)"},
        {"document", "result", "Result: gathered and written at the end (a histogram, statistics)"},
        {"octagon", "stop", "Stop: the event goes no further"}};

    private final GraphCanvas canvas = new GraphCanvas(this);
    /** The program in SphereCoder (:scode), one with the graph both ways. */
    private final transient GraphCodeLink link = new GraphCodeLink(this);

    GraphCanvas canvas() {
        return canvas;
    }

    // ---- the graph cortex kept running, one per platform: programs written and read back in hundredths of a second
    private final transient Map<String, GraphServer> servers = new java.util.concurrent.ConcurrentHashMap<>();

    /** What a program written off Swing's thread needs, taken on it: the language, where it runs, the graph as held. */
    record ProgramAsk(String lang, String distro, String path, String graph) {
    }

    /** Taken on Swing's thread: the graph as the window holds it now (saved or not), where its program is written. */
    ProgramAsk programAsk(String lang) {
        final String distro = sideFor(lang);
        return new ProgramAsk(lang, distro, pathFor(distro), canvas.model.toJson());
    }

    /**
     * A request to the cortex kept running on the platform asked: its answer's JSON, or null when that cortex cannot
     * answer (the caller then starts a cortex for the request, from the graph saved on disk).
     */
    String served(String cmd, ProgramAsk a, String text) {
        final StringBuilder r = new StringBuilder("{\"cmd\":").append(GraphServer.quoted(cmd)).append(",\"lang\":")
            .append(GraphServer.quoted(a.lang())).append(",\"path\":").append(GraphServer.quoted(a.path())).append(",\"graph\":")
            .append(a.graph());
        if (text != null) {
            r.append(",\"text\":").append(GraphServer.quoted(text));
        }
        r.append('}');
        final GraphServer server = servers.computeIfAbsent(a.distro() == null ? "" : a.distro(), k -> new GraphServer(a.distro()));
        if (!server.ready()) {
            server.warm();           // warmed meanwhile; this request goes the way it always went
            return null;
        }
        try {
            return server.ask(r.toString(), 60_000);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** A request that carries no graph (the catalog, a ping) to the cortex kept running on a platform; null when it cannot. */
    String servedPlain(String cmd, String distro) {
        final GraphServer server = servers.computeIfAbsent(distro == null ? "" : distro, k -> new GraphServer(distro));
        if (!server.ready()) {
            server.warm();
            return null;
        }
        try {
            return server.ask("{\"cmd\":" + GraphServer.quoted(cmd) + "}", 600_000);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** A graph's program as JSON: from the cortex kept running, else from one started for it (the graph saved on disk). */
    String programJson(ProgramAsk a) throws IOException {
        final String got = served("generate", a, null);
        return got != null ? got : cortexJson(List.of("graph", "generate", a.path(), "--lang", a.lang()), a.distro(), 300, line -> { });
    }

    String language() {
        return language;
    }

    void statusChanged() {
        updateStatus();
    }
    private transient GraphCatalog catalog = GraphCatalog.fallback();
    private final JPanel ribbonCards = new JPanel(new CardLayout());
    private final JPanel ribbonTabs = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final transient Map<String, JLabel> tabs = new LinkedHashMap<>();
    private final transient Map<String, JPanel> ribbonPages = new LinkedHashMap<>();
    private String page = "cells";
    private final DefaultMutableTreeNode treeRoot = new DefaultMutableTreeNode("graph");
    private final DefaultTreeModel treeModel = new DefaultTreeModel(treeRoot);
    private final JTree tree = new JTree(treeModel) {
        @Override
        protected void paintComponent(Graphics g) {
            g.setColor(getBackground());     // Nimbus paints a tree with its own color: this one is the window's
            g.fillRect(0, 0, getWidth(), getHeight());
            super.paintComponent(g);
        }
    };
    private Props properties = new Props();          // the side panel, or a Properties window being built
    private final Props sideProperties = properties;
    private int sideBuiltWidth = -1;                  // the column's width when it was built last
    private boolean sidePending;                      // a build asked for while a field of the column had the keys
    /** The keyboard has left the column: what was asked for meanwhile is built now. */
    private final transient PropertyChangeListener focusWatch = e -> {
        if (sidePending && !typingInSide()) {
            SwingUtilities.invokeLater(() -> {
                if (sidePending) {
                    showProperties();
                }
            });
        }
    };
    private int noteWidthFor;                         // a Properties window's width while it is built
    private final JScrollPane propScroll = new JScrollPane(properties, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    private final JTextPane log = new JTextPane();
    private final JLabel status = new JLabel(" ");
    private final JLabel statusRight = new JLabel(" ");
    private final transient ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "sphere-snn-graph");
        t.setDaemon(true);
        return t;
    });
    private transient volatile Process running;
    private volatile boolean busy;
    private String language = "cpp";
    private final transient Map<String, Flat> languageButtons = new LinkedHashMap<>();
    private final transient Map<String, Flat> functionButtons = new LinkedHashMap<>();
    private boolean refreshing;
    private JSpinner eventsSpinner;
    private JSpinner seedSpinner;
    private final Timer reflow = new Timer(150, e -> showProperties());
    private final JTextField ask = QuickAdd.hinted("Ask the network: a cell, a module, a command, or a whole sentence   (Ctrl+K)");
    private transient List<GraphDoctor.Problem> problems = List.of();
    private transient GraphPlanner.Built lastBuild;

    /** Graphs to start from, said in words: a click builds them, and shows how a sentence is read. */
    private static final String[][] RECIPES = {
        {"Jets at 13 TeV", "pythia8 13 TeV, anti-kt jets R=0.4 above 30 GeV, histogram of the leading jet pt and eta, number of jets, 300 events"},
        {"Electron shower", "10 GeV electrons in a PbWO4 calorimeter, histogram of the energy deposited, statistics of the fraction, 100 events"},
        {"Charged multiplicity", "minimum bias collisions at 13 TeV, charged particles with |eta| < 2.5 and pt > 0.5, histogram of the number of "
            + "particles and their eta, 200 events"},
        {"Top pairs, a cut", "top quark pairs at 13 TeV, anti-kt jets R=0.4, histogram of each jet pt, only events with at least 4 jets, 200 events"},
        {"Z events to HepMC3", "Z bosons at 13.6 TeV, histogram of the leading jet pt, write events to hepmc, 200 events"},
        {"Pions in iron", "50 GeV pions in an iron calorimeter 60 cm deep, histogram of the energy deposited in 40 bins, 100 events"}};

    static {          // the recipes are graphs the network learns what follows what from (GraphSense)
        final List<String> said = new ArrayList<>();
        for (String[] r : RECIPES) {
            said.add(r[1]);
        }
        GraphSense.recipes = List.copyOf(said);
    }
    private boolean restylePending;
    private final transient PropertyChangeListener themeListener = e -> themeChanged();

    private GraphWindow(Path file) {
        super("Sphere Neural Network");
        CreoLook.dark = sphereDark();
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setSize(1500, 920);
        setMinimumSize(new Dimension(1000, 620));
        setLocationRelativeTo(null);
        setIconImage(iconImage());
        final JPanel root = new JPanel(new BorderLayout());
        root.add(header(), BorderLayout.NORTH);
        final JScrollPane treeScroll = new JScrollPane(tree);
        treeScroll.setBorder(BorderFactory.createEmptyBorder());
        final JPanel left = titled("Model Tree", treeScroll);
        propScroll.setBorder(BorderFactory.createEmptyBorder());
        propScroll.getVerticalScrollBar().setUnitIncrement(18);
        reflow.setRepeats(false);
        propScroll.getViewport().addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (Math.abs(sideWidth() - sideBuiltWidth) > 4) {     // a scroll bar shown or hidden changes nothing
                    reflow.restart();
                }
            }
        });
        final JPanel right = titled("Properties", propScroll);
        right.setPreferredSize(new Dimension(350, 100));
        final JSplitPane middle = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, canvas, right);
        middle.setResizeWeight(1);
        middle.setDividerSize(5);
        middle.setBorder(null);
        final JSplitPane body = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, middle);
        body.setDividerLocation(240);
        body.setDividerSize(5);
        body.setBorder(null);
        log.setEditable(false);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        final JScrollPane logScroll = new JScrollPane(log);
        logScroll.setPreferredSize(new Dimension(100, 96));
        logScroll.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, CreoLook.line()));
        final JSplitPane vertical = new JSplitPane(JSplitPane.VERTICAL_SPLIT, body, logScroll);
        vertical.setResizeWeight(1);
        vertical.setDividerSize(5);
        vertical.setBorder(null);
        root.add(vertical, BorderLayout.CENTER);
        final JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createEmptyBorder(3, 10, 3, 10));
        status.setFont(CreoLook.ui(11.5f, false));
        statusRight.setFont(CreoLook.ui(11.5f, false));
        bar.add(status, BorderLayout.CENTER);
        bar.add(statusRight, BorderLayout.EAST);
        root.add(bar, BorderLayout.SOUTH);
        setContentPane(root);
        SwingUtilities.invokeLater(() -> middle.setDividerLocation(Math.max(300, middle.getWidth() - 350)));
        tree.setRootVisible(true);
        tree.setOpaque(false);
        tree.setRowHeight(20);
        tree.setCellRenderer(new TreeRenderer());
        tree.addTreeSelectionListener(e -> {
            if (refreshing) {
                return;
            }
            final TreePath p = e.getPath();
            if (p != null && p.getLastPathComponent() instanceof DefaultMutableTreeNode n) {
                if (n.getUserObject() instanceof Cell c) {
                    canvas.select(c);
                    canvas.center(c);
                } else if (n.getUserObject() instanceof Wire w) {
                    canvas.select(w);
                }
            }
        });
        keys();
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().addPropertyChangeListener("permanentFocusOwner", focusWatch);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                close();
            }
        });
        UIManager.getDefaults().addPropertyChangeListener(themeListener);
        QuickAdd.attach(ask, this, q -> suggestions(q, null, selectedCell(), null));
        restyle();
        say("Reading the cells of the network on this machine (what is installed for C++, Python and Julia)...", false);
        loadCatalog();
        if (file != null && Files.isRegularFile(file)) {
            load(file);
        } else {
            openLastOrExample();
        }
    }

    private static java.awt.Image iconImage() {
        final java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(32, 32, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        final Graphics2D g = img.createGraphics();
        CreoLook.shapeIcon("hexagon", new Color(0x2C7BD6), 32).paintIcon(null, g, 0, 0);
        g.dispose();
        return img;
    }

    /** Whether Sphere is in its dark theme (it is unless told otherwise). */
    private static boolean sphereDark() {
        try {
            return com.sphere.theme.ThemeManager.getCurrentPalette() == com.sphere.theme.ThemePaletteDark.INSTANCE;
        } catch (RuntimeException | LinkageError e) {
            return CreoLook.dark;
        }
    }

    /** Sphere's theme changed (it restyles every window): the window takes the new one and its own look back. */
    private void themeChanged() {
        if (restylePending) {
            return;
        }
        restylePending = true;
        SwingUtilities.invokeLater(() -> {
            restylePending = false;
            if (isDisplayable()) {
                CreoLook.dark = sphereDark();
                restyle();
            }
        });
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The ribbon
    // ------------------------------------------------------------------------------------------------------------------

    /** A button of the ribbon, the same under every look and feel: flat, cyan under the mouse, held when on. */
    static final class Flat extends JButton {
        private static final long serialVersionUID = 1L;

        boolean on;
        private boolean fixed;

        Flat(String text, Icon icon) {
            super(text, icon);
            setRolloverEnabled(true);
            setFocusPainted(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(3, 5, 3, 5));
        }

        /** Its border from now on is its own: a theme that restyles every button leaves it as it is. */
        Flat fix() {
            fixed = true;
            return this;
        }

        @Override
        public void setBorder(Border border) {
            if (!fixed) {
                super.setBorder(border);
            }
        }

        @Override
        public void updateUI() {
            setUI(new BasicButtonUI() {
                @Override
                protected void paintText(Graphics g, JComponent c, Rectangle r, String text) {
                    if (c.isEnabled()) {
                        super.paintText(g, c, r, text);
                        return;
                    }
                    // a command that cannot run now: its name flat and gray, as Creo greys it (Swing's own is embossed)
                    g.setColor(CreoLook.disabled());
                    javax.swing.plaf.basic.BasicGraphicsUtils.drawString(c, (Graphics2D) g, text, r.x,
                        r.y + c.getFontMetrics(c.getFont()).getAscent());
                }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            final ButtonModel m = getModel();
            final float a = on ? 0.30f : m.isPressed() && m.isArmed() ? 0.42f : m.isRollover() && isEnabled() ? 0.16f : 0f;
            if (a > 0) {
                final Graphics2D g2 = (Graphics2D) g.create();
                CreoLook.smooth(g2);
                g2.setColor(CreoLook.tint(CreoLook.preselected(), a));
                g2.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, 7, 7);
                if (on) {
                    g2.setColor(CreoLook.tint(CreoLook.preselected(), 0.9f));
                    g2.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 7, 7);
                }
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    private JComponent header() {
        final JPanel head = new JPanel(new BorderLayout());
        final JPanel quick = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        quick.add(tiny("new", "New graph (Ctrl+N)", this::newGraph));
        quick.add(tiny("open", "Open a graph (Ctrl+O)", this::openDialog));
        quick.add(tiny("save", "Save (Ctrl+S)", this::save));
        quick.add(tiny("undo", "Undo (Ctrl+Z)", this::undo));
        quick.add(tiny("redo", "Redo (Ctrl+Y)", this::redo));
        quick.add(Box.createHorizontalStrut(12));
        quick.add(tiny("run", "Run (F5)", () -> run(language, null)));
        final JLabel brand = new JLabel("  Sphere Neural Network");
        brand.setFont(CreoLook.ui(12f, true));
        quick.add(brand);
        final JPanel top = new JPanel(new BorderLayout());
        top.add(quick, BorderLayout.CENTER);
        final JPanel askBox = new JPanel(new BorderLayout(6, 0));
        askBox.setBorder(BorderFactory.createEmptyBorder(3, 4, 3, 10));
        askBox.add(new JLabel(CreoLook.icon("spark", 18)), BorderLayout.WEST);
        ask.setFont(CreoLook.ui(12f, false));
        ask.setPreferredSize(new Dimension(470, 27));
        askBox.add(ask, BorderLayout.CENTER);
        top.add(askBox, BorderLayout.EAST);
        head.add(top, BorderLayout.NORTH);
        tab("File", "graph", true);
        tab("Cells", "cells", false);
        tab("Assistant", "assist", false);
        tab("Modules", "modules", false);
        tab("Arrows", "arrows", false);
        tab("Program", "program", false);
        tab("Feynman", "feynman", false);
        tab("View", "view", false);
        head.add(ribbonTabs, BorderLayout.CENTER);
        ribbonCards.setPreferredSize(new Dimension(100, 104));
        head.add(ribbonCards, BorderLayout.SOUTH);
        pageGraph();
        pageCells();
        pageAssist();
        pageModules();
        pageArrows();
        pageProgram();
        pageFeynman();
        pageView();
        select("cells");
        return head;
    }

    /** A tab of the ribbon: a label sized for its bold title, so that choosing it moves no other. */
    private void tab(String title, String name, boolean file) {
        final JLabel t = new JLabel(title, SwingConstants.CENTER);
        final FontMetrics fm = t.getFontMetrics(CreoLook.ui(12f, true));
        t.setPreferredSize(new Dimension(fm.stringWidth(title) + 34, fm.getHeight() + 10));
        t.putClientProperty("page", name);
        t.putClientProperty("file", file);
        t.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                select(name);
            }

            @Override
            public void mouseEntered(MouseEvent e) {
                if (!file && !name.equals(page)) {
                    t.setForeground(CreoLook.accent());
                }
            }

            @Override
            public void mouseExited(MouseEvent e) {
                styleTab(t);
            }
        });
        tabs.put(name, t);
        ribbonTabs.add(t);
        styleTab(t);
    }

    private void styleTab(JLabel t) {
        final boolean on = String.valueOf(t.getClientProperty("page")).equals(page);
        t.setFont(CreoLook.ui(12f, on));
        if (Boolean.TRUE.equals(t.getClientProperty("file"))) {
            t.setOpaque(true);
            t.setBackground(on ? CreoLook.fileTab().darker() : CreoLook.fileTab());
            t.setForeground(Color.WHITE);
        } else {
            t.setOpaque(on);
            t.setBackground(CreoLook.ribbon());
            t.setForeground(CreoLook.text());
        }
    }

    private void select(String name) {
        page = name;
        ((CardLayout) ribbonCards.getLayout()).show(ribbonCards, name);
        for (JLabel t : tabs.values()) {
            styleTab(t);
        }
        ribbonTabs.repaint();
    }

    /** A page of the ribbon; one wider than the window scrolls sideways. */
    private JPanel pageOf(String name) {
        final JPanel have = ribbonPages.get(name);
        if (have != null) {
            have.removeAll();
            return have;
        }
        final JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        ribbonPages.put(name, p);
        final JScrollPane sp = new JScrollPane(p, JScrollPane.VERTICAL_SCROLLBAR_NEVER, JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.getHorizontalScrollBar().setPreferredSize(new Dimension(0, 8));
        sp.getHorizontalScrollBar().setUnitIncrement(24);
        ribbonCards.add(sp, name);
        return p;
    }

    private JPanel group(String title, JComponent... items) {
        final JPanel g = new JPanel(new BorderLayout());
        g.setOpaque(false);
        final JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        row.setOpaque(false);
        for (JComponent c : items) {
            row.add(c);
        }
        g.add(row, BorderLayout.CENTER);
        final JLabel label = new JLabel(title, SwingConstants.CENTER);
        label.setFont(CreoLook.ui(10.5f, false));
        label.putClientProperty("tone", "dim");
        g.add(label, BorderLayout.SOUTH);
        g.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, CreoLook.line()),
            BorderFactory.createEmptyBorder(2, 5, 2, 5)));
        g.putClientProperty("group", Boolean.TRUE);
        return g;
    }

    /** Small buttons in columns of three, as Creo stacks its secondary commands. */
    private static JPanel stack(List<? extends JComponent> items) {
        final JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        final GridBagConstraints c = new GridBagConstraints();
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(0, 0, 1, 3);
        for (int i = 0; i < items.size(); i++) {
            c.gridx = i / 3;
            c.gridy = i % 3;
            p.add(items.get(i), c);
        }
        return p;
    }

    /**
     * A large button: its icon above, its name below on one line -- plain text, never HTML (whose look any style sheet
     * of the application could change).
     */
    private Flat big(String text, Icon icon, String tip, Runnable action) {
        final Font font = CreoLook.ui(11f, false);
        final Flat b = new Flat(text, icon);
        b.setVerticalTextPosition(SwingConstants.BOTTOM);
        b.setHorizontalTextPosition(SwingConstants.CENTER);
        b.setIconTextGap(2);
        b.setFont(font);
        b.setToolTipText(tip);
        b.addActionListener(e -> action.run());
        final FontMetrics fm = b.getFontMetrics(font);
        b.setPreferredSize(new Dimension(Math.max(56, fm.stringWidth(text) + 18), 72));
        return b.fix();
    }

    /**
     * A kind's name on the ribbon, on one line: its group already names the library ("FastJet"), so the button names the
     * thing ("Jets"); the full name stays in its tooltip.
     */
    private static String ribbonName(Kind k) {
        String t = k.title();
        for (String w : new String[]{k.family(), k.module()}) {
            if (w != null && !w.isBlank()) {
                t = t.replaceAll("(?i)(^|\\s)" + java.util.regex.Pattern.quote(w) + "(?=\\s|$)", " ");
            }
        }
        t = t.trim().replaceAll("\\s+", " ");
        if (t.isEmpty() || t.equals(k.title())) {
            return k.title();
        }
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    /** A spinner of the ribbon drawn as the window is, in its theme: no dark box of the look and feel's own. */
    private static void styleSpinner(JSpinner s) {
        if (s == null || !(s.getEditor() instanceof JSpinner.DefaultEditor ed)) {
            return;
        }
        final javax.swing.JFormattedTextField t = ed.getTextField();
        if (t.getUI().getClass() != javax.swing.plaf.basic.BasicFormattedTextFieldUI.class) {
            t.setUI(new javax.swing.plaf.basic.BasicFormattedTextFieldUI());      // a UI that draws the colors it is given
        }
        t.setOpaque(true);
        t.setBackground(CreoLook.panel());
        t.setForeground(CreoLook.text());
        t.setCaretColor(CreoLook.text());
        t.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 4));
        s.setBorder(BorderFactory.createLineBorder(CreoLook.line()));
    }

    private Flat small(String text, Icon icon, String tip, Runnable action) {
        final Flat b = new Flat(text, icon);
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setIconTextGap(6);
        b.setFont(CreoLook.ui(11.5f, false));
        b.setToolTipText(tip);
        b.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 8));
        b.addActionListener(e -> action.run());
        return b.fix();
    }

    private Flat tiny(String icon, String tip, Runnable action) {
        final Flat b = new Flat(null, CreoLook.icon(icon, 18));
        b.setToolTipText(tip);
        b.setBorder(BorderFactory.createEmptyBorder(3, 4, 3, 4));
        b.addActionListener(e -> action.run());
        return b.fix();
    }

    private void pageGraph() {
        final JPanel p = pageOf("graph");
        p.setLayout(new BorderLayout());
        final JPanel groups = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        groups.setOpaque(false);
        p.add(groups, BorderLayout.WEST);
        // the window's own command, alone at the far right of the ribbon
        final JPanel window = group("Window", big("Close", CreoLook.icon("close", 30),
            "Close this window (Ctrl+W); a graph changed since it was saved is asked about first", this::close));
        window.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, CreoLook.line()),
            BorderFactory.createEmptyBorder(2, 5, 2, 5)));
        final JPanel east = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));     // its own height, as every other group
        east.setOpaque(false);
        east.add(window);
        p.add(east, BorderLayout.EAST);
        groups.add(group("Graph", big("New", CreoLook.icon("new", 30), "An empty graph (Ctrl+N)", this::newGraph),
            big("Open", CreoLook.icon("open", 30), "Open a graph (.snng) (Ctrl+O)", this::openDialog),
            big("Save", CreoLook.icon("save", 30), "Save the graph (Ctrl+S)", this::save),
            big("Save as", CreoLook.icon("saveas", 30), "Save the graph under another name, or as its C++, Python or Julia program", this::saveAs)));
        groups.add(group("Edit", big("Undo", CreoLook.icon("undo", 30), "Ctrl+Z", this::undo),
            big("Redo", CreoLook.icon("redo", 30), "Ctrl+Y", this::redo),
            big("Duplicate", CreoLook.icon("duplicate", 30), "Ctrl+D", canvas::duplicateSelection),
            big("Delete", CreoLook.icon("delete", 30), "Delete", canvas::deleteSelection)));
        groups.add(group("Examples", big("Jets", CreoLook.icon("jets", 30),
                "LHAPDF -> Pythia8 -> FastJet -> ROOT and HepMC3: a decision if / else if / else, a loop for each jet", () -> example("jets")),
            big("Calorimeter", CreoLook.icon("calorimeter", 30), "A particle gun -> Geant4 -> ROOT, a red arrow on error",
                () -> example("calorimeter"))));
    }

    /** The cells: the HEP modules' large, Sphere's own small in columns, code of one's own last. */
    private void pageCells() {
        final JPanel p = pageOf("cells");
        final Map<String, List<Kind>> libraries = new LinkedHashMap<>();
        final Map<String, List<Kind>> own = new LinkedHashMap<>();
        final List<Kind> code = new ArrayList<>();
        for (Kind k : catalog.kinds.values()) {
            if (k.custom()) {
                code.add(k);
            } else if ("sphere".equals(k.module())) {
                own.computeIfAbsent("Sources".equals(k.family()) ? "Analysis" : k.family(), f -> new ArrayList<>()).add(k);
            } else {
                libraries.computeIfAbsent(k.family(), f -> new ArrayList<>()).add(k);
            }
        }
        for (Map.Entry<String, List<Kind>> f : libraries.entrySet()) {
            final List<JComponent> buttons = new ArrayList<>();
            final List<String> names = f.getValue().stream().map(GraphWindow::ribbonName).toList();
            final boolean distinct = new java.util.HashSet<>(names).size() == names.size();
            for (Kind k : f.getValue()) {
                buttons.add(big(distinct ? ribbonName(k) : k.title(), CreoLook.shapeIcon(catalog.shapeOf(k.role()), CreoLook.family(k.family()), 28),
                    tip(k), () -> canvas.addKind(k.kind())));
            }
            p.add(group(f.getKey(), buttons.toArray(new JComponent[0])));
        }
        for (Map.Entry<String, List<Kind>> f : own.entrySet()) {
            final List<JComponent> buttons = new ArrayList<>();
            for (Kind k : f.getValue()) {
                buttons.add(small(k.title(), CreoLook.shapeIcon(catalog.shapeOf(k.role()), CreoLook.family(k.family()), 16), tip(k),
                    () -> canvas.addKind(k.kind())));
            }
            p.add(group(f.getKey(), stack(buttons)));
        }
        for (Kind k : code) {
            p.add(group("Your code", big(k.title(), CreoLook.shapeIcon(catalog.shapeOf(k.role()), CreoLook.family(k.family()), 28), tip(k),
                () -> canvas.addKind(k.kind()))));
        }
        p.revalidate();
        p.repaint();
    }

    /** The assistant: a graph said in words, graphs to start from, and the graph arranged, fixed, explained. */
    private void pageAssist() {
        final JPanel p = pageOf("assist");
        final List<JComponent> recipes = new ArrayList<>();
        for (String[] r : RECIPES) {
            recipes.add(small(r[0], CreoLook.icon("spark", 16), "<html><b>" + esc(r[0]) + "</b><br><i>" + esc(r[1]) + "</i></html>",
                () -> build(r[1])));
        }
        p.add(group("Describe", big("Describe", CreoLook.icon("spark", 30), "<html>Write what you want, in plain English: the "
            + "network builds the graph, wires it and says what it understood (Ctrl+K)</html>", () -> {
                ask.requestFocusInWindow();
                say("Describe it in the field at the top right, e.g. \"pythia8 at 13 TeV, anti-kt jets R=0.4, histogram of the leading jet "
                    + "pT, 1000 events\"", false);
            })));
        p.add(group("Start from words", stack(recipes)));
        p.add(group("The graph", big("Arrange", CreoLook.icon("arrange", 30), "Columns by the arrows, chains in straight lines (Ctrl+L)",
                this::arrange),
            big("Fix all", CreoLook.icon("doctor", 30), "Every problem the network knows how to fix, fixed", this::fixAll),
            big("Explain", CreoLook.icon("explain", 30), "What the graph does, in words: the methods paragraph of a paper", this::explain)));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Values said in words: "set R to 0.6", "bins 80", "events 1000", "algorithm kt", "plot off"
    // ------------------------------------------------------------------------------------------------------------------

    private static final java.util.regex.Pattern NUMBER_SAID =
        java.util.regex.Pattern.compile("(?<![\\w.])[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?(?![\\w.])");
    private static final java.util.Set<String> FILLER = java.util.Set.of("set", "change", "make", "put", "to", "the", "of", "a", "an",
        "at", "as", "is", "be", "on", "in", "for", "its", "it", "value", "gev", "mev", "tev", "cm", "mm", "m", "degrees");
    /** Words a physicist says for a parameter that its name does not (matched against its name and its doc as well). */
    private static final Map<String, List<String>> SAID_FOR = Map.of(
        "radius", List.of("r"), "cut", List.of("ptmin", "min", "minimum", "threshold"), "threshold", List.of("ptmin", "min", "minimum"),
        "energy", List.of("e", "energy", "ecm"), "bins", List.of("bins", "nbins"), "range", List.of("lo", "hi", "xmin", "xmax"));

    private static List<String> tokens(String text) {
        final List<String> out = new ArrayList<>();
        for (String w : GraphPlanner.fold(text == null ? "" : text).split("[^a-z0-9]+")) {
            if (!w.isEmpty()) {
                out.add(w);
            }
        }
        return out;
    }

    /**
     * The values a sentence sets, best first: every parameter of every cell (and the graph's events and seed) whose name,
     * doc or cell the words name, given the number the sentence holds, or the choice or switch it names. Each item
     * sets one value (one step of the history) and lights its cell.
     */
    List<QuickAdd.Item> valueEdits(String q) {
        final List<QuickAdd.Item> out = new ArrayList<>();
        if (q.isEmpty()) {
            return out;
        }
        String number = null;
        int at = -1;
        int end = -1;
        final java.util.regex.Matcher nm = NUMBER_SAID.matcher(q);
        while (nm.find()) {
            number = nm.group();
            at = nm.start();
            end = nm.end();
        }
        final String rest = number == null ? q : q.substring(0, at) + " " + q.substring(end);
        final List<String> said = new ArrayList<>();
        for (String w : tokens(rest)) {
            if (!FILLER.contains(w)) {
                said.add(w);
            }
        }
        if (said.isEmpty()) {
            return out;
        }
        final Double value = number == null ? null : Double.valueOf(number);
        final Cell selected = selectedCell();
        // the graph's own values
        if (value != null) {
            for (String[] gv : new String[][]{{"events", "events per run, the number of events"}, {"seed", "random seed, the seed of the random numbers"}}) {
                if (said.contains(gv[0]) || said.contains(gv[0].replaceAll("s$", ""))) {
                    final long v = Math.round(value);
                    final long was = "events".equals(gv[0]) ? canvas.model.events : canvas.model.seed;
                    out.add(new QuickAdd.Item("Set the graph's " + gv[0] + " to " + v, "now " + was + " · " + gv[1], CreoLook.icon("spark", 22), 14,
                        () -> {
                            canvas.model.remember();
                            if ("events".equals(gv[0])) {
                                canvas.model.events = (int) Math.max(1, v);
                            } else {
                                canvas.model.seed = Math.max(1, v);
                            }
                            canvas.model.modified = true;
                            modelChanged();
                            say("✓ The graph's " + gv[0] + ": " + was + " → " + v, false);
                        }));
                }
            }
        }
        record Hit(Cell cell, ParamInfo p, Object value, double score) {
        }
        final List<Hit> hits = new ArrayList<>();
        for (Cell c : canvas.model.cells) {
            final Kind k = canvas.kindOf(c);
            if (k == null) {
                continue;
            }
            final List<String> where = tokens(c.title + " " + k.title() + " " + c.id + " " + k.module());
            for (ParamInfo p : k.params()) {
                final List<String> name = tokens(p.name());
                final List<String> doc = tokens(p.doc());
                double score = 0;
                boolean aboutParam = false;
                boolean allPlaced = true;
                for (String w : said) {
                    boolean placed = false;
                    if (name.contains(w) || p.name().equalsIgnoreCase(w)) {
                        score += 4;
                        aboutParam = placed = true;
                    } else if (SAID_FOR.getOrDefault(w, List.of()).stream().anyMatch(x -> name.contains(x) || p.name().equalsIgnoreCase(x))) {
                        score += 3;
                        aboutParam = placed = true;
                    } else if (w.length() >= 2 && name.stream().anyMatch(n -> n.startsWith(w))) {
                        score += 2.5;          // "pt" for ptmin, "eta" for etamax
                        aboutParam = placed = true;
                    } else if (doc.contains(w) || w.length() >= 3 && doc.contains(w + "s")) {
                        score += 1.5;
                        aboutParam = placed = true;
                    } else if (where.contains(w) || where.contains(w + "s") || w.endsWith("s") && where.contains(w.substring(0, w.length() - 1))) {
                        score += 1;
                        placed = true;
                    } else if ("choice".equals(p.type()) && p.choices().stream().anyMatch(ch -> ch.equalsIgnoreCase(w))) {
                        placed = true;      // the choice itself, said
                    } else if ("bool".equals(p.type()) && List.of("on", "off", "yes", "no", "true", "false").contains(w)) {
                        placed = true;
                    }
                    allPlaced &= placed;
                }
                if (!aboutParam || !allPlaced) {
                    continue;
                }
                Object v = null;
                switch (p.type()) {
                    case "number" -> v = value;
                    case "integer" -> v = value == null ? null : (Object) Math.round(value);
                    case "choice" -> {
                        for (String ch : p.choices()) {
                            if (said.stream().anyMatch(ch::equalsIgnoreCase)) {
                                v = ch;
                            }
                        }
                    }
                    case "bool" -> {
                        if (said.stream().anyMatch(w -> List.of("on", "yes", "true").contains(w))) {
                            v = Boolean.TRUE;
                        } else if (said.stream().anyMatch(w -> List.of("off", "no", "false").contains(w))) {
                            v = Boolean.FALSE;
                        }
                    }
                    default -> v = null;     // a text: too easily misread from a sentence
                }
                if (v == null) {
                    continue;
                }
                hits.add(new Hit(c, p, v, score + (c == selected ? 1.5 : 0)));
            }
        }
        hits.sort((x, y) -> Double.compare(y.score(), x.score()));
        for (Hit h : hits.subList(0, Math.min(4, hits.size()))) {
            final Object was = h.cell().params.getOrDefault(h.p().name(), h.p().fallback());
            final String shown = h.value() instanceof Double d && d == Math.rint(d) ? String.valueOf(d.longValue()) : String.valueOf(h.value());
            out.add(new QuickAdd.Item("Set " + h.cell().title + " · " + h.p().name() + " = " + shown,
                "now " + number(was) + (h.p().doc() == null || h.p().doc().isBlank() ? "" : " · " + h.p().doc()),
                CreoLook.shapeIcon(canvas.shapeOf(h.cell()), CreoLook.family(canvas.familyOf(h.cell())), 22), 10 + h.score(), () -> {
                    canvas.model.remember();
                    h.cell().params.put(h.p().name(), h.value());
                    canvas.model.modified = true;
                    modelChanged();
                    canvas.flash(List.of(h.cell().id));
                    say("✓ " + h.cell().title + " · " + h.p().name() + ": " + number(was) + " → " + shown, false);
                }));
        }
        return out;
    }

    private Cell selectedCell() {
        return canvas.selection.size() == 1 ? canvas.selection.iterator().next() : null;
    }

    @Override
    public void quickAdd(Point screen, Point2D world, Cell from, String port, String initial) {
        QuickAdd.open(canvas, screen, q -> suggestions(q, world, from, port), initial, canvas::requestFocusInWindow);
    }

    /**
     * What the network offers for a few letters or a sentence: a whole graph built from the sentence; the graphs to
     * start from; the kinds of cells, wired from what is selected or pulled (directly, or through the cells to put
     * between, said in words); from a pulled arrow the results it can make ("ROOT histogram of the pT of the leading
     * jet"); the modules installed; the window's commands.
     */
    List<QuickAdd.Item> suggestions(String query, Point2D world, Cell from, String port) {
        final String q = query == null ? "" : query.trim();
        final List<QuickAdd.Item> out = new ArrayList<>(valueEdits(q));
        final GraphPlanner planner = new GraphPlanner(catalog);
        if (q.split("\\s+").length >= 3 && out.isEmpty()) {
            final GraphPlanner.Built b = planner.describe(q);
            if (!b.graph().cells.isEmpty()) {
                out.add(new QuickAdd.Item("Build the graph: " + q, b.graph().cells.size() + " cells · "
                    + String.join(" · ", b.understood().subList(0, Math.min(3, b.understood().size()))), CreoLook.icon("spark", 22), 9,
                    () -> build(q)));
            }
        }
        if (q.isEmpty() && from == null) {
            for (String[] r : RECIPES) {
                out.add(new QuickAdd.Item("Build: " + r[0], r[1], CreoLook.icon("spark", 22), 0.15, () -> build(r[1])));
            }
        }
        for (Kind k : catalog.kinds.values()) {
            final double fit = QuickAdd.fuzzy(q, k.title() + " " + k.kind() + " " + k.family() + " " + k.module() + " " + GraphPlanner.synonyms(k.kind()));
            if (fit <= 0) {
                continue;
            }
            String detail = catalog.roleTitles.getOrDefault(k.role(), k.role()) + " · " + k.family();
            double score = fit;
            GraphPlanner.Route route = null;
            if (from != null) {
                String takes = null;
                for (PortInfo o : planner.outputs(from)) {
                    if (port != null && !port.equals(o.name())) {
                        continue;
                    }
                    for (PortInfo i : k.inputs()) {
                        final String fn = planner.how(i.type(), o.type());
                        if (fn != null && takes == null) {
                            takes = "takes " + from.title + "." + o.name() + ("foreach".equals(fn) ? ", each element" : "");
                        }
                    }
                }
                if (takes != null) {
                    detail = takes + " · " + detail;
                    score += 0.6;
                } else {
                    final List<GraphPlanner.Route> rs = planner.routes(from, port, k.inputs(), 1);
                    if (!rs.isEmpty()) {
                        route = rs.get(0);
                        detail = "via " + chain(route) + ": " + route.says();
                        score -= 0.3;
                    } else {
                        score *= 0.25;
                    }
                }
            }
            final GraphPlanner.Route r = route;
            out.add(new QuickAdd.Item(k.title(), detail, CreoLook.shapeIcon(catalog.shapeOf(k.role()), CreoLook.family(k.family()), 22), score,
                () -> canvas.insert(k.kind(), world, from, port, r)));
        }
        if (from != null) {
            for (String kind : List.of("root.hist1d", "stats", "print")) {
                final Kind k = catalog.kind(kind);
                if (k == null) {
                    continue;
                }
                for (GraphPlanner.Route rt : planner.routes(from, port, k.inputs(), 4)) {
                    if (rt.in().equals("weight")) {
                        continue;
                    }
                    final String title = k.title() + " of the " + rt.says();
                    final double fit = QuickAdd.fuzzy(q, title + " " + GraphPlanner.synonyms(kind));
                    if (fit > 0) {
                        out.add(new QuickAdd.Item(title, "via " + chain(rt), CreoLook.shapeIcon(catalog.shapeOf(k.role()), CreoLook.family(k.family()), 22),
                            fit + 1.4 - rt.cost() * 0.1, () -> canvas.insert(kind, world, from, port, rt)));
                    }
                }
            }
        }
        if (q.length() >= 2) {
            for (String lang : GraphModel.LANGUAGES) {
                for (Module m : catalog.installed.getOrDefault(lang, List.of())) {
                    final double fit = QuickAdd.fuzzy(q, m.label() + " " + m.neuron() + " " + m.title() + " " + languageTitle(lang));
                    if (fit >= 1) {
                        final String line = "cpp".equals(lang) ? (m.includes().isEmpty() ? "" : "#include <" + m.includes().get(0) + ">") : m.line();
                        out.add(new QuickAdd.Item(languageTitle(lang) + " module " + m.label(), (line == null || line.isEmpty() ? "" : line + " · ")
                            + "a code cell that takes it", CreoLook.icon(lang, 22), fit - 0.4, () -> canvas.addModule(m)));
                    }
                }
            }
        }
        if (!q.isEmpty()) {
            final Object[][] commands = {
                {"Run", "the program in " + languageTitle(language) + " (F5)", "run", (Runnable) () -> run(language, null), "run execute go start"},
                {"Run in C++", "written, built and run where its modules are", "cpp", (Runnable) () -> run("cpp", null), "run c++ cpp"},
                {"Run in Python", "written and run where its modules are", "python", (Runnable) () -> run("python", null), "run python"},
                {"Run in Julia", "written and run, the gateway for what Julia lacks", "julia", (Runnable) () -> run("julia", null), "run julia"},
                {"Verify the 3 languages", "C++, Python and Julia, held to each other bin by bin", "verify", (Runnable) this::verify,
                    "verify compare check three languages"},
                {"Show the code", "the program in the three languages", "code", (Runnable) this::showCode, "code program source show"},
                {"Arrange the graph", "columns by the arrows (Ctrl+L)", "arrange", (Runnable) this::arrange, "arrange layout tidy order"},
                {"Fix every problem", errors() + " problem(s) now", "doctor", (Runnable) this::fixAll, "fix repair doctor problems"},
                {"Explain the graph", "what it does, in words", "explain", (Runnable) this::explain, "explain describe methods"},
                {"Fit the view", "Home", "fit", (Runnable) canvas::fit, "fit view zoom"},
                {"New graph", "an empty one", "new", (Runnable) this::newGraph, "new empty"},
                {"Open a graph", ".snng", "open", (Runnable) this::openDialog, "open load"},
                {"Save", "the graph", "save", (Runnable) () -> save(), "save"},
                {"Program in C++", "the language of the program", "cpp", (Runnable) () -> setLanguage("cpp"), "language c++ cpp"},
                {"Program in Python", "the language of the program", "python", (Runnable) () -> setLanguage("python"), "language python"},
                {"Program in Julia", "the language of the program", "julia", (Runnable) () -> setLanguage("julia"), "language julia"}};
            for (Object[] c : commands) {
                final double fit = QuickAdd.fuzzy(q, c[0] + " " + c[4]);
                if (fit >= 1) {
                    out.add(new QuickAdd.Item((String) c[0], (String) c[1], CreoLook.icon((String) c[2], 22), fit - 0.2, (Runnable) c[3]));
                }
            }
        }
        return out;
    }

    private String chain(GraphPlanner.Route r) {
        final List<String> names = new ArrayList<>();
        for (GraphPlanner.Step st : r.steps()) {
            final Kind k = catalog.kind(st.kind());
            names.add(k == null ? st.kind() : k.title());
        }
        return String.join(" → ", names);
    }

    /** A graph built from a sentence, in place of the one shown (Ctrl+Z gives it back), its cells flying to their places. */
    void build(String sentence) {
        final GraphPlanner.Built b = new GraphPlanner(catalog).describe(sentence);
        if (b.graph().cells.isEmpty()) {
            say("Nothing in \"" + sentence + "\" makes a graph: name a generator, a particle gun, jets, a calorimeter, a PDF set...", true);
            return;
        }
        final GraphModel m = canvas.model;
        m.remember();
        m.load(b.graph().toJson());
        m.probes.clear();                // what flowed in the graph before is not what this one will carry
        m.file = null;
        m.modified = true;
        canvas.selection.clear();
        canvas.selectedWire = null;
        lastBuild = b;
        final Map<Cell, Point2D> to = GraphLayout.arrange(m, canvas::bounds);
        for (Map.Entry<Cell, Point2D> e : to.entrySet()) {
            e.getKey().x = e.getValue().getX();
            e.getKey().y = e.getValue().getY();
        }
        canvas.fit();
        for (Cell c : m.cells) {
            c.x = GraphLayout.LEFT;          // they come in from the left, as the sentence is read
        }
        modelChanged();
        canvas.animate(to, this::modelChanged);
        say("Built from your words: " + m.cells.size() + " cells, " + m.wires.size() + " arrows (Ctrl+Z gives back the graph before)", false);
        for (String u : b.understood()) {
            say("   understood: " + u, false);
        }
        for (String a : b.assumed()) {
            say("   assumed: " + a, false);
        }
    }

    /** The graph in columns by its arrows, its chains straight, moved there smoothly. */
    void arrange() {
        if (canvas.model.cells.isEmpty()) {
            return;
        }
        canvas.model.remember();
        final Map<Cell, Point2D> to = GraphLayout.arrange(canvas.model, canvas::bounds);
        canvas.animate(to, () -> {
            canvas.model.modified = true;
            modelChanged();
            canvas.fit();
        });
        say("Arranged: " + canvas.model.cells.size() + " cells in columns by their arrows (Ctrl+Z puts them back)", false);
    }

    /** Every problem with a fix, fixed (a fix can show the next one: a few rounds), in one step of the history. */
    void fixAll() {
        int fixed = 0;
        boolean remembered = false;
        for (int round = 0; round < 5; round++) {
            final List<GraphDoctor.Problem> now = GraphDoctor.examine(canvas.model, catalog, new GraphPlanner(catalog), language, canvas::reach);
            final List<GraphDoctor.Problem> fixable = now.stream().filter(x -> x.apply() != null && !"info".equals(x.severity())).toList();
            if (fixable.isEmpty()) {
                break;
            }
            if (!remembered) {
                canvas.model.remember();
                remembered = true;
            }
            for (GraphDoctor.Problem x : fixable) {
                x.apply().run();
                fixed++;
            }
        }
        canvas.model.modified |= fixed > 0;
        modelChanged();
        say(fixed == 0 ? (problems.isEmpty() ? "Nothing to fix: the doctor sees no problem" : "No fix known for what is left: "
            + problems.get(0).text()) : "Fixed " + fixed + " problem(s)" + (problems.isEmpty() ? "; none left" : "; " + problems.size()
            + " left, without a fix the network knows"), fixed == 0 && !problems.isEmpty());
    }

    private void explain() {
        explainDialog().setVisible(true);
    }

    /** What the graph does, in words, to read or copy (a methods paragraph). */
    JDialog explainDialog() {
        final String text = GraphDoctor.explain(canvas.model, catalog, new GraphPlanner(catalog));
        final JDialog d = new JDialog(this, "What the graph '" + canvas.model.name + "' does", false);
        final JTextArea a = new JTextArea(text);
        a.setLineWrap(true);
        a.setWrapStyleWord(true);
        a.setEditable(false);
        a.setFont(CreoLook.ui(13f, false));
        a.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        a.setBackground(CreoLook.panel());
        a.setForeground(CreoLook.text());
        final JButton copy = new JButton("Copy");
        copy.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
            say("The explanation is in the clipboard", false);
        });
        final JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        south.add(copy);
        d.add(new JScrollPane(a), BorderLayout.CENTER);
        d.add(south, BorderLayout.SOUTH);
        d.setSize(760, 520);
        d.setLocationRelativeTo(this);
        return d;
    }

    private String tip(Kind k) {
        return "<html><b>" + esc(k.title()) + "</b> — " + esc(catalog.roleTitles.getOrDefault(k.role(), k.role())) + " ("
            + catalog.shapeOf(k.role()) + ")<br>" + esc(k.doc()) + "<br>" + reaches(k) + "</html>";
    }

    private String reaches(Kind k) {
        final StringBuilder s = new StringBuilder();
        for (String l : GraphModel.LANGUAGES) {
            final String r = k.custom() ? "written by you" : k.reach(l);
            s.append(languageTitle(l)).append(": ").append(r.isEmpty() ? "<font color='#D93636'>not reached</font>" : esc(r)).append(" &nbsp; ");
        }
        return s.toString();
    }

    static String languageTitle(String l) {
        return switch (l) {
            case "cpp" -> "C++";
            case "python" -> "Python";
            default -> "Julia";
        };
    }

    /** What is installed, language by language, read where each language's programs run. */
    private void pageModules() {
        final JPanel p = pageOf("modules");
        for (String lang : GraphModel.LANGUAGES) {
            final List<Module> mods = catalog.installed.getOrDefault(lang, List.of());
            final JComboBox<Module> box = new JComboBox<>(mods.toArray(new Module[0]));
            box.setRenderer(new DefaultListCellRenderer() {
                @Override
                public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean sel, boolean focus) {
                    super.getListCellRendererComponent(list, value, index, sel, focus);
                    if (value instanceof Module m) {
                        setText(m.label() + ("cpp".equals(lang) && !m.includes().isEmpty() ? "   <" + m.includes().get(0) + ">" : ""));
                    }
                    return this;
                }
            });
            box.setMaximumRowCount(24);
            box.setPreferredSize(new Dimension(250, 26));
            final String word = switch (lang) {
                case "cpp" -> "include";
                case "python" -> "import";
                default -> "using";
            };
            final Flat add = big("Add a cell", CreoLook.icon(word, 30), "A code cell that takes this module (its " + word
                + " line in the program)", () -> {
                    if (box.getSelectedItem() instanceof Module m) {
                        canvas.addModule(m);
                    }
                });
            final String from = installedFrom.getOrDefault(lang, catalog.side);
            final String where = from == null || from.isEmpty() ? "" : Snn.platform(from);
            final JLabel count = new JLabel(mods.isEmpty() ? "nothing installed for it" : mods.size() + " installed"
                + (where.isEmpty() ? "" : " (" + where + ")"));
            count.setFont(CreoLook.ui(10.5f, false));
            count.putClientProperty("tone", "dim");
            final JPanel stack = new JPanel(new GridLayout(2, 1, 0, 4));
            stack.add(box);
            stack.add(count);
            stack.setOpaque(false);
            final String title = switch (lang) {
                case "cpp" -> "C++: modules and their headers";
                case "python" -> "Python: modules";
                default -> "Julia: packages";
            };
            p.add(group(title, stack, add));
        }
        p.revalidate();
        p.repaint();
    }

    private void pageArrows() {
        final JPanel p = pageOf("arrows");
        final List<JComponent> items = new ArrayList<>();
        for (String[] f : FUNCTIONS) {
            final String how = "data".equals(f[0]) || "foreach".equals(f[0]) ? "pull it from an output (a dot on the right) to an input"
                : "pull it from the handle at the top right of a cell";
            final Flat b = big(f[1], CreoLook.arrowIcon(catalog.functionColor(f[0]), "then".equals(f[0]), 30),
                "<html><b>" + f[1] + "</b><br>" + f[2] + "<br><i>" + how + "</i></html>", () -> {
                    setFunction(f[0]);
                    say("Arrow " + f[1] + ": " + f[2] + " (" + how + ")", false);
                });
            functionButtons.put(f[0], b);
            items.add(b);
        }
        setFunction("data");
        p.add(group("Function of the arrow (its color)", items.toArray(new JComponent[0])));
        final List<JComponent> shapes = new ArrayList<>();
        for (String[] s : SHAPES) {
            final JLabel l = new JLabel(catalog.roleTitles.getOrDefault(s[1], s[1]), CreoLook.shapeIcon(s[0], CreoLook.accent(), 18),
                SwingConstants.LEFT);
            l.setFont(CreoLook.ui(11f, false));
            l.setToolTipText(s[2]);
            l.setBorder(BorderFactory.createEmptyBorder(1, 2, 1, 10));
            shapes.add(l);
        }
        p.add(group("Shape of a cell (its function)", stack(shapes)));
    }

    private void setFunction(String fn) {
        canvas.function = fn;
        for (Map.Entry<String, Flat> e : functionButtons.entrySet()) {
            e.getValue().on = e.getKey().equals(fn);
            e.getValue().repaint();
        }
        canvas.repaint();
    }

    private void pageProgram() {
        final JPanel p = pageOf("program");
        final List<JComponent> langs = new ArrayList<>();
        for (String l : GraphModel.LANGUAGES) {
            final Flat b = big(languageTitle(l), CreoLook.icon(l, 30), "The program in " + languageTitle(l), () -> setLanguage(l));
            languageButtons.put(l, b);
            langs.add(b);
        }
        languageButtons.get(language).on = true;
        p.add(group("Language", langs.toArray(new JComponent[0])));
        p.add(group("Program", big("Code", CreoLook.icon("code", 30), "The program written in the three languages, a click on a "
                + "line selecting its cell", this::showCode),
            big("Run", CreoLook.icon("run", 30), "Written, built and run where its modules are (F5)", () -> run(language, null)),
            big("Verify", CreoLook.icon("verify", 30), "The same graph run in C++, Python and Julia, its results compared bin by bin",
                this::verify),
            big("Stop", CreoLook.icon("stop", 30), "Stops the run", this::stop)));
        p.add(group("SphereCoder", big(":scode", CreoLook.icon("scode", 30), "<html><b>The program in SphereCoder</b>, in the language chosen, "
                + "one with the graph:<br>a value, a choice, a condition or a code cell's code changed there changes the graph<br>"
                + "(the cells it changed light up; Ctrl+Z here takes it back), and the graph changed here rewrites it.</html>", link::open),
            big("Rewrite", CreoLook.icon("rewrite", 30), "The program in :scode written again from the graph, its hand edits the graph "
                + "cannot hold dropped", () -> link.rewriteFromGraph(true))));
        final JSpinner events = new JSpinner(new SpinnerNumberModel(100, 1, 100_000_000, 10));
        events.setPreferredSize(new Dimension(100, 26));
        events.addChangeListener(e -> {
            if (!refreshing) {
                canvas.model.remember();
                canvas.model.events = (Integer) events.getValue();
                modelChanged();
            }
        });
        final JSpinner seed = new JSpinner(new SpinnerNumberModel(12345L, 1L, 2_000_000_000L, 1L));
        seed.setPreferredSize(new Dimension(110, 26));
        seed.addChangeListener(e -> {
            if (!refreshing) {
                canvas.model.remember();
                canvas.model.seed = ((Number) seed.getValue()).longValue();
                modelChanged();
            }
        });
        final JPanel stack = new JPanel(new GridLayout(2, 2, 6, 4));
        stack.setOpaque(false);
        stack.add(new JLabel("Events"));
        stack.add(events);
        stack.add(new JLabel("Seed"));
        stack.add(seed);
        p.add(group("Run", stack));
        p.add(group("Results", big("Folder", CreoLook.icon("folder", 30), "The folder where the programs and their results are written", () -> {
            try {
                final Path dir = runFolder();
                Files.createDirectories(dir);
                Desktop.getDesktop().open(dir.toFile());
            } catch (IOException | RuntimeException e) {
                say("The folder does not open: " + e.getMessage(), true);
            }
        })));
        eventsSpinner = events;
        seedSpinner = seed;
        styleSpinner(events);
        styleSpinner(seed);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Feynman diagrams
    // ------------------------------------------------------------------------------------------------------------------

    private final JTextField feynProcess = new JTextField("e+ e- > mu+ mu-");

    /**
     * The Feynman page: a process typed is drawn (every tree-level diagram of the Standard Model), and its diagrams go
     * where they are wanted -- a PDF, a program in C++, ROOT, Python or Julia, a cell of this graph -- or the choice of
     * all of them is offered ("Draw"). The studio draws, checks and edits them by hand.
     */
    private void pageFeynman() {
        final JPanel p = pageOf("feynman");
        feynProcess.setFont(CreoLook.ui(12.5f, false));
        feynProcess.setPreferredSize(new Dimension(250, 27));
        feynProcess.setToolTipText("<html>A process, as MadGraph writes it: <b>e+ e- &gt; mu+ mu-</b>, <b>g g &gt; t t~</b>,"
            + " <b>u u~ &gt; z &gt; e+ e-</b>, <b>p p &gt; t t~ / z</b>, <b>QED&lt;=4</b>.<br>Enter draws it and offers where it goes.</html>");
        feynProcess.addActionListener(e -> feynmanTo(null));
        final JLabel what = new JLabel("Process (as MadGraph writes it)");
        what.setFont(CreoLook.ui(10.5f, false));
        what.putClientProperty("tone", "dim");
        final JPanel field = new JPanel(new BorderLayout(0, 3));
        field.setOpaque(false);
        field.setBorder(BorderFactory.createEmptyBorder(9, 4, 0, 6));
        field.add(what, BorderLayout.NORTH);
        field.add(feynProcess, BorderLayout.CENTER);
        final Flat[] examples = new Flat[1];
        examples[0] = small("Examples", FeynIcons.of("logo", 16), "Processes to start from", () -> {
            final JPopupMenu m = new JPopupMenu();
            for (String[] ex : new String[][]{{"e+ e- > mu+ mu-", "muon pairs"}, {"e+ e- > e+ e-", "Bhabha"}, {"e- a > e- a", "Compton"},
                {"u u~ > z > e+ e-", "Drell-Yan"}, {"u d~ > w+ > e+ ve", "a W"}, {"g g > t t~", "top pairs"}, {"g g > g g", "gluons"},
                {"e+ e- > w+ w-", "W pairs"}, {"e+ e- > z h", "Higgs-strahlung"}}) {
                final JMenuItem it = new JMenuItem(ex[0] + "     " + ex[1]);
                it.addActionListener(a -> feynProcess.setText(ex[0]));
                m.add(it);
            }
            m.show(examples[0], 0, examples[0].getHeight());
        });
        field.add(examples[0], BorderLayout.SOUTH);
        p.add(group("Process", field, big("Draw", FeynIcons.of("generate", 30), "The diagrams of the process drawn, then the choice of"
            + " where they go: a PDF, a C++, ROOT, Python or Julia program, this graph (Enter)", () -> feynmanTo(null))));
        p.add(group("Studio", big("Studio", FeynIcons.of("studio", 30), "The Feynman studio: draw by hand, generate, check the physics,"
            + " export, insert", FeynStudio::open), big("Templates", FeynIcons.of("templates", 30),
            "The diagrams every physicist draws (the studio opens on the one chosen)", this::feynmanTemplates)));
        p.add(group("Export", big("PDF", FeynIcons.of("pdf", 30), "The diagrams of the process as a PDF (a page each, or a contact sheet)",
            () -> feynmanTo("pdf")), stack(List.of(
            small("Contact sheet", FeynIcons.of("sheet", 18), "Several diagrams to an A4 page, each with its words",
                () -> feynmanTo("sheet")),
            small("LaTeX (TikZ)", FeynIcons.of("tikz", 18), "A tikzpicture each, to paste into a paper", () -> feynmanTo("tikz"))))));
        p.add(group("Insert into a program",
            big("C++", CreoLook.icon("cpp", 30), "A C++ program drawing the diagrams (SVG and PDF, no library needed)",
                () -> feynmanTo("CPP")),
            big("ROOT", FeynIcons.of("root", 30), "A ROOT macro of TCurlyLine, TCurlyArc, TArc and TLatex", () -> feynmanTo("ROOT")),
            big("Python", CreoLook.icon("python", 30), "A Python program drawing the diagrams with matplotlib", () -> feynmanTo("PYTHON")),
            big("Julia", CreoLook.icon("julia", 30), "A Julia program drawing the diagrams (SVG and PDF, no package)",
                () -> feynmanTo("JULIA"))));
        p.add(group("Insert into this graph", big("Cell", FeynIcons.of("graph", 30), "A cell of this graph drawing the diagrams of the"
            + " process at the end of a run, into the Plots tab (C++, Python or Julia: the graph's language)", () -> feynmanCell(false)),
            stack(List.of(
                small("Cell with ROOT", FeynIcons.of("root", 18), "The same, its C++ drawing with ROOT's TCurlyLine and TLatex",
                    () -> feynmanCell(true)),
                small("Edit the cell", FeynIcons.of("studio", 18), "The diagrams of the Feynman cell selected, in the studio",
                    () -> editFeynman(selectedCell()))))));
    }

    /** The diagrams of the process typed, drawn in the studio, then sent where asked (or every place offered). */
    private void feynmanTo(String where) {
        final String process = feynProcess.getText().trim();
        if (process.isEmpty()) {
            say("Feynman: type a process first (e+ e- > mu+ mu-, g g > t t~)", true);
            feynProcess.requestFocusInWindow();
            return;
        }
        FeynStudio.openAndSend(process, where);
    }

    private void feynmanTemplates() {
        final JPopupMenu m = new JPopupMenu();
        for (Map.Entry<String, List<com.sphere.core.snn.feynman.FeynTemplates.Template>> f
            : com.sphere.core.snn.feynman.FeynTemplates.byFamily().entrySet()) {
            final JMenu fam = new JMenu(f.getKey());
            for (com.sphere.core.snn.feynman.FeynTemplates.Template t : f.getValue()) {
                final JMenuItem it = new JMenuItem(t.name());
                it.setToolTipText(t.note());
                it.addActionListener(a -> FeynStudio.open(List.of(t.diagram()), "the template " + t.name()));
                fam.add(it);
            }
            m.add(fam);
        }
        final Point at = getMousePosition();
        m.show(this, at == null ? 200 : at.x, at == null ? 120 : at.y);
    }

    /** A cell drawing the diagrams of the process typed, put into this graph. */
    private void feynmanCell(boolean root) {
        final String process = feynProcess.getText().trim();
        if (process.isEmpty()) {
            say("Feynman: type a process first (e+ e- > mu+ mu-, g g > t t~)", true);
            feynProcess.requestFocusInWindow();
            return;
        }
        say("Feynman: the diagrams of " + process + "...", false);
        worker.submit(() -> {
            try {
                final com.sphere.core.snn.feynman.FeynGenerator.Result r = com.sphere.core.snn.feynman.FeynGenerator.generate(process);
                SwingUtilities.invokeLater(() -> {
                    for (String m : r.messages()) {
                        say("Feynman: " + m, false);
                    }
                    if (r.count() == 0) {
                        say("Feynman: " + process + " has no tree-level diagram" + (process.contains(" h") ? " (g g > h needs HEFT: the studio"
                            + " has it, Process › HEFT)" : ""), true);
                        return;
                    }
                    addFeynmanCell(r.diagrams(), root);
                });
            } catch (com.sphere.core.snn.feynman.FeynGenerator.ProcessException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> say("Feynman: " + process + ": " + e.getMessage(), true));
            }
        });
    }

    /** Puts a cell drawing these diagrams into the graph of the ':snn' window, opening it when it is not. */
    public static void insertFeynman(List<com.sphere.core.snn.feynman.FeynDiagram> diagrams, boolean root) {
        SwingUtilities.invokeLater(() -> {
            if (current == null || !current.isDisplayable()) {
                current = new GraphWindow(null);
                current.setVisible(true);
            } else {
                current.toFront();
                current.setState(JFrame.NORMAL);
            }
            final GraphWindow w = current;
            if (w.exampleLoading) {
                w.afterExample.add(() -> w.addFeynmanCell(diagrams, root));
            } else {
                w.addFeynmanCell(diagrams, root);
            }
        });
    }

    private void addFeynmanCell(List<com.sphere.core.snn.feynman.FeynDiagram> diagrams, boolean root) {
        if (diagrams.isEmpty()) {
            return;
        }
        final Point2D at = canvas.freeSpot();
        final Cell c = canvas.make("code", at.getX(), at.getY());
        FeynCell.fill(c, diagrams, root);
        canvas.add(c);
        canvas.center(c);
        select("feynman");
        say("✓ " + c.title + ": a cell drawing " + diagrams.size() + " diagram" + (diagrams.size() == 1 ? "" : "s")
            + " at the end of a run, into the Plots tab (" + (root ? "ROOT" : "C++") + ", Python or Julia: the graph's language)."
            + " A double click opens it in the Feynman studio.", false);
    }

    /** The diagrams of a Feynman cell opened in the studio; "Update" there gives them back to the cell. */
    @Override
    public void editFeynman(Cell c) {
        if (!FeynCell.is(c)) {
            say("Feynman: select a cell of Feynman diagrams first (or make one: Feynman › Cell)", true);
            return;
        }
        final boolean root = FeynCell.root(c);
        FeynStudio.edit(FeynCell.diagrams(c), c.title, ds -> SwingUtilities.invokeLater(() -> {
            if (ds.isEmpty()) {
                return;
            }
            if (!canvas.model.cells.contains(c)) {
                say("Feynman: the cell is no longer in the graph; a new one is made", false);
                addFeynmanCell(ds, root);
                return;
            }
            canvas.model.remember();
            FeynCell.fill(c, ds, root);
            modelChanged();
            canvas.repaint();
            say("✓ " + c.title + ": its diagrams given back by the studio (" + ds.size() + ")", false);
        }));
    }

    private void pageView() {
        final JPanel p = pageOf("view");
        p.add(group("Orientation", big("Fit", CreoLook.icon("fit", 30), "The whole graph in view", canvas::fit),
            big("Zoom in", CreoLook.icon("zoomin", 30), "+", () -> canvas.zoomAt(1.2, canvas.getWidth() / 2.0, canvas.getHeight() / 2.0)),
            big("Zoom out", CreoLook.icon("zoomout", 30), "-", () -> canvas.zoomAt(1 / 1.2, canvas.getWidth() / 2.0, canvas.getHeight() / 2.0))));
        p.add(group("Display", big("Grid", CreoLook.icon("grid", 30), "The grid of dots", () -> {
                canvas.grid = !canvas.grid;
                canvas.repaint();
            }),
            big("Conditions", CreoLook.icon("labels", 30), "The conditions written on the arrows", () -> {
                canvas.labels = !canvas.labels;
                canvas.repaint();
            })));
    }

    private void keys() {
        final JRootPane rp = getRootPane();
        bind(rp, "control Z", "undo", this::undo);
        bind(rp, "control Y", "redo", this::redo);
        bind(rp, "control S", "save", this::save);
        bind(rp, "control O", "open", this::openDialog);
        bind(rp, "control N", "new", this::newGraph);
        bind(rp, "F5", "run", () -> run(language, null));
        bind(rp, "control K", "ask", ask::requestFocusInWindow);
        bind(rp, "control L", "arrange", this::arrange);
        bind(rp, "alt ENTER", "properties", this::openProperties);
        bind(rp, "control W", "close", this::close);
    }

    private static void bind(JRootPane rp, String key, String name, Runnable r) {
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(key), name);
        rp.getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        });
    }

    private JPanel titled(String title, JComponent body) {
        final JPanel p = new JPanel(new BorderLayout());
        final JLabel l = new JLabel("  " + title);
        l.setFont(CreoLook.ui(12f, true));
        l.setBorder(BorderFactory.createEmptyBorder(6, 4, 6, 4));
        p.add(l, BorderLayout.NORTH);
        p.add(body, BorderLayout.CENTER);
        return p;
    }

    private void restyle() {
        restyle(getContentPane());
        log.setBackground(CreoLook.panel());
        log.setForeground(CreoLook.text());
        log.setCaretColor(CreoLook.text());
        recolorLog();
        tree.setBackground(CreoLook.panel());
        properties.setBackground(CreoLook.panel());
        propScroll.getViewport().setBackground(CreoLook.panel());
        ribbonCards.setBackground(CreoLook.ribbon());
        for (JPanel p : ribbonPages.values()) {
            p.setBackground(CreoLook.ribbon());
            if (p.getParent() instanceof JViewport v) {
                v.setBackground(CreoLook.ribbon());
            }
        }
        ribbonTabs.setBackground(CreoLook.ribbonTabs());
        for (JLabel t : tabs.values()) {
            styleTab(t);
        }
        status.setForeground(CreoLook.text());
        styleSpinner(eventsSpinner);
        styleSpinner(seedSpinner);
        canvas.repaint();
        updateStatus();             // the column is recolored with the rest, not rebuilt: a field being typed in stays
        repaint();
    }

    private void restyle(Component c) {
        if (c instanceof JPanel p && p.getClientProperty("group") != null) {
            p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, CreoLook.line()),
                BorderFactory.createEmptyBorder(2, 5, 2, 5)));
        }
        if (c instanceof JPanel || c instanceof JSplitPane || c instanceof JScrollPane || c instanceof JViewport) {
            c.setBackground(CreoLook.window());
        }
        if ((c instanceof JLabel l && !tabs.containsValue(l)) || c instanceof JCheckBox || c instanceof JRadioButton || c instanceof Flat) {
            c.setForeground("dim".equals(((JComponent) c).getClientProperty("tone")) ? CreoLook.dim() : CreoLook.text());
        }
        if (c instanceof Container k) {
            for (Component x : k.getComponents()) {
                restyle(x);
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The catalog, from the network's cortex (cached for an instant opening the next time)
    // ------------------------------------------------------------------------------------------------------------------

    /** The platform each language's installed modules were read on (the one holding the most of them). */
    private final transient Map<String, String> installedFrom = new java.util.concurrent.ConcurrentHashMap<>();

    private static Path graphsFolder() {
        return Snn.folder().resolve("graphs");
    }

    private void loadCatalog() {
        final Path cache = graphsFolder().resolve("catalog.json");
        final Path julia = graphsFolder().resolve("catalog-julia.json");
        try {
            if (Files.isRegularFile(cache)) {
                final GraphCatalog c = GraphCatalog.parse(Files.readString(cache, StandardCharsets.UTF_8));
                if (Files.isRegularFile(julia)) {
                    c.takeInstalled(GraphCatalog.parse(Files.readString(julia, StandardCharsets.UTF_8)), "julia");
                }
                applyCatalog(c, false);
            }
        } catch (IOException | RuntimeException stale) {
            // read again below
        }
        worker.submit(() -> {
            try {
                // Every platform this Sphere reaches (Windows, Linux, MacOS, WSL) is read: none is assumed to hold
                // anything. Each language's modules are taken from the platform holding the most of them.
                final Map<String, GraphCatalog> read = new LinkedHashMap<>();
                final Map<String, String> texts = new LinkedHashMap<>();
                for (String side : Snn.startable()) {
                    try {
                        // through the cortex kept running there: started (and warmed) now, it answers :scode at once later
                        String text = servedPlain("catalog", Snn.distroOf(side));
                        if (text == null) {
                            text = cortexJson(List.of("graph", "catalog"), Snn.distroOf(side), 600, line -> { });
                        }
                        if (text != null) {
                            read.put(side, GraphCatalog.parse(text));
                            texts.put(side, text);
                        }
                    } catch (IOException | RuntimeException one) {
                        say("The cells of " + Snn.platform(side) + " could not be read: " + one.getMessage(), true);
                    }
                }
                if (read.isEmpty()) {
                    say("The cortex gave no cells: the palette is Sphere's own", true);
                    return;
                }
                String primary = null;
                int most = -1;
                for (Map.Entry<String, GraphCatalog> e : read.entrySet()) {
                    final int n = e.getValue().installed.values().stream().mapToInt(List::size).sum();
                    if (n > most) {
                        primary = e.getKey();
                        most = n;
                    }
                }
                final GraphCatalog c = read.get(primary);
                GraphSense.warm(c);          // learned here, in the worker: the window shows the catalog without waiting
                installedFrom.clear();
                for (String lang : GraphModel.LANGUAGES) {
                    String best = primary;
                    for (Map.Entry<String, GraphCatalog> e : read.entrySet()) {
                        if (e.getValue().installed.getOrDefault(lang, List.of()).size()
                            > read.get(best).installed.getOrDefault(lang, List.of()).size()) {
                            best = e.getKey();
                        }
                    }
                    if (!best.equals(primary)) {
                        c.takeInstalled(read.get(best), lang);
                    }
                    installedFrom.put(lang, best);
                }
                Files.createDirectories(graphsFolder());
                Files.writeString(cache, texts.get(primary), StandardCharsets.UTF_8);
                final String jl = texts.get(installedFrom.get("julia"));
                if (jl != null && !installedFrom.get("julia").equals(primary)) {
                    Files.writeString(julia, jl, StandardCharsets.UTF_8);
                } else {
                    Files.deleteIfExists(julia);
                }
                SwingUtilities.invokeLater(() -> applyCatalog(c, true));
            } catch (IOException | RuntimeException e) {
                say("The cells of the network could not be read: " + e.getMessage(), true);
            }
        });
    }

    private void applyCatalog(GraphCatalog c, boolean fresh) {
        catalog = c;
        canvas.catalog = c;
        pageCells();
        pageModules();
        restyle();
        showProperties();           // what the catalog says of the cells (deferred while a field is typed in)
        refreshTree();
        canvas.sense();
        canvas.repaint();
        if (fresh) {
            say("Cells read (" + (c.side.isEmpty() ? "Sphere" : Snn.platform(c.side)) + "): " + c.kinds.size() + " kinds of cells; installed: " + c.installed.getOrDefault("cpp", List.of()).size()
                + " C++ modules, " + c.installed.getOrDefault("python", List.of()).size() + " Python modules, "
                + c.installed.getOrDefault("julia", List.of()).size() + " Julia packages" + (c.error == null ? "" : " (" + c.error + ")"), false);
        }
    }

    /** Runs the cortex and answers the JSON it marks with SNNGRAPH, every other line to out. */
    String cortexJson(List<String> args, String distro, long seconds, Consumer<String> out) throws IOException {
        final StringBuilder json = new StringBuilder();
        Snn.cortex(args, distro, seconds, line -> {
            if (line.startsWith("SNNGRAPH ")) {
                json.setLength(0);
                json.append(line, 9, line.length());
            } else {
                out.accept(line);
            }
        }, p -> running = p, extraEnvironment(distro));
        return json.length() == 0 ? null : json.toString();
    }

    /** The figures a run draws go where Sphere's Plots tab shows them. */
    private static Map<String, String> extraEnvironment(String distro) {
        final Map<String, String> env = new LinkedHashMap<>();
        try {
            final Path plots = com.sphere.core.commands.components.rootview.RootPlotsPanel.plotsFolder();
            Files.createDirectories(plots);
            env.put("SPHERE_PLOTS", distro == null ? plots.toString() : MlLink.wslPath(plots));
        } catch (IOException | RuntimeException e) {
            // the figures stay in the run's folder
        }
        return env;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------------------------------------------------------

    private void openLastOrExample() {
        try {
            final Path last = graphsFolder().resolve("last.txt");
            if (Files.isRegularFile(last)) {
                final Path p = Path.of(Files.readString(last, StandardCharsets.UTF_8).trim());
                if (Files.isRegularFile(p)) {
                    load(p);
                    return;
                }
            }
        } catch (IOException | RuntimeException e) {
            // an example instead
        }
        final Path jets = graphsFolder().resolve("jets.snng");
        if (Files.isRegularFile(jets)) {
            load(jets);
        } else {
            example("jets");
        }
    }

    void load(Path p) {
        load(p, p);
    }

    /** A graph read from one file and kept as another (an example becoming one's own graph). */
    private void load(Path from, Path as) {
        try {
            final GraphModel g = GraphModel.read(from);
            if (!as.equals(from)) {
                g.file = as;
                g.name = as.getFileName().toString().replaceFirst("\\.snng$", "");
            }
            canvas.model = g;
            canvas.selection.clear();
            canvas.selectedWire = null;
            if (Files.isRegularFile(as)) {
                remember(as);
            }
            modelChanged();
            g.modified = false;
            updateTitle();
            SwingUtilities.invokeLater(canvas::fit);
            say("Graph " + g.name + " opened: " + g.cells.size() + " cells, " + g.wires.size() + " arrows (" + as + ")", false);
        } catch (IOException | RuntimeException e) {
            say("The graph " + from + " does not open: " + e.getMessage(), true);
        }
    }

    private void remember(Path p) {
        try {
            Files.createDirectories(graphsFolder());
            Files.writeString(graphsFolder().resolve("last.txt"), p.toAbsolutePath().toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            // the next opening starts from an example
        }
    }

    /** An example being written by the cortex (it will replace the graph shown), and what waits for it. */
    private boolean exampleLoading;
    private final transient List<Runnable> afterExample = new ArrayList<>();

    private void exampleDone() {
        exampleLoading = false;
        final List<Runnable> waiting = new ArrayList<>(afterExample);
        afterExample.clear();
        for (Runnable r : waiting) {
            r.run();
        }
    }

    /**
     * An example as the cortex writes it, always the same (graphs/examples/), opened as a graph of one's own: kept
     * under the first free name of the graphs folder once saved or run, so that nothing edited is ever written over.
     */
    private void example(String name) {
        say("The cortex writes the example '" + name + "'...", false);
        exampleLoading = true;
        worker.submit(() -> {
            try {
                final Path pristine = graphsFolder().resolve("examples").resolve(name + ".snng");
                Files.createDirectories(pristine.getParent());
                final String distro = null;          // an example is written by this machine's own cortex
                final String where = distro == null ? pristine.toString() : MlLink.wslPath(pristine);
                cortexJson(List.of("graph", "example", name, where), distro, 300, line -> { });
                SwingUtilities.invokeLater(() -> {
                    try {
                        if (!Files.isRegularFile(pristine)) {
                            say("The example was not written", true);
                            return;
                        }
                        if (!askSave()) {
                            return;
                        }
                        Path target = graphsFolder().resolve(name + ".snng");
                        for (int k = 2; Files.exists(target) && k < 1000; k++) {
                            target = graphsFolder().resolve(name + "-" + k + ".snng");
                        }
                        load(pristine, target);
                    } finally {
                        exampleDone();
                    }
                });
            } catch (IOException | RuntimeException e) {
                say("The example could not be written: " + e.getMessage(), true);
                SwingUtilities.invokeLater(this::exampleDone);
            }
        });
    }

    private void newGraph() {
        if (!askSave()) {
            return;
        }
        final GraphModel g = new GraphModel();
        g.name = "graph";
        lastBuild = null;
        canvas.model = g;
        canvas.selection.clear();
        canvas.selectedWire = null;
        modelChanged();
        g.modified = false;
        updateTitle();
        canvas.fit();
    }

    private void openDialog() {
        if (!askSave()) {
            return;
        }
        final JFileChooser ch = new JFileChooser(graphsFolder().toFile());
        ch.setFileFilter(new FileNameExtensionFilter("Sphere graphs (*.snng)", "snng"));
        if (ch.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            load(ch.getSelectedFile().toPath());
        }
    }

    private boolean save() {
        final GraphModel g = canvas.model;
        if (g.file == null) {
            return saveAs();
        }
        try {
            g.write(g.file);
            remember(g.file);
            updateTitle();
            say("Saved: " + g.file, false);
            return true;
        } catch (IOException e) {
            say("Not saved: " + e.getMessage(), true);
            return false;
        }
    }

    /** What Save as writes: the graph, or the program it is written as in one language. */
    private static final String[][] SAVE_KINDS = {
        {"snng", "Sphere graph (*.snng)", "snng"},
        {"cpp", "C++ program (*.cpp, *.cxx, *.cc, *.C)", "cpp", "cxx", "cc", "C"},
        {"python", "Python program (*.py)", "py"},
        {"julia", "Julia program (*.jl)", "jl"},
    };

    /** The language a file's extension names (cpp, python, julia), "snng" for a graph, null for neither. */
    private static String kindOfFile(String name) {
        final int dot = name.lastIndexOf('.');
        final String ext = dot < 0 ? "" : name.substring(dot + 1);
        for (String[] k : SAVE_KINDS) {
            for (int i = 2; i < k.length; i++) {
                if (k[i].equals(ext) || !"C".equals(k[i]) && k[i].equalsIgnoreCase(ext)) {
                    return k[0];
                }
            }
        }
        return null;
    }

    private boolean saveAs() {
        final JFileChooser ch = new JFileChooser(graphsFolder().toFile());
        ch.setAcceptAllFileFilterUsed(false);
        final List<FileNameExtensionFilter> filters = new ArrayList<>();
        for (String[] k : SAVE_KINDS) {
            final FileNameExtensionFilter f = new FileNameExtensionFilter(k[1], java.util.Arrays.copyOfRange(k, 2, k.length));
            filters.add(f);
            ch.addChoosableFileFilter(f);
        }
        ch.setFileFilter(filters.get(0));
        ch.setSelectedFile(graphsFolder().resolve(canvas.model.name + ".snng").toFile());
        ch.addPropertyChangeListener(JFileChooser.FILE_FILTER_CHANGED_PROPERTY, e -> {   // the name follows the kind chosen
            final int k = filters.indexOf(ch.getFileFilter());
            if (k >= 0) {
                final java.io.File was = ch.getSelectedFile();
                final String base = (was == null ? canvas.model.name : was.getName()).replaceFirst("\\.[^.]*$", "");
                ch.setSelectedFile(new java.io.File(ch.getCurrentDirectory(), base + "." + SAVE_KINDS[k][2]));
            }
        });
        if (ch.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return false;
        }
        Path p = ch.getSelectedFile().toPath();
        String kind = kindOfFile(p.getFileName().toString());
        if (kind == null) {          // no extension of its own: the kind chosen in the dialog gives it
            final int k = Math.max(0, filters.indexOf(ch.getFileFilter()));
            kind = SAVE_KINDS[k][0];
            p = p.resolveSibling(p.getFileName() + "." + SAVE_KINDS[k][2]);
        }
        if (!"snng".equals(kind)) {
            return saveProgram(p, kind);
        }
        canvas.model.name = p.getFileName().toString().replaceFirst("\\.snng$", "");
        canvas.model.file = p;
        return save();
    }

    /**
     * The graph written as a program in one language and saved there: the cortex writes it (on the platform that will
     * run it), the graph itself kept beside as it is. True when the writing has started.
     */
    private boolean saveProgram(Path target, String lang) {
        if (canvas.model.cells.isEmpty()) {
            say("An empty graph is no program: add cells first", true);
            return false;
        }
        if (Files.exists(target) && JOptionPane.showConfirmDialog(this, target.getFileName() + " exists. Replace it?",
            "Save as", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return false;
        }
        if (!saveQuietly()) {
            return false;
        }
        say("Writing " + canvas.model.name + " in " + languageTitle(lang) + " to " + target + "...", false);
        final ProgramAsk ask = programAsk(lang);
        worker.submit(() -> {
            try {
                final String json = programJson(ask);
                if (json == null) {
                    say("Not saved: the cortex wrote nothing in " + languageTitle(lang), true);
                    return;
                }
                final JsonObject m = (JsonObject) Json.parse(json);
                final String text = Json.text(m, "text", "");
                if (text.isEmpty()) {
                    say("Not saved: this graph cannot be written in " + languageTitle(lang)
                        + (m.get("error") == null ? "" : ": " + m.get("error")), true);
                    return;
                }
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Files.writeString(target, text, StandardCharsets.UTF_8);
                say("✓ Saved as " + languageTitle(lang) + ": " + target + "   (':snn run " + target.getFileName()
                    + "' runs it with its modules, on " + placement(lang).platform() + ")", false);
            } catch (IOException | RuntimeException e) {
                say("Not saved: " + e.getMessage(), true);
            }
        });
        return true;
    }

    /** The graph on disk for the cortex: its own file, or one in the graphs folder, without asking. */
    boolean saveQuietly() {
        final GraphModel g = canvas.model;
        try {
            if (g.file == null) {
                final String base = g.name.replaceAll("[^A-Za-z0-9_.-]", "_");
                Path f = graphsFolder().resolve(base + ".snng");
                for (int k = 2; Files.exists(f) && k < 1000; k++) {
                    f = graphsFolder().resolve(base + "-" + k + ".snng");
                }
                g.file = f;
            }
            g.write(g.file);
            remember(g.file);
            updateTitle();
            return true;
        } catch (IOException e) {
            say("The graph could not be written: " + e.getMessage(), true);
            return false;
        }
    }

    private boolean askSave() {
        if (!canvas.model.modified || canvas.model.cells.isEmpty()) {
            return true;
        }
        final int a = JOptionPane.showConfirmDialog(this, "Save the changes of the graph '" + canvas.model.name + "'?",
            "Sphere Neural Network", JOptionPane.YES_NO_CANCEL_OPTION);
        return a == JOptionPane.NO_OPTION || (a == JOptionPane.YES_OPTION && save());
    }

    private void close() {
        if (askSave()) {
            stop();
            UIManager.getDefaults().removePropertyChangeListener(themeListener);
            link.close();
            for (GraphServer server : servers.values()) {
                server.close();
            }
            java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().removePropertyChangeListener("permanentFocusOwner", focusWatch);
            dispose();
            current = null;
        }
    }

    private void undo() {
        if (canvas.model.undo()) {
            canvas.selection.clear();
            canvas.selectedWire = null;
            modelChanged();
        }
    }

    private void redo() {
        if (canvas.model.redo()) {
            canvas.selection.clear();
            canvas.selectedWire = null;
            modelChanged();
        }
    }

    private void updateTitle() {
        final GraphModel g = canvas.model;
        setTitle("Sphere Neural Network — " + g.name + (g.modified ? " *" : "") + (g.file == null ? "" : "  (" + g.file.getFileName() + ")"));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Listener of the canvas
    // ------------------------------------------------------------------------------------------------------------------

    @Override
    public void selectionChanged() {
        link.cellSelected(canvas.selection.size() == 1 && canvas.selectedWire == null ? canvas.selection.iterator().next() : null);
        canvas.sense();
        showProperties();
        updateStatus();
        followProperties(true);
    }

    /** The doctor's look at the graph as it is now: its problems, and their marks on the cells. */
    private void examine() {
        problems = GraphDoctor.examine(canvas.model, catalog, new GraphPlanner(catalog), language, canvas::reach);
        canvas.marks = GraphDoctor.marks(problems);
    }

    @Override
    public void modelChanged() {
        examine();
        canvas.sense();
        link.graphChanged();      // the program in :scode follows (not when the change came from it)
        refreshTree();
        updateTitle();
        updateStatus();
        refreshing = true;
        try {
            if (eventsSpinner != null) {
                eventsSpinner.setValue(Math.max(1, canvas.model.events));
                seedSpinner.setValue(Math.max(1L, canvas.model.seed));
            }
        } finally {
            refreshing = false;
        }
        showProperties();
        followProperties(false);
        canvas.repaint();
    }

    @Override
    public void say(String raw, boolean problem) {
        final String message = Snn.plain(raw);      // Windows, Linux or MacOS: never a distribution's name
        SwingUtilities.invokeLater(() -> {
            append(message + "\n", problem ? "error" : message.startsWith("✓") ? "good" : "normal");
            status.setText(CreoLook.label(message.length() > 160 ? message.substring(0, 159) + "…" : message, status.getFont()));
            status.setForeground(problem ? CreoLook.error() : CreoLook.text());
        });
    }

    @Override
    public void openProperties() {
        PropertiesWindow.open(this);          // the side panel already shows the selection: it is left as it is
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The Properties window: what the right button and a double click open (Alt+Enter too)
    // ------------------------------------------------------------------------------------------------------------------

    private JDialog propertiesDialog;
    private JTabbedPane propertiesTabs;
    private JCheckBox propertiesFollow;
    private transient Object propertiesSubject;            // the cell, the arrow, the cells or the graph shown
    private transient Object shownSubject;
    private Rectangle propertiesBounds;

    /** Builds a panel with the side panel's own builders, as wide as the window it goes in. */
    private Props built(Runnable builder, int width) {
        final Props saved = properties;
        final int savedWidth = noteWidthFor;
        final Props p = new Props();
        properties = p;
        noteWidthFor = width;
        try {
            builder.run();
        } finally {
            properties = saved;
            noteWidthFor = savedWidth;
        }
        p.add(Box.createVerticalGlue());
        restyle(p);
        p.setBackground(CreoLook.panel());
        return p;
    }

    private static JScrollPane scrolled(JComponent c) {
        final JScrollPane s = new JScrollPane(c, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        s.setBorder(BorderFactory.createEmptyBorder());
        s.getVerticalScrollBar().setUnitIncrement(18);
        return s;
    }

    /** What the window shows: the arrow, the cell, the cells or the graph selected. */
    private Object currentSubject() {
        if (canvas.selectedWire != null) {
            return canvas.selectedWire;
        }
        if (canvas.selection.size() == 1) {
            return canvas.selection.iterator().next();
        }
        if (canvas.selection.size() > 1) {
            return List.copyOf(canvas.selection);
        }
        return canvas.model;
    }

    private static final class PropertiesWindow {
        private PropertiesWindow() {
        }

        static void open(GraphWindow w) {
            if (w.propertiesDialog == null) {
                w.makePropertiesDialog();
            }
            w.propertiesSubject = w.currentSubject();
            w.fillProperties();
            if (!w.propertiesDialog.isVisible()) {
                w.propertiesDialog.setVisible(true);
            }
            w.propertiesDialog.toFront();
            w.propertiesDialog.requestFocus();
        }
    }

    private void makePropertiesDialog() {
        final JDialog d = new JDialog(this, "Properties", false);
        d.setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        propertiesTabs = new JTabbedPane();
        propertiesTabs.addChangeListener(e -> {     // a tab is built the first time it is shown, not before
            if (!propertiesFilling) {
                buildTab(propertiesTabs.getSelectedComponent());
            }
        });
        propertiesFollow = new JCheckBox("Follow the selection", true);
        propertiesFollow.setOpaque(false);
        propertiesFollow.setToolTipText("Checked: the window shows what is selected on the graphics area. Unchecked: it stays on this one.");
        final JButton close = new JButton("Close");
        close.addActionListener(e -> d.setVisible(false));
        final JPanel south = new JPanel(new BorderLayout());
        south.setBorder(BorderFactory.createEmptyBorder(4, 10, 6, 10));
        south.add(propertiesFollow, BorderLayout.WEST);
        south.add(close, BorderLayout.EAST);
        d.getContentPane().setLayout(new BorderLayout());
        d.getContentPane().add(propertiesTabs, BorderLayout.CENTER);
        d.getContentPane().add(south, BorderLayout.SOUTH);
        d.getRootPane().registerKeyboardAction(e -> d.setVisible(false), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        reflowProperties.setRepeats(false);          // once after a resize, never again by itself
        d.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentMoved(ComponentEvent e) {
                propertiesBounds = d.getBounds();
            }

            @Override
            public void componentResized(ComponentEvent e) {
                propertiesBounds = d.getBounds();
                if (d.isVisible() && Math.abs(d.getWidth() - propertiesWidth) > 8) {   // only a new width reflows the text
                    reflowProperties.restart();
                }
            }
        });
        if (propertiesBounds != null) {
            d.setBounds(propertiesBounds);
        } else {
            d.setSize(520, 640);
            final Point at = getLocationOnScreen();
            d.setLocation(at.x + getWidth() - 560, at.y + 90);
        }
        propertiesDialog = d;
    }

    private final Timer reflowProperties = new Timer(180, e -> fillProperties());
    private int propertiesWidth;
    private boolean propertiesPending;
    private boolean propertiesFilling;
    private final transient Map<Component, Runnable> propertiesLazy = new java.util.HashMap<>();
    private final transient Map<String, Integer> propertiesScrolled = new LinkedHashMap<>();

    /** A tab whose content is made when it is first shown (an HTML label costs: four tabs at once were too slow). */
    private void tab(String title, Runnable builder, int width) {
        final JScrollPane holder = scrolled(new JPanel());
        final String key = title.replace(" ■", "");
        propertiesLazy.put(holder, () -> {
            holder.setViewportView(built(builder, width));
            final Integer v = propertiesScrolled.get(key);       // read where it was left
            if (v != null) {
                SwingUtilities.invokeLater(() -> holder.getVerticalScrollBar().setValue(v));
            }
        });
        propertiesTabs.addTab(title, holder);
    }

    private void buildTab(Component c) {
        final Runnable r = c == null ? null : propertiesLazy.remove(c);
        if (r != null) {
            r.run();
        }
    }

    /** One rebuild of the window for any number of changes in a row, after the event that made them. */
    private void requestProperties() {
        if (propertiesPending || propertiesDialog == null || !propertiesDialog.isVisible()) {
            return;
        }
        propertiesPending = true;
        SwingUtilities.invokeLater(() -> {
            propertiesPending = false;
            fillProperties();
        });
    }

    /** The window shown again: on what it shows, on the tab it was on. */
    private void fillProperties() {
        if (propertiesDialog == null) {
            return;
        }
        final int tab = Math.max(0, propertiesTabs.getSelectedIndex());
        final String tabTitle = propertiesTabs.getTabCount() > tab ? propertiesTabs.getTitleAt(tab) : "";
        for (int i = 0; i < propertiesTabs.getTabCount(); i++) {          // each tab kept where it was read
            if (propertiesTabs.getComponentAt(i) instanceof JScrollPane sp && !propertiesLazy.containsKey(sp)) {
                propertiesScrolled.put(propertiesTabs.getTitleAt(i).replace(" ■", ""), sp.getVerticalScrollBar().getValue());
            }
        }
        if (propertiesSubject != shownSubject) {        // another subject is read from its top
            propertiesScrolled.clear();
            shownSubject = propertiesSubject;
        }
        propertiesFilling = true;
        propertiesLazy.clear();
        propertiesTabs.removeAll();
        propertiesWidth = propertiesDialog.getWidth();
        final int width = Math.max(260, propertiesDialog.getWidth() - 60);
        final Object s = propertiesSubject;
        if (s instanceof Cell c && canvas.model.cells.contains(c)) {
            propertiesDialog.setTitle("Properties — " + c.title + " (" + c.id + ")");
            tab("General", () -> cellProperties(c), width);
            tab("Connections", () -> connectionsOf(c), width);
            tab("Platforms", () -> platformsOf(c), width);
            tab(c.error != null ? "Last run ■" : "Last run", () -> lastRunOf(c), width);
        } else if (s instanceof Wire x && canvas.model.wires.contains(x)) {
            propertiesDialog.setTitle("Properties — arrow " + x.from + " → " + x.to);
            tab("General", () -> wireProperties(x), width);
        } else if (s instanceof List<?> many) {
            final List<Cell> cells = many.stream().filter(o -> o instanceof Cell c && canvas.model.cells.contains(c)).map(o -> (Cell) o).toList();
            propertiesDialog.setTitle("Properties — " + cells.size() + " cells");
            tab("Together", () -> cellsTogether(cells), width);
        } else {
            propertiesSubject = canvas.model;
            propertiesDialog.setTitle("Properties — graph " + canvas.model.name);
            tab("General", this::graphProperties, width);
            tab("Platforms", this::platformsOfGraph, width);
        }
        for (int i = 0; i < propertiesTabs.getTabCount(); i++) {
            if (propertiesTabs.getTitleAt(i).startsWith(tabTitle.replace(" ■", "")) && !tabTitle.isEmpty()) {
                propertiesTabs.setSelectedIndex(i);
                break;
            }
        }
        propertiesFilling = false;
        buildTab(propertiesTabs.getSelectedComponent());          // the one tab shown, built now
        propertiesDialog.getContentPane().setBackground(CreoLook.panel());
        propertiesDialog.revalidate();
        propertiesDialog.repaint();
    }

    /**
     * After a selection or a change of the graph: the window follows -- once, after the event -- unless one is typing
     * in it. A "selection" that selects the same thing (a zoom, a fit) changes nothing in it.
     */
    private void followProperties(boolean selectionMoved) {
        if (propertiesDialog == null || !propertiesDialog.isVisible()) {
            return;
        }
        final Component focus = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (focus instanceof javax.swing.text.JTextComponent && SwingUtilities.isDescendingFrom(focus, propertiesDialog)) {
            return;
        }
        if (selectionMoved) {
            if (!propertiesFollow.isSelected()) {
                return;
            }
            final Object now = currentSubject();
            if (sameSubject(now, propertiesSubject)) {
                return;
            }
            propertiesSubject = now;
        }
        requestProperties();
    }

    private static boolean sameSubject(Object a, Object b) {
        if (a instanceof List<?> x && b instanceof List<?> y) {
            return new java.util.HashSet<>(x).equals(new java.util.HashSet<>(y));
        }
        return a == b;
    }

    // ---- Connections: what feeds a cell, where it goes, and the arrows the graph is missing ----------------------------

    private void connectionsOf(Cell c) {
        final GraphModel g = canvas.model;
        properties.add(heading("Inputs"));
        final List<PortInfo> ins = canvas.inputs(c);
        if (ins.isEmpty()) {
            properties.add(note("None: the cell starts a chain."));
        }
        for (PortInfo in : ins) {
            final List<Wire> feeding = g.wires.stream().filter(w -> w.isData() && c.id.equals(w.toCell()) && in.name().equals(w.toPort())).toList();
            if (!feeding.isEmpty()) {
                for (Wire w : feeding) {
                    jump("● " + in.name() + " (" + in.type() + ")  ←  " + w.from, g.cell(w.fromCell()));
                }
                continue;
            }
            properties.add(note((in.optional() ? "<font color='#8A8F98'>○ " : "<font color='#D93636'>■ ") + esc(in.name()) + " ("
                + esc(in.type()) + ")" + (in.optional() ? " — optional, not fed" : " — not fed") + "</font>"));
            // The outputs of the graph that could feed it, nearest first: one click draws the arrow.
            final List<Object[]> could = new ArrayList<>();
            for (Cell o : g.cells) {
                if (o == c) {
                    continue;
                }
                for (PortInfo out : canvas.outputs(o)) {
                    if (catalog.accepts(in.type(), out.type()) && !reaches(c, o)) {
                        could.add(new Object[]{o, out, Math.hypot(o.x - c.x, o.y - c.y) - (in.type().equals(out.type()) ? 1e6 : 0)});
                    }
                }
            }
            could.sort(java.util.Comparator.comparingDouble(o -> (double) o[2]));
            for (Object[] o : could.subList(0, Math.min(3, could.size()))) {
                final Cell from = (Cell) o[0];
                final PortInfo out = (PortInfo) o[1];
                final JButton b = new JButton("Connect from " + from.title + " · " + out.name() + " (" + out.type() + ")", CreoLook.icon("doctor", 14));
                b.setAlignmentX(Component.LEFT_ALIGNMENT);
                b.addActionListener(e -> {
                    g.remember();
                    final GraphModel.Wire w = new GraphModel.Wire();
                    w.from = from.id + "." + out.name();
                    w.to = c.id + "." + in.name();
                    g.wires.add(w);
                    g.modified = true;
                    modelChanged();
                    say("Arrow drawn: " + w.from + " → " + w.to, false);
                });
                properties.add(b);
                properties.add(Box.createVerticalStrut(3));
            }
            if (could.isEmpty() && !in.optional()) {
                properties.add(note("No output of the graph gives " + esc(in.type()) + ": add a cell that makes it (type its name on the graphics area)."));
            }
        }
        properties.add(heading("Outputs"));
        final List<PortInfo> outs = canvas.outputs(c);
        if (outs.isEmpty()) {
            properties.add(note("None: the cell ends a chain."));
        }
        for (PortInfo out : outs) {
            final List<Wire> going = g.wires.stream().filter(w -> w.isData() && c.id.equals(w.fromCell()) && out.name().equals(w.fromPort())).toList();
            if (going.isEmpty()) {
                properties.add(note("<font color='#8A8F98'>○ " + esc(out.name()) + " (" + esc(out.type()) + ") — goes nowhere</font>"));
            }
            for (Wire w : going) {
                jump("● " + out.name() + " (" + out.type() + ")  →  " + w.to, g.cell(w.toCell()));
            }
        }
        final List<Wire> control = g.wires.stream().filter(w -> !w.isData() && (c.id.equals(w.fromCell()) || c.id.equals(w.toCell()))).toList();
        if (!control.isEmpty()) {
            properties.add(heading("Control"));
            for (Wire w : control) {
                final boolean leaves = c.id.equals(w.fromCell());
                jump(catalog.functionTitles.getOrDefault(w.function, w.function) + (leaves ? "  →  " + w.to : "  ←  " + w.from)
                    + (w.condition == null || w.condition.isBlank() ? "" : "   [" + w.condition + "]"), g.cell(leaves ? w.toCell() : w.fromCell()));
            }
        }
        final int up = upstream(c).size();
        final int down = downstream(c).size();
        properties.add(heading("In the graph"));
        properties.add(note(up + " cell" + (up == 1 ? "" : "s") + " run before it, " + down + " after it depend" + (down == 1 ? "s" : "")
            + " on it" + (down == 0 ? "" : ": a change here is seen by " + down + " cell" + (down == 1 ? "" : "s")) + "."));
    }

    /** A line that, clicked, selects and shows its cell: drawn as a link, in every theme. */
    private void jump(String text, Cell to) {
        final JButton b = new JButton(text);
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setBorderPainted(false);
        b.setContentAreaFilled(false);
        b.setFocusPainted(false);
        b.setOpaque(false);
        b.setForeground(to == null ? CreoLook.text() : CreoLook.preselected());
        b.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 0));
        b.setFont(CreoLook.ui(11.5f, false));
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        b.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        if (to != null) {
            b.setToolTipText("Select " + to.title);
            b.addActionListener(e -> {
                canvas.select(to);
                canvas.center(to);
            });
        }
        properties.add(b);
    }

    private java.util.Set<Cell> upstream(Cell c) {
        return walk(c, true);
    }

    private java.util.Set<Cell> downstream(Cell c) {
        return walk(c, false);
    }

    private java.util.Set<Cell> walk(Cell start, boolean up) {
        final java.util.Set<Cell> seen = new java.util.LinkedHashSet<>();
        final java.util.ArrayDeque<Cell> todo = new java.util.ArrayDeque<>(List.of(start));
        while (!todo.isEmpty()) {
            final Cell c = todo.pop();
            for (Wire w : canvas.model.wires) {
                final String next = up ? (c.id.equals(w.toCell()) ? w.fromCell() : null) : (c.id.equals(w.fromCell()) ? w.toCell() : null);
                final Cell n = next == null ? null : canvas.model.cell(next);
                if (n != null && n != start && seen.add(n)) {
                    todo.push(n);
                }
            }
        }
        return seen;
    }

    /** True when an arrow from 'from' to 'to' would close a loop: 'from' already depends on 'to'. */
    private boolean reaches(Cell to, Cell from) {
        return upstream(from).contains(to);
    }

    // ---- Platforms: where the cell's modules are, in which version, reached by which language ------------------------

    private java.util.Set<String> modulesOf(Cell c) {
        final java.util.Set<String> out = new java.util.TreeSet<>();
        final Kind k = canvas.kindOf(c);
        if (k != null && k.module() != null && !k.module().isBlank()) {
            out.add(k.module());
        }
        out.addAll(c.libraryNeurons);
        return out;
    }

    private void platformsOf(Cell c) {
        platformsFor(modulesOf(c), "this cell");
    }

    private void platformsOfGraph() {
        platformsFor(graphModules(), "the graph");
    }

    private void platformsFor(java.util.Collection<String> modules, String what) {
        final List<Snn.Neuron> all;
        try {
            all = Snn.everyNeuron();
        } catch (RuntimeException e) {
            properties.add(note("The network has not been read yet: ':snn detect'."));
            return;
        }
        properties.add(heading("Where " + what + " runs"));
        for (String l : GraphModel.LANGUAGES) {
            final Snn.Placement p = Snn.place(l, modules, Snn.side());
            properties.add(note("<b>" + languageTitle(l) + "</b> → " + esc(p.summary())
                + (p.missing().isEmpty() ? "" : " <font color='#D93636'>· held nowhere: " + esc(String.join(", ", p.missing())) + "</font>")));
        }
        boolean any = false;
        for (String m : modules) {
            final String id = Snn.neuronId(m);
            final List<Snn.Neuron> found = all.stream().filter(n -> n.id().equals(id)).toList();
            if (found.isEmpty()) {
                continue;
            }
            if (!any) {
                properties.add(heading("Modules, platform by platform"));
                any = true;
            }
            final StringBuilder b = new StringBuilder("<b>" + esc(found.get(0).title().isBlank() ? id : found.get(0).title()) + "</b><br>");
            final java.util.Set<String> versions = new java.util.TreeSet<>();
            for (Snn.Neuron n : found) {
                versions.add(n.version());
                b.append("&nbsp;&nbsp;").append(esc(Snn.platform(n.side()))).append(" &nbsp; ").append(esc(n.version()))
                    .append(" &nbsp; <i>").append(esc(n.languages().replace(",", ", "))).append("</i><br>");
            }
            if (versions.size() > 1) {      // the platforms disagree: what the languages compare may differ by that much
                b.append("<font color='#C48A00'>▲ not the same version everywhere: results held across platforms may differ</font>");
            }
            properties.add(note(b.toString()));
        }
        if (!any) {
            properties.add(note("Sphere's own cells: they run on every platform, in every language."));
        }
    }

    // ---- Last run: what the cell gave -------------------------------------------------------------------------------------

    private void lastRunOf(Cell c) {
        if (c.error == null && c.summary == null && (c.result == null || c.result.isEmpty())) {
            properties.add(heading("Not run yet"));
            properties.add(note("Run the graph (F5): what this cell gives is shown here, value by value."));
            return;
        }
        if (c.error != null) {
            properties.add(heading("Error"));
            properties.add(note("<font color='#D93636'><b>" + esc(c.error) + "</b></font>"));
        }
        if (c.summary != null) {
            properties.add(heading("Summary"));
            properties.add(note("<font color='#2E9E44'>" + esc(c.summary) + "</font>"));
        }
        if (c.result != null && !c.result.isEmpty()) {
            properties.add(heading("Values"));
            for (Map.Entry<String, Object> e : c.result.entrySet()) {
                properties.add(note("<b>" + esc(e.getKey()) + "</b> &nbsp; " + esc(shortValue(e.getValue()))));
            }
            final JButton copy = new JButton("Copy the values", CreoLook.icon("copy", 14));
            copy.setAlignmentX(Component.LEFT_ALIGNMENT);
            copy.addActionListener(e -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(String.valueOf(c.result)), null);
                say("Copied: the values of " + c.title, false);
            });
            properties.add(Box.createVerticalStrut(6));
            properties.add(copy);
        }
    }

    /** A value as one line: a number as it is, a list by its size, its first elements and its range. */
    private static String shortValue(Object v) {
        if (v instanceof List<?> l) {
            final StringBuilder s = new StringBuilder(l.size() + " values: ");
            double lo = Double.POSITIVE_INFINITY;
            double hi = Double.NEGATIVE_INFINITY;
            boolean numbers = !l.isEmpty();
            for (int i = 0; i < l.size(); i++) {
                if (i < 6) {
                    s.append(i == 0 ? "" : ", ").append(l.get(i) instanceof Number n ? number(n) : String.valueOf(l.get(i)));
                }
                if (l.get(i) instanceof Number n) {
                    lo = Math.min(lo, n.doubleValue());
                    hi = Math.max(hi, n.doubleValue());
                } else {
                    numbers = false;
                }
            }
            return s.append(l.size() > 6 ? ", …" : "").append(numbers ? "   [" + number(lo) + " … " + number(hi) + "]" : "").toString();
        }
        if (v instanceof Map<?, ?> m) {
            return m.size() + " entries: " + String.valueOf(m).substring(0, Math.min(300, String.valueOf(m).length()));
        }
        return v instanceof Number n ? number(n) : String.valueOf(v);
    }

    // ---- Several cells: what they share, set at once ------------------------------------------------------------------

    private void cellsTogether(List<Cell> cells) {
        properties.add(heading(cells.size() + " cells selected"));
        final Map<String, Integer> kinds = new LinkedHashMap<>();
        for (Cell c : cells) {
            kinds.merge(c.kind, 1, Integer::sum);
        }
        final StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Integer> e : kinds.entrySet()) {
            final Kind k = catalog.kind(e.getKey());
            b.append(e.getValue()).append(" × ").append(esc(k == null ? e.getKey() : k.title())).append("<br>");
        }
        properties.add(note(b.toString()));
        // The parameters every cell selected has, by name and type: one editor sets them all.
        List<ParamInfo> shared = null;
        for (Cell c : cells) {
            final Kind k = canvas.kindOf(c);
            final List<ParamInfo> mine = k == null ? List.of() : k.params();
            shared = shared == null ? new ArrayList<>(mine)
                : new ArrayList<>(shared.stream().filter(p -> mine.stream().anyMatch(q -> q.name().equals(p.name()) && q.type().equals(p.type()))).toList());
        }
        if (shared == null || shared.isEmpty()) {
            properties.add(note("They have no parameter in common."));
        } else {
            properties.add(heading("Parameters they share: set once, set for all"));
            for (ParamInfo p : shared) {
                row(p.name(), bulkEditor(cells, p));
            }
        }
        final java.util.Set<String> modules = new java.util.TreeSet<>();
        for (Cell c : cells) {
            modules.addAll(modulesOf(c));
        }
        platformsFor(modules, "these cells");
    }

    private JComponent bulkEditor(List<Cell> cells, ParamInfo p) {
        final java.util.Set<String> values = new java.util.LinkedHashSet<>();
        for (Cell c : cells) {
            values.add(String.valueOf(c.params.getOrDefault(p.name(), p.fallback())));
        }
        final boolean mixed = values.size() > 1;
        final String first = values.iterator().next();
        final Consumer<Object> setAll = v -> {
            for (Cell c : cells) {
                c.params.put(p.name(), v);
            }
        };
        switch (p.type()) {
            case "bool" -> {
                final JCheckBox b = new JCheckBox(mixed ? "(mixed)" : "", !mixed && "true".equalsIgnoreCase(first));
                b.setOpaque(false);
                b.addActionListener(e -> {
                    canvas.model.remember();
                    setAll.accept(b.isSelected());
                    b.setText("");
                    modelChanged();
                });
                return b;
            }
            case "choice" -> {
                final List<String> items = new ArrayList<>(p.choices());
                if (mixed) {
                    items.add(0, "(mixed)");
                }
                final JComboBox<String> box = new JComboBox<>(items.toArray(new String[0]));
                box.setSelectedItem(mixed ? "(mixed)" : first);
                box.addActionListener(e -> {
                    if (!"(mixed)".equals(box.getSelectedItem())) {
                        canvas.model.remember();
                        setAll.accept(String.valueOf(box.getSelectedItem()));
                        modelChanged();
                    }
                });
                return box;
            }
            case "number", "integer" -> {
                final JTextField f = new JTextField(mixed ? "" : number(cells.get(0).params.getOrDefault(p.name(), p.fallback())));
                f.setToolTipText(mixed ? "Mixed: " + String.join(", ", values) : null);
                onEdit(f, () -> {
                    try {
                        final double x = Double.parseDouble(f.getText().trim().replace(',', '.'));
                        setAll.accept("integer".equals(p.type()) ? (Object) Math.round(x) : (Object) x);
                        f.setForeground(UIManager.getColor("TextField.foreground"));
                    } catch (NumberFormatException e) {
                        f.setForeground(CreoLook.error());
                    }
                });
                return f;
            }
            default -> {
                final JTextField f = new JTextField(mixed ? "" : first);
                f.setToolTipText(mixed ? "Mixed: " + String.join(", ", values) : null);
                onEdit(f, () -> setAll.accept(f.getText()));
                return f;
            }
        }
    }

    private static Color colorOf(String kind) {
        return switch (kind) {
            case "error" -> CreoLook.error();
            case "good" -> CreoLook.good();
            default -> CreoLook.text();
        };
    }

    private void append(String text, String kind) {
        final SimpleAttributeSet a = new SimpleAttributeSet();
        a.addAttribute(LOG_KIND, kind);
        StyleConstants.setForeground(a, colorOf(kind));
        try {
            final StyledDocument d = log.getStyledDocument();
            d.insertString(d.getLength(), text, a);
            if (d.getLength() > 400_000) {
                d.remove(0, d.getLength() - 300_000);
            }
            log.setCaretPosition(d.getLength());
        } catch (BadLocationException e) {
            // the log is only a log
        }
    }

    /** The messages in the colors of the theme now in force. */
    private void recolorLog() {
        final StyledDocument d = log.getStyledDocument();
        final List<int[]> runs = new ArrayList<>();
        final List<String> kinds = new ArrayList<>();
        final Element root = d.getDefaultRootElement();
        for (int i = 0; i < root.getElementCount(); i++) {
            final Element para = root.getElement(i);
            for (int j = 0; j < para.getElementCount(); j++) {
                final Element run = para.getElement(j);
                final Object kind = run.getAttributes().getAttribute(LOG_KIND);
                if (kind != null) {
                    runs.add(new int[]{run.getStartOffset(), run.getEndOffset() - run.getStartOffset()});
                    kinds.add(String.valueOf(kind));
                }
            }
        }
        for (int i = 0; i < runs.size(); i++) {
            final SimpleAttributeSet a = new SimpleAttributeSet();
            StyleConstants.setForeground(a, colorOf(kinds.get(i)));
            d.setCharacterAttributes(runs.get(i)[0], runs.get(i)[1], a, false);
        }
    }

    private String placedFor = "";
    private String placedLabel = "";

    /** The platform the current language's program would run on, worked out again only when the graph's modules change. */
    private String placementLabel() {
        final String key = language + "|" + graphModules() + "|" + Snn.startable();
        if (!key.equals(placedFor)) {
            final Snn.Placement p = placement(language);
            placedLabel = p.summary() + (p.missing().isEmpty() ? "" : ", " + p.missing().size() + " held nowhere");
            placedFor = key;
        }
        return placedLabel;
    }

    private void updateStatus() {
        final GraphModel g = canvas.model;
        final String sel = canvas.selectedWire != null ? "arrow " + canvas.selectedWire.from + " → " + canvas.selectedWire.to
            : canvas.selection.isEmpty() ? g.cells.size() + " cells, " + g.wires.size() + " arrows" : canvas.selection.size() + " selected";
        statusRight.setText((errors() == 0 ? "" : errors() + " problem" + (errors() > 1 ? "s" : "") + "   ·   ") + sel
            + "   ·   " + canvas.languageName() + " → " + placementLabel()
            + (link.linked() ? "   ·   " + link.state() : "")
            + "   ·   zoom " + Math.round(canvas.zoom * 100) + " %");
        statusRight.setForeground(link.diverged() ? new Color(0xC48A00) : CreoLook.dim());
    }

    private void setLanguage(String lang) {
        language = lang;
        canvas.language = lang;
        canvas.sense();          // what is proposed depends on what the language reaches
        for (Map.Entry<String, Flat> e : languageButtons.entrySet()) {
            e.getValue().on = e.getKey().equals(lang);
            e.getValue().repaint();
        }
        examine();
        canvas.repaint();
        updateStatus();
        showProperties();
        final long absent = canvas.model.cells.stream().filter(c -> canvas.reach(c).isEmpty()).count();
        say("The program in " + canvas.languageName() + (absent == 0 ? ": every cell is reached in it" : ": " + absent
            + " cell(s) not reached in it (red chip)"), absent > 0);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The model tree
    // ------------------------------------------------------------------------------------------------------------------

    private void refreshTree() {
        refreshing = true;
        try {
            treeRoot.removeAllChildren();
            treeRoot.setUserObject(canvas.model.name);
            final Map<String, DefaultMutableTreeNode> roles = new LinkedHashMap<>();
            for (String[] s : SHAPES) {
                roles.put(s[1], new DefaultMutableTreeNode(catalog.roleTitles.getOrDefault(s[1], s[1])));
            }
            for (Cell c : canvas.model.cells) {
                roles.computeIfAbsent(canvas.roleOf(c), DefaultMutableTreeNode::new).add(new DefaultMutableTreeNode(c));
            }
            for (DefaultMutableTreeNode n : roles.values()) {
                if (n.getChildCount() > 0) {
                    treeRoot.add(n);
                }
            }
            if (!canvas.model.wires.isEmpty()) {
                final DefaultMutableTreeNode arrows = new DefaultMutableTreeNode("Arrows (" + canvas.model.wires.size() + ")");
                for (Wire w : canvas.model.wires) {
                    arrows.add(new DefaultMutableTreeNode(w));
                }
                treeRoot.add(arrows);
            }
            treeModel.reload();
            for (int i = 0; i < tree.getRowCount(); i++) {
                tree.expandRow(i);
            }
        } finally {
            refreshing = false;
        }
    }

    private final class TreeRenderer extends DefaultTreeCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getTreeCellRendererComponent(JTree t, Object value, boolean sel, boolean expanded, boolean leaf, int row, boolean focus) {
            setBackgroundNonSelectionColor(CreoLook.panel());
            setTextNonSelectionColor(CreoLook.text());
            super.getTreeCellRendererComponent(t, value, sel, expanded, leaf, row, focus);
            setFont(CreoLook.ui(12f, false));
            final DefaultMutableTreeNode node = (DefaultMutableTreeNode) value;
            final Object o = node.getUserObject();
            if (o instanceof Cell c) {
                setText(CreoLook.label(c.title + "  [" + c.id + "]" + (c.error != null ? "  ✗" : c.summary != null ? "  ✓" : ""), getFont()));
                setIcon(CreoLook.shapeIcon(canvas.shapeOf(c), CreoLook.family(canvas.familyOf(c)), 16));
                if (c.error != null && !sel) {
                    setForeground(CreoLook.error());
                }
            } else if (o instanceof Wire w) {
                setText(catalog.functionTitles.getOrDefault(w.function, w.function) + ": " + w.from + " → " + w.to
                    + (w.condition == null || w.condition.isBlank() || !("if".equals(w.function) || "elif".equals(w.function)) ? ""
                    : "  [" + w.condition + "]"));
                setIcon(CreoLook.arrowIcon(catalog.functionColor(w.function), "then".equals(w.function), 16));
            } else if (node.isRoot()) {
                setIcon(CreoLook.icon("tree", 16));
                setFont(CreoLook.ui(12f, true));
            } else {
                setIcon(CreoLook.icon("folder", 16));
            }
            return this;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Properties
    // ------------------------------------------------------------------------------------------------------------------

    /** The properties' panel: as wide as the space it is shown in, scrolled down only. */
    private static final class Props extends JPanel implements Scrollable {
        private static final long serialVersionUID = 1L;

        Props() {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBorder(BorderFactory.createEmptyBorder(2, 10, 12, 10));
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return 18;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(18, visible.height - 36);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        /** As tall as its viewport when shorter: the viewport's own painter (the theme's) never shows below it. */
        @Override
        public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof JViewport v && v.getHeight() > getPreferredSize().height;
        }
    }

    private void showProperties() {
        if (properties != sideProperties) {
            return;                  // a Properties window is being built: the side panel is drawn after
        }
        if (typingInSide()) {
            sidePending = true;      // built once the keyboard leaves the column (focusWatch), never under the keys
            return;
        }
        sidePending = false;
        sideBuiltWidth = sideWidth();
        properties.removeAll();
        if (canvas.selectedWire != null) {
            wireProperties(canvas.selectedWire);
        } else if (canvas.selection.size() == 1) {
            cellProperties(canvas.selection.iterator().next());
        } else {
            graphProperties();
        }
        properties.add(Box.createVerticalGlue());
        restyle(properties);
        properties.setBackground(CreoLook.panel());
        properties.revalidate();
        properties.repaint();
    }

    private int noteWidth() {
        if (noteWidthFor > 0) {
            return noteWidthFor;
        }
        // as if the vertical bar were shown: the text fits whether it is or not, and its coming or going rebuilds nothing
        final int w = sideWidth() - Math.max(12, propScroll.getVerticalScrollBar().getPreferredSize().width);
        return w <= 0 ? 300 : Math.max(160, w - 34);
    }

    /** The width of the column, its vertical scroll bar counted in whether it shows or not. */
    private int sideWidth() {
        final javax.swing.JScrollBar bar = propScroll.getVerticalScrollBar();
        return propScroll.getViewport().getWidth() + (bar.isVisible() ? bar.getWidth() : 0);
    }

    /** True while a field of the column has the keyboard: the column is not built again under the keys typed. */
    private boolean typingInSide() {
        final Component f = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
        return f instanceof javax.swing.text.JTextComponent && f.isShowing() && SwingUtilities.isDescendingFrom(f, sideProperties);
    }

    /** A width for the HTML of a label: Swing's CSS counts a px as 1.3 pixels unless told W3C's units. */
    private static int css(int pixels) {
        return Math.round(pixels / 1.3f);
    }

    private JLabel heading(String text) {
        final JLabel l = new JLabel(text);
        l.setFont(CreoLook.ui(12f, true));
        l.setBorder(BorderFactory.createEmptyBorder(10, 0, 4, 0));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private JLabel note(String html) {
        final Font font = CreoLook.ui(11f, false);
        final JLabel l = new JLabel("<html><div style='width:" + css(noteWidth()) + "px'>" + CreoLook.symbols(html, font) + "</div></html>");
        l.setFont(font);
        l.putClientProperty("tone", "dim");
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(1, 0, 3, 0));
        return l;
    }

    private void row(String label, JComponent editor) {
        final JPanel r = new JPanel(new BorderLayout(6, 0));
        r.setOpaque(false);
        final JLabel l = new JLabel(label);
        l.setPreferredSize(new Dimension(96, 24));
        l.setFont(CreoLook.ui(11.5f, false));
        r.add(l, BorderLayout.WEST);
        r.add(editor, BorderLayout.CENTER);
        r.setAlignmentX(Component.LEFT_ALIGNMENT);
        r.setMaximumSize(new Dimension(Integer.MAX_VALUE, Math.max(28, r.getPreferredSize().height)));
        r.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 0));
        properties.add(r);
    }

    /** A text field that changes the model as one types, the graph remembered once per edit. */
    private JTextField field(String value, Consumer<String> change) {
        final JTextField f = new JTextField(value == null ? "" : value);
        onEdit(f, () -> change.accept(f.getText()));
        return f;
    }

    private void onEdit(javax.swing.text.JTextComponent f, Runnable change) {
        f.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                canvas.model.remember();
            }
        });
        f.getDocument().addDocumentListener(new DocumentListener() {
            private void go() {
                change.run();
                canvas.model.modified = true;
                updateTitle();
                canvas.repaint();
            }

            @Override
            public void insertUpdate(DocumentEvent e) {
                go();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                go();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                go();
            }
        });
    }

    private void legend(Icon icon, String text) {
        final JLabel l = new JLabel("<html><div style='width:" + css(noteWidth() - 30) + "px'>" + esc(text) + "</div></html>", icon,
            SwingConstants.LEFT);
        l.setFont(CreoLook.ui(11f, false));
        l.setIconTextGap(8);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(1, 0, 1, 0));
        properties.add(l);
    }

    /** A problem's or a suggestion's fix, one click and one step of the history. */
    private void fixButton(GraphDoctor.Problem x, String said) {
        if (x.apply() == null) {
            return;
        }
        final JButton fix = new JButton(x.fix(), CreoLook.icon("doctor", 14));
        fix.setAlignmentX(Component.LEFT_ALIGNMENT);
        fix.addActionListener(e -> {
            canvas.model.remember();
            x.apply().run();
            canvas.model.modified = true;
            modelChanged();
            say(said + x.text(), false);
        });
        properties.add(fix);
        properties.add(Box.createVerticalStrut(4));
    }

    /** The problems the doctor sees, its suggestions left out. */
    private int errors() {
        return (int) problems.stream().filter(x -> !"info".equals(x.severity())).count();
    }

    /** The doctor's problems (of one cell, or all), each with its fix in one click. */
    private void problemsSection(String onlyCell) {
        final List<GraphDoctor.Problem> these = problems.stream().filter(x -> onlyCell == null || onlyCell.equals(x.cell())).toList();
        final List<GraphDoctor.Problem> mine = these.stream().filter(x -> !"info".equals(x.severity())).toList();
        final List<GraphDoctor.Problem> ideas = these.stream().filter(x -> "info".equals(x.severity())).toList();
        if (mine.isEmpty()) {
            if (onlyCell == null && !canvas.model.cells.isEmpty()) {
                properties.add(heading("Problems"));
                properties.add(note("<font color='#2E9E44'>None the network sees: every input is fed, every decision has its 'if'.</font>"));
            }
        } else {
            properties.add(heading(mine.size() + " problem" + (mine.size() > 1 ? "s" : "")));
        }
        for (GraphDoctor.Problem x : mine) {
            final String color = "error".equals(x.severity()) ? "#D93636" : "#C48A00";
            properties.add(note("<font color='" + color + "'>" + ("error".equals(x.severity()) ? "■ " : "▲ ") + "</font>" + esc(x.text())));
            fixButton(x, "Fixed: ");
        }
        if (!ideas.isEmpty()) {
            properties.add(heading("Suggestions from the last run"));
            for (GraphDoctor.Problem x : ideas) {
                properties.add(note("<font color='#2C7BD6'>● </font>" + esc(x.text())));
                fixButton(x, "Applied: ");
            }
        }
        if (onlyCell == null && mine.stream().filter(x -> x.apply() != null).count() > 1) {
            final JButton all = new JButton("Fix all", CreoLook.icon("doctor", 14));
            all.setAlignmentX(Component.LEFT_ALIGNMENT);
            all.addActionListener(e -> fixAll());
            properties.add(Box.createVerticalStrut(4));
            properties.add(all);
        }
    }

    private void graphProperties() {
        final GraphModel g = canvas.model;
        problemsSection(null);
        if (lastBuild != null && !g.cells.isEmpty()) {
            properties.add(heading("Built from your words"));
            final StringBuilder said = new StringBuilder();
            for (String u : lastBuild.understood()) {
                said.append("✓ ").append(esc(u)).append("<br>");
            }
            for (String a : lastBuild.assumed()) {
                said.append("<i>~ ").append(esc(a)).append("</i><br>");
            }
            properties.add(note(said.toString()));
        }
        properties.add(heading("Graph"));
        row("Name", field(g.name, t -> {
            g.name = t;
            treeRoot.setUserObject(t);
            tree.repaint();
        }));
        properties.add(note(g.cells.size() + " cells, " + g.wires.size() + " arrows; " + g.events + " events, seed " + g.seed + "."));
        final JButton explain = new JButton("Explain the graph", CreoLook.icon("explain", 16));
        explain.setAlignmentX(Component.LEFT_ALIGNMENT);
        explain.addActionListener(e -> explain());
        properties.add(explain);
        properties.add(heading("The shape of a cell is its function"));
        for (String[] s : SHAPES) {
            legend(CreoLook.shapeIcon(s[0], CreoLook.accent(), 20), s[2]);
        }
        properties.add(heading("The color of an arrow is its function"));
        for (String[] f : new String[][]{{"data", "Gray: a value from an output to an input"},
            {"if", "Yellow: if / else if / else, from a decision"},
            {"foreach", "Orange: for each element of a collection"},
            {"then", "Green: then, the order alone"},
            {"onerror", "Red: on error, the events go on"}}) {
            legend(CreoLook.arrowIcon(catalog.functionColor(f[0]), "then".equals(f[0]), 20), f[1]);
        }
    }

    private void wireProperties(Wire w) {
        properties.add(heading("Arrow " + w.from + " → " + w.to));
        final JComboBox<String> fn = new JComboBox<>(new String[]{"data", "if", "elif", "else", "foreach", "then", "onerror"});
        fn.setSelectedItem(w.function);
        fn.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean sel, boolean focus) {
                super.getListCellRendererComponent(list, value, index, sel, focus);
                setText(catalog.functionTitles.getOrDefault(String.valueOf(value), String.valueOf(value)));
                setIcon(CreoLook.arrowIcon(catalog.functionColor(String.valueOf(value)), "then".equals(value), 16));
                return this;
            }
        });
        fn.addActionListener(e -> {
            canvas.model.remember();
            w.function = String.valueOf(fn.getSelectedItem());
            if (("if".equals(w.function) || "elif".equals(w.function)) && (w.condition == null || w.condition.isBlank())) {
                w.condition = "a > 0";
            }
            modelChanged();
        });
        row("Function", fn);
        if ("if".equals(w.function) || "elif".equals(w.function)) {
            row("Condition", field(w.condition, t -> w.condition = t));
            properties.add(note("The condition is written on the inputs a, b, c and d of the decision: comparisons (&lt; &lt;= &gt; &gt;= "
                + "== !=), &amp;&amp; || ! (and, or, not), + - * /, and " + esc(String.join(", ", catalog.expressionFunctions))
                + ". It is translated into C++, Python and Julia."));
        }
        properties.add(note(switch (w.function) {
            case "data" -> "The value of " + esc(w.from) + " goes into " + esc(w.to) + ".";
            case "if" -> "The 'if' branch: the cells it points to run only when its condition holds.";
            case "elif" -> "The 'else if' branch: when the branches before did not hold and its own condition does.";
            case "else" -> "The 'else' branch: when no other held.";
            case "foreach" -> "The cell runs once per element of the collection; its numbers, read outside the loop, are gathered.";
            case "then" -> "Order alone: the cell runs after the one the arrow leaves.";
            default -> "The cell runs when the one the arrow leaves fails; the event goes its way, the program goes on.";
        }));
        if (w.error != null) {
            properties.add(note("<font color='#D93636'><b>" + esc(w.error) + "</b></font>"));
        }
        final JButton del = new JButton("Delete the arrow", CreoLook.icon("delete", 16));
        del.addActionListener(e -> canvas.deleteSelection());
        del.setAlignmentX(Component.LEFT_ALIGNMENT);
        properties.add(Box.createVerticalStrut(8));
        properties.add(del);
    }

    private void cellProperties(Cell c) {
        final Kind k = canvas.kindOf(c);
        final JLabel head = new JLabel(c.title, CreoLook.shapeIcon(canvas.shapeOf(c), CreoLook.family(canvas.familyOf(c)), 26), SwingConstants.LEFT);
        head.setFont(CreoLook.ui(13.5f, true));
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.setBorder(BorderFactory.createEmptyBorder(6, 0, 4, 0));
        properties.add(head);
        row("Title", field(c.title, t -> {
            c.title = t;
            tree.repaint();
        }));
        problemsSection(c.id);
        properties.add(note((k == null ? esc(c.kind) : esc(k.title()) + " · " + esc(k.module())) + " · "
            + esc(catalog.roleTitles.getOrDefault(canvas.roleOf(c), "")) + " (" + canvas.shapeOf(c) + ")<br>" + (k == null ? "" : esc(k.doc()))));
        if (k != null) {
            final StringBuilder reach = new StringBuilder();
            final String saved = canvas.language;
            for (String l : GraphModel.LANGUAGES) {
                canvas.language = l;
                final String r = canvas.reach(c);
                reach.append("<b>").append(languageTitle(l)).append("</b> ")
                    .append(r.isEmpty() ? "<font color='#D93636'>not reached</font>" : "native".equals(r) ? "<font color='#2E9E44'>native</font>"
                        : "via " + esc(r)).append(" &nbsp; ");
            }
            canvas.language = saved;
            properties.add(note(reach.toString()));
        }
        if (c.error != null) {
            properties.add(heading("Last run"));
            properties.add(note("<font color='#D93636'><b>" + esc(c.error) + "</b></font>"));
        } else if (c.summary != null) {
            properties.add(heading("Last run"));
            properties.add(note("<font color='#2E9E44'>" + esc(c.summary) + "</font>"));
        }
        if (k != null && !k.params().isEmpty()) {
            properties.add(heading("Parameters"));
            for (ParamInfo p : k.params()) {
                row(p.name(), paramEditor(c, p));
                if (p.doc() != null && !p.doc().isBlank()) {
                    properties.add(note(esc(p.doc())));
                }
            }
        }
        if (k != null && k.custom()) {
            codeProperties(c);
        }
        libraryProperties(c, k);
    }

    private JComponent paramEditor(Cell c, ParamInfo p) {
        final Object value = c.params.getOrDefault(p.name(), p.fallback());
        switch (p.type()) {
            case "bool" -> {
                final JCheckBox b = new JCheckBox("", Boolean.TRUE.equals(value) || "true".equalsIgnoreCase(String.valueOf(value)));
                b.setOpaque(false);
                b.addActionListener(e -> {
                    canvas.model.remember();
                    c.params.put(p.name(), b.isSelected());
                    modelChanged();
                });
                return b;
            }
            case "choice" -> {
                final JComboBox<String> box = new JComboBox<>(p.choices().toArray(new String[0]));
                box.setSelectedItem(String.valueOf(value));
                box.addActionListener(e -> {
                    canvas.model.remember();
                    c.params.put(p.name(), String.valueOf(box.getSelectedItem()));
                    modelChanged();
                });
                return box;
            }
            case "lines" -> {
                final JTextArea a = new JTextArea(String.valueOf(value == null ? "" : value), 5, 20);
                a.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
                onEdit(a, () -> c.params.put(p.name(), a.getText()));
                return new JScrollPane(a);
            }
            case "number", "integer" -> {
                final JTextField f = new JTextField(number(value));
                onEdit(f, () -> {
                    try {
                        final double x = Double.parseDouble(f.getText().trim().replace(',', '.'));
                        c.params.put(p.name(), "integer".equals(p.type()) ? (Object) Math.round(x) : (Object) x);
                        f.setForeground(UIManager.getColor("TextField.foreground"));
                    } catch (NumberFormatException e) {
                        f.setForeground(CreoLook.error());
                    }
                });
                return f;
            }
            default -> {
                return field(String.valueOf(value == null ? "" : value), t -> c.params.put(p.name(), t));
            }
        }
    }

    private static String number(Object v) {
        if (v instanceof Number n) {
            final double d = n.doubleValue();
            return d == Math.rint(d) && Math.abs(d) < 1e12 ? String.valueOf((long) d) : String.valueOf(d);
        }
        return v == null ? "" : String.valueOf(v);
    }

    private void codeProperties(Cell c) {
        properties.add(heading("Code of the cell"));
        final JComboBox<String> role = new JComboBox<>(new String[]{"process", "prepare", "source", "module", "output", "store", "result"});
        role.setSelectedItem(c.role == null || c.role.isEmpty() ? "process" : c.role);
        role.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean sel, boolean focus) {
                super.getListCellRendererComponent(list, value, index, sel, focus);
                setText(catalog.roleTitles.getOrDefault(String.valueOf(value), String.valueOf(value)) + " (" + catalog.shapeOf(String.valueOf(value)) + ")");
                setIcon(CreoLook.shapeIcon(catalog.shapeOf(String.valueOf(value)), CreoLook.accent(), 16));
                return this;
            }
        });
        role.addActionListener(e -> {
            canvas.model.remember();
            c.role = String.valueOf(role.getSelectedItem());
            modelChanged();
        });
        row("Role (shape)", role);
        row("Inputs", field(ports(c.inputs), t -> {
            c.inputs.clear();
            c.inputs.addAll(parsePorts(t));
            canvas.repaint();
        }));
        row("Outputs", field(ports(c.outputs), t -> {
            c.outputs.clear();
            c.outputs.addAll(parsePorts(t));
            canvas.repaint();
        }));
        properties.add(note("'name:type, ...' with the types number, numbers, particles, jets, particle, jet ('?' after the type: optional). "
            + "In the code, the inputs and the outputs are variables of their names; 'setup' runs before the events, 'event' at each, "
            + "'end' at the end, 'global' outside the functions."));
        final JTabbedPane langs = new JTabbedPane();
        for (String l : GraphModel.LANGUAGES) {
            final JTabbedPane sections = new JTabbedPane(JTabbedPane.BOTTOM);
            for (String s : List.of("event", "setup", "end", "global")) {
                final CodeTextPane area = new CodeTextPane();
                area.applyTheme();
                final LanguageSpec spec = l.equals("cpp") ? LanguageSpec.CPP : l.equals("python") ? LanguageSpec.PYTHON : LanguageSpec.JULIA;
                area.setSyntax(new SyntaxHighlighter(area, spec));
                area.setLanguage(spec);
                area.setText(c.code(l, s));
                onEdit(area, () -> c.code(l, s, area.getText()));
                final JScrollPane sp = new JScrollPane(area);
                sp.setPreferredSize(new Dimension(260, 170));
                sections.addTab(s, sp);
            }
            langs.addTab(languageTitle(l), CreoLook.icon(l, 16), sections);
        }
        langs.setSelectedIndex(GraphModel.LANGUAGES.indexOf(language));
        langs.setAlignmentX(Component.LEFT_ALIGNMENT);
        langs.setMaximumSize(new Dimension(Integer.MAX_VALUE, 250));
        properties.add(langs);
    }

    private static String ports(List<GraphModel.Port> ports) {
        final List<String> out = new ArrayList<>();
        for (GraphModel.Port p : ports) {
            out.add(p.name() + ":" + p.type() + (p.optional() ? "?" : ""));
        }
        return String.join(", ", out);
    }

    private static List<GraphModel.Port> parsePorts(String text) {
        final List<GraphModel.Port> out = new ArrayList<>();
        for (String part : text.split(",")) {
            final String t = part.trim();
            if (t.isEmpty()) {
                continue;
            }
            final String[] nt = t.split(":", 2);
            final String name = nt[0].trim().replaceAll("[^A-Za-z0-9_]", "");
            String type = nt.length > 1 ? nt[1].trim() : "number";
            final boolean optional = type.endsWith("?");
            type = type.replace("?", "");
            if (!name.isEmpty()) {
                out.add(new GraphModel.Port(name, type.isEmpty() ? "number" : type, optional));
            }
        }
        return out;
    }

    private void libraryProperties(Cell c, Kind k) {
        properties.add(heading("Libraries"));
        final JPanel modes = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        modes.setOpaque(false);
        modes.setAlignmentX(Component.LEFT_ALIGNMENT);
        final ButtonGroup g = new ButtonGroup();
        for (String[] m : new String[][]{{"auto", "Automatic"}, {"manual", "Manual"}, {"mixed", "Mixed"}}) {
            final JRadioButton b = new JRadioButton(m[1], m[0].equals(c.libraryMode));
            b.setOpaque(false);
            b.setFont(CreoLook.ui(11.5f, false));
            b.addActionListener(e -> {
                canvas.model.remember();
                c.libraryMode = m[0];
                modelChanged();
            });
            g.add(b);
            modes.add(b);
        }
        modes.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        properties.add(modes);
        properties.add(note(switch (c.libraryMode) {
            case "manual" -> "Manual: only the lines written below head the program (with those the cell itself needs).";
            case "mixed" -> "Mixed: the lines below, and those the network reads in the code (a class, a namespace, a module).";
            default -> "Automatic: the network reads the cell's code and heads the program with what it names (TH1D → TH1D.h and ROOT, "
                + "fastjet:: → FastJet, numpy. → import numpy...), chosen with the other cells' for one program.";
        }));
        if ("auto".equals(c.libraryMode)) {
            return;
        }
        for (String l : GraphModel.LANGUAGES) {
            final String key = l.equals("cpp") ? "includes" : l.equals("python") ? "imports" : "using";
            final JTextArea a = new JTextArea(String.join("\n", c.libraryLines.getOrDefault(key, List.of())), 3, 20);
            a.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            onEdit(a, () -> {
                final List<String> lines = new ArrayList<>();
                for (String line : a.getText().split("\n")) {
                    if (!line.isBlank()) {
                        lines.add(line.trim());
                    }
                }
                if (lines.isEmpty()) {
                    c.libraryLines.remove(key);
                } else {
                    c.libraryLines.put(key, lines);
                }
            });
            final List<String> offer = new ArrayList<>();
            for (Module m : catalog.installed.getOrDefault(l, List.of())) {
                if (l.equals("cpp")) {
                    final boolean mine = k != null && m.neuron().equals(k.module()) || c.libraryNeurons.contains(m.neuron());
                    for (String h : mine ? m.headers() : m.includes()) {
                        offer.add("#include <" + h + ">");
                    }
                } else if (m.line() != null && !m.line().isEmpty()) {
                    offer.add(m.line());
                }
            }
            final JComboBox<String> add = new JComboBox<>(offer.toArray(new String[0]));
            add.setMaximumRowCount(24);
            add.insertItemAt("+ add a line of what is installed...", 0);
            add.setSelectedIndex(0);
            add.addActionListener(e -> {
                if (add.getSelectedIndex() > 0) {
                    final String line = String.valueOf(add.getSelectedItem());
                    a.append((a.getText().isEmpty() || a.getText().endsWith("\n") ? "" : "\n") + line);
                    add.setSelectedIndex(0);
                }
            });
            final JPanel box = new JPanel(new BorderLayout(0, 2));
            box.setOpaque(false);
            box.add(new JScrollPane(a), BorderLayout.CENTER);
            box.add(add, BorderLayout.SOUTH);
            row(l.equals("cpp") ? "C++ #include" : l.equals("python") ? "Python import" : "Julia using", box);
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Programs: written, run, held to each other
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * Where a language's program is run, chosen from the graph itself: the platform holding natively the most of the
     * modules its cells use in that language (Julia where Julia is, C++ where the C++ modules are, Python on whichever
     * platform holds what it imports), the usual one when they tie. The distribution to start, or null for this machine.
     */
    String sideFor(String lang) {
        return placement(lang).distro();
    }

    /** The modules the graph's cells use: their kinds' modules and the libraries a code cell takes. */
    private java.util.Set<String> graphModules() {
        final java.util.Set<String> out = new java.util.TreeSet<>();
        for (Cell c : canvas.model.cells) {
            final GraphCatalog.Kind k = catalog == null ? null : catalog.kind(c.kind);
            if (k != null && k.module() != null) {
                out.add(k.module());
            }
            out.addAll(c.libraryNeurons);
        }
        return out;
    }

    private Snn.Placement placement(String lang) {
        final String usual = Snn.side();     // this machine first; another platform only when it holds more
        try {
            return Snn.place(lang, graphModules(), usual);
        } catch (RuntimeException e) {     // the network not read yet: the usual platform
            return new Snn.Placement(usual, Snn.distroOf(usual), lang, List.of(), List.of(), Map.of(), 0);
        }
    }

    /** Says where the run goes and why, and what no platform of the machine holds. */
    private void announcePlacement(Snn.Placement p) {
        final StringBuilder s = new StringBuilder("→ " + languageTitle(p.language()) + " runs on " + p.summary());
        if (p.scores().size() > 1) {
            final List<String> others = new ArrayList<>();
            for (Map.Entry<String, Integer> e : p.scores().entrySet()) {
                if (!e.getKey().equals(p.side())) {
                    others.add(Snn.platform(e.getKey()) + " " + e.getValue() + "/" + p.wanted());
                }
            }
            if (!others.isEmpty() && p.wanted() > 0) {
                s.append("   (against ").append(String.join(", ", others)).append(")");
            }
        }
        say(s.toString(), false);
        if (!p.missing().isEmpty()) {
            say("⚠ No platform of this machine holds " + String.join(", ", p.missing()) + " for " + languageTitle(p.language())
                + ": the cells using it will fail. Install it, then ':snn detect'.", true);
        }
    }

    String pathFor(String distro) {
        final Path f = canvas.model.file.toAbsolutePath();
        return distro == null ? f.toString() : MlLink.wslPath(f);
    }

    private Path runFolder() {
        final Path f = canvas.model.file == null ? graphsFolder().resolve(canvas.model.name + ".snng") : canvas.model.file;
        return f.resolveSibling(f.getFileName().toString().replaceFirst("\\.snng$", "") + ".sphere");
    }

    private void run(String lang, Consumer<Boolean> after) {
        if (busy) {
            say("A run is going on: 'Stop' ends it", true);
            return;
        }
        if (canvas.model.cells.isEmpty() || !saveQuietly()) {
            return;
        }
        busy = true;
        for (Cell c : canvas.model.cells) {
            c.error = null;
            c.summary = null;
            c.result = null;
            c.running = true;
        }
        for (Wire w : canvas.model.wires) {
            w.error = null;
        }
        canvas.running(true);
        refreshTree();
        say("—— " + canvas.model.name + " in " + languageTitle(lang) + ": written, built and run by the network ——", false);
        worker.submit(() -> {
            boolean ok = false;
            try {
                final Snn.Placement where = placement(lang);
                announcePlacement(where);
                final String distro = where.distro();
                final String text = cortexJson(List.of("graph", "run", pathFor(distro), "--lang", lang), distro, 4 * 3600,
                    line -> say(line, line.contains("error") || line.contains("Error") || line.contains("SNNGRAPH-FAILED")));
                ok = text != null && apply(text, lang);
            } catch (IOException | RuntimeException e) {
                say("The run could not be made: " + e.getMessage(), true);
            } finally {
                final boolean done = ok;
                SwingUtilities.invokeLater(() -> {
                    for (Cell c : canvas.model.cells) {
                        c.running = false;
                    }
                    busy = false;
                    running = null;
                    canvas.running(false);
                    refreshTree();
                    showProperties();
                    requestProperties();
                    if (after != null) {
                        after.accept(done);
                    }
                });
            }
        });
    }

    /** What a run said, onto the cells: their errors, their results. True when it went to its end. */
    private boolean apply(String json, String lang) {
        if (!(Json.parse(json) instanceof JsonObject m)) {
            return false;
        }
        if (m.get("error") != null && m.get("status") == null) {
            final String cell = m.get("cell") == null ? null : String.valueOf(m.get("cell"));
            final String why = String.valueOf(m.get("error"));
            SwingUtilities.invokeLater(() -> {
                final Cell c = cell == null ? null : canvas.model.cell(cell);
                if (c != null) {
                    c.error = why;
                    canvas.select(c);
                }
            });
            say("The graph is not a program: " + why, true);
            return false;
        }
        final long status = Json.number(m, "status", 1);
        final double seconds = m.get("seconds") instanceof Number n ? n.doubleValue() : 0;
        final List<String[]> errors = new ArrayList<>();
        for (Object e : Json.list(m, "errors")) {
            final JsonObject em = (JsonObject) e;
            errors.add(new String[]{em.get("cell") == null ? null : String.valueOf(em.get("cell")), String.valueOf(em.get("message")),
                em.get("line") == null ? "" : String.valueOf(em.get("line"))});
        }
        final Map<String, String> summaries = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> results = new LinkedHashMap<>();
        if (m.get("results") instanceof Map<?, ?> res && res.get("cells") instanceof Map<?, ?> cells) {
            for (Map.Entry<?, ?> e : cells.entrySet()) {
                if (e.getValue() instanceof JsonObject v) {
                    summaries.put(String.valueOf(e.getKey()), summary(v));
                    results.put(String.valueOf(e.getKey()), v);
                }
            }
        }
        final Map<String, Map<String, Object>> probes = new LinkedHashMap<>();
        if (m.get("results") instanceof Map<?, ?> res && res.get("probes") instanceof Map<?, ?> pm) {
            for (Map.Entry<?, ?> e : pm.entrySet()) {
                if (e.getValue() instanceof JsonObject v) {
                    probes.put(String.valueOf(e.getKey()), v);
                }
            }
        }
        SwingUtilities.invokeLater(() -> {
            for (String[] e : errors) {
                final Cell c = e[0] == null ? null : canvas.model.cell(e[0]);
                if (c != null) {
                    c.error = e[1] + (e[2].isEmpty() ? "" : " (line " + e[2] + " of the " + languageTitle(lang) + " program)");
                }
            }
            for (Map.Entry<String, String> s : summaries.entrySet()) {
                final Cell c = canvas.model.cell(s.getKey());
                if (c != null) {
                    c.summary = s.getValue();
                    c.result = results.get(s.getKey());
                }
            }
            canvas.model.probes.clear();
            canvas.model.probes.putAll(probes);
            examine();
            updateStatus();
            if (!errors.isEmpty() && errors.get(0)[0] != null) {
                final Cell c = canvas.model.cell(errors.get(0)[0]);
                if (c != null) {
                    canvas.select(c);
                    canvas.center(c);
                }
            }
            canvas.repaint();
        });
        if (status == 0) {
            say("✓ " + canvas.model.name + " in " + languageTitle(lang) + ": " + summaries.size() + " result cell(s) in " + seconds + " s"
                + (summaries.isEmpty() ? "" : " — " + String.join("; ", summaries.values())), false);
        } else {
            say("✗ " + canvas.model.name + " in " + languageTitle(lang) + " failed" + (errors.isEmpty() ? "" : ": " + errors.get(0)[1]
                + (errors.get(0)[0] == null ? "" : " (cell " + errors.get(0)[0] + ")")), true);
        }
        return status == 0;
    }

    private static String summary(Map<String, Object> cell) {
        final String kind = String.valueOf(cell.get("kind"));
        return switch (kind) {
            case "hist" -> fmt(cell.get("entries")) + " entries, mean " + fmt(cell.get("mean"));
            case "stats" -> fmt(cell.get("count")) + " values, mean " + fmt(cell.get("mean"));
            case "value" -> cell.get("title") + " = " + fmt(cell.get("value"));
            default -> kind;
        };
    }

    private static String fmt(Object o) {
        if (o instanceof Number n) {
            final double d = n.doubleValue();
            return d == Math.rint(d) && Math.abs(d) < 1e12 ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.6g", d);
        }
        return String.valueOf(o);
    }

    private void verify() {
        final List<String> langs = new ArrayList<>(GraphModel.LANGUAGES);
        say("—— The same graph in " + String.join(", ", langs.stream().map(GraphWindow::languageTitle).toList())
            + ", then its results compared bin by bin ——", false);
        verifyNext(langs, 0, new ArrayList<>());
    }

    private void verifyNext(List<String> langs, int i, List<String> ran) {
        if (i >= langs.size()) {
            compare(ran);
            return;
        }
        run(langs.get(i), ok -> {
            if (ok) {
                ran.add(langs.get(i));
            }
            verifyNext(langs, i + 1, ran);
        });
    }

    private void compare(List<String> ran) {
        if (ran.size() < 2) {
            say("Fewer than two languages ran: nothing to compare", true);
            return;
        }
        worker.submit(() -> {
            try {
                final String distro = placement("python").distro();   // the runs' results are on one disk
                final String text = cortexJson(List.of("graph", "compare", pathFor(distro)), distro, 300, line -> { });
                if (text == null) {
                    say("The comparison gave nothing", true);
                    return;
                }
                final Comparison k = comparison(text);
                SwingUtilities.invokeLater(() -> comparisonDialog(k).setVisible(true));
                say(k.agree() ? "✓ " + String.join(", ", k.languages().stream().map(GraphWindow::languageTitle).toList())
                    + ": the same results, bin by bin" : "✗ the languages differ", !k.agree());
            } catch (IOException | RuntimeException e) {
                say("The comparison failed: " + e.getMessage(), true);
            }
        });
    }

    /** What the cortex said of the runs: the languages (the first the reference), a row a result cell, whether all agree. */
    record Comparison(List<String> languages, List<Object[]> rows, boolean agree, int probes, Boolean probesAgree, List<String> probeDiffs) {
    }

    static Comparison comparison(String text) {
        final JsonObject m = (JsonObject) Json.parse(text);
        final List<String> langs = new ArrayList<>();
        for (Object o : Json.list(m, "languages")) {
            langs.add(String.valueOf(o));
        }
        final List<Object[]> rows = new ArrayList<>();
        if (m.get("cells") instanceof Map<?, ?> cells) {
            for (Map.Entry<?, ?> e : cells.entrySet()) {
                final JsonObject entry = (JsonObject) e.getValue();
                final Object[] row = new Object[langs.size() + 1];
                row[0] = e.getKey() + "  " + Json.text(entry, "title", "");
                row[1] = "reference";
                if (entry.get("languages") instanceof Map<?, ?> ls) {
                    for (int k = 1; k < langs.size(); k++) {
                        final JsonObject x = (JsonObject) ls.get(langs.get(k));
                        row[k + 1] = x == null ? "—" : (Boolean.TRUE.equals(x.get("agree")) ? "✓ " : "✗ ") + Json.text(x, "said", "");
                    }
                }
                rows.add(row);
            }
        }
        final List<String> diffs = new ArrayList<>();
        int probes = 0;
        if (m.get("probes") instanceof Map<?, ?> pm) {
            for (Map.Entry<?, ?> e : pm.entrySet()) {
                probes++;
                if (e.getValue() instanceof Map<?, ?> ls) {
                    for (Map.Entry<?, ?> l : ls.entrySet()) {
                        if (l.getValue() instanceof Map<?, ?> x && !Boolean.TRUE.equals(x.get("agree"))) {
                            diffs.add(String.valueOf(e.getKey()).replace(">", " → ") + " in " + languageTitle(String.valueOf(l.getKey()))
                                + ": " + x.get("said"));
                        }
                    }
                }
            }
        }
        final Boolean probesAgree = m.get("probes_agree") instanceof Boolean b ? b : null;
        return new Comparison(langs, rows, Boolean.TRUE.equals(m.get("agree")), probes, probesAgree, diffs);
    }

    /** The result cells marked with what the languages said of them, and the table of it, to be shown. */
    JDialog comparisonDialog(Comparison k) {
        final List<String> langs = k.languages();
        for (Object[] r : k.rows()) {
            final Cell c = canvas.model.cell(String.valueOf(r[0]).split("\\s+")[0]);
            if (c != null) {
                boolean all = true;
                for (int i = 2; i < r.length; i++) {
                    all &= String.valueOf(r[i]).startsWith("✓");
                }
                final String was = c.summary == null ? "" : c.summary.replaceFirst("^(\\d+ languages ✓|differ ✗) ", "");
                c.summary = (all ? langs.size() + " languages ✓ " : "differ ✗ ") + was;
            }
        }
        canvas.repaint();
        final String[] cols = new String[langs.size() + 1];
        cols[0] = "Result cell";
        for (int i = 0; i < langs.size(); i++) {
            cols[i + 1] = languageTitle(langs.get(i));
        }
        final JTable table = new JTable(new DefaultTableModel(k.rows().toArray(new Object[0][]), cols));
        table.setRowHeight(24);
        table.setEnabled(false);
        table.setFillsViewportHeight(true);
        table.getColumnModel().getColumn(0).setPreferredWidth(230);
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean sel, boolean focus, int row, int column) {
                super.getTableCellRendererComponent(t, value, sel, focus, row, column);
                final String s = String.valueOf(value);
                setText(CreoLook.label(s, getFont()));
                setForeground(s.startsWith("✓") ? CreoLook.good() : s.startsWith("✗") ? CreoLook.error() : CreoLook.text());
                setBackground(CreoLook.panel());
                setToolTipText(s);
                return this;
            }
        });
        table.setBackground(CreoLook.panel());
        final JDialog d = new JDialog(this, "The languages, held to each other", false);
        final JLabel head = new JLabel();
        head.setFont(CreoLook.ui(13f, true));
        head.setText(CreoLook.label("  " + (k.agree() ? "✓ The " + langs.size() + " languages give the same results, bin by bin."
            : "✗ The languages do not give the same results: see the rows marked ✗."), head.getFont()));
        head.setForeground(k.agree() ? CreoLook.good() : CreoLook.error());
        head.setBorder(BorderFactory.createEmptyBorder(8, 4, 2, 4));
        final JLabel arrows = new JLabel();
        arrows.setFont(CreoLook.ui(12f, false));
        if (k.probes() > 0) {
            arrows.setText(CreoLook.label("  " + (Boolean.TRUE.equals(k.probesAgree()) ? "✓ The " + k.probes() + " arrows carried the same "
                + "values, bit for bit (counts, means, quantiles, bins)." : "✗ " + k.probeDiffs().size() + " arrow probe(s) differ: "
                + String.join("; ", k.probeDiffs().subList(0, Math.min(3, k.probeDiffs().size())))), arrows.getFont()));
            arrows.setForeground(Boolean.TRUE.equals(k.probesAgree()) ? CreoLook.good() : CreoLook.error());
        }
        arrows.setBorder(BorderFactory.createEmptyBorder(0, 4, 8, 4));
        d.getContentPane().setBackground(CreoLook.window());
        final JPanel north = new JPanel(new BorderLayout());
        north.setOpaque(false);
        north.add(head, BorderLayout.NORTH);
        north.add(arrows, BorderLayout.SOUTH);
        d.add(north, BorderLayout.NORTH);
        final JScrollPane sp = new JScrollPane(table);
        sp.getViewport().setBackground(CreoLook.panel());
        d.add(sp, BorderLayout.CENTER);
        d.setSize(1000, 320);
        d.setLocationRelativeTo(this);
        return d;
    }

    private void stop() {
        final Process p = running;
        if (p != null) {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
            say("Run stopped", true);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The program, shown
    // ------------------------------------------------------------------------------------------------------------------

    private void showCode() {
        final JDialog d = codeDialog();
        if (d != null) {
            d.setVisible(true);
        }
    }

    /** The program in the three languages, each written where it runs, a click on a line selecting its cell. */
    JDialog codeDialog() {
        if (canvas.model.cells.isEmpty() || !saveQuietly()) {
            return null;
        }
        final JDialog d = new JDialog(this, "The program of the graph '" + canvas.model.name + "'", false);
        final JTabbedPane tabsOfCode = new JTabbedPane();
        final JLabel said = new JLabel(" ");
        said.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        for (String l : GraphModel.LANGUAGES) {
            final CodeTextPane area = new CodeTextPane();
            area.applyTheme();
            final LanguageSpec spec = l.equals("cpp") ? LanguageSpec.CPP : l.equals("python") ? LanguageSpec.PYTHON : LanguageSpec.JULIA;
            area.setSyntax(new SyntaxHighlighter(area, spec));
            area.setLanguage(spec);
            area.setEditable(false);
            area.setText("The cortex writes the program in " + languageTitle(l) + "...");
            final JScrollPane sp = new JScrollPane(area);
            tabsOfCode.addTab(languageTitle(l), CreoLook.icon(l, 16), sp);
            final Map<String, int[]> map = new LinkedHashMap<>();
            area.addCaretListener(e -> {
                try {
                    final int line = area.getLineOfOffset(e.getDot()) + 1;
                    String best = null;
                    int span = Integer.MAX_VALUE;
                    for (Map.Entry<String, int[]> m : map.entrySet()) {
                        if (m.getValue()[0] <= line && line <= m.getValue()[1] && m.getValue()[1] - m.getValue()[0] < span) {
                            best = m.getKey();
                            span = m.getValue()[1] - m.getValue()[0];
                        }
                    }
                    if (best != null) {
                        final Cell c = canvas.model.cell(best);
                        if (c != null && !canvas.selection.contains(c)) {
                            canvas.select(c);
                        }
                        said.setText("Line " + line + ": cell " + best + (c == null ? "" : " — " + c.title));
                    }
                } catch (BadLocationException ignored) {
                    // no line there
                }
            });
            final ProgramAsk ask = programAsk(l);
            worker.submit(() -> {
                try {
                    final String text = programJson(ask);
                    SwingUtilities.invokeLater(() -> fillCode(area, map, text, l, said));
                } catch (IOException | RuntimeException e) {
                    SwingUtilities.invokeLater(() -> area.setText("// " + e.getMessage()));
                }
            });
        }
        tabsOfCode.setSelectedIndex(GraphModel.LANGUAGES.indexOf(language));
        d.add(tabsOfCode, BorderLayout.CENTER);
        d.add(said, BorderLayout.SOUTH);
        d.setSize(1000, 760);
        d.setLocationRelativeTo(this);
        return d;
    }

    private void fillCode(CodeTextPane area, Map<String, int[]> map, String json, String lang, JLabel said) {
        if (json == null) {
            area.setText("// the cortex wrote nothing");
            return;
        }
        final JsonObject m = (JsonObject) Json.parse(json);
        if (m.get("error") != null && m.get("text") == null) {
            area.setText(("cpp".equals(lang) ? "// " : "# ") + "This graph cannot be written in " + languageTitle(lang) + ": " + m.get("error"));
            return;
        }
        area.setText(Json.text(m, "text", ""));
        area.setCaretPosition(0);
        if (m.get("map") instanceof Map<?, ?> mm) {
            for (Map.Entry<?, ?> e : mm.entrySet()) {
                if (e.getValue() instanceof List<?> r && r.size() == 2) {
                    map.put(String.valueOf(e.getKey()), new int[]{((Number) r.get(0)).intValue(), ((Number) r.get(1)).intValue()});
                }
            }
        }
        final StringBuilder libs = new StringBuilder();
        if (m.get("libraries") instanceof Map<?, ?> lm) {
            for (Map.Entry<?, ?> e : lm.entrySet()) {
                if (!(e.getValue() instanceof Map<?, ?> lib)) {
                    continue;
                }
                final List<Object> neurons = Json.list(lib, "neurons");
                if (!neurons.isEmpty() || lib.get("through") != null) {
                    libs.append(e.getKey()).append(": ").append(neurons).append(lib.get("through") == null ? "" : " via " + lib.get("through"))
                        .append("   ");
                }
            }
        }
        said.setText("<html>Click a line: its cell is selected. &nbsp; <i>" + esc(libs.toString()) + "</i></html>");
    }
}
