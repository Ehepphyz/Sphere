package com.sphere.core.commands.components.g4editor;

import com.sphere.core.commands.components.editor.CodeTab;
import com.sphere.core.commands.components.editor.EditorDiagnostic;
import com.sphere.core.commands.components.editor.KnowledgeBase;
import com.sphere.core.geant4.CodeAdvisor;
import com.sphere.core.geant4.CppExport;
import com.sphere.core.geant4.CppGeometry;
import com.sphere.core.geant4.CppInsert;
import com.sphere.core.geant4.Dimensions;
import com.sphere.core.geant4.Gdml;
import com.sphere.core.geant4.Geometry;
import com.sphere.core.geant4.GeometryFiles;
import com.sphere.core.geant4.LogicalVolume;
import com.sphere.core.geant4.Material;
import com.sphere.core.geant4.Overlaps;
import com.sphere.core.geant4.PhysicalVolume;
import com.sphere.core.geant4.Script;
import com.sphere.core.geant4.Solid;
import com.sphere.core.geant4.Templates;
import com.sphere.core.geant4.UiCommands;
import com.sphere.core.geant4.Units;
import com.sphere.core.geant4.Vec3;
import com.sphere.core.geantbackend.Geant4AppBuilder;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.Document;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * :g4code -- a Geant4 application written in C++, in three columns.
 *
 * Left, the project: its files, the volumes the code builds, and Geant4's
 * API (3400 classes of Geant4 master with their documentation). In the
 * middle, the code, in SphereCoder's editor with Geant4 completion and hover.
 * Right, the detector in G4editor's 3D view.
 *
 * The drawing is the code's: as it is typed, DetectorConstruction::Construct()
 * is run by CppGeometry and the geometry it builds is drawn, its overlaps
 * checked as Geant4's CheckOverlaps would and marked on the G4PVPlacement
 * lines; what the reading cannot know is marked too. A volume clicked in 3D
 * shows the line that placed it; the caret on such a line selects it in 3D;
 * a volume moved or turned with the mouse has its G4PVPlacement's position
 * and rotation rewritten in the code. A volume drawn in 3D, or brought from
 * G4editor, is written into the code with all that was given to it (solid
 * and its expressions, material, color, visibility, wireframe, rotation,
 * mirror, copy number, what it holds); a characteristic changed in the
 * properties is written where the code gives it. When a
 * Geant4 is installed, the application compiles and runs from here, the
 * compiler's errors marked in the code.
 */
public final class G4CodeFrame extends JFrame {

    private static final long serialVersionUID = 1L;
    private static G4CodeFrame shared;

    private final transient Function<String, String> settings;
    private final transient EditorModel model = new EditorModel(Geometry.blank());
    private final Viewport vp;
    private final ModelTree volumes;
    private final ApiBrowser api;
    /** Creo's navigator, as G4editor's: the project, the volumes, Geant4's API, its UI commands. */
    private final SphereCreo.Navigator left = new SphereCreo.Navigator();
    /** G4editor's ribbon and dashboard: one look for both tools. */
    private SphereCreo.Ribbon ribbon;
    private SphereCreo.Dashboard dashboard;
    /** The classic menus, not shown: the File tab's menu, the command search's index. */
    private javax.swing.JMenuBar menuBar;
    private javax.swing.JMenu fileMenu;
    /** Physics Live on the detector the code builds, for the beam the application shoots. */
    private final transient SphereLive physics;
    /** What the template gallery chose for a new project: its parameters and beam go into the C++. */
    private transient TemplateGallery.Choice galleryChoice;
    /** The gun as the code (and Physics Live's last aim) set it: put back on each new reading. */
    private transient Map<String, String> codeGun = new LinkedHashMap<>();
    private final JTabbedPane editors = new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);
    private final JTabbedPane rightTabs = new JTabbedPane();
    private final transient List<CodeTab> tabs = new ArrayList<>();
    private final ProjectTree projectTree = new ProjectTree(new ProjectHost());
    private final DefaultListModel<Problem> problems = new DefaultListModel<>();
    private final JList<Problem> problemList = new JList<>(problems);
    private final JTextArea console = new JTextArea();
    private final JEditorPane inspector = new JEditorPane();
    private final JLabel status = new JLabel(" ");
    private final JLabel reading = new JLabel(" ");
    private final javax.swing.JCheckBox live = new javax.swing.JCheckBox("Live 3D", true);
    private final transient List<JToggleButton> toolButtons = new ArrayList<>();
    private final Timer reparse = new Timer(350, e -> reparse());
    private final transient ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "g4code-reader");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong generation = new AtomicLong();
    /** Findings by file: the code reading's and overlaps (live), the compiler's (last build). */
    private final transient Map<Path, List<EditorDiagnostic>> liveFindings = new HashMap<>();
    private final transient Map<Path, List<EditorDiagnostic>> buildFindings = new HashMap<>();
    private final transient List<Problem> buildProblems = new ArrayList<>();
    private final transient List<Problem> overlapProblems = new ArrayList<>();
    /** Where each placement stood when the code drew it: a drag that moves one is written back. */
    private final transient Map<PhysicalVolume, Vec3> drawnPositions = new IdentityHashMap<>();
    private final transient Map<PhysicalVolume, Vec3> drawnRotations = new IdentityHashMap<>();
    /** The volumes the code made at the last reading, and their characteristics then: what changed is written back. */
    private final transient Set<LogicalVolume> drawnVolumes = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private final transient Map<LogicalVolume, Look> drawnLooks = new IdentityHashMap<>();
    private final transient Map<Solid, Map<String, String>> drawnParams = new IdentityHashMap<>();
    /** The texts the last reading read: the offsets it gave are theirs. */
    private transient Map<Path, String> readTexts = Map.of();
    /** The sources as the last reading took them: the assistant and the values read them again. */
    private transient List<CppGeometry.Source> readSources = List.of();
    private final JComboBox<String> materialBox = new JComboBox<>();
    /** G4editor's console on the detector the code builds: the properties, the assistant's fixes and Ask use it. */
    private transient Script script;
    private final CodeAssistant assistant = new CodeAssistant(new AssistantHost());
    private final transient List<Problem> assistantProblems = new ArrayList<>();
    /** What each line of each file computes and builds, as the last reading saw it: shown past the line's end. */
    private transient Map<Path, Map<Integer, String>> inlays = Map.of();
    private final javax.swing.JCheckBox values = new javax.swing.JCheckBox("Values", true);
    private final javax.swing.JTextField ask = new javax.swing.JTextField();
    private final transient List<String> asked = new ArrayList<>();
    private int askedAt;
    /**
     * Set while a console line runs (Ask, a fix of the assistant): its commands (a box, then its copies) are one
     * change of the code, written once at its end. Written one by one, the second would be placed by the text
     * the last reading read, which the first has already changed.
     */
    private boolean batching, batched;

    /** How a volume is made and drawn, as the properties change it. */
    private record Look(String material, int color, boolean visible, boolean wireframe, String sensitive) {
        static Look of(LogicalVolume lv) {
            return new Look(lv.material(), lv.color(), lv.visible(), lv.wireframe(), lv.sensitive());
        }
    }
    private transient CppGeometry.Result last;
    private transient Path project;
    private boolean adopting, syncing, fitted;
    /** A drawing made with no application open has been offered as C++ once: it is not asked again. */
    private boolean drawingOffered;
    private int caretLine = -1;

    /** A finding of the problems list; the assistant's carry their fix. */
    record Problem(Path file, int line, Geometry.Severity severity, String message, String source,
                   CodeAdvisor.Finding finding) {

        Problem(Path file, int line, Geometry.Severity severity, String message, String source) {
            this(file, line, severity, message, source, null);
        }

        @Override
        public String toString() {
            return (file == null ? "" : file.getFileName() + (line > 0 ? ":" + line : "") + "  ") + message;
        }
    }

    // ==================================================================
    // Window
    // ==================================================================

    public G4CodeFrame(Path target, Function<String, String> settings) {
        super("G4code");
        this.settings = settings == null ? k -> null : settings;
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setSize(1680, 980);
        setLocationRelativeTo(null);

        vp = new Viewport(model);
        vp.darkTheme = isDark();
        physics = new SphereLive(model, vp);
        vp.live = physics;
        volumes = new ModelTree(model);
        api = new ApiBrowser(this::insertAtCaret);
        reparse.setRepeats(false);

        // Left: the project, in Creo's navigator as G4editor's
        left.page("Project", Icons.tree(16), projectTree)
            .page("Volumes", Icons.box(16, new Color(0x8AA4C8)), volumes)
            .page("Geant4 API", Icons.geant4(16), api)
            .page("UI commands", Icons.console(16), uiCommandsPanel());
        left.show(0);

        // Middle: the code, and what is wrong with it
        problemList.setCellRenderer(new ProblemRenderer());
        problemList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && problemList.getSelectedValue() != null) {
                    final Problem p = problemList.getSelectedValue();
                    if (p.file() != null) {
                        reveal(p.file(), Math.max(1, p.line()));
                    }
                }
            }
        });
        editors.addChangeListener(e -> {
            caretLine = -1;
            final CodeTab t = current();
            if (t != null && t.getFile() != null && isGdml(t.getFile().toPath()) && project == null) {
                schedule();
            }
        });
        final JPanel problemsPanel = new JPanel(new BorderLayout());
        final JLabel problemsTitle = new JLabel(" Problems: what the code reading, the overlap check and the compiler found"
            + " (double-click to go)");
        problemsTitle.setFont(problemsTitle.getFont().deriveFont(Font.BOLD, 11f));
        problemsPanel.add(problemsTitle, BorderLayout.NORTH);
        problemsPanel.add(new JScrollPane(problemList), BorderLayout.CENTER);
        final JSplitPane middle = new JSplitPane(JSplitPane.VERTICAL_SPLIT, editors, problemsPanel);
        middle.setResizeWeight(0.8);
        problemList.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                problemMenu(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                problemMenu(e);
            }
        });

        // Right: the detector
        inspector.setEditable(false);
        inspector.setContentType("text/html");
        inspector.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        inspector.addHyperlinkListener(e -> {
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED && e.getDescription() != null
                && e.getDescription().startsWith("goto:")) {
                final String[] f = e.getDescription().substring(5).split("\\|");
                reveal(Path.of(f[0]), Integer.parseInt(f[1]));
            } else if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED && e.getDescription() != null
                && e.getDescription().startsWith("class:")) {
                left.show("Geant4 API");
                api.showClass(e.getDescription().substring(6));
            }
        });
        console.setEditable(false);
        console.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        rightTabs.addTab("Inspector", new JScrollPane(inspector));
        rightTabs.addTab("Assistant", assistant);
        // the characteristics of the selection: each change is written into the code
        script = new Script(model.geometry, new Script.Host() {
            public void print(String text) {
                say(text);
            }

            public void error(String text) {
                say(text);
            }

            public String lengthUnit() {
                return model.lengthUnit;
            }

            public String material() {
                return model.material;
            }

            public void edit(String label, Runnable change) {
                model.edit(label, change);
            }

            public void select(List<PhysicalVolume> pvs) {
                model.selectAll(pvs);
            }

            /** The window's part of the console: the view, the overlap check, the code's undo. */
            public boolean command(String name, List<String> args) {
                switch (name) {
                    case "check" -> overlaps(args.isEmpty() ? 2000 : Integer.parseInt(args.get(0)));
                    case "fit" -> vp.fitAll(true);
                    case "view" -> vp.setView(args.isEmpty() ? "iso" : args.get(0), true);
                    case "undo", "redo" -> {
                        final CodeTab t = current();
                        if (t != null) {
                            if (name.equals("undo")) {
                                t.undo();
                            } else {
                                t.redo();
                            }
                        }
                    }
                    default -> {
                        return false;
                    }
                }
                return true;
            }
        });
        rightTabs.addTab("Properties", new PropertySheet(model, script));
        rightTabs.addTab("Console", new JScrollPane(console));
        // Physics Live, as in G4editor, on the detector the code builds and the beam the application shoots; its
        // goals turn the code's constants, its beam is written into the generator and the run macro
        rightTabs.addTab("Physics Live", Icons.shower(14), physics.panel);
        physics.showPanel = () -> rightTabs.setSelectedComponent(physics.panel);
        physics.beamWriter = this::writeGun;
        physics.levers = new CodeKnobs();
        physics.setCheckInGeant4(null);
        physics.panel.variablesChanged();
        final JPanel view = new JPanel(new BorderLayout());
        view.add(vp, BorderLayout.CENTER);
        view.add(askBar(), BorderLayout.SOUTH);
        final JSplitPane right = new JSplitPane(JSplitPane.VERTICAL_SPLIT, view, rightTabs);
        right.setResizeWeight(0.66);

        final JSplitPane centerRight = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, middle, right);
        centerRight.setResizeWeight(0.55);
        final JSplitPane main = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, centerRight);
        main.setDividerLocation(330);
        // Without a minimum of their own, Swing takes a component's current size as its minimum (the 3D view has
        // no layout): the dividers would not move. Every column may shrink, and fold away with the divider's arrows.
        for (JComponent c : new JComponent[] {left, middle, right, centerRight, vp, view, rightTabs, editors, problemsPanel}) {
            c.setMinimumSize(new java.awt.Dimension(60, 40));
        }
        for (JSplitPane sp : new JSplitPane[] {main, centerRight, middle, right}) {
            sp.setOneTouchExpandable(true);
            sp.setContinuousLayout(true);
        }

        // G4editor's frame: Creo's ribbon above, the message area below
        final JPanel statusBar = new SphereCreo.StatusBar(status, reading);
        setupControls();
        menuBar = menus();
        ribbon = ribbon();
        dashboard = new SphereCreo.Dashboard(vp, G4EditorFrame::toolIcon);
        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(ribbon, BorderLayout.NORTH);
        getContentPane().add(main, BorderLayout.CENTER);
        getContentPane().add(statusBar, BorderLayout.SOUTH);
        getContentPane().setBackground(SphereCreo.palette().window());
        keys();
        // the tool at work: its button lit, its dashboard in the ribbon (OK, Cancel), as in G4editor
        vp.setToolListener(t -> {
            final int i = TOOL_NAMES.indexOf(G4EditorFrame.toolName(t));
            for (int k = 0; k < toolButtons.size(); k++) {
                toolButtons.get(k).setSelected(k == Math.max(0, i));
            }
            if (t == null) {
                ribbon.hideContext();
            } else {
                ribbon.showContext(t.name(), dashboard);
            }
            ribbon.repaint();
        });
        physics.setOn(SphereLive.preferred());
        vp.physicsToggle = this::togglePhysics;

        vp.setStatusSink(s -> status.setText(s));
        vp.setHoverSink(in -> status.setText(Viewport.describe(model.geometry, in)));
        vp.setShortcuts(this::shortcut);
        vp.setContextMenuHandler(e -> volumeMenu(e, vp, model.primary(), null));
        volumes.setMenu((e, n) -> volumeMenu(e, volumes.tree(), n.pv(), n.lv()));
        model.addListener(new EditorModel.Listener() {
            public void selectionChanged() {
                inspect();
                if (!syncing && !adopting) {
                    revealSelection();
                }
            }

            public void documentChanged(Geometry.Change c) {
                if (!adopting && c == Geometry.Change.ALL) {
                    if (batching) {
                        batched = true;
                    } else {
                        writeBack();
                    }
                }
            }
        });
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (confirmClose()) {
                    for (CodeTab t : tabs) {
                        t.dispose();
                    }
                    worker.shutdownNow();
                    dispose();
                    if (shared == G4CodeFrame.this) {
                        shared = null;
                    }
                }
            }
        });
        try {
            com.sphere.utils.IconManager.applyAppIcon(this);
        } catch (Throwable ignored) {
            // standalone, outside Sphere
        }
        // Geant4's API for completion and hover, read once off the event thread
        final Thread preload = new Thread(KnowledgeBase::loadGeant4, "g4code-api");
        preload.setDaemon(true);
        preload.start();

        SwingUtilities.invokeLater(() -> {
            centerRight.setDividerLocation(0.52);
            right.setDividerLocation(0.64);
        });
        openTarget(target);
    }

    /** Opens a project folder or a file in the shared window, raising it when it exists. */
    public static G4CodeFrame show(Path target, Function<String, String> settings) {
        if (shared == null || !shared.isDisplayable()) {
            shared = new G4CodeFrame(target, settings);
            shared.setVisible(true);
            return shared;
        }
        if (target != null) {
            shared.openTarget(target);
        }
        shared.setVisible(true);
        shared.toFront();
        return shared;
    }

    private static boolean isDark() {
        final Color c = UIManager.getColor("Panel.background");
        return c != null && (c.getRed() + c.getGreen() + c.getBlue()) / 3 < 110;
    }

    private void openTarget(Path target) {
        if (target == null) {
            say("G4code: a Geant4 application in C++, its detector drawn as the code is typed.\n"
                + "  New project (Ctrl+Shift+N) writes one from a template, from what is drawn here, or from a GDML\n"
                + "  design turned into C++; Open (Ctrl+O) takes a folder holding a DetectorConstruction (Geant4's\n"
                + "  examples B1..B5 open as they are). Draw in 3D first and the drawing is offered as the C++.");
            setTitle("G4code");
            return;
        }
        if (Files.isDirectory(target)) {
            openProject(target);
        } else if (Files.isRegularFile(target)) {
            final Path folder = projectOf(target);
            if (folder != null && !folder.equals(project)) {
                openProject(folder);
            }
            open(target);
            if (folder == null && isGdml(target)) {
                schedule();
            }
        }
    }

    /** The application folder holding a file: the one with CMakeLists.txt or src/ and include/. */
    private static Path projectOf(Path file) {
        for (Path d = file.toAbsolutePath().getParent(); d != null; d = d.getParent()) {
            if (Files.isRegularFile(d.resolve("CMakeLists.txt")) || (Files.isDirectory(d.resolve("src"))
                && Files.isDirectory(d.resolve("include")))) {
                return d;
            }
            if (d.getNameCount() < 2) {
                break;
            }
        }
        return null;
    }

    private void openProject(Path folder) {
        project = folder.toAbsolutePath().normalize();
        setTitle("G4code - " + project.getFileName());
        projectTree.setRoot(project);
        fitted = false;
        // the detector first: the file to look at is the one that builds it
        Path detector = null;
        for (CppGeometry.Source s : CppGeometry.sourcesOf(project)) {
            final String n = s.path().getFileName().toString();
            if (n.endsWith(".cc") && s.text().contains("::Construct()") && s.text().contains("G4VPhysicalVolume")) {
                detector = s.path();
                break;
            }
        }
        if (detector != null) {
            open(detector);
        }
        say("Project " + project);
        schedule();
    }

    // ==================================================================
    // Toolbar and keys
    // ==================================================================

    /** The tools, by the name G4editor gives them: their buttons are kept in this order (the keys use it). */
    private static final List<String> TOOL_NAMES = List.of("select", "move", "rotate", "box", "tube", "sphere", "cone", "torus",
        "extrude", "revolve");

    /** The material of the volumes drawn next, the live drawing and the values past the lines. */
    private void setupControls() {
        materialBox.setEditable(true);
        for (String m : List.of("G4_Al", "G4_Si", "G4_Pb", "G4_Fe", "G4_Cu", "G4_W", "G4_AIR", "G4_Galactic", "G4_WATER",
            "G4_PLASTIC_SC_VINYLTOLUENE", "G4_PbWO4", "G4_BGO", "G4_CESIUM_IODIDE", "G4_lAr", "G4_CONCRETE",
            "G4_STAINLESS-STEEL", "G4_KAPTON")) {
            materialBox.addItem(m);
        }
        materialBox.setSelectedItem(model.material);
        materialBox.setToolTipText("Material of the volumes drawn next: a NIST name, a material the code defines, or a"
            + " common name (lead, water, scintillator)");
        materialBox.addActionListener(e -> {
            final String v = String.valueOf(materialBox.getSelectedItem()).trim();
            final String m = model.geometry.materials().material(v) != null ? v : com.sphere.core.geant4.Intent.material(v);
            if (m != null) {
                model.material = m;
                if (!m.equals(v)) {
                    materialBox.setSelectedItem(m);
                }
            } else {
                say("unknown material " + v + ": a NIST name (G4_...) or one the code defines");
            }
        });
        live.setToolTipText("Checked: the detector is drawn again as the code is typed. Unchecked: F6 draws it");
        live.addActionListener(e -> {
            if (live.isSelected()) {
                say("Live 3D on: the drawing follows the code as it is typed");
                schedule();
            } else {
                say("Live 3D off: the drawing stays as it is; F6 draws the code again");
            }
        });
        values.setToolTipText("Checked: past the end of each line, what it computes (10 runs of z: -67.5 ... 67.5 mm,"
            + " with its unit told by reading the code twice), what it builds (sizes, materials, masses, positions), and"
            + " what the beam does there (radiation lengths crossed, share of the energy left)");
        values.addActionListener(e -> tabs.forEach(this::applyFindings));
        // the tools' toggles, not shown: the ribbon's buttons click them, the keys pick them by their order
        final Color c = new Color(0x8AA4C8);
        final String into = ": written into the code, in the volume it is drawn in";
        tool(Icons.select(20), "Select (Esc): a click shows the line that placed the volume", () -> null);
        tool(Icons.move(20), "Move the selection (M): drag the gizmo, the position is rewritten in the code",
            () -> new Tools.MoveTool(vp, false));
        tool(Icons.rotate(20), "Turn the selection (R): drag a ring, the rotation is rewritten in the code",
            () -> new Tools.MoveTool(vp, true));
        tool(Icons.box(20, c), "Draw a box, G4Box (B): corner, opposite corner, height" + into, () -> new Tools.BoxTool(vp));
        tool(Icons.tube(20, c), "Draw a tube, G4Tubs (T): center, radius, length" + into, () -> new Tools.TubeTool(vp));
        tool(Icons.sphere(20, c), "Draw a sphere, G4Orb / G4Sphere (S): center, radius" + into, () -> new Tools.SphereTool(vp));
        tool(Icons.cone(20, c), "Draw a cone, G4Cons (C): center, radius, height, top radius" + into, () -> new Tools.ConeTool(vp));
        tool(Icons.torus(20, c), "Draw a torus, G4Torus: center, ring radius, tube radius" + into, () -> new Tools.TorusTool(vp));
        tool(Icons.extrude(20, c), "Draw an extrusion, G4ExtrudedSolid (P): outline, thickness" + into,
            () -> new Tools.PolygonTool(vp, false));
        tool(Icons.revolve(20, c), "Draw a revolution, G4GenericPolycone (V): (r, z) profile" + into,
            () -> new Tools.PolygonTool(vp, true));
    }

    /** A ribbon button that picks a tool: it clicks the tool's toggle, and is lit while the tool is at work. */
    private SphereCreo.Button toolButton(String name, SphereCreo.Size size, javax.swing.Icon icon, String label) {
        final JToggleButton t = toolButtons.get(TOOL_NAMES.indexOf(name));
        return new SphereCreo.Button(size, icon, label, t.getToolTipText(), t::doClick).on(t::isSelected);
    }

    private static SphereCreo.Button large(javax.swing.Icon icon, String label, String tip, Runnable r) {
        return new SphereCreo.Button(SphereCreo.Size.LARGE, icon, label, tip, r);
    }

    private static SphereCreo.Button small(javax.swing.Icon icon, String label, String tip, Runnable r) {
        return new SphereCreo.Button(SphereCreo.Size.SMALL, icon, label, tip, r);
    }

    /** A small button lit while an option is on: a check box of the window, clicked. */
    private static SphereCreo.Button toggle(javax.swing.Icon icon, String label, javax.swing.JCheckBox box) {
        return small(icon, label, box.getToolTipText(), box::doClick).on(box::isSelected);
    }

    /**
     * G4editor's ribbon (PTC Creo's), for the code: Code (the project, writing, building), Model (the tools that
     * draw into the code), Analysis (Physics Live, goals, overlaps, the assistant), Applications (Geant4, GDML,
     * G4editor), View.
     */
    private SphereCreo.Ribbon ribbon() {
        final SphereCreo.Ribbon r = new SphereCreo.Ribbon(() -> (project == null ? "no project" : project.getFileName()
            + "  (Active)") + "  -  G4code");
        r.onFile((c, box) -> fileMenu.getPopupMenu().show(c, box.x, box.y + box.height));
        final SphereCreo.Size L = SphereCreo.Size.LARGE, S = SphereCreo.Size.SMALL, I = SphereCreo.Size.ICON;
        final Color c = new Color(0x8AA4C8);

        // Quick access, as G4editor's
        r.quick(new SphereCreo.Button(I, Icons.file(16, "new"), "New", "New project (Ctrl+Shift+N)", this::newProject));
        r.quick(new SphereCreo.Button(I, Icons.file(16, "open"), "Open", "Open a project folder or a file (Ctrl+O)",
            this::openDialog));
        r.quick(new SphereCreo.Button(I, Icons.file(16, "save"), "Save", "Save the file (Ctrl+S)", this::saveCurrent));
        r.quick(new SphereCreo.Button(I, Icons.undo(16, false), "Undo", "Undo in the file (Ctrl+Z)", () -> {
            if (current() != null) {
                current().undo();
            }
        }));
        r.quick(new SphereCreo.Button(I, Icons.undo(16, true), "Redo", "Redo in the file (Ctrl+Y)", () -> {
            if (current() != null) {
                current().redo();
            }
        }));
        r.quick(new SphereCreo.Button(I, Icons.zoom(16, 0), "Find", "Find any command (Ctrl+Shift+P)",
            () -> ActionPalette.show(this, menuBar)));
        r.quick(new SphereCreo.Button(I, Icons.shower(16), "Physics Live", "Physics Live over the 3D view, on or off (L)",
            this::togglePhysics).on(physics::isOn));

        // Code: the project, writing, building
        final JPanel code = r.tab("Code");
        code.add(new SphereCreo.Group("Project")
            .add(large(Icons.file(32, "new"), "New project", "A Geant4 application in C++ from a template, the detector"
                + " drawn here or a GDML design (Ctrl+Shift+N)", this::newProject))
            .add(large(Icons.file(32, "open"), "Open", "Open a project folder or a file (Ctrl+O)", this::openDialog))
            .stack(small(Icons.file(16, "save"), "Save", "Save the file (Ctrl+S)", this::saveCurrent),
                small(Icons.file(16, "save"), "Save all", "Save every file (Ctrl+Shift+S)", this::saveAll),
                small(Icons.cancel(16), "Close", "Close the file (Ctrl+W)", () -> close(current()))));
        final SphereCreo.Button[] insert = new SphereCreo.Button[1];
        insert[0] = large(Icons.template(32), "Insert", "Geant4 code to insert at the caret: volumes, loops, materials,"
            + " a neural network...", () -> snippets(insert[0])).menu();
        code.add(new SphereCreo.Group("Write")
            .add(insert[0])
            .add(large(Icons.geant4(32), "Geant4 API", "Find a Geant4 class or method (Ctrl+Shift+A); the word under the"
                + " caret is searched", () -> {
                    left.show("Geant4 API");
                    api.focusSearch(wordAtCaret());
                }))
            .stack(small(Icons.console(16), "Ask", "Say what to add, the C++ is written: \"10 layers of 5 mm lead\"",
                    () -> ask.requestFocusInWindow()),
                small(Icons.advise(16), "Assistant", "What a Geant4 expert would say of the code, with its fixes",
                    () -> rightTabs.setSelectedComponent(assistant))));
        // what is drawn over the 3D view and past the lines: off, the view is the detector alone while the code is typed
        code.add(new SphereCreo.Group("Display")
            .add(new SphereCreo.Button(L, Icons.shower(32), "Physics Live", "The beam's shower and its card over the 3D"
                + " view, on or off (L). Narrow, the view shows the card folded into a pill; its – folds it by hand",
                this::togglePhysics).on(physics::isOn))
            .stack(toggle(Icons.spin(16), "Live 3D", live),
                toggle(Icons.list(16), "Values", values),
                small(Icons.regenerate(16), "Redraw", "Draw the detector the code builds now (F6)", this::reparse)));
        code.add(new SphereCreo.Group("Build")
            .add(large(Icons.code(32), "Build", "Compile with CMake against the Geant4 found (Ctrl+B)", () -> build(false)))
            .add(large(Icons.run(32), "Run", "Compile if needed, then run in batch on the open macro or run1.mac (F5)",
                () -> build(true)))
            .stack(small(Icons.cancel(16), "Stop", "Stop the build or the run", () -> {
                    if (Geant4AppBuilder.stop()) {
                        say("stopped");
                    }
                }),
                small(Icons.console(16), "Console", "What the build and the run said", () -> rightTabs.setSelectedComponent(
                    rightTabs.getComponentAt(rightTabs.indexOfTab("Console"))))));

        // Model: the tools that draw into the code, as G4editor's
        final JPanel m = r.tab("Model");
        m.add(new SphereCreo.Group("Operations")
            .add(toolButton("select", L, Icons.select(32), "Select"))
            .stack(toolButton("move", S, Icons.move(16), "Move"), toolButton("rotate", S, Icons.rotate(16), "Rotate"),
                small(Icons.trash(16), "Delete", "Delete the selection from the code (Delete)", this::deleteSelection)));
        m.add(new SphereCreo.Group("Shapes")
            .add(toolButton("extrude", L, Icons.extrude(32, c), "Extrude"))
            .add(toolButton("revolve", L, Icons.revolve(32, c), "Revolve"))
            .stack(toolButton("box", S, Icons.box(16, c), "Box"), toolButton("tube", S, Icons.tube(16, c), "Tube"),
                toolButton("sphere", S, Icons.sphere(16, c), "Sphere"))
            .stack(toolButton("cone", S, Icons.cone(16, c), "Cone"), toolButton("torus", S, Icons.torus(16, c), "Torus")));
        m.add(new SphereCreo.Group("Model Intent")
            .stack(SphereCreo.labeled("Material", materialBox, 170),
                small(Icons.list(16), "Properties", "The selected volume's characteristics: each change is written into"
                    + " the code", () -> rightTabs.setSelectedIndex(rightTabs.indexOfTab("Properties"))),
                small(Icons.tree(16), "Volumes", "The volumes the code builds, in the navigator", () -> left.show("Volumes"))));

        // Analysis: physics as in G4editor, on the code
        final JPanel a = r.tab("Analysis");
        a.add(new SphereCreo.Group("Physics Live")
            .add(new SphereCreo.Button(L, Icons.shower(32), "Physics Live", "What the application's beam does in the"
                + " detector the code builds: its shower, the energy kept, where it leaks, the sampling; worked out again as"
                + " the code is typed (L)", this::togglePhysics).on(physics::isOn))
            .add(large(Icons.beam(32), "Beam", "The application's gun, read from its generator and run macro: a beam"
                + " chosen in the Physics Live panel is written there", () -> {
                    rightTabs.setSelectedComponent(physics.panel);
                    physics.panel.energy.requestFocusInWindow();
                }))
            .add(large(Icons.goal(32), "Goal Seek", "The value of a constant of the code that meets a physics target (95%"
                + " kept, 25 X0...): each value tried on a copy of the code, the answer written into it", () -> {
                    rightTabs.setSelectedComponent(physics.panel);
                    physics.panel.target.requestFocusInWindow();
                    physics.panel.target.selectAll();
                })));
        a.add(new SphereCreo.Group("Inspect Geometry")
            .add(large(Icons.check(32), "Check overlaps", "Geant4's CheckOverlaps with 2000 points per volume, the faults"
                + " marked on the G4PVPlacement lines", () -> overlaps(2000)))
            .add(large(Icons.advise(32), "Assistant", "What a Geant4 expert would say of the code and of the detector it"
                + " builds, with the fixes", () -> rightTabs.setSelectedComponent(assistant))));

        // Applications: Geant4, GDML, G4editor (the tab G4editor names so too)
        final JPanel g = r.tab("Applications");
        g.add(new SphereCreo.Group("Simulation")
            .add(large(Icons.run(32), "Run in Geant4", "Compile if needed, then run in batch (F5)", () -> build(true)))
            .stack(small(Icons.code(16), "Build", "Compile only (Ctrl+B)", () -> build(false)),
                small(Icons.cancel(16), "Stop", "Stop the build or the run", () -> {
                    if (Geant4AppBuilder.stop()) {
                        say("stopped");
                    }
                })));
        g.add(new SphereCreo.Group("Exchange")
            .add(large(Icons.box(32, c), "G4editor", "Open the detector (or the open GDML file) in G4editor",
                this::toG4editor))
            .add(large(Icons.export(32, Icons.GREEN), "GDML", "Write the detector the code builds as a GDML file (Geant4"
                + " and ROOT read it)", this::exportGdml)));

        // View
        final JPanel v = r.tab("View");
        v.add(new SphereCreo.Group("Orientation")
            .add(large(Icons.fit(32), "Refit", "Fit the detector in the view", () -> vp.fitAll(true)))
            .stack(small(Icons.view(16, "front"), "Front", "Front view", () -> vp.setView("front", true)),
                small(Icons.view(16, "top"), "Top", "Top view", () -> vp.setView("top", true)),
                small(Icons.view(16, "right"), "Right", "Right view", () -> vp.setView("right", true)))
            .stack(small(Icons.view(16, "iso"), "Standard", "Standard orientation", () -> vp.setView("iso", true)),
                small(Icons.fit(16), "Fit selection", "Frame the selection", () -> vp.fitSelection(true))));
        v.add(new SphereCreo.Group("Drawing")
            .stack(toggle(Icons.spin(16), "Live 3D", live),
                small(Icons.regenerate(16), "Redraw", "Draw the detector the code builds now (F6)", this::reparse),
                toggle(Icons.list(16), "Values", values)));
        r.select("Code");
        return r;
    }

    /** The menus, not shown: the File tab's, and the command search's index (Ctrl+Shift+P). */
    private javax.swing.JMenuBar menus() {
        final javax.swing.JMenuBar bar = new javax.swing.JMenuBar();
        fileMenu = new javax.swing.JMenu("File");
        fileMenu.add(menuItem("New project...", "ctrl shift N", this::newProject));
        fileMenu.add(menuItem("Open...", "ctrl O", this::openDialog));
        fileMenu.add(menuItem("Save", "ctrl S", this::saveCurrent));
        fileMenu.add(menuItem("Save all", "ctrl shift S", this::saveAll));
        fileMenu.add(menuItem("Close the file", "ctrl W", () -> close(current())));
        fileMenu.addSeparator();
        fileMenu.add(menuItem("Write the detector as GDML...", null, this::exportGdml));
        fileMenu.add(menuItem("Open the detector in G4editor", null, this::toG4editor));
        bar.add(fileMenu);
        final javax.swing.JMenu code = new javax.swing.JMenu("Code");
        code.add(menuItem("Build", "ctrl B", () -> build(false)));
        code.add(menuItem("Run", "F5", () -> build(true)));
        code.add(menuItem("Stop", null, () -> Geant4AppBuilder.stop()));
        code.add(menuItem("Geant4 API...", "ctrl shift A", () -> {
            left.show("Geant4 API");
            api.focusSearch(wordAtCaret());
        }));
        code.add(menuItem("Draw the detector again", "F6", this::reparse));
        code.add(menuItem("Values past the lines", null, values::doClick));
        code.add(menuItem("Live 3D", null, live::doClick));
        bar.add(code);
        final javax.swing.JMenu analysis = new javax.swing.JMenu("Analysis");
        analysis.add(menuItem("Physics Live on the drawing (L)", null, this::togglePhysics));
        analysis.add(menuItem("Goal seek...", null, () -> {
            rightTabs.setSelectedComponent(physics.panel);
            physics.panel.target.requestFocusInWindow();
        }));
        analysis.add(menuItem("Check overlaps", null, () -> overlaps(2000)));
        analysis.add(menuItem("Assistant", null, () -> rightTabs.setSelectedComponent(assistant)));
        bar.add(analysis);
        final javax.swing.JMenu view = new javax.swing.JMenu("View");
        for (String s : new String[] {"iso", "front", "top", "right"}) {
            view.add(menuItem("View " + s, null, () -> vp.setView(s, true)));
        }
        view.add(menuItem("Fit", null, () -> vp.fitAll(true)));
        bar.add(view);
        return bar;
    }

    /** Physics Live on and off, as in G4editor (the choice is the same for both). */
    private void togglePhysics() {
        physics.setOn(!physics.isOn());
        SphereLive.prefer(physics.isOn());
        status.setText(physics.isOn() ? "Physics Live: " + physics.report().beam().describe() + ", the application's beam"
            : "Physics Live off");
        ribbon.repaint();
    }

    /**
     * Ask: an English sentence, or a G4editor console command, turned into C++. The console reads
     * it (Intent for a sentence) into volumes of the detector, and G4code writes them into the code where their
     * mother is made, as it writes a volume drawn in 3D; what was understood is said first.
     */
    private JComponent askBar() {
        final JPanel p = new JPanel(new BorderLayout(6, 0));
        p.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
        final JLabel l = new JLabel("Ask");
        l.setFont(l.getFont().deriveFont(Font.BOLD));
        final String tip = "<html>Say what to add: the C++ is written into the volume selected (else the world)."
            + "<br>\"10 layers of 5 mm lead\", \"a 300 um silicon layer at z = 20 cm\", \"a water cylinder of radius"
            + " 5 cm\"<br>or a G4editor command: box, tube, copy, polar, replica, sensitive, world fit, check, undo...</html>";
        l.setToolTipText(tip);
        ask.setToolTipText(tip);
        ask.putClientProperty("JTextField.placeholderText", "Describe what to add, the C++ is written: \"10 layers of"
            + " 5 mm lead\", \"a 300 um silicon layer at z = 20 cm\"...");
        ask.addActionListener(e -> ask());
        ask.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "g4code-ask-up");
        ask.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "g4code-ask-down");
        ask.getActionMap().put("g4code-ask-up", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            public void actionPerformed(ActionEvent e) {
                if (askedAt > 0) {
                    ask.setText(asked.get(--askedAt));
                }
            }
        });
        ask.getActionMap().put("g4code-ask-down", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            public void actionPerformed(ActionEvent e) {
                askedAt = Math.min(asked.size(), askedAt + 1);
                ask.setText(askedAt < asked.size() ? asked.get(askedAt) : "");
            }
        });
        p.add(l, BorderLayout.WEST);
        p.add(ask, BorderLayout.CENTER);
        p.add(text("Write C++", "Read the sentence and write its volumes into the code (Enter)", this::ask), BorderLayout.EAST);
        return p;
    }

    private void ask() {
        final String s = ask.getText().strip();
        if (s.isEmpty()) {
            return;
        }
        asked.remove(s);
        asked.add(s);
        askedAt = asked.size();
        ask.setText("");
        say("> " + s);
        runScript(s);
    }

    /** A console line run on the detector, the changes of all its commands written into the code at once. */
    private void runScript(String line) {
        batching = true;
        batched = false;
        try {
            script.run(line);
        } finally {
            batching = false;
        }
        if (batched) {
            writeBack();
        }
    }

    private JToggleButton tool(javax.swing.Icon icon, String tip, java.util.function.Supplier<Tools.Tool> make) {
        final JToggleButton b = new ToolToggle(icon);
        b.setToolTipText(tip);
        b.setFocusable(false);
        b.addActionListener(e -> {
            for (JToggleButton o : toolButtons) {
                o.setSelected(o == b);
            }
            vp.setTool(make.get());
        });
        toolButtons.add(b);
        b.setSelected(toolButtons.size() == 1);
        return b;
    }

    /**
     * A tool button whose state shows: the theme paints a pressed toggle much as a plain one, so the chosen
     * tool is framed and underlined in the accent color.
     */
    private static final class ToolToggle extends JToggleButton {
        private static final long serialVersionUID = 1L;

        ToolToggle(javax.swing.Icon icon) {
            super(icon);
        }

        @Override
        protected void paintComponent(java.awt.Graphics g) {
            super.paintComponent(g);
            if (isSelected()) {
                final java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
                final Color accent = accent();
                g2.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 50));
                g2.fillRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 6, 6);
                g2.setColor(accent);
                g2.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 6, 6);
                g2.fillRect(4, getHeight() - 4, getWidth() - 8, 2);
                g2.dispose();
            }
        }
    }

    private static Color accent() {
        try {
            return com.sphere.theme.ThemeManager.getCurrentPalette().getAccent();
        } catch (Throwable e) {
            final Color c = UIManager.getColor("List.selectionBackground");
            return c != null ? c : new Color(0x2F6FDE);
        }
    }

    /** The view's letters: M moves, R turns, Esc selects (in the 3D view, as in G4editor). */
    private boolean shortcut(KeyEvent e) {
        if (e.isControlDown() || e.isAltDown() || toolButtons.size() < 3) {
            return false;
        }
        if (e.getKeyCode() == KeyEvent.VK_DELETE && !model.selection().isEmpty()) {
            deleteSelection();
            return true;
        }
        if (e.getKeyCode() == KeyEvent.VK_L) {
            togglePhysics();
            return true;
        }
        final int i = switch (e.getKeyCode()) {
            case KeyEvent.VK_ESCAPE -> 0;
            case KeyEvent.VK_M -> 1;
            case KeyEvent.VK_R -> 2;
            case KeyEvent.VK_B -> 3;
            case KeyEvent.VK_T -> 4;
            case KeyEvent.VK_S -> 5;
            case KeyEvent.VK_C -> 6;
            case KeyEvent.VK_P -> 8;
            case KeyEvent.VK_V -> 9;
            default -> -1;
        };
        if (i < 0 || i >= toolButtons.size()) {
            return false;
        }
        toolButtons.get(i).doClick();
        return true;
    }

    private static JButton text(String label, String tip, Runnable r) {
        final JButton b = new JButton(label);
        b.setToolTipText(tip);
        b.setFocusable(false);
        if (r != null) {
            b.addActionListener(e -> r.run());
        }
        return b;
    }

    private void keys() {
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK), this::saveCurrent);
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK), this::saveAll);
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_O, InputEvent.CTRL_DOWN_MASK), this::openDialog);
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_N, InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK), this::newProject);
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_B, InputEvent.CTRL_DOWN_MASK), () -> build(false));
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_F5, 0), () -> build(true));
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_A, InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK), () -> {
            left.show("Geant4 API");
            api.focusSearch(wordAtCaret());
        });
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_W, InputEvent.CTRL_DOWN_MASK), () -> close(current()));
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_F6, 0), this::reparse);
        bind(KeyStroke.getKeyStroke(KeyEvent.VK_P, InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK),
            () -> ActionPalette.show(this, menuBar));
    }

    private void bind(KeyStroke ks, Runnable r) {
        final String name = "g4code-" + ks;
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(ks, name);
        getRootPane().getActionMap().put(name, new AbstractAction() {
            private static final long serialVersionUID = 1L;

            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        });
    }

    // ==================================================================
    // Project files
    // ==================================================================

    /** What the project tree asks of the window when files change under the open tabs. */
    private final class ProjectHost implements ProjectTree.Host {
        public void open(Path file) {
            G4CodeFrame.this.open(file);
        }

        public void moved(Path from, Path to) {
            for (CodeTab t : new ArrayList<>(tabs)) {
                final Path f = t.getFile() == null ? null : t.getFile().toPath().toAbsolutePath().normalize();
                final Path a = from.toAbsolutePath().normalize();
                if (f != null && f.startsWith(a)) {
                    final Path now = to.toAbsolutePath().normalize().resolve(a.relativize(f).toString());
                    t.setFile(now.toFile());
                    retitle(t);
                }
            }
            schedule();
        }

        public void deleted(Path path) {
            final Path a = path.toAbsolutePath().normalize();
            for (CodeTab t : new ArrayList<>(tabs)) {
                if (t.getFile() != null && t.getFile().toPath().toAbsolutePath().normalize().startsWith(a)) {
                    discard(t);
                }
            }
            schedule();
        }

        public void say(String message) {
            G4CodeFrame.this.say(message);
        }
    }

    // ==================================================================
    // Editors
    // ==================================================================

    private final transient CodeTab.Host host = new CodeTab.Host() {
        public void openFile(File file) {
            open(file.toPath());
        }

        public void runFile(CodeTab tab) {
            build(true);
        }

        public void showPalette(String prefix) {
            left.show("Geant4 API");
            api.focusSearch(prefix);
        }

        public void toast(String message) {
            status.setText(message);
        }

        public List<CodeTab> allTabs() {
            return tabs;
        }

        public void selectTab(CodeTab tab) {
            editors.setSelectedComponent(tab);
        }

        public void tabStateChanged(CodeTab tab) {
            retitle(tab);
        }
    };

    /** The tab's title (and its header): the file's name, a star while it is not saved. */
    private void retitle(CodeTab tab) {
        final int i = editors.indexOfComponent(tab);
        if (i < 0 || tab.getFile() == null) {
            return;
        }
        final String title = tab.getFile().getName() + (tab.isModified() ? " *" : "");
        if (!title.equals(editors.getTitleAt(i))) {
            editors.setTitleAt(i, title);
            editors.setToolTipTextAt(i, tab.getFile().getPath());
        }
        if (editors.getTabComponentAt(i) instanceof TabHeader h) {
            h.title.setText(title);
        }
    }

    /** A tab's header: its title, and a close button; the middle button closes, the right one has a menu. */
    private final class TabHeader extends JPanel {
        private static final long serialVersionUID = 1L;
        final JLabel title = new JLabel();

        TabHeader(CodeTab tab) {
            super(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
            setOpaque(false);
            final JButton x = new JButton("\u00d7");
            x.setToolTipText("Close (Ctrl+W)");
            x.setFocusable(false);
            x.setBorder(BorderFactory.createEmptyBorder(0, 3, 0, 3));
            x.setContentAreaFilled(false);
            x.setFont(x.getFont().deriveFont(Font.BOLD, 13f));
            x.setForeground(new Color(0x8A93A3));
            x.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    x.setForeground(new Color(0xD9534F));
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    x.setForeground(new Color(0x8A93A3));
                }
            });
            x.addActionListener(e -> close(tab));
            add(title);
            add(x);
            final MouseAdapter click = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e)) {
                        editors.setSelectedComponent(tab);
                    }
                    tabMenu(e, tab);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    tabMenu(e, tab);
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    if (SwingUtilities.isMiddleMouseButton(e)) {
                        close(tab);
                    }
                }
            };
            addMouseListener(click);
            title.addMouseListener(click);
        }
    }

    private void tabMenu(MouseEvent e, CodeTab tab) {
        if (!e.isPopupTrigger()) {
            return;
        }
        final JPopupMenu m = new JPopupMenu();
        m.add(menuItem("Close", "ctrl W", () -> close(tab)));
        m.add(menuItem("Close the others", null, () -> {
            final List<CodeTab> others = new ArrayList<>(tabs);
            others.remove(tab);
            close(others);
        }));
        m.add(menuItem("Close all", null, () -> close(new ArrayList<>(tabs))));
        m.addSeparator();
        m.add(menuItem("Save", "ctrl S", () -> {
            tab.saveFile();
            retitle(tab);
        }));
        if (tab.getFile() != null) {
            m.add(menuItem("Copy path", null, () -> java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new java.awt.datatransfer.StringSelection(tab.getFile().getPath()), null)));
        }
        m.show(e.getComponent(), e.getX(), e.getY());
    }

    private static JMenuItem menuItem(String label, String key, Runnable r) {
        final JMenuItem i = new JMenuItem(label);
        if (key != null) {
            i.setAccelerator(KeyStroke.getKeyStroke(key));
        }
        i.addActionListener(e -> r.run());
        return i;
    }

    /** Closes a tab without asking (its file deleted). */
    private void discard(CodeTab t) {
        editors.remove(t);
        tabs.remove(t);
        t.dispose();
    }

    private CodeTab current() {
        return editors.getSelectedComponent() instanceof CodeTab t ? t : null;
    }

    private CodeTab tabOf(Path p) {
        final Path n = p.toAbsolutePath().normalize();
        for (CodeTab t : tabs) {
            if (t.getFile() != null && t.getFile().toPath().toAbsolutePath().normalize().equals(n)) {
                return t;
            }
        }
        return null;
    }

    /** Opens a file in a tab (or brings its tab forward). */
    CodeTab open(Path p) {
        final CodeTab existing = tabOf(p);
        if (existing != null) {
            editors.setSelectedComponent(existing);
            return existing;
        }
        final CodeTab t = new CodeTab(p.toFile());
        t.setHost(host);
        // written only when the user says so: the 3D and the properties change the code, the user validates it
        t.setAutoSave(false);
        tabs.add(t);
        editors.addTab(p.getFileName().toString(), t);
        editors.setToolTipTextAt(editors.getTabCount() - 1, p.toString());
        final TabHeader header = new TabHeader(t);
        header.title.setText(p.getFileName().toString());
        editors.setTabComponentAt(editors.getTabCount() - 1, header);
        editors.setSelectedComponent(t);
        final Document doc = t.getEditorArea().getDocument();
        doc.addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                edited(t);
            }

            public void removeUpdate(DocumentEvent e) {
                edited(t);
            }

            public void changedUpdate(DocumentEvent e) {
            }
        });
        t.getEditorArea().addCaretListener(e -> caretMoved(t, e.getDot()));
        applyFindings(t);
        return t;
    }

    private void close(CodeTab t) {
        if (t != null) {
            close(List.of(t));
        }
    }

    /** Closes tabs, once the changes they hold are saved or let go as the user says. */
    private void close(List<CodeTab> which) {
        final ChangesDialog.Result r = review(which, "Close " + (which.size() == 1 ? which.get(0).getFile().getName()
            : which.size() + " files"), "These files changed since they were saved (typed, or written from the 3D view,"
            + " the properties or G4editor). Tick those to save; the others close as they are on disk.",
            "Save selected and close", "Close without saving");
        if (r != null && r.choice() == ChangesDialog.Choice.CANCEL) {
            return;
        }
        save(r);
        for (CodeTab t : which) {
            discard(t);
        }
        schedule();
    }

    /**
     * The tabs' unsaved changes, shown file by file against the files as saved, for the user to save or not.
     * Null when none of them changed.
     */
    private ChangesDialog.Result review(List<CodeTab> which, String title, String question, String saveLabel,
                                        String discardLabel) {
        final List<ChangesDialog.Change> changes = new ArrayList<>();
        for (CodeTab t : which) {
            if (t.isModified() && t.getFile() != null) {
                changes.add(new ChangesDialog.Change(t.getFile().toPath(), t.getSavedText(), t.getEditorArea().getText()));
            }
        }
        return ChangesDialog.ask(this, title, question, changes, saveLabel, discardLabel);
    }

    /** Saves the files the user ticked. */
    private void save(ChangesDialog.Result r) {
        if (r == null || r.choice() != ChangesDialog.Choice.SAVE) {
            return;
        }
        int n = 0;
        for (CodeTab t : tabs) {
            if (t.getFile() != null && t.isModified() && r.save().contains(t.getFile().toPath())) {
                t.saveFile();
                host.tabStateChanged(t);
                n++;
            }
        }
        status.setText(n == 1 ? "1 file saved" : n + " files saved");
    }

    private void edited(CodeTab t) {
        if (t.getFile() == null) {
            return;
        }
        final Path p = t.getFile().toPath();
        if (isCode(p) || isGdml(p) || isMacro(p)) {
            schedule();
        }
    }

    private void saveCurrent() {
        final CodeTab t = current();
        if (t != null && t.getFile() != null) {
            t.saveFile();
            host.tabStateChanged(t);
            status.setText("saved " + t.getFile().getName());
        }
    }

    private void saveAll() {
        for (CodeTab t : tabs) {
            if (t.isModified() && t.getFile() != null) {
                t.saveFile();
                host.tabStateChanged(t);
            }
        }
        status.setText("all saved");
    }

    private boolean confirmClose() {
        final ChangesDialog.Result r = review(tabs, "Quit G4code", "These files changed since they were saved (typed,"
            + " or written from the 3D view, the properties or G4editor). Nothing is written until you say so: tick the"
            + " files to save.", "Save selected and quit", "Quit without saving");
        if (r != null && r.choice() == ChangesDialog.Choice.CANCEL) {
            return false;
        }
        save(r);
        return true;
    }

    private void insertAtCaret(String text) {
        final CodeTab t = current();
        if (t == null) {
            status.setText("open a file to insert into");
            return;
        }
        t.getEditorArea().replaceSelection(text);
        t.getEditorArea().requestFocusInWindow();
    }

    private String wordAtCaret() {
        final CodeTab t = current();
        if (t == null) {
            return null;
        }
        try {
            final Document d = t.getEditorArea().getDocument();
            final String text = d.getText(0, d.getLength());
            int a = t.getEditorArea().getCaretPosition(), b = a;
            while (a > 0 && Character.isJavaIdentifierPart(text.charAt(a - 1))) {
                a--;
            }
            while (b < text.length() && Character.isJavaIdentifierPart(text.charAt(b))) {
                b++;
            }
            return a < b ? text.substring(a, b) : null;
        } catch (BadLocationException e) {
            return null;
        }
    }

    private void reveal(Path file, int line) {
        final CodeTab t = open(file);
        syncing = true;
        try {
            t.goToLine(line, 0);
            caretLine = line;
        } finally {
            syncing = false;
        }
    }

    private static boolean isCode(Path p) {
        final String n = p.getFileName().toString();
        return n.endsWith(".cc") || n.endsWith(".hh") || n.endsWith(".cpp") || n.endsWith(".hpp") || n.endsWith(".h")
            || n.endsWith(".icc");
    }

    private static boolean isGdml(Path p) {
        return p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gdml");
    }

    private static boolean isMacro(Path p) {
        final String n = p.getFileName().toString();
        return n.endsWith(".mac") || n.endsWith(".in");
    }

    // ==================================================================
    // The detector, read from the code as it is typed
    // ==================================================================

    private void schedule() {
        if (live.isSelected()) {
            reparse.restart();
        }
    }

    /** The project's sources as the editors hold them (unsaved text included), else as the disk does. */
    private List<CppGeometry.Source> sources() {
        final Map<Path, CppGeometry.Source> out = new LinkedHashMap<>();
        if (project != null) {
            for (CppGeometry.Source s : CppGeometry.sourcesOf(project)) {
                out.put(s.path().toAbsolutePath().normalize(), s);
            }
        }
        for (CodeTab t : tabs) {
            if (t.getFile() == null) {
                continue;
            }
            final Path p = t.getFile().toPath().toAbsolutePath().normalize();
            if (isCode(p) || isGdml(p)) {
                out.put(p, new CppGeometry.Source(p, t.getEditorArea().getText()));
            }
        }
        return new ArrayList<>(out.values());
    }

    private void reparse() {
        checkMacros();
        final long gen = generation.incrementAndGet();
        final CodeTab active = current();
        final Path activePath = active == null || active.getFile() == null ? null : active.getFile().toPath();
        if (project == null) {
            // a lone GDML file: its text is the detector
            if (activePath != null && isGdml(activePath)) {
                final String text = active.getEditorArea().getText();
                worker.submit(() -> {
                    try {
                        final Gdml.Result r = Gdml.read(text, activePath.getParent());
                        r.geometry().rebuild();
                        final List<CppGeometry.Note> notes = new ArrayList<>();
                        for (String w : r.warnings()) {
                            notes.add(new CppGeometry.Note(activePath, 0, Geometry.Severity.WARNING, w));
                        }
                        final CppGeometry.Result res = new CppGeometry.Result(r.geometry(), notes, new IdentityHashMap<>(),
                            new IdentityHashMap<>(), new IdentityHashMap<>(), activePath.getFileName().toString(), 0, 0,
                            activePath, CppGeometry.Links.none(), CppGeometry.Insights.none());
                        SwingUtilities.invokeLater(() -> shown(gen, res));
                    } catch (Exception e) {
                        SwingUtilities.invokeLater(() -> reading.setText("GDML: " + e.getMessage()));
                    }
                });
            }
            return;
        }
        final List<CppGeometry.Source> sources = sources();
        final Path base = project;
        worker.submit(() -> {
            final CppGeometry.Result r = CppGeometry.read(sources, base);
            SwingUtilities.invokeLater(() -> {
                if (gen == generation.get()) {
                    final Map<Path, String> texts = new HashMap<>();
                    for (CppGeometry.Source src : sources) {
                        texts.put(src.path().toAbsolutePath().normalize(), src.text());
                    }
                    readTexts = texts;
                    readSources = sources;
                }
                shown(gen, r);
            });
        });
    }

    private void shown(long gen, CppGeometry.Result r) {
        if (gen != generation.get()) {
            return;   // the code changed again meanwhile
        }
        last = r;
        // the selection survives the new reading, by mother, name and copy
        final Set<String> selected = new LinkedHashSet<>();
        for (PhysicalVolume pv : model.selection()) {
            selected.add(key(pv));
        }
        adopting = true;
        try {
            model.adopt(null, new GeometryFiles.Loaded(r.geometry(), GeometryFiles.Format.GDML, List.of(), List.of()), "");
            // the application's gun (and Physics Live's aim), which a reading of the detector does not hold
            model.geometry.settings().putAll(codeGun);
            final List<PhysicalVolume> again = new ArrayList<>();
            for (PhysicalVolume pv : model.geometry.placements()) {
                if (selected.contains(key(pv))) {
                    again.add(pv);
                }
            }
            if (!again.isEmpty()) {
                model.selectAll(again);
            }
        } finally {
            adopting = false;
        }
        drawnPositions.clear();
        drawnRotations.clear();
        for (PhysicalVolume pv : model.geometry.placements()) {
            drawnPositions.put(pv, pv.position());
            drawnRotations.put(pv, pv.rotation());
        }
        drawnVolumes.clear();
        drawnLooks.clear();
        drawnParams.clear();
        for (LogicalVolume lv : model.geometry.volumes()) {
            noteDrawn(lv);
        }
        if (!fitted && model.geometry.world() != null) {
            vp.fitAll(false);
            fitted = true;
        }
        final Geometry g = model.geometry;
        reading.setText(g.world() == null ? "no detector read" : String.format(Locale.ROOT,
            "%s: %d volumes, %d placements, %d drawn, read in %.1f ms%s", r.entry().isEmpty() ? "detector" : r.entry(),
            g.volumes().size(), g.placements().size(), g.instances().size(), r.micros() / 1000.0,
            r.gdml() != null ? " (from " + r.gdml().getFileName() + ")" : ""));
        overlapProblems.clear();
        publishFindings();
        inspect();
        if (g.world() != null && g.instances().size() <= 20_000) {
            overlaps(300);
        }
        insight(gen, r, project == null ? List.of() : readSources, project);
    }

    // ==================================================================
    // The assistant and the values: what an expert, and a debugger, would say of the code read
    // ==================================================================

    /**
     * Off the event thread, after the reading: the assistant's review of the code and of the detector it builds
     * (judged against the beam the application shoots), and what each line computes, its unit told by reading
     * the code again in the probe's units (CppGeometry.dimensions), shown past the line's end.
     */
    private void insight(long gen, CppGeometry.Result r, List<CppGeometry.Source> sources, Path base) {
        worker.submit(() -> {
            // the reader's thread is the drawing's: code typed since is read first, this waits for its own reading
            if (gen != generation.get()) {
                return;
            }
            final Map<Path, String> texts = new LinkedHashMap<>();
            for (CppGeometry.Source s : sources) {
                texts.put(s.path().toAbsolutePath().normalize(), s.text());
            }
            List<CodeAdvisor.Finding> code = List.of();
            List<com.sphere.core.geant4.Advisor.Advice> design = List.of();
            Map<Path, Map<Integer, String>> lines = Map.of();
            Map<String, String> gunRead = Map.of();
            String note = "";
            try {
                code = CodeAdvisor.review(r, texts);
                if (r.geometry().world() != null && gen == generation.get()) {
                    final Map<String, String> gun = CodeAdvisor.gun(texts, base);
                    r.geometry().settings().putAll(gun);
                    gunRead = gun;
                    design = new ArrayList<>();
                    for (com.sphere.core.geant4.Advisor.Advice a : com.sphere.core.geant4.Advisor.review(r.geometry())) {
                        // the code's own findings say it of the code, with its fix; the reading's notes, the model's faults
                        if (!a.title().contains("share copy numbers") && !a.title().startsWith("Physics list")
                            && !a.title().equals("Invalid model")) {
                            design.add(a);
                        }
                    }
                    String energy = gun.getOrDefault("gun.energy", "10*GeV");
                    try {
                        energy = Units.best(com.sphere.core.geant4.Expr.eval(energy, r.geometry().scope()),
                            Units.Category.ENERGY);
                    } catch (com.sphere.core.geant4.GeometryException | RuntimeException ignored) {
                        // as the application writes it
                    }
                    note = gun.isEmpty() ? "" : "The detector is judged for the beam the application shoots: a "
                        + energy + " " + gun.getOrDefault("gun.particle", "e-") + " (its generator and run macro).";
                }
                // a reading that took long is not read a second time for the units
                final Map<CppGeometry.Computed, Dimensions.Dim> dims = r.micros() < 300_000 && !sources.isEmpty()
                    && gen == generation.get() ? CppGeometry.dimensions(r, sources, base) : Map.of();
                lines = inlays(r, dims);
                if (r.geometry().world() != null && gen == generation.get()) {
                    lines = mergeInlays(lines, physicsInlays(r));
                }
            } catch (RuntimeException e) {
                note = "The assistant stopped on an internal fault: " + e;
            }
            final List<CodeAdvisor.Finding> c = code;
            final List<com.sphere.core.geant4.Advisor.Advice> d = design;
            final Map<Path, Map<Integer, String>> l = lines;
            final String n = note;
            final Map<String, String> gunNow = gunRead;
            SwingUtilities.invokeLater(() -> {
                if (gen == generation.get()) {
                    if (!gunNow.isEmpty()) {
                        // the code's particle and energy; Physics Live's aim kept
                        codeGun.putAll(gunNow);
                        model.geometry.settings().putAll(codeGun);
                        physics.refresh();
                    }
                    shownInsight(c, d, l, n);
                }
            });
        });
    }

    private void shownInsight(List<CodeAdvisor.Finding> code, List<com.sphere.core.geant4.Advisor.Advice> design,
                              Map<Path, Map<Integer, String>> lines, String note) {
        assistant.show(code, design, note);
        final int i = rightTabs.indexOfComponent(assistant);
        final int n = assistant.serious();
        rightTabs.setTitleAt(i, n > 0 ? "Assistant (" + n + ")" : "Assistant");
        assistantProblems.clear();
        for (CodeAdvisor.Finding f : code) {
            assistantProblems.add(new Problem(f.file(), f.line(), f.severity(), f.title() + (f.fix() == null ? ""
                : "  [" + f.fix().label() + "]"), "assistant", f));
        }
        inlays = lines;
        publishFindings();
    }

    // ==================================================================
    // Physics Live on the code: the application's beam, goals on its constants, the beam's values on its lines
    // ==================================================================

    /**
     * A beam chosen in Physics Live, written where the application takes its gun from: the generator's particle and
     * energy, the run macro's /gun/ lines (a run obeys them last). An aim alone stays Physics Live's: the code's
     * direction and position are the application's business.
     */
    private void writeGun(com.sphere.core.geant4.BeamPhysics.Beam b) {
        final com.sphere.core.geant4.BeamPhysics.Beam was = com.sphere.core.geant4.BeamPhysics.Beam.of(model.geometry);
        b.store(model.geometry);
        for (String k : List.of("gun.particle", "gun.energy", "gun.position", "gun.direction")) {
            final String v = model.geometry.settings().get(k);
            if (v != null) {
                codeGun.put(k, v);
            }
        }
        if (was.particle() == b.particle() && Math.abs(was.energy() - b.energy()) <= 1e-9 * Math.max(1, b.energy())) {
            status.setText("Physics Live aims " + b.describe() + "; the application's gun keeps its own direction");
            return;
        }
        if (project == null) {
            status.setText("No application open: the beam is Physics Live's alone");
            return;
        }
        final Map<Path, String> texts = new LinkedHashMap<>();
        for (CppGeometry.Source s : sources()) {
            texts.put(s.path(), s.text());
        }
        final List<CodeAdvisor.Edit> edits = CodeAdvisor.gunEdits(texts, project, b.particle().g4Name, b.energy());
        if (edits.isEmpty()) {
            status.setText("The application takes its particle and energy from variables or a messenger: Physics Live"
                + " shows " + b.describe() + ", the code keeps its own");
            return;
        }
        applyEdits("beam " + b.particle().g4Name + " " + Units.best(b.energy(), Units.Category.ENERGY), edits);
    }

    /** G4code's goals: the code's constants, each value tried on a copy of the sources, the answer written into them. */
    private final class CodeKnobs implements SphereLive.Levers {
        private List<com.sphere.core.geant4.CodeLevers.Constant> constants() {
            return last == null || project == null || readSources.isEmpty() ? List.of()
                : com.sphere.core.geant4.CodeLevers.find(last, readSources);
        }

        public List<String> names() {
            final List<String> out = new ArrayList<>();
            for (com.sphere.core.geant4.CodeLevers.Constant c : constants()) {
                out.add(c.name());
            }
            return out;
        }

        public SphereLive.Search prepare(com.sphere.core.geant4.BeamPhysics.Beam beam) {
            final List<CppGeometry.Source> src = List.copyOf(readSources);
            final List<com.sphere.core.geant4.CodeLevers.Constant> cs = constants();
            final Map<String, String> gun = new LinkedHashMap<>(codeGun);
            final Path base = project;
            return new SphereLive.Search() {
                public List<com.sphere.core.geant4.GoalSeek.Lever> rank(com.sphere.core.geant4.GoalSeek.Metric m) {
                    return com.sphere.core.geant4.CodeLevers.rank(cs, src, base, gun, m);
                }

                public com.sphere.core.geant4.GoalSeek.Result solve(com.sphere.core.geant4.GoalSeek.Goal goal, String name)
                    throws com.sphere.core.geant4.GeometryException {
                    for (com.sphere.core.geant4.CodeLevers.Constant c : cs) {
                        if (c.name().equals(name)) {
                            return com.sphere.core.geant4.GoalSeek.solve(com.sphere.core.geant4.CodeLevers.knob(c, src, base,
                                gun, goal.metric()), goal, beam);
                        }
                    }
                    throw new com.sphere.core.geant4.GeometryException("no constant " + name + " in the code read");
                }
            };
        }

        public String apply(com.sphere.core.geant4.GoalSeek.Result r) {
            for (com.sphere.core.geant4.CodeLevers.Constant c : constants()) {
                if (c.name().equals(r.variable())) {
                    return applyEdits("goal " + r.goal().describe(), List.of(c.edit(r.after())))
                        ? "Written into the code: " + c.name() + " = " + r.after() + " (" + c.file().getFileName() + ":"
                        + c.line() + "); Ctrl+Z in the editor takes it back"
                        : "The code changed since it was read: F6 reads it again, then seek again";
                }
            }
            return "The constant " + r.variable() + " is no longer in the code";
        }

        public String empty() {
            return "no constant of the code moves it: give the sizes names set once (G4double absoThickness = 10.*mm;)";
        }
    }

    /**
     * What the beam does, past the lines that make the volumes it crosses: the radiation lengths crossed there and
     * the share of its energy left; past the line making the world, what the whole detector keeps of it.
     */
    static Map<Path, Map<Integer, String>> physicsInlays(CppGeometry.Result r) {
        final Map<Path, Map<Integer, String>> out = new LinkedHashMap<>();
        final Geometry g = r.geometry();
        if (g == null || g.world() == null) {
            return out;
        }
        final com.sphere.core.geant4.BeamPhysics.Report rep = com.sphere.core.geant4.BeamPhysics.analyze(g,
            com.sphere.core.geant4.BeamPhysics.Beam.of(g));
        if (!rep.hit()) {
            return out;
        }
        final String who = rep.beam().particle().symbol() + " " + Units.best(rep.beam().energy(), Units.Category.ENERGY);
        final Map<String, double[]> by = new LinkedHashMap<>();
        for (com.sphere.core.geant4.BeamPhysics.Layer l : rep.layers()) {
            if (l.dense()) {
                final double[] v = by.computeIfAbsent(l.volume(), k -> new double[3]);
                v[0]++;
                v[1] += l.x0();
                v[2] += l.edep();
            }
        }
        for (Map.Entry<String, double[]> e : by.entrySet()) {
            final LogicalVolume lv = g.volume(e.getKey());
            final CppGeometry.Origin o = lv == null ? null : r.origin(lv);
            if (o == null || o.file() == null) {
                continue;
            }
            final double[] v = e.getValue();
            final String crossed = v[0] > 1 ? String.format(Locale.ROOT, "%d × %.3g X₀", (int) v[0], v[1] / v[0])
                : String.format(Locale.ROOT, "%.3g X₀", v[1]);
            final String left = v[2] >= 0.0005 ? String.format(Locale.ROOT, ", %.1f %% of the %s left here", 100 * v[2], who)
                : "";
            physicsInlay(out, o.file(), o.lastLine(), "beam: " + crossed + left);
        }
        final CppGeometry.Origin w = r.origin(g.world());
        if (w != null && w.file() != null) {
            final String kept = rep.shower() != null ? String.format(Locale.ROOT, "keeps %.1f %% of the %s", 100
                * rep.contained(), who) : rep.hadronic() != null ? String.format(Locale.ROOT, "keeps about %.0f %% of the %s"
                + " shower", 100 * rep.contained(), who) : rep.muon() != null ? "a " + who + " loses " + Units.best(
                rep.muon().loss(), Units.Category.ENERGY) : who;
            physicsInlay(out, w.file(), w.lastLine(), String.format(Locale.ROOT, "beam: the detector %s (%.1f X₀, %.2f"
                + " λI)", kept, rep.x0(), rep.lambda()));
        }
        return out;
    }

    private static void physicsInlay(Map<Path, Map<Integer, String>> out, Path file, int line, String text) {
        out.computeIfAbsent(file.toAbsolutePath().normalize(), k -> new LinkedHashMap<>()).merge(line, text,
            (a, b) -> a + "  ·  " + b);
    }

    /** The beam's values first on a line, the computed values after them. */
    static Map<Path, Map<Integer, String>> mergeInlays(Map<Path, Map<Integer, String>> values,
                                                       Map<Path, Map<Integer, String>> beam) {
        final Map<Path, Map<Integer, String>> out = new LinkedHashMap<>();
        values.forEach((f, lines) -> out.put(f, new LinkedHashMap<>(lines)));
        beam.forEach((f, lines) -> lines.forEach((line, text) -> out.computeIfAbsent(f, k -> new LinkedHashMap<>())
            .merge(line, text, (old, b) -> {
                final String s = b + "  ·  " + old;
                return s.length() > 160 ? s.substring(0, 157) + "..." : s;
            })));
        return out;
    }

    /** The assistant's window: where its cards go, what their buttons do. */
    private final class AssistantHost implements CodeAssistant.Host {
        public void reveal(Path file, int line) {
            G4CodeFrame.this.reveal(file, line);
        }

        public boolean apply(String label, List<CodeAdvisor.Edit> edits) {
            return applyEdits(label, edits);
        }

        public void command(String command) {
            say("> " + command);
            runScript(command);
        }

        public void show(String name) {
            final PhysicalVolume pv = model.geometry.placement(name);
            final LogicalVolume lv = model.geometry.volume(name);
            final List<PhysicalVolume> pvs = pv != null ? List.of(pv) : lv != null ? model.geometry.placementsOf(lv) : List.of();
            if (!pvs.isEmpty()) {
                model.selectAll(pvs);
                vp.fitSelection(true);
            } else if (lv != null && last != null && last.origin(lv) != null) {
                reveal(last.origin(lv).file(), last.origin(lv).line());
            }
        }
    }

    /**
     * Rewrites of the code, each made only where the text the reading read is still there (the code may have
     * been typed in since): the last first, so that the earlier offsets hold. True when one was written.
     */
    private boolean applyEdits(String label, List<CodeAdvisor.Edit> edits) {
        final Map<Path, List<CodeAdvisor.Edit>> byFile = new LinkedHashMap<>();
        for (CodeAdvisor.Edit e : edits) {
            byFile.computeIfAbsent(e.file(), k -> new ArrayList<>()).add(e);
        }
        int done = 0, stale = 0;
        for (Map.Entry<Path, List<CodeAdvisor.Edit>> f : byFile.entrySet()) {
            final Document d = open(f.getKey()).getEditorArea().getDocument();
            final List<CodeAdvisor.Edit> list = new ArrayList<>(f.getValue());
            list.sort((a, b) -> b.start() - a.start());
            int floor = Integer.MAX_VALUE;
            for (CodeAdvisor.Edit e : list) {
                try {
                    if (e.end() <= floor && e.end() <= d.getLength()
                        && d.getText(e.start(), e.end() - e.start()).equals(e.expected())) {
                        d.remove(e.start(), e.end() - e.start());
                        d.insertString(e.start(), e.text(), null);
                        floor = e.start();
                        done++;
                    } else {
                        stale++;
                    }
                } catch (BadLocationException ex) {
                    stale++;
                }
            }
        }
        if (done == 0) {
            status.setText("The code changed since it was read: F6 reads it again, then fix");
            return false;
        }
        status.setText("written into the code: " + label + (stale > 0 ? " (" + stale + " not: the code changed there"
            + " since it was read)" : ""));
        say("Assistant: " + label);
        reparse.restart();
        return true;
    }

    // ------------------------------------------------------------------
    // Values: what each line computes and builds
    // ------------------------------------------------------------------

    private static final Pattern TRIVIAL = Pattern.compile("\\s*[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?\\s*"
        + "((?:[*/]\\s*[A-Za-z_]\\w*\\s*){0,2})");
    private static final Pattern WORD = Pattern.compile("[A-Za-z_]\\w*");

    /** A number alone, or times CLHEP units (10.*mm, 1.032*g/cm3): it says what it is, no value is shown for it. */
    static boolean trivial(String text) {
        final Matcher m = TRIVIAL.matcher(text);
        if (!m.matches()) {
            return false;
        }
        for (Matcher w = WORD.matcher(m.group(1)); w.find(); ) {
            if (!Units.isReserved(w.group())) {
                return false;   // 1.2 * calorSizeXY: a variable, the value is worth showing
            }
        }
        return true;
    }

    private static final Pattern ANGLE_WORDS = Pattern.compile("\\b(deg|degree|rad|radian|mrad|pi|twopi|halfpi|M_PI)\\b");

    /**
     * The text past the end of each line: the values its declarations and assignments computed (each in its
     * unit when the probe told it; an angle in degrees), then what it builds: a solid's size, a volume's
     * material and mass, a placement's position, or how many it made in a loop.
     */
    static Map<Path, Map<Integer, String>> inlays(CppGeometry.Result r, Map<CppGeometry.Computed, Dimensions.Dim> dims) {
        final Map<Path, Map<Integer, List<String>>> by = new LinkedHashMap<>();
        for (CppGeometry.Computed c : r.insights().computed()) {
            if (c.text() != null && trivial(c.text())) {
                continue;   // 10.*mm says what it is
            }
            final String v = computed(c, dims.get(c));
            if (v != null) {
                inlay(by, c.file(), c.line(), c.name() + " = " + v);
            }
        }
        // what the lines build, those made in a loop counted
        final Map<String, List<Object>> made = new LinkedHashMap<>();
        final Map<String, CppGeometry.Origin> at = new HashMap<>();
        for (Map.Entry<Object, CppGeometry.Origin> e : r.origins().entrySet()) {
            final CppGeometry.Origin o = e.getValue();
            if (o.file() == null) {
                continue;
            }
            final String kind = e.getKey() instanceof Solid ? "s" : e.getKey() instanceof LogicalVolume ? "l"
                : e.getKey() instanceof PhysicalVolume ? "p" : null;
            if (kind != null) {
                final String key = o.file() + "\u0000" + o.lastLine() + "\u0000" + kind;
                made.computeIfAbsent(key, k -> new ArrayList<>()).add(e.getKey());
                at.put(key, o);
            }
        }
        final long budget = System.nanoTime() + 150_000_000L;   // masses of booleans are sampled: not past this
        for (Map.Entry<String, List<Object>> e : made.entrySet()) {
            final CppGeometry.Origin o = at.get(e.getKey());
            final String t = built(r.geometry(), e.getValue(), budget);
            if (t != null) {
                inlay(by, o.file(), o.lastLine(), t);
            }
        }
        final Map<Path, Map<Integer, String>> out = new LinkedHashMap<>();
        for (Map.Entry<Path, Map<Integer, List<String>>> f : by.entrySet()) {
            final Map<Integer, String> lines = new LinkedHashMap<>();
            f.getValue().forEach((line, texts) -> {
                final String s = String.join("  ·  ", texts);
                lines.put(line, s.length() > 110 ? s.substring(0, 107) + "..." : s);
            });
            out.put(f.getKey().toAbsolutePath().normalize(), lines);
        }
        return out;
    }

    private static void inlay(Map<Path, Map<Integer, List<String>>> by, Path file, int line, String text) {
        by.computeIfAbsent(file, k -> new java.util.TreeMap<>()).computeIfAbsent(line, k -> new ArrayList<>()).add(text);
    }

    /** A value as the probe dimensioned it: null when its unit is not known (a number in internal units misleads). */
    static String computed(CppGeometry.Computed c, Dimensions.Dim d) {
        if (c.values().isEmpty()) {
            return null;
        }
        Units.Category cat = d == null ? null : d.category();
        if (cat == null && !(c.integer() && d == null)) {
            return null;
        }
        final boolean angle = cat == Units.Category.NONE && !c.integer() && c.text() != null
            && ANGLE_WORDS.matcher(c.text()).find();
        if (angle) {
            cat = Units.Category.ANGLE;
        }
        final double[] first = c.values().get(0);
        if (first.length == 3) {
            final String v = vector(first, cat);
            return c.runs() > 1 ? c.runs() + " runs, first " + v : v;
        }
        if (c.runs() == 1) {
            return value(first[0], cat, c.integer());
        }
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (double[] v : c.values()) {
            lo = Math.min(lo, v[0]);
            hi = Math.max(hi, v[0]);
        }
        return c.runs() + " runs" + (lo == hi ? ", always " + value(lo, cat, c.integer())
            : ": " + value(lo, cat, c.integer()) + " ... " + value(hi, cat, c.integer()));
    }

    private static String value(double v, Units.Category cat, boolean integer) {
        if (integer && (cat == null || cat == Units.Category.NONE)) {
            return String.valueOf((long) v);
        }
        return cat == null || cat == Units.Category.NONE ? short4(v) : best4(v, cat);
    }

    private static final Pattern BEST = Pattern.compile("([-+]?[0-9.]+(?:[eE][-+]?[0-9]+)?)\\s*(.*)");

    /** Units.best's choice of unit, with four significant digits: a value beside the code is read at a glance. */
    static String best4(double v, Units.Category cat) {
        final String s = Units.best(v, cat);
        final Matcher m = BEST.matcher(s.strip());
        return m.matches() ? short4(Double.parseDouble(m.group(1))) + (m.group(2).isEmpty() ? "" : " " + m.group(2)) : s;
    }

    /** (x, y, z) in one unit, the one of its largest coordinate. */
    private static String vector(double[] v, Units.Category cat) {
        if (cat != Units.Category.LENGTH) {
            return "(" + short4(v[0]) + ", " + short4(v[1]) + ", " + short4(v[2]) + ")";
        }
        final double max = Math.max(Math.abs(v[0]), Math.max(Math.abs(v[1]), Math.abs(v[2])));
        final String[] names = {"m", "cm", "mm", "um"};
        final double[] sizes = {1000, 10, 1, 1e-3};
        int u = 2;
        for (int i = 0; i < names.length; i++) {
            if (max >= sizes[i]) {
                u = i;
                break;
            }
        }
        return "(" + short4(v[0] / sizes[u]) + ", " + short4(v[1] / sizes[u]) + ", " + short4(v[2] / sizes[u]) + ") "
            + names[u];
    }

    /** Four significant digits, without trailing zeros. */
    static String short4(double v) {
        if (v == 0) {
            return "0";
        }
        String s = String.format(Locale.ROOT, Math.abs(v) >= 1e-3 && Math.abs(v) < 1e7 ? "%.4g" : "%.3e", v);
        if (s.contains("e")) {
            return s.replaceAll("\\.?0+e", "e");
        }
        if (s.contains(".")) {
            s = s.replaceAll("0+$", "").replaceAll("\\.$", "");
        }
        return s;
    }

    /** What one line made: a solid's size, a volume's material and mass, a placement's position; n of them in a loop. */
    private static String built(Geometry g, List<Object> made, long budget) {
        final Object first = made.get(0);
        final int n = made.size();
        if (first instanceof Solid s) {
            if (s.error() != null) {
                return null;
            }
            final Vec3 size = s.extent().size();
            return (n > 1 ? n + " x " : "") + s.g4Class() + " " + vector(new double[] {size.x(), size.y(), size.z()},
                Units.Category.LENGTH).replaceAll("^\\((.*)\\)", "$1").replace(", ", " x ");
        }
        if (first instanceof LogicalVolume lv) {
            final Material m = g.materials().material(lv.material());
            String mass = "";
            // a vacuum's mass says nothing; a boolean's volume is sampled, and waits past the budget
            if (n == 1 && m != null && m.densityGcm3() > 1e-6 && lv.solid() != null && lv.solid().error() == null
                && System.nanoTime() < budget) {
                double v = lv.solid().cubicVolume();
                for (PhysicalVolume d : lv.daughters()) {
                    if (d.logical().solid() != null && d.logical().solid().error() == null) {
                        v -= Math.max(1, d.copies()) * d.logical().solid().cubicVolume();
                    }
                }
                mass = ", " + best4(Math.max(0, v) * m.density(), Units.Category.MASS);
            }
            return (n > 1 ? n + " volumes of " : "") + lv.material() + (m == null ? " (unknown)" : mass);
        }
        if (first instanceof PhysicalVolume pv) {
            if (n == 1 && pv.isReplica()) {
                return pv.copies() + " replicas along " + pv.replica().axis().name().substring(1).replace("Axis", "");
            }
            if (n == 1) {
                final Vec3 p = pv.position();
                return (p.length() < 1e-9 ? "at the center" : "at " + vector(new double[] {p.x(), p.y(), p.z()},
                    Units.Category.LENGTH)) + (pv.rotation().length() > 1e-12 ? ", turned" : "")
                    + (pv.copyNumber() != 0 ? ", copy " + pv.copyNumber() : "");
            }
            // a loop: the coordinates that change, from where to where
            final StringBuilder b = new StringBuilder(n + " placements");
            final String[] axes = {"x", "y", "z"};
            for (int k = 0; k < 3; k++) {
                double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
                for (Object o : made) {
                    final double c = ((PhysicalVolume) o).position().get(k);
                    lo = Math.min(lo, c);
                    hi = Math.max(hi, c);
                }
                if (hi - lo > 1e-9) {
                    b.append(", ").append(axes[k]).append(' ').append(best4(lo, Units.Category.LENGTH)).append(" ... ")
                        .append(best4(hi, Units.Category.LENGTH));
                }
            }
            return b.toString();
        }
        return null;
    }

    private static String key(PhysicalVolume pv) {
        return (pv.mother() == null ? "" : pv.mother().name()) + "/" + pv.name() + "#" + pv.copyNumber();
    }

    /** Geant4's CheckOverlaps on every placement, off the event thread; faults go on the placement's line. */
    private void overlaps(int points) {
        final CppGeometry.Result r = last;
        if (r == null || r.geometry().world() == null) {
            return;
        }
        final long gen = generation.get();
        final boolean fine = points > 300;
        if (fine) {
            status.setText("checking overlaps with " + points + " points per surface...");
        }
        worker.submit(() -> {
            final long t0 = System.nanoTime();
            final List<Overlaps.Fault> faults = Overlaps.check(r.geometry(), points, 0, null);
            final double ms = (System.nanoTime() - t0) / 1e6;
            SwingUtilities.invokeLater(() -> {
                if (gen != generation.get()) {
                    return;
                }
                overlapProblems.clear();
                for (Overlaps.Fault f : faults) {
                    final CppGeometry.Origin o = r.origin(f.daughter());
                    overlapProblems.add(new Problem(o == null ? null : o.file(), o == null ? 0 : o.line(),
                        Geometry.Severity.ERROR, f.describe(), "overlap"));
                }
                publishFindings();
                status.setText(faults.isEmpty() ? String.format(Locale.ROOT, "no overlap (%d points per surface, %.0f ms)",
                    points, ms) : faults.size() + " overlap(s): marked on their G4PVPlacement lines");
            });
        });
    }

    /** The problems list and the marks in the editors, from the reading, the overlaps, the compiler and the macros. */
    private void publishFindings() {
        final List<Problem> all = new ArrayList<>();
        if (last != null) {
            for (CppGeometry.Note n : last.notes()) {
                all.add(new Problem(n.file(), n.line(), n.severity(), n.message(), "reading"));
            }
        }
        all.addAll(overlapProblems);
        all.addAll(macroProblems);
        all.addAll(buildProblems);
        all.addAll(assistantProblems);
        all.sort((a, b) -> a.severity().ordinal() - b.severity().ordinal());
        problems.clear();
        for (Problem p : all) {
            problems.addElement(p);
        }
        liveFindings.clear();
        for (Problem p : all) {
            if (p.file() == null || p.line() <= 0 || p.source().equals("compiler")) {
                continue;
            }
            final CodeAdvisor.Finding f = p.finding();
            liveFindings.computeIfAbsent(p.file().toAbsolutePath().normalize(), k -> new ArrayList<>())
                .add(new EditorDiagnostic(p.line(), f == null ? 0 : f.column(), f == null ? 0 : f.length(),
                    severity(p.severity()), p.source(), f == null ? p.message() : f.title() + ". " + f.detail()
                    + (f.fix() == null ? "" : " Fix: " + f.fix().label() + " (Problems, right button)."), "G4code " + p.source()));
        }
        for (CodeTab t : tabs) {
            applyFindings(t);
        }
    }

    private void applyFindings(CodeTab t) {
        if (t.getFile() == null) {
            return;
        }
        final Path p = t.getFile().toPath().toAbsolutePath().normalize();
        final List<EditorDiagnostic> d = new ArrayList<>(liveFindings.getOrDefault(p, List.of()));
        d.addAll(buildFindings.getOrDefault(p, List.of()));
        t.setDiagnostics(d);
        // the values of the text read: once it is typed in, they wait for the next reading
        final String read = readTexts.get(p);
        t.getEditorArea().setInlays(values.isSelected() && read != null && read.equals(t.getEditorArea().getText())
            ? inlays.getOrDefault(p, Map.of()) : Map.of());
    }

    private static EditorDiagnostic.Severity severity(Geometry.Severity s) {
        return switch (s) {
            case ERROR -> EditorDiagnostic.Severity.ERROR;
            case WARNING -> EditorDiagnostic.Severity.WARNING;
            default -> EditorDiagnostic.Severity.INFO;
        };
    }

    // ==================================================================
    // Code <-> 3D
    // ==================================================================

    /** The caret on a line that built something selects it in 3D. */
    private void caretMoved(CodeTab t, int dot) {
        if (syncing || last == null || t.getFile() == null) {
            return;
        }
        final int line = t.getEditorArea().getDocument().getDefaultRootElement().getElementIndex(dot) + 1;
        if (line == caretLine) {
            return;
        }
        caretLine = line;
        final List<PhysicalVolume> pvs = last.placementsAt(t.getFile().toPath(), line);
        final List<PhysicalVolume> live = new ArrayList<>();
        final Set<PhysicalVolume> placed = new java.util.HashSet<>(model.geometry.placements());
        for (PhysicalVolume pv : pvs) {
            if (placed.contains(pv)) {
                live.add(pv);
            }
        }
        if (!live.isEmpty()) {
            syncing = true;
            try {
                model.selectAll(live);
            } finally {
                syncing = false;
            }
        }
    }

    /** The right button on a volume, in 3D or in the Volumes tree. */
    private void volumeMenu(MouseEvent e, Component on, PhysicalVolume pv, LogicalVolume lv) {
        final JPopupMenu m = new JPopupMenu();
        final Object target = pv != null ? pv : lv;
        if (target != null && last != null) {
            final CppGeometry.Origin o = last.origin(target);
            final JMenuItem show = menuItem("Show in the code", null, () -> reveal(o.file(), o.line()));
            show.setEnabled(o != null);
            m.add(show);
            if (pv != null) {
                final LogicalVolume plv = pv.logical();
                final CppGeometry.Origin lo = last.origin(plv);
                final JMenuItem showLv = menuItem("Show its volume's line (" + plv.name() + ")", null,
                    () -> reveal(lo.file(), lo.line()));
                showLv.setEnabled(lo != null);
                m.add(showLv);
                if (plv.solid() != null) {
                    m.add(menuItem("Geant4 API: " + plv.solid().g4Class(), null, () -> {
                        left.show("Geant4 API");
                        api.showClass(plv.solid().g4Class());
                    }));
                }
            }
            m.addSeparator();
        }
        if (pv != null) {
            final LogicalVolume plv = pv.logical();
            m.add(menuItem("Properties (written into the code)", null, () -> {
                model.select(pv, false);
                rightTabs.setSelectedIndex(rightTabs.indexOfTab("Properties"));
            }));
            m.add(menuItem(plv.visible() ? "Hide it (SetVisAttributes)" : "Show it (SetVisAttributes)", null,
                () -> model.edit((plv.visible() ? "Hide " : "Show ") + plv.name(), () -> plv.setVisible(!plv.visible()))));
            m.add(menuItem(plv.wireframe() ? "Draw it solid" : "Draw it as wireframe", null,
                () -> model.edit("Wireframe " + plv.name(), () -> plv.setWireframe(!plv.wireframe()))));
            m.add(menuItem("Color...", null, () -> {
                final Color now = new Color(plv.color(), true);
                final Color c = javax.swing.JColorChooser.showDialog(this, "Color of " + plv.name(), now);
                if (c != null) {
                    model.edit("Color " + plv.name(), () -> plv.setColor((now.getAlpha() << 24) | (c.getRGB() & 0xFFFFFF)));
                }
            }));
            final javax.swing.JMenu mat = new javax.swing.JMenu("Material");
            for (String name : List.of("G4_AIR", "G4_Galactic", "G4_Si", "G4_Pb", "G4_W", "G4_Fe", "G4_Cu", "G4_Al",
                "G4_WATER", "G4_PLASTIC_SC_VINYLTOLUENE", "G4_PbWO4", "G4_BGO", "G4_lAr", "G4_CONCRETE")) {
                mat.add(menuItem(name, null, () -> model.edit("Material of " + plv.name(), () -> plv.setMaterial(name))));
            }
            m.add(mat);
            m.add(menuItem(plv.sensitive() == null ? "Make it a sensitive detector (ConstructSDandField)"
                : "No longer sensitive (" + plv.sensitive() + ")", null, () -> model.edit("Sensitive " + plv.name(),
                    () -> plv.setSensitive(plv.sensitive() == null ? plv.name() + "SD" : null))));
            m.add(menuItem("Delete (takes it out of the code)", "DELETE", () -> {
                if (!model.selection().contains(pv)) {
                    model.select(pv, false);
                }
                deleteSelection();
            }));
            m.add(menuItem("New volumes go inside " + plv.name(), null, () -> {
                model.container = plv;
                say("Volumes drawn now go inside " + plv.name() + " (Esc on empty space: where they are drawn)");
            }));
            final G4EditorFrame editor = G4EditorFrame.window();
            final JMenuItem from = menuItem("Insert G4editor's selection here (C++)", null, () -> {
                final G4EditorFrame ed = G4EditorFrame.window();
                if (ed != null) {
                    model.select(pv, false);
                    insertDesign(ed.design(), ed.chosen(), ed.designTitle());
                }
            });
            from.setEnabled(editor != null);
            m.add(from);
            m.addSeparator();
            m.add(menuItem("Zoom to it", null, () -> {
                model.select(pv, false);
                vp.fitSelection(true);
            }));
            m.add(menuItem("Isolate it", null, () -> {
                model.select(pv, false);
                vp.isolate(true);
            }));
        }
        m.add(menuItem("Show all", null, () -> {
            vp.isolate(false);
            vp.fitAll(true);
        }));
        m.add(menuItem(vp.xray() ? "X-ray off" : "X-ray (see through)", null, () -> vp.setXray(!vp.xray())));
        if (target != null) {
            m.addSeparator();
            final String name = pv != null ? pv.name() : lv.name();
            m.add(menuItem("Copy the name", null, () -> java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new java.awt.datatransfer.StringSelection(name), null)));
        }
        m.show(on, e.getX(), e.getY());
    }

    private void problemMenu(MouseEvent e) {
        if (!e.isPopupTrigger()) {
            return;
        }
        final int i = problemList.locationToIndex(e.getPoint());
        if (i < 0) {
            return;
        }
        problemList.setSelectedIndex(i);
        final Problem p = problems.get(i);
        final JPopupMenu m = new JPopupMenu();
        final JMenuItem go = menuItem("Go to the line", null, () -> reveal(p.file(), Math.max(1, p.line())));
        go.setEnabled(p.file() != null);
        m.add(go);
        if (p.finding() != null && p.finding().fix() != null) {
            final CodeAdvisor.Fix fix = p.finding().fix();
            final JMenuItem f = menuItem("Fix: " + fix.label(), null, () -> applyEdits(fix.label(), fix.edits()));
            f.setFont(f.getFont().deriveFont(Font.BOLD));
            m.add(f);
        }
        m.add(menuItem("Copy the message", null, () -> java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
            .setContents(new java.awt.datatransfer.StringSelection(p.toString()), null)));
        m.show(problemList, e.getX(), e.getY());
    }

    /** A volume picked in 3D or in the tree shows the line that placed it. */
    private void revealSelection() {
        if (last == null) {
            return;
        }
        Object o = model.primary();
        if (o == null) {
            o = model.focus();
        }
        if (o == null) {
            return;
        }
        final CppGeometry.Origin origin = last.origin(o);
        if (origin != null) {
            reveal(origin.file(), origin.line());
        }
    }

    /** One rewrite of the code: the text expected between two offsets, and what replaces it. */
    private record Rewrite(int start, int end, String expected, String text) {
    }

    /**
     * Placements moved or turned in 3D, written back into the code. A position
     * written once as G4ThreeVector(...) is rewritten where it stands (the
     * variable's initializer, for pos1 in B1); otherwise the position argument
     * of the G4PVPlacement is. A rotation replaces the rotation argument with
     * new G4RotationMatrix(G4RotationMatrix().rotateX(..).rotateY(..).rotateZ(..)),
     * and a G4Transform3D argument is written whole. A placement made in a loop,
     * or by a method called twice, is one text for many volumes: the code is
     * left alone and the drawing goes back to what it says.
     */
    private void writeBack() {
        if (project == null) {
            // no application, so no code to write into: the drawing is offered as one, in C++
            offerDrawingAsCode();
            return;
        }
        if (last == null) {
            return;
        }
        final Map<Path, List<Rewrite>> edits = new LinkedHashMap<>();
        final List<String> refused = new ArrayList<>();
        final Map<Integer, List<PhysicalVolume>> sharedChanged = new LinkedHashMap<>();
        int changed = 0;
        for (Map.Entry<PhysicalVolume, Vec3> e : drawnPositions.entrySet()) {
            final PhysicalVolume pv = e.getKey();
            final boolean moved = pv.position().distance(e.getValue()) > 1e-9;
            final Vec3 r0 = drawnRotations.get(pv);
            final boolean turned = r0 != null && pv.rotation().distance(r0) > 1e-12;
            if (!moved && !turned) {
                continue;
            }
            changed++;
            final CppGeometry.PlacementText pt = last.placementTexts().get(pv);
            final CppGeometry.PositionText pos = last.positions().get(pv);
            if (pt != null && pt.shared()) {
                sharedChanged.computeIfAbsent(pt.group(), k -> new ArrayList<>()).add(pv);
                continue;
            }
            if (pt != null && pt.transform()) {
                rewrite(edits, pt.file(), new Rewrite(pt.rotStart(), pt.rotEnd(), pt.rotText(),
                    transform3D(pv.rotation(), pv.position(), pv.reflected())));
                continue;
            }
            if (turned) {
                if (pt == null) {
                    refused.add(refusal(pv));
                    continue;
                }
                rewrite(edits, pt.file(), new Rewrite(pt.rotStart(), pt.rotEnd(), pt.rotText(), rotationMatrix(pv.rotation())));
            }
            if (moved) {
                if (pos != null) {
                    rewrite(edits, pos.file(), new Rewrite(pos.start(), pos.end(), pos.text(), threeVector(pv.position())));
                } else if (pt != null && pt.posText() != null) {
                    rewrite(edits, pt.file(), new Rewrite(pt.posStart(), pt.posEnd(), pt.posText(), threeVector(pv.position())));
                } else {
                    refused.add(refusal(pv));
                }
            }
        }
        for (List<PhysicalVolume> group : sharedChanged.values()) {
            writeShared(group, edits, refused);
        }
        final Map<Path, Map<Integer, StringBuilder>> inserts = new LinkedHashMap<>();
        final Map<Path, Set<String>> headers = new LinkedHashMap<>();
        final List<String> added = new ArrayList<>();
        changed += writeDrawn(edits, inserts, headers, refused, added);
        flush(inserts, headers, edits);
        if (changed == 0) {
            // another change made in 3D (a deletion, a volume dragged in the tree): the code stays the truth
            schedule();
            return;
        }
        String done = null;
        for (Map.Entry<Path, List<Rewrite>> e : edits.entrySet()) {
            final CodeTab t = open(e.getKey());
            final Document d = t.getEditorArea().getDocument();
            // last first, so that the earlier offsets hold; overlapping ones (never written by the reading) are skipped
            e.getValue().sort((a, b) -> b.start() - a.start());
            int floor = Integer.MAX_VALUE;
            for (Rewrite r : e.getValue()) {
                if (r.end() > floor) {
                    continue;
                }
                try {
                    if (r.end() <= d.getLength() && d.getText(r.start(), r.end() - r.start()).equals(r.expected())) {
                        d.remove(r.start(), r.end() - r.start());
                        d.insertString(r.start(), r.text(), null);
                        floor = r.start();
                        done = r.expected() + "  ->  " + r.text();
                    }
                } catch (BadLocationException ignored) {
                    // the text moved under us: the next reading redraws what the code says
                }
            }
        }
        if (!refused.isEmpty()) {
            status.setText("computed in the code, not rewritten: " + String.join(", ", refused)
                + "; change the code, the drawing follows it");
        } else if (!added.isEmpty()) {
            status.setText("written into the code: " + String.join(", ", added));
        } else if (done != null) {
            status.setText("written back: " + done);
        }
        if (!inserts.isEmpty()) {
            reparse.restart();   // even with Live 3D off: what was drawn is now the code's
        } else {
            schedule();
        }
    }

    /** The selected placements deleted, one copy of a loop as well: the write-back takes their code out. */
    private void deleteSelection() {
        final List<PhysicalVolume> sel = new ArrayList<>(model.selection());
        if (sel.isEmpty()) {
            return;
        }
        model.edit("Delete " + (sel.size() == 1 ? sel.get(0).name() : sel.size() + " volumes"), () -> {
            for (PhysicalVolume pv : sel) {
                model.geometry.unplace(pv);
            }
        });
    }

    /** A volume the code makes, as drawn now: a change made to it later is told by these. */
    private void noteDrawn(LogicalVolume lv) {
        drawnVolumes.add(lv);
        drawnLooks.put(lv, Look.of(lv));
        noteSolid(lv.solid());
    }

    /** A solid as drawn now, and the solids it is made of. */
    private void noteSolid(Solid s) {
        if (s == null || drawnParams.containsKey(s)) {
            return;
        }
        drawnParams.put(s, params(s));
        for (Solid op : s.operands()) {
            noteSolid(op);
        }
    }

    /** A solid's parameters, and its tables (planes, corners) as "#zplane" and the like. */
    private static Map<String, String> params(Solid s) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (Solid.Param p : s.params()) {
            out.put(p.key, p.expr());
        }
        for (Solid.Table t : s.tables()) {
            final StringBuilder b = new StringBuilder();
            for (String[] row : t.rows()) {
                b.append(String.join(",", row)).append(';');
            }
            out.put("#" + t.element, b.toString());
        }
        return out;
    }

    /**
     * Volumes drawn in 3D since the reading, written into the code where their mother is made, and the
     * characteristics changed in the properties: a solid's parameters in the arguments of its constructor,
     * the material in the G4LogicalVolume's argument, the color, visibility and wireframe in its
     * SetVisAttributes (or a SetVisAttributes written after the volume is made).
     */
    private int writeDrawn(Map<Path, List<Rewrite>> edits, Map<Path, Map<Integer, StringBuilder>> inserts,
                           Map<Path, Set<String>> headers, List<String> refused, List<String> added) {
        final CppGeometry.Links links = last.links();
        int changed = 0;
        final Cuts cuts = new Cuts();
        changed += writeDeleted(cuts, edits, refused, added);
        final Map<String, String> sensitiveNow = new LinkedHashMap<>();
        final List<LogicalVolume> sensitiveGone = new ArrayList<>();
        // new placements in volumes the code makes, by mother (a new volume's own daughters come with it)
        final Map<LogicalVolume, List<PhysicalVolume>> byMother = new LinkedHashMap<>();
        for (PhysicalVolume pv : model.geometry.placements()) {
            if (!drawnPositions.containsKey(pv) && pv.mother() != null && drawnVolumes.contains(pv.mother())) {
                byMother.computeIfAbsent(pv.mother(), k -> new ArrayList<>()).add(pv);
            }
        }
        for (Map.Entry<LogicalVolume, List<PhysicalVolume>> e : byMother.entrySet()) {
            changed++;
            final CppInsert.Code code = insertCode(model.geometry, e.getValue(), e.getKey(),
                (e.getValue().size() == 1 ? e.getValue().get(0).name() : e.getValue().size() + " volumes") + ", drawn in G4code",
                inserts, headers);
            if (code == null) {
                refused.add(e.getValue().get(0).name() + " (no place found in the code for the daughters of "
                    + e.getKey().name() + ")");
                continue;
            }
            added.addAll(code.volumes().isEmpty() ? e.getValue().stream().map(PhysicalVolume::name).toList() : code.volumes());
            sensitiveNow.putAll(code.sensitive());
            // written: the drawing holds it until the code is read again
            for (PhysicalVolume pv : e.getValue()) {
                accept(pv);
            }
        }
        // characteristics of the volumes the code makes
        final Set<LogicalVolume> present = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        present.addAll(model.geometry.volumes());
        for (LogicalVolume lv : new ArrayList<>(drawnVolumes)) {
            if (!present.contains(lv)) {
                continue;
            }
            final Look was = drawnLooks.get(lv), now = Look.of(lv);
            if (was != null && !was.material().equals(now.material())) {
                changed++;
                final CppGeometry.CodeText t = links.materials().get(lv);
                final String expr = CppInsert.materialExpr(now.material(), links.codeMaterials(), model.geometry);
                if (t != null && expr != null) {
                    rewrite(edits, t.file(), new Rewrite(t.start(), t.end(), t.text(), expr));
                    added.add(lv.name() + " in " + now.material());
                } else {
                    refused.add(lv.name() + "'s material (" + (expr == null ? now.material() + " is not NIST's nor the code's"
                        : "given in a loop or by a function") + ")");
                }
            }
            if (was != null && (was.color() != now.color() || was.visible() != now.visible()
                || was.wireframe() != now.wireframe())) {
                changed++;
                final String vis = CppInsert.vis(lv);
                final CppGeometry.CodeText t = links.vis().get(lv);
                final CppGeometry.InsertSite site = links.sites().get(lv);
                if (t != null) {
                    rewrite(edits, t.file(), new Rewrite(t.start(), t.end(), t.text(), vis));
                    added.add(lv.name() + "'s look");
                } else if (site != null) {
                    // drawn as the material says until now: told at the end of the function that makes it
                    final String target = site.topLevel() ? site.variable() : CppInsert.storeLookup(lv);
                    insertAt(inserts, site, site.indent() + target + "->SetVisAttributes(" + vis + ");\n");
                    if (!site.topLevel()) {
                        headers.computeIfAbsent(site.file(), k -> new LinkedHashSet<>()).add("G4LogicalVolumeStore.hh");
                    }
                    headers.computeIfAbsent(site.file(), k -> new LinkedHashSet<>()).add("G4VisAttributes.hh");
                    added.add(lv.name() + "'s look");
                } else {
                    refused.add(lv.name() + "'s look");
                }
            }
            if (was != null && !java.util.Objects.equals(was.sensitive(), now.sensitive())) {
                changed++;
                if (was.sensitive() != null) {
                    sensitiveGone.add(lv);
                }
                if (now.sensitive() != null) {
                    sensitiveNow.put(lv.name(), now.sensitive());
                }
            }
            drawnLooks.put(lv, now);
        }
        // the solids, a boolean's operands as well
        final Set<Solid> solids = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        solids.addAll(model.geometry.solids());
        for (Solid solid : new ArrayList<>(drawnParams.keySet())) {
            if (solids.contains(solid)) {
                changed += writeSolid(solid, links, edits, refused, added);
            }
        }
        changed += writeSensitive(sensitiveNow, sensitiveGone, cuts, inserts, headers, refused, added);
        cuts.flush(edits);
        return changed;
    }

    /**
     * A solid's changed parameters written where the code gives them: each in its argument of the constructor
     * (the others keep the code's variables), a boolean's second solid in its rotation and position arguments,
     * planes and corners in the {...} of their arrays (and the count argument); else the constructor whole.
     */
    private int writeSolid(Solid solid, CppGeometry.Links links, Map<Path, List<Rewrite>> edits, List<String> refused,
                           List<String> added) {
        final Map<String, String> before = drawnParams.get(solid), after = params(solid);
        final List<String> keys = new ArrayList<>();
        for (Map.Entry<String, String> p : after.entrySet()) {
            if (!p.getValue().equals(before.get(p.getKey()))) {
                keys.add(p.getKey());
            }
        }
        if (keys.isEmpty()) {
            return 0;
        }
        drawnParams.put(solid, after);   // a solid shared by volumes is written once
        final List<String> left = new ArrayList<>(keys);
        // a boolean's second solid: its placement in the constructor
        final CppGeometry.BooleanText bt = links.booleans().get(solid);
        final List<String> placing = List.of("x", "y", "z", "rx", "ry", "rz");
        if (bt != null && keys.stream().anyMatch(placing::contains)) {
            final Vec3 rot = new Vec3(solid.v("rx"), solid.v("ry"), solid.v("rz"));
            final Vec3 pos = new Vec3(solid.v("x"), solid.v("y"), solid.v("z"));
            if (bt.rot() != null) {
                rewrite(edits, bt.file(), new Rewrite(bt.rot().start(), bt.rot().end(), bt.rot().text(), rotationMatrix(rot)));
                rewrite(edits, bt.file(), new Rewrite(bt.pos().start(), bt.pos().end(), bt.pos().text(), threeVector(pos)));
            } else if (bt.transform() != null) {
                rewrite(edits, bt.file(), new Rewrite(bt.transform().start(), bt.transform().end(), bt.transform().text(),
                    transform3D(rot, pos, false)));
            } else {
                rewrite(edits, bt.file(), new Rewrite(bt.close(), bt.close() + 1, ")", ", " + rotationMatrix(rot) + ", "
                    + threeVector(pos) + ")"));
            }
            left.removeAll(placing);
        }
        // planes and corners: the arrays they were read from
        final CppGeometry.TableText tt = links.tables().get(solid);
        if (tt != null && left.contains("#" + tt.table())) {
            if (writeTable(solid, tt, edits, refused)) {
                left.remove("#" + tt.table());
            } else {
                return 1;
            }
        }
        final Map<String, CppGeometry.ParamText> args = links.params().get(solid);
        if (!left.isEmpty() && args != null && args.keySet().containsAll(left)) {
            // only the arguments changed: the code's variables in the others stay
            for (String k : left) {
                final CppGeometry.ParamText a = args.get(k);
                final String expr = solid.param(k).expr();
                rewrite(edits, a.text().file(), new Rewrite(a.text().start(), a.text().end(), a.text().text(),
                    a.kind() == 'N' ? integer(expr) : CppInsert.argument(expr, a.factor())));
            }
            left.clear();
        }
        if (!left.isEmpty()) {
            final CppGeometry.CodeText whole = links.solids().get(solid);
            final String now = whole == null ? null : CppInsert.constructor(solid, whole.text(), whole.name());
            if (now == null) {
                refused.add(solid.name() + "'s " + String.join(", ", left));
                return 1;
            }
            rewrite(edits, whole.file(), new Rewrite(whole.start(), whole.end(), whole.text(), now));
        }
        added.add(solid.name() + " " + String.join(", ", keys).replace("#", ""));
        return 1;
    }

    /** A number of sides, of planes: an integer in the code. */
    private static String integer(String expr) {
        try {
            final double v = Double.parseDouble(expr.strip());
            if (v == Math.rint(v)) {
                return String.valueOf((long) v);
            }
        } catch (NumberFormatException ignored) {
            // an expression: as it is
        }
        return CppInsert.cpp(expr);
    }

    /**
     * A table written back in the arrays it was read from, {a, b, c} each; the count argument and an array's
     * written size follow when the rows are more or fewer.
     */
    private boolean writeTable(Solid solid, CppGeometry.TableText tt, Map<Path, List<Rewrite>> edits, List<String> refused) {
        final Solid.Table t = solid.table(tt.table());
        final int rows = t.size();
        final boolean resized = rows != tt.arrays().get(0).text().split(",", -1).length;
        for (int j = 0; j < tt.arrays().size(); j++) {
            final CppGeometry.CodeText a = tt.arrays().get(j);
            final StringBuilder b = new StringBuilder("{");
            for (int r = 0; r < rows; r++) {
                b.append(r > 0 ? ", " : "").append(CppInsert.cpp(t.rows().get(r)[tt.columnOf()[j]]));
            }
            b.append('}');
            if (resized) {
                // G4double z[4] = {...}: the written size follows; a size named by a variable cannot
                final String text = readTexts.get(a.file().toAbsolutePath().normalize());
                final Matcher m = text == null ? null : Pattern.compile("\\[\\s*([^\\]]*?)\\s*\\]\\s*=?\\s*$")
                    .matcher(text.substring(Math.max(0, a.start() - 80), a.start()));
                if (m != null && m.find() && !m.group(1).isEmpty()) {
                    if (!m.group(1).matches("\\d+")) {
                        refused.add(solid.name() + "'s " + tt.table() + " (its arrays' size is " + m.group(1) + ")");
                        return false;
                    }
                    final int at = Math.max(0, a.start() - 80) + m.start(1);
                    rewrite(edits, a.file(), new Rewrite(at, at + m.group(1).length(), m.group(1), String.valueOf(rows)));
                }
            }
            rewrite(edits, a.file(), new Rewrite(a.start(), a.end(), a.text(), b.toString()));
        }
        if (resized && tt.count() != null) {
            rewrite(edits, tt.count().file(), new Rewrite(tt.count().start(), tt.count().end(), tt.count().text(),
                String.valueOf(rows)));
        } else if (resized) {
            refused.add(solid.name() + "'s number of " + tt.table() + "s");
            return false;
        }
        return true;
    }

    /**
     * Volumes made sensitive, or no longer, written in ConstructSDandField(): the SetSensitiveDetector lines
     * of those no longer sensitive taken out; for the others a detector per name and SetSensitiveDetector,
     * in the class's ConstructSDandField() -- added to the class (declared, defined after Construct()) when
     * it has none.
     */
    private int writeSensitive(Map<String, String> now, List<LogicalVolume> gone, Cuts cuts,
                               Map<Path, Map<Integer, StringBuilder>> inserts, Map<Path, Set<String>> headers,
                               List<String> refused, List<String> added) {
        final CppGeometry.Links links = last.links();
        for (LogicalVolume lv : gone) {
            final List<CppGeometry.CodeText> texts = links.sensitiveTexts().get(lv);
            if (texts == null || texts.isEmpty()) {
                refused.add(lv.name() + "'s detector (given in a loop or by a function)");
                continue;
            }
            texts.forEach(cuts::add);
            for (CppGeometry.CodeText t : texts) {
                dropDetector(t, cuts);
            }
            if (!now.containsKey(lv.name())) {
                added.add(lv.name() + " no longer sensitive");
            }
        }
        if (now.isEmpty()) {
            return 0;
        }
        final Set<String> taken = new java.util.HashSet<>();
        for (String text : readTexts.values()) {
            taken.addAll(CppInsert.codeIdentifiers(text));
        }
        final String code = CppInsert.sensitiveCode(now, taken);
        final CppGeometry.InsertSite sd = links.sensitive();
        if (sd != null) {
            insertAt(inserts, sd, CppInsert.indent(code, sd.indent()));
            headers.computeIfAbsent(sd.file(), k -> new LinkedHashSet<>()).addAll(CppInsert.headers(code));
        } else {
            // the class has none: one of its own, defined after Construct(), declared after it in the class
            final CppGeometry.InsertSite c = links.construct();
            final String cc = c == null ? null : readTexts.get(c.file().toAbsolutePath().normalize());
            final Object[] def = cc == null ? null : CppInsert.sdDefinition(cc, c.bodyStart(), c.bodyEnd(), code);
            Path header = null;
            Object[] decl = null;
            for (Map.Entry<Path, String> e : readTexts.entrySet()) {
                decl = links.detectorClass() == null ? null : CppInsert.sdDeclaration(e.getValue(), links.detectorClass());
                if (decl != null) {
                    header = e.getKey();
                    break;
                }
            }
            if (def == null || decl == null) {
                refused.add("the detectors of " + String.join(", ", now.keySet()) + " (no ConstructSDandField() in "
                    + links.detectorClass() + ", and none could be added)");
                return 1;
            }
            insertRaw(inserts, c.file(), (int) def[0], (String) def[1]);
            insertRaw(inserts, header, (int) decl[0], (String) decl[1]);
            headers.computeIfAbsent(c.file(), k -> new LinkedHashSet<>()).addAll(CppInsert.headers(code));
            added.add(links.detectorClass() + "::ConstructSDandField()");
        }
        added.add(String.join(", ", now.keySet()) + " sensitive");
        return 1;
    }

    private static final Pattern SD_ARG = Pattern.compile("SetSensitiveDetector\\s*\\([^,]+,\\s*([A-Za-z_]\\w*)");

    /**
     * The detector a SetSensitiveDetector line gave, when it is one G4code wrote (found by name in G4SDManager,
     * else made) and nothing else uses it: its lines go with the volume's sensitivity.
     */
    private void dropDetector(CppGeometry.CodeText set, Cuts cuts) {
        final Matcher a = SD_ARG.matcher(set.text());
        final String text = readTexts.get(set.file().toAbsolutePath().normalize());
        if (!a.find() || text == null) {
            return;
        }
        final String v = Pattern.quote(a.group(1));
        final Matcher block = Pattern.compile("(?m)^[ \\t]*//[^\\n]*\\n[ \\t]*auto\\* " + v + " = G4SDManager::GetSDMpointer"
            + "\\(\\)->FindSensitiveDetector\\([^\\n]*\\n[ \\t]*if \\(!" + v + "\\) \\{\\n(?:[^\\n]*\\n){1,6}?[ \\t]*\\}[ \\t]*\\n")
            .matcher(text);
        if (!block.find()) {
            return;
        }
        final CppGeometry.CodeText made = new CppGeometry.CodeText(set.file(), block.start(), block.end(),
            text.substring(block.start(), block.end()), null);
        if (cuts.uses(set.file(), a.group(1), made) == 0) {
            cuts.add(made);
        }
    }

    private static void insertRaw(Map<Path, Map<Integer, StringBuilder>> inserts, Path file, int offset, String text) {
        inserts.computeIfAbsent(file, k -> new java.util.TreeMap<>()).computeIfAbsent(offset, k -> new StringBuilder())
            .append(text);
    }

    // ------------------------------------------------------------------
    // Volumes deleted in 3D
    // ------------------------------------------------------------------

    /**
     * Placements deleted in 3D taken out of the code: the statement that made them, when the variable it
     * fills is used nowhere else; one copy of a loop, by its copy number: if (copy != 3) before the
     * statement, or (copy != 3) ? new G4PVPlacement(...) : nullptr when its result is kept. A volume no
     * longer placed goes too (its statement, its SetVisAttributes, what it holds, its solid), when nothing
     * else names its variable.
     */
    private int writeDeleted(Cuts cuts, Map<Path, List<Rewrite>> edits, List<String> refused, List<String> added) {
        final CppGeometry.Statements st = last.links().statements();
        final Set<PhysicalVolume> present = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        present.addAll(model.geometry.placements());
        // the statements of the deleted placements, each with all the placements it makes
        final Map<String, List<PhysicalVolume>> byStatement = new LinkedHashMap<>();
        final Map<String, List<PhysicalVolume>> members = new LinkedHashMap<>();
        int changed = 0;
        for (PhysicalVolume pv : drawnPositions.keySet()) {
            final CppGeometry.CodeText t = st.made().get(pv);
            if (t != null) {
                members.computeIfAbsent(t.file() + "@" + t.start(), k -> new ArrayList<>()).add(pv);
            }
        }
        for (PhysicalVolume pv : new ArrayList<>(drawnPositions.keySet())) {
            if (present.contains(pv)) {
                continue;
            }
            changed++;
            drawnPositions.remove(pv);
            drawnRotations.remove(pv);
            final CppGeometry.CodeText t = st.made().get(pv);
            if (t == null) {
                refused.add(pv.name() + " (placed by code the reading cannot take out)");
                continue;
            }
            byStatement.computeIfAbsent(t.file() + "@" + t.start(), k -> new ArrayList<>()).add(pv);
        }
        final Set<LogicalVolume> unplaced = new LinkedHashSet<>();
        for (Map.Entry<String, List<PhysicalVolume>> e : byStatement.entrySet()) {
            final List<PhysicalVolume> gone = e.getValue(), all = members.get(e.getKey());
            final CppGeometry.CodeText t = st.made().get(gone.get(0));
            final String names = gone.size() == 1 ? gone.get(0).name() : gone.size() + " copies of " + gone.get(0).name();
            if (gone.size() == all.size()) {
                if (t.name() != null && cuts.uses(t.file(), t.name(), t) > 0) {
                    refused.add(names + " (its variable " + t.name() + " is used elsewhere)");
                    continue;
                }
                cuts.add(t);
                gone.forEach(pv -> unplaced.add(pv.logical()));
                added.add(names + " taken out");
                continue;
            }
            // some copies of a loop: told apart by their copy numbers
            if (!excludeCopies(gone, all, t, edits, refused)) {
                continue;
            }
            added.add(names + " left out of the loop");
        }
        // volumes no longer placed anywhere, and what they hold, when nothing else names them
        for (LogicalVolume lv : unplaced) {
            dropVolume(lv, present, cuts, added);
        }
        return changed;
    }

    private static final Pattern IF_COPIES = Pattern.compile("if\\s*\\(([^()]*)\\)\\s*$");
    private static final Pattern TERNARY_COPIES = Pattern.compile("\\(([^()]*)\\)\\s*\\?\\s*$");

    /** Copies of a loop left out by their copy numbers; an exclusion written before is extended. */
    private boolean excludeCopies(List<PhysicalVolume> gone, List<PhysicalVolume> all, CppGeometry.CodeText t,
                                  Map<Path, List<Rewrite>> edits, List<String> refused) {
        final CppGeometry.PlacementText pt = last.placementTexts().get(gone.get(0));
        final String copy = pt == null ? null : pt.copyText();
        if (copy == null) {
            refused.add(gone.get(0).name() + " (a copy of a loop with no copy number to tell it by)");
            return false;
        }
        final Set<Integer> out = new java.util.TreeSet<>();
        gone.forEach(pv -> out.add(pv.copyNumber()));
        for (PhysicalVolume pv : all) {
            if (!gone.contains(pv) && out.contains(pv.copyNumber())) {
                refused.add(gone.get(0).name() + " (its copies share the copy number " + pv.copyNumber() + ")");
                return false;
            }
        }
        final String text = readTexts.get(t.file().toAbsolutePath().normalize());
        final CppGeometry.CodeText call = last.links().statements().calls().get(gone.get(0));
        if (text == null || call == null) {
            refused.add(gone.get(0).name());
            return false;
        }
        final boolean alone = call.start() == t.start();   // new G4PVPlacement(...); its result not kept
        final int at = alone ? t.start() : call.start();
        final int lineStart = text.lastIndexOf('\n', Math.max(0, at - 1)) + 1;
        final Matcher m = (alone ? IF_COPIES : TERNARY_COPIES).matcher(text.substring(lineStart, at));
        final String term = copy.contains(" ") ? "(" + copy + ")" : copy;
        if (m.find()) {
            // an exclusion of earlier deletes: its copies kept out, these added
            final List<String> terms = new ArrayList<>(List.of(m.group(1).split("\\s*&&\\s*")));
            for (String c : terms) {
                if (!c.strip().matches(Pattern.quote(term) + "\\s*!=\\s*-?\\d+")) {
                    refused.add(gone.get(0).name() + " (its statement has a condition of its own)");
                    return false;
                }
            }
            for (int c : out) {
                terms.add(term + " != " + c);
            }
            final int cs = lineStart + m.start(1);
            rewrite(edits, t.file(), new Rewrite(cs, cs + m.group(1).length(), m.group(1), String.join(" && ", terms)));
            return true;
        }
        final List<String> terms = new ArrayList<>();
        for (int c : out) {
            terms.add(term + " != " + c);
        }
        final String cond = String.join(" && ", terms);
        if (alone) {
            final int open = text.indexOf('(', t.start());
            final String head = text.substring(t.start(), open + 1);
            rewrite(edits, t.file(), new Rewrite(t.start(), open + 1, head, "if (" + cond + ") " + head));
        } else {
            rewrite(edits, t.file(), new Rewrite(call.start(), call.end(), call.text(), "(" + cond + ") ? " + call.text()
                + " : nullptr"));
        }
        return true;
    }

    /**
     * A volume no longer placed taken out with what it holds: its statement, its SetVisAttributes and
     * SetSensitiveDetector, its daughters' placements; then its solid. Each only when its variable is named
     * nowhere else (a member like fScoringVolume keeps it).
     */
    private void dropVolume(LogicalVolume lv, Set<PhysicalVolume> present, Cuts cuts, List<String> added) {
        for (PhysicalVolume pv : present) {
            if (pv.logical() == lv) {
                return;   // still placed elsewhere
            }
        }
        final CppGeometry.Links links = last.links();
        final CppGeometry.CodeText made = links.statements().made().get(lv);
        if (made == null || made.name() == null) {
            return;
        }
        final List<CppGeometry.CodeText> with = new ArrayList<>(List.of(made));
        with.addAll(links.statements().vis().getOrDefault(lv, List.of()));
        with.addAll(links.sensitiveTexts().getOrDefault(lv, List.of()));
        final List<PhysicalVolume> held = new ArrayList<>();
        for (PhysicalVolume d : present) {
            if (d.mother() == lv) {
                final CppGeometry.CodeText t = links.statements().made().get(d);
                if (t == null) {
                    return;   // a daughter placed by code that cannot be taken out: the volume stays
                }
                if (!with.contains(t)) {
                    with.add(t);
                }
                held.add(d);
            }
        }
        if (cuts.uses(made.file(), made.name(), with.toArray(new CppGeometry.CodeText[0])) > 0) {
            return;
        }
        with.forEach(cuts::add);
        added.add("its volume " + lv.name());
        final Set<PhysicalVolume> still = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        still.addAll(present);
        still.removeAll(held);
        for (PhysicalVolume d : held) {
            dropVolume(d.logical(), still, cuts, added);
        }
        dropSolid(lv.solid(), lv, cuts);
    }

    private void dropSolid(Solid s, LogicalVolume leaving, Cuts cuts) {
        if (s == null) {
            return;
        }
        for (LogicalVolume user : model.geometry.users(s)) {
            if (user != leaving && !cuts.dropped(user)) {
                return;
            }
        }
        final CppGeometry.CodeText made = last.links().statements().made().get(s);
        if (made == null || made.name() == null || cuts.uses(made.file(), made.name(), made) > 0) {
            return;
        }
        cuts.add(made);
        for (Solid op : s.operands()) {
            dropSolid(op, leaving, cuts);
        }
    }

    /**
     * Statements to take out, each with its whole lines when it has them to itself (its indentation, its
     * trailing comment, its line break), and the uses of a variable outside of them.
     */
    private final class Cuts {
        private final Map<Path, List<int[]>> spans = new LinkedHashMap<>();
        private final List<CppGeometry.CodeText> taken = new ArrayList<>();
        private final Map<Path, String> blanked = new HashMap<>();

        void add(CppGeometry.CodeText t) {
            if (taken.contains(t)) {
                return;
            }
            taken.add(t);
            final String text = readTexts.get(t.file().toAbsolutePath().normalize());
            if (text != null) {
                spans.computeIfAbsent(t.file(), k -> new ArrayList<>()).add(lines(text, t.start(), t.end()));
            }
        }

        /** A volume whose statement is taken out. */
        boolean dropped(LogicalVolume lv) {
            final CppGeometry.CodeText t = last.links().statements().made().get(lv);
            return t != null && taken.contains(t);
        }

        /** How often a variable is named in the code, comments and strings left out, outside these statements and those taken. */
        int uses(Path file, String var, CppGeometry.CodeText... also) {
            final Pattern word = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(var) + "(?![A-Za-z0-9_])");
            int n = 0;
            for (Map.Entry<Path, String> e : readTexts.entrySet()) {
                final String code = blanked.computeIfAbsent(e.getKey(), k -> blank(e.getValue()));
                final Matcher m = word.matcher(code);
                while (m.find()) {
                    if (!inside(e.getKey(), m.start(), also)) {
                        n++;
                    }
                }
            }
            return n;
        }

        private boolean inside(Path file, int at, CppGeometry.CodeText... also) {
            for (CppGeometry.CodeText t : also) {
                if (t.file().toAbsolutePath().normalize().equals(file) && at >= t.start() && at < t.end()) {
                    return true;
                }
            }
            for (CppGeometry.CodeText t : taken) {
                if (t.file().toAbsolutePath().normalize().equals(file) && at >= t.start() && at < t.end()) {
                    return true;
                }
            }
            return false;
        }

        void flush(Map<Path, List<Rewrite>> edits) {
            for (Map.Entry<Path, List<int[]>> e : spans.entrySet()) {
                final String text = readTexts.get(e.getKey().toAbsolutePath().normalize());
                final List<int[]> list = new ArrayList<>(e.getValue());
                list.sort((a, b) -> a[0] - b[0]);
                int[] cur = null;
                final List<int[]> merged = new ArrayList<>();
                for (int[] sp : list) {
                    if (cur != null && (sp[0] <= cur[1] || text.substring(cur[1], sp[0]).isBlank())) {
                        cur[1] = Math.max(cur[1], sp[1]);
                    } else {
                        cur = sp.clone();
                        merged.add(cur);
                    }
                }
                for (int[] sp : merged) {
                    // a blank line before and after: one of them goes with the statements
                    final boolean blankBefore = sp[0] >= 2 && text.charAt(sp[0] - 1) == '\n'
                        && text.substring(text.lastIndexOf('\n', sp[0] - 2) + 1, sp[0] - 1).isBlank();
                    final int eol = text.indexOf('\n', sp[1]);
                    if (blankBefore && sp[1] > 0 && text.charAt(sp[1] - 1) == '\n' && eol >= 0
                        && text.substring(sp[1], eol).isBlank()) {
                        sp[1] = eol + 1;
                    }
                    rewrite(edits, e.getKey(), new Rewrite(sp[0], sp[1], text.substring(sp[0], sp[1]), ""));
                }
            }
        }
    }

    /** A statement's span, grown to its whole lines when it has them to itself. */
    static int[] lines(String text, int start, int end) {
        int a = start;
        while (a > 0 && (text.charAt(a - 1) == ' ' || text.charAt(a - 1) == '\t')) {
            a--;
        }
        final boolean ownStart = a == 0 || text.charAt(a - 1) == '\n';
        int b = end;
        while (b < text.length() && (text.charAt(b) == ' ' || text.charAt(b) == '\t')) {
            b++;
        }
        if (text.startsWith("//", b)) {
            final int eol = text.indexOf('\n', b);
            b = eol < 0 ? text.length() : eol;
        }
        if (b < text.length() && text.charAt(b) == '\r') {
            b++;
        }
        final boolean ownEnd = b >= text.length() || text.charAt(b) == '\n';
        if (ownStart && ownEnd) {
            return new int[] {a, Math.min(text.length(), b + 1)};
        }
        return new int[] {start, end};   // it shares its line: the statement alone goes
    }

    /** Code with its comments, strings and characters turned to spaces, every offset kept. */
    static String blank(String text) {
        final char[] c = text.toCharArray();
        int i = 0;
        while (i < c.length) {
            if (c[i] == '/' && i + 1 < c.length && c[i + 1] == '/') {
                while (i < c.length && c[i] != '\n') {
                    c[i++] = ' ';
                }
            } else if (c[i] == '/' && i + 1 < c.length && c[i + 1] == '*') {
                while (i < c.length && !(c[i] == '*' && i + 1 < c.length && c[i + 1] == '/')) {
                    c[i] = c[i] == '\n' ? '\n' : ' ';
                    i++;
                }
                for (int k = 0; k < 2 && i < c.length; k++) {
                    c[i++] = ' ';
                }
            } else if (c[i] == '"' || c[i] == '\'') {
                final char q = c[i];
                c[i++] = ' ';
                while (i < c.length && c[i] != q && c[i] != '\n') {
                    if (c[i] == '\\' && i + 1 < c.length) {
                        c[i++] = ' ';
                    }
                    c[i++] = ' ';
                }
                if (i < c.length && c[i] == q) {
                    c[i++] = ' ';
                }
            } else {
                i++;
            }
        }
        return new String(c);
    }

    /** A placement written into the code: no longer new, until the code is read again. */
    private void accept(PhysicalVolume pv) {
        drawnPositions.put(pv, pv.position());
        drawnRotations.put(pv, pv.rotation());
        noteDrawn(pv.logical());
        for (PhysicalVolume d : model.geometry.placements()) {
            if (d.mother() == pv.logical() && !drawnPositions.containsKey(d)) {
                accept(d);
            }
        }
    }

    /**
     * The code placing volumes of a design (this drawing's, or G4editor's) in a volume the code makes,
     * queued at the end of the function that makes that volume: its variable when it is in reach there,
     * else Geant4's store of logical volumes by name. Null when the code gives no such place.
     */
    private CppInsert.Code insertCode(Geometry design, List<PhysicalVolume> pvs, LogicalVolume mother, String comment,
                                      Map<Path, Map<Integer, StringBuilder>> inserts, Map<Path, Set<String>> headers) {
        final CppGeometry.Links links = last.links();
        CppGeometry.InsertSite site = links.sites().get(mother);
        String motherExpr;
        if (site != null && site.topLevel()) {
            motherExpr = site.variable();
        } else {
            if (site == null && model.geometry.world() != null) {
                site = links.sites().get(model.geometry.world());
            }
            if (site == null) {
                site = links.construct();
            }
            if (site == null) {
                return null;
            }
            motherExpr = CppInsert.storeLookup(mother);
        }
        final CppGeometry.InsertSite at = site;
        final Set<String> taken = new java.util.HashSet<>();
        for (String text : readTexts.values()) {
            taken.addAll(CppInsert.codeIdentifiers(text));
        }
        // volumes the code already makes are reached, not written again
        final Function<LogicalVolume, String> known = design != model.geometry ? lv -> null : lv -> {
            if (!drawnVolumes.contains(lv)) {
                return null;
            }
            final CppGeometry.InsertSite s = links.sites().get(lv);
            return s != null && s.topLevel() && s.file().equals(at.file()) && s.bodyStart() == at.bodyStart()
                ? s.variable() : CppInsert.storeLookup(lv);
        };
        final CppInsert.Code code = new CppInsert(design, taken, links.codeMaterials(), known)
            .place(pvs, motherExpr, at.indent(), comment);
        insertAt(inserts, at, code.text() + "\n");   // a blank line after, before what follows
        headers.computeIfAbsent(at.file(), k -> new LinkedHashSet<>()).addAll(code.headers());
        if (code.text().contains("G4LogicalVolumeStore::")) {
            headers.get(at.file()).add("G4LogicalVolumeStore.hh");
        }
        return code;
    }

    private static void insertAt(Map<Path, Map<Integer, StringBuilder>> inserts, CppGeometry.InsertSite at, String text) {
        final StringBuilder b = inserts.computeIfAbsent(at.file(), k -> new java.util.TreeMap<>())
            .computeIfAbsent(at.offset(), k -> new StringBuilder(at.midLine() ? "\n" : ""));
        b.append(text);
    }

    /**
     * The queued code as rewrites: each written before the line it goes in front of (that line, as read,
     * must still be there), and the #include lines its classes need after the file's last one.
     */
    private void flush(Map<Path, Map<Integer, StringBuilder>> inserts, Map<Path, Set<String>> headers,
                       Map<Path, List<Rewrite>> edits) {
        for (Map.Entry<Path, Map<Integer, StringBuilder>> f : inserts.entrySet()) {
            final String text = readTexts.get(f.getKey().toAbsolutePath().normalize());
            if (text == null) {
                continue;
            }
            for (Map.Entry<Integer, StringBuilder> e : f.getValue().entrySet()) {
                rewrite(edits, f.getKey(), before(text, e.getKey(), e.getValue().toString()));
            }
            final Object[] inc = CppInsert.includes(text, headers.getOrDefault(f.getKey(), Set.of()));
            if (inc != null) {
                rewrite(edits, f.getKey(), before(text, (int) inc[0], (String) inc[1]));
            }
        }
    }

    private static Rewrite before(String text, int at, String insert) {
        final int eol = text.indexOf('\n', at);
        final String line = text.substring(at, eol < 0 ? text.length() : eol);
        return new Rewrite(at, at + line.length(), line, insert + line);
    }

    /**
     * Volumes of a G4editor design written into the code, all they hold with them, in the volume selected
     * here (else the world): the volumes, their solids and materials, colors, rotations, copies.
     */
    void insertDesign(Geometry design, List<PhysicalVolume> pvs, String from) {
        if (last == null || project == null || model.geometry.world() == null) {
            say("Open a Geant4 application first: the volumes are written into its DetectorConstruction");
            return;
        }
        final LogicalVolume mother = model.primary() != null ? model.primary().logical() : model.geometry.world();
        final Map<Path, List<Rewrite>> edits = new LinkedHashMap<>();
        final Map<Path, Map<Integer, StringBuilder>> inserts = new LinkedHashMap<>();
        final Map<Path, Set<String>> headers = new LinkedHashMap<>();
        final CppInsert.Code code = insertCode(design, pvs, mother, (pvs.size() == 1 ? pvs.get(0).name() : pvs.size()
            + " volumes") + " from G4editor (" + from + ")", inserts, headers);
        if (code == null) {
            say("No place found in the code for the daughters of " + mother.name());
            return;
        }
        final List<String> refused = new ArrayList<>(), notes = new ArrayList<>();
        final Cuts cuts = new Cuts();
        writeSensitive(code.sensitive(), List.of(), cuts, inserts, headers, refused, notes);
        if (!refused.isEmpty()) {
            say("Not written: " + String.join(", ", refused));
        }
        flush(inserts, headers, edits);
        int written = 0;
        for (Map.Entry<Path, List<Rewrite>> e : edits.entrySet()) {
            final CodeTab t = open(e.getKey());
            final Document d = t.getEditorArea().getDocument();
            e.getValue().sort((a, b) -> b.start() - a.start());
            for (Rewrite r : e.getValue()) {
                try {
                    if (r.end() <= d.getLength() && d.getText(r.start(), r.end() - r.start()).equals(r.expected())) {
                        d.remove(r.start(), r.end() - r.start());
                        d.insertString(r.start(), r.text(), null);
                        written++;
                    }
                } catch (BadLocationException ignored) {
                    // the code changed since it was read: nothing is written
                }
            }
        }
        if (written == 0) {
            say("The code changed since it was read: draw it again (F6), then insert");
            return;
        }
        status.setText("written into the code, in " + mother.name() + ": " + String.join(", ", code.volumes()));
        say("Inserted from G4editor into " + mother.name() + ": " + String.join(", ", code.volumes()));
        toFront();
        reparse.restart();
    }

    /** The open G4code window, if any. */
    // what the other windows (and the tests) see of this one
    Viewport viewport() {
        return vp;
    }

    SphereLive physics() {
        return physics;
    }

    SphereCreo.Ribbon ribbonBar() {
        return ribbon;
    }

    /** What is shown past the end of each line, by file. */
    Map<Path, Map<Integer, String>> lineValues() {
        return inlays;
    }

    /** The text of a file's editor, or null when it is not open. */
    String editorText(Path p) {
        final CodeTab t = tabOf(p);
        return t == null ? null : t.getEditorArea().getText();
    }

    static G4CodeFrame window() {
        return shared != null && shared.isDisplayable() ? shared : null;
    }

    /**
     * Copies made by one placement run in a loop. All of them shifted alike: the loop's position is
     * shifted, (pos) + G4ThreeVector(d), or G4Translate3D(d) * (transform). Some of them moved or turned:
     * an exception is written for each by its copy number, (icrys == 5 ? G4ThreeVector(...) : pos), the
     * exceptions of earlier moves kept and updated. Copies that share their copy number cannot be told apart.
     */
    private void writeShared(List<PhysicalVolume> changed, Map<Path, List<Rewrite>> edits, List<String> refused) {
        final CppGeometry.PlacementText pt = last.placementTexts().get(changed.get(0));
        final List<PhysicalVolume> members = new ArrayList<>();
        for (Map.Entry<PhysicalVolume, CppGeometry.PlacementText> e : last.placementTexts().entrySet()) {
            if (e.getValue().group() == pt.group()) {
                members.add(e.getKey());
            }
        }
        // the whole loop shifted by one vector, nothing turned
        Vec3 shift = null;
        boolean alike = changed.size() == members.size();
        for (PhysicalVolume pv : changed) {
            final Vec3 d = pv.position().sub(drawnPositions.get(pv));
            final Vec3 r0 = drawnRotations.get(pv);
            if (r0 != null && pv.rotation().distance(r0) > 1e-12) {
                alike = false;
            }
            if (shift == null) {
                shift = d;
            } else if (shift.distance(d) > 1e-9) {
                alike = false;
            }
        }
        if (alike && shift != null) {
            if (pt.transform()) {
                rewrite(edits, pt.file(), new Rewrite(pt.rotStart(), pt.rotEnd(), pt.rotText(), shiftTransform(pt.rotText(),
                    shift)));
            } else if (pt.posText() != null) {
                rewrite(edits, pt.file(), new Rewrite(pt.posStart(), pt.posEnd(), pt.posText(), shiftVector(pt.posText(),
                    shift)));
            } else {
                refused.add(refusal(changed.get(0)));
            }
            return;
        }
        final Set<Integer> copies = new java.util.HashSet<>();
        for (PhysicalVolume pv : members) {
            if (!copies.add(pv.copyNumber())) {
                refused.add(refusal(changed.get(0)) + ": its copies share their copy number, give each its own to move one");
                return;
            }
        }
        if (pt.copyText() == null) {
            refused.add(refusal(changed.get(0)) + ": its copy number is not given");
            return;
        }
        final String cond = pt.copyText().matches("[A-Za-z_][\\w.\\->\\[\\]]*") ? pt.copyText() : "(" + pt.copyText() + ")";
        if (pt.transform()) {
            final Chain chain = Chain.parse(pt.rotText(), cond);
            for (PhysicalVolume pv : changed) {
                chain.values.put(pv.copyNumber(), transform3D(pv.rotation(), pv.position(), pv.reflected()));
            }
            rewrite(edits, pt.file(), new Rewrite(pt.rotStart(), pt.rotEnd(), pt.rotText(), chain.text()));
            return;
        }
        final Chain rot = Chain.parse(pt.rotText(), cond), pos = pt.posText() == null ? null : Chain.parse(pt.posText(), cond);
        boolean turned = false, moved = false;
        for (PhysicalVolume pv : changed) {
            final Vec3 r0 = drawnRotations.get(pv);
            if (r0 != null && pv.rotation().distance(r0) > 1e-12) {
                rot.values.put(pv.copyNumber(), rotationMatrix(pv.rotation()));
                turned = true;
            }
            if (pv.position().distance(drawnPositions.get(pv)) > 1e-9) {
                if (pos == null) {
                    refused.add(refusal(pv));
                    continue;
                }
                pos.values.put(pv.copyNumber(), threeVector(pv.position()));
                moved = true;
            }
        }
        if (turned) {
            rewrite(edits, pt.file(), new Rewrite(pt.rotStart(), pt.rotEnd(), pt.rotText(), rot.text()));
        }
        if (moved) {
            rewrite(edits, pt.file(), new Rewrite(pt.posStart(), pt.posEnd(), pt.posText(), pos.text()));
        }
    }

    /** Exceptions by copy number, as G4code writes them: (c == 3 ? A : c == 7 ? B : original). */
    static final class Chain {
        final String cond;
        String orig;
        final Map<Integer, String> values = new java.util.TreeMap<>();

        private Chain(String cond, String orig) {
            this.cond = cond;
            this.orig = orig;
        }

        static Chain parse(String text, String cond) {
            final Chain c = new Chain(cond, text);
            if (!text.startsWith("(") || !text.endsWith(")")) {
                return c;
            }
            String inner = text.substring(1, text.length() - 1);
            final String head = cond + " == ";
            final Map<Integer, String> found = new LinkedHashMap<>();
            while (inner.startsWith(head)) {
                final int q = inner.indexOf(" ? ", head.length());
                if (q < 0) {
                    return c;
                }
                final int copy;
                try {
                    copy = Integer.parseInt(inner.substring(head.length(), q).strip());
                } catch (NumberFormatException e) {
                    return c;
                }
                int depth = 0, colon = -1;
                for (int i = q + 3; i < inner.length(); i++) {
                    final char ch = inner.charAt(i);
                    if (ch == '(') {
                        depth++;
                    } else if (ch == ')') {
                        depth--;
                    } else if (depth == 0 && inner.startsWith(" : ", i)) {
                        colon = i;
                        break;
                    }
                }
                if (colon < 0) {
                    return c;
                }
                found.put(copy, inner.substring(q + 3, colon));
                inner = inner.substring(colon + 3);
            }
            if (!found.isEmpty()) {
                c.orig = inner;
                c.values.putAll(found);
            }
            return c;
        }

        String text() {
            if (values.isEmpty()) {
                return orig;
            }
            final StringBuilder b = new StringBuilder("(");
            for (Map.Entry<Integer, String> e : values.entrySet()) {
                b.append(cond).append(" == ").append(e.getKey()).append(" ? ").append(e.getValue()).append(" : ");
            }
            return b.append(orig).append(')').toString();
        }
    }

    private static final Pattern SHIFTED = Pattern.compile("^\\((.*)\\) \\+ G4ThreeVector\\(([^()]*)\\)$");
    private static final Pattern TRANSLATED = Pattern.compile("^G4Translate3D\\(([^()]*)\\) \\* \\((.*)\\)$");

    /** pos shifted by d: (pos) + G4ThreeVector(d), an earlier shift of G4code's added to. */
    static String shiftVector(String text, Vec3 d) {
        final Matcher m = SHIFTED.matcher(text);
        if (m.matches()) {
            final Vec3 before = components(m.group(2));
            if (before != null) {
                final Vec3 total = before.add(d);
                return total.length() < 1e-9 ? m.group(1) : "(" + m.group(1) + ") + " + threeVector(total);
            }
        }
        return "(" + text + ") + " + threeVector(d);
    }

    /** A transform moved by d in its mother: G4Translate3D(d) * (transform), an earlier one added to. */
    static String shiftTransform(String text, Vec3 d) {
        final Matcher m = TRANSLATED.matcher(text);
        if (m.matches()) {
            final Vec3 before = components(m.group(1));
            if (before != null) {
                final Vec3 total = before.add(d);
                return total.length() < 1e-9 ? m.group(2) : "G4Translate3D(" + vectorArgs(total) + ") * (" + m.group(2) + ")";
            }
        }
        return "G4Translate3D(" + vectorArgs(d) + ") * (" + text + ")";
    }

    /** "1 * cm, 0, -2 * mm" read back as a vector in mm; null when a component is not a number with a unit. */
    private static Vec3 components(String args) {
        final String[] p = args.split(",");
        if (p.length != 3) {
            return null;
        }
        try {
            return new Vec3(com.sphere.core.geant4.Expr.eval(p[0].strip(), com.sphere.core.geant4.Expr.NO_VARIABLES),
                com.sphere.core.geant4.Expr.eval(p[1].strip(), com.sphere.core.geant4.Expr.NO_VARIABLES),
                com.sphere.core.geant4.Expr.eval(p[2].strip(), com.sphere.core.geant4.Expr.NO_VARIABLES));
        } catch (com.sphere.core.geant4.GeometryException e) {
            return null;
        }
    }

    private static String vectorArgs(Vec3 v) {
        final String s = threeVector(v);
        return s.substring("G4ThreeVector(".length(), s.length() - 1);
    }

    private static void rewrite(Map<Path, List<Rewrite>> edits, Path file, Rewrite r) {
        edits.computeIfAbsent(file, k -> new ArrayList<>()).add(r);
    }

    private String refusal(PhysicalVolume pv) {
        final CppGeometry.Origin o = last.origin(pv);
        return pv.name() + (o == null ? "" : " (line " + o.line() + ")");
    }

    /**
     * The frame rotation of a placement (GDML's angles: Rz Ry Rx, what G4PVPlacement's
     * pRot holds) as C++: rotateX, then Y, then Z, each premultiplying as CLHEP does.
     */
    static String rotationMatrix(Vec3 gdml) {
        final String chain = rotations(new double[] {gdml.x(), gdml.y(), gdml.z()}, new char[] {'X', 'Y', 'Z'}, 1);
        return chain.isEmpty() ? "nullptr" : "new G4RotationMatrix(G4RotationMatrix()" + chain + ")";
    }

    /**
     * A G4Transform3D holds the volume's own rotation, the inverse of the frame's: Rz(-z) first, then Y,
     * then X; a mirrored placement keeps its mirror through z = 0, applied first.
     */
    static String transform3D(Vec3 gdml, Vec3 position, boolean reflected) {
        final String chain = rotations(new double[] {gdml.z(), gdml.y(), gdml.x()}, new char[] {'Z', 'Y', 'X'}, -1);
        return "G4Transform3D(G4RotationMatrix()" + chain + ", " + threeVector(position) + ")"
            + (reflected ? " * G4ReflectZ3D()" : "");
    }

    private static String rotations(double[] radians, char[] axes, int sign) {
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            final double deg = sign * Math.toDegrees(radians[i]);
            if (Math.abs(deg) > 1e-9) {
                b.append(".rotate").append(axes[i]).append('(').append(CppGeometry.fmt(deg)).append(" * deg)");
            }
        }
        return b.toString();
    }

    /** "G4ThreeVector(0, 2 * cm, -7 * cm)": centimeters when every coordinate is a whole number of them. */
    static String threeVector(Vec3 p) {
        final double[] v = {p.x(), p.y(), p.z()};
        boolean cm = false, allCm = true;
        for (double x : v) {
            if (Math.abs(x) > 1e-9) {
                cm = true;
                if (Math.abs(x / 10 - Math.rint(x / 10)) > 1e-9) {
                    allCm = false;
                }
            }
        }
        final String unit = cm && allCm ? "cm" : "mm";
        final double u = unit.equals("cm") ? 10 : 1;
        final StringBuilder b = new StringBuilder("G4ThreeVector(");
        for (int i = 0; i < 3; i++) {
            b.append(i > 0 ? ", " : "");
            b.append(Math.abs(v[i]) < 1e-9 ? "0" : CppGeometry.fmt(v[i] / u) + " * " + unit);
        }
        return b.append(')').toString();
    }

    // ==================================================================
    // Inspector
    // ==================================================================

    private void inspect() {
        final PhysicalVolume pv = model.primary();
        final LogicalVolume lv = pv != null ? pv.logical() : model.focus() instanceof LogicalVolume l ? l : null;
        if (lv == null) {
            final Geometry g = model.geometry;
            inspector.setText("<html><body style='font-family:sans-serif;font-size:11px'>"
                + (g.world() == null ? "No detector read yet." : "<b>" + g.volumes().size() + "</b> volumes, <b>"
                + g.placements().size() + "</b> placements, <b>" + g.instances().size() + "</b> copies drawn."
                + "<br><br>Click a volume in 3D or in Volumes to see it here and its line in the code; put the caret"
                + " on a G4PVPlacement line to select what it places. Drag a selected volume to move it: a position"
                + " written once as G4ThreeVector(...) is rewritten in the code.")
                + "</body></html>");
            return;
        }
        final StringBuilder b = new StringBuilder("<html><body style='font-family:sans-serif;font-size:11px'>");
        if (pv != null) {
            b.append("<div style='font-size:13px'><b>").append(ApiBrowser.esc(pv.name())).append("</b> copy ")
             .append(pv.copyNumber()).append(" in ").append(ApiBrowser.esc(pv.mother().name())).append("</div>");
            final Vec3 p = pv.position(), r = pv.rotation();
            b.append("position ").append(len(p.x())).append(", ").append(len(p.y())).append(", ").append(len(p.z()));
            if (r.length() > 1e-12) {
                b.append("<br>rotation (GDML) ").append(deg(r.x())).append(", ").append(deg(r.y())).append(", ")
                 .append(deg(r.z()));
            }
            link(b, "placed", last == null ? null : last.origin(pv));
            final CppGeometry.PlacementText ptx = last == null ? null : last.placementTexts().get(pv);
            if (ptx != null && ptx.shared()) {
                b.append("<br><span style='font-style:italic'>placed in a loop").append(ptx.copyText() == null ? ""
                    : ", copy number " + ApiBrowser.esc(ptx.copyText())).append(": moving or turning this copy writes an"
                    + " exception for it; all its copies moved alike shift the loop</span>");
            } else if (last != null && last.positions().containsKey(pv)) {
                b.append("<br><span style='font-style:italic'>move it (M) or turn it (R) in 3D: the code is rewritten</span>");
            } else if (last != null && last.placementTexts().containsKey(pv)) {
                b.append("<br><span style='font-style:italic'>turn it (R) or move it (M) in 3D: its G4PVPlacement arguments"
                    + " are rewritten</span>");
            } else if (last != null && last.origin(pv) != null) {
                b.append("<br><span style='font-style:italic'>placed in a loop or a method called twice: change the code to"
                    + " move it</span>");
            }
            b.append("<hr>");
        }
        b.append("<b>").append(ApiBrowser.esc(lv.name())).append("</b> (G4LogicalVolume)");
        link(b, "made", last == null ? null : last.origin(lv));
        final Solid s = lv.solid();
        if (s != null) {
            b.append("<br><br><a href='class:").append(s.g4Class()).append("'>").append(s.g4Class()).append("</a> \"")
             .append(ApiBrowser.esc(s.name())).append("\"");
            link(b, "made", last == null ? null : last.origin(s));
            b.append("<table cellspacing=0 cellpadding=1>");
            for (Solid.Param prm : s.params()) {
                b.append("<tr><td style='padding-right:8px'>").append(ApiBrowser.esc(prm.label)).append("</td><td>")
                 .append(ApiBrowser.esc(prm.expr())).append("</td></tr>");
            }
            b.append("</table>");
        }
        final Material m = model.geometry.materials().material(lv.material());
        b.append("<br><b>").append(ApiBrowser.esc(lv.material())).append("</b>");
        if (m != null) {
            b.append(String.format(Locale.ROOT, "<br>density %.4g g/cm3, X0 %s, lambda_I %s", m.densityGcm3(),
                Units.best(m.radiationLength(), Units.Category.LENGTH),
                Units.best(m.nuclearInteractionLength(), Units.Category.LENGTH)));
            if (s != null && s.error() == null) {
                final double vol = s.cubicVolume();
                double own = vol;
                for (PhysicalVolume d : lv.daughters()) {
                    if (d.logical().solid() != null) {
                        own -= d.logical().solid().cubicVolume() * Math.max(1, d.copies());
                    }
                }
                b.append(String.format(Locale.ROOT, "<br>volume %.4g cm3, mass of its own material %s", vol / 1000,
                    Units.best(Math.max(0, own) * m.density(), Units.Category.MASS)));
            }
        } else {
            b.append(" <span style='color:#c0392b'>unknown material</span>");
        }
        b.append("</body></html>");
        inspector.setText(b.toString());
        inspector.setCaretPosition(0);
    }

    private static void link(StringBuilder b, String what, CppGeometry.Origin o) {
        if (o != null) {
            b.append(" &middot; ").append(what).append(" at <a href='goto:").append(o.file()).append('|').append(o.line())
             .append("'>").append(o.file().getFileName()).append(':').append(o.line()).append("</a>");
        }
    }

    private static String len(double mm) {
        return Units.best(mm, Units.Category.LENGTH);
    }

    private static String deg(double rad) {
        return CppGeometry.fmt(Math.toDegrees(rad)) + " deg";
    }

    // ==================================================================
    // Macros: every line checked as G4UImanager would, while typed
    // ==================================================================

    private final transient List<Problem> macroProblems = new ArrayList<>();

    private void checkMacros() {
        macroProblems.clear();
        UiCommands u = null;
        for (CodeTab t : tabs) {
            if (t.getFile() == null || !isMacro(t.getFile().toPath())) {
                continue;
            }
            if (u == null) {
                try {
                    u = UiCommands.get();
                } catch (Exception e) {
                    return;
                }
            }
            final String[] lines = t.getEditorArea().getText().split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                for (UiCommands.Finding f : u.check(lines[i].strip())) {
                    if (f.kind() != UiCommands.Finding.Kind.FOREIGN) {
                        macroProblems.add(new Problem(t.getFile().toPath(), i + 1, f.error() ? Geometry.Severity.ERROR
                            : Geometry.Severity.INFO, f.message(), "macro"));
                    }
                }
            }
        }
    }

    private JComponent uiCommandsPanel() {
        final JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        final javax.swing.JTextField q = new javax.swing.JTextField();
        q.putClientProperty("JTextField.placeholderText", "Search Geant4's UI commands: beamOn, gun energy...");
        final DefaultListModel<UiCommands.Command> found = new DefaultListModel<>();
        final JList<UiCommands.Command> list = new JList<>(found);
        final JTextArea help = new JTextArea();
        help.setEditable(false);
        help.setLineWrap(true);
        help.setWrapStyleWord(true);
        help.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        list.setCellRenderer(new DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                super.getListCellRendererComponent(l, v, i, s, f);
                if (v instanceof UiCommands.Command c) {
                    setText(c.path());
                    setToolTipText(c.summary());
                }
                return this;
            }
        });
        final Runnable search = () -> {
            found.clear();
            try {
                final UiCommands u = UiCommands.get();
                final String text = q.getText().strip();
                final List<UiCommands.Command> r = text.isEmpty() ? u.search("run") : text.startsWith("/")
                    && u.find(text) != null ? List.of(u.find(text)) : u.search(text);
                for (int i = 0; i < r.size() && i < 200; i++) {
                    found.addElement(r.get(i));
                }
            } catch (Exception e) {
                help.setText("Geant4's command catalog could not be read: " + e.getMessage());
            }
        };
        q.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                search.run();
            }

            public void removeUpdate(DocumentEvent e) {
                search.run();
            }

            public void changedUpdate(DocumentEvent e) {
            }
        });
        list.addListSelectionListener(e -> {
            final UiCommands.Command c = list.getSelectedValue();
            if (c != null) {
                try {
                    help.setText(String.join("\n", UiCommands.get().describe(c)));
                    help.setCaretPosition(0);
                } catch (Exception ignored) {
                    // left as it was
                }
            }
        });
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && list.getSelectedValue() != null) {
                    insertAtCaret(list.getSelectedValue().path() + " ");
                }
            }
        });
        final JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(list), new JScrollPane(help));
        split.setResizeWeight(0.5);
        p.add(q, BorderLayout.NORTH);
        p.add(split, BorderLayout.CENTER);
        final JLabel hint = new JLabel("Double-click writes the command into the macro; .mac files are checked as typed");
        hint.setForeground(new Color(0x7D8796));
        p.add(hint, BorderLayout.SOUTH);
        SwingUtilities.invokeLater(search);
        return p;
    }

    // ==================================================================
    // Build and run (needs a Geant4)
    // ==================================================================

    private static final Pattern GCC = Pattern.compile("^(.+?):(\\d+):(\\d+): (fatal error|error|warning): (.*)$");
    private static final Pattern MSVC = Pattern.compile("^(.+?)\\((\\d+)(?:,(\\d+))?\\): (fatal error|error|warning) \\w+: (.*)$");

    private void build(boolean run) {
        if (project == null) {
            say("Open or create a project first.");
            return;
        }
        if (Geant4AppBuilder.running()) {
            say("A build or a run is going on (Stop ends it).");
            return;
        }
        final ChangesDialog.Result r = review(tabs, run ? "Run" : "Build", "The compiler reads the files as they are"
            + " saved; these changed since. Tick the files to save before building.", "Save selected and "
            + (run ? "run" : "build"), (run ? "Run" : "Build") + " without saving");
        if (r != null && r.choice() == ChangesDialog.Choice.CANCEL) {
            return;
        }
        save(r);
        rightTabs.setSelectedIndex(rightTabs.indexOfTab("Console"));
        console.setText("");
        buildProblems.clear();
        buildFindings.clear();
        publishFindings();
        final CodeTab active = current();
        final Path macro = active != null && active.getFile() != null && isMacro(active.getFile().toPath())
            ? active.getFile().toPath() : null;
        final Path folder = project;
        final Thread t = new Thread(() -> {
            final long t0 = System.nanoTime();
            final Geant4AppBuilder.Build b = Geant4AppBuilder.build(folder, false, settings, line -> {
                compilerLine(line, folder);
                SwingUtilities.invokeLater(() -> console.append(line + "\n"));
            });
            SwingUtilities.invokeLater(() -> {
                say((b.ok() ? "" : "[build failed] ") + b.message() + String.format(Locale.ROOT, " (%.0f s)",
                    (System.nanoTime() - t0) / 1e9));
                publishFindings();
                for (CodeTab tab : tabs) {
                    applyFindings(tab);
                }
            });
            if (!b.ok() || !run) {
                return;
            }
            final List<String> args = new ArrayList<>();
            if (macro != null) {
                args.add(folder.relativize(macro).toString().replace('\\', '/'));
            } else {
                final String m = Geant4AppBuilder.defaultMacro(b);
                if (m == null) {
                    SwingUtilities.invokeLater(() -> say("Open the macro to run (run1.mac...) and press Run again."));
                    return;
                }
                args.add(m);
            }
            final long start = System.currentTimeMillis();
            try {
                final int code = Geant4AppBuilder.run(b, b.program(), args, settings,
                    line -> SwingUtilities.invokeLater(() -> console.append(line + "\n")));
                final List<Path> outs = Geant4AppBuilder.outputs(b, start);
                SwingUtilities.invokeLater(() -> {
                    say(b.program() + (code == 0 ? " finished" : " exited with code " + code) + String.format(Locale.ROOT,
                        " after %.1f s", (System.currentTimeMillis() - start) / 1000.0));
                    for (Path o : outs) {
                        say("  wrote " + o);
                    }
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> say("Cannot run " + b.program() + ": " + e.getMessage()));
            }
        }, "g4code-build");
        t.setDaemon(true);
        t.start();
    }

    /** A compiler's error or warning line, put on the file and line it names. */
    private void compilerLine(String line, Path folder) {
        Matcher m = GCC.matcher(line.strip());
        if (!m.matches()) {
            m = MSVC.matcher(line.strip());
            if (!m.matches()) {
                return;
            }
        }
        final Path file = resolve(m.group(1), folder);
        final int ln = Integer.parseInt(m.group(2));
        final int col = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
        final boolean error = !m.group(4).equals("warning");
        final String msg = m.group(5);
        SwingUtilities.invokeLater(() -> {
            buildProblems.add(new Problem(file, ln, error ? Geometry.Severity.ERROR : Geometry.Severity.WARNING, msg,
                "compiler"));
            if (file != null) {
                buildFindings.computeIfAbsent(file.toAbsolutePath().normalize(), k -> new ArrayList<>())
                    .add(new EditorDiagnostic(ln, col, 0, error ? EditorDiagnostic.Severity.ERROR
                        : EditorDiagnostic.Severity.WARNING, "compiler", msg, EditorDiagnostic.SOURCE_COMPILER));
            }
        });
    }

    /** A path as the compiler wrote it (in WSL, a Linux one): the project file of that name. */
    private static Path resolve(String raw, Path folder) {
        try {
            final Path p = Path.of(raw);
            if (Files.isRegularFile(p)) {
                return p;
            }
        } catch (Exception ignored) {
            // a WSL path on Windows
        }
        final String name = raw.replace('\\', '/').substring(raw.replace('\\', '/').lastIndexOf('/') + 1);
        for (String sub : new String[] {"src", "include", ""}) {
            final Path c = folder.resolve(sub).resolve(name);
            if (Files.isRegularFile(c)) {
                return c;
            }
        }
        return null;
    }

    private void say(String s) {
        console.append(s + "\n");
        console.setCaretPosition(console.getDocument().getLength());
        status.setText(s.lines().findFirst().orElse(s));
    }

    // ==================================================================
    // Projects, GDML, G4editor
    // ==================================================================

    private JFileChooser chooser() {
        final JFileChooser c = new JFileChooser(project != null ? project.toFile()
            : com.sphere.core.fs.WorkingDirectory.get().toFile());
        c.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        return c;
    }

    private void openDialog() {
        final JFileChooser c = chooser();
        c.setDialogTitle("Open a Geant4 application folder, or a file");
        if (c.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            openTarget(c.getSelectedFile().toPath());
        }
    }

    private static final java.util.prefs.Preferences PREFS = com.sphere.utils.KeptSettings.of(G4CodeFrame.class);
    private static final String DRAWN = "The detector drawn here";

    /**
     * Drawn in 3D with no application open (or on a GDML file alone): there is no C++ to write the change into,
     * so the drawing is offered as a new application whose DetectorConstruction builds it. Asked once; declined,
     * the drawing stays a drawing until New project is chosen.
     */
    private void offerDrawingAsCode() {
        if (drawingOffered || model.geometry.world() == null || model.geometry.placements().isEmpty()) {
            return;
        }
        drawingOffered = true;
        // after the tool's own edit is done: a dialog in the middle of it would cut the drawing short
        SwingUtilities.invokeLater(() -> newProject(DRAWN));
    }

    private void newProject() {
        newProject(null);
    }

    /**
     * A complete application (CMake, main, DetectorConstruction, actions, macros) from a template or a design:
     * its name (the folder's and the program's), where it goes, what it starts from. The detector is written in
     * C++ only, a GDML design included: no .gdml goes with it.
     */
    private void newProject(String startFrom) {
        final javax.swing.JTextField name = new javax.swing.JTextField("MyDetector", 24);
        final javax.swing.JTextField where = new javax.swing.JTextField(PREFS.get("newProjectFolder",
            com.sphere.core.fs.WorkingDirectory.get().toString()), 24);
        final JButton browse = new JButton("Browse...");
        browse.addActionListener(e -> {
            final JFileChooser c = new JFileChooser(where.getText());
            c.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            c.setDialogTitle("The folder the project goes in");
            if (c.showDialog(this, "Choose") == JFileChooser.APPROVE_OPTION) {
                where.setText(c.getSelectedFile().getPath());
            }
        });
        final List<String> choices = new ArrayList<>();
        for (String k : Templates.kinds()) {
            choices.add("Template: " + k);
        }
        if (model.geometry.world() != null && !model.geometry.placements().isEmpty()) {
            choices.add(DRAWN);
        }
        choices.add("From a GDML design...");
        choices.add("Empty world (a box of air)");
        final JComboBox<String> what = new JComboBox<>(choices.toArray(String[]::new));
        if (startFrom != null && choices.contains(startFrom)) {
            what.setSelectedItem(startFrom);
        }
        // The preview keeps one width: a long folder grew it past the dialog, and the grid then fell back to
        // every component's minimum (the fields shrank to nothing, the button spread). The end of the path,
        // where the project's name is, is what shows; the whole path is the tooltip.
        final JLabel result = new JLabel(" ");
        result.setFont(result.getFont().deriveFont(11f));
        result.setPreferredSize(new java.awt.Dimension(440, result.getPreferredSize().height));
        result.setMinimumSize(new java.awt.Dimension(100, result.getPreferredSize().height));
        final Runnable preview = () -> {
            String full;
            try {
                full = Path.of(where.getText().strip(), name.getText().strip()).toString();
            } catch (RuntimeException e) {
                full = where.getText().strip() + java.io.File.separator + name.getText().strip();
            }
            result.setText("Creates " + (full.length() > 58 ? "…" + full.substring(full.length() - 57) : full));
            result.setToolTipText(full);
        };
        final DocumentListener update = new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                preview.run();
            }

            public void removeUpdate(DocumentEvent e) {
                preview.run();
            }

            public void changedUpdate(DocumentEvent e) {
            }
        };
        name.getDocument().addDocumentListener(update);
        where.getDocument().addDocumentListener(update);
        preview.run();

        final JPanel form = new JPanel(new java.awt.GridBagLayout());
        final java.awt.GridBagConstraints c = new java.awt.GridBagConstraints();
        c.insets = new java.awt.Insets(4, 4, 4, 4);
        c.anchor = java.awt.GridBagConstraints.WEST;
        c.fill = java.awt.GridBagConstraints.HORIZONTAL;
        // labels in column 0, fields in column 1 (it takes any room left), the Browse button in column 2 as it is
        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 0;
        form.add(new JLabel("Project name"), c);
        c.gridx = 1;
        c.gridwidth = 2;
        c.weightx = 1;
        form.add(name, c);
        c.gridx = 0;
        c.gridy = 1;
        c.gridwidth = 1;
        c.weightx = 0;
        form.add(new JLabel("Location"), c);
        c.gridx = 1;
        c.weightx = 1;
        form.add(where, c);
        c.gridx = 2;
        c.weightx = 0;
        c.fill = java.awt.GridBagConstraints.NONE;
        form.add(browse, c);
        c.fill = java.awt.GridBagConstraints.HORIZONTAL;
        c.gridx = 0;
        c.gridy = 2;
        form.add(new JLabel("Start from"), c);
        c.gridx = 1;
        c.gridwidth = 2;
        c.weightx = 1;
        // the template gallery, G4editor's: each template drawn in 3D with its beam, its parameters set there
        final JPanel from = new JPanel(new BorderLayout(6, 0));
        from.add(what, BorderLayout.CENTER);
        final JButton gallery = new JButton("Gallery...");
        gallery.setToolTipText("Every template drawn in 3D with the beam it is made for: search them, set their parameters,"
            + " see their physics; the C++ is written with them");
        gallery.addActionListener(e -> {
            final TemplateGallery.Choice ch = TemplateGallery.choose(this, "Use this template", isDark());
            if (ch != null) {
                galleryChoice = ch;
                what.setSelectedItem("Template: " + ch.kind());
            }
        });
        from.add(gallery, BorderLayout.EAST);
        form.add(from, c);
        c.gridx = 0;
        c.gridy = 3;
        c.gridwidth = 3;
        form.add(result, c);
        where.setMinimumSize(where.getPreferredSize());
        name.setMinimumSize(name.getPreferredSize());
        SwingUtilities.invokeLater(() -> {
            name.requestFocusInWindow();
            name.selectAll();
        });
        while (true) {
            if (JOptionPane.showConfirmDialog(this, form, DRAWN.equals(startFrom) ? "The drawing as a Geant4 application in C++"
                : "New Geant4 application", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
                if (DRAWN.equals(startFrom)) {
                    say("The drawing is not code yet: New project (Ctrl+Shift+N), \"" + DRAWN + "\", writes it in C++");
                }
                return;
            }
            final String n = name.getText().strip();
            if (!n.matches("[A-Za-z_][A-Za-z0-9_-]*")) {
                JOptionPane.showMessageDialog(this, "The name starts with a letter and holds letters, digits, '_' and '-'"
                    + " only: it names the folder and the program.", "New Geant4 application", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            final Path parent = Path.of(where.getText().strip());
            if (!Files.isDirectory(parent)) {
                JOptionPane.showMessageDialog(this, "No folder " + parent, "New Geant4 application",
                    JOptionPane.WARNING_MESSAGE);
                continue;
            }
            final Path folder = parent.resolve(n);
            if (Files.exists(folder)) {
                JOptionPane.showMessageDialog(this, folder + " exists already: give another name.",
                    "New Geant4 application", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            PREFS.put("newProjectFolder", parent.toString());
            createProject(n, folder, (String) what.getSelectedItem());
            return;
        }
    }

    private void createProject(String name, Path folder, String choice) {
        final Geometry g = Geometry.blank();
        try {
            if (choice.startsWith("Template: ")) {
                // the parameters and the beam the gallery set, when it chose this template
                final String kind = choice.substring(10);
                final TemplateGallery.Choice gc = galleryChoice != null && galleryChoice.kind().equals(kind) ? galleryChoice
                    : null;
                Templates.build(g, kind, gc == null ? Map.of() : gc.params(), "mm");
                if (gc != null) {
                    g.settings().putAll(gc.gun());
                }
                g.rebuild();
            } else if (choice.startsWith("From a GDML")) {
                final JFileChooser c = chooser();
                c.setFileSelectionMode(JFileChooser.FILES_ONLY);
                c.setDialogTitle("The GDML design");
                if (c.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
                    return;
                }
                g.replaceWith(GeometryFiles.read(c.getSelectedFile().toPath(), null).geometry());
            } else if (choice.equals(DRAWN)) {
                g.replaceWith(model.geometry);
            }
            g.setTitle(name);
            // the detector in C++ alone: the design it came from (a GDML file, a drawing) is not carried along
            final List<Path> written = new CppExport(g, CppExport.Options.defaults(g).cppOnly()).write(folder);
            say("Wrote the application " + name + ": " + written.size() + " files in " + folder);
            openProject(folder);
        } catch (Exception e) {
            say("Cannot write the application: " + e.getMessage());
        }
    }

    private void exportGdml() {
        if (model.geometry.world() == null) {
            say("No detector to write: the code builds none yet.");
            return;
        }
        final JFileChooser c = chooser();
        c.setFileSelectionMode(JFileChooser.FILES_ONLY);
        c.setSelectedFile(new File(c.getCurrentDirectory(), (project == null ? "detector" : project.getFileName()) + ".gdml"));
        if (c.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        try {
            final Path p = c.getSelectedFile().toPath();
            for (String n : GeometryFiles.write(model.geometry, p, GeometryFiles.Format.GDML)) {
                say("  " + n);
            }
            say("Wrote " + p + ": the detector of the C++, readable by G4GDMLParser, G4editor and ROOT (via :g4 convert)");
            if (project != null && p.startsWith(project)) {
                projectTree.refresh();
            }
        } catch (IOException e) {
            say("Cannot write: " + e.getMessage());
        }
    }

    private void toG4editor() {
        final CodeTab t = current();
        if (t != null && t.getFile() != null && isGdml(t.getFile().toPath())) {
            final ChangesDialog.Result r = review(List.of(t), "Open in G4editor", "G4editor opens the file as it is"
                + " saved; it changed since.", "Save and open", "Open the saved file");
            if (r != null && r.choice() == ChangesDialog.Choice.CANCEL) {
                return;
            }
            save(r);
            G4EditorFrame.show(t.getFile().toPath(), settings);
            say("G4editor opened " + t.getFile().getName() + ": saved there, it reloads here");
            return;
        }
        if (last != null && last.gdml() != null) {
            G4EditorFrame.show(last.gdml(), settings);
            return;
        }
        if (model.geometry.world() == null) {
            say("No detector to open.");
            return;
        }
        try {
            final Path tmp = Files.createTempFile("g4code-", ".gdml");
            GeometryFiles.write(model.geometry, tmp, GeometryFiles.Format.GDML);
            G4EditorFrame.show(tmp, settings);
            say("G4editor opened a copy of the detector the C++ builds (" + tmp.getFileName() + "): its analyses and"
                + " runs work on it; to change the C++, edit it here");
        } catch (IOException e) {
            say("Cannot open G4editor: " + e.getMessage());
        }
    }

    // ==================================================================
    // Geant4 code to insert
    // ==================================================================

    private static final String[][] SNIPPETS = {
        {"Box volume placed in a mother", """
            auto* solidBox = new G4Box("Box", 0.5 * 10 * cm, 0.5 * 10 * cm, 0.5 * 2 * cm);
            auto* logicBox = new G4LogicalVolume(solidBox, nist->FindOrBuildMaterial("G4_Si"), "Box");
            new G4PVPlacement(nullptr, G4ThreeVector(0, 0, 10 * cm), logicBox, "Box", logicWorld, false, 0, true);
            """},
        {"Tube volume placed in a mother", """
            auto* solidTube = new G4Tubs("Tube", 0., 5 * cm, 0.5 * 20 * cm, 0., 360. * deg);
            auto* logicTube = new G4LogicalVolume(solidTube, nist->FindOrBuildMaterial("G4_WATER"), "Tube");
            new G4PVPlacement(nullptr, G4ThreeVector(), logicTube, "Tube", logicWorld, false, 0, true);
            """},
        {"Layers along z (a calorimeter)", """
            const G4int nLayers = 10;
            const G4double absT = 10 * mm, gapT = 5 * mm, layerT = absT + gapT;
            auto* solidAbs = new G4Box("Abs", 0.5 * 20 * cm, 0.5 * 20 * cm, 0.5 * absT);
            auto* logicAbs = new G4LogicalVolume(solidAbs, nist->FindOrBuildMaterial("G4_Pb"), "Abs");
            for (G4int i = 0; i < nLayers; ++i) {
              const G4double z = -0.5 * nLayers * layerT + (i + 0.5) * layerT;
              new G4PVPlacement(nullptr, G4ThreeVector(0, 0, z), logicAbs, "Abs", logicWorld, false, i, true);
            }
            """},
        {"Ring of crystals (rotated placements)", """
            const G4int nCrystals = 24;
            const G4double radius = 30 * cm;
            auto* solidCrystal = new G4Box("Crystal", 0.5 * 2 * cm, 0.5 * 4 * cm, 0.5 * 10 * cm);
            auto* logicCrystal = new G4LogicalVolume(solidCrystal, nist->FindOrBuildMaterial("G4_BGO"), "Crystal");
            for (G4int i = 0; i < nCrystals; ++i) {
              const G4double phi = i * twopi / nCrystals;
              G4RotationMatrix rotm;
              rotm.rotateY(90 * deg);
              rotm.rotateZ(phi);
              const G4ThreeVector position = radius * G4ThreeVector(std::cos(phi), std::sin(phi), 0.);
              new G4PVPlacement(G4Transform3D(rotm, position), logicCrystal, "Crystal", logicWorld, false, i, true);
            }
            """},
        {"Material from elements", """
            auto* elH = nist->FindOrBuildElement("H");
            auto* elC = nist->FindOrBuildElement("C");
            auto* scintillator = new G4Material("Scintillator", 1.032 * g / cm3, 2);
            scintillator->AddElement(elC, 9);
            scintillator->AddElement(elH, 10);
            """},
        {"Hollow volume (G4SubtractionSolid)", """
            auto* outer = new G4Box("Outer", 0.5 * 20 * cm, 0.5 * 20 * cm, 0.5 * 20 * cm);
            auto* hole = new G4Tubs("Hole", 0., 4 * cm, 0.5 * 30 * cm, 0., 360. * deg);
            auto* shell = new G4SubtractionSolid("Shell", outer, hole);
            auto* logicShell = new G4LogicalVolume(shell, nist->FindOrBuildMaterial("G4_Fe"), "Shell");
            new G4PVPlacement(nullptr, G4ThreeVector(), logicShell, "Shell", logicWorld, false, 0, true);
            """},
        {"Color and visibility", """
            auto* vis = new G4VisAttributes(G4Colour(0.2, 0.6, 1.0, 0.5));
            vis->SetForceSolid(true);
            logicBox->SetVisAttributes(vis);
            """},
        {"Geometry from a GDML file", """
            G4GDMLParser parser;
            parser.Read("detector.gdml", false);
            return parser.GetWorldVolume();
            """},
        {"A network trained in Sphere (PyTorch or Keras), run with no ML library", """
            // #include "sphere_nn.hpp" at the top (in the bridge's lib folder, SPHERE_BRIDGE_LIB).
            // A network of ':ml train' -- PyTorch or Keras -- loaded once, run here on a jet or a shower:
            static const sphere::nn::Network net("tagger");   // $SPHERE_BRIDGE/models/tagger.snn.spx
            std::vector<double> x(net.points() * net.features(), 0.), mask(net.points(), 0.);
            // row i: particle i's log pt, log E, log pt/ptJ, log E/EJ, deta, dphi, dR; then mask[i] = 1
            const std::vector<double> p = net.probabilities(x, mask);
            G4cout << net.name() << ": P(signal) = " << p.back() << G4endl;
            """},
    };

    private void snippets(JComponent anchor) {
        final JPopupMenu m = new JPopupMenu();
        for (String[] s : SNIPPETS) {
            final JMenuItem i = new JMenuItem(s[0]);
            i.addActionListener(e -> insertAtCaret(s[1].stripIndent()));
            m.add(i);
        }
        m.addSeparator();
        m.add(menuItem("Neural network from PyTorch or TensorFlow, transcribed into C++...", null, this::insertNetwork));
        m.add(menuItem("Call PyTorch or TensorFlow while the application runs", null, this::insertGateway));
        m.show(anchor, 0, anchor.getHeight());
    }

    /** A graph written into the application as a header, and its call at the caret. */
    private void insertNetwork() {
        if (project == null || current() == null) {
            status.setText("open a Geant4 application and a file to insert into");
            return;
        }
        new ModelInsertDialog(this, project, (header, usage) -> {
            addInclude(header);
            insertAtCaret(usage);
            projectTree.refresh();
            say(header + " written in the application: no ML library is needed to build or run it.");
        }).setVisible(true);
    }

    /** The headers that reach Sphere's gateway to PyTorch and TensorFlow, and a call at the caret. */
    private void insertGateway() {
        if (project == null || current() == null) {
            status.setText("open a Geant4 application and a file to insert into");
            return;
        }
        try {
            com.sphere.core.ml.GraphCpp.installGateway(project);
        } catch (IOException e) {
            status.setText("cannot copy the gateway's headers: " + e.getMessage());
            return;
        }
        addInclude("sphere_mlink.hpp");
        insertAtCaret("""
            // PyTorch or TensorFlow themselves, through Sphere's gateway: it must be reachable while the application runs.
            // Each call crosses processes: for every step or track, transcribe the network into C++ instead (Insert menu).
            const std::vector<double> x = {1., 2., 3.};
            const double sum = sphere::mlink::link().number("torch.as_tensor(x).sum().item()", {{"x", x}});
            // the same with TensorFlow: "tf.reduce_sum(x).numpy()"
            G4cout << "PyTorch: " << sum << G4endl;
            """.stripIndent());
        projectTree.refresh();
    }

    /** #include "header" where includeOffset says, unless the file has it. */
    private void addInclude(String header) {
        final CodeTab t = current();
        if (t == null) {
            return;
        }
        final String text = t.getEditorArea().getText();
        if (text.contains("#include \"" + header + "\"")) {
            return;
        }
        final int at = includeOffset(text);
        final String line = (at > 0 && text.charAt(at - 1) != '\n' ? "\n" : "") + "#include \"" + header + "\"\n";
        try {
            t.getEditorArea().getDocument().insertString(at, line, null);
        } catch (BadLocationException e) {
            status.setText("cannot add the #include: " + e.getMessage());
        }
    }

    /**
     * Where a new #include goes: after the last one that is not inside an #if (a header guard's own #ifndef aside), so
     * that it is seen whatever the configuration; else after the guard's #define, else at the top of the file.
     */
    static int includeOffset(String text) {
        int depth = 0, base = 0, directives = 0, offset = 0, after = -1, guardEnd = -1;
        String guard = null;
        for (String line : text.split("\n", -1)) {
            final int end = Math.min(text.length(), offset + line.length() + 1);
            final String s = line.strip();
            if (s.startsWith("#")) {
                final String d = s.substring(1).strip();
                directives++;
                if (d.startsWith("ifndef") && directives == 1) {
                    guard = d.substring(6).strip();
                    depth++;
                } else if (d.startsWith("if")) {
                    depth++;
                } else if (d.startsWith("endif")) {
                    depth = Math.max(0, depth - 1);
                } else if (d.startsWith("define") && directives == 2 && guard != null && !guard.isEmpty()
                    && d.substring(6).strip().split("\\s+")[0].equals(guard)) {
                    base = 1;   // a header guard: its body is the top level
                    guardEnd = end;
                } else if (d.startsWith("include") && depth == base) {
                    after = end;
                }
            }
            offset += line.length() + 1;
        }
        return after >= 0 ? after : guardEnd >= 0 ? guardEnd : 0;
    }

    // ==================================================================
    // Problems list
    // ==================================================================

    private static final class ProblemRenderer extends DefaultListCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof Problem p) {
                final Color color = switch (p.severity()) {
                    case ERROR -> new Color(0xD9534F);
                    case WARNING -> new Color(0xE0A030);
                    default -> new Color(0x7D8796);
                };
                setIcon(Icons.dot(10, color));
                setText(p.source() + "   " + p);
            }
            return this;
        }
    }
}
