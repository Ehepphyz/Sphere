package com.sphere.core.sheaf.ui;

import com.sphere.core.commands.components.rootview.RootPlot;
import com.sphere.core.commands.components.rootview.RootPlotsPanel;
import com.sphere.core.fs.WorkingDirectory;
import com.sphere.core.sheaf.Catalog;
import com.sphere.core.sheaf.Histogram;
import com.sphere.core.sheaf.Programs;
import com.sphere.core.sheaf.Session;
import com.sphere.core.sheaf.Sheaf;
import com.sphere.core.sheaf.Sheet;
import com.sphere.fonts.FontLoader;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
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
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.text.BadLocationException;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;

/**
 * The window of Sheaf: the arrays there are with all their fields, the functions, a place to write expressions that suggests
 * what can come next, and what they give as a table of any length, as a plot, as what is read and computed for it, and as a
 * program in Python, C++, Julia or Java that does the same.
 */
public final class SheafWindow extends JFrame {

    private static final long serialVersionUID = 1L;
    private static final int LAST = 200;
    private static SheafWindow instance;

    /** Opens the window or brings it forward, with an expression to do when there is one. */
    public static void open(String expression) {
        SwingUtilities.invokeLater(() -> {
            if (instance == null) {
                instance = new SheafWindow(Session.shared());
            }
            instance.setVisible(true);
            instance.toFront();
            if (expression != null && !expression.isBlank()) {
                instance.text.setText(expression);
                instance.run();
            }
        });
    }

    private final transient Session session;
    /** One thing after another, away from the thread that draws. */
    private final transient ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(null, r, "sheaf-window", 64L << 20);
        t.setDaemon(true);
        return t;
    });

    private final JTextArea text = new JTextArea(4, 60);
    private final JLabel status = new JLabel("Write an expression and press Ctrl+Enter, or open a file.");
    private final DefaultMutableTreeNode root = new DefaultMutableTreeNode("names");
    private final DefaultTreeModel tree = new DefaultTreeModel(root);
    private final JTree names = new JTree(tree);
    private final DefaultListModel<Catalog.Entry> found = new DefaultListModel<>();
    private final JList<Catalog.Entry> functions = new JList<>(found);
    private final JTextField search = new JTextField();
    private final JTextArea about = new JTextArea(7, 20);
    private final Rows rows = new Rows();
    private final JTable table = new JTable(rows);
    private final RootPlot plot = new RootPlot();
    private final JTextField bins = new JTextField(5);
    private final JTextField from = new JTextField(6);
    private final JTextField to = new JTextField(6);
    private final JTextField weight = new JTextField(9);
    private final JTextField against = new JTextField(9);
    private final JCheckBox log = new JCheckBox("Log");
    private final JLabel plotted = new JLabel(" ");
    private final JTextArea inside = new JTextArea();
    private final JTextArea program = new JTextArea();
    private final JComboBox<Programs.Language> language = new JComboBox<>(Programs.Language.values());
    private final JTabbedPane views = new JTabbedPane();
    private final JPopupMenu suggestions = new JPopupMenu();
    private final JList<Session.Suggestion> suggested = new JList<>();

    private final transient List<String> history = new ArrayList<>();
    private int place;
    /** Which of the things asked for is the last: what comes late of another is not shown. */
    private volatile int turn;
    private transient Object value;
    private String shown = "";

    private SheafWindow(Session session) {
        super("Sheaf");
        this.session = session;
        setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        final Font mono = FontLoader.getTerminalFont(Font.PLAIN, 13);

        final JSplitPane right = new JSplitPane(JSplitPane.VERTICAL_SPLIT, editor(mono), views(mono));
        right.setResizeWeight(0.12);
        final JSplitPane all = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, sides(mono), right);
        all.setDividerLocation(330);
        status.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(all, BorderLayout.CENTER);
        getContentPane().add(status, BorderLayout.SOUTH);
        setSize(new Dimension(1280, 800));
        setLocationByPlatform(true);

        final Timer again = new Timer(120, e -> refreshNames());
        again.setRepeats(false);
        session.listen(() -> SwingUtilities.invokeLater(again::restart));
        refreshNames();
        find();
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Its parts
    // ------------------------------------------------------------------------------------------------------------------

    private JComponent editor(Font mono) {
        text.setFont(mono);
        text.setTabSize(4);
        text.setToolTipText("Ctrl+Enter does it; Ctrl+Space suggests; Ctrl+Up and Ctrl+Down go through what was done before");
        key(text, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK), this::run);
        key(text, KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, InputEvent.CTRL_DOWN_MASK), this::suggest);
        key(text, KeyStroke.getKeyStroke(KeyEvent.VK_UP, InputEvent.CTRL_DOWN_MASK), () -> earlier(-1));
        key(text, KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, InputEvent.CTRL_DOWN_MASK), () -> earlier(1));
        suggested.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        suggested.setFont(mono.deriveFont(12f));
        suggested.setFocusable(false);
        suggested.setCellRenderer((list, s, i, selected, focus) -> {
            final JLabel l = new JLabel(" " + s.text() + "   " + shortened(s.about(), 90) + " ");
            l.setFont(list.getFont());
            l.setOpaque(true);
            l.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            l.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            return l;
        });
        suggested.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                take();
            }
        });
        suggestions.setFocusable(false);
        suggestions.add(new JScrollPane(suggested));
        text.addKeyListener(new java.awt.event.KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (!suggestions.isVisible()) {
                    return;
                }
                switch (e.getKeyCode()) {
                    case KeyEvent.VK_DOWN, KeyEvent.VK_UP -> {
                        final int n = suggested.getModel().getSize();
                        final int i = Math.floorMod(suggested.getSelectedIndex() + (e.getKeyCode() == KeyEvent.VK_DOWN ? 1 : -1), n);
                        suggested.setSelectedIndex(i);
                        suggested.ensureIndexIsVisible(i);
                        e.consume();
                    }
                    case KeyEvent.VK_ENTER, KeyEvent.VK_TAB -> {
                        if (!e.isControlDown()) {
                            take();
                            e.consume();
                        }
                    }
                    case KeyEvent.VK_ESCAPE -> {
                        suggestions.setVisible(false);
                        e.consume();
                    }
                    default -> {
                    }
                }
            }

            @Override
            public void keyTyped(KeyEvent e) {
                final char c = e.getKeyChar();
                if (c == '.' || suggestions.isVisible() && (Character.isLetterOrDigit(c) || c == '_' || c == '\b')) {
                    SwingUtilities.invokeLater(SheafWindow.this::suggest);
                } else if (!Character.isISOControl(c)) {
                    suggestions.setVisible(false);
                }
            }
        });

        final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        buttons.add(button("Run", "Does what is written (Ctrl+Enter)", this::run));
        buttons.add(button("Keep as\u2026", "Gives the value a name", this::keep));
        buttons.add(button("Open files\u2026", "A name for the array in files", this::openFiles));
        buttons.add(button("Write to\u2026", "The value to a file: Parquet, ROOT, Arrow, NumPy, JSON, CSV\u2026", this::write));
        buttons.add(button("Earlier", "What was done before (Ctrl+Up)", () -> earlier(-1)));
        buttons.add(button("Later", "What was done after it (Ctrl+Down)", () -> earlier(1)));
        final JPanel p = new JPanel(new BorderLayout());
        p.add(new JScrollPane(text), BorderLayout.CENTER);
        p.add(buttons, BorderLayout.SOUTH);
        return p;
    }

    private JComponent views(Font mono) {
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setFont(mono.deriveFont(12f));
        table.setRowHeight(20);
        table.setCellSelectionEnabled(true);
        table.setDefaultRenderer(Object.class, new Cell());
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    deeper(table.rowAtPoint(e.getPoint()));
                }
            }
        });
        views.addTab("Table", new JScrollPane(table));

        final JPanel options = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        for (Object[] o : new Object[][] {{"Bins", bins}, {"from", from}, {"to", to}, {"weight", weight}, {"against", against}}) {
            options.add(new JLabel((String) o[0]));
            options.add((JTextField) o[1]);
            ((JTextField) o[1]).addActionListener(e -> draw());
        }
        weight.setToolTipText("An expression: how much each number counts");
        against.setToolTipText("An expression for the second axis of a map");
        log.addActionListener(e -> {
            plot.setLogY(log.isSelected());
            plot.repaint();
        });
        options.add(log);
        options.add(button("Draw", "Draws the value again", this::draw));
        options.add(button("To the Plots tab", "Keeps the plot in Sphere's Plots tab, where it is fitted and exported", () -> {
            if (plot.getHistogram() != null) {
                RootPlotsPanel.instance().showHistogram(plot.getHistogram(), shown);
            }
        }));
        final JPanel p = new JPanel(new BorderLayout());
        p.add(options, BorderLayout.NORTH);
        p.add(plot, BorderLayout.CENTER);
        plotted.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        p.add(plotted, BorderLayout.SOUTH);
        views.addTab("Plot", p);

        inside.setEditable(false);
        inside.setFont(mono.deriveFont(12f));
        views.addTab("How it is computed", new JScrollPane(inside));

        program.setEditable(false);
        program.setFont(mono.deriveFont(12f));
        final JPanel q = new JPanel(new BorderLayout());
        final JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        top.add(new JLabel("The same, with all that it stands on, in"));
        top.add(language);
        language.addActionListener(e -> writeProgram());
        top.add(button("Copy", "Puts the program on the clipboard", () -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(program.getText()), null)));
        top.add(button("Into a file\u2026", "Writes the program and opens it in SphereCoder", this::newProgram));
        q.add(top, BorderLayout.NORTH);
        q.add(new JScrollPane(program), BorderLayout.CENTER);
        views.addTab("Program", q);
        views.addChangeListener(e -> look());
        return views;
    }

    private JComponent sides(Font mono) {
        names.setRootVisible(false);
        names.setShowsRootHandles(true);
        names.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        names.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                popup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                popup(e);
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                final TreePath p = names.getPathForLocation(e.getX(), e.getY());
                if (p != null && e.getClickCount() == 2 && node(p) instanceof FieldTree.Field f) {
                    text.setText(f.expression());
                    run();
                }
            }

            private void popup(MouseEvent e) {
                final TreePath p = names.getPathForLocation(e.getX(), e.getY());
                if (!e.isPopupTrigger() || p == null || !(node(p) instanceof FieldTree.Field f)) {
                    return;
                }
                names.setSelectionPath(p);
                final JPopupMenu m = new JPopupMenu();
                item(m, "Show " + f.expression(), () -> {
                    text.setText(f.expression());
                    run();
                });
                item(m, "Plot " + f.expression(), () -> {
                    views.setSelectedIndex(1);
                    text.setText(f.expression());
                    run();
                });
                item(m, "Write it at the caret", () -> text.replaceSelection(f.expression()));
                if (f.top()) {
                    m.addSeparator();
                    item(m, "Forget " + f.expression(), () -> session.forget(List.of(f.expression())));
                }
                m.show(names, e.getX(), e.getY());
            }
        });

        functions.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        functions.setCellRenderer(new javax.swing.DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getListCellRendererComponent(JList<?> list, Object v, int i, boolean selected, boolean focus) {
                final Catalog.Entry e = (Catalog.Entry) v;
                return super.getListCellRendererComponent(list, e.name + "   \u00b7 " + e.group, i, selected, focus);
            }
        });
        functions.addListSelectionListener(e -> {
            final Catalog.Entry f = functions.getSelectedValue();
            about.setText(f == null ? "" : f.written() + "\n\n" + f.help);
            about.setCaretPosition(0);
        });
        functions.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && functions.getSelectedValue() != null) {
                    // what is selected becomes its first argument
                    final String s = text.getSelectedText();
                    text.replaceSelection(functions.getSelectedValue().name + "(" + (s == null ? "" : s) + ")");
                    if (s == null) {
                        text.setCaretPosition(text.getCaretPosition() - 1);
                    }
                    text.requestFocusInWindow();
                }
            }
        });
        search.setToolTipText("Words in the name of a function or in what it does");
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                find();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                find();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                find();
            }
        });
        about.setEditable(false);
        about.setLineWrap(true);
        about.setWrapStyleWord(true);
        about.setFont(mono.deriveFont(12f));
        final JPanel f = new JPanel(new BorderLayout());
        f.add(search, BorderLayout.NORTH);
        final JSplitPane s = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(functions), new JScrollPane(about));
        s.setResizeWeight(0.7);
        f.add(s, BorderLayout.CENTER);

        final JTabbedPane t = new JTabbedPane();
        t.addTab("Names", new JScrollPane(names));
        t.addTab("Functions", f);
        t.setPreferredSize(new Dimension(330, 600));
        return t;
    }

    private static void key(JComponent c, KeyStroke k, Runnable r) {
        c.getInputMap().put(k, k.toString());
        c.getActionMap().put(k.toString(), new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        });
    }

    private static JButton button(String name, String help, Runnable r) {
        final JButton b = new JButton(name);
        b.setToolTipText(help);
        b.addActionListener(e -> r.run());
        return b;
    }

    private static void item(JPopupMenu m, String name, Runnable r) {
        final JMenuItem i = new JMenuItem(name);
        i.addActionListener(e -> r.run());
        m.add(i);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The names
    // ------------------------------------------------------------------------------------------------------------------

    private static Object node(TreePath p) {
        return ((DefaultMutableTreeNode) p.getLastPathComponent()).getUserObject();
    }

    private void refreshNames() {
        final Set<String> open = new LinkedHashSet<>();
        for (int i = 0; i < names.getRowCount(); i++) {
            if (names.isExpanded(i) && node(names.getPathForRow(i)) instanceof FieldTree.Field f) {
                open.add(f.expression());
            }
        }
        FieldTree.fill(root, session);
        tree.reload();
        for (int i = 0; i < names.getRowCount(); i++) {
            if (node(names.getPathForRow(i)) instanceof FieldTree.Field f && open.contains(f.expression())) {
                names.expandRow(i);
            }
        }
    }

    private void find() {
        final String[] words = search.getText().toLowerCase(Locale.ROOT).strip().split("\\s+");
        found.clear();
        final List<Catalog.Entry> later = new ArrayList<>();
        for (Catalog.Entry e : Catalog.all()) {
            final String n = e.name.toLowerCase(Locale.ROOT);
            final String all = n + " " + e.group + " " + e.help.toLowerCase(Locale.ROOT);
            boolean in = true;
            boolean named = true;
            for (String w : words) {
                in &= all.contains(w);
                named &= n.contains(w);
            }
            if (named) {
                found.addElement(e);
            } else if (in) {
                later.add(e);
            }
        }
        later.forEach(found::addElement);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Suggestions
    // ------------------------------------------------------------------------------------------------------------------

    private void suggest() {
        final List<Session.Suggestion> all = session.complete(text.getText(), text.getCaretPosition());
        if (all.isEmpty()) {
            suggestions.setVisible(false);
            return;
        }
        suggested.setListData(all.toArray(new Session.Suggestion[0]));
        suggested.setSelectedIndex(0);
        suggested.setVisibleRowCount(Math.min(12, all.size()));
        try {
            final Rectangle2D r = text.modelToView2D(text.getCaretPosition());
            suggestions.pack();
            suggestions.show(text, (int) r.getX(), (int) r.getMaxY() + 2);
            text.requestFocusInWindow();
        } catch (BadLocationException e) {
            suggestions.setVisible(false);
        }
    }

    private void take() {
        final Session.Suggestion s = suggested.getSelectedValue();
        suggestions.setVisible(false);
        if (s != null) {
            final int c = text.getCaretPosition();
            text.select(c - s.instead(), c);
            text.replaceSelection(s.text());
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Doing
    // ------------------------------------------------------------------------------------------------------------------

    /** What was done, or why it could not be. */
    private interface Work<T> {
        T run() throws Exception;
    }

    private interface Then<T> {
        void take(T value);
    }

    /** Does something away from the thread that draws; only the last thing asked for is shown. */
    private <T> void away(String doing, Work<T> work, Then<T> then) {
        final int mine = ++turn;
        final Timer slow = new Timer(250, e -> status.setText(doing + "\u2026"));
        slow.setRepeats(false);
        slow.start();
        worker.execute(() -> {
            T v = null;
            String wrong = null;
            try {
                v = work.run();
            } catch (OutOfMemoryError e) {
                wrong = "There is not enough memory for this at once: take fewer columns or rows.";
            } catch (StackOverflowError e) {
                wrong = "The expression is too deep.";
            } catch (Exception e) {
                wrong = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final T got = v;
            final String why = wrong;
            SwingUtilities.invokeLater(() -> {
                slow.stop();
                if (mine != turn) {
                    return;
                }
                if (why != null) {
                    status.setText("<html>" + why.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>") + "</html>");
                } else {
                    then.take(got);
                }
            });
        });
    }

    private record Done(Object value, Sheet sheet, String said) {
    }

    private void run() {
        final String t = text.getText().strip();
        if (t.isEmpty()) {
            return;
        }
        suggestions.setVisible(false);
        history.remove(t);
        history.add(t);
        if (history.size() > LAST) {
            history.remove(0);
        }
        place = history.size() - 1;
        away("Computing", () -> {
            final long t0 = System.nanoTime();
            final var seen = Sheaf.watch(() -> {
                final Object v = session.run(t);
                final Sheet s = Sheet.of(v, 6);
                s.page(0);
                return new Object[] {v, s};
            });
            final double ms = (System.nanoTime() - t0) / 1e6;
            final long read = seen.reads().values().stream().mapToLong(Long::longValue).sum();
            final Object v = seen.value()[0];
            final Sheet s = (Sheet) seen.value()[1];
            return new Done(v, s, shortened(Session.kind(v), 200) + String.format(Locale.ROOT, "   \u00b7   %.3g ms", ms) + (read == 0 ? "" : ", " + bytes(read) + " read of " + shortened(String.join(", ", seen.reads().keySet()), 90)));
        }, d -> {
            value = d.value();
            shown = t;
            rows.show(d.sheet());
            status.setText(d.said());
            look();
        });
    }

    private static String bytes(long n) {
        return n < 1000 ? n + " bytes" : n < 1_000_000 ? String.format(Locale.ROOT, "%.1f kB", n / 1e3) : String.format(Locale.ROOT, "%.1f MB", n / 1e6);
    }

    /** Fills the view that is in front. */
    private void look() {
        switch (views.getSelectedIndex()) {
            case 1 -> draw();
            case 2 -> explain();
            case 3 -> writeProgram();
            default -> {
            }
        }
    }

    private void explain() {
        if (!(value instanceof Sheaf s)) {
            inside.setText(value == null ? "" : "This is a value of Java, already computed: " + Session.kind(value));
            return;
        }
        final String t = shown;
        away("Looking", () -> {
            final StringBuilder sb = new StringBuilder("Type\n  ").append(s.typeText()).append("\n\nWhat is left to compute\n").append(indented(s.explain()));
            try {
                final Map<String, List<String>> needs = session.needs(t);
                if (!needs.isEmpty()) {
                    sb.append("\n\nWhat it needs of files\n");
                    needs.forEach((k, v) -> sb.append("  ").append(k).append(": ").append(String.join(", ", v)).append('\n'));
                }
            } catch (RuntimeException e) {
                // it cannot be done on an array without elements
            }
            return sb.append("\n\nHow it is held\n").append(indented(s.structure())).toString();
        }, r -> {
            inside.setText(r);
            inside.setCaretPosition(0);
        });
    }

    private static String indented(String s) {
        return "  " + s.replace("\n", "\n  ");
    }

    private void draw() {
        if (value == null) {
            return;
        }
        final Object v = value;
        final String t = shown;
        final Integer n;
        final Double lo;
        final Double hi;
        try {
            n = bins.getText().isBlank() ? null : Integer.valueOf(bins.getText().strip());
            lo = from.getText().isBlank() ? null : Double.valueOf(from.getText().strip());
            hi = to.getText().isBlank() ? null : Double.valueOf(to.getText().strip());
        } catch (NumberFormatException e) {
            plotted.setText("Bins, from and to take numbers.");
            return;
        }
        final String w = weight.getText().strip();
        final String u = against.getText().strip();
        away("Drawing", () -> {
            final Sheaf x = Sheaf.of(v);
            final Sheaf q = w.isEmpty() ? null : Sheaf.of(session.run(w));
            final Histogram.Bins b = new Histogram.Bins(n, lo, hi);
            final String title = shortened(t.replaceAll("\\s*\n\\s*", "; "), 90);
            return u.isEmpty() ? Histogram.of(x, q, b, title) : Histogram.of(x, Sheaf.of(session.run(u)), q, b, new Histogram.Bins(n, null, null), title + "  against  " + u);
        }, h -> {
            plot.showHistogram(h.plot());
            plot.setStyle(RootPlot.Style.STEPS);
            plot.setLogY(log.isSelected());
            plotted.setText(h.summary());
            plot.repaint();
        });
    }

    private void writeProgram() {
        if (shown.isEmpty()) {
            return;
        }
        try {
            program.setText(Programs.of((Programs.Language) language.getSelectedItem(), session.recipe(shown), shown));
        } catch (RuntimeException e) {
            program.setText(e.getMessage());
        }
        program.setCaretPosition(0);
    }

    private void newProgram() {
        final Programs.Language l = (Programs.Language) language.getSelectedItem();
        final JFileChooser c = new JFileChooser(WorkingDirectory.get().toFile());
        c.setSelectedFile(new File(WorkingDirectory.get().toFile(), (l == Programs.Language.JAVA ? "Analysis" : "sheaf_analysis") + "." + l.ending));
        if (c.showSaveDialog(this) != JFileChooser.APPROVE_OPTION || !sure(c.getSelectedFile())) {
            return;
        }
        final String all = program.getText();
        away("Writing", () -> java.nio.file.Files.writeString(c.getSelectedFile().toPath(), all), p -> {
            status.setText("Written: " + p);
            final com.sphere.ui.SphereCoderFrame frame = com.sphere.Sphere.editorWindow();
            if (frame != null) {
                frame.openFileInternally(p.toFile());
                frame.setVisible(true);
                frame.toFront();
            }
        });
    }

    private boolean sure(File f) {
        return !f.exists() || JOptionPane.showConfirmDialog(this, f.getName() + " exists: write over it?", "Sheaf", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION;
    }

    private void keep() {
        if (value == null) {
            return;
        }
        final String n = JOptionPane.showInputDialog(this, "A name for " + shortened(shown, 60), session.free("x"));
        if (n != null && !n.isBlank()) {
            try {
                // done again under the name, so that a program of it has it too
                final String t = shown.strip();
                session.run(t.contains("\n") || t.contains(";") || t.contains("#") ? t + "\n" : n.strip() + " = (" + t + ")");
                if (!session.names().containsKey(n.strip())) {
                    session.put(n.strip(), value);
                }
            } catch (RuntimeException e) {
                status.setText(e.getMessage());
            }
        }
    }

    private void openFiles() {
        final JFileChooser c = new JFileChooser(WorkingDirectory.get().toFile());
        c.setMultiSelectionEnabled(true);
        c.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        if (c.showOpenDialog(this) != JFileChooser.APPROVE_OPTION || c.getSelectedFiles().length == 0) {
            return;
        }
        final List<String> files = new ArrayList<>();
        for (File f : c.getSelectedFiles()) {
            files.add('"' + f.getPath().replace('\\', '/') + '"');
        }
        final String n = session.free(c.getSelectedFiles()[0].getName().replaceFirst("\\.[A-Za-z0-9]{1,11}$", ""));
        text.setText(n + " = read(" + (files.size() == 1 ? files.get(0) : "[" + String.join(", ", files) + "]") + ")\n" + n);
        run();
    }

    private void write() {
        if (value == null) {
            return;
        }
        final JFileChooser c = new JFileChooser(WorkingDirectory.get().toFile());
        c.setSelectedFile(new File(WorkingDirectory.get().toFile(), "sheaf.parquet"));
        c.setToolTipText(".parquet .feather .root .npy .npz .json .jsonl .csv .avro .safetensors .sheaf");
        if (c.showSaveDialog(this) != JFileChooser.APPROVE_OPTION || !sure(c.getSelectedFile())) {
            return;
        }
        final Object v = value;
        away("Writing", () -> Catalog.call("write", Sheaf.of(v), c.getSelectedFile().getPath()), p -> status.setText("Written: " + p));
    }

    private void earlier(int by) {
        if (!history.isEmpty()) {
            place = Math.clamp(place + by, 0, history.size() - 1);
            text.setText(history.get(place));
        }
    }

    /** A row looked at alone. */
    private void deeper(int row) {
        if (row >= 0 && value instanceof Sheaf s && !s.isSingle() && !shown.contains("\n") && !shown.contains(";") && !shown.matches("[A-Za-z_]\\w*\\s*=[^=].*")) {
            text.setText((shown.matches("[\\w.\\[\\]\"', :]+") ? shown : "(" + shown + ")") + "[" + row + "]");
            run();
        }
    }

    private static String shortened(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 3) + "...";
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The table
    // ------------------------------------------------------------------------------------------------------------------

    /** The rows of a sheet; those not there yet are asked for and drawn when they are. */
    private final class Rows extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private transient Sheet sheet;
        private final transient Map<Integer, Boolean> asked = new LinkedHashMap<>();
        private final transient ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
            final Thread t = new Thread(null, r, "sheaf-rows", 64L << 20);
            t.setDaemon(true);
            return t;
        });

        void show(Sheet s) {
            sheet = s;
            asked.clear();
            fireTableStructureChanged();
            final java.awt.FontMetrics m = table.getFontMetrics(table.getFont());
            final String[][] first = s.page(0);
            for (int c = 0; c < s.names().size(); c++) {
                int w = m.stringWidth(s.names().get(c)) + 24;
                for (int r = 0; r < Math.min(40, first.length); r++) {
                    w = Math.max(w, m.stringWidth(first[r][c]) + 16);
                }
                table.getColumnModel().getColumn(c + 1).setPreferredWidth(Math.min(w, 460));
            }
            table.getColumnModel().getColumn(0).setPreferredWidth(m.stringWidth(Integer.toString(s.size())) + 20);
            table.scrollRectToVisible(new Rectangle(new Point(0, 0)));
        }

        @Override
        public int getRowCount() {
            return sheet == null ? 0 : sheet.size();
        }

        @Override
        public int getColumnCount() {
            return sheet == null ? 0 : sheet.names().size() + 1;
        }

        @Override
        public String getColumnName(int c) {
            return c == 0 ? "" : sheet.names().get(c - 1);
        }

        @Override
        public Object getValueAt(int r, int c) {
            if (c == 0) {
                return Integer.toString(r);
            }
            final int page = r / Sheet.PAGE;
            final String[][] there = sheet.ready(page);
            if (there != null) {
                return there[r % Sheet.PAGE][c - 1];
            }
            if (asked.putIfAbsent(page, true) == null) {
                final Sheet of = sheet;
                reader.execute(() -> {
                    String wrong = null;
                    try {
                        of.page(page);
                    } catch (RuntimeException | OutOfMemoryError e) {
                        wrong = e.getMessage();
                    }
                    final String why = wrong;
                    SwingUtilities.invokeLater(() -> {
                        if (sheet == of) {
                            if (why == null) {
                                asked.remove(page);
                                fireTableRowsUpdated(page * Sheet.PAGE, Math.min(of.size(), (page + 1) * Sheet.PAGE) - 1);
                            } else {
                                status.setText(why);
                            }
                        }
                    });
                });
            }
            return "\u2026";
        }
    }

    /** Numbers on the right, what is missing paler. */
    private final class Cell extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getTableCellRendererComponent(JTable t, Object v, boolean selected, boolean focus, int r, int c) {
            super.getTableCellRendererComponent(t, v, selected, focus, r, c);
            final int k = t.convertColumnIndexToModel(c);
            setHorizontalAlignment(k == 0 || rows.sheet.isNumber(k - 1) ? SwingConstants.RIGHT : SwingConstants.LEFT);
            setEnabled(k != 0 && !"None".equals(v));
            setToolTipText(k == 0 ? null : rows.sheet.names().get(k - 1) + ": " + shortened(rows.sheet.types().get(k - 1), 120));
            return this;
        }
    }

    /** The window of a session, not shown, for tests. */
    static SheafWindow of(Session s) {
        return new SheafWindow(s);
    }

    void does(String expression, int view) {
        views.setSelectedIndex(view);
        text.setText(expression);
        run();
    }

    /** What is in the window, for tests. */
    String said() {
        return status.getText() + "\n" + rows.getRowCount() + " x " + rows.getColumnCount() + "\n" + plotted.getText() + "\n" + inside.getText() + "\n" + program.getText();
    }
}
