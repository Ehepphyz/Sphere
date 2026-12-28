package com.sphere.core.snn.graph;

import com.sphere.core.commands.CommandDefinitions;
import com.sphere.core.snn.Snn;
import com.sphere.core.snn.SnnBrain;
import com.sphere.core.snn.SnnMind;
import com.sphere.core.snn.SnnSpike;
import com.sphere.utils.AppLogger;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Stroke;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The Sphere Neural Network in its window: everything the ':snn' commands do, with the mouse, and what text cannot
 * show drawn.
 *
 * <ul>
 *   <li><b>Network</b> -- the connectome drawn and alive: data flowing left to right in layers, each neuron colored by
 *       its region, as large as the data that ends up in it, outlined when the network cannot lose it, every synapse as
 *       thick as the network's memory of it and red when the last check failed; a click tells what the neuron
 *       reaches, a double click makes the network think from it.</li>
 *   <li><b>Pipelines</b> -- from, to, through, avoiding, in a language: the best pipelines, the first lit on the
 *       network.</li>
 *   <li><b>Mind</b> -- the network dreams (replays your programs, learns its neurons' states, validated), and its mind
 *       is drawn: every neuron's learned state in a plane, colored by the physics it serves; hovering one draws the
 *       neurons that fire alike with it.</li>
 *   <li><b>Think</b> -- the network thinks in spikes: the raster of every spike, played in time while the network
 *       lights up neuron by neuron, the way the thought went and where thoughts meet.</li>
 *   <li><b>Health</b>, <b>History</b>, <b>Research</b>, <b>Ask</b> -- every other command, its answer shown here.</li>
 * </ul>
 *
 * Every answer in text is the command's own, run here instead of the console (the console shows the same with the
 * same command): what the window shows and what the console says cannot differ.
 */
public final class BrainWindow extends JFrame {
    private static final long serialVersionUID = 1L;

    private static BrainWindow current;

    public static void open() {
        SwingUtilities.invokeLater(() -> {
            if (current != null && current.isDisplayable()) {
                current.toFront();
                current.setState(JFrame.NORMAL);
                return;
            }
            current = new BrainWindow();
            current.setVisible(true);
        });
    }

    private final transient List<AppLogger.Capture> captures = new CopyOnWriteArrayList<>();
    private final JLabel status = new JLabel(" ");
    private final JLabel subtitle = new JLabel(" ");
    private final NetworkCanvas network = new NetworkCanvas();
    private final NetworkCanvas pipelineMap = new NetworkCanvas();
    private final NetworkCanvas thinkingMap = new NetworkCanvas();
    private final MindCanvas mindCanvas = new MindCanvas();
    private final RasterCanvas raster = new RasterCanvas();
    private final Report neuronReport = new Report();
    private final JComboBox<String> from = new JComboBox<>();
    private final JComboBox<String> to = new JComboBox<>();
    private transient volatile SnnBrain.Net net;

    BrainWindow() {
        super("Sphere Neural Network — Brain");
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setSize(1400, 880);
        setLocationByPlatform(true);
        getContentPane().setBackground(CreoLook.window());
        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(header(), BorderLayout.NORTH);
        final JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(CreoLook.ui(13f, true));
        tabs.addTab("Network", networkTab());
        tabs.addTab("Pipelines", pipelinesTab());
        tabs.addTab("Mind", mindTab());
        tabs.addTab("Think", thinkTab());
        tabs.addTab("Health", commandsTab(new String[][] {{"Pulse", ":snn pulse"}, {"Doctor", ":snn doctor"}, {"Anatomy", ":snn anatomy"},
            {"Agree", ":snn agree"}, {"Grow", ":snn grow"}, {"Twins", ":snn twins"}, {"Versions", ":snn versions"},
            {"Status", ":snn status"}, {"Map (text)", ":snn map"}, {"Memory", ":snn memory"}}));
        tabs.addTab("History", historyTab());
        tabs.addTab("Research", researchTab());
        tabs.addTab("Ask", askTab());
        getContentPane().add(tabs, BorderLayout.CENTER);
        status.setFont(CreoLook.ui(12f, false));
        status.setForeground(CreoLook.dim());
        status.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
        getContentPane().add(status, BorderLayout.SOUTH);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                captures.forEach(AppLogger.Capture::close);
            }
        });
        network.onSelect = this::neuronSelected;
        network.onThink = n -> {
            tabs.setSelectedIndex(3);
            thinkField.setText(n);
            thinkNow();
        };
        reload();
    }

    // ------------------------------------------------------------------
    // Running the network's commands here
    // ------------------------------------------------------------------

    /** Runs a ':snn' command, its answer (and that of the threads it starts) shown in the report instead of the console. */
    void run(String command, Report report) {
        report.clear();
        report.append("[>] " + command);
        status.setText("Running " + command + " …");
        final AppLogger.Capture capture = new AppLogger.Capture(report::append);
        captures.add(capture);
        final Thread t = new Thread(() -> AppLogger.capture(capture, () -> {
            final CommandDefinitions.CommandInfo info = CommandDefinitions.find(command);
            if (info == null || info.handler == null) {
                AppLogger.warn("No command " + command);
                return;
            }
            info.handler.accept(command, null);
        }), "snn-brain-window");
        t.setDaemon(true);
        t.start();
    }

    /** The network read again, its anatomy and its mind, off Swing's thread; every view given them. */
    void reload() {
        status.setText("Reading the network …");
        final Thread t = new Thread(() -> {
            final SnnBrain.Net n = SnnBrain.load();
            final SnnBrain.Anatomy a = SnnBrain.anatomy(n);
            final SnnMind.Mind m = SnnMind.current(n);
            SwingUtilities.invokeLater(() -> {
                net = n;
                network.setNetwork(n, a);
                pipelineMap.setNetwork(n, a);
                thinkingMap.setNetwork(n, a);
                mindCanvas.setMind(n, m);
                final Object f = from.getSelectedItem();
                final Object g = to.getSelectedItem();
                from.removeAllItems();
                to.removeAllItems();
                for (String id : n.nodes) {
                    from.addItem(id);
                    to.addItem(id);
                }
                from.setSelectedItem(f != null ? f : n.nodes.contains("pythia8") ? "pythia8" : n.nodes.first());
                to.setSelectedItem(g != null ? g : n.nodes.contains("pyhf") ? "pyhf" : n.nodes.last());
                subtitle.setText(String.format(Locale.ROOT, "%d neurons · %d synapses · %d regions · %d articulation points · %s%s",
                    n.nodes.size(), n.synapses.size(), a.communities().size(), a.articulation().size(),
                    String.join(", ", Snn.sides().stream().map(Snn::platform).distinct().toList()),
                    Double.isNaN(m.auc) ? "" : String.format(Locale.ROOT, " · mind validated, AUC %.2f", m.auc)));
                status.setText("Ready. Click a neuron to see what it reaches, double-click it to make the network think from it.   ·   "
                    + network.measured());
            });
        }, "snn-brain-reload");
        t.setDaemon(true);
        t.start();
    }

    private void neuronSelected(String n) {
        run(":snn impact " + n, neuronReport);
    }

    // ------------------------------------------------------------------
    // The views
    // ------------------------------------------------------------------

    private JComponent header() {
        final JPanel p = new JPanel(new BorderLayout());
        p.setBackground(CreoLook.ribbon());
        p.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
        final JLabel title = new JLabel("Sphere Neural Network");
        title.setFont(CreoLook.ui(20f, true));
        title.setForeground(CreoLook.text());
        subtitle.setFont(CreoLook.ui(12f, false));
        subtitle.setForeground(CreoLook.dim());
        final JPanel left = new JPanel();
        left.setOpaque(false);
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        left.add(title);
        left.add(subtitle);
        p.add(left, BorderLayout.WEST);
        final JPanel right = row();
        right.add(button("Read again", this::reload));
        right.add(button("Detect", () -> run(":snn detect", neuronReport)));
        right.add(button("Graph window", () -> GraphWindow.open(null)));
        p.add(right, BorderLayout.EAST);
        return p;
    }

    private JComponent networkTab() {
        final JPanel tools = row();
        tools.add(button("Fit", network::fit));
        tools.add(button("Anatomy", () -> run(":snn anatomy", neuronReport)));
        tools.add(button("Pulse", () -> run(":snn pulse", neuronReport)));
        tools.add(button("Grow", () -> run(":snn grow", neuronReport)));
        tools.add(button("Save for Graphviz", () -> run(":snn map --dot", neuronReport)));
        tools.add(button("Save for Mermaid", () -> run(":snn map --mermaid", neuronReport)));
        final JLabel hint = new JLabel("   wheel: zoom · drag: move · click: what it reaches · double-click: think from it");
        hint.setForeground(CreoLook.dim());
        tools.add(hint);
        final JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.add(tools);
        top.add(drawingRows()[0]);
        top.add(drawingRows()[1]);
        final JPanel left = new JPanel(new BorderLayout());
        left.add(top, BorderLayout.NORTH);
        left.add(network, BorderLayout.CENTER);
        network.onDrawn = this::drawn;
        return split(left, scroll(neuronReport), 0.68);
    }

    // ------------------------------------------------------------------
    // How the network is drawn: one set of options for the network, the pipelines and the thoughts
    // ------------------------------------------------------------------

    private final transient NetDraw.Options drawing = new NetDraw.Options();
    private JComponent[] drawingRows;

    /** Two rows: how it is laid out, colored, sized and joined; then what is shown, and the drawing saved. */
    private JComponent[] drawingRows() {
        if (drawingRows != null) {
            return drawingRows;
        }
        final JPanel what = row();
        what.add(label("Draw"));
        what.add(choice(NetDraw.Layout.values(), drawing.layout, v -> drawing.layout = v,
            "<html>How the neurons are placed:<br><b>Layers</b> data flowing left to right · <b>Organic</b> stress majorization, as far "
            + "apart as the synapses between them<br><b>Radial</b> one neuron at the center (click another) · <b>Ring</b> the regions "
            + "around a circle, synapses bundled<br><b>Physics lanes</b> one lane a domain, in the order data goes through them · "
            + "<b>Matrix</b> a cell a synapse<br><b>Auto</b> every layout measured, the clearest kept</html>"));
        what.add(choice(NetDraw.ColorBy.values(), drawing.color, v -> drawing.color = v, "What a neuron's color says"));
        what.add(choice(NetDraw.SizeBy.values(), drawing.size, v -> drawing.size = v, "What a neuron's size says (its area)"));
        what.add(choice(NetDraw.Edges.values(), drawing.edges, v -> drawing.edges = v,
            "<html>How the synapses go: <b>Bundled</b> gathers those going the same way (by forces; through the regions on a ring)</html>"));
        final JPanel show = row();
        show.add(label("Show"));
        show.add(toggle("Bubbles", drawing.hulls, v -> drawing.hulls = v, "Each region a bubble around its neurons, named"));
        show.add(toggle("Names", drawing.labels, v -> drawing.labels = v, "Every name (off: only where the mouse is and what is lit)"));
        show.add(toggle("Unwired", drawing.unwired, v -> drawing.unwired = v, "The neurons no synapse reaches yet, set aside"));
        show.add(toggle("Critical", drawing.critical, v -> drawing.critical = v, "In amber, what the network cannot lose: articulation points and bridges"));
        show.add(toggle("Legend", drawing.legend, v -> drawing.legend = v, "What the colors, sizes and lines say"));
        show.add(toggle("Flow", drawing.flow, v -> drawing.flow = v, "Data flowing along the synapses, faster where they are used together"));
        show.add(toggle("Lens", drawing.fisheye, v -> drawing.fisheye = v, "A fisheye lens: what the mouse is on, spread out and magnified"));
        show.add(button("Save SVG…", () -> export(true)));
        show.add(button("Save PNG…", () -> export(false)));
        drawingRows = new JComponent[] {what, show};
        return drawingRows;
    }

    private <E> JComboBox<E> choice(E[] values, E selected, Consumer<E> set, String tip) {
        final JComboBox<E> c = new JComboBox<>(values);
        c.setSelectedItem(selected);
        c.setFont(CreoLook.ui(12f, false));
        c.setToolTipText(tip);
        c.addActionListener(e -> {
            set.accept(c.getItemAt(c.getSelectedIndex()));
            applyDrawing();
        });
        return c;
    }

    private JCheckBox toggle(String text, boolean on, Consumer<Boolean> set, String tip) {
        final JCheckBox b = new JCheckBox(text, on);
        b.setOpaque(false);
        b.setFont(CreoLook.ui(12f, false));
        b.setForeground(CreoLook.text());
        b.setToolTipText(tip);
        b.addActionListener(e -> {
            set.accept(b.isSelected());
            applyDrawing();
        });
        return b;
    }

    private void applyDrawing() {
        network.setOptions(drawing);
        pipelineMap.setOptions(drawing);
        thinkingMap.setOptions(drawing);
    }

    /** The status line says the drawing as a command (the same picture into a file) and what it measured. */
    private void drawn() {
        status.setText(drawing.command() + "   ·   " + network.measured());
    }

    private void export(boolean svg) {
        // where Sphere puts every figure: the plots folder of the project open, else of the console's folder (':cd');
        // it used to open on the console's folder, Sphere's own when the console had not moved
        final JFileChooser fc = new JFileChooser(com.sphere.core.commands.components.rootview.RootPlotsPanel.plotsFolder().toFile());
        fc.setSelectedFile(new File(fc.getCurrentDirectory(), svg ? "snn_network.svg" : "snn_network.png"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path target = fc.getSelectedFile().toPath();
        final String ext = svg ? ".svg" : ".png";
        if (!target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(ext)) {
            target = target.resolveSibling(target.getFileName() + ext);
        }
        if (Files.exists(target) && javax.swing.JOptionPane.showConfirmDialog(this, target.getFileName() + " exists. Replace it?",
                "Sphere Neural Network", javax.swing.JOptionPane.YES_NO_OPTION) != javax.swing.JOptionPane.YES_OPTION) {
            return;
        }
        try {
            if (svg) {
                network.exportSvg(target);
            } else {
                network.exportPng(target, 2);
            }
            status.setText("Drawn into " + target + "   ·   the same from the console: " + drawing.command() + (svg ? " --svg " : " --png ")
                + quoted(target.getFileName().toString()));
        } catch (java.io.IOException | RuntimeException e) {
            status.setText("The drawing was not written: " + e.getMessage());
        }
    }

    private JComponent pipelinesTab() {
        final Report report = new Report();
        final JTextField more = field(14);
        final JTextField via = field(10);
        final JTextField avoid = field(10);
        final JComboBox<String> lang = new JComboBox<>(new String[] {"any language", "cpp", "python", "julia", "java"});
        final JSpinner top = new JSpinner(new SpinnerNumberModel(3, 1, 12, 1));
        final JCheckBox why = new JCheckBox("why");
        why.setOpaque(false);
        from.setEditable(true);
        to.setEditable(true);
        final JPanel form = row();
        form.add(label("From"));
        form.add(from);
        form.add(label("to"));
        form.add(to);
        form.add(label("and"));
        form.add(more);
        form.add(lang);
        form.add(label("via"));
        form.add(via);
        form.add(label("avoid"));
        form.add(avoid);
        form.add(label("top"));
        form.add(top);
        form.add(why);
        form.add(button("Find", () -> {
            final String a = String.valueOf(from.getSelectedItem()).trim();
            final String b = String.valueOf(to.getSelectedItem()).trim();
            final StringBuilder cmd = new StringBuilder(":snn path ").append(a).append(' ').append(b);
            if (!more.getText().isBlank()) {
                cmd.append(' ').append(more.getText().trim());
            }
            final String l = String.valueOf(lang.getSelectedItem());
            if (!l.startsWith("any")) {
                cmd.append(" --lang ").append(l);
            }
            if (!via.getText().isBlank()) {
                cmd.append(" --via ").append(via.getText().trim().replace(' ', ','));
            }
            if (!avoid.getText().isBlank()) {
                cmd.append(" --avoid ").append(avoid.getText().trim().replace(' ', ','));
            }
            cmd.append(" --top ").append(top.getValue());
            if (why.isSelected()) {
                cmd.append(" --why");
            }
            run(cmd.toString(), report);
            lightPipeline(a, b, more.getText(), l.startsWith("any") ? null : l, via.getText(), avoid.getText());
        }));
        final JPanel left = new JPanel(new BorderLayout());
        left.add(form, BorderLayout.NORTH);
        left.add(scroll(report), BorderLayout.CENTER);
        return split(left, pipelineMap, 0.52);
    }

    /** The best pipeline (or the wiring of several modules) lit on the map. */
    private void lightPipeline(String a, String b, String more, String lang, String via, String avoid) {
        final SnnBrain.Net n = net;
        if (n == null) {
            return;
        }
        final Thread t = new Thread(() -> {
            final List<String> mods = new ArrayList<>();
            for (String w : (a + " " + b + " " + more).trim().split("[\\s,]+")) {
                final String id = n.resolve(w);
                if (id != null && !mods.contains(id)) {
                    mods.add(id);
                }
            }
            final List<String> v = names(n, via);
            final List<String> x = names(n, avoid);
            final Set<String> nodes = new HashSet<>();
            final Set<String> arcs = new HashSet<>();
            if (mods.size() == 2) {
                final List<SnnBrain.Pipeline> ps = SnnBrain.pipelines(n, mods.get(0), mods.get(1), lang, 1, x, v);
                if (!ps.isEmpty()) {
                    nodes.addAll(ps.get(0).nodes());
                    ps.get(0).steps().forEach(s -> arcs.add(s.arc().from() + ">" + s.arc().to()));
                }
            } else if (mods.size() > 2) {
                final SnnBrain.Tree tree = SnnBrain.steiner(n, mods, lang);
                tree.steps().forEach(s -> {
                    nodes.add(s.arc().from());
                    nodes.add(s.arc().to());
                    arcs.add(s.arc().from() + ">" + s.arc().to());
                });
            }
            SwingUtilities.invokeLater(() -> pipelineMap.light(nodes, arcs));
        }, "snn-brain-light");
        t.setDaemon(true);
        t.start();
    }

    private static List<String> names(SnnBrain.Net n, String text) {
        final List<String> out = new ArrayList<>();
        for (String w : text.trim().split("[\\s,]+")) {
            final String id = w.isBlank() ? null : n.resolve(w);
            if (id != null) {
                out.add(id);
            }
        }
        return out;
    }

    private JComponent mindTab() {
        final Report report = new Report();
        final JPanel tools = row();
        tools.add(button("Dream (learn)", () -> {
            run(":snn dream", report);
            awaitMind(SnnMind.file());
        }));
        tools.add(button("Mind (text)", () -> run(":snn mind", report)));
        tools.add(label("   neurons alike with"));
        final JTextField similar = field(12);
        similar.addActionListener(e -> run(":snn similar " + similar.getText().trim(), report));
        tools.add(similar);
        tools.add(button("Similar", () -> run(":snn similar " + similar.getText().trim(), report)));
        mindCanvas.onSelect = n -> {
            similar.setText(n);
            run(":snn similar " + n, report);
        };
        final JPanel left = new JPanel(new BorderLayout());
        left.add(tools, BorderLayout.NORTH);
        left.add(mindCanvas, BorderLayout.CENTER);
        return split(left, scroll(report), 0.62);
    }

    /** Once the mind file is written again, the mind is read again and drawn. */
    private void awaitMind(Path file) {
        final long before = file.toFile().lastModified();
        final long started = System.currentTimeMillis();
        final Timer timer = new Timer(500, null);
        timer.addActionListener(e -> {
            if (file.toFile().lastModified() != before) {
                timer.stop();
                reload();
            } else if (System.currentTimeMillis() - started > 180_000) {
                timer.stop();
            }
        });
        timer.start();
    }

    private final JTextField thinkField = field(24);
    private final JSpinner steps = new JSpinner(new SpinnerNumberModel(36, 8, 200, 2));
    private final JSlider time = new JSlider(0, 35, 0);
    private final Report thinkReport = new Report();
    private Timer playing;
    private transient SnnSpike.Thought thought;

    private JComponent thinkTab() {
        thinkField.setText("pythia8 pyhf");
        thinkField.addActionListener(e -> thinkNow());
        final JPanel tools = row();
        tools.add(label("Think of"));
        tools.add(thinkField);
        tools.add(label("steps"));
        tools.add(steps);
        tools.add(button("Think", this::thinkNow));
        tools.add(button("Play", this::play));
        time.setOpaque(false);
        time.setPreferredSize(new Dimension(260, 28));
        time.addChangeListener(e -> showTime(time.getValue()));
        tools.add(time);
        final JSplitPane bottom = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, raster, thinkingMap);
        bottom.setResizeWeight(0.5);
        bottom.setBorder(null);
        final JSplitPane all = new JSplitPane(JSplitPane.VERTICAL_SPLIT, bottom, scroll(thinkReport));
        all.setResizeWeight(0.62);
        all.setBorder(null);
        final JPanel p = new JPanel(new BorderLayout());
        p.add(tools, BorderLayout.NORTH);
        p.add(all, BorderLayout.CENTER);
        return p;
    }

    private void thinkNow() {
        final SnnBrain.Net n = net;
        if (n == null) {
            return;
        }
        final String text = thinkField.getText().trim();
        final int s = (Integer) steps.getValue();
        run(":snn think " + text + " --steps " + s, thinkReport);
        final Thread t = new Thread(() -> {
            final List<String> mods = names(n, text);
            if (mods.isEmpty()) {
                return;
            }
            final SnnSpike.Thought th = SnnSpike.think(n, SnnMind.current(n), SnnMind.loadStdp(), mods, s);
            SwingUtilities.invokeLater(() -> {
                thought = th;
                raster.setThought(th);
                time.setMaximum(th.steps() - 1);
                time.setValue(0);
                showTime(0);
                play();
            });
        }, "snn-brain-think");
        t.setDaemon(true);
        t.start();
    }

    /** The thought played in time: the raster's cursor moves, the network lights up neuron by neuron. */
    private void play() {
        if (thought == null) {
            return;
        }
        if (playing != null) {
            playing.stop();
        }
        time.setValue(0);
        playing = new Timer(160, e -> {
            if (time.getValue() >= time.getMaximum()) {
                ((Timer) e.getSource()).stop();
            } else {
                time.setValue(time.getValue() + 1);
            }
        });
        playing.start();
    }

    private void showTime(int t) {
        final SnnSpike.Thought th = thought;
        if (th == null || t >= th.steps()) {
            return;
        }
        raster.cursor = t;
        raster.repaint();
        final Map<String, Float> glow = new HashMap<>();
        final Set<String> reached = new HashSet<>();
        for (int i = 0; i < th.neurons().size(); i++) {
            float g = 0;
            for (int k = Math.max(0, t - 3); k <= t; k++) {
                if (th.spikes()[k][i]) {
                    g = Math.max(g, 1f - 0.28f * (t - k));
                }
            }
            if (g > 0) {
                glow.put(th.neurons().get(i), g);
            }
            final Integer f = th.first().get(th.neurons().get(i));
            if (f != null && f <= t) {
                reached.add(th.neurons().get(i));
            }
        }
        final Set<String> arcs = new HashSet<>();
        for (String n : reached) {
            final String c = th.cause().get(n);
            if (c != null) {
                arcs.add(c + ">" + n);
            }
        }
        thinkingMap.glow(glow, reached, arcs, new HashSet<>(th.meeting()));
    }

    private JComponent historyTab() {
        final Report report = new Report();
        final JTextField label = field(16);
        final JTextField a = field(10);
        final JTextField b = field(10);
        final JPanel tools = row();
        tools.add(label("label"));
        tools.add(label);
        tools.add(button("Snapshot", () -> run(":snn snapshot " + label.getText().trim(), report)));
        tools.add(button("List", () -> run(":snn snapshot list", report)));
        tools.add(label("   from"));
        tools.add(a);
        tools.add(label("to"));
        tools.add(b);
        tools.add(button("What changed", () -> run((":snn diff " + a.getText().trim() + " " + b.getText().trim()).trim(), report)));
        final JPanel p = new JPanel(new BorderLayout());
        p.add(tools, BorderLayout.NORTH);
        p.add(scroll(report), BorderLayout.CENTER);
        return p;
    }

    private JComponent researchTab() {
        final Report report = new Report();
        final JTextField file = field(40);
        final JPanel pick = row();
        pick.add(label("Program, notebook or graph"));
        pick.add(file);
        pick.add(button("Browse…", () -> {
            final JFileChooser fc = new JFileChooser(com.sphere.core.fs.WorkingDirectory.get().toFile());
            if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                file.setText(fc.getSelectedFile().getAbsolutePath());
            }
        }));
        final JPanel actions = row();
        final String[][] what = {{"Lint", ":snn lint"}, {"Cite", ":snn cite"}, {"Cite → BibTeX", ":snn cite %s --bib"},
            {"Methods", ":snn methods"}, {"Methods → LaTeX", ":snn methods %s --tex"}, {"Lock", ":snn lock"}, {"Verify", ":snn verify"},
            {"Passport", ":snn passport"}, {"Where it runs", ":snn where"}, {"Suggest", ":snn suggest"}, {"Run", ":snn run"}};
        for (String[] w : what) {
            actions.add(button(w[0], () -> {
                final String f = quoted(file.getText().trim());
                if (f.isEmpty()) {
                    report.clear();
                    report.append("[W] Choose a program, a notebook or a graph first.");
                    return;
                }
                run(w[1].contains("%s") ? String.format(w[1], f) : w[1] + " " + f, report);
            }));
        }
        actions.add(button("Open passport", () -> {
            final Path p = Path.of(file.getText().trim());
            final String n = p.getFileName() == null ? "" : p.getFileName().toString();
            final Path md = p.resolveSibling((n.contains(".") ? n.substring(0, n.lastIndexOf('.')) : n) + ".passport.md");
            try {
                if (Files.isRegularFile(md) && java.awt.Desktop.isDesktopSupported()) {
                    java.awt.Desktop.getDesktop().open(md.toFile());
                } else {
                    report.clear();
                    report.append("[W] No passport beside it yet: 'Passport' writes one.");
                }
            } catch (Exception e) {
                report.append("[!] " + e.getMessage());
            }
        }));
        final JPanel top = new JPanel(new GridLayout(2, 1));
        top.add(pick);
        top.add(actions);
        final JPanel p = new JPanel(new BorderLayout());
        p.add(top, BorderLayout.NORTH);
        p.add(scroll(report), BorderLayout.CENTER);
        return p;
    }

    private static String quoted(String f) {
        return f.contains(" ") ? "\"" + f + "\"" : f;
    }

    private JComponent askTab() {
        final Report report = new Report();
        final JTextField q = field(60);
        q.setFont(CreoLook.ui(15f, false));
        q.addActionListener(e -> run(":snn ask " + q.getText().trim(), report));
        final JPanel tools = row();
        tools.add(label("Ask the network"));
        tools.add(q);
        tools.add(button("Ask", () -> run(":snn ask " + q.getText().trim(), report)));
        final JPanel examples = row();
        for (String ex : new String[] {"how do I get from pythia8 to pyhf in python without root?", "what breaks if I remove fastjet?",
            "how healthy is the network?", "which modules are critical?", "alternatives to minuit2", "think of hepmc3 and torch"}) {
            final JButton b = button(ex, () -> {
                q.setText(ex);
                run(":snn ask " + ex, report);
            });
            b.setFont(CreoLook.ui(11f, false));
            examples.add(b);
        }
        final JPanel top = new JPanel(new GridLayout(2, 1));
        top.add(tools);
        top.add(examples);
        final JPanel p = new JPanel(new BorderLayout());
        p.add(top, BorderLayout.NORTH);
        p.add(scroll(report), BorderLayout.CENTER);
        return p;
    }

    private JComponent commandsTab(String[][] commands) {
        final Report report = new Report();
        final JPanel tools = row();
        for (String[] c : commands) {
            tools.add(button(c[0], () -> run(c[1], report)));
        }
        final JPanel p = new JPanel(new BorderLayout());
        p.add(tools, BorderLayout.NORTH);
        p.add(scroll(report), BorderLayout.CENTER);
        return p;
    }

    // ------------------------------------------------------------------
    // Small pieces
    // ------------------------------------------------------------------

    private static JPanel row() {
        final JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 6));
        p.setBackground(CreoLook.ribbon());
        return p;
    }

    private static JButton button(String text, Runnable action) {
        final JButton b = new JButton(text);
        b.setFont(CreoLook.ui(12f, false));
        b.setFocusPainted(false);
        b.addActionListener(e -> action.run());
        return b;
    }

    private static JLabel label(String text) {
        final JLabel l = new JLabel(text);
        l.setFont(CreoLook.ui(12f, false));
        l.setForeground(CreoLook.text());
        return l;
    }

    private static JTextField field(int columns) {
        final JTextField f = new JTextField(columns);
        f.setFont(CreoLook.ui(13f, false));
        return f;
    }

    private static JScrollPane scroll(JComponent c) {
        final JScrollPane s = new JScrollPane(c);
        s.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, CreoLook.line()));
        s.getViewport().setBackground(CreoLook.panel());
        return s;
    }

    private static JSplitPane split(JComponent left, JComponent right, double weight) {
        final JSplitPane s = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        s.setResizeWeight(weight);
        s.setBorder(null);
        return s;
    }

    static boolean dark() {
        final Color p = CreoLook.panel();
        return p.getRed() + p.getGreen() + p.getBlue() < 384;
    }

    /** A region's color, a physics domain's color: the drawing's own (NetScene), so that every view agrees. */
    static Color region(int k) {
        return NetScene.region(k, dark());
    }

    static Color domain(String d) {
        return NetScene.domain(d);
    }

    // ------------------------------------------------------------------
    // The report: a command's answer, colored as the console colors it
    // ------------------------------------------------------------------

    static final class Report extends JTextPane {
        private static final long serialVersionUID = 1L;

        private static final Font MONO = pickMono();

        Report() {
            setEditable(false);
            setFont(MONO);
            setBackground(CreoLook.panel());
            setForeground(CreoLook.text());
            setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        }

        private static Font pickMono() {
            for (String f : new String[] {"Cascadia Mono", "Consolas", "DejaVu Sans Mono", "Menlo", "Monospaced"}) {
                final Font font = new Font(f, Font.PLAIN, 12);
                if (font.getFamily().equalsIgnoreCase(f) || f.equals("Monospaced")) {
                    return font;
                }
            }
            return new Font(Font.MONOSPACED, Font.PLAIN, 12);
        }

        void clear() {
            SwingUtilities.invokeLater(() -> setText(""));
        }

        /** A line as AppLogger writes it: [i] notice, [W] warning, [!] error, [+] success, [>] the command; else plain. */
        void append(String raw) {
            SwingUtilities.invokeLater(() -> {
                String text = raw;
                Color color = CreoLook.text();
                boolean bold = false;
                if (raw.startsWith("[i]")) {
                    color = CreoLook.dim();
                    text = raw.substring(3).trim();
                } else if (raw.startsWith("[W]")) {
                    color = new Color(0xC88A12);
                    text = raw.substring(3).trim();
                } else if (raw.startsWith("[!]")) {
                    color = CreoLook.error();
                    text = raw.substring(3).trim();
                } else if (raw.startsWith("[+]")) {
                    color = CreoLook.good();
                    text = raw.substring(3).trim();
                } else if (raw.startsWith("[>]")) {
                    color = CreoLook.accent();
                    bold = true;
                    text = raw.substring(3).trim();
                } else if (!raw.startsWith(" ")) {
                    bold = true;                         // a command's answer: its heading
                }
                final SimpleAttributeSet a = new SimpleAttributeSet();
                StyleConstants.setForeground(a, color);
                StyleConstants.setBold(a, bold);
                final StyledDocument d = getStyledDocument();
                try {
                    d.insertString(d.getLength(), Snn.plain(text) + "\n", a);
                } catch (BadLocationException ignored) {
                    // the document went meanwhile
                }
                setCaretPosition(d.getLength());
            });
        }
    }

    // ------------------------------------------------------------------
    // The network, drawn and alive
    // ------------------------------------------------------------------

    /**
     * The network drawn as the drawing options ask (NetDraw): laid out, bundled, colored and named as ':snn draw'
     * writes it into a file, and what only a window can add -- the neuron under the mouse and its synapses brought
     * forward, a fisheye lens, data flowing along the synapses, a radial drawing re-centered by a click, every change
     * of layout moved rather than jumped to, and the synapses telling what they carry when pointed at.
     */
    static final class NetworkCanvas extends JComponent {
        private static final long serialVersionUID = 1L;

        private static final double MOVE_MS = 650;
        private static final double LENS = 230;
        private transient SnnBrain.Net net;
        private transient SnnBrain.Anatomy anatomy;
        private transient NetDraw.Options options = new NetDraw.Options();
        private transient NetLayout.Geometry geometry;
        private transient NetLayout.Geometry previous;
        private long moveStart;
        private transient Rectangle2D fitBounds;
        private transient NetScene.Scene scene;
        private final transient NetScene.State state = new NetScene.State();
        private String focus;
        private Point lens;
        private final long born = System.nanoTime();
        private final Timer ticker;
        private double scale = 1;
        private double dx;
        private double dy;
        private boolean userView;
        private transient Point2D dragFrom;
        transient Consumer<String> onSelect = n -> { };
        transient Consumer<String> onThink = n -> { };
        transient Runnable onDrawn = () -> { };

        NetworkCanvas() {
            setOpaque(true);
            setToolTipText("");
            setPreferredSize(new Dimension(700, 500));
            ticker = new Timer(33, e -> tick());
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    final String h = hit(e.getX(), e.getY());
                    boolean again = false;
                    if (!java.util.Objects.equals(h, state.hover)) {
                        state.hover = h;
                        setCursor(h == null ? Cursor.getDefaultCursor() : Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                        again = true;
                    }
                    if (options.fisheye) {
                        lens = e.getPoint();
                        again = true;
                    }
                    if (again) {
                        repaint();
                    }
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    if (lens != null || state.hover != null) {
                        lens = null;
                        state.hover = null;
                        repaint();
                    }
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    dragFrom = new Point2D.Double(e.getX(), e.getY());
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    if (dragFrom != null) {
                        dx += e.getX() - dragFrom.getX();
                        dy += e.getY() - dragFrom.getY();
                        dragFrom = new Point2D.Double(e.getX(), e.getY());
                        userView = true;
                        if (options.fisheye) {
                            lens = e.getPoint();
                        }
                        repaint();
                    }
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    final String h = hit(e.getX(), e.getY());
                    if (h == null) {
                        return;
                    }
                    state.selected = h;
                    if (e.getClickCount() >= 2) {
                        onThink.accept(h);
                        repaint();
                        return;
                    }
                    if (geometry != null && geometry.layout == NetDraw.Layout.RADIAL && !h.equals(focus) && !geometry.docked.contains(h)) {
                        focus = h;                        // the radial drawing turns about the neuron clicked
                        relayout(true);
                    }
                    repaint();
                    onSelect.accept(h);
                }

                @Override
                public void mouseWheelMoved(MouseWheelEvent e) {
                    final double f = Math.pow(1.12, -e.getPreciseWheelRotation());
                    dx = e.getX() - (e.getX() - dx) * f;
                    dy = e.getY() - (e.getY() - dy) * f;
                    scale *= f;
                    userView = true;
                    repaint();
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
            addMouseWheelListener(m);
        }

        void setNetwork(SnnBrain.Net n, SnnBrain.Anatomy a) {
            net = n;
            anatomy = a;
            if (focus != null && !n.nodes.contains(focus)) {
                focus = null;
            }
            userView = false;
            previous = null;
            relayout(false);
        }

        /** The drawing options changed: laid out again (and moved there) only when what places the neurons changed. */
        void setOptions(NetDraw.Options o) {
            final boolean place = geometry == null || o.layout != options.layout || o.edges != options.edges || o.unwired != options.unwired;
            if (o.layout == NetDraw.Layout.RADIAL && options.layout != NetDraw.Layout.RADIAL && state.selected != null) {
                focus = state.selected;               // the neuron looked at last becomes the center
            }
            options = o.copy();
            if (!options.fisheye) {
                lens = null;
            }
            if (place) {
                relayout(true);
            } else {
                refit();
                repaint();
                onDrawn.run();
            }
            animate();
        }

        void fit() {
            userView = false;
            repaint();
        }

        void light(Set<String> nodes, Set<String> arcs) {
            state.litNodes = nodes;
            state.litArcs = arcs;
            state.glow = Map.of();
            state.meeting = Set.of();
            repaint();
        }

        void glow(Map<String, Float> g, Set<String> reached, Set<String> arcs, Set<String> meet) {
            state.glow = g;
            state.litNodes = reached;
            state.litArcs = arcs;
            state.meeting = meet;
            repaint();
        }

        /** What the drawing measured, for the status line. */
        String measured() {
            final NetLayout.Geometry g = geometry;
            if (g == null) {
                return "";
            }
            if (g.quality == null) {
                return g.layout.id + ": " + g.order.size() + " wired neurons, a row and a column each";
            }
            final NetDraw.Quality q = g.quality;
            String s = String.format(Locale.ROOT, "%s: %d crossings, stress %.2f, %.0f%% left to right", g.layout.id, q.crossings(),
                q.stress(), 100 * q.flow());
            if (!g.candidates.isEmpty()) {
                s = "auto chose " + s + " (the clearest of " + g.candidates.size() + " measured)";
            }
            if (g.layout == NetDraw.Layout.RADIAL) {
                s += " · centered on " + g.focus + ": click a neuron to center it";
            }
            return s;
        }

        void exportSvg(Path file) throws java.io.IOException {
            Files.writeString(file, NetScene.svg(exportScene(), options.command()), java.nio.charset.StandardCharsets.UTF_8);
        }

        void exportPng(Path file, double k) throws java.io.IOException {
            if (!javax.imageio.ImageIO.write(NetScene.png(exportScene(), k), "png", file.toFile())) {
                throw new java.io.IOException("no PNG writer in this Java");
            }
        }

        /** What a file shows: the drawing as it stands, what is lit included, without the mouse, the lens or the flow. */
        private NetScene.Scene exportScene() {
            if (net == null || geometry == null) {
                throw new IllegalStateException("the network is still being read");
            }
            return NetScene.build(net, anatomy, options, geometry, state.quiet(), BrainWindow.dark());
        }

        private void relayout(boolean animate) {
            if (net == null || anatomy == null) {
                return;
            }
            final NetDraw.Options o = options.copy();
            o.focus = focus;
            final NetLayout.Geometry g = NetLayout.of(net, anatomy, o);
            if (animate && geometry != null && geometry.style != NetLayout.Style.MATRIX && g.style != NetLayout.Style.MATRIX) {
                previous = shown();                   // from where the neurons are now, even in the middle of a move
                moveStart = System.nanoTime();
            } else {
                previous = null;
            }
            geometry = g;
            if (g.layout == NetDraw.Layout.RADIAL) {
                focus = g.focus;
            }
            userView = false;
            refit();
            animate();
            repaint();
            onDrawn.run();
        }

        /** The extent the view fits, from where the neurons arrive (not from a frame of the move), and the legend's width. */
        private void refit() {
            if (geometry == null) {
                fitBounds = null;
                return;
            }
            final NetScene.Scene s = NetScene.build(net, anatomy, options, geometry, new NetScene.State(), BrainWindow.dark());
            fitBounds = s.bounds;
            legendWidth = s.overlay.isEmpty() ? 0 : s.overlayW;
        }

        private double legendWidth;

        private NetLayout.Geometry shown() {
            if (previous == null) {
                return geometry;
            }
            final double t = (System.nanoTime() - moveStart) / 1e6 / MOVE_MS;
            return t >= 1 ? geometry : NetLayout.between(previous, geometry, t);
        }

        private void animate() {
            if ((options.flow || previous != null) && !ticker.isRunning()) {
                ticker.start();
            }
        }

        private void tick() {
            if (previous != null && (System.nanoTime() - moveStart) / 1e6 >= MOVE_MS) {
                previous = null;
            }
            if (!isShowing() || !options.flow && previous == null) {
                ticker.stop();
            }
            repaint();
        }

        private void autoFit() {
            if (userView || fitBounds == null || fitBounds.isEmpty() || getWidth() == 0) {
                return;
            }
            final double legend = options.legend && legendWidth > 0 ? legendWidth + 24 : 0;
            final double w = Math.max(80, getWidth() - 40 - legend);
            final double h = Math.max(80, getHeight() - 40);
            scale = Math.max(0.12, Math.min(1.6, Math.min(w / fitBounds.getWidth(), h / fitBounds.getHeight())));
            dx = 20 + (w - fitBounds.getWidth() * scale) / 2 - fitBounds.getX() * scale;
            dy = 20 + (h - fitBounds.getHeight() * scale) / 2 - fitBounds.getY() * scale;
        }

        private String hit(int mx, int my) {
            if (scene == null) {
                return null;
            }
            final double x = (mx - dx) / scale;
            final double y = (my - dy) / scale;
            String found = null;
            for (Map.Entry<String, java.awt.Shape> e : scene.nodes.entrySet()) {
                if (e.getValue().contains(x, y)) {
                    found = e.getKey();                   // the last one drawn is the one on top
                }
            }
            return found;
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            if (scene == null) {
                return null;
            }
            final String h = hit(e.getX(), e.getY());
            if (h != null) {
                return html(scene.nodeTips.get(h));
            }
            final double x = (e.getX() - dx) / scale;
            final double y = (e.getY() - dy) / scale;
            final Stroke pick = new BasicStroke((float) (8 / scale));
            final boolean cells = geometry != null && geometry.style == NetLayout.Style.MATRIX;
            for (Map.Entry<String, java.awt.Shape> s : scene.edges.entrySet()) {
                if ((cells ? s.getValue() : pick.createStrokedShape(s.getValue())).contains(x, y)) {
                    return html(scene.edgeTips.get(s.getKey()));
                }
            }
            return null;
        }

        private static String html(String tip) {
            if (tip == null) {
                return null;
            }
            final String[] lines = tip.split("\n");
            final StringBuilder s = new StringBuilder("<html><b>").append(NetScene.esc(lines[0])).append("</b>");
            for (int k = 1; k < lines.length; k++) {
                s.append("<br>").append(NetScene.esc(lines[k]));
            }
            return s.append("</html>").toString();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            CreoLook.smooth(g);
            // glyphs placed at their exact advance: zoomed, hinted widths spaced the letters unevenly ("m link")
            g.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            final boolean dark = BrainWindow.dark();
            g.setColor(NetScene.Palette.of(dark).panel());
            g.fillRect(0, 0, getWidth(), getHeight());
            if (net == null || geometry == null) {
                g.setColor(CreoLook.dim());
                g.setFont(CreoLook.ui(14f, false));
                g.drawString("Reading the network…", 20, 30);
                g.dispose();
                return;
            }
            autoFit();
            NetLayout.Geometry shown = shown();
            if (lens != null && options.fisheye && shown.style != NetLayout.Style.MATRIX) {
                shown = NetLayout.fisheye(shown, new Point2D.Double((lens.x - dx) / scale, (lens.y - dy) / scale), LENS / scale, 3);
            }
            state.phase = options.flow ? (System.nanoTime() - born) / 1e9 : -1;
            scene = NetScene.build(net, anatomy, options, shown, state, dark);
            final AffineTransform keep = g.getTransform();
            g.translate(dx, dy);
            g.scale(scale, scale);
            NetScene.paint(g, scene.items);
            g.setTransform(keep);
            if (!scene.overlay.isEmpty()) {
                g.translate(getWidth() - scene.overlayW - 12, 12);
                NetScene.paint(g, scene.overlay);
                g.setTransform(keep);
            }
            if (lens != null && options.fisheye) {
                g.setColor(CreoLook.tint(CreoLook.accent(), 0.4f));
                g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10, new float[] {6, 5}, 0));
                g.draw(new Ellipse2D.Double(lens.x - LENS, lens.y - LENS, 2 * LENS, 2 * LENS));
            }
            g.dispose();
            animate();                                // shown again (another tab, then this one): the flow goes on
        }
    }

    // ------------------------------------------------------------------
    // The mind, drawn
    // ------------------------------------------------------------------

    static final class MindCanvas extends JComponent {
        private static final long serialVersionUID = 1L;

        private transient SnnBrain.Net net;
        private transient SnnMind.Mind mind;
        private double[][] plane;
        private final transient Map<String, Point2D.Double> at = new HashMap<>();
        private String hover;
        transient Consumer<String> onSelect = n -> { };

        MindCanvas() {
            setToolTipText("");
            setPreferredSize(new Dimension(700, 500));
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    final String h = hit(e.getX(), e.getY());
                    if (!java.util.Objects.equals(h, hover)) {
                        hover = h;
                        repaint();
                    }
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    final String h = hit(e.getX(), e.getY());
                    if (h != null) {
                        onSelect.accept(h);
                    }
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        void setMind(SnnBrain.Net n, SnnMind.Mind m) {
            net = n;
            mind = m;
            plane = m.plane();
            repaint();
        }

        private String hit(int x, int y) {
            String best = null;
            double d = 12 * 12;
            for (Map.Entry<String, Point2D.Double> e : at.entrySet()) {
                final double q = e.getValue().distanceSq(x, y);
                if (q < d) {
                    d = q;
                    best = e.getKey();
                }
            }
            return best;
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            final String h = hit(e.getX(), e.getY());
            if (h == null || mind == null) {
                return null;
            }
            final StringBuilder s = new StringBuilder("<html><b>" + h + "</b> · " + SnnMind.domain(h));
            final List<String> words = mind.words.getOrDefault(h, List.of());
            if (!words.isEmpty()) {
                s.append("<br>its API speaks of ").append(String.join(", ", words.subList(0, Math.min(8, words.size()))));
            }
            s.append("<br>fires alike with ");
            final List<String> sim = new ArrayList<>();
            for (Map.Entry<String, Double> x : mind.similar(h, 5)) {
                sim.add(String.format(Locale.ROOT, "%s %.2f", x.getKey(), x.getValue()));
            }
            return s.append(String.join(", ", sim)).append("</html>").toString();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            CreoLook.smooth(g);
            g.setColor(CreoLook.panel());
            g.fillRect(0, 0, getWidth(), getHeight());
            if (mind == null || plane == null) {
                g.setColor(CreoLook.dim());
                g.drawString("Learning the mind…", 20, 30);
                g.dispose();
                return;
            }
            double x0 = Double.MAX_VALUE;
            double x1 = -Double.MAX_VALUE;
            double y0 = Double.MAX_VALUE;
            double y1 = -Double.MAX_VALUE;
            for (double[] p : plane) {
                x0 = Math.min(x0, p[0]);
                x1 = Math.max(x1, p[0]);
                y0 = Math.min(y0, p[1]);
                y1 = Math.max(y1, p[1]);
            }
            final int pad = 60;
            final double w = getWidth() - 2.0 * pad - 160;
            final double h = getHeight() - 2.0 * pad;
            at.clear();
            for (int i = 0; i < plane.length; i++) {
                at.put(mind.ids.get(i), new Point2D.Double(pad + (plane[i][0] - x0) / Math.max(1e-12, x1 - x0) * w,
                    pad + (y1 - plane[i][1]) / Math.max(1e-12, y1 - y0) * h));
            }
            g.setColor(CreoLook.tint(CreoLook.line(), 0.6f));
            g.setStroke(new BasicStroke(1f));
            g.drawRect(pad / 2, pad / 2, (int) w + pad, (int) h + pad);
            g.setFont(CreoLook.ui(11f, false));
            g.drawString("first principal axis of the learned states →", pad, getHeight() - 12);
            if (hover != null) {                               // the neurons that fire alike with the one under the mouse
                final Point2D.Double p = at.get(hover);
                for (Map.Entry<String, Double> e : mind.similar(hover, 5)) {
                    final Point2D.Double q = at.get(e.getKey());
                    g.setColor(CreoLook.tint(CreoLook.accent(), (float) Math.max(0.15, e.getValue())));
                    g.setStroke(new BasicStroke((float) (1 + 3 * Math.max(0, e.getValue()))));
                    g.drawLine((int) p.x, (int) p.y, (int) q.x, (int) q.y);
                }
            }
            final List<Rectangle> taken = new ArrayList<>();
            for (int i = 0; i < plane.length; i++) {
                final String n = mind.ids.get(i);
                final Point2D.Double p = at.get(n);
                final int deg = net == null ? 0 : net.neighbors(n).size();
                final double r = 5 + Math.min(8, 1.5 * deg);
                final Color c = domain(SnnMind.domain(n));
                g.setColor(n.equals(hover) ? CreoLook.selected() : c);
                g.fill(new Ellipse2D.Double(p.x - r, p.y - r, 2 * r, 2 * r));
                g.setColor(CreoLook.tint(CreoLook.text(), 0.6f));
                g.setStroke(new BasicStroke(0.8f));
                g.draw(new Ellipse2D.Double(p.x - r, p.y - r, 2 * r, 2 * r));
                g.setFont(CreoLook.ui(n.equals(hover) ? 13f : 11f, n.equals(hover)));
                final FontMetrics fm = g.getFontMetrics();
                final Rectangle label = new Rectangle((int) (p.x + r + 2), (int) (p.y - fm.getAscent() / 2.0), fm.stringWidth(n), fm.getAscent());
                if (n.equals(hover) || taken.stream().noneMatch(label::intersects)) {
                    taken.add(label);
                    g.setColor(CreoLook.text());
                    g.drawString(n, label.x, label.y + fm.getAscent() - 2);
                }
            }
            int ly = pad;                                       // the legend: the physics each color serves
            g.setFont(CreoLook.ui(11.5f, false));
            for (String d : new String[] {"generator", "pdf", "event", "simulation", "jets", "io", "analysis", "ml", "statistics", "loops", "sphere"}) {
                g.setColor(domain(d));
                g.fill(new Ellipse2D.Double(getWidth() - 150, ly - 9, 10, 10));
                g.setColor(CreoLook.text());
                g.drawString(d, getWidth() - 134, ly);
                ly += 18;
            }
            if (!Double.isNaN(mind.auc)) {
                g.setColor(CreoLook.dim());
                g.drawString(String.format(Locale.ROOT, "validated AUC %.2f ± %.2f", mind.auc, mind.aucStd), getWidth() - 150, ly + 10);
            }
            g.dispose();
        }
    }

    // ------------------------------------------------------------------
    // A thought, drawn: the raster of its spikes
    // ------------------------------------------------------------------

    static final class RasterCanvas extends JComponent {
        private static final long serialVersionUID = 1L;

        private transient SnnSpike.Thought thought;
        int cursor;

        RasterCanvas() {
            setPreferredSize(new Dimension(640, 420));
        }

        void setThought(SnnSpike.Thought t) {
            thought = t;
            cursor = 0;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final Graphics2D g = (Graphics2D) g0.create();
            CreoLook.smooth(g);
            g.setColor(CreoLook.panel());
            g.fillRect(0, 0, getWidth(), getHeight());
            if (thought == null) {
                g.setColor(CreoLook.dim());
                g.setFont(CreoLook.ui(13f, false));
                g.drawString("Name modules and press Think: the network thinks of them in spikes.", 20, 30);
                g.dispose();
                return;
            }
            final List<String> order = thought.order();
            final int left = 150;
            final int topY = 30;
            final int rows = Math.max(1, order.size());
            final double rh = Math.min(22, (getHeight() - topY - 30.0) / rows);
            final double cw = (getWidth() - left - 20.0) / thought.steps();
            g.setFont(CreoLook.ui(10.5f, false));
            g.setColor(CreoLook.dim());
            for (int t = 0; t < thought.steps(); t += 5) {
                g.drawString(String.valueOf(t), (int) (left + t * cw), topY - 10);
            }
            g.setColor(CreoLook.tint(CreoLook.accent(), 0.18f));
            g.fillRect((int) (left + cursor * cw), topY - 4, (int) Math.max(2, cw), (int) (rows * rh) + 8);
            for (int r = 0; r < order.size(); r++) {
                final String n = order.get(r);
                final int i = thought.neurons().indexOf(n);
                final double y = topY + r * rh;
                if (r % 2 == 0) {
                    g.setColor(CreoLook.tint(CreoLook.line(), 0.25f));
                    g.fillRect(left, (int) y, getWidth() - left - 20, (int) rh);
                }
                final boolean stim = thought.stimuli().contains(n);
                final boolean meet = thought.meeting().contains(n);
                g.setColor(stim ? CreoLook.accent() : meet ? new Color(0xC88A12) : CreoLook.text());
                g.setFont(CreoLook.ui(11.5f, stim || meet));
                mark(g, stim ? "stimulus" : meet ? "meeting" : "", 12, y + rh / 2);
                g.drawString(n, 24, (int) (y + rh * 0.72));
                final Color c = domain(SnnMind.domain(n));
                for (int t = 0; t < thought.steps(); t++) {
                    if (thought.spikes()[t][i]) {
                        g.setColor(t <= cursor ? c : CreoLook.tint(c, 0.35f));
                        g.fillRect((int) (left + t * cw + cw * 0.2), (int) (y + 2), (int) Math.max(2, cw * 0.6), (int) (rh - 4));
                    }
                }
            }
            g.setFont(CreoLook.ui(11f, false));
            g.setColor(CreoLook.accent());
            mark(g, "stimulus", 12, getHeight() - 14);
            g.setColor(CreoLook.dim());
            g.drawString("stimulated", 22, getHeight() - 10);
            g.setColor(new Color(0xC88A12));
            mark(g, "meeting", 102, getHeight() - 14);
            g.setColor(CreoLook.dim());
            g.drawString("where the thoughts meet      the shaded column: now", 112, getHeight() - 10);
            g.dispose();
        }

        /** A stimulated neuron's triangle, a meeting neuron's diamond (drawn: no font needed). */
        private static void mark(Graphics2D g, String kind, double cx, double cy) {
            final Path2D p = new Path2D.Double();
            if (kind.equals("stimulus")) {
                p.moveTo(cx - 4, cy - 5);
                p.lineTo(cx + 5, cy);
                p.lineTo(cx - 4, cy + 5);
            } else if (kind.equals("meeting")) {
                p.moveTo(cx, cy - 5);
                p.lineTo(cx + 5, cy);
                p.lineTo(cx, cy + 5);
                p.lineTo(cx - 5, cy);
            } else {
                return;
            }
            p.closePath();
            g.fill(p);
        }
    }
}
