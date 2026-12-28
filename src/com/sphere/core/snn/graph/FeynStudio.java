package com.sphere.core.snn.graph;

import com.sphere.core.commands.components.editor.CodeTextPane;
import com.sphere.core.commands.components.editor.LanguageSpec;
import com.sphere.core.commands.components.editor.SyntaxHighlighter;
import com.sphere.core.snn.Snn;
import com.sphere.core.snn.feynman.FeynCheck;
import com.sphere.core.snn.feynman.FeynCode;
import com.sphere.core.snn.feynman.FeynDiagram;
import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Style;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;
import com.sphere.core.snn.feynman.FeynEvents;
import com.sphere.core.snn.feynman.FeynExport;
import com.sphere.core.snn.feynman.FeynGenerator;
import com.sphere.core.snn.feynman.FeynGeometry;
import com.sphere.core.snn.feynman.FeynLayout;
import com.sphere.core.snn.feynman.FeynMarkup;
import com.sphere.core.snn.feynman.FeynPainter;
import com.sphere.core.snn.feynman.FeynRun;
import com.sphere.core.bridge.Toolchain;
import com.sphere.core.snn.feynman.FeynSM;
import com.sphere.core.snn.feynman.FeynTemplates;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;

/**
 * Feynman Studio: Feynman diagrams drawn, generated, checked and sent where they are wanted, in a window dressed as PTC
 * Creo dresses its own (its ribbon and its File menu, its Model Tree at the left, its Properties at the right, its
 * gradient graphics area). ':feynman' opens it on its own (a command of the system), ':snn' from its graph.
 *
 * <p>The diagrams come from a process typed at the top right ({@code e+ e- > mu+ mu-}, {@code g g > t t~}: every
 * tree-level diagram of the Standard Model is found, laid out and labelled), from a template, from the mouse, or from a
 * file: File › Open takes a .feyn file, a program of C++, ROOT, Python or Julia (its block of diagrams, the program one
 * with the studio from then on), or a file of events (HepMC3, HepMC2, Les Houches, HEPEVT), each event's hard process
 * drawn as its generator marks it, Alt+→ going to the next; the events ':hepmc' holds come the same way. Each diagram is
 * checked as it is drawn (charge, fermion number, colour, the vertices the Standard Model has), what is wrong is shown
 * where it is, and a vertex two lines meet at is offered the particles that complete it.
 *
 * <p>They go: to a .feyn file, to a program (File › Save As, Save Program), to a PDF (a page each, or a contact sheet),
 * to SVG, PNG or TikZ, to Sphere's Plots; into a program written in C++, ROOT, Python or Julia (carrying its small
 * library, or taking it from Sphere's bridge), saved, opened in SphereCoder, copied, or run (File › Run Program: the
 * compiler, Python, Julia or ROOT settings.conf names, the PDF it draws opened in :spdf); or into the ':snn' graph, as a
 * cell drawing them at the end of a run. "Send to..." offers all of these at once.
 */
public final class FeynStudio extends JFrame implements FeynCanvas.Listener {

    private static final long serialVersionUID = 1L;

    private static FeynStudio current;

    /** The studio when it is open; null when it is not (it is not opened for that). */
    static FeynStudio ifOpen() {
        return current != null && current.isDisplayable() ? current : null;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Opening
    // ------------------------------------------------------------------------------------------------------------------

    /** Opens the studio as it was left (or on an example), or brings it forward. */
    public static void open() {
        open(null, null);
    }

    /** Opens the studio on these diagrams (when given), or brings it forward. */
    public static void open(List<FeynDiagram> diagrams, String what) {
        SwingUtilities.invokeLater(() -> {
            final FeynStudio s = instance();
            if (diagrams != null && !diagrams.isEmpty()) {
                s.replace(copies(diagrams), what == null ? diagrams.size() + " diagram(s)" : what, true);
            }
        });
    }

    /** Opens the studio on the diagrams of a process, generated. */
    public static void openProcess(String process) {
        SwingUtilities.invokeLater(() -> {
            final FeynStudio s = instance();
            s.processField.setText(process == null ? "" : process.trim());
            s.generate();
        });
    }

    /**
     * Opens the studio on the diagrams of a process, then sends them where asked: "pdf", "sheet", "tikz", "graph", a
     * language (CPP, ROOT, PYTHON, JULIA), or null to offer every place.
     */
    public static void openAndSend(String process, String where) {
        SwingUtilities.invokeLater(() -> {
            final FeynStudio s = instance();
            s.processField.setText(process == null ? "" : process.trim());
            s.afterGenerate = () -> s.sendTo(where);
            s.generate();
        });
    }

    /**
     * Opens the studio on the diagrams of a process generated in this model, of every order when asked (as ':snn feynman'
     * asks it); then, when 'send' is set, offers the places they go ('where' chosen first, or none).
     */
    public static void openProcess(String process, FeynSM.Options model, boolean everyOrder, boolean send, String where) {
        SwingUtilities.invokeLater(() -> {
            final FeynStudio s = instance();
            final FeynSM.Options m = model == null ? FeynSM.Options.DEFAULT : model;
            s.ckm = m.ckm();
            s.lightYukawa = m.lightYukawa();
            s.heft = m.heft();
            s.allOrders = everyOrder;
            s.syncModelBoxes();
            s.processField.setText(process == null ? "" : process.trim());
            s.afterGenerate = send ? () -> s.sendTo(where) : null;
            s.generate();
        });
    }

    /** Opens the studio on a .feyn file. */
    public static void openFile(Path file) {
        SwingUtilities.invokeLater(() -> instance().load(file));
    }

    /**
     * Opens what a file holds, as its kind says: diagrams (.feyn); a program of C++, ROOT, Python or Julia (its block of
     * diagrams taken, the program one with the studio from then on); events (HepMC3, HepMC2, Les Houches, HEPEVT: the
     * first one drawn).
     */
    public static void openPath(Path file) {
        SwingUtilities.invokeLater(() -> instance().openAny(file));
    }

    /** Opens the studio on an event of a file (counted from 1); every diagram of its process when 'generate'. */
    public static void openEvents(Path file, int number, boolean generate) {
        SwingUtilities.invokeLater(() -> instance().showEvents(file, number, generate));
    }

    /** Opens the studio on an event ':hepmc' holds (counted from 0, as ':hepmc' counts; -1 its current one). */
    public static void openHeld(int index, boolean generate) {
        SwingUtilities.invokeLater(() -> instance().showHeld(index, generate));
    }

    /**
     * Saves what the studio holds: in its own file when 'target' is null (the .feyn, or the program it is one with,
     * else Save As), else in 'target' as its extension says (.feyn, .cpp, .C, .py, .jl, .pdf, .svg, .png, .tex).
     */
    public static void saveTo(Path target) {
        SwingUtilities.invokeLater(() -> {
            final FeynStudio s = instance();
            if (target == null) {
                s.save();
            } else {
                s.saveAsPath(target);
            }
        });
    }

    /** The program of the studio's diagrams in a language (null: the last one) written, run, and what it drew shown. */
    public static void runProgram(FeynCode.Language lang) {
        SwingUtilities.invokeLater(() -> instance().run(lang));
    }

    /** A new set of diagrams in the studio (one empty diagram; Ctrl+Z gives the set before back). */
    public static void openNew() {
        SwingUtilities.invokeLater(() -> instance().newSet());
    }

    /** Closes the studio when it is open, asking first about what is not saved. */
    public static void closeIfOpen() {
        SwingUtilities.invokeLater(() -> {
            final FeynStudio s = ifOpen();
            if (s != null) {
                s.close();
            }
        });
    }

    /** The files the studio opened or saved lately, most recent first (those still there). */
    public static List<Path> recentFiles() {
        return recent();
    }

    /** The studio's "Send to..." on what it holds once what was asked before is done ('where' chosen first, or none). */
    public static void send(String where) {
        SwingUtilities.invokeLater(() -> instance().sendTo(where));
    }

    /** Copies of the diagrams the open studio holds now, read on the event thread; null when it is not open. */
    public static List<FeynDiagram> held() {
        final List<List<FeynDiagram>> out = new ArrayList<>(1);
        final Runnable read = () -> {
            if (current != null && current.isDisplayable()) {
                out.add(copies(current.diagrams));
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            read.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(read);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (java.lang.reflect.InvocationTargetException e) {
                return null;
            }
        }
        return out.isEmpty() ? null : out.get(0);
    }

    /** The processes the studio offers to start from: each process, and a word on it. */
    public static List<String[]> examples() {
        final List<String[]> out = new ArrayList<>();
        for (String[] e : EXAMPLES) {
            out.add(e.clone());
        }
        return out;
    }

    /** The studio's folder, made when missing: where the console writes what it is asked to without a path. */
    public static Path home() {
        return folder();
    }

    /**
     * Opens the studio on diagrams that live elsewhere (a cell of the ':snn' graph): "Update" gives them back, edited, to
     * 'back'.
     */
    public static void edit(List<FeynDiagram> diagrams, String name, Consumer<List<FeynDiagram>> back) {
        SwingUtilities.invokeLater(() -> {
            final FeynStudio s = instance();
            s.replace(copies(diagrams), "the diagrams of " + name, true);
            s.back = back;
            s.backName = name;
            s.file = null;
            s.dirty = false;
            s.updateTitle();
            s.ribbon.refresh();
            s.say("Editing " + name + ": File › Update (or Insert › Update the cell) gives the diagrams back to the graph.", false);
        });
    }

    static FeynStudio instance() {
        if (current != null && current.isDisplayable()) {
            current.toFront();
            current.setState(JFrame.NORMAL);
            return current;
        }
        FeynWarmUp.opening();                   // what the warm-up has left, the build does faster alone
        current = new FeynStudio();
        current.setVisible(true);
        return current;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // State
    // ------------------------------------------------------------------------------------------------------------------

    private final transient List<FeynDiagram> diagrams = new ArrayList<>();
    private int index;
    private transient Path file;
    private transient Path lastFolder;
    private boolean dirty;
    private transient Consumer<List<FeynDiagram>> back;
    private String backName;
    /** What waits for the diagrams being generated (the choice of where they go). */
    private transient Runnable afterGenerate;
    /** The events drawn one at a time: a file of them, or those ':hepmc' holds (null: none). */
    private transient EventSource events;
    /** The number of the event drawn, or asked for last (its source's own count). */
    private int eventAt;
    /** The event the diagram shown is (null once the diagrams are no longer its own). */
    private transient FeynEvents.Drawn event;
    /** The language Run uses when none is said: the last one run. */
    private FeynCode.Language runLanguage = FeynCode.Language.CPP;

    private record Snapshot(List<FeynDiagram> diagrams, int index) {
    }

    private final transient Deque<Snapshot> undo = new ArrayDeque<>();
    private final transient Deque<Snapshot> redo = new ArrayDeque<>();

    // the model's options, and how programs are written
    private boolean ckm;
    private boolean lightYukawa;
    private boolean heft;
    private boolean allOrders;
    boolean embed = true;
    boolean allScope = true;
    boolean rootCell;

    private boolean building;
    private boolean fieldSession;
    private boolean refreshing;
    private boolean feynTyped;
    private boolean feynSetting;

    // ------------------------------------------------------------------------------------------------------------------
    // Parts
    // ------------------------------------------------------------------------------------------------------------------

    private final CreoRibbon ribbon = new CreoRibbon("Sphere · Feynman Studio");
    private final FeynCanvas canvas = new FeynCanvas(this);
    private final JTextField processField = new JTextField("e+ e- > mu+ mu-");
    private final DefaultListModel<FeynDiagram> galleryModel = new DefaultListModel<>();
    private final JList<FeynDiagram> gallery = new JList<>(galleryModel);
    private final transient Map<FeynDiagram, FeynGeometry> thumbs = new IdentityHashMap<>();
    private final DefaultMutableTreeNode treeRoot = new DefaultMutableTreeNode();
    private final JTree tree = new JTree(new DefaultTreeModel(treeRoot));
    private final JPanel properties = new JPanel();
    private final JScrollPane propScroll = new JScrollPane(properties);
    private final JLabel checkSummary = new JLabel(" ");
    private final DefaultListModel<FeynCheck.Item> checkModel = new DefaultListModel<>();
    private final JList<FeynCheck.Item> checkList = new JList<>(checkModel);
    private transient FeynCheck.Report report;
    private final JTabbedPane bottom = new JTabbedPane();
    /** The program tabs, named after what this machine has: "C++20", "Python 3.14.3", "Julia 1.12.5", "ROOT 6.32/02". */
    private JComponent cppTab, rootTab, pythonTab, juliaTab;
    /** Hears Toolchain's answers (on its thread) and renames the tabs on the Swing thread. */
    private final transient Runnable toolsListener = () -> SwingUtilities.invokeLater(this::nameTabs);
    private final JTextPane log = new JTextPane();
    private final CodeTextPane feynText = new CodeTextPane();
    private final transient Map<String, CodeTextPane> codeViews = new LinkedHashMap<>();
    private final JLabel status = new JLabel(" ");
    private final JLabel statusRight = new JLabel(" ");
    /** The program of SphereCoder the diagrams are one with (:scode), and its state in the status bar. */
    final transient FeynCodeLink code = new FeynCodeLink(this);
    private final JLabel codeState = new JLabel();
    private final JLabel particleNow = new JLabel(" ");
    private final Timer previewTimer = new Timer(260, e -> refreshPreview());
    private final transient ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "feynman-studio");
        t.setDaemon(true);
        return t;
    });
    private JTextField labelField;
    private JSplitPane leftSplit;
    private JSplitPane body;
    private JSplitPane vertical;
    private final transient List<JCheckBox> modelBoxes = new ArrayList<>();
    private boolean restylePending;
    private final transient PropertyChangeListener themeListener = e -> themeChanged();

    private static final String[] MARKS = {"none", "dot", "blob", "cross", "empty", "square"};
    private static final String[] MARK_TITLES = {"None", "Dot", "Blob (a loop, a form factor)", "Cross (a counterterm)",
        "Empty circle", "Square"};
    private static final String[][] EXAMPLES = {
        {"e+ e- > mu+ mu-", "Muon pairs: a photon and a Z in the s-channel"},
        {"e+ e- > e+ e-", "Bhabha scattering: the s- and the t-channel"},
        {"e- a > e- a", "Compton scattering"},
        {"u u~ > z > e+ e-", "Drell-Yan through a Z"},
        {"u d~ > w+ > e+ ve", "A W at the LHC, decaying to leptons"},
        {"g g > t t~", "Top pairs from gluons: the s-, t- and u-channel"},
        {"u u~ > t t~", "Top pairs from quarks"},
        {"g g > g g", "Gluon scattering, its four-gluon vertex included"},
        {"e+ e- > w+ w-", "W pairs at LEP2: the gauge cancellation"},
        {"e+ e- > z h", "Higgs-strahlung"},
        {"g g > h", "Higgs production by gluon fusion (HEFT)"},
        {"u u~ > g g", "Two gluons from a quark pair"},
        {"g g > t t~ g", "Top pairs and a jet"}};
    private static final int[] COLORS = {0x000000, 0xD62728, 0x1F77B4, 0x2CA02C, 0xFF7F0E, 0x9467BD, 0x7F7F7F};
    private static final String[] COLOR_TITLES = {"Ink (black)", "Red", "Blue", "Green", "Orange", "Violet", "Grey"};

    private FeynStudio() {
        super("Feynman Studio");
        CreoLook.dark = sphereDark();
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setSize(1480, 920);
        setMinimumSize(new Dimension(980, 620));
        setLocationRelativeTo(null);
        setIconImage(iconImage());
        final JPanel root = new JPanel(new BorderLayout());
        root.add(buildRibbon(), BorderLayout.NORTH);

        // the left: the Model Tree of the diagram over the gallery of every diagram
        tree.setRootVisible(true);
        tree.setOpaque(false);
        tree.setRowHeight(20);
        tree.setCellRenderer(new TreeRenderer());
        tree.addTreeSelectionListener(e -> {
            if (refreshing || e.getPath() == null) {
                return;
            }
            if (e.getPath().getLastPathComponent() instanceof DefaultMutableTreeNode n && n.getUserObject() instanceof Node k
                && k.id() != null) {
                canvas.select(k.id(), false);
            }
        });
        final JScrollPane treeScroll = new JScrollPane(tree);
        treeScroll.setBorder(BorderFactory.createEmptyBorder());
        gallery.setCellRenderer(new GalleryCell());
        gallery.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        gallery.addListSelectionListener(e -> {
            if (refreshing || e.getValueIsAdjusting()) {
                return;
            }
            final int i = gallery.getSelectedIndex();
            if (i >= 0 && i != index) {
                showDiagram(i);
            }
        });
        final JScrollPane galleryScroll = new JScrollPane(gallery);
        galleryScroll.setBorder(BorderFactory.createEmptyBorder());
        galleryScroll.getVerticalScrollBar().setUnitIncrement(24);
        leftSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, CreoRibbon.titled("Model Tree", treeScroll),
            CreoRibbon.titled("Diagrams", galleryScroll));
        leftSplit.setResizeWeight(0.42);
        leftSplit.setDividerSize(5);
        leftSplit.setBorder(null);

        // the right: the properties of what is selected over the physics check
        properties.setLayout(new BoxLayout(properties, BoxLayout.Y_AXIS));
        propScroll.setBorder(BorderFactory.createEmptyBorder());
        propScroll.getVerticalScrollBar().setUnitIncrement(18);
        checkList.setCellRenderer(new ItemRenderer());
        checkList.addListSelectionListener(e -> {
            final FeynCheck.Item it = checkList.getSelectedValue();
            if (!e.getValueIsAdjusting() && it != null && it.about() != null && !refreshing) {
                canvas.select(it.about(), false);
            }
        });
        final JPanel check = new JPanel(new BorderLayout());
        checkSummary.setBorder(BorderFactory.createEmptyBorder(2, 10, 6, 10));
        checkSummary.setFont(CreoLook.ui(11.5f, false));
        check.add(checkSummary, BorderLayout.NORTH);
        final JScrollPane checkScroll = new JScrollPane(checkList);
        checkScroll.setBorder(BorderFactory.createEmptyBorder());
        check.add(checkScroll, BorderLayout.CENTER);
        final JSplitPane right = new JSplitPane(JSplitPane.VERTICAL_SPLIT, CreoRibbon.titled("Properties", propScroll),
            CreoRibbon.titled("Physics check", check));
        right.setResizeWeight(0.62);
        right.setDividerSize(5);
        right.setBorder(null);
        right.setPreferredSize(new Dimension(350, 100));

        final JSplitPane middle = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, canvas, right);
        middle.setResizeWeight(1);
        middle.setDividerSize(5);
        middle.setBorder(null);
        body = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftSplit, middle);
        body.setDividerLocation(250);
        body.setDividerSize(5);
        body.setBorder(null);

        // the bottom: the messages, the .feyn text, and the programs as they will be written
        log.setEditable(false);
        log.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 12));
        final JScrollPane logScroll = new JScrollPane(log);
        logScroll.setBorder(BorderFactory.createEmptyBorder());
        bottom.addTab("Messages", CreoLook.icon("explain", 16), logScroll);
        bottom.addTab(".feyn", FeynIcons.of("feyn", 16), feynPanel());
        bottom.addTab("TikZ", FeynIcons.of("tikz", 16), codePanel("tikz", LanguageSpec.LATEX));
        cppTab = codePanel(FeynCode.Language.CPP.name(), LanguageSpec.CPP);
        rootTab = codePanel(FeynCode.Language.ROOT.name(), LanguageSpec.CPP);
        pythonTab = codePanel(FeynCode.Language.PYTHON.name(), LanguageSpec.PYTHON);
        juliaTab = codePanel(FeynCode.Language.JULIA.name(), LanguageSpec.JULIA);
        bottom.addTab("C++", CreoLook.icon("cpp", 16), cppTab);
        bottom.addTab("ROOT", FeynIcons.of("root", 16), rootTab);
        bottom.addTab("Python", CreoLook.icon("python", 16), pythonTab);
        bottom.addTab("Julia", CreoLook.icon("julia", 16), juliaTab);
        // the tabs say what this machine has (C++20, Python 3.14.3 ...), read from its own tools, never assumed
        Toolchain.listen(toolsListener);
        nameTabs();
        bottom.addChangeListener(e -> refreshPreview());
        bottom.setPreferredSize(new Dimension(100, 190));
        vertical = new JSplitPane(JSplitPane.VERTICAL_SPLIT, body, bottom);
        vertical.setResizeWeight(1);
        vertical.setDividerSize(5);
        vertical.setBorder(null);
        root.add(vertical, BorderLayout.CENTER);

        final JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createEmptyBorder(3, 10, 3, 10));
        status.setFont(CreoLook.ui(11.5f, false));
        statusRight.setFont(CreoLook.ui(11.5f, false));
        statusRight.putClientProperty("tone", "dim");
        bar.add(status, BorderLayout.CENTER);
        final JPanel east = new JPanel(new FlowLayout(FlowLayout.RIGHT, 16, 0));
        east.setOpaque(false);
        codeState.setFont(CreoLook.ui(11.5f, false));
        codeState.setVisible(false);
        codeState.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
        codeState.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                code.showProgram();
            }
        });
        east.add(codeState);
        east.add(statusRight);
        bar.add(east, BorderLayout.EAST);
        root.add(bar, BorderLayout.SOUTH);
        setContentPane(root);
        SwingUtilities.invokeLater(() -> middle.setDividerLocation(Math.max(300, middle.getWidth() - 360)));
        previewTimer.setRepeats(false);
        keys();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                close();
            }
        });
        UIManager.getDefaults().addPropertyChangeListener(themeListener);
        restyle();
        say("Feynman Studio: type a process at the top right and press Enter, take a template (File), or draw (Draw).", false);
        start();
    }

    /** Where the studio was left, or a first example. */
    private void start() {
        final Path last = folder().resolve("last.feyn");
        try {
            if (Files.isRegularFile(last)) {
                final List<FeynDiagram> ds = FeynDiagram.parse(Files.readString(last, StandardCharsets.UTF_8));
                if (!ds.isEmpty()) {
                    replace(ds, "the diagrams left last time", false);
                    dirty = false;
                    updateTitle();
                    return;
                }
            }
        } catch (IOException | FeynDiagram.ParseException | RuntimeException unreadable) {
            say("The diagrams left last time could not be read again (" + unreadable.getMessage() + ").", true);
        }
        try {
            final FeynGenerator.Result r = FeynGenerator.generate("e+ e- > mu+ mu-");
            if (r.count() > 0) {
                replace(r.diagrams(), "an example: " + r.summary(), false);
                dirty = false;
                updateTitle();
                return;
            }
        } catch (FeynGenerator.ProcessException | RuntimeException e) {
            // a template then
        }
        replace(List.of(FeynTemplates.all().get(0).diagram()), "an example", false);
        dirty = false;
        updateTitle();
    }

    private static java.awt.Image iconImage() {
        final BufferedImage img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        final Graphics2D g = img.createGraphics();
        FeynIcons.of("logo", 32).paintIcon(null, g, 0, 0);
        g.dispose();
        return img;
    }

    private static boolean sphereDark() {
        try {
            return com.sphere.theme.ThemeManager.getCurrentPalette() == com.sphere.theme.ThemePaletteDark.INSTANCE;
        } catch (RuntimeException | LinkageError e) {
            return CreoLook.dark;
        }
    }

    /** The studio's folder: where it keeps what was left last time, and writes what it opens in SphereCoder. */
    static Path folder() {
        Path f;
        try {
            f = Snn.folder().resolve("feynman");
        } catch (RuntimeException | LinkageError e) {
            f = Path.of(System.getProperty("user.home"), ".sphere", "feynman");
        }
        try {
            Files.createDirectories(f);
        } catch (IOException ignored) {
            // written later, or said then
        }
        return f;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The ribbon
    // ------------------------------------------------------------------------------------------------------------------

    private JComponent buildRibbon() {
        ribbon.quick(
            CreoRibbon.tiny(FeynIcons.of("new", 18), "New diagram (Ctrl+N)", this::newDiagram),
            CreoRibbon.tiny(FeynIcons.of("open", 18), "Open: diagrams (.feyn), a program (C++, ROOT, Python, Julia), events (HepMC,"
                + " Les Houches) (Ctrl+O)", this::openDialog),
            CreoRibbon.tiny(FeynIcons.of("save", 18), "Save (Ctrl+S)", this::save),
            CreoRibbon.tiny(FeynIcons.of("undo", 18), "Undo (Ctrl+Z)", this::undo),
            CreoRibbon.tiny(FeynIcons.of("redo", 18), "Redo (Ctrl+Y)", this::redo),
            spacer(10),
            CreoRibbon.tiny(FeynIcons.of("pdf", 18), "Export as PDF (Ctrl+E)", this::exportPdf),
            CreoRibbon.tiny(FeynIcons.of("sendto", 18), "Send to... a PDF, a program, the :snn graph (Ctrl+I)", () -> sendTo(null)));
        final JPanel box = new JPanel(new BorderLayout(6, 0));
        box.setBorder(BorderFactory.createEmptyBorder(3, 4, 3, 10));
        final JLabel l = new JLabel("Process ", FeynIcons.of("generate", 18), SwingConstants.LEFT);
        l.setFont(CreoLook.ui(12f, true));
        box.add(l, BorderLayout.WEST);
        processField.setFont(CreoLook.ui(12.5f, false));
        processField.setPreferredSize(new Dimension(400, 27));
        processField.setToolTipText("<html>A process, as MadGraph writes it: <b>e+ e- &gt; mu+ mu-</b>, <b>p p &gt; t t~</b>,"
            + " <b>u u~ &gt; z &gt; e+ e-</b> (a Z in the s-channel), <b>... / z</b> (no Z), <b>$ a</b> (no s-channel photon),"
            + " <b>QED&lt;=4</b> (orders).<br>Enter (or F5) finds every tree-level diagram.</html>");
        processField.addActionListener(e -> generate());
        box.add(processField, BorderLayout.CENTER);
        box.add(CreoRibbon.tiny(FeynIcons.of("run", 18), "Generate the diagrams (Enter, F5)", this::generate), BorderLayout.EAST);
        ribbon.east(box);
        pageFile();
        pageProcess();
        pageDraw();
        pageArrange();
        pagePhysics();
        pageExport();
        pageInsert();
        pageView();
        ribbon.select("draw");
        return ribbon;
    }

    private static JComponent spacer(int w) {
        final JPanel p = new JPanel();
        p.setOpaque(false);
        p.setPreferredSize(new Dimension(w, 4));
        return p;
    }

    private static GraphWindow.Flat big(String text, String icon, String tip, Runnable r) {
        return CreoRibbon.big(text, FeynIcons.of(icon, 30), tip, r);
    }

    private static GraphWindow.Flat small(String text, String icon, String tip, Runnable r) {
        return CreoRibbon.small(text, FeynIcons.of(icon, 18), tip, r);
    }

    /** A large button opening a menu under itself. */
    private static GraphWindow.Flat menuButton(String text, String icon, String tip, java.util.function.Supplier<JPopupMenu> menu) {
        final GraphWindow.Flat[] b = new GraphWindow.Flat[1];
        b[0] = big(text, icon, tip, () -> menu.get().show(b[0], 0, b[0].getHeight()));
        return b[0];
    }

    private JCheckBox ribbonCheck(String text, String tip, boolean on, Consumer<Boolean> set) {
        final JCheckBox c = new JCheckBox(text, on);
        c.setOpaque(false);
        c.setFont(CreoLook.ui(11.5f, false));
        c.setToolTipText(tip);
        c.addActionListener(e -> {
            set.accept(c.isSelected());
            ribbon.refresh();
        });
        return c;
    }

    private void pageFile() {
        final JPanel p = ribbon.tab("File", "file");
        ribbon.fileMenu(this::fileMenu);           // the green tab opens Creo's File menu (Alt+F too)
        p.add(CreoRibbon.group("Diagrams",
            big("New", "new", "A new diagram, empty, after this one (Ctrl+N)", this::newDiagram),
            big("Open", "open", "<html><b>Open</b> (Ctrl+O): Feynman diagrams (.feyn); a program of C++, ROOT, Python or Julia (its"
                + " diagrams taken, the program one with the studio);<br>events of HepMC3, HepMC2, Les Houches or HEPEVT (each event's"
                + " hard process drawn)</html>", this::openDialog),
            big("Save", "save", "Save (Ctrl+S): the .feyn file, or the program the studio is one with", this::save),
            CreoRibbon.stack(List.of(
                small("Save as...", "saveas", "In a file of any kind: .feyn, a program (.cpp .C .py .jl), PDF, SVG, PNG, TikZ"
                    + " (Ctrl+Shift+S)", this::saveAs),
                small("Save a copy...", "copy", "The diagrams in another file of any kind, the studio staying with its own",
                    this::saveCopy),
                recentButton())),
            CreoRibbon.stack(List.of(
                small("Duplicate", "duplicate", "A copy of this diagram, after it (Ctrl+D)", this::duplicate),
                small("Remove", "remove", "This diagram taken out of the set", this::removeDiagram)))));
        p.add(CreoRibbon.group("Program",
            menuButton("Save Program", "program", "The diagrams as a program of C++, ROOT, Python or Julia, saved where you choose",
                this::programMenu),
            menuButton("Run", "runprog", "<html><b>Run</b> (Ctrl+R): the program written, compiled and run with the tools settings.conf"
                + " names (g++, Python, Julia, ROOT);<br>what it says in Messages, the PDF it draws opened in :spdf</html>", this::runMenu),
            CreoRibbon.stack(List.of(
                small("Run a file...", "runprog", "A program of your own run (C++, ROOT, Python, Julia), the PDF it draws shown",
                    this::runFileDialog),
                small("Tools", "tools", "The compilers and interpreters found (settings.conf: GPP_DIR, PYTHON_EXEC, JULIA_DIR,"
                    + " ROOT_DIR)", this::showTools)))));
        final GraphWindow.Flat next = small("Next", "next", "The next event (Alt+→)", () -> stepEvent(1));
        final GraphWindow.Flat previous = small("Previous", "prev", "The event before (Alt+←)", () -> stepEvent(-1));
        final GraphWindow.Flat go = small("Go to...", "hepmc", "An event by its number", this::goToEventDialog);
        final GraphWindow.Flat kinds = small("Processes", "particles", "The processes of the events, how many have each: one"
            + " chosen, its first event or every diagram of it", this::eventProcesses);
        final GraphWindow.Flat every = small("Every diagram", "generate", "Every tree-level diagram of the event's process (F5)",
            this::eventDiagrams);
        for (GraphWindow.Flat f : new GraphWindow.Flat[]{next, previous, go, kinds}) {
            ribbon.toggle(f, () -> {
                f.setEnabled(events != null);
                return false;
            });
        }
        ribbon.toggle(every, () -> {
            every.setEnabled(event != null && !event.toGenerate().isEmpty());
            return false;
        });
        p.add(CreoRibbon.group("Events",
            big("Events", "hepmc", "<html><b>A file of events</b> (Ctrl+Shift+O): HepMC3, HepMC2, Les Houches (MadGraph), HEPEVT,"
                + " compressed or not.<br>Each event's hard process drawn as its generator marks it; Alt+→ goes to the next</html>",
                this::openEventsDialog),
            CreoRibbon.stack(List.of(next, previous, go)),
            CreoRibbon.stack(List.of(kinds, every,
                small("From :hepmc", "events", "The events :hepmc holds: its current one drawn", () -> showHeld(-1, false))))));
        p.add(CreoRibbon.group("Templates",
            menuButton("Templates", "templates", "The diagrams every physicist draws, by family: a click adds one", this::templatesMenu),
            CreoRibbon.stack(List.of(
                small("All of them", "gallery", "Every template, a diagram each (a catalogue to start from)", this::allTemplates)))));
        final GraphWindow.Flat update = big("Update", "graph", "Give the diagrams back to the cell of the :snn graph they came from",
            this::updateBack);
        final JComponent graph = CreoRibbon.group("Graph", update);
        ribbon.toggle(update, () -> {
            graph.setVisible(back != null);        // only for diagrams that came from a cell of the graph: no empty group else
            return false;
        });
        p.add(graph);
        p.add(CreoRibbon.group("Window", big("Close", "close", "Close the studio (what it holds is kept for the next time)", this::close)));
    }

    private void pageProcess() {
        final JPanel p = ribbon.tab("Process", "process");
        final List<JComponent> boxes = new ArrayList<>();
        boxes.add(modelBox("CKM mixing", "W vertices between the generations (u d~, c s~, u s~, ...): the CKM matrix", () -> ckm, v -> ckm = v));
        boxes.add(modelBox("Light Yukawas", "The Higgs couples to the light fermions too (by default only to t, b, tau, mu, c)",
            () -> lightYukawa, v -> lightYukawa = v));
        boxes.add(modelBox("HEFT (g g h)", "The effective gluon-gluon-Higgs vertex of a heavy top: g g > h at tree level",
            () -> heft, v -> heft = v));
        final JCheckBox every = ribbonCheck("All orders", "Every diagram of the process, not only those of the lowest order (WEIGHTED<=99)",
            allOrders, v -> allOrders = v);
        every.putClientProperty("model", (java.util.function.BooleanSupplier) () -> allOrders);   // set again from outside too
        modelBoxes.add(every);
        boxes.add(every);
        p.add(CreoRibbon.group("Generate",
            big("Generate", "generate", "Every tree-level diagram of the process typed at the top right (Enter, F5)", this::generate),
            CreoRibbon.stack(boxes)));
        p.add(CreoRibbon.group("Processes", menuButton("Examples", "logo", "Processes to start from", this::examplesMenu)));
        p.add(CreoRibbon.group("Diagrams",
            big("Previous", "prev", "The diagram before (Page Up)", () -> step(-1)),
            big("Next", "next", "The diagram after (Page Down)", () -> step(1)),
            CreoRibbon.stack(List.of(
                small("Keep this one", "check", "Every other diagram taken out of the set", this::keepOnly),
                small("Duplicate", "duplicate", "A copy of this diagram, after it", this::duplicate),
                small("Remove", "remove", "This diagram taken out of the set", this::removeDiagram)))));
    }

    private JCheckBox modelBox(String text, String tip, java.util.function.BooleanSupplier get, Consumer<Boolean> set) {
        final JCheckBox c = ribbonCheck(text, tip, get.getAsBoolean(), v -> {
            set.accept(v);
            syncModelBoxes();
            refreshCheck();
            if (!canvas.selected.isEmpty()) {
                buildProperties();
            }
        });
        c.putClientProperty("model", get);
        modelBoxes.add(c);
        return c;
    }

    private void syncModelBoxes() {
        for (JCheckBox c : modelBoxes) {
            if (c.getClientProperty("model") instanceof java.util.function.BooleanSupplier s && c.isSelected() != s.getAsBoolean()) {
                c.setSelected(s.getAsBoolean());
            }
        }
    }

    private void pageDraw() {
        final JPanel p = ribbon.tab("Draw", "draw");
        p.add(CreoRibbon.group("Select", ribbon.toggle(big("Select", "select",
            "Pick, move (on the grid), frame; the square of a picked line bends it (Esc, S)", () -> setTool(FeynCanvas.Tool.SELECT)),
            () -> canvas.tool == FeynCanvas.Tool.SELECT)));
        final List<JComponent> marks = new ArrayList<>();
        for (int i = 1; i < MARKS.length; i++) {
            final String m = MARKS[i];
            marks.add(ribbon.toggle(CreoRibbon.small(MARK_TITLES[i].replaceAll(" \\(.*", ""), FeynIcons.marker(m, 18),
                "Mark a vertex: " + MARK_TITLES[i] + " (click a vertex; again to take it away)", () -> {
                    canvas.mark = m;
                    setTool(FeynCanvas.Tool.MARK);
                }), () -> canvas.tool == FeynCanvas.Tool.MARK && canvas.mark.equals(m)));
        }
        p.add(CreoRibbon.group("Vertices", ribbon.toggle(big("Vertex", "vertex",
            "A vertex: a click in the empty, or on a line to split it there (V)", () -> setTool(FeynCanvas.Tool.VERTEX)),
            () -> canvas.tool == FeynCanvas.Tool.VERTEX), CreoRibbon.stack(marks)));
        final List<JComponent> styles = new ArrayList<>();
        for (Style s : Style.values()) {
            styles.add(ribbon.toggle(CreoRibbon.small(s.title, FeynIcons.style(s, 18),
                "Draw " + s.title.toLowerCase(Locale.ROOT) + " lines: drag from a point to another (L)", () -> {
                    canvas.lineStyle = s;
                    canvas.particle = "";
                    setTool(FeynCanvas.Tool.LINE);
                }), () -> canvas.tool == FeynCanvas.Tool.LINE && canvas.particle.isBlank() && canvas.lineStyle == s));
        }
        p.add(CreoRibbon.group("Lines", CreoRibbon.stack(styles)));
        particleNow.setFont(CreoLook.ui(11f, false));
        particleNow.putClientProperty("tone", "dim");
        particleNow.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 4));
        particleNow.setPreferredSize(particleNowSize());     // its column as wide as the longest name: never "gluo…"
        final GraphWindow.Flat part = menuButton("Particle", "particles",
            "Draw a particle of the Standard Model: its line, its arrow and its label taken from it", this::particlesMenu);
        ribbon.toggle(part, () -> canvas.tool == FeynCanvas.Tool.LINE && !canvas.particle.isBlank());
        p.add(CreoRibbon.group("Particles", part, CreoRibbon.stack(List.of(particleNow,
            small("Table", "particles", "The particles of the Standard Model: a double click draws one", this::particleTable)))));
        p.add(CreoRibbon.group("Edit", CreoRibbon.stack(List.of(
            small("Delete", "delete", "What is picked (Delete)", canvas::deleteSelected),
            small("Flip", "flip", "The line the other way: its arrow turned, its particle the antiparticle", this::flip),
            small("Bend", "bend", "The lines picked bowed: a quarter, a half circle, the other side, straight again", this::bend),
            small("Straighten", "straighten", "The lines picked straight again", this::straighten),
            small("Label side", "labels", "The label of the lines picked: on its own side, at the left, at the right", this::labelSide),
            small("Momentum", "momentum", "A momentum written along the lines picked (p1, p2, ...), or taken away", this::momentum)))));
    }

    private void pageArrange() {
        final JPanel p = ribbon.tab("Arrange", "arrange");
        p.add(CreoRibbon.group("Layout",
            big("Auto layout", "arrange", "The diagram laid out again: incoming at the left, outgoing at the right, its"
                + " propagators straight between (Ctrl+L)", this::autoLayout),
            big("Spread", "spread", "Lines joining the same two vertices bowed apart (a loop, a self-energy)", this::spread)));
        p.add(CreoRibbon.group("Transform", CreoRibbon.stack(List.of(
            small("Mirror left-right", "mirrorx", "The diagram turned over, left to right (time reversed)", () -> transform(-1, 1, false)),
            small("Mirror up-down", "mirrory", "The diagram turned over, top to bottom", () -> transform(1, -1, false)),
            small("Rotate 90°", "rotate", "The diagram turned a quarter turn (an s-channel becomes a t-channel)", () -> transform(1, 1, true)),
            small("On the grid", "snap", "Every vertex put on the grid of a quarter unit", this::snapAll),
            small("Larger", "zoomin", "The diagram spread out by a quarter", () -> scaleDiagram(1.25)),
            small("Smaller", "zoomout", "The diagram drawn together by a fifth", () -> scaleDiagram(0.8))))));
    }

    private void pagePhysics() {
        final JPanel p = ribbon.tab("Physics", "physics");
        p.add(CreoRibbon.group("Check",
            big("Check", "check", "The diagram read as a physicist reads it: its process, its order, what does not hold", () -> {
                refreshCheck();
                say(report == null ? "Nothing to check" : "Check: " + report.summary() + (report.process() == null ? ""
                    : " · " + report.process()), report != null && report.errors() > 0);
                for (int i = 0; i < checkModel.size(); i++) {
                    final FeynCheck.Item it = checkModel.get(i);
                    say("  " + it.level() + ": " + it.text(), "error".equals(it.level()));
                }
            }),
            big("Complete", "complete", "The particles that complete the vertex picked, as the Standard Model has its vertices",
                () -> completeMenu(null))));
        p.add(CreoRibbon.group("Particles", big("Table", "particles", "The particles of the Standard Model: a double click draws one",
            this::particleTable), CreoRibbon.stack(List.of(
            small("Labels", "labels", "Every line labelled by its particle again", this::relabel),
            small("Arrows", "flip", "Every arrow set by its particle again (the flow of fermion number)", this::rearrow),
            small("Styles", "particles", "Every line drawn in its particle's style again", this::restyleLines)))));
        final List<JComponent> boxes = new ArrayList<>();
        boxes.add(modelBox("CKM mixing", "W vertices between the generations: the CKM matrix", () -> ckm, v -> ckm = v));
        boxes.add(modelBox("Light Yukawas", "The Higgs couples to the light fermions too", () -> lightYukawa, v -> lightYukawa = v));
        boxes.add(modelBox("HEFT (g g h)", "The effective gluon-gluon-Higgs vertex", () -> heft, v -> heft = v));
        p.add(CreoRibbon.group("Model", CreoRibbon.stack(boxes)));
    }

    private void pageExport() {
        final JPanel p = ribbon.tab("Export", "export");
        p.add(CreoRibbon.group("PDF",
            big("PDF", "pdf", "This diagram as a PDF, its fonts vectors (Ctrl+E)", this::exportPdf),
            big("All diagrams", "pdf", "Every diagram, a page each, in one PDF (its outline names them)",
                () -> exportPdf(diagrams, false, baseName() + "_all")),
            big("Contact sheet", "sheet", "Every diagram on A4 pages, several to a page, each with its words",
                () -> exportPdf(diagrams, true, baseName() + "_sheet"))));
        p.add(CreoRibbon.group("Pictures", CreoRibbon.stack(List.of(
            small("SVG", "svg", "This diagram as SVG (for a web page, Inkscape)", () -> exportOne("svg", "SVG pictures")),
            small("PNG", "png", "This diagram as PNG, at 220 pixels a unit", () -> exportOne("png", "PNG pictures")),
            small("Copy picture", "copy", "This diagram as a picture in the clipboard", this::copyPicture)))));
        p.add(CreoRibbon.group("LaTeX", CreoRibbon.stack(List.of(
            small("TikZ file", "tikz", "Every diagram as TikZ (a standalone document, a picture a page)", () -> exportTikz()),
            small("Copy TikZ", "copy", "This diagram's tikzpicture in the clipboard, to paste in a paper", this::copyTikz),
            small(".feyn", "feyn", "Every diagram as .feyn text (Sphere reads it back)", this::saveAs)))));
        p.add(CreoRibbon.group("Sphere",
            big("To Plots", "plots", "This diagram shown in Sphere's Plots tab (kept with the other pictures)", this::toPlots),
            big("Folder", "folder", "The folder of the last file written", this::showFolder)));
    }

    private void pageInsert() {
        final JPanel p = ribbon.tab("Insert", "insert");
        p.add(CreoRibbon.group("Choose", big("Send to...", "sendto",
            "Where the diagrams go: a PDF, a C++, ROOT, Python or Julia program, the :snn graph (Ctrl+I)", () -> sendTo(null))));
        p.add(CreoRibbon.group("Program",
            CreoRibbon.big("C++", CreoLook.icon("cpp", 30), FeynCode.Language.CPP.note, () -> sendTo(FeynCode.Language.CPP.name())),
            CreoRibbon.big("ROOT", FeynIcons.of("root", 30), FeynCode.Language.ROOT.note, () -> sendTo(FeynCode.Language.ROOT.name())),
            CreoRibbon.big("Python", CreoLook.icon("python", 30), FeynCode.Language.PYTHON.note,
                () -> sendTo(FeynCode.Language.PYTHON.name())),
            CreoRibbon.big("Julia", CreoLook.icon("julia", 30), FeynCode.Language.JULIA.note, () -> sendTo(FeynCode.Language.JULIA.name()))));
        final GraphWindow.Flat update = big("Update the cell", "graph", "Give the diagrams back to the cell they came from",
            this::updateBack);
        ribbon.toggle(update, () -> {
            update.setVisible(back != null);
            return false;
        });
        final GraphWindow.Flat[] live = new GraphWindow.Flat[1];
        live[0] = CreoRibbon.big("Live program", CreoLook.icon("scode", 30), "<html><b>A program one with the studio, in SphereCoder</b>"
            + " (:scode): C++, Python, Julia (or a ROOT macro, one way), or a program of your own.<br>Change a diagram here: the"
            + " program follows. Change the block there (a vertex, a label, a line, a diagram more): the studio follows.</html>",
            () -> liveMenu().show(live[0], 0, live[0].getHeight()));
        final GraphWindow.Flat showIt = small("Show", "folder", "SphereCoder on the program, the caret on its block", code::showProgram);
        final GraphWindow.Flat again = small("Write again", "redo", "The block written again from the studio (over what the hand"
            + " changed there and the studio could not read)", () -> code.toCode(true));
        final GraphWindow.Flat unlink = small("Unlink", "close", "The program and the studio go their own ways (the program stays)",
            code::unlink);
        for (GraphWindow.Flat f : new GraphWindow.Flat[]{showIt, again, unlink}) {
            ribbon.toggle(f, () -> {
                f.setEnabled(code.linked());
                return false;
            });
        }
        p.add(CreoRibbon.group("SphereCoder", live[0], CreoRibbon.stack(List.of(showIt, again, unlink))));
        p.add(CreoRibbon.group("Network",
            big(":snn graph", "graph", "A cell of the :snn graph drawing the diagrams at the end of a run, in C++, Python and Julia",
                this::insertIntoGraph), update));
        p.add(CreoRibbon.group("Options", CreoRibbon.stack(List.of(
            ribbonCheck("Every diagram", "The programs draw every diagram (else this one alone)", allScope, v -> {
                allScope = v;
                schedulePreview();
            }),
            ribbonCheck("Library inside", "The program carries its small library (else it takes it from Sphere's bridge)", embed, v -> {
                embed = v;
                schedulePreview();
            }),
            ribbonCheck("ROOT in the cell", "The C++ of a graph cell draws with ROOT (else with sphere_feynman.hpp)", rootCell,
                v -> rootCell = v)))));
    }

    private void pageView() {
        final JPanel p = ribbon.tab("View", "view");
        p.add(CreoRibbon.group("Orientation",
            big("Fit", "fit", "The whole diagram in view (F)", canvas::fit),
            big("Zoom in", "zoomin", "Closer (the wheel)", () -> canvas.zoom(1.25)),
            big("Zoom out", "zoomout", "Further (the wheel)", () -> canvas.zoom(0.8))));
        p.add(CreoRibbon.group("Display", CreoRibbon.stack(List.of(
            ribbon.toggle(small("Grid", "grid", "The grid of dots, every quarter unit", () -> {
                canvas.grid = !canvas.grid;
                canvas.repaint();
                ribbon.refresh();
            }), () -> canvas.grid),
            ribbon.toggle(small("Snap", "snap", "Vertices land on the grid", () -> {
                canvas.snap = !canvas.snap;
                ribbon.refresh();
            }), () -> canvas.snap),
            ribbon.toggle(small("Paper", "paper", "The diagram on its sheet, as it will be printed", () -> {
                canvas.paper = !canvas.paper;
                canvas.repaint();
                ribbon.refresh();
            }), () -> canvas.paper),
            ribbon.toggle(small("Labels", "labels", "The labels of the lines", () -> setOptions(!canvas.options.labels(),
                canvas.options.momenta(), canvas.options.vertexDots())), () -> canvas.options.labels()),
            ribbon.toggle(small("Momenta", "momentum", "The momenta written along the lines", () -> setOptions(canvas.options.labels(),
                !canvas.options.momenta(), canvas.options.vertexDots())), () -> canvas.options.momenta()),
            ribbon.toggle(small("Vertex dots", "vertex", "A dot on every vertex", () -> setOptions(canvas.options.labels(),
                canvas.options.momenta(), !canvas.options.vertexDots())), () -> canvas.options.vertexDots()),
            ribbon.toggle(small("Checks", "check", "What the physics check found, shown on the diagram", () -> {
                canvas.badges = !canvas.badges;
                canvas.repaint();
                ribbon.refresh();
            }), () -> canvas.badges)))));
        p.add(CreoRibbon.group("Panels", CreoRibbon.stack(List.of(
            ribbon.toggle(small("Model Tree", "tree", "The Model Tree and the diagrams, at the left", () -> {
                leftSplit.setVisible(!leftSplit.isVisible());
                body.resetToPreferredSizes();
                ribbon.refresh();
            }), () -> leftSplit == null || leftSplit.isVisible()),
            ribbon.toggle(small("Code", "code", "The messages, the .feyn text and the programs, below", () -> {
                bottom.setVisible(!bottom.isVisible());
                vertical.resetToPreferredSizes();
                ribbon.refresh();
            }), () -> bottom.isVisible())))));
    }

    private void setOptions(boolean labels, boolean momenta, boolean dots) {
        canvas.options = new FeynGeometry.Options(labels, momenta, dots, canvas.options.textScale(), null);
        thumbs.clear();
        canvas.rebuild();
        gallery.repaint();
        ribbon.refresh();
        schedulePreview();
    }

    private void setTool(FeynCanvas.Tool t) {
        canvas.tool = t;
        canvas.requestFocusInWindow();
        toolChanged();
        canvas.repaint();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Menus
    // ------------------------------------------------------------------------------------------------------------------

    private JPopupMenu templatesMenu() {
        final JPopupMenu m = new JPopupMenu();
        for (Map.Entry<String, List<FeynTemplates.Template>> f : FeynTemplates.byFamily().entrySet()) {
            final JMenu fam = new JMenu(f.getKey());
            for (FeynTemplates.Template t : f.getValue()) {
                final JMenuItem it = new JMenuItem(t.name(), thumbIcon(t.diagram(), 64, 38));
                it.setToolTipText(t.note());
                it.addActionListener(e -> addTemplate(t));
                fam.add(it);
            }
            m.add(fam);
        }
        return m;
    }

    private JPopupMenu examplesMenu() {
        final JPopupMenu m = new JPopupMenu();
        for (String[] ex : EXAMPLES) {
            final JMenuItem it = new JMenuItem(ex[0] + "     " + ex[1]);
            it.addActionListener(e -> {
                processField.setText(ex[0]);
                if (ex[0].equals("g g > h") && !heft) {
                    heft = true;
                    syncModelBoxes();
                    say("HEFT ticked: g g > h has no tree-level diagram in the Standard Model, only through a top loop", false);
                }
                generate();
            });
            m.add(it);
        }
        return m;
    }

    private JPopupMenu particlesMenu() {
        final JPopupMenu m = new JPopupMenu();
        final Map<String, String> kinds = new LinkedHashMap<>();
        kinds.put("lepton", "Leptons");
        kinds.put("neutrino", "Neutrinos");
        kinds.put("quark", "Quarks");
        kinds.put("gauge", "Gauge bosons");
        kinds.put("higgs", "Higgs");
        for (Map.Entry<String, String> k : kinds.entrySet()) {
            final JMenu sub = new JMenu(k.getValue());
            for (FeynSM.Particle p : FeynSM.particles()) {
                if (!k.getKey().equals(p.kind())) {
                    continue;
                }
                final JMenuItem it = new JMenuItem(FeynMarkup.toPlain(p.tex()) + "     " + p.name() + " · " + p.title(),
                    FeynIcons.flat(p.style(), p.isAnti(), 18));
                it.addActionListener(e -> particleTool(p.name()));
                sub.add(it);
            }
            m.add(sub);
        }
        return m;
    }

    /** The particles of the Standard Model in a table; a double click draws one. */
    private void particleTable() {
        final List<FeynSM.Particle> ps = FeynSM.particles();
        final String[] cols = {"", "Symbol", "Particle", "Name", "Charge", "Spin", "Colour", "Mass", "PDG"};
        final Object[][] rows = new Object[ps.size()][];
        for (int i = 0; i < ps.size(); i++) {
            final FeynSM.Particle p = ps.get(i);
            rows[i] = new Object[]{FeynIcons.flat(p.style(), p.isAnti(), 18), FeynMarkup.toPlain(p.tex()), p.title(), p.name(),
                p.chargeText(), p.spin2() % 2 == 1 ? p.spin2() + "/2" : String.valueOf(p.spin2() / 2),
                Math.abs(p.color()) == 3 ? "triplet" : p.color() == 8 ? "octet" : "", p.mass() > 0 ? mass(p.mass()) : "0", p.pdg()};
        }
        final javax.swing.table.DefaultTableModel m = new javax.swing.table.DefaultTableModel(rows, cols) {
            private static final long serialVersionUID = 1L;

            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }

            @Override
            public Class<?> getColumnClass(int c) {
                return c == 0 ? Icon.class : c == 8 ? Integer.class : String.class;
            }
        };
        final javax.swing.JTable t = new javax.swing.JTable(m);
        t.setRowHeight(24);
        t.setAutoCreateRowSorter(true);
        t.setFont(CreoLook.ui(12f, false));
        t.getColumnModel().getColumn(0).setMaxWidth(34);
        final javax.swing.JDialog d = new javax.swing.JDialog(this, "The particles of the Standard Model", false);
        t.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                final int row = t.rowAtPoint(e.getPoint());
                if (e.getClickCount() == 2 && row >= 0) {
                    particleTool(ps.get(t.convertRowIndexToModel(row)).name());
                    d.dispose();
                }
            }
        });
        final JLabel how = new JLabel("  A double click draws the particle: drag from a point to another in the diagram.");
        how.setFont(CreoLook.ui(11.5f, false));
        how.setBorder(BorderFactory.createEmptyBorder(6, 4, 6, 4));
        final JPanel p = new JPanel(new BorderLayout());
        p.add(new JScrollPane(t), BorderLayout.CENTER);
        p.add(how, BorderLayout.SOUTH);
        d.setContentPane(p);
        d.setSize(760, 600);
        d.setLocationRelativeTo(this);
        d.setVisible(true);
    }

    private void particleTool(String name) {
        canvas.particle = name;
        setTool(FeynCanvas.Tool.LINE);
        final FeynSM.Particle p = FeynSM.particle(name);
        hint(p == null ? name : "Drawing " + p.title() + "s (" + p.name() + "): drag from a point to another");
    }

    /** The menu of what is under the mouse in the graphics area. */
    @Override
    public void popup(String id, int x, int y) {
        final FeynDiagram d = current();
        final JPopupMenu m = new JPopupMenu();
        final Vertex v = id == null ? null : d.vertex(id);
        final Line l = id == null ? null : d.line(id);
        final double wx = canvas.wx(x);
        final double wy = canvas.wy(y);
        if (v != null) {
            final JMenu marks = new JMenu("Mark");
            for (int i = 0; i < MARKS.length; i++) {
                final String mk = MARKS[i];
                final JMenuItem it = new JMenuItem(MARK_TITLES[i], FeynIcons.marker(mk, 16));
                it.addActionListener(e -> change(() -> v.marker = mk));
                marks.add(it);
            }
            m.add(marks);
            final JMenu comp = new JMenu("Complete with");
            comp.setIcon(FeynIcons.of("complete", 16));
            fillCompletions(comp, v);
            m.add(comp);
            m.add(item("Label...", "labels", () -> focusLabel(v.id)));
            m.addSeparator();
            m.add(item("Delete", "delete", canvas::deleteSelected));
        } else if (l != null) {
            final JMenu parts = new JMenu("Particle");
            parts.setIcon(FeynIcons.of("particles", 16));
            for (FeynSM.Particle p : FeynSM.particles()) {
                final JMenuItem it = new JMenuItem(FeynMarkup.toPlain(p.tex()) + "   " + p.title(), FeynIcons.flat(p.style(), p.isAnti(), 16));
                it.addActionListener(e -> change(() -> setParticle(l, p.name())));
                parts.add(it);
            }
            m.add(parts);
            final JMenu styles = new JMenu("Style");
            for (Style s : Style.values()) {
                final JMenuItem it = new JMenuItem(s.title, FeynIcons.flat(s, false, 16));
                it.addActionListener(e -> change(() -> {
                    l.style = s;
                    if (s.defaultArrow() == 0) {
                        l.arrow = 0;
                    } else if (l.arrow == 0) {
                        l.arrow = 1;
                    }
                }));
                styles.add(it);
            }
            m.add(styles);
            m.add(item("Flip", "flip", this::flip));
            final JMenu bends = new JMenu("Bend");
            bends.setIcon(FeynIcons.of("bend", 16));
            for (double b : new double[]{0.25, 0.5, 0, -0.25, -0.5}) {
                final JMenuItem it = new JMenuItem(b == 0 ? "Straight" : (b > 0 ? "Left " : "Right ") + (Math.abs(b) == 0.5 ? "half circle"
                    : "quarter"));
                it.addActionListener(e -> change(() -> l.bend = b));
                bends.add(it);
            }
            m.add(bends);
            m.add(item("Split here", "vertex", () -> change(() -> canvas.split(l, wx, wy))));
            m.add(item("Label...", "labels", () -> focusLabel(l.id)));
            m.addSeparator();
            m.add(item("Delete", "delete", canvas::deleteSelected));
        } else {
            m.add(item("Vertex here", "vertex", () -> change(() -> {
                final Vertex nv = d.addVertex(Math.round(wx * 4) / 4.0, Math.round(wy * 4) / 4.0, "none");
                canvas.selected.clear();
                canvas.selected.add(nv.id);
            })));
            m.add(item("Select all", "select", canvas::selectAll));
            m.add(item("Auto layout", "arrange", this::autoLayout));
            m.add(item("Fit", "fit", canvas::fit));
            m.addSeparator();
            m.add(item("Send to...", "sendto", () -> sendTo(null)));
        }
        m.show(canvas, x, y);
    }

    private static JMenuItem item(String text, String icon, Runnable r) {
        final JMenuItem it = new JMenuItem(text, FeynIcons.of(icon, 16));
        it.addActionListener(e -> r.run());
        return it;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The diagrams
    // ------------------------------------------------------------------------------------------------------------------

    FeynDiagram current() {
        if (diagrams.isEmpty()) {
            diagrams.add(new FeynDiagram());
            index = 0;
        }
        index = Math.max(0, Math.min(index, diagrams.size() - 1));
        return diagrams.get(index);
    }

    /** The diagrams a program draws: every one, or this one alone. */
    List<FeynDiagram> scope() {
        return allScope ? copies(diagrams) : List.of(current().copy());
    }

    static List<FeynDiagram> copies(List<FeynDiagram> ds) {
        final List<FeynDiagram> out = new ArrayList<>();
        for (FeynDiagram d : ds) {
            out.add(d.copy());
        }
        return out;
    }

    FeynGeometry.Options drawing() {
        return canvas.options;
    }

    FeynCode.Options codeOptions() {
        return new FeynCode.Options(baseName(), embed, canvas.options.momenta());
    }

    /**
     * The name the files written are given: the .feyn file's, the event's, else the process's (a program the studio is
     * one with does not give it: the block written in a program is named after what it draws).
     */
    String baseName() {
        if (file != null) {
            final String n = file.getFileName().toString();
            return n.endsWith(".feyn") ? n.substring(0, n.length() - 5) : n;
        }
        if (event != null && events != null) {
            final String n = events.name().replaceFirst("^:hepmc( · )?", "");
            final int dot = n.indexOf('.');
            final String stem = dot > 0 ? n.substring(0, dot) : n.isEmpty() ? "hepmc" : n;
            return FeynCode.identifier(stem + "_event" + event.number());
        }
        return current().slug();
    }

    private void replace(List<FeynDiagram> ds, String what, boolean undoable) {
        if (undoable) {
            editing();
        }
        diagrams.clear();
        diagrams.addAll(ds);
        if (diagrams.isEmpty()) {
            diagrams.add(new FeynDiagram());
        }
        index = 0;
        thumbs.clear();
        canvas.selected.clear();
        canvas.setDiagram(current(), true);
        refreshAll(true);
        if (what != null) {
            say("Now: " + what, false);
        }
    }

    private void showDiagram(int i) {
        if (i < 0 || i >= diagrams.size()) {
            return;
        }
        index = i;
        canvas.selected.clear();
        canvas.setDiagram(current(), true);
        refreshAll(true);
    }

    private void step(int k) {
        if (!diagrams.isEmpty()) {
            showDiagram(Math.floorMod(index + k, diagrams.size()));
        }
    }

    private void newDiagram() {
        editing();
        final FeynDiagram d = new FeynDiagram("Diagram " + (diagrams.size() + 1));
        diagrams.add(index + 1, d);
        showDiagram(index + 1);
        edited();
        setTool(FeynCanvas.Tool.LINE);
        hint("A new diagram: choose a line or a particle (Draw), then drag from a point to another");
    }

    private void duplicate() {
        editing();
        final FeynDiagram d = current().copy();
        d.title = d.title.isBlank() ? "Copy" : d.title + " (copy)";
        diagrams.add(index + 1, d);
        showDiagram(index + 1);
        edited();
    }

    private void removeDiagram() {
        if (diagrams.size() <= 1) {
            editing();
            diagrams.set(0, new FeynDiagram());
            showDiagram(0);
            edited();
            return;
        }
        editing();
        diagrams.remove(index);
        showDiagram(Math.min(index, diagrams.size() - 1));
        edited();
    }

    private void keepOnly() {
        editing();
        final FeynDiagram d = current();
        diagrams.clear();
        diagrams.add(d);
        showDiagram(0);
        edited();
    }

    private void addTemplate(FeynTemplates.Template t) {
        editing();
        final FeynDiagram d = t.diagram();
        if (current().vertices.isEmpty()) {
            diagrams.set(index, d);
            showDiagram(index);
        } else {
            diagrams.add(index + 1, d);
            showDiagram(index + 1);
        }
        say("Template: " + t.family() + " · " + t.name() + " — " + t.note(), false);
        edited();
    }

    private void allTemplates() {
        final List<FeynDiagram> ds = new ArrayList<>();
        for (FeynTemplates.Template t : FeynTemplates.all()) {
            ds.add(t.diagram());
        }
        replace(ds, "every template (" + ds.size() + ")", true);
        file = null;
        event = null;
        updateTitle();
    }

    /** A new set: one empty diagram, the studio's file, program and events left (Ctrl+Z gives the set shown back). */
    private void newSet() {
        if (!saveFirst()) {
            return;
        }
        leaveProgram();
        dropEvents();
        replace(List.of(new FeynDiagram("Diagram 1")), "a new set of diagrams (Ctrl+Z gives the last one back)", true);
        file = null;
        back = null;
        dirty = false;
        updateTitle();
        setTool(FeynCanvas.Tool.LINE);
        hint("A new set: choose a line or a particle (Draw), then drag from a point to another");
    }

    /** The process field ready to be typed in: Enter finds every diagram. */
    private void focusProcess() {
        processField.requestFocusInWindow();
        processField.selectAll();
        hint("Type a process as MadGraph writes it (e+ e- > mu+ mu-, g g > t t~, u u~ > z > e+ e-), then Enter");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Generating
    // ------------------------------------------------------------------------------------------------------------------

    private void generate() {
        final String typed = processField.getText().trim();
        if (typed.isEmpty()) {
            say("Type a process first: e+ e- > mu+ mu-, g g > t t~, u u~ > z > e+ e- ...", true);
            processField.requestFocusInWindow();
            return;
        }
        final String process = allOrders && !typed.toUpperCase(Locale.ROOT).matches(".*\\b(QED|QCD|HIG|WEIGHTED)\\s*(<=|==|=|<).*")
            ? typed + " WEIGHTED<=99" : typed;
        final FeynSM.Options o = new FeynSM.Options(ckm, lightYukawa, heft);
        hint("Finding the diagrams of " + process + "...");
        setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.WAIT_CURSOR));
        worker.submit(() -> {
            try {
                final long t0 = System.nanoTime();
                final FeynGenerator.Result r = FeynGenerator.generate(process, o);
                final long ms = (System.nanoTime() - t0) / 1_000_000;
                SwingUtilities.invokeLater(() -> generated(r, ms));
            } catch (FeynGenerator.ProcessException e) {
                SwingUtilities.invokeLater(() -> {
                    afterGenerate = null;
                    setCursor(null);
                    say(process + ": " + e.getMessage(), true);
                    hint("The process could not be read");
                });
            } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
                SwingUtilities.invokeLater(() -> {
                    afterGenerate = null;
                    setCursor(null);
                    say(process + ": the diagrams could not be found (" + e + ")", true);
                });
            }
        });
    }

    private void generated(FeynGenerator.Result r, long ms) {
        setCursor(null);
        for (String m : r.messages()) {
            say(m, false);
        }
        for (FeynGenerator.Subprocess s : r.subprocesses()) {
            for (FeynSM.Finding f : s.findings()) {
                say(s.name() + ": " + f.text(), f.error());
            }
        }
        if (r.count() == 0) {
            afterGenerate = null;
            say(r.process() + ": no diagram. The diagrams shown are kept.", true);
            hint("No diagram for " + r.process());
            return;
        }
        replace(r.diagrams(), r.process() + " — " + r.summary() + " (" + ms + " ms)", true);
        file = null;
        back = null;
        event = null;                  // the events stay: Alt+→ goes on to the next
        updateTitle();
        hint(r.summary() + ": the diagrams are at the left; Page Down goes through them");
        if (afterGenerate != null) {
            final Runnable next = afterGenerate;
            afterGenerate = null;
            SwingUtilities.invokeLater(next);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Editing
    // ------------------------------------------------------------------------------------------------------------------

    @Override
    public void editing() {
        undo.push(new Snapshot(copies(diagrams), index));
        while (undo.size() > 200) {
            undo.removeLast();
        }
        redo.clear();
        dirty = true;
    }

    @Override
    public void edited() {
        thumbs.remove(current());
        canvas.rebuild();
        refreshAll(true);
    }

    /** A change made by a field of the properties: everything follows but the properties themselves (typed in). */
    private void propertyEdited() {
        thumbs.remove(current());
        canvas.rebuild();
        refreshAll(false);
    }

    /** A change made at once: the state before it kept, the change made, everything following it. */
    private void change(Runnable r) {
        editing();
        r.run();
        edited();
    }

    private void undo() {
        if (undo.isEmpty()) {
            hint("Nothing to undo");
            return;
        }
        redo.push(new Snapshot(copies(diagrams), index));
        restore(undo.pop());
        hint("Undone");
    }

    private void redo() {
        if (redo.isEmpty()) {
            hint("Nothing to redo");
            return;
        }
        undo.push(new Snapshot(copies(diagrams), index));
        restore(redo.pop());
        hint("Redone");
    }

    private void restore(Snapshot s) {
        diagrams.clear();
        diagrams.addAll(copies(s.diagrams()));
        index = Math.max(0, Math.min(s.index(), diagrams.size() - 1));
        thumbs.clear();
        canvas.setDiagram(current(), false);
        dirty = true;
        refreshAll(true);
    }

    private void flip() {
        final List<Line> ls = canvas.selectedLines();
        if (ls.isEmpty()) {
            hint("Pick the lines to flip first");
            return;
        }
        change(() -> {
            for (Line l : ls) {
                final FeynSM.Particle p = FeynSM.particle(l.particle);
                if (p != null && !p.selfConjugate()) {
                    // the antiparticle going the same way: its arrow turned, its label its own
                    final boolean labelled = l.label.equals(p.tex());
                    l.particle = p.anti();
                    final FeynSM.Particle a = FeynSM.particle(p.anti());
                    l.arrow = l.style.defaultArrow() == 0 ? 0 : -l.arrow;
                    if (labelled && a != null) {
                        l.label = a.tex();
                    }
                } else {
                    l.arrow = l.arrow == 0 ? 1 : -l.arrow;
                }
            }
        });
    }

    private void bend() {
        final List<Line> ls = canvas.selectedLines();
        if (ls.isEmpty()) {
            hint("Pick the lines to bend first (or drag the square at the middle of a line)");
            return;
        }
        final double[] cycle = {0.25, 0.5, -0.25, -0.5, 0};
        change(() -> {
            for (Line l : ls) {
                if (l.loop()) {
                    l.bend = l.bend >= 0.8 ? 0.3 : Math.max(0.3, l.bend + 0.15);
                    continue;
                }
                int k = 0;
                for (int i = 0; i < cycle.length; i++) {
                    if (Math.abs(cycle[i] - l.bend) < 1e-6) {
                        k = (i + 1) % cycle.length;
                        break;
                    }
                }
                l.bend = cycle[k];
            }
        });
    }

    private void straighten() {
        final List<Line> ls = canvas.selectedLines();
        if (ls.isEmpty()) {
            hint("Pick the lines to straighten first");
            return;
        }
        change(() -> {
            for (Line l : ls) {
                if (!l.loop()) {
                    l.bend = 0;
                }
            }
        });
    }

    private void labelSide() {
        final List<Line> ls = canvas.selectedLines();
        if (ls.isEmpty()) {
            hint("Pick the lines whose labels move first");
            return;
        }
        change(() -> {
            for (Line l : ls) {
                l.labelSide = l.labelSide == 0 ? 1 : l.labelSide == 1 ? -1 : 0;
            }
        });
        hint("Label side: " + (ls.get(0).labelSide == 0 ? "its own (away from the diagram)" : ls.get(0).labelSide == 1 ? "left" : "right"));
    }

    private void momentum() {
        final List<Line> ls = canvas.selectedLines();
        if (ls.isEmpty()) {
            hint("Pick the lines to write a momentum along first");
            return;
        }
        final boolean clear = ls.stream().allMatch(l -> !l.momentum.isBlank());
        change(() -> {
            int k = 1;
            for (Line l : ls) {
                if (clear) {
                    l.momentum = "";
                    continue;
                }
                if (l.momentum.isBlank()) {
                    while (usedMomentum("p_" + k)) {
                        k++;
                    }
                    l.momentum = "p_" + k;
                }
            }
        });
        if (!clear && !canvas.options.momenta()) {
            setOptions(canvas.options.labels(), true, canvas.options.vertexDots());
        }
    }

    private boolean usedMomentum(String m) {
        for (Line l : current().lines) {
            if (m.equals(l.momentum)) {
                return true;
            }
        }
        return false;
    }

    private void autoLayout() {
        change(() -> {
            FeynLayout.arrange(current());
            FeynLayout.spreadParallel(current());
        });
        canvas.fit();
        hint("Laid out again: incoming at the left, outgoing at the right");
    }

    private void spread() {
        change(() -> FeynLayout.spreadParallel(current()));
    }

    /** The diagram turned over (sx, sy of -1 mirror it) or a quarter turn. */
    private void transform(double sx, double sy, boolean rotate) {
        change(() -> {
            final FeynDiagram d = current();
            final double[] b = d.vertexBounds();
            final double cx = (b[0] + b[2]) / 2;
            final double cy = (b[1] + b[3]) / 2;
            for (Vertex v : d.vertices) {
                final double x = v.x - cx;
                final double y = v.y - cy;
                if (rotate) {
                    v.x = cx - y;
                    v.y = cy + x;
                } else {
                    v.x = cx + sx * x;
                    v.y = cy + sy * y;
                }
            }
            for (Line l : d.lines) {
                if (rotate) {
                    l.loopAngle = (l.loopAngle + 90) % 360;
                } else {
                    // a mirror turns left into right
                    l.bend = -l.bend;
                    l.labelSide = -l.labelSide;
                    l.loopAngle = sx < 0 ? 180 - l.loopAngle : -l.loopAngle;
                }
            }
        });
        canvas.fit();
    }

    private void snapAll() {
        change(() -> {
            for (Vertex v : current().vertices) {
                v.x = Math.round(v.x * 4) / 4.0;
                v.y = Math.round(v.y * 4) / 4.0;
            }
        });
    }

    private void scaleDiagram(double f) {
        change(() -> {
            final double[] b = current().vertexBounds();
            final double cx = (b[0] + b[2]) / 2;
            final double cy = (b[1] + b[3]) / 2;
            for (Vertex v : current().vertices) {
                v.x = Math.round((cx + (v.x - cx) * f) * 100) / 100.0;
                v.y = Math.round((cy + (v.y - cy) * f) * 100) / 100.0;
            }
        });
        canvas.fit();
    }

    private void relabel() {
        change(() -> {
            for (Line l : current().lines) {
                final FeynSM.Particle p = FeynSM.particle(l.particle);
                if (p != null) {
                    l.label = p.tex();
                }
            }
        });
    }

    private void rearrow() {
        change(() -> {
            for (Line l : current().lines) {
                final FeynSM.Particle p = FeynSM.particle(l.particle);
                if (p != null) {
                    l.arrow = l.style.defaultArrow() * (p.isAnti() ? -1 : 1);
                }
            }
        });
    }

    private void restyleLines() {
        change(() -> {
            for (Line l : current().lines) {
                final FeynSM.Particle p = FeynSM.particle(l.particle);
                if (p != null) {
                    l.style = p.style();
                    l.arrow = l.style.defaultArrow() * (p.isAnti() ? -1 : 1);
                }
            }
        });
    }

    /** A line given a particle: its style, its arrow and its label taken from it. */
    private static void setParticle(Line l, String name) {
        final FeynSM.Particle p = FeynSM.particle(name);
        l.particle = p == null ? name.trim() : p.name();
        if (p != null) {
            l.style = p.style();
            l.arrow = l.style.defaultArrow() * (p.isAnti() ? -1 : 1);
            l.label = p.tex();
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The physics of a vertex
    // ------------------------------------------------------------------------------------------------------------------

    private FeynSM.Options model() {
        return new FeynSM.Options(ckm, lightYukawa, heft);
    }

    /** The particles coming in at a vertex (a line leaving it brings its antiparticle in), or null when one is unknown. */
    private static List<String> incoming(FeynDiagram d, String v) {
        final List<String> in = new ArrayList<>();
        for (Line l : d.lines) {
            if (!l.from.equals(v) && !l.to.equals(v)) {
                continue;
            }
            final FeynSM.Particle p = FeynSM.particle(l.particle);
            if (p == null) {
                return null;
            }
            if (l.loop()) {
                in.add(p.name());
                in.add(p.anti());
            } else if (l.to.equals(v)) {
                in.add(p.name());
            } else {
                in.add(p.anti());
            }
        }
        return in;
    }

    private List<FeynSM.Completion> completions(Vertex v) {
        final List<String> in = incoming(current(), v.id);
        if (in == null) {
            return List.of();
        }
        final FeynSM.Model m = FeynSM.model(model());
        return switch (in.size()) {
            case 1 -> {
                // one line so far: every vertex of the model holding it, one completion each (its first other leg)
                final List<FeynSM.Completion> out = new ArrayList<>();
                for (FeynSM.Rule r : m.rules) {
                    final List<String> legs = new ArrayList<>(r.legs());
                    if (legs.size() == 3 && legs.remove(in.get(0))) {
                        out.add(new FeynSM.Completion(legs.get(0) + " " + legs.get(1), r));
                    }
                }
                yield out;
            }
            case 2 -> m.third(in.get(0), in.get(1));
            case 3 -> m.fourth(in.get(0), in.get(1), in.get(2));
            default -> List.of();
        };
    }

    private void fillCompletions(JMenu menu, Vertex v) {
        final List<FeynSM.Completion> cs = completions(v);
        if (cs.isEmpty()) {
            final JMenuItem none = new JMenuItem(incoming(current(), v.id) == null ? "(a line of it carries no known particle)"
                : "(no vertex of the model completes it)");
            none.setEnabled(false);
            menu.add(none);
            return;
        }
        for (FeynSM.Completion c : cs) {
            menu.add(completionItem(v, c));
        }
    }

    /** A completion in words: the legs it adds, the vertex it makes. */
    private static String completionText(FeynSM.Completion c) {
        final String[] legs = c.leg().split(" ");
        final StringBuilder b = new StringBuilder();
        for (String leg : legs) {
            final FeynSM.Particle p = FeynSM.particle(leg);
            b.append(b.isEmpty() ? "" : " ").append(p == null ? leg : FeynMarkup.toPlain(p.tex()));
        }
        final FeynSM.Particle p = FeynSM.particle(legs[0]);
        if (legs.length == 1 && p != null) {
            b.append("  ").append(p.title());
        }
        return b + "     " + c.rule().text() + " · " + c.rule().kind();
    }

    private static Icon completionIcon(FeynSM.Completion c) {
        final FeynSM.Particle p = FeynSM.particle(c.leg().split(" ")[0]);
        return p == null ? null : FeynIcons.flat(p.style(), p.isAnti(), 16);
    }

    private JMenuItem completionItem(Vertex v, FeynSM.Completion c) {
        final JMenuItem it = new JMenuItem(completionText(c), completionIcon(c));
        it.addActionListener(e -> complete(v, c.leg().split(" ")));
        return it;
    }

    private void completeMenu(java.awt.Component at) {
        final List<Vertex> vs = canvas.selectedVertices();
        if (vs.size() != 1) {
            hint("Pick the vertex to complete first (one where one, two or three lines meet)");
            return;
        }
        final Vertex v = vs.get(0);
        final JPopupMenu m = new JPopupMenu();
        final JMenu dummy = new JMenu();
        fillCompletions(dummy, v);
        for (Component c : dummy.getMenuComponents()) {
            m.add(c);
        }
        m.show(canvas, (int) canvas.sx(v.x) + 12, (int) canvas.sy(v.y) + 12);
    }

    /** New lines at a vertex, bringing these particles in, laid out in its free directions. */
    private void complete(Vertex v, String[] legs) {
        change(() -> {
            final FeynDiagram d = current();
            final List<Double> taken = new ArrayList<>();
            for (Line l : d.lines) {
                if (l.loop()) {
                    continue;
                }
                final String other = l.from.equals(v.id) ? l.to : l.to.equals(v.id) ? l.from : null;
                if (other != null && d.vertex(other) != null) {
                    taken.add(Math.atan2(d.vertex(other).y - v.y, d.vertex(other).x - v.x));
                }
            }
            for (String leg : legs) {
                final double a = freeAngle(taken);
                taken.add(a);
                final Vertex nv = d.addVertex(Math.round((v.x + 1.25 * Math.cos(a)) * 4) / 4.0,
                    Math.round((v.y + 1.25 * Math.sin(a)) * 4) / 4.0, "none");
                // a leg coming from the right is drawn as what goes out: the antiparticle of what comes in
                final Line l = Math.cos(a) >= -1e-9 ? d.addParticle(v.id, nv.id, FeynSM.anti(leg)) : d.addParticle(nv.id, v.id, leg);
                canvas.selected.clear();
                canvas.selected.add(l.id);
            }
        });
        hint("Completed: " + String.join(" ", legs));
    }

    /** The direction farthest from those taken (to the right first, for a free vertex). */
    private static double freeAngle(List<Double> taken) {
        if (taken.isEmpty()) {
            return 0;
        }
        double best = 0;
        double bestGap = -1;
        for (int k = 0; k < 72; k++) {
            final double a = -Math.PI + 2 * Math.PI * k / 72;
            double gap = Double.MAX_VALUE;
            for (double t : taken) {
                double d = Math.abs(a - t) % (2 * Math.PI);
                d = Math.min(d, 2 * Math.PI - d);
                gap = Math.min(gap, d);
            }
            if (gap > bestGap + 1e-9) {
                bestGap = gap;
                best = a;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The canvas's listener
    // ------------------------------------------------------------------------------------------------------------------

    @Override
    public void selectionChanged() {
        buildProperties();
        selectInTree();
        ribbon.refresh();
        code.selectionChanged();
    }

    @Override
    public void hint(String text) {
        status.setText(text == null || text.isBlank() ? " " : CreoLook.label(text, status.getFont()));
    }

    @Override
    public void toolChanged() {
        final FeynSM.Particle p = FeynSM.particle(canvas.particle);
        final String said = canvas.particle.isBlank() ? "In hand: a style alone" : "In hand: " + (p == null
            ? canvas.particle : FeynMarkup.toPlain(p.tex()) + " · " + p.title());
        particleNow.setText(CreoLook.label(said, particleNow.getFont()));
        particleNow.setToolTipText(said);
        ribbon.refresh();
    }

    /** The size of the "In hand" label: the longest thing it can say, in its font (at most 260 pixels). */
    private Dimension particleNowSize() {
        final java.awt.FontMetrics fm = particleNow.getFontMetrics(particleNow.getFont());
        int w = fm.stringWidth("In hand: a style alone");
        for (FeynSM.Particle q : FeynSM.particles()) {
            w = Math.max(w, fm.stringWidth(unmarked("In hand: " + FeynMarkup.toPlain(q.tex()) + " · " + q.title())));
        }
        final java.awt.Insets in = particleNow.getInsets();
        return new Dimension(Math.min(w + in.left + in.right + 6, 260), Math.max(20, fm.getHeight() + in.top + in.bottom));
    }

    /**
     * The text without the marks set on its letters (the bar of ν̄, ū): just as wide, and measured as plain text. With them,
     * Java lays the text out as complex script, half a second the first time, which the studio's opening has no need of.
     */
    static String unmarked(String text) {
        final StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            final int type = Character.getType(text.charAt(i));
            if (type != Character.NON_SPACING_MARK && type != Character.ENCLOSING_MARK) {
                b.append(text.charAt(i));
            }
        }
        return b.toString();
    }

    @Override
    public void focusLabel(String id) {
        if (!canvas.selected.contains(id) || canvas.selected.size() != 1) {
            canvas.select(id, false);
        }
        if (labelField != null) {
            labelField.requestFocusInWindow();
            labelField.selectAll();
        }
    }

    @Override
    public String describe(String id) {
        final FeynDiagram d = current();
        final Vertex v = d.vertex(id);
        if (v != null) {
            return "<html><b>" + id + "</b> · " + d.degree(id) + " line" + (d.degree(id) == 1 ? "" : "s") + "<br>" + esc(vertexPhysics(v))
                + "</html>";
        }
        final Line l = d.line(id);
        if (l == null) {
            return null;
        }
        final FeynSM.Particle p = FeynSM.particle(l.particle);
        final StringBuilder b = new StringBuilder("<html><b>").append(id).append("</b> · ").append(l.from).append(" → ").append(l.to)
            .append(" · ").append(l.style.title.toLowerCase(Locale.ROOT));
        if (p != null) {
            b.append("<br>").append(esc(FeynMarkup.toPlain(p.tex()))).append(": ").append(esc(p.title())).append(" · charge ")
                .append(p.chargeText()).append(" · spin ").append(p.spin2() % 2 == 1 ? p.spin2() + "/2" : String.valueOf(p.spin2() / 2))
                .append(p.mass() > 0 ? " · " + mass(p.mass()) : "").append(" · PDG ").append(p.pdg());
        }
        final Vertex a = d.vertex(l.from);
        final Vertex b2 = d.vertex(l.to);
        if (a != null && b2 != null && (d.external(a) || d.external(b2))) {
            b.append("<br>an external line");
        } else {
            b.append("<br>a propagator");
        }
        return b.append("</html>").toString();
    }

    private static String mass(double m) {
        return m >= 1 ? String.format(Locale.ROOT, "%.2f GeV", m) : m >= 1e-3 ? String.format(Locale.ROOT, "%.1f MeV", m * 1000)
            : String.format(Locale.ROOT, "%.0f keV", m * 1e6);
    }

    /** What a vertex is, in the Standard Model's words. */
    private String vertexPhysics(Vertex v) {
        final FeynDiagram d = current();
        final int n = d.degree(v.id);
        if (n <= 1) {
            return n == 0 ? "a vertex holding no line" : "the free end of an external line";
        }
        final List<String> in = incoming(d, v.id);
        if (in == null) {
            return "a vertex whose lines carry no particle known to the model";
        }
        if (in.size() == 2) {
            return "two lines meeting: a mass insertion, or a vertex still to complete";
        }
        final FeynSM.Rule r = FeynSM.model(model()).vertex(in);
        if (r == null) {
            final StringBuilder b = new StringBuilder();
            for (String s : in) {
                b.append(FeynMarkup.toPlain(FeynSM.particle(s).tex())).append(' ');
            }
            return b.toString().trim() + ": no vertex of the Standard Model" + (heft || lightYukawa || ckm ? "" : " (as ticked)");
        }
        return r.text() + " · " + r.kind() + (r.coupling() == null || r.coupling().isBlank() ? "" : " · " + r.coupling())
            + " · QCD " + r.qcd() + " QED " + r.qed() + (r.hig() > 0 ? " HIG " + r.hig() : "");
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Refreshing what shows the diagrams
    // ------------------------------------------------------------------------------------------------------------------

    private void refreshAll(boolean props) {
        refreshing = true;
        try {
            refreshGallery();
            refreshTree();
            refreshCheck();
        } finally {
            refreshing = false;
        }
        if (props) {
            buildProperties();
        }
        refreshFeynText();
        schedulePreview();
        updateTitle();
        ribbon.refresh();
        toolChanged();
        code.studioChanged();          // the linked program follows (once for a burst of changes)
        code.selectionChanged();
    }

    private void refreshGallery() {
        boolean same = galleryModel.size() == diagrams.size();
        for (int i = 0; same && i < diagrams.size(); i++) {
            same = galleryModel.get(i) == diagrams.get(i);
        }
        if (!same) {
            galleryModel.clear();
            for (FeynDiagram d : diagrams) {
                galleryModel.addElement(d);
            }
        }
        gallery.setSelectedIndex(index);
        gallery.ensureIndexIsVisible(index);
        gallery.repaint();
    }

    private record Node(String kind, String id, String text) {
        @Override
        public String toString() {
            return text;
        }
    }

    private void refreshTree() {
        final FeynDiagram d = current();
        treeRoot.removeAllChildren();
        treeRoot.setUserObject(new Node("diagram", null, (index + 1) + " / " + diagrams.size() + " · "
            + (d.title.isBlank() ? d.process.isBlank() ? "Diagram" : d.process : FeynMarkup.toPlain(d.title))));
        if (!d.process.isBlank()) {
            treeRoot.add(new DefaultMutableTreeNode(new Node("process", null, "Process: " + d.process)));
        }
        final DefaultMutableTreeNode vs = new DefaultMutableTreeNode(new Node("vertices", null, "Vertices (" + d.vertices.size() + ")"));
        for (Vertex v : d.vertices) {
            vs.add(new DefaultMutableTreeNode(new Node("vertex", v.id, v.id + (v.label.isBlank() ? "" : "  " + FeynMarkup.toPlain(v.label))
                + (d.external(v) ? "  (end)" : ""))));
        }
        final DefaultMutableTreeNode ls = new DefaultMutableTreeNode(new Node("lines", null, "Lines (" + d.lines.size() + ")"));
        for (Line l : d.lines) {
            final FeynSM.Particle p = FeynSM.particle(l.particle);
            ls.add(new DefaultMutableTreeNode(new Node("line", l.id, l.id + "  " + (p != null ? FeynMarkup.toPlain(p.tex())
                : l.label.isBlank() ? l.style.title : FeynMarkup.toPlain(l.label)) + "   " + l.from + " → " + l.to)));
        }
        treeRoot.add(vs);
        treeRoot.add(ls);
        ((DefaultTreeModel) tree.getModel()).reload();
        for (int i = 0; i < tree.getRowCount(); i++) {
            tree.expandRow(i);
        }
        selectInTree();
    }

    private void selectInTree() {
        final boolean was = refreshing;
        refreshing = true;
        try {
            final List<TreePath> paths = new ArrayList<>();
            final java.util.Enumeration<?> e = treeRoot.depthFirstEnumeration();
            while (e.hasMoreElements()) {
                if (e.nextElement() instanceof DefaultMutableTreeNode n && n.getUserObject() instanceof Node k && k.id() != null
                    && canvas.selected.contains(k.id())) {
                    paths.add(new TreePath(n.getPath()));
                }
            }
            tree.setSelectionPaths(paths.toArray(new TreePath[0]));
            if (!paths.isEmpty()) {
                tree.scrollPathToVisible(paths.get(0));
            }
        } finally {
            refreshing = was;
        }
    }

    private void refreshCheck() {
        final FeynDiagram d = current();
        try {
            report = FeynCheck.analyze(d, model());
        } catch (RuntimeException e) {
            report = null;
        }
        checkModel.clear();
        if (report == null || d.vertices.isEmpty()) {
            checkSummary.setText(d.vertices.isEmpty() ? "An empty diagram" : "The diagram could not be read");
            canvas.setProblems(List.of());
            statusRight.setText("Diagram " + (index + 1) + " of " + diagrams.size());
            return;
        }
        for (FeynCheck.Item it : report.items()) {
            checkModel.addElement(it);
        }
        final long errors = report.errors();
        checkSummary.setText(CreoLook.symbols("<html><div style='width:290px'>" + esc(report.summary()) + (report.process() == null || report.process().isBlank() ? ""
            : "<br><b>" + esc(report.process()) + "</b>") + "<br>" + (errors == 0 ? "<font color='#2E9E44'>nothing wrong found</font>"
            : "<font color='#D93636'>" + errors + " error" + (errors == 1 ? "" : "s") + "</font>") + "</div></html>", checkSummary.getFont()));
        canvas.setProblems(report.items());
        statusRight.setText(CreoLook.label("Diagram " + (index + 1) + " of " + diagrams.size() + "  ·  " + report.summary(),
            statusRight.getFont()));
    }

    private void refreshFeynText() {
        if (feynTyped || feynText.hasFocus()) {
            return;
        }
        final String t = FeynDiagram.toText(diagrams);
        if (!t.equals(feynText.getText())) {
            feynSetting = true;
            try {
                final int caret = feynText.getCaretPosition();
                feynText.setText(t);
                feynText.setCaretPosition(Math.min(caret, t.length()));
            } finally {
                feynSetting = false;
            }
        }
    }

    private void schedulePreview() {
        previewTimer.restart();
    }

    private void refreshPreview() {
        final Component sel = bottom.getSelectedComponent();
        if (!(sel instanceof JComponent j) || j.getClientProperty("code") == null) {
            return;
        }
        final String key = (String) j.getClientProperty("code");
        if ("feyn".equals(key)) {
            refreshFeynText();
            return;
        }
        final CodeTextPane area = codeViews.get(key);
        String text;
        try {
            text = "tikz".equals(key) ? FeynExport.tikzDocument(scope(), drawing())
                : FeynCode.program(FeynCode.Language.valueOf(key), scope(), codeOptions());
        } catch (RuntimeException e) {
            text = "// the program could not be written: " + e;
        }
        if (!text.equals(area.getText())) {
            final int caret = area.getCaretPosition();
            area.setText(text);
            area.setCaretPosition(Math.min(caret, text.length()));
        }
    }

    private void updateTitle() {
        final String name;
        if (file != null) {
            name = file.getFileName().toString();
        } else if (event != null && events != null) {
            name = events.name() + " · " + eventPlace();
        } else if (code.linked()) {
            name = code.file().getFileName() + " (" + shortTitle(code.language()) + ")";
        } else {
            name = "untitled";
        }
        setTitle("Feynman Studio — " + name + (dirty ? " •" : "") + (back != null ? "  ·  editing " + backName : "") + "  ·  "
            + diagrams.size() + " diagram" + (diagrams.size() == 1 ? "" : "s"));
    }

    /** "event 5 of 10000", "event 5" while their number is not known, "event 3 (0–9)" for those of ':hepmc'. */
    private String eventPlace() {
        final int total = events.total();
        if (total < 0) {
            return "event " + eventAt;
        }
        if (events.first() == 1) {
            return "event " + eventAt + " of " + total;
        }
        return "event " + eventAt + " (" + events.first() + "–" + (events.first() + total - 1) + ")";
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The properties
    // ------------------------------------------------------------------------------------------------------------------

    /** A form of the properties: a title, then rows of a name and its field. */
    private static final class Form extends JPanel {
        private static final long serialVersionUID = 1L;
        private int row;

        Form(String title) {
            super(new GridBagLayout());
            setOpaque(false);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
            if (title != null) {
                final JLabel t = new JLabel(title);
                t.setFont(CreoLook.ui(12f, true));
                t.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
                wide(t);
            }
        }

        <T extends JComponent> T row(String name, T field) {
            final GridBagConstraints c = new GridBagConstraints();
            c.gridy = row++;
            c.gridx = 0;
            c.anchor = GridBagConstraints.WEST;
            c.insets = new Insets(2, 0, 2, 8);
            final JLabel l = new JLabel(name);
            l.setFont(CreoLook.ui(11.5f, false));
            l.putClientProperty("tone", "dim");
            l.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 4));   // room for the last glyph at 125 % or 150 %: "Momentum", not "Momentun"
            add(l, c);
            c.gridx = 1;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(2, 0, 2, 0);
            add(field, c);
            return field;
        }

        void wide(JComponent comp) {
            final GridBagConstraints c = new GridBagConstraints();
            c.gridy = row++;
            c.gridx = 0;
            c.gridwidth = 2;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.anchor = GridBagConstraints.WEST;
            c.insets = new Insets(2, 0, 2, 0);
            add(comp, c);
        }

        @Override
        public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    }

    private void buildProperties() {
        building = true;
        try {
            properties.removeAll();
            labelField = null;
            final FeynDiagram d = current();
            final List<Vertex> vs = canvas.selectedVertices();
            final List<Line> ls = canvas.selectedLines();
            if (vs.isEmpty() && ls.isEmpty()) {
                diagramProperties(d);
            } else if (vs.size() == 1 && ls.isEmpty()) {
                vertexProperties(vs.get(0));
            } else if (ls.size() == 1 && vs.isEmpty()) {
                lineProperties(ls.get(0));
            } else {
                manyProperties(vs, ls);
            }
            properties.add(Box.createVerticalGlue());
            CreoRibbon.restyle(properties, null);
            properties.setBackground(CreoLook.panel());
            properties.revalidate();
            properties.repaint();
        } finally {
            building = false;
        }
    }

    private void diagramProperties(FeynDiagram d) {
        final Form f = new Form("Diagram " + (index + 1) + " of " + diagrams.size());
        f.row("Title", text(d.title, s -> d.title = s));
        f.row("Process", text(d.process, s -> d.process = s));
        f.row("Note", text(d.note, s -> d.note = s));
        for (Map.Entry<String, String> e : d.info.entrySet()) {
            f.row(e.getKey(), dim(e.getValue()));
        }
        f.row("Holds", dim(d.vertices.size() + " vertices, " + d.lines.size() + " lines"));
        properties.add(f);
        final Form g = new Form("Drawing");
        g.row("Labels", check(canvas.options.labels(), v -> setOptions(v, canvas.options.momenta(), canvas.options.vertexDots())));
        g.row("Momenta", check(canvas.options.momenta(), v -> setOptions(canvas.options.labels(), v, canvas.options.vertexDots())));
        g.row("Vertex dots", check(canvas.options.vertexDots(), v -> setOptions(canvas.options.labels(), canvas.options.momenta(), v)));
        g.row("Text size", spinner(canvas.options.textScale(), 0.5, 2.5, 0.1, v -> {
            canvas.options = new FeynGeometry.Options(canvas.options.labels(), canvas.options.momenta(), canvas.options.vertexDots(), v,
                null);
            thumbs.clear();
            canvas.rebuild();
            gallery.repaint();
            schedulePreview();
        }, false));
        properties.add(g);
        final Form h = new Form("How to draw");
        h.wide(dim("<html><div style='width:250px'>Draw › a line or a particle, then drag from a point to another; from a line, it is split. Select › drag"
            + " the small square of a line to bend it. A right click gives the menu of what is under the mouse.</div></html>"));
        properties.add(h);
    }

    private void vertexProperties(Vertex v) {
        final FeynDiagram d = current();
        final Form f = new Form("Vertex " + v.id);
        f.row("x", spinner(v.x, -100, 100, 0.25, x -> v.x = x, true));
        f.row("y", spinner(v.y, -100, 100, 0.25, y -> v.y = y, true));
        int m = 0;
        for (int i = 0; i < MARKS.length; i++) {
            if (MARKS[i].equals(v.marker)) {
                m = i;
            }
        }
        f.row("Mark", combo(MARK_TITLES, m, i -> v.marker = MARKS[i], false));
        labelField = f.row("Label", text(v.label, s -> v.label = s));
        f.row("Lines", dim(d.degree(v.id) + (d.external(v) ? " (a free end)" : "")));
        properties.add(f);
        final Form ph = new Form("Physics");
        ph.wide(dim("<html><div style='width:250px'>" + esc(vertexPhysics(v)) + "</div></html>"));
        final List<FeynSM.Completion> cs = completions(v);
        if (!cs.isEmpty()) {
            final JLabel t = new JLabel("Complete with");
            t.setFont(CreoLook.ui(11.5f, true));
            ph.wide(t);
            int n = 0;
            for (FeynSM.Completion c : cs) {
                if (n++ >= 14) {
                    ph.wide(dim("... (Physics › Complete lists them all)"));
                    break;
                }
                ph.wide(CreoRibbon.small(completionText(c), completionIcon(c), "Add this leg to " + v.id,
                    () -> complete(v, c.leg().split(" "))));
            }
        }
        properties.add(ph);
    }

    private void lineProperties(Line l) {
        final Form f = new Form("Line " + l.id + "   " + l.from + " → " + l.to);
        final List<String> names = new ArrayList<>();
        names.add("");
        names.addAll(FeynSM.names());
        final JComboBox<String> part = new JComboBox<>(names.toArray(new String[0]));
        part.setEditable(true);
        part.setSelectedItem(l.particle);
        part.setRenderer(new ParticleRenderer());
        part.addActionListener(e -> {
            if (building) {
                return;
            }
            final String s = String.valueOf(part.getSelectedItem() == null ? "" : part.getSelectedItem()).trim();
            if (s.equals(l.particle)) {
                return;
            }
            editing();
            setParticle(l, s);
            SwingUtilities.invokeLater(this::edited);
        });
        f.row("Particle", part);
        final String[] styleTitles = new String[Style.values().length];
        for (int i = 0; i < styleTitles.length; i++) {
            styleTitles[i] = Style.values()[i].title;
        }
        f.row("Style", combo(styleTitles, l.style.ordinal(), i -> {
            l.style = Style.values()[i];
            if (l.style.defaultArrow() == 0) {
                l.arrow = 0;
            } else if (l.arrow == 0) {
                l.arrow = 1;
            }
        }, true));
        f.row("Arrow", combo(new String[]{"along it (" + l.from + " → " + l.to + ")", "none", "against it (" + l.to + " → " + l.from + ")"},
            l.arrow > 0 ? 0 : l.arrow == 0 ? 1 : 2, i -> l.arrow = i == 0 ? 1 : i == 1 ? 0 : -1, false));
        labelField = f.row("Label", text(l.label, s -> l.label = s));
        labelField.setToolTipText("<html>A little LaTeX: e^-, \\bar{u}, \\gamma, W^+, \\nu_e, Z/\\gamma^*, \\mathrm{h.c.}</html>");
        f.row("Label side", combo(new String[]{"its own (away from the diagram)", "left", "right"},
            l.labelSide == 0 ? 0 : l.labelSide > 0 ? 1 : 2, i -> l.labelSide = i == 0 ? 0 : i == 1 ? 1 : -1, false));
        if (l.loop()) {
            f.row("Radius", spinner(l.bend, 0.1, 5, 0.05, v -> l.bend = v, true));
            f.row("Direction °", spinner(l.loopAngle, -360, 360, 15, v -> l.loopAngle = v, true));
        } else {
            f.row("Bend", spinner(l.bend, -1.5, 1.5, 0.05, v -> l.bend = v, true));
        }
        f.row("Momentum", text(l.momentum, s -> l.momentum = s));
        f.row("Its arrow", combo(new String[]{"along the line", "against it"}, l.momentumDir >= 0 ? 0 : 1,
            i -> l.momentumDir = i == 0 ? 1 : -1, false));
        int ci = -1;
        for (int i = 0; i < COLORS.length; i++) {
            if (COLORS[i] == l.color) {
                ci = i;
            }
        }
        final String[] colorTitles = ci >= 0 ? COLOR_TITLES : java.util.stream.Stream.concat(java.util.Arrays.stream(COLOR_TITLES),
            java.util.stream.Stream.of(String.format("#%06X", l.color))).toArray(String[]::new);
        f.row("Colour", combo(colorTitles, ci >= 0 ? ci : COLOR_TITLES.length, i -> {
            if (i < COLORS.length) {
                l.color = COLORS[i];
            }
        }, false));
        properties.add(f);
        final FeynSM.Particle p = FeynSM.particle(l.particle);
        if (p != null) {
            final Form ph = new Form("Particle");
            ph.row("Name", dim(p.title() + " (" + p.name() + ", PDG " + p.pdg() + ")"));
            ph.row("Charge", dim(p.chargeText()));
            ph.row("Spin", dim(p.spin2() % 2 == 1 ? p.spin2() + "/2" : String.valueOf(p.spin2() / 2)));
            ph.row("Mass", dim(p.mass() > 0 ? mass(p.mass()) : "0"));
            ph.row("Colour charge", dim(Math.abs(p.color()) == 3 ? "triplet" : p.color() == 8 ? "octet" : "none"));
            properties.add(ph);
        }
    }

    private void manyProperties(List<Vertex> vs, List<Line> ls) {
        final Form f = new Form(vs.size() + " vertices, " + ls.size() + " lines picked");
        f.wide(CreoRibbon.small("Delete them", FeynIcons.of("delete", 18), "Delete what is picked", canvas::deleteSelected));
        if (!ls.isEmpty()) {
            f.wide(CreoRibbon.small("Flip the lines", FeynIcons.of("flip", 18), "Their arrows turned", this::flip));
            f.wide(CreoRibbon.small("Straighten the lines", FeynIcons.of("straighten", 18), "Straight again", this::straighten));
            final String[] styleTitles = new String[Style.values().length + 1];
            styleTitles[0] = "(their style)";
            for (int i = 0; i < Style.values().length; i++) {
                styleTitles[i + 1] = Style.values()[i].title;
            }
            f.row("Style", combo(styleTitles, 0, i -> {
                if (i > 0) {
                    for (Line l : ls) {
                        l.style = Style.values()[i - 1];
                    }
                }
            }, true));
        }
        properties.add(f);
    }

    private JLabel dim(String s) {
        final JLabel l = new JLabel();
        l.setFont(CreoLook.ui(11.5f, false));
        l.setText(s.startsWith("<html>") ? CreoLook.symbols(s, l.getFont()) : CreoLook.label(s, l.getFont()));
        return l;
    }

    /** The font of the fields typed in: one that finds every character (∝, γ, ⁻) somewhere. */
    private static java.awt.Font fieldFont() {
        return new java.awt.Font(java.awt.Font.DIALOG, java.awt.Font.PLAIN, 12);
    }

    /** A text field whose every keystroke changes the diagram (one undo for all of them). */
    private JTextField text(String value, Consumer<String> set) {
        final JTextField f = new JTextField(value == null ? "" : value);
        f.setFont(fieldFont());
        f.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                fieldSession = false;
            }

            @Override
            public void focusLost(FocusEvent e) {
                fieldSession = false;
                refreshTree();
            }
        });
        f.getDocument().addDocumentListener(new DocumentListener() {
            private void changed() {
                if (building) {
                    return;
                }
                if (!fieldSession) {
                    editing();
                    fieldSession = true;
                }
                set.accept(f.getText());
                propertyEdited();
            }

            @Override
            public void insertUpdate(DocumentEvent e) {
                changed();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                changed();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                changed();
            }
        });
        return f;
    }

    private JSpinner spinner(double value, double min, double max, double step, DoubleConsumer set, boolean undoable) {
        final JSpinner s = new JSpinner(new SpinnerNumberModel(Math.max(min, Math.min(max, value)), min, max, step));
        s.setEditor(new JSpinner.NumberEditor(s, "0.###"));
        s.addChangeListener(e -> {
            if (building) {
                return;
            }
            if (undoable) {
                editing();
            }
            set.accept(((Number) s.getValue()).doubleValue());
            if (undoable) {
                propertyEdited();
            }
        });
        return s;
    }

    private JComboBox<String> combo(String[] items, int selected, IntConsumer set, boolean rebuild) {
        final JComboBox<String> c = new JComboBox<>(items);
        c.setSelectedIndex(Math.max(0, Math.min(selected, items.length - 1)));
        c.setFont(CreoLook.ui(11.5f, false));
        c.addActionListener(e -> {
            if (building) {
                return;
            }
            editing();
            set.accept(c.getSelectedIndex());
            if (rebuild) {
                SwingUtilities.invokeLater(this::edited);
            } else {
                propertyEdited();
            }
        });
        return c;
    }

    private JCheckBox check(boolean on, Consumer<Boolean> set) {
        final JCheckBox c = new JCheckBox("", on);
        c.setOpaque(false);
        c.addActionListener(e -> {
            if (!building) {
                set.accept(c.isSelected());
            }
        });
        return c;
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------------------------------------------------------

    Path lastFolder() {
        if (lastFolder != null && Files.isDirectory(lastFolder)) {
            return lastFolder;
        }
        return folder();
    }

    /** A file to write, asked for (its extension added; a file there replaced only when the user says so). */
    Path chooseSave(String title, String name, String ext, String what) {
        final JFileChooser ch = new JFileChooser(lastFolder().toFile());
        ch.setDialogTitle(title);
        ch.setFileFilter(new FileNameExtensionFilter(what, ext));
        ch.setSelectedFile(lastFolder().resolve(name + "." + ext).toFile());
        if (ch.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return null;
        }
        Path p = ch.getSelectedFile().toPath();
        if (!p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith("." + ext.toLowerCase(Locale.ROOT))) {
            p = p.resolveSibling(p.getFileName() + "." + ext);      // a ROOT macro's .C is not doubled
        }
        if (Files.exists(p) && JOptionPane.showConfirmDialog(this, p.getFileName() + " is there already. Replace it?", title,
            JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return null;
        }
        lastFolder = p.toAbsolutePath().getParent();
        return p;
    }

    private static final List<String> PROGRAM_EXTENSIONS = List.of("cpp", "cxx", "cc", "C", "py", "jl");
    private static final List<String> EVENT_EXTENSIONS = List.of("hepmc", "hepmc3", "hepmc2", "hepevt", "lhe", "lhef", "gz", "bz2",
        "xz", "zst", "lz4");

    private static FileNameExtensionFilter programsFilter() {
        return new FileNameExtensionFilter("Programs: C++ (.cpp), ROOT (.C), Python (.py), Julia (.jl)",
            PROGRAM_EXTENSIONS.toArray(String[]::new));
    }

    private static FileNameExtensionFilter eventsFilter() {
        return new FileNameExtensionFilter("Events: HepMC3, HepMC2, Les Houches, HEPEVT (gzip and zstd too)",
            EVENT_EXTENSIONS.toArray(String[]::new));
    }

    /** Open: Feynman diagrams (.feyn), a program (C++, ROOT, Python, Julia) or events (HepMC3, HepMC2, LHE, HEPEVT). */
    private void openDialog() {
        final JFileChooser ch = new JFileChooser(lastFolder().toFile());
        ch.setDialogTitle("Open");
        final List<String> every = new ArrayList<>(List.of("feyn"));
        every.addAll(PROGRAM_EXTENSIONS);
        every.addAll(EVENT_EXTENSIONS);
        final FileNameExtensionFilter all = new FileNameExtensionFilter("Everything Feynman Studio opens: diagrams, programs, events",
            every.toArray(String[]::new));
        ch.addChoosableFileFilter(all);
        ch.addChoosableFileFilter(new FileNameExtensionFilter("Feynman diagrams (.feyn)", "feyn", "txt"));
        ch.addChoosableFileFilter(programsFilter());
        ch.addChoosableFileFilter(eventsFilter());
        ch.setFileFilter(all);
        if (ch.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            openAny(ch.getSelectedFile().toPath());
        }
    }

    /**
     * A file taken in as its kind says: events (the first one drawn, Alt+→ the next), a program (its diagrams taken, the
     * program one with the studio from then on), or diagrams (.feyn).
     */
    void openAny(Path f) {
        if (f == null) {
            return;
        }
        final Path p = f.toAbsolutePath().normalize();
        if (!Files.isRegularFile(p)) {
            say(p + ": no such file", true);
            return;
        }
        if (!saveFirst()) {
            return;
        }
        lastFolder = p.getParent();
        if (FeynEvents.isEventFile(p)) {
            showEvents(p, 1, false);
        } else if (FeynRun.languageOf(p) != null) {
            openProgramFile(p);
        } else {
            load(p);
        }
    }

    /**
     * A program of C++, ROOT, Python or Julia opened: its block of diagrams taken, the program one with the studio (in
     * SphereCoder); one holding none is offered the studio's diagrams.
     */
    private void openProgramFile(Path p) {
        if (code.linked() && p.equals(code.file())) {
            code.showProgram();
            hint(p.getFileName() + " is the program the studio is one with already");
            return;
        }
        boolean hasBlock = true;
        try {
            hasBlock = !FeynCode.blocks(Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n")).isEmpty();
        } catch (IOException | RuntimeException unreadable) {
            // adopt says why
        }
        if (com.sphere.core.snn.feynman.FeynCodeInsert.languageOf(p.getFileName().toString()) == FeynCode.Language.ROOT && hasBlock) {
            final Path feyn = p.resolveSibling(p.getFileName().toString().replaceFirst("\\.[^.]+$", "") + ".feyn");
            say(p.getFileName() + " is a ROOT macro: it draws with ROOT's own primitives, which the studio writes but does not read"
                + " back." + (Files.isRegularFile(feyn) ? " Its diagrams are opened from " + feyn.getFileName() + "." : " Open its .feyn"
                + " file, or a C++, Python or Julia program; File › Run › Run a Program File runs the macro."), !Files.isRegularFile(feyn));
            if (Files.isRegularFile(feyn)) {
                load(feyn);
            }
            return;
        }
        int mode = FeynCodeLink.TAKE;
        if (!hasBlock) {
            final int a = JOptionPane.showConfirmDialog(this, "<html><b>" + esc(p.getFileName().toString()) + "</b> holds no Feynman"
                + " diagrams of the studio's.<br>Put the studio's diagrams in it (before its main), the program one with the studio"
                + " from then on?</html>", "Open a program", JOptionPane.YES_NO_OPTION);
            if (a != JOptionPane.YES_OPTION) {
                return;
            }
            mode = FeynCodeLink.PUT;
        }
        dropEvents();
        code.adopt(p, -1, mode);
        if (code.linked() && p.equals(code.file())) {
            file = null;
            back = null;
            event = null;
            dirty = false;
            final FeynCode.Language l = FeynRun.languageOf(p);
            runLanguage = l != null ? l : code.language();
            remember(p);
            updateTitle();
            hint(p.getFileName() + ": changed here, the program follows; changed there, the studio follows. Ctrl+S saves it,"
                + " Ctrl+R runs it");
        }
    }

    /** What is not saved asked about before the studio takes another file: false when the user cancels. */
    private boolean saveFirst() {
        if (dirty && file != null) {
            final int a = JOptionPane.showConfirmDialog(this, "Save the changes to " + file.getFileName() + " first?", "Feynman Studio",
                JOptionPane.YES_NO_CANCEL_OPTION);
            if (a == JOptionPane.CANCEL_OPTION || a == JOptionPane.CLOSED_OPTION) {
                return false;
            }
            if (a == JOptionPane.YES_OPTION) {
                write(file);
            }
        }
        return true;
    }

    /** The program the studio is one with left as it is: another file is now the studio's. */
    private void leaveProgram() {
        if (code.linked()) {
            code.unlink();
        }
    }

    /** A .feyn file taken into the studio; false (and said why) when it could not be. */
    boolean load(Path f) {
        if (f == null) {
            return false;
        }
        try {
            final List<FeynDiagram> ds = FeynDiagram.parse(Files.readString(f, StandardCharsets.UTF_8));
            if (ds.isEmpty()) {
                say(f.getFileName() + " holds no diagram", true);
                return false;
            }
            leaveProgram();
            dropEvents();
            replace(ds, f.getFileName() + " (" + ds.size() + " diagram" + (ds.size() == 1 ? "" : "s") + ")", true);
            file = f.toAbsolutePath().normalize();
            back = null;
            lastFolder = file.getParent();
            dirty = false;
            remember(file);
            updateTitle();
            return true;
        } catch (FeynDiagram.ParseException e) {
            say(f.getFileName() + ", line " + e.line + ": " + e.getMessage(), true);
        } catch (IOException | RuntimeException e) {
            say(f.getFileName() + " could not be read: " + e.getMessage(), true);
        }
        return false;
    }

    /** The momenta drawn along the lines, or not (what a program written now draws too). */
    void setMomenta(boolean on) {
        if (canvas.options.momenta() != on) {
            setOptions(canvas.options.labels(), on, canvas.options.vertexDots());
        }
    }

    /** Save: the .feyn file, or the program the studio is one with (its block written, the program saved), else Save As. */
    private void save() {
        if (file != null) {
            if (write(file)) {
                remember(file);
            }
            return;
        }
        if (code.linked()) {
            code.toCode(false);
            if (code.saveFile()) {
                dirty = false;
                updateTitle();
                remember(code.file());
                say("Saved: " + code.file() + " (" + shortTitle(code.language()) + ", its block of " + diagrams.size() + " diagram"
                    + (diagrams.size() == 1 ? "" : "s") + ")", false);
            }
            return;
        }
        saveAs();
    }

    private boolean write(Path p) {
        try {
            Files.writeString(p, FeynDiagram.toText(diagrams), StandardCharsets.UTF_8);
            dirty = false;
            updateTitle();
            say("Saved: " + p, false);
            return true;
        } catch (IOException e) {
            say(p + " could not be written: " + e.getMessage(), true);
            return false;
        }
    }

    /** What Save As writes: the kinds of files, their extension and the words of their filter. */
    private static final String[][] KINDS = {
        {"feyn", "Feynman diagrams (.feyn)"},
        {"cpp", "C++ program (.cpp), one with the studio"},
        {"C", "ROOT macro (.C), one with the studio"},
        {"py", "Python program (.py), one with the studio"},
        {"jl", "Julia program (.jl), one with the studio"},
        {"pdf", "PDF, a page for each diagram (.pdf)"},
        {"svg", "SVG picture of this diagram (.svg)"},
        {"png", "PNG picture of this diagram (.png)"},
        {"tex", "LaTeX with TikZ, every diagram (.tex)"}};

    private void saveAs() {
        saveAsKind(null, false);
    }

    private void saveCopy() {
        saveAsKind(null, true);
    }

    /** The kind the studio's own file is: its .feyn, the program it is one with, else .feyn. */
    private String ownKind() {
        if (file == null && code.linked()) {
            final FeynCode.Language l = FeynRun.languageOf(code.file());
            return (l != null ? l : code.language()).extension;
        }
        return "feyn";
    }

    /**
     * Save As (or Save a Copy): one dialog for every kind, the kind chosen there ('ext' first, else the studio's own), the
     * name following the kind as it is changed. A copy leaves the studio with its own file.
     */
    private void saveAsKind(String ext, boolean copy) {
        final JFileChooser ch = new JFileChooser(lastFolder().toFile());
        ch.setDialogTitle(copy ? "Save a Copy" : "Save As");
        ch.setAcceptAllFileFilterUsed(false);
        final Map<javax.swing.filechooser.FileFilter, String> kinds = new LinkedHashMap<>();
        final String first = ext != null ? ext : ownKind();
        for (String[] k : KINDS) {
            final FileNameExtensionFilter f = new FileNameExtensionFilter(copy ? k[1].replace(", one with the studio", "") : k[1], k[0]);
            kinds.put(f, k[0]);
            ch.addChoosableFileFilter(f);
            if (k[0].equals(first)) {
                ch.setFileFilter(f);
            }
        }
        final String base = baseName();
        ch.setSelectedFile(lastFolder().resolve(base + "." + kinds.getOrDefault(ch.getFileFilter(), "feyn")).toFile());
        ch.addPropertyChangeListener(JFileChooser.FILE_FILTER_CHANGED_PROPERTY, e -> {
            final String x = kinds.get(ch.getFileFilter());
            if (x != null && ch.getUI() instanceof javax.swing.plaf.basic.BasicFileChooserUI ui) {
                final String typed = ui.getFileName();
                final String name = stripKind(typed == null || typed.isBlank() ? base : typed.trim()) + "." + x;
                SwingUtilities.invokeLater(() -> ui.setFileName(name));
            }
        });
        if (ch.showSaveDialog(this) != JFileChooser.APPROVE_OPTION || ch.getSelectedFile() == null) {
            return;
        }
        Path p = ch.getSelectedFile().toPath().toAbsolutePath().normalize();
        if (kindOf(p) == null) {
            p = p.resolveSibling(p.getFileName() + "." + kinds.getOrDefault(ch.getFileFilter(), "feyn"));
        }
        boolean replaceIt = false;
        if (Files.exists(p)) {
            final boolean program = FeynRun.languageOf(p) != null;
            final boolean block = program && hasBlock(p);
            final String q = block && !copy ? p.getFileName() + " is there already, with a block of diagrams: its block is written"
                + " again, its own code kept. Go on?" : p.getFileName() + " is there already. Replace it?";
            if (JOptionPane.showConfirmDialog(this, q, ch.getDialogTitle(), JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
                return;
            }
            replaceIt = !block;
        }
        saveAsPath(p, copy, replaceIt);
    }

    private static boolean hasBlock(Path p) {
        try {
            return !FeynCode.blocks(Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n")).isEmpty();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** The extensions Save As knows, in lower case. */
    private static final List<String> SAVED = List.of("feyn", "txt", "pdf", "svg", "png", "tex", "tikz", "cpp", "cxx", "cc", "c",
        "c++", "py", "jl");

    /** A name without the extension of a kind Save As knows. */
    private static String stripKind(String name) {
        final int dot = name.lastIndexOf('.');
        return dot > 0 && SAVED.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT)) ? name.substring(0, dot) : name;
    }

    /** The kind a file's name says it is ("feyn", "pdf", "svg", "png", "tex", or a program's extension), or null. */
    private static String kindOf(Path p) {
        final String n = p.getFileName().toString();
        final int dot = n.lastIndexOf('.');
        if (dot < 0) {
            return null;
        }
        final String x = n.substring(dot + 1).toLowerCase(Locale.ROOT);
        switch (x) {
            case "feyn", "txt" -> {
                return "feyn";
            }
            case "pdf", "svg", "png", "tex" -> {
                return x;
            }
            case "tikz" -> {
                return "tex";
            }
            default -> {
                final FeynCode.Language l = FeynRun.languageOf(p);
                return l == null ? null : l.extension;
            }
        }
    }

    /** The diagrams saved in a file as its extension says (the console's ':feynman save-as FILE'). */
    void saveAsPath(Path target) {
        saveAsPath(target, false, false);
    }

    /**
     * The diagrams saved in a file as its extension says: .feyn (the studio's file from then on), a program of C++,
     * ROOT, Python or Julia (one with the studio from then on: a program there keeps its own code, its block written
     * again; one with no block is replaced only when 'replace'), PDF, SVG, PNG or TikZ. A copy changes nothing else.
     */
    private void saveAsPath(Path target, boolean copy, boolean replace) {
        final Path p = target.toAbsolutePath().normalize();
        final String kind = kindOf(p);
        if (kind == null) {
            say(p.getFileName() + ": Feynman Studio saves .feyn, .cpp, .C, .py, .jl, .pdf, .svg, .png and .tex files", true);
            return;
        }
        final int n = diagrams.size();
        final String count = n + " diagram" + (n == 1 ? "" : "s");
        try {
            if (p.getParent() != null) {
                Files.createDirectories(p.getParent());
                lastFolder = p.getParent();
            }
            switch (kind) {
                case "feyn" -> {
                    if (copy) {
                        Files.writeString(p, FeynDiagram.toText(diagrams), StandardCharsets.UTF_8);
                        say("A copy: " + p + " (" + count + "; the studio stays with its own file)", false);
                    } else {
                        file = p;
                        event = null;
                        if (!write(p)) {
                            return;
                        }
                    }
                    remember(p);
                }
                case "pdf" -> {
                    Files.write(p, FeynExport.pdf(diagrams, drawing(), false));
                    say("Written: " + p + " (" + count + ", a page each)", false);
                }
                case "svg", "png" -> {
                    FeynExport.write(p, List.of(current()), drawing());
                    say("Written: " + p + " (this diagram)", false);
                }
                case "tex" -> {
                    FeynExport.write(p, diagrams, drawing());
                    say("Written: " + p + " (" + count + "; pdflatex makes a page of each, its tikzpictures paste into a paper)", false);
                }
                default -> {
                    final FeynCode.Language l = FeynRun.languageOf(p);
                    if (copy) {
                        final String stem = p.getFileName().toString().replaceFirst("\\.[^.]+$", "");
                        writeProgram(l, copies(diagrams), new FeynCode.Options(stem, embed, drawing().momenta()), p);
                        say("A copy: " + p + " — " + l.note, false);
                        remember(p);
                    } else {
                        final Path w = liveProgram(l, p, embed, replace);
                        if (w == null) {
                            return;
                        }
                        file = null;
                        event = null;
                        dirty = false;
                        runLanguage = l;
                        remember(w);
                    }
                }
            }
            updateTitle();
            hint((copy ? "A copy written: " : "Saved: ") + p.getFileName());
        } catch (IOException | RuntimeException e) {
            say(p + " could not be written: " + e.getMessage(), true);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The files opened lately
    // ------------------------------------------------------------------------------------------------------------------

    private static final int RECENT = 12;

    private static Path recentList() {
        return folder().resolve("recent.txt");
    }

    /** The files the studio opened or saved lately, most recent first, those still there. */
    static List<Path> recent() {
        final List<Path> out = new ArrayList<>();
        try {
            final Path f = recentList();
            if (Files.isRegularFile(f)) {
                for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                    if (out.size() >= RECENT) {
                        break;
                    }
                    try {
                        final Path p = Path.of(line.trim());
                        if (!line.isBlank() && Files.isRegularFile(p) && !out.contains(p)) {
                            out.add(p);
                        }
                    } catch (RuntimeException notAPath) {
                        // a line of another time
                    }
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            // none then
        }
        return out;
    }

    /** A file opened or saved (in the studio, or by ':feynman' in the console): the first of the recent ones. */
    public static void remember(Path f) {
        if (f == null) {
            return;
        }
        final Path p = f.toAbsolutePath().normalize();
        final List<Path> list = recent();
        list.remove(p);
        list.add(0, p);
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(RECENT, list.size()); i++) {
            b.append(list.get(i)).append('\n');
        }
        try {
            Files.writeString(recentList(), b.toString(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ignored) {
            // the list is a convenience
        }
    }

    private void clearRecent() {
        try {
            Files.deleteIfExists(recentList());
            hint("The list of recent files is empty (the files stay where they are)");
        } catch (IOException | RuntimeException e) {
            say("The list of recent files could not be emptied: " + e.getMessage(), true);
        }
    }

    /** A file's kind in words: Feynman diagrams, a program and its language, events. */
    private static String kindName(Path p) {
        final String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        if (n.endsWith(".feyn")) {
            return "Feynman diagrams";
        }
        final FeynCode.Language l = FeynRun.languageOf(p);
        if (l != null) {
            return shortTitle(l) + (l == FeynCode.Language.ROOT ? " macro" : " program");
        }
        return FeynEvents.isEventFile(p) ? "Events" : "Diagrams";
    }

    private static Icon kindIcon(Path p, int size) {
        final String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        if (n.endsWith(".feyn")) {
            return FeynIcons.of("feyn", size);
        }
        final FeynCode.Language l = FeynRun.languageOf(p);
        if (l != null) {
            return langIcon(l, size);
        }
        return FeynIcons.of(FeynEvents.isEventFile(p) ? "hepmc" : "feyn", size);
    }

    private List<CreoFileMenu.Recent> recentItems() {
        final List<CreoFileMenu.Recent> out = new ArrayList<>();
        for (Path p : recent()) {
            out.add(new CreoFileMenu.Recent(p, kindIcon(p, 26), kindName(p)));
        }
        return out;
    }

    private GraphWindow.Flat recentButton() {
        final GraphWindow.Flat[] b = new GraphWindow.Flat[1];
        b[0] = small("Recent", "recent", "The files opened lately: diagrams, programs, events", () -> recentMenu().show(b[0], 0,
            b[0].getHeight()));
        return b[0];
    }

    private JPopupMenu recentMenu() {
        final JPopupMenu m = new JPopupMenu();
        final List<Path> rs = recent();
        if (rs.isEmpty()) {
            final JMenuItem none = new JMenuItem("None yet: Open... takes diagrams, programs and events");
            none.setEnabled(false);
            m.add(none);
        }
        int n = 0;
        for (Path r : rs) {
            final JMenuItem it = new JMenuItem(++n + "   " + r.getFileName(), kindIcon(r, 16));
            it.setToolTipText(kindName(r) + " · " + r);
            it.addActionListener(e -> openAny(r));
            m.add(it);
        }
        return m;
    }

    /** What the studio holds, kept for the next time it opens. */
    private void autosave() {
        try {
            Files.writeString(folder().resolve("last.feyn"), FeynDiagram.toText(diagrams), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ignored) {
            // the next time starts from an example
        }
    }

    private void updateBack() {
        if (back == null) {
            hint("These diagrams came from no cell of the graph: Insert › :snn graph makes one");
            return;
        }
        back.accept(copies(diagrams));
        dirty = false;
        updateTitle();
        say("The cell " + backName + " of the :snn graph now draws these " + diagrams.size() + " diagram(s).", false);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Export
    // ------------------------------------------------------------------------------------------------------------------

    void exportPdf() {
        exportPdf(List.of(current()), false, baseName());
    }

    void exportPdf(List<FeynDiagram> ds, boolean sheet, String name) {
        final Path p = chooseSave(sheet ? "A contact sheet as PDF" : "Export as PDF", name, "pdf", "PDF documents");
        if (p == null) {
            return;
        }
        try {
            Files.write(p, FeynExport.pdf(ds, drawing(), sheet));
            say("Written: " + p + " (" + ds.size() + " diagram" + (ds.size() == 1 ? "" : "s") + (sheet ? ", a contact sheet" : "") + ")",
                false);
            hint("PDF written: " + p.getFileName());
        } catch (IOException | RuntimeException e) {
            say(p + " could not be written: " + e.getMessage(), true);
        }
    }

    private void exportOne(String ext, String what) {
        final Path p = chooseSave("Export as " + ext.toUpperCase(Locale.ROOT), baseName(), ext, what);
        if (p == null) {
            return;
        }
        try {
            FeynExport.write(p, List.of(current()), drawing());
            say("Written: " + p, false);
        } catch (IOException | RuntimeException e) {
            say(p + " could not be written: " + e.getMessage(), true);
        }
    }

    private void exportTikz() {
        final Path p = chooseSave("Export as TikZ", baseName(), "tex", "LaTeX (TikZ)");
        if (p == null) {
            return;
        }
        try {
            FeynExport.write(p, diagrams, drawing());
            say("Written: " + p + " (pdflatex makes a page of each diagram; its tikzpictures paste into a paper)", false);
        } catch (IOException | RuntimeException e) {
            say(p + " could not be written: " + e.getMessage(), true);
        }
    }

    private void copyPicture() {
        final BufferedImage img = FeynPainter.image(FeynGeometry.of(current(), drawing()), 220, false);
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new ImageSelection(img), null);
        hint("The picture is in the clipboard (" + img.getWidth() + " × " + img.getHeight() + ")");
    }

    private void copyTikz() {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(FeynExport.tikz(current(), drawing())), null);
        hint("The tikzpicture is in the clipboard (\\usetikzlibrary{decorations.pathmorphing, decorations.markings, arrows.meta})");
    }

    private void toPlots() {
        final BufferedImage img = FeynPainter.image(FeynGeometry.of(current(), drawing()), 220, false);
        try {
            final java.io.File f = com.sphere.core.commands.components.rootview.RootPlotsPanel.showRendered(img, "feynman_" + current().slug());
            say(f == null ? "The Plots tab could not take the picture" : "In the Plots tab: " + f, f == null);
        } catch (RuntimeException | LinkageError e) {
            say("The Plots tab is not there (" + e.getMessage() + ")", true);
        }
    }

    private void showFolder() {
        try {
            java.awt.Desktop.getDesktop().open(lastFolder().toFile());
        } catch (IOException | RuntimeException e) {
            say("The folder could not be shown: " + lastFolder(), true);
        }
    }

    private static final class ImageSelection implements Transferable {
        private final java.awt.Image image;

        ImageSelection(java.awt.Image image) {
            this.image = image;
        }

        @Override
        public DataFlavor[] getTransferDataFlavors() {
            return new DataFlavor[]{DataFlavor.imageFlavor};
        }

        @Override
        public boolean isDataFlavorSupported(DataFlavor f) {
            return DataFlavor.imageFlavor.equals(f);
        }

        @Override
        public Object getTransferData(DataFlavor f) throws UnsupportedFlavorException {
            if (!isDataFlavorSupported(f)) {
                throw new UnsupportedFlavorException(f);
            }
            return image;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Programs and the graph
    // ------------------------------------------------------------------------------------------------------------------

    /** "Send to...": every place the diagrams can go, to choose from. */
    void sendTo(String preselect) {
        new FeynSendDialog(this, preselect).setVisible(true);
    }

    /** The library a program not carrying its own needs beside it, by language (null: none). */
    static String libraryFile(FeynCode.Language lang) {
        return switch (lang) {
            case CPP -> "sphere_feynman.hpp";
            case PYTHON -> "sphere_feynman.py";
            case JULIA -> "SphereFeynman.jl";
            case ROOT -> null;
        };
    }

    /** A program written to a file (its library beside it when it does not carry it). */
    Path writeProgram(FeynCode.Language lang, List<FeynDiagram> ds, FeynCode.Options o, Path target) throws IOException {
        Files.writeString(target, FeynCode.program(lang, ds, o), StandardCharsets.UTF_8);
        final String lib = libraryFile(lang);
        if (!o.embed() && lib != null) {
            final Path beside = target.toAbsolutePath().resolveSibling(lib);
            if (!Files.exists(beside)) {
                Files.writeString(beside, FeynCode.library(lib), StandardCharsets.UTF_8);
            }
        }
        return target;
    }

    void saveProgram(FeynCode.Language lang) {
        saveProgram(lang, scope(), codeOptions());
    }

    void saveProgram(FeynCode.Language lang, List<FeynDiagram> ds, FeynCode.Options o) {
        final String name = FeynCode.fileName(lang, o);
        final Path p = chooseSave("Save the " + lang.title + " program", name.substring(0, name.lastIndexOf('.')), lang.extension,
            lang.title + " programs");
        if (p == null) {
            return;
        }
        try {
            writeProgram(lang, ds, o, p);
            say("Written: " + p + " — " + lang.note, false);
        } catch (IOException | RuntimeException e) {
            say(p + " could not be written: " + e.getMessage(), true);
        }
    }

    /** The program written into the studio's folder and opened in SphereCoder. */
    void openProgram(FeynCode.Language lang) {
        openProgram(lang, scope(), codeOptions());
    }

    void openProgram(FeynCode.Language lang, List<FeynDiagram> ds, FeynCode.Options o) {
        if (ds.size() == diagrams.size()) {
            // every diagram: the program is made one with the studio, each following the other
            liveProgram(lang, lastFolder().resolve(FeynCode.fileName(lang, o)), o.embed());
            return;
        }
        try {
            final Path p = writeProgram(lang, ds, o, folder().resolve(FeynCode.fileName(lang, o)));
            final java.io.File f = p.toFile();
            com.sphere.ui.SphereCoderFrame fr = null;
            try {
                fr = com.sphere.Sphere.editorWindow();
            } catch (RuntimeException | LinkageError e) {
                // the studio runs without Sphere's main window
            }
            if (fr != null) {
                fr.openFileInternally(f);
                fr.setVisible(true);
                fr.toFront();
            } else {
                com.sphere.ui.WindowManager.showFileInEditor(f);
            }
            say("In SphereCoder: " + p + " — " + lang.note + " (this diagram alone: a copy. With every diagram the program is"
                + " one with the studio: Insert › Live program)", false);
        } catch (IOException | RuntimeException | LinkageError e) {
            say("The program could not be opened in SphereCoder: " + e.getMessage(), true);
        }
    }

    void copyProgram(FeynCode.Language lang) {
        copyProgram(lang, scope(), codeOptions());
    }

    void copyProgram(FeynCode.Language lang, List<FeynDiagram> ds, FeynCode.Options o) {
        final String code = FeynCode.program(lang, ds, o);
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(code), null);
        hint("The " + lang.title + " program is in the clipboard (" + code.lines().count() + " lines)");
    }

    /** A cell drawing the diagrams put into the :snn graph (the graph window opened when it is not). */
    void insertIntoGraph() {
        insertIntoGraph(scope(), rootCell);
    }

    void insertIntoGraph(List<FeynDiagram> ds, boolean root) {
        GraphWindow.insertFeynman(copies(ds), root);
        say("Into the :snn graph: a cell drawing " + ds.size() + " diagram" + (ds.size() == 1 ? "" : "s") + " at the end of a run ("
            + (root ? "ROOT" : "C++") + ", Python, Julia: the graph's language chooses)", false);
    }

    /** The diagrams of the studio: every one, or this one alone (copies). */
    List<FeynDiagram> diagrams(boolean all) {
        return all ? copies(diagrams) : List.of(current().copy());
    }

    int count() {
        return diagrams.size();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // One with a program of SphereCoder (:scode)
    // ------------------------------------------------------------------------------------------------------------------

    /** Copies of every diagram: what the block of a linked program holds. */
    List<FeynDiagram> codeDiagrams() {
        return copies(diagrams);
    }

    int shownIndex() {
        return index;
    }

    java.util.Set<String> selectedIds() {
        return new java.util.LinkedHashSet<>(canvas.selected);
    }

    /** The name of a block put into a program of one's own: feyn_<the diagrams' name> (in capitals in Python). */
    String blockName(FeynCode.Language lang) {
        final String n = FeynCode.identifier("feyn_" + baseName());
        return lang == FeynCode.Language.PYTHON ? n.toUpperCase(Locale.ROOT) : n;
    }

    /** The diagrams of a linked program's block, as the hand changed them: taken (a step of the history), what changed lit. */
    void takeFromCode(List<FeynDiagram> ds, int show, java.util.Collection<String> lit, String what) {
        editing();
        diagrams.clear();
        diagrams.addAll(ds);
        if (diagrams.isEmpty()) {
            diagrams.add(new FeynDiagram());
        }
        index = Math.max(0, Math.min(show, diagrams.size() - 1));
        thumbs.clear();
        canvas.setDiagram(current(), false);
        refreshAll(true);
        canvas.flash(lit);
        say("✓ From :scode: " + what, false);
        hint("From :scode: " + what);
    }

    /** The caret of a linked program on a diagram, a vertex or a line: that diagram shown, that vertex or line selected. */
    void showFromCode(int k, String id) {
        if (k >= 0 && k < diagrams.size() && k != index) {
            showDiagram(k);
        }
        if (id == null) {
            if (!canvas.selected.isEmpty()) {
                canvas.select(null, false);
            }
        } else if (!(canvas.selected.size() == 1 && canvas.selected.contains(id))) {
            canvas.select(id, false);
        }
    }

    /** The link's state in the status bar (red when something is to be done about it). */
    void codeChanged() {
        final String s = code.state();
        codeState.setVisible(!s.isEmpty());
        codeState.setText(s.isEmpty() ? "" : CreoLook.label(s, codeState.getFont()));
        codeState.setIcon(s.isEmpty() ? null : CreoLook.icon("scode", 14));
        codeState.setForeground(code.troubled() ? CreoLook.error() : CreoLook.dim());
        codeState.setToolTipText(s.isEmpty() ? null : "<html>The diagrams are one with <b>" + esc(String.valueOf(code.file()))
            + "</b> in SphereCoder:<br>changed here, the program follows; changed there, the studio follows. A click shows the program.</html>");
        ribbon.refresh();
        updateTitle();
    }

    /**
     * A whole program drawing every diagram, in a language, written, opened in SphereCoder and one with the studio from
     * now on. A program of that name already there keeps its own code: only its block is written again (and one with
     * no block is kept, the program written beside it under a name of its own).
     */
    Path liveProgram(FeynCode.Language lang, Path target, boolean embedLib) {
        return liveProgram(lang, target, embedLib, false);
    }

    /** As above; 'replace': a program there that holds no block is written over (the user said so), not kept. */
    Path liveProgram(FeynCode.Language lang, Path target, boolean embedLib, boolean replace) {
        final List<FeynDiagram> ds = copies(diagrams);
        final boolean momenta = drawing().momenta();
        Path t = target.toAbsolutePath().normalize();
        try {
            if (t.getParent() != null) {
                Files.createDirectories(t.getParent());
            }
            if (Files.isRegularFile(t)) {
                final String norm = Files.readString(t, StandardCharsets.UTF_8).replace("\r\n", "\n");
                final List<FeynCode.Block> bs = FeynCode.blocks(norm);
                if (!bs.isEmpty()) {
                    // a program of the studio's, perhaps grown by hand since: the block as it is, then the studio's in its place
                    final FeynCode.Block b = bs.get(0);
                    lastFolder = t.getParent();
                    code.link(lang, t, b.name(), b.text(norm), true);
                    code.toCode(true);
                    say("⇄ One with :scode: " + t + " (there already: its own code kept, its block \"" + b.name() + "\" written"
                        + " again from the studio)", false);
                    return t;
                }
                if (!replace) {
                    final Path was = t;
                    t = free(t);
                    say(was.getFileName() + " is there and holds no block of diagrams: kept, the program written as " + t.getFileName(),
                        false);
                }
            }
            final String base = t.getFileName().toString().replaceFirst("\\.[^.]+$", "");
            final String text = FeynCode.program(lang, ds, new FeynCode.Options(base, embedLib, momenta));
            Files.writeString(t, text, StandardCharsets.UTF_8);
            final String lib = libraryFile(lang);
            if (!embedLib && lib != null && !Files.exists(t.resolveSibling(lib))) {
                Files.writeString(t.resolveSibling(lib), FeynCode.library(lib), StandardCharsets.UTF_8);
            }
            final FeynCode.Block b = FeynCode.blocks(text).get(0);
            lastFolder = t.getParent();
            code.link(lang, t, b.name(), b.text(text), true);
            say("⇄ One with :scode: " + t + " — " + (lang == FeynCode.Language.ROOT ? "the macro follows the studio (one way)"
                : "change the diagrams here or in the program, each follows the other; F5 in SphereCoder runs it"), false);
            return t;
        } catch (IOException | RuntimeException e) {
            say("The " + lang.title + " program could not be written: " + e.getMessage(), true);
            return null;
        }
    }

    /** A file of that name not there yet: name_2.ext, name_3.ext... */
    private static Path free(Path p) {
        final String n = p.getFileName().toString();
        final int dot = n.lastIndexOf('.');
        final String base = dot > 0 ? n.substring(0, dot) : n;
        final String ext = dot > 0 ? n.substring(dot) : "";
        int k = 2;
        Path q = p;
        while (Files.exists(q)) {
            q = p.resolveSibling(base + "_" + k++ + ext);
        }
        return q;
    }

    /** A program of one's own made one with the studio: its block taken, or (none) the studio's put into it. */
    private void linkMine() {
        final JFileChooser ch = new JFileChooser(lastFolder().toFile());
        ch.setDialogTitle("A program to make one with the studio");
        ch.setFileFilter(new FileNameExtensionFilter("Programs: C++ (.cpp .h), ROOT (.C), Python (.py), Julia (.jl)", "cpp", "cxx", "cc",
            "h", "hpp", "C", "py", "jl"));
        if (ch.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            lastFolder = ch.getSelectedFile().toPath().toAbsolutePath().getParent();
            code.adopt(ch.getSelectedFile().toPath(), -1, FeynCodeLink.ANY);
        }
    }

    /** The menu of the programs the diagrams can be one with. */
    private JPopupMenu liveMenu() {
        final JPopupMenu m = new JPopupMenu();
        for (FeynCode.Language l : new FeynCode.Language[]{FeynCode.Language.CPP, FeynCode.Language.PYTHON, FeynCode.Language.JULIA,
            FeynCode.Language.ROOT}) {
            final Icon icon = l == FeynCode.Language.ROOT ? FeynIcons.of("root", 16) : CreoLook.icon(l.graph, 16);
            final JMenuItem it = new JMenuItem(l.title + (l == FeynCode.Language.ROOT ? " macro (one way)" : " program") + "   ·   "
                + baseName() + "." + l.extension, icon);
            it.setToolTipText(l.note + "; written in " + lastFolder());
            it.addActionListener(e -> liveProgram(l, lastFolder().resolve(baseName() + "." + l.extension), embed));
            m.add(it);
        }
        m.addSeparator();
        m.add(item("New program... (language, name, folder)", "new", () -> new FeynProgramDialog(this, null, null, embed, null).setVisible(true)));
        m.add(item("A program of mine...", "open", this::linkMine));
        if (code.linked()) {
            m.addSeparator();
            m.add(item("Show " + code.file().getFileName() + " in SphereCoder", "folder", code::showProgram));
            m.add(item("Write the block again from the studio", "redo", () -> code.toCode(true)));
            m.add(item("Unlink", "close", code::unlink));
        }
        return m;
    }

    /**
     * What the console's ':scode feynman' asks: the studio on the diagrams of a process (generated in this model) or on
     * diagrams given (or as it is), then 'then'.
     */
    void generateThen(String process, FeynSM.Options model, boolean everyOrder, Runnable then) {
        final FeynSM.Options m = model == null ? FeynSM.Options.DEFAULT : model;
        ckm = m.ckm();
        lightYukawa = m.lightYukawa();
        heft = m.heft();
        allOrders = everyOrder;
        syncModelBoxes();
        processField.setText(process.trim());
        afterGenerate = then;
        generate();
    }

    void takeDiagrams(List<FeynDiagram> ds, String what) {
        replace(copies(ds), what, true);
        file = null;
        back = null;
        event = null;
        updateTitle();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Events: a file of them (HepMC3, HepMC2, Les Houches, HEPEVT) or those ':hepmc' holds, drawn one at a time
    // ------------------------------------------------------------------------------------------------------------------

    /** Where events come from, each counting them its own way: a file from 1, ':hepmc' from 0. */
    private interface EventSource {
        FeynEvents.Drawn go(int number) throws IOException;

        /** The number of the first event. */
        int first();

        /** How many events there are; -1 while that is not known. */
        int total();

        String name();

        FeynEvents.Survey survey() throws IOException;

        void close();
    }

    /** A file of events, read on from one event to the next. */
    private static final class FileEvents implements EventSource {
        final FeynEvents.Cursor cursor;

        FileEvents(Path file) throws IOException {
            cursor = new FeynEvents.Cursor(file);
        }

        @Override
        public FeynEvents.Drawn go(int number) throws IOException {
            return cursor.go(number);
        }

        @Override
        public int first() {
            return 1;
        }

        @Override
        public int total() {
            return cursor.total();
        }

        @Override
        public String name() {
            return cursor.file.getFileName().toString();
        }

        @Override
        public FeynEvents.Survey survey() throws IOException {
            return FeynEvents.survey(cursor.file, 20000, 8000);
        }

        @Override
        public void close() {
            cursor.close();
        }
    }

    /** The events ':hepmc' holds, as they were when taken. */
    private static final class HeldEvents implements EventSource {
        static final String FORMAT = "HepMC3 (:hepmc)";
        final FeynEvents.Held held;

        HeldEvents(FeynEvents.Held held) {
            this.held = held;
        }

        @Override
        public FeynEvents.Drawn go(int number) throws IOException {
            final int n = held.events().size();
            if (number < 0 || number >= n) {
                throw new IOException(":hepmc holds " + n + (n == 1 ? " event (0)" : " events (0 to " + (n - 1) + ")"));
            }
            return FeynEvents.draw(held.events().get(number), number, name(), FORMAT);
        }

        @Override
        public int first() {
            return 0;
        }

        @Override
        public int total() {
            return held.events().size();
        }

        @Override
        public String name() {
            final String s = held.source();
            if (s == null || s.isBlank()) {
                return ":hepmc";
            }
            final int k = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
            return ":hepmc · " + (k >= 0 ? s.substring(k + 1) : s);
        }

        @Override
        public FeynEvents.Survey survey() {
            return FeynEvents.survey(held.events(), FORMAT);
        }

        @Override
        public void close() {
            // ':hepmc' keeps its own
        }
    }

    /** Open Events: a file of events chosen, its first event drawn. */
    private void openEventsDialog() {
        final JFileChooser ch = new JFileChooser(lastFolder().toFile());
        ch.setDialogTitle("Open Events");
        ch.setFileFilter(eventsFilter());
        if (ch.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && saveFirst()) {
            showEvents(ch.getSelectedFile().toPath(), 1, false);
        }
    }

    /** A file of events opened at an event (from 1): its hard process drawn; every diagram of its process when 'generate'. */
    void showEvents(Path f, int number, boolean generate) {
        if (f == null) {
            return;
        }
        final Path p = f.toAbsolutePath().normalize();
        lastFolder = p.getParent();
        hint("Reading " + p.getFileName() + "...");
        setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.WAIT_CURSOR));
        worker.submit(() -> {
            FileEvents src = null;
            try {
                src = new FileEvents(p);
                final int want = Math.max(1, number);
                FeynEvents.Drawn d;
                String past = null;
                try {
                    d = src.go(want);
                } catch (IOException beyond) {
                    if (src.total() <= 0) {
                        throw beyond;
                    }
                    past = beyond.getMessage() + ": the last one drawn";
                    d = src.go(src.total());
                }
                final FileEvents s = src;
                final FeynEvents.Drawn drawn = d;
                final String said = past;
                SwingUtilities.invokeLater(() -> {
                    setCursor(null);
                    setEvents(s);
                    remember(p);
                    say(p.getFileName() + " (" + s.cursor.format() + "): " + drawn.summary() + " — " + drawn.rule()
                        + ". Alt+→ the next event; File › Events › Processes in the File: what it holds", false);
                    if (said != null) {
                        say(said, true);
                    }
                    shown(drawn, generate);
                    countLater(s);
                });
            } catch (IOException | RuntimeException e) {
                if (src != null) {
                    src.close();
                }
                SwingUtilities.invokeLater(() -> {
                    setCursor(null);
                    say(p.getFileName() + ": " + e.getMessage(), true);
                    hint(p.getFileName() + " could not be read as events");
                });
            }
        });
    }

    /** An event ':hepmc' holds drawn (counted from 0; -1 its current one); every diagram of its process when 'generate'. */
    void showHeld(int index, boolean generate) {
        final FeynEvents.Held h = FeynEvents.held();
        if (h == null) {
            say(":hepmc holds no event: ':hepmc read FILE' reads them (File › Events › Open Events... reads a file here)", true);
            return;
        }
        final HeldEvents src = new HeldEvents(h);
        final int i = index < 0 ? Math.max(0, Math.min(h.current(), h.events().size() - 1)) : index;
        try {
            final FeynEvents.Drawn d = src.go(i);
            setEvents(src);
            say(src.name() + ": " + d.summary() + " — " + d.rule() + ". Alt+→ the next event", false);
            shown(d, generate);
        } catch (IOException | RuntimeException e) {
            say(src.name() + ": " + e.getMessage(), true);
        }
    }

    /** The events drawn from now on (those before closed); the program the studio was one with left as it is. */
    private void setEvents(EventSource src) {
        if (events != null && events != src) {
            final EventSource old = events;
            worker.submit(old::close);         // after a read under way, not over it
        }
        events = src;
        leaveProgram();
    }

    /** No more events: the studio holds another file. */
    private void dropEvents() {
        if (events != null) {
            final EventSource old = events;
            worker.submit(old::close);
        }
        events = null;
        event = null;
    }

    /** A file's events counted in the background (for a few seconds at most), the title then saying how many. */
    private void countLater(FileEvents src) {
        if (src.total() >= 0) {
            return;
        }
        final Thread t = new Thread(() -> {
            try {
                if (src.cursor.count(1, 4000) >= 0) {
                    SwingUtilities.invokeLater(() -> {
                        if (events == src) {
                            updateTitle();
                            ribbon.refresh();
                        }
                    });
                }
            } catch (IOException | RuntimeException unknown) {
                // their number stays unknown
            }
        }, "feynman-events-count");
        t.setDaemon(true);
        t.start();
    }

    /** An event drawn: its diagram in the place of those shown (Ctrl+Z gives them back), its process at the top right. */
    private void shown(FeynEvents.Drawn d, boolean generate) {
        replace(List.of(d.diagram()), null, true);
        event = d;
        eventAt = d.number();
        file = null;
        back = null;
        dirty = false;
        final String g = d.toGenerate();
        if (!g.isEmpty()) {
            processField.setText(g);
        }
        hint(d.summary() + (g.isEmpty() ? "" : "  ·  Enter: every diagram of " + g) + "  ·  Alt+→ the next event");
        updateTitle();
        ribbon.refresh();
        if (generate) {
            if (g.isEmpty()) {
                say("Event " + d.number() + " has a particle outside the Standard Model: its diagram is the one drawn", true);
            } else {
                generate();
            }
        }
    }

    private void stepEvent(int k) {
        if (events == null) {
            hint("No events: File › Events › Open Events... (HepMC3, HepMC2, Les Houches, HEPEVT), or From :hepmc");
            return;
        }
        goEvent(eventAt + k, false);
    }

    /** The event of this number drawn (its source's count); every diagram of its process when 'generate'. */
    private void goEvent(int n, boolean generate) {
        final EventSource src = events;
        if (src == null) {
            return;
        }
        final int total = src.total();
        if (n < src.first()) {
            hint("This is the first event of " + src.name());
            return;
        }
        if (total >= 0 && n > src.first() + total - 1) {
            hint("This is the last event: " + src.name() + " holds " + total);
            return;
        }
        eventAt = n;                        // keys held down go on from here, not from the event still being read
        worker.submit(() -> {
            try {
                final FeynEvents.Drawn d = src.go(n);
                SwingUtilities.invokeLater(() -> {
                    if (events == src) {
                        shown(d, generate);
                    }
                });
            } catch (IOException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> {
                    if (events == src) {
                        eventAt = event != null ? event.number() : src.first();
                        hint(src.name() + ": " + e.getMessage());
                        updateTitle();
                        ribbon.refresh();
                    }
                });
            }
        });
    }

    private void goToEventDialog() {
        if (events == null) {
            openEventsDialog();
            return;
        }
        final int total = events.total();
        final String range = total >= 0 ? events.first() + " to " + (events.first() + total - 1) : "from " + events.first();
        final String s = JOptionPane.showInputDialog(this, "The event of " + events.name() + " to draw (" + range + "):",
            Integer.toString(eventAt));
        if (s == null || s.isBlank()) {
            return;
        }
        try {
            goEvent(Integer.parseInt(s.trim()), false);
        } catch (NumberFormatException e) {
            hint("Not a number: " + s);
        }
    }

    /** The processes of the events, how many have each: one chosen, its first event drawn, or every diagram of it. */
    private void eventProcesses() {
        final EventSource src = events;
        if (src == null) {
            openEventsDialog();
            return;
        }
        hint("Reading the processes of " + src.name() + "...");
        setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.WAIT_CURSOR));
        worker.submit(() -> {
            try {
                final FeynEvents.Survey s = src.survey();
                SwingUtilities.invokeLater(() -> {
                    setCursor(null);
                    processesDialog(src, s);
                });
            } catch (IOException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> {
                    setCursor(null);
                    say(src.name() + ": " + e.getMessage(), true);
                });
            }
        });
    }

    private void processesDialog(EventSource src, FeynEvents.Survey s) {
        say(src.name() + ": " + s.text(), false);
        if (s.kinds().isEmpty()) {
            hint(src.name() + " holds no event");
            return;
        }
        final JList<FeynEvents.Kind> list = new JList<>(s.kinds().toArray(new FeynEvents.Kind[0]));
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setSelectedIndex(0);
        list.setVisibleRowCount(Math.min(14, s.kinds().size()));
        list.setCellRenderer(new javax.swing.DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getListCellRendererComponent(JList<?> l, Object value, int i, boolean sel, boolean focus) {
                final FeynEvents.Kind k = (FeynEvents.Kind) value;
                final int share = (int) Math.round(100.0 * k.count() / Math.max(1, s.events()));
                final String text = "<html><b>" + esc(k.process()) + "</b>&nbsp;&nbsp;<span style='color:gray'>" + k.count()
                    + (k.count() == 1 ? " event" : " events") + " (" + share + " %), the first: " + (src.first() + k.first() - 1)
                    + "</span></html>";
                final Component c = super.getListCellRendererComponent(l, text, i, sel, focus);
                setIcon(FeynIcons.of(k.process().startsWith("(") ? "blob" : "generate", 16));
                setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
                return c;
            }
        });
        final JScrollPane sp = new JScrollPane(list);
        sp.setPreferredSize(new Dimension(560, Math.min(14, s.kinds().size()) * 24 + 8));
        final JPanel p = new JPanel(new BorderLayout(0, 8));
        final JLabel head = new JLabel("<html>" + esc(s.format()) + ", " + s.counted() + ": " + s.kinds().size()
            + (s.kinds().size() == 1 ? " process" : " processes")
            + ", the most frequent first.<br>One chosen: its first event drawn, or every tree-level diagram of it.</html>");
        p.add(head, BorderLayout.NORTH);
        p.add(sp, BorderLayout.CENTER);
        final Object[] options = {"Every Diagram of It", "Its First Event", "Close"};
        final int a = JOptionPane.showOptionDialog(this, p, "Processes in " + src.name(), JOptionPane.DEFAULT_OPTION,
            JOptionPane.PLAIN_MESSAGE, FeynIcons.of("hepmc", 32), options, options[1]);
        final FeynEvents.Kind k = list.getSelectedValue();
        if (k == null || a < 0 || a == 2 || events != src) {
            return;
        }
        goEvent(src.first() + k.first() - 1, a == 0);
    }

    /** Every tree-level diagram of the process of the event drawn. */
    private void eventDiagrams() {
        if (event == null || event.toGenerate().isEmpty()) {
            hint(event == null ? "No event is drawn: File › Events" : "The event has a particle outside the Standard Model");
            return;
        }
        processField.setText(event.toGenerate());
        generate();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Programs run: written, compiled and run with the tools settings.conf names, what they draw shown
    // ------------------------------------------------------------------------------------------------------------------

    private static final FeynCode.Language[] LANGUAGES = {FeynCode.Language.CPP, FeynCode.Language.ROOT, FeynCode.Language.PYTHON,
        FeynCode.Language.JULIA};

    /** A language's name in a menu: C++, ROOT, Python, Julia. */
    static String shortTitle(FeynCode.Language l) {
        return l == FeynCode.Language.ROOT ? "ROOT" : l.title;
    }

    static Icon langIcon(FeynCode.Language l, int size) {
        return l == FeynCode.Language.ROOT ? FeynIcons.of("root", size) : CreoLook.icon(l.graph, size);
    }

    /**
     * Names the program tabs after what this machine has, as Toolchain read it from the tools themselves: "C++20" when
     * the compiler builds C++20 by default (another machine's says its own), "Python 3.14.3", "Julia 1.12.5"; the plain
     * name until the answer is in, and the whole answer in the tab's tooltip.
     */
    private void nameTabs() {
        final Toolchain.Machine m = Toolchain.current();
        name(cppTab, m.cxx().found() ? m.cxx().label() : "C++", "<html>The diagrams in plain C++ (sphere_feynman.hpp, no library),"
            + " as they will be written: any compiler of C++11 or newer builds them, in its own standard.<br>This machine: "
            + html(m.cxx().describe()) + "</html>");
        name(rootTab, "ROOT", "<html>The diagrams in a ROOT macro of ROOT's own primitives, in nothing newer than C++98:"
            + " any ROOT runs it.<br>This machine: " + html(m.root().describe()) + "</html>");
        name(pythonTab, m.python().found() ? m.python().label() : "Python", "<html>The diagrams in Python (sphere_feynman.py):"
            + " any Python from 2.7 on, matplotlib of any version or none.<br>This machine: " + html(m.python().describe()) + "</html>");
        name(juliaTab, m.julia().found() ? m.julia().label() : "Julia", "<html>The diagrams in plain Julia (SphereFeynman.jl, no"
            + " package): any Julia 1.x.<br>This machine: " + html(m.julia().describe()) + "</html>");
    }

    private void name(JComponent tab, String title, String tip) {
        final int i = tab == null ? -1 : bottom.indexOfComponent(tab);
        if (i >= 0) {
            bottom.setTitleAt(i, title);
            bottom.setToolTipTextAt(i, tip);
        }
    }

    private static String html(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    @Override
    public void dispose() {
        Toolchain.unlisten(toolsListener);
        super.dispose();
    }

    private static FeynRun.Tool toolOf(List<FeynRun.Tool> tools, FeynCode.Language l) {
        for (FeynRun.Tool t : tools) {
            if (t.language().equals(shortTitle(l))) {
                return t;
            }
        }
        return null;
    }

    /**
     * Run: the program of the diagrams in a language (null: the program the studio is one with, else the last language)
     * written, compiled and run in the background; what it says in Messages, the PDF it draws opened in :spdf.
     */
    private void run(FeynCode.Language asked) {
        final Path linked = code.linked() ? code.file() : null;
        final FeynCode.Language linkedLang = linked == null ? null : FeynRun.languageOf(linked);
        final FeynCode.Language lang = asked != null ? asked : linkedLang != null ? linkedLang : runLanguage;
        runLanguage = lang;
        final Path target;
        if (linked != null && lang == linkedLang) {
            code.toCode(false);                // the program as the studio has it, saved: what runs is what is shown
            if (!code.saveFile()) {
                return;
            }
            target = linked;
        } else {
            try {
                final Path dir = folder().resolve("programs");
                Files.createDirectories(dir);
                final FeynCode.Options o = new FeynCode.Options(FeynCode.identifier(baseName()), true, drawing().momenta());
                target = writeProgram(lang, scope(), o, dir.resolve(FeynCode.fileName(lang, o)));
            } catch (IOException | RuntimeException e) {
                say("The " + shortTitle(lang) + " program could not be written: " + e.getMessage(), true);
                return;
            }
        }
        runFile(target, lang);
    }

    /** A program run in the background; what it says in Messages, the PDF it draws opened in :spdf. */
    private void runFile(Path program, FeynCode.Language lang) {
        final FeynRun.Tool tool = toolOf(FeynRun.tools(), lang);
        say("▶ " + program + (tool == null ? "" : tool.found() ? "  —  " + shortTitle(lang) + ": " + tool.path()
            + (tool.what().isBlank() ? "" : " (" + tool.what() + ")") : "  —  " + tool.note()), false);
        hint("Running " + program.getFileName() + (lang == FeynCode.Language.CPP ? " (compiled first)" : "") + "...");
        bottom.setSelectedIndex(0);
        final Thread t = new Thread(() -> {
            final FeynRun.Result r = FeynRun.run(program, lang, 300);
            SwingUtilities.invokeLater(() -> ran(r, program));
        }, "feynman-run");
        t.setDaemon(true);
        t.start();
    }

    private void ran(FeynRun.Result r, Path program) {
        if (!isDisplayable()) {
            return;
        }
        say(shortTitle(r.language()) + " · " + program.getFileName() + " " + r.text(), !r.ok());
        final Path pdf = r.pdf();
        if (r.ok()) {
            hint(program.getFileName() + " ran" + (pdf == null ? "" : ": " + pdf.getFileName() + " opened in :spdf"));
            if (pdf != null) {
                showPdf(pdf);
            }
        } else {
            hint(program.getFileName() + " did not run: Messages says why");
        }
    }

    /** A PDF shown in Sphere's :spdf, else by the system. */
    private void showPdf(Path pdf) {
        try {
            final com.sphere.ui.SphereCoderFrame fr = com.sphere.Sphere.editorWindow();
            if (fr != null) {
                if ((fr.getExtendedState() & java.awt.Frame.ICONIFIED) != 0) {
                    fr.setExtendedState(fr.getExtendedState() & ~java.awt.Frame.ICONIFIED);
                }
                fr.setVisible(true);
                fr.toFront();
                fr.getEditor().openPdf(pdf.toFile());
                return;
            }
        } catch (RuntimeException | LinkageError e) {
            // the system's viewer then
        }
        try {
            java.awt.Desktop.getDesktop().open(pdf.toFile());
        } catch (IOException | RuntimeException e) {
            say("The PDF is at " + pdf, false);
        }
    }

    /** A program of one's own run (C++, ROOT, Python, Julia). */
    private void runFileDialog() {
        final JFileChooser ch = new JFileChooser(lastFolder().toFile());
        ch.setDialogTitle("Run a Program");
        ch.setFileFilter(programsFilter());
        if (ch.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        final Path p = ch.getSelectedFile().toPath().toAbsolutePath().normalize();
        final FeynCode.Language l = FeynRun.languageOf(p);
        if (l == null) {
            say(p.getFileName() + " is not a program of C++, ROOT, Python or Julia", true);
            return;
        }
        lastFolder = p.getParent();
        runFile(p, l);
    }

    /** The compilers and interpreters the programs run with. */
    private void showTools() {
        final String text = FeynRun.toolsText();
        say("The tools that run the programs:\n" + text, false);
        final javax.swing.JTextArea a = new javax.swing.JTextArea(text + "\n\nsettings.conf names them: GPP_DIR (or CLANGPP_DIR),"
            + " PYTHON_EXEC, JULIA_DIR, ROOT_DIR.");
        a.setEditable(false);
        a.setOpaque(false);
        a.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 12));
        JOptionPane.showMessageDialog(this, a, "Feynman Studio · Tools", JOptionPane.PLAIN_MESSAGE, FeynIcons.of("tools", 32));
    }

    private JPopupMenu programMenu() {
        final JPopupMenu m = new JPopupMenu();
        for (FeynCode.Language l : LANGUAGES) {
            final JMenuItem it = new JMenuItem(shortTitle(l) + (l == FeynCode.Language.ROOT ? " macro" : " program") + "...   ·   "
                + baseName() + "." + l.extension, langIcon(l, 16));
            it.setToolTipText(l.note);
            it.addActionListener(e -> saveProgram(l));
            m.add(it);
        }
        m.addSeparator();
        m.add(item("New program with the studio... (language, name, folder)", "new", this::newProgramDialog));
        m.add(item("A program of mine...", "open", this::linkMine));
        return m;
    }

    private JPopupMenu runMenu() {
        final JPopupMenu m = new JPopupMenu();
        final List<FeynRun.Tool> tools = FeynRun.tools();
        for (FeynCode.Language l : LANGUAGES) {
            final FeynRun.Tool tool = toolOf(tools, l);
            final JMenuItem it = new JMenuItem("Run in " + shortTitle(l) + (tool != null && !tool.found() ? "   (not found)" : ""),
                langIcon(l, 16));
            it.setToolTipText(tool == null ? null : tool.found() ? tool.path() : tool.note());
            if (l == runLanguage) {
                it.setAccelerator(KeyStroke.getKeyStroke("control R"));
            }
            it.addActionListener(e -> run(l));
            m.add(it);
        }
        m.addSeparator();
        m.add(item("Run a program file...", "runprog", this::runFileDialog));
        m.add(item("Tools", "tools", this::showTools));
        return m;
    }

    private void newProgramDialog() {
        new FeynProgramDialog(this, null, null, embed, null).setVisible(true);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The File menu, as Creo's
    // ------------------------------------------------------------------------------------------------------------------

    /** Creo's File menu, under the green File tab. */
    private void fileMenu(JComponent tab) {
        CreoFileMenu.show(tab, fileItems(), "Recently Opened Files", recentItems(), this::openAny);
    }

    private static CreoFileMenu.Item cmd(String title, String icon, String note, String keys, Runnable r) {
        return CreoFileMenu.Item.command(title, FeynIcons.of(icon, 26), note, keys, r);
    }

    private static CreoFileMenu.Item menu(String title, String icon, String note, List<CreoFileMenu.Item> items) {
        return CreoFileMenu.Item.menu(title, FeynIcons.of(icon, 28), note, items);
    }

    /** The commands of the File menu: each its large icon, its name, its keys; those that hold more, a ▸. */
    List<CreoFileMenu.Item> fileItems() {
        final List<CreoFileMenu.Item> out = new ArrayList<>();
        out.add(menu("New", "new", "A diagram, a set, the diagrams of a process, a program", List.of(
            cmd("Diagram", "new", "A new diagram, empty, after this one", "Ctrl+N", this::newDiagram),
            cmd("Set of Diagrams", "gallery", "A new set of one empty diagram (Ctrl+Z gives the set shown back)", "", this::newSet),
            cmd("From a Process", "generate", "Every tree-level diagram of a process typed at the top right", "Enter", this::focusProcess),
            cmd("Every Template", "templates", "Every diagram of the templates: a catalogue to start from", "", this::allTemplates),
            cmd("Program with the Studio...", "program", "A program of C++, ROOT, Python or Julia written and one with the studio:"
                + " language, name, folder", "", this::newProgramDialog))));
        out.add(CreoFileMenu.Item.command("Open...", FeynIcons.of("open", 28), "Diagrams (.feyn), a program (C++, ROOT, Python,"
            + " Julia), events (HepMC3, HepMC2, Les Houches, HEPEVT)", "Ctrl+O", this::openDialog));
        out.add(CreoFileMenu.Item.command("Save", FeynIcons.of("save", 28), file != null ? "In " + file.getFileName()
            : code.linked() ? "In " + code.file().getFileName() : "Save As then", "Ctrl+S", this::save));
        out.add(menu("Save As", "saveas", "In a file of any kind", saveAsItems()));
        out.add(menu("Programs", "program", "The diagrams as a program of C++, ROOT, Python or Julia", programItems()));
        out.add(menu("Run", "runprog", "The program written, compiled and run; the PDF it draws shown", runItems()));
        out.add(menu("Events", "hepmc", "Events of HepMC3, HepMC2, Les Houches, HEPEVT: each event's hard process drawn",
            eventItems()));
        out.add(CreoFileMenu.Item.rule());
        out.add(menu("Send", "sendto", "Where the diagrams go", sendItems()));
        out.add(menu("Manage File", "folder", "Folders and the recent files", manageItems()));
        if (back != null) {
            out.add(CreoFileMenu.Item.command("Update " + backName, FeynIcons.of("graph", 28), "The diagrams given back to the cell"
                + " of the :snn graph", "", this::updateBack));
        }
        out.add(CreoFileMenu.Item.rule());
        out.add(CreoFileMenu.Item.command("Close", FeynIcons.of("close", 28), "Close the studio (what it holds is kept for the next"
            + " time)", "Ctrl+W", this::close));
        return out;
    }

    private List<CreoFileMenu.Item> saveAsItems() {
        final List<CreoFileMenu.Item> out = new ArrayList<>();
        out.add(cmd("Feynman Diagrams (.feyn)", "feyn", "The diagrams as text, the studio's own file; Sphere reads them back",
            "Ctrl+Shift+S", () -> saveAsKind("feyn", false)));
        for (FeynCode.Language l : LANGUAGES) {
            out.add(CreoFileMenu.Item.command(shortTitle(l) + (l == FeynCode.Language.ROOT ? " Macro" : " Program") + " (."
                + l.extension + ")", langIcon(l, 26), "One with the studio from then on (changed here, it follows): " + l.note, "",
                () -> saveAsKind(l.extension, false)));
        }
        out.add(CreoFileMenu.Item.rule());
        out.add(cmd("PDF (.pdf)", "pdf", "Every diagram, a page each, its fonts vectors", "", () -> saveAsKind("pdf", false)));
        out.add(cmd("Contact Sheet (.pdf)", "sheet", "Every diagram on A4 pages, several to a page, each with its words", "",
            () -> exportPdf(diagrams, true, baseName() + "_sheet")));
        out.add(cmd("SVG Picture (.svg)", "svg", "This diagram, for a web page or Inkscape", "", () -> saveAsKind("svg", false)));
        out.add(cmd("PNG Picture (.png)", "png", "This diagram, at 220 pixels a unit", "", () -> saveAsKind("png", false)));
        out.add(cmd("LaTeX TikZ (.tex)", "tikz", "Every diagram as a standalone document, a tikzpicture a page", "",
            () -> saveAsKind("tex", false)));
        out.add(CreoFileMenu.Item.rule());
        out.add(cmd("Save a Copy", "copy", "The diagrams in another file of any kind, the studio staying with its own", "",
            this::saveCopy));
        return out;
    }

    private List<CreoFileMenu.Item> programItems() {
        final List<CreoFileMenu.Item> out = new ArrayList<>();
        for (FeynCode.Language l : LANGUAGES) {
            out.add(CreoFileMenu.Item.command("Save the " + shortTitle(l) + (l == FeynCode.Language.ROOT ? " Macro..." : " Program..."),
                langIcon(l, 26), "A program drawing " + (allScope ? "every diagram" : "this diagram") + ", saved where you choose: "
                + l.note, "", () -> saveProgram(l)));
        }
        out.add(CreoFileMenu.Item.rule());
        out.add(cmd("New Program with the Studio...", "new", "Language, name, folder: a program written and one with the studio"
            + " (:scode)", "", this::newProgramDialog));
        out.add(cmd("A Program of Mine...", "open", "A program of your own made one with the studio: its block taken, or the"
            + " studio's put in", "", this::linkMine));
        if (code.linked()) {
            out.add(CreoFileMenu.Item.rule());
            out.add(CreoFileMenu.Item.command("Show " + code.file().getFileName(), CreoLook.icon("scode", 26), "SphereCoder on the"
                + " program, the caret on its block", "", code::showProgram));
            out.add(cmd("Write the Block Again", "redo", "The block written again from the studio, over what the hand changed there",
                "", () -> code.toCode(true)));
            out.add(cmd("Unlink", "close", "The program and the studio go their own ways (the program stays as it is)", "",
                code::unlink));
        }
        return out;
    }

    private List<CreoFileMenu.Item> runItems() {
        final List<CreoFileMenu.Item> out = new ArrayList<>();
        final List<FeynRun.Tool> tools = FeynRun.tools();
        final FeynCode.Language linked = code.linked() ? FeynRun.languageOf(code.file()) : null;
        for (FeynCode.Language l : LANGUAGES) {
            final FeynRun.Tool tool = toolOf(tools, l);
            final String with = tool == null ? "" : tool.found() ? "with " + tool.path() : "— " + tool.note();
            out.add(CreoFileMenu.Item.command("Run in " + shortTitle(l), langIcon(l, 26), (l == linked ? code.file().getFileName()
                + ", the program one with the studio, " : "The diagrams' program ") + (l == FeynCode.Language.CPP ? "compiled and " : "")
                + "run " + with + "; the PDF it draws opened in :spdf", l == runLanguage ? "Ctrl+R" : "", () -> run(l)));
        }
        out.add(CreoFileMenu.Item.rule());
        out.add(cmd("Run a Program File...", "runprog", "A program of your own (C++, ROOT, Python, Julia) run, the PDF it draws"
            + " shown", "", this::runFileDialog));
        out.add(cmd("Tools", "tools", "The compilers and interpreters found: settings.conf names them (GPP_DIR, PYTHON_EXEC,"
            + " JULIA_DIR, ROOT_DIR)", "", this::showTools));
        return out;
    }

    private List<CreoFileMenu.Item> eventItems() {
        final List<CreoFileMenu.Item> out = new ArrayList<>();
        out.add(cmd("Open Events...", "hepmc", "A file of events: HepMC3, HepMC2, Les Houches (MadGraph), HEPEVT, compressed or not;"
            + " each event's hard process drawn as its generator marks it", "Ctrl+Shift+O", this::openEventsDialog));
        final FeynEvents.Held h = FeynEvents.held();
        out.add(cmd("From :hepmc", "events", h == null ? "The events :hepmc holds (none now: ':hepmc read FILE' reads them)"
            : "The " + h.events().size() + " events :hepmc holds" + (h.source() == null ? "" : ", from " + h.source())
            + ": its current one drawn", "", () -> showHeld(-1, false)));
        if (events != null) {
            out.add(CreoFileMenu.Item.rule());
            out.add(cmd("Next Event", "next", "Event " + (eventAt + 1) + " of " + events.name(), "Alt+→", () -> stepEvent(1)));
            out.add(cmd("Previous Event", "prev", eventAt > events.first() ? "Event " + (eventAt - 1) + " of " + events.name()
                : "This is the first event", "Alt+←", () -> stepEvent(-1)));
            out.add(cmd("Go to Event...", "hepmc", "An event of " + events.name() + " by its number", "", this::goToEventDialog));
            out.add(cmd("Processes in the File", "particles", "The processes of its events, how many have each: one chosen, its"
                + " first event drawn or every diagram of it", "", this::eventProcesses));
            if (event != null && !event.toGenerate().isEmpty()) {
                out.add(cmd("Every Diagram of " + event.toGenerate(), "generate", "Every tree-level diagram of the event's process",
                    "F5", this::eventDiagrams));
            }
        }
        return out;
    }

    private List<CreoFileMenu.Item> sendItems() {
        return List.of(
            cmd("Send To...", "sendto", "Every place the diagrams go, to choose from: a PDF, a program, the :snn graph", "Ctrl+I",
                () -> sendTo(null)),
            CreoFileMenu.Item.rule(),
            cmd(":snn Graph", "graph", "A cell of the :snn graph drawing the diagrams at the end of a run", "", this::insertIntoGraph),
            CreoFileMenu.Item.command("SphereCoder", CreoLook.icon("scode", 26), "The " + shortTitle(runLanguage) + " program opened"
                + " in SphereCoder (:scode), one with the studio", "", () -> openProgram(runLanguage)),
            cmd("Plots", "plots", "This diagram in Sphere's Plots tab", "", this::toPlots),
            cmd("Picture to the Clipboard", "copy", "This diagram as a picture, to paste", "", this::copyPicture),
            cmd("TikZ to the Clipboard", "tikz", "This diagram's tikzpicture, to paste in a paper", "", this::copyTikz));
    }

    private List<CreoFileMenu.Item> manageItems() {
        return List.of(
            cmd("Show the Folder", "folder", "The folder of the last file: " + lastFolder(), "", this::showFolder),
            cmd("The Studio's Folder", "folder", folder() + ": the diagrams left last time, the programs run", "", () -> {
                try {
                    java.awt.Desktop.getDesktop().open(folder().toFile());
                } catch (IOException | RuntimeException e) {
                    say("The folder could not be shown: " + folder(), true);
                }
            }),
            cmd("Clear the Recent Files", "remove", "The list of the files opened lately emptied (the files stay)", "",
                this::clearRecent));
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The bottom: messages, .feyn, programs
    // ------------------------------------------------------------------------------------------------------------------

    private JComponent feynPanel() {
        feynText.applyTheme();
        feynText.setSyntax(new SyntaxHighlighter(feynText, LanguageSpec.NONE));
        feynText.setLanguage(LanguageSpec.NONE);
        feynText.getDocument().addDocumentListener(new DocumentListener() {
            private void typed() {
                if (!feynSetting) {
                    feynTyped = true;
                }
            }

            @Override
            public void insertUpdate(DocumentEvent e) {
                typed();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                typed();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
            }
        });
        feynText.getInputMap().put(KeyStroke.getKeyStroke("control ENTER"), "apply-feyn");
        feynText.getActionMap().put("apply-feyn", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                applyFeyn();
            }
        });
        final JScrollPane sp = new JScrollPane(feynText);
        sp.setBorder(BorderFactory.createEmptyBorder());
        final JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 1));
        bar.add(CreoRibbon.small("Apply", FeynIcons.of("check", 16), "The text read back into the diagrams (Ctrl+Enter)", this::applyFeyn));
        bar.add(CreoRibbon.small("Reload", FeynIcons.of("undo", 16), "The text written again from the diagrams", () -> {
            feynTyped = false;
            refreshFeynText();
        }));
        bar.add(CreoRibbon.small("Copy", FeynIcons.of("copy", 16), "The text in the clipboard", () -> Toolkit.getDefaultToolkit()
            .getSystemClipboard().setContents(new StringSelection(FeynDiagram.toText(diagrams)), null)));
        final JLabel note = new JLabel("   The diagrams as text: edit, then Apply (Ctrl+Enter).");
        note.setFont(CreoLook.ui(11f, false));
        note.putClientProperty("tone", "dim");
        bar.add(note);
        final JPanel p = new JPanel(new BorderLayout());
        p.add(bar, BorderLayout.NORTH);
        p.add(sp, BorderLayout.CENTER);
        p.putClientProperty("code", "feyn");
        return p;
    }

    private void applyFeyn() {
        try {
            final List<FeynDiagram> ds = FeynDiagram.parse(feynText.getText());
            if (ds.isEmpty()) {
                say("The text holds no diagram", true);
                return;
            }
            final int keep = index;
            feynTyped = false;
            replace(ds, "the .feyn text (" + ds.size() + " diagram" + (ds.size() == 1 ? "" : "s") + ")", true);
            showDiagram(Math.min(keep, diagrams.size() - 1));
        } catch (FeynDiagram.ParseException e) {
            say(".feyn, line " + e.line + ": " + e.getMessage(), true);
            try {
                final int start = feynText.getDocument().getDefaultRootElement().getElement(Math.max(0, e.line - 1)).getStartOffset();
                feynText.setCaretPosition(start);
                feynText.requestFocusInWindow();
            } catch (RuntimeException ignored) {
                // the line is not there
            }
        }
    }

    private JComponent codePanel(String key, LanguageSpec spec) {
        final CodeTextPane area = new CodeTextPane();
        area.applyTheme();
        area.setSyntax(new SyntaxHighlighter(area, spec));
        area.setLanguage(spec);
        area.setEditable(false);
        codeViews.put(key, area);
        final JScrollPane sp = new JScrollPane(area);
        sp.setBorder(BorderFactory.createEmptyBorder());
        final JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 1));
        if ("tikz".equals(key)) {
            bar.add(CreoRibbon.small("Save as...", FeynIcons.of("save", 16), "The TikZ document in a file", this::exportTikz));
            bar.add(CreoRibbon.small("Copy", FeynIcons.of("copy", 16), "The whole document in the clipboard", () -> Toolkit
                .getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(area.getText()), null)));
        } else {
            final FeynCode.Language lang = FeynCode.Language.valueOf(key);
            bar.add(CreoRibbon.small("Save as...", FeynIcons.of("save", 16), "The program in a file", () -> saveProgram(lang)));
            bar.add(CreoRibbon.small("SphereCoder", CreoLook.icon("scode", 16), "The program opened in SphereCoder, to run it",
                () -> openProgram(lang)));
            bar.add(CreoRibbon.small("Copy", FeynIcons.of("copy", 16), "The program in the clipboard", () -> copyProgram(lang)));
            final JLabel note = new JLabel("   " + lang.note);
            note.setFont(CreoLook.ui(11f, false));
            note.putClientProperty("tone", "dim");
            bar.add(note);
        }
        final JPanel p = new JPanel(new BorderLayout());
        p.add(bar, BorderLayout.NORTH);
        p.add(sp, BorderLayout.CENTER);
        p.putClientProperty("code", key);
        return p;
    }

    /** A message in the log (a problem in red). */
    void say(String text, boolean problem) {
        final StyledDocument doc = log.getStyledDocument();
        final SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setForeground(a, problem ? CreoLook.error() : CreoLook.text());
        try {
            doc.insertString(doc.getLength(), (doc.getLength() == 0 ? "" : "\n") + text, a);
        } catch (BadLocationException ignored) {
            // the log is the log's own
        }
        log.setCaretPosition(doc.getLength());
        if (problem && bottom.isVisible()) {
            bottom.setSelectedIndex(0);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Renderers
    // ------------------------------------------------------------------------------------------------------------------

    private FeynGeometry thumb(FeynDiagram d) {
        return thumbs.computeIfAbsent(d, k -> FeynGeometry.of(k, drawing()));
    }

    /** A diagram drawn small, on white, for a menu. */
    private static Icon thumbIcon(FeynDiagram d, int w, int h) {
        final BufferedImage img = new BufferedImage(w * 2, h * 2, BufferedImage.TYPE_INT_ARGB);
        final Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fill(new RoundRectangle2D.Double(0, 0, w * 2.0, h * 2.0, 8, 8));
        final FeynGeometry geo = FeynGeometry.of(d);
        FeynPainter.paint(g, geo, FeynPainter.fit(geo.bounds(), w * 2.0, h * 2.0, 6, Color.BLACK, Color.WHITE));
        g.dispose();
        return new ImageIcon(img.getScaledInstance(w, h, java.awt.Image.SCALE_SMOOTH));
    }

    /** A diagram of the gallery: its picture on its card, its number and its title under it. */
    private final class GalleryCell extends JComponent implements ListCellRenderer<FeynDiagram> {
        private static final long serialVersionUID = 1L;
        private transient FeynDiagram d;
        private int i;
        private boolean sel;

        GalleryCell() {
            setPreferredSize(new Dimension(180, 134));
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends FeynDiagram> list, FeynDiagram value, int idx, boolean isSelected,
                                                      boolean focus) {
            d = value;
            i = idx;
            sel = isSelected;
            return this;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            CreoLook.smooth(g);
            g.setColor(sel ? CreoLook.tint(CreoLook.preselected(), 0.16f) : CreoLook.panel());
            g.fillRect(0, 0, getWidth(), getHeight());
            final int w = getWidth() - 16;
            final int h = 92;
            g.setColor(Color.WHITE);
            g.fill(new RoundRectangle2D.Double(8, 6, w, h, 8, 8));
            g.setColor(sel ? CreoLook.preselected() : CreoLook.line());
            g.setStroke(new java.awt.BasicStroke(sel ? 2f : 1f));
            g.draw(new RoundRectangle2D.Double(8, 6, w, h, 8, 8));
            if (d != null && !d.vertices.isEmpty()) {
                final FeynGeometry geo = thumb(d);
                final Graphics2D k = (Graphics2D) g.create();
                k.translate(8, 6);
                k.clipRect(0, 0, w, h);
                FeynPainter.paint(k, geo, FeynPainter.fit(geo.bounds(), w, h, 7, Color.BLACK, Color.WHITE));
                k.dispose();
            }
            g.setColor(CreoLook.text());
            g.setFont(CreoLook.ui(11.5f, true));
            final String t = (i + 1) + " · " + (d == null ? "" : !d.title.isBlank() ? FeynMarkup.toPlain(d.title)
                : d.process.isBlank() ? "Diagram" : d.process);
            CreoLook.drawString(g, clip(g, t, getWidth() - 16), 10, 114);
            if (d != null) {
                final String info = d.info.containsKey("orders") ? d.info.get("orders") : d.note;
                if (info != null && !info.isBlank()) {
                    g.setFont(CreoLook.ui(10.5f, false));
                    g.setColor(CreoLook.dim());
                    CreoLook.drawString(g, clip(g, FeynMarkup.toPlain(info), getWidth() - 16), 10, 128);
                }
            }
            g.dispose();
        }
    }

    private static String clip(Graphics2D g, String s, int w) {
        if (CreoLook.width(g, s) <= w) {
            return s;
        }
        String t = s;
        while (t.length() > 1 && CreoLook.width(g, t + "…") > w) {
            t = t.substring(0, t.length() - 1);
        }
        return t + "…";
    }

    private final class TreeRenderer extends DefaultTreeCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getTreeCellRendererComponent(JTree t, Object value, boolean selected, boolean expanded, boolean leaf, int row,
                                                      boolean focus) {
            super.getTreeCellRendererComponent(t, value, selected, expanded, leaf, row, focus);
            setBackgroundNonSelectionColor(CreoLook.panel());
            setBackgroundSelectionColor(CreoLook.tint(CreoLook.selected(), 0.30f));
            setBorderSelectionColor(CreoLook.selected());
            setTextNonSelectionColor(CreoLook.text());
            setTextSelectionColor(CreoLook.text());
            setFont(CreoLook.ui(12f, false));
            setText(CreoLook.label(getText(), getFont()));
            if (value instanceof DefaultMutableTreeNode n && n.getUserObject() instanceof Node k) {
                final FeynDiagram d = current();
                setIcon(switch (k.kind()) {
                    case "diagram" -> FeynIcons.of("logo", 16);
                    case "process" -> FeynIcons.of("generate", 16);
                    case "vertices" -> FeynIcons.of("vertex", 16);
                    case "vertex" -> FeynIcons.marker(d.vertex(k.id()) == null ? "none" : d.vertex(k.id()).marker, 16);
                    case "lines" -> FeynIcons.style(Style.FERMION, 16);
                    case "line" -> FeynIcons.style(d.line(k.id()) == null ? Style.PLAIN : d.line(k.id()).style, 16);
                    default -> null;
                });
            }
            return this;
        }
    }

    private static final class ItemRenderer extends JLabel implements ListCellRenderer<FeynCheck.Item> {
        private static final long serialVersionUID = 1L;

        ItemRenderer() {
            setOpaque(true);
            setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 6));
            setVerticalTextPosition(SwingConstants.TOP);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends FeynCheck.Item> list, FeynCheck.Item it, int idx, boolean sel,
                                                      boolean focus) {
            final int w = Math.max(160, list.getWidth() - 50);
            setFont(CreoLook.ui(11.5f, false));
            setText(CreoLook.symbols("<html><div style='width:" + w + "px'>" + esc(it.text()) + "</div></html>", getFont()));
            final Color c = switch (it.level()) {
                case "error" -> CreoLook.error();
                case "warn" -> new Color(0xE0A100);
                case "ok" -> CreoLook.good();
                default -> CreoLook.accent();
            };
            setIcon(CreoLook.icon(14, g -> {
                g.setColor(c);
                g.fillOval(4, 4, 24, 24);
                g.setColor(Color.WHITE);
                g.setFont(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, 20));
                final String s = "ok".equals(it.level()) ? "✓" : "info".equals(it.level()) ? "i" : "!";
                g.drawString(s, 16 - g.getFontMetrics().stringWidth(s) / 2f, 23);
            }));
            setBackground(sel ? CreoLook.tint(CreoLook.selected(), 0.25f) : CreoLook.panel());
            setForeground(CreoLook.text());
            return this;
        }
    }

    /** A particle's name in the list of a line's particle: its symbol and what it is. */
    private static final class ParticleRenderer extends javax.swing.DefaultListCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int idx, boolean sel, boolean focus) {
            super.getListCellRendererComponent(list, value, idx, sel, focus);
            final FeynSM.Particle p = FeynSM.particle(String.valueOf(value));
            if (p != null) {
                setText(p.name() + "   " + FeynMarkup.toPlain(p.tex()) + " · " + p.title());
                setIcon(FeynIcons.flat(p.style(), p.isAnti(), 16));
            } else {
                setText(value == null || String.valueOf(value).isEmpty() ? "(none)" : String.valueOf(value));
                setIcon(null);
            }
            return this;
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Keys, theme, closing
    // ------------------------------------------------------------------------------------------------------------------

    private void keys() {
        final JRootPane rp = getRootPane();
        bind(rp, "control Z", "undo", this::undo);
        bind(rp, "control Y", "redo", this::redo);
        bind(rp, "control S", "save", this::save);
        bind(rp, "control shift S", "saveas", this::saveAs);
        bind(rp, "control O", "open", this::openDialog);
        bind(rp, "control shift O", "events", this::openEventsDialog);
        bind(rp, "control R", "run", () -> run(null));
        bind(rp, "alt RIGHT", "event-next", () -> stepEvent(1));
        bind(rp, "alt LEFT", "event-previous", () -> stepEvent(-1));
        bind(rp, "alt F", "file-menu", () -> {
            final JComponent t = ribbon.fileTab();
            if (t != null && t.isShowing()) {
                ribbon.select("file");
                fileMenu(t);
            }
        });
        bind(rp, "control N", "new", this::newDiagram);
        bind(rp, "control D", "duplicate", this::duplicate);
        bind(rp, "control E", "pdf", this::exportPdf);
        bind(rp, "control I", "sendto", () -> sendTo(null));
        bind(rp, "control L", "layout", this::autoLayout);
        bind(rp, "control W", "close", this::close);
        bind(rp, "F5", "generate", this::generate);
        bind(rp, "PAGE_DOWN", "next", () -> step(1));
        bind(rp, "PAGE_UP", "previous", () -> step(-1));
    }

    private static void bind(JRootPane rp, String key, String name, Runnable r) {
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(key), name);
        rp.getActionMap().put(name, new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        });
    }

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

    private void restyle() {
        CreoRibbon.restyle(getContentPane(), null);
        ribbon.restyle();
        tree.setBackground(CreoLook.panel());
        gallery.setBackground(CreoLook.panel());
        checkList.setBackground(CreoLook.panel());
        properties.setBackground(CreoLook.panel());
        propScroll.getViewport().setBackground(CreoLook.panel());
        log.setBackground(CreoLook.panel());
        log.setForeground(CreoLook.text());
        log.setCaretColor(CreoLook.text());
        status.setForeground(CreoLook.text());
        statusRight.setForeground(CreoLook.dim());
        feynText.applyTheme();
        for (CodeTextPane a : codeViews.values()) {
            a.applyTheme();
        }
        thumbs.clear();
        canvas.repaint();
        repaint();
    }

    private void close() {
        if (dirty && file != null) {
            final int a = JOptionPane.showConfirmDialog(this, "Save the changes to " + file.getFileName() + "?", "Feynman Studio",
                JOptionPane.YES_NO_CANCEL_OPTION);
            if (a == JOptionPane.CANCEL_OPTION || a == JOptionPane.CLOSED_OPTION) {
                return;
            }
            if (a == JOptionPane.YES_OPTION) {
                save();
            }
        }
        if (dirty && back != null) {
            final int a = JOptionPane.showConfirmDialog(this, "Give the diagrams back to " + backName + " first?", "Feynman Studio",
                JOptionPane.YES_NO_CANCEL_OPTION);
            if (a == JOptionPane.CANCEL_OPTION || a == JOptionPane.CLOSED_OPTION) {
                return;
            }
            if (a == JOptionPane.YES_OPTION) {
                updateBack();
            }
        }
        autosave();
        code.close();
        final EventSource src = events;
        events = null;
        if (src != null) {
            final Thread t = new Thread(src::close, "feynman-events-close");    // after a read under way
            t.setDaemon(true);
            t.start();
        }
        previewTimer.stop();
        worker.shutdownNow();
        UIManager.getDefaults().removePropertyChangeListener(themeListener);
        if (current == this) {
            current = null;
        }
        dispose();
    }
}
