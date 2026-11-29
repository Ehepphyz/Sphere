package com.sphere.core.snn.graph;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JWindow;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * The network asked by typing: under a text field, the cells, routes, modules, commands and whole graphs a few letters
 * or a sentence point to, the best first, chosen with the arrows and Enter or with the mouse. The field is the
 * window's command bar, or one that opens where the mouse is on the graphics area.
 */
final class QuickAdd {

    /** One suggestion: its title, a word of detail, its icon, how well it fits, what choosing it does. */
    record Item(String title, String detail, Icon icon, double score, Runnable action) {
    }

    private final JTextField field;
    private final Window owner;
    private final Function<String, List<Item>> source;
    private final JWindow popup;
    private final DefaultListModel<Item> items = new DefaultListModel<>();
    private final JList<Item> list = new JList<>(items);
    private final boolean own;
    private Runnable closed = () -> { };

    private QuickAdd(JTextField field, Window owner, Function<String, List<Item>> source, boolean own) {
        this.field = field;
        this.owner = owner;
        this.source = source;
        this.own = own;
        popup = new JWindow(owner);
        popup.setFocusableWindowState(own);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new Renderer());
        list.setFocusable(false);
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                final int i = list.locationToIndex(e.getPoint());
                if (i >= 0) {
                    list.setSelectedIndex(i);
                    choose();
                }
            }
        });
        final JScrollPane sp = new JScrollPane(list);
        sp.setBorder(BorderFactory.createEmptyBorder());
        final JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createLineBorder(CreoLook.preselected(), 1));
        if (own) {
            field.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, CreoLook.line()),
                BorderFactory.createEmptyBorder(6, 8, 6, 8)));
            panel.add(field, BorderLayout.NORTH);
        }
        panel.add(sp, BorderLayout.CENTER);
        popup.setContentPane(panel);
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                refresh();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                refresh();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                refresh();
            }
        });
        key("DOWN", "down", () -> move(1));
        key("UP", "up", () -> move(-1));
        key("PAGE_DOWN", "pagedown", () -> move(8));
        key("PAGE_UP", "pageup", () -> move(-8));
        key("ENTER", "choose", this::choose);
        key("ESCAPE", "close", this::close);
        field.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                if (!own) {
                    refresh();
                }
            }

            @Override
            public void focusLost(FocusEvent e) {
                // a click on the list keeps it; anything else closes it
                SwingUtilities.invokeLater(() -> {
                    if (!field.isFocusOwner() && popup.isVisible() && !popup.isFocused()) {
                        close();
                    }
                });
            }
        });
    }

    /** The command bar: suggestions under a field of the window, as one types in it. */
    static QuickAdd attach(JTextField field, Window owner, Function<String, List<Item>> source) {
        return new QuickAdd(field, owner, source, false);
    }

    /** A field of its own where the mouse is, with its suggestions under it, closed once something is chosen. */
    static QuickAdd open(Component on, Point at, Function<String, List<Item>> source, String initial, Runnable closed) {
        final Window w = SwingUtilities.getWindowAncestor(on);
        final QuickAdd q = new QuickAdd(new JTextField(), w, source, true);
        q.closed = closed == null ? () -> { } : closed;
        final Point p = new Point(at);
        SwingUtilities.convertPointToScreen(p, on);
        q.popup.setLocation(p.x, p.y);
        q.field.setFont(CreoLook.ui(13f, false));
        q.field.setText(initial == null ? "" : initial);
        q.refresh();
        q.popup.setVisible(true);
        q.popup.toFront();
        SwingUtilities.invokeLater(() -> {
            q.field.requestFocusInWindow();
            q.field.setCaretPosition(q.field.getText().length());
        });
        return q;
    }

    private void key(String stroke, String name, Runnable r) {
        field.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(stroke), "quickadd-" + name);
        field.getActionMap().put("quickadd-" + name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        });
    }

    private void move(int by) {
        if (!popup.isVisible()) {
            refresh();
            return;
        }
        final int n = items.getSize();
        if (n == 0) {
            return;
        }
        final int i = Math.max(0, Math.min(n - 1, list.getSelectedIndex() + by));
        list.setSelectedIndex(i);
        list.ensureIndexIsVisible(i);
    }

    void refresh() {
        final List<Item> found = new ArrayList<>(source.apply(field.getText()));
        found.sort(Comparator.comparingDouble(Item::score).reversed());
        items.clear();
        for (int i = 0; i < Math.min(40, found.size()); i++) {
            items.addElement(found.get(i));
        }
        if (items.isEmpty() && !own) {
            popup.setVisible(false);
            return;
        }
        if (!items.isEmpty()) {
            list.setSelectedIndex(0);
        }
        final int rows = Math.max(1, Math.min(12, items.getSize()));
        final int width = own ? 520 : Math.max(field.getWidth(), 520);
        popup.setSize(width, rows * 38 + 6 + (own ? 36 : 0));
        if (!own && field.isShowing()) {
            final Point p = new Point(field.getWidth() - width, field.getHeight() + 2);
            SwingUtilities.convertPointToScreen(p, field);
            popup.setLocation(Math.max(0, p.x), p.y);
            if (!popup.isVisible()) {
                popup.setVisible(true);
            }
        }
        popup.validate();
        popup.repaint();
    }

    private void choose() {
        final Item it = list.getSelectedValue();
        if (it == null) {
            return;
        }
        close();
        if (!own) {
            field.setText("");
        }
        it.action().run();
    }

    void close() {
        if (popup.isVisible()) {
            popup.setVisible(false);
        }
        if (own) {
            popup.dispose();
            closed.run();
        }
    }

    boolean isOpen() {
        return popup.isVisible();
    }

    /** Two lines a suggestion: its title, and under it in gray what it does or holds. */
    private static final class Renderer extends JPanel implements ListCellRenderer<Item> {
        private final JLabel title = new JLabel();
        private final JLabel detail = new JLabel();
        private boolean selected;

        Renderer() {
            super(new BorderLayout(8, 0));
            setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
            final JPanel text = new JPanel(new BorderLayout());
            text.setOpaque(false);
            text.add(title, BorderLayout.NORTH);
            text.add(detail, BorderLayout.SOUTH);
            add(text, BorderLayout.CENTER);
            setPreferredSize(new Dimension(100, 38));
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends Item> l, Item value, int index, boolean isSelected, boolean focus) {
            selected = isSelected;
            title.setIcon(value.icon());
            title.setIconTextGap(8);
            title.setFont(CreoLook.ui(12.5f, isSelected));
            title.setText(CreoLook.label(value.title(), title.getFont()));
            title.setForeground(CreoLook.text());
            detail.setFont(CreoLook.ui(11f, false));
            detail.setText(CreoLook.label(value.detail() == null ? " " : value.detail(), detail.getFont()));
            detail.setForeground(CreoLook.dim());
            detail.setBorder(BorderFactory.createEmptyBorder(0, value.icon() == null ? 0 : value.icon().getIconWidth() + 8, 0, 0));
            setBackground(CreoLook.panel());
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            g.setColor(CreoLook.panel());
            g.fillRect(0, 0, getWidth(), getHeight());
            if (selected) {
                final Graphics2D g2 = (Graphics2D) g.create();
                CreoLook.smooth(g2);
                g2.setColor(CreoLook.tint(CreoLook.preselected(), 0.22f));
                g2.fillRoundRect(2, 1, getWidth() - 4, getHeight() - 2, 8, 8);
                g2.setColor(CreoLook.preselected());
                g2.drawRoundRect(2, 1, getWidth() - 5, getHeight() - 3, 8, 8);
                g2.dispose();
            }
        }
    }

    /**
     * How well a few letters fit a text: the whole as a part of it first (at a word's start better), then every word
     * of it somewhere, then its letters in order; 0 when they do not.
     */
    static double fuzzy(String query, String text) {
        final String q = GraphPlanner.fold(query).trim();
        if (q.isEmpty()) {
            return 0.2;
        }
        final String t = GraphPlanner.fold(text);
        final int at = t.indexOf(q);
        if (at >= 0) {
            final boolean start = at == 0 || !Character.isLetterOrDigit(t.charAt(at - 1));
            return 3 + (at == 0 ? 1 : 0) + (start ? 0.6 : 0) + Math.min(1, q.length() / (double) Math.max(1, t.length()));
        }
        final String[] words = q.split("\\s+");
        int found = 0;
        for (String w : words) {
            found += t.contains(w) ? 1 : 0;
        }
        if (found == words.length) {
            return 2 + found / 10.0;
        }
        int i = 0;
        for (int k = 0; k < t.length() && i < q.length(); k++) {
            if (t.charAt(k) == q.charAt(i)) {
                i++;
            }
        }
        if (i == q.length() && q.length() >= 2 && t.length() <= 40) {      // letters in order: in a name, not in a list of words
            return 1 + q.length() / (double) t.length();
        }
        return found > 0 ? 0.5 + found / (double) words.length : 0;
    }

    /** The placeholder of an empty field, drawn in gray where the text would be. */
    static JTextField hinted(String hint) {
        return new JTextField() {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                if (getText().isEmpty() && !isFocusOwner()) {
                    final Graphics2D g2 = (Graphics2D) g.create();
                    g2.setColor(new Color(CreoLook.dim().getRed(), CreoLook.dim().getGreen(), CreoLook.dim().getBlue(), 200));
                    g2.setFont(getFont().deriveFont(java.awt.Font.ITALIC));
                    final java.awt.Insets in = getInsets();
                    g2.drawString(hint, in.left + 2, (getHeight() + g2.getFontMetrics().getAscent() - g2.getFontMetrics().getDescent()) / 2);
                    g2.dispose();
                }
            }
        };
    }
}
