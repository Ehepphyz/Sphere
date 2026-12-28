package com.sphere.core.commands.components.sedit;

import com.sphere.core.commands.components.editor.EditorState;
import com.sphere.core.commands.components.editor.EditorTheme;
import com.sphere.core.commands.components.g4editor.Icons;
import com.sphere.core.commands.components.g4editor.SphereCreo;
import com.sphere.core.commands.components.sedit.TexModel.Edit;
import com.sphere.core.commands.components.sedit.TexModel.Label;
import com.sphere.core.commands.components.sedit.TexModel.Node;
import com.sphere.core.commands.components.sedit.TexModel.Ref;
import com.sphere.core.commands.components.sedit.TexModel.Sort;
import com.sphere.core.commands.components.sedit.TexModel.Source;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * The document as a tree of what it holds, worked on as one works on the model tree of a CAD program: a section or a
 * figure is dragged to another place and its text follows, suppressed and resumed without being lost, promoted, renamed
 * with all that refers to it, or typeset alone. Equations are drawn as they will be printed. The arrow says where the
 * writing stands.
 */
final class SeditTree extends JPanel {
    private static final long serialVersionUID = 1L;

    /** What the tree asks of the window. */
    interface Host {
        TexModel model();

        List<TexCheck.Problem> problems();

        void go(Path file, int offset);

        /** Makes edits in the files they belong to; what is said of it. */
        void apply(List<Edit> edits, String what);

        void toPdf(Node n);

        void only(Node n);

        /** Opens what changes a figure, a table, an equation. */
        void define(Node n);
    }

    private record Row(Node node, int depth, boolean kids, boolean open) {
    }

    private final transient Host host;
    private final Canvas canvas = new Canvas();
    private final JScrollPane scroll = new JScrollPane(canvas);
    private final JTextField filter = new JTextField();
    private final transient List<Row> rows = new ArrayList<>();
    private final transient Set<String> closed = new HashSet<>();
    private final transient Map<String, TexMath.Formula> drawn = new HashMap<>();
    private int[] tops = {0};
    private transient Node here;
    private JTextField renaming;
    private boolean equations = EditorState.flag("sedit.tree.equations", true), floats = EditorState.flag("sedit.tree.floats", true),
        rest = EditorState.flag("sedit.tree.rest", true), draws = EditorState.flag("sedit.tree.draws", true);

    SeditTree(Host host) {
        super(new BorderLayout());
        this.host = host;
        final SphereCreo.Palette p = SphereCreo.palette();
        final JPanel north = new JPanel(new BorderLayout(4, 0));
        north.setBackground(p.navBg());
        north.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 4));
        filter.setFont(SphereCreo.UI);
        filter.setBackground(p.field());
        filter.setForeground(p.text());
        filter.setCaretColor(p.text());
        filter.setToolTipText("Show only what has these words in its title or its label");
        filter.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(p.fieldLine()), BorderFactory.createEmptyBorder(2, 5,
            2, 5)));
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                renew();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                renew();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                renew();
            }
        });
        north.add(filter, BorderLayout.CENTER);
        final JPanel tools = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        tools.setOpaque(false);
        final SphereCreo.Button[] show = new SphereCreo.Button[1];
        show[0] = new SphereCreo.Button(SphereCreo.Size.ICON, Icons.eye(16, true), "Show", "What the tree shows", () -> shown(show[0]));
        tools.add(show[0]);
        tools.add(new SphereCreo.Button(SphereCreo.Size.ICON, Icons.tree(16), "Fold", "Fold or open all", () -> {
            if (closed.isEmpty()) {
                fold(host.model() == null ? null : host.model().root);
            } else {
                closed.clear();
            }
            renew();
        }));
        north.add(tools, BorderLayout.EAST);
        add(north, BorderLayout.NORTH);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(p.navBg());
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        add(scroll, BorderLayout.CENTER);
    }

    private void shown(Component c) {
        final JPopupMenu m = new JPopupMenu();
        check(m, "Equations", equations, "sedit.tree.equations", v -> equations = v);
        check(m, "Figures and tables", floats, "sedit.tree.floats", v -> floats = v);
        check(m, "Theorems, listings, files", rest, "sedit.tree.rest", v -> rest = v);
        m.addSeparator();
        check(m, "Draw the equations", draws, "sedit.tree.draws", v -> draws = v);
        m.show(c, 0, c.getHeight());
    }

    private void check(JPopupMenu m, String label, boolean on, String key, java.util.function.Consumer<Boolean> set) {
        final JCheckBoxMenuItem i = new JCheckBoxMenuItem(label, on);
        i.addActionListener(e -> {
            set.accept(i.isSelected());
            EditorState.setFlag(key, i.isSelected());
            renew();
        });
        m.add(i);
    }

    private void fold(Node n) {
        if (n != null) {
            for (Node k : n.kids) {
                if (!k.kids.isEmpty()) {
                    closed.add(key(k));
                }
                fold(k);
            }
        }
    }

    /** What a thing is known by from one reading to the next. */
    private static String key(Node n) {
        return n.sort + "|" + n.level + "|" + (n.label.isEmpty() ? n.title : n.label) + "|" + n.file;
    }

    private boolean wanted(Node n) {
        return switch (n.sort) {
            case EQUATION -> equations;
            case FIGURE, TABLE -> floats;
            case THEOREM, LISTING, ALGORITHM, INPUT -> rest;
            default -> true;
        };
    }

    /** Shows the document as it was last read. */
    void renew() {
        rows.clear();
        final TexModel m = host.model();
        final String q = filter.getText().strip().toLowerCase(Locale.ROOT);
        if (m != null) {
            rows.add(new Row(m.root, 0, true, true));
            for (Node k : m.root.kids) {
                add(k, 1, q);
            }
        }
        tops = new int[rows.size() + 1];
        for (int k = 0; k < rows.size(); k++) {
            tops[k + 1] = tops[k] + canvas.height(rows.get(k));
        }
        if (drawn.size() > 600) {
            drawn.clear();
        }
        canvas.revalidate();
        canvas.repaint();
    }

    private boolean add(Node n, int depth, String q) {
        final boolean hit = q.isEmpty() || (n.title + " " + n.label + " " + n.number).toLowerCase(Locale.ROOT).contains(q);
        final int at = rows.size();
        boolean any = wanted(n) && hit;
        final boolean open = !q.isEmpty() || !closed.contains(key(n));
        boolean kids = false;
        for (Node k : n.kids) {
            kids |= wanted(k) || !k.kids.isEmpty();
        }
        if (wanted(n)) {
            rows.add(new Row(n, depth, kids, open));
        }
        if (open) {
            for (Node k : n.kids) {
                any |= add(k, wanted(n) ? depth + 1 : depth, q);
            }
        }
        if (!any) {
            while (rows.size() > at) {
                rows.remove(rows.size() - 1);
            }
        }
        return any;
    }

    /** Says where the caret is: its row is marked, and comes in sight. */
    void at(Path file, int offset) {
        final TexModel m = host.model();
        final Node n = m == null ? null : m.nodeAt(file, offset);
        if (n == here) {
            return;
        }
        here = n;
        final int r = rowOf(n);
        if (r >= 0 && !canvas.dragging()) {
            canvas.scrollRectToVisible(new Rectangle(0, tops[r], 10, tops[r + 1] - tops[r]));
        }
        canvas.repaint();
    }

    private int rowOf(Node n) {
        for (Node k = n; k != null; k = k.parent) {
            for (int r = 0; r < rows.size(); r++) {
                if (rows.get(r).node == k) {
                    return r;
                }
            }
        }
        return -1;
    }

    JComponent canvas() {
        return canvas;
    }

    // ------------------------------------------------------------------
    // What can be done with a thing
    // ------------------------------------------------------------------

    /** The whole lines a thing takes in its file. */
    private static int[] range(Source s, Node n) {
        final int from = s.lineStart(s.line(n.start));
        int to = Math.max(n.end, n.start);
        if (n.sort != Sort.SECTION || to >= s.text.length()) {
            to = Math.min(s.text.length(), s.lineEnd(s.line(to)) + 1);
        } else {
            to = Math.max(from, s.lineStart(s.line(to)) == to ? to : Math.min(s.text.length(), s.lineEnd(s.line(to)) + 1));
        }
        return new int[] {from, to};
    }

    private static boolean movable(Node n) {
        return n.sort != Sort.ROOT && n.sort != Sort.PREAMBLE;
    }

    /** Moves a thing with all it holds to the line before or after another. Null when it cannot be. */
    static List<Edit> shift(TexModel m, Node n, Node to, boolean after) {
        final Source a = m.source(n.file), b = m.source(to.file);
        if (a == null || b == null || !movable(n)) {
            return null;
        }
        final int[] r = range(a, n);
        int at;
        if (to.sort == Sort.ROOT) {
            return null;
        } else if (to.sort == Sort.PREAMBLE) {
            if (!after || m.bodyAt < 0) {
                return null;
            }
            at = Math.min(b.text.length(), b.lineEnd(b.line(m.bodyAt)) + 1);
        } else if (after) {
            at = range(b, to)[1];
        } else {
            at = range(b, to)[0];
        }
        if (a == b && at >= r[0] && at <= r[1]) {
            return null;
        }
        String t = a.text.substring(r[0], r[1]);
        t = t.endsWith("\n") ? t : t + "\n";
        final String gap = n.sort == Sort.SECTION ? "\n" : "";
        final boolean blank = at == 0 || at >= 2 && b.text.startsWith("\n\n", at - 2);
        final String start = at > 0 && b.text.charAt(at - 1) != '\n' ? "\n" : "";
        return List.of(new Edit(to.file, at, at, start + (blank ? "" : gap) + t + (t.endsWith("\n\n") ? "" : gap)), new Edit(n.file, r[0], r[1],
            ""));
    }

    /** Leaves a thing out of the document, without losing it, or brings it back. */
    static List<Edit> suppress(TexModel m, Node n) {
        final Source s = m.source(n.file);
        if (n.sort == Sort.SUPPRESSED) {
            final int open = s.line(n.start), shut = s.line(Math.max(n.start, n.end - 1));
            return List.of(new Edit(n.file, s.lineStart(open), Math.min(s.text.length(), s.lineEnd(open) + 1), ""), new Edit(n.file, s.lineStart(
                shut), Math.min(s.text.length(), s.lineEnd(shut) + 1), ""));
        }
        final int[] r = range(s, n);
        final boolean ends = r[1] > 0 && s.text.charAt(r[1] - 1) == '\n';
        return List.of(new Edit(n.file, r[0], r[0], "\\iffalse % suppressed\n"), new Edit(n.file, r[1], r[1], (ends ? "" : "\n")
            + "\\fi % suppressed\n"));
    }

    private static final String[] LEVELS = {"part", "chapter", "section", "subsection", "subsubsection", "paragraph", "subparagraph"};

    /** Raises or lowers a section with those it holds. Null when one of them cannot be. */
    static List<Edit> level(TexModel m, Node n, int by) {
        final List<Edit> out = new ArrayList<>();
        final boolean chapters = m.docClass.matches("report|book|memoir|scrreprt|scrbook");
        return level(m, n, by, chapters, out) ? out : null;
    }

    private static boolean level(TexModel m, Node n, int by, boolean chapters, List<Edit> out) {
        if (n.sort == Sort.SECTION) {
            final int l = n.level + 1 + by;
            if (l < (chapters ? 1 : 2) || l >= LEVELS.length) {
                return false;
            }
            final String t = m.source(n.file).text, old = LEVELS[n.level + 1];
            if (!t.startsWith("\\" + old, n.start)) {
                return false;
            }
            out.add(new Edit(n.file, n.start + 1, n.start + 1 + old.length(), LEVELS[l]));
        }
        for (Node k : n.kids) {
            if (!level(m, k, by, chapters, out)) {
                return false;
            }
        }
        return true;
    }

    /** Gives a label another name wherever it stands. */
    static List<Edit> relabel(TexModel m, String old, String now) {
        final List<Edit> out = new ArrayList<>();
        for (Label l : m.labels) {
            if (l.name().equals(old)) {
                out.add(new Edit(l.file(), l.from(), l.to(), now));
            }
        }
        for (Ref r : m.refs) {
            if (r.name().equals(old)) {
                out.add(new Edit(r.file(), r.from(), r.to(), now));
            }
        }
        return out;
    }

    private void done(List<Edit> e, String what) {
        if (e != null && !e.isEmpty()) {
            host.apply(e, what);
        } else {
            java.awt.Toolkit.getDefaultToolkit().beep();
        }
    }

    private static String called(Node n) {
        return n.title.isEmpty() ? n.sort.name().toLowerCase(Locale.ROOT) : "“" + TexModel.shorten(TexModel.clean(n.title), 40) + "”";
    }

    private void menu(Node n, Component c, int x, int y) {
        final TexModel m = host.model();
        final JPopupMenu p = new JPopupMenu();
        final boolean latex = m.isLatex() || !m.labels.isEmpty();
        if (n.sort == Sort.FIGURE || n.sort == Sort.TABLE || n.sort == Sort.EQUATION) {
            item(p, "Edit definition…", Icons.convert(16), true, () -> host.define(n));
        }
        if (n.titleTo > n.titleFrom) {
            item(p, "Rename…", SeditIcons.of(16, "italic"), true, () -> rename(n));
        }
        if (!n.label.isEmpty() && latex) {
            item(p, "Rename its label everywhere…", SeditIcons.of(16, "label"), true, () -> renameLabel(n));
        }
        if (n.label.isEmpty() && latex && (n.sort == Sort.SECTION || n.sort == Sort.EQUATION || n.sort == Sort.FIGURE || n.sort
            == Sort.TABLE) && n.numbered) {
            item(p, "Give it a label", SeditIcons.of(16, "label"), true, () -> label(m, n));
        }
        if (p.getComponentCount() > 0) {
            p.addSeparator();
        }
        item(p, "Show in the PDF", SeditIcons.of(16, "topdf"), true, () -> host.toPdf(n));
        if (latex && n.sort == Sort.SECTION) {
            item(p, "Typeset only this", SeditIcons.of(16, "only"), true, () -> host.only(n));
        }
        if (movable(n) && latex) {
            p.addSeparator();
            item(p, n.sort == Sort.SUPPRESSED ? "Resume" : "Suppress", SeditIcons.of(16, "suppressed"), n.sort != Sort.REFERENCES, () -> done(
                suppress(m, n), n.sort == Sort.SUPPRESSED ? "It is back in the document." : called(n) + " is left out of the document: its text"
                    + " stays, Resume brings it back."));
        }
        if (n.sort == Sort.SECTION && latex) {
            item(p, "Raise its level", SeditIcons.of(16, "promote"), level(m, n, -1) != null, () -> done(level(m, n, -1), called(n)
                + " was raised, with what it holds."));
            item(p, "Lower its level", SeditIcons.of(16, "demote"), level(m, n, 1) != null, () -> done(level(m, n, 1), called(n)
                + " was lowered, with what it holds."));
        }
        if (movable(n)) {
            final List<Node> beside = n.parent == null ? List.of() : n.parent.kids;
            final int k = beside.indexOf(n);
            item(p, "Move up", SeditIcons.of(16, "up"), k > 0 && movable(beside.get(k - 1)), () -> done(shift(m, n, beside.get(k - 1), false),
                called(n) + " was moved up."));
            item(p, "Move down", SeditIcons.of(16, "down"), k >= 0 && k + 1 < beside.size(), () -> done(shift(m, n, beside.get(k + 1), true),
                called(n) + " was moved down."));
            p.addSeparator();
            item(p, "Delete", Icons.trash(16), true, () -> {
                final int[] r = range(m.source(n.file), n);
                done(List.of(new Edit(n.file, r[0], r[1], "")), called(n) + " was deleted. Ctrl+Z brings it back.");
            });
        }
        p.show(c, x, y);
    }

    private static void item(JPopupMenu p, String label, Icon icon, boolean on, Runnable r) {
        final JMenuItem i = new JMenuItem(label, icon);
        i.setEnabled(on);
        i.addActionListener(e -> r.run());
        p.add(i);
    }

    private void label(TexModel m, Node n) {
        final Source s = m.source(n.file);
        final String prefix = n.sort == Sort.SECTION ? "sec:" : n.sort == Sort.EQUATION ? "eq:" : n.sort == Sort.FIGURE ? "fig:" : "tab:";
        final String name = TexCheck.freeLabel(m, prefix, n.sort == Sort.EQUATION && n.parent != null ? n.parent.title : n.title);
        int at;
        if (n.sort == Sort.SECTION) {
            at = s.text.indexOf('}', Math.max(n.titleTo, n.start)) + 1;
        } else if (n.titleTo > n.titleFrom && n.sort != Sort.EQUATION) {
            at = s.text.indexOf('}', n.titleTo) + 1;
        } else {
            at = s.text.lastIndexOf("\\end{", Math.max(0, n.end - 1));
        }
        if (at > 0) {
            done(List.of(new Edit(n.file, at, at, "\\label{" + name + "}" + (n.sort == Sort.EQUATION ? "\n" : ""))), "Its label is " + name
                + ".");
        }
    }

    /** Types a new name over the row. */
    private void over(Node n, String old, java.util.function.Consumer<String> take) {
        final int r = rowOf(n);
        if (r < 0) {
            return;
        }
        if (renaming != null) {
            canvas.remove(renaming);
        }
        final JTextField f = new JTextField(old);
        f.setFont(SphereCreo.UI);
        f.setBackground(EditorTheme.background());
        f.setForeground(EditorTheme.foreground());
        f.setCaretColor(EditorTheme.foreground());
        f.setBorder(BorderFactory.createLineBorder(EditorTheme.link()));
        final int x = 24 + 14 * rows.get(r).depth;
        f.setBounds(x, tops[r] + 1, Math.max(120, canvas.getWidth() - x - 6), 22);
        final boolean[] over = {false};
        final Runnable away = () -> {
            over[0] = true;
            canvas.remove(f);
            canvas.repaint();
            renaming = null;
        };
        f.addActionListener(e -> {
            if (!over[0]) {
                away.run();
                if (!f.getText().equals(old) && !f.getText().isBlank()) {
                    take.accept(f.getText().strip());
                }
            }
        });
        f.getInputMap().put(KeyStroke.getKeyStroke("ESCAPE"), "away");
        f.getActionMap().put("away", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                away.run();
            }
        });
        f.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                if (!over[0]) {
                    away.run();
                }
            }
        });
        renaming = f;
        canvas.add(f);
        f.requestFocusInWindow();
        f.selectAll();
        canvas.repaint();
    }

    private void rename(Node n) {
        final Source s = host.model().source(n.file);
        over(n, s.text.substring(n.titleFrom, n.titleTo), v -> done(List.of(new Edit(n.file, n.titleFrom, n.titleTo, v)), "Renamed."));
    }

    private void renameLabel(Node n) {
        over(n, n.label, v -> {
            final TexModel m = host.model();
            if (m.byName.containsKey(v)) {
                host.apply(List.of(), "There is a label " + v + " already.");
                return;
            }
            final List<Edit> e = relabel(m, n.label, v.replaceAll("[{}\\\\,#%~\\s]+", "-"));
            done(e, "The label was renamed in " + e.size() + (e.size() == 1 ? " place." : " places."));
        });
    }

    // ------------------------------------------------------------------
    // The rows
    // ------------------------------------------------------------------

    private final class Canvas extends JComponent {
        private static final long serialVersionUID = 1L;

        private transient Row pressed;
        private Point from;
        private int drop = -1;
        private boolean dropAfter, drag;
        private int hot = -1;

        Canvas() {
            setLayout(null);
            setOpaque(true);
            final MouseAdapter m = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    final int r = rowAt(e.getY());
                    if (r < 0) {
                        return;
                    }
                    final Row w = rows.get(r);
                    if (e.isPopupTrigger() || SwingUtilities.isRightMouseButton(e)) {
                        if (w.node.sort != Sort.ROOT) {
                            menu(w.node, canvas, e.getX(), e.getY());
                        }
                        return;
                    }
                    final int x = 6 + 14 * w.depth;
                    if (w.kids && e.getX() >= x - 4 && e.getX() < x + 12) {
                        if (!closed.remove(key(w.node))) {
                            closed.add(key(w.node));
                        }
                        renew();
                        return;
                    }
                    pressed = w;
                    from = e.getPoint();
                    if (e.getClickCount() == 2) {
                        switch (w.node.sort) {
                            case FIGURE, TABLE, EQUATION -> host.define(w.node);
                            case SECTION -> rename(w.node);
                            default -> host.go(w.node.file, w.node.start);
                        }
                    }
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    if (pressed == null || !movable(pressed.node) || !drag && from.distance(e.getPoint()) < 6) {
                        return;
                    }
                    drag = true;
                    final int r = rowAt(Math.max(0, e.getY()));
                    drop = r;
                    if (r >= 0) {
                        dropAfter = e.getY() > (tops[r] + tops[r + 1]) / 2;
                        if (shift(host.model(), pressed.node, rows.get(r).node, dropAfter) == null || inside(rows.get(r).node, pressed.node)) {
                            drop = -1;
                        }
                    }
                    setCursor(Cursor.getPredefinedCursor(drop < 0 ? Cursor.DEFAULT_CURSOR : Cursor.MOVE_CURSOR));
                    scrollRectToVisible(new Rectangle(0, e.getY() - 10, 1, 20));
                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    final Row w = pressed;
                    pressed = null;
                    if (drag) {
                        drag = false;
                        setCursor(Cursor.getDefaultCursor());
                        if (drop >= 0 && w != null) {
                            done(shift(host.model(), w.node, rows.get(drop).node, dropAfter), called(w.node) + " was moved, with all it holds.");
                        }
                        drop = -1;
                        repaint();
                    } else if (w != null && e.getClickCount() == 1 && !SwingUtilities.isRightMouseButton(e)) {
                        host.go(w.node.file, w.node.sort == Sort.EQUATION || w.node.titleFrom <= 0 ? w.node.start : w.node.titleFrom);
                    }
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    final int r = rowAt(e.getY());
                    if (r != hot) {
                        hot = r;
                        repaint();
                    }
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hot = -1;
                    repaint();
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
            // the tip is asked for where the mouse is: an empty one was shown as an empty frame below the rows,
            // and a null one in between took the canvas off the tips until the mouse left it
            javax.swing.ToolTipManager.sharedInstance().registerComponent(this);
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            final int r = drag || host.model() == null ? -1 : rowAt(e.getY());
            return r < 0 ? null : tip(rows.get(r).node);
        }

        boolean dragging() {
            return drag;
        }

        private static boolean inside(Node n, Node of) {
            for (Node k = n; k != null; k = k.parent) {
                if (k == of) {
                    return true;
                }
            }
            return false;
        }

        private String tip(Node n) {
            final StringBuilder b = new StringBuilder("<html>").append(escape(n.title.isEmpty() ? n.sort.name().charAt(0) + n.sort.name()
                .substring(1).toLowerCase(Locale.ROOT) : TexModel.clean(n.title)));
            if (!n.label.isEmpty()) {
                b.append("<br>").append(escape(n.label)).append(": referred to ").append(host.model().usesOf(n.label)).append(" times");
            }
            if (n.totalWords() > 0) {
                b.append("<br>").append(n.totalWords()).append(" words");
            }
            return b.toString();
        }

        private static String escape(String s) {
            return s.replace("&", "&amp;").replace("<", "&lt;");
        }

        private int rowAt(int y) {
            for (int r = 0; r < rows.size(); r++) {
                if (y >= tops[r] && y < tops[r + 1]) {
                    return r;
                }
            }
            return -1;
        }

        private TexMath.Formula formula(Node n) {
            final TexModel m = host.model();
            final Source s = m.source(n.file);
            if (s == null || n.end <= n.start || n.end > s.text.length()) {
                return null;
            }
            TexModel.Zone z = m.zoneAt(n.file, n.start + 1);
            if (z == null) {
                z = m.zoneAt(n.file, (n.start + n.end) / 2);
            }
            if (z == null) {
                return null;
            }
            final String tex = m.formula(z);
            return drawn.computeIfAbsent(tex, k -> TexMath.set(k.replaceAll("\\\\label\\{[^}]*\\}", ""), 13, false, m.macros));
        }

        int height(Row r) {
            if (r.node.sort == Sort.EQUATION && draws) {
                final TexMath.Formula f = formula(r.node);
                if (f != null && f.width > 0) {
                    return (int) Math.max(23, Math.min(52, (f.height + f.depth) * scale(r, f) + 8));
                }
            }
            return 23;
        }

        private double scale(Row r, TexMath.Formula f) {
            final double room = Math.max(60, scroll.getViewport().getWidth() - 14 * r.depth - 24 - 40);
            return Math.max(0.55, Math.min(1, Math.min(room / f.width, 44 / (f.height + f.depth))));
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(120, tops[tops.length - 1] + 30);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            final SphereCreo.Palette p = SphereCreo.palette();
            final Graphics2D g = SphereCreo.smooth(g0);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
            g.setColor(p.navBg());
            g.fillRect(0, 0, getWidth(), getHeight());
            final Rectangle clip = g0.getClipBounds();
            final int mine = rowOf(here);
            final List<TexCheck.Problem> bad = host.problems();
            for (int r = 0; r < rows.size(); r++) {
                if (tops[r + 1] < clip.y || tops[r] > clip.y + clip.height) {
                    continue;
                }
                row(g, p, r, r == mine, bad);
            }
            if (mine >= 0 && !drag) {
                // "Insert here": what is written next goes after this
                final int y = tops[mine + 1], x = 6 + 14 * rows.get(mine).depth;
                g.setColor(Icons.GREEN);
                g.setStroke(new BasicStroke(1.4f));
                g.drawLine(x + 6, y, getWidth() - 8, y);
                final Path2D.Double a = new Path2D.Double();
                a.moveTo(x - 2, y - 4);
                a.lineTo(x + 6, y);
                a.lineTo(x - 2, y + 4);
                a.closePath();
                g.fill(a);
            }
            if (drop >= 0) {
                final int y = dropAfter ? tops[drop + 1] : tops[drop];
                g.setColor(EditorTheme.link());
                g.setStroke(new BasicStroke(2.4f));
                g.drawLine(8 + 14 * rows.get(drop).depth, y, getWidth() - 6, y);
                g.fillOval(4 + 14 * rows.get(drop).depth, y - 3, 7, 7);
            }
            g.dispose();
        }

        private void row(Graphics2D g, SphereCreo.Palette p, int r, boolean mine, List<TexCheck.Problem> bad) {
            final Row w = rows.get(r);
            final Node n = w.node;
            final int y = tops[r], h = tops[r + 1] - y, x = 6 + 14 * w.depth;
            if (mine || r == hot) {
                g.setColor(mine ? SphereCreo.alpha(p.accent(), p.dark() ? 60 : 40) : p.hover());
                g.fillRect(0, y, getWidth(), h);
            }
            if (w.kids && w.depth > 0) {
                g.setColor(p.textDim());
                final Path2D.Double t = new Path2D.Double();
                final double cx = x + 4, cy = y + 11.5;
                if (w.open) {
                    t.moveTo(cx - 4, cy - 2);
                    t.lineTo(cx + 4, cy - 2);
                    t.lineTo(cx, cy + 3);
                } else {
                    t.moveTo(cx - 2, cy - 4);
                    t.lineTo(cx + 3, cy);
                    t.lineTo(cx - 2, cy + 4);
                }
                t.closePath();
                g.fill(t);
            }
            SeditIcons.sort(16, n.sort).paintIcon(this, g, x + 12, y + 3);
            int left = x + 32, right = getWidth() - 8;
            final boolean off = n.sort == Sort.SUPPRESSED;
            // how bad it is there
            TexCheck.Level worst = null;
            for (TexCheck.Problem b : bad) {
                if (n.sort != Sort.ROOT && b.file().equals(n.file) && b.from() >= n.start && b.from() < n.end && b.level() != TexCheck.Level.ADVICE
                    && (worst == null || b.level().compareTo(worst) < 0) && (n.kids.isEmpty() || !w.open || own(n, b.from()))) {
                    worst = b.level();
                }
            }
            if (worst != null) {
                g.setColor(worst == TexCheck.Level.ERROR ? EditorTheme.errorSquiggle() : EditorTheme.warningSquiggle());
                g.fillOval(right - 7, y + 8, 7, 7);
                right -= 12;
            }
            g.setFont(SphereCreo.SMALL);
            final FontMetrics small = g.getFontMetrics();
            final String tail = n.sort == Sort.SECTION || n.sort == Sort.ROOT ? n.totalWords() > 0 ? String.valueOf(n.totalWords()) : ""
                : n.sort == Sort.EQUATION || n.sort == Sort.FIGURE || n.sort == Sort.TABLE ? n.number.isEmpty() ? "" : "(" + n.number + ")" : "";
            g.setColor(p.textDim());
            g.drawString(tail, right - small.stringWidth(tail), y + 15);
            right -= small.stringWidth(tail) + 6;
            if (n.sort == Sort.EQUATION && draws) {
                final TexMath.Formula f = formula(n);
                if (f != null && f.width > 0) {
                    final double k = scale(w, f);
                    final Graphics2D e = (Graphics2D) g.create();
                    e.clipRect(left, y, right - left, h);
                    e.translate(left, y + (h - (f.height + f.depth) * k) / 2 + f.height * k);
                    e.scale(k, k);
                    f.paint(e, 0, 0, p.text());
                    e.dispose();
                    return;
                }
            }
            final String number = n.sort == Sort.SECTION && !n.number.isEmpty() ? n.number + "  " : "";
            g.setFont(n.sort == Sort.SECTION && n.level <= 1 || n.sort == Sort.ROOT ? SphereCreo.UI_BOLD : SphereCreo.UI);
            g.setColor(off ? p.textDim() : p.text());
            String t = n.title.isEmpty() ? n.sort == Sort.ROOT ? String.valueOf(n.file.getFileName()) : n.label.isEmpty() ? n.sort.name().charAt(0)
                + n.sort.name().substring(1).toLowerCase(Locale.ROOT) : n.label : TexModel.clean(n.title);
            t = number + t.replaceAll("\\s+", " ");
            g.drawString(SeditAssist.cut(g, t, Math.max(10, right - left)), left, y + 16);
            if (off) {
                g.drawLine(left, y + 12, Math.min(right, left + g.getFontMetrics().stringWidth(t)), y + 12);
            }
        }

        /** True when a place stands in a thing and in none of those it holds that have their own row. */
        private boolean own(Node n, int at) {
            for (Node k : n.kids) {
                if (at >= k.start && at < k.end && (wanted(k) || !k.kids.isEmpty())) {
                    return false;
                }
            }
            return true;
        }
    }

    static Color back() {
        return SphereCreo.palette().navBg();
    }

    static Font small() {
        return SphereCreo.SMALL;
    }
}
