package com.sphere.core.snn.graph;

import com.sphere.components.editor.CodeTextPane;
import com.sphere.components.editor.LanguageSpec;
import com.sphere.components.editor.SyntaxHighlighter;
import com.sphere.components.rootview.Json;
import com.sphere.core.ml.MlLink;
import com.sphere.core.snn.Snn;
import com.sphere.core.snn.graph.GraphCatalog.Kind;
import com.sphere.core.snn.graph.GraphCatalog.Module;
import com.sphere.core.snn.graph.GraphCatalog.ParamInfo;
import com.sphere.core.snn.graph.GraphCatalog.PortInfo;
import com.sphere.core.snn.graph.GraphModel.Cell;
import com.sphere.core.snn.graph.GraphModel.Wire;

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
import javax.swing.JPanel;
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
    private GraphCatalog catalog = GraphCatalog.fallback();
    private final JPanel ribbonCards = new JPanel(new CardLayout());
    private final JPanel ribbonTabs = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final Map<String, JLabel> tabs = new LinkedHashMap<>();
    private final Map<String, JPanel> ribbonPages = new LinkedHashMap<>();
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
    private final Props properties = new Props();
    private final JScrollPane propScroll = new JScrollPane(properties, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    private final JTextPane log = new JTextPane();
    private final JLabel status = new JLabel(" ");
    private final JLabel statusRight = new JLabel(" ");
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "sphere-snn-graph");
        t.setDaemon(true);
        return t;
    });
    private volatile Process running;
    private volatile boolean busy;
    private String language = "cpp";
    private final Map<String, Flat> languageButtons = new LinkedHashMap<>();
    private final Map<String, Flat> functionButtons = new LinkedHashMap<>();
    private boolean refreshing;
    private JSpinner eventsSpinner;
    private JSpinner seedSpinner;
    private final Timer reflow = new Timer(150, e -> showProperties());
    private final JTextField ask = QuickAdd.hinted("Ask the network: a cell, a module, a command, or a whole sentence   (Ctrl+K)");
    private List<GraphDoctor.Problem> problems = List.of();
    private GraphPlanner.Built lastBuild;

    /** Graphs to start from, said in words: a click builds them, and shows how a sentence is read. */
    private static final String[][] RECIPES = {
        {"Jets at 13 TeV", "pythia8 13 TeV, anti-kt jets R=0.4 above 30 GeV, histogram of the leading jet pt and eta, number of jets, 300 events"},
        {"Electron shower", "10 GeV electrons in a PbWO4 calorimeter, histogram of the energy deposited, statistics of the fraction, 100 events"},
        {"Charged multiplicity", "minimum bias collisions at 13 TeV, charged particles with |eta| < 2.5 and pt > 0.5, histogram of the number of "
            + "particles and their eta, 200 events"},
        {"Top pairs, a cut", "top quark pairs at 13 TeV, anti-kt jets R=0.4, histogram of each jet pt, only events with at least 4 jets, 200 events"},
        {"Z events to HepMC3", "Z bosons at 13.6 TeV, histogram of the leading jet pt, write events to hepmc, 200 events"},
        {"Pions in iron", "50 GeV pions in an iron calorimeter 60 cm deep, histogram of the energy deposited in 40 bins, 100 events"}};
    private boolean restylePending;
    private final PropertyChangeListener themeListener = e -> themeChanged();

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
                reflow.restart();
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
            setUI(new BasicButtonUI());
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

    /** A large button: its icon above, its name below on one or two lines. */
    private Flat big(String text, Icon icon, String tip, Runnable action) {
        final Font font = CreoLook.ui(11f, false);
        final String[] lines = split(text);
        final Flat b = new Flat(lines.length == 1 ? text : "<html><center>" + esc(lines[0]) + "<br>" + esc(lines[1]) + "</center></html>", icon);
        b.setVerticalTextPosition(SwingConstants.BOTTOM);
        b.setHorizontalTextPosition(SwingConstants.CENTER);
        b.setIconTextGap(2);
        b.setFont(font);
        b.setToolTipText(tip);
        b.addActionListener(e -> action.run());
        final FontMetrics fm = b.getFontMetrics(font);
        int w = 0;
        for (String l : lines) {
            w = Math.max(w, fm.stringWidth(l));
        }
        b.setPreferredSize(new Dimension(Math.max(56, w + 16), 72));
        return b.fix();
    }

    /** A name of more than ten letters on two lines, cut at the space nearest its middle. */
    private static String[] split(String text) {
        if (text.length() <= 10 || !text.contains(" ")) {
            return new String[]{text};
        }
        int best = -1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == ' ' && (best < 0 || Math.abs(i - text.length() / 2) < Math.abs(best - text.length() / 2))) {
                best = i;
            }
        }
        return new String[]{text.substring(0, best), text.substring(best + 1)};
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
        p.add(group("Graph", big("New", CreoLook.icon("new", 30), "An empty graph (Ctrl+N)", this::newGraph),
            big("Open", CreoLook.icon("open", 30), "Open a graph (.snng) (Ctrl+O)", this::openDialog),
            big("Save", CreoLook.icon("save", 30), "Save the graph (Ctrl+S)", this::save),
            big("Save as", CreoLook.icon("saveas", 30), "Save the graph under another name", this::saveAs)));
        p.add(group("Edit", big("Undo", CreoLook.icon("undo", 30), "Ctrl+Z", this::undo),
            big("Redo", CreoLook.icon("redo", 30), "Ctrl+Y", this::redo),
            big("Duplicate", CreoLook.icon("duplicate", 30), "Ctrl+D", canvas::duplicateSelection),
            big("Delete", CreoLook.icon("delete", 30), "Delete", canvas::deleteSelection)));
        p.add(group("Examples", big("Jets", CreoLook.icon("jets", 30),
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
            for (Kind k : f.getValue()) {
                buttons.add(big(k.title(), CreoLook.shapeIcon(catalog.shapeOf(k.role()), CreoLook.family(k.family()), 28), tip(k),
                    () -> canvas.addKind(k.kind())));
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
        p.add(group("Describe", big("Describe a graph", CreoLook.icon("spark", 30), "<html>Write what you want, in plain English: the "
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
        p.add(group("Ask anywhere", note2("Type on the graphics area, double-click it,", "or drop an arrow in the void: what fits is offered")));
    }

    /** Lines of gray text in the ribbon, each a plain label (sized to its own text). */
    private static JPanel note2(String... lines) {
        final JPanel p = new JPanel(new GridLayout(lines.length, 1, 0, 2));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        for (String line : lines) {
            final JLabel l = new JLabel(line);
            l.setFont(CreoLook.ui(11f, false));
            l.putClientProperty("tone", "dim");
            l.setPreferredSize(new Dimension(l.getPreferredSize().width + 14, l.getPreferredSize().height));
            p.add(l);
        }
        return p;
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
        final List<QuickAdd.Item> out = new ArrayList<>();
        final GraphPlanner planner = new GraphPlanner(catalog);
        if (q.split("\\s+").length >= 3) {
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

    private static String languageTitle(String l) {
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
            final String where = "julia".equals(lang) && cppSideCache != null ? "Windows" : catalog.side.isEmpty() ? "" : catalog.side;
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
        p.add(group("Program", big("Show the code", CreoLook.icon("code", 30), "The program written in the three languages, a click on a "
                + "line selecting its cell", this::showCode),
            big("Run", CreoLook.icon("run", 30), "Written, built and run where its modules are (F5)", () -> run(language, null)),
            big("Verify 3 languages", CreoLook.icon("verify", 30), "The same graph in C++, Python and Julia, its results compared bin by bin",
                this::verify),
            big("Stop", CreoLook.icon("stop", 30), "Stops the run", this::stop)));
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
        canvas.repaint();
        showProperties();
        updateStatus();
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

    private static volatile String cppSideCache;
    private static volatile boolean cppSideKnown;

    /** The WSL distribution holding the C++ modules, read once (none away from Windows, or without WSL). */
    private static String cppSide() {
        if (!cppSideKnown) {
            final List<String> d = Snn.distros();
            cppSideCache = d.isEmpty() ? null : d.get(0);
            cppSideKnown = true;
        }
        return cppSideCache;
    }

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
                final String distro = cppSide();
                final String text = cortexJson(List.of("graph", "catalog"), distro, 600, line -> { });
                if (text == null) {
                    say("The cortex gave no cells: the palette is Sphere's own", true);
                    return;
                }
                final GraphCatalog c = GraphCatalog.parse(text);
                Files.createDirectories(graphsFolder());
                Files.writeString(cache, text, StandardCharsets.UTF_8);
                if (distro != null) {     // Julia is on Windows: its packages are read there
                    final String jl = cortexJson(List.of("graph", "catalog"), null, 600, line -> { });
                    if (jl != null) {
                        Files.writeString(julia, jl, StandardCharsets.UTF_8);
                        c.takeInstalled(GraphCatalog.parse(jl), "julia");
                    }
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
        refreshTree();
        canvas.repaint();
        if (fresh) {
            say("Cells read (" + c.side + "): " + c.kinds.size() + " kinds of cells; installed: " + c.installed.getOrDefault("cpp", List.of()).size()
                + " C++ modules, " + c.installed.getOrDefault("python", List.of()).size() + " Python modules, "
                + c.installed.getOrDefault("julia", List.of()).size() + " Julia packages" + (c.error == null ? "" : " (" + c.error + ")"), false);
        }
    }

    /** Runs the cortex and answers the JSON it marks with SNNGRAPH, every other line to out. */
    private String cortexJson(List<String> args, String distro, long seconds, Consumer<String> out) throws IOException {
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
            final Path plots = com.sphere.components.rootview.RootPlotsPanel.plotsFolder();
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

    /**
     * An example as the cortex writes it, always the same (graphs/examples/), opened as a graph of one's own: kept
     * under the first free name of the graphs folder once saved or run, so that nothing edited is ever written over.
     */
    private void example(String name) {
        say("The cortex writes the example '" + name + "'...", false);
        worker.submit(() -> {
            try {
                final Path pristine = graphsFolder().resolve("examples").resolve(name + ".snng");
                Files.createDirectories(pristine.getParent());
                final String distro = cppSide();
                final String where = distro == null ? pristine.toString() : MlLink.wslPath(pristine);
                cortexJson(List.of("graph", "example", name, where), distro, 300, line -> { });
                SwingUtilities.invokeLater(() -> {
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
                });
            } catch (IOException | RuntimeException e) {
                say("The example could not be written: " + e.getMessage(), true);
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

    private boolean saveAs() {
        final JFileChooser ch = new JFileChooser(graphsFolder().toFile());
        ch.setFileFilter(new FileNameExtensionFilter("Sphere graphs (*.snng)", "snng"));
        ch.setSelectedFile(graphsFolder().resolve(canvas.model.name + ".snng").toFile());
        if (ch.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return false;
        }
        Path p = ch.getSelectedFile().toPath();
        if (!p.getFileName().toString().endsWith(".snng")) {
            p = p.resolveSibling(p.getFileName() + ".snng");
        }
        canvas.model.name = p.getFileName().toString().replaceFirst("\\.snng$", "");
        canvas.model.file = p;
        return save();
    }

    /** The graph on disk for the cortex: its own file, or one in the graphs folder, without asking. */
    private boolean saveQuietly() {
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
        showProperties();
        updateStatus();
    }

    /** The doctor's look at the graph as it is now: its problems, and their marks on the cells. */
    private void examine() {
        problems = GraphDoctor.examine(canvas.model, catalog, new GraphPlanner(catalog), language, canvas::reach);
        canvas.marks = GraphDoctor.marks(problems);
    }

    @Override
    public void modelChanged() {
        examine();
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
        canvas.repaint();
    }

    @Override
    public void say(String message, boolean problem) {
        SwingUtilities.invokeLater(() -> {
            append(message + "\n", problem ? "error" : message.startsWith("✓") ? "good" : "normal");
            status.setText(CreoLook.label(message.length() > 160 ? message.substring(0, 159) + "…" : message, status.getFont()));
            status.setForeground(problem ? CreoLook.error() : CreoLook.text());
        });
    }

    @Override
    public void openProperties() {
        showProperties();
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

    private void updateStatus() {
        final GraphModel g = canvas.model;
        final String sel = canvas.selectedWire != null ? "arrow " + canvas.selectedWire.from + " → " + canvas.selectedWire.to
            : canvas.selection.isEmpty() ? g.cells.size() + " cells, " + g.wires.size() + " arrows" : canvas.selection.size() + " selected";
        statusRight.setText((errors() == 0 ? "" : errors() + " problem" + (errors() > 1 ? "s" : "") + "   ·   ") + sel
            + "   ·   " + canvas.languageName() + "   ·   " + (catalog.side.isEmpty() ? "Sphere" : catalog.side)
            + "   ·   zoom " + Math.round(canvas.zoom * 100) + " %");
        statusRight.setForeground(CreoLook.dim());
    }

    private void setLanguage(String lang) {
        language = lang;
        canvas.language = lang;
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
        final int w = propScroll.getViewport().getWidth();
        return w <= 0 ? 300 : Math.max(160, w - 34);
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

    /** The doctor's problems (of one cell, or all), each with its fix in one click. */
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
        properties.add(note(g.cells.size() + " cells, " + g.wires.size() + " arrows; " + g.events + " events, seed " + g.seed
            + ". Select a cell or an arrow to set it; type on the graphics area to add one."));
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

    /** Where a language's program is run: Julia where Julia is (Windows), the others where the C++ modules are. */
    private static String sideFor(String lang) {
        return "julia".equals(lang) ? null : cppSide();
    }

    private String pathFor(String distro) {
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
                final String distro = sideFor(lang);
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
                    if (after != null) {
                        after.accept(done);
                    }
                });
            }
        });
    }

    /** What a run said, onto the cells: their errors, their results. True when it went to its end. */
    @SuppressWarnings("unchecked")
    private boolean apply(String json, String lang) {
        final Object root = Json.parse(json);
        if (!(root instanceof Map<?, ?> rm)) {
            return false;
        }
        final Map<String, Object> m = (Map<String, Object>) rm;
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
            final Map<String, Object> em = (Map<String, Object>) e;
            errors.add(new String[]{em.get("cell") == null ? null : String.valueOf(em.get("cell")), String.valueOf(em.get("message")),
                em.get("line") == null ? "" : String.valueOf(em.get("line"))});
        }
        final Map<String, String> summaries = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> results = new LinkedHashMap<>();
        if (m.get("results") instanceof Map<?, ?> res && res.get("cells") instanceof Map<?, ?> cells) {
            for (Map.Entry<?, ?> e : cells.entrySet()) {
                if (e.getValue() instanceof Map<?, ?> v) {
                    summaries.put(String.valueOf(e.getKey()), summary((Map<String, Object>) v));
                    results.put(String.valueOf(e.getKey()), (Map<String, Object>) v);
                }
            }
        }
        final Map<String, Map<String, Object>> probes = new LinkedHashMap<>();
        if (m.get("results") instanceof Map<?, ?> res && res.get("probes") instanceof Map<?, ?> pm) {
            for (Map.Entry<?, ?> e : pm.entrySet()) {
                if (e.getValue() instanceof Map<?, ?> v) {
                    probes.put(String.valueOf(e.getKey()), (Map<String, Object>) v);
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
                final String distro = cppSide();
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

    @SuppressWarnings("unchecked")
    static Comparison comparison(String text) {
        final Map<String, Object> m = (Map<String, Object>) Json.parse(text);
        final List<String> langs = new ArrayList<>();
        for (Object o : Json.list(m, "languages")) {
            langs.add(String.valueOf(o));
        }
        final List<Object[]> rows = new ArrayList<>();
        if (m.get("cells") instanceof Map<?, ?> cells) {
            for (Map.Entry<?, ?> e : cells.entrySet()) {
                final Map<String, Object> entry = (Map<String, Object>) e.getValue();
                final Object[] row = new Object[langs.size() + 1];
                row[0] = e.getKey() + "  " + Json.text(entry, "title", "");
                row[1] = "reference";
                if (entry.get("languages") instanceof Map<?, ?> ls) {
                    for (int k = 1; k < langs.size(); k++) {
                        final Map<String, Object> x = (Map<String, Object>) ls.get(langs.get(k));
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
            worker.submit(() -> {
                try {
                    final String distro = sideFor(l);
                    final String text = cortexJson(List.of("graph", "generate", pathFor(distro), "--lang", l), distro, 300, line -> { });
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

    @SuppressWarnings("unchecked")
    private void fillCode(CodeTextPane area, Map<String, int[]> map, String json, String lang, JLabel said) {
        if (json == null) {
            area.setText("// the cortex wrote nothing");
            return;
        }
        final Map<String, Object> m = (Map<String, Object>) Json.parse(json);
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
