package com.sphere.core.snn.graph;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

/**
 * The File menu of a window dressed as PTC Creo dresses its own: the green File tab opens it under itself, over the
 * window. Its commands go down the left, each a large icon and its name, an arrow when it holds more; at the right, the
 * panel of the command under the mouse lists what it holds, each with a line saying what it does; over a plain command,
 * the files opened lately, numbered, a click opening one again. The arrows and Enter go through it as well.
 */
final class CreoFileMenu {

    /** A command: its name, its icon, a line on what it does, its keys, what it does, or the commands it holds. */
    record Item(String title, Icon icon, String note, String keys, Runnable action, List<Item> items) {
        static Item command(String title, Icon icon, String note, String keys, Runnable action) {
            return new Item(title, icon, note, keys == null ? "" : keys, action, List.of());
        }

        static Item menu(String title, Icon icon, String note, List<Item> items) {
            return new Item(title, icon, note, "", null, items);
        }

        /** A rule between commands. */
        static Item rule() {
            return new Item("", null, "", "", null, List.of());
        }

        boolean isRule() {
            return title.isEmpty() && action == null && items.isEmpty();
        }

        boolean opens() {
            return !items.isEmpty();
        }
    }

    /** A file opened lately: where it is, the icon of its kind, and its kind in a word or two. */
    record Recent(Path path, Icon icon, String kind) {
    }

    private static final int LEFT_WIDTH = 262;
    private static final int RIGHT_WIDTH = 520;
    /** Room kept for the right panel's scroll bar, there or not: the words never go under it. */
    private static final int SCROLL_BAR = 18;

    /** The arrow of a command that holds more, drawn (Segoe UI has no ▸). */
    private static final Icon MORE = new Icon() {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            final Graphics2D g2 = (Graphics2D) g.create();
            CreoLook.smooth(g2);
            g2.setColor(CreoLook.dim());
            final Path2D.Float p = new Path2D.Float();
            p.moveTo(x + 1, y + 1);
            p.lineTo(x + 6, y + 5);
            p.lineTo(x + 1, y + 9);
            p.closePath();
            g2.fill(p);
            g2.dispose();
        }

        @Override
        public int getIconWidth() {
            return 7;
        }

        @Override
        public int getIconHeight() {
            return 10;
        }
    };

    private final JPopupMenu popup = new JPopupMenu();
    private final JPanel right = new JPanel(new BorderLayout());
    private final List<Row> rows = new ArrayList<>();
    private final List<Recent> recent;
    private final Consumer<Path> reopen;
    private final String recentTitle;
    private Row hot;

    private CreoFileMenu(List<Item> items, String recentTitle, List<Recent> recent, Consumer<Path> reopen) {
        this.recent = recent;
        this.reopen = reopen;
        this.recentTitle = recentTitle;
        popup.setLayout(new BorderLayout());
        popup.setBorder(BorderFactory.createLineBorder(CreoLook.line()));
        final JPanel left = new JPanel();
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        left.setBackground(CreoLook.ribbon());
        left.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, CreoLook.line()),
            BorderFactory.createEmptyBorder(6, 0, 6, 0)));
        for (Item it : items) {
            if (it.isRule()) {
                left.add(rule(LEFT_WIDTH - 24));
            } else {
                final Row r = new Row(it);
                rows.add(r);
                left.add(r);
            }
        }
        left.add(Box.createVerticalGlue());
        final int height = Math.max(left.getPreferredSize().height, 300);
        left.setPreferredSize(new Dimension(LEFT_WIDTH, height));
        right.setBackground(CreoLook.panel());
        right.setPreferredSize(new Dimension(RIGHT_WIDTH, height));
        showRecent();
        popup.add(left, BorderLayout.WEST);
        popup.add(right, BorderLayout.CENTER);
        keys();
    }

    /** Opens the menu under a component (the File tab). */
    static void show(Component under, List<Item> items, String recentTitle, List<Recent> recent, Consumer<Path> reopen) {
        final CreoFileMenu m = new CreoFileMenu(items, recentTitle, recent, reopen);
        m.popup.show(under, 0, under.getHeight());
        m.popup.requestFocusInWindow();
    }

    private static JComponent rule(int width) {
        final JPanel r = new JPanel() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(CreoLook.line());
                g.fillRect(12, getHeight() / 2, getWidth() - 24, 1);
            }
        };
        r.setOpaque(false);
        r.setPreferredSize(new Dimension(width, 9));
        r.setMaximumSize(new Dimension(Integer.MAX_VALUE, 9));
        r.setAlignmentX(Component.LEFT_ALIGNMENT);
        return r;
    }

    /** A command of the left column. */
    private final class Row extends JPanel {
        private static final long serialVersionUID = 1L;
        final transient Item item;
        boolean over;

        Row(Item item) {
            super(new BorderLayout(8, 0));
            this.item = item;
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(4, 14, 4, 12));
            final JLabel name = new JLabel(item.title(), item.icon(), SwingConstants.LEFT);
            name.setIconTextGap(12);
            name.setFont(CreoLook.ui(12.5f, false));
            name.setForeground(CreoLook.text());
            add(name, BorderLayout.CENTER);
            final JLabel east = item.opens() ? new JLabel(MORE) : new JLabel(item.keys());
            east.setFont(CreoLook.ui(10.5f, false));
            east.setForeground(CreoLook.dim());
            add(east, BorderLayout.EAST);
            setPreferredSize(new Dimension(LEFT_WIDTH, 40));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            if (item.note() != null && !item.note().isBlank()) {
                setToolTipText(item.note());
            }
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover(Row.this);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    if (contains(e.getPoint())) {
                        choose(Row.this);
                    }
                }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (over) {
                final Graphics2D g2 = (Graphics2D) g.create();
                g2.setColor(CreoLook.tint(CreoLook.preselected(), 0.20f));
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setColor(CreoLook.preselected());
                g2.fillRect(0, 0, 3, getHeight());
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    private void hover(Row r) {
        if (hot == r) {
            return;
        }
        if (hot != null) {
            hot.over = false;
            hot.repaint();
        }
        hot = r;
        r.over = true;
        r.repaint();
        if (r.item.opens()) {
            showItems(r.item);
        } else {
            showRecent();
        }
    }

    private void choose(Row r) {
        if (r.item.action() != null) {
            run(r.item.action());
        } else if (r.item.opens()) {
            hover(r);
        }
    }

    private void run(Runnable action) {
        popup.setVisible(false);
        SwingUtilities.invokeLater(action);
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The right panel
    // ------------------------------------------------------------------------------------------------------------------

    /** The right panel's column: as wide as the panel shows it, with its scroll bar or without. */
    private static final class Column extends JPanel implements Scrollable {
        private static final long serialVersionUID = 1L;

        Column() {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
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

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    private JPanel column(String title) {
        right.removeAll();
        final JPanel col = new Column();
        col.setOpaque(false);
        col.setBorder(BorderFactory.createEmptyBorder(10, 14, 10, 14));
        final JLabel head = new JLabel(title);
        head.setFont(CreoLook.ui(13f, true));
        head.setForeground(CreoLook.text());
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.setBorder(BorderFactory.createEmptyBorder(0, 2, 6, 0));
        col.add(head);
        final JComponent rule = rule(RIGHT_WIDTH - 28);
        col.add(rule);
        return col;
    }

    private void place(JPanel col) {
        col.add(Box.createVerticalGlue());
        final JScrollPane sp = new JScrollPane(col, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.getViewport().setBackground(CreoLook.panel());
        right.add(sp, BorderLayout.CENTER);
        right.revalidate();
        right.repaint();
    }

    private void showItems(Item menu) {
        final JPanel col = column(menu.title());
        for (Item it : menu.items()) {
            if (it.isRule()) {
                col.add(rule(RIGHT_WIDTH - 28));
                continue;
            }
            col.add(new Choice(it.icon(), it.title(), it.note(), it.keys(), it.action() == null ? null : () -> run(it.action())));
        }
        place(col);
    }

    private void showRecent() {
        final JPanel col = column(recentTitle);
        if (recent.isEmpty()) {
            // (Swing's HTML counts a px as 1.3 pixels, a pt as one)
            final JLabel none = new JLabel("<html><div style='width:" + (RIGHT_WIDTH - 32 - SCROLL_BAR) + "pt'>None yet. Open..."
                + " takes Feynman diagrams (.feyn), programs (C++, ROOT, Python, Julia) and events (HepMC3, HepMC2, Les Houches,"
                + " HEPEVT).</div></html>");
            none.setFont(CreoLook.ui(11.5f, false));
            none.setForeground(CreoLook.dim());
            none.setBorder(BorderFactory.createEmptyBorder(6, 4, 0, 0));
            none.setAlignmentX(Component.LEFT_ALIGNMENT);
            col.add(none);
        }
        int n = 0;
        for (Recent r : recent) {
            n++;
            final Path p = r.path();
            final Path parent = p.toAbsolutePath().getParent();
            // its kind, then its folder on a line of its own, shortened in the middle when it is longer than the line
            final String where = parent == null ? "" : "\n" + fit(parent.toString(),
                right.getFontMetrics(CreoLook.ui(11f, false)), noteWidth(r.icon(), "") - 4);
            col.add(new Choice(r.icon(), n + "   " + p.getFileName(), r.kind() + where, "", () -> run(() -> reopen.accept(p))));
        }
        place(col);
    }

    /** A command of the right panel: its icon, its name in bold, what it does underneath. */
    private final class Choice extends JPanel {
        private static final long serialVersionUID = 1L;
        boolean over;

        Choice(Icon icon, String title, String note, String keys, Runnable action) {
            super(new BorderLayout(12, 0));
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(5, 6, 5, 8));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            final JLabel ic = new JLabel(icon);
            ic.setVerticalAlignment(SwingConstants.TOP);
            add(ic, BorderLayout.WEST);
            final JPanel words = new JPanel();
            words.setLayout(new BoxLayout(words, BoxLayout.Y_AXIS));
            words.setOpaque(false);
            final JLabel t = new JLabel(title);
            t.setFont(CreoLook.ui(12f, true));
            t.setForeground(CreoLook.text());
            words.add(t);
            if (note != null && !note.isBlank()) {
                final JLabel d = new JLabel("<html><div style='width:" + noteWidth(icon, keys) + "pt'>" + esc(note).replace("\n", "<br>")
                    + "</div></html>");
                d.setFont(CreoLook.ui(11f, false));
                d.setForeground(CreoLook.dim());
                words.add(d);
            }
            add(words, BorderLayout.CENTER);
            if (keys != null && !keys.isBlank()) {
                final JLabel k = new JLabel(keys);
                k.setFont(CreoLook.ui(10.5f, false));
                k.setForeground(CreoLook.dim());
                k.setVerticalAlignment(SwingConstants.TOP);
                add(k, BorderLayout.EAST);
            }
            setMaximumSize(new Dimension(Integer.MAX_VALUE, getPreferredSize().height));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    over = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    over = false;
                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    if (contains(e.getPoint()) && action != null) {
                        action.run();
                    }
                }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (over) {
                final Graphics2D g2 = (Graphics2D) g.create();
                CreoLook.smooth(g2);
                g2.setColor(CreoLook.tint(CreoLook.preselected(), 0.18f));
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                g2.setColor(CreoLook.tint(CreoLook.preselected(), 0.6f));
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * The width in pixels of what a command of the right panel says: the panel's, less the column's and the command's
     * margins, its icon, its keys, the room of the scroll bar.
     */
    private int noteWidth(Icon icon, String keys) {
        int w = RIGHT_WIDTH - 28 - 14 - 12 - (icon == null ? 0 : icon.getIconWidth()) - SCROLL_BAR;
        if (keys != null && !keys.isBlank()) {
            w -= right.getFontMetrics(CreoLook.ui(10.5f, false)).stringWidth(keys) + 12;
        }
        return Math.max(120, w);
    }

    /** A folder's path shortened in its middle to fit a width (in pixels of a font): its root, an ellipsis, its last folders. */
    static String fit(String path, FontMetrics fm, int width) {
        if (fm.stringWidth(path) <= width) {
            return path;
        }
        final String sep = path.indexOf('\\') >= 0 ? "\\" : "/";
        final String[] parts = path.split(java.util.regex.Pattern.quote(sep), -1);
        for (int keep = parts.length - 2; keep >= 1; keep--) {
            final String s = parts[0] + sep + "…" + sep + String.join(sep, java.util.Arrays.copyOfRange(parts, parts.length - keep,
                parts.length));
            if (fm.stringWidth(s) <= width) {
                return s;
            }
        }
        String last = parts[parts.length - 1];
        while (last.length() > 1 && fm.stringWidth("…" + last) > width) {
            last = last.substring(1);
        }
        return "…" + last;
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Keys: up and down go through the commands, right or Enter opens or runs one
    // ------------------------------------------------------------------------------------------------------------------

    private void keys() {
        bind("UP", () -> move(-1));
        bind("DOWN", () -> move(1));
        bind("RIGHT", () -> {
            if (hot != null && hot.item.opens()) {
                hover(hot);
            }
        });
        bind("ENTER", () -> {
            if (hot != null) {
                choose(hot);
            }
        });
    }

    private void bind(String key, Runnable r) {
        popup.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(key), "creo-file-" + key);
        popup.getActionMap().put("creo-file-" + key, new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        });
    }

    private void move(int step) {
        if (rows.isEmpty()) {
            return;
        }
        final int at = hot == null ? (step > 0 ? -1 : 0) : rows.indexOf(hot);
        hover(rows.get(Math.floorMod(at + step, rows.size())));
    }

    /** For a test: the names of the commands down the left. */
    static List<String> titles(List<Item> items) {
        final List<String> out = new ArrayList<>();
        for (Item it : items) {
            if (!it.isRule()) {
                out.add(it.title() + (it.opens() ? " ▸" : ""));
            }
        }
        return out;
    }
}
