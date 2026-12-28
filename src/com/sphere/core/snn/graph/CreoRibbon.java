package com.sphere.core.snn.graph;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JViewport;
import javax.swing.SwingConstants;

/**
 * A ribbon in the manner of PTC Creo, as the graph window draws its own: a quick-access bar with the window's name, a
 * row of tabs (the first one, File, green), and under them the page of the tab chosen, its commands in groups -- large
 * buttons (an icon above its name) and small ones stacked three high, each group named underneath and closed by a thin
 * rule. The buttons are the graph window's own ({@link GraphWindow.Flat}): the same cyan glow under the mouse, the
 * same frame on a command that is on.
 */
final class CreoRibbon extends JPanel {

    private static final long serialVersionUID = 1L;

    private final JPanel quick = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
    private final JPanel top = new JPanel(new BorderLayout());
    private final JPanel tabStrip = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final JPanel cards = new JPanel(new CardLayout());
    private final transient Map<String, JLabel> tabs = new LinkedHashMap<>();
    private final transient Map<String, JPanel> pages = new LinkedHashMap<>();
    /** The commands that are on or off (a tool, a display), each with what says whether it is on now. */
    private final transient Map<GraphWindow.Flat, BooleanSupplier> toggles = new LinkedHashMap<>();
    private final JLabel brand = new JLabel();
    private String page;
    /** What the green File tab opens under itself, as Creo's File menu (null: its page alone). */
    private transient java.util.function.Consumer<JComponent> fileMenu;

    CreoRibbon(String title) {
        super(new BorderLayout());
        brand.setText("  " + title);
        brand.setFont(CreoLook.ui(12f, true));
        top.add(quick, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);
        add(tabStrip, BorderLayout.CENTER);
        cards.setPreferredSize(new Dimension(100, 104));
        add(cards, BorderLayout.SOUTH);
    }

    /** The quick-access bar's small commands, then the window's name. */
    void quick(JComponent... items) {
        for (JComponent c : items) {
            quick.add(c);
        }
        quick.add(brand);
    }

    /** What stands at the right of the quick-access bar (a field to type in). */
    void east(JComponent c) {
        top.add(c, BorderLayout.EAST);
    }

    /** A tab and its page, empty: fill it with {@link #group}. The first tab made (File) is the green one. */
    JPanel tab(String title, String name) {
        final boolean file = tabs.isEmpty();
        final JLabel t = new JLabel(title, SwingConstants.CENTER);
        final FontMetrics fm = t.getFontMetrics(CreoLook.ui(12f, true));
        t.setPreferredSize(new Dimension(fm.stringWidth(title) + 34, fm.getHeight() + 10));
        t.putClientProperty("page", name);
        t.putClientProperty("file", file);
        t.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                select(name);
                if (file && fileMenu != null) {
                    fileMenu.accept(t);
                }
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
        tabStrip.add(t);
        final JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        pages.put(name, p);
        final JScrollPane sp = new JScrollPane(p, JScrollPane.VERTICAL_SCROLLBAR_NEVER, JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.getHorizontalScrollBar().setPreferredSize(new Dimension(0, 8));
        sp.getHorizontalScrollBar().setUnitIncrement(24);
        cards.add(sp, name);
        if (page == null) {
            page = name;
        }
        styleTab(t);
        return p;
    }

    String page() {
        return page;
    }

    /** The File tab opens a menu under itself (given the tab to open it under), its page shown behind as well. */
    void fileMenu(java.util.function.Consumer<JComponent> show) {
        this.fileMenu = show;
    }

    /** The green File tab, to open its menu from elsewhere (a key); null before the first tab. */
    JComponent fileTab() {
        for (JLabel t : tabs.values()) {
            if (Boolean.TRUE.equals(t.getClientProperty("file"))) {
                return t;
            }
        }
        return null;
    }

    void select(String name) {
        if (!pages.containsKey(name)) {
            return;
        }
        page = name;
        ((CardLayout) cards.getLayout()).show(cards, name);
        for (JLabel t : tabs.values()) {
            styleTab(t);
        }
        tabStrip.repaint();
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

    // ------------------------------------------------------------------------------------------------------------------
    // Groups and buttons
    // ------------------------------------------------------------------------------------------------------------------

    static JPanel group(String title, JComponent... items) {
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
        g.setBorder(groupBorder());
        g.putClientProperty("group", Boolean.TRUE);
        return g;
    }

    private static javax.swing.border.Border groupBorder() {
        return BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, CreoLook.line()),
            BorderFactory.createEmptyBorder(2, 5, 2, 5));
    }

    /** Small commands in columns of three, as Creo stacks its secondary commands. */
    static JPanel stack(List<? extends JComponent> items) {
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

    /** A large button: its icon (30 pixels) above, its name below on one line. */
    static GraphWindow.Flat big(String text, Icon icon, String tip, Runnable action) {
        final Font font = CreoLook.ui(11f, false);
        final GraphWindow.Flat b = new GraphWindow.Flat(text, icon);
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

    /** A small button: its icon (16 to 18 pixels) at the left of its name. */
    static GraphWindow.Flat small(String text, Icon icon, String tip, Runnable action) {
        final GraphWindow.Flat b = new GraphWindow.Flat(text, icon);
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setIconTextGap(6);
        b.setFont(CreoLook.ui(11.5f, false));
        b.setToolTipText(tip);
        b.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 8));
        b.addActionListener(e -> action.run());
        return b.fix();
    }

    /** A command of the quick-access bar: an icon alone. */
    static GraphWindow.Flat tiny(Icon icon, String tip, Runnable action) {
        final GraphWindow.Flat b = new GraphWindow.Flat(null, icon);
        b.setToolTipText(tip);
        b.setBorder(BorderFactory.createEmptyBorder(3, 4, 3, 4));
        b.addActionListener(e -> action.run());
        return b.fix();
    }

    /** A command that is on or off: framed while 'on' says so (see {@link #refresh}). */
    GraphWindow.Flat toggle(GraphWindow.Flat b, BooleanSupplier on) {
        toggles.put(b, on);
        b.on = on.getAsBoolean();
        return b;
    }

    /** Every command that is on or off shows its state again. */
    void refresh() {
        for (Map.Entry<GraphWindow.Flat, BooleanSupplier> e : toggles.entrySet()) {
            final boolean on = e.getValue().getAsBoolean();
            if (e.getKey().on != on) {
                e.getKey().on = on;
                e.getKey().repaint();
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The theme
    // ------------------------------------------------------------------------------------------------------------------

    /** The ribbon in the theme's colors (after a change of Sphere's theme). */
    void restyle() {
        restyle(this, tabs);
        cards.setBackground(CreoLook.ribbon());
        for (JPanel p : pages.values()) {
            p.setBackground(CreoLook.ribbon());
            if (p.getParent() instanceof JViewport v) {
                v.setBackground(CreoLook.ribbon());
            }
        }
        tabStrip.setBackground(CreoLook.ribbonTabs());
        for (JLabel t : tabs.values()) {
            styleTab(t);
        }
        repaint();
    }

    /**
     * A whole window's part in the theme's colors, as the graph window restyles its own: its panels the window's color,
     * its labels and buttons the text's (a label marked "dim" the dimmer one), its groups' rules redrawn.
     */
    static void restyle(Component c, Map<String, JLabel> keep) {
        if (c instanceof JPanel p && p.getClientProperty("group") != null) {
            p.setBorder(groupBorder());
        }
        if (c instanceof JComponent j && j.getClientProperty("creo.keep") != null) {
            return;                                     // a part painting its own colors (the canvas, a code view)
        }
        if (c instanceof JPanel || c instanceof JSplitPane || c instanceof JScrollPane || c instanceof JViewport) {
            c.setBackground(CreoLook.window());
        }
        if ((c instanceof JLabel l && (keep == null || !keep.containsValue(l))) || c instanceof JCheckBox || c instanceof JRadioButton
            || c instanceof GraphWindow.Flat) {
            c.setForeground("dim".equals(((JComponent) c).getClientProperty("tone")) ? CreoLook.dim() : CreoLook.text());
        }
        if (c instanceof Container k) {
            for (Component x : k.getComponents()) {
                restyle(x, keep);
            }
        }
    }

    /** A panel headed by its title in bold, as the graph window's Model Tree and Properties are. */
    static JPanel titled(String title, JComponent body) {
        final JPanel p = new JPanel(new BorderLayout());
        final JLabel l = new JLabel("  " + title);
        l.setFont(CreoLook.ui(12f, true));
        l.setBorder(BorderFactory.createEmptyBorder(6, 4, 6, 4));
        p.add(l, BorderLayout.NORTH);
        p.add(body, BorderLayout.CENTER);
        return p;
    }
}
