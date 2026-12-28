package com.sphere.core.commands.components.rootview;

import com.sphere.core.commands.components.imaging.ImagingTheme;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.TreeSelectionEvent;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The .root workbench: the file's tree on the left, the plot above the
 * inspector on the right.
 *
 * Edits to the file itself are collected here and only take effect when they
 * are written out, always to a file this panel produces rather than over the
 * one being read.
 */
public final class RootViewerPanel extends ViewSurface {
    private static final long serialVersionUID = 1L;

    /** Told when the open file changes, so a window can retitle itself. */
    public interface TitleListener {
        void titleChanged();
    }

    private final RootPlot plot = new RootPlot();
    private final RootInspector inspector = new RootInspector();
    private final RootMacroPane macro = new RootMacroPane();
    private final JTree tree = new JTree();
    private final JTextField filter = new JTextField();
    private final JLabel status = new JLabel(" ");

    private final JToggleButton bars = toggle("Bars");
    private final JToggleButton steps = toggle("Steps");
    private final JToggleButton points = toggle("Points");
    private final JToggleButton line = toggle("Line");
    private final JToggleButton logX = toggle("Log X");
    private final JToggleButton logY = toggle("Log Y");
    private final JToggleButton grid = toggle("Grid");
    private final JToggleButton errors = toggle("Errors");
    private final JLabel rebinLabel = new JLabel("1");

    private transient RootFile file;
    private transient RootNode root;
    private transient RootNode current;
    private transient TitleListener titleListener;

    /** The handle the engine gave for this file, 0 when it was never asked. */
    private int engineFileId;
    private int nextJobId = 1;

    /** The branches picked, in the order they were clicked. */
    private final transient List<RootNode> picked = new ArrayList<>();

    /** Names and titles the user has changed, and the objects dropped. */
    private final transient Map<RootNode, String[]> renamed = new HashMap<>();
    private final transient Set<RootNode> dropped = new HashSet<>();

    /** Canvases being read in the background (past what the opening reads). */
    private final transient Set<RootNode> padsReading = new HashSet<>();

    /** A saved canvas is shown whole, rebuilt (RootCanvasScene), where single objects use the plot. */
    private final RootCanvasView canvasView = new RootCanvasView();
    private final JPanel stage = new JPanel(new CardLayout());
    private static final String PLOT_CARD = "plot";
    private static final String CANVAS_CARD = "canvas";
    /** The canvas shown in canvasView and how it was rebuilt; null while the plot is shown. */
    private transient RootNode shownPad;
    private transient RootCanvasScene.Rebuilt shownCanvas;
    /** True while the tree is rebuilt and its selection put back: nothing is redrawn for it. */
    private boolean quiet;

    public RootViewerPanel() {
        super(new BorderLayout(), false);
        add(buildToolbar(), BorderLayout.NORTH);
        add(buildBody(), BorderLayout.CENTER);
        add(buildStatus(), BorderLayout.SOUTH);

        inspector.setBinListener((bin, value) -> {
            plot.repaint();
            setStatus("bin " + bin + " set to " + value
                      + "; the file on disk is unchanged");
        });
        grid.setSelected(true);
        errors.setSelected(true);
        bars.setSelected(true);
        plot.showMessage("Open a .root file");
    }

    public void setTitleListener(TitleListener listener) {
        this.titleListener = listener;
    }

    public String documentTitle() {
        if (file == null) {
            return "no file";
        }
        final String name = file.getPath().getFileName().toString();
        return hasPendingEdits() ? name + " *" : name;
    }

    public boolean hasPendingEdits() {
        return !renamed.isEmpty() || !dropped.isEmpty();
    }

    public RootPlot getPlot() {
        return plot;
    }

    // ---- layout ------------------------------------------------------------

    private JComponent buildToolbar() {
        ImagingTheme.Surface bar = ImagingTheme.strip(true);
        bar.setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 8));

        bar.add(button("Open...", "Open another .root file", this::openDialog));
        bar.add(Box.createHorizontalStrut(4));
        bar.add(button("Reload", "Read the file again from disk", this::reload));
        bar.add(Box.createHorizontalStrut(10));
        bar.add(ImagingTheme.separator());
        bar.add(Box.createHorizontalStrut(10));

        ButtonGroup styles = new ButtonGroup();
        for (JToggleButton b : new JToggleButton[] {bars, steps, points, line}) {
            styles.add(b);
            bar.add(b);
            bar.add(Box.createHorizontalStrut(2));
        }
        bars.addActionListener(e -> plot.setStyle(RootPlot.Style.BARS));
        steps.addActionListener(e -> plot.setStyle(RootPlot.Style.STEPS));
        points.addActionListener(e -> plot.setStyle(RootPlot.Style.POINTS));
        line.addActionListener(e -> plot.setStyle(RootPlot.Style.LINE));

        bar.add(Box.createHorizontalStrut(10));
        bar.add(ImagingTheme.separator());
        bar.add(Box.createHorizontalStrut(10));

        logX.addActionListener(e -> { plot.setLogX(logX.isSelected()); refreshCanvas(); });
        logY.addActionListener(e -> { plot.setLogY(logY.isSelected()); refreshCanvas(); });
        grid.addActionListener(e -> { plot.setShowGrid(grid.isSelected()); refreshCanvas(); });
        errors.addActionListener(e -> plot.setShowErrors(errors.isSelected()));
        for (JToggleButton b : new JToggleButton[] {logX, logY, grid, errors}) {
            bar.add(b);
            bar.add(Box.createHorizontalStrut(2));
        }

        bar.add(Box.createHorizontalStrut(10));
        bar.add(ImagingTheme.separator());
        bar.add(Box.createHorizontalStrut(10));

        JLabel caption = new JLabel("Group");
        caption.setForeground(ImagingTheme.subduedText());
        caption.setFont(ImagingTheme.uiFont(Font.PLAIN, 11f));
        bar.add(caption);
        bar.add(Box.createHorizontalStrut(6));
        bar.add(button("-", "Group fewer bins together", () -> setRebin(plot.getRebin() / 2)));
        rebinLabel.setForeground(ImagingTheme.text());
        rebinLabel.setFont(ImagingTheme.uiFont(Font.PLAIN, 11f));
        rebinLabel.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 6));
        bar.add(rebinLabel);
        bar.add(button("+", "Group more bins together", () -> setRebin(plot.getRebin() * 2)));

        bar.add(Box.createHorizontalStrut(10));
        bar.add(ImagingTheme.separator());
        bar.add(Box.createHorizontalStrut(10));
        bar.add(button("Export...", "Write the plot or its numbers to a file",
                       this::exportMenu));
        bar.add(button("Edit file...", "Rename, drop or extract objects",
                       this::editMenu));
        bar.add(Box.createHorizontalGlue());
        return bar;
    }

    private JComponent buildBody() {
        plot.setPreferredSize(new Dimension(760, 470));
        stage.add(plot, PLOT_CARD);
        stage.add(canvasView, CANVAS_CARD);
        canvasView.setStatusListener(this::setStatus);
        JSplitPane right = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                                          stage, buildLowerRight());
        right.setResizeWeight(0.66);
        right.setDividerSize(4);
        right.setBorder(BorderFactory.createEmptyBorder());

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                                          buildTreeSide(), right);
        split.setResizeWeight(0.24);
        split.setDividerSize(4);
        split.setBorder(BorderFactory.createEmptyBorder());
        return split;
    }

    private JComponent buildLowerRight() {
        ImagingTheme.Tabs tabs = new ImagingTheme.Tabs();
        tabs.addTab("Inspector", inspector);
        tabs.addTab("Macro", macro);
        tabs.setSelectedIndex(0);
        tabs.setPreferredSize(new Dimension(400, 230));
        return tabs;
    }

    private JComponent buildTreeSide() {
        ViewSurface side = new ViewSurface(new BorderLayout(), false);

        filter.setBackground(ImagingTheme.surface());
        filter.setForeground(ImagingTheme.text());
        filter.setCaretColor(ImagingTheme.accent());
        filter.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, ImagingTheme.border()),
            BorderFactory.createEmptyBorder(6, 8, 6, 8)));
        filter.setFont(ImagingTheme.uiFont(Font.PLAIN, 12f));
        filter.setToolTipText("Show only what matches");
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { applyFilter(); }
            @Override public void removeUpdate(DocumentEvent e) { applyFilter(); }
            @Override public void changedUpdate(DocumentEvent e) { applyFilter(); }
        });

        tree.setBackground(ImagingTheme.panel());
        tree.setForeground(ImagingTheme.text());
        tree.setRowHeight(20);
        tree.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        tree.setCellRenderer(new NodeRenderer());
        tree.setModel(new RootTreeModel(new RootNode("", "", "", null)));
        tree.getSelectionModel().setSelectionMode(
            TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION);
        tree.addTreeSelectionListener(this::selectionChanged);
        tree.setComponentPopupMenu(nodeMenu());

        JScrollPane scroll = new JScrollPane(tree);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(ImagingTheme.panel());
        scroll.setPreferredSize(new Dimension(260, 400));

        side.add(filter, BorderLayout.NORTH);
        side.add(scroll, BorderLayout.CENTER);
        side.setPreferredSize(new Dimension(260, 400));
        side.setMinimumSize(new Dimension(160, 200));
        return side;
    }

    private JComponent buildStatus() {
        ImagingTheme.Surface bar = ImagingTheme.strip(true);
        bar.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
        status.setForeground(ImagingTheme.subduedText());
        status.setFont(ImagingTheme.uiFont(Font.PLAIN, 11f));
        bar.add(status);
        bar.add(Box.createHorizontalGlue());
        return bar;
    }

    private JButton button(String label, String tip, Runnable action) {
        JButton b = ImagingTheme.textButton(label, tip);
        b.addActionListener(e -> action.run());
        return b;
    }

    private static JToggleButton toggle(String label) {
        JToggleButton b = new JToggleButton(label);
        ImagingTheme.styleButton(b);
        return b;
    }

    // ---- opening -----------------------------------------------------------

    public void open(File target) {
        if (target == null || !target.isFile()) {
            return;
        }
        close();
        try {
            file = new RootFile(target.toPath());
            root = file.tree();
            // What saved canvases draw, read now and listed under each one;
            // never throws, and a canvas it cannot read is shown as before.
            RootCanvasContents.attachAll(file, root);
            padsReading.clear();
            renamed.clear();
            dropped.clear();
            picked.clear();
            engineFileId = 0;
            tree.setModel(new RootTreeModel(root));
            expandTop();
            inspector.showFile(file, root);
            inspector.showNothing();
            showPlot();
            plot.showMessage("Select an object on the left");
            setStatus(String.format(Locale.ROOT, "%s -- %,d bytes, %d objects, %s",
                      target.getName(), file.getSize(), root.countObjects(),
                      RootFile.compressionName(file.getCompressionAlgorithm())));
            selectFirstDrawable();
        } catch (RootFile.NotRootFile notRoot) {
            plot.showMessage(notRoot.getMessage());
            setStatus(notRoot.getMessage());
        } catch (IOException unreadable) {
            plot.showMessage("This file could not be read: " + unreadable.getMessage());
            setStatus(unreadable.getMessage());
        }
        retitle();
    }

    public void reload() {
        if (file != null) {
            open(file.getPath().toFile());
        }
    }

    public void close() {
        closeTreeReader();
        if (file != null) {
            try {
                file.close();
            } catch (IOException ignored) {
                // the file is being replaced anyway
            }
            file = null;
        }
    }

    private void openDialog() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("ROOT files", "root"));
        if (chooser.showOpenDialog(SwingUtilities.getWindowAncestor(this))
            == JFileChooser.APPROVE_OPTION) {
            open(chooser.getSelectedFile());
        }
    }

    private void expandTop() {
        for (int row = 0; row < tree.getRowCount() && row < 200; row++) {
            tree.expandRow(row);
        }
    }

    private void selectFirstDrawable() {
        RootNode first = firstDrawable(root);
        if (first == null) {
            return;
        }
        if (first.isEmbedded() && first.container != null) {
            first = first.container;    // drawn in a saved canvas: the canvas, whole, comes first
        }
        TreePath path = pathTo(first);
        if (path != null) {
            tree.setSelectionPath(path);
            tree.scrollPathToVisible(path);
        }
    }

    private static RootNode firstDrawable(RootNode from) {
        if (from == null) {
            return null;
        }
        for (RootNode child : from.children) {
            if (child.isHistogram() || child.isGraph()) {
                return child;
            }
        }
        for (RootNode child : from.children) {
            RootNode deeper = firstDrawable(child);
            if (deeper != null) {
                return deeper;
            }
        }
        return null;
    }

    private TreePath pathTo(RootNode target) {
        List<Object> parts = new ArrayList<>();
        if (!buildPath(root, target, parts)) {
            return null;
        }
        return new TreePath(parts.toArray());
    }

    private static boolean buildPath(RootNode from, RootNode target, List<Object> into) {
        if (from == target) {
            into.add(from);
            return true;
        }
        for (RootNode child : from.children) {
            if (buildPath(child, target, into)) {
                into.add(0, from);
                return true;
            }
        }
        return false;
    }

    private void applyFilter() {
        if (root == null) {
            return;
        }
        RootTreeModel model = new RootTreeModel(root);
        model.setFilter(filter.getText());
        tree.setModel(model);
        expandTop();
    }

    // ---- showing an object -------------------------------------------------

    /**
     * Keeps track of what is picked, in click order.
     *
     * The tree hands its selection back in row order, which loses which of
     * two branches was chosen first, and that is what decides the x axis.
     */
    private void selectionChanged(TreeSelectionEvent event) {
        for (TreePath changed : event.getPaths()) {
            if (!(changed.getLastPathComponent() instanceof RootNode node)) {
                continue;
            }
            if (!event.isAddedPath(changed)) {
                picked.remove(node);
            } else if (!picked.contains(node)) {
                picked.add(node);
            }
        }
        if (quiet) {
            return;
        }
        selected();
    }

    private void selected() {
        showPlot();                     // a canvas, below, brings its own view back
        if (drawPair()) {
            return;
        }
        TreePath path = tree.getSelectionPath();
        if (path == null || file == null) {
            return;
        }
        Object last = path.getLastPathComponent();
        if (!(last instanceof RootNode node)) {
            return;
        }
        current = node;
        // An object read out of a canvas has no key: the canvas's record is where its bytes are.
        inspector.showKey(node.key != null ? node.key
                          : node.container != null ? node.container.key : null,
                          node.pathFrom(root));

        if (node.directory) {
            plot.showMessage(node.name + " holds " + node.countObjects() + " objects");
            inspector.showMessage(node.name + " is a directory.");
            return;
        }
        if (dropped.contains(node)) {
            plot.showMessage(node.name + " is marked to be dropped");
        }
        if (node.branch) {
            drawBranch(node);
            return;
        }
        if (node.isTree()) {
            openTree(node);
            return;
        }
        if (node.isPad() && node.key != null && showPad(node)) {
            return;
        }
        draw(node);
    }

    /**
     * Decodes and draws one object: one under a key of the file, or one read
     * out of a saved canvas. True when something was drawn.
     */
    private boolean draw(RootNode node) {
        try {
            byte[] payload = node.isEmbedded() ? node.embedded : file.payload(node.key);
            if (node.isHistogram()) {
                RootHistogram h = RootHistogram.decode(payload, node.className);
                if (!h.consistent) {
                    reportUndecoded(node, h.className + " did not read back the way "
                        + "its own class says it was written");
                    return false;
                }
                plot.showHistogram(h);
                inspector.showHistogram(h);
                plot.setStyle(currentStyle());
                RootPlotsPanel.instance().showHistogram(h, node.name);
                if (h.dimensions > 1) {
                    // A three axis histogram is shown one slice at a time, and
                    // saying so beats letting it pass for the whole thing.
                    setStatus(String.format(Locale.ROOT,
                        "%s  --  %s, %d by %d cells%s",
                        node.pathFrom(root), node.className,
                        h.xAxis.bins, h.yAxis.bins,
                        h.dimensions > 2 ? ", first slice of the third axis" : ""));
                    return true;
                }
            } else if (node.isGraph2D()) {
                RootGraph2D g = RootGraph2D.decode(payload, node.className);
                if (g.size() == 0 || !g.consistent) {
                    reportUndecoded(node, g.size() == 0
                        ? node.className + " came back with no points"
                        : node.className + " did not read back the way its own "
                          + "class says it was written");
                    return false;
                }
                plot.showGraph2D(g);
                inspector.showGraph2D(g);
                points.setSelected(true);
                RootPlotsPanel.instance().showGraph2D(g, node.name);
            } else if (node.isGraph()) {
                RootGraph g = RootGraph.decode(payload, node.className);
                if (g.size() == 0 || !g.consistent) {
                    reportUndecoded(node, g.size() == 0
                        ? node.className + " came back with no points"
                        : node.className + " did not read back the way its own "
                          + "class says it was written");
                    return false;
                }
                plot.showGraph(g);
                inspector.showGraph(g);
                points.setSelected(true);
                RootPlotsPanel.instance().showGraph(g, node.name);
            } else {
                final String message =
                    node.className + " is not drawn by this viewer.";
                plot.showMessage(message);
                inspector.showMessage(message + "\n\n" + sizeText(node));
                macro.setMacro(RootExport.macroFor(file.getPath(), node.pathFrom(root),
                                                   node.className, currentStyle(),
                                                   plot.isLogX(), plot.isLogY(),
                                                   plot.getRebin()));
                setStatus(node.pathFrom(root) + "  --  " + node.className);
                return false;
            }
            macro.setMacro(node.isEmbedded() && node.container != null
                ? RootExport.macroForPrimitive(file.getPath(), node.container.pathFrom(root),
                                               node.name, node.className, currentStyle(),
                                               plot.isLogX(), plot.isLogY(), plot.getRebin())
                : RootExport.macroFor(file.getPath(), node.pathFrom(root),
                                      node.className, currentStyle(),
                                      plot.isLogX(), plot.isLogY(),
                                      plot.getRebin()));
            setStatus(node.pathFrom(root) + "  --  " + node.className);
            return true;
        } catch (RootFile.UnsupportedPayload unsupported) {
            final String message = node.name + " is compressed with "
                + unsupported.algorithm + ", which this viewer does not unpack.";
            plot.showMessage(message);
            inspector.showMessage(message);
            setStatus(message);
        } catch (IOException unreadable) {
            plot.showMessage(unreadable.getMessage());
            inspector.showMessage(String.valueOf(unreadable.getMessage()));
            setStatus(String.valueOf(unreadable.getMessage()));
        } catch (RuntimeException malformed) {
            final String message = node.name + " could not be decoded.";
            plot.showMessage(message);
            inspector.showMessage(message);
            setStatus(message);
        }
        return false;
    }

    /** "n bytes on disk, m once read" for a key; where the bytes came from for an object of a canvas. */
    private static String sizeText(RootNode node) {
        if (node.key != null) {
            return String.format(Locale.ROOT, "%,d bytes on disk, %,d once read.",
                                 node.key.storedBytes(), node.key.objlen);
        }
        return String.format(Locale.ROOT, "%,d bytes, read out of the canvas %s.",
                             node.embedded == null ? 0 : node.embedded.length,
                             node.container == null ? "that holds it" : node.container.name);
    }

    // ---- saved canvases: what they draw ---------------------------------------

    /**
     * A saved TCanvas or TPad, shown whole: every object drawn in it, rebuilt
     * by RootCanvasScene so that each curve is in the frame and the legend
     * hides none, with the curves compared in the inspector. Its objects are
     * listed under it, one click away from the single-object plot. The canvas
     * stays the selection, so renaming or dropping it works as before.
     * When it cannot be rebuilt, its first object is drawn alone; false when
     * nothing could be read out of it: it is then shown as it always was.
     */
    private boolean showPad(RootNode pad) {
        if (padsReading.contains(pad)) {
            final String message = "Still reading the objects drawn in " + pad.name + " ...";
            plot.showMessage(message);
            setStatus(message);
            return true;
        }
        if (!pad.padRead) {
            readPadInBackground(pad);
            return true;
        }
        RootNode first = null;
        int count = 0;
        for (RootNode child : pad.children) {
            if (child.isEmbedded()) {
                count++;
                if (first == null) {
                    first = child;
                }
            }
        }
        if (first == null) {
            return false;
        }
        final TreePath path = pathTo(pad);
        if (path != null) {
            tree.expandPath(path);
        }
        if (showCanvas(pad)) {
            return true;
        }
        if (!draw(first)) {
            return true;                // draw said what went wrong
        }
        setStatus(String.format(Locale.ROOT, "%s  --  %s drawing %d object%s; %s is shown%s",
            pad.pathFrom(root), pad.className, count, count == 1 ? "" : "s", first.name,
            count > 1 ? ", the others are listed under it" : ""));
        return true;
    }

    /** The canvas rebuilt and shown whole; false when it could not be, and nothing was changed. */
    private boolean showCanvas(RootNode pad) {
        if (pad.padContents == null || file == null) {
            return false;
        }
        final RootCanvasScene.Rebuilt rebuilt = RootCanvasScene.build(pad.name, pad.title, pad.padContents,
            new RootCanvasScene.Colors(file, pad.padContents), canvasOptions());
        if (rebuilt.scene == null) {
            return false;
        }
        canvasView.setScene(rebuilt.scene);
        ((CardLayout) stage.getLayout()).show(stage, CANVAS_CARD);
        shownPad = pad;
        shownCanvas = rebuilt;
        inspector.showMessage(rebuilt.report);
        macro.setMacro(RootExport.macroForCanvas(file.getPath(), pad.pathFrom(root), rebuilt,
                                                 logX.isSelected(), logY.isSelected(), grid.isSelected()));
        setStatus(pad.pathFrom(root) + "  --  " + pad.className
            + (rebuilt.notes.isEmpty() ? "" : ": " + String.join("; ", rebuilt.notes)));
        return true;
    }

    /** Back to the plot of single objects. */
    private void showPlot() {
        ((CardLayout) stage.getLayout()).show(stage, PLOT_CARD);
        shownPad = null;
        shownCanvas = null;
    }

    private RootCanvasScene.Options canvasOptions() {
        final RootCanvasScene.Options o = new RootCanvasScene.Options();
        o.logX = logX.isSelected();
        o.logY = logY.isSelected();
        o.grid = grid.isSelected();
        return o;
    }

    /** Log X, Log Y and Grid apply to a canvas shown whole too: it is framed again for them. */
    private void refreshCanvas() {
        if (shownPad != null && current == shownPad) {
            showCanvas(shownPad);
        }
    }

    /** A canvas the opening did not read (past its budget), read now off the Swing thread. */
    private void readPadInBackground(RootNode pad) {
        final RootFile from = file;
        padsReading.add(pad);
        final String message = "Reading the objects drawn in " + pad.name + " ...";
        plot.showMessage(message);
        setStatus(message);
        new javax.swing.SwingWorker<RootCanvasContents.Contents, Void>() {
            @Override
            protected RootCanvasContents.Contents doInBackground() {
                return RootCanvasContents.readContents(from, pad);
            }

            @Override
            protected void done() {
                padsReading.remove(pad);
                if (file != from) {
                    return;             // another file was opened in the meantime
                }
                RootCanvasContents.Contents found;
                try {
                    found = get();
                } catch (Exception failed) {
                    found = null;
                }
                if (RootCanvasContents.attach(pad, found) > 0) {
                    refreshKeepingSelection();
                }
                if (current == pad) {
                    selected();         // drawn now, or shown as before when nothing was found
                }
            }
        }.execute();
    }

    /** Rebuilds the tree for nodes added under one, putting the selection back without redrawing it. */
    private void refreshKeepingSelection() {
        final TreePath[] before = tree.getSelectionPaths();
        quiet = true;
        try {
            applyFilter();
            if (before != null) {
                final List<TreePath> again = new ArrayList<>();
                for (TreePath p : before) {
                    if (p.getLastPathComponent() instanceof RootNode n) {
                        final TreePath q = pathTo(n);
                        if (q != null) {
                            again.add(q);
                        }
                    }
                }
                tree.setSelectionPaths(again.toArray(new TreePath[0]));
            }
        } finally {
            quiet = false;
        }
    }

    // ---- trees, read by Sphere's own ROOT reader ------------------------------

    /** The file opened a second time for its trees, so that reading baskets in the background leaves the viewer's reads alone. */
    private transient com.sphere.core.rootio.RootIO treeReader;
    private final transient Object treeLock = new Object();

    private com.sphere.core.rootio.RootIO treeReader() throws IOException {
        synchronized (treeLock) {
            if (treeReader == null) treeReader = com.sphere.core.rootio.RootIO.open(file.getPath());
            return treeReader;
        }
    }

    private void closeTreeReader() {
        synchronized (treeLock) {
            if (treeReader != null) {
                try {
                    treeReader.close();
                } catch (IOException ignored) {
                    // the file is being closed anyway
                }
                treeReader = null;
            }
        }
    }

    /**
     * Reads a tree with Sphere's own reader and hangs its branches under its
     * node, sub-branches under theirs; selecting one draws it. Only when the
     * tree cannot be read so does the viewer ask the ROOT backend.
     */
    private void openTree(RootNode node) {
        if (!node.children.isEmpty()) {
            plot.showMessage("Pick a branch of " + node.name);
            inspector.showMessage(node.name + " holds "
                + node.children.size() + " branches. Select one to draw it.");
            return;
        }
        final String treePath = node.pathFrom(root);
        final String inner = treePath.contains("/")
            ? treePath.substring(treePath.indexOf('/') + 1) : node.name;
        final int jobId = nextJobId++;
        node.jobId = jobId;
        plot.showMessage("Reading " + node.name + "...");
        setStatus("reading " + inner);

        new javax.swing.SwingWorker<Object, Void>() {
            @Override
            protected Object doInBackground() {
                try {
                    synchronized (treeLock) {
                        return treeReader().tree(inner);
                    }
                } catch (IOException | RuntimeException failed) {
                    return failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage();
                }
            }

            @Override
            protected void done() {
                Object answer;
                try {
                    answer = get();
                } catch (Exception failed) {
                    answer = failed.getMessage();
                }
                if (answer instanceof com.sphere.core.rootio.RTree t) {
                    fillNativeBranches(node, t, jobId);
                } else {
                    openTreeWithBackend(node, String.valueOf(answer));
                }
            }
        }.execute();
    }

    /** The branches of a tree read here, as nodes under it. */
    private void fillNativeBranches(RootNode node, com.sphere.core.rootio.RTree t, int jobId) {
        for (com.sphere.core.rootio.RTree.RBranch b : t.branches()) node.children.add(branchNode(b, jobId));
        applyFilter();
        TreePath path = pathTo(node);
        if (path != null) {
            tree.expandPath(path);
            tree.setSelectionPath(path);
        }
        final String message = String.format(Locale.ROOT,
            "%s: %,d entries, %d branches, read by Sphere. Select one to draw it.",
            node.name, t.entries(), t.allBranches().size());
        plot.showMessage(message);
        inspector.showMessage(message);
        setStatus(message);
    }

    private static RootNode branchNode(com.sphere.core.rootio.RTree.RBranch b, int jobId) {
        String type = b.typeName();
        RootNode child = new RootNode(b.name(), b.title(), type == null || type.isEmpty() ? "branch" : type, null);
        child.branch = true;
        child.jobId = jobId;
        child.treeBranch = b;
        for (com.sphere.core.rootio.RTree.RBranch c : b.children()) child.children.add(branchNode(c, jobId));
        return child;
    }

    /** Every value of a branch read here, over all the entries. */
    private double[] nativeColumn(com.sphere.core.rootio.RTree.RBranch b) throws IOException {
        synchronized (treeLock) {
            return b.column();
        }
    }

    /** Distinct values a branch of text may show at most; the rest are counted together. */
    private static final int TEXT_BINS = 60;

    /**
     * A branch of text (TString, std::string, char*) read entry by entry: how
     * often each value comes, as one named bin per value, the most frequent
     * first and the rarest together in a last bin. Null when the branch holds
     * no text either.
     */
    private RootHistogram nativeTexts(com.sphere.core.rootio.RTree.RBranch b, String branch) throws IOException {
        final java.util.Map<String, double[]> counts = new java.util.LinkedHashMap<>();
        long read = 0;
        synchronized (treeLock) {
            final long entries = Math.min(b.entries(), 2_000_000L);
            for (long i = 0; i < entries; i++) {
                if (!collectTexts(b.value(i), counts)) {
                    return null;
                }
                read++;
                if (counts.size() > 100_000) {
                    break;
                }
            }
        }
        if (counts.isEmpty()) {
            return null;
        }
        final java.util.List<java.util.Map.Entry<String, double[]>> order = new java.util.ArrayList<>(counts.entrySet());
        order.sort((x, y) -> Double.compare(y.getValue()[0], x.getValue()[0]));
        final int shown = Math.min(order.size(), order.size() > TEXT_BINS ? TEXT_BINS - 1 : TEXT_BINS);
        final int bins = order.size() > TEXT_BINS ? TEXT_BINS : order.size();
        final String[] labels = new String[bins];
        final double[] values = new double[bins];
        for (int i = 0; i < shown; i++) {
            final String text = order.get(i).getKey();
            labels[i] = text.isEmpty() ? "(empty)" : text;
            values[i] = order.get(i).getValue()[0];
        }
        if (bins > shown) {
            double rest = 0;
            for (int i = shown; i < order.size(); i++) {
                rest += order.get(i).getValue()[0];
            }
            labels[bins - 1] = String.format(Locale.ROOT, "%,d others", order.size() - shown);
            values[bins - 1] = rest;
        }
        return RootHistogram.categories(branch, String.format(Locale.ROOT, "%s  (%,d entries, %,d distinct values)",
            branch, read, counts.size()), labels, values);
    }

    /** Counts the text a value holds; false when it holds anything else. */
    private static boolean collectTexts(Object v, java.util.Map<String, double[]> counts) {
        if (v instanceof String s) {
            counts.computeIfAbsent(s, k -> new double[1])[0]++;
            return true;
        }
        if (v instanceof java.util.List<?> list) {
            for (Object item : list) {
                if (!collectTexts(item, counts)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    // ---- what the ROOT backend reads when Sphere's reader cannot --------------

    private static com.sphere.core.rootbackend.RootBackend backend() {
        com.sphere.core.rootbackend.RootBackend backend =
            com.sphere.core.rootbackend.RootBackend.getInstance();
        return backend != null && backend.isAvailable() ? backend : null;
    }

    /**
     * Asks the engine for a tree's branches and hangs them under its node,
     * when Sphere's reader could not read the tree.
     */
    private void openTreeWithBackend(RootNode node, String why) {
        com.sphere.core.rootbackend.RootBackend engine = backend();
        if (engine == null) {
            final String message = node.name + ": Sphere's reader could not read this tree (" + why
                + ") and the ROOT backend is not running.";
            plot.showMessage(message);
            inspector.showMessage(message);
            setStatus(message);
            return;
        }

        final String path = file.getPath().toAbsolutePath().toString();
        final String treePath = node.pathFrom(root);
        final String inner = treePath.contains("/")
            ? treePath.substring(treePath.indexOf('/') + 1) : node.name;
        final int jobId = nextJobId++;
        node.jobId = jobId;

        plot.showMessage("Asking the backend for " + node.name + "...");
        setStatus("asking the backend for " + inner);

        new javax.swing.SwingWorker<String[], Void>() {
            @Override
            protected String[] doInBackground() {
                if (engineFileId == 0) {
                    engineFileId = engine.openFileAwait(path, 20_000L);
                }
                if (engineFileId == 0) {
                    return new String[] {null, null};
                }
                final String info = engine.treeAttachAwait(
                    jobId, String.valueOf(engineFileId), inner, 30_000L);
                if (info == null || info.startsWith("ERROR")) {
                    return new String[] {null, info};
                }
                return new String[] {info, engine.treeBranchesAwait(jobId, 30_000L)};
            }

            @Override
            protected void done() {
                String[] answer;
                try {
                    answer = get();
                } catch (Exception failed) {
                    answer = new String[] {null, null};
                }
                fillBranches(node, answer[0], answer[1]);
            }
        }.execute();
    }

    /** Turns the engine's two answers into the branch nodes under a tree. */
    private void fillBranches(RootNode node, String info, String branches) {
        if (info == null) {
            final String message = node.name + ": the backend did not open it"
                + (branches == null ? "." : " (" + branches + ").");
            plot.showMessage(message);
            inspector.showMessage(message);
            setStatus(message);
            return;
        }
        Object described = Json.parse(info);
        final long entries = Json.number(described, "entries", 0);

        for (Object entry : Json.list(Json.parse(branches), "branches")) {
            final String name = Json.text(entry, "name", "");
            if (name.isEmpty()) {
                continue;
            }
            String type = Json.text(entry, "class", "");
            java.util.List<Object> leaves = Json.list(entry, "leaves");
            if (type.isEmpty() && !leaves.isEmpty()) {
                type = Json.text(leaves.get(0), "type", "");
            }
            RootNode child = new RootNode(name, Json.text(entry, "title", ""),
                                          type.isEmpty() ? "branch" : type, null);
            child.branch = true;
            child.jobId = node.jobId;
            node.children.add(child);
        }

        applyFilter();
        TreePath path = pathTo(node);
        if (path != null) {
            tree.expandPath(path);
            tree.setSelectionPath(path);
        }
        final String message = String.format(Locale.ROOT,
            "%s: %,d entries, %d branches. Select one to draw it.",
            node.name, entries, node.children.size());
        plot.showMessage(message);
        inspector.showMessage(message);
        setStatus(message);
    }

    /**
     * Two branches picked together are drawn one against the other.
     *
     * The first clicked carries x, the second y, which is the order a physicist
     * says it in: eta against pt.
     */
    private boolean drawPair() {
        if (picked.size() != 2) {
            return false;
        }
        RootNode first = picked.get(0);
        RootNode second = picked.get(1);
        if (!first.branch || !second.branch
            || first.jobId == 0 || first.jobId != second.jobId) {
            return false;
        }
        drawBranchPair(first, second);
        return true;
    }

    /** Reads both branches and draws the second against the first. */
    private void drawBranchPair(RootNode xNode, RootNode yNode) {
        if (xNode.treeBranch != null && yNode.treeBranch != null) {
            drawNativePair(xNode, yNode);
            return;
        }
        com.sphere.core.rootbackend.RootBackend engine = backend();
        if (engine == null) {
            final String message = "the backend is no longer there.";
            plot.showMessage(message);
            setStatus(message);
            return;
        }
        final int jobId = xNode.jobId;
        final String xName = xNode.name;
        final String yName = yNode.name;
        plot.showMessage("Reading " + xName + " and " + yName + "...");
        setStatus("reading " + xName + " and " + yName);

        new javax.swing.SwingWorker<double[][], Void>() {
            @Override
            protected double[][] doInBackground() {
                return new double[][] {
                    engine.treeColumnAwait(jobId, xName, 60_000L),
                    engine.treeColumnAwait(jobId, yName, 60_000L)
                };
            }

            @Override
            protected void done() {
                double[][] columns;
                try {
                    columns = get();
                } catch (Exception failed) {
                    columns = new double[][] {new double[0], new double[0]};
                }
                if (columns[0].length == 0 || columns[1].length == 0) {
                    final String message = yName + " against " + xName
                        + ": the backend returned no values. A branch of objects "
                        + "cannot be drawn this way.";
                    plot.showMessage(message);
                    inspector.showMessage(message);
                    setStatus(message);
                    return;
                }
                RootGraph g = RootGraph.fromColumns(xName, yName,
                                                    columns[0], columns[1]);
                plot.showGraph(g);
                points.setSelected(true);
                inspector.showGraph(g);
                RootPlotsPanel.instance().showGraph(g, g.name);
                setStatus(String.format(Locale.ROOT,
                    "%s  --  %,d points read through the backend",
                    g.name, g.size()));
            }
        }.execute();
    }

    /** Both branches read here: one point per pair of values. */
    private void drawNativePair(RootNode xNode, RootNode yNode) {
        final String xName = xNode.name;
        final String yName = yNode.name;
        plot.showMessage("Reading " + xName + " and " + yName + "...");
        setStatus("reading " + xName + " and " + yName);
        new javax.swing.SwingWorker<double[][], Void>() {
            @Override
            protected double[][] doInBackground() throws IOException {
                return new double[][] {nativeColumn(xNode.treeBranch), nativeColumn(yNode.treeBranch)};
            }

            @Override
            protected void done() {
                double[][] columns;
                try {
                    columns = get();
                } catch (Exception failed) {
                    final String message = yName + " against " + xName + ": " + failed.getMessage();
                    plot.showMessage(message);
                    setStatus(message);
                    return;
                }
                if (columns[0].length == 0 || columns[1].length == 0 || columns[0].length != columns[1].length) {
                    final String message = yName + " against " + xName + ": "
                        + (columns[0].length == 0 || columns[1].length == 0
                        ? "one of them holds no numbers."
                        : String.format(Locale.ROOT, "they do not hold as many values (%,d and %,d).",
                        columns[0].length, columns[1].length));
                    plot.showMessage(message);
                    inspector.showMessage(message);
                    setStatus(message);
                    return;
                }
                RootGraph g = RootGraph.fromColumns(xName, yName, columns[0], columns[1]);
                plot.showGraph(g);
                points.setSelected(true);
                inspector.showGraph(g);
                RootPlotsPanel.instance().showGraph(g, g.name);
                setStatus(String.format(Locale.ROOT, "%s  --  %,d points read by Sphere", g.name, g.size()));
            }
        }.execute();
    }

    /** Reads one branch and bins it into a histogram. */
    private void drawBranch(RootNode node) {
        if (node.treeBranch != null) {
            drawNativeBranch(node);
            return;
        }
        com.sphere.core.rootbackend.RootBackend engine = backend();
        if (engine == null || node.jobId == 0) {
            final String message = node.name + ": the backend is no longer there.";
            plot.showMessage(message);
            setStatus(message);
            return;
        }
        plot.showMessage("Reading " + node.name + "...");
        setStatus("reading " + node.name);

        final int jobId = node.jobId;
        final String branch = node.name;
        new javax.swing.SwingWorker<double[], Void>() {
            @Override
            protected double[] doInBackground() {
                return engine.treeColumnAwait(jobId, branch, 60_000L);
            }

            @Override
            protected void done() {
                double[] values;
                try {
                    values = get();
                } catch (Exception failed) {
                    values = new double[0];
                }
                if (values.length == 0) {
                    final String message = branch + ": the backend returned no "
                        + "values. A branch of objects cannot be binned this way.";
                    plot.showMessage(message);
                    inspector.showMessage(message);
                    setStatus(message);
                    return;
                }
                RootHistogram h = RootHistogram.fromValues(
                    branch, branch + "  (" + values.length + " entries)",
                    values, 100);
                plot.showHistogram(h);
                plot.setValues(values);
                plot.setStyle(currentStyle());
                inspector.showHistogram(h);
                RootPlotsPanel.instance().showHistogram(h, branch, values);
                setStatus(String.format(Locale.ROOT,
                    "%s  --  %,d values read through the backend",
                    branch, values.length));
            }
        }.execute();
    }

    /** A branch read here: its values over all entries, binned. */
    private void drawNativeBranch(RootNode node) {
        final com.sphere.core.rootio.RTree.RBranch b = node.treeBranch;
        if (!b.hasData()) {
            final String message = node.name + " holds " + node.children.size()
                + " branches: select one to draw it.";
            plot.showMessage(message);
            inspector.showMessage(message);
            setStatus(message);
            return;
        }
        final String branch = node.name;
        plot.showMessage("Reading " + branch + "...");
        setStatus("reading " + branch);
        new javax.swing.SwingWorker<Object, Void>() {
            @Override
            protected Object doInBackground() throws IOException {
                final double[] values = nativeColumn(b);
                if (values.length > 0) {
                    return values;
                }
                // No numbers: a branch of text is drawn as how often each value comes.
                final RootHistogram texts = nativeTexts(b, branch);
                return texts != null ? texts : values;
            }

            @Override
            protected void done() {
                final Object got;
                try {
                    got = get();
                } catch (Exception failed) {
                    final String message = branch + ": " + failed.getMessage();
                    plot.showMessage(message);
                    inspector.showMessage(message);
                    setStatus(message);
                    return;
                }
                if (got instanceof RootHistogram texts) {
                    plot.showHistogram(texts);
                    plot.setStyle(currentStyle());
                    inspector.showHistogram(texts);
                    RootPlotsPanel.instance().showHistogram(texts, branch);
                    setStatus(texts.title + "  --  text values, read by Sphere");
                    return;
                }
                final double[] values = got instanceof double[] numbers ? numbers : new double[0];
                if (values.length == 0) {
                    final String message = branch + " (" + node.className + ") holds no numbers to bin.";
                    plot.showMessage(message);
                    inspector.showMessage(message);
                    setStatus(message);
                    return;
                }
                RootHistogram h = RootHistogram.fromValues(
                    branch, branch + "  (" + values.length + " entries)", values, 100);
                plot.showHistogram(h);
                plot.setValues(values);
                plot.setStyle(currentStyle());
                inspector.showHistogram(h);
                RootPlotsPanel.instance().showHistogram(h, branch, values);
                setStatus(String.format(Locale.ROOT, "%s  --  %,d values read by Sphere", branch, values.length));
            }
        }.execute();
    }

    /**
     * Says what went wrong on the plot itself.
     *
     * An object that decodes to nothing used to leave an empty frame, which
     * looks like an empty measurement rather than a reader that lost its place.
     */
    private void reportUndecoded(RootNode node, String reason) {
        final String message = node.name + ": " + reason + ".";
        plot.showMessage(message);
        inspector.showMessage(message + "\n\n" + sizeText(node));
        setStatus(message);
    }

    private RootPlot.Style currentStyle() {
        if (steps.isSelected()) {
            return RootPlot.Style.STEPS;
        }
        if (points.isSelected()) {
            return RootPlot.Style.POINTS;
        }
        if (line.isSelected()) {
            return RootPlot.Style.LINE;
        }
        return RootPlot.Style.BARS;
    }

    private void setRebin(int factor) {
        final int value = Math.max(1, Math.min(1024, factor));
        plot.setRebin(value);
        rebinLabel.setText(String.valueOf(value));
        RootHistogram effective = plot.effective();
        if (effective != null) {
            inspector.showHistogram(effective);
        }
    }

    private void setStatus(String text) {
        status.setText(text == null ? " " : text);
    }

    private void retitle() {
        if (titleListener != null) {
            titleListener.titleChanged();
        }
    }

    // ---- export ------------------------------------------------------------

    private void exportMenu() {
        JPopupMenu menu = new JPopupMenu();
        menu.add(item("Plot as PNG...", () -> exportTo("png", "plot.png")));
        menu.add(item("Numbers as CSV...", () -> exportTo("csv", "values.csv")));
        menu.addSeparator();
        menu.add(item("Python script...", () -> exportTo("py", "plot.py")));
        menu.add(item("ROOT macro...", () -> exportTo("C", "macro.C")));
        menu.addSeparator();
        menu.add(item("Contents of the file...", () -> exportTo("txt", "contents.txt")));
        showUnderToolbar(menu);
    }

    private void exportTo(String kind, String suggested) {
        if (file == null) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File(suggested));
        if (chooser.showSaveDialog(SwingUtilities.getWindowAncestor(this))
            != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path target = chooser.getSelectedFile().toPath();
        try {
            switch (kind) {
                case "png" -> {
                    if (shownCanvas != null) {
                        javax.imageio.ImageIO.write(canvasView.snapshot(Math.max(800, canvasView.getWidth()),
                            Math.max(560, canvasView.getHeight())), "png", target.toFile());
                    } else {
                        RootExport.savePng(target, plot,
                                           Math.max(640, plot.getWidth()),
                                           Math.max(480, plot.getHeight()));
                    }
                }
                case "csv" -> RootExport.saveText(target, shownCanvas != null && !shownCanvas.csv.isEmpty()
                    ? shownCanvas.csv : plot.toCsv());
                case "py" -> RootExport.saveText(target, pythonScript());
                case "C" -> RootExport.saveText(target, macro.getMacro());
                default -> RootExport.saveText(target, RootExport.report(file, root));
            }
            setStatus("written to " + target);
        } catch (IOException failed) {
            setStatus("could not write " + target + ": " + failed.getMessage());
        }
    }

    /**
     * The Python script for what is selected. A canvas whose objects were read
     * gives the one drawn (its first), an object of a canvas the PyROOT form,
     * which can open a canvas; anything else the uproot one, as before.
     */
    private String pythonScript() {
        if (current == null) {
            return plot.toPython();
        }
        if (shownCanvas != null && shownPad == current) {
            return RootExport.pythonForCanvas(file.getPath(), current.pathFrom(root), shownCanvas,
                                              logY.isSelected());
        }
        RootNode target = current;
        if (target.isPad() && !target.isEmbedded()) {
            for (RootNode child : target.children) {
                if (child.isEmbedded()) {
                    target = child;
                    break;
                }
            }
        }
        if (target.isEmbedded() && target.container != null) {
            return RootExport.pythonForPrimitive(file.getPath(), target.container.pathFrom(root),
                                                 target.name, target.className, plot.isLogY(),
                                                 plot.getRebin());
        }
        return RootExport.pythonFor(file.getPath(), current.pathFrom(root),
                                    current.className, plot.isLogY(),
                                    plot.getRebin());
    }

    // ---- editing the file --------------------------------------------------

    private JPopupMenu nodeMenu() {
        JPopupMenu menu = new JPopupMenu();
        menu.add(item("Rename...", this::renameSelected));
        menu.add(item("Change the title...", this::retitleSelected));
        menu.add(item("Drop from the file", this::dropSelected));
        menu.add(item("Keep it after all", this::keepSelected));
        menu.addSeparator();
        menu.add(item("Save the file as...", this::saveAs));
        // Hepstats: the statistics and errors of what is drawn (a branch's values, a histogram, a graph)
        menu.addSeparator();
        menu.add(com.sphere.core.hepstats.ui.HepstatsMenu.menu(plot::hepstatsContext, plot::hepstatsSample));
        return menu;
    }

    private void editMenu() {
        JPopupMenu menu = nodeMenu();
        showUnderToolbar(menu);
    }

    private void showUnderToolbar(JPopupMenu menu) {
        menu.show(this, 40, 40);
    }

    private javax.swing.JMenuItem item(String label, Runnable action) {
        javax.swing.JMenuItem entry = new javax.swing.JMenuItem(label);
        entry.addActionListener(e -> action.run());
        return entry;
    }

    private void renameSelected() {
        if (current == null || current.key == null) {
            return;
        }
        String[] edit = renamed.getOrDefault(current,
            new String[] {current.name, current.title});
        String value = JOptionPane.showInputDialog(this, "New name for "
            + current.name, edit[0]);
        if (value == null || value.isBlank()) {
            return;
        }
        renamed.put(current, new String[] {value.trim(), edit[1]});
        tree.repaint();
        retitle();
        setStatus(current.name + " will be written as " + value.trim());
    }

    private void retitleSelected() {
        if (current == null || current.key == null) {
            return;
        }
        String[] edit = renamed.getOrDefault(current,
            new String[] {current.name, current.title});
        String value = JOptionPane.showInputDialog(this, "New title for "
            + current.name, edit[1]);
        if (value == null) {
            return;
        }
        renamed.put(current, new String[] {edit[0], value});
        tree.repaint();
        retitle();
    }

    private void dropSelected() {
        if (current == null || current.key == null) {
            return;
        }
        dropped.add(current);
        tree.repaint();
        retitle();
        setStatus(current.name + " will not be in the file that gets written");
    }

    private void keepSelected() {
        if (current == null) {
            return;
        }
        dropped.remove(current);
        renamed.remove(current);
        tree.repaint();
        retitle();
    }

    private void saveAs() {
        if (file == null || root == null) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("ROOT files", "root"));
        chooser.setSelectedFile(new File(
            file.getPath().getFileName().toString().replace(".root", "-edited.root")));
        if (chooser.showSaveDialog(SwingUtilities.getWindowAncestor(this))
            != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path target = chooser.getSelectedFile().toPath();
        if (target.equals(file.getPath())) {
            JOptionPane.showMessageDialog(this,
                "Choose another name: the file being read is not overwritten.",
                "Sphere ROOT", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            RootWriter.Dir top = new RootWriter.Dir(
                target.getFileName().toString().replace(".root", ""),
                "written by Sphere from " + file.getPath().getFileName());
            collect(root, top);
            if (top.total() == 0) {
                setStatus("nothing left to write");
                return;
            }
            RootWriter.write(target, top, file.getFormatVersion(),
                             file.getCompressionAlgorithm() * 100
                             + file.getCompressionLevel(),
                             file.streamerInfoRecord(),
                             file.streamerInfoObjectLength());
            renamed.clear();
            dropped.clear();
            retitle();
            setStatus(top.total() + " objects written to " + target);
        } catch (IOException failed) {
            setStatus("could not write " + target + ": " + failed.getMessage());
            JOptionPane.showMessageDialog(this, String.valueOf(failed.getMessage()),
                                          "Sphere ROOT", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void collect(RootNode from, RootWriter.Dir into) throws IOException {
        for (RootNode child : from.children) {
            if (dropped.contains(child)) {
                continue;
            }
            if (child.directory) {
                RootWriter.Dir sub = new RootWriter.Dir(child.name, child.title);
                collect(child, sub);
                if (sub.total() > 0) {
                    into.directories.add(sub);
                }
                continue;
            }
            if (child.key == null) {
                continue;
            }
            String[] edit = renamed.getOrDefault(child,
                new String[] {child.name, child.title});
            into.objects.add(new RootWriter.Entry(
                edit[0], edit[1], child.className,
                file.storedPayload(child.key), child.key.objlen, child.key.datime));
        }
    }

    // ---- the tree's look ---------------------------------------------------

    private final class NodeRenderer extends DefaultTreeCellRenderer {
        private static final long serialVersionUID = 1L;

        private static final Color DIRECTORY = new Color(0xFBBF24);
        private static final Color DRAWABLE = new Color(0x60A5FA);
        private static final Color OTHER = new Color(0x94A3B8);
        private static final Color GONE = new Color(0xF87171);

        @Override
        public Component getTreeCellRendererComponent(JTree source, Object value,
                boolean selected, boolean expanded, boolean leaf, int row,
                boolean focus) {
            super.getTreeCellRendererComponent(source, value, selected, expanded,
                                               leaf, row, focus);
            setIcon(null);
            setBackgroundNonSelectionColor(ImagingTheme.panel());
            setBackgroundSelectionColor(ImagingTheme.accent());
            setBorderSelectionColor(ImagingTheme.accent());
            setFont(ImagingTheme.uiFont(Font.PLAIN, 12f));

            if (!(value instanceof RootNode node)) {
                return this;
            }
            String[] edit = renamed.get(node);
            final String name = edit == null ? node.name : edit[0];
            final boolean out = dropped.contains(node);

            setText(node.directory || (node.key == null && !node.isEmbedded())
                    ? name
                    : name + "   " + node.className);
            setForeground(selected ? ImagingTheme.palette().getTextWhite()
                          : out ? GONE
                          : node.directory ? DIRECTORY
                          : (node.isHistogram() || node.isGraph()
                             || (node.isPad() && !node.children.isEmpty())) ? DRAWABLE : OTHER);
            setToolTipText(node.title.isEmpty() ? null : node.title);
            return this;
        }
    }
}
